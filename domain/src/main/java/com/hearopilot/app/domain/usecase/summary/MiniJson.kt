package com.hearopilot.app.domain.usecase.summary

/**
 * Minimal JSON reader for model output (the domain module has no JSON library).
 *
 * Objects become [Map], arrays [List], numbers [Double], plus [String], [Boolean] and null.
 * Duplicate keys keep the last value, like most JSON libraries.
 */
internal object MiniJson {

    class JsonParseException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skipWhitespace()
        val value = reader.readValue()
        reader.skipWhitespace()
        if (!reader.atEnd()) reader.fail("unexpected text after the JSON value")
        return value
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun atEnd() = i >= s.length

        fun fail(message: String): Nothing = throw JsonParseException("$message at position $i")

        fun skipWhitespace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun readValue(): Any? {
            if (atEnd()) fail("unexpected end of JSON")
            return when (val c = s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (c == '-' || c.isDigit()) readNumber() else fail("unexpected character '$c'")
            }
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            if (!s.startsWith(word, i)) fail("invalid literal")
            i += word.length
            return value
        }

        private fun readObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            i++ // {
            skipWhitespace()
            if (peek('}')) { i++; return map }
            while (true) {
                skipWhitespace()
                if (atEnd() || s[i] != '"') fail("expected a key")
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                map[key] = readValue()
                skipWhitespace()
                if (peek(',')) {
                    i++
                    skipWhitespace()
                    // Tolerate a trailing comma, which small models sometimes emit.
                    if (peek('}')) { i++; return map }
                    continue
                }
                expect('}')
                return map
            }
        }

        private fun readArray(): List<Any?> {
            val list = ArrayList<Any?>()
            i++ // [
            skipWhitespace()
            if (peek(']')) { i++; return list }
            while (true) {
                skipWhitespace()
                list.add(readValue())
                skipWhitespace()
                if (peek(',')) {
                    i++
                    skipWhitespace()
                    if (peek(']')) { i++; return list }
                    continue
                }
                expect(']')
                return list
            }
        }

        private fun readString(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                when (val c = s[i++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) fail("unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("invalid unicode escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail("invalid unicode escape")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> fail("invalid escape '\\$e'")
                        }
                    }
                    // Raw newlines inside strings are invalid JSON but common in model output.
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Double {
            val start = i
            if (peek('-')) i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDoubleOrNull() ?: fail("invalid number")
        }

        private fun peek(c: Char) = i < s.length && s[i] == c

        private fun expect(c: Char) {
            if (!peek(c)) fail("expected '$c'")
            i++
        }
    }
}
