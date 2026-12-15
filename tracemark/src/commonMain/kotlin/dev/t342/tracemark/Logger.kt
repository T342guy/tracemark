// Loggers: what application code calls. Cheap to create and to call when a level
// is off, so they can be top-level vals in every file.
package dev.t342.tracemark

/** A logger with an explicit nickname, such as `logger("Bundle")` or `logger("core.delay")`. */
fun logger(nickname: String): Logger = Logger(nickname, derived = false, shortNickname = null)

/**
 * A logger named after class [T]: its qualified name without the root package
 * (`org.quitlock.core.BundleVerifier` becomes `core.BundleVerifier` after `rootPackage("org.quitlock")`).
 * Give [nickname] to show a shorter name; filtering still uses the full one.
 */
@kotlin.jvm.JvmName("loggerFor")
inline fun <reified T : Any> logger(nickname: String? = null): Logger =
    Logger(T::class.qualifiedName ?: T::class.simpleName ?: "unknown", derived = true, shortNickname = nickname)

/**
 * Writes records. Get one with [logger]. Every level has two forms:
 * `info("message", "key" to value)` and `info { "message built only if Info is on" }`.
 */
class Logger @PublishedApi internal constructor(
    private val source: String,
    private val derived: Boolean,
    private val shortNickname: String?,
    private val bound: List<Field> = emptyList(),
) {
    private class Resolved(val version: Int, val name: String, val nickname: String, val gate: Level, val sinkLevels: Array<Level>)

    @kotlin.concurrent.Volatile
    private var resolved: Resolved? = null

    /** Full name used for filtering, such as `core.BundleVerifier`. */
    val name: String get() = resolve(Tracemark.runtime).name

    /** The name records show. */
    val nickname: String get() = resolve(Tracemark.runtime).nickname

    private fun resolve(rt: LiveConfig): Resolved {
        val r = resolved
        if (r != null && r.version == rt.version) return r
        val name = if (derived) Names.derive(source, rt.rootPackages) else source
        val nickname = shortNickname ?: name
        val levels = Array(rt.sinks.size) { rt.sinks[it].filter.levelFor(name, nickname) }
        val gate = levels.minOrNull() ?: Level.Off
        return Resolved(rt.version, name, nickname, gate, levels).also { resolved = it }
    }

    /**
     * A logger with the same name that adds [fields] to every record it makes, after the record's
     * own fields: `val log = baseLog.withFields("user" to id)`. Cheap; make one per request or session.
     */
    fun withFields(vararg fields: Field): Logger = Logger(source, derived, shortNickname, bound + fields)

    /** True if a record at [level] would reach at least one sink. */
    fun isEnabled(level: Level): Boolean {
        if (level == Level.Off) return false
        val rt = Tracemark.runtime
        val r = resolve(rt)
        if (passes(level, r.gate)) return true
        if (Capture.isCapturing(level)) return true
        if (!rt.hasSpanRules) return false
        val spans = Span.current()?.chain() ?: return false
        return rt.sinks.any { passes(level, it.filter.levelFor(r.name, r.nickname, spans)) }
    }

    fun log(level: Level, message: String, vararg fields: Field, cause: Throwable? = null) {
        if (isEnabled(level)) emit(level, message, fields.asList(), cause)
    }

    inline fun log(level: Level, vararg fields: Field, cause: Throwable? = null, message: () -> String) {
        if (isEnabled(level)) emit(level, message(), fields.asList(), cause)
    }

    fun trace(message: String, vararg fields: Field, cause: Throwable? = null) = log(Level.Trace, message, *fields, cause = cause)
    fun debug(message: String, vararg fields: Field, cause: Throwable? = null) = log(Level.Debug, message, *fields, cause = cause)
    fun info(message: String, vararg fields: Field, cause: Throwable? = null) = log(Level.Info, message, *fields, cause = cause)
    fun warn(message: String, vararg fields: Field, cause: Throwable? = null) = log(Level.Warn, message, *fields, cause = cause)
    fun error(message: String, vararg fields: Field, cause: Throwable? = null) = log(Level.Error, message, *fields, cause = cause)

    inline fun trace(vararg fields: Field, cause: Throwable? = null, message: () -> String) = log(Level.Trace, *fields, cause = cause, message = message)
    inline fun debug(vararg fields: Field, cause: Throwable? = null, message: () -> String) = log(Level.Debug, *fields, cause = cause, message = message)
    inline fun info(vararg fields: Field, cause: Throwable? = null, message: () -> String) = log(Level.Info, *fields, cause = cause, message = message)
    inline fun warn(vararg fields: Field, cause: Throwable? = null, message: () -> String) = log(Level.Warn, *fields, cause = cause, message = message)
    inline fun error(vararg fields: Field, cause: Throwable? = null, message: () -> String) = log(Level.Error, *fields, cause = cause, message = message)

    /**
     * Runs [block] inside a span named [name] and returns its result. The span closes when
     * the block ends, logging `close elapsed=…`; if the block throws, the span records the error.
     */
    inline fun <R> span(name: String, vararg fields: Field, level: Level = Level.Info, block: (Span) -> R): R {
        val span = startSpan(name, *fields, level = level)
        try {
            return block(span)
        } catch (t: Throwable) {
            span.fail(t)
            throw t
        } finally {
            span.close()
        }
    }

    /** Starts a span and makes it current. Close it, ideally with `use { }`. */
    fun startSpan(name: String, vararg fields: Field, level: Level = Level.Info): Span = openSpan(name, fields.asList(), level, null)

    /** An attempt is on when any level it may report at is on: its outcome must not be lost. */
    internal fun openSpan(name: String, fields: List<Field>, level: Level, attempt: AttemptLevels?): Span {
        val parent = Span.current()
        val on = isEnabled(level) || attempt != null && (isEnabled(attempt.recovered.level) || isEnabled(attempt.failed.level))
        val enabled = on || Tracemark.runtime.spanRuleCouldEnable(name)
        val span = Span(name, level, this, fields, parent, enabled, attempt)
        if (enabled) {
            span.enter()
            if (Tracemark.runtime.spanEvents == SpanEvents.All && isEnabled(level)) emit(level, "new", emptyList(), null, span)
        }
        return span
    }

    /** Builds a record and hands it to every sink whose filter lets it through. Callers check [isEnabled] first. */
    @PublishedApi
    internal fun emit(level: Level, message: String, fields: List<Field>, cause: Throwable?, inSpan: Span? = Span.current()) {
        val rt = Tracemark.runtime
        val r = resolve(rt)
        val spans = inSpan?.chain() ?: emptyList()
        val record = Record(
            epochMillis = epochMillis(),
            uptimeNanos = monotonicNanos() - Tracemark.startNanos,
            level = level,
            name = r.name,
            nickname = r.nickname,
            message = message,
            fields = if (bound.isEmpty()) fields else fields + bound,
            spans = spans,
            thread = currentThreadName(),
            threadId = currentThreadId(),
            cause = cause,
            location = if (rt.captureLocation) callerLocation() else null,
            traceId = inSpan?.traceId,
            spanId = inSpan?.spanId,
        )
        Capture.offer(record)
        for (i in rt.sinks.indices) {
            val sink = rt.sinks[i]
            val threshold = if (sink.filter.hasSpanRules && spans.isNotEmpty()) sink.filter.levelFor(r.name, r.nickname, spans) else r.sinkLevels[i]
            if (passes(level, threshold)) Tracemark.deliver(sink.sink, record)
        }
    }

    override fun toString(): String = "Logger($name)"
}
