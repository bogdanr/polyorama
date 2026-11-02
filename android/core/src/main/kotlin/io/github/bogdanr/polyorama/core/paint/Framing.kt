package io.github.bogdanr.polyorama.core.paint

/**
 * A saved painting framed round what was painted (plan v3, owner 2026-11-02): the gallery gets the
 * drawing with an even black margin, not a mostly empty wall with the drawing in a corner.
 */
object Framing {
    /** Margin round the painted box, a share of its larger side, and at least [MIN_MARGIN_PX]. */
    const val MARGIN = 0.08f
    const val MIN_MARGIN_PX = 48
    /** The frame is never smaller than this share of the wall's height, on either side. */
    const val MIN_SIDE = 0.25f

    /**
     * The crop for lit pixels within [minX]..[maxX], [minY]..[maxY] (inclusive) of a [w] x [h]
     * picture: left, top, right, bottom (exclusive). The whole picture when nothing is lit.
     */
    fun frame(minX: Int, minY: Int, maxX: Int, maxY: Int, w: Int, h: Int): IntArray {
        if (maxX < minX || maxY < minY) return intArrayOf(0, 0, w, h)
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        val m = maxOf((maxOf(bw, bh) * MARGIN).toInt(), MIN_MARGIN_PX)
        val min = (h * MIN_SIDE).toInt()
        fun span(lo: Int, hi: Int, size: Int): Pair<Int, Int> {
            var a = lo - m; var b = hi + 1 + m
            if (b - a < min) { val grow = min - (b - a); a -= grow / 2; b += grow - grow / 2 }
            // Slide back inside before cutting, so a drawing at the edge keeps its frame's size.
            if (a < 0) { b -= a; a = 0 }
            if (b > size) { a -= b - size; b = size }
            return maxOf(a, 0) to minOf(b, size)
        }
        val (l, r) = span(minX, maxX, w)
        val (t, b) = span(minY, maxY, h)
        return intArrayOf(l, t, r, b)
    }
}
