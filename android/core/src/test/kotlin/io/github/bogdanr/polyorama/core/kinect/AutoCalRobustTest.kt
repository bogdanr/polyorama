package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoCalRobustTest {
    /** A real projector (same as ProjCalTest's): lens at lx, ly, lz in Kinect level metres, turned yaw, tilted pitch. */
    class Projector(val lx: Double, val ly: Double, val lz: Double, val yaw: Double, val pitch: Double,
                    val fx: Double, val fy: Double, val cx: Double, val cy: Double) {
        private val cyw = kotlin.math.cos(yaw); private val syw = kotlin.math.sin(yaw)
        private val cp = kotlin.math.cos(pitch); private val sp = kotlin.math.sin(pitch)
        private fun toCam(x: Double, y: Double, z: Double): DoubleArray {
            val x1 = cyw * x - syw * z; val z1 = syw * x + cyw * z
            return doubleArrayOf(x1, cp * y + sp * z1, -sp * y + cp * z1)
        }
        private fun toWorld(x: Double, y: Double, z: Double): DoubleArray {
            val y1 = cp * y - sp * z; val z1 = sp * y + cp * z
            return doubleArrayOf(cyw * x + syw * z1, y1, -syw * x + cyw * z1)
        }
        fun picture(x: Double, y: Double, z: Double): DoubleArray {
            val v = toCam(x - lx, y - ly, z - lz)
            return doubleArrayOf(cx + fx * v[0] / v[2], cy - fy * v[1] / v[2])
        }
        fun hand(nx: Double, ny: Double, z: Double): DoubleArray {
            val dir = toWorld((nx - cx) / fx, -(ny - cy) / fy, 1.0)
            val t = (z - lz) / dir[2]
            return doubleArrayOf(lx + t * dir[0], ly + t * dir[1], z)
        }
    }

    private val setups = listOf(
        "p1 lens in front" to Projector(0.07, 0.12, 0.64, 0.12, 0.08, 2.83 / 3.58, 2.83 / 2.04 * 0.95, 0.5, 0.5),
        "low behind" to Projector(0.15, -0.05, -0.1, 0.035, 0.0, 3.7 / 2.4, 3.7 / 1.35, 0.5, 0.92),
        "ceiling" to Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
    )

    private fun scan(pj: Projector, wallZ: Double, personZ: Double?, personW: Double, strays: Int, seed: Int): List<CalSample> {
        val rnd = Random(seed); val out = ArrayList<CalSample>()
        fun e() = (rnd.nextDouble() - 0.5) * 0.02
        for (j in 0 until 32) for (i in 0 until 64) {
            val nx = (i + 0.5) / 64; val ny = (j + 0.5) / 32
            val on = personZ != null && abs(nx - 0.5) < personW / 2 && ny > 0.2
            val z = if (on) personZ!! else wallZ
            val h = pj.hand(nx, ny, z)
            out += CalSample(nx, ny, h[0] + e(), h[1] + e(), z + e())
        }
        // right direction, wrong depth (a depth edge, a hand reaching out, IR noise near the Kinect)
        repeat(strays) { val k = rnd.nextInt(out.size); val p = out[k]; val z = 0.6 + rnd.nextDouble() * 0.5
            out[k] = CalSample(p.nx, p.ny, p.x * z / p.z, p.y * z / p.z, z) }
        return out
    }

    @Test fun aFewWrongDepthsNearTheKinectDontSinkTheFit() {
        // KC3 2026-12-09: one cell with the right direction and a depth next to the Kinect (a depth edge,
        // IR noise) was behind the lens of every model when the lens sits in front of the Kinect: "no fit
        // (points in a line?)" however well the person stood.
        for ((name, pj) in setups) for (strays in listOf(1, 3, 10)) for (w in listOf(0.2, 0.06, 0.03)) {
            val ss = scan(pj, 3.6, 2.6, w, strays, 5)
            val r = AutoCalFit.fit(ss, 64, 32)
            val c = assertNotNull(r.cal, "$name strays=$strays w=$w: ${r.error}")
            assertTrue(worst(c, pj, listOf(2.6, 3.6)) < 0.015, "$name strays=$strays w=$w: ${worst(c, pj, listOf(2.6, 3.6))}")
        }
    }

    private fun worst(c: ProjCal, pj: Projector, zs: List<Double>): Double {
        var e = 0.0
        for (z in zs) for (i in 0..8) for (j in 0..8) {
            val h = pj.hand(0.1 + i * 0.1, 0.1 + j * 0.1, z)
            val q = c.toPicture(h[0].toFloat(), h[1].toFloat(), z.toFloat()) ?: return 1.0
            val t = pj.picture(h[0], h[1], z)
            e = maxOf(e, abs(q[0] - t[0]), abs(q[1] - t[1]))
        }
        return e
    }

    private val beside = listOf("beside 30cm" to Projector(0.3, 0.0, 0.0, 0.0, 0.0, 3.7 / 2.4, 3.7 / 1.35, 0.5, 0.9),
        "beside 10cm above" to Projector(0.0, 0.1, 0.05, 0.0, 0.0, 3.7 / 2.4, 3.7 / 1.35, 0.5, 0.9))

    @Test fun theWallAloneGivesAPartialCalibration() {
        // nobody in front: right on the wall, a guess (lens by the Kinect) a metre in front of it
        for ((name, pj) in setups + beside) {
            val r = AutoCalFit.partial(scan(pj, 3.6, null, 0.0, 3, 5), 64, 32)
            val c = assertNotNull(r.cal, "$name: ${r.error}")
            assertTrue(c.partial, name)
            assertTrue(worst(c, pj, listOf(3.6)) < 0.003, "$name wall: ${worst(c, pj, listOf(3.6))}")
            assertTrue(worst(c, pj, listOf(2.6)) < 0.08, "$name person: ${worst(c, pj, listOf(2.6))}")
            assertTrue(ProjCal.decode(c.encode())!!.partial)
        }
    }

    @Test fun aFewPointsOnADarkCoatImproveThePartial() {
        // a child or dark clothes: a strip of ~50 lit cells (face, hands) instead of a body
        for ((name, pj) in (setups + beside).drop(1)) {
            val wallOnly = assertNotNull(AutoCalFit.partial(scan(pj, 3.6, null, 0.0, 0, 5), 64, 32).cal)
            val c = assertNotNull(AutoCalFit.partial(scan(pj, 3.6, 2.6, 0.03, 0, 5), 64, 32).cal, name)
            val before = worst(wallOnly, pj, listOf(2.6)); val after = worst(c, pj, listOf(2.6))
            assertTrue(after < 0.01 && after < before / 2, "$name: wall only $before, with the strip $after")
        }
    }

    @Test fun partialRefusesPointsThatAreNotAPicture() {
        val rnd = Random(4)
        val junk = List(300) { CalSample(rnd.nextDouble(), rnd.nextDouble(), rnd.nextDouble() * 3 - 1.5, rnd.nextDouble() * 2 - 1, 2 + rnd.nextDouble()) }
        assertNull(AutoCalFit.partial(junk).cal)
    }
}
