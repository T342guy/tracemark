// A small JSON reader for incoming OTLP requests. Objects become maps, arrays lists,
// numbers Double or Long; enough for OTLP and nothing more.
package dev.t342.tracemark.server

internal class JsonParser private constructor(private val text: String) {
    private var i = 0

    companion object {
        /** Parses [text]. Throws IllegalArgumentException on malformed input. */
        fun parse(text: String): Any? = JsonParser(text).run {
            val value = value()
            skipSpace()
            require(i == text.length) { "trailing data at $i" }
            value
        }
    }

    private fun value(): Any? {
        skipSpace()
        require(i < text.length) { "unexpected end" }
        return when (val c = text[i]) {
            '{' -> obj()
            '[' -> array()
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c.isDigit()) number() else throw IllegalArgumentException("unexpected '$c' at $i")
        }
    }

    private fun obj(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        i++
        skipSpace()
        if (peek() == '}') { i++; return map }
        while (true) {
            skipSpace()
            val key = string()
            skipSpace()
            expect(':')
            map[key] = value()
            skipSpace()
            if (peek() == ',') { i++; continue }
            expect('}')
            return map
        }
    }

    private fun array(): List<Any?> {
        val list = ArrayList<Any?>()
        i++
        skipSpace()
        if (peek() == ']') { i++; return list }
        while (true) {
            list += value()
            skipSpace()
            if (peek() == ',') { i++; continue }
            expect(']')
            return list
        }
    }

    private fun string(): String {
        expect('"')
        val sb = StringBuilder()
        while (true) {
            require(i < text.length) { "unterminated string" }
            when (val c = text[i++]) {
                '"' -> return sb.toString()
                '\\' -> {
                    when (val e = text[i++]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000c')
                        'u' -> { sb.append(text.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> sb.append(e)
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun number(): Any {
        val start = i
        while (i < text.length && (text[i].isDigit() || text[i] in "+-.eE")) i++
        val s = text.substring(start, i)
        return s.toLongOrNull() ?: s.toDouble()
    }

    private fun literal(word: String, value: Any?): Any? {
        require(text.startsWith(word, i)) { "bad literal at $i" }
        i += word.length
        return value
    }

    private fun skipSpace() {
        while (i < text.length && text[i].isWhitespace()) i++
    }

    private fun peek(): Char? = text.getOrNull(i)

    private fun expect(c: Char) {
        require(peek() == c) { "expected '$c' at $i" }
        i++
    }
}
