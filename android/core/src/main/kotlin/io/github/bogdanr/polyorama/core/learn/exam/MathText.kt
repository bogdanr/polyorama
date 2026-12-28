package io.github.bogdanr.polyorama.core.learn.exam

/**
 * Maths as the exam prints it, in one line of markup: `{3/4}` a fraction, `√{12}` a root, `^{5}` a power. A fraction's
 * parts may hold more markup (`{3√{2}/2}`). [parse] gives the wall what to draw, [plain] one line of text for the web.
 */
object MathText {
    sealed class Node {
        data class Txt(val s: String) : Node()
        data class Frac(val top: List<Node>, val bottom: List<Node>) : Node()
        data class Root(val body: List<Node>) : Node()
        data class Sup(val body: List<Node>) : Node()
    }

    fun parse(s: String): List<Node> = Reader(s).list(top = true)

    private class Reader(val s: String) {
        var i = 0
        fun list(top: Boolean = false): List<Node> {
            val out = ArrayList<Node>()
            val sb = StringBuilder()
            fun flush() { if (sb.isNotEmpty()) { out += Node.Txt(sb.toString()); sb.clear() } }
            while (i < s.length) {
                val ch = s[i]
                val next = s.getOrNull(i + 1)
                when {
                    !top && (ch == '}' || ch == '/') -> { flush(); return out }
                    (ch == '√' || ch == '^') && next == '{' -> {
                        flush(); i += 2
                        val body = list()
                        close()
                        out += if (ch == '√') Node.Root(body) else Node.Sup(body)
                    }
                    ch == '{' -> {
                        flush(); i++
                        val a = list()
                        require(s.getOrNull(i) == '/') { "a fraction without its line: $s" }
                        i++
                        val b = list()
                        close()
                        out += Node.Frac(a, b)
                    }
                    else -> { sb.append(ch); i++ }
                }
            }
            require(top) { "an open brace: $s" }
            flush()
            return out
        }
        private fun close() { require(s.getOrNull(i) == '}') { "an open brace: $s" }; i++ }
    }

    fun plain(s: String): String = plain(parse(s))

    private fun plain(ns: List<Node>): String = ns.joinToString("") { n ->
        when (n) {
            is Node.Txt -> n.s
            is Node.Frac -> "${group(n.top)}/${group(n.bottom)}"
            is Node.Root -> "√${group(n.body)}"
            is Node.Sup -> "^${group(n.body)}"
        }
    }

    private fun group(ns: List<Node>): String = plain(ns).let { p -> if (p.all { it.isLetterOrDigit() || it == '√' || it == ',' || it == '.' }) p else "($p)" }
}
