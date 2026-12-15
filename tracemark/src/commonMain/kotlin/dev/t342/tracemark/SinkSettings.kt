// The DSL blocks for sinks: `console { }`, `file { }`, `otlp { }`. Each block starts
// from the sink's current settings, so `Tracemark.update { console { colors = Colors.Never } }`
// changes one thing and keeps the rest.
package dev.t342.tracemark

/** Settings every sink has: its own level and rules, and whether it writes through a queue. */
abstract class SinkSettings {
    /** This sink's default level. Null: the global level. */
    var level: Level? = null

    /** Write through a bounded queue on a worker thread, so slow output never holds up the app. */
    var async: Boolean = false

    /** Records the queue holds before new ones are dropped (and counted). */
    var queueCapacity: Int = 8_192

    private val rules = mutableListOf<Rule>()

    /** Rules for this sink only. They come before the global rules. */
    fun rules(block: RulesBuilder.() -> Unit) = RulesBuilder(rules).block()

    /** Builds the spec from the current values. */
    abstract fun toSpec(): SinkSpec

    /** Loads the values of an existing spec of this kind, so a block can edit it. */
    abstract fun loadSpec(spec: SinkSpec)

    internal fun load(entry: SinkEntry) {
        level = entry.level
        async = entry.async
        queueCapacity = entry.queueCapacity
        rules.clear()
        rules += entry.rules
        loadSpec(entry.spec)
    }

    internal fun toEntry() = SinkEntry(toSpec(), level, rules.toList(), async, queueCapacity)
}

/** Settings of sinks that write text lines. */
abstract class TextSinkSettings(defaults: FormatOptions) : SinkSettings() {
    var format: Format = defaults.format
    var colors: Colors = defaults.colors
    var time: Time = defaults.time
    var showLevel: Boolean = defaults.showLevel
    var showNickname: Boolean = defaults.showNickname
    var showSpans: Boolean = defaults.showSpans
    var showThreads: Boolean = defaults.showThreads
    var showThreadIds: Boolean = defaults.showThreadIds

    /** Show `File.kt:42` of the logging call. Off by default: finding it costs a stack walk per record. */
    var showLocation: Boolean = defaults.showLocation
    var nicknames: Nicknames = defaults.nicknames
    var nicknameWidth: Int = defaults.nicknameWidth

    fun formatOptions() = FormatOptions(
        format, colors, time, showLevel, showNickname, showSpans, showThreads, showThreadIds, showLocation, nicknames, nicknameWidth,
    )

    protected fun loadFormat(o: FormatOptions) {
        format = o.format; colors = o.colors; time = o.time; showLevel = o.showLevel
        showNickname = o.showNickname; showSpans = o.showSpans; showThreads = o.showThreads
        showThreadIds = o.showThreadIds; showLocation = o.showLocation; nicknames = o.nicknames
        nicknameWidth = o.nicknameWidth
    }
}

/** `console { }`: a terminal on the JVM, Logcat on Android (where time and colors are Logcat's own). */
class ConsoleSettings : TextSinkSettings(FormatOptions()) {
    /** Write to standard error instead of standard output. Ignored on Android. */
    var stderr: Boolean = false

    override fun toSpec(): SinkSpec = ConsoleSpec(formatOptions(), stderr)
    override fun loadSpec(spec: SinkSpec) {
        if (spec !is ConsoleSpec) return
        loadFormat(spec.options)
        stderr = spec.stderr
    }
}

/** Builds filter rules: `"core" at Level.Debug`, `span("connect") at Level.Trace`. */
class RulesBuilder internal constructor(private val rules: MutableList<Rule>) {
    /** Records from [this] nickname, and everything under it, at [level] and above. */
    infix fun String.at(level: Level) = put(Rule(this, null, level))

    /** Records made inside spans named [name] (with these field values, if given). */
    fun span(name: String, vararg fields: Pair<String, Any?>, target: String? = null) =
        SpanTarget(target, SpanMatcher(name, fields.map { it.first to it.second.toString() }))

    infix fun SpanTarget.at(level: Level) = put(Rule(target, matcher, level))

    /** Adds rules written as text: `core=debug,[connect]=trace`. A bare level is ignored here; set `level` instead. */
    fun text(rules: String): List<String> {
        val parsed = RuleText.parse(rules)
        parsed.rules.forEach { put(it) }
        return parsed.errors
    }

    /** Removes rules for [target] (not span rules). */
    fun remove(target: String) {
        rules.removeAll { it.target == target && it.span == null }
    }

    fun clear() = rules.clear()

    private fun put(rule: Rule) {
        rules.removeAll { it.target == rule.target && it.span == rule.span }
        rules += rule
    }

    /** The left side of `span(...) at level`. */
    class SpanTarget internal constructor(internal val target: String?, internal val matcher: SpanMatcher)
}
