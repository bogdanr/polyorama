package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Color
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.GlowBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.core.stereo.Chroma
import io.github.bogdanr.polyorama.core.stereo.Stereo

/**
 * ChromaDepth glasses (plan 3d-glasses v1): their lenses bend red light more than blue, the two
 * eyes in opposite directions, so a single picture has depth by its colours: red floats in front,
 * blue sinks behind. Nothing is drawn twice; every page is plain colour on black, with no words
 * (owner 2026-11-28: the text was "extremely tiring to read" through the glasses).
 *
 * What the owner found in the room (2026-11-28): each lens moves blue about 4 mm against red on
 * the wall from 2.5 m, and its film acts as a diffraction grating: a sharp edge comes as a row of
 * up to 7 fainter copies. So pages "soft" and "cloud" look for how to draw for these glasses: soft
 * edges wider than the copies' spacing, so the copies run together into one blur.
 *
 * Pages: "order" (which way round), "soft" (the same target at four softnesses, full and dim),
 * "cloud" (a nebula of soft sparks flying out of the wall, coloured by depth), "left", "right",
 * "green" (one eye at a time, a blue line moved under a red one until they stand in one line:
 * the room's [Chroma] values), "ramp" (colours from far to near).
 *
 * A shift is in millimetres on the wall seen from [Stereo.VIEW_CM], turned into this picture's
 * pixels from its measured width ([SceneHost.pictureWidthCm]).
 */
class ChromaDraw(@Suppress("unused") private val ctx: Context) : SceneDraw {
    private val rects = RectBatch(64)
    private val lines = LineBatch(HOOP_SEGMENTS + 8)
    private val glows = GlowBatch(SPARKS + CLOUDS + 32)
    private val view = LineBatch.View()
    private var fails = 0

    override fun created() { rects.created(); lines.created(); glows.created() }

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
        // The strip's own numbers: the room's settings reach them (Settings moves the running
        // calibration), and a wall on trial (which writes nothing) shows what its strip says.
        val lens = Chroma.Lens(
            def.option(p, "left").toIntOrNull() ?: Chroma.DEFAULT_LEFT,
            def.option(p, "right").toIntOrNull() ?: Chroma.DEFAULT_RIGHT,
            def.option(p, "green").toIntOrNull() ?: Chroma.DEFAULT_GREEN)
        val measured = SceneHost.current.pictureWidthCm()
        val pxPerMm = Design.W / (if (measured > 0) measured else Stereo.DEFAULT_WIDTH_CM) / 10f
        return when (def.option(p, "page")) {
            "soft" -> soft(lens)
            "cloud" -> cloud(lens, tS)
            "left" -> align(lens.leftMm * pxPerMm, BLUE)
            "right" -> align(lens.rightMm * pxPerMm, BLUE)
            "green" -> align(lens.greenMm * pxPerMm, GREEN)
            "ramp" -> ramp(lens, tS)
            else -> order()
        }
    }

    /**
     * Page "order": a red disc inside a green ring inside a blue ring, all on the wall. With the
     * glasses the right way round the disc comes forward and the blue ring sinks back, like
     * looking into a funnel; the other way round it is a cone pointing away.
     */
    private fun order(): Int {
        val cx = Design.W / 2
        rects.begin()
        rects.ring(cx, ORDER_Y, ORDER_BLUE, ORDER_STROKE, BLUE)
        rects.ring(cx, ORDER_Y, ORDER_GREEN, ORDER_STROKE, GREEN)
        rects.disc(cx, ORDER_Y, ORDER_RED, RED)
        rects.draw(view)
        return rects.count
    }

    /**
     * Page "soft": the order target eight times. Left to right its edges get softer ([FEATHERS]);
     * the top row is at full light, the bottom row at [DIM]. The one that looks single and deep
     * through the glasses says how every scene for them should be drawn.
     */
    private fun soft(lens: Chroma.Lens): Int {
        val g = lens.greenPlace
        val cellW = Design.W / FEATHERS.size
        glows.begin()
        for (row in 0..1) {
            val cy = Design.H / 4 * (1 + 2 * row)
            val a = if (row == 0) 1f else DIM
            for ((i, f) in FEATHERS.withIndex()) {
                val cx = cellW * (i + 0.5f)
                glows.glow(cx, cy, SOFT_BLUE, f, dim(Chroma.argb(0.0, g), a), SOFT_STROKE)
                glows.glow(cx, cy, SOFT_GREEN, f, dim(Chroma.argb(g, g), a), SOFT_STROKE)
                glows.glow(cx, cy, SOFT_RED, f, dim(Chroma.argb(1.0, g), a))
            }
        }
        glows.draw(view)
        return glows.count
    }

    /**
     * Page "cloud": what the glasses are for. Soft sparks are born far behind the wall (blue), fly
     * out through green and cross into the room red, spreading as they come, over a few big faint
     * blue and green clouds deep behind. Without the glasses: a coloured starfield.
     */
    private fun cloud(lens: Chroma.Lens, tS: Double): Int {
        val g = lens.greenPlace
        val cx = Design.W / 2
        val cy = Design.H / 2
        glows.begin()
        for (k in 0 until CLOUDS) {
            val drift = ((tS / CLOUD_DRIFT_S + k * 0.37) % 1.0).toFloat()
            val x = (hash(k, 1) * 1.2f - 0.1f) * Design.W + (drift - 0.5f) * 120f
            val y = (hash(k, 2) * 0.8f + 0.1f) * Design.H
            val depth = if (k % 3 == 0) g * 0.6 else 0.0
            glows.glow(x, y, CLOUD_R, CLOUD_FEATHER, dim(Chroma.argb(depth, g), CLOUD_LIGHT))
        }
        for (k in 0 until SPARKS) {
            // 0 = far behind the wall, 1 = in the room
            val z = (tS / SPARK_FLIGHT_S + hash(k, 3)) % 1.0
            val spread = (0.25 + 1.1 * z * z).toFloat()
            val ang = hash(k, 4) * 2 * Math.PI
            val rad = 0.15f + 0.85f * hash(k, 5)
            val x = cx + (Math.cos(ang) * rad).toFloat() * Design.W * 0.55f * spread
            val y = cy + (Math.sin(ang) * rad).toFloat() * Design.H * 0.55f * spread
            val r = SPARK_R * (0.8f + 1.4f * z.toFloat())
            // fades in at the far end, out as it leaves
            val light = (minOf(z * 25.0, 1.0) * minOf((1.0 - z) * 8.0, 1.0)).toFloat()
            glows.glow(x, y, r, r * SPARK_SOFT, dim(Chroma.argb(z, g), light))
        }
        glows.draw(view)
        return glows.count
    }

    /**
     * Pages "left", "right", "green": a red line above and a line of another colour below it. A
     * lens moves the lower colour sideways against red by [shiftPx] (design px, + = to the right),
     * so the lower line is drawn that far the other way: when the number is right, the eye looking
     * through that lens sees one straight line.
     */
    private fun align(shiftPx: Float, argb: Int): Int {
        val cx = Design.W / 2
        rects.begin()
        rects.rect(cx - ALIGN_LINE / 2, ALIGN_TOP, ALIGN_LINE, ALIGN_LEN, 0f, RED)
        rects.rect(cx - shiftPx - ALIGN_LINE / 2, ALIGN_TOP + ALIGN_LEN + ALIGN_GAP, ALIGN_LINE, ALIGN_LEN, 0f, argb)
        rects.draw(view)
        return rects.count
    }

    /**
     * Page "ramp", the proof: seven discs in the colours of seven even steps from far to near, and
     * a hoop turning about its upright axis, every bit of it in the colour of its depth. With good
     * numbers the discs are a flight of even steps and the hoop is round all the way.
     */
    private fun ramp(lens: Chroma.Lens, tS: Double): Int {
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
        return rects.count + lines.count
    }

    companion object {
        // The projector's own three lights, each alone: the only colours with one depth each.
        val RED = Color.rgb(255, 0, 0)
        val GREEN = Color.rgb(0, 255, 0)
        val BLUE = Color.rgb(0, 0, 255)

        /** [argb] at [a] of its light (0..1). */
        fun dim(argb: Int, a: Float): Int {
            val k = a.coerceIn(0f, 1f)
            return Color.rgb(Math.round(Color.red(argb) * k), Math.round(Color.green(argb) * k), Math.round(Color.blue(argb) * k))
        }

        /** A fixed pseudo-random number in 0..1 for spark [k], channel [c]. */
        fun hash(k: Int, c: Int): Float {
            var x = k * 374761393 + c * 668265263
            x = (x xor (x ushr 13)) * 1274126177
            x = x xor (x ushr 16)
            return (x and 0xFFFFFF) / 16777216f
        }

        // page "order"
        const val ORDER_Y = 360f
        const val ORDER_BLUE = 250f
        const val ORDER_GREEN = 160f
        const val ORDER_RED = 70f
        const val ORDER_STROKE = 30f

        // page "soft": edge softness of each column, design px (the picture is 1280 wide)
        val FEATHERS = floatArrayOf(0f, 12f, 28f, 56f)
        const val DIM = 0.4f
        const val SOFT_BLUE = 118f
        const val SOFT_GREEN = 70f
        const val SOFT_RED = 26f
        const val SOFT_STROKE = 18f

        // page "cloud"
        const val SPARKS = 110
        const val SPARK_R = 6f
        /** A spark's soft edge, in its own radii. */
        const val SPARK_SOFT = 2.5f
        /** Seconds from far behind the wall to the room. */
        const val SPARK_FLIGHT_S = 14.0
        const val CLOUDS = 7
        const val CLOUD_R = 90f
        const val CLOUD_FEATHER = 220f
        const val CLOUD_LIGHT = 0.3f
        const val CLOUD_DRIFT_S = 90.0

        // pages "left", "right", "green": two lines end to end, a small gap between them
        const val ALIGN_TOP = 120f
        const val ALIGN_LEN = 230f
        const val ALIGN_GAP = 6f
        const val ALIGN_LINE = 8f

        // page "ramp"
        const val STEPS = 7
        const val STEP_X0 = 200f
        const val STEP_Y = 140f
        const val STEP_R = 46f
        const val HOOP_Y = 440f
        const val HOOP_R = 190f
        const val HOOP_LINE = 12f
        const val HOOP_SEGMENTS = 120
        /** One turn of the hoop, seconds. */
        const val HOOP_TURN_S = 12.0
    }
}
