// What each platform must provide: clocks, threads, locks and a few hooks.
// Keeping these here lets every other file in commonMain stay platform-free,
// so new Kotlin targets only need a new set of actuals.
package dev.t342.tracemark

internal expect fun epochMillis(): Long
internal expect fun monotonicNanos(): Long

/** Offset of the local time zone from UTC, in milliseconds, at [epochMillis]. */
internal expect fun utcOffsetMillis(epochMillis: Long): Int

internal expect fun currentThreadName(): String
internal expect fun currentThreadId(): Long

/** `File.kt:42` of the code that called the logger, or null if it cannot be found. Slow. */
internal expect fun callerLocation(): String?

/** An environment variable, or the system property of the same meaning where the platform has one. */
internal expect fun environmentValue(name: String): String?

/** Name used for folders and dump files when the app does not set one. */
internal expect fun defaultAppName(): String

/** The sink `console {}` creates: a terminal on the JVM, Logcat on Android. */
internal expect fun platformConsoleSink(spec: ConsoleSpec): Sink

/** Wraps [sink] so writes go through a bounded queue and a worker thread. */
internal expect fun platformAsync(sink: Sink, capacity: Int): Sink

/** Blocks the calling thread for [millis], for the pause between an attempt's retries. */
internal expect fun pauseMillis(millis: Long)

/** Runs [action] every [intervalMillis] on a background thread. Returns a function that stops it. */
internal expect fun startTicker(intervalMillis: Long, action: () -> Unit): () -> Unit

/** Called after each install or update: crash handler, shutdown hook. */
internal expect fun platformInstalled(runtime: LiveConfig)

/** A value per thread. */
internal expect class ContextLocal<T>() {
    fun get(): T?
    fun set(value: T?)
}

/** A mutual-exclusion lock. Use [withLock]. */
internal expect class Lock() {
    fun lock()
    fun unlock()
}

/** A Long that threads can update without a lock. */
internal expect class AtomicCell(initial: Long) {
    fun get(): Long
    fun set(value: Long)
    fun addAndGet(delta: Long): Long
    fun getAndSet(value: Long): Long
    fun compareAndSet(expected: Long, value: Long): Boolean
}

internal inline fun <R> Lock.withLock(block: () -> R): R {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
