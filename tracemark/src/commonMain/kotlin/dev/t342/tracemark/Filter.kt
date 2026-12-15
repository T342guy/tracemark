// Decides which records get through: a default level plus rules per nickname
// and per span, like tracing's EnvFilter.
package dev.t342.tracemark

/**
 * Matches spans by name and, optionally, by field values (compared as text).
 * A record made inside a matching span is filtered by the rule's level.
 */
data class SpanMatcher(val name: String, val fields: List<Pair<String, String>> = emptyList()) {
    internal fun matches(span: SpanInfo): Boolean =
        span.name == name && fields.all { (key, value) -> span.fields.any { it.first == key && it.second.toString() == value } }

    override fun toString(): String =
        if (fields.isEmpty()) "[$name]" else "[$name{${fields.joinToString(",") { "${it.first}=${it.second}" }}}]"
}

/**
 * One filter rule. [target] is a nickname prefix (null: every logger); [span] limits the rule
 * to records inside a matching span (null: anywhere).
 */
data class Rule(val target: String?, val span: SpanMatcher?, val level: Level) {
    override fun toString(): String = (target ?: "") + (span?.toString() ?: "") + "=" + level.label.lowercase()
}

/** A default [level] and the [rules] that refine it. */
data class Filter(val level: Level, val rules: List<Rule> = emptyList()) {
    private val targetRules = rules.filter { it.span == null && it.target != null }
    private val spanRules = rules.filter { it.span != null }

    internal val hasSpanRules: Boolean get() = spanRules.isNotEmpty()

    /**
     * The level for a logger, ignoring span rules: the rule with the longest matching
     * nickname prefix wins; [nickname] (a short display name) can also be matched exactly.
     */
    fun levelFor(name: String, nickname: String = name): Level {
        var best: Rule? = null
        for (rule in targetRules) {
            val target = rule.target ?: continue
            if (Names.covers(target, name) || target == nickname) {
                if (best == null || target.length > best.target!!.length) best = rule
            }
        }
        return best?.level ?: level
    }

    /** The level for a record from [name] made inside [spans]: a matching span rule overrides the nickname level. */
    fun levelFor(name: String, nickname: String, spans: List<SpanInfo>): Level {
        if (spanRules.isEmpty() || spans.isEmpty()) return levelFor(name, nickname)
        var result: Level? = null
        for (rule in spanRules) {
            val target = rule.target
            if (target != null && !Names.covers(target, name) && target != nickname) continue
            if (spans.any { rule.span!!.matches(it) }) {
                if (result == null || rule.level < result) result = rule.level
            }
        }
        return result ?: levelFor(name, nickname)
    }

    /** The most detailed level any span rule can enable, or null if there are none. */
    internal fun mostVerboseSpanLevel(): Level? = spanRules.minOfOrNull { it.level }

    override fun toString(): String = (listOf(level.label.lowercase()) + rules.map { it.toString() }).joinToString(",")
}

/** True if a record at [level] passes a filter set to [threshold]. */
internal fun passes(level: Level, threshold: Level): Boolean = threshold != Level.Off && level >= threshold
