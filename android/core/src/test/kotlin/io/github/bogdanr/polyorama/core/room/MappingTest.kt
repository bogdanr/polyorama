package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Advanced mode (room plan v8/v9): shapes, grids, format, Easy <-> Advanced, staleness, true zero. */
class MappingTest {
    private val u1 = "1111111111111111"
    private val u2 = "2222222222222222"
    private val u3 = "3333333333333333"
    private val units = listOf(u1, u2, u3)
    private val white = { _: Double, _: Double -> 1.0 }

    private fun easy(): Room = Arrange.resolve(Room(), units)
    private fun geo(r: Room) = Geometry(Arrange.resolve(r, units))
    private fun close(a: Pt, b: Pt, eps: Double = 1e-9) = abs(a.x - b.x) < eps && abs(a.y - b.y) < eps

    private fun advanced(): Room {
        var r = easy()
        val (r1, win) = Advanced.addFeature(r, geo(r), Shape.SURFACE, u1)
        r = Advanced.setRole(r1, win.id, "face", Role.BLACK)
        r = Advanced.setLabel(r, win.id, "  Window  ")
        val (r2, box) = Advanced.addFeature(r, geo(r), Shape.BOX, u2, Pt(4.0, 2.0))
        r = Advanced.faceGrid(r2, box.id, "front", 3)
        r = Advanced.moveGridPoint(r, box.id, "front", 5, Pt(3.0, 1.0))
        r = Advanced.setRole(r, box.id, "side", Role.DIM)
        r = Advanced.moveCorner(r, geo(r), u1, 0, Pt(0.05, 0.04), "ks1")
        r = Advanced.moveCorner(r, geo(r), u2, 3, Pt(0.97, 0.98), "ks2")
        return Arrange.resolve(r, units)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val r = advanced()
        val back = Room.decode(r.encode())
        assertEquals(r.encode(), back.encode())
        // Stored with 3 decimals: a second trip is exact.
        assertEquals(back.mapping, Room.decode(back.encode()).mapping)
        assertEquals(2, back.mapping.features.size)
        assertEquals("Window", back.mapping.features[0].label)
        assertEquals(Role.BLACK, back.mapping.features[0].look("face").role)
        assertEquals(16, back.mapping.features[1].look("front").grid.offs.size)
        assertEquals(2, back.mapping.calibs.size)
    }

    @Test
    fun oldFormatLinesAreDropped() {
        val text = easy().encode() + "feat f1 window $u1 1,1 2,1 2,2 1,2\nface f1.glass black 1,1 2,1 2,2 1,2\n"
        assertTrue(Room.decode(text).mapping.features.isEmpty())
    }

    @Test
    fun lightIsOnByDefault() {
        var r = easy()
        r = Advanced.addFeature(r, geo(r), Shape.BOX, u1).first
        val f = r.mapping.features.single()
        assertEquals(listOf("top", "front", "side"), f.faces.map { it.name })
        assertTrue(f.faces.all { it.role == Role.CONTINUE })
        assertTrue(f.looks.isEmpty()) // nothing stored for "light on, flat"
    }

    /** Owner feedback 2026-10-13: a box's shared corner is one point, every face touching it follows. */
    @Test
    fun boxSharedCornerMovesEveryFace() {
        var r = easy()
        val (r1, b) = Advanced.addFeature(r, geo(r), Shape.BOX, u1)
        r = Advanced.movePoint(r1, b.id, 6, Pt(9.5, 4.1)) // the near corner
        val f = r.mapping.feature(b.id)!!
        val p = Pt(9.5, 4.1)
        for (name in listOf("top", "front", "side")) assertTrue(f.face(name)!!.quad.any { close(it, p) }, name)
        // The outline's corners: top/side share 1, front/side share 3.
        r = Advanced.movePoint(r, b.id, 1, Pt(12.0, 1.0))
        val g = r.mapping.feature(b.id)!!
        assertTrue(g.face("top")!!.quad.any { close(it, Pt(12.0, 1.0)) } && g.face("side")!!.quad.any { close(it, Pt(12.0, 1.0)) })
        assertTrue(g.face("front")!!.quad.none { close(it, Pt(12.0, 1.0)) })
    }

    @Test
    fun denserGridMovesNothingOnTheWall() {
        var r = easy()
        val (r1, s) = Advanced.addFeature(r, geo(r), Shape.SURFACE, u1)
        r = Advanced.movePoint(r1, s.id, 1, Pt(11.0, 2.0)) // a trapeze
        r = Advanced.faceGrid(r, s.id, "face", 2)
        r = Advanced.moveGridPoint(r, s.id, "face", 4, Pt(8.3, 4.9)) // bend the middle
        val before = r.mapping.feature(s.id)!!.face("face")!!
        for (n in Grid.DENSITIES) {
            val after = Advanced.faceGrid(r, s.id, "face", n).mapping.feature(s.id)!!.face("face")!!
            if (n == 1) { assertTrue(after.grid.flat); continue }
            assertEquals((n + 1) * (n + 1), after.grid.offs.size)
            // Grid lines from coarser densities stay where they were (n multiple of 2) or nearby.
            if (n % 2 == 0) for (a in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) for (b in listOf(0.0, 0.5, 1.0)) {
                assertTrue(close(before.map(a, b), after.map(a, b), 1e-6), "n=$n $a,$b")
            }
        }
    }

    @Test
    fun gridBendsAndCornerGoesToTheShape() {
        var r = easy()
        val (r1, s) = Advanced.addFeature(r, geo(r), Shape.SURFACE, u1)
        r = Advanced.faceGrid(r1, s.id, "face", 2)
        r = Advanced.moveGridPoint(r, s.id, "face", 4, Pt(8.5, 5.0))
        val f = r.mapping.feature(s.id)!!.face("face")!!
        assertTrue(close(f.map(0.5, 0.5), Pt(8.5, 5.0)))
        // Grid point 8 = bottom-right corner = shape point 2.
        r = Advanced.moveGridPoint(r, s.id, "face", 8, Pt(11.0, 7.0))
        assertTrue(close(r.mapping.feature(s.id)!!.pts[2], Pt(11.0, 7.0)))
        // The bend follows the corners: the middle point still sits on its bend.
        val g = r.mapping.feature(s.id)!!.face("face")!!
        assertTrue(g.grid.at(1, 1).let { abs(it.x - 0.5) < 1e-9 || abs(it.y) > 0 })
        assertFailsWith<Advanced.Refused> { Advanced.faceGrid(r, s.id, "face", 7) }
        assertTrue(Advanced.flatten(r, s.id, "face").mapping.feature(s.id)!!.look("face").grid.flat)
    }

    @Test
    fun ovalOnlyCoversItsEllipse() {
        var r = easy()
        val (r1, s) = Advanced.addFeature(r, geo(r), Shape.SURFACE, u1, Pt(8.0, 4.5))
        r = Advanced.setRole(r1, s.id, "face", Role.BLACK)
        r = Advanced.placeFeature(r, s.id, 4.0, 1.0, 8.0, 7.0) // big, centred
        r = Advanced.setOval(r, s.id, true)
        val mesh = assertNotNull(Warp.mesh(geo(r), r.mapping, u1, 160, 90))
        assertEquals(0.0, Warp.shade(mesh, 160, 90, 80, 45, white)) // centre: dark
        assertEquals(1.0, Warp.shade(mesh, 160, 90, 42, 12, white)) // box corner, off the ellipse: lit
        assertFailsWith<Advanced.Refused> {
            val (rb, b) = Advanced.addFeature(r, geo(r), Shape.BOX, u2)
            Advanced.setOval(rb, b.id, true)
        }
    }

    @Test
    fun easyEditsNeverTouchAdvancedWork() {
        val rnd = Random(7)
        var r = Room.decode(advanced().encode()) // as the agent holds it: from the stored text
        val m0 = r.mapping.features
        repeat(2000) {
            val u = units[rnd.nextInt(3)]
            r = when (rnd.nextInt(5)) {
                0 -> Arrange.place(r, u, Surface.values()[rnd.nextInt(Surface.values().size)], rnd.nextInt(2), rnd.nextInt(3), rnd.nextBoolean(), null)
                1 -> Arrange.move(r, u, Dir.values()[rnd.nextInt(4)], null)
                2 -> Arrange.rotate(r, u, Room.ROTATIONS.toList()[rnd.nextInt(Room.ROTATIONS.size)], null)
                3 -> Arrange.swap(r, u, units[rnd.nextInt(3)])
                else -> Room.decode(Arrange.resolve(r, units).encode())
            }
            r = Arrange.resolve(r, units)
            assertEquals(m0, r.mapping.features)
            assertEquals(2, r.mapping.calibs.size)
        }
    }

    @Test
    fun movingInEasyMakesItStaleAndMovingBackRestoresIt() {
        val r = advanced()
        assertEquals(Alignment.FINE_TUNED, r.mapping.alignment(geo(r), u1))
        val moved = Arrange.resolve(Arrange.place(r, u1, Surface.CEILING, 0, 0, false, null), units)
        assertEquals(Alignment.STALE, moved.mapping.alignment(geo(moved), u1))
        // A stale calibration is never applied: the corner it pulled in (0.05, 0.04) is lit again.
        val mesh = Warp.mesh(geo(moved), moved.mapping, u1, 64, 36)
        assertEquals(1.0, Warp.shade(mesh, 64, 36, 0, 0, white))
        val back = Arrange.resolve(Arrange.place(moved, u1, Surface.FRONT, 0, 0, false, null), units)
        assertEquals(Alignment.FINE_TUNED, back.mapping.alignment(geo(back), u1))
    }

    @Test
    fun keystoneChangeAndBumpMakeItStale() {
        val r = advanced()
        val g = geo(r)
        assertEquals(Alignment.FINE_TUNED, r.mapping.alignment(g, u1, "ks1"))
        assertEquals(Alignment.STALE, r.mapping.alignment(g, u1, "other"))
        val b = Advanced.bump(r, u1)
        assertEquals(Alignment.STALE, b.mapping.alignment(g, u1, "ks1"))
        val ok = Advanced.accept(b, g, u1, "ks1")
        assertEquals(Alignment.FINE_TUNED, ok.mapping.alignment(g, u1, "ks1"))
    }

    @Test
    fun tuneOffKeepsTheCopy() {
        val r = advanced()
        val off = Advanced.tune(r, geo(r), u1, false, "ks1")
        assertEquals(Alignment.EASY, off.mapping.alignment(geo(off), u1))
        val on = Advanced.tune(off, geo(off), u1, true, "ks1")
        assertEquals(r.mapping.calib(u1)!!.pins, on.mapping.calib(u1)!!.pins)
        assertTrue(Advanced.resetCorners(r, u1).mapping.calib(u1)!!.pins.isEmpty())
    }

    @Test
    fun startOverKeepsTheEasyLayout() {
        val r = advanced()
        val c = Advanced.clear(r)
        assertTrue(c.mapping.empty)
        assertEquals(r.spots, c.spots)
    }

    @Test
    fun nothingToDoMeansNoMesh() {
        val r = easy()
        for (u in units) assertNull(Warp.mesh(geo(r), r.mapping, u, 64, 36))
    }

    @Test
    fun untouchedFineTuningAndLitFlatFacesAreTheIdentity() {
        var r = easy()
        r = Advanced.tune(r, geo(r), u1, true, "")
        r = Advanced.addFeature(r, geo(r), Shape.BOX, u1).first // light on, flat: the picture flows on
        val mesh = assertNotNull(Warp.mesh(geo(r), r.mapping, u1, 32, 18))
        val content = { u: Double, v: Double -> 0.2 + 0.5 * u + 0.3 * v }
        for (y in 0 until 18) for (x in 0 until 32) {
            val want = content((x + 0.5) / 32, (y + 0.5) / 18)
            assertTrue(abs(Warp.shade(mesh, 32, 18, x, y, content) - want) < 1e-3, "pixel $x,$y")
        }
    }

    @Test
    fun regridMovesNothing() {
        val p = Pin.of(Pin.WHOLE, listOf(Pt(0.1, 0.05), Pt(0.9, 0.0), Pt(1.0, 0.95), Pt(0.0, 1.0)))
        val q = p.regrid(4, 3)
        for (a in listOf(0.0, 0.17, 0.5, 0.83, 1.0)) for (b in listOf(0.0, 0.3, 0.71, 1.0)) assertTrue(close(p.map(a, b), q.map(a, b)))
    }

    /** Plan v9 D7: outside the picture and on faces with the light off, the light is exactly 0. */
    @Test
    fun trueZeroOutsideThePictureAndOnDarkFaces() {
        var r = easy()
        val (r1, w) = Advanced.addFeature(r, geo(r), Shape.SURFACE, u1) // centred
        r = Advanced.setRole(r1, w.id, "face", Role.BLACK)
        // Shrink the picture: its corners 10% in (pin order TL, TR, BL, BR).
        listOf(Pt(0.1, 0.1), Pt(0.9, 0.1), Pt(0.1, 0.9), Pt(0.9, 0.9)).forEachIndexed { i, p ->
            r = Advanced.moveCorner(r, geo(r), u1, i, p, "")
        }
        val mesh = assertNotNull(Warp.mesh(geo(r), r.mapping, u1, 80, 45))
        for ((x, y) in listOf(0 to 0, 79 to 0, 0 to 44, 79 to 44, 3 to 22, 40 to 2)) assertEquals(0.0, Warp.shade(mesh, 80, 45, x, y, white))
        assertEquals(0.0, Warp.shade(mesh, 80, 45, 40, 22, white))
        assertEquals(1.0, Warp.shade(mesh, 80, 45, 12, 8, white))
    }

    @Test
    fun featureFollowsItsProjector() {
        var r = easy()
        r = Advanced.addFeature(r, geo(r), Shape.BOX, u2).first
        assertTrue(Warp.facesOn(geo(r), r.mapping, u2).isNotEmpty())
        r = Arrange.resolve(Arrange.place(r, u2, Surface.LEFT, 0, 0, false, null), units)
        val on = Warp.facesOn(geo(r), r.mapping, u2)
        assertEquals(3, on.size)
        val front = on.first { it.first.endsWith(".front") }.second
        assertTrue(abs(front.quad.sumOf { it.x } / 4 - 0.5) < 1e-9) // still centred in u2's picture
    }

    /** Owner report 2026-10-13: a corner pulled inwards (concave) must not throw points off the wall. */
    @Test fun concaveFaceStaysInsideItsCorners() {
        val q = listOf(Pt(5.82, 3.74), Pt(10.02, 3.26), Pt(9.81, 6.74), Pt(7.95, 4.75)) // the owner's shape
        assertTrue(!Homography.convex(q))
        for (g in listOf(Grid.FLAT, Grid.FLAT.regrid(q, 2, 2), Grid.FLAT.regrid(q, 6, 6))) {
            for (i in 0..20) for (j in 0..20) {
                val p = g.map(q, i / 20.0, j / 20.0)
                assertTrue(p.x in 5.81..10.03 && p.y in 3.25..6.75, "($i,$j) -> $p")
            }
        }
        // A convex quad keeps true perspective, and corners land on corners.
        val c = listOf(Pt(0.0, 0.0), Pt(4.0, 0.5), Pt(3.5, 3.0), Pt(0.2, 2.0))
        val h = Homography.square(c)
        assertTrue(h.projective)
        listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0).forEachIndexed { k, (a, b) ->
            val m = h.map(a, b); assertTrue(abs(m.x - c[k].x) < 1e-9 && abs(m.y - c[k].y) < 1e-9)
        }
    }

    /** Owner feedback 2026-10-13: dragging a box edge moves both its points; shared corners carry the faces. */
    @Test fun boxEdgeMovesBothPointsAndItsFaces() {
        assertEquals(9, Shape.BOX.edges.size)
        assertEquals(4, Shape.SURFACE.edges.size)
        val f0 = Feature.preset("f1", Shape.BOX, "u1", Pt(5.0, 5.0))
        val room = Room().copy(mapping = Mapping().with(f0))
        val d = Pt(0.5, -0.25)
        val r = Advanced.moveEdge(room, "f1", 6, 3, f0.pts[6] + d, f0.pts[3] + d)
        val f = r.mapping.feature("f1")!!
        for (i in 0..6) assertEquals(if (i == 6 || i == 3) f0.pts[i] + d else f0.pts[i], f.pts[i], "point $i")
        // The near corner (6) is in all three faces: each one moved with it.
        for (n in listOf("top", "front", "side")) assertTrue(f.face(n)!!.quad.contains(f0.pts[6] + d), n)
        // Not an edge (diagonal across the front face): refused.
        assertFailsWith<Advanced.Refused> { Advanced.moveEdge(room, "f1", 5, 3, Pt(0.0, 0.0), Pt(1.0, 1.0)) }
    }
}
