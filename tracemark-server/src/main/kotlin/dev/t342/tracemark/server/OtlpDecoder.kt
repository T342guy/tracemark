// Turns OTLP JSON requests back into Tracemark records, so the server can print
// them with the same formatter the app uses.
package dev.t342.tracemark.server

import dev.t342.tracemark.Elapsed
import dev.t342.tracemark.Field
import dev.t342.tracemark.Level
import dev.t342.tracemark.Record
import dev.t342.tracemark.SpanInfo

/** A remote exception: prints the stack trace text it arrived with. */
internal class RemoteError(private val text: String) : Throwable(null, null, false, false) {
    override fun toString(): String = text.trimEnd()
}

internal object OtlpDecoder {
    /** Records in a `/v1/logs` body. */
    fun logs(body: Any?): List<Record> = buildList {
        for (resource in list(map(body)["resourceLogs"])) {
            val service = serviceName(map(resource))
            for (scope in list(map(resource)["scopeLogs"])) {
                val nickname = map(map(scope)["scope"])["name"] as? String ?: service
                for (log in list(map(scope)["logRecords"])) add(record(map(log), nickname))
            }
        }
    }

    private fun record(log: Map<String, Any?>, nickname: String): Record {
        val attributes = attributes(log["attributes"])
        val special = setOf("tracemark.spans", "tracemark.name", "thread.name", "code.location", "exception.type", "exception.message", "exception.stacktrace")
        val stack = attributes["exception.stacktrace"]?.toString()
            ?: attributes["exception.type"]?.let { "$it: ${attributes["exception.message"] ?: ""}" }
        return Record(
            epochMillis = nanosToMillis(log["timeUnixNano"] ?: log["observedTimeUnixNano"]),
            uptimeNanos = 0,
            level = level(log),
            name = attributes["tracemark.name"]?.toString() ?: nickname,
            nickname = nickname,
            message = anyValue(log["body"])?.toString() ?: "",
            fields = attributes.filterKeys { it !in special }.map { it.key to it.value },
            spans = attributes["tracemark.spans"]?.toString()?.let(::spans) ?: emptyList(),
            thread = attributes["thread.name"]?.toString() ?: "?",
            threadId = 0,
            cause = stack?.let(::RemoteError),
            location = attributes["code.location"]?.toString(),
            traceId = (log["traceId"] as? String)?.ifEmpty { null },
            spanId = (log["spanId"] as? String)?.ifEmpty { null },
        )
    }

    /** One record per finished span in a `/v1/traces` body: `span connect elapsed=8.1ms`. */
    fun traces(body: Any?, receivedAt: Long): List<Record> = buildList {
        for (resource in list(map(body)["resourceSpans"])) {
            val service = serviceName(map(resource))
            for (scope in list(map(resource)["scopeSpans"])) {
                val nickname = map(map(scope)["scope"])["name"] as? String ?: service
                for (raw in list(map(scope)["spans"])) {
                    val span = map(raw)
                    val start = longOf(span["startTimeUnixNano"])
                    val end = longOf(span["endTimeUnixNano"])
                    val attributes = attributes(span["attributes"])
                    val failed = longOf(map(span["status"])["code"]) == 2L
                    val fields = buildList<Field> {
                        add("name" to span["name"])
                        add("elapsed" to Elapsed(end - start))
                        attributes.filterKeys { it != "tracemark.level" }.forEach { add(it.key to it.value) }
                        if (failed) add("error" to map(span["status"])["message"])
                    }
                    val level = if (failed) Level.Error else Level.parse(attributes["tracemark.level"]?.toString() ?: "") ?: Level.Info
                    add(Record(if (end > 0) end / 1_000_000 else receivedAt, 0, level, nickname, nickname, "span", fields, emptyList(), "?", 0))
                }
            }
        }
    }

    /** One line per metric in a `/v1/metrics` body: `metric bundles.verified=42`. */
    fun metrics(body: Any?, receivedAt: Long): List<Record> = buildList {
        for (resource in list(map(body)["resourceMetrics"])) {
            for (scope in list(map(resource)["scopeMetrics"])) {
                for (raw in list(map(scope)["metrics"])) {
                    val m = map(raw)
                    val name = m["name"]?.toString() ?: continue
                    val value: Any? = when {
                        m["sum"] != null -> pointValue(list(map(m["sum"])["dataPoints"]).lastOrNull())
                        m["gauge"] != null -> pointValue(list(map(m["gauge"])["dataPoints"]).lastOrNull())
                        m["histogram"] != null -> list(map(m["histogram"])["dataPoints"]).lastOrNull()?.let { histogram(map(it)) }
                        else -> null
                    }
                    add(Record(receivedAt, 0, Level.Info, "metrics", "metrics", "metric", listOf(name to value), emptyList(), "?", 0))
                }
            }
        }
    }

    private fun histogram(p: Map<String, Any?>): String {
        val count = longOf(p["count"])
        val sum = (p["sum"] as? Number)?.toDouble() ?: 0.0
        val mean = if (count == 0L) 0.0 else sum / count
        return "count=$count mean=${"%.2f".format(mean)} max=${p["max"] ?: "-"}"
    }

    private fun pointValue(point: Any?): Any? {
        val p = map(point)
        return p["asInt"]?.let { longOf(it) } ?: p["asDouble"]
    }

    private fun serviceName(resource: Map<String, Any?>): String =
        attributes(map(resource["resource"])["attributes"])["service.name"]?.toString() ?: "remote"

    private fun level(log: Map<String, Any?>): Level {
        (log["severityText"] as? String)?.let { Level.parse(it) }?.let { return it }
        val n = longOf(log["severityNumber"])
        return when {
            n in 1..4 -> Level.Trace
            n in 5..8 -> Level.Debug
            n in 9..12 -> Level.Info
            n in 13..16 -> Level.Warn
            n >= 17 -> Level.Error
            else -> Level.Info
        }
    }

    /** `connect{port=4318}:verify` back into one SpanInfo per span; fields stay part of the name text. */
    private fun spans(text: String): List<SpanInfo> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        text.forEachIndexed { i, c ->
            when (c) {
                '{' -> depth++
                '}' -> depth--
                ':' -> if (depth == 0) { parts += text.substring(start, i); start = i + 1 }
            }
        }
        parts += text.substring(start)
        return parts.filter { it.isNotEmpty() }.map { SpanInfo(it, emptyList()) }
    }

    private fun attributes(raw: Any?): Map<String, Any?> =
        list(raw).associate { map(it)["key"].toString() to anyValue(map(it)["value"]) }

    /** An OTLP AnyValue: `{"stringValue": ..}`, `{"intValue": "42"}`, and so on. */
    private fun anyValue(raw: Any?): Any? {
        val v = map(raw)
        return when {
            "stringValue" in v -> v["stringValue"]
            "intValue" in v -> longOf(v["intValue"])
            "doubleValue" in v -> (v["doubleValue"] as? Number)?.toDouble()
            "boolValue" in v -> v["boolValue"]
            "arrayValue" in v -> list(map(v["arrayValue"])["values"]).map { anyValue(it) }
            "kvlistValue" in v -> attributes(map(v["kvlistValue"])["values"])
            else -> null
        }
    }

    private fun nanosToMillis(raw: Any?): Long = longOf(raw).let { if (it == 0L) System.currentTimeMillis() else it / 1_000_000 }

    /** OTLP JSON writes 64-bit integers as strings. */
    private fun longOf(raw: Any?): Long = when (raw) {
        is Long -> raw
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull() ?: 0L
        else -> 0L
    }

    @Suppress("UNCHECKED_CAST")
    private fun map(raw: Any?): Map<String, Any?> = raw as? Map<String, Any?> ?: emptyMap()
    private fun list(raw: Any?): List<Any?> = raw as? List<Any?> ?: emptyList()
}
