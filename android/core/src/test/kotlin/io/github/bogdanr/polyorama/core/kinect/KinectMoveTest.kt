package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A moved Kinect found from its wall and a dot check, on p1's real calibration (2026-11-06). */
class KinectMoveTest {
    private val old = ProjCal.decode("v=1&s=-1&d=-0.053764&fx=1.000891&fy=-1.555092&ax=0.168333&ay=-0.045246&cx=1.013133&cy=-0.624721&rms=0.002636&e=-0.023827&g=0.019584&hx=-0.492166&hy=0.706831&ox=-0.005698&ow=0.001444&n=575&p=-21.743&wall=2.10,-21.16,3.691")!!
    private val wall = KinectMove.Wall.of(RoomSurfaces.Fingerprint.decode(old.wall)!!, old.pitch)

    /** The point on a plane parallel to the wall, [off] m in front of it, that the projector draws at picture ([u], [v]). */
    private fun onWall(u: Double, v: Double, off: Double = 0.0): DoubleArray {
        val n = wall.n; val d = wall.dist - off
        fun p(x: Double, y: Double) = doubleArrayOf(x, y, -(d + n[0] * x + n[1] * y) / n[2])
        var x = 0.0; var y = 0.0
        repeat(40) {
            val q = old.toPicture(p(x, y)[0].toFloat(), p(x, y)[1].toFloat(), p(x, y)[2].toFloat())!!
            val h = 1e-4
            val qx = old.toPicture(p(x + h, y)[0].toFloat(), p(x + h, y)[1].toFloat(), p(x + h, y)[2].toFloat())!!
            val qy = old.toPicture(p(x, y + h)[0].toFloat(), p(x, y + h)[1].toFloat(), p(x, y + h)[2].toFloat())!!
            val a = (qx[0] - q[0]) / h; val b = (qy[0] - q[0]) / h; val c = (qx[1] - q[1]) / h; val e = (qy[1] - q[1]) / h
            val ru = u - q[0]; val rv = v - q[1]; val det = a * e - b * c
            x += (e * ru - b * rv) / det; y += (-c * ru + a * rv) / det
        }
        return p(x, y)
    }

    /** The Kinect turned [deg] and shifted: a point it saw at [p] (calibration frame) it sees here now. */
    private fun seenNow(p: DoubleArray, deg: Double, t: DoubleArray): DoubleArray {
        val c = cos(Math.toRadians(-deg)); val s = sin(Math.toRadians(-deg))
        val x = p[0] - t[0]; val y = p[1] - t[1]; val z = p[2] - t[2]
        return doubleArrayOf(c * x + s * z, y, -s * x + c * z)
    }

    @Test
    fun aTurnedAndShiftedKinectIsFoundAndPeopleLineUpAgain() {
        val deg = 3.0; val t = doubleArrayOf(0.12, -0.05, 0.08)
        val rnd = Random(3)
        val dots = AutoCalFit.QUICK_DOTS
        val spots = dots.map { d -> seenNow(onWall(d[0], d[1]), deg, t).map { (it + (rnd.nextDouble() - 0.5) * 0.01).toFloat() }.toFloatArray() }
        // The wall as the moved Kinect sees it.
        val c = cos(Math.toRadians(-deg)); val s = sin(Math.toRadians(-deg)); val n = wall.n
        val nNew = doubleArrayOf(c * n[0] + s * n[2], n[1], -s * n[0] + c * n[2])
        val pNew = seenNow(onWall(0.5, 0.5), deg, t)
        val wallNow = KinectMove.Wall(nNew, -(nNew[0] * pNew[0] + nNew[1] * pNew[1] + nNew[2] * pNew[2]))
        val start = KinectMove.fromWalls(wall, wallNow)
        assertEquals(deg, start[0], 0.05)
        val r = assertNotNull(KinectMove.refine(old, start, old.pitch, dots, spots, wall))
        assertTrue(r.before > 0.01, "the move shows on the wall: ${r.before}")
        assertTrue(r.after < 0.004, "dots after ${r.after}")
        // Someone 1.5 m in front of the wall: drawn where the old calibration drew them before the move.
        for ((u, v) in listOf(0.3 to 0.4, 0.5 to 0.5, 0.7 to 0.6)) {
            val p = onWall(u, v, off = 1.5)
            val want = old.toPicture(p[0].toFloat(), p[1].toFloat(), p[2].toFloat())!!
            val q = seenNow(p, deg, t)
            val got = r.cal.toPicture(q[0].toFloat(), q[1].toFloat(), q[2].toFloat())!!
            assertTrue(hypot((got[0] - want[0]).toDouble(), (got[1] - want[1]).toDouble()) < 0.006, "person at $u,$v: ${got.toList()} vs ${want.toList()}")
        }
        // It survives a save.
        val back = assertNotNull(ProjCal.decode(r.cal.encode()))
        assertEquals(r.cal.myDeg, back.myDeg, 1e-4)
    }
}
