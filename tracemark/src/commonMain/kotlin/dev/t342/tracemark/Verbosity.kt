// Turns command-line style verbosity (-v, -vv, -q) into a Level, as tools built on tracing do.
package dev.t342.tracemark

/** Maps counts of `-v` and `-q` flags to a [Level]. */
object Verbosity {
    private val ladder = listOf(Level.Off, Level.Error, Level.Warn, Level.Info, Level.Debug, Level.Trace)

    /**
     * Each `-v` makes output one step more detailed and each `-q` one step quieter, starting from [base].
     * With the default base: `-v` is Debug, `-vv` Trace, `-q` Warn, `-qq` Error, `-qqq` Off.
     */
    fun fromFlags(verbose: Int = 0, quiet: Int = 0, base: Level = Level.Info): Level {
        val start = ladder.indexOf(base).coerceAtLeast(0)
        return ladder[(start + verbose - quiet).coerceIn(0, ladder.lastIndex)]
    }
}
