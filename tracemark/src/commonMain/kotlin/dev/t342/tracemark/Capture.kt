// captureLogs { }: collects the records made on this thread, for tests. Like the tracing-test crate.
package dev.t342.tracemark

/**
 * Runs [block] and returns every record at [level] or above that it made on this thread,
 * whatever the installed filters say. Sinks still receive records as usual.
 * ```
 * val records = captureLogs { verifier.check(bundle) }
 * assertEquals("verified bundle", records.single().message)
 * ```
 */
fun captureLogs(level: Level = Level.Trace, block: () -> Unit): List<Record> {
    val capture = Capture(level, Capture.local.get())
    Capture.local.set(capture)
    Capture.active.addAndGet(1)
    try {
        block()
    } finally {
        Capture.active.addAndGet(-1)
        Capture.local.set(capture.outer)
    }
    return capture.records.toList()
}

internal class Capture(val level: Level, val outer: Capture?) {
    val records = mutableListOf<Record>()

    companion object {
        val local = ContextLocal<Capture>()

        /** How many captures are running on any thread; when zero, loggers skip the thread-local lookup. */
        val active = AtomicCell(0)

        fun isCapturing(level: Level): Boolean {
            if (active.get() == 0L) return false
            val c = local.get() ?: return false
            return passes(level, c.level)
        }

        fun offer(record: Record) {
            if (active.get() == 0L) return
            var c = local.get()
            while (c != null) {
                if (passes(record.level, c.level)) c.records += record
                c = c.outer
            }
        }
    }
}
