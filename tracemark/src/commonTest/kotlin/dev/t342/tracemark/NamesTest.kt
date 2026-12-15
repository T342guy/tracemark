// Nicknames: derived from classes, shown full, short or abbreviated.
package dev.t342.tracemark

import kotlin.test.Test
import kotlin.test.assertEquals

class NamesTest {
    @Test
    fun rootPackageIsStripped() {
        assertEquals("core.BundleVerifier", Names.derive("org.quitlock.core.BundleVerifier", listOf("org", "org.quitlock")))
        assertEquals("com.other.Thing", Names.derive("com.other.Thing", listOf("org.quitlock")))
        assertEquals("org.quitlockx.A", Names.derive("org.quitlockx.A", listOf("org.quitlock")))
    }

    @Test
    fun displayStyles() {
        assertEquals("core.BundleVerifier", Names.display("core.BundleVerifier", Nicknames.Full))
        assertEquals("BundleVerifier", Names.display("core.BundleVerifier", Nicknames.Short))
        assertEquals("c.d.Clock", Names.display("core.delay.Clock", Nicknames.Abbreviated))
        assertEquals("Main", Names.display("Main", Nicknames.Abbreviated))
    }

    @Test
    fun loggerForClassUsesInstalledRootPackage() {
        Tracemark.install(Preset.Bare) { rootPackage("dev.t342") }
        assertEquals("tracemark.NamesTest", logger<NamesTest>().name)
        assertEquals("Short", logger<NamesTest>("Short").nickname)
        Tracemark.update { rootPackage("dev.t342.tracemark") }
        assertEquals("NamesTest", logger<NamesTest>().name)
    }
}
