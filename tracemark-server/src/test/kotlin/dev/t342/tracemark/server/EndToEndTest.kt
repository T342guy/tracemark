// The OTLP exporter talking to a real tracemark-server on a free port.
package dev.t342.tracemark.server

import dev.t342.tracemark.Format
import dev.t342.tracemark.FormatOptions
import dev.t342.tracemark.JsonFormatter
import dev.t342.tracemark.Level
import dev.t342.tracemark.Metrics
import dev.t342.tracemark.Outcome
import dev.t342.tracemark.Record
import dev.t342.tracemark.RuleText
import dev.t342.tracemark.SpanInfo
import dev.t342.tracemark.TextFormatter
import dev.t342.tracemark.attempt
import dev.t342.tracemark.Preset
import dev.t342.tracemark.Time
import dev.t342.tracemark.Tracemark
import dev.t342.tracemark.logger
import dev.t342.tracemark.otlp.OtlpJson
import dev.t342.tracemark.otlp.otlp
import dev.t342.tracemark.otlp.otlpSink
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class EndToEndTest {
    private val lines = mutableListOf<String>()
    private val events = mutableListOf<ConnectionEvent>()
    private val save: File = Files.createTempFile("tracemark-save", ".jsonl").toFile()
    private val server = LogServer(
        ServerOptions(port = 0, token = "secret", format = FormatOptions(time = Time.None), showSpans = true, showMetrics = true, save = save),
        events = { synchronized(events) { events += it } },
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
    fun idleAppSendsHeartbeatsAndSaysGoodbye() {
        Tracemark.install(Preset.Bare) {
            appName = "e2e"
            otlp {
                endpoint = "http://127.0.0.1:${server.port}"
                token = "secret"
                interval = 50.milliseconds
                heartbeat = 100.milliseconds
                exportMetrics = false
            }
        }
        val sink = Tracemark.otlpSink!!
        val deadline = System.currentTimeMillis() + 3_000
        while (sink.heartbeats.get() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(20)

        val c = server.connections.snapshot().single()
        assertEquals("e2e", c.service)
        assertEquals(sink.instanceId, c.instanceId)
        assertEquals("127.0.0.1", c.address)
        assertTrue(c.heartbeats >= 2, "heartbeats: ${c.heartbeats}")
        assertEquals(ConnectionState.Active, c.state)
        assertTrue(lines.isEmpty(), "heartbeats print nothing: $lines")

        Tracemark.shutdown()
        val seen = synchronized(events) { events.toList() }
        assertTrue(seen.first() is ConnectionEvent.Connected, "$seen")
        assertTrue(seen.last() is ConnectionEvent.Disconnected, "$seen")
        assertEquals(ConnectionState.Gone, server.connections.snapshot().single().state)
        assertEquals(0, sink.failedSends.get())
    }

    @Test
    fun statusListsConnectionsAndNeedsTheToken() {
        Tracemark.install(Preset.Bare) {
            appName = "e2e"
            otlp {
                endpoint = "http://127.0.0.1:${server.port}"
                token = "secret"
                exportMetrics = false
            }
        }
        logger("x").info("hello")
        Tracemark.flush()

        assertEquals(401, get("/status", token = null).first)
        val (code, body) = get("/status", token = "secret")
        assertEquals(200, code)
        assertTrue(body.contains("\"service\":\"e2e\""), body)
        assertTrue(body.contains("\"state\":\"active\""), body)
        assertTrue(body.contains("\"records\":1,"), body)
        assertEquals(405, get("/v1/logs", token = "secret").first)
    }

    @Test
    fun secondAppIsRefusedUntilTheFirstLeaves() {
        Tracemark.install(Preset.Bare) {
            appName = "e2e"
            otlp {
                endpoint = "http://127.0.0.1:${server.port}"
                token = "secret"
                exportMetrics = false
            }
        }
        logger("x").info("hello")
        Tracemark.flush()
        val other = OtlpJson.heartbeat("intruder", "ffff0000", intervalMillis = 5_000, dropped = 0, failedSends = 0)
        val (code, body) = post(server.port, "/v1/logs", other)
        assertEquals(409, code)
        assertTrue(body.contains("e2e is already connected"), body)
        assertEquals(409, post(server.port, "/v1/logs", other).first)
        val refusals = synchronized(events) { events.filterIsInstance<ConnectionEvent.Refused>() }
        assertEquals(1, refusals.count { it.report }, "a refusal is reported once, not per request")

        Tracemark.shutdown()
        assertEquals(200, post(server.port, "/v1/logs", other).first, "the goodbye frees the server")
        assertEquals("intruder", server.connections.snapshot().first().service)
    }

    @Test
    fun serviceOptionAcceptsOnlyThatApp() {
        val strict = LogServer(ServerOptions(port = 0, service = "demo")) {}.apply { start() }
        try {
            val (code, body) = post(strict.port, "/v1/logs", OtlpJson.heartbeat("other", "a", 5_000, 0, 0), token = null)
            assertEquals(403, code)
            assertTrue(body.contains("only accepts demo"), body)
            assertEquals(200, post(strict.port, "/v1/logs", OtlpJson.heartbeat("demo", "b", 5_000, 0, 0), token = null).first)
        } finally {
            strict.stop()
        }
    }

    @Test
    fun attemptOutcomesArriveAsBadges() {
        Tracemark.install(Preset.Bare) {
            appName = "e2e"
            otlp {
                endpoint = "http://127.0.0.1:${server.port}"
                token = "secret"
                exportMetrics = false
            }
        }
        val log = logger("core.Config")
        log.attempt("load config", recover = { 0 }) { error("no such file") }
        runCatching { log.attempt<Unit>("apply") { error("boom") } }
        Tracemark.flush()
        val out = synchronized(lines) { lines.joinToString("\n") }
        assertTrue(out.contains(" WARN [RECOVERED] load config core.Config: close elapsed="), out)
        assertTrue(out.contains("ERROR [FAILED] apply core.Config: close elapsed="), out)
        assertTrue(out.contains("[RECOVERED] core.Config: span name=\"load config\""), out)
        val c = server.connections.snapshot().single()
        assertEquals(1, c.recovered)
        assertEquals(1, c.failed)
    }

    @Test
    fun filterRulesApplyToRemoteRecords() {
        val shown = mutableListOf<String>()
        val rules = RuleText.parse("info,net=warn,[connect]=debug")
        val filtered = LogServer(ServerOptions(port = 0, format = FormatOptions(time = Time.None), level = rules.level!!, rules = rules.rules)) {
            synchronized(shown) { shown += it }
        }.apply { start() }
        try {
            Tracemark.install(Preset.Bare) {
                level = Level.Trace
                otlp { endpoint = "http://127.0.0.1:${filtered.port}"; exportMetrics = false; exportSpans = false }
            }
            val net = logger("net.Session")
            val app = logger("app")
            net.info("net info hidden")
            net.warn("net warn shown")
            app.debug("app debug hidden")
            app.span("connect", "port" to 1) { app.debug("debug inside connect shown") }
            Tracemark.flush()
            val out = synchronized(shown) { shown.joinToString("\n") }
            assertTrue(out.contains("net warn shown"), out)
            assertTrue(out.contains("debug inside connect shown"), out)
            assertFalse(out.contains("hidden"), out)
        } finally {
            Tracemark.shutdown()
            filtered.stop()
        }
    }

    private fun post(port: Int, path: String, body: String, token: String? = "secret"): Pair<Int, String> {
        val c = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        c.outputStream.use { it.write(body.encodeToByteArray()) }
        val code = c.responseCode
        return code to ((if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() } ?: "")
    }

    private fun get(path: String, token: String?): Pair<Int, String> {
        val c = URI("http://127.0.0.1:${server.port}$path").toURL().openConnection() as HttpURLConnection
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        val code = c.responseCode
        val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() } ?: ""
        return code to body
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
        val sink = Tracemark.otlpSink!!
        assertEquals(1, sink.failedSends.get())
        assertTrue(lines.isEmpty())
        assertTrue(server.connections.snapshot().isEmpty(), "refused requests do not connect")
        Tracemark.shutdown()
        assertEquals(1, sink.failedSends.get(), "a refused goodbye heartbeat loses no data, so it is not counted")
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
    fun heartbeatRoundTrips() {
        val body = OtlpJson.heartbeat("demo", "abcd1234", intervalMillis = 5_000, dropped = 7, failedSends = 2, goodbye = true)
        val batch = OtlpDecoder.logs(JsonParser.parse(body)).single()
        assertEquals(SenderInfo("demo", "abcd1234", isHeartbeat = true, intervalMillis = 5_000, dropped = 7, failedSends = 2, goodbye = true), batch.sender)
        assertTrue(batch.records.isEmpty())
    }

    @Test
    fun dataRequestsAreNotHeartbeats() {
        val body = OtlpJson.logs("demo", emptyList(), instanceId = "abcd1234")
        assertEquals(SenderInfo("demo", "abcd1234"), OtlpDecoder.logs(JsonParser.parse(body)).single().sender)
    }

    @Test
    fun remoteSpanFieldsCanBeMatched() {
        val record = Record(0, 0, Level.Info, "x", "x", "m", emptyList(), listOf(SpanInfo("connect", listOf("port" to 4318)), SpanInfo("verify", emptyList())), "t", 0)
        val decoded = OtlpDecoder.logs(JsonParser.parse(OtlpJson.logs("demo", listOf(record)))).single().records.single()
        assertEquals("connect", decoded.spans[0].name)
        assertEquals(listOf("port" to "4318"), decoded.spans[0].fields)
        assertEquals("verify", decoded.spans[1].name)
    }

    @Test
    fun savedRecordsReadBackTheSame() {
        val record = Record(
            1_765_000_000_123, 0, Level.Warn, "core.Config", "Config", "close",
            listOf("elapsed" to "3.1ms", "n" to 42L, "outcome" to Outcome.Recovered),
            listOf(SpanInfo("load", listOf("path" to "/x"))), "main", 0,
        )
        val back = SavedRecords.parse(JsonFormatter.format(record))!!
        val options = FormatOptions(time = Time.Utc)
        assertEquals(TextFormatter.format(record, options, ansi = false), TextFormatter.format(back, options, ansi = false))
        assertEquals(Outcome.Recovered, back.field("outcome"))
        assertNull(SavedRecords.parse("not json"))
        assertNull(SavedRecords.parse("{\"other\":1}"))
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
        assertFalse(parse(listOf("--status", "never"))!!.statusBar)
        assertTrue(parse(listOf("--status", "always"))!!.statusBar)
        assertTrue(runCatching { parse(listOf("--status", "sometimes")) }.isFailure)
        val f = parse(listOf("--filter", "warn,core=debug,[connect]=trace", "--service", "demo"))!!
        assertEquals(Level.Warn, f.level)
        assertEquals(2, f.rules.size)
        assertEquals("demo", f.service)
        assertTrue(runCatching { parse(listOf("--filter", "core=loud")) }.isFailure)
        val v = parse(listOf("view", "out.jsonl", "--level", "warn"))!!
        assertEquals(File("out.jsonl"), v.view)
        assertFalse(v.statusBar)
        assertTrue(runCatching { parse(listOf("view")) }.isFailure)
        assertTrue(runCatching { parse(listOf("--port", "x")) }.isFailure)
        assertTrue(runCatching { parse(listOf("--nope")) }.isFailure)
    }
}

class ServerConsoleTest {
    @Test
    fun footerStaysBelowEachLine() {
        val bytes = ByteArrayOutputStream()
        var footer = "one app"
        val console = ServerConsole(PrintStream(bytes, true, Charsets.UTF_8)) { footer }
        console.line("first")
        footer = "two apps"
        console.line("second")
        console.close()
        val out = bytes.toString(Charsets.UTF_8)
        val erase = "\r\u001b[2K"
        val draw = { text: String -> "\u001b[?7l$text\u001b[0m\u001b[?7h" }
        assertEquals("first\n${draw("one app")}${erase}second\n${draw("two apps")}$erase", out.replace(System.lineSeparator(), "\n"))
    }

    @Test
    fun withoutFooterItJustPrints() {
        val bytes = ByteArrayOutputStream()
        val console = ServerConsole(PrintStream(bytes, true, Charsets.UTF_8))
        console.line("a")
        console.redraw()
        console.line("b")
        console.close()
        assertEquals("a\nb\n", bytes.toString(Charsets.UTF_8).replace(System.lineSeparator(), "\n"))
    }
}
