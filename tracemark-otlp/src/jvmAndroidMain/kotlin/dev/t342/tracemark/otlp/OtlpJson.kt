// Encodes records, spans and metrics as OTLP/HTTP JSON (the protobuf JSON mapping),
// so any OpenTelemetry collector, or tracemark-server, can read them.
package dev.t342.tracemark.otlp

import dev.t342.tracemark.Field
import dev.t342.tracemark.Json
import dev.t342.tracemark.Level
import dev.t342.tracemark.MetricSnapshot
import dev.t342.tracemark.Outcome
import dev.t342.tracemark.Record
import dev.t342.tracemark.SpanData
import dev.t342.tracemark.Tracemark

/** Builds OTLP JSON request bodies. Records are grouped by nickname, which becomes the instrumentation scope. */
object OtlpJson {
    /** OTLP severity numbers: the first of each level's range. */
    fun severity(level: Level): Int = when (level) {
        Level.Trace -> 1
        Level.Debug -> 5
        Level.Info -> 9
        Level.Warn -> 13
        Level.Error, Level.Off -> 17
    }

    /** [instanceId] tells apart two running copies of one app; it becomes `service.instance.id`. */
    fun logs(service: String, records: List<Record>, instanceId: String? = null): String = buildString {
        append("{\"resourceLogs\":[{")
        resource(service, instanceId)
        append(",\"scopeLogs\":[")
        records.groupBy { it.nickname }.entries.forEachIndexed { i, (nickname, group) ->
            if (i > 0) append(',')
            append("{"); scope(nickname); append(",\"logRecords\":[")
            group.forEachIndexed { j, r ->
                if (j > 0) append(',')
                logRecord(r)
            }
            append("]}")
        }
        append("]}]}")
    }

    private fun StringBuilder.logRecord(r: Record) {
        val nanos = (r.epochMillis * 1_000_000).toString()
        append("{\"timeUnixNano\":\"").append(nanos).append("\",\"observedTimeUnixNano\":\"").append(nanos).append('"')
        append(",\"severityNumber\":").append(severity(r.level))
        append(",\"severityText\":"); Json.string(this, r.level.label)
        append(",\"body\":{\"stringValue\":"); Json.string(this, r.message); append('}')
        val attributes = buildList {
            // An attempt's outcome gets a name of its own, so a user field called "outcome" stays plain.
            r.fields.forEach { add(if (it.second is Outcome) "tracemark.outcome" to it.second.toString() else it) }
            if (r.spans.isNotEmpty()) add("tracemark.spans" to r.spans.joinToString(":"))
            if (r.name != r.nickname) add("tracemark.name" to r.name)
            add("thread.name" to r.thread)
            r.location?.let { add("code.location" to it) }
            r.cause?.let {
                add("exception.type" to (it::class.qualifiedName ?: it::class.simpleName))
                add("exception.message" to it.message)
                add("exception.stacktrace" to it.stackTraceToString())
            }
        }
        append(",\"attributes\":"); attributes(attributes)
        r.traceId?.let { append(",\"traceId\":\"").append(it).append('"') }
        r.spanId?.let { append(",\"spanId\":\"").append(it).append('"') }
        append('}')
    }

    fun traces(service: String, spans: List<SpanData>, instanceId: String? = null): String = buildString {
        append("{\"resourceSpans\":[{")
        resource(service, instanceId)
        append(",\"scopeSpans\":[")
        spans.groupBy { it.loggerName }.entries.forEachIndexed { i, (nickname, group) ->
            if (i > 0) append(',')
            append("{"); scope(nickname); append(",\"spans\":[")
            group.forEachIndexed { j, s ->
                if (j > 0) append(',')
                val start = s.startEpochMillis * 1_000_000
                append("{\"traceId\":\"").append(s.traceId).append("\",\"spanId\":\"").append(s.spanId).append('"')
                s.parentSpanId?.let { append(",\"parentSpanId\":\"").append(it).append('"') }
                append(",\"name\":"); Json.string(this, s.name)
                append(",\"kind\":1,\"startTimeUnixNano\":\"").append(start)
                append("\",\"endTimeUnixNano\":\"").append(start + s.durationNanos).append('"')
                val extra = listOfNotNull("tracemark.level" to s.level.label, s.outcome?.let { "tracemark.outcome" to it.toString() })
                append(",\"attributes\":"); attributes(s.fields + extra)
                val error = s.error
                if (error != null) {
                    append(",\"status\":{\"code\":2,\"message\":"); Json.string(this, "${error::class.simpleName}: ${error.message}"); append('}')
                }
                append('}')
            }
            append("]}")
        }
        append("]}]}")
    }

    fun metrics(service: String, metrics: List<MetricSnapshot>, nowMillis: Long, instanceId: String? = null): String = buildString {
        val now = (nowMillis * 1_000_000).toString()
        append("{\"resourceMetrics\":[{")
        resource(service, instanceId)
        append(",\"scopeMetrics\":[{"); scope("tracemark"); append(",\"metrics\":[")
        metrics.forEachIndexed { i, m ->
            if (i > 0) append(',')
            append("{\"name\":"); Json.string(this, m.name)
            append(",\"description\":"); Json.string(this, m.description)
            append(",\"unit\":"); Json.string(this, m.unit)
            when (m) {
                is MetricSnapshot.CounterValue -> append(",\"sum\":{\"dataPoints\":[{\"asInt\":\"").append(m.value)
                    .append("\",\"startTimeUnixNano\":\"").append(m.startEpochMillis * 1_000_000)
                    .append("\",\"timeUnixNano\":\"").append(now).append("\"}],\"aggregationTemporality\":2,\"isMonotonic\":true}")
                is MetricSnapshot.GaugeValue -> append(",\"gauge\":{\"dataPoints\":[{\"asDouble\":").append(number(m.value))
                    .append(",\"timeUnixNano\":\"").append(now).append("\"}]}")
                is MetricSnapshot.HistogramValue -> {
                    append(",\"histogram\":{\"dataPoints\":[{\"count\":\"").append(m.count)
                    append("\",\"sum\":").append(number(m.sum))
                    if (m.count > 0) append(",\"min\":").append(number(m.min)).append(",\"max\":").append(number(m.max))
                    append(",\"bucketCounts\":[").append(m.bucketCounts.joinToString(",") { "\"$it\"" }).append(']')
                    append(",\"explicitBounds\":[").append(m.bounds.joinToString(",") { number(it) }).append(']')
                    append(",\"startTimeUnixNano\":\"").append(m.startEpochMillis * 1_000_000)
                    append("\",\"timeUnixNano\":\"").append(now).append("\"}],\"aggregationTemporality\":2}")
                }
            }
            append('}')
        }
        append("]}]}]}")
    }

    /**
     * A heartbeat: a logs request with no records, so any OTLP collector accepts and ignores it.
     * Its resource says the app is alive, how often to expect the next beat, and what the exporter
     * has lost so far. [goodbye] marks the last beat, sent when the exporter closes.
     */
    fun heartbeat(service: String, instanceId: String?, intervalMillis: Long, dropped: Long, failedSends: Long, goodbye: Boolean = false): String = buildString {
        append("{\"resourceLogs\":[{")
        resource(
            service,
            instanceId,
            buildList {
                add("tracemark.heartbeat" to true)
                add("tracemark.heartbeat.interval_ms" to intervalMillis)
                add("tracemark.dropped" to dropped)
                add("tracemark.failed_sends" to failedSends)
                if (goodbye) add("tracemark.goodbye" to true)
            },
        )
        append(",\"scopeLogs\":[]}]}")
    }

    private fun number(v: Double): String = if (v.isFinite()) v.toString() else "0"

    private fun StringBuilder.resource(service: String, instanceId: String?, extra: List<Field> = emptyList()) {
        append("\"resource\":{\"attributes\":")
        val base = listOf("service.name" to service, "telemetry.sdk.name" to "tracemark", "telemetry.sdk.version" to Tracemark.VERSION)
        attributes(base + listOfNotNull(instanceId?.let { "service.instance.id" to it }) + extra)
        append('}')
    }

    private fun StringBuilder.scope(name: String) {
        append("\"scope\":{\"name\":"); Json.string(this, name)
        append(",\"version\":\"").append(Tracemark.VERSION).append("\"}")
    }

    private fun StringBuilder.attributes(fields: List<Field>) {
        append('[')
        fields.forEachIndexed { i, (key, value) ->
            if (i > 0) append(',')
            append("{\"key\":"); Json.string(this, key); append(",\"value\":")
            when (value) {
                is Boolean -> append("{\"boolValue\":").append(value).append('}')
                is Int, is Long, is Short, is Byte -> append("{\"intValue\":\"").append(value).append("\"}")
                is Double -> if (value.isFinite()) append("{\"doubleValue\":").append(value).append('}') else { append("{\"stringValue\":"); Json.string(this, value.toString()); append('}') }
                is Float -> if (value.isFinite()) append("{\"doubleValue\":").append(value).append('}') else { append("{\"stringValue\":"); Json.string(this, value.toString()); append('}') }
                else -> { append("{\"stringValue\":"); Json.string(this, value.toString()); append('}') }
            }
            append('}')
        }
        append(']')
    }
}
