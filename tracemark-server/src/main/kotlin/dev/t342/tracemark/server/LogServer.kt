// The HTTP side of tracemark-server: accepts OTLP/HTTP JSON on /v1/logs, /v1/traces and
// /v1/metrics, and hands each decoded record to the printer.
package dev.t342.tracemark.server

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.t342.tracemark.FormatOptions
import dev.t342.tracemark.JsonFormatter
import dev.t342.tracemark.Level
import dev.t342.tracemark.Record
import dev.t342.tracemark.TextFormatter
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

/** What the server shows and where. */
class ServerOptions(
    val host: String = "127.0.0.1",
    val port: Int = 4318,
    /** Required as `Authorization: Bearer <token>` when set. */
    val token: String? = null,
    val format: FormatOptions = FormatOptions(),
    val ansi: Boolean = false,
    /** Records below this level are not shown (they are still saved). */
    val level: Level = Level.Trace,
    val showSpans: Boolean = false,
    val showMetrics: Boolean = false,
    /** Append every received record here as JSON lines. */
    val save: File? = null,
)

/** A running collector. [output] receives each formatted record; [port] is the real port (useful with port 0). */
class LogServer(private val options: ServerOptions, private val output: (String) -> Unit) {
    private val server: HttpServer = HttpServer.create(InetSocketAddress(options.host, options.port), 0)

    /** Records received since start. */
    val received = AtomicLong()

    val port: Int get() = server.address.port

    init {
        // One thread, so records print in the order they arrive.
        server.executor = Executors.newSingleThreadExecutor { Thread(it, "tracemark-server").apply { isDaemon = true } }
        server.createContext("/v1/logs") { handle(it) { body -> OtlpDecoder.logs(body) } }
        server.createContext("/v1/traces") { handle(it) { body -> if (options.showSpans) OtlpDecoder.traces(body, System.currentTimeMillis()) else emptyList() } }
        server.createContext("/v1/metrics") { handle(it) { body -> if (options.showMetrics) OtlpDecoder.metrics(body, System.currentTimeMillis()) else emptyList() } }
        server.createContext("/") { reply(it, 404, "{\"error\":\"use /v1/logs, /v1/traces or /v1/metrics\"}") }
    }

    fun start() = server.start()

    fun stop() = server.stop(0)

    private fun handle(exchange: HttpExchange, decode: (Any?) -> List<Record>) {
        try {
            when {
                exchange.requestMethod != "POST" -> reply(exchange, 405, "{\"error\":\"POST only\"}")
                options.token != null && exchange.requestHeaders.getFirst("Authorization") != "Bearer ${options.token}" ->
                    reply(exchange, 401, "{\"error\":\"missing or wrong token\"}")
                exchange.requestHeaders.getFirst("Content-Type")?.contains("protobuf") == true ->
                    reply(exchange, 415, "{\"error\":\"send OTLP as JSON (http/json), not protobuf\"}")
                else -> {
                    val stream = if (exchange.requestHeaders.getFirst("Content-Encoding") == "gzip") GZIPInputStream(exchange.requestBody) else exchange.requestBody
                    // OTLP groups records by nickname; put each batch back in time order (sortedBy is stable).
                    val records = decode(JsonParser.parse(stream.readBytes().decodeToString())).sortedBy { it.epochMillis }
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

    private fun show(record: Record) {
        received.incrementAndGet()
        options.save?.appendText(JsonFormatter.format(record) + "\n")
        if (record.level >= options.level) output(TextFormatter.format(record, options.format, options.ansi))
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.encodeToByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
