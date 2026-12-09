package io.github.bogdanr.polyorama.core.stereo

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Red-blue glasses (plan stereo-test-card v1): the geometry of two eyes in front of a wall, as plain
 * numbers. One eye gets the red light, the other the rest, so each sees its own picture; a point
 * drawn twice, a little apart, is seen in front of the wall or behind it.
 *
 * Everything is in centimetres on the wall, never in panel pixels: the room mixes 720p and 1080p
 * projectors and pictures of different sizes, and a depth must look the same on all of them.
 */
object Stereo {
    /** Distance between the eyes: an adult's, a child's (about 7 to 10 years). */
    const val EYES_ADULT_CM = 6.3
    const val EYES_CHILD_CM = 5.2

    /** Where the test card expects the viewer: this far from the wall. */
    const val VIEW_CM = 250.0

    /** The picture width assumed while the room has no measure of it. */
    const val DEFAULT_WIDTH_CM = 250

    /**
     * How far apart the two eyes' pictures of one point are on the wall, in cm, for a point
     * [depthCm] in front of the wall (negative = behind it), eyes [eyesCm] apart, [viewCm] away.
     *
     * Positive = crossed: the left eye's picture is to the right of the right eye's. Behind the
     * wall it is negative and never reaches [eyesCm]: at that offset the eyes look straight ahead
     * (a point infinitely far), and beyond it they would have to turn outwards.
     */
    fun disparityCm(depthCm: Double, eyesCm: Double, viewCm: Double = VIEW_CM): Double {
        val f = depthCm.coerceAtMost(viewCm * 0.9)
        return eyesCm * f / (viewCm - f)
    }

    /**
     * Where on the wall an eye sees a point: the eye is [eyeCm] along the wall from the origin and
     * [viewCm] away from it, the point [alongCm] along the wall and [depthCm] in front of it
     * (negative = behind). The same for across and up. A near thing comes out bigger, and the two
     * eyes' answers differ by [disparityCm].
     */
    fun onWallCm(alongCm: Double, depthCm: Double, eyeCm: Double, viewCm: Double = VIEW_CM): Double {
        val f = depthCm.coerceAtMost(viewCm * 0.9)
        return eyeCm + (alongCm - eyeCm) * viewCm / (viewCm - f)
    }

    /** The depth (cm in front of the wall, negative behind) that [disparityCm] comes from. */
    fun depthCm(disparityCm: Double, eyesCm: Double, viewCm: Double = VIEW_CM): Double =
        viewCm * disparityCm / (eyesCm + disparityCm)
}

/** Where each eye sees the dots of one random-dot panel: x, y pairs in the panel's own px. */
class EyeDots(val left: FloatArray, val right: FloatArray)

/**
 * Random-dot pictures: a shape that only two eyes together can see. Each eye alone gets an even
 * field of random dots with no outline in it; the shape exists only in how the two fields differ.
 * Reading it proves that stereo works on this wall for this person, and nobody can guess it.
 */
object StereoDots {
    /**
     * One panel [w] x [h] px with [perPx] dots per px². The shape ([inside], panel px) floats
     * [disparity] px off the panel: positive = in front (crossed), negative = behind, seen
     * through a hole of that shape. Zero: no shape at all.
     *
     * In front, the shape's own dots move apart with the eyes and hide the surface's dots behind
     * them; behind, the far dots show only through the hole. Either way each eye's field keeps
     * the same density everywhere, so one eye finds nothing.
     */
    fun panel(seed: Long, w: Float, h: Float, perPx: Float, disparity: Float, inside: (Float, Float) -> Boolean): EyeDots {
        val rnd = Random(seed)
        val half = disparity / 2f
        val margin = abs(half)
        val nSurface = Math.round(w * h * perPx)
        val nShape = if (disparity == 0f) 0 else Math.round((w + 2 * margin) * h * perPx)
        val surface = FloatArray(nSurface * 2)
        for (k in 0 until nSurface) { surface[2 * k] = rnd.nextFloat() * w; surface[2 * k + 1] = rnd.nextFloat() * h }
        val shape = FloatArray(nShape * 2)
        for (k in 0 until nShape) { shape[2 * k] = -margin + rnd.nextFloat() * (w + 2 * margin); shape[2 * k + 1] = rnd.nextFloat() * h }
        // The left eye sees a near thing to the right of where the right eye sees it.
        return EyeDots(eye(surface, shape, half, disparity > 0f, w, inside), eye(surface, shape, -half, disparity > 0f, w, inside))
    }

    /** One eye's dots. [shift]: where this eye sees the shape's layer against the surface; [front]: the shape is nearer than the surface. */
    private fun eye(surface: FloatArray, shape: FloatArray, shift: Float, front: Boolean, w: Float, inside: (Float, Float) -> Boolean): FloatArray {
        val out = FloatArray(surface.size + shape.size)
        var n = 0
        var i = 0
        while (i < surface.size) {
            val x = surface[i]; val y = surface[i + 1]
            // The surface is hidden where this eye sees the near shape, and pierced where the hole is.
            val gone = shift != 0f && if (front) inside(x - shift, y) else inside(x, y)
            if (!gone) { out[n++] = x; out[n++] = y }
            i += 2
        }
        i = 0
        while (i < shape.size) {
            val x = shape[i]; val y = shape[i + 1]
            val xe = x + shift
            // A near shape carries its own dots; a far layer shows only through the hole in the surface.
            val seen = if (front) inside(x, y) else inside(xe, y)
            if (seen && xe >= 0f && xe <= w) { out[n++] = xe; out[n++] = y }
            i += 2
        }
        return out.copyOf(n)
    }
}

/**
 * The test card's content (plan stereo-test-card v1): what each page shows, the same on every wall
 * and on the host, so a wall's answers can be checked without looking at it.
 */
object StereoCard {
    /**
     * One numbered choice on a page of rings: the light of the two eyes' pictures in percent of
     * full ([red] for the eye behind the red lens, [green] and [blue] for the other), how far the
     * small ring floats in front of the wall ([depthCm], negative = behind it) and how thick its
     * line is ([line], design px; 0 = a filled disc).
     */
    class Cell(val red: Int, val green: Int, val blue: Int, val depthCm: Int, val line: Int)

    /** Where the small ring floats on the pages that compare something else than depth. */
    const val RING_FRONT_CM = 40

    /** Page "levels": every red with every level of the other lens' light. */
    val LEVELS_RED = intArrayOf(40, 60, 80)
    val LEVELS_OTHER = intArrayOf(60, 80, 100)

    /** Page "lines": the line of the small ring, design px; 0 = a filled disc. */
    val LINES = intArrayOf(3, 6, 12, 20, 32, 0)

    /**
     * Page "depth": cm in front of the wall, negative = behind it. With the owner's pair on a HY450
     * (2026-11-16): 30 cm either way is good, 50 behind and 40 in front still pass, 80 behind and
     * 50 in front double.
     */
    val DEPTHS_CM = intArrayOf(-30, -50, -80, 30, 40, 50)

    /**
     * Page "deep": cm in front of the wall, beyond page "depth", for a pair that holds all of that
     * one. The cm are right for someone 2.5 m from a picture 250 cm wide: what is found is how far
     * apart the two eyes' pictures may be on a wall, which [Stereo.disparityCm] gives for each.
     * (A dim floor of light under the rings with the ghosts taken away from it was tried on
     * 2026-12-09: taking away made things worse, and the floor alone, which did hide ghosts, was
     * "not the right solution because it looks ugly".)
     */
    val DEEP_CM = intArrayOf(50, 70, 90, 110, 130, 150)

    /** The green and the blue of the other eye's picture for the scene's `colour` (the lens that is not red) at level [other]. */
    fun green(colour: String, other: Int): Int = if (colour == "blue") 0 else other
    fun blue(colour: String, other: Int): Int = if (colour == "green") 0 else other

    /**
     * The numbered choices of a page of rings. "glasses", the first step, compares the mixes of
     * light (red with cyan, with blue, with green, each also with its brighter eye dimmed);
     * "levels", "lines" and "depth" each vary one thing around what the scene's options say
     * ([colour], [red], [other], [line]). "deep" goes on in front of the wall where "depth" stops.
     */
    fun cells(page: String, colour: String, red: Int, other: Int, line: Int): List<Cell> {
        val g = green(colour, other)
        val b = blue(colour, other)
        return when (page) {
            "glasses" -> listOf(
                Cell(100, 100, 100, RING_FRONT_CM, line), Cell(100, 60, 60, RING_FRONT_CM, line),
                Cell(100, 0, 100, RING_FRONT_CM, line), Cell(60, 0, 100, RING_FRONT_CM, line),
                Cell(100, 100, 0, RING_FRONT_CM, line), Cell(100, 60, 0, RING_FRONT_CM, line))
            "levels" -> LEVELS_RED.flatMap { r -> LEVELS_OTHER.map { o -> Cell(r, green(colour, o), blue(colour, o), RING_FRONT_CM, line) } }
            "lines" -> LINES.map { Cell(red, g, b, RING_FRONT_CM, it) }
            "deep" -> DEEP_CM.map { Cell(red, g, b, it, line) }
            else -> DEPTHS_CM.map { Cell(red, g, b, it, line) }
        }
    }

    /**
     * Page "secret": six digits, each for one eye only, under something bright for the other eye
     * (A to C for the eye behind the lens that is not red, D to F for the red one). What hides
     * them: a mosaic of random brightness (A, D), another digit whose shape covers the secret's
     * (B, E; [DECOYS]), random dots (C, F). Fixed, so an answer can be checked from anywhere.
     */
    val SECRETS = intArrayOf(4, 7, 2, 9, 5, 3)
    val DECOYS = intArrayOf(0, 3, 0, 0, 6, 0)

    /**
     * Page "secret": how bright a secret is, percent of full. Red is far brighter to the bare eye
     * than blue, so a red secret must be dim to hide under blue, and a blue one may be bright.
     */
    const val SECRET_RED = 30
    const val SECRET_OTHER = 80

    /** Page "filters": how bright each patch is, in percent of full. */
    val LEVELS = intArrayOf(100, 80, 60, 40, 20)

    /**
     * Page "leak": one row. A bar of full [from] light (0 red, 1 green, 2 blue), which is meant for
     * the other eye, is looked at through the lens whose own light is [own]; under it, touching it,
     * patches of [own] light at [LEAK_LEVELS]. The patch as bright as the bar is how bright that
     * lens shows the other eye's picture: the ghost, as a number.
     */
    class Leak(val from: Int, val own: Int) {
        /** The row is read through the red lens (else through the other one). */
        val redLens: Boolean get() = own == 0
    }

    /**
     * Page "leak", rows A to D: green and blue through the red lens, each against red; red through
     * the other lens, against green (a cyan or green lens) and against blue (a cyan or blue lens).
     * Plain lights: the room's glasses settings play no part, so any pair is measured the same way.
     */
    val LEAKS = listOf(Leak(1, 0), Leak(2, 0), Leak(0, 1), Leak(0, 2))

    /** Page "leak": the patches, percent of full, each about 1.45 times the one before. */
    val LEAK_LEVELS = intArrayOf(6, 9, 13, 18, 26, 38, 55, 80)

    /**
     * What a match at [level] on page "leak" means in light: the percent of the other eye's light
     * the lens lets through, for a projector whose light goes with the level to the power 2.2 (not
     * measured on any wall: good for comparing pairs, rough as an absolute figure).
     */
    fun leakLight(level: Int): Double = 100.0 * Math.pow(level.coerceIn(0, 100) / 100.0, 2.2)

    /** Page "numbers": the depths of the panels, cm behind the wall (top row) and in front (bottom row). */
    val BEHIND_CM = intArrayOf(10, 20, 40, 80, 160)
    val FRONT_CM = intArrayOf(10, 20, 40, 60, 80)

    /** Page "order": how far in front of the wall the disc floats. */
    const val ORDER_FRONT_CM = 60

    const val GLYPH_COLS = 3
    const val GLYPH_ROWS = 5

    /** Digits 0..9 on a 3 x 5 grid, rows from the top, bit 4 = the left column. */
    private val GLYPHS = arrayOf(
        intArrayOf(0b111, 0b101, 0b101, 0b101, 0b111),
        intArrayOf(0b010, 0b110, 0b010, 0b010, 0b111),
        intArrayOf(0b111, 0b001, 0b111, 0b100, 0b111),
        intArrayOf(0b111, 0b001, 0b111, 0b001, 0b111),
        intArrayOf(0b101, 0b101, 0b111, 0b001, 0b001),
        intArrayOf(0b111, 0b100, 0b111, 0b001, 0b111),
        intArrayOf(0b111, 0b100, 0b111, 0b101, 0b111),
        intArrayOf(0b111, 0b001, 0b001, 0b001, 0b001),
        intArrayOf(0b111, 0b101, 0b111, 0b101, 0b111),
        intArrayOf(0b111, 0b101, 0b111, 0b001, 0b111),
    )

    /** True when cell ([col], [row]) of digit [d] is part of it. */
    fun lit(d: Int, col: Int, row: Int): Boolean =
        d in 0..9 && col in 0 until GLYPH_COLS && row in 0 until GLYPH_ROWS && (GLYPHS[d][row] shr (GLYPH_COLS - 1 - col)) and 1 == 1

    /**
     * The hidden digits of picture [strip] of the room: [BEHIND_CM].size for the top row, then
     * [FRONT_CM].size for the bottom row. 2..9 only (0 and 1 are too easy to guess from a blob),
     * neighbours in a row differ, and every picture has its own so nobody reads the next wall.
     */
    fun digits(seed: Long, strip: Int): IntArray {
        val rnd = Random(seed * 31 + strip * 1009 + 7)
        val n = BEHIND_CM.size + FRONT_CM.size
        val out = IntArray(n)
        for (i in 0 until n) {
            var d: Int
            do { d = 2 + rnd.nextInt(8) } while (i > 0 && d == out[i - 1])
            out[i] = d
        }
        return out
    }

    /** The eyes' distance for the scene's `viewer` option. */
    fun eyesCm(viewer: String): Double = if (viewer == "child") Stereo.EYES_CHILD_CM else Stereo.EYES_ADULT_CM
}

/**
 * Line-drawn solids for the card's page "shapes": corners in cm around the solid's centre (x to the
 * right, y up, z towards the viewer) and the pairs of corners an edge joins. A solid turning on the
 * wall is half in front of it and half behind, so it never needs more depth than its own size.
 */
/**
 * Anaglyph's `depth`: where the middle of a shape is, in front of the wall or behind it. At the
 * wall a shape turns half in front and half behind, within what any pair of glasses shows. Out
 * into the room it travels: from behind the wall out towards the viewer and back, one wall after
 * the other round the room. How far out is each wall's own ([Glasses.REACH], found by eye on the
 * calibration): no point of a shape comes nearer than that. Behind the wall the same distance
 * between the two eyes' pictures is much more depth, so the way back is the same for every wall.
 */
object SolidsDepth {
    const val NEAR_WALL = "near_wall"
    const val INTO_ROOM = "into_room"
    val OPTIONS = listOf(NEAR_WALL, INTO_ROOM)

    /** The farthest a shape's middle goes behind the wall, cm. */
    const val BACK_CM = 40.0

    /** A shape's farthest point from its middle, cm (SolidsDraw.RADIUS_CM). */
    const val RADIUS_CM = 38.0

    /** The farthest a shape's middle comes in front of the wall, cm, on a wall that holds [reachCm]. */
    fun frontCm(reachCm: Int): Double = (reachCm - RADIUS_CM).coerceAtLeast(0.0)

    /** There and back, seconds: slow enough for the eyes to follow in depth. */
    const val PERIOD_S = 28.0

    /** The middle of the shape on wall [strip] of [strips] at show time [tS], cm in front of the wall (negative: behind it). */
    fun centreCm(depth: String, tS: Double, strip: Int, strips: Int, reachCm: Int): Double {
        if (depth != INTO_ROOM) return 0.0
        val front = frontCm(reachCm)
        val turn = tS / PERIOD_S - strip.toDouble() / maxOf(1, strips)
        return (front - BACK_CM) / 2 + (front + BACK_CM) / 2 * Math.sin(2 * Math.PI * turn)
    }
}

object StereoShapes {
    /** Corner i has coordinate +1 or -1 on axis b by its bit b; an edge joins corners one bit apart. */
    private fun edges(axes: Int): Array<IntArray> {
        val out = ArrayList<IntArray>()
        for (i in 0 until (1 shl axes)) for (b in 0 until axes) { val j = i xor (1 shl b); if (i < j) out.add(intArrayOf(i, j)) }
        return out.toTypedArray()
    }

    private fun unit(i: Int, axis: Int): Double = if ((i shr axis) and 1 == 1) 1.0 else -1.0

    val CUBE_EDGES = edges(3)
    val TESSERACT_EDGES = edges(4)

    /** Turns a point by [turn] rad about the vertical, then tips it by [tip] rad towards the viewer. */
    private fun spin(x: Double, y: Double, z: Double, turn: Double, tip: Double): DoubleArray {
        val x1 = x * cos(turn) + z * sin(turn)
        val z1 = -x * sin(turn) + z * cos(turn)
        return doubleArrayOf(x1, y * cos(tip) - z1 * sin(tip), y * sin(tip) + z1 * cos(tip))
    }

    /** A solid drawn in lines: its corners one unit from the centre and the pairs an edge joins. */
    class Solid(val corners: Array<DoubleArray>, val edges: Array<IntArray>)

    /** The solid with these corners (brought to one unit from the centre); an edge joins the corners that are nearest to each other. */
    private fun solid(points: List<DoubleArray>): Solid {
        val corners = points.map { p -> val r = sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]); doubleArrayOf(p[0] / r, p[1] / r, p[2] / r) }
        fun d(i: Int, j: Int): Double { val a = corners[i]; val b = corners[j]; return sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2])) }
        var shortest = Double.MAX_VALUE
        for (i in corners.indices) for (j in i + 1 until corners.size) shortest = minOf(shortest, d(i, j))
        val edges = ArrayList<IntArray>()
        for (i in corners.indices) for (j in i + 1 until corners.size) if (d(i, j) < shortest * 1.01) edges.add(intArrayOf(i, j))
        return Solid(corners.toTypedArray(), edges.toTypedArray())
    }

    /** All the ways of putting a sign on each coordinate that is not zero. */
    private fun signs(x: Double, y: Double, z: Double): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        for (sx in if (x == 0.0) listOf(1.0) else listOf(1.0, -1.0)) for (sy in if (y == 0.0) listOf(1.0) else listOf(1.0, -1.0))
            for (sz in if (z == 0.0) listOf(1.0) else listOf(1.0, -1.0)) out.add(doubleArrayOf(x * sx, y * sy, z * sz))
        return out
    }

    private val PHI = (1 + sqrt(5.0)) / 2

    /** The five regular solids, from four corners to twenty: 4, 6, 8, 12 and 20 corners, 6, 12, 12, 30 and 30 edges. */
    val REGULAR: List<Solid> = listOf(
        solid(listOf(doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(1.0, -1.0, -1.0), doubleArrayOf(-1.0, 1.0, -1.0), doubleArrayOf(-1.0, -1.0, 1.0))),
        solid(signs(1.0, 0.0, 0.0) + signs(0.0, 1.0, 0.0) + signs(0.0, 0.0, 1.0)),
        solid(signs(1.0, 1.0, 1.0)),
        solid(signs(0.0, 1.0, PHI) + signs(1.0, PHI, 0.0) + signs(PHI, 0.0, 1.0)),
        solid(signs(1.0, 1.0, 1.0) + signs(0.0, 1 / PHI, PHI) + signs(1 / PHI, PHI, 0.0) + signs(PHI, 0.0, 1 / PHI)),
    )

    /**
     * A trefoil knot as [n] points of a closed line, none farther than one unit from the centre:
     * the simplest knot there is, one strand passing over and under itself three times.
     */
    fun knot(n: Int): Array<DoubleArray> {
        val raw = Array(n) { i ->
            val t = 2 * Math.PI * i / n
            doubleArrayOf(sin(t) + 2 * sin(2 * t), cos(t) - 2 * cos(2 * t), -1.5 * sin(3 * t))
        }
        val far = raw.maxOf { sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) }
        return Array(n) { i -> doubleArrayOf(raw[i][0] / far, raw[i][1] / far, raw[i][2] / far) }
    }

    /** A point of a solid one unit big, turned and tipped, [radiusCm] big. */
    fun placed(p: DoubleArray, turn: Double, tip: Double, radiusCm: Double): DoubleArray =
        spin(p[0] * radiusCm, p[1] * radiusCm, p[2] * radiusCm, turn, tip)

    /** A cube whose corners are [radiusCm] from its centre. */
    fun cube(turn: Double, tip: Double, radiusCm: Double): Array<DoubleArray> {
        val h = radiusCm / sqrt(3.0)
        return Array(8) { i -> spin(unit(i, 0) * h, unit(i, 1) * h, unit(i, 2) * h, turn, tip) }
    }

    /** The eye of the fourth direction: how far out it stands, in half edges. */
    private const val EYE_W = 3.0

    /** No corner of the tesseract's picture is farther from the centre than this, in half edges. */
    private const val TESSERACT_REACH = 2.7

    /**
     * The four-dimensional cube as a solid: turned by [inside] rad in the plane of depth and the
     * fourth direction (the turn that makes the inner cube come out and the outer one go in), seen
     * in perspective from that direction, then turned as a solid. No corner is farther than
     * [radiusCm] from the centre.
     */
    fun tesseract(inside: Double, turn: Double, tip: Double, radiusCm: Double): Array<DoubleArray> {
        val s = radiusCm / TESSERACT_REACH
        return Array(16) { i ->
            val z = unit(i, 2) * cos(inside) - unit(i, 3) * sin(inside)
            val w = unit(i, 2) * sin(inside) + unit(i, 3) * cos(inside)
            val k = s * EYE_W / (EYE_W - w)
            spin(unit(i, 0) * k, unit(i, 1) * k, z * k, turn, tip)
        }
    }
}

/**
 * Which shape each wall of the room shows in the scene `solids`, and when it changes (the owner's
 * rules, 2026-11-17): every wall shows a different shape; only one wall changes at a time; the
 * shape a wall changes to is one no other wall is showing at that moment. Every wall works this out
 * by itself from the room's shared clock and reaches the same answer, so nothing is sent between
 * walls.
 */
object StereoRota {
    /** What a wall shows now: which shape, for how long already and for how much longer, seconds. */
    class Slot(val shape: Int, val sinceS: Double, val leftS: Double)

    /** How long a wall keeps a shape, seconds: more in a room with so many walls that the changes would run into each other. */
    fun holdS(walls: Int): Double = maxOf(HOLD_S, walls * GAP_S)

    /** Seconds from one change in the room to the next: the walls change one after the other. */
    fun stepS(walls: Int): Double = holdS(walls) / walls

    /** How many changes the room has had by [tS]: the first after one full hold, then one every step. */
    fun changes(walls: Int, tS: Double): Int = maxOf(0, Math.floor(tS / stepS(walls)).toInt() - walls + 1)

    private var memoKey = 0L
    private var memoChanges = 0
    private var memo = IntArray(0)

    /**
     * The shape on each of [walls] walls after [changes] changes, out of [kinds] shapes. Change
     * number e is wall (e - 1) mod walls taking a shape nobody shows (its own old one excluded),
     * picked by e. That needs more shapes than walls: with exactly one to spare the shapes move
     * round the room from wall to wall. With none to spare two walls must share a shape for a
     * while: the wall then takes the one fewest walls show.
     */
    @Synchronized fun shapes(walls: Int, kinds: Int, changes: Int): IntArray {
        val key = walls * 1000L + kinds
        if (key != memoKey || changes < memoChanges) { memoKey = key; memoChanges = 0; memo = IntArray(walls) { it % kinds } }
        val used = BooleanArray(kinds)
        while (memoChanges < changes) {
            val e = ++memoChanges
            val w = (e - 1) % walls
            java.util.Arrays.fill(used, false)
            for (i in 0 until walls) used[memo[i]] = true
            val free = kinds - used.count { it }
            val turn = ((e * 2654435761L) ushr 7).toInt()
            if (free == 0) {
                // no shape to spare: the one on the fewest walls that is not this wall's own (looked for from a place e picks)
                var best = -1
                var bestOn = Int.MAX_VALUE
                for (j in 0 until kinds) {
                    val k = Math.floorMod(turn + j, kinds)
                    if (k == memo[w] && kinds > 1) continue
                    val on = (0 until walls).count { it != w && memo[it] == k }
                    if (on < bestOn) { bestOn = on; best = k }
                }
                memo[w] = best
                continue
            }
            var pick = Math.floorMod(turn, free)
            for (k in 0 until kinds) if (!used[k] && pick-- == 0) { memo[w] = k; break }
        }
        return memo.copyOf()
    }

    /** What wall [wall] (0 until [walls]) shows at [tS] seconds of the room's clock. */
    fun slot(walls: Int, kinds: Int, wall: Int, tS: Double): Slot {
        val n = maxOf(1, walls)
        val w = Math.floorMod(wall, n)
        val step = stepS(n)
        val done = changes(n, tS)
        // this wall's changes are numbers w + 1, w + 1 + n, ...; change e happens at (e - 1 + n) steps
        val last = if (done >= w + 1) done - Math.floorMod(done - 1 - w, n) else 0
        val next = if (last == 0) w + 1 else last + n
        val since = if (last == 0) tS else tS - (last - 1 + n) * step
        return Slot(shapes(n, kinds, done)[w], since, (next - 1 + n) * step - tS)
    }

    /** A wall keeps a shape at least this long, seconds, and two changes in the room are at least [GAP_S] apart. */
    const val HOLD_S = 40.0
    const val GAP_S = 10.0
}
