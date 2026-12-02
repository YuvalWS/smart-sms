package app.smsmanager.engine.forward

/** A strict JSON check (kotlinx's tree reader tolerates unquoted values, which a receiver would not). */
object StrictJson {
    private val NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")

    fun isNumber(s: String) = NUMBER.matches(s)

    fun escape(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }

    fun quote(s: String) = "\"" + escape(s) + "\""

    fun isValid(text: String): Boolean = Reader(text).let { r -> r.value(0) && r.atEnd() }

    private const val MAX_DEPTH = 64

    private class Reader(private val s: String) {
        private var i = 0

        fun atEnd(): Boolean {
            skip()
            return i == s.length
        }

        private fun skip() {
            while (i < s.length && s[i] in " \t\r\n") i++
        }

        private fun eat(ch: Char): Boolean {
            skip()
            if (i < s.length && s[i] == ch) {
                i++
                return true
            }
            return false
        }

        fun value(depth: Int): Boolean {
            if (depth > MAX_DEPTH) return false
            skip()
            if (i >= s.length) return false
            return when (s[i]) {
                '{' -> container('}', depth) { string() && eat(':') && value(depth + 1) }
                '[' -> container(']', depth) { value(depth + 1) }
                '"' -> string()
                else -> literal()
            }
        }

        private inline fun container(close: Char, depth: Int, item: () -> Boolean): Boolean {
            i++
            if (eat(close)) return true
            while (true) {
                if (!item()) return false
                if (eat(close)) return true
                if (!eat(',')) return false
            }
        }

        private fun string(): Boolean {
            if (!eat('"')) return false
            while (i < s.length) {
                val ch = s[i++]
                when {
                    ch == '"' -> return true
                    ch < ' ' -> return false
                    ch == '\\' -> {
                        if (i >= s.length) return false
                        val e = s[i++]
                        if (e == 'u') {
                            if (i + 4 > s.length || !s.substring(i, i + 4).all { it.digitToIntOrNull(16) != null }) {
                                return false
                            }
                            i += 4
                        } else if (e !in "\"\\/bfnrt") {
                            return false
                        }
                    }
                }
            }
            return false
        }

        private fun literal(): Boolean {
            val start = i
            while (i < s.length && s[i] !in " \t\r\n,]}") i++
            val word = s.substring(start, i)
            return word == "true" || word == "false" || word == "null" || isNumber(word)
        }
    }
}
