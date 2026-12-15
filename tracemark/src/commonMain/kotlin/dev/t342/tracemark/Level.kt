// How important a record is, from Trace (most detail) to Error, plus Off.
package dev.t342.tracemark

/** Severity of a record. A filter set to a level lets that level and everything above it through. */
enum class Level(val label: String, val letter: Char) {
    Trace("TRACE", 'T'),
    Debug("DEBUG", 'D'),
    Info("INFO", 'I'),
    Warn("WARN", 'W'),
    Error("ERROR", 'E'),

    /** As a filter: let nothing through. Never used as the level of a record. */
    Off("OFF", '-');

    companion object {
        /** Parses `trace`, `DEBUG`, `warning`, `off` and so on; null if unknown. */
        fun parse(text: String): Level? = when (text.trim().lowercase()) {
            "trace" -> Trace
            "debug" -> Debug
            "info" -> Info
            "warn", "warning" -> Warn
            "error" -> Error
            "off", "none" -> Off
            else -> null
        }
    }
}
