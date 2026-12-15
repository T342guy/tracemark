// Spans: named stretches of work. Records made inside a span carry its name and
// fields, and the span measures how long the work took, as tracing's spans do.
package dev.t342.tracemark

import kotlin.random.Random

/**
 * A span. Start one with [Logger.span] (which closes it for you) or [Logger.startSpan] with `use { }`.
 * While open, it is the current span on its thread: records and child spans made there sit inside it.
 *
 * Spans follow the thread, not coroutines: a coroutine that resumes on another thread
 * does not carry its span with it.
 */
class Span internal constructor(
    val name: String,
    val level: Level,
    internal val logger: Logger?,
    fields: List<Field>,
    val parent: Span?,
    /** False when filtered out. A disabled span is never current and records nothing. */
    val enabled: Boolean,
    /** Set for spans made by [attempt]: they always report an outcome. */
    internal val attempt: AttemptLevels? = null,
) : AutoCloseable {
    /** 32 hex characters, shared by a span and all its children. */
    val traceId: String = parent?.traceId ?: randomHex(16)

    /** 16 hex characters, unique to this span. */
    val spanId: String = randomHex(8)

    val startEpochMillis: Long = epochMillis()
    private val startNanos: Long = monotonicNanos()

    private val lock = Lock()
    private val fieldList = fields.toMutableList()
    private var info: SpanInfo? = null
    private var error: Throwable? = null
    private var recovery: Throwable? = null
    private var recoveryFields: List<Field> = emptyList()
    private var cancelled = false
    private val closed = AtomicCell(0)

    /** Nanoseconds since the span started. */
    val elapsedNanos: Long get() = monotonicNanos() - startNanos

    /** True once [close] has run. */
    val isClosed: Boolean get() = closed.get() != 0L

    /** Adds or replaces a field, for values known only partway through the work. */
    fun record(key: String, value: Any?): Span {
        if (!enabled) return this
        lock.withLock {
            val i = fieldList.indexOfFirst { it.first == key }
            if (i >= 0) fieldList[i] = key to value else fieldList += key to value
            info = null
        }
        return this
    }

    /** Marks the span as failed. [close] then records `error=`. */
    fun fail(cause: Throwable) {
        lock.withLock { error = cause }
    }

    /**
     * Says the work hit [cause] but carried on, for code that catches its own exceptions:
     * `catch (e: IOException) { span.recovered(e, "via" to "cache"); readCache() }`.
     * [close] then reports [Outcome.Recovered] with `error=` and [fields].
     */
    fun recovered(cause: Throwable, vararg fields: Field): Span {
        lock.withLock {
            recovery = cause
            recoveryFields = fields.asList()
        }
        return this
    }

    /**
     * How the work ended so far: null for a plain span that neither failed nor recovered,
     * otherwise Ok, Recovered or Failed. Spans made by [attempt] are never null.
     */
    val outcome: Outcome?
        get() = lock.withLock {
            when {
                cancelled -> null
                error != null && (attempt != null || recovery != null) -> Outcome.Failed
                recovery != null -> Outcome.Recovered
                attempt != null && error == null -> Outcome.Ok
                else -> null
            }
        }

    /**
     * Says the work was cancelled, as a coroutine is: it neither failed nor recovered, so [close]
     * reports no outcome. [attempt] and tracemark-coroutines call this on cancellation.
     */
    fun markCancelled() {
        lock.withLock { cancelled = true }
    }

    /**
     * Ends the span: logs `close` with the elapsed time (if span events say so) and makes its parent
     * current again. A recovered or failed outcome is logged whatever the span events say.
     */
    override fun close() {
        if (!enabled || !closed.compareAndSet(0, 1)) return
        val elapsed = elapsedNanos
        val outcome = outcome
        val (failure, recovered, extra) = lock.withLock { Triple(error, recovery, recoveryFields) }
        val levels = attempt ?: Tracemark.runtime.settings.let { AttemptLevels(it.recoveredLevel, it.failedLevel) }
        val closeLevel = when {
            outcome == Outcome.Failed -> levels.failed.level
            outcome == Outcome.Recovered -> levels.recovered.level
            failure != null -> Level.Error
            else -> level
        }
        val events = Tracemark.runtime.spanEvents
        val report = outcome == Outcome.Failed || outcome == Outcome.Recovered || events != SpanEvents.None
        // An attempt is on when any of its levels is, so its close level must be checked again here.
        val passes = attempt == null && recovered == null || logger?.isEnabled(closeLevel) == true
        if (report && passes && logger != null) {
            val fields = buildList {
                add("elapsed" to Elapsed(elapsed))
                (failure ?: recovered)?.let { add("error" to (it::class.simpleName + ": " + it.message)) }
                addAll(extra)
                if (outcome != null) add("outcome" to outcome)
            }
            logger.emit(closeLevel, "close", fields, null, this)
        }
        if (current.get() === this) current.set(parent)
        Tracemark.spanClosed(
            SpanData(name, logger?.name ?: "", level, traceId, spanId, parent?.spanId, startEpochMillis, elapsed, lock.withLock { fieldList.toList() }, failure, outcome),
        )
    }

    internal fun info(): SpanInfo = lock.withLock { info ?: SpanInfo(name, fieldList.toList()).also { info = it } }

    /** This span and its parents as records show them, outermost first. */
    internal fun chain(): List<SpanInfo> {
        val out = ArrayList<SpanInfo>(4)
        var s: Span? = this
        while (s != null) {
            out += s.info()
            s = s.parent
        }
        out.reverse()
        return out
    }

    internal fun enter() {
        if (enabled) current.set(this)
    }

    override fun toString(): String = info().toString()

    companion object {
        private val current = ContextLocal<Span>()

        /** The innermost open span on this thread, or null. */
        fun current(): Span? = current.get()

        /**
         * Makes [span] the current span on this thread and returns the one it replaced, so it can be
         * put back. For integrations such as tracemark-coroutines; application code uses [Logger.span].
         * A disabled span is ignored and the current one stays.
         */
        fun makeCurrent(span: Span?): Span? {
            val old = current.get()
            if (span == null || span.enabled) current.set(span)
            return old
        }

        private fun randomHex(bytes: Int): String {
            val sb = StringBuilder(bytes * 2)
            repeat(bytes) { sb.append((Random.nextInt(256) + 256).toString(16).substring(1)) }
            return sb.toString()
        }
    }
}

/** A finished span, as exporters see it. */
class SpanData(
    val name: String,
    /** Name of the logger that started the span. */
    val loggerName: String,
    val level: Level,
    val traceId: String,
    val spanId: String,
    val parentSpanId: String?,
    val startEpochMillis: Long,
    val durationNanos: Long,
    val fields: List<Field>,
    val error: Throwable?,
    /** Null for a plain span; set for attempts and spans marked [Span.recovered]. */
    val outcome: Outcome? = null,
)
