package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Color
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter
import io.github.bogdanr.polyorama.core.stereo.EyeDots
import io.github.bogdanr.polyorama.core.stereo.Stereo
import io.github.bogdanr.polyorama.core.stereo.StereoCard
import io.github.bogdanr.polyorama.core.stereo.StereoDots
import io.github.bogdanr.polyorama.core.stereo.StereoShapes
import io.github.bogdanr.polyorama.scenes.R
import kotlin.random.Random

/**
 * The test card for red-blue glasses (plan stereo-test-card v1): first which mix of light a pair of
 * glasses shows best (page "glasses"), then what this projector
 * and a pair of glasses can do in 3D. Every wall shows the same page, laid out on the design frame.
 *
 * How the two eyes get their pictures: the frame is drawn twice into the same buffer, once with only
 * the red channel open (the eye behind the red lens) and once with the other lens' channels. Black
 * stays black for both, so nothing ghosts where nothing is drawn. Words and anything meant to sit
 * on the wall itself are drawn once, in all channels.
 *
 * Depths are centimetres in front of or behind the wall, turned into this picture's pixels from its
 * measured width ([SceneHost.pictureWidthCm]); without a measure the labels carry a "~".
 */
class StereoDraw(private val ctx: Context) : SceneDraw {
    private val rects = RectBatch(MAX_DOTS)
    private val lines = LineBatch(MAX_EDGES)
    private val text = TextPainter()
    private val view = LineBatch.View()
    private var fails = 0
    private var dotsKey = ""
    private var dots: List<EyeDots> = emptyList()

    override fun created() { rects.created(); lines.created(); text.created() }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val n = frame(s, tS, w, h)
        fails = 0
        n
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("stereo frame", t)
        glColorMask(true, true, true, true)
        0
    }

    private fun frame(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val def = s.def ?: return 0
        val p = def.normalize(s.params)
        view.fit(w, h, Design.W, Design.H)
        val page = def.option(p, "page")
        val colour = def.option(p, "colour")
        val red = def.option(p, "red").toIntOrNull() ?: 100
        val other = def.option(p, "other").toIntOrNull() ?: 100
        val line = def.option(p, "line").toIntOrNull() ?: 12
        val redLeft = def.option(p, "eyes") == "red_left"
        val glasses = Glasses(redLeft, red, StereoCard.green(colour, other), StereoCard.blue(colour, other))
        val measured = SceneHost.current.pictureWidthCm()
        val pxPerCm = Design.W / (if (measured > 0) measured else Stereo.DEFAULT_WIDTH_CM)
        val eyesCm = Stereo.EYES_ADULT_CM
        val reach = def.option(p, "reach").toIntOrNull() ?: 0
        val n = when (page) {
            "pendulum" -> pendulum(colour, red, other, tS, w, h)
            "shapes" -> shapes(redLeft, colour, red, other, pxPerCm, eyesCm, tS, w, h)
            "secret" -> secret(colour, w, h)
            "glitter" -> glitter(colour, red, other, tS, w, h)
            "filters" -> filters(w, h)
            "leak" -> leak(w, h)
            "order" -> order(glasses, pxPerCm, eyesCm, w, h)
            "numbers", "answers" -> numbers(s, glasses, pxPerCm, eyesCm, measured > 0, page == "answers", w, h)
            else -> rings(page, StereoCard.cells(page, colour, red, other, line), redLeft, pxPerCm, eyesCm, measured > 0, reach, w, h)
        }
        glColorMask(true, true, true, true)
        return n
    }

    /** Which lens is where, and the light each eye's picture is drawn in, in percent of full. */
    private class Glasses(val redLeft: Boolean, red: Int, green: Int, blue: Int) {
        private val redInk = Color.rgb(255 * red / 100, 0, 0)
        private val otherInk = Color.rgb(0, 255 * green / 100, 255 * blue / 100)
        private val g = green > 0
        private val b = blue > 0

        /** Opens only the channels the [left] (or right) eye sees; returns the colour to draw its picture in. */
        fun open(left: Boolean): Int =
            if (left == redLeft) { glColorMask(true, false, false, true); redInk }
            else { glColorMask(false, g, b, true); otherInk }
    }

    /**
     * The pages of numbered rings ("glasses", "levels", "lines", "depth"): in each ring on the wall
     * the same small ring floats, and one thing differs from cell to cell ([StereoCard.cells]): the
     * mix of light, how bright each eye's picture is, how thick the line is, how deep it floats.
     * The answer is a number, by looking, like at the optician's, and it goes into the scene's
     * options. A ghost sits as far from its picture as the two eyes' pictures are apart, so the
     * deeper a thing is, the sooner it doubles. Each eye's picture is drawn in its own light only,
     * so no channel is closed here.
     */
    private fun rings(page: String, cells: List<StereoCard.Cell>, redLeft: Boolean, pxPerCm: Float, eyesCm: Double, measured: Boolean, reach: Int, w: Int, h: Int): Int {
        val big = cells.size <= 2 * CELL_COLS
        val ringR = if (big) CELL_RING else CELL_RING_SMALL
        val y0 = if (big) CELL_Y0 else CELL_Y0_SMALL
        val dy = if (big) CELL_DY else CELL_DY_SMALL
        fun cx(i: Int) = CELL_X0 + (i % CELL_COLS) * CELL_DX
        fun cy(i: Int) = y0 + (i / CELL_COLS) * dy
        // in front of the wall the left eye's picture is the one on the right; behind it, on the left
        fun redDx(c: StereoCard.Cell): Float {
            val half = (Stereo.disparityCm(c.depthCm.toDouble(), eyesCm) * pxPerCm / 2).toFloat()
            return if (redLeft) half else -half
        }
        rects.begin()
        for ((i, c) in cells.withIndex()) {
            // page deep: the rings beyond this wall's reach have a dim ring round them
            rects.ring(cx(i), cy(i), ringR, Design.STROKE * 1.5f, if (page == "deep" && c.depthCm > reach) BEYOND else Design.TEXT)
            floating(cx(i) + redDx(c), cy(i), c.line, Color.rgb(255 * c.red / 100, 0, 0))
            floating(cx(i) - redDx(c), cy(i), c.line, Color.rgb(0, 255 * c.green / 100, 255 * c.blue / 100))
        }
        rects.draw(view)
        for ((i, c) in cells.withIndex()) {
            words("${i + 1}", cx(i) - ringR - 44f, cy(i) + 18f, 1, w, h, Design.TITLE)
            if (page != "depth" && page != "deep") continue
            val id = when {
                c.depthCm < 0 && measured -> R.string.stereo_behind
                c.depthCm < 0 -> R.string.stereo_behind_about
                measured -> R.string.stereo_front
                else -> R.string.stereo_front_about
            }
            words(ctx.getString(id, Math.abs(c.depthCm)), cx(i), cy(i) + ringR + 38f, 1, w, h)
        }
        hint(when (page) { "glasses" -> R.string.stereo_hint_glasses; "depth" -> R.string.stereo_hint_depth; "deep" -> R.string.stereo_hint_deep; else -> R.string.stereo_hint_cleanest }, w, h)
        return rects.count
    }

    /** One eye's picture of the small ring: a ring with a dot in it, or a filled disc for [line] 0. */
    private fun floating(x: Float, y: Float, line: Int, argb: Int) {
        if (line <= 0) { rects.disc(x, y, FLOAT_RING, argb); return }
        rects.ring(x, y, FLOAT_RING, line.toFloat(), argb)
        if (line <= 12) rects.disc(x, y, Math.max(line.toFloat(), 5f), argb)
    }

    private fun redInk(pct: Int) = Color.rgb(255 * pct / 100, 0, 0)

    private fun otherInk(colour: String, pct: Int) =
        Color.rgb(0, 255 * StereoCard.green(colour, pct) / 100, 255 * StereoCard.blue(colour, pct) / 100)

    /** One picture for both eyes, as bright as [red] and [other] percent for each. */
    private fun bothInk(colour: String, red: Int, other: Int) =
        Color.rgb(255 * red / 100, 255 * StereoCard.green(colour, other) / 100, 255 * StereoCard.blue(colour, other) / 100)

    /**
     * Page "pendulum": depth without a second picture (the Pulfrich effect). An eye that gets less
     * light answers a few thousandths of a second late, so it sees a thing moving sideways where
     * it was a moment ago, and the two eyes together put it nearer or farther. A dot swinging
     * left and right then goes round in a circle, towards the viewer and away. Each dot is drawn
     * once, so nothing can ghost. 1: as bright for both eyes as the card's options say; 2: bright
     * for the red-lens eye, dim for the other; 3: the reverse (it must go round the other way);
     * 4: dots on a drum turning about a vertical axis, drawn flat, which only the late eye can
     * tell which way it turns. The short posts are on the wall, to circle around.
     */
    private fun pendulum(colour: String, red: Int, other: Int, tS: Double, w: Int, h: Int): Int {
        val mixes = arrayOf(intArrayOf(red, other), intArrayOf(100, 20), intArrayOf(20, 100))
        val cx = Design.W / 2
        rects.begin()
        for ((i, m) in mixes.withIndex()) {
            val y = PEND_Y0 + i * PEND_DY
            rects.rect(cx - 4f, y - PEND_R - 34f, 8f, 24f, 3f, Design.TEXT)
            rects.rect(cx - 4f, y + PEND_R + 10f, 8f, 24f, 3f, Design.TEXT)
            rects.disc(cx + PEND_SWING * Math.sin(2 * Math.PI * tS / PEND_S).toFloat(), y, PEND_R, bothInk(colour, m[0], m[1]))
        }
        val rnd = Random(31L)
        val ink = bothInk(colour, 100, 20)
        repeat(DRUM_DOTS) {
            val turn = 2 * Math.PI * (rnd.nextDouble() + tS / DRUM_S)
            val y = DRUM_Y + (rnd.nextFloat() - 0.5f) * DRUM_H
            rects.disc(cx + DRUM_R * Math.sin(turn).toFloat(), y, DRUM_DOT, ink)
        }
        rects.draw(view)
        for (i in mixes.indices) words("${i + 1}", PEND_LABEL_X, PEND_Y0 + i * PEND_DY + 18f, 1, w, h, Design.TITLE)
        words("4", PEND_LABEL_X, DRUM_Y + 18f, 1, w, h, Design.TITLE)
        hint(R.string.stereo_hint_pendulum, w, h)
        return rects.count
    }

    /**
     * Page "shapes": solids drawn in lines, turning half in front of the wall and half behind it,
     * each inside a ring that is on the wall. 1: a cube; 2: the same cube with the two eyes'
     * pictures swapped, so near and far change places and it seems to bend as it turns; 3: the
     * four-dimensional cube, whose inner cube keeps coming out while the outer one goes in. Every
     * corner is where each eye would really see it ([Stereo.onWallCm]).
     */
    private fun shapes(redLeft: Boolean, colour: String, red: Int, other: Int, pxPerCm: Float, eyesCm: Double, tS: Double, w: Int, h: Int): Int {
        val turn = tS * 0.5
        val cube = StereoShapes.cube(turn, SHAPE_TIP, SHAPE_CM)
        val tesseract = StereoShapes.tesseract(tS * 0.4, turn * 0.5, SHAPE_TIP, SHAPE_CM)
        rects.begin()
        for (i in 0 until 3) rects.ring(SHAPE_X0 + i * SHAPE_DX, SHAPE_Y, SHAPE_RING, Design.STROKE * 1.5f, Design.TEXT)
        rects.draw(view)
        lines.begin()
        for (i in 0 until 3) {
            val corners = if (i == 2) tesseract else cube
            val edges = if (i == 2) StereoShapes.TESSERACT_EDGES else StereoShapes.CUBE_EDGES
            val cx = SHAPE_X0 + i * SHAPE_DX
            for (left in booleanArrayOf(true, false)) {
                // 2: each eye is given the other eye's picture
                val seenFromLeft = left != (i == 1)
                val eye = if (seenFromLeft) -eyesCm / 2 else eyesCm / 2
                val ink = if (left == redLeft) redInk(red) else otherInk(colour, other)
                for (e in edges) {
                    val a = corners[e[0]]
                    val b = corners[e[1]]
                    lines.seg(cx + (Stereo.onWallCm(a[0], a[2], eye) * pxPerCm).toFloat(), SHAPE_Y - (Stereo.onWallCm(a[1], a[2], 0.0) * pxPerCm).toFloat(), 0f,
                        cx + (Stereo.onWallCm(b[0], b[2], eye) * pxPerCm).toFloat(), SHAPE_Y - (Stereo.onWallCm(b[1], b[2], 0.0) * pxPerCm).toFloat(), 0f, SHAPE_LINE, ink)
                }
            }
        }
        lines.draw(view)
        for (i in 0 until 3) words("${i + 1}", SHAPE_X0 + i * SHAPE_DX, SHAPE_Y + SHAPE_RING + 62f, 1, w, h, Design.TITLE)
        hint(R.string.stereo_hint_shapes, w, h)
        return rects.count + lines.count
    }

    /**
     * Page "secret": what the glasses can keep from the bare eye and from the other eye. Six
     * digits, each drawn for one eye only, each under something bright for the other eye
     * ([StereoCard.SECRETS]). Read without the glasses, then with one eye at a time: a digit that
     * shows only through its lens is a way of hiding that works. No depth is used anywhere.
     */
    private fun secret(colour: String, w: Int, h: Int): Int {
        val gridW = SECRET_COLS * SECRET_CELL
        val gridH = SECRET_ROWS * SECRET_CELL
        rects.begin()
        for (i in StereoCard.SECRETS.indices) {
            val forOther = i < CELL_COLS
            val kind = i % CELL_COLS
            val x0 = CELL_X0 + kind * CELL_DX - gridW / 2
            val y0 = CELL_Y0 + (i / CELL_COLS) * CELL_DY - gridH / 2
            val rnd = Random(4711L + i)
            val digit = StereoCard.SECRETS[i]
            val messagePct = if (forOther) StereoCard.SECRET_OTHER else StereoCard.SECRET_RED
            // the secret in its eye's light, what hides it in the other eye's
            fun ink(message: Boolean, pct: Int) = if (message == forOther) otherInk(colour, pct) else redInk(pct)
            fun cell(col: Int, row: Int, argb: Int) =
                rects.rect(x0 + col * SECRET_CELL + 1f, y0 + row * SECRET_CELL + 1f, SECRET_CELL - 2f, SECRET_CELL - 2f, 3f, argb)
            // the digit sits one cell in from every side of the grid
            fun inDigit(d: Int, col: Int, row: Int) = StereoCard.lit(d, col - 1, row - 1)
            when (kind) {
                0 -> for (row in 0 until SECRET_ROWS) for (col in 0 until SECRET_COLS) cell(col, row, ink(false, 35 + rnd.nextInt(66)))
                1 -> for (row in 0 until SECRET_ROWS) for (col in 0 until SECRET_COLS) if (inDigit(StereoCard.DECOYS[i], col, row)) cell(col, row, ink(false, 100))
                else -> repeat(SECRET_DOTS) { rects.disc(x0 + rnd.nextFloat() * gridW, y0 + rnd.nextFloat() * gridH, SECRET_DOT, ink(false, 100)) }
            }
            if (kind == 2) {
                // the secret's dots only inside the digit, about as dense there as the dots that hide it
                var left = SECRET_DOTS / 3
                var tries = 0
                while (left > 0 && tries++ < 20000) {
                    val x = rnd.nextFloat() * gridW
                    val y = rnd.nextFloat() * gridH
                    if (!inDigit(digit, (x / SECRET_CELL).toInt(), (y / SECRET_CELL).toInt())) continue
                    rects.disc(x0 + x, y0 + y, SECRET_DOT, ink(true, messagePct))
                    left--
                }
            } else for (row in 0 until SECRET_ROWS) for (col in 0 until SECRET_COLS) if (inDigit(digit, col, row)) cell(col, row, ink(true, messagePct))
        }
        rects.draw(view)
        for (i in StereoCard.SECRETS.indices)
            words(('A' + i).toString(), CELL_X0 + (i % CELL_COLS) * CELL_DX - gridW / 2 - 60f, CELL_Y0 + (i / CELL_COLS) * CELL_DY + 18f, 1, w, h, Design.TITLE)
        hint(R.string.stereo_hint_secret, w, h)
        return rects.count
    }

    /**
     * Page "glitter": a thing bright for one eye and dark for the other can look like polished
     * metal, which no flat picture can. Six tries, to tell which ones shimmer with this pair:
     * the same for both eyes (1, for comparison), for one eye only (2, 3), bright for one eye
     * where it is dark for the other (4), facets each lit for one eye, the other or both (5),
     * and the same facets slowly changing (6). No depth is used anywhere.
     */
    private fun glitter(colour: String, red: Int, other: Int, tS: Double, w: Int, h: Int): Int {
        val r = redInk(red)
        val o = otherInk(colour, other)
        rects.begin()
        for (i in 0 until 6) {
            val cx = CELL_X0 + (i % CELL_COLS) * CELL_DX
            val cy = CELL_Y0 + (i / CELL_COLS) * CELL_DY
            when (i) {
                0 -> { rects.disc(cx, cy, GEM_R, r); rects.disc(cx, cy, GEM_R, o) }
                1 -> rects.disc(cx, cy, GEM_R, r)
                2 -> rects.disc(cx, cy, GEM_R, o)
                3 -> { rects.disc(cx, cy, GEM_R * 0.6f, r); rects.ring(cx, cy, GEM_R, GEM_R * 0.4f, o) }
                else -> {
                    val rnd = Random(977L + i)
                    for (row in 0 until FACETS) for (col in 0 until FACETS) {
                        val fx = cx + (col - FACETS / 2f + 0.5f) * FACET
                        val fy = cy + (row - FACETS / 2f + 0.5f) * FACET
                        val p1 = rnd.nextFloat(); val p2 = rnd.nextFloat()
                        val t1 = 2.5 + 2.0 * rnd.nextFloat(); val t2 = 2.5 + 2.0 * rnd.nextFloat()
                        if (Math.hypot((fx - cx).toDouble(), (fy - cy).toDouble()) > GEM_R) continue
                        // each facet's light for each eye: fixed (5), or rising and falling on its own slow clock (6)
                        val a = if (i == 4) (if (p1 < 0.5f) 1.0 else 0.0) else 0.5 + 0.5 * Math.sin(2 * Math.PI * (tS / t1 + p1))
                        val b = if (i == 4) (if (p2 < 0.5f) 1.0 else 0.0) else 0.5 + 0.5 * Math.sin(2 * Math.PI * (tS / t2 + p2))
                        rects.rect(fx - FACET / 2 + 1f, fy - FACET / 2 + 1f, FACET - 2f, FACET - 2f, 3f, redInk((red * a).toInt()))
                        rects.rect(fx - FACET / 2 + 1f, fy - FACET / 2 + 1f, FACET - 2f, FACET - 2f, 3f, otherInk(colour, (other * b).toInt()))
                    }
                }
            }
        }
        rects.draw(view)
        for (i in 0 until 6)
            words("${i + 1}", CELL_X0 + (i % CELL_COLS) * CELL_DX - GEM_R - 60f, CELL_Y0 + (i / CELL_COLS) * CELL_DY + 18f, 1, w, h, Design.TITLE)
        hint(R.string.stereo_hint_glitter, w, h)
        return rects.count
    }

    /**
     * Page 1: red, green and blue patches at five levels. Through one lens at a time, the patches
     * still seen tell which colours that lens lets through and how bright a picture meant for the
     * other eye may be before it ghosts. Plain colours: the glasses' settings play no part.
     */
    private fun filters(w: Int, h: Int): Int {
        val levels = StereoCard.LEVELS
        val gridW = levels.size * PATCH_W + (levels.size - 1) * PATCH_GAP_X
        val x0 = (Design.W - gridW) / 2
        rects.begin()
        for (row in 0 until 3) for ((col, level) in levels.withIndex()) {
            val v = 255 * level / 100
            val argb = Color.rgb(if (row == 0) v else 0, if (row == 1) v else 0, if (row == 2) v else 0)
            rects.rect(x0 + col * (PATCH_W + PATCH_GAP_X), PATCH_TOP + row * (PATCH_H + PATCH_GAP_Y), PATCH_W, PATCH_H, 6f, argb)
        }
        rects.draw(view)
        for ((col, level) in levels.withIndex()) words("$level", x0 + col * (PATCH_W + PATCH_GAP_X) + PATCH_W / 2, PATCH_TOP - 24f, 1, w, h)
        hint(R.string.stereo_hint_filters, w, h)
        return rects.count
    }

    /**
     * Page "leak": how much of the other eye's picture each lens lets through, as a number
     * ([StereoCard.LEAKS]). In every row a bar of full light that the lens named on the left should
     * stop, and under it, touching it, patches of that lens' own light from dim to bright. Seen
     * through that lens alone, the patch that is as bright as the bar is the answer; "darker than
     * the first" and "brighter than the last" are answers too. Plain lights, as on page "filters".
     */
    private fun leak(w: Int, h: Int): Int {
        val levels = StereoCard.LEAK_LEVELS
        val barW = levels.size * LEAK_W + (levels.size - 1) * LEAK_GAP_X
        fun light(channel: Int, level: Int): Int {
            val v = 255 * level / 100
            return Color.rgb(if (channel == 0) v else 0, if (channel == 1) v else 0, if (channel == 2) v else 0)
        }
        fun top(row: Int) = LEAK_TOP + row * (2 * LEAK_H + LEAK_GAP_Y)
        rects.begin()
        for ((row, r) in StereoCard.LEAKS.withIndex()) {
            rects.rect(LEAK_X0, top(row), barW, LEAK_H, 0f, light(r.from, 100))
            for ((col, level) in levels.withIndex())
                rects.rect(LEAK_X0 + col * (LEAK_W + LEAK_GAP_X), top(row) + LEAK_H, LEAK_W, LEAK_H, 0f, light(r.own, level))
        }
        rects.draw(view)
        for ((col, level) in levels.withIndex()) words("$level", LEAK_X0 + col * (LEAK_W + LEAK_GAP_X) + LEAK_W / 2, LEAK_TOP - 20f, 1, w, h)
        for ((row, r) in StereoCard.LEAKS.withIndex()) {
            words(('A' + row).toString(), LEAK_LETTER_X, top(row) + LEAK_H + 18f, 1, w, h, Design.TITLE)
            words(ctx.getString(if (r.redLens) R.string.stereo_leak_red else R.string.stereo_leak_other), LEAK_NAME_X, top(row) + LEAK_H + 10f, 0, w, h)
        }
        hint(R.string.stereo_hint_leak, w, h)
        return rects.count
    }

    /**
     * Page 2: a ring on the wall and a disc that must float in front of it. If the disc sinks
     * behind the ring, the lenses are the other way round than `eyes` says.
     */
    private fun order(g: Glasses, pxPerCm: Float, eyesCm: Double, w: Int, h: Int): Int {
        val cx = Design.W / 2
        rects.begin()
        rects.ring(cx, ORDER_Y, ORDER_RING, Design.STROKE * 1.5f, Design.TEXT)
        rects.draw(view)
        val half = (Stereo.disparityCm(StereoCard.ORDER_FRONT_CM.toDouble(), eyesCm) * pxPerCm / 2).toFloat()
        for (left in booleanArrayOf(true, false)) {
            val ink = g.open(left)
            rects.begin()
            // in front of the wall the left eye's picture is the one on the right
            rects.disc(cx + if (left) half else -half, ORDER_Y, ORDER_DISC, ink)
            rects.draw(view)
        }
        glColorMask(true, true, true, true)
        hint(R.string.stereo_hint_order, w, h)
        return 3
    }

    /**
     * Page 3: ten panels of random dots, each hiding a digit at its own depth: the top row behind
     * the wall, the bottom row in front. The digits someone can read are the depths this wall and
     * these glasses can show to that person.
     */
    private fun numbers(s: SceneSnap, g: Glasses, pxPerCm: Float, eyesCm: Double, measured: Boolean, answers: Boolean, w: Int, h: Int): Int {
        val behind = StereoCard.BEHIND_CM
        val front = StereoCard.FRONT_CM
        val digits = StereoCard.digits(s.seed, s.strip)
        val key = "${s.seed} ${s.strip} $pxPerCm $eyesCm"
        if (key != dotsKey) {
            dots = List(digits.size) { i ->
                val depth = if (i < behind.size) -behind[i] else front[i - behind.size]
                val disparity = (Stereo.disparityCm(depth.toDouble(), eyesCm) * pxPerCm).toFloat()
                val d = digits[i]
                StereoDots.panel(s.seed * 131 + s.strip * 17 + i, PANEL_W, PANEL_H, DOTS_PER_PX, disparity) { x, y ->
                    val col = Math.floor(((x - GLYPH_X) / GLYPH_CELL).toDouble()).toInt()
                    val row = Math.floor(((y - GLYPH_Y) / GLYPH_CELL).toDouble()).toInt()
                    StereoCard.lit(d, col, row)
                }
            }
            dotsKey = key
        }
        var drawn = 0
        for (left in booleanArrayOf(true, false)) {
            val ink = g.open(left)
            rects.begin()
            for ((i, panel) in dots.withIndex()) {
                val px = panelX(i % behind.size)
                val py = if (i < behind.size) ROW_TOP else ROW_BOTTOM
                val d = if (left) panel.left else panel.right
                var k = 0
                while (k < d.size) { rects.disc(px + d[k], py + d[k + 1], DOT_R, ink); k += 2 }
            }
            rects.draw(view)
            drawn += rects.count
        }
        glColorMask(true, true, true, true)
        for (i in digits.indices) {
            val top = i < behind.size
            val cm = if (top) behind[i] else front[i - behind.size]
            val id = when {
                top && measured -> R.string.stereo_behind
                top -> R.string.stereo_behind_about
                measured -> R.string.stereo_front
                else -> R.string.stereo_front_about
            }
            words(ctx.getString(id, cm), panelX(i % behind.size) + PANEL_W / 2, (if (top) ROW_TOP else ROW_BOTTOM) + PANEL_H + 34f, 1, w, h)
        }
        if (answers) words(ctx.getString(R.string.stereo_answers, digits.take(behind.size).joinToString(" "), digits.drop(behind.size).joinToString(" ")),
            Design.W / 2, HINT_Y, 1, w, h)
        else hint(R.string.stereo_hint_numbers, w, h)
        return drawn
    }

    private fun panelX(col: Int) = Design.SAFE + col * (PANEL_W + PANEL_GAP)

    private fun hint(id: Int, w: Int, h: Int) = words(ctx.getString(id), Design.W / 2, HINT_Y, 1, w, h)

    /** Words on the wall itself, for both eyes: design px, [align] 0 left, 1 centre, 2 right. */
    private fun words(t: String, x: Float, y: Float, align: Int, w: Int, h: Int, size: Float = Design.BODY) =
        text.draw(t, view.offX + x * view.scale, view.offY + y * view.scale, Math.round(size * view.scale), Design.TEXT, align, w, h)

    companion object {
        /** Both rows of panels for one eye, with room to spare. */
        const val MAX_DOTS = 8000

        // the pages of numbered rings: three cells across, a number left of each ring; two rows
        // of big rings (with room for a label under each) or three rows of smaller ones
        const val CELL_COLS = 3
        const val CELL_X0 = 290f
        const val CELL_DX = 380f
        const val CELL_Y0 = 150f
        const val CELL_DY = 270f
        const val CELL_RING = 105f
        const val CELL_Y0_SMALL = 108f
        const val CELL_DY_SMALL = 192f
        const val CELL_RING_SMALL = 82f
        const val FLOAT_RING = 46f
        /** The ring round a choice this wall is set not to reach: there, but out of the way. */
        val BEYOND = Color.rgb(70, 70, 70)

        // page "pendulum": three swinging dots, then the drum, a number left of each
        const val PEND_Y0 = 100f
        const val PEND_DY = 115f
        const val PEND_R = 22f
        const val PEND_SWING = 400f
        /** One swing there and back, seconds: about 170 cm a second in the middle of a 250 cm picture. */
        const val PEND_S = 2.8
        const val PEND_LABEL_X = 130f
        const val DRUM_Y = 500f
        const val DRUM_H = 130f
        const val DRUM_R = 420f
        const val DRUM_DOT = 9f
        const val DRUM_DOTS = 70
        /** One turn of the drum, seconds. */
        const val DRUM_S = 6.0

        // page "shapes": three solids across, each in a ring on the wall, a number under each
        const val MAX_EDGES = 400
        const val SHAPE_X0 = 240f
        const val SHAPE_DX = 400f
        const val SHAPE_Y = 285f
        const val SHAPE_RING = 186f
        /** No corner farther from the wall than the owner's pair shows well. */
        const val SHAPE_CM = 30.0
        const val SHAPE_TIP = 0.45
        const val SHAPE_LINE = 8f

        // page "secret": a digit of 3 x 5 cells inside a grid one cell wider all round
        const val SECRET_COLS = 5
        const val SECRET_ROWS = 7
        const val SECRET_CELL = 28f
        const val SECRET_DOTS = 260
        const val SECRET_DOT = 4f

        // page "glitter"
        const val GEM_R = 86f
        const val FACETS = 6
        const val FACET = 28f

        // page 1, design px
        const val PATCH_W = 130f
        const val PATCH_H = 72f
        const val PATCH_GAP_X = 24f
        const val PATCH_GAP_Y = 28f
        const val PATCH_TOP = 214f

        // page "leak": four rows, each a bar over eight patches; a letter and the lens' name on the left
        const val LEAK_X0 = 340f
        const val LEAK_W = 100f
        const val LEAK_GAP_X = 12f
        const val LEAK_H = 44f
        const val LEAK_GAP_Y = 40f
        const val LEAK_TOP = 96f
        const val LEAK_LETTER_X = 72f
        const val LEAK_NAME_X = 108f

        // page 2
        const val ORDER_Y = 320f
        const val ORDER_RING = 170f
        const val ORDER_DISC = 56f

        // page 3: five panels across the safe width, two rows, a label under each and the hint line
        const val PANEL_W = 224f
        const val PANEL_H = 240f
        const val PANEL_GAP = 16f
        const val ROW_TOP = 48f
        const val ROW_BOTTOM = 350f
        /** A digit is 3 x 5 cells of this size, centred in its panel. */
        const val GLYPH_CELL = 44f
        const val GLYPH_X = (PANEL_W - StereoCard.GLYPH_COLS * GLYPH_CELL) / 2
        const val GLYPH_Y = (PANEL_H - StereoCard.GLYPH_ROWS * GLYPH_CELL) / 2
        /** Dots 6 px across (keystone breaks up smaller ones) covering a fifth of a panel. */
        const val DOT_R = 3f
        const val DOTS_PER_PX = 0.2f / (3.14159265f * DOT_R * DOT_R)

        /** The one hint line: its baseline, on the safe margin. */
        const val HINT_Y = Design.H - Design.SAFE
    }
}
