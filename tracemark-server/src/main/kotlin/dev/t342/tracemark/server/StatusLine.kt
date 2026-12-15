// Text for connections: the footer that lists connected apps, and the lines printed when
// an app connects, goes quiet or leaves.
package dev.t342.tracemark.server

/** Renders connections as text. Pure functions, so the server and the tests see the same thing. */
object StatusLine {
    private const val RESET = "\u001b[0m"
    private const val DIM = "\u001b[2m"
    private const val BOLD = "\u001b[1m"
    private const val RED = "\u001b[31m"
    private const val GREEN = "\u001b[32m"
    private const val YELLOW = "\u001b[33m"

    /** How many connections the footer names before it says `+N more`. */
    const val MAX_SHOWN = 3

    /**
     * One line, such as `● tracemark-demo 192.168.1.5 ♥42 · 1.2k rec · 2s ago │ ○ quitlock lost 20s ago`.
     * [now] is the current time in epoch milliseconds.
     */
    fun render(connections: List<Connection>, now: Long, ansi: Boolean): String {
        val p = Style(ansi)
        if (connections.isEmpty()) return p.dim("○ waiting for apps to connect")
        // Two copies of one app need telling apart.
        val repeated = connections.groupingBy { it.service }.eachCount().filterValues { it > 1 }.keys
        val shown = connections.take(MAX_SHOWN).map { c ->
            val name = c.service + if (c.service in repeated && c.instanceId != null) "#" + c.instanceId.take(4) else ""
            when (c.state) {
                ConnectionState.Active -> buildString {
                    append(p.style("●", GREEN)).append(' ').append(p.style(name, BOLD)).append(' ').append(p.dim(c.address))
                    append(' ').append(p.style("♥", RED)).append(c.heartbeats)
                    append(p.dim(" · ")).append(count(c.records)).append(" rec")
                    if (c.recovered > 0) append(' ').append(p.style("⚠${count(c.recovered)}", YELLOW))
                    if (c.failed > 0) append(' ').append(p.style("✖${count(c.failed)}", RED))
                    if (c.dropped > 0) append(p.dim(" · ")).append(p.style("${count(c.dropped)} dropped", YELLOW))
                    append(p.dim(" · " + ago(now - c.lastSeen)))
                }
                ConnectionState.Lost -> p.style("○ $name lost ${ago(now - c.lastSeen)}", YELLOW)
                ConnectionState.Gone -> p.dim("○ $name left ${ago(now - c.stateSince)}")
            }
        }
        val more = connections.size - shown.size
        return shown.joinToString(p.dim(" │ ")) + if (more > 0) p.dim(" │ +$more more") else ""
    }

    /** The line printed for [event], such as `+ connected tracemark-demo from 192.168.1.5`. */
    fun event(event: ConnectionEvent, ansi: Boolean): String {
        val p = Style(ansi)
        fun who(c: Connection) = p.style(c.service, BOLD)
        fun instance(c: Connection) = c.instanceId?.let { p.dim(" (instance ${it.take(8)})") } ?: ""
        return when (event) {
            is ConnectionEvent.Connected -> event.connection.let { c -> p.style("+ connected ", GREEN) + who(c) + p.dim(" from ${c.address}") + instance(c) }
            is ConnectionEvent.Reconnected -> event.connection.let { c -> p.style("+ reconnected ", GREEN) + who(c) + p.dim(" from ${c.address}") + instance(c) }
            is ConnectionEvent.Lost -> p.style("- lost ", YELLOW) + who(event.connection) + p.dim(": nothing received for ${seconds(event.silentMillis)}")
            is ConnectionEvent.Disconnected -> event.connection.let { c ->
                p.style("- disconnected ", YELLOW) + who(c) + p.dim(" (exporter closed, ${plural(c.heartbeats, "heartbeat")}, ${plural(c.records, "record")})")
            }
            is ConnectionEvent.Dropping -> p.style("! ", YELLOW) + who(event.connection) + p.style(" dropped ${event.count} records", YELLOW) +
                p.dim(" (its queue was full; ${event.connection.dropped} so far)")
            is ConnectionEvent.Refused -> p.style("✖ refused ", RED) + p.style(event.service, BOLD) + p.dim(" from ${event.address}: ${event.reason}")
        }
    }

    /** `950`, `1.2k`, `12k`, `3.4M`: one decimal only below ten. */
    internal fun count(n: Long): String = when {
        n < 1_000 -> n.toString()
        n < 1_000_000 -> oneDecimal(n, 1_000) + "k"
        else -> oneDecimal(n, 1_000_000) + "M"
    }

    private fun plural(n: Long, word: String) = "${count(n)} $word" + if (n == 1L) "" else "s"

    /** `just now`, `12s ago`, `3m ago`, `2h ago`. */
    internal fun ago(millis: Long): String = when {
        millis < 1_000 -> "just now"
        else -> seconds(millis) + " ago"
    }

    private fun seconds(millis: Long): String {
        val s = (millis / 1_000).coerceAtLeast(0)
        return when {
            s < 60 -> "${s}s"
            s < 3_600 -> "${s / 60}m"
            else -> "${s / 3_600}h"
        }
    }

    private fun oneDecimal(n: Long, unit: Long): String {
        val tenths = n * 10 / unit
        return if (tenths % 10 == 0L || tenths >= 100) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    }

    private class Style(private val on: Boolean) {
        fun style(text: String, code: String) = if (on) code + text + RESET else text
        fun dim(text: String) = style(text, DIM)
    }
}
