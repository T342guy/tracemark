// The settings block given to Tracemark.install { } and Tracemark.update { }.
package dev.t342.tracemark

import kotlin.time.Duration

/** Starting points for [Tracemark.install]. The block that follows changes whatever it sets. */
enum class Preset {
    /** Debug level, a colored console with full lines. */
    Development,

    /** Info level, a console without colors or threads. */
    Release,

    /** Nothing at all: no sinks. Add what you want in the block. */
    Bare,
}

/**
 * Everything Tracemark can be told. Read top to bottom, a block reads like the setup it makes:
 * ```
 * Tracemark.install {
 *     level = Level.Info
 *     rootPackage("org.quitlock")
 *     rules { "core" at Level.Debug }
 *     console { showThreads = true }
 *     ringBuffer(1_000)
 * }
 * ```
 */
class TracemarkSettings internal constructor() {
    /** Default level for every logger without a rule. */
    var level: Level = Level.Info

    /** Used for folder and dump file names. Null: the platform's guess (the app label on Android). */
    var appName: String? = null

    /** Which span events produce records. */
    var spanEvents: SpanEvents = SpanEvents.Close

    /** On an uncaught exception, log it, flush, and dump recent records to a file (JVM and Android). */
    var dumpOnCrash: Boolean = false

    /** Log a summary of every metric this often. Null: never. */
    var metricsSummaryEvery: Duration? = null

    /** The level an [attempt] that recovered is logged at, unless the call gives its own. Info, Warn or Error. */
    var recoveredLevel: OutcomeLevel = OutcomeLevel.Warn

    /** The level an [attempt] that failed is logged at, unless the call gives its own. Info, Warn or Error. */
    var failedLevel: OutcomeLevel = OutcomeLevel.Error

    internal val rootPackages = mutableListOf<String>()
    internal val rules = mutableListOf<Rule>()
    internal val sinks = LinkedHashMap<String, SinkEntry>()
    internal var environmentVariable: String? = null

    /** Package prefixes removed from names made by `logger<T>()`. The longest match wins. */
    fun rootPackage(vararg packages: String) {
        packages.forEach { if (it !in rootPackages) rootPackages += it.removeSuffix(".") }
    }

    /** Levels per nickname and per span: `"core" at Level.Debug`, `span("connect") at Level.Trace`. */
    fun rules(block: RulesBuilder.() -> Unit) = RulesBuilder(rules).block()

    /** Sets [level] from `-v`/`-q` flag counts: `verbosity(verbose = 2)` is Trace. */
    fun verbosity(verbose: Int, quiet: Int = 0) {
        level = Verbosity.fromFlags(verbose, quiet)
    }

    /**
     * Also read rules from the environment variable [variable] (or, on the JVM, the system property
     * `tracemark.log`), such as `TRACEMARK_LOG=info,core=debug`. They are applied last, so they win.
     */
    fun fromEnvironment(variable: String = "TRACEMARK_LOG") {
        environmentVariable = variable
    }

    /** Adds or edits the console sink. */
    fun console(block: ConsoleSettings.() -> Unit = {}) = sink("console", ConsoleSettings(), block)

    /** Keeps the last [capacity] records in memory: see [Tracemark.ringBuffer] and dumps. */
    fun ringBuffer(capacity: Int = 1_000) {
        sinks["ringBuffer"] = SinkEntry(RingBufferSpec(capacity))
    }

    /** Adds or edits the sink under [key], starting from its current settings if it exists. */
    fun <S : SinkSettings> sink(key: String, settings: S, block: S.() -> Unit) {
        sinks[key]?.let { settings.load(it) }
        settings.block()
        sinks[key] = settings.toEntry()
    }

    /** Adds a sink of your own under [key], optionally with its own [level]. */
    fun sink(key: String, sink: Sink, level: Level? = null) {
        sinks[key] = SinkEntry(InstanceSpec(sink), level)
    }

    /** Removes the sink under [key] (`"console"`, `"file"`, `"ringBuffer"`, `"otlp"`, or your own). */
    fun removeSink(key: String) {
        sinks.remove(key)
    }

    /** The keys of the configured sinks, in order. */
    val sinkKeys: List<String> get() = sinks.keys.toList()

    internal fun copy(): TracemarkSettings = TracemarkSettings().also {
        it.level = level
        it.appName = appName
        it.spanEvents = spanEvents
        it.dumpOnCrash = dumpOnCrash
        it.metricsSummaryEvery = metricsSummaryEvery
        it.recoveredLevel = recoveredLevel
        it.failedLevel = failedLevel
        it.rootPackages += rootPackages
        it.rules += rules
        it.sinks.putAll(sinks)
        it.environmentVariable = environmentVariable
    }

    internal fun applyPreset(preset: Preset) {
        when (preset) {
            Preset.Development -> {
                level = Level.Debug
                console()
            }
            Preset.Release -> {
                level = Level.Info
                console { colors = Colors.Never; showThreads = false }
            }
            Preset.Bare -> Unit
        }
    }

    /** A one-line summary, for dumps: `level=info rules=core=debug sinks=console,file`. */
    fun describe(): String =
        "level=${level.label.lowercase()} rules=${rules.joinToString(",").ifEmpty { "none" }} sinks=${sinks.keys.joinToString(",").ifEmpty { "none" }}"
}
