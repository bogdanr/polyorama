package io.github.bogdanr.polyorama.core.paint

/**
 * How a new line of light lies on what is already painted (owner 2026-12-24: "when many colours are
 * added it turns white, and then other colours over that white do nothing; the children like the
 * white but want to paint over it").
 *
 * Light adds up: each channel keeps the brighter of the two (MAX), so crossings brighten and a few
 * colours make white. But MAX alone only ever goes up: over white every colour is already there and
 * nothing is left to add. So a colour with nothing to add ([covers]) is laid over instead, like
 * paint, and the mixing starts again from it. Every new line shows: it brightens or it covers.
 *
 * One line is one layer: which of the two it does at a spot is decided when it first gets there, or a
 * crossing would brighten and be covered by the same line a few pixels on. The canvas's shader
 * (agent `PaintRenderer`, LAYER_FS) does this per pixel, with this rule and these numbers; its alpha
 * keeps the last line that was there ([ID_MASK]) and what it did ([OVER]).
 */
object Layers {
    /** A colour that would raise no channel by more than this adds nothing the eye would see. */
    const val GAIN = 0.16f
    /** Darker than this (brightest channel) is black wall: light simply lands on it. */
    const val DARK = 0.08f

    /** The canvas's alpha: the line's number, 1..127 (0 = nobody's), and whether it covered there. */
    const val ID_MASK = 127
    const val OVER = 128

    /** A rainbow line starts a new layer after this much path, so it can cover its own white. */
    const val RAINBOW_LAYER = Palette.RAINBOW_LEN / 4
    /** The step between the numbers of a rainbow's layers (the next lines take the next ones). */
    private const val LAYER_STEP = 12

    /** The number of the [seq]th line on the canvas, [along] its path. */
    fun id(seq: Int, along: Float, rainbow: Boolean): Int =
        1 + (seq + (if (rainbow) (along / RAINBOW_LAYER).toInt() * LAYER_STEP else 0)) % ID_MASK

    /**
     * Whether colour ([r], [g], [b]) is laid over what is there ([ur], [ug], [ub]), all 0..1, rather
     * than added to it. What is there counts at full strength (a line's soft edge has its colour).
     */
    fun covers(ur: Float, ug: Float, ub: Float, r: Float, g: Float, b: Float): Boolean {
        val m = maxOf(ur, ug, ub)
        if (m < DARK) return false
        return maxOf(r - ur / m, g - ug / m, b - ub / m) < GAIN
    }

    /** What a whole line of [color] leaves on [under] (ARGB). */
    fun lay(under: Int, color: Int): Int {
        fun c(v: Int, s: Int) = (v shr s and 0xFF) / 255f
        if (covers(c(under, 16), c(under, 8), c(under, 0), c(color, 16), c(color, 8), c(color, 0))) return color
        fun m(s: Int) = maxOf(under shr s and 0xFF, color shr s and 0xFF) shl s
        return (0xFF shl 24) or m(16) or m(8) or m(0)
    }
}
