// Spans that follow coroutines. A core span is current on a thread; a coroutine can resume on
// another thread, so here the span rides in the coroutine context and is made current on
// whichever thread runs the coroutine, then put back when it suspends.
package dev.t342.tracemark.coroutines

import dev.t342.tracemark.Span
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Makes [span] the current span while a coroutine carrying this element runs, on any thread.
 * A null span runs the coroutine outside every span.
 */
class SpanContextElement(val span: Span?) : AbstractCoroutineContextElement(Key), ThreadContextElement<Span?> {
    /** Finds the element in a coroutine context: `coroutineContext[SpanContextElement]`. */
    companion object Key : CoroutineContext.Key<SpanContextElement>

    override fun updateThreadContext(context: CoroutineContext): Span? = Span.makeCurrent(span)

    override fun restoreThreadContext(context: CoroutineContext, oldState: Span?) {
        Span.makeCurrent(oldState)
    }

    override fun toString(): String = "SpanContextElement($span)"
}

/** This span as a coroutine context element: `scope.launch(span.asContextElement()) { … }`. */
fun Span.asContextElement(): CoroutineContext.Element = SpanContextElement(this)

/**
 * The span current on this thread, as a context element, for starting coroutines from code
 * inside a blocking `log.span { }`: `scope.launch(currentSpanContext()) { … }`.
 */
fun currentSpanContext(): CoroutineContext.Element = SpanContextElement(Span.current())
