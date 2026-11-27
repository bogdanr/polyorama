package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Color
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter
import io.github.bogdanr.polyorama.core.stereo.Chroma
import io.github.bogdanr.polyorama.core.stereo.Stereo
import io.github.bogdanr.polyorama.scenes.R

/**
 * The calibration of ChromaDepth glasses (plan 3d-glasses v1). Their lenses bend red light more
 * than blue, the two eyes in opposite directions, so a single picture has depth by its colours:
 * red floats in front, blue sinks behind. Nothing is drawn twice here; every page is plain colour
 * on black.
 *
 * What it finds, as the room's settings ([Chroma]): how far each eye sees blue moved against red
 * (pages "left", "right": one eye at a time, a blue line is moved under a red one until they stand
 * in one line) and where green sits between them (page "green"). Page "order" says whether the
 * glasses are the right way round, page "ramp" is the proof: colours from far to near.
 *
 * A shift is in millimetres on the wall seen from [Stereo.VIEW_CM], turned into this picture's
 * pixels from its measured width ([SceneHost.pictureWidthCm]).
 */
class ChromaDraw(private val ctx: Context) : SceneDraw {
    private val rects = RectBatch(64)
    private val lines = LineBatch(HOOP_SEGMENTS + 8)
    private val text = TextPainter()
    private val view = LineBatch.View()
    private var fails = 0

    override fun created() { rects.created(); lines.created(); text.created() }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val n = frame(s, tS, w, h)
        fails = 0
        n
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("chroma frame", t)
        0
    }

    private fun frame(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val def = s.def ?: return 0
        val p = def.normalize(s.params)
        view.fit(w, h, Design.W, Design.H)
        // The strip's own numbers, not the room's settings: they are the same a moment later, and a
        // wall on trial (which writes nothing) must show what its strip says.
        val lens = Chroma.Lens(
            def.option(p, "left").toIntOrNull() ?: Chroma.DEFAULT_LEFT,
            def.option(p, "right").toIntOrNull() ?: Chroma.DEFAULT_RIGHT,
            def.option(p, "green").toIntOrNull() ?: Chroma.DEFAULT_GREEN)
        val measured = SceneHost.current.pictureWidthCm()
        val pxPerMm = Design.W / (if (measured > 0) measured else Stereo.DEFAULT_WIDTH_CM) / 10f
        return when (def.option(p, "page")) {
            "left" -> align(lens.leftMm * pxPerMm, BLUE, R.string.chroma_hint_left, w, h)
            "right" -> align(lens.rightMm * pxPerMm, BLUE, R.string.chroma_hint_right, w, h)
            "green" -> align(lens.greenMm * pxPerMm, GREEN, if (lens.mainIsLeft) R.string.chroma_hint_green_left else R.string.chroma_hint_green_right, w, h)
            "ramp" -> ramp(lens, tS, w, h)
            else -> order(w, h)
        }
    }

    /**
     * Page "order": a red disc inside a green ring inside a blue ring, all on the wall. With the
     * glasses the right way round the disc comes forward and the blue ring sinks back, like
     * looking into a funnel; the other way round it is a cone pointing away.
     */
    private fun order(w: Int, h: Int): Int {
        val cx = Design.W / 2
        rects.begin()
        rects.ring(cx, ORDER_Y, ORDER_BLUE, ORDER_STROKE, BLUE)
        rects.ring(cx, ORDER_Y, ORDER_GREEN, ORDER_STROKE, GREEN)
        rects.disc(cx, ORDER_Y, ORDER_RED, RED)
        rects.draw(view)
        hint(ctx.getString(R.string.chroma_hint_order), w, h)
        return rects.count
    }

    /**
     * Pages "left", "right", "green": a red line above and a line of another colour below it. A
     * lens moves the lower colour sideways against red by [shiftPx] (design px, + = to the right),
     * so the lower line is drawn that far the other way: when the number is right, the eye looking
     * through that lens sees one straight line.
     */
    private fun align(shiftPx: Float, argb: Int, hintId: Int, w: Int, h: Int): Int {
        val cx = Design.W / 2
        rects.begin()
        rects.rect(cx - ALIGN_LINE / 2, ALIGN_TOP, ALIGN_LINE, ALIGN_LEN, 0f, RED)
        rects.rect(cx - shiftPx - ALIGN_LINE / 2, ALIGN_TOP + ALIGN_LEN + ALIGN_GAP, ALIGN_LINE, ALIGN_LEN, 0f, argb)
        rects.draw(view)
        hint(ctx.getString(hintId), w, h)
        return rects.count
    }

    /**
     * Page "ramp", the proof: seven discs in the colours of seven even steps from far to near, and
     * a hoop turning about its upright axis, every bit of it in the colour of its depth. With good
     * numbers the discs are a flight of even steps and the hoop is round all the way.
     */
    private fun ramp(lens: Chroma.Lens, tS: Double, w: Int, h: Int): Int {
        val g = lens.greenPlace
        val cx = Design.W / 2
        rects.begin()
        for (i in 0 until STEPS)
            rects.disc(STEP_X0 + i * (Design.W - 2 * STEP_X0) / (STEPS - 1), STEP_Y, STEP_R, Chroma.argb(i / (STEPS - 1.0), g))
        rects.draw(view)
        val turn = 2 * Math.PI * tS / HOOP_TURN_S
        lines.begin()
        var ax = 0f; var ay = 0f; var az = 0.0
        for (k in 0..HOOP_SEGMENTS) {
            val a = 2 * Math.PI * k / HOOP_SEGMENTS
            val x = cx + (HOOP_R * Math.cos(a) * Math.cos(turn)).toFloat()
            val y = HOOP_Y - (HOOP_R * Math.sin(a)).toFloat()
            // towards the viewer is +1, away is -1
            val z = Math.cos(a) * Math.sin(turn)
            if (k > 0) lines.seg(ax, ay, 0f, x, y, 0f, HOOP_LINE, Chroma.argb(0.5 + 0.25 * (az + z), g))
            ax = x; ay = y; az = z
        }
        lines.draw(view)
        val relief = Math.round(lens.reliefCm()).toInt()
        hint(if (relief > 0) ctx.getString(R.string.chroma_hint_ramp, relief) else ctx.getString(R.string.chroma_hint_ramp_reversed), w, h)
        return rects.count + lines.count
    }

    /** The one line of words, on the wall itself. White has no depth of its own: it frays into colours, which is fine for words. */
    private fun hint(t: String, w: Int, h: Int) =
        text.draw(t, view.offX + Design.W / 2 * view.scale, view.offY + HINT_Y * view.scale, Math.round(Design.BODY * view.scale), Design.TEXT, 1, w, h)

    companion object {
        // The projector's own three lights, each alone: the only colours with one depth each.
        val RED = Color.rgb(255, 0, 0)
        val GREEN = Color.rgb(0, 255, 0)
        val BLUE = Color.rgb(0, 0, 255)

        // page "order"
        const val ORDER_Y = 320f
        const val ORDER_BLUE = 250f
        const val ORDER_GREEN = 160f
        const val ORDER_RED = 70f
        const val ORDER_STROKE = 30f

        // pages "left", "right", "green": two lines end to end, a small gap between them
        const val ALIGN_TOP = 90f
        const val ALIGN_LEN = 230f
        const val ALIGN_GAP = 6f
        const val ALIGN_LINE = 8f

        // page "ramp"
        const val STEPS = 7
        const val STEP_X0 = 200f
        const val STEP_Y = 120f
        const val STEP_R = 46f
        const val HOOP_Y = 400f
        const val HOOP_R = 190f
        const val HOOP_LINE = 12f
        const val HOOP_SEGMENTS = 120
        /** One turn of the hoop, seconds. */
        const val HOOP_TURN_S = 12.0

        const val HINT_Y = Design.H - Design.SAFE
    }
}
