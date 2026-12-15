// Filtering: levels, nickname prefixes, span rules, text rules and verbosity flags.
package dev.t342.tracemark

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilterTest {
    private fun span(name: String, vararg fields: Field) = SpanInfo(name, fields.toList())

    @Test
    fun longestNicknamePrefixWins() {
        val filter = Filter(Level.Info, listOf(Rule("core", null, Level.Debug), Rule("core.delay", null, Level.Warn)))
        assertEquals(Level.Debug, filter.levelFor("core.BundleVerifier"))
        assertEquals(Level.Warn, filter.levelFor("core.delay.Clock"))
        assertEquals(Level.Info, filter.levelFor("app.Main"))
        assertEquals(Level.Info, filter.levelFor("corex.Thing"), "a prefix must end at a dot")
    }

    @Test
    fun shortNicknameCanBeMatchedExactly() {
        val filter = Filter(Level.Info, listOf(Rule("Verifier", null, Level.Trace)))
        assertEquals(Level.Trace, filter.levelFor("core.BundleVerifier", "Verifier"))
    }

    @Test
    fun spanRulesApplyInsideMatchingSpans() {
        val filter = Filter(Level.Info, listOf(Rule(null, SpanMatcher("connect", listOf("port" to "4318")), Level.Trace)))
        assertEquals(Level.Trace, filter.levelFor("core.Session", "core.Session", listOf(span("connect", "port" to 4318))))
        assertEquals(Level.Info, filter.levelFor("core.Session", "core.Session", listOf(span("connect", "port" to 80))))
        assertEquals(Level.Info, filter.levelFor("core.Session", "core.Session", emptyList()))
    }

    @Test
    fun textRulesParseLikeRustLog() {
        val parsed = RuleText.parse("warn, core=debug,core.BundleVerifier=trace,[connect]=trace,app[connect{port=4318,host=a}]=debug,net")
        assertEquals(Level.Warn, parsed.level)
        assertEquals(emptyList(), parsed.errors)
        assertEquals(
            listOf(
                Rule("core", null, Level.Debug),
                Rule("core.BundleVerifier", null, Level.Trace),
                Rule(null, SpanMatcher("connect"), Level.Trace),
                Rule("app", SpanMatcher("connect", listOf("port" to "4318", "host" to "a")), Level.Debug),
                Rule("net", null, Level.Trace),
            ),
            parsed.rules,
        )
    }

    @Test
    fun badTextRulesAreReportedNotThrown() {
        val parsed = RuleText.parse("core=loud,[open=debug,=info")
        assertNull(parsed.level)
        assertEquals(3, parsed.errors.size)
        assertTrue(parsed.rules.isEmpty())
    }

    @Test
    fun verbosityFlagsStepThroughLevels() {
        assertEquals(Level.Info, Verbosity.fromFlags())
        assertEquals(Level.Debug, Verbosity.fromFlags(verbose = 1))
        assertEquals(Level.Trace, Verbosity.fromFlags(verbose = 5))
        assertEquals(Level.Warn, Verbosity.fromFlags(quiet = 1))
        assertEquals(Level.Off, Verbosity.fromFlags(quiet = 3))
        assertEquals(Level.Off, Verbosity.fromFlags(quiet = 9))
    }

    @Test
    fun offLetsNothingThrough() {
        assertTrue(!passes(Level.Error, Level.Off))
        assertTrue(passes(Level.Error, Level.Error))
        assertTrue(!passes(Level.Debug, Level.Info))
    }
}
