// Formats times, durations and plain numbers without platform APIs.
package dev.t342.tracemark

internal object TimeText {
    private class Civil(val year: Long, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int, val millis: Int)

    /** Splits an epoch time (already shifted to the wanted zone) into calendar parts. */
    private fun civil(epochMillis: Long): Civil {
        val days = floorDiv(epochMillis, 86_400_000L)
        val msOfDay = (epochMillis - days * 86_400_000L).toInt()
        // Howard Hinnant's days-to-civil algorithm.
        val z = days + 719_468
        val era = floorDiv(z, 146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val year = yoe + era * 400 + if (month <= 2) 1 else 0
        return Civil(year, month, day, msOfDay / 3_600_000, msOfDay / 60_000 % 60, msOfDay / 1_000 % 60, msOfDay % 1_000)
    }

    private fun floorDiv(a: Long, b: Long): Long {
        val q = a / b
        return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q
    }

    private fun Civil.date() = "${pad(year, 4)}-${pad(month, 2)}-${pad(day, 2)}"
    private fun Civil.clock() = "${pad(hour, 2)}:${pad(minute, 2)}:${pad(second, 2)}.${pad(millis, 3)}"

    /** `2026-12-14 17:20:31.412` in local time. */
    fun local(epochMillis: Long): String = civil(epochMillis + utcOffsetMillis(epochMillis)).let { "${it.date()} ${it.clock()}" }

    /** `2026-12-14T17:20:31.412Z`. */
    fun utc(epochMillis: Long): String = civil(epochMillis).let { "${it.date()}T${it.clock()}Z" }

    /** `17:20:31.412`, local or UTC. */
    fun clock(epochMillis: Long, utc: Boolean): String =
        civil(if (utc) epochMillis else epochMillis + utcOffsetMillis(epochMillis)).clock()

    /** `2026-12-14`, local. */
    fun localDate(epochMillis: Long): String = civil(epochMillis + utcOffsetMillis(epochMillis)).date()

    /** `2026-12-14T17`, local: the key of an hourly period. */
    fun localHour(epochMillis: Long): String = civil(epochMillis + utcOffsetMillis(epochMillis)).let { "${it.date()}T${pad(it.hour, 2)}" }

    /** `2026-12-14T17-20-31`, local, safe in file names on every system. */
    fun fileStamp(epochMillis: Long): String = civil(epochMillis + utcOffsetMillis(epochMillis))
        .let { "${it.date()}T${pad(it.hour, 2)}-${pad(it.minute, 2)}-${pad(it.second, 2)}" }

    /** `   12.345s`: seconds since start, right-aligned. */
    fun uptime(nanos: Long): String {
        val millis = nanos / 1_000_000
        return "${millis / 1_000}.${pad(millis % 1_000, 3)}s".padStart(10)
    }

    /** Human duration: `512ns`, `3.2µs`, `8.1ms`, `1.25s`, `2m05s`. */
    fun duration(nanos: Long): String = when {
        nanos < 1_000 -> "${nanos}ns"
        nanos < 1_000_000 -> oneDecimal(nanos, 1_000) + "µs"
        nanos < 1_000_000_000 -> oneDecimal(nanos, 1_000_000) + "ms"
        nanos < 60_000_000_000 -> twoDecimals(nanos, 1_000_000_000) + "s"
        else -> {
            val seconds = nanos / 1_000_000_000
            "${seconds / 60}m${pad(seconds % 60, 2)}s"
        }
    }

    private fun oneDecimal(value: Long, unit: Long): String {
        val tenths = value * 10 / unit
        return "${tenths / 10}.${tenths % 10}"
    }

    private fun twoDecimals(value: Long, unit: Long): String {
        val hundredths = value * 100 / unit
        return "${hundredths / 100}.${pad(hundredths % 100, 2)}"
    }

    fun pad(value: Number, width: Int): String = value.toString().padStart(width, '0')
}

/** A span's run time. Shown as `8.1ms`; [nanos] holds the exact value. */
class Elapsed(val nanos: Long) {
    override fun toString(): String = TimeText.duration(nanos)
    override fun equals(other: Any?): Boolean = other is Elapsed && other.nanos == nanos
    override fun hashCode(): Int = nanos.hashCode()
}
