// Loggers, spans, runtime updates, the ring buffer, metrics and captureLogs, through the public API.
package dev.t342.tracemark

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TracemarkTest {
    private val log = logger("core.Session")

    private fun installRing(block: TracemarkSettings.() -> Unit = {}): RingBufferSink {
        Tracemark.install(Preset.Bare) {
            level = Level.Info
            ringBuffer(100)
            block()
        }
        return Tracemark.ringBuffer!!
    }

    @AfterTest
    fun cleanUp() = Metrics.clear()

    @Test
    fun recordsCarryMessageFieldsAndNickname() {
        val ring = installRing()
        log.info("opened", "port" to 4318)
        log.debug("hidden")
        val r = ring.snapshot().single()
        assertEquals("opened", r.message)
        assertEquals(4318, r.field("port"))
        assertEquals("core.Session", r.nickname)
        assertEquals(Level.Info, r.level)
    }

    @Test
    fun lazyMessagesAreNotBuiltWhenOff() {
        installRing()
        var built = false
        log.debug { built = true; "expensive" }
        assertFalse(built)
        log.info("k" to 1) { "cheap" }
        assertEquals("cheap", Tracemark.ringBuffer!!.snapshot().single().message)
    }

    @Test
    fun updateChangesExistingLoggersAtOnce() {
        val ring = installRing()
        log.debug("before")
        Tracemark.update { level = Level.Debug }
        log.debug("after")
        Tracemark.level = Level.Warn
        log.info("muted")
        Tracemark.setLevel("core", Level.Trace)
        log.trace("by rule")
        assertEquals(listOf("after", "by rule"), ring.snapshot().map { it.message })
        assertSame(ring, Tracemark.ringBuffer, "an unchanged sink is kept, not reopened")
        Tracemark.reset()
        assertEquals(Level.Info, Tracemark.level)
    }

    @Test
    fun perSinkLevels() {
        val quiet = RingBufferSink(10)
        val ring = installRing { sink("quiet", quiet, level = Level.Warn) }
        log.info("info")
        log.warn("warn")
        assertEquals(listOf("info", "warn"), ring.snapshot().map { it.message })
        assertEquals(listOf("warn"), quiet.snapshot().map { it.message })
    }

    @Test
    fun spansNestAndCloseWithElapsedTime() {
        val ring = installRing()
        val result = log.span("connect", "port" to 4318) { outer ->
            log.span("verify") {
                log.info("inside")
            }
            outer.record("result", "ok")
            42
        }
        assertEquals(42, result)
        assertNull(Span.current())
        val records = ring.snapshot()
        assertEquals(listOf("inside", "close", "close"), records.map { it.message })
        assertEquals(listOf("connect", "verify"), records[0].spans.map { it.name })
        assertTrue(records[1].field("elapsed") is Elapsed)
        assertEquals(listOf("port" to 4318, "result" to "ok"), records[2].spans.single().fields)
        assertEquals(records[0].traceId, records[2].traceId)
    }

    @Test
    fun spanRecordsErrorsAndRethrows() {
        val ring = installRing()
        assertFailsWith<IllegalStateException> {
            log.span("work") { throw IllegalStateException("boom") }
        }
        val close = ring.snapshot().single()
        assertEquals(Level.Error, close.level)
        assertEquals("IllegalStateException: boom", close.field("error"))
    }

    @Test
    fun spanEventsSetting() {
        val ring = installRing { spanEvents = SpanEvents.All }
        log.span("a") { }
        assertEquals(listOf("new", "close"), ring.snapshot().map { it.message })
        ring.clear()
        Tracemark.update { spanEvents = SpanEvents.None }
        log.span("a") { log.info("x") }
        assertEquals(listOf("x"), ring.snapshot().map { it.message })
    }

    @Test
    fun spanRulesEnableDetailInsideASpan() {
        val ring = installRing { rules { span("connect") at Level.Trace } }
        log.debug("outside")
        log.span("connect", level = Level.Debug) { log.trace("inside") }
        assertEquals(listOf("inside", "close"), ring.snapshot().map { it.message })
    }

    @Test
    fun ringBufferKeepsTheNewest() {
        val ring = RingBufferSink(3)
        repeat(5) { i -> ring.write(Record(0, 0, Level.Info, "n", "n", "m$i", emptyList(), emptyList(), "t", 1)) }
        assertEquals(listOf("m2", "m3", "m4"), ring.snapshot().map { it.message })
    }

    @Test
    fun metrics() {
        val c = Metrics.counter("bundles.verified")
        c.inc(); c.inc(2)
        assertSame(c, Metrics.counter("bundles.verified"))
        assertEquals(3, c.value)
        val g = Metrics.gauge("queue.depth")
        g.set(5L); g.add(-1.5)
        assertEquals(3.5, g.value)
        val h = Metrics.histogram("verify.ms", bounds = listOf(10.0, 100.0))
        listOf(1.0, 50.0, 500.0, 5.0).forEach(h::record)
        val snap = Metrics.snapshot().filterIsInstance<MetricSnapshot.HistogramValue>().single()
        assertEquals(listOf(2L, 1L, 1L), snap.bucketCounts)
        assertEquals(4, snap.count)
        assertEquals(500.0, snap.max)
        assertFailsWith<IllegalStateException> { Metrics.gauge("bundles.verified") }
    }

    @Test
    fun captureSeesEverythingOnThisThread() {
        installRing { level = Level.Error }
        val records = captureLogs { log.trace("detail"); log.error("bad") }
        assertEquals(listOf("detail", "bad"), records.map { it.message })
        assertEquals(listOf("bad"), Tracemark.ringBuffer!!.snapshot().map { it.message })
    }

    @Test
    fun aThrowingSinkIsCountedNotFatal() {
        val before = Tracemark.sinkErrors
        installRing {
            sink("broken", object : Sink {
                override fun write(record: Record) = throw IllegalStateException("disk full")
            })
        }
        log.info("still fine")
        assertEquals(before + 1, Tracemark.sinkErrors)
        assertNotNull(Tracemark.ringBuffer!!.snapshot().singleOrNull())
    }

    @Test
    fun settingsDescribeThemselves() {
        installRing { rules { "core" at Level.Debug } }
        assertEquals("level=info rules=core=debug sinks=ringBuffer", Tracemark.settings.describe())
    }
}
