// The HTTP side of tracemark-server: accepts OTLP/HTTP JSON on /v1/logs, /v1/traces and
// /v1/metrics from one app at a time, hands each decoded record to the printer, and keeps
// track of who is sending.
package dev.t342.tracemark.server

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.t342.tracemark.Filter
import dev.t342.tracemark.FormatOptions
import dev.t342.tracemark.Json
import dev.t342.tracemark.JsonFormatter
import dev.t342.tracemark.Level
import dev.t342.tracemark.Record
import dev.t342.tracemark.Rule
import dev.t342.tracemark.TextFormatter
import java.io.File
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

/** What the server shows and where. */
class ServerOptions(
    val host: String = "127.0.0.1",
    val port: Int = 4318,
    /** Required as `Authorization: Bearer <token>` when set, on every path including `/status`. */
    val token: String? = null,
    val format: FormatOptions = FormatOptions(),
    val ansi: Boolean = false,
    /** Records below this level are not shown (they are still saved). */
    val level: Level = Level.Trace,
    /** Per-nickname and per-span levels on top of [level], parsed from `--filter`. */
    val rules: List<Rule> = emptyList(),
    /** When set, only apps with this `service.name` may connect. */
    val service: String? = null,
    /** `view FILE`: print this saved file instead of listening. */
    val view: File? = null,
    val showSpans: Boolean = false,
    val showMetrics: Boolean = false,
    /** Append every received record here as JSON lines. */
    val save: File? = null,
    /** Keep a footer listing connected apps on the terminal's bottom line. */
    val statusBar: Boolean = false,
)

/**
 * A running collector. [output] receives each formatted record; [events] receives connects,
 * losses and goodbyes, on the request thread or on the once-a-second sweep thread.
 * [port] is the real port (useful with port 0).
 */
class LogServer(
    private val options: ServerOptions,
    private val events: (ConnectionEvent) -> Unit = {},
    private val output: (String) -> Unit,
) {
    private val server: HttpServer = HttpServer.create(InetSocketAddress(options.host, options.port), 0)
    private val sweeper = Executors.newSingleThreadScheduledExecutor { Thread(it, "tracemark-server-sweep").apply { isDaemon = true } }

    /** Records received since start. */
    val received = AtomicLong()

    /** The app sending here (one at a time), for the status footer and `/status`. */
    val connections = ConnectionTracker(onlyService = options.service)

    private val filter = Filter(options.level, options.rules)

    val port: Int get() = server.address.port

    init {
        // One thread, so records print in the order they arrive.
        server.executor = Executors.newSingleThreadExecutor { Thread(it, "tracemark-server").apply { isDaemon = true } }
        server.createContext("/v1/logs") { handle(it, countRecords = true) { body, _ -> OtlpDecoder.logs(body) } }
        server.createContext("/v1/traces") { handle(it) { body, now -> OtlpDecoder.traces(body, now, records = options.showSpans) } }
        server.createContext("/v1/metrics") { handle(it) { body, now -> OtlpDecoder.metrics(body, now, records = options.showMetrics) } }
        server.createContext("/status") { status(it) }
        server.createContext("/") { reply(it, 404, "{\"error\":\"use /v1/logs, /v1/traces, /v1/metrics or /status\"}") }
    }

    fun start() {
        server.start()
        sweeper.scheduleAtFixedRate({ runCatching { connections.sweep(System.currentTimeMillis()).forEach(events) } }, 1, 1, TimeUnit.SECONDS)
    }

    fun stop() {
        sweeper.shutdownNow()
        server.stop(0)
    }

    private fun handle(exchange: HttpExchange, countRecords: Boolean = false, decode: (Any?, Long) -> List<Batch>) {
        try {
            when {
                exchange.requestMethod != "POST" -> reply(exchange, 405, "{\"error\":\"POST only\"}")
                !authorized(exchange) -> reply(exchange, 401, "{\"error\":\"missing or wrong token\"}")
                exchange.requestHeaders.getFirst("Content-Type")?.contains("protobuf") == true ->
                    reply(exchange, 415, "{\"error\":\"send OTLP as JSON (http/json), not protobuf\"}")
                else -> {
                    val stream = if (exchange.requestHeaders.getFirst("Content-Encoding") == "gzip") GZIPInputStream(exchange.requestBody) else exchange.requestBody
                    val now = System.currentTimeMillis()
                    val batches = decode(JsonParser.parse(stream.readBytes().decodeToString()), now)
                    val address = exchange.remoteAddress?.address?.hostAddress ?: "?"
                    val refusal = batches.firstNotNullOfOrNull { connections.admit(it.sender, address, now) }
                    if (refusal != null) {
                        if (refusal.report) events(refusal)
                        // 409 while another app holds the server; 403 for an app --service never lets in.
                        val status = if (options.service != null && batches.any { it.sender.service != options.service }) 403 else 409
                        reply(exchange, status, "{\"error\":${jsonString(refusal.reason)}}")
                        return
                    }
                    batches.forEach { b -> connections.seen(b.sender, address, if (countRecords) b.records else emptyList(), now).forEach(events) }
                    // OTLP groups records by nickname; put each batch back in time order (sortedBy is stable).
                    val records = batches.flatMap { it.records }.sortedBy { it.epochMillis }
                    // Print before replying, so a sender that flushed knows its records are shown.
                    records.forEach(::show)
                    reply(exchange, 200, "{}")
                }
            }
        } catch (e: IllegalArgumentException) {
            reply(exchange, 400, "{\"error\":\"bad JSON: ${e.message?.replace("\"", "'")}\"}")
        } catch (_: Exception) {
            runCatching { reply(exchange, 500, "{}") }
        }
    }

    /** `GET /status`: the connections as JSON, for scripts and dashboards. */
    private fun status(exchange: HttpExchange) {
        try {
            when {
                exchange.requestMethod != "GET" -> reply(exchange, 405, "{\"error\":\"GET only\"}")
                !authorized(exchange) -> reply(exchange, 401, "{\"error\":\"missing or wrong token\"}")
                else -> reply(exchange, 200, statusJson(System.currentTimeMillis()))
            }
        } catch (_: Exception) {
            runCatching { reply(exchange, 500, "{}") }
        }
    }

    internal fun statusJson(now: Long): String = buildString {
        append("{\"received\":").append(received.get()).append(",\"connections\":[")
        connections.snapshot().forEachIndexed { i, c ->
            if (i > 0) append(',')
            append("{\"service\":"); Json.string(this, c.service)
            append(",\"instance\":"); Json.value(this, c.instanceId)
            append(",\"address\":"); Json.string(this, c.address)
            append(",\"state\":"); Json.string(this, c.state.name.lowercase())
            append(",\"heartbeats\":").append(c.heartbeats)
            append(",\"records\":").append(c.records)
            append(",\"recovered\":").append(c.recovered)
            append(",\"failed\":").append(c.failed)
            append(",\"requests\":").append(c.requests)
            append(",\"dropped\":").append(c.dropped)
            append(",\"failed_sends\":").append(c.failedSends)
            append(",\"first_seen\":"); Json.string(this, Instant.ofEpochMilli(c.firstSeen).toString())
            append(",\"last_seen\":"); Json.string(this, Instant.ofEpochMilli(c.lastSeen).toString())
            append(",\"silent_ms\":").append(now - c.lastSeen)
            append('}')
        }
        append("]}")
    }

    private fun jsonString(text: String) = buildString { Json.string(this, text) }

    private fun authorized(exchange: HttpExchange): Boolean =
        options.token == null || exchange.requestHeaders.getFirst("Authorization") == "Bearer ${options.token}"

    private fun show(record: Record) {
        received.incrementAndGet()
        options.save?.appendText(JsonFormatter.format(record) + "\n")
        if (shows(filter, record)) output(TextFormatter.format(record, options.format, options.ansi))
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.encodeToByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}

/** True if [filter] lets [record] through, span rules included. */
internal fun shows(filter: Filter, record: Record): Boolean {
    val threshold = filter.levelFor(record.name, record.nickname, record.spans)
    return threshold != Level.Off && record.level >= threshold
}
