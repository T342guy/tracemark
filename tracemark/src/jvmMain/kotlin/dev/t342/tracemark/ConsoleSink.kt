// The terminal sink: colored tracing-style lines on standard output or standard error.
package dev.t342.tracemark

import java.io.PrintStream

/** Writes formatted lines to the terminal, colored when the terminal supports it. */
internal class ConsoleSink(private val options: FormatOptions, stderr: Boolean) : Sink {
    private val out: PrintStream = if (stderr) System.err else System.out
    private val ansi = when (options.colors) {
        Colors.Always -> true
        Colors.Never -> false
        Colors.Auto -> Terminal.supportsColor()
    }

    override fun write(record: Record) {
        val text = TextFormatter.format(record, options, ansi)
        // One print call per record so lines from different threads never interleave.
        synchronized(out) { out.print(text + "\n") }
    }

    override fun flush() = out.flush()
}

/** Terminal detection, shared with tracemark-server. */
object Terminal {
    /**
     * Colors on when output is an interactive terminal and `NO_COLOR` is not set.
     * `FORCE_COLOR` or `CLICOLOR_FORCE` turn them on anyway, for piped output that ends in a terminal (such as `gradle run`).
     */
    fun supportsColor(): Boolean {
        if (!System.getenv("NO_COLOR").isNullOrEmpty()) return false
        if (!System.getenv("FORCE_COLOR").isNullOrEmpty() || System.getenv("CLICOLOR_FORCE").let { it != null && it != "0" }) return true
        if (System.getenv("TERM") == "dumb") return false
        return isInteractive()
    }

    /** True when standard output is an interactive terminal, not a pipe or a file. */
    fun isInteractive(): Boolean {
        val console = System.console() ?: return false
        // From Java 22, System.console() is non-null even when redirected; isTerminal() tells the truth.
        return try {
            console.javaClass.getMethod("isTerminal").invoke(console) as Boolean
        } catch (_: ReflectiveOperationException) {
            true
        }
    }
}
