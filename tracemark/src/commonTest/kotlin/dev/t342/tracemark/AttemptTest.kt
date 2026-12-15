// attempt { }: outcomes, levels, retries, filtering and badges.
package dev.t342.tracemark

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AttemptTest {
    private val log = logger("core.Config")

    private fun install(block: TracemarkSettings.() -> Unit = {}): RingBufferSink {
        Tracemark.install(Preset.Bare) {
            level = Level.Info
            ringBuffer(100)
            block()
        }
        return Tracemark.ringBuffer!!
    }

    private fun RingBufferSink.lastClose(): Record = snapshot().last { it.message == "close" }

    @Test
    fun okReportsAtTheSpanLevel() {
        val ring = install()
        assertEquals(7, log.attempt("load") { 7 })
        val close = ring.lastClose()
        assertEquals(Level.Info, close.level)
        assertEquals(Outcome.Ok, close.field("outcome"))
    }

    @Test
    fun recoveredReturnsTheFallbackAtWarn() {
        val ring = install()
        val value = log.attempt("load", "path" to "/x", recover = { -1 }) { error("no such file") }
        assertEquals(-1, value)
        val close = ring.lastClose()
        assertEquals(Level.Warn, close.level)
        assertEquals(Outcome.Recovered, close.field("outcome"))
        assertEquals("IllegalStateException: no such file", close.field("error"))
        assertEquals("load", close.spans.single().name)
    }

    @Test
    fun failedRethrowsAtError() {
        val ring = install()
        val e = assertFailsWith<IllegalStateException> { log.attempt<Unit>("apply") { error("boom") } }
        assertEquals("boom", e.message)
        val close = ring.lastClose()
        assertEquals(Level.Error, close.level)
        assertEquals(Outcome.Failed, close.field("outcome"))
    }

    @Test
    fun recoverThatThrowsFailsAndKeepsTheFirstError() {
        install()
        val first = IllegalStateException("first")
        val second = assertFailsWith<IllegalArgumentException> {
            log.attempt("load", recover = { throw IllegalArgumentException("second") }) { throw first }
        }
        assertSame(first, second.suppressedExceptions.single())
        assertEquals(Outcome.Failed, Tracemark.ringBuffer!!.lastClose().field("outcome"))
    }

    @Test
    fun levelsComeFromSettingsAndCalls() {
        val ring = install { recoveredLevel = OutcomeLevel.Info; failedLevel = OutcomeLevel.Warn }
        log.attempt("a", recover = { 0 }) { error("x") }
        assertEquals(Level.Info, ring.lastClose().level)
        runCatching { log.attempt<Unit>("b") { error("x") } }
        assertEquals(Level.Warn, ring.lastClose().level)
        log.attempt("c", recoveredLevel = OutcomeLevel.Error, recover = { 0 }) { error("x") }
        assertEquals(Level.Error, ring.lastClose().level)
        Tracemark.update { recoveredLevel = OutcomeLevel.Warn }
        log.attempt("d", recover = { 0 }) { error("x") }
        assertEquals(Level.Warn, ring.lastClose().level)
    }

    @Test
    fun retriesBeforeRecovering() {
        val ring = install { level = Level.Debug }
        var calls = 0
        val value = log.attempt("connect", retries = 2, recover = { -1 }) { calls++; if (calls < 3) error("refused") else calls }
        assertEquals(3, value)
        assertEquals(2, ring.snapshot().count { it.message == "retry" })
        val close = ring.lastClose()
        assertEquals(Outcome.Ok, close.field("outcome"))
        assertEquals(3, close.spans.single().fields.toMap()["attempts"])
    }

    @Test
    fun manualRecoveryInsideTheBlock() {
        val ring = install()
        log.attempt("sync") { span ->
            try {
                error("offline")
            } catch (e: IllegalStateException) {
                span.recovered(e, "via" to "queue")
            }
        }
        val close = ring.lastClose()
        assertEquals(Outcome.Recovered, close.field("outcome"))
        assertEquals("queue", close.field("via"))
    }

    @Test
    fun outcomesShowEvenWhenTheSpanLevelAndSpanEventsAreOff() {
        val ring = install { level = Level.Warn; spanEvents = SpanEvents.None }
        log.attempt("quiet") { 1 }
        assertTrue(ring.snapshot().isEmpty())
        log.attempt("loud", recover = { 0 }) { error("x") }
        assertEquals(Outcome.Recovered, ring.snapshot().single().field("outcome"))
    }

    @Test
    fun recoverRunsEvenWhenNothingIsLogged() {
        install { level = Level.Off }
        assertEquals(-1, log.attempt("load", recover = { -1 }) { error("x") })
    }

    @Test
    fun cancellationIsPassedOnWithNoOutcome() {
        val ring = install()
        var recovered = false
        assertFailsWith<CancellationException> {
            log.attempt("job", recover = { recovered = true }) { throw CancellationException("stop") }
        }
        assertEquals(false, recovered)
        assertNull(ring.lastClose().field("outcome"))
    }

    @Test
    fun badges() {
        val ring = install()
        log.attempt("load", recover = { 0 }) { error("x") }
        val plain = TextFormatter.format(ring.lastClose(), FormatOptions(time = Time.None), ansi = false)
        assertTrue(plain.startsWith(" WARN [RECOVERED] load core.Config: close elapsed="), plain)
        assertTrue(!plain.contains("outcome="), plain)
        val colored = TextFormatter.format(ring.lastClose(), FormatOptions(time = Time.None), ansi = true)
        assertTrue(colored.contains("\u001b[30m\u001b[43m RECOVERED \u001b[0m"), colored)
        assertTrue(JsonFormatter.format(ring.lastClose()).contains("\"outcome\":\"recovered\""))
    }

    @Test
    fun plainSpansAreUnchanged() {
        val ring = install()
        runCatching { log.span("plain") { error("x") } }
        val close = ring.lastClose()
        assertEquals(Level.Error, close.level)
        assertNull(close.field("outcome"))
    }
}
