package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Plan stereo-test-card v1, S1: the geometry of two eyes and the random-dot pictures. */
class StereoTest {
    private val e = Stereo.EYES_ADULT_CM

    @Test fun `a point on the wall has no offset`() = assertEquals(0.0, Stereo.disparityCm(0.0, e), 1e-9)

    @Test fun `in front is crossed, behind is uncrossed and never reaches the eyes' distance`() {
        // half way to the viewer: the offset equals the distance between the eyes
        assertEquals(e, Stereo.disparityCm(125.0, e), 1e-9)
        assertTrue(Stereo.disparityCm(40.0, e) > 0)
        assertTrue(Stereo.disparityCm(-40.0, e) < 0)
        // as far behind as the viewer is in front: half the eyes' distance
        assertEquals(-e / 2, Stereo.disparityCm(-250.0, e), 1e-9)
        assertTrue(Stereo.disparityCm(-1e7, e) > -e)
    }

    @Test fun `depth and offset undo each other`() {
        for (d in listOf(-400.0, -40.0, -5.0, 5.0, 40.0, 125.0)) assertEquals(d, Stereo.depthCm(Stereo.disparityCm(d, e), e), 1e-6)
    }

    @Test fun `a child's eyes need a smaller offset for the same depth`() =
        assertTrue(Stereo.disparityCm(40.0, Stereo.EYES_CHILD_CM) < Stereo.disparityCm(40.0, e))

    // a square in the middle of a 200 x 200 panel
    private val square = { x: Float, y: Float -> x in 60f..140f && y in 60f..140f }
    private fun count(d: FloatArray, test: (Float, Float) -> Boolean): Int { var n = 0; for (i in d.indices step 2) if (test(d[i], d[i + 1])) n++; return n }

    @Test fun `the same seed gives the same dots`() {
        val a = StereoDots.panel(5, 200f, 200f, 0.02f, 8f, square)
        val b = StereoDots.panel(5, 200f, 200f, 0.02f, 8f, square)
        assertTrue(a.left.contentEquals(b.left) && a.right.contentEquals(b.right))
        assertTrue(!a.left.contentEquals(StereoDots.panel(6, 200f, 200f, 0.02f, 8f, square).left))
    }

    @Test fun `one eye alone finds no shape - the field is as dense inside as outside`() {
        for (disp in listOf(12f, -12f, 1f, -30f)) {
            // many panels: the count inside the square where this eye sees it is the plain density
            var inL = 0; var allL = 0; var inR = 0; var allR = 0
            for (seed in 1L..40L) {
                val p = StereoDots.panel(seed, 200f, 200f, 0.02f, disp, square)
                val sL = if (disp > 0) disp / 2 else 0f
                inL += count(p.left) { x, y -> square(x - sL, y) }; allL += p.left.size / 2
                inR += count(p.right) { x, y -> square(x + sL, y) }; allR += p.right.size / 2
            }
            val share = 81f * 81f / (200f * 200f)
            assertEquals(share, inL.toFloat() / allL, 0.012f, "left, disparity $disp")
            assertEquals(share, inR.toFloat() / allR, 0.012f, "right, disparity $disp")
        }
    }

    @Test fun `in front, every dot of the shape is seen by both eyes, the offset apart`() {
        val disp = 10f
        val p = StereoDots.panel(9, 200f, 200f, 0.02f, disp, square)
        // the left eye's dots inside its shifted square each have a partner 10 px to the left in the right eye
        var pairs = 0; var lone = 0
        for (i in p.left.indices step 2) {
            val x = p.left[i]; val y = p.left[i + 1]
            if (!square(x - disp / 2, y)) continue
            var found = false
            for (j in p.right.indices step 2) if (abs(p.right[j] - (x - disp)) < 1e-3f && p.right[j + 1] == y) { found = true; break }
            if (found) pairs++ else lone++
        }
        assertTrue(pairs > 80, "pairs $pairs")
        assertEquals(0, lone)
    }

    @Test fun `no offset, no shape - both eyes see the same field`() {
        val p = StereoDots.panel(3, 200f, 200f, 0.02f, 0f, square)
        assertTrue(p.left.contentEquals(p.right))
    }

    @Test fun `digits are 2 to 9, differ from their neighbour and from wall to wall`() {
        val a = StereoCard.digits(7, 0)
        assertEquals(StereoCard.BEHIND_CM.size + StereoCard.FRONT_CM.size, a.size)
        assertTrue(a.all { it in 2..9 })
        for (i in 1 until a.size) assertTrue(a[i] != a[i - 1])
        assertTrue(a.contentEquals(StereoCard.digits(7, 0)))
        assertTrue((1..7).count { StereoCard.digits(7, it).contentEquals(a) } == 0)
    }

    @Test fun `every digit has its own shape`() {
        val shapes = (0..9).map { d -> (0 until 15).map { StereoCard.lit(d, it % 3, it / 3) } }
        assertEquals(10, shapes.toSet().size)
        assertTrue(StereoCard.lit(7, 0, 0) && !StereoCard.lit(7, 0, 4) && StereoCard.lit(7, 2, 4))
    }

    @Test fun `the card is a scene that starts by id and is in no list`() {
        val d = assertNotNull(Scenes.byId("stereo"))
        assertTrue(Scenes.builtIn.none { it.id == "stereo" })
        // the calibration starts with which eye has the red lens (plan 3d-glasses v1)
        assertEquals("order", d.option(d.defaults(), "page"))
        assertTrue(d.settings.size <= 7)
    }

    @Test fun `the leak page measures every lens against its own light, whatever pair the room is set for`() {
        // a new page goes last: a wall on an older build reads the page by its index
        val d = assertNotNull(Scenes.byId("stereo"))
        assertEquals(listOf("leak", "deep"), d.settings[d.index("page")].options.takeLast(2))
        // each row: one light that should be stopped, compared with another one the lens lets through
        assertTrue(StereoCard.LEAKS.all { it.from != it.own && it.from in 0..2 && it.own in 0..2 })
        // the red lens against green and blue; the other lens against red, whether it is cyan, green or blue
        assertEquals(setOf(1, 2), StereoCard.LEAKS.filter { it.redLens }.map { it.from }.toSet())
        assertEquals(setOf(1, 2), StereoCard.LEAKS.filter { !it.redLens }.onEach { assertEquals(0, it.from) }.map { it.own }.toSet())
        // the patches get brighter in even steps of about 1.45, from nearly black to nearly full
        val l = StereoCard.LEAK_LEVELS
        assertTrue(l.first() <= 6 && l.last() >= 80)
        for (i in 1 until l.size) assertTrue(l[i].toDouble() / l[i - 1] in 1.3..1.6, "${l[i - 1]} -> ${l[i]}")
        // a match in light: 18 is about 2 %, 55 about a quarter, full is everything
        assertEquals(2.3, StereoCard.leakLight(18), 0.1)
        assertEquals(26.8, StereoCard.leakLight(55), 0.1)
        assertEquals(100.0, StereoCard.leakLight(100), 1e-9)
    }

    @Test fun `page deep goes on in front of the wall where page depth stops, further apart at every step`() {
        val deep = StereoCard.cells("deep", "blue", 60, 80, 20)
        assertEquals(6, deep.size)
        assertTrue(deep.all { it.green == 0 && it.red == 60 && it.blue == 80 && it.line == 20 })
        assertEquals(StereoCard.DEPTHS_CM.max(), deep.first().depthCm)
        assertTrue(deep.zipWithNext().all { (a, b) -> b.depthCm > a.depthCm })
        // up to more than the eyes can be asked to cross from 2.5 m, so the last clean ring is found, not assumed
        val degrees = deep.map { Math.toDegrees(Stereo.disparityCm(it.depthCm.toDouble(), Stereo.EYES_ADULT_CM) / Stereo.VIEW_CM) }
        assertTrue(degrees.first() < 0.4 && degrees.last() in 1.5..2.5, "$degrees")
    }

    @Test fun `the pages of rings give numbered choices, each eye drawn in its own light`() {
        assertEquals(6, StereoCard.cells("glasses", "blue", 60, 100, 12).size)
        assertEquals(9, StereoCard.cells("levels", "blue", 60, 100, 12).size)
        assertEquals(6, StereoCard.cells("lines", "blue", 60, 100, 12).size)
        assertEquals(6, StereoCard.cells("depth", "blue", 60, 100, 12).size)
        // blue as the other lens: no green anywhere but on the page that compares the mixes
        for (page in listOf("levels", "lines", "depth")) assertTrue(StereoCard.cells(page, "blue", 60, 100, 12).all { it.green == 0 && it.blue > 0 && it.red > 0 })
        // the options are among the choices, so a pick is a change of one option
        assertTrue(StereoCard.cells("levels", "blue", 60, 100, 12).any { it.red == 60 && it.blue == 100 })
        assertTrue(StereoCard.cells("lines", "blue", 60, 100, 12).any { it.line == 12 })
    }

    @Test fun `the two eyes' pictures of a point are the offset apart`() {
        for (depth in listOf(-400.0, -30.0, 30.0, 100.0)) {
            val left = Stereo.onWallCm(0.0, depth, -Stereo.EYES_ADULT_CM / 2)
            val right = Stereo.onWallCm(0.0, depth, Stereo.EYES_ADULT_CM / 2)
            assertEquals(Stereo.disparityCm(depth, Stereo.EYES_ADULT_CM), left - right, 1e-9)
        }
        // a thing on the wall is where it is, for both eyes
        assertEquals(12.0, Stereo.onWallCm(12.0, 0.0, -3.0), 1e-9)
    }

    @Test fun `a shape out in the room comes no nearer than its wall holds, and at the wall it stays there`() {
        val solids = assertNotNull(Scenes.byId("solids"))
        assertEquals(SolidsDepth.NEAR_WALL, solids.option(solids.defaults(), "depth"))
        for (reach in listOf(30, 50, 70, 90, 150)) {
            var back = 0.0
            var front = -1e9
            for (k in 0 until 2000) for (strip in 0 until 8) {
                val t = k * 0.173
                assertEquals(0.0, SolidsDepth.centreCm(SolidsDepth.NEAR_WALL, t, strip, 8, reach), 0.0)
                val c = SolidsDepth.centreCm(SolidsDepth.INTO_ROOM, t, strip, 8, reach)
                back = minOf(back, c); front = maxOf(front, c)
            }
            // it goes all the way, both ways; no point of the shape nearer than the wall's reach or farther than 80 cm behind
            assertEquals(-SolidsDepth.BACK_CM, back, 0.5)
            assertEquals(SolidsDepth.frontCm(reach), front, 0.5)
            assertTrue(back - SolidsDepth.RADIUS_CM >= -80.0)
            assertTrue(front + SolidsDepth.RADIUS_CM <= maxOf(reach.toDouble(), SolidsDepth.RADIUS_CM) + 0.5, "reach $reach: front $front")
        }
        // a wall that holds more lets the shape further out
        assertTrue(SolidsDepth.frontCm(90) > SolidsDepth.frontCm(70) && SolidsDepth.frontCm(70) > SolidsDepth.frontCm(30))
        // the walls are not all out at the same moment: neighbours of a room of eight are an eighth of the way apart
        val a = SolidsDepth.centreCm(SolidsDepth.INTO_ROOM, 7.0, 0, 8, 90)
        val b = SolidsDepth.centreCm(SolidsDepth.INTO_ROOM, 7.0 + SolidsDepth.PERIOD_S / 8, 1, 8, 90)
        assertEquals(a, b, 1e-9)
        // one wall alone: no division by nothing
        assertTrue(SolidsDepth.centreCm(SolidsDepth.INTO_ROOM, 3.0, 0, 0, 90).isFinite())
    }

    @Test fun `the turning solids stay within their radius, so within the depth the glasses can show`() {
        assertEquals(12, StereoShapes.CUBE_EDGES.size)
        assertEquals(32, StereoShapes.TESSERACT_EDGES.size)
        var far = 0.0
        for (k in 0 until 400) {
            val a = k * 0.137
            val all = StereoShapes.cube(a, 0.45, 30.0).toList() + StereoShapes.tesseract(a * 0.7, a, 0.45, 30.0).toList()
            for (p in all) far = maxOf(far, kotlin.math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]))
        }
        assertTrue(far <= 30.0 + 1e-6, "farthest corner $far cm")
        assertTrue(far > 29.0)
    }

    @Test fun `the five regular solids have the corners and edges they should`() {
        assertEquals(listOf(4, 6, 8, 12, 20), StereoShapes.REGULAR.map { it.corners.size })
        assertEquals(listOf(6, 12, 12, 30, 30), StereoShapes.REGULAR.map { it.edges.size })
        for (solid in StereoShapes.REGULAR) for (c in solid.corners)
            assertEquals(1.0, kotlin.math.sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]), 1e-9)
        assertTrue(Scenes.byId("solids") != null && Scenes.SOLIDS.settings.size <= 7)
    }

    @Test fun `the knot is a closed line within one unit, and placing a point keeps its distance`() {
        val k = StereoShapes.knot(180)
        val far = k.maxOf { kotlin.math.sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) }
        assertEquals(1.0, far, 1e-9)
        // neighbours are close all the way round, the last to the first included
        for (i in k.indices) { val a = k[i]; val b = k[(i + 1) % k.size]; assertTrue(kotlin.math.abs(a[0] - b[0]) + kotlin.math.abs(a[1] - b[1]) + kotlin.math.abs(a[2] - b[2]) < 0.2) }
        val p = StereoShapes.placed(doubleArrayOf(0.6, 0.0, 0.8), 1.1, 0.4, 38.0)
        assertEquals(38.0, kotlin.math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]), 1e-9)
    }

    @Test fun `every wall another shape, one wall changes at a time, to a shape nobody shows`() {
        val kinds = 9
        for (walls in listOf(1, 2, 3, 5, 8)) {
            var before = StereoRota.shapes(walls, kinds, 0)
            assertEquals(walls, before.toSet().size, "$walls walls start on different shapes")
            val seen = Array(walls) { HashSet<Int>() }
            for (e in 1..600) {
                val now = StereoRota.shapes(walls, kinds, e)
                val changed = now.indices.filter { now[it] != before[it] }
                assertEquals(listOf((e - 1) % walls), changed, "change $e of $walls walls")
                assertEquals(walls, now.toSet().size, "change $e: all different")
                assertTrue(now[changed[0]] !in before, "change $e: a shape nobody showed")
                for (w in now.indices) seen[w].add(now[w])
                before = now
            }
            // a wall gets to show every shape in time
            for (w in 0 until walls) assertEquals(kinds, seen[w].size, "wall $w of $walls")
        }
        // asking for an earlier moment again gives the same answer (a wall that restarts agrees with the others)
        val late = StereoRota.shapes(5, kinds, 37)
        StereoRota.shapes(5, kinds, 3)
        assertTrue(late.contentEquals(StereoRota.shapes(5, kinds, 37)))
    }

    @Test fun `with no shape to spare one wall still changes at a time, and shapes are shared as little as can be`() {
        for ((walls, kinds) in listOf(8 to 8, 10 to 8, 3 to 2)) {
            var before = StereoRota.shapes(walls, kinds, 0)
            for (e in 1..300) {
                val now = StereoRota.shapes(walls, kinds, e)
                val changed = now.indices.filter { now[it] != before[it] }
                assertEquals(listOf((e - 1) % walls), changed, "change $e of $walls walls, $kinds shapes")
                // never three walls on one shape while another shape is on none
                val on = IntArray(kinds); for (k in now) on[k]++
                assertTrue(on.max() - on.min() <= 2, "change $e: ${now.toList()}")
                before = now
            }
        }
    }

    @Test fun `a wall's slot follows the room's clock, and two walls never change together`() {
        val kinds = 9
        for (walls in listOf(1, 3, 8)) {
            val step = StereoRota.stepS(walls)
            assertTrue(step >= StereoRota.GAP_S - 1e-9 && StereoRota.holdS(walls) >= StereoRota.HOLD_S)
            var t = 0.5
            while (t < 900) {
                val slots = (0 until walls).map { StereoRota.slot(walls, kinds, it, t) }
                assertEquals(walls, slots.map { it.shape }.toSet().size, "t=$t")
                for (s in slots) assertTrue(s.sinceS >= 0 && s.leftS > 0 && s.sinceS + s.leftS >= StereoRota.HOLD_S - 1e-6, "t=$t ${s.sinceS} ${s.leftS}")
                // within 3 s of its change a wall is busy coming or going: at most one wall is
                assertTrue(slots.count { (it.sinceS < 3 && t > StereoRota.HOLD_S) || it.leftS < 3 } <= 1, "t=$t")
                t += 0.7
            }
        }
    }
}
