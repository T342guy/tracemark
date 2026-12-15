// The Android console: records go to Logcat, tagged with their nickname.
package dev.t342.tracemark

import android.util.Log

/**
 * Writes to Logcat. The tag is the nickname; the message is the compact line without the time
 * and level, which Logcat shows itself: `connect:verify verified bundle id=42`.
 */
internal class LogcatSink(options: FormatOptions) : Sink {
    private val style = options.nicknames
    private val lineOptions = options.copy(
        format = Format.Compact, time = Time.None, showLevel = false, showNickname = false, colors = Colors.Never,
    )

    override fun write(record: Record) {
        val tag = Names.display(record.nickname, style)
        val text = TextFormatter.format(record, lineOptions, ansi = false)
        // Logcat cuts entries at about 4 KB; split long ones rather than lose the end.
        text.chunked(MAX_ENTRY).forEach { Log.println(priority(record.level), tag, it) }
    }

    private fun priority(level: Level) = when (level) {
        Level.Trace -> Log.VERBOSE
        Level.Debug -> Log.DEBUG
        Level.Info -> Log.INFO
        Level.Warn -> Log.WARN
        Level.Error, Level.Off -> Log.ERROR
    }

    private companion object {
        const val MAX_ENTRY = 4_000
    }
}
