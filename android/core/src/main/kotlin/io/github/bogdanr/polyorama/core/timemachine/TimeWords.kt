package io.github.bogdanr.polyorama.core.timemachine

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * How the time machine says how far a time is from today (plan time-machine v1), in the wall's
 * language: "acum 66 de milioane de ani", "acum 676 de ani", "astăzi", "peste 324 de ani".
 * English and Romanian; any other language reads English.
 */
object TimeWords {
    /** [n] with thin groups of three: 20 000 (ro), 20,000 (en). */
    fun grouped(n: Long, lang: String): String {
        val s = abs(n).toString()
        val sep = if (lang == "ro") ' ' else ','
        val b = StringBuilder()
        for ((i, c) in s.withIndex()) {
            if (i > 0 && (s.length - i) % 3 == 0) b.append(sep)
            b.append(c)
        }
        return b.toString()
    }

    /** Romanian puts "de" between a number and its noun when the number ends in 00 or 20..99. */
    fun roDe(n: Long): Boolean = (abs(n) % 100).let { it == 0L || it >= 20 }

    /** "ani" with its number, Romanian: "1 an", "15 ani", "676 de ani". */
    private fun roYears(n: Long): String = when {
        n == 1L -> "1 an"
        roDe(n) -> "${grouped(n, "ro")} de ani"
        else -> "${grouped(n, "ro")} ani"
    }

    /** The years as a count, with millions spoken: "66 de milioane de ani", "20 000 de ani"; en: "66 million years". */
    fun years(n: Long, lang: String): String {
        val a = abs(n)
        if (a >= 1_000_000 && a % 1_000_000 == 0L) {
            val m = a / 1_000_000
            return if (lang == "ro") {
                if (m == 1L) "un milion de ani" else "$m${if (roDe(m)) " de" else ""} milioane de ani"
            } else "$m million years"
        }
        return if (lang == "ro") roYears(a) else if (a == 1L) "1 year" else "${grouped(a, lang)} years"
    }

    /** Where a time is from today: [ago] years before it (negative = after). */
    fun fromNow(ago: Long, lang: String): String = when {
        ago == 0L -> if (lang == "ro") "astăzi" else "today"
        ago > 0 -> if (lang == "ro") "acum ${years(ago, lang)}" else "${years(ago, lang)} ago"
        else -> if (lang == "ro") "peste ${years(ago, lang)}" else "${years(ago, lang)} from now"
    }

    /**
     * The counter in flight: the digits it shows for [ago] years. Far away the last digits would be
     * a blur nobody reads, so the number is rounded to three leading figures (12 400 000, 3 150, 87).
     */
    fun counterValue(ago: Double): Long {
        val a = abs(ago)
        if (a < 1000) return a.roundToLong()
        var unit = 1L
        while (a / unit >= 1000) unit *= 10
        return (a / unit).roundToLong() * unit
    }
}
