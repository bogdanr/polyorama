package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomSurfacesTest {
    /**
     * A box room ray-cast into a 160x120 depth grid (mm) for a Kinect [kh] m above the floor, pitched
     * [pitch] deg: ceiling [ch] m above the floor, the wall ahead [wall] m away turned [yaw] deg, side
     * walls at [left] / [right] m (null = none in view), a person-sized box in the room when [person].
     */
    private fun grid(kh: Double, pitch: Double, ch: Double, wall: Double, yaw: Double, left: Double?, right: Double?,
                     person: Boolean = false, noise: Double = 0.0, seed: Int = 1): ShortArray {
        val rnd = Random(seed)
        val g = ShortArray(160 * 120)
        val p = Math.toRadians(pitch); val cp = cos(p); val sp = sin(p)
        val ya = Math.toRadians(yaw)
        // wall ahead: n·x = -wall with n = (sin yaw, 0, -cos yaw) facing the Kinect... written as a point + normal
        val wn = doubleArrayOf(sin(ya), 0.0, -cos(ya))
        for (v in 0 until 120) for (u in 0 until 160) {
            val xc = ((u + 0.5) / 160 - 0.5) * 160 / 145.0
            val yc = -((v + 0.5) / 120 - 0.5) * 120 / 145.0
            // gravity frame direction for depth 1 (as KinectCam.metres)
            val dx = xc; val dy = yc * cp + sp; val dz = -yc * sp + cp
            var t = Double.MAX_VALUE
            fun hit(tt: Double) { if (tt > 0.05 && tt < t) t = tt }
            if (dy < 0) hit(-kh / dy)                         // floor y = -kh
            if (dy > 0) hit((ch - kh) / dy)                   // ceiling
            val den = wn[0] * dx + wn[2] * dz                 // wall: wn·x = -wall
            if (den < 0) hit(-wall / den)
            if (left != null && dx < 0) hit(-left / dx)
            if (right != null && dx > 0) hit(right / dx)
            if (person) {
                val tp = 2.0 / dz
                val px = dx * tp; val py = dy * tp
                if (px in -0.25..0.25 && py in -kh..(1.75 - kh)) hit(tp)
            }
            if (t == Double.MAX_VALUE || t > 8.0) continue
            val e = if (noise > 0) (rnd.nextDouble() - 0.5) * 2 * noise * t * t else 0.0
            g[v * 160 + u] = ((t + e) * 1000).toInt().toShort()
        }
        return g
    }

    @Test fun findsFloorWallAndSides() {
        val r = RoomSurfaces.fit(grid(1.0, -10.0, 2.6, 3.4, 2.0, 1.1, 1.25, noise = 0.003), -10f)
        val floor = assertNotNull(r.of(RoomSurfaces.Kind.FLOOR))
        assertEquals(1.0, floor.dist, 0.02)
        val wall = assertNotNull(r.of(RoomSurfaces.Kind.WALL))
        assertEquals(2.0, wall.yawDeg, 0.3)
        assertEquals(3.4, wall.dist, 0.03)
        assertEquals(1.0, r.kinectHeight, 0.02)
        assertEquals(1.1, assertNotNull(r.of(RoomSurfaces.Kind.LEFT)).dist, 0.03)
        assertEquals(1.25, assertNotNull(r.of(RoomSurfaces.Kind.RIGHT)).dist, 0.03)
    }

    @Test fun ceilingWhenLookingUp() {
        val r = RoomSurfaces.fit(grid(1.0, 18.0, 2.5, 3.0, 0.0, null, null, noise = 0.003), 18f)
        assertEquals(1.5, assertNotNull(r.of(RoomSurfaces.Kind.CEILING)).dist, 0.03)
        assertNull(r.of(RoomSurfaces.Kind.LEFT))
    }

    @Test fun aPersonDoesNotMoveTheWall() {
        val empty = assertNotNull(RoomSurfaces.Fingerprint.of(grid(1.0, -8.0, 2.6, 3.4, 1.0, null, null, noise = 0.003), -8f))
        val busy = assertNotNull(RoomSurfaces.Fingerprint.of(grid(1.0, -8.0, 2.6, 3.4, 1.0, null, null, person = true, noise = 0.003, seed = 2), -8f))
        assertTrue(!empty.moved(busy).moved, "person: ${empty.moved(busy).deg} deg ${empty.moved(busy).dm} m")
    }

    /** A move counts from 2° (owner 2026-11-06): 1° is noise, 2.5° is a moved Kinect. */
    @Test fun fingerprintSeesAKinectTurnedPastTwoDegrees() {
        val a = assertNotNull(RoomSurfaces.Fingerprint.of(grid(1.0, -8.0, 2.6, 3.4, 1.0, null, null, noise = 0.003), -8f))
        val same = assertNotNull(RoomSurfaces.Fingerprint.of(grid(1.0, -8.0, 2.6, 3.4, 1.0, null, null, noise = 0.003, seed = 5), -8f))
        val nudged = assertNotNull(RoomSurfaces.Fingerprint.of(grid(1.0, -8.0, 2.6, 3.4, 2.0, null, null, noise = 0.003, seed = 6), -8f))
        val turned = assertNotNull(RoomSurfaces.Fingerprint.of(grid(1.0, -8.0, 2.6, 3.4, 3.5, null, null, noise = 0.003, seed = 7), -8f))
        assertTrue(!a.moved(same).moved, "noise only: ${a.moved(same).deg}")
        assertTrue(!a.moved(nudged).moved, "1 deg is not a move: ${a.moved(nudged).deg}")
        assertTrue(a.moved(turned).moved, "turned: ${a.moved(turned).deg}")
        val back = assertNotNull(RoomSurfaces.Fingerprint.decode(a.encode()))
        assertEquals(a.yawDeg, back.yawDeg, 0.01)
        assertEquals(a.dist, back.dist, 0.001)
    }

    @Test fun fingerprintIgnoresTheAccelerometersWander() {
        // the same room levelled with a pitch 0.4 deg off: the wall tilts in the level frame, not in the camera's
        val g = grid(1.0, -8.0, 2.6, 3.4, 1.0, null, null, noise = 0.003)
        val a = assertNotNull(RoomSurfaces.Fingerprint.of(g, -8f))
        val b = assertNotNull(RoomSurfaces.Fingerprint.of(g, -7.6f))
        assertTrue(!a.moved(b).moved, "wander: ${a.moved(b).deg}")
    }

    @Test fun centralWallIsRepeatableOnABowedWall() {
        // a wall bowed 3 cm at its edges (the Kinect v1's depth over a big flat wall), different noise each time
        fun bowed(seed: Int): ShortArray {
            val g = grid(0.9, 5.6, 2.8, 3.45, -5.0, null, null, noise = 0.004, seed = seed)
            for (v in 0 until 120) for (u in 0 until 160) {
                val i = v * 160 + u
                if (g[i].toInt() == 0) continue
                val r2 = ((u - 80) / 80.0).let { it * it } + ((v - 60) / 60.0).let { it * it }
                g[i] = (g[i] + (30 * r2).toInt()).toShort()
            }
            return g
        }
        val ps = (1..6).map { assertNotNull(RoomSurfaces.Fingerprint.of(bowed(it), 5.6f)) }
        for (p in ps) {
            assertTrue(!ps[0].moved(p).moved, "noise: ${ps[0].moved(p).deg} deg ${ps[0].moved(p).dm} m")
            assertEquals(-5.0, p.yawDeg, 0.6)
        }
    }
}
