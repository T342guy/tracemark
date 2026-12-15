// Writes records to a log file and rotates it by time or size, keeping a set number of old files.
package dev.t342.tracemark

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/** Everything the file sink is built from. */
data class FileSpec(
    val directory: LogDirectory,
    /** File name without extension. Null: the app name. */
    val name: String?,
    val options: FormatOptions,
    val rotate: Rotation,
    /** How many rotated files to keep beside the current one. */
    val keep: Int,
    /** Flush after every record. When false, flushes on Warn and above, on flush() and on close. */
    val immediateFlush: Boolean,
) : SinkSpec {
    override fun create(context: InstallContext): Sink =
        FileSink(directory.resolve(context), name ?: context.appName, options, rotate, keep, immediateFlush)

    override val wantsLocation: Boolean get() = options.showLocation
}

/**
 * The current file is `<name>.log` (`.jsonl` for JSON). On rotation it is renamed to
 * `<name>.<local time>.log` and the oldest rotated files beyond [keep] are deleted.
 */
class FileSink internal constructor(
    val directory: File,
    private val name: String,
    private val options: FormatOptions,
    rotate: Rotation,
    private val keep: Int,
    private val immediateFlush: Boolean,
    private val clock: () -> Long = ::epochMillis,
) : Sink {
    private val lock = Lock()
    private val rules = rotate.flatten()
    private val maxBytes = rules.filterIsInstance<Rotation.Size>().minOfOrNull { it.bytes }
    private val extension = if (options.format == Format.Json) "jsonl" else "log"

    /** The file being written now. */
    val file = File(directory, "$name.$extension")

    private var writer: BufferedWriter? = null
    private var size = 0L
    private var period: String? = null

    override fun write(record: Record) {
        val text = TextFormatter.format(record, options.copy(colors = Colors.Never), ansi = false) + "\n"
        lock.withLock {
            val now = clock()
            val bytes = text.encodeToByteArray().size
            if (writer == null) open(now)
            if (shouldRotate(now, bytes)) {
                rotate()
                open(now)
            }
            val w = writer ?: return
            w.write(text)
            size += bytes
            if (immediateFlush || record.level >= Level.Warn) w.flush()
        }
    }

    override fun flush() = lock.withLock { writer?.flush(); Unit }

    override fun close() = lock.withLock {
        writer?.close()
        writer = null
    }

    /** Rotated files, oldest first. */
    fun rotatedFiles(): List<File> =
        directory.listFiles { f -> f.name.startsWith("$name.") && f.name.endsWith(".$extension") && f.name != file.name }
            .orEmpty().sortedBy { it.name }

    private fun open(now: Long) {
        directory.mkdirs()
        size = if (file.exists()) file.length() else 0L
        // A file left by an earlier run belongs to the period it was last written in.
        period = periodKey(if (file.exists() && size > 0) file.lastModified() else now)
        writer = BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8))
    }

    private fun shouldRotate(now: Long, incoming: Int): Boolean {
        if (maxBytes != null && size > 0 && size + incoming > maxBytes) return true
        val key = periodKey(now)
        return key != null && key != period
    }

    private fun periodKey(at: Long): String? = when {
        Rotation.Hourly in rules -> TimeText.localHour(at)
        Rotation.Daily in rules -> TimeText.localDate(at)
        else -> null
    }

    private fun rotate() {
        writer?.close()
        writer = null
        if (file.exists() && file.length() > 0) {
            val stamp = TimeText.fileStamp(clock())
            var target = File(directory, "$name.$stamp.$extension")
            var n = 1
            while (target.exists()) target = File(directory, "$name.$stamp-${n++}.$extension")
            file.renameTo(target)
        }
        rotatedFiles().dropLast(keep.coerceAtLeast(0)).forEach { it.delete() }
    }
}

/** `file { }`: log files, rotated and pruned. */
class FileSettings : TextSinkSettings(FormatOptions(colors = Colors.Never)) {
    /** Where files go. Default: [LogDirectory.Documents]. */
    var directory: LogDirectory = LogDirectory.Documents

    /** File name without extension. Null: the app name. */
    var name: String? = null
    var rotate: Rotation = Rotation.Daily
    var keep: Int = 7

    /** Flush after every record (safest if the app is killed). False: flush on Warn and above. */
    var immediateFlush: Boolean = true

    override fun toSpec(): SinkSpec = FileSpec(directory, name, formatOptions(), rotate, keep, immediateFlush)
    override fun loadSpec(spec: SinkSpec) {
        if (spec !is FileSpec) return
        loadFormat(spec.options)
        directory = spec.directory; name = spec.name; rotate = spec.rotate; keep = spec.keep
        immediateFlush = spec.immediateFlush
    }
}

/** Adds or edits the log file sink. Every setting has a default, so `file()` alone works. */
fun TracemarkSettings.file(block: FileSettings.() -> Unit = {}) = sink("file", FileSettings(), block)

/** The file sink, if one is installed. */
val Tracemark.fileSink: FileSink? get() = sink("file").let { (it as? AsyncSink)?.inner ?: it } as? FileSink
