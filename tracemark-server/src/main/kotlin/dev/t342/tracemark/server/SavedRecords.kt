// Reads JSON lines written by --save (or by an app's JSON file sink) back into records,
// so `tracemark-server view` can print them as if they had just arrived.
package dev.t342.tracemark.server

import dev.t342.tracemark.Field
import dev.t342.tracemark.Level
import dev.t342.tracemark.Outcome
import dev.t342.tracemark.Record
import dev.t342.tracemark.SpanInfo
import java.time.Instant
import java.time.format.DateTimeParseException

internal object SavedRecords {
    /** The record on [line], or null if the line is not one (blank, cut off, or other JSON). */
    fun parse(line: String): Record? {
        if (line.isBlank()) return null
        val o = try {
            JsonParser.parse(line) as? Map<*, *>
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        val nickname = o["nickname"] as? String ?: return null
        val message = o["message"] as? String ?: return null
        val time = try {
            Instant.parse(o["time"] as? String ?: return null).toEpochMilli()
        } catch (_: DateTimeParseException) {
            return null
        }
        return Record(
            epochMillis = time,
            uptimeNanos = 0,
            level = (o["level"] as? String)?.let(Level::parse) ?: Level.Info,
            name = o["name"] as? String ?: nickname,
            nickname = nickname,
            message = message,
            fields = fields(o["fields"]),
            spans = (o["spans"] as? List<*>).orEmpty().mapNotNull { s ->
                (s as? Map<*, *>)?.let { SpanInfo(it["name"]?.toString() ?: "?", fields(it["fields"])) }
            },
            thread = o["thread"] as? String ?: "?",
            threadId = 0,
            cause = (o["error"] as? String)?.let(::RemoteError),
            location = o["location"] as? String,
            traceId = o["trace_id"] as? String,
            spanId = o["span_id"] as? String,
        )
    }

    // JSON keeps an outcome as text; turn it back so it shows as a badge again.
    private fun fields(raw: Any?): List<Field> = (raw as? Map<*, *>).orEmpty().map { (key, value) ->
        val k = key.toString()
        k to if (k == "outcome" && value is String) Outcome.parse(value) ?: value else value
    }
}
