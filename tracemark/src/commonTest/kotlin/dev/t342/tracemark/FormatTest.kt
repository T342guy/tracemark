// Exact output of every format, with and without colors.
package dev.t342.tracemark

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FormatTest {
    // 2026-12-14T17:20:31.412Z
    private val time = 1_797_268_831_412L

    private fun record(
        level: Level = Level.Info,
        message: String = "verified bundle",
        fields: List<Field> = listOf("id" to 42, "reason" to "clock moved back"),
        spans: List<SpanInfo> = listOf(SpanInfo("connect", listOf("port" to 4318)), SpanInfo("verify", emptyList())),
    ) = Record(time, 12_345_000_000, level, "core.BundleVerifier", "core.BundleVerifier", message, fields, spans, "main", 1)

    private fun plain(format: Format, time: Time = Time.Utc, vararg tweak: (FormatOptions) -> FormatOptions): String {
        var o = FormatOptions(format = format, time = time)
        tweak.forEach { o = it(o) }
        return TextFormatter.format(record(), o, ansi = false)
    }

    @Test
    fun timeIsFormattedInUtc() {
        assertEquals("2026-12-14T17:20:31.412Z", TimeText.utc(time))
        assertEquals("1970-01-01T00:00:00.000Z", TimeText.utc(0))
        assertEquals("1969-12-31T23:59:59.999Z", TimeText.utc(-1))
        assertEquals("2000-02-29T12:00:00.000Z", TimeText.utc(951_825_600_000))
    }

    @Test
    fun durations() {
        assertEquals("512ns", TimeText.duration(512))
        assertEquals("3.2µs", TimeText.duration(3_250))
        assertEquals("8.1ms", TimeText.duration(8_190_000))
        assertEquals("1.25s", TimeText.duration(1_250_000_000))
        assertEquals("2m05s", TimeText.duration(125_000_000_000))
    }

    @Test
    fun fullFormat() {
        assertEquals(
            "2026-12-14T17:20:31.412Z  INFO connect{port=4318}:verify core.BundleVerifier: verified bundle id=42 reason=\"clock moved back\"",
            plain(Format.Full),
        )
    }

    @Test
    fun fullFormatOptions() {
        assertEquals(
            "ERROR main#1 BundleVerifier:   verified bundle id=42 reason=\"clock moved back\"",
            TextFormatter.format(
                record(level = Level.Error, spans = emptyList()),
                FormatOptions(time = Time.None, showThreads = true, showThreadIds = true, nicknames = Nicknames.Short, nicknameWidth = 16),
                ansi = false,
            ),
        )
        assertEquals("   12.345s  INFO verified bundle id=42 reason=\"clock moved back\"",
            plain(Format.Full, Time.Uptime, { it.copy(showSpans = false, showNickname = false) }))
    }

    @Test
    fun compactFormat() {
        assertEquals(
            "17:20:31.412 I connect:verify core.BundleVerifier: verified bundle id=42 reason=\"clock moved back\"",
            plain(Format.Compact),
        )
    }

    @Test
    fun prettyFormat() {
        assertEquals(
            """
            2026-12-14T17:20:31.412Z  INFO core.BundleVerifier: verified bundle
                id: 42
                reason: "clock moved back"
                in verify
                in connect with port: 4318

            """.trimIndent(),
            plain(Format.Pretty),
        )
    }

    @Test
    fun jsonFormat() {
        assertEquals(
            """{"time":"2026-12-14T17:20:31.412Z","level":"INFO","nickname":"core.BundleVerifier","message":"verified bundle",""" +
                """"fields":{"id":42,"reason":"clock moved back"},"spans":[{"name":"connect","fields":{"port":4318}},{"name":"verify"}],"thread":"main"}""",
            plain(Format.Json),
        )
    }

    @Test
    fun jsonEscapesStrings() {
        val out = StringBuilder()
        Json.string(out, "a\"b\\c\nd\u0001")
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001\"", out.toString())
    }

    @Test
    fun valuesAreQuotedOnlyWhenNeeded() {
        assertEquals("42", TextFormatter.value(42))
        assertEquals("plain", TextFormatter.value("plain"))
        assertEquals("\"two words\"", TextFormatter.value("two words"))
        assertEquals("\"\"", TextFormatter.value(""))
        assertEquals("\"a=b\"", TextFormatter.value("a=b"))
        assertEquals("null", TextFormatter.value(null))
    }

    @Test
    fun colorsWrapTheParts() {
        val colored = TextFormatter.format(record(), FormatOptions(time = Time.Utc), ansi = true)
        assertTrue(colored.contains(Ansi.GREEN + " INFO" + Ansi.RESET))
        assertTrue(colored.contains(Ansi.CYAN + "core.BundleVerifier:" + Ansi.RESET))
        assertTrue(colored.contains(Ansi.BOLD + "connect" + Ansi.RESET))
        assertEquals(plain(Format.Full), colored.replace(Regex("\u001b\\[[0-9;]*m"), ""))
    }

    @Test
    fun errorsPrintTheirStackTraceBelow() {
        val r = Record(time, 0, Level.Error, "x", "x", "failed", emptyList(), emptyList(), "main", 1, cause = IllegalStateException("boom"))
        val lines = TextFormatter.format(r, FormatOptions(time = Time.None), ansi = false).lines()
        assertEquals("ERROR x: failed", lines[0])
        assertTrue(lines[1].startsWith("    java.lang.IllegalStateException: boom") || lines[1].startsWith("    IllegalStateException: boom"))
    }
}
