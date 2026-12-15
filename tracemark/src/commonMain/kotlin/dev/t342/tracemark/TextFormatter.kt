// Lays out a record as text in the Full, Compact, Pretty or Json format.
package dev.t342.tracemark

/** Turns records into text. Stateless, so one instance is shared by every sink. */
object TextFormatter {
    /** Formats [record] without a trailing newline. [ansi] says whether to add colors. */
    fun format(record: Record, options: FormatOptions, ansi: Boolean): String = when (options.format) {
        Format.Full -> full(record, options, Paint(ansi))
        Format.Compact -> compact(record, options, Paint(ansi))
        Format.Pretty -> pretty(record, options, Paint(ansi))
        Format.Json -> JsonFormatter.format(record)
    }

    private fun full(r: Record, o: FormatOptions, p: Paint): String {
        val parts = ArrayList<String>(6)
        time(r, o.time, compact = false)?.let { parts += p.dim(it) }
        if (o.showLevel) parts += p.style(r.level.label.padStart(5), Ansi.level(r.level))
        badge(r, p)?.let { parts += it }
        thread(r, o)?.let { parts += p.dim(it) }
        if (o.showSpans && r.spans.isNotEmpty()) parts += r.spans.joinToString(p.dim(":")) { span(it, p) }
        nickname(r, o, p)?.let { parts += it }
        if (o.showLocation && r.location != null) parts += p.dim(r.location + ":")
        parts += messageAndFields(r.message, shownFields(r), p)
        return parts.joinToString(" ") + stackTrace(r, p)
    }

    private fun compact(r: Record, o: FormatOptions, p: Paint): String {
        val parts = ArrayList<String>(6)
        time(r, o.time, compact = true)?.let { parts += p.dim(it) }
        if (o.showLevel) parts += p.style(r.level.letter.toString(), Ansi.level(r.level))
        badge(r, p)?.let { parts += it }
        thread(r, o)?.let { parts += p.dim(it) }
        if (o.showSpans && r.spans.isNotEmpty()) parts += r.spans.joinToString(p.dim(":")) { p.bold(it.name) }
        nickname(r, o, p)?.let { parts += it }
        parts += messageAndFields(r.message, shownFields(r), p)
        return parts.joinToString(" ") + stackTrace(r, p)
    }

    private fun pretty(r: Record, o: FormatOptions, p: Paint): String {
        val head = ArrayList<String>(4)
        time(r, o.time, compact = false)?.let { head += p.dim(it) }
        if (o.showLevel) head += p.style(r.level.label.padStart(5), Ansi.level(r.level))
        badge(r, p)?.let { head += it }
        nickname(r, o, p)?.let { head += it }
        head += p.style(r.message, Ansi.level(r.level).takeIf { r.level >= Level.Warn } ?: "")
        val out = StringBuilder(head.joinToString(" "))
        for ((key, value) in shownFields(r)) out.append("\n    ").append(p.style(key, Ansi.ITALIC)).append(": ").append(value(value))
        val where = listOfNotNull(
            r.location?.takeIf { o.showLocation }?.let { "at $it" },
            if (o.showThreads || o.showThreadIds) "on " + (thread(r, o) ?: "") else null,
        )
        if (where.isNotEmpty()) out.append("\n    ").append(p.dim(where.joinToString(" ")))
        if (o.showSpans) {
            for (span in r.spans.asReversed()) {
                out.append("\n    ").append(p.dim("in ")).append(p.bold(span.name))
                if (span.fields.isNotEmpty()) {
                    out.append(p.dim(" with ")).append(span.fields.joinToString(p.dim(", ")) { "${p.style(it.first, Ansi.ITALIC)}: ${value(it.second)}" })
                }
            }
        }
        out.append(stackTrace(r, p))
        return out.append('\n').toString()
    }

    /** `[RECOVERED]` without colors; with them, a colored block with no brackets. */
    private fun badge(r: Record, p: Paint): String? {
        val outcome = r.fields.firstNotNullOfOrNull { it.second as? Outcome } ?: return null
        return if (p.on) p.style(" ${outcome.label} ", Ansi.outcome(outcome)) else "[${outcome.label}]"
    }

    /** The fields printed as `key=value`: an outcome is already shown as the badge. */
    private fun shownFields(r: Record): List<Field> =
        if (r.fields.none { it.second is Outcome }) r.fields else r.fields.filter { it.second !is Outcome }

    private fun time(r: Record, time: Time, compact: Boolean): String? = when (time) {
        Time.Local -> if (compact) TimeText.clock(r.epochMillis, utc = false) else TimeText.local(r.epochMillis)
        Time.Utc -> if (compact) TimeText.clock(r.epochMillis, utc = true) else TimeText.utc(r.epochMillis)
        Time.Uptime -> TimeText.uptime(r.uptimeNanos)
        Time.None -> null
    }

    private fun thread(r: Record, o: FormatOptions): String? = when {
        o.showThreads && o.showThreadIds -> "${r.thread}#${r.threadId}"
        o.showThreads -> r.thread
        o.showThreadIds -> "#${r.threadId}"
        else -> null
    }

    private fun nickname(r: Record, o: FormatOptions, p: Paint): String? {
        if (!o.showNickname) return null
        val text = Names.display(r.nickname, o.nicknames) + ":"
        return p.style(text, Ansi.CYAN) + " ".repeat((o.nicknameWidth + 1 - text.length).coerceAtLeast(0))
    }

    private fun span(s: SpanInfo, p: Paint): String {
        if (s.fields.isEmpty()) return p.bold(s.name)
        return p.bold(s.name) + p.dim("{") + s.fields.joinToString(" ") { "${p.style(it.first, Ansi.ITALIC)}${p.dim("=")}${value(it.second)}" } + p.dim("}")
    }

    private fun messageAndFields(message: String, fields: List<Field>, p: Paint): String {
        if (fields.isEmpty()) return message
        val rendered = fields.joinToString(" ") { "${p.style(it.first, Ansi.DIM + Ansi.ITALIC)}${p.dim("=")}${value(it.second)}" }
        return if (message.isEmpty()) rendered else "$message $rendered"
    }

    private fun stackTrace(r: Record, p: Paint): String {
        val cause = r.cause ?: return ""
        val lines = cause.stackTraceToString().trimEnd().lines()
        return lines.joinToString("") { "\n    " + p.style(it, Ansi.DIM + Ansi.RED) }
    }

    /** A field value as text: quoted only when it would otherwise be hard to read back. */
    fun value(v: Any?): String {
        val text = v.toString()
        val needsQuotes = text.isEmpty() || text.any { it.isWhitespace() || it == '"' || it == '=' || it == '\\' }
        if (!needsQuotes) return text
        val escaped = StringBuilder(text.length + 2).append('"')
        for (c in text) {
            when (c) {
                '"' -> escaped.append("\\\"")
                '\\' -> escaped.append("\\\\")
                '\n' -> escaped.append("\\n")
                '\r' -> escaped.append("\\r")
                '\t' -> escaped.append("\\t")
                else -> escaped.append(c)
            }
        }
        return escaped.append('"').toString()
    }
}
