// withSpan { } and withAttempt { }: the suspend forms of span { } and attempt { }.
package dev.t342.tracemark.coroutines

import dev.t342.tracemark.Field
import dev.t342.tracemark.Level
import dev.t342.tracemark.Logger
import dev.t342.tracemark.OutcomeLevel
import dev.t342.tracemark.Span
import dev.t342.tracemark.startAttempt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * Runs [block] inside a span named [name], like `log.span { }`, but the span stays current across
 * suspensions and thread switches, and child coroutines started in [block] sit inside it too.
 * If [block] throws, the span records the error; cancellation is not counted as an error.
 */
suspend fun <R> Logger.withSpan(name: String, vararg fields: Field, level: Level = Level.Info, block: suspend CoroutineScope.(Span) -> R): R {
    val span = startSpan(name, *fields, level = level)
    try {
        return inSpan(span) { block(span) }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        span.fail(t)
        throw t
    } finally {
        span.close()
    }
}

/**
 * The suspend form of `log.attempt { }`: OK, RECOVERED or FAILED with the same rules, but [backoff]
 * between [retries] suspends with `delay` instead of blocking, and [recover] may suspend.
 * Cancellation is passed on untouched and leaves the attempt with no outcome.
 */
suspend fun <R> Logger.withAttempt(
    name: String,
    vararg fields: Field,
    level: Level = Level.Info,
    retries: Int = 0,
    backoff: Duration = Duration.ZERO,
    recoveredLevel: OutcomeLevel? = null,
    failedLevel: OutcomeLevel? = null,
    recover: (suspend (Throwable) -> R)? = null,
    block: suspend CoroutineScope.(Span) -> R,
): R {
    val span = startAttempt(name, *fields, level = level, recoveredLevel = recoveredLevel, failedLevel = failedLevel)
    try {
        return inSpan(span) { tryAll(this, span, retries, backoff, recover, block) }
    } finally {
        span.close()
    }
}

private suspend fun <R> Logger.tryAll(
    scope: CoroutineScope,
    span: Span,
    retries: Int,
    backoff: Duration,
    recover: (suspend (Throwable) -> R)?,
    block: suspend CoroutineScope.(Span) -> R,
): R {
    var tries = 0
    while (true) {
        tries++
        val failure = try {
            return scope.block(span).also { if (tries > 1) span.record("attempts", tries) }
        } catch (e: CancellationException) {
            span.markCancelled()
            throw e
        } catch (t: Throwable) {
            t
        }
        if (tries <= retries) {
            debug("retry", "attempt" to tries, "error" to (failure::class.simpleName + ": " + failure.message))
            delay(backoff)
            continue
        }
        if (tries > 1) span.record("attempts", tries)
        if (recover == null) {
            span.fail(failure)
            throw failure
        }
        val value = try {
            recover(failure)
        } catch (e: CancellationException) {
            span.markCancelled()
            throw e
        } catch (t: Throwable) {
            if (t !== failure) t.addSuppressed(failure)
            span.fail(t)
            throw t
        }
        span.recovered(failure)
        return value
    }
}

/**
 * Runs [block] with [span] in the coroutine context. startSpan made the span current on this
 * thread; it is put back first, so the thread is left as it was whenever this coroutine suspends.
 */
private suspend fun <R> inSpan(span: Span, block: suspend CoroutineScope.() -> R): R {
    Span.makeCurrent(span.parent)
    return withContext(SpanContextElement(span), block)
}
