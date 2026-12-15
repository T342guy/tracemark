// Display options shared by every sink that writes text: console, files and the log server.
package dev.t342.tracemark

/** Line layout, after tracing-subscriber's formats. */
enum class Format {
    /** `2026-12-14 17:20:31.412  INFO connect{port=4318} core.Session: message key=value` */
    Full,

    /** `17:20:31.412 I connect core.Session: message key=value` */
    Compact,

    /** Multi-line: the message first, then one line per field, location and span. */
    Pretty,

    /** One JSON object per line, for tools such as jq. */
    Json,
}

/** Whether to use ANSI colors. Auto turns them on only for a terminal and never when `NO_COLOR` is set. */
enum class Colors { Auto, Always, Never }

/** Which clock a line shows. */
enum class Time {
    /** Local date and time: `2026-12-14 17:20:31.412`. */
    Local,

    /** UTC: `2026-12-14T17:20:31.412Z`. */
    Utc,

    /** Seconds since Tracemark started: `   12.345s`. */
    Uptime,

    /** No time at all, for outputs that add their own (systemd, Logcat). */
    None,
}

/** Which span events produce records of their own. */
enum class SpanEvents {
    /** No records for span lifecycles. */
    None,

    /** A `close` record when a span ends, with `elapsed=`. The default. */
    Close,

    /** A `new` record when a span starts as well as the `close` record. */
    All,
}

/** Everything a text formatter needs to lay out a record. */
data class FormatOptions(
    val format: Format = Format.Full,
    val colors: Colors = Colors.Auto,
    val time: Time = Time.Local,
    val showLevel: Boolean = true,
    val showNickname: Boolean = true,
    val showSpans: Boolean = true,
    val showThreads: Boolean = false,
    val showThreadIds: Boolean = false,
    val showLocation: Boolean = false,
    val nicknames: Nicknames = Nicknames.Full,
    /** Pads nicknames to this width so messages line up. 0 means no padding. */
    val nicknameWidth: Int = 0,
)
