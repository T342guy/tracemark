// The OTLP exporter talking to a real tracemark-server on a free port.
package dev.t342.tracemark.server

import dev.t342.tracemark.Format
import dev.t342.tracemark.FormatOptions
import dev.t342.tracemark.Level
import dev.t342.tracemark.Metrics
import dev.t342.tracemark.Preset
import dev.t342.tracemark.Time
import dev.t342.tracemark.Tracemark
import dev.t342.tracemark.logger
import dev.t342.tracemark.otlp.otlp
import dev.t342.tracemark.otlp.otlpSink
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class EndToEndTest {
    private val lines = mutableListOf<String>()
    private val save: File = Files.createTempFile("tracemark-save", ".jsonl").toFile()
    private val server = LogServer(
        ServerOptions(port = 0, token = "secret", format = FormatOptions(time = Time.None), showSpans = true, showMetrics = true, save = save),
    ) { synchronized(lines) { lines += it } }.apply { start() }

    @AfterTest
    fun stop() {
        Tracemark.shutdown()
        server.stop()
        Metrics.clear()
    }

    @Test
    fun logsSpansAndMetricsArriveAndPrint() {
        Tracemark.install(Preset.Bare) {
            appName = "e2e"
            level = Level.Debug
            otlp {
                endpoint = "http://127.0.0.1:${server.port}"
                token = "secret"
                interval = 100.milliseconds
            }
        }
        val log = logger("core.Session")
        Metrics.counter("bundles.verified").inc(3)
        log.span("connect", "port" to 4318) {
            log.info("verified bundle", "id" to 42, "ok" to true)
        }
        log.error("bad signature", cause = IllegalStateException("boom"))
        Tracemark.flush()

        val out = synchronized(lines) { lines.joinToString("\n") }
        assertTrue(out.contains(" INFO connect{port=4318} core.Session: verified bundle id=42 ok=true"), out)
        assertTrue(out.contains(" INFO connect{port=4318} core.Session: close elapsed="), out)
        assertTrue(out.contains("ERROR core.Session: bad signature"), out)
        assertTrue(out.contains("java.lang.IllegalStateException: boom"), out)
        assertTrue(out.contains("core.Session: span name=connect elapsed="), out)
        assertTrue(out.contains("metrics: metric bundles.verified=3"), out)
        assertEquals(0, Tracemark.otlpSink!!.failedSends.get())
        assertTrue(save.readLines().any { it.contains("\"message\":\"verified bundle\"") })
    }

    @Test
    fun wrongTokenIsRefused() {
        Tracemark.install(Preset.Bare) {
            otlp {
                endpoint = "http://127.0.0.1:${server.port}"
                token = "wrong"
                exportMetrics = false
            }
        }
        logger("x").info("hello")
        Tracemark.flush()
        assertEquals(1, Tracemark.otlpSink!!.failedSends.get())
        assertTrue(lines.isEmpty())
    }

    @Test
    fun protobufIsRefusedWithAReason() {
        val c = URI("http://127.0.0.1:${server.port}/v1/logs").toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer secret")
        c.setRequestProperty("Content-Type", "application/x-protobuf")
        c.outputStream.use { it.write(byteArrayOf(1, 2, 3)) }
        assertEquals(415, c.responseCode)
    }
}

class ParsingTest {
    @Test
    fun jsonParser() {
        assertEquals(
            mapOf("a" to listOf(1L, 2.5, "x\né"), "b" to true, "c" to null),
            JsonParser.parse("""{"a":[1, 2.5, "x\né"], "b":true, "c":null}"""),
        )
    }

    @Test
    fun commandLine() {
        assertNull(parse(listOf("--help")))
        val o = parse(listOf("--host", "0.0.0.0", "--port", "9000", "--format", "compact", "--color", "never", "--level", "warn", "--spans"))!!
        assertEquals("0.0.0.0", o.host)
        assertEquals(9000, o.port)
        assertEquals(Format.Compact, o.format.format)
        assertEquals(Level.Warn, o.level)
        assertTrue(o.showSpans)
        assertTrue(runCatching { parse(listOf("--port", "x")) }.isFailure)
        assertTrue(runCatching { parse(listOf("--nope")) }.isFailure)
    }
}
