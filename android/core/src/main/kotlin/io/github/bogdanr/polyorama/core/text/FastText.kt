package io.github.bogdanr.polyorama.core.text

import java.net.URLDecoder

/**
 * Plain-text helpers for the files read at startup (fast start). On the projectors the agent runs
 * without ahead-of-time compilation, and Kotlin's general helpers were the startup's hot spots
 * (boot profile, p4 2026-11-02): `lines()` took 1.1 s on a 22 KB file, `toDoubleOrNull()` runs a
 * regex per call. These give the same results for the inputs our files hold.
 */
object FastText {
    /** [s] split at '\n' (a trailing '\r' dropped from each line), like `lines()`. */
    fun lines(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (true) {
            val j = s.indexOf('\n', i)
            val end = if (j < 0) s.length else j
            val e = if (end > i && s[end - 1] == '\r') end - 1 else end
            out += s.substring(i, e)
            if (j < 0) break
            i = j + 1
        }
        return out
    }

    /** `toDoubleOrNull()` without the regex: null for anything [java.lang.Double.parseDouble] refuses or that is not plain decimal. */
    fun double(s: String?): Double? {
        if (s.isNullOrEmpty()) return null
        for (c in s) if (!(c in '0'..'9' || c == '.' || c == '-' || c == '+' || c == 'e' || c == 'E')) return null
        return try { java.lang.Double.parseDouble(s) } catch (_: NumberFormatException) { null }
    }

    /** `URLDecoder.decode(s, "UTF-8")`, skipped when there is nothing to decode. */
    fun urlDecode(s: String): String =
        if (s.indexOf('%') < 0 && s.indexOf('+') < 0) s else URLDecoder.decode(s, "UTF-8")
}
