// Parses filter rules written as text, for environment variables and config files:
// `info,core=debug,core.BundleVerifier=trace,[connect]=trace,core[connect{port=4318}]=debug`.
package dev.t342.tracemark

/** Result of parsing rule text: the default level if one was given, the rules, and any parts that were ignored. */
class ParsedRules(val level: Level?, val rules: List<Rule>, val errors: List<String>)

object RuleText {
    /**
     * Parses comma-separated directives, the syntax of tracing's `RUST_LOG`:
     * - `debug`: the default level;
     * - `core=debug`: a nickname prefix;
     * - `core`: a nickname prefix at Trace;
     * - `[connect]=trace`, `[connect{port=4318}]=trace`, `core[connect]=trace`: inside matching spans.
     * Bad directives are skipped and reported in [ParsedRules.errors] instead of throwing.
     */
    fun parse(text: String): ParsedRules {
        var level: Level? = null
        val rules = mutableListOf<Rule>()
        val errors = mutableListOf<String>()
        for (raw in splitTopLevel(text)) {
            val part = raw.trim()
            if (part.isEmpty()) continue
            val eq = part.lastIndexOf('=')
            val bracketEnd = part.lastIndexOf(']')
            val hasLevel = eq > bracketEnd
            val left = if (hasLevel) part.substring(0, eq).trim() else part
            val parsedLevel = if (hasLevel) Level.parse(part.substring(eq + 1)) else Level.Trace
            if (parsedLevel == null) {
                errors += "unknown level in \"$part\""
                continue
            }
            if (!hasLevel) {
                val bare = Level.parse(part)
                if (bare != null) {
                    level = bare
                    continue
                }
            }
            val open = left.indexOf('[')
            if (open < 0) {
                if (left.isEmpty()) errors += "missing nickname in \"$part\"" else rules += Rule(left, null, parsedLevel)
                continue
            }
            if (!left.endsWith("]")) {
                errors += "unclosed span in \"$part\""
                continue
            }
            val matcher = parseSpan(left.substring(open + 1, left.length - 1))
            if (matcher == null) {
                errors += "bad span in \"$part\""
                continue
            }
            rules += Rule(left.substring(0, open).ifEmpty { null }, matcher, parsedLevel)
        }
        return ParsedRules(level, rules, errors)
    }

    /** `connect` or `connect{port=4318,host=x}`. */
    private fun parseSpan(text: String): SpanMatcher? {
        val brace = text.indexOf('{')
        if (brace < 0) return if (text.isBlank()) null else SpanMatcher(text.trim())
        if (!text.endsWith("}")) return null
        val name = text.substring(0, brace).trim()
        if (name.isEmpty()) return null
        val fields = text.substring(brace + 1, text.length - 1).split(',').filter { it.isNotBlank() }.map {
            val kv = it.split('=', limit = 2)
            if (kv.size != 2) return null
            kv[0].trim() to kv[1].trim().removeSurrounding("\"")
        }
        return SpanMatcher(name, fields)
    }

    /** Splits on commas that are not inside `[...]`, so span fields can use commas. */
    private fun splitTopLevel(text: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        for ((i, c) in text.withIndex()) {
            when (c) {
                '[' -> if (text.indexOf(']', i) >= 0) depth++
                ']' -> depth--
                ',' -> if (depth <= 0) {
                    parts += text.substring(start, i)
                    start = i + 1
                }
            }
        }
        parts += text.substring(start)
        return parts
    }
}
