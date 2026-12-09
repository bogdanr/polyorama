package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Color
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter
import io.github.bogdanr.polyorama.core.stereo.Glasses
import io.github.bogdanr.polyorama.core.stereo.Stereo
import io.github.bogdanr.polyorama.core.stereo.SolidsDepth
import io.github.bogdanr.polyorama.core.stereo.StereoCard
import io.github.bogdanr.polyorama.core.stereo.StereoRota
import io.github.bogdanr.polyorama.core.stereo.StereoShapes
import io.github.bogdanr.polyorama.scenes.R

/**
 * Solids (scene `solids`): shapes drawn in lines, half in front of the wall and half behind it, for
 * red-blue glasses. It is what the owner's pair showed well on the test card (page "shapes",
 * 2026-11-16): lines, and nothing more than about 40 cm from the wall, because a ghost sits as far
 * from its picture as the two eyes' pictures are apart.
 *
 * The shapes ([SHAPES]; the owner's four and the ones he asked for after them): the four-dimensional
 * cube turning itself inside out, a gyroscope of three rings each turning inside the next, a knot
 * whose line draws itself, a pyramid, a Möbius band, the solid of twelve pentagons,
 * a line that never repeats, a doughnut of rings going round. With `shape` = all every wall shows
 * another one and they change one wall at a time ([StereoRota]); each comes by growing and goes by
 * shrinking, never in one frame. Every point is drawn where each eye would really see it ([Stereo.onWallCm]), the red-lens
 * eye's picture in red, the other's in the other lens' light. Nothing else is on the wall.
 */
class SolidsDraw(private val ctx: Context) : SceneDraw {
    private val lines = LineBatch(MAX_SEGMENTS)
    private val view = LineBatch.View()
    private val text = TextPainter()
    private val knot = StereoShapes.knot(KNOT_POINTS)
    /** The segments of this frame, cm around the picture's centre: ax, ay, az, bx, by, bz. */
    private val seg = DoubleArray(MAX_SEGMENTS * 3)
    /** How each segment looks: its part of the red-lens eye's light, of the other eye's, and its width (design px). */
    private val look = FloatArray(MAX_SEGMENTS / 2 * 3)
    private var n = 0
    /** The look the next segments get ([add]). */
    private var redPart = 1f
    private var otherPart = 1f
    private var width = LINE
    private var fails = 0

    override fun created() { lines.created(); text.created() }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val drawn = frame(s, tS, w, h)
        fails = 0
        drawn
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("solids frame", t)
        0
    }

    private fun frame(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val def = s.def ?: return 0
        val p = def.normalize(s.params)
        view.fit(w, h, Design.W, Design.H)
        // The pair of glasses is the room's (plan 3d-glasses v1), found by the calibration in Settings.
        val pair = Glasses.redBlue(SceneHost.current::setting)
        val red = pair.red
        val redLeft = pair.redLeft
        val measured = SceneHost.current.pictureWidthCm()
        val pxPerCm = Design.W / (if (measured > 0) measured else Stereo.DEFAULT_WIDTH_CM)

        // One shape that stays, or every wall another one: then the room's rota says which, since when and until when.
        val asked = def.option(p, "shape")
        val slot = if (asked == "all") StereoRota.slot(s.strips, SHAPES.size, s.strip, tS) else null
        val shape = if (slot != null) SHAPES[slot.shape] else asked
        val since = slot?.sinceS ?: tS
        val left = slot?.leftS ?: Double.MAX_VALUE
        val grown = ease(since / GROW_S) * ease(left / GROW_S)

        val turn = tS * TURN
        val tip = TIP + TIP_SWAY * Math.sin(tS * 0.13)
        n = 0
        redPart = 1f; otherPart = 1f; width = LINE
        when (shape) {
            "knot" -> knot(since, left, turn, tip)
            "pyramid" -> solid(StereoShapes.REGULAR[0], grown, turn, tip)
            "dodecahedron" -> solid(StereoShapes.REGULAR[4], grown, turn, tip)
            "icosahedron" -> solid(StereoShapes.REGULAR[3], grown, turn, tip)
            "gyroscope" -> gyroscope(tS, grown, tip)
            "moebius" -> moebius(grown, turn, tip)
            "endless" -> endless(tS, grown)
            "doughnut" -> doughnut(tS, grown, turn, tip)
            else -> tesseract(tS, grown, turn, tip)
        }

        // every point of the shape as far in front of the wall as its middle is now
        val out = SolidsDepth.centreCm(def.option(p, "depth"), tS, s.strip, s.strips, pair.reachCm)
        if (out != 0.0) for (k in 0 until n) { seg[k * 6 + 2] += out; seg[k * 6 + 5] += out }

        val cx = Design.W / 2
        val cy = Design.H / 2
        val green = pair.green
        val blue = pair.blue
        lines.begin()
        for (leftEye in booleanArrayOf(true, false)) {
            val eye = if (leftEye) -Stereo.EYES_ADULT_CM / 2 else Stereo.EYES_ADULT_CM / 2
            val seesRed = leftEye == redLeft
            for (k in 0 until n) {
                val i = k * 6
                // each eye's picture in its own light, as bright as this segment's colour asks of that eye
                val ink = if (seesRed) Color.rgb((2.55f * red * look[k * 3]).toInt(), 0, 0)
                else Color.rgb(0, (2.55f * green * look[k * 3 + 1]).toInt(), (2.55f * blue * look[k * 3 + 1]).toInt())
                lines.seg(
                    cx + (Stereo.onWallCm(seg[i], seg[i + 2], eye) * pxPerCm).toFloat(), cy - (Stereo.onWallCm(seg[i + 1], seg[i + 2], 0.0) * pxPerCm).toFloat(), 0f,
                    cx + (Stereo.onWallCm(seg[i + 3], seg[i + 5], eye) * pxPerCm).toFloat(), cy - (Stereo.onWallCm(seg[i + 4], seg[i + 5], 0.0) * pxPerCm).toFloat(), 0f,
                    look[k * 3 + 2], ink)
            }
        }
        lines.draw(view)
        // The one hint, as the scene starts: on the wall itself, for both eyes, coming and going gently.
        val hint = ease(tS / 1.0) * ease((HINT_S - tS) / 2.0)
        if (hint > 0.02) {
            val v = (255 * hint).toInt()
            text.draw(ctx.getString(R.string.solids_hint_glasses), view.offX + Design.W / 2 * view.scale, view.offY + (Design.H - Design.SAFE) * view.scale,
                Math.round(Design.BODY * view.scale), Color.rgb(v, v, v), 1, w, h)
        }
        return lines.count
    }

    private fun add(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double) {
        if (n >= MAX_SEGMENTS / 2) return
        look[n * 3] = redPart; look[n * 3 + 1] = otherPart; look[n * 3 + 2] = width
        val i = n++ * 6
        seg[i] = ax; seg[i + 1] = ay; seg[i + 2] = az
        seg[i + 3] = bx; seg[i + 4] = by; seg[i + 5] = bz
    }

    private fun add(a: DoubleArray, b: DoubleArray) = add(a[0], a[1], a[2], b[0], b[1], b[2])

    /**
     * A line through the points [at] gives for 0, 1, 2 ..., drawn from [from] to [to]. Both may
     * fall between two points, so a line that draws itself grows evenly.
     */
    private inline fun line(from: Double, to: Double, at: (Double) -> DoubleArray) {
        if (to - from < 1e-6) return
        var prev = at(from)
        var i = Math.floor(from).toInt() + 1
        while (i < to) {
            val q = at(i.toDouble())
            add(prev, q)
            prev = q
            i++
        }
        add(prev, at(to))
    }

    /** The middle part of the edge from [a] to [b], [grown] of it (0 = nothing, 1 = all). */
    private fun edge(a: DoubleArray, b: DoubleArray, grown: Double) {
        if (grown <= 0.0) return
        val k = (1 - grown) / 2
        add(a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k, a[2] + (b[2] - a[2]) * k,
            b[0] + (a[0] - b[0]) * k, b[1] + (a[1] - b[1]) * k, b[2] + (a[2] - b[2]) * k)
    }

    /** The four-dimensional cube: its inner cube keeps coming out while the outer one goes in. */
    private fun tesseract(tS: Double, grown: Double, turn: Double, tip: Double) {
        val c = StereoShapes.tesseract(tS * INSIDE_OUT, turn * 0.5, tip, RADIUS_CM)
        for (e in StereoShapes.TESSERACT_EDGES) edge(c[e[0]], c[e[1]], grown)
    }

    /** A regular solid: it grows out of the middles of its edges and goes back into them. */
    private fun solid(solid: StereoShapes.Solid, grown: Double, turn: Double, tip: Double) {
        for (e in solid.edges)
            edge(StereoShapes.placed(solid.corners[e[0]], turn, tip, RADIUS_CM), StereoShapes.placed(solid.corners[e[1]], turn, tip, RADIUS_CM), grown)
    }

    /**
     * The knot: its line draws itself from one end, the whole knot turns, then the line is taken
     * back from the end it started at. Both ends move along the line by parts of a point, so the
     * line grows evenly however few points it has.
     */
    private fun knot(since: Double, left: Double, turn: Double, tip: Double) {
        val head = ease(since / KNOT_DRAW_S) * KNOT_POINTS
        val tail = if (left > KNOT_ERASE_S) 0.0 else ease(1 - left / KNOT_ERASE_S) * KNOT_POINTS
        if (head - tail < 1e-6) return
        var prev = knotAt(tail, turn, tip)
        var i = Math.floor(tail).toInt() + 1
        while (i < head) {
            val q = knotAt(i.toDouble(), turn, tip)
            add(prev[0], prev[1], prev[2], q[0], q[1], q[2])
            prev = q
            i++
        }
        val q = knotAt(head, turn, tip)
        add(prev[0], prev[1], prev[2], q[0], q[1], q[2])
    }

    /** The knot's point at [at] points along the line, parts of a point included. */
    private fun knotAt(at: Double, turn: Double, tip: Double): DoubleArray {
        val i = Math.floor(at).toInt()
        val f = at - i
        val a = knot[Math.floorMod(i, KNOT_POINTS)]
        val b = knot[Math.floorMod(i + 1, KNOT_POINTS)]
        return StereoShapes.placed(doubleArrayOf(a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f), turn, tip, RADIUS_CM)
    }

    /**
     * A gyroscope: three rings, each turning about an axis that lies in the next one out, the
     * outermost about the vertical. The rings draw themselves when they come.
     */
    private fun gyroscope(tS: Double, grown: Double, tip: Double) {
        val outer = tS * 0.45
        val middle = tS * 0.7
        val inner = tS * 1.0
        for (k in GYRO_RINGS.indices) line(0.0, grown * RING_PARTS) { j ->
            val t = 2 * Math.PI * j / RING_PARTS
            var x = GYRO_RINGS[k] * Math.cos(t)
            var y = GYRO_RINGS[k] * Math.sin(t)
            var z = 0.0
            if (k >= 2) { val x1 = x * Math.cos(inner) + z * Math.sin(inner); z = -x * Math.sin(inner) + z * Math.cos(inner); x = x1 }
            if (k >= 1) { val y1 = y * Math.cos(middle) - z * Math.sin(middle); z = y * Math.sin(middle) + z * Math.cos(middle); y = y1 }
            StereoShapes.placed(doubleArrayOf(x, y, z), outer, tip, RADIUS_CM)
        }
    }

    /**
     * A Möbius band: a ribbon joined to itself after half a twist, so it has one side and one
     * edge. The edge is one line that goes round twice; the rungs across show the twist.
     */
    private fun moebius(grown: Double, turn: Double, tip: Double) {
        fun at(u: Double, v: Double): DoubleArray {
            val r = MOEBIUS_R + v * Math.cos(u / 2)
            return StereoShapes.placed(doubleArrayOf(r * Math.cos(u), r * Math.sin(u), v * Math.sin(u / 2)), turn, tip, RADIUS_CM)
        }
        line(0.0, grown * MOEBIUS_PARTS) { j -> at(4 * Math.PI * j / MOEBIUS_PARTS, MOEBIUS_W) }
        for (i in 0 until MOEBIUS_RUNGS) { val u = 2 * Math.PI * i / MOEBIUS_RUNGS; edge(at(u, -MOEBIUS_W), at(u, MOEBIUS_W), grown) }
    }

    /**
     * A line that never repeats: one closed line weaving across, up and into the wall at three
     * paces, whose shape drifts all the time. It does not turn, so it may be wider than the
     * solids: only its depth is held to what the glasses show.
     */
    private fun endless(tS: Double, grown: Double) {
        line(0.0, grown * ENDLESS_PARTS) { j ->
            val t = 2 * Math.PI * j / ENDLESS_PARTS
            doubleArrayOf(ENDLESS_ACROSS_CM * Math.sin(3 * t + 0.21 * tS), ENDLESS_UP_CM * Math.sin(2 * t), ENDLESS_DEEP_CM * Math.sin(5 * t + 0.13 * tS))
        }
    }

    /** A doughnut made of rings round its tube, the rings travelling round it. */
    private fun doughnut(tS: Double, grown: Double, turn: Double, tip: Double) {
        for (m in 0 until DOUGHNUT_RINGS) {
            val round = 2 * Math.PI * (m + tS * DOUGHNUT_FLOW) / DOUGHNUT_RINGS
            line(0.0, grown * DOUGHNUT_PARTS) { j ->
                val t = 2 * Math.PI * j / DOUGHNUT_PARTS
                val r = DOUGHNUT_R + DOUGHNUT_TUBE * Math.cos(t)
                StereoShapes.placed(doubleArrayOf(r * Math.cos(round), DOUGHNUT_TUBE * Math.sin(t), r * Math.sin(round)), turn, tip, RADIUS_CM)
            }
        }
    }

    /** 0 to 1, starting and ending gently. */
    private fun ease(x: Double): Double { val c = x.coerceIn(0.0, 1.0); return c * c * (3 - 2 * c) }

    companion object {
        /** Segments of both eyes' pictures together. */
        const val MAX_SEGMENTS = 1280
        /**
         * The shapes, in the order the walls start on for `shape` = all. Nine, on purpose: the
         * owner's room has eight walls, and a wall can only change to a shape nobody shows if
         * there is one to spare ([StereoRota]).
         */
        val SHAPES = listOf("tesseract", "gyroscope", "knot", "pyramid", "moebius", "dodecahedron", "endless", "doughnut", "icosahedron")

        /**
         * No corner farther from the wall than this. With the owner's pair 30 cm is good and 40 in
         * front / 50 behind still pass; a corner is at the far end only for a moment of the turn.
         */
        const val RADIUS_CM = SolidsDepth.RADIUS_CM
        const val LINE = 8f

        /** How long a shape takes to come and to go, seconds; how long the hint stays as the scene starts. */
        const val GROW_S = 3.0
        const val HINT_S = 9.0

        /** Turning: rad a second about the vertical; tipped towards the viewer, swaying a little. */
        const val TURN = 0.3
        const val TIP = 0.45
        const val TIP_SWAY = 0.2
        /** The four-dimensional cube's own turn, rad a second. */
        const val INSIDE_OUT = 0.4

        const val KNOT_POINTS = 240
        /** How long the knot's line takes to draw itself and to be taken back, seconds. */
        const val KNOT_DRAW_S = 10.0
        const val KNOT_ERASE_S = 6.0

        /** Parts of a full ring. */
        const val RING_PARTS = 96
        /** The gyroscope's rings, in radii of the shape. */
        val GYRO_RINGS = doubleArrayOf(1.0, 0.78, 0.56)

        /** The Möbius band, in radii of the shape: the circle its middle follows and half its width. */
        const val MOEBIUS_R = 0.72
        const val MOEBIUS_W = 0.26
        const val MOEBIUS_PARTS = 200
        const val MOEBIUS_RUNGS = 24

        /** The line that never repeats: how far it reaches across, up and into the wall, cm. */
        const val ENDLESS_ACROSS_CM = 46.0
        const val ENDLESS_UP_CM = 36.0
        const val ENDLESS_DEEP_CM = 30.0
        const val ENDLESS_PARTS = 320

        /** The doughnut, in radii of the shape: the circle its tube follows and the tube's radius; rings a second that pass a point. */
        const val DOUGHNUT_R = 0.68
        const val DOUGHNUT_TUBE = 0.3
        const val DOUGHNUT_RINGS = 14
        const val DOUGHNUT_PARTS = 40
        const val DOUGHNUT_FLOW = 0.25
    }
}
