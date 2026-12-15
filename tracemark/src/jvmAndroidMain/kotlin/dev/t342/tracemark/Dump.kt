// Tracemark.dump(): writes recent records, settings and metrics to one file, on demand or on a crash.
package dev.t342.tracemark

import java.io.File

/** Writes a public document (Android: MediaStore Documents; JVM: the Documents folder). Returns where it went. */
internal expect fun writePublicDocument(fileName: String, text: String, context: InstallContext): String

/**
 * Writes a snapshot: the records in the ring buffer (add one with `ringBuffer()`),
 * the current settings and every metric, to `tracemark-dump-<time>.log` in [to].
 * Returns the file's path (or a description of where it went). Never throws; returns null on failure.
 */
fun Tracemark.dump(to: DumpTarget = DumpTarget.Documents, reason: String = "requested"): String? = try {
    val rt = runtime
    val text = dumpText(rt, reason)
    val fileName = "${rt.context.appName}-dump-${TimeText.fileStamp(epochMillis())}.log"
    when (to) {
        is DumpTarget.Stream -> {
            to.out.write(text.encodeToByteArray())
            to.out.flush()
            "stream"
        }
        DumpTarget.PublicDocuments -> writePublicDocument(fileName, text, rt.context)
        else -> {
            val dir = when (to) {
                is DumpTarget.Custom -> LogDirectory.Custom(to.path)
                DumpTarget.AppPrivate -> LogDirectory.AppPrivate
                else -> LogDirectory.Documents
            }.resolve(rt.context)
            File(dir, fileName).apply { writeText(text) }.absolutePath
        }
    }
} catch (_: Throwable) {
    null
}

internal fun dumpText(rt: LiveConfig, reason: String): String = buildString {
    val now = epochMillis()
    appendLine("Tracemark dump")
    appendLine("app:       ${rt.context.appName}")
    appendLine("time:      ${TimeText.local(now)} (${TimeText.utc(now)})")
    appendLine("reason:    $reason")
    appendLine("tracemark: ${Tracemark.VERSION}")
    appendLine("settings:  ${rt.settings.describe()}")
    appendLine()
    val metrics = Metrics.snapshot()
    appendLine("== metrics (${metrics.size}) ==")
    metrics.forEach { appendLine(it.toString()) }
    appendLine()
    val ring = rt.sink("ringBuffer") as? RingBufferSink
    if (ring == null) {
        appendLine("== no ring buffer: add ringBuffer() to the settings to include recent records ==")
    } else {
        val records = ring.snapshot()
        appendLine("== recent records (${records.size}) ==")
        val options = FormatOptions(colors = Colors.Never, showThreads = true)
        records.forEach { appendLine(TextFormatter.format(it, options, ansi = false)) }
    }
}

/** Logs, flushes and dumps on an uncaught exception, then hands the exception to the handler that was there before. */
internal object CrashHandler {
    private var installed = false

    @Synchronized
    fun ensureInstalled() {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (Tracemark.runtime.settings.dumpOnCrash) {
                runCatching {
                    LiveConfig.internalLog.error("uncaught exception", "thread" to thread.name, cause = error)
                    Tracemark.flush()
                    Tracemark.dump(reason = "uncaught exception on ${thread.name}: $error")
                }
            }
            if (previous != null) previous.uncaughtException(thread, error) else error.printStackTrace()
        }
    }
}
