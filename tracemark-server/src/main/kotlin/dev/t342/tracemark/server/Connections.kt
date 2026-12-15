// Keeps track of which app is sending to the server. OTLP/HTTP has no lasting connection,
// so an app counts as connected while its requests or heartbeats keep arriving. Only one
// app is connected at a time: others are refused until it leaves or goes quiet.
package dev.t342.tracemark.server

import dev.t342.tracemark.Outcome
import dev.t342.tracemark.Record

/** Where a [Connection] stands. */
enum class ConnectionState {
    /** Requests or heartbeats are arriving. */
    Active,

    /** Nothing arrived for about three heartbeat intervals. */
    Lost,

    /** The app said goodbye when its exporter closed. */
    Gone,
}

/** One sending app, as last seen. Immutable: the tracker hands out copies. */
data class Connection(
    /** `service.instance.id`, or `service@address` for senders that do not send one. */
    val key: String,
    val service: String,
    val address: String,
    val instanceId: String?,
    val firstSeen: Long,
    val lastSeen: Long,
    val heartbeats: Long,
    /** Log records received; spans and metrics are not counted. */
    val records: Long,
    /** Records reporting an attempt that recovered. */
    val recovered: Long,
    /** Records reporting an attempt that failed. */
    val failed: Long,
    val requests: Long,
    /** Records the app's exporter dropped because its queue was full, as of its last heartbeat. */
    val dropped: Long,
    /** Requests the app's exporter could not send, as of its last heartbeat. */
    val failedSends: Long,
    val state: ConnectionState,
    /** When [state] last changed. */
    val stateSince: Long,
)

/** Something worth printing about a connection. */
sealed class ConnectionEvent {
    class Connected(val connection: Connection) : ConnectionEvent()
    class Reconnected(val connection: Connection) : ConnectionEvent()

    /** Nothing arrived for [silentMillis]. */
    class Lost(val connection: Connection, val silentMillis: Long) : ConnectionEvent()
    class Disconnected(val connection: Connection) : ConnectionEvent()

    /** The app dropped [count] more records since the last report. */
    class Dropping(val connection: Connection, val count: Long) : ConnectionEvent()

    /**
     * A request from [service] at [address] was turned away, for [reason]. Refusals repeat with every
     * request, so only the first one a minute per sender has [report] set, to keep the output readable.
     */
    class Refused(val service: String, val address: String, val reason: String, val report: Boolean) : ConnectionEvent()
}

/**
 * Turns the requests an app sends into connections and events. The caller passes the time,
 * so tests need no real clock. Safe to call from several threads.
 */
class ConnectionTracker(
    /** How long a sender that never said its heartbeat interval may stay silent. */
    private val defaultTimeoutMillis: Long = 15_000,
    /** How long a lost or gone connection stays listed, and how often a refusal is reported. */
    private val keepMillis: Long = 60_000,
    /** When set, only apps with this `service.name` may connect. */
    private val onlyService: String? = null,
) {
    private class Entry(val key: String, val service: String, val instanceId: String?, val firstSeen: Long) {
        var address = ""
        var lastSeen = firstSeen
        var heartbeats = 0L
        var records = 0L
        var recovered = 0L
        var failed = 0L
        var requests = 0L
        var dropped = 0L
        var failedSends = 0L
        var intervalMillis: Long? = null
        var state = ConnectionState.Active
        var stateSince = firstSeen

        fun view() = Connection(key, service, address, instanceId, firstSeen, lastSeen, heartbeats, records, recovered, failed, requests, dropped, failedSends, state, stateSince)
    }

    private val entries = LinkedHashMap<String, Entry>()
    private val refusalReported = HashMap<String, Long>()

    /**
     * Null if [sender] may send now. Otherwise the refusal: another app is connected (sending, or
     * heartbeating, within its timeout), or [onlyService] names a different app.
     */
    internal fun admit(sender: SenderInfo, address: String, now: Long): ConnectionEvent.Refused? = synchronized(this) {
        val key = keyOf(sender, address)
        val reason = when {
            onlyService != null && sender.service != onlyService -> "this server only accepts $onlyService"
            else -> entries.values.firstOrNull { it.state == ConnectionState.Active && it.key != key }
                ?.let { "${it.service} is already connected from ${it.address}" }
        } ?: return null
        val last = refusalReported[key]
        val report = last == null || now - last >= keepMillis
        if (report) refusalReported[key] = now
        ConnectionEvent.Refused(sender.service, address, reason, report)
    }

    /** Records one resource of one request from [address], with the log [records] it carried. */
    internal fun seen(sender: SenderInfo, address: String, records: List<Record>, now: Long): List<ConnectionEvent> = synchronized(this) {
        val key = keyOf(sender, address)
        val existing = entries[key]
        val entry = existing ?: Entry(key, sender.service, sender.instanceId, now).also { entries[key] = it }
        val wasActive = existing?.state == ConnectionState.Active
        entry.address = address
        entry.lastSeen = now
        entry.requests++
        entry.records += records.size
        for (record in records) {
            when (record.fields.firstNotNullOfOrNull { it.second as? Outcome }) {
                Outcome.Recovered -> entry.recovered++
                Outcome.Failed -> entry.failed++
                else -> Unit
            }
        }
        if (sender.isHeartbeat) entry.heartbeats++
        sender.intervalMillis?.let { entry.intervalMillis = it }
        val newlyDropped = sender.dropped - entry.dropped
        if (sender.isHeartbeat) {
            // Only heartbeats carry the counts; data requests leave them as they were.
            entry.dropped = maxOf(entry.dropped, sender.dropped)
            entry.failedSends = maxOf(entry.failedSends, sender.failedSends)
        }
        if (!wasActive) entry.setState(ConnectionState.Active, now)
        if (sender.goodbye) entry.setState(ConnectionState.Gone, now)
        buildList {
            when {
                existing == null -> add(ConnectionEvent.Connected(entry.view()))
                !wasActive -> add(ConnectionEvent.Reconnected(entry.view()))
            }
            if (sender.isHeartbeat && newlyDropped > 0) add(ConnectionEvent.Dropping(entry.view(), newlyDropped))
            if (sender.goodbye) add(ConnectionEvent.Disconnected(entry.view()))
        }
    }

    /** Marks silent connections lost and forgets old ones. Call about once a second. */
    fun sweep(now: Long): List<ConnectionEvent> = synchronized(this) {
        val events = ArrayList<ConnectionEvent>()
        val it = entries.values.iterator()
        while (it.hasNext()) {
            val e = it.next()
            when {
                e.state == ConnectionState.Active && now - e.lastSeen > timeout(e) -> {
                    e.setState(ConnectionState.Lost, now)
                    events += ConnectionEvent.Lost(e.view(), now - e.lastSeen)
                }
                e.state != ConnectionState.Active && now - e.stateSince > keepMillis -> it.remove()
            }
        }
        refusalReported.values.removeAll { now - it >= keepMillis }
        events
    }

    /** Every listed connection, active ones first, each group oldest first. */
    fun snapshot(): List<Connection> = synchronized(this) {
        entries.values.map { it.view() }.sortedWith(compareBy({ it.state != ConnectionState.Active }, { it.firstSeen }))
    }

    private fun keyOf(sender: SenderInfo, address: String) = sender.instanceId ?: "${sender.service}@$address"

    // Three missed beats, so one slow or failed request does not count as lost.
    private fun timeout(e: Entry): Long = e.intervalMillis?.let { it * 3 } ?: defaultTimeoutMillis

    private fun Entry.setState(next: ConnectionState, now: Long) {
        if (state == next) return
        state = next
        stateSince = now
    }
}
