package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The sights of each world (plan time-machine v2; owner 2026-11-27: "Fiecare eră trebuie să
 * afișeze chestii diferite pe diferiți pereți"): one landmark about every wall of the room, so
 * turning round shows the Sphinx, then a quarry, then a temple, not palms and palms again.
 *
 * Each is a silhouette added to a layer's shape (it takes that layer's colour and air), with its
 * own lights in [lit] where it has some. ([x], [gy]) = its foot in px (y down), [h] its height in px.
 */
object Landmarks {
    /** [draw] at world x [c] (heights), and at its copies a room round, wherever it reaches into [s]. */
    inline fun at(s: Slice, c: Double, reach: Double, draw: (Double) -> Unit) {
        for (k in -1..1) { val x = c + k * s.totalH; if (x > s.x0 - reach && x < s.x1 + reach) draw(x) }
    }

    /** A thick curved band from (ax, ay) over (cx, cy) to (bx, by), [t] px thick: an arch, a tusk, a cable. */
    fun band(into: Shape, ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float, t: Float) {
        into.moveTo(ax - t / 2, ay).quadTo(cx, cy - t / 2, bx + t / 2, by).lineTo(bx - t / 2, by).quadTo(cx, cy + t / 2, ax + t / 2, ay).close()
    }

    /** A little person: a head and a body, [h] px tall, leaning [lean] (a worker pulling a rope leans far). */
    fun person(into: Shape, x: Float, gy: Float, h: Float, lean: Float = 0f) {
        val w = h * 0.16f
        into.polygon(x - w, gy, x - w * 0.4f + lean * 0.7f, gy - h * 0.78f, x + w * 0.4f + lean * 0.7f, gy - h * 0.78f, x + w, gy)
        into.ellipse(x + lean * 0.8f, gy - h * 0.88f, h * 0.11f, h * 0.12f)
    }

    // ---- Egypt ------------------------------------------------------------------------------------

    /** The Sphinx: a lion lying with its paws out, a man's head in the striped headdress, facing left. */
    fun sphinx(into: Shape, x: Float, gy: Float, h: Float) {
        val l = h * 3.0f
        // the body, its back sloping to the haunch
        into.moveTo(x - l * 0.30f, gy).lineTo(x - l * 0.30f, gy - h * 0.42f).quadTo(x - l * 0.05f, gy - h * 0.50f, x + l * 0.38f, gy - h * 0.44f)
            .quadTo(x + l * 0.52f, gy - h * 0.40f, x + l * 0.50f, gy).close()
        // the paws stretched before it
        into.polygon(x - l * 0.50f, gy, x - l * 0.50f, gy - h * 0.12f, x - l * 0.28f, gy - h * 0.16f, x - l * 0.26f, gy)
        // the head and the headdress falling to the shoulders
        into.polygon(x - l * 0.36f, gy - h * 0.40f, x - l * 0.34f, gy - h * 0.86f, x - l * 0.27f, gy - h * 1.0f, x - l * 0.18f, gy - h * 0.86f, x - l * 0.14f, gy - h * 0.40f)
        into.polygon(x - l * 0.38f, gy - h * 0.66f, x - l * 0.39f, gy - h * 0.86f, x - l * 0.36f, gy - h * 0.80f)
    }

    /** An obelisk: a tall tapering needle with a small pyramid on top. */
    fun obelisk(into: Shape, x: Float, gy: Float, h: Float) {
        val b = h * 0.055f
        into.polygon(x - b, gy, x - b * 0.65f, gy - h * 0.92f, x, gy - h, x + b * 0.65f, gy - h * 0.92f, x + b, gy)
    }

    /** A seated pharaoh carved in stone, hands on knees, on his throne. */
    fun colossus(into: Shape, x: Float, gy: Float, h: Float) {
        val w = h * 0.36f
        Land.box(into, x - w / 2, gy, w, h * 0.12f)                                        // the base
        into.polygon(x - w * 0.42f, gy - h * 0.12f, x - w * 0.42f, gy - h * 0.62f, x + w * 0.05f, gy - h * 0.62f, x + w * 0.05f, gy - h * 0.40f,
            x + w * 0.46f, gy - h * 0.40f, x + w * 0.46f, gy - h * 0.12f)                    // throne, lap, shins
        into.polygon(x - w * 0.30f, gy - h * 0.60f, x - w * 0.28f, gy - h * 0.86f, x - w * 0.02f, gy - h * 0.86f, x + w * 0.02f, gy - h * 0.60f) // the chest
        into.polygon(x - w * 0.34f, gy - h * 0.74f, x - w * 0.24f, gy - h * 0.98f, x - w * 0.06f, gy - h * 0.98f, x + w * 0.04f, gy - h * 0.74f) // the headdress
        into.ellipse(x - w * 0.14f, gy - h * 0.90f, w * 0.09f, h * 0.07f)
    }

    /** A shaduf: a post, a long beam on it with a stone at one end and a bucket on a rope at the other, lifting water from the river. */
    fun shaduf(into: Shape, x: Float, gy: Float, h: Float) {
        val t = maxOf(1.5f, h * 0.035f)
        Land.box(into, x - t, gy, t * 2, h * 0.62f)
        band(into, x - h * 0.55f, gy - h * 0.98f, x, gy - h * 0.70f, x + h * 0.42f, gy - h * 0.50f, t * 1.2f)
        into.ellipse(x + h * 0.44f, gy - h * 0.50f, h * 0.07f, h * 0.06f)
        Land.box(into, x - h * 0.55f - t * 0.3f, gy - h * 0.40f, t * 0.6f, h * 0.58f)
        into.polygon(x - h * 0.62f, gy - h * 0.40f, x - h * 0.48f, gy - h * 0.40f, x - h * 0.51f, gy - h * 0.28f, x - h * 0.59f, gy - h * 0.28f)
    }

    /** The building of a pyramid: a ramp, a great block on a sledge, a line of workers hauling it, an overseer. */
    fun quarry(into: Shape, x: Float, gy: Float, h: Float) {
        // the unfinished pyramid's steps and the ramp up its side
        for (k in 0 until 4) Land.box(into, x + h * (0.35f + 0.12f * k), gy, h * (1.4f - 0.24f * k), h * (0.12f + 0.10f * k))
        into.polygon(x - h * 0.9f, gy, x + h * 0.40f, gy - h * 0.38f, x + h * 0.52f, gy - h * 0.38f, x + h * 0.52f, gy)
        // a block on its sledge on the ramp, the haulers ahead of it, leaning into their ropes
        val bx = x - h * 0.05f; val by = gy - h * 0.14f
        into.polygon(bx - h * 0.10f, by + h * 0.03f, bx + h * 0.10f, by - h * 0.03f, bx + h * 0.12f, by - h * 0.15f, bx - h * 0.08f, by - h * 0.09f)
        for (k in 0 until 6) {
            val px = bx - h * (0.20f + 0.11f * k); val py = by + (bx - px) * 0.29f
            person(into, px, py + h * 0.02f, h * 0.16f, -h * 0.05f)
        }
        Land.box(into, x - h * 0.98f, gy - h * 0.002f, h * 0.70f, maxOf(1f, h * 0.008f))
        person(into, x - h * 0.30f, gy, h * 0.19f)
    }

    /** A river ship moored: a long curved hull, high at both ends, a cabin and a tall mast with its sail furled. */
    fun ship(into: Shape, x: Float, gy: Float, h: Float) {
        val l = h * 1.5f
        into.moveTo(x - l / 2, gy - h * 0.30f).quadTo(x - l * 0.35f, gy, x, gy).quadTo(x + l * 0.35f, gy, x + l / 2, gy - h * 0.34f)
            .quadTo(x + l * 0.30f, gy - h * 0.14f, x, gy - h * 0.12f).quadTo(x - l * 0.30f, gy - h * 0.14f, x - l / 2, gy - h * 0.30f).close()
        Land.box(into, x - l * 0.12f, gy - h * 0.12f, l * 0.18f, h * 0.12f)
        Land.box(into, x + l * 0.08f, gy - h * 0.10f, maxOf(1.5f, h * 0.025f), h * 0.92f)
        band(into, x - l * 0.20f, gy - h * 0.86f, x + l * 0.10f, gy - h * 0.95f, x + l * 0.36f, gy - h * 0.82f, maxOf(1.5f, h * 0.03f))
    }

    // ---- the castle's valley --------------------------------------------------------------------------

    /** A windmill: a tapering tower, its cap, four sails in a cross (lattice frames). */
    fun windmill(into: Shape, lit: Shape?, x: Float, gy: Float, h: Float, turn: Double = 0.3) {
        val b = h * 0.16f
        into.polygon(x - b, gy, x - b * 0.62f, gy - h * 0.62f, x + b * 0.62f, gy - h * 0.62f, x + b, gy)
        into.polygon(x - b * 0.75f, gy - h * 0.60f, x, gy - h * 0.74f, x + b * 0.75f, gy - h * 0.60f)
        val hx = x; val hy = gy - h * 0.62f
        for (k in 0 until 4) {
            val a = turn + k * PI / 2
            val c = cos(a).toFloat(); val s = sin(a).toFloat()
            val l = h * 0.55f; val w = h * 0.07f
            into.polygon(hx + c * l * 0.08f - s * w * 0.15f, hy + s * l * 0.08f + c * w * 0.15f, hx + c * l - s * w * 0.15f, hy + s * l + c * w * 0.15f,
                hx + c * l - s * w, hy + s * l + c * w, hx + c * l * 0.18f - s * w, hy + s * l * 0.18f + c * w)
        }
        lit?.let { Land.box(it, x - b * 0.15f, gy - h * 0.30f, b * 0.3f, h * 0.06f) }
    }

    /** A village church: a long nave, a square tower and its spire, a lit window. */
    fun church(into: Shape, lit: Shape?, x: Float, gy: Float, h: Float) {
        val w = h * 0.9f
        into.polygon(x - w * 0.5f, gy, x - w * 0.5f, gy - h * 0.32f, x - w * 0.05f, gy - h * 0.52f, x + w * 0.40f, gy - h * 0.32f, x + w * 0.40f, gy)
        Land.box(into, x + w * 0.30f, gy, w * 0.26f, h * 0.62f)
        into.polygon(x + w * 0.28f, gy - h * 0.62f, x + w * 0.43f, gy - h, x + w * 0.58f, gy - h * 0.62f)
        lit?.let { for (k in 0 until 3) it.ellipse(x - w * 0.36f + k * w * 0.18f, gy - h * 0.18f, h * 0.025f, h * 0.05f) }
    }

    /** A stone bridge of [n] arches over the river, [w] px long: its deck, and arches cut out underneath. */
    fun bridge(into: Shape, x: Float, gy: Float, w: Float, h: Float, n: Int = 4) {
        val left = x - w / 2
        into.moveTo(left, gy).lineTo(left, gy - h).lineTo(left + w, gy - h).lineTo(left + w, gy)
        val span = w / n
        for (k in n - 1 downTo 0) {
            val a = left + span * (k + 1) - span * 0.12f; val b = left + span * k + span * 0.12f
            into.lineTo(a, gy).quadTo((a + b) / 2, gy - h * 1.15f, b, gy)
        }
        into.close()
        // the parapet
        for (k in 0..(w / (h * 0.25f)).toInt()) Land.box(into, left + k * h * 0.25f, gy - h, h * 0.12f, h * 0.12f)
    }

    /** A water mill: a house with a big wheel on its side. */
    fun watermill(into: Shape, lit: Shape?, x: Float, gy: Float, h: Float) {
        Land.box(into, x - h * 0.45f, gy, h * 0.7f, h * 0.48f)
        into.polygon(x - h * 0.52f, gy - h * 0.48f, x - h * 0.10f, gy - h * 0.82f, x + h * 0.32f, gy - h * 0.48f)
        val cx = x + h * 0.42f; val cy = gy - h * 0.22f; val r = h * 0.32f
        val t = maxOf(1.5f, h * 0.035f)
        for (k in 0 until 16) {
            val a0 = k * PI / 8; val a1 = a0 + PI / 8
            into.polygon(cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat(), cx + (r * cos(a1)).toFloat(), cy + (r * sin(a1)).toFloat(),
                cx + ((r - t) * cos(a1)).toFloat(), cy + ((r - t) * sin(a1)).toFloat(), cx + ((r - t) * cos(a0)).toFloat(), cy + ((r - t) * sin(a0)).toFloat())
            if (k % 2 == 0) into.polygon(cx, cy - t * 0.4f, cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat() - t * 0.4f,
                cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat() + t * 0.4f, cx, cy + t * 0.4f)
        }
        lit?.let { Land.box(it, x - h * 0.30f, gy - h * 0.14f, h * 0.10f, h * 0.12f) }
    }

    /** A tournament: striped pavilions with pennants on poles, and the fence of the lists before them. */
    fun tournament(into: Shape, flags: Shape?, x: Float, gy: Float, h: Float) {
        for ((k, dx) in floatArrayOf(-1.1f, 0f, 1.1f).withIndex()) {
            val tx = x + dx * h; val th = h * (if (k == 1) 0.75f else 0.6f); val tw = th * 0.42f
            Land.box(into, tx - tw, gy, tw * 2, th * 0.55f)
            into.polygon(tx - tw * 1.15f, gy - th * 0.55f, tx, gy - th, tx + tw * 1.15f, gy - th * 0.55f)
            Land.box(into, tx - 1f, gy - th, 2f, th * 0.3f)
            flags?.polygon(tx + 1f, gy - th * 1.28f, tx + th * 0.30f, gy - th * 1.22f, tx + 1f, gy - th * 1.14f)
        }
        // the lists: a long low fence
        Land.box(into, x - h * 1.8f, gy - h * 0.12f, h * 3.6f, maxOf(1.5f, h * 0.03f))
        for (k in 0..12) Land.box(into, x - h * 1.8f + k * h * 0.3f, gy, maxOf(1.5f, h * 0.025f), h * 0.15f)
    }

    /**
     * A hay wagon as the villages of the Carpathians have built them for centuries (a "căruță"; owner
     * 2026-12-19: the old one was "a grey wagon which doesn't really look like a wagon"): a long narrow
     * bed between two ladder sides that lean outwards, four spoked wheels (the hind pair larger), a heap
     * of hay standing over the ladders, and the shaft resting on the ground in front. It faces +x.
     * Drawn in its own final colours (inside [Painter.lights]): moonlit wood in [wood], the hay in [hay].
     * ([x], [gy]) = the middle of its foot in px, [h] = its height with the hay.
     */
    fun wagon(p: Painter, x: Float, gy: Float, h: Float, wood: Tones, hay: Tones) = p.lights {
        val line = maxOf(1.8f, h * 0.030f)
        val rearR = h * 0.25f; val frontR = h * 0.20f
        val rearX = x - h * 0.52f; val frontX = x + h * 0.50f
        val bedY = gy - h * 0.40f; val railY = gy - h * 0.70f
        val bed0 = x - h * 0.82f; val bed1 = x + h * 0.78f           // the bed's ends
        val rail0 = x - h * 1.00f; val rail1 = x + h * 0.96f         // the top rail's: the ladders lean out
        // the far wheels, a little behind and darker
        for ((wx, r) in listOf(rearX + h * 0.10f to rearR, frontX + h * 0.10f to frontR))
            p.stroke(Shape().ellipse(wx, gy - r, r * 0.92f, r * 0.92f), Ink.Solid(wood.dark), line)
        // the hay: a heap that stands over the ladders and hangs a little over their ends
        val heap = Shape().moveTo(rail0 + h * 0.04f, railY + h * 0.10f)
            .quadTo(rail0 - h * 0.02f, railY - h * 0.12f, x - h * 0.62f, gy - h * 0.90f)
            .quadTo(x - h * 0.30f, gy - h * 1.04f, x + h * 0.02f, gy - h * 0.99f)
            .quadTo(x + h * 0.40f, gy - h * 1.02f, x + h * 0.66f, gy - h * 0.86f)
            .quadTo(rail1 + h * 0.02f, railY - h * 0.10f, rail1 - h * 0.05f, railY + h * 0.10f)
            .lineTo(bed1, bedY).lineTo(bed0, bedY).close()
        Flora.form(p, heap, hay, h * 0.5f, lightBand = 0.10f, shadeAt = 0.45f)
        p.clip(heap) {
            // straws lying along the heap
            val straw = Shape()
            for (k in 0 until 9) {
                val u = (k + 0.5f) / 9; val sx = rail0 + (rail1 - rail0) * u
                val sy = gy - h * (0.62f + 0.26f * sin(PI * u).toFloat()) + h * 0.07f * (if (k % 2 == 0) 1f else -0.6f)
                straw.moveTo(sx - h * 0.09f, sy + h * 0.02f).quadTo(sx, sy - h * 0.035f, sx + h * 0.09f, sy + h * 0.015f)
            }
            p.stroke(straw, Ink.Solid(Hue.mix(hay.light, hay.rim, 0.5)), maxOf(1.2f, h * 0.014f))
        }
        // the bed and the near ladder: two rails, rungs between them fanning out, a stake at each end
        p.fill(Shape().polygon(bed0, bedY, bed1, bedY, bed1 - h * 0.03f, bedY + h * 0.07f, bed0 + h * 0.03f, bedY + h * 0.07f), Ink.Solid(wood.mid))
        val rungs = Shape()
        val n = 9
        for (k in 0..n) {
            val u = k / n.toFloat()
            rungs.moveTo(bed0 + (bed1 - bed0) * u, bedY).lineTo(rail0 + (rail1 - rail0) * u, railY)
        }
        p.stroke(rungs, Ink.Solid(wood.mid), line * 0.85f)
        p.stroke(Shape().moveTo(rail0, railY).lineTo(rail1, railY), Ink.Solid(wood.light), line * 1.15f)
        p.stroke(Shape().moveTo(bed0, bedY).lineTo(bed1, bedY), Ink.Solid(wood.light), line)
        p.stroke(Shape().moveTo(bed0 + h * 0.02f, bedY + h * 0.04f).lineTo(rail0 - h * 0.03f, railY - h * 0.10f), Ink.Solid(wood.light), line)
        p.stroke(Shape().moveTo(bed1 - h * 0.02f, bedY + h * 0.04f).lineTo(rail1 + h * 0.03f, railY - h * 0.10f), Ink.Solid(wood.light), line)
        // the shaft, down on the grass, and the bar the horses are hitched to
        p.stroke(Shape().moveTo(frontX, gy - frontR).quadTo(frontX + h * 0.45f, gy - frontR * 0.9f, x + h * 1.50f, gy - h * 0.035f), Ink.Solid(wood.mid), line)
        p.stroke(Shape().moveTo(x + h * 0.98f, gy - h * 0.20f).lineTo(x + h * 1.02f, gy - h * 0.06f), Ink.Solid(wood.mid), line)
        // the near wheels: an iron-shod rim, a hub, eight spokes
        for ((wx, r) in listOf(rearX to rearR, frontX to frontR)) {
            val cy = gy - r
            val spokes = Shape()
            for (k in 0 until 8) {
                val a = PI * k / 4 + 0.2
                spokes.moveTo(wx, cy).lineTo(wx + (r * 0.92 * cos(a)).toFloat(), cy + (r * 0.92 * sin(a)).toFloat())
            }
            p.stroke(spokes, Ink.Solid(wood.mid), line * 0.75f)
            p.stroke(Shape().ellipse(wx, cy, r * 0.94f, r * 0.94f), Ink.Solid(wood.light), line * 1.25f)
            // the rim's top catches the moon
            p.stroke(Shape().moveTo(wx - r * 0.80f, cy - r * 0.52f).quadTo(wx - r * 0.25f, cy - r * 1.18f, wx + r * 0.55f, cy - r * 0.78f), Ink.Solid(wood.rim), line * 0.8f)
            p.fill(Shape().ellipse(wx, cy, r * 0.20f, r * 0.20f), Ink.Solid(wood.light))
            p.fill(Shape().ellipse(wx, cy, r * 0.09f, r * 0.09f), Ink.Solid(wood.dark))
        }
    }

    // ---- the dinosaurs' land ------------------------------------------------------------------------

    /** A cliff with a waterfall: the rock, and the water falling down its face in [water]. */
    fun waterfall(into: Shape, water: Shape?, x: Float, gy: Float, h: Float) {
        // a mesa of red rock in ledges, the river falling from a notch in its rim
        into.moveTo(x - h * 1.05f, gy).quadTo(x - h * 0.95f, gy - h * 0.30f, x - h * 0.82f, gy - h * 0.48f).lineTo(x - h * 0.74f, gy - h * 0.52f)
            .quadTo(x - h * 0.72f, gy - h * 0.80f, x - h * 0.50f, gy - h * 0.94f).quadTo(x - h * 0.30f, gy - h * 1.02f, x - h * 0.12f, gy - h * 0.99f)
            .lineTo(x + h * 0.12f, gy - h * 0.99f).quadTo(x + h * 0.40f, gy - h * 1.02f, x + h * 0.56f, gy - h * 0.88f)
            .quadTo(x + h * 0.66f, gy - h * 0.70f, x + h * 0.64f, gy - h * 0.55f).lineTo(x + h * 0.76f, gy - h * 0.50f)
            .quadTo(x + h * 0.92f, gy - h * 0.28f, x + h * 1.02f, gy).close()
        water?.let {
            it.moveTo(x - h * 0.11f, gy - h * 0.99f).quadTo(x - h * 0.14f, gy - h * 0.5f, x - h * 0.22f, gy + 2f).lineTo(x + h * 0.20f, gy + 2f)
                .quadTo(x + h * 0.12f, gy - h * 0.5f, x + h * 0.11f, gy - h * 0.99f).close()
        }
    }

    /** A natural arch of rock. */
    fun arch(into: Shape, x: Float, gy: Float, h: Float) {
        val w = h * 1.3f
        into.polygon(x - w / 2 - h * 0.1f, gy, x - w / 2, gy - h * 0.7f, x - w / 2 + h * 0.18f, gy - h * 0.7f, x - w / 2 + h * 0.2f, gy)
        into.polygon(x + w / 2 + h * 0.1f, gy, x + w / 2, gy - h * 0.62f, x + w / 2 - h * 0.18f, gy - h * 0.62f, x + w / 2 - h * 0.22f, gy)
        band(into, x - w / 2 + h * 0.05f, gy - h * 0.62f, x, gy - h * 1.25f, x + w / 2 - h * 0.05f, gy - h * 0.56f, h * 0.22f)
    }

    /** A nest on a rock: a bowl of twigs and three pale eggs in [eggs]. */
    fun nest(into: Shape, eggs: Shape?, x: Float, gy: Float, h: Float) {
        into.moveTo(x - h * 1.2f, gy).quadTo(x - h * 0.9f, gy - h * 0.55f, x - h * 0.2f, gy - h * 0.62f).quadTo(x + h * 0.6f, gy - h * 0.66f, x + h * 1.1f, gy).close()
        into.moveTo(x - h * 0.55f, gy - h * 0.58f).quadTo(x - h * 0.1f, gy - h * 0.40f, x + h * 0.42f, gy - h * 0.62f).lineTo(x + h * 0.45f, gy - h * 0.70f)
            .quadTo(x - h * 0.1f, gy - h * 0.55f, x - h * 0.58f, gy - h * 0.66f).close()
        eggs?.let { for (k in 0 until 3) it.ellipse(x - h * 0.22f + k * h * 0.2f, gy - h * 0.72f - (if (k == 1) h * 0.04f else 0f), h * 0.085f, h * 0.11f) }
    }

    /** Dead trunks standing in the swamp, broken off. */
    fun snags(into: Shape, d: Dice, x: Float, gy: Float, h: Float) {
        for (k in 0 until 5) {
            val tx = x + (k - 2) * h * 0.35f + d.range(-0.1, 0.1).toFloat() * h
            val th = h * d.range(0.45, 1.0).toFloat(); val w = h * 0.035f
            into.polygon(tx - w, gy, tx - w * 0.7f, gy - th, tx, gy - th * 1.05f, tx + w * 0.6f, gy - th * 0.97f, tx + w, gy)
            if (d.chance(0.6)) band(into, tx, gy - th * 0.6f, tx + h * 0.10f, gy - th * 0.75f, tx + h * 0.16f, gy - th * 0.85f, w * 0.6f)
        }
    }

    // ---- the ice age ------------------------------------------------------------------------------

    /** The front of a glacier: a wall of ice, broken into towers along its top. The lit faces go in [face]. */
    fun glacier(into: Shape, face: Shape?, d: Dice, x: Float, gy: Float, w: Float, h: Float) {
        val left = x - w / 2
        into.moveTo(left, gy)
        var cx = left
        while (cx < left + w) {
            val step = w * d.range(0.05, 0.11).toFloat()
            val top = gy - h * d.range(0.70, 1.0).toFloat()
            into.lineTo(cx, top).lineTo(cx + step * 0.5f, top - h * 0.05f).lineTo(cx + step, top + h * 0.02f)
            // the face towards the dawn: a sloping lit plane on each tower
            face?.polygon(cx, gy, cx, top, cx + step * 0.5f, top - h * 0.05f, cx + step * 0.62f, gy)
            cx += step
        }
        into.lineTo(left + w, gy).close()
    }

    /** A hunters' camp: tents of hides on poles, a fire with its light in [fire], people round it. */
    fun camp(into: Shape, fire: Shape?, x: Float, gy: Float, h: Float) {
        for ((k, dx) in floatArrayOf(-1.0f, 0.15f, 1.1f).withIndex()) {
            val tx = x + dx * h; val th = h * (if (k == 1) 0.75f else 0.6f)
            into.polygon(tx - th * 0.5f, gy, tx - th * 0.05f, gy - th, tx - th * 0.12f, gy - th * 1.18f, tx, gy - th * 1.02f, tx + th * 0.14f, gy - th * 1.2f,
                tx + th * 0.06f, gy - th, tx + th * 0.5f, gy)
        }
        person(into, x - h * 0.55f, gy, h * 0.32f); person(into, x + h * 0.62f, gy, h * 0.30f); person(into, x - h * 0.30f, gy, h * 0.22f)
        fire?.polygon(x - h * 0.12f, gy, x - h * 0.06f, gy - h * 0.16f, x - h * 0.02f, gy - h * 0.08f, x + h * 0.03f, gy - h * 0.22f, x + h * 0.07f, gy - h * 0.07f, x + h * 0.12f, gy)
    }

    /** A hut of mammoth bones: a dome of hides held down by tusks and great bones. */
    fun boneHut(into: Shape, x: Float, gy: Float, h: Float) {
        into.moveTo(x - h * 0.8f, gy).quadTo(x - h * 0.8f, gy - h * 0.95f, x, gy - h * 0.95f).quadTo(x + h * 0.8f, gy - h * 0.95f, x + h * 0.8f, gy).close()
        val t = maxOf(1.5f, h * 0.05f)
        for (k in 0 until 3) {
            val dx = (k - 1) * h * 0.45f
            band(into, x + dx - h * 0.35f, gy - h * 0.2f, x + dx, gy - h * 1.35f, x + dx + h * 0.35f, gy - h * 0.2f, t)
        }
        for (k in 0 until 7) into.ellipse(x - h * 0.75f + k * h * 0.25f, gy - h * 0.06f, h * 0.10f, h * 0.07f)
    }

    /** A cave in a rock face, the fire inside lighting its mouth ([glow]). */
    fun cave(into: Shape, glow: Shape?, x: Float, gy: Float, h: Float) {
        // a broken crag, not a dome: steps and a leaning top
        into.polygon(x - h * 1.3f, gy, x - h * 1.22f, gy - h * 0.38f, x - h * 1.02f, gy - h * 0.46f, x - h * 0.92f, gy - h * 0.82f, x - h * 0.62f, gy - h * 0.90f,
            x - h * 0.48f, gy - h * 1.22f, x - h * 0.18f, gy - h * 1.30f, x + h * 0.05f, gy - h * 1.06f, x + h * 0.38f, gy - h * 1.02f, x + h * 0.55f, gy - h * 0.72f,
            x + h * 0.92f, gy - h * 0.66f, x + h * 1.05f, gy - h * 0.34f, x + h * 1.32f, gy - h * 0.22f, x + h * 1.45f, gy)
        glow?.let { it.moveTo(x - h * 0.32f, gy).quadTo(x - h * 0.30f, gy - h * 0.5f, x, gy - h * 0.52f).quadTo(x + h * 0.30f, gy - h * 0.5f, x + h * 0.34f, gy).close() }
    }

    // ---- home ---------------------------------------------------------------------------------------

    /** A big wheel at the fair: its rim, spokes, lit gondolas in [lights]. */
    fun ferrisWheel(into: Shape, lights: Shape?, x: Float, gy: Float, h: Float) {
        val r = h * 0.44f; val cx = x; val cy = gy - h * 0.52f
        val t = maxOf(1.2f, h * 0.012f)
        into.polygon(cx - r * 0.55f, gy, cx - t, cy, cx + t, cy, cx + r * 0.55f, gy)
        for (k in 0 until 24) {
            val a0 = k * PI / 12; val a1 = a0 + PI / 12
            into.polygon(cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat(), cx + (r * cos(a1)).toFloat(), cy + (r * sin(a1)).toFloat(),
                cx + ((r - t * 2) * cos(a1)).toFloat(), cy + ((r - t * 2) * sin(a1)).toFloat(), cx + ((r - t * 2) * cos(a0)).toFloat(), cy + ((r - t * 2) * sin(a0)).toFloat())
            if (k % 2 == 0) {
                into.polygon(cx, cy - t * 0.5f, cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat() - t * 0.5f, cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat() + t * 0.5f, cx, cy + t * 0.5f)
                lights?.ellipse(cx + (r * cos(a0)).toFloat(), cy + (r * sin(a0)).toFloat() + h * 0.03f, h * 0.022f, h * 0.02f)
            }
        }
    }

    /** A wind turbine: a slim tower and three long blades. */
    fun turbine(into: Shape, x: Float, gy: Float, h: Float, turn: Double) {
        val b = h * 0.018f
        into.polygon(x - b, gy, x - b * 0.5f, gy - h * 0.7f, x + b * 0.5f, gy - h * 0.7f, x + b, gy)
        for (k in 0 until 3) {
            val a = turn + k * 2 * PI / 3
            val c = cos(a).toFloat(); val s = sin(a).toFloat(); val l = h * 0.36f
            into.polygon(x - s * b * 0.6f, gy - h * 0.7f + c * b * 0.6f, x + c * l, gy - h * 0.7f + s * l, x + s * b * 0.6f, gy - h * 0.7f - c * b * 0.6f)
        }
    }

    /** A radio mast: a slender lattice tower, red lights up it in [lights]. */
    fun mast(into: Shape, lights: Shape?, x: Float, gy: Float, h: Float) {
        val b = h * 0.05f
        into.polygon(x - b, gy, x - b * 0.15f, gy - h, x + b * 0.15f, gy - h, x + b, gy)
        lights?.let { for (k in 1..4) it.ellipse(x, gy - h * k / 4f, h * 0.012f, h * 0.012f) }
    }

    // ---- the future -------------------------------------------------------------------------------------

    /** A glass dome full of gardens: its shell in [glass], trees inside in [into]. */
    fun dome(into: Shape, glass: Shape?, d: Dice, x: Float, gy: Float, h: Float) {
        glass?.let { it.moveTo(x - h * 1.1f, gy).quadTo(x - h * 1.1f, gy - h * 1.25f, x, gy - h).quadTo(x + h * 1.1f, gy - h * 1.25f, x + h * 1.1f, gy).close() }
        for (k in 0 until 6) Land.broadleaf(into, d, x - h * 0.75f + k * h * 0.3f, gy, h * d.range(0.35, 0.6).toFloat())
    }

    /** A rocket on its pad beside the gantry tower, lit from below in [lights]. */
    fun rocket(into: Shape, lights: Shape?, x: Float, gy: Float, h: Float) {
        val w = h * 0.09f
        into.polygon(x - w, gy - h * 0.06f, x - w, gy - h * 0.82f, x, gy - h, x + w, gy - h * 0.82f, x + w, gy - h * 0.06f)
        into.polygon(x - w, gy - h * 0.06f, x - w * 2.2f, gy, x - w, gy - h * 0.24f)
        into.polygon(x + w, gy - h * 0.06f, x + w * 2.2f, gy, x + w, gy - h * 0.24f)
        Land.box(into, x + w * 2.2f, gy, w * 1.2f, h * 0.9f)
        for (k in 1..5) Land.box(into, x + w, gy - h * 0.16f * k, w * 1.3f, maxOf(1.2f, h * 0.012f))
        Land.box(into, x - w * 4f, gy, w * 8f, h * 0.04f)
        lights?.let { for (k in 1..6) it.ellipse(x + w * 2.8f, gy - h * 0.14f * k, h * 0.012f, h * 0.012f); it.ellipse(x, gy - h * 0.06f, w * 2.5f, h * 0.02f) }
    }

    /** A bridge high in the air between two towers, a train of lights on it in [lights]. */
    fun skyBridge(into: Shape, lights: Shape?, x: Float, gy: Float, w: Float, h: Float) {
        Land.box(into, x - w / 2 - h * 0.08f, gy, h * 0.16f, h)
        Land.box(into, x + w / 2 - h * 0.08f, gy, h * 0.16f, h * 0.92f)
        band(into, x - w / 2, gy - h * 0.86f, x, gy - h * 0.70f, x + w / 2, gy - h * 0.80f, maxOf(2f, h * 0.025f))
        lights?.let { for (k in 0 until 8) it.ellipse(x - w * 0.18f + k * w * 0.03f, gy - h * 0.78f + (k - 4) * h * 0.002f, h * 0.02f, h * 0.008f) }
    }

    /** A tower with trees growing on every floor. */
    fun greenTower(into: Shape, lit: Shape?, d: Dice, x: Float, gy: Float, h: Float) {
        val w = h * 0.16f
        into.polygon(x - w, gy, x - w * 0.8f, gy - h, x + w * 0.8f, gy - h, x + w, gy)
        for (k in 0 until 9) {
            val y = gy - h * (0.08f + 0.1f * k)
            for (side in intArrayOf(-1, 1)) into.ellipse(x + side * w * d.range(0.8, 1.15).toFloat(), y, h * 0.06f, h * 0.035f)
            lit?.let { Land.windows(it, d, x - w * 0.6f, y + h * 0.04f, w * 1.2f, h * 0.06f, 4, 1, 0.6) }
        }
    }

    /** A space elevator: a thread of light from a tower up out of the sky, with a climber on it. */
    fun elevator(into: Shape, lights: Shape?, x: Float, gy: Float, h: Float, top: Float) {
        into.polygon(x - h * 0.08f, gy, x - h * 0.02f, gy - h, x + h * 0.02f, gy - h, x + h * 0.08f, gy)
        Land.box(into, x - 0.8f, gy - h, 1.6f, gy - h - top)
        lights?.let { it.ellipse(x, gy - h - (gy - h - top) * 0.42f, h * 0.018f, h * 0.03f); it.ellipse(x, gy - h, h * 0.03f, h * 0.012f) }
    }
}
