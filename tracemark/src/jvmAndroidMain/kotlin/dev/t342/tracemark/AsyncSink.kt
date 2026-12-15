// Writes through a bounded queue on a worker thread, like tracing-appender's non_blocking.
// A full queue drops records instead of blocking the app, and says how many it dropped.
package dev.t342.tracemark

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class AsyncSink(val inner: Sink, capacity: Int) : Sink {
    private class Flush(val done: CountDownLatch = CountDownLatch(1))
    private object Stop

    private val queue = ArrayBlockingQueue<Any>(capacity.coerceAtLeast(16))
    private val dropped = AtomicCell(0)
    private val worker = Thread(::run, "tracemark-async").apply {
        isDaemon = true
        start()
    }

    override fun write(record: Record) {
        if (!queue.offer(record)) dropped.addAndGet(1)
    }

    override fun spanClosed(span: SpanData) {
        if (!queue.offer(span)) dropped.addAndGet(1)
    }

    /** Waits (up to 5 seconds) until everything queued before this call is written. */
    override fun flush() {
        if (Thread.currentThread() === worker) return inner.flush()
        val marker = Flush()
        if (queue.offer(marker, 5, TimeUnit.SECONDS)) marker.done.await(5, TimeUnit.SECONDS)
    }

    override fun close() {
        flush()
        queue.offer(Stop, 1, TimeUnit.SECONDS)
        worker.join(5_000)
        inner.close()
    }

    private fun run() {
        while (true) {
            val item = try {
                queue.take()
            } catch (_: InterruptedException) {
                return
            }
            reportDrops()
            try {
                when (item) {
                    is Record -> inner.write(item)
                    is SpanData -> inner.spanClosed(item)
                    is Flush -> {
                        inner.flush()
                        item.done.countDown()
                    }
                    Stop -> return
                }
            } catch (_: Throwable) {
                // A failing sink must not stop the worker; the record is lost.
            }
        }
    }

    private fun reportDrops() {
        val count = dropped.getAndSet(0)
        if (count == 0L) return
        inner.write(
            Record(
                epochMillis(), monotonicNanos() - Tracemark.startNanos, Level.Warn, "tracemark", "tracemark",
                "dropped records: the queue was full", listOf("dropped" to count), emptyList(),
                currentThreadName(), currentThreadId(),
            ),
        )
    }
}
