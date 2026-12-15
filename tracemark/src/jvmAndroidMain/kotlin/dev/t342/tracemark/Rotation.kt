// When a log file is closed and a new one started.
package dev.t342.tracemark

/** When to start a new log file. Combine with `or`: `Rotation.Daily or Rotation.Size(5.megabytes)`. */
sealed interface Rotation {
    data object Never : Rotation
    data object Hourly : Rotation
    data object Daily : Rotation

    /** When the file would grow past [bytes]. */
    data class Size(val bytes: Long) : Rotation

    /** Whichever comes first. */
    data class AnyOf(val rules: List<Rotation>) : Rotation

    infix fun or(other: Rotation): Rotation = AnyOf(flatten() + other.flatten())

    fun flatten(): List<Rotation> = if (this is AnyOf) rules.flatMap { it.flatten() } else listOf(this)
}

val Int.kilobytes: Long get() = this * 1_024L
val Int.megabytes: Long get() = this * 1_024L * 1_024L
