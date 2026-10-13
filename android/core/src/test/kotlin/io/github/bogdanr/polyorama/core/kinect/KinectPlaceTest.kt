package io.github.bogdanr.polyorama.core.kinect

import io.github.bogdanr.polyorama.core.room.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KinectPlaceTest {
    private val room = RoomBox(5.0, 4.0)
    private fun near(e: Double, a: Double) = assertEquals(e, a, 1e-9)

    @Test fun encodeDecode() {
        val k = KinectSpot("0123456789abcdef", Surface.RIGHT, 0.25, -30.0, true)
        assertEquals(k, KinectSpot.decode(k.unitId, k.encode()))
        assertNull(KinectSpot.decode("x", "wall=ceiling&pos=0.5"))
        assertEquals(RoomBox(3.5, 6.0), RoomBox.decode(RoomBox(3.5, 6.0).encode()))
        assertEquals(RoomBox(), RoomBox.decode("w=0.2&d=99"))
    }

    @Test fun wallsGoRoundTheRoom() {
        // Facing each wall from inside, pos 0 is at its left end.
        assertEquals(Floor(0.0, 0.0), KinectGeo.onWall(room, Surface.FRONT, 0.0))
        assertEquals(Floor(5.0, 0.0), KinectGeo.onWall(room, Surface.RIGHT, 0.0))
        assertEquals(Floor(5.0, 4.0), KinectGeo.onWall(room, Surface.BACK, 0.0))
        assertEquals(Floor(0.0, 4.0), KinectGeo.onWall(room, Surface.LEFT, 0.0))
    }

    @Test fun frontWallKinectLooksIntoTheRoom() {
        val k = KinectSpot("u", Surface.FRONT, 0.5)
        // 2 m straight ahead: middle of the room, 2 m from the front wall.
        val p = KinectGeo.toRoom(room, k, 0.0, 2.0)
        near(2.5, p.x); near(2.0, p.y)
        // 1 m to the camera's right: facing into the room from the front wall, that is the left wall's side.
        val r = KinectGeo.toRoom(room, k, 1.0, 2.0)
        near(1.5, r.x); near(2.0, r.y)
        near(1.5, KinectGeo.toRoom(room, k.copy(mirror = true), -1.0, 2.0).x)
    }

    @Test fun yawTurnsRight() {
        val k = KinectSpot("u", Surface.LEFT, 0.5, yawDeg = 90.0)
        // On the left wall looking into the room (+x); turned 90° right it looks at the back wall (+y).
        val f = KinectGeo.facing(k)
        near(0.0, f.x); near(1.0, f.y)
    }

    @Test fun distancesAndZones() {
        val k = KinectSpot("u", Surface.BACK, 0.5)
        val a = KinectGeo.person(room, k, 1, 0.0, 3.4) // 3.4 m ahead of the back wall = 0.6 m from the front
        near(0.6, a.walls[Surface.FRONT]!!)
        assertEquals(Surface.FRONT, a.nearest)
        val b = KinectGeo.person(room, k, 2, 0.0, 2.0)
        assertEquals(mapOf(Surface.FRONT to 1), KinectGeo.nearCounts(listOf(a, b)))
    }

    @Test fun mergeCloseSightings() {
        val m = KinectGeo.merge(listOf(Floor(1.0, 1.0), Floor(1.2, 1.0), Floor(3.0, 3.0)))
        assertEquals(2, m.size)
        near(1.1, m[0].x)
    }

    @Test fun check() {
        assertNull(KinectSpot.check("back", 0.3, -10.0))
        assertEquals("wall=left|front|right|back", KinectSpot.check("floor", null, null))
    }
}
