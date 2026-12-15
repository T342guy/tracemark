// Spans across suspensions, thread switches and cancellation.
package dev.t342.tracemark.coroutines

import dev.t342.tracemark.Level
import dev.t342.tracemark.Outcome
import dev.t342.tracemark.Preset
import dev.t342.tracemark.Record
import dev.t342.tracemark.RingBufferSink
import dev.t342.tracemark.Span
import dev.t342.tracemark.Tracemark
import dev.t342.tracemark.logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class SpanContextTest {
    private val log = logger("core.Sync")

    private fun install(): RingBufferSink {
        Tracemark.install(Preset.Bare) {
            level = Level.Debug
            ringBuffer(100)
        }
        return Tracemark.ringBuffer!!
    }

    private fun RingBufferSink.message(text: String): Record = snapshot().single { it.message == text }

    @AfterTest
    fun stop() = Tracemark.shutdown()

    @Test
    fun spanFollowsTheCoroutineAcrossThreads() {
        val ring = install()
        val threads = mutableSetOf<String>()
        runBlocking {
            log.withSpan("sync", "id" to 1) {
                threads += Thread.currentThread().name
                withContext(Dispatchers.IO) {
                    threads += Thread.currentThread().name
                    log.info("on io")
                }
                delay(5)
                log.info("back")
            }
        }
        assertEquals(2, threads.size, "the test needs a thread switch: $threads")
        assertEquals(listOf("sync"), ring.message("on io").spans.map { it.name })
        assertEquals(listOf("sync"), ring.message("back").spans.map { it.name })
        assertEquals(1, ring.message("close").spans.single().fields.toMap()["id"])
        assertNull(Span.current(), "nothing is left current on the calling thread")
    }

    @Test
    fun aSuspendedSpanDoesNotLeakIntoOtherCoroutines() {
        val ring = install()
        runBlocking {
            // runBlocking's event loop is one thread, so both coroutines take turns on it.
            val inside = CompletableDeferred<Unit>()
            launch { log.withSpan("a") { inside.complete(Unit); delay(30); log.info("in a") } }
            launch { inside.await(); log.info("in b") }
        }
        assertEquals(listOf("a"), ring.message("in a").spans.map { it.name })
        assertEquals(emptyList<String>(), ring.message("in b").spans.map { it.name })
    }

    @Test
    fun childCoroutinesSitInsideTheSpan() {
        val ring = install()
        runBlocking {
            log.withSpan("parent") {
                launch(Dispatchers.Default) { log.info("child") }.join()
            }
        }
        assertEquals(listOf("parent"), ring.message("child").spans.map { it.name })
    }

    @Test
    fun currentSpanContextCarriesABlockingSpan() {
        val ring = install()
        log.span("outer") {
            runBlocking(Dispatchers.Default + currentSpanContext()) { log.info("carried") }
            runBlocking(Dispatchers.Default) { log.info("not carried") }
        }
        assertEquals(listOf("outer"), ring.message("carried").spans.map { it.name })
        assertEquals(emptyList<String>(), ring.message("not carried").spans.map { it.name })
    }

    @Test
    fun withAttemptRetriesWithDelayThenRecovers() {
        val ring = install()
        var calls = 0
        val value = runBlocking {
            log.withAttempt("fetch", retries = 1, backoff = 10.milliseconds, recover = { delay(1); "cached" }) {
                calls++
                error("offline")
            }
        }
        assertEquals("cached", value)
        assertEquals(2, calls)
        assertEquals(1, ring.snapshot().count { it.message == "retry" })
        val close = ring.message("close")
        assertEquals(Outcome.Recovered, close.field("outcome"))
        assertEquals(Level.Warn, close.level)
    }

    @Test
    fun withAttemptFailsAndRethrows() {
        val ring = install()
        assertFailsWith<IllegalStateException> { runBlocking { log.withAttempt<Unit>("push") { error("boom") } } }
        assertEquals(Outcome.Failed, ring.message("close").field("outcome"))
    }

    @Test
    fun cancellationIsNeitherFailureNorRecovery() {
        val ring = install()
        var recovered = false
        runBlocking {
            val job = launch { log.withAttempt("wait", recover = { recovered = true }) { delay(10_000) } }
            delay(20)
            job.cancelAndJoin()
            val span = launch { log.withSpan("plain") { delay(10_000) } }
            delay(20)
            span.cancelAndJoin()
        }
        assertFalse(recovered)
        val closes = ring.snapshot().filter { it.message == "close" }
        assertEquals(listOf(null, null), closes.map { it.field("outcome") })
        assertEquals(listOf(Level.Info, Level.Info), closes.map { it.level })
    }
}
