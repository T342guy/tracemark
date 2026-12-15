// Rate-limited logging for code that runs often: log.atMostEvery(5.seconds, "queue")?.warn(..)
// and log.once("legacy-api")?.warn(..).
package dev.t342.tracemark

import kotlin.time.Duration

/**
 * This logger at most once per [interval] for [key], otherwise null, so a hot loop can write
 * `log.atMostEvery(5.seconds, "queue full")?.warn("queue full", "depth" to n)`.
 * When records were skipped, the logger returned next adds `suppressed=N` to its records.
 * Keys are per logger name; use fixed keys, since each one is remembered until [resetRateLimits].
 */
fun Logger.atMostEvery(interval: Duration, key: String): Logger? {
    val suppressed = RateLimits.pass(name + '\u0000' + key, interval.inWholeNanoseconds) ?: return null
    return if (suppressed == 0L) this else withFields("suppressed" to suppressed)
}

/** This logger the first time it is called for [key], then null: `log.once("legacy-api")?.warn("legacy API used")`. */
fun Logger.once(key: String): Logger? =
    if (RateLimits.pass(name + "\u0000once\u0000" + key, Long.MAX_VALUE) != null) this else null

/** Forgets every [atMostEvery] and [once] key, so each logs again. For tests. */
fun resetRateLimits() = RateLimits.clear()

internal object RateLimits {
    private class Gate(var lastNanos: Long, var suppressed: Long)

    private val lock = Lock()
    private val gates = HashMap<String, Gate>()

    /** The number of calls skipped since the last pass, or null if this call is skipped. */
    fun pass(key: String, intervalNanos: Long): Long? = lock.withLock {
        val now = monotonicNanos()
        val gate = gates[key]
        when {
            gate == null -> {
                gates[key] = Gate(now, 0)
                0L
            }
            now - gate.lastNanos < intervalNanos -> {
                gate.suppressed++
                null
            }
            else -> gate.suppressed.also {
                gate.lastNanos = now
                gate.suppressed = 0
            }
        }
    }

    fun clear() = lock.withLock { gates.clear() }
}
