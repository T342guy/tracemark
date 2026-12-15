// ANSI escape codes for the colored terminal look.
package dev.t342.tracemark

internal object Ansi {
    const val RESET = "\u001b[0m"
    const val BOLD = "\u001b[1m"
    const val DIM = "\u001b[2m"
    const val ITALIC = "\u001b[3m"
    const val RED = "\u001b[31m"
    const val GREEN = "\u001b[32m"
    const val YELLOW = "\u001b[33m"
    const val BLUE = "\u001b[34m"
    const val MAGENTA = "\u001b[35m"
    const val CYAN = "\u001b[36m"

    fun level(level: Level): String = when (level) {
        Level.Trace -> MAGENTA
        Level.Debug -> BLUE
        Level.Info -> GREEN
        Level.Warn -> YELLOW
        Level.Error -> BOLD + RED
        Level.Off -> ""
    }
}

/** Wraps text in a style when [on]; a no-op otherwise, so formatters read the same either way. */
internal class Paint(private val on: Boolean) {
    fun style(text: String, code: String): String = if (on && code.isNotEmpty()) code + text + Ansi.RESET else text
    fun dim(text: String) = style(text, Ansi.DIM)
    fun bold(text: String) = style(text, Ansi.BOLD)
}
