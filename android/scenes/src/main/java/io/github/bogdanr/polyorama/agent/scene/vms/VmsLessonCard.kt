package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import io.github.bogdanr.polyorama.core.tutorial.Anchor
import io.github.bogdanr.polyorama.core.tutorial.Input
import io.github.bogdanr.polyorama.core.tutorial.TutorialState
import io.github.bogdanr.polyorama.core.vms.VmsInstrument

/**
 * A lesson inside VMS-1's own picture (SMC-PAD plan PD8), drawn with the picture's batches so the wall's GL frame and the
 * host's frame tests show it alike (the launcher's Canvas overlay, `TutorialHost`, draws the same look elsewhere):
 *
 * - **The band:** while a lesson, its offer, a tip or its last line shows, the picture leaves [BAND] at its foot (above a
 *   pad's strip). In it, centred, the one line (white, 36 px), and under it the step dots (the current one white and
 *   larger, the done ones dim, the rest a faint ring). On the first step, a dim "Hold Back to skip" at the right; while a
 *   skip is held, its ring fills at the line's left.
 * - **The ring:** on what the step points at: a station of the rail, the pattern, a handle (a white rounded outline that
 *   breathes, faster while the wall shows the step itself); a pad of the controller rings its square in the strip's
 *   mirror (the surface's own view makes those pads pulse, so the pad's lights do too).
 *
 * The blend keeps the brightest light, so the band is the picture's own room (the picture is made shorter), never a
 * card drawn over it. One per wall, on the GL thread.
 */
class VmsLessonCard {
    var strings: (String) -> String = { it }
    private var lastText = ""
    private var textSince = 0L


    /**
     * Draws [v] into [c] at the foot of a [w] x [h] picture (the band is the last [BAND] of it), with its ring on
     * [picture]'s anchors; [pad] = a controller's view (the strip's mirror at [stripY], its top), or null.
     */
    fun draw(c: VmsCanvas, v: TutorialState.View, w: Float, h: Float, picture: VmsPicture, vms: VmsInstrument, pad: SurfaceView?, stripY: Float, now: Long) {
        // the line fades in from when it began (the state's own clock), or from when this wall first drew it
        if (v.text != lastText) { lastText = v.text; textSince = if (v.since > 0) Math.min(now, v.since) else now }
        val a = ease((now - textSince) / Design.FOCUS_MS.toFloat())
        val cy = h - BAND / 2 - 8f
        val line = strings(v.text)
        val size = Design.LABEL.toFloat()
        val maxW = w - 2 * (c.m.pad + 60f)
        val said = if (v.hold > 0.0) strings("tut_skipping") else line
        val up = if (v.steps > 1) 12f else 0f
        val half: Float
        if (VmsPadHud.width(said, size) <= maxW) {
            c.text(said, w / 2, cy + size * 0.30f - up, c.scale(Design.TEXT, a), VmsLabel.CENTRE, size)
            half = VmsPadHud.width(said, size) / 2
        } else {
            // a narrow (upright) wall: two lines a size smaller, split at the space nearest the middle
            val small = Design.BODY.toFloat()
            val mid = said.length / 2
            val cut = (0 until said.length).filter { said[it] == ' ' }.minByOrNull { Math.abs(it - mid) } ?: mid
            val one = VmsPadHud.fit(said.substring(0, cut).trim(), maxW, small)
            val two = VmsPadHud.fit(said.substring(cut).trim(), maxW, small)
            c.text(one, w / 2, cy - small * 0.55f - up, c.scale(Design.TEXT, a), VmsLabel.CENTRE, small)
            c.text(two, w / 2, cy + small * 0.55f - up, c.scale(Design.TEXT, a), VmsLabel.CENTRE, small)
            half = Math.max(VmsPadHud.width(one, small), VmsPadHud.width(two, small)) / 2
        }
        if (v.steps > 1) dots(c, v, w / 2, cy + 30f)
        if (v.hold > 0.0) ring(c, w / 2 - half - 34f, cy - 12f, 15f, v.hold.toFloat())
        // the skip hint at the right, where there is room beside the line (not on an upright wall)
        if (v.kind == TutorialState.Kind.STEP && v.step == 0 && v.hold == 0.0 && w / 2 + half + 40f < w - c.m.pad - VmsPadHud.width(strings("tut_skip_hint_pad"), Design.BODY.toFloat())) {
            val skip = strings(if (v.input == Input.PAD) "tut_skip_hint_pad" else "tut_skip_hint")
            c.text(skip, w - c.m.pad, cy + Design.BODY * 0.36f, Design.DIM, VmsLabel.RIGHT, Design.BODY.toFloat())
        }
        val anchor = v.anchor ?: return
        val period = if (v.demo) 500f else 1100f
        val breathe = 0.5f + 0.5f * Math.sin(now / period * 2 * Math.PI).toFloat()
        when (anchor.kind) {
            "vms" -> picture.anchor(anchor.id, vms)?.let { (x, y, hw, hh) -> outline(c, x, y, hw + 4f * breathe, hh + 4f * breathe, 0.6f + 0.4f * breathe) }
            Anchor.PADS -> if (pad != null) for (i in anchor.pads) mirrorCell(c, i, stripY)?.let { (x, y, s) -> outline(c, x, y, s / 2 + 4f, s / 2 + 4f, 0.6f + 0.4f * breathe) }
        }
    }

    private fun dots(c: VmsCanvas, v: TutorialState.View, cx: Float, y: Float) {
        val gap = 24f
        var x = cx - (v.steps - 1) * gap / 2
        for (i in 0 until v.steps) {
            when {
                i == v.step -> c.rects.disc(x, y, 7f, Design.TEXT)
                i < v.step -> c.rects.disc(x, y, 5f, Design.DIM)
                else -> c.rects.ring(x, y, 5f, 3f, Design.FAINT)
            }
            x += gap
        }
    }

    /** A white rounded outline round ([x], [y]) at [k] of its brightness. */
    private fun outline(c: VmsCanvas, x: Float, y: Float, hw: Float, hh: Float, k: Float) =
        c.rects.box(x, y, 2 * hw, 2 * hh, Math.min(14f, Math.min(hw, hh)), c.scale(Design.BRIGHT, k), Design.STROKE)

    /** Pad [i]'s square in the strip's mirror (as [VmsPadHud] lays it out): centre and size. */
    private fun mirrorCell(c: VmsCanvas, i: Int, stripY: Float): Triple<Float, Float, Float>? {
        if (i !in 0..15) return null
        val cell = (VmsPadHud.MIRROR - 3 * VmsPadHud.MIRROR_GAP) / 4
        val row = 3 - i / 4; val col = i % 4
        val top = stripY + VmsPadHud.STRIP / 2 - VmsPadHud.MIRROR / 2
        return Triple(c.m.pad + col * (cell + VmsPadHud.MIRROR_GAP) + cell / 2, top + row * (cell + VmsPadHud.MIRROR_GAP) + cell / 2, cell)
    }

    /** A hold's ring filling from the top. */
    private fun ring(c: VmsCanvas, x: Float, y: Float, r: Float, progress: Float) {
        c.rects.ring(x, y, r, Design.STROKE, Design.FAINT)
        val p = progress.coerceIn(0f, 1f)
        val parts = Math.max(2, Math.ceil(p * 32.0).toInt())
        var px = x; var py = y - r
        for (k in 1..parts) {
            val t = 2 * Math.PI * p * k / parts
            val qx = x + r * Math.sin(t).toFloat(); val qy = y - r * Math.cos(t).toFloat()
            c.lines.seg(px, py, 0f, qx, qy, 0f, Design.STROKE, Design.TEXT)
            px = qx; py = qy
        }
    }

    private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it }

    companion object {
        /** The room a lesson takes at the picture's foot, design px. */
        const val BAND = 96f
    }
}
