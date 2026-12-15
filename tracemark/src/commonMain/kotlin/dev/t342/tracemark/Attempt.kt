// attempt { }: a span for work that may fail, whose close line says how it ended:
// OK, RECOVERED (a fallback took over) or FAILED (the exception went on).
package dev.t342.tracemark

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * Runs [block] in a span that reports how it ended, as a highlighted badge on its close line:
 * ```
 * val config = log.attempt("load config", "path" to path, recover = { e -> Config.defaults() }) {
 *     readConfig(path)
 * }
 * // WARN [RECOVERED] load config{path=/x} app: close elapsed=3.1ms error="IOException: no such file"
 * ```
 * - [block] returns: [Outcome.Ok], logged at [level] if span events are on.
 * - [block] throws and [recover] returns: [Outcome.Recovered], logged at [recoveredLevel], and its value is returned.
 * - [block] throws with no [recover], or [recover] throws too: [Outcome.Failed], logged at [failedLevel],
 *   and the exception is rethrown (with the first one attached as suppressed if [recover] threw).
 *
 * Before recovering or failing, [block] is run again up to [retries] more times, [backoff] apart
 * (the thread sleeps; use `withAttempt` from tracemark-coroutines in suspend code).
 * Code that catches its own exceptions can call [Span.recovered] on the span it is given.
 *
 * [recoveredLevel] and [failedLevel] default to [TracemarkSettings.recoveredLevel] and
 * [TracemarkSettings.failedLevel]. Filters decide only what is logged: [recover] and retries
 * run the same whether or not the span is shown. Coroutine cancellation is passed on untouched.
 */
fun <R> Logger.attempt(
    name: String,
    vararg fields: Field,
    level: Level = Level.Info,
    retries: Int = 0,
    backoff: Duration = Duration.ZERO,
    recoveredLevel: OutcomeLevel? = null,
    failedLevel: OutcomeLevel? = null,
    recover: ((Throwable) -> R)? = null,
    block: (Span) -> R,
): R {
    val span = startAttempt(name, *fields, level = level, recoveredLevel = recoveredLevel, failedLevel = failedLevel)
    try {
        var tries = 0
        while (true) {
            tries++
            val failure = try {
                return block(span).also { if (tries > 1) span.record("attempts", tries) }
            } catch (e: CancellationException) {
                span.markCancelled()
                throw e
            } catch (t: Throwable) {
                t
            }
            if (tries <= retries) {
                debug("retry", "attempt" to tries, "error" to (failure::class.simpleName + ": " + failure.message))
                pauseMillis(backoff.inWholeMilliseconds)
                continue
            }
            if (tries > 1) span.record("attempts", tries)
            if (recover == null) {
                span.fail(failure)
                throw failure
            }
            val value = try {
                recover(failure)
            } catch (t: Throwable) {
                if (t !== failure) t.addSuppressed(failure)
                span.fail(t)
                throw t
            }
            span.recovered(failure)
            return value
        }
    } finally {
        span.close()
    }
}

/**
 * Starts an attempt's span and makes it current, for code that cannot use [attempt]'s block.
 * Mark it with [Span.recovered] or [Span.fail], then close it; unmarked, it ends [Outcome.Ok].
 */
fun Logger.startAttempt(
    name: String,
    vararg fields: Field,
    level: Level = Level.Info,
    recoveredLevel: OutcomeLevel? = null,
    failedLevel: OutcomeLevel? = null,
): Span {
    val settings = Tracemark.runtime.settings
    val levels = AttemptLevels(recoveredLevel ?: settings.recoveredLevel, failedLevel ?: settings.failedLevel)
    return openSpan(name, fields.asList(), level, levels)
}
