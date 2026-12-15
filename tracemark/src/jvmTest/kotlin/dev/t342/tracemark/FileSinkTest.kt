// Log files: writing, size and daily rotation, pruning to `keep`, and JSON output.
package dev.t342.tracemark

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileSinkTest {
    private val dir: File = Files.createTempDirectory("tracemark-files").toFile()
    private var now = 1_797_268_831_412L // 2026-12-14T17:20:31.412Z

    private fun record(message: String) =
        Record(now, 0, Level.Info, "core.X", "core.X", message, listOf("n" to 1), emptyList(), "main", 1)

    private fun sink(rotate: Rotation, keep: Int = 2, format: Format = Format.Full) =
        FileSink(dir, "app", FormatOptions(format = format, time = Time.Utc), rotate, keep, immediateFlush = true, clock = { now })

    @Test
    fun writesPlainLines() {
        val s = sink(Rotation.Never)
        s.write(record("hello"))
        s.close()
        assertEquals("2026-12-14T17:20:31.412Z  INFO core.X: hello n=1\n", File(dir, "app.log").readText())
    }

    @Test
    fun rotatesBySizeAndKeepsOnlyTheNewest() {
        val s = sink(Rotation.Size(100), keep = 2)
        repeat(6) { i ->
            now += 1_000
            s.write(record("line $i"))
        }
        s.close()
        val rotated = s.rotatedFiles()
        assertEquals(2, rotated.size, "only `keep` rotated files remain: ${dir.list()?.toList()}")
        // About 45 bytes a line: two lines per file, so the current file holds lines 4 and 5.
        assertEquals(listOf("line 4", "line 5"), File(dir, "app.log").readLines().map { it.substringAfter(": ").substringBefore(" n=") })
        assertTrue(rotated.last().readText().contains("line 3"))
    }

    @Test
    fun rotatesDaily() {
        val s = sink(Rotation.Daily or Rotation.Size(1.megabytes))
        s.write(record("today"))
        now += 24 * 3_600_000L
        s.write(record("tomorrow"))
        s.close()
        assertEquals(1, s.rotatedFiles().size)
        assertTrue(s.rotatedFiles().single().readText().contains("today"))
        assertEquals(1, File(dir, "app.log").readLines().size)
    }

    @Test
    fun jsonFilesUseJsonl() {
        val s = sink(Rotation.Never, format = Format.Json)
        s.write(record("hi"))
        s.close()
        assertTrue(File(dir, "app.jsonl").readText().startsWith("{\"time\":"))
    }

    @Test
    fun fileSettingsThroughTheDsl() {
        Tracemark.install(Preset.Bare) {
            appName = "demo"
            file {
                directory = LogDirectory.Custom(dir.path)
                format = Format.Compact
                keep = 3
            }
        }
        logger("x").warn("through the dsl")
        assertEquals(File(dir, "demo.log"), Tracemark.fileSink!!.file)
        assertTrue(File(dir, "demo.log").readText().contains("W x: through the dsl"))
        Tracemark.update { file { keep = 4 } }
        Tracemark.update { removeSink("file") }
        assertEquals(null, Tracemark.fileSink)
    }
}
