// Platform pieces the JVM and Android share: clocks, threads, locks and the async queue.
package dev.t342.tracemark

import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

internal actual fun epochMillis(): Long = System.currentTimeMillis()
internal actual fun monotonicNanos(): Long = System.nanoTime()
internal actual fun utcOffsetMillis(epochMillis: Long): Int = TimeZone.getDefault().getOffset(epochMillis)
internal actual fun currentThreadName(): String = Thread.currentThread().name

@Suppress("DEPRECATION") // Thread.threadId() needs Java 19 / Android 15; getId() works everywhere we run.
internal actual fun currentThreadId(): Long = Thread.currentThread().id

/** The first stack frame outside this library's own package (sub-packages such as samples count as callers). */
internal actual fun callerLocation(): String? {
    for (frame in Throwable().stackTrace) {
        val cls = frame.className
        val ours = cls.startsWith("dev.t342.tracemark.") && cls.indexOf('.', "dev.t342.tracemark.".length) < 0
        if (!ours && frame.fileName != null) return "${frame.fileName}:${frame.lineNumber}"
    }
    return null
}

internal actual fun platformAsync(sink: Sink, capacity: Int): Sink = AsyncSink(sink, capacity)

internal actual fun pauseMillis(millis: Long) {
    if (millis > 0) Thread.sleep(millis)
}

internal actual fun startTicker(intervalMillis: Long, action: () -> Unit): () -> Unit {
    val thread = Thread({
        try {
            while (!Thread.currentThread().isInterrupted) {
                Thread.sleep(intervalMillis)
                runCatching(action)
            }
        } catch (_: InterruptedException) {
            // Stopped.
        }
    }, "tracemark-ticker")
    thread.isDaemon = true
    thread.start()
    return { thread.interrupt() }
}

internal actual class ContextLocal<T> actual constructor() {
    private val local = ThreadLocal<T?>()
    actual fun get(): T? = local.get()
    actual fun set(value: T?) = if (value == null) local.remove() else local.set(value)
}

internal actual class Lock actual constructor() {
    private val lock = ReentrantLock()
    actual fun lock() = lock.lock()
    actual fun unlock() = lock.unlock()
}

internal actual class AtomicCell actual constructor(initial: Long) {
    private val value = AtomicLong(initial)
    actual fun get(): Long = value.get()
    actual fun set(value: Long) = this.value.set(value)
    actual fun addAndGet(delta: Long): Long = value.addAndGet(delta)
    actual fun getAndSet(value: Long): Long = this.value.getAndSet(value)
    actual fun compareAndSet(expected: Long, value: Long): Boolean = this.value.compareAndSet(expected, value)
}
