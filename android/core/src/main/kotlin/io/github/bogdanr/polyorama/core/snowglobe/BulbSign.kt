package io.github.bogdanr.polyorama.core.snowglobe

/**
 * The New Year's sign of light bulbs over the square (plan snow-globe v1, SG9): the coming year ("2027") in a 5 x 7
 * grid of bulbs per letter, the countdown's last ten seconds, and the wish "LA MULTI ANI" after midnight.
 */
object BulbSign {
    const val ROWS = 7
    const val COLS = 5

    /** Rows top to bottom; bit 4 is the left column. */
    private val GLYPHS: Map<Char, IntArray> = mapOf(
        '0' to intArrayOf(0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E),
        '1' to intArrayOf(0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E),
        '2' to intArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F),
        '3' to intArrayOf(0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E),
        '4' to intArrayOf(0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02),
        '5' to intArrayOf(0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E),
        '6' to intArrayOf(0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E),
        '7' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08),
        '8' to intArrayOf(0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E),
        '9' to intArrayOf(0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C),
        'A' to intArrayOf(0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
        'I' to intArrayOf(0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E),
        'L' to intArrayOf(0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F),
        'M' to intArrayOf(0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11),
        'N' to intArrayOf(0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11),
        'T' to intArrayOf(0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04),
        // Ț: a shorter T and its comma, a bulb under it (the sign has seven rows).
        'Ț' to intArrayOf(0x1F, 0x04, 0x04, 0x04, 0x04, 0x00, 0x04),
        'U' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
        '!' to intArrayOf(0x04, 0x04, 0x04, 0x04, 0x04, 0x00, 0x04),
        ' ' to intArrayOf(0, 0, 0, 0, 0, 0, 0),
    )

    /** The width of [text] in bulb columns (one empty column between letters). */
    fun width(text: String): Int = if (text.isEmpty()) 0 else text.length * (COLS + 1) - 1

    /**
     * Every bulb of [text]: [out] is called with its column, its row (0 = top) and whether it is lit. Letters the sign
     * has no bulbs for are left blank.
     */
    inline fun bulbs(text: String, out: (col: Int, row: Int, lit: Boolean) -> Unit) {
        for ((i, ch) in text.withIndex()) {
            val g = glyph(ch)
            for (r in 0 until ROWS) for (c in 0 until COLS) out(i * (COLS + 1) + c, r, g != null && (g[r] shr (COLS - 1 - c)) and 1 == 1)
        }
    }

    fun glyph(ch: Char): IntArray? = GLYPHS[if (ch == 'ţ' || ch == 'Ţ' || ch == 'ț') 'Ț' else ch.uppercaseChar()]

    /** The wish, in Romanian with its Ț. */
    const val WISH = "LA MULȚI ANI!"

    /** The year the New Year days are about: the coming one in December, this one in January. */
    fun year(epochMs: Long, tz: java.util.TimeZone): Int {
        val c = java.util.Calendar.getInstance(tz).apply { timeInMillis = epochMs }
        return c.get(java.util.Calendar.YEAR) + if (c.get(java.util.Calendar.MONTH) == java.util.Calendar.DECEMBER) 1 else 0
    }
}
