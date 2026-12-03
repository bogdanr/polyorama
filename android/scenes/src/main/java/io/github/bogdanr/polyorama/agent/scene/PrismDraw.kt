package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.FillBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.GlowBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.stereo.Chroma
import io.github.bogdanr.polyorama.core.stereo.Layers
import io.github.bogdanr.polyorama.core.stereo.Swarm
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Prism (scene `prism`), for ChromaDepth glasses (owner 2026-11-28: "o scenă cu adevărat
 * spectaculoasă care să pună în evidență capabilitatea ochelarilor"): shapes of [N] beads turning in
 * space, every bead coloured by how near it is, so the glasses put it there.
 *
 * Drawn inside what the calibration measured on the owner's pair (plan 3d-glasses v1):
 * - separate beads on black, never gradients: a disc against black floated, lava and tunnel did not;
 * - the colour follows depth in the five steps the "pairs" page put in order: blue, cyan, green,
 *   yellow, red ([STEPS]; never red with blue), each pure, a bead between two steps only briefly
 *   (muddy mixes of the ramp read as brown, not as depth), and so do the size and the order (a near bead is bigger and hides the far ones behind it, with a
 *   thin black rim like the gap of the "pairs" page), so the eyes get one story from every cue;
 * - each light no brighter than the room's [Chroma.Light] (the lens film's copies are not seen
 *   below it), a near bead a little softer, a far blue one sharp;
 * - turning shapes: the motion itself shows the depth, and the depth the glasses give agrees.
 *
 * `shape`: swarm (one swarm for the whole room, [Swarm]: it flies from wall to wall, over the
 * ceiling and the floor, in through the walls and out again; every picture is a window from the
 * middle of the room), all of the shapes (every wall another one, all changing together every
 * [HOLD_S]) or one. A change is a [MORPH_S] flight: the beads leave their places, come out of the
 * wall towards the room (red, big) and settle into the next shape.
 */
class PrismDraw : SceneDraw {
    private val beads = GlowBatch(2 * maxOf(N, Swarm.N))
    private val land = FillBatch(Layers.RINGS * 4 * (2 * (COLUMNS + 1) + 2))
    private val view = LineBatch.View()
    private var fails = 0

    // this frame's beads: position (x, y, z; unit shape, z towards the room), then sorted far to near
    private val px = FloatArray(N)
    private val py = FloatArray(N)
    private val pz = FloatArray(N)
    private val order = IntArray(N)
    private val a = FloatArray(3 * N)
    private val b = FloatArray(3 * N)
    /** How far the shape reaches in front of (and behind) its middle, eased over frames. */
    private var reach = 0f

    // the swarm: every bead's place on this picture (design px), its depth, and the beads far to near
    private val sx = FloatArray(Swarm.N)
    private val sy = FloatArray(Swarm.N)
    private val sRho = FloatArray(Swarm.N)
    private val sSeen = BooleanArray(Swarm.N)
    private val sOrder = IntArray(Swarm.N) { it }
    private val bead = DoubleArray(3)
    private val spot = DoubleArray(2)

    override fun created() { beads.created(); land.created() }

    /**
     * The layered flights ask for 30 frames a second: they move slowly, and on a HY300 they could
     * not keep 60 (2026-12-03, measured with `GET /api/scene/frame?bench=`); the swarm keeps 60.
     */
    override val wantFps: Int get() = if (layered) LAYERS_FPS else 0
    private var layered = false

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val n = frame(s, tS, w, h)
        fails = 0
        n
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("prism frame", t)
        0
    }

    private fun frame(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val def = s.def ?: return 0
        val p = def.normalize(s.params)
        view.fit(w, h, Design.W, Design.H)
        val host = SceneHost.current
        val light = Chroma.light(host::setting)

        // which shape, and how far into the flight to the next one
        val asked = def.option(p, "shape")
        layered = asked in Layers.SCENES
        if (layered) return layers(asked, s, tS, light)
        if (asked == "swarm") return swarm(s, tS, light)
        val fixed = SHAPES.indexOf(asked)
        val cycle = Math.floor(tS / HOLD_S).toInt()
        val into = tS - cycle * HOLD_S
        val from = if (fixed >= 0) fixed else Math.floorMod(cycle - 1 + s.wall, SHAPES.size)
        val to = if (fixed >= 0) fixed else Math.floorMod(cycle + s.wall, SHAPES.size)
        val m = if (fixed >= 0 || cycle == 0) 1.0 else smooth((into / MORPH_S).coerceIn(0.0, 1.0))

        shape(to, tS, b)
        if (m < 1.0) shape(from, tS, a)
        val burst = (BURST * sin(PI * m)).toFloat()
        for (i in 0 until N) {
            val j = 3 * i
            if (m >= 1.0) { px[i] = b[j]; py[i] = b[j + 1]; pz[i] = b[j + 2]; continue }
            val k = m.toFloat()
            px[i] = a[j] + (b[j] - a[j]) * k
            py[i] = a[j + 1] + (b[j + 1] - a[j + 1]) * k
            // on the way, every bead comes out towards the room, some more than others
            pz[i] = a[j + 2] + (b[j + 2] - a[j + 2]) * k + burst * (0.6f + 0.4f * hash(i))
        }

        // far to near: a near bead is painted last and hides what is behind it
        for (i in 0 until N) order[i] = i
        sortByZ()

        // every shape spans all five colours: its own depth, measured this frame, front to back
        var deep = 0.3f
        for (i in 0 until N) deep = maxOf(deep, Math.abs(pz[i]))
        reach = if (reach == 0f) deep else reach + (deep - reach) * 0.1f

        val cx = Design.W / 2f
        val cy = Design.H / 2f
        beads.begin()
        for (q in 0 until N) {
            val i = order[q]
            val z = pz[i]
            val f = CAMERA / (CAMERA - z)                      // perspective: near is bigger
            val x = cx + px[i] * SCALE * f
            val y = cy - py[i] * SCALE * f
            val r = BEAD * f
            val t = (0.5 + z / (2 * reach)).toDouble().coerceIn(0.0, 1.0)
            val argb = light.argb(step(t))
            val soft = SHARP + SOFT * t.toFloat()                  // red and green softer, blue sharp
            beads.glow(x, y, r + RIM, 1f, BLACK)
            beads.glow(x, y, r, soft, argb)
        }
        beads.draw(view, over = true)
        return beads.count
    }

    /**
     * The room's one swarm ([Swarm]) through this picture: each bead where its ray meets this wall
     * (the ceiling, the floor), as big and as red as it is near, the far ones painted first.
     */
    private fun swarm(s: SceneSnap, tS: Double, light: Chroma.Light): Int {
        val window = Swarm.Window(cabin(s))
        val ph = Swarm.phase(tS)
        // design px for one picture width; the picture's middle
        val unit = (view.targetW / s.span / view.scale).toFloat()
        val cx = (view.targetW / 2f - view.offX) / view.scale
        val cy = (view.targetH / 2f - view.offY) / view.scale
        val halfW = view.targetW / 2f / view.scale + 3 * SWARM_BEAD
        val halfH = view.targetH / 2f / view.scale + 3 * SWARM_BEAD
        for (i in 0 until Swarm.N) {
            Swarm.bead(i, tS, bead, ph)
            sRho[i] = bead[Swarm.RHO].toFloat()
            sSeen[i] = false
            if (!window.meets(bead[Swarm.AZ], bead[Swarm.V], spot)) continue
            val x = (spot[0] * unit).toFloat()
            val y = (spot[1] * unit).toFloat()
            if (Math.abs(x) > halfW || Math.abs(y) > halfH) continue
            sx[i] = cx + x; sy[i] = cy - y
            sSeen[i] = true
        }
        // far to near (the order hardly changes between frames)
        for (i in 1 until Swarm.N) {
            val v = sOrder[i]
            val z = sRho[v]
            var j = i - 1
            while (j >= 0 && sRho[sOrder[j]] < z) { sOrder[j + 1] = sOrder[j]; j-- }
            sOrder[j + 1] = v
        }
        beads.begin()
        for (q in 0 until Swarm.N) {
            val i = sOrder[q]
            if (!sSeen[i]) continue
            val t = Swarm.depth(sRho[i].toDouble())
            val r = SWARM_BEAD * Swarm.size(sRho[i].toDouble()).toFloat()
            beads.glow(sx[i], sy[i], r + RIM, 1f, BLACK)
            beads.glow(sx[i], sy[i], r, SHARP + SOFT * t.toFloat(), light.argb(step(t)))
        }
        beads.draw(view, over = true)
        return beads.count
    }

    // each layer's outlines on this picture (design px, y down), and what the nearer layers leave of it
    private val lowY = Array(Layers.RINGS) { FloatArray(COLUMNS + 1) }
    private val highY = Array(Layers.RINGS) { FloatArray(COLUMNS + 1) }
    private val occLow = Array(Layers.RINGS) { FloatArray(COLUMNS + 1) }
    private val occHigh = Array(Layers.RINGS) { FloatArray(COLUMNS + 1) }
    private val fishAt = DoubleArray(5)
    // the city: each layer's window column and roof height in each column of the picture
    private val winCol = Array(Layers.RINGS) { LongArray(COLUMNS + 2) }
    private val winRoof = Array(Layers.RINGS) { DoubleArray(COLUMNS + 2) }

    /**
     * A flight through [scene] in solid layers ([Layers]) through this picture, far to near. Each
     * layer paints only what the nearer ones leave of it, so every pixel is painted about once
     * (2026-12-03: 26 ridges each painted down to the picture's bottom, twice, ran at 5 frames a
     * second on a HY300). A layer is a dim face of its one colour (a big bright area shows the lens
     * film's copies) with a thin black edge, bright beads along its outline and in two rows down
     * its face; the city has lit windows instead of the rows, the reef has fish.
     */
    private fun layers(scene: String, s: SceneSnap, tS: Double, light: Chroma.Light): Int {
        val cab = cabin(s)
        if (cab.pitch != 0) return 0
        val unit = (view.targetW / s.span / view.scale).toFloat()
        val cx = (view.targetW / 2f - view.offX) / view.scale
        val cy = (view.targetH / 2f - view.offY) / view.scale
        val halfW = view.targetW / 2f / view.scale
        val top = cy - view.targetH / 2f / view.scale - 4f
        val bottom = cy + view.targetH / 2f / view.scale + 4f
        val dx = 2 * halfW / COLUMNS
        val n = Layers.RINGS
        fun y(h: Double) = cy - ((h - cab.rise) * unit).toFloat()
        val p0 = Layers.path0(tS); val z0 = Layers.along0(tS)
        val city = scene == "city"
        val radius = Layers.RADIUS
        for (i in 0..COLUMNS) {
            // the ray through this column of the picture, worked out once for every layer
            val az = cab.yaw + Math.atan2((i * dx - halfW) / unit + cab.across, cab.dist)
            val sa = Math.sin(az); val ca = Math.cos(az)
            for (j in 0 until n) {
                val x = p0 + radius[j] * sa; val z = z0 + radius[j] * ca
                lowY[j][i] = y(Layers.lowAt(scene, j, x, z)).coerceIn(top, bottom)
                highY[j][i] = y(Layers.highAt(scene, j, x, z)).coerceIn(top, bottom)
                if (city) { winCol[j][i] = Layers.column(x, z); winRoof[j][i] = Layers.roof(x, z) }
            }
            // near to far: what the layers in front of each one cover
            var lo = bottom; var hi = top
            for (j in n - 1 downTo 0) {
                occLow[j][i] = lo; occHigh[j][i] = hi
                lo = minOf(lo, lowY[j][i]); hi = maxOf(hi, highY[j][i])
            }
        }
        fun xAt(i: Int) = cx - halfW + i * dx
        colX0 = cx - halfW; colDx = dx
        // all the solid areas in one draw, far to near, then all the beads in one (each bead is
        // where the nearer layers leave it seen, so it can come after every area)
        land.begin()
        beads.begin()
        for (j in 0 until n) {
            val bright = light.argb(STEPS[j])
            val face = dim(bright, LAND)
            val ly = lowY[j]; val ol = occLow[j]; val hy = highY[j]; val oh = occHigh[j]
            // from below: the black edge (over the layer behind), then the face down to the nearer layers
            land.next()
            for (i in 0..COLUMNS) { val b = ol[i]; land.point(xAt(i), minOf(ly[i] - EDGE, b), BLACK); land.point(xAt(i), minOf(ly[i], b), BLACK) }
            land.next()
            for (i in 0..COLUMNS) { val b = ol[i]; land.point(xAt(i), minOf(ly[i], b), face); land.point(xAt(i), b, face) }
            if (scene == "canyon") {
                // from above: the face down from the nearer layers' stone, then the black edge
                land.next()
                for (i in 0..COLUMNS) { val a = oh[i]; land.point(xAt(i), a, face); land.point(xAt(i), maxOf(hy[i], a), face) }
                land.next()
                for (i in 0..COLUMNS) { val a = oh[i]; land.point(xAt(i), maxOf(hy[i], a), BLACK); land.point(xAt(i), maxOf(hy[i] + EDGE, a), BLACK) }
            }
            val r = RIDGE_BEAD * (0.55f + 0.9f * j / (n - 1f))
            val every = maxOf(1, Math.round(r * 3.2f / dx))
            for (row in 0..2) {
                if (row > 0 && city) break
                var i = (row * every) / 3
                while (i <= COLUMNS) {
                    val crest = ly[i]; val foot = ol[i]
                    if (crest < foot - r) {
                        val y = crest + (foot - crest) * row / 3f + (if (row == 0) r * 0.2f else 0f)
                        if (row == 0 || foot - crest > 5 * r) beads.glow(xAt(i), y, if (row == 0) r else r * 0.7f, SHARP, bright)
                    }
                    if (row == 0 && scene == "canyon" && hy[i] > oh[i] + r && hy[i] < bottom) beads.glow(xAt(i), hy[i] - r * 0.2f, r, SHARP, bright)
                    i += every
                }
            }
            if (city) windows(j, ::y, ly, ol, r * 0.75f, bright)
            if (scene == "reef") fish(j, tS, cab, unit, cx, cy, light)
        }
        land.draw(view)
        beads.draw(view, over = true)
        return land.count / 2 + beads.count
    }

    /** The city's lit windows on layer [j]: a bead in the middle of each, where the nearer layers leave it seen. */
    private inline fun windows(j: Int, y: (Double) -> Float, ly: FloatArray, ol: FloatArray, r: Float, argb: Int) {
        val col = winCol[j]; val roof = winRoof[j]
        col[COLUMNS + 1] = -1
        var lowest = 0f
        for (v in ol) lowest = maxOf(lowest, v)
        for (fl in 1..MAX_STOREYS) {
            val wy = y(Layers.onWall(j, fl * Layers.STOREY - 0.12))
            if (wy < 0 || wy > lowest) continue
            var start = -1; var id = -1L
            for (i in 0..COLUMNS + 1) {
                val k = col[i]
                if (k != id) {
                    if (id >= 0 && start >= 0) {
                        val mid = (start + i - 1) / 2
                        if (Layers.lit(id, fl, roof[mid]) && wy > ly[mid] + r && wy < ol[mid] - r) beads.glow(xOf(mid), wy, r, SHARP, argb)
                    }
                    start = i; id = k
                }
            }
        }
    }
    private var colX0 = 0f
    private var colDx = 1f
    private fun xOf(i: Int) = colX0 + i * colDx

    /** The reef's fish that swim at layer [j], drawn just after it: a body of beads and a tail, facing the way it swims. */
    private fun fish(j: Int, tS: Double, cab: Cabin.View, unit: Float, cx: Float, cy: Float, light: Chroma.Light) {
        val window = Swarm.Window(cab)
        for (f in 0 until Layers.FISH) {
            Layers.fish(f, tS, fishAt)
            if (fishAt[2].toInt() != j) continue
            if (!window.meets(fishAt[0], fishAt[1], spot)) continue
            val x = cx + (spot[0] * unit).toFloat(); val yy = cy - (spot[1] * unit).toFloat()
            // behind the coral of a nearer layer: not seen
            val col = ((x - colX0) / colDx).toInt()
            if (col in 0..COLUMNS && yy > occLow[j][col]) continue
            val size = (FISH_SIZE * fishAt[4] * (0.5 + 0.5 * j / (Layers.RINGS - 1.0))).toFloat()
            val way = fishAt[3].toFloat()
            val argb = light.argb(STEPS[j])
            val wag = (0.25 * Math.sin(6.0 * tS + f)).toFloat()
            // the body, nose first, then the tail's two lobes
            for (k in 0..4) {
                val bx = x + way * size * (1.2f - 0.6f * k)
                val br = size * (0.55f - 0.07f * k)
                beads.glow(bx, yy, br + RIM, 1f, BLACK)
                beads.glow(bx, yy, br, SHARP, argb)
            }
            for (side in listOf(-1f, 1f)) {
                val tx = x - way * size * 1.9f
                val ty = yy + side * size * (0.45f + wag)
                beads.glow(tx, ty, size * 0.28f + RIM, 1f, BLACK)
                beads.glow(tx, ty, size * 0.28f, SHARP, argb)
            }
        }
    }

    /** [argb] at [k] of its light. */
    private fun dim(argb: Int, k: Float): Int =
        (argb and 0xFF000000.toInt()) or (Math.round(((argb shr 16) and 0xFF) * k) shl 16) or
            (Math.round(((argb shr 8) and 0xFF) * k) shl 8) or Math.round((argb and 0xFF) * k)

    /**
     * Where this picture is in the room: from the room when it is set up, else the pictures are
     * taken as a ring of walls round the viewer (a quarter turn apart up to four of them), the
     * ceiling straight above and the floor straight below.
     */
    private fun cabin(s: SceneSnap): Cabin.View = s.cabin ?: when (s.surface) {
        Kind.CEILING -> Cabin.View(0.0, Cabin.CEILING, 0.0, 0.0, Cabin.UP)
        Kind.FLOOR -> Cabin.View(0.0, Cabin.FLOOR, 0.0, 0.0, Cabin.DOWN)
        else -> {
            val turn = minOf(PI / 2, 2 * PI / maxOf(s.total, 1.0))
            Cabin.View((s.x0 + s.span / 2 - s.total / 2) * turn, 0.5 / Math.tan(turn / 2), 0.0, 0.0)
        }
    }

    /**
     * The colour of depth [t] (0 far .. 1 near): one of [STEPS], blending only near the middle
     * between two. The steps are not equally far apart through the glasses ([PLACES]), so [t] is
     * first turned into a place among them: equal steps of [t] look like equal steps of depth.
     */
    private fun step(t: Double): Int {
        val x = t.coerceIn(0.0, 1.0)
        var k = 0
        while (k < PLACES.size - 2 && x > PLACES[k + 1]) k++
        val u = k + (x - PLACES[k]) / (PLACES[k + 1] - PLACES[k])
        val i = Math.floor(u).toInt().coerceIn(0, STEPS.size - 2)
        val f = smooth(((u - i - 0.35) / 0.3).coerceIn(0.0, 1.0)).toFloat()
        val c0 = STEPS[i]; val c1 = STEPS[i + 1]
        fun ch(sh: Int) = Math.round(((c0 shr sh) and 0xFF) * (1 - f) + ((c1 shr sh) and 0xFF) * f)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Positions of shape [k] at [tS] into [out] (x, y, z per bead). */
    private fun shape(k: Int, tS: Double, out: FloatArray) {
        when (SHAPES[k]) {
            "globe" -> globe(tS, out)
            "helix" -> helix(tS, out)
            "torus" -> torus(tS, out)
            "galaxy" -> galaxy(tS, out)
            else -> wave(tS, out)
        }
    }

    /** Beads evenly over a ball, turning about a leaning axis. */
    private fun globe(tS: Double, out: FloatArray) {
        for (i in 0 until N) {
            val y = 1.0 - 2.0 * (i + 0.5) / N
            val r = sqrt(1.0 - y * y)
            val phi = i * GOLDEN
            put(out, i, r * cos(phi), y, r * sin(phi), tS * 0.35, 0.35)
        }
    }

    /** Two strands winding round each other with rungs between them, turning about the upright. */
    private fun helix(tS: Double, out: FloatArray) {
        val strand = 150
        val rungs = 12
        val perRung = (N - 2 * strand) / rungs
        for (i in 0 until N) {
            if (i < 2 * strand) {
                val u = (i % strand) / (strand - 1.0)
                val a = u * 4 * PI + (if (i < strand) 0.0 else PI)
                put(out, i, 0.55 * cos(a), -1.15 + 2.3 * u, 0.55 * sin(a), tS * 0.45, 0.15)
            } else {
                val k = (i - 2 * strand) / perRung
                val j = (i - 2 * strand) % perRung
                val u = (k + 0.5) / rungs
                val a = u * 4 * PI
                val v = (j + 1.0) / (perRung + 1) * 2 - 1           // across, from one strand to the other
                put(out, i, 0.55 * v * cos(a), -1.15 + 2.3 * u, 0.55 * v * sin(a), tS * 0.45, 0.15)
            }
        }
    }

    /** A ring of beads, tumbling. */
    private fun torus(tS: Double, out: FloatArray) {
        val around = 35
        val tube = N / around
        for (i in 0 until N) {
            val a = 2 * PI * (i % around) / around
            val b = 2 * PI * (i / around) / tube + tS * 0.6        // the beads roll round the tube
            val rr = 0.78 + 0.3 * cos(b)
            put(out, i, rr * cos(a), 0.3 * sin(b), rr * sin(a), tS * 0.3, 1.0 + 0.35 * sin(tS * 0.2))
        }
    }

    /** Two arms and a core, leaning so its upper half comes towards the room, turning slowly. */
    private fun galaxy(tS: Double, out: FloatArray) {
        val core = 70
        for (i in 0 until N) {
            val r: Double
            val a: Double
            if (i < core) {
                // the core: a small ball of beads
                r = 0.25 * sqrt(hash(i).toDouble())
                a = 2 * PI * hash(i + 31)
            } else {
                val k = i - core
                val s = (k / 2) / ((N - core) / 2.0)
                r = 0.25 + 0.95 * s + 0.08 * (hash(i + 101) - 0.5)
                a = (k % 2) * PI + s * 4.2 + 0.35 * (hash(i) - 0.5)
            }
            val turn = a - tS * 0.2
            val lift = (if (i < core) 0.18 else 0.05) * (hash(i + 7919) - 0.5)
            val x = r * cos(turn)
            val d = r * sin(turn)
            put(out, i, x, d * 0.5 + lift, d * 0.86, 0.0, 0.0)
        }
    }

    /** A sheet facing the room, its waves coming out and going in. */
    private fun wave(tS: Double, out: FloatArray) {
        val cols = 21
        val rows = N / cols
        for (i in 0 until N) {
            val x = -1.5 + 3.0 * (i % cols) / (cols - 1)
            val y = -1.05 + 2.1 * (i / cols) / (rows - 1)
            val r = sqrt(x * x + y * y)
            val z = 0.75 * sin(3.2 * r - tS * 1.6) * (1.0 - 0.25 * r)
            put(out, i, x, y, z, 0.0, 0.0)
        }
    }

    /** Bead [i] at (x, y, z) turned by [yaw] about the upright and then leant by [pitch] towards the room. */
    private fun put(out: FloatArray, i: Int, x: Double, y: Double, z: Double, yaw: Double, pitch: Double) {
        val cy = cos(yaw); val sy = sin(yaw)
        val x1 = x * cy + z * sy
        val z1 = -x * sy + z * cy
        val cp = cos(pitch); val sp = sin(pitch)
        val y2 = y * cp - z1 * sp
        val z2 = y * sp + z1 * cp
        out[3 * i] = x1.toFloat(); out[3 * i + 1] = y2.toFloat(); out[3 * i + 2] = z2.toFloat()
    }

    /** [order] sorted by [pz], far first (insertion sort: the order hardly changes between frames). */
    private fun sortByZ() {
        for (i in 1 until N) {
            val v = order[i]
            val z = pz[v]
            var j = i - 1
            while (j >= 0 && pz[order[j]] > z) { order[j + 1] = order[j]; j-- }
            order[j + 1] = v
        }
    }

    companion object {
        const val N = 420
        /** Far to near: the projector's lights alone and their neighbours' mixes, as the glasses order them. */
        val STEPS = intArrayOf(0xFF0000FF.toInt(), 0xFF00FFFF.toInt(), 0xFF00FF00.toInt(), 0xFFFFFF00.toInt(), 0xFFFF0000.toInt())
        /** The layered scenes: columns across the picture, how much of its colour's light the land has, its black edge and a bead on the wall, design px. */
        const val COLUMNS = 320
        const val LAND = 0.5f
        const val EDGE = 3f
        const val RIDGE_BEAD = 5f
        /** The most storeys of the city looked at for windows, and a fish's size at the nearest layer, design px. */
        const val MAX_STOREYS = 12
        const val LAYERS_FPS = 30
        const val FISH_SIZE = 16f
        /**
         * How far along the depth each of [STEPS] looks through the owner's pair, 0 = blue .. 1 = red
         * (owner 2026-12-03 on the mountain flight: red to yellow about 20 cm at 1.5 m, yellow to
         * green about half that, green to blue about double; read here as 40, 10, 20 and the whole
         * 70; cyan was not judged and is put half way between blue and green).
         */
        val PLACES = doubleArrayOf(0.0, 0.29, 0.57, 0.71, 1.0)
        val SHAPES = listOf("globe", "helix", "torus", "galaxy", "wave")
        /** How long a shape stays, and how long the flight to the next one takes, s. */
        const val HOLD_S = 40.0
        const val MORPH_S = 6.0
        /** How far the beads come out towards the room on the way. */
        const val BURST = 0.9f

        /** Design px for one unit of a shape. */
        const val SCALE = 250f
        /** The eye's distance in shape units: how much nearer is bigger. */
        const val CAMERA = 4f
        /** A bead's radius, its black rim and its soft edge (far, plus near), design px. */
        const val BEAD = 7.5f
        /** A swarm bead's radius where it is on the wall, design px. */
        const val SWARM_BEAD = 6.5f
        const val RIM = 1.5f
        const val SHARP = 1f
        const val SOFT = 3f
        const val BLACK = 0xFF000000.toInt()
        const val GOLDEN = 2.399963229728653

        fun smooth(x: Double) = x * x * (3 - 2 * x)

        /** A fixed number in 0..1 for bead [i]. */
        fun hash(i: Int): Float {
            var x = i * 0x9E3779B1.toInt()
            x = x xor (x ushr 15); x *= 0x85EBCA6B.toInt(); x = x xor (x ushr 13)
            return (x ushr 8) / 16777216f
        }
    }
}
