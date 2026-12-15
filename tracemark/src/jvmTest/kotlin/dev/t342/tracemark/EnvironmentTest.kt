// Rules from TRACEMARK_LOG (here through its system property, -Dtracemark.log) override code settings.
package dev.t342.tracemark

import kotlin.test.Test
import kotlin.test.assertEquals

class EnvironmentTest {
    @Test
    fun environmentRulesWinAndBadOnesAreReported() {
        System.setProperty("tracemark.log", "warn,core=trace,core=loud")
        try {
            Tracemark.install(Preset.Bare) {
                level = Level.Info
                ringBuffer(10)
                fromEnvironment()
            }
            logger("app").info("hidden: env set warn")
            logger("core.X").trace("shown: env rule")
            val messages = Tracemark.ringBuffer!!.snapshot().map { it.message to it.field("reason") }
            assertEquals(Level.Warn, Tracemark.level)
            assertEquals(
                listOf("ignored a filter rule" to "TRACEMARK_LOG: unknown level in \"core=loud\"", "shown: env rule" to null),
                messages,
            )
        } finally {
            System.clearProperty("tracemark.log")
        }
    }
}
