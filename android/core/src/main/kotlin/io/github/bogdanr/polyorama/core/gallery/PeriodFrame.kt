package io.github.bogdanr.polyorama.core.gallery

/**
 * Period framing (art gallery v2): the frame a museum would give a work, from its date, school and
 * medium, for collections whose frame is `period`. A curator's rule of thumb, not a catalogue:
 *
 *  - photographs: thin black wood; prints and drawings: thin natural oak (both with their mat);
 *  - paintings before 1600: an Italian gilt *cassetta*;
 *  - 17th century: Dutch and Flemish works in black ebonised ripple frames, the rest in baroque gilding;
 *  - 18th century: baroque (Louis XIV/XV) gilding;
 *  - 1800–1869: carved gold;
 *  - 1870–1909: Impressionists in white-and-gold, the rest in carved gold;
 *  - from 1910: a quiet modern frame (black satin).
 */
object PeriodFrame {
    val MEDIA = listOf("painting", "photograph", "print", "drawing")
    val SCHOOLS = listOf("italian", "flemish", "dutch", "spanish", "french", "impressionist", "german", "british", "russian",
        "romanian", "american", "japanese", "other")

    /** Each frame's width when nothing says otherwise (fraction of the work's short side). */
    private val WIDTHS = mapOf(
        "black" to 0.04, "oak" to 0.05, "white" to 0.04, "gold" to 0.08, "flat" to 0.04, "none" to 0.0,
        "walnut" to 0.06, "silver" to 0.045, "shadowbox" to 0.06, "baroque" to 0.12,
        "ebony" to 0.09, "cassetta" to 0.1, "whitegold" to 0.06, "vignette" to 0.08,
    )

    fun width(style: String): Double = WIDTHS[style] ?: 0.05

    /** The first four-digit year in a museum date ("c. 1503–1519" -> 1503, "1830–32" -> 1830), or null. */
    fun year(text: String?): Int? = text?.let { Regex("(\\d{4})").find(it)?.groupValues?.get(1)?.toInt() }

    /** The frame style for a work; [school] and [medium] as in [SCHOOLS] and [MEDIA] (anything else: none given). */
    fun pick(year: Int?, school: String?, medium: String?): String {
        when (medium) {
            "photograph" -> return "black"
            "print", "drawing" -> return "oak"
        }
        val s = school?.lowercase()
        if (s == "impressionist") return "whitegold"
        val y = year ?: return "gold"
        return when {
            y < 1600 -> "cassetta"
            y < 1700 -> if (s == "dutch" || s == "flemish") "ebony" else "baroque"
            y < 1800 -> "baroque"
            y < 1870 -> "gold"
            y < 1910 -> "gold"
            else -> "black"
        }
    }

    /**
     * The liner a frame carries at its sight edge when it holds a painting (as real frames do: a
     * gilt fillet on baroque and Dutch frames, a linen liner on 19th-century ones): (style, width
     * as a fraction of the short side), style as in [ArtLook.SLIPS]. Not a separate choice.
     */
    fun slip(style: String): Pair<String, Double> = when (style) {
        "baroque", "ebony" -> "gilt" to 0.012
        "gold", "cassetta" -> "linen" to 0.02
        "whitegold", "oak", "walnut" -> "linen" to 0.015
        else -> "none" to 0.0
    }

    /** The width for [style] on a work of [medium]: photographs get a thinner moulding. */
    fun width(style: String, medium: String?): Double = if (medium == "photograph" && style == "black") 0.02 else width(style)
}
