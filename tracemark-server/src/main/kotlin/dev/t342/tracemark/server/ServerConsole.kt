// Where the server prints: log lines scroll, and in an interactive terminal a footer listing
// connected apps stays on the bottom line.
package dev.t342.tracemark.server

import java.io.PrintStream

/**
 * Prints lines to [out]. With a [footer], the bottom line shows its text: each new line erases
 * the footer, prints, and draws it again underneath. Without one it just prints. Thread-safe.
 */
class ServerConsole(private val out: PrintStream, private val footer: (() -> String)? = null) {
    private var drawn = false

    /** Prints [text], which may span several lines, above the footer. */
    fun line(text: String) = synchronized(this) {
        erase()
        out.println(text)
        draw()
    }

    /** Draws the footer again, so times such as `2s ago` stay current. */
    fun redraw() {
        if (footer == null) return
        synchronized(this) {
            erase()
            draw()
        }
    }

    /** Removes the footer for good, as the server stops. */
    fun close() = synchronized(this) {
        erase()
        out.flush()
    }

    private fun erase() {
        if (drawn) out.print("\r$CLEAR_LINE")
        drawn = false
    }

    private fun draw() {
        val text = footer?.invoke() ?: return
        // With autowrap off, a footer wider than the terminal is cut at the edge instead of
        // wrapping onto a second line that the next erase would leave behind.
        out.print("$NO_WRAP$text$RESET$WRAP")
        out.flush()
        drawn = true
    }

    private companion object {
        const val CLEAR_LINE = "\u001b[2K"
        const val NO_WRAP = "\u001b[?7l"
        const val WRAP = "\u001b[?7h"
        const val RESET = "\u001b[0m"
    }
}
