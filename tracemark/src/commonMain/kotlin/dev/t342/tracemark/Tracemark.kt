// The entry point: install settings, change them while running, flush and shut down.
package dev.t342.tracemark

/**
 * Holds the live settings. Before [install], records go to a console at Info level,
 * so nothing logged during startup is lost.
 */
object Tracemark {
    const val VERSION = "0.1.0"

    internal val startNanos: Long = monotonicNanos()
    private val lock = Lock()
    private var version = 0
    private var installed: TracemarkSettings? = null
    private val sinkErrorCount = AtomicCell(0)

    /** The Android Context, set by the Android `install(context)`. */
    internal var platformContext: Any? = null

    @kotlin.concurrent.Volatile
    internal var runtime: LiveConfig = LiveConfig.build(defaultSettings(), null, null, 0).first
        private set

    private fun defaultSettings() = TracemarkSettings().apply { console() }

    /**
     * Replaces all settings: [preset] first, then [block]. Call once at startup;
     * later changes go through [update]. Calling it again starts over from the preset.
     */
    fun install(preset: Preset = Preset.Development, block: TracemarkSettings.() -> Unit = {}) {
        val settings = TracemarkSettings()
        settings.applyPreset(preset)
        settings.block()
        lock.withLock {
            installed = settings.copy()
            apply(settings, reuse = false)
        }
    }

    /** Changes some settings and keeps the rest: `Tracemark.update { level = Level.Debug }`. Takes effect at once. */
    fun update(block: TracemarkSettings.() -> Unit) = lock.withLock {
        val settings = runtime.settings.copy()
        settings.block()
        apply(settings)
    }

    /** The global level. Setting it is `update { level = value }`. */
    var level: Level
        get() = runtime.settings.level
        set(value) = update { level = value }

    /** Sets the level of one nickname (and everything under it). */
    fun setLevel(nickname: String, level: Level) = update { rules { nickname at level } }

    /** Goes back to the settings of the last [install], undoing every [update]. */
    fun reset() = lock.withLock {
        installed?.let { apply(it.copy()) }
    }

    /** A copy of the current settings. Changing it changes nothing; use [update]. */
    val settings: TracemarkSettings get() = runtime.settings.copy()

    /** The in-memory buffer added by `ringBuffer()`, or null. */
    val ringBuffer: RingBufferSink? get() = runtime.sink("ringBuffer") as? RingBufferSink

    /** The live sink under [key], for example to call a method of your own sink. */
    fun sink(key: String): Sink? = runtime.sink(key)

    /** How many times a sink threw while writing. Those records were lost for that sink. */
    val sinkErrors: Long get() = sinkErrorCount.get()

    /** Writes out everything buffered or queued in every sink. */
    fun flush() {
        runtime.sinks.forEach { runCatching { it.sink.flush() } }
    }

    /** Flushes and closes every sink. Records logged afterwards go nowhere until the next [install]. */
    fun shutdown() = lock.withLock {
        val old = runtime
        old.stopTicker?.invoke()
        val empty = TracemarkSettings()
        runtime = LiveConfig(++version, empty, old.context, emptyList(), SpanEvents.None, null)
        old.sinks.forEach { runCatching { it.sink.close() } }
    }

    /** Swaps in [settings]. [reuse] keeps unchanged sinks open (updates); install starts every sink afresh. */
    private fun apply(settings: TracemarkSettings, reuse: Boolean = true) {
        val (next, retired) = LiveConfig.build(settings, runtime, platformContext, ++version, reuse)
        runtime = next
        retired.forEach { runCatching { it.close() } }
        platformInstalled(next)
        val warnings = LiveConfig.pendingWarnings.toList()
        LiveConfig.pendingWarnings.clear()
        warnings.forEach { LiveConfig.internalLog.warn("ignored a filter rule", "reason" to it) }
    }

    internal fun deliver(sink: Sink, record: Record) {
        try {
            sink.write(record)
        } catch (_: Throwable) {
            sinkErrorCount.addAndGet(1)
        }
    }

    internal fun spanClosed(span: SpanData) {
        for (s in runtime.sinks) {
            try {
                s.sink.spanClosed(span)
            } catch (_: Throwable) {
                sinkErrorCount.addAndGet(1)
            }
        }
    }
}
