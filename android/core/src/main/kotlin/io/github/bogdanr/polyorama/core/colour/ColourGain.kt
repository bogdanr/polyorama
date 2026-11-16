package io.github.bogdanr.polyorama.core.colour

/**
 * One projector's colour correction (plan colour-test v1, CT2): how much of each channel it shows,
 * in percent, so that every wall of a room shows the same white. A correction can only take light
 * away, so 100 is "as the projector is" and the floor [MIN] keeps a wall from being dimmed to
 * nothing by a slip of the hand.
 *
 * Stored as the unit setting `colour_gain` = `r,g,b` and applied to everything the projector shows
 * (the system colour matrix), not only to our own scenes.
 */
data class ColourGain(val r: Int = MAX, val g: Int = MAX, val b: Int = MAX) {
    val identity: Boolean get() = r == MAX && g == MAX && b == MAX

    fun wire(): String = "$r,$g,$b"

    /**
     * The 4x4 colour matrix, 16 values: a diagonal, so row or column order reads the same.
     */
    fun matrix(): FloatArray = floatArrayOf(
        r / 100f, 0f, 0f, 0f,
        0f, g / 100f, 0f, 0f,
        0f, 0f, b / 100f, 0f,
        0f, 0f, 0f, 1f,
    )

    companion object {
        const val MIN = 40
        const val MAX = 100
        val NONE = ColourGain()
        const val DEFAULT = "100,100,100"

        /** `r,g,b` in percent, each [MIN]..[MAX]; null for anything else. */
        fun parse(s: String): ColourGain? {
            val f = s.split(',').map { it.trim().toIntOrNull() ?: return null }
            if (f.size != 3 || f.any { it !in MIN..MAX }) return null
            return ColourGain(f[0], f[1], f[2])
        }
    }
}
