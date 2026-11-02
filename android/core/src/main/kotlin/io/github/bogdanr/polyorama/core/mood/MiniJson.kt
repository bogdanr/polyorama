package io.github.bogdanr.polyorama.core.mood

/**
 * A small strict JSON reader for mood manifests (content packs v5): core is plain JVM with no
 * org.json. Objects become [LinkedHashMap] (key order kept), arrays [List], numbers [Double],
 * plus [String], [Boolean] and null. Errors carry the line and column, for people and agents.
 */
object MiniJson {
    class Error(msg: String) : Exception(msg)

    fun parse(text: String): Any? {
        val p = P(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i < text.length) p.fail("unexpected '${text[p.i]}' after the value")
        return v
    }

    /** [parse], which must give an object. */
    @Suppress("UNCHECKED_CAST")
    fun obj(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw Error("line 1: the top level must be an object { … }")

    /** Compact JSON for [v] (maps, lists, strings, numbers, booleans, null). */
    fun write(v: Any?): String = buildString { emit(v, this, HashMap()) }

    private fun emit(v: Any?, o: StringBuilder, numbers:MutableMap<Double,String>) {
        when (v) {
            null -> o.append("null")
            is String -> quote(v, o)
            is Boolean -> o.append(v)
            is Double -> if (v.isNaN() || v.isInfinite()) o.append("null")
                else if (v == Math.floor(v) && Math.abs(v) < 1e15) o.append(v.toLong()) else o.append(numbers[v] ?: v.toString().also { if(numbers.size<256)numbers[v]=it })
            is Float -> emit(v.toDouble(), o, numbers)
            is Number -> o.append(v.toString())
            is Map<*, *> -> {
                o.append('{')
                var first = true
                for ((k, x) in v) { if (!first) o.append(','); first = false; quote(k.toString(), o); o.append(':'); emit(x, o, numbers) }
                o.append('}')
            }
            is Iterable<*> -> {
                o.append('[')
                var first = true
                for (x in v) { if (!first) o.append(','); first = false; emit(x, o, numbers) }
                o.append(']')
            }
            else -> quote(v.toString(), o)
        }
    }

    private fun quote(s: String, o: StringBuilder) {
        o.append('"')
        for (ch in s) when (ch) {
            '"' -> o.append("\\\""); '\\' -> o.append("\\\\"); '\n' -> o.append("\\n"); '\r' -> o.append("\\r"); '\t' -> o.append("\\t")
            else -> if (ch < ' ') o.append(String.format("\\u%04x", ch.code)) else o.append(ch)
        }
        o.append('"')
    }

    private class P(val s: String) {
        var i = 0

        fun fail(msg: String): Nothing {
            val before = s.substring(0, minOf(i, s.length))
            val line = before.count { it == '\n' } + 1
            val col = i - (before.lastIndexOf('\n') + 1) + 1
            throw Error("line $line, column $col: $msg")
        }

        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(depth: Int): Any? {
            if (depth > 64) fail("nested too deeply")
            if (i >= s.length) fail("unexpected end of text")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c.isDigit()) num() else fail("unexpected '$c'")
            }
        }

        fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail("expected $w")
            i += w.length
            return v
        }

        fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a \"key\"")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':' after \"$k\"")
                i++; ws()
                m[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end of text in an object")
                when (s[i]) {
                    ',' -> { i++; ws(); if (i < s.length && s[i] == '}') fail("trailing comma") }
                    '}' -> { i++; return m }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                ws()
                l += value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end of text in a list")
                when (s[i]) {
                    ',' -> { i++; ws(); if (i < s.length && s[i] == ']') fail("trailing comma") }
                    ']' -> { i++; return l }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        fun str(): String {
            i++
            // Fast path: no escape before the closing quote (nearly every key and value).
            run {
                var j = i
                while (j < s.length) {
                    val c = s[j]
                    if (c == '"') { val r = s.substring(i, j); i = j + 1; return r }
                    if (c == '\\' || c < ' ') break
                    j++
                }
            }
            val o = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return o.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated string")
                        when (val e = s[i++]) {
                            '"' -> o.append('"'); '\\' -> o.append('\\'); '/' -> o.append('/')
                            'b' -> o.append('\b'); 'f' -> o.append('\u000c'); 'n' -> o.append('\n')
                            'r' -> o.append('\r'); 't' -> o.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("bad \\u escape")
                                o.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail("bad \\u escape"))
                                i += 4
                            }
                            else -> fail("bad escape \\$e")
                        }
                    }
                    c < ' ' -> { i--; fail("control character in a string (use \\n)") }
                    else -> o.append(c)
                }
            }
        }

        fun num(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            // Not toDoubleOrNull: on Android it runs a regex per number (most of a 10 s parse on p4).
            return try { java.lang.Double.parseDouble(s.substring(start, i)) } catch (_: NumberFormatException) { i = start; fail("bad number") }
        }
    }
}
