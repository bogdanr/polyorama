package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * The one pattern of the fast camera run (plan camera-keystone-focus, "1-s plan"): a 16 × 9 dot grid
 * for the geometry and, between the dots, stripe patches for the focus. One frame of it plus one
 * frame of the dark room is the whole measurement.
 *
 *  - Dots: full white discs ([R] px) on black; three bigger ones ([R_FID]) in an L at grid (7,4),
 *    (8,4), (7,5) (the 16 × 9 grid; [fi], [fj] in general) say which dot is which even when an edge column is cut off or the camera is turned.
 *  - Patches: vertical sinusoids, period [FINE] (the projector's sharpness) on one cell, [COARSE] (a
 *    reference the lens hardly softens) on the next, like a chessboard. Their phase is the panel x,
 *    so one frame is enough: the dots say which panel x each camera pixel sees.
 *    Kept dim ([MEAN] ± [AMP], at most ~53 % white) so a blurred dot still stands out above them.
 */
class Combined(
    val w: Int, val h: Int,
    val cols: Int = 16, val rows: Int = 9,
    val r: Double = R, val rFid: Double = R_FID,
    /** Stripe patches between the dots (the focus); off for the sparse Kinect grid. */
    val patches: Boolean = true,
    val margin: Double = 60.0,
) {
    /** The L of big dots: (fi, fj), (fi + 1, fj), (fi, fj + 1). */
    val fi = cols / 2 - 1
    val fj = rows / 2

    /** Dot centre of grid (i, j), panel px. */
    fun dot(i: Int, j: Int): Pair<Double, Double> =
        Pair(margin + i * (w - 2 * margin) / (cols - 1), margin + j * (h - 2 * margin) / (rows - 1))

    fun fiducial(i: Int, j: Int): Boolean = (i == fi && j == fj) || (i == fi + 1 && j == fj) || (i == fi && j == fj + 1)

    /** Cell (i, j) between dots (i, j) and (i + 1, j + 1): its patch's period. */
    fun period(i: Int, j: Int): Int = if ((i + j) % 2 == 0) FINE else COARSE

    /** The patch of cell (i, j): left, top, right, bottom (panel px). */
    fun patch(i: Int, j: Int): DoubleArray {
        val (x0, y0) = dot(i, j); val (x1, y1) = dot(i + 1, j + 1)
        return doubleArrayOf(x0 + INSET, y0 + INSET, x1 - INSET, y1 - INSET)
    }

    fun draw(): ByteArray {
        val out = ByteArray(w * h)
        if (patches) for (j in 0 until rows - 1) for (i in 0 until cols - 1) {
            val b = patch(i, j); val p = period(i, j)
            val line = IntArray(w) { x -> (MEAN + AMP * cos(2 * PI * x / p)).roundToInt() }
            for (y in b[1].toInt() until b[3].toInt()) for (x in b[0].toInt() until b[2].toInt()) out[y * w + x] = line[x].toByte()
        }
        val centres = mutableListOf<Pair<Double, Double>>(); val big = mutableListOf<Pair<Double, Double>>()
        for (j in 0 until rows) for (i in 0 until cols) (if (fiducial(i, j)) big else centres) += dot(i, j)
        merge(out, Patterns.dots(w, h, r, centres)); merge(out, Patterns.dots(w, h, rFid, big))
        return out
    }

    private fun merge(into: ByteArray, from: ByteArray) {
        for (k in into.indices) { val v = from[k].toInt() and 255; if (v > (into[k].toInt() and 255)) into[k] = v.toByte() }
    }

    companion object {
        const val R = 14.0
        const val R_FID = 21.0
        const val FINE = 12
        const val COARSE = 36
        const val MEAN = 96.0
        const val AMP = 40.0
        /** Patch inset from the dot centres (px): clear of the dots and their blur. */
        const val INSET = 30.0
    }
}
