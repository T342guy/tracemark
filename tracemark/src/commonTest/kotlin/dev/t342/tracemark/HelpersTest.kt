// Developer helpers: bound fields, rate limits, test assertions and Span.makeCurrent.
package dev.t342.tracemark

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

class HelpersTest {
    private val log = logger("core.Session")

    @AfterTest
    fun cleanUp() = resetRateLimits()

    @Test
    fun boundFieldsFollowTheRecordsOwn() {
        val user = log.withFields("user" to 7).withFields("session" to "a1")
        val r = captureLogs { user.info("opened", "port" to 1) }.single()
        assertEquals(listOf("port" to 1, "user" to 7, "session" to "a1"), r.fields)
        assertEquals("core.Session", r.nickname)
        assertTrue(captureLogs { log.info("plain") }.single().fields.isEmpty(), "the base logger is unchanged")
    }

    @Test
    fun atMostEveryCountsWhatItSkipped() {
        val records = captureLogs {
            repeat(5) { log.atMostEvery(1.hours, "queue")?.warn("queue full") }
            log.atMostEvery(1.hours, "other")?.warn("other key")
        }
        assertEquals(listOf("queue full", "other key"), records.map { it.message })
        resetRateLimits()
        assertNotNull(log.atMostEvery(1.hours, "queue"))
    }

    @Test
    fun atMostEveryReportsSuppressedOnTheNextPass() {
        repeat(4) { log.atMostEvery(Duration.ZERO, "tick") }
        assertSame(log, log.atMostEvery(Duration.ZERO, "tick"), "nothing skipped with a zero interval")
        assertNotNull(log.atMostEvery(1.hours, "slow"))
        repeat(3) { assertNull(log.atMostEvery(1.hours, "slow")) }
        // Same key with a zero interval: passes, and reports the three skips.
        val r = captureLogs { log.atMostEvery(Duration.ZERO, "slow")?.warn("again") }.single()
        assertEquals(3L, r.field("suppressed"))
    }

    @Test
    fun onceIsOnceUntilReset() {
        assertSame(log, log.once("legacy"))
        assertNull(log.once("legacy"))
        assertNotNull(logger("other").once("legacy"), "keys are per logger name")
        resetRateLimits()
        assertNotNull(log.once("legacy"))
    }

    @Test
    fun assertLoggedFindsAndExplains() {
        val records = captureLogs {
            log.info("verified bundle", "id" to 42)
            log.warn("signature did not match", "id" to 4)
        }
        assertEquals(4, records.assertLogged(Level.Warn, "signature", "id" to 4).field("id"))
        records.assertLogged(message = "verified")
        records.assertNotLogged(Level.Error)
        val e = assertFailsWith<AssertionError> { records.assertLogged(Level.Warn, "signature", "id" to 5) }
        assertTrue(e.message!!.contains("at WARN containing \"signature\" with id=5"), e.message)
        assertTrue(e.message!!.contains("WARN core.Session: signature did not match id=4"), e.message)
        assertFailsWith<AssertionError> { records.assertNotLogged(message = "verified") }
    }

    @Test
    fun makeCurrentSwapsAndRestores() {
        Tracemark.install(Preset.Bare) { ringBuffer(10) }
        val span = log.startSpan("outer")
        val old = Span.makeCurrent(null)
        assertSame(span, old)
        assertNull(Span.current())
        assertNull(Span.makeCurrent(span))
        assertSame(span, Span.current())
        span.close()
        assertNull(Span.current())
    }
}
