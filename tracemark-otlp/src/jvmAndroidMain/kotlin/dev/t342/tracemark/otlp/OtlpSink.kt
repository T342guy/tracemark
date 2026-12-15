// The OTLP exporter: batches records and spans on a worker thread and POSTs them,
// with metrics, to an OTLP/HTTP endpoint. It never blocks the app and never throws.
package dev.t342.tracemark.otlp

import dev.t342.tracemark.InstallContext
import dev.t342.tracemark.Metrics
import dev.t342.tracemark.Record
import dev.t342.tracemark.Sink
import dev.t342.tracemark.SinkSettings
import dev.t342.tracemark.SinkSpec
import dev.t342.tracemark.SpanData
import dev.t342.tracemark.Tracemark
import dev.t342.tracemark.TracemarkSettings
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Everything the exporter is built from. */
data class OtlpSpec(
    /** Base URL; `/v1/logs`, `/v1/traces` and `/v1/metrics` are added. */
    val endpoint: String,
    val token: String?,
    val headers: Map<String, String>,
    val interval: Duration,
    val maxBatch: Int,
    val queueCapacity: Int,
    val exportLogs: Boolean,
    val exportSpans: Boolean,
    val exportMetrics: Boolean,
    /** `service.name` sent with everything. Null: the app name. */
    val serviceName: String?,
    /** How long the exporter may stay silent before it sends a heartbeat. Zero: never. */
    val heartbeat: Duration = 5.seconds,
) : SinkSpec {
    override fun create(context: InstallContext): Sink = OtlpSink(this, serviceName ?: context.appName)
}

/**
 * Sends to an OTLP/HTTP endpoint. Records wait in a bounded queue; when it is full, new ones are
 * dropped and counted in [dropped]. Failed sends are counted in [failedSends] and not retried.
 * When there is nothing to send it posts a heartbeat now and then, so a server can tell an idle
 * app from one that is gone.
 */
class OtlpSink internal constructor(private val spec: OtlpSpec, private val service: String) : Sink {
    private class Flush(val done: CountDownLatch = CountDownLatch(1))
    private object Stop

    private val queue = ArrayBlockingQueue<Any>(spec.queueCapacity.coerceAtLeast(16))
    private val base = spec.endpoint.trimEnd('/')
    private val heartbeatMillis = spec.heartbeat.inWholeMilliseconds.coerceAtLeast(0)
    private val intervalMillis = spec.interval.inWholeMilliseconds.coerceAtLeast(10)

    /** Sent as `service.instance.id`, so two running copies of one app show as two connections. */
    val instanceId: String = Random.nextBytes(8).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /** Records and spans lost because the queue was full. */
    val dropped = AtomicLong()

    /** Requests that failed: no connection, timeout or an error status. */
    val failedSends = AtomicLong()

    /** Requests the endpoint accepted. */
    val sentBatches = AtomicLong()

    /** Heartbeats the endpoint accepted. A failed heartbeat loses no data, so it is not in [failedSends]. */
    val heartbeats = AtomicLong()

    // Read and written only by the worker thread.
    private var lastPost = System.currentTimeMillis()

    private val worker = Thread(::run, "tracemark-otlp").apply {
        isDaemon = true
        start()
    }

    override fun write(record: Record) {
        if (spec.exportLogs && !queue.offer(record)) dropped.incrementAndGet()
    }

    override fun spanClosed(span: SpanData) {
        if (spec.exportSpans && !queue.offer(span)) dropped.incrementAndGet()
    }

    /** Sends everything queued now and waits up to 10 seconds for it to go. */
    override fun flush() {
        if (Thread.currentThread() === worker) return
        val marker = Flush()
        if (queue.offer(marker, 5, TimeUnit.SECONDS)) marker.done.await(10, TimeUnit.SECONDS)
    }

    override fun close() {
        flush()
        queue.offer(Stop, 1, TimeUnit.SECONDS)
        worker.join(5_000)
    }

    private fun run() {
        val records = ArrayList<Record>()
        val spans = ArrayList<SpanData>()
        var lastMetrics = System.currentTimeMillis()
        while (true) {
            val deadline = System.currentTimeMillis() + intervalMillis
            var marker: Flush? = null
            var stop = false
            // Collect until the interval ends, the batch is full, or a flush or stop arrives.
            while (records.size + spans.size < spec.maxBatch) {
                val wait = deadline - System.currentTimeMillis()
                if (wait <= 0) break
                val item = try {
                    queue.poll(wait, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Stop
                } ?: break
                when (item) {
                    is Record -> records += item
                    is SpanData -> spans += item
                    is Flush -> marker = item
                    Stop -> stop = true
                }
                if (marker != null || stop) break
            }
            sendBatch(records, spans)
            val now = System.currentTimeMillis()
            if (spec.exportMetrics && (now - lastMetrics >= intervalMillis || marker != null || stop)) {
                lastMetrics = now
                val snapshot = Metrics.snapshot()
                if (snapshot.isNotEmpty()) post("/v1/metrics", OtlpJson.metrics(service, snapshot, now, instanceId))
            }
            // Any request shows the app is alive, so beat only after a quiet stretch; the last one says goodbye.
            if (heartbeatMillis > 0 && (stop || System.currentTimeMillis() - lastPost >= heartbeatMillis)) beat(goodbye = stop)
            marker?.done?.countDown()
            if (stop) return
        }
    }

    private fun beat(goodbye: Boolean) {
        // The worker wakes once per interval, so beats can come no faster than that.
        val every = maxOf(heartbeatMillis, intervalMillis)
        val body = OtlpJson.heartbeat(service, instanceId, every, dropped.get(), failedSends.get(), goodbye)
        if (post("/v1/logs", body, counted = false)) heartbeats.incrementAndGet()
    }

    private fun sendBatch(records: MutableList<Record>, spans: MutableList<SpanData>) {
        if (records.isNotEmpty()) post("/v1/logs", OtlpJson.logs(service, records, instanceId))
        if (spans.isNotEmpty()) post("/v1/traces", OtlpJson.traces(service, spans, instanceId))
        records.clear()
        spans.clear()
    }

    /** True if the endpoint accepted it. [counted] says whether the outcome goes into [sentBatches] and [failedSends]. */
    private fun post(path: String, body: String, counted: Boolean = true): Boolean {
        lastPost = System.currentTimeMillis()
        try {
            val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            spec.token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            spec.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            connection.outputStream.use { it.write(body.encodeToByteArray()) }
            val status = connection.responseCode
            (if (status >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() }
            connection.disconnect()
            val ok = status in 200..299
            if (counted) (if (ok) sentBatches else failedSends).incrementAndGet()
            return ok
        } catch (_: Exception) {
            if (counted) failedSends.incrementAndGet()
            return false
        }
    }
}

/** `otlp { }`: send everything to an OTLP/HTTP endpoint, such as tracemark-server or an OpenTelemetry collector. */
class OtlpSettings : SinkSettings() {
    /** Base URL. 4318 is OTLP/HTTP's usual port. Use `http://127.0.0.1:4318` with `adb reverse` for a phone on USB. */
    var endpoint: String = "http://127.0.0.1:4318"

    /** Sent as `Authorization: Bearer <token>`. Match tracemark-server's `--token`. */
    var token: String? = null
    var headers: Map<String, String> = emptyMap()

    /** How often batches (and metrics) are sent. */
    var interval: Duration = 2.seconds
    var maxBatch: Int = 512
    var exportLogs: Boolean = true
    var exportSpans: Boolean = true
    var exportMetrics: Boolean = true
    var serviceName: String? = null

    /**
     * After this long with nothing to send, post an empty heartbeat so tracemark-server can show
     * the app as connected. Any OTLP collector accepts and ignores it. Zero turns it off.
     */
    var heartbeat: Duration = 5.seconds

    override fun toSpec(): SinkSpec =
        OtlpSpec(endpoint, token, headers, interval, maxBatch, queueCapacity, exportLogs, exportSpans, exportMetrics, serviceName, heartbeat)

    override fun loadSpec(spec: SinkSpec) {
        if (spec !is OtlpSpec) return
        endpoint = spec.endpoint; token = spec.token; headers = spec.headers; interval = spec.interval
        maxBatch = spec.maxBatch; queueCapacity = spec.queueCapacity; exportLogs = spec.exportLogs
        exportSpans = spec.exportSpans; exportMetrics = spec.exportMetrics; serviceName = spec.serviceName
        heartbeat = spec.heartbeat
    }
}

/** Adds or edits the OTLP exporter. It queues on its own, so `async` has no effect here. */
fun TracemarkSettings.otlp(block: OtlpSettings.() -> Unit = {}) = sink("otlp", OtlpSettings(), block)

/** The OTLP exporter, if one is installed: for its [OtlpSink.dropped] and [OtlpSink.failedSends] counts. */
val Tracemark.otlpSink: OtlpSink? get() = sink("otlp") as? OtlpSink
