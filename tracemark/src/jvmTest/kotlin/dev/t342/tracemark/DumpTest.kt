// Dumps, default folders, the crash handler and the async queue.
package dev.t342.tracemark

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DumpTest {
    private val home: File = Files.createTempDirectory("tracemark-home").toFile()

    private fun <R> withHome(block: () -> R): R {
        val old = System.getProperty("user.home")
        System.setProperty("user.home", home.path)
        try {
            return block()
        } finally {
            System.setProperty("user.home", old)
        }
    }

    @Test
    fun dumpGoesToDocumentsByDefault() = withHome {
        Tracemark.install(Preset.Bare) {
            appName = "demo"
            ringBuffer(10)
        }
        Metrics.counter("dumps.test").inc(7)
        logger("core.X").info("before the dump", "id" to 1)
        val path = assertNotNull(Tracemark.dump())
        val file = File(path)
        assertEquals(File(home, "Documents/demo/logs"), file.parentFile)
        val text = file.readText()
        assertTrue(text.contains("app:       demo"))
        assertTrue(text.contains("dumps.test=7"))
        assertTrue(text.contains("core.X: before the dump id=1"))
        Metrics.clear()
    }

    @Test
    fun dumpToAStream() {
        Tracemark.install(Preset.Bare)
        val out = ByteArrayOutputStream()
        assertEquals("stream", Tracemark.dump(DumpTarget.Stream(out), reason = "test"))
        assertTrue(out.toString().contains("reason:    test"))
        assertTrue(out.toString().contains("no ring buffer"))
    }

    @Test
    fun customFolder() {
        Tracemark.install(Preset.Bare)
        val path = Tracemark.dump(DumpTarget.Custom(home.resolve("dumps").path))!!
        assertTrue(path.startsWith(home.resolve("dumps").path))
    }

    @Test
    fun crashHandlerLogsDumpsAndPassesOn() = withHome {
        val seen = mutableListOf<Throwable>()
        val original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> seen += e }
        try {
            Tracemark.install(Preset.Bare) {
                appName = "crashy"
                ringBuffer(10)
                dumpOnCrash = true
            }
            val boom = IllegalStateException("boom")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)
            assertEquals(listOf<Throwable>(boom), seen)
            val dump = File(home, "Documents/crashy/logs").listFiles()!!.single()
            assertTrue(dump.readText().contains("uncaught exception"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test
    fun asyncSinkFlushesInOrderAndCountsDrops() {
        val gate = CountDownLatch(1)
        val written = mutableListOf<String>()
        val slow = object : Sink {
            override fun write(record: Record) {
                gate.await()
                synchronized(written) { written += record.message }
            }
        }
        val async = AsyncSink(slow, 16)
        repeat(40) { i -> async.write(Record(0, 0, Level.Info, "n", "n", "m$i", emptyList(), emptyList(), "t", 1)) }
        gate.countDown()
        async.flush()
        async.write(Record(0, 0, Level.Info, "n", "n", "last", emptyList(), emptyList(), "t", 1))
        async.flush()
        async.close()
        assertTrue(written.first() == "m0")
        assertTrue(written.contains("dropped records: the queue was full"), written.toString())
        assertEquals("last", written.last())
    }
}
