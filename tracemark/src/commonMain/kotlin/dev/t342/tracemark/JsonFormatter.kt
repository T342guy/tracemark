// Writes records as one JSON object per line, and a small JSON writer shared with the exporters.
package dev.t342.tracemark

/** Renders records as JSON lines with a fixed key order, time always in UTC. */
object JsonFormatter {
    fun format(r: Record): String = buildString {
        append("{\"time\":"); Json.string(this, TimeText.utc(r.epochMillis))
        append(",\"level\":"); Json.string(this, r.level.label)
        append(",\"nickname\":"); Json.string(this, r.nickname)
        if (r.name != r.nickname) { append(",\"name\":"); Json.string(this, r.name) }
        append(",\"message\":"); Json.string(this, r.message)
        if (r.fields.isNotEmpty()) { append(",\"fields\":"); Json.fields(this, r.fields) }
        if (r.spans.isNotEmpty()) {
            append(",\"spans\":[")
            r.spans.forEachIndexed { i, s ->
                if (i > 0) append(',')
                append("{\"name\":"); Json.string(this, s.name)
                if (s.fields.isNotEmpty()) { append(",\"fields\":"); Json.fields(this, s.fields) }
                append('}')
            }
            append(']')
        }
        append(",\"thread\":"); Json.string(this, r.thread)
        r.location?.let { append(",\"location\":"); Json.string(this, it) }
        r.traceId?.let { append(",\"trace_id\":"); Json.string(this, it) }
        r.spanId?.let { append(",\"span_id\":"); Json.string(this, it) }
        r.cause?.let { append(",\"error\":"); Json.string(this, it.stackTraceToString().trimEnd()) }
        append('}')
    }
}

/** Minimal JSON output: strings, numbers, booleans and objects of fields. */
object Json {
    fun string(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    /** Numbers and booleans stay JSON numbers and booleans; everything else becomes a string. */
    fun value(out: StringBuilder, v: Any?) {
        when (v) {
            null -> out.append("null")
            is Boolean -> out.append(v)
            is Int, is Long, is Short, is Byte -> out.append(v)
            is Double -> if (v.isFinite()) out.append(v) else string(out, v.toString())
            is Float -> if (v.isFinite()) out.append(v) else string(out, v.toString())
            else -> string(out, v.toString())
        }
    }

    fun fields(out: StringBuilder, fields: List<Field>) {
        out.append('{')
        fields.forEachIndexed { i, (k, v) ->
            if (i > 0) out.append(',')
            string(out, k)
            out.append(':')
            value(out, v)
        }
        out.append('}')
    }
}
