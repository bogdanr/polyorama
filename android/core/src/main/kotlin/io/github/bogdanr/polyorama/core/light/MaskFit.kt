package io.github.bogdanr.polyorama.core.light

import kotlin.math.roundToInt

/**
 * Where a mask of any resolution lands on the panel (plan light-fixtures v3). Pure maths, no
 * Android: the loader decodes the image and this decides the destination rect.
 *
 * Policy: downscale to fit, never upscale, centre, and leave the rest black (letterbox/pillarbox).
 * A mask of any resolution is therefore accepted; a 1080p or a 4K asset just gets smaller.
 */
object MaskFit {
    /** The panel the launcher and the scenes are laid out on (Design.W x Design.H). */
    const val PANEL_W = 1280
    const val PANEL_H = 720

    /** Anything larger is downsampled while decoding, to protect the ~495 MB RAM budget. */
    const val MAX_DECODE = 2048

    /** The destination rectangle on the panel (px). */
    data class Fit(val x: Int, val y: Int, val w: Int, val h: Int)

    fun fit(srcW: Int, srcH: Int, panelW: Int = PANEL_W, panelH: Int = PANEL_H): Fit {
        require(srcW > 0 && srcH > 0) { "mask size $srcW x $srcH" }
        // Scale to fit inside the panel, never above 1:1 (no upscaling).
        val s = minOf(panelW.toFloat() / srcW, panelH.toFloat() / srcH, 1f)
        val w = (srcW * s).roundToInt().coerceIn(1, panelW)
        val h = (srcH * s).roundToInt().coerceIn(1, panelH)
        return Fit((panelW - w) / 2, (panelH - h) / 2, w, h)
    }

    /**
     * The power-of-two sample factor that brings [w] x [h] under [max] on its longest side, so a
     * huge asset is decoded small instead of allocating the full bitmap first.
     */
    fun sampleSize(w: Int, h: Int, max: Int = MAX_DECODE): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= max) s *= 2
        return s
    }
}
