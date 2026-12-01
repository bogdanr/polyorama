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
 * The calibration of ChromaDepth glasses (plan 3d-glasses v1): what this pair can and cannot do on
 * these projectors, so scenes are drawn within it (owner 2026-11-28: "Vreau să faci un ecran de
 * calibrare cu care să aflăm clar care sunt limitele ochelarilor").
 *
 * Their lenses bend red more than blue, the two eyes in opposite directions: one picture gets
 * depth by its colours. Their film also repeats every edge sideways in fainter copies. Every page
 * is a grid read by row and column; no words on the wall (they fray into copies).
 *
 * - "pairs": a disc of one colour inside a ring of another, eight pairs. Which disc floats in
 *   front, which sinks, which stays flat: which lights have a depth of their own, and mixes.
 * - "bright": a sharp disc in red, green and blue (rows) at six brightnesses (columns, bright to
 *   dim): where the copies stop being seen.
 * - "edges": the same at full light with softer and softer edges: where the copies run together.
 * - "mix": green only (it doubles most), rows a little softness ([MIX_FEATHERS]), columns the
 *   brightnesses of "bright": whether a soft edge lets a light stay brighter before its copies go.
 * - "field": green only, sharp, columns the same brightnesses, each row on a faint blue background
 *   ([FIELDS]; blue sits farthest): whether a dim far field hides the copies instead of a dim picture.
 * - "light": red, green and blue each as a sharp disc and bar at the most light the room's settings
 *   give it ([Chroma.Light]): a slider is lowered until its colour shows no copies.
 * - "left", "right", "green": one eye at a time, a line moved under a red one until they stand in
 *   one line: how far each lens moves blue (and green) against red, the room's [Chroma] values.
 *
 * A shift is in millimetres on the wall seen from [Stereo.VIEW_CM], turned into this picture's
 * pixels from its measured width ([SceneHost.pictureWidthCm]).
 */
class ChromaDraw(@Suppress("unused") private val ctx: Context) : SceneDraw {
    private val rects = RectBatch(64)
    private val glows = GlowBatch(32)
    private val view = LineBatch.View()
    private var fails = 0

    override fun created() { rects.created(); glows.created() }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val n = frame(s, w, h)
        fails = 0
        n
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("chroma frame", t)
        0
    }

    private fun frame(s: SceneSnap, w: Int, h: Int): Int {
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
            "bright" -> bright()
            "edges" -> edges()
            "mix" -> mix()
            "field" -> field()
            "light" -> light(Chroma.Light(
                pc(def.option(p, "red_light"), Chroma.DEFAULT_RED_LIGHT),
                pc(def.option(p, "green_light"), Chroma.DEFAULT_GREEN_LIGHT),
                pc(def.option(p, "blue_light"), Chroma.DEFAULT_BLUE_LIGHT)))
            "left" -> align(lens.leftMm * pxPerMm, BLUE)
            "right" -> align(lens.rightMm * pxPerMm, BLUE)
            "green" -> align(lens.greenMm * pxPerMm, GREEN)
            else -> pairs()
        }
    }

    /** Page "pairs": [PAIRS], two rows of four, each a disc inside a ring with a black gap between. */
    private fun pairs(): Int {
        val cellW = Design.W / 4
        rects.begin()
        for ((k, pair) in PAIRS.withIndex()) {
            val cx = cellW * (k % 4 + 0.5f)
            val cy = Design.H / 4 * (1 + 2 * (k / 4))
            rects.ring(cx, cy, PAIR_RING, PAIR_STROKE, pair.second)
            rects.disc(cx, cy, PAIR_DISC, pair.first)
        }
        rects.draw(view)
        return rects.count
    }

    /** Page "bright": rows red, green, blue; columns [LEVELS] of full light, sharp edges. */
    private fun bright(): Int {
        rects.begin()
        grid { row, col, cx, cy -> rects.disc(cx, cy, GRID_DISC, dim(LIGHTS[row], LEVELS[col])) }
        rects.draw(view)
        return rects.count
    }

    /** Page "edges": rows red, green, blue at full light; columns [FEATHERS] of edge softness. */
    private fun edges(): Int {
        glows.begin()
        grid { row, col, cx, cy -> glows.glow(cx, cy, GRID_DISC, FEATHERS[col], LIGHTS[row]) }
        glows.draw(view)
        return glows.count
    }

    /** Page "mix": green; rows [MIX_FEATHERS] of edge softness; columns [LEVELS] of full light. */
    private fun mix(): Int {
        glows.begin()
        grid { row, col, cx, cy -> glows.glow(cx, cy, GRID_DISC, MIX_FEATHERS[row], dim(GREEN, LEVELS[col])) }
        glows.draw(view)
        return glows.count
    }

    /** Page "field": green, sharp; each row on a band of blue at [FIELDS]; columns [LEVELS]. */
    private fun field(): Int {
        val bandH = Design.H / FIELDS.size
        rects.begin()
        for ((row, a) in FIELDS.withIndex()) rects.rect(0f, bandH * row, Design.W, bandH, 0f, dim(BLUE, a))
        // MAX blending: a disc keeps its green and takes the band's faint blue, as it would in a scene
        grid { _, col, cx, cy -> rects.disc(cx, cy, GRID_DISC, dim(GREEN, LEVELS[col])) }
        rects.draw(view)
        return rects.count
    }

    /** Page "light": a column each for red, green, blue: a sharp disc over a sharp bar, at [light]. */
    private fun light(light: Chroma.Light): Int {
        val colW = Design.W / LIGHTS.size
        rects.begin()
        for ((k, c) in LIGHTS.withIndex()) {
            val cx = colW * (k + 0.5f)
            val argb = light.argb(c)
            rects.disc(cx, LIGHT_DISC_Y, LIGHT_DISC, argb)
            rects.rect(cx - LIGHT_BAR_W / 2, LIGHT_BAR_TOP, LIGHT_BAR_W, LIGHT_BAR_H, 0f, argb)
        }
        rects.draw(view)
        return rects.count
    }

    /** Three rows of six cells over the frame. */
    private inline fun grid(cell: (row: Int, col: Int, cx: Float, cy: Float) -> Unit) {
        val cellW = Design.W / GRID_COLS
        val cellH = Design.H / LIGHTS.size
        for (row in LIGHTS.indices) for (col in 0 until GRID_COLS)
            cell(row, col, cellW * (col + 0.5f), cellH * (row + 0.5f))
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

    companion object {
        // The projector's own three lights, each alone: the only colours with one depth each.
        val RED = Color.rgb(255, 0, 0)
        val GREEN = Color.rgb(0, 255, 0)
        val BLUE = Color.rgb(0, 0, 255)
        val YELLOW = Color.rgb(255, 255, 0)
        val CYAN = Color.rgb(0, 255, 255)

        /** Disc and ring of each cell of page "pairs", left to right, top row then bottom row. */
        val PAIRS = listOf(
            RED to BLUE, RED to GREEN, GREEN to BLUE, YELLOW to BLUE,
            BLUE to RED, GREEN to RED, BLUE to GREEN, CYAN to RED,
        )
        const val PAIR_RING = 110f
        const val PAIR_STROKE = 36f
        const val PAIR_DISC = 52f

        /** Rows of pages "bright" and "edges". */
        val LIGHTS = listOf(RED, GREEN, BLUE)
        const val GRID_COLS = 6
        const val GRID_DISC = 45f
        /** Columns of page "bright": part of full light. */
        val LEVELS = floatArrayOf(1f, 0.7f, 0.5f, 0.35f, 0.25f, 0.15f)
        /** Columns of page "edges": soft edge, design px (the picture is 1280 wide). */
        val FEATHERS = floatArrayOf(0f, 4f, 8f, 14f, 24f, 40f)

        /** Rows of page "mix": soft edge, design px (below "edges"' merging point for green). */
        val MIX_FEATHERS = floatArrayOf(0f, 4f, 8f)
        /** Rows of page "field": part of full blue under the discs. */
        val FIELDS = floatArrayOf(0.05f, 0.1f, 0.2f)

        // page "light"
        const val LIGHT_DISC = 90f
        const val LIGHT_DISC_Y = 200f
        const val LIGHT_BAR_W = 24f
        const val LIGHT_BAR_TOP = 350f
        const val LIGHT_BAR_H = 280f

        /** A strip value in percent as 0..1, [d] when it is not a number. */
        fun pc(v: String, d: Int): Float = (v.toIntOrNull() ?: d).coerceIn(0, 100) / 100f

        /** [argb] at [a] of its light (0..1). */
        fun dim(argb: Int, a: Float): Int {
            val k = a.coerceIn(0f, 1f)
            return Color.rgb(Math.round(Color.red(argb) * k), Math.round(Color.green(argb) * k), Math.round(Color.blue(argb) * k))
        }

        // pages "left", "right", "green": two lines end to end, a small gap between them
        const val ALIGN_TOP = 120f
        const val ALIGN_LEN = 230f
        const val ALIGN_GAP = 6f
        const val ALIGN_LINE = 8f
    }
}
