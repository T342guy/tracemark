// Connection tracking and the status footer, with a hand-moved clock.
package dev.t342.tracemark.server

import dev.t342.tracemark.Level
import dev.t342.tracemark.Outcome
import dev.t342.tracemark.Record
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun record(vararg fields: Pair<String, Any?>) = Record(0, 0, Level.Info, "x", "x", "m", fields.toList(), emptyList(), "?", 0)
private fun recs(n: Int) = List(n) { record() }

class ConnectionTrackerTest {
    private val tracker = ConnectionTracker(defaultTimeoutMillis = 15_000, keepMillis = 60_000)
    private val app = SenderInfo("demo", instanceId = "aaaa1111")
    private fun beat(dropped: Long = 0, goodbye: Boolean = false) =
        app.copy(isHeartbeat = true, intervalMillis = 1_000, dropped = dropped, goodbye = goodbye)

    @Test
    fun firstRequestConnectsAndLaterOnesCount() {
        assertIs<ConnectionEvent.Connected>(tracker.seen(app, "10.0.0.5", records = recs(3), now = 0).single())
        assertTrue(tracker.seen(beat(), "10.0.0.5", records = recs(0), now = 1_000).isEmpty())
        assertTrue(tracker.seen(beat(), "10.0.0.5", records = recs(0), now = 2_000).isEmpty())
        val c = tracker.snapshot().single()
        assertEquals(2, c.heartbeats)
        assertEquals(3, c.records)
        assertEquals(3, c.requests)
        assertEquals(2_000, c.lastSeen)
        assertEquals(ConnectionState.Active, c.state)
    }

    @Test
    fun silenceForThreeIntervalsIsLostThenReconnects() {
        tracker.seen(beat(), "10.0.0.5", recs(0), now = 0)
        assertTrue(tracker.sweep(now = 3_000).isEmpty())
        val lost = assertIs<ConnectionEvent.Lost>(tracker.sweep(now = 3_001).single())
        assertEquals(3_001, lost.silentMillis)
        assertEquals(ConnectionState.Lost, tracker.snapshot().single().state)
        assertTrue(tracker.sweep(now = 4_000).isEmpty(), "lost is reported once")
        assertIs<ConnectionEvent.Reconnected>(tracker.seen(beat(), "10.0.0.5", recs(0), now = 5_000).single())
        assertEquals(ConnectionState.Active, tracker.snapshot().single().state)
    }

    @Test
    fun senderWithoutIntervalUsesTheDefaultTimeout() {
        tracker.seen(SenderInfo("collector"), "10.0.0.9", recs(1), now = 0)
        assertTrue(tracker.sweep(now = 15_000).isEmpty())
        assertIs<ConnectionEvent.Lost>(tracker.sweep(now = 15_001).single())
    }

    @Test
    fun goodbyeDisconnectsAndIsForgottenLater() {
        tracker.seen(beat(), "10.0.0.5", recs(0), now = 0)
        assertIs<ConnectionEvent.Disconnected>(tracker.seen(beat(goodbye = true), "10.0.0.5", recs(0), now = 500).single())
        assertEquals(ConnectionState.Gone, tracker.snapshot().single().state)
        assertTrue(tracker.sweep(now = 30_000).isEmpty(), "gone is never reported as lost")
        tracker.sweep(now = 60_501)
        assertTrue(tracker.snapshot().isEmpty())
    }

    @Test
    fun risingDropCountIsReported() {
        tracker.seen(beat(), "10.0.0.5", recs(0), now = 0)
        val dropping = assertIs<ConnectionEvent.Dropping>(tracker.seen(beat(dropped = 120), "10.0.0.5", recs(0), now = 1_000).single())
        assertEquals(120, dropping.count)
        assertTrue(tracker.seen(beat(dropped = 120), "10.0.0.5", recs(0), now = 2_000).isEmpty())
        assertEquals(30, assertIs<ConnectionEvent.Dropping>(tracker.seen(beat(dropped = 150), "10.0.0.5", recs(0), now = 3_000).single()).count)
    }

    @Test
    fun instancesAndAddressesKeepConnectionsApart() {
        // Two emulators behind adb reverse: same address, different instance ids.
        tracker.seen(app, "127.0.0.1", recs(0), now = 0)
        tracker.seen(app.copy(instanceId = "bbbb2222"), "127.0.0.1", recs(0), now = 0)
        // Foreign senders without an instance id: told apart by address.
        tracker.seen(SenderInfo("collector"), "10.0.0.1", recs(0), now = 0)
        tracker.seen(SenderInfo("collector"), "10.0.0.2", recs(0), now = 0)
        assertEquals(4, tracker.snapshot().size)
    }

    @Test
    fun onlyOneAppAtATime() {
        val other = SenderInfo("other", instanceId = "bbbb2222")
        assertNull(tracker.admit(app, "10.0.0.5", now = 0))
        tracker.seen(beat(), "10.0.0.5", recs(0), now = 0)
        assertNull(tracker.admit(beat(), "10.0.0.5", now = 500), "the connected app keeps sending")
        val refused = tracker.admit(other, "10.0.0.6", now = 1_000)!!
        assertEquals("demo is already connected from 10.0.0.5", refused.reason)
        assertTrue(refused.report)
        assertTrue(!tracker.admit(other, "10.0.0.6", now = 2_000)!!.report, "repeats are not reported")
        // Three missed beats later the first app is lost, and the other one gets in.
        tracker.sweep(now = 3_001)
        assertNull(tracker.admit(other, "10.0.0.6", now = 3_001))
    }

    @Test
    fun goodbyeFreesTheServerAtOnce() {
        tracker.seen(beat(), "10.0.0.5", recs(0), now = 0)
        tracker.seen(beat(goodbye = true), "10.0.0.5", recs(0), now = 100)
        assertNull(tracker.admit(SenderInfo("other", instanceId = "b"), "10.0.0.6", now = 200))
    }

    @Test
    fun onlyServiceRefusesOthers() {
        val strict = ConnectionTracker(onlyService = "demo")
        assertNull(strict.admit(app, "a", now = 0))
        assertEquals("this server only accepts demo", strict.admit(SenderInfo("other"), "a", now = 0)!!.reason)
    }

    @Test
    fun countsOutcomes() {
        tracker.seen(app, "a", listOf(record("outcome" to Outcome.Recovered), record("outcome" to Outcome.Failed), record("outcome" to Outcome.Recovered), record()), now = 0)
        val c = tracker.snapshot().single()
        assertEquals(4, c.records)
        assertEquals(2, c.recovered)
        assertEquals(1, c.failed)
    }

    @Test
    fun activeConnectionsAreListedFirst() {
        tracker.seen(SenderInfo("old"), "a", recs(0), now = 0)
        tracker.seen(SenderInfo("new"), "b", recs(0), now = 20_000)
        tracker.sweep(now = 20_000)
        assertEquals(listOf("new", "old"), tracker.snapshot().map { it.service })
    }
}

class StatusLineTest {
    private fun connection(service: String, state: ConnectionState = ConnectionState.Active, instance: String? = null) = Connection(
        key = instance ?: service, service = service, address = "192.168.1.5", instanceId = instance,
        firstSeen = 0, lastSeen = 8_000, heartbeats = 42, records = 1_234, recovered = 0, failed = 0, requests = 50,
        dropped = 0, failedSends = 0, state = state, stateSince = 8_000,
    )

    @Test
    fun rendersActiveLostAndGone() {
        val line = StatusLine.render(
            listOf(connection("demo"), connection("quitlock", ConnectionState.Lost), connection("tool", ConnectionState.Gone)),
            now = 10_000,
            ansi = false,
        )
        assertEquals("● demo 192.168.1.5 ♥42 · 1.2k rec · 2s ago │ ○ quitlock lost 2s ago │ ○ tool left 2s ago", line)
    }

    @Test
    fun showsOutcomeCounts() {
        val line = StatusLine.render(listOf(connection("demo").copy(recovered = 2, failed = 1)), now = 8_000, ansi = false)
        assertEquals("● demo 192.168.1.5 ♥42 · 1.2k rec ⚠2 ✖1 · just now", line)
    }

    @Test
    fun saysWhenNobodyIsConnected() {
        assertEquals("○ waiting for apps to connect", StatusLine.render(emptyList(), 0, ansi = false))
    }

    @Test
    fun cutsOffAfterThreeAndTellsInstancesApart() {
        val line = StatusLine.render(
            listOf(connection("a", instance = "1111ffff"), connection("a", instance = "2222ffff"), connection("b"), connection("c"), connection("d")),
            now = 8_000,
            ansi = false,
        )
        assertTrue(line.startsWith("● a#1111 "), line)
        assertTrue(line.contains("● a#2222 "), line)
        assertTrue(line.endsWith(" │ +2 more"), line)
        assertTrue(!line.contains("● c"), line)
    }

    @Test
    fun eventLines() {
        assertEquals(
            "+ connected demo from 192.168.1.5 (instance 1111ffff)",
            StatusLine.event(ConnectionEvent.Connected(connection("demo", instance = "1111ffff")), ansi = false),
        )
        assertEquals("- lost demo: nothing received for 15s", StatusLine.event(ConnectionEvent.Lost(connection("demo"), 15_200), ansi = false))
        assertEquals(
            "✖ refused other from 10.0.0.6: demo is already connected from 192.168.1.5",
            StatusLine.event(ConnectionEvent.Refused("other", "10.0.0.6", "demo is already connected from 192.168.1.5", report = true), ansi = false),
        )
    }

    @Test
    fun numbersAndTimes() {
        assertEquals("950", StatusLine.count(950))
        assertEquals("1k", StatusLine.count(1_000))
        assertEquals("1.2k", StatusLine.count(1_234))
        assertEquals("12k", StatusLine.count(12_345))
        assertEquals("123k", StatusLine.count(123_456))
        assertEquals("3.4M", StatusLine.count(3_400_000))
        assertEquals("just now", StatusLine.ago(400))
        assertEquals("59s ago", StatusLine.ago(59_999))
        assertEquals("3m ago", StatusLine.ago(200_000))
    }
}
