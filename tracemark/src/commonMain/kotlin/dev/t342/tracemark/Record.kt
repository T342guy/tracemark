// The data a log event carries from a logger to every sink.
package dev.t342.tracemark

/** A key and value attached to a record or a span, written `key=value`. */
typealias Field = Pair<String, Any?>

/** A span as a record sees it: its name and its fields at the moment the record was made. */
class SpanInfo(val name: String, val fields: List<Field>) {
    override fun toString(): String = if (fields.isEmpty()) name else "$name{${fields.joinToString(" ") { "${it.first}=${it.second}" }}}"
}

/**
 * One log event. Immutable, so sinks can keep it, queue it or hand it to another thread.
 *
 * [name] is the full nickname used for filtering (for example `core.BundleVerifier`);
 * [nickname] is what is displayed, which differs only when a logger was given a short nickname.
 * [spans] lists the spans the record was made in, outermost first.
 */
class Record(
    val epochMillis: Long,
    val uptimeNanos: Long,
    val level: Level,
    val name: String,
    val nickname: String,
    val message: String,
    val fields: List<Field>,
    val spans: List<SpanInfo>,
    val thread: String,
    val threadId: Long,
    val cause: Throwable? = null,
    val location: String? = null,
    val traceId: String? = null,
    val spanId: String? = null,
) {
    /** The value of field [key], or null if there is none. */
    fun field(key: String): Any? = fields.firstOrNull { it.first == key }?.second

    override fun toString(): String = "Record($level $name: $message $fields)"
}
