package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomTest {
    private val u1 = "1111111111111111"
    private val u2 = "2222222222222222"
    private val u3 = "3333333333333333"
    private val units = listOf(u1, u2, u3)

    // Readings measured on 2026-10-13 (NOTES-hardware.md, "Tilt sensor").
    private val p1Table = doubleArrayOf(250.0, 3011.0, -7568.0)
    private val p2Table = doubleArrayOf(352.0, 2832.0, -7331.0)
    private val p3Ceiling = doubleArrayOf(470.0, 8384.0, 592.0)

    private fun pose(v: DoubleArray, prev: Pose? = null) = PoseClassifier.classify(v[0], v[1], v[2], prev)

    private val wall = Pose(Kind.WALL, 0, false)
    private val ceiling = Pose(Kind.CEILING, 0, false)
    private val floor = Pose(Kind.FLOOR, 0, false)

    // ---- Pose ------------------------------------------------------------------------------

    @Test
    fun measuredUnitsClassify() {
        assertEquals(wall, pose(p1Table))
        assertEquals(wall, pose(p2Table))
        assertEquals(ceiling, pose(p3Ceiling))
    }

    @Test
    fun otherPoses() {
        val g = PoseClassifier.ONE_G
        assertEquals(floor, pose(doubleArrayOf(0.0, -0.95 * g, -0.3 * g)))
        assertEquals(Pose(Kind.WALL, 0, true), pose(doubleArrayOf(0.0, 0.3 * g, 0.95 * g)))
        val left = pose(doubleArrayOf(g, 0.3 * g, 0.0))!!
        val right = pose(doubleArrayOf(-g, 0.3 * g, 0.0))!!
        assertTrue(left.vertical && right.vertical)
        assertTrue(left.rotation != right.rotation)
        // Being carried (far from 1 g): no pose at all.
        assertNull(pose(doubleArrayOf(0.0, 0.0, -0.3 * g)))
    }

    @Test
    fun hysteresisKeepsAHighWallProjectorOnTheWall() {
        val g = PoseClassifier.ONE_G
        fun at(deg: Double) = doubleArrayOf(0.0, g * Math.sin(Math.toRadians(deg)), -g * Math.cos(Math.toRadians(deg)))
        // Ceiling = within 30° of straight up (owner, 2026-11-11).
        assertEquals(Kind.WALL, pose(at(55.0))!!.kind)
        assertEquals(Kind.CEILING, pose(at(62.0))!!.kind)
        // Once on the ceiling, 52° keeps it there; 48° brings it back.
        assertEquals(Kind.CEILING, pose(at(52.0), ceiling)!!.kind)
        assertEquals(Kind.WALL, pose(at(48.0), ceiling)!!.kind)
        // The same for the floor.
        assertEquals(Kind.WALL, pose(at(-55.0))!!.kind)
        assertEquals(Kind.FLOOR, pose(at(-62.0))!!.kind)
        assertEquals(Kind.FLOOR, pose(at(-52.0), floor)!!.kind)
        assertEquals(Kind.WALL, pose(at(-48.0), floor)!!.kind)
    }

    @Test
    fun leaningSidewaysStaysOnTheCeilingOrFloor() {
        val g = PoseClassifier.ONE_G
        // Lens 25° off vertical towards one side: up is mostly +y (-y for the floor), a little x.
        val off = Math.toRadians(25.0)
        for (side in listOf(1.0, -1.0)) {
            assertEquals(Kind.CEILING, pose(doubleArrayOf(side * g * Math.sin(off), g * Math.cos(off), 0.0))!!.kind)
            assertEquals(Kind.FLOOR, pose(doubleArrayOf(side * g * Math.sin(off), -g * Math.cos(off), 0.0))!!.kind)
            // Leaning 25° and also turned on the lens axis (z part): still the ceiling.
            assertEquals(Kind.CEILING, pose(doubleArrayOf(side * g * Math.sin(off) * 0.7, g * Math.cos(off), -g * Math.sin(off) * 0.7))!!.kind)
        }
        // 40° off vertical (elevation 50°) is a high wall projector, not the ceiling.
        assertEquals(Kind.WALL, pose(doubleArrayOf(g * Math.sin(Math.toRadians(40.0)), g * Math.cos(Math.toRadians(40.0)), 0.0))!!.kind)
    }

    @Test
    fun filterNeedsAStablePose() {
        val f = PoseFilter(3_000)
        val (x, y, z) = p1Table.toList()
        assertFalse(f.feed(x, y, z, 0))
        assertTrue(f.feed(x, y, z, 3_000))
        assertEquals(wall, f.pose)
        // A one-second bump towards the ceiling changes nothing.
        f.feed(p3Ceiling[0], p3Ceiling[1], p3Ceiling[2], 4_000)
        f.feed(x, y, z, 5_000)
        assertFalse(f.feed(x, y, z, 9_000))
        assertEquals(wall, f.pose)
        // Pointed at the ceiling for good.
        f.feed(p3Ceiling[0], p3Ceiling[1], p3Ceiling[2], 10_000)
        assertTrue(f.feed(p3Ceiling[0], p3Ceiling[1], p3Ceiling[2], 13_000))
        assertEquals(ceiling, f.pose)
        assertEquals(listOf(250.0, 3011.0, -7568.0), PoseFilter.parse("250,3011,-7568\n")!!.toList())
        assertNull(PoseFilter.parse("zztest"))
    }

    @Test
    fun poseRoundTrip() {
        val p = Pose(Kind.WALL, 270, false)
        assertEquals(p, Pose.decode(p.encode()))
        assertNull(Pose.decode("nonsense"))
    }

    // ---- Resolve -----------------------------------------------------------------------------

    @Test
    fun defaultIsTodaysRoom() {
        val r = Arrange.resolve(Room(), units)
        assertEquals(listOf(0, 1, 2), units.map { r.spot(it)!!.col })
        assertTrue(r.spots.all { it.surface == Surface.FRONT && it.row == 0 && it.rotation == 0 })
        val g = Geometry(r)
        assertEquals(listOf(0, 1, 2), units.map { g.slice(it)!!.index })
        assertTrue(units.all { g.slice(it)!!.count == 3 })
    }

    @Test
    fun pictureWidthFollowsTheProjector() {
        var r = Arrange.resolve(Room(), units)
        r = Arrange.width(r, u2, 240)
        assertEquals(240, r.spot(u2)!!.widthCm)
        val back = Room.decode(r.encode())
        assertEquals(240, back.spot(u2)!!.widthCm)
        assertEquals(0, back.spot(u1)!!.widthCm)
        // It belongs to the unit: moving it keeps the measurement.
        val moved = Arrange.swap(back, u1, u2)
        assertEquals(240, moved.spot(u2)!!.widthCm)
        // Older encodings (six fields) still read; an old build ignores the seventh.
        assertEquals(0, Room.decode("spot $u1 front 0 0 0 -\n").spot(u1)!!.widthCm)
        assertEquals(0, Arrange.width(back, u2, 0).spot(u2)!!.widthCm)
        // The height above the floor rides along, and survives a width change.
        val both = Arrange.width(back, u2, 240, 95)
        assertEquals(95, Room.decode(both.encode()).spot(u2)!!.bottomCm)
        assertEquals(95, Arrange.width(both, u2, 250).spot(u2)!!.bottomCm)
    }

    @Test
    fun ownersRoomNeedsNoMoves() {
        val poses = mapOf(u1 to pose(p1Table)!!, u2 to pose(p2Table)!!, u3 to pose(p3Ceiling)!!)
        val r = Arrange.resolve(Room(), units, poses)
        assertEquals(Surface.FRONT, r.spot(u1)!!.surface)
        assertEquals(Surface.FRONT, r.spot(u2)!!.surface)
        assertEquals(Surface.CEILING, r.spot(u3)!!.surface)
        val g = Geometry(r)
        assertEquals(Geometry.Slice(0, 2, Kind.WALL, 0), g.slice(u1))
        assertEquals(Geometry.Slice(1, 2, Kind.WALL, 0), g.slice(u2))
        assertEquals(Geometry.Slice(0, 1, Kind.CEILING, 0), g.slice(u3))
        // The remote: Up from either wall projector reaches the ceiling, Down comes back.
        assertEquals(u3, g.neighbour(u1, Dir.UP))
        assertEquals(u3, g.neighbour(u2, Dir.UP))
        assertEquals(u2, g.neighbour(u1, Dir.RIGHT))
        assertEquals(u1, g.neighbour(u2, Dir.LEFT))
        assertNull(g.neighbour(u1, Dir.LEFT))
        assertEquals(listOf(u1, u2, u3), g.order)
    }

    @Test
    fun sensorMovesUnpinnedSpotsOnly() {
        val stored = Arrange.resolve(Room(), units) // all on the front wall
        val moved = Arrange.resolve(stored, units, mapOf(u3 to ceiling))
        assertEquals(Surface.CEILING, moved.spot(u3)!!.surface)
        // The user put 3 back on the wall against the sensor: pinned, the sensor can't move it.
        val pinned = Arrange.place(moved, u3, Surface.FRONT, 0, 2, false, ceiling)
        assertTrue(pinned.spot(u3)!!.pinKind)
        assertEquals(Surface.FRONT, Arrange.resolve(pinned, units, mapOf(u3 to ceiling)).spot(u3)!!.surface)
        // Back to automatic.
        val auto = Arrange.unpin(pinned, u3)
        assertEquals(Surface.CEILING, Arrange.resolve(auto, units, mapOf(u3 to ceiling)).spot(u3)!!.surface)
    }

    @Test
    fun sensorTurnsWallPicturesUnlessPinned() {
        val side = Pose(Kind.WALL, 90, false)
        val r = Arrange.resolve(Room(), units, mapOf(u2 to side))
        assertEquals(90, r.spot(u2)!!.rotation)
        // The user says horizontal: pinned against the sensor.
        val pinned = Arrange.rotate(r, u2, 0, side)
        assertTrue(pinned.spot(u2)!!.pinRotation)
        assertEquals(0, Arrange.resolve(pinned, units, mapOf(u2 to side)).spot(u2)!!.rotation)
        // Turning it to what the sensor says is not a pin.
        assertFalse(Arrange.rotate(pinned, u2, 90, side).spot(u2)!!.pinRotation)
        assertEquals(listOf(90, 270, 0), listOf(0, 90, 270).map(Arrange::nextRotation))
    }

    @Test
    fun newMemberJoinsTheEndOfItsSurface() {
        val r = Arrange.resolve(Room(), listOf(u1, u2))
        val u4 = "4444444444444444"
        val r2 = Arrange.resolve(r, listOf(u1, u2, u4), mapOf(u4 to floor))
        assertEquals(Surface.FLOOR, r2.spot(u4)!!.surface)
        // A unit that left keeps nothing in the resolved room.
        assertNull(Arrange.resolve(r, listOf(u1)).spot(u2))
    }

    // ---- Remote moves ------------------------------------------------------------------------

    @Test
    fun arrowsBuildTheOwnersRoomInTwoPresses() {
        val r0 = Arrange.resolve(Room(), units)
        val r1 = Arrange.move(r0, u3, Dir.UP, null) // shares the row → stacked above
        assertEquals(Surface.FRONT, r1.spot(u3)!!.surface)
        assertEquals(0, r1.spot(u3)!!.row)
        assertEquals(1, r1.spot(u1)!!.row)
        val r2 = Arrange.move(r1, u3, Dir.UP, null) // alone at the top → ceiling
        assertEquals(Surface.CEILING, r2.spot(u3)!!.surface)
        assertTrue(r2.spots.filter { it.unitId != u3 }.all { it.row == 0 })
        // And back down.
        assertEquals(Surface.FRONT, Arrange.move(r2, u3, Dir.DOWN, null).spot(u3)!!.surface)
    }

    @Test
    fun arrowsAlongAndAcrossWalls() {
        val r0 = Arrange.resolve(Room(), units)
        val swapped = Arrange.move(r0, u1, Dir.RIGHT, null)
        assertEquals(listOf(u2, u1, u3), Geometry(swapped).order)
        // Past the right end of the front wall: onto the right wall (basement: two walls).
        val r1 = Arrange.move(r0, u3, Dir.RIGHT, null)
        assertEquals(Surface.RIGHT, r1.spot(u3)!!.surface)
        val g = Geometry(r1)
        assertEquals(u3, g.neighbour(u2, Dir.RIGHT))
        assertEquals(Geometry.Slice(2, 3, Kind.WALL, 0), g.slice(u3))
        // Down twice from a shared row: stacked below, then the floor.
        val d1 = Arrange.move(r0, u2, Dir.DOWN, null)
        assertEquals(1, d1.spot(u2)!!.row)
        assertEquals(Surface.FLOOR, Arrange.move(d1, u2, Dir.DOWN, null).spot(u2)!!.surface)
        // Floor Up → back on the front wall.
        val f = Arrange.move(Arrange.move(d1, u2, Dir.DOWN, null), u2, Dir.UP, null)
        assertEquals(Surface.FRONT, f.spot(u2)!!.surface)
    }

    @Test
    fun movingAgainstTheSensorPins() {
        val r0 = Arrange.resolve(Room(), units, mapOf(u3 to wall))
        val up = Arrange.move(Arrange.move(r0, u3, Dir.UP, wall), u3, Dir.UP, wall)
        assertEquals(Surface.CEILING, up.spot(u3)!!.surface)
        assertTrue(up.spot(u3)!!.pinKind)
    }

    // ---- Geometry ----------------------------------------------------------------------------

    @Test
    fun stackedAndVerticalGeometry() {
        var r = Arrange.resolve(Room(), listOf(u1, u2))
        r = Arrange.move(r, u2, Dir.DOWN, null) // 2 below 1
        r = Arrange.rotate(r, u1, 90, null)
        val g = Geometry(r)
        val t1 = g.tiles.first { it.spot.unitId == u1 }
        val t2 = g.tiles.first { it.spot.unitId == u2 }
        assertEquals(Geometry.TH, t1.net.w)
        assertEquals(Geometry.TW, t1.net.h)
        assertTrue(t2.net.y >= t1.net.y + t1.net.h - 1e-9)
        assertEquals(u2, g.neighbour(u1, Dir.DOWN))
        assertEquals(u1, g.neighbour(u2, Dir.UP))
        assertEquals(90, g.slice(u1)!!.rotation)
    }

    @Test
    fun verticalPictureIsANarrowSliceOfTheStrip() {
        // 1 | 2 (vertical) | 3 on the front wall.
        val r = Arrange.rotate(Arrange.resolve(Room(), units), u2, 270, null)
        val g = Geometry(r)
        val k = (9.0 / 16) * (9.0 / 16)
        val s2 = g.slice(u2)!!
        assertTrue(s2.vertical)
        assertEquals(1.0, s2.x0, 1e-9)
        assertEquals(k, s2.span, 1e-9)
        assertEquals(1.0 + k, g.slice(u3)!!.x0, 1e-9)
        assertEquals(2.0 + k, g.slice(u1)!!.total, 1e-9)
    }

    @Test
    fun sixProjectorsAroundTheRoom() {
        val six = (1..6).map { "$it".repeat(16) }
        var r = Arrange.resolve(Room(), six)
        r = Arrange.place(r, six[2], Surface.RIGHT, 0, 0, false, null)
        r = Arrange.place(r, six[3], Surface.BACK, 0, 0, false, null)
        r = Arrange.place(r, six[4], Surface.LEFT, 0, 0, false, null)
        r = Arrange.place(r, six[5], Surface.FLOOR, 0, 0, false, null)
        val g = Geometry(r)
        assertEquals(listOf(six[4], six[0], six[1], six[2], six[3], six[5]), g.order)
        assertEquals(5, g.slice(six[0])!!.count)
        assertEquals(six[5], g.neighbour(six[0], Dir.DOWN))
    }

    @Test
    fun swapTradesPlacesAndPins() {
        val poses = mapOf(u1 to wall, u2 to wall, u3 to ceiling)
        val r = Arrange.resolve(Room(), units, poses)
        val s = Arrange.swap(r, u1, u3, poses)
        assertEquals(Surface.CEILING, s.spot(u1)!!.surface)
        assertEquals(Surface.FRONT, s.spot(u3)!!.surface)
        // Both now sit against their sensors: pinned, so detection doesn't swap them back.
        assertTrue(s.spot(u1)!!.pinKind && s.spot(u3)!!.pinKind)
        assertEquals(Surface.CEILING, Arrange.resolve(s, units, poses).spot(u1)!!.surface)
        // Swapping back clears the pins.
        val back = Arrange.swap(s, u1, u3, poses)
        assertFalse(back.spot(u1)!!.pinKind || back.spot(u3)!!.pinKind)
    }

    @Test
    fun menuFollowsTheRoom() {
        // 3 on the left of 1 on the front wall, 2 on the ceiling.
        val r = Arrange.normalize(Room(listOf(
            Spot(u3, Surface.FRONT, 0, 0), Spot(u1, Surface.FRONT, 0, 1), Spot(u2, Surface.CEILING, 0, 0))))
        val (order, aside) = Geometry(r).menuOrder(mapOf(u1 to 0, u2 to 1, u3 to 2))
        assertEquals(listOf(2, 0, 1), order)
        assertEquals(setOf(1), aside)
        val n = io.github.bogdanr.polyorama.core.remote.RemoteNode(0, io.github.bogdanr.polyorama.core.remote.Layout.of())
        n.order = order
        n.aside = aside
        n.receive(io.github.bogdanr.polyorama.core.remote.Msg.Hello(1, true, n.state), 0L)
        n.receive(io.github.bogdanr.polyorama.core.remote.Msg.Hello(2, true, n.state), 0L)
        // The ceiling unit takes no menu page while wall units are live; the row reads 3, 1.
        assertEquals(listOf(2, 0), n.live(0L))
        assertEquals(listOf(2, 0), io.github.bogdanr.polyorama.core.remote.Walls.sort(listOf(0, 2), order))
        // What the room does as a whole (a film darkens the others) reaches the ceiling too (2026-12-19).
        assertEquals(listOf(2, 0, 1), n.everyLive(0L))
    }

    @Test
    fun onlyTheXyzFileIsEverOpened() {
        assertEquals("/sys/devices/platform/prj343x/xyz_data", PoseSensor.PATH)
        assertFalse("sensor_offset" in PoseSensor.PATH)
        assertEquals("/sys/devices/platform/prj343x/sensor_type", PoseSensor.TYPE_PATH)
        // No app code names the sensor directory itself (outside comments): the one path above
        // is the only way in. The test runs in android/core; the agent's sources are next to it.
        val roots = listOf("src/main", "../agent/src/main").map { java.io.File(it) }.filter { it.isDirectory }
        assertTrue(roots.isNotEmpty())
        val offenders = roots.flatMap { r -> r.walk().filter { it.isFile && it.extension == "kt" && it.name != "Pose.kt" }.toList() }
            .filter { f -> f.readLines().any { l -> val code = l.substringBefore("//").trim(); !code.startsWith("*") && "prj343x" in code } }
        assertEquals(emptyList(), offenders.map { it.path })
    }

    @Test
    fun lsm6dsvBoardReadsLikeTheOthers() {
        // p1 (LSM6DSR) and p2 (LSM6DSV) hung the same way, upside down and ~10° down (2026-11-10).
        val p1 = doubleArrayOf(48.0, -1789.0, 8036.0)
        val p2 = PoseSensor.chipAxes(PoseSensor.LSM6DSV, doubleArrayOf(-7694.0, -40.0, 1350.0))
        assertEquals(Pose(Kind.WALL, 0, true), PoseClassifier.classify(p1[0], p1[1], p1[2]))
        assertEquals(Pose(Kind.WALL, 0, true), PoseClassifier.classify(p2[0], p2[1], p2[2]))
        val e = PoseClassifier.elevation(p2[0], p2[1], p2[2])
        assertTrue(e < -8 && e > -11, "p2 elevation $e")
        // Other chips untouched.
        assertTrue(PoseSensor.chipAxes(3, p1).contentEquals(p1))
        assertTrue(PoseSensor.chipAxes(null, p1).contentEquals(p1))
    }

    @Test
    fun encodeRoundTrip() {
        val r = Arrange.rotate(Arrange.place(Arrange.resolve(Room(rev = 7), units), u3, Surface.CEILING, 0, 0, false, wall), u1, 270, wall)
        assertEquals(r, Room.decode(r.encode()))
        assertEquals(Room(), Room.decode(""))
        assertTrue(Room.validUnit(u1))
        assertFalse(Room.validUnit("xyz"))
    }

    @Test
    fun roomCarriesItsIdAndName() {
        val r = Room(rev = 3, id = "living-room", name = "Living room")
        assertEquals(r, Room.decode(r.encode()))
        // A pre-v3 room text (no id/name) decodes as the default room with no name.
        val old = Room.decode("rev 2\nspot $u1 front 0 0 0 -\n")
        assertEquals("main", old.id)
        assertEquals("", old.name)
        assertEquals(2, old.rev)
        assertTrue(Room.validId("bedroom-2"))
        assertFalse(Room.validId("Bedroom"))
    }
}
