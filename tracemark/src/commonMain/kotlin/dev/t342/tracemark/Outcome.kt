// How an attempt ended (OK, RECOVERED or FAILED), and the levels a developer may give
// the last two.
package dev.t342.tracemark

/**
 * How an [attempt] ended. A record carries it as the field `outcome`, and formatters show it
 * as a badge: ` RECOVERED ` in yellow, ` FAILED ` in red.
 */
enum class Outcome(val label: String) {
    /** The work returned normally. */
    Ok("OK"),

    /** The work threw, and a fallback took its place. */
    Recovered("RECOVERED"),

    /** The work threw and nothing recovered it; the exception went on to the caller. */
    Failed("FAILED");

    /** Lowercase, as JSON and OTLP write it: `recovered`. */
    override fun toString(): String = label.lowercase()

    companion object {
        /** Parses `ok`, `RECOVERED`, `failed` and so on; null if unknown. */
        fun parse(text: String): Outcome? = entries.firstOrNull { it.label.equals(text.trim(), ignoreCase = true) }
    }
}

/**
 * A level a recovery or failure may be logged at. Trace and Debug are left out on purpose: a
 * filter set for everyday detail should never hide that something went wrong.
 */
enum class OutcomeLevel(val level: Level) {
    Info(Level.Info),
    Warn(Level.Warn),
    Error(Level.Error),
}

/** The levels one attempt reports its outcome at. */
internal class AttemptLevels(val recovered: OutcomeLevel, val failed: OutcomeLevel)
