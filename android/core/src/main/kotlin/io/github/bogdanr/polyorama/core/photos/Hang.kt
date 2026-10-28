package io.github.bogdanr.polyorama.core.photos

import kotlin.math.max
import kotlin.math.min

/**
 * Museum hang for art collections (art gallery plan), pure geometry in wall units: one wall is
 * [Salon.WALL_W] x [Salon.WALL_H], origin bottom-left, y up.
 *
 * Unlike the salon hang of personal photos, a work is never cropped: its frame takes the work's
 * own proportions. The wall is split into [count] equal columns along one eye line; each column
 * holds one work, with its label beside it on the right (museum convention) when there is room,
 * else under it. A work in a column is centred; when the label beside it would make the work much
 * smaller, the work and its label are centred together instead.
 */
object Hang {
    const val MAX = 4
    /** Space kept free at the wall's edges and between columns. */
    const val MARGIN = 40f
    const val GAP = 44f
    /** Highest a frame gets by default, as a fraction of the wall (the rest is wall above and below). */
    const val MAX_H = 0.74f
    /** Kept free at the top and bottom of the wall however tall a work is allowed to be. */
    const val EDGE = 8f
    const val EYE_LINE = 0.52f
    /** Museums hang works centred about this high above the floor (the "57 inch" rule). */
    const val MUSEUM_CENTRE_CM = 145f
    /** Between a frame and its label. */
    const val LABEL_GAP = 18f
    /** Label column width beside a work, and the band kept under one when it goes below. */
    const val LABEL_W = 230f
    const val LABEL_MIN_W = 150f
    const val LABEL_BELOW_H = 104f

    data class Rect(val x: Float, val y: Float, val w: Float, val h: Float) {
        val right get() = x + w
        val top get() = y + h
    }

    /**
     * One placed work. [outer] = the moulding's edge, [photo] = the visible work. [label]: where the
     * label goes (x, width; [labelBelow] false = its bottom on [Rect.y], beside the frame; true =
     * its top on [Rect.top], under it), or null without a label. [clamped]: real size was asked
     * for but the work is bigger than its column, so it was shrunk.
     */
    data class Spot(
        val outer: Rect,
        val photo: Rect,
        val mould: Float,
        val mat: Float,
        val label: Rect?,
        val labelBelow: Boolean,
        val clamped: Boolean = false,
        /** The slip (liner) inside the passepartout, wall units. */
        val slip: Float = 0f,
    )

    /** Column [i] of [count] (each one full height). */
    fun column(count: Int, i: Int): Rect {
        val n = count.coerceIn(1, MAX)
        val w = (Salon.WALL_W - 2 * MARGIN - (n - 1) * GAP) / n
        return Rect(MARGIN + i.coerceIn(0, n - 1) * (w + GAP), 0f, w, Salon.WALL_H)
    }

    /**
     * Places a work of [aspect] (width / height) in column [i] of [count]. [mould] and [mat] are
     * fractions of the work's short side; [label] whether it has one, [labelScale] its size.
     * [realW] (wall units, > 0): the work's real width at this wall's scale, from the room's
     * measured picture width and the work's size in cm; it is used when it fits, else the work is
     * shrunk to the column ([Spot.clamped]). [maxH]: the tallest a frame gets, as a fraction of
     * the wall's height (a collection that should fill the projection's height asks for ~0.96).
     * [slip]: a liner inside the passepartout (fraction of the short side, like [mat]). [eyeY]:
     * the works' centre line in wall units (the museum's 145 cm, when the room knows where the
     * picture sits), else [EYE_LINE].
     */
    fun place(count: Int, i: Int, aspect: Float, mould: Float, mat: Float, label: Boolean,
              labelScale: Float = 1f, realW: Float = 0f, maxH: Float = MAX_H, slip: Float = 0f, eyeY: Float = Salon.WALL_H * EYE_LINE): Spot {
        val col = column(count, i)
        val a = if (aspect.isFinite() && aspect > 0.05f) aspect else 0.8f
        val s = (mould + mat + slip).coerceAtLeast(0f)
        val maxH = min(Salon.WALL_H * maxH.coerceIn(0.3f, 1f), Salon.WALL_H - 2 * EDGE)
        val lw = (LABEL_W * labelScale.coerceIn(0.5f, 2f)).coerceAtMost(col.w * 0.4f)
        val beside = label && lw >= LABEL_MIN_W * labelScale.coerceIn(0.5f, 1f) && col.w - (lw + LABEL_GAP) > col.w * 0.5f
        val below = label && !beside
        val availH = if (below) maxH - LABEL_GAP - LABEL_BELOW_H * labelScale.coerceIn(0.5f, 2f) else maxH

        // Outer size per unit of the work's short side: photo + 2 * (mould + mat) on each axis.
        val (ux, uy) = if (a >= 1f) (a + 2 * s) to (1 + 2 * s) else (1 + 2 * s) to (1 / a + 2 * s)
        fun fit(availW: Float) = max(0f, min(availW / ux, availH / uy))

        var short: Float
        var groupShift = 0f
        if (beside) {
            val sym = fit(col.w - 2 * (lw + LABEL_GAP)) // work centred, label in the free space on the right
            val group = fit(col.w - (lw + LABEL_GAP)) // work + label centred together
            if (sym >= group * 0.85f) short = sym else { short = group; groupShift = -(lw + LABEL_GAP) / 2 }
        } else short = fit(col.w)

        var clamped = false
        if (realW > 0f) {
            val realShort = if (a >= 1f) realW / a else realW
            if (realShort <= short) { short = realShort; if (beside) groupShift = 0f } else clamped = true
            if (beside && groupShift == 0f && col.x + col.w / 2 + short * ux / 2 + LABEL_GAP + lw > col.right) {
                groupShift = -(lw + LABEL_GAP) / 2
            }
        }

        val ow = short * ux
        val oh = short * uy
        val cx = col.x + col.w / 2 + groupShift
        val band = if (below) LABEL_GAP + LABEL_BELOW_H * labelScale.coerceIn(0.5f, 2f) else 0f
        // On the eye line, but never off the wall: a tall work (and the label under it) slides down or up.
        val cy = (eyeY + band / 2).coerceIn(EDGE + band + oh / 2, max(EDGE + band + oh / 2, Salon.WALL_H - EDGE - oh / 2))
        val outer = Rect(cx - ow / 2, cy - oh / 2, ow, oh)
        val m = mould * short
        val mt = mat * short
        val sl = slip * short
        val inset = m + mt + sl
        val photo = Rect(outer.x + inset, outer.y + inset, max(1f, ow - 2 * inset), max(1f, oh - 2 * inset))
        val lab = when {
            beside -> Rect(outer.right + LABEL_GAP, outer.y, lw, oh)
            below -> {
                val bw = max(ow, min(col.w, LABEL_W * labelScale))
                val bh = LABEL_BELOW_H * labelScale.coerceIn(0.5f, 2f)
                Rect(min(outer.x, col.right - bw), outer.y - LABEL_GAP - bh, bw, bh)
            }
            else -> null
        }
        return Spot(outer, photo, m, mt, lab, below, clamped, sl)
    }

    /** The longest side any work is shown at with [count] per wall (what the loader decodes for). */
    fun largestPhoto(count: Int, maxH: Float = MAX_H): Float {
        val col = column(count, 0)
        return max(min(col.w, Salon.WALL_W), Salon.WALL_H * maxH.coerceIn(0.3f, 1f))
    }
}
