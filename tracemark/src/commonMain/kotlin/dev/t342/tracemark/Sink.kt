// Where records go. A sink is made from a spec, so settings can be compared,
// copied and changed at runtime without reopening sinks that did not change.
package dev.t342.tracemark

/**
 * Receives records. Called from whichever thread logged, so implementations must be thread-safe.
 * A sink should never throw: errors are caught and counted, but the record is lost.
 */
interface Sink {
    fun write(record: Record)

    /** Called when a span ends. Only exporters that send traces need this. */
    fun spanClosed(span: SpanData) {}

    /** Writes out anything buffered. */
    fun flush() {}

    /** Flushes and releases files, threads or connections. The sink is not used again. */
    fun close() {}
}

/**
 * The settings a sink is built from. Implementations should be data classes: when settings
 * change, a sink whose spec is equal to the old one is kept as it is, open files and all.
 */
interface SinkSpec {
    /** Builds the sink. [context] says where the app is and what it is called. */
    fun create(context: InstallContext): Sink

    /** True if records for this sink need [Record.location], which is slow to find. */
    val wantsLocation: Boolean get() = false
}

/** What a spec can know about the app it is installed into. */
class InstallContext(
    val appName: String,
    /** The Android `Context` on Android, null elsewhere. */
    val platformContext: Any?,
)

/** A sink's spec together with its own filter and queueing choices. */
data class SinkEntry(
    val spec: SinkSpec,
    val level: Level? = null,
    val rules: List<Rule> = emptyList(),
    val async: Boolean = false,
    val queueCapacity: Int = 8_192,
)

/** Wraps a sink object made by the caller, for `sink("name", mySink)`. Equal only to itself. */
internal class InstanceSpec(private val sink: Sink) : SinkSpec {
    override fun create(context: InstallContext): Sink = sink
    override fun equals(other: Any?): Boolean = other is InstanceSpec && other.sink === sink
    override fun hashCode(): Int = sink.hashCode()
}

/** Holds the most recent records in memory, for dumps and in-app log screens. */
class RingBufferSink(val capacity: Int) : Sink {
    private val lock = Lock()
    private val items = arrayOfNulls<Record>(capacity.coerceAtLeast(1))
    private var next = 0
    private var size = 0
    private val listeners = mutableListOf<(Record) -> Unit>()

    override fun write(record: Record) {
        val toNotify = lock.withLock {
            items[next] = record
            next = (next + 1) % items.size
            if (size < items.size) size++
            if (listeners.isEmpty()) null else listeners.toList()
        }
        toNotify?.forEach { it(record) }
    }

    /** The records held, oldest first. */
    fun snapshot(): List<Record> = lock.withLock {
        List(size) { i -> items[(next - size + i + items.size) % items.size]!! }
    }

    fun clear() = lock.withLock {
        items.fill(null)
        next = 0
        size = 0
    }

    /** Calls [listener] for every new record, on the thread that logged it. Returns a function that removes it. */
    fun listen(listener: (Record) -> Unit): () -> Unit {
        lock.withLock { listeners += listener }
        return { lock.withLock { listeners -= listener } }
    }
}

internal data class RingBufferSpec(val capacity: Int) : SinkSpec {
    override fun create(context: InstallContext): Sink = RingBufferSink(capacity)
}

/** A console: an ANSI terminal on the JVM, Logcat on Android. */
data class ConsoleSpec(val options: FormatOptions, val stderr: Boolean) : SinkSpec {
    override fun create(context: InstallContext): Sink = platformConsoleSink(this)
    override val wantsLocation: Boolean get() = options.showLocation
}
