package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjCalTest {
    /** Hand-style test points: the four corners, one round per distance. */
    private val CORNERS = listOf(floatArrayOf(0.15f, 0.2f), floatArrayOf(0.85f, 0.2f), floatArrayOf(0.85f, 0.8f), floatArrayOf(0.15f, 0.8f))
    private val TARGETS = CORNERS + CORNERS.reversed()

    /**
     * A Kinect on the wall looking into the room (s = +1), the projector 3.5 m in front of it, a 2.4 x
     * 1.35 m picture, mirrored image (fx < 0), picture y down (fy < 0), lens 0.3 m to the side and 0.6 m
     * below the Kinect, picture centre off-axis (HY300 lens offset).
     */
    private val truth = ProjCal(1, 3.5, -3.5 / 2.4, -3.5 / 1.35, 0.3, -0.6, 0.5, 0.85)

    /** The hand that puts target ([nx], [ny]) on the palm at Kinect depth [z]. */
    private fun handFor(c: ProjCal, nx: Float, ny: Float, z: Float): FloatArray {
        val q = c.den(0f, 0f, z)
        return floatArrayOf((c.ax + (nx - c.cx) * q / c.fx).toFloat(), (c.ay + (ny - c.cy) * q / c.fy).toFloat(), z)
    }

    private fun samples(c: ProjCal, zs: List<Float>, noise: Float, rnd: Random = Random(3)): List<CalSample> =
        zs.flatMap { z ->
            CORNERS.map { t ->
                val h = handFor(c, t[0], t[1], z + (rnd.nextFloat() - 0.5f) * 0.3f)
                CalSample(t[0].toDouble(), t[1].toDouble(),
                    h[0] + (rnd.nextDouble() - 0.5) * 2 * noise, h[1] + (rnd.nextDouble() - 0.5) * 2 * noise,
                    h[2] + (rnd.nextDouble() - 0.5) * 2 * noise)
            }
        }

    private fun err(a: ProjCal, b: ProjCal, x: Float, y: Float, z: Float): Float {
        val p = a.toPicture(x, y, z)!!; val q = b.toPicture(x, y, z)!!
        return maxOf(abs(p[0] - q[0]), abs(p[1] - q[1]))
    }

    /** Worst picture error of [c] against [t] over the whole picture (edges included) at depths [zs]. */
    private fun worst(c: ProjCal, t: ProjCal, zs: List<Float>): Float {
        var e = 0f
        for (z in zs) for (i in 0..8) for (j in 0..8) {
            val h = handFor(t, 0.1f + i * 0.1f, 0.1f + j * 0.1f, z)
            e = maxOf(e, err(c, t, h[0], h[1], z))
        }
        return e
    }

    @Test fun exactPointsGiveTheModelBack() {
        val r = ProjCalFit.fit(samples(truth, listOf(1.3f, 2.4f), 0f))
        val c = assertNotNull(r.cal, r.error)
        assertEquals(1, c.s)
        assertEquals(truth.d, c.d, 1e-3)
        assertEquals(truth.ax, c.ax, 1e-3)
        assertTrue(c.rms < 1e-4)
    }

    @Test fun noisyHandsStillAlignOffCentreAndAtOtherDistances() {
        // hands within ±2 cm (the hand blob's own wobble), two rounds 1.2 m and 2.0 m from the Kinect
        val r = ProjCalFit.fit(samples(truth, listOf(1.2f, 2.0f), 0.02f))
        val c = assertNotNull(r.cal, r.error)
        assertEquals(1, c.s)
        // anywhere on the picture, 1.0 .. 2.4 m from the Kinect (beyond the calibrated range too):
        // worst point within 6 % of the picture with the 8 quick dots
        val e = worst(c, truth, listOf(1.0f, 1.6f, 2.4f))
        assertTrue(e < 0.06f, "err=$e")
        // the old fixed mirror is far off at the edges (here as a fit of one distance only)
        val flat = assertNotNull(ProjCalFit.flat(samples(truth, listOf(1.2f), 0f)))
        assertTrue(worst(flat, truth, listOf(2.4f)) > 0.1f)
    }

    @Test fun kinectNextToTheProjectorIsFoundToo() {
        val t = truth.copy(s = -1, d = 0.4)
        val r = ProjCalFit.fit(samples(t, listOf(1.5f, 2.4f), 0.02f))
        val c = assertNotNull(r.cal, r.error)
        assertEquals(-1, c.s)
        val e = worst(c, t, listOf(1.5f, 2.6f))
        assertTrue(e < 0.03f, "err=$e")
    }

    @Test fun oneDistanceOnlyIsRefused() {
        // a flat fit is right at that distance only (the head drifts off it): never saved
        val r = ProjCalFit.fit(TARGETS.map { t ->
            val h = handFor(truth, t[0], t[1], 1.6f)
            CalSample(t[0].toDouble(), t[1].toDouble(), h[0].toDouble(), h[1].toDouble(), 1.6)
        })
        assertNull(r.cal)
        assertTrue(r.error!!.contains("same distance"))
    }

    /**
     * A real projector, not our model: lens at [lx], [ly], [lz] (Kinect level metres), looking along the
     * Kinect's +z (both behind the person, facing the wall), turned [yaw] and tilted down [pitch] (rad,
     * no keystone), fx / fy picture per unit of tan, picture centre [cx], [cy] (y down).
     */
    private class Projector(val lx: Double, val ly: Double, val lz: Double, val yaw: Double, val pitch: Double,
                            val fx: Double, val fy: Double, val cx: Double, val cy: Double) {
        private val cyw = kotlin.math.cos(yaw); private val syw = kotlin.math.sin(yaw)
        private val cp = kotlin.math.cos(pitch); private val sp = kotlin.math.sin(pitch)
        /** World -> projector frame (x right, y up, z forward): yaw about y, then pitch down about x. */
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
        /** The point on the ray through picture ([nx], [ny]) at Kinect depth [z]. */
        fun hand(nx: Double, ny: Double, z: Double): DoubleArray {
            val dir = toWorld((nx - cx) / fx, -(ny - cy) / fy, 1.0)
            val t = (z - lz) / dir[2]
            return doubleArrayOf(lx + t * dir[0], ly + t * dir[1], z)
        }
    }

    /** The default walk-through, round r with the hand at Kinect depth [zs][r] (+-7 cm). */
    private fun walk(pj: Projector, zs: List<Double>, noise: Double, rnd: Random = Random(11)): List<CalSample> =
        TARGETS.mapIndexed { i, t ->
            val z = zs[i / CORNERS.size] + (rnd.nextDouble() - 0.5) * 0.15
            val h = pj.hand(t[0].toDouble(), t[1].toDouble(), z)
            fun n() = (rnd.nextDouble() - 0.5) * 2 * noise
            CalSample(t[0].toDouble(), t[1].toDouble(), h[0] + n(), h[1] + n(), h[2] + n())
        }

    /** Worst picture error over the picture at Kinect depths [zs] (where a body can be). */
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

    @Test fun kinectAndProjectorLowBehindThePerson() {
        // Today on p1: both 0.9 m up, wall 3.6 m in front of the Kinect, lens a bit beside it, the
        // picture above the lens axis (HY300 offset), Kinect turned 2 degrees. Rounds: hand 0.5 and 1.3 m
        // from the wall, hands within +-2.5 cm.
        val pj = Projector(0.15, -0.05, -0.1, 0.035, 0.0, 3.7 / 2.4, 3.7 / 1.35, 0.5, 0.92)
        val r = ProjCalFit.fit(walk(pj, listOf(3.1, 2.3), 0.025))
        val c = assertNotNull(r.cal, r.error)
        assertEquals(-1, c.s)
        val e = worst(c, pj, listOf(2.0, 2.6, 3.0, 3.5))
        assertTrue(e < 0.045, "err=$e")
    }

    @Test fun ceilingProjectorTiltedDownWithoutKeystone() {
        // Later: both hanging at 2.2 m, the projector tilted 12 degrees down (no keystone), the Kinect
        // a little lower and beside it. The level metres already undo the Kinect's own tilt.
        val pj = Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5)
        val ss = walk(pj, listOf(3.1, 2.3), 0.025)
        val c = assertNotNull(ProjCalFit.fit(ss).cal)
        val e = worst(c, pj, listOf(2.0, 2.6, 3.0, 3.5))
        assertTrue(e < 0.045, "err=$e")
        // with exact hands the tilt terms model it closely (the weak prior costs well under 1 %)
        val exact = assertNotNull(ProjCalFit.fit(walk(pj, listOf(3.1, 2.3), 0.0)).cal)
        assertTrue(abs(exact.g) > 0.05, "pitch found: g=${exact.g}")
        val e0 = worst(exact, pj, listOf(2.0, 2.6, 3.0, 3.5))
        assertTrue(e0 < 0.008, "exact err=$e0")
    }

    @Test fun inconsistentHandsAreRefused() {
        val rnd = Random(5)
        val junk = List(12) { CalSample(rnd.nextDouble(), rnd.nextDouble(), rnd.nextDouble(), rnd.nextDouble(), 1.0 + rnd.nextDouble() * 2) }
        val r = ProjCalFit.fit(junk)
        assertNull(r.cal)
        assertNotNull(r.error)
    }

    @Test fun encodeRoundTrip() {
        val c = truth.copy(rms = 0.0123, n = 12)
        val d = assertNotNull(ProjCal.decode(c.encode()))
        assertEquals(c.s, d.s)
        assertEquals(c.fx, d.fx, 1e-5)
        assertEquals(c.cy, d.cy, 1e-5)
        assertEquals(12, d.n)
        assertEquals(0.0, d.ox)
        val b = assertNotNull(ProjCal.decode(c.copy(ox = -0.0125, ow = 0.004).encode()))
        assertEquals(-0.0125, b.ox, 1e-6)
        assertEquals(0.004, b.ow, 1e-6)
        val w = assertNotNull(ProjCal.decode(c.copy(wall = "1.25,-0.40,3.412", kd = "5f1a2b").encode()))
        assertEquals("1.25,-0.40,3.412", w.wall)
        assertEquals("5f1a2b", w.kd)
        assertEquals("", assertNotNull(ProjCal.decode(c.copy(kd = "a&b=c").encode())).kd) // never breaks the record
        assertNull(ProjCal.decode("v=2&s=1"))
        assertNull(ProjCal.decode(""))
    }

    @Test fun cameraMetresMatchTheProbe() {
        // centre of the image, level: straight ahead
        val a = KinectCam.metres(0.5f, 0.5f, 2f, 0f)
        assertEquals(0f, a[0], 1e-5f); assertEquals(0f, a[1], 1e-5f); assertEquals(2f, a[2], 1e-5f)
        // pitched down 20 degrees: the centre ray goes down and the floor distance shrinks
        val b = KinectCam.metres(0.5f, 0.5f, 2f, -20f)
        assertTrue(b[1] < -0.6f && b[2] < 1.9f)
        // the right image edge at 2 m is ~1.1 m to the side (57 degrees)
        assertEquals(1.1f, KinectCam.metres(1f, 0.5f, 2f, 0f)[0], 0.02f)
    }

    /** Kinect image point (u, v, 0..1) + depth of level Kinect metres (pitch 0), as kcal.c reports them. */
    private fun uvd(x: Double, y: Double, z: Double) = floatArrayOf((x * 145 / (160 * z) + 0.5).toFloat(), (0.5 - y * 145 / (120 * z)).toFloat(), z.toFloat())

    @Test fun structuredLightWallAndPersonWithOutliers() {
        // The ceiling setup: projector tilted 12 degrees down, no keystone. Wall at 3.6 m, a person
        // (0.5 m wide) at 2.6 m in the middle. 64 x 32 cells, depth noise +-1 cm, 4 % misdecoded cells.
        val pj = Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5)
        val rnd = Random(5)
        val rec = ArrayList<Float>()
        var n = 0
        for (j in 0 until 32) for (i in 0 until 64) {
            val nx = (i + 0.5) / 64; val ny = (j + 0.5) / 32
            val onPerson = abs(nx - 0.5) < 0.12
            val z = if (onPerson) 2.6 else 3.6
            val h = pj.hand(nx, ny, z)
            fun e() = (rnd.nextDouble() - 0.5) * 0.02
            val p = uvd(h[0] + e(), h[1] + e(), h[2] + e())
            val bad = rnd.nextDouble() < 0.04
            rec.addAll(listOf(if (bad) rnd.nextFloat() else nx.toFloat(), if (bad) rnd.nextFloat() else ny.toFloat(), p[0], p[1], p[2], 20f))
            n++
        }
        val ss = AutoCalFit.samples(rec.toFloatArray(), n, 6, 0f)
        assertEquals(n, ss.size)
        val r = AutoCalFit.fit(ss, 64, 32)
        val c = assertNotNull(r.cal, r.error)
        val e = worst(c, pj, listOf(2.0, 2.6, 3.0, 3.5))
        assertTrue(e < 0.012, "err=$e")
        assertTrue(AutoCalFit.errorM(c, AutoCalFit.trim(c, ss)) < 0.02)
    }

    @Test fun aSmallPersonNextToTwoWallScansStillFits() {
        // p1 2026-10-29: the wall scanned twice (~3000 cells) and 49 cells on the person 1.2 m in front
        // of it; the 2nd percentile of the depths was still on the wall, so the person was refused.
        val pj = Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5)
        val rnd = Random(9)
        val rec = ArrayList<Float>()
        var n = 0
        for (scan in 0 until 2) for (j in 0 until 32) for (i in 0 until 48) {
            val nx = (i + 0.5) / 48; val ny = (j + 0.5) / 32
            val onPerson = scan == 1 && abs(nx - 0.47) < 0.02 && ny in 0.25..0.95
            val z = if (onPerson) 2.4 else 3.6
            val h = pj.hand(nx, ny, z)
            fun e() = (rnd.nextDouble() - 0.5) * 0.02
            val p = uvd(h[0] + e(), h[1] + e(), h[2] + e())
            rec.addAll(listOf(nx.toFloat(), ny.toFloat(), p[0], p[1], p[2], 20f))
            n++
        }
        val ss = AutoCalFit.samples(rec.toFloatArray(), n, 6, 0f)
        val near = ss.count { it.z < 3.0 }
        assertTrue(near in 25..ss.size * 2 / 100, "near=$near of ${ss.size}")
        val r = AutoCalFit.fit(ss, 48, 32)
        val c = assertNotNull(r.cal, r.error)
        val e = worst(c, pj, listOf(2.4, 3.0, 3.6))
        assertTrue(e < 0.015, "err=$e")
    }

    @Test fun aTurnedProjectorWithFewPersonPointsFitsFromTheSavedCalibration() {
        // p1 2026-10-29: lens ~0.6 m in front of the Kinect and turned, the wall turned 4.5 deg to the
        // Kinect, 40 cells on the person 1.2 m in front of it next to two wall scans
        val pj = Projector(0.07, 0.12, 0.64, 0.12, 0.08, 2.83 / 3.58, 2.83 / 2.04 * 0.95, 0.5, 0.5)
        val tw = kotlin.math.tan(Math.toRadians(4.5))
        fun onWall(nx: Double, ny: Double): DoubleArray {
            var z = 3.55
            repeat(5) { z = 3.55 + tw * pj.hand(nx, ny, z)[0] }
            return pj.hand(nx, ny, z)
        }
        val rnd = Random(11)
        fun e() = (rnd.nextDouble() - 0.5) * 0.02
        fun sample(nx: Double, ny: Double, h: DoubleArray) = CalSample(nx, ny, h[0] + e(), h[1] + e(), h[2] + e())
        val wall = ArrayList<CalSample>(); val person = ArrayList<CalSample>()
        for (scan in 0 until 2) for (j in 0 until 32) for (i in 0 until 48) {
            val nx = (i + 0.5) / 48; val ny = (j + 0.5) / 32
            if (scan == 1 && abs(nx - 0.45) < 0.03 && ny in 0.3..0.85) {
                if (person.size < 40) person += sample(nx, ny, pj.hand(nx, ny, 2.38))
            } else wall += sample(nx, ny, onWall(nx, ny))
        }
        // the saved calibration: a good fit from a richer day, then the picture moved 2 % and the throw 5 %
        val rich = wall + (0 until 300).map { k -> val nx = 0.3 + 0.4 * (k % 20) / 20; val ny = 0.2 + 0.7 * (k / 20) / 15.0
            sample(nx, ny, pj.hand(nx, ny, 2.2 + 0.4 * (k % 3))) }
        val good = assertNotNull(AutoCalFit.fit(rich, 48, 32).cal)
        val seed = good.copy(cx = good.cx + 0.02, d = good.d * 1.05)
        val r = AutoCalFit.fit(wall + person, 48, 32, seed)
        val c = assertNotNull(r.cal, r.error)
        val err = worst(c, pj, listOf(2.38, 3.0))
        assertTrue(err < 0.015, "err=$err (seed ${worst(seed, pj, listOf(2.38, 3.0))}, ${r.note})")
    }

    @Test fun structuredLightWallOnlyIsRefused() {
        val pj = Projector(0.15, -0.05, -0.1, 0.035, 0.0, 3.7 / 2.4, 3.7 / 1.35, 0.5, 0.92)
        val ss = (0 until 400).map { k ->
            val nx = (k % 20 + 0.5) / 20; val ny = (k / 20 + 0.5) / 20
            val h = pj.hand(nx, ny, 3.6)
            CalSample(nx, ny, h[0], h[1], h[2])
        }
        val r = AutoCalFit.fit(ss)
        assertNull(r.cal)
        assertTrue(r.error!!.contains("same distance"), r.error)
    }

    /** A structured-light scan: 64 x 32 cells on the wall at 3.6 m (and a person at 2.6 m), +-1 cm. */
    private fun scan(pj: Projector, person: Boolean, seed: Int): List<CalSample> {
        val rnd = Random(seed); val out = ArrayList<CalSample>()
        for (j in 0 until 32) for (i in 0 until 64) {
            val nx = (i + 0.5) / 64; val ny = (j + 0.5) / 32
            val z = if (person && abs(nx - 0.5) < 0.12) 2.6 else 3.6
            val h = pj.hand(nx, ny, z)
            fun e() = (rnd.nextDouble() - 0.5) * 0.02
            out += CalSample(nx, ny, h[0] + e(), h[1] + e(), z + e())
        }
        return out
    }

    private val ceilingPj = Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5)
    private val moved = listOf(
        "kinect turned 3 deg" to Projector(0.12 * kotlin.math.cos(0.05) + 0.15 * kotlin.math.sin(0.05), 0.08, -0.15, 0.02, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "kinect tipped 3 deg" to Projector(0.12, 0.0725, -0.15, -0.03, 0.26, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "kinect 10 cm aside" to Projector(0.22, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "projector 30 cm closer" to Projector(0.12, 0.08, 0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "projector turned 4 deg" to Projector(0.12, 0.08, -0.15, -0.10, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "zoom 8 %" to Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4 * 1.08, 3.8 / 1.35 * 1.08, 0.5, 0.5),
        "keystone" to Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35 * 1.05, 0.5, 0.45),
    )

    @Test fun checkPassesAnUntouchedSetupAndFlagsEveryMove() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        val same = assertNotNull(AutoCalFit.check(old, scan(ceilingPj, false, 7)))
        assertTrue(same.ok, "untouched: ${same.medianPct}")
        // people in the light don't fool it: a right calibration predicts them too
        assertTrue(AutoCalFit.check(old, scan(ceilingPj, true, 8))!!.ok)
        for ((name, pj) in moved) {
            val c = assertNotNull(AutoCalFit.check(old, scan(pj, false, 7)))
            assertTrue(!c.ok && c.medianPct > 2 * AutoCalFit.CHECK_OK_PCT, "$name: ${c.medianPct}")
        }
    }

    @Test fun wallOnlyRefreshFixesMostOfAMove() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        val zs = listOf(2.0, 2.6, 3.0, 3.5)
        // untouched: the refresh leaves it as good as it was
        val same = assertNotNull(AutoCalFit.refresh(old, scan(ceilingPj, false, 7), 64, 32).cal)
        assertTrue(worst(same, ceilingPj, zs) < 0.004)
        for ((name, pj) in moved) {
            val r = AutoCalFit.refresh(old, scan(pj, false, 7), 64, 32)
            val c = assertNotNull(r.cal, "$name: ${r.error}")
            val before = worst(old, pj, zs); val after = worst(c, pj, zs)
            // simulated: turned/tipped/keystone 5-11x better, aside/closer 3-4x, zoom 8 % only 1.5x (3.1 -> 2.0 %)
            assertTrue(after < 0.035 && after < before * 0.7, "$name: before=$before after=$after")
            assertTrue(AutoCalFit.check(c, scan(pj, false, 9))!!.ok, name)
        }
    }

    /** The quick check's dots as the Kinect finds them on the wall at [z] (+-[noise] m), [drop] left out. */
    private fun dots(pj: Projector, z: Double, seed: Int, noise: Double = 0.01, drop: Set<Int> = emptySet()): List<FloatArray> {
        val rnd = Random(seed)
        return AutoCalFit.QUICK_DOTS.withIndex().filter { it.index !in drop }.map { (_, d) ->
            val h = pj.hand(d[0], d[1], z)
            fun e() = (rnd.nextDouble() - 0.5) * 2 * noise
            floatArrayOf((h[0] + e()).toFloat(), (h[1] + e()).toFloat(), (z + e()).toFloat())
        }
    }

    @Test fun quickDotCheckPassesUntouchedAndFlagsEveryMove() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        for (seed in 1..5) {
            val same = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(ceilingPj, 3.6, seed))
            assertEquals(AutoCalFit.Verdict.OK, same.verdict, "untouched seed $seed: ${same.medianPct}")
        }
        // two dots hidden (someone in the way, off the Kinect's view): still a verdict
        val hidden = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(ceilingPj, 3.6, 2, drop = setOf(0, 4)))
        assertEquals(AutoCalFit.Verdict.OK, hidden.verdict)
        // a stray reflection far from every dot doesn't flip it
        val stray = dots(ceilingPj, 3.6, 3) + listOf(ceilingPj.hand(0.4, 0.7, 3.6).let { floatArrayOf(it[0].toFloat(), it[1].toFloat(), 3.6f) })
        assertEquals(AutoCalFit.Verdict.OK, AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, stray).verdict)
        // as many bright things off the picture (a lamp, a TV, someone moving) as dots: ignored
        val lamps = (0 until 12).map { i -> ceilingPj.hand(-0.4 - 0.05 * i, 0.3 + 0.03 * i, 3.6).let { floatArrayOf(it[0].toFloat(), it[1].toFloat(), 3.6f) } }
        val busy = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(ceilingPj, 3.6, 4) + lamps)
        assertEquals(AutoCalFit.Verdict.OK, busy.verdict, "lamps: ${busy.medianPct}")
        assertEquals(12, busy.outside)
        for ((name, pj) in moved) {
            val c = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(pj, 3.6, 7))
            assertEquals(AutoCalFit.Verdict.OFF, c.verdict, "$name: ${c.medianPct}")
        }
    }

    @Test fun quickDotCheckWithTooFewDotsSaysNothing() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        val few = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(ceilingPj, 3.6, 1, drop = (2 until AutoCalFit.QUICK_DOTS.size).toSet()))
        assertEquals(2, few.spots)
        assertEquals(AutoCalFit.Verdict.UNSURE, few.verdict)
        assertEquals(AutoCalFit.Verdict.UNSURE, AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, emptyList()).verdict)
    }

    @Test fun quickDotCheckSaysWhichWay() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        val same = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(ceilingPj, 3.6, 1, noise = 0.002))
        assertTrue(abs(same.dx) < 0.004 && abs(same.dy) < 0.004, "untouched: ${same.dx} ${same.dy}")
        // the picture moved 2 % right (lens shift): a dot now lights the wall where the old picture had x - 2 %
        val pj = with(ceilingPj) { Projector(lx, ly, lz, yaw, pitch, fx, fy, cx + 0.02, cy) }
        val moved = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, dots(pj, 3.6, 1, noise = 0.002))
        assertEquals(-0.02, moved.dx, 0.004)
        assertEquals(0.0, moved.dy, 0.004)
    }

    /** Cells of a [gx] x [gy] grid whose centres are inside the box (picture 0..1), the edge ring dropped as `kcal.c` does. */
    private fun litBox(x0: Double, x1: Double, y0: Double, y1: Double, gx: Int = 64, gy: Int = 32): List<CalSample> {
        val out = ArrayList<CalSample>()
        for (j in 0 until gy) for (i in 0 until gx) {
            val nx = (i + 0.5) / gx; val ny = (j + 0.5) / gy
            val hx = 0.5 / gx; val hy = 0.5 / gy
            // a cell straddling the body's edge sees body and wall: too wide a depth span, dropped
            if (nx - hx >= x0 && nx + hx <= x1 && ny - hy >= y0 && ny + hy <= y1) out += CalSample(nx, ny, 0.0, 0.0, 2.6)
        }
        return out
    }

    /** A box outline (picture 0..1), [k] points per side, clockwise. */
    private fun boxOutline(x0: Double, x1: Double, y0: Double, y1: Double, k: Int = 40): Pair<FloatArray, FloatArray> {
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (i in 0 until k) { xs += (x0 + (x1 - x0) * i / k).toFloat(); ys += y0.toFloat() }
        for (i in 0 until k) { xs += x1.toFloat(); ys += (y0 + (y1 - y0) * i / k).toFloat() }
        for (i in 0 until k) { xs += (x1 - (x1 - x0) * i / k).toFloat(); ys += y1.toFloat() }
        for (i in 0 until k) { xs += x0.toFloat(); ys += (y1 - (y1 - y0) * i / k).toFloat() }
        return xs.toFloatArray() to ys.toFloatArray()
    }

    @Test fun outlineBiasFindsASidewaysOutline() {
        val body = litBox(0.40, 0.58, 0.25, 0.80)
        for (shift in listOf(0.0, 0.012, -0.02)) {
            val (xs, ys) = boxOutline(0.40 + shift, 0.58 + shift, 0.25, 0.80)
            val b = assertNotNull(AutoCalFit.outlineBias(body, 64, 32, xs, ys, xs.size))
            assertEquals(shift, b.dx, 0.003, "shift $shift")
            assertTrue(b.rows >= 10)
            assertTrue(b.dw >= 0.0 && b.dw < 0.02, "dw ${b.dw}")
        }
        // a wider outline (each side 1 %) is not a sideways one
        val (wx, wy) = boxOutline(0.39, 0.59, 0.25, 0.80)
        assertEquals(0.0, assertNotNull(AutoCalFit.outlineBias(body, 64, 32, wx, wy, wx.size)).dx, 0.003)
        // nothing to compare
        assertNull(AutoCalFit.outlineBias(emptyList(), 64, 32, wx, wy, wx.size))
        val (fx, fy) = boxOutline(0.40, 0.58, 0.25, 0.30)
        assertNull(AutoCalFit.outlineBias(litBox(0.40, 0.58, 0.25, 0.30), 64, 32, fx, fy, fx.size))
    }

    /** Small drifts a touch-up should fix (a nudged Kinect, a projector that crept, the lens shifted). */
    private val drifted = listOf(
        "kinect turned 1 deg" to Projector(0.12 * kotlin.math.cos(0.017) + 0.15 * kotlin.math.sin(0.017), 0.08, -0.15, -0.013, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "kinect tipped 1 deg" to Projector(0.12, 0.078, -0.15, -0.03, 0.227, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "kinect 4 cm aside" to Projector(0.16, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "projector turned 1.5 deg" to Projector(0.12, 0.08, -0.15, -0.056, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.5, 0.5),
        "picture 2 % right" to Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35, 0.52, 0.5),
        "keystone 2 %" to Projector(0.12, 0.08, -0.15, -0.03, 0.21, 3.8 / 2.4, 3.8 / 1.35 * 1.02, 0.5, 0.48),
    )

    @Test fun touchUpFixesSmallDriftFromTheDots() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        val zs = listOf(2.0, 2.6, 3.0, 3.5)
        for ((name, pj) in drifted) {
            val seen = dots(pj, 3.6, 5, noise = 0.005)
            val chk = AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, seen)
            assertEquals(AutoCalFit.Verdict.OFF, chk.verdict, "$name: ${chk.medianPct}")
            val c = assertNotNull(AutoCalFit.touchUp(old, AutoCalFit.QUICK_DOTS, seen), name)
            val before = worst(old, pj, zs); val after = worst(c, pj, zs)
            println("touch-up " + name + ": worst %.2f %% -> %.2f %%".format(before * 100, after * 100))
            assertTrue(after < before * 0.6, "$name: before=$before after=$after")
            // fresh dots (other noise) agree with it
            assertEquals(AutoCalFit.Verdict.OK, AutoCalFit.spotCheck(c, AutoCalFit.QUICK_DOTS, dots(pj, 3.6, 9, noise = 0.005)).verdict, name)
        }
    }

    @Test fun touchUpLeavesBigMovesAndFewDotsAlone() {
        val old = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        // too few dots
        assertNull(AutoCalFit.touchUp(old, AutoCalFit.QUICK_DOTS, dots(drifted[4].second, 3.6, 1, drop = (5 until 11).toSet())))
        // a big move (projector 30 cm closer, zoom 8 %): re-align by hand
        for ((name, pj) in moved.filter { it.first.startsWith("zoom") || it.first.startsWith("projector 30") }) {
            val seen = dots(pj, 3.6, 2, noise = 0.005)
            if (AutoCalFit.spotCheck(old, AutoCalFit.QUICK_DOTS, seen).medianPct > AutoCalFit.TOUCH_MAX_PCT)
                assertNull(AutoCalFit.touchUp(old, AutoCalFit.QUICK_DOTS, seen), name)
        }
    }

    @Test fun pictureSizeAndLensFromTheCalibration() {
        val c = assertNotNull(AutoCalFit.fit(scan(ceilingPj, true, 1), 64, 32).cal)
        val wall = RoomSurfaces.Plane(RoomSurfaces.Kind.WALL, doubleArrayOf(0.0, 0.0, -1.0), 3.6, 5000, DoubleArray(3), DoubleArray(3))
        val p = assertNotNull(RoomMeasure.picture(c, wall))
        for ((i, xy) in listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0).withIndex()) {
            val t = ceilingPj.hand(xy.first, xy.second, 3.6)
            val q = p.corners[i]
            val miss = kotlin.math.sqrt((q[0] - t[0]) * (q[0] - t[0]) + (q[1] - t[1]) * (q[1] - t[1]) + (q[2] - 3.6) * (q[2] - 3.6))
            assertTrue(miss < 0.02, "corner $i off by $miss")
        }
        val tw = (ceilingPj.hand(1.0, 0.5, 3.6)[0] - ceilingPj.hand(0.0, 0.5, 3.6)[0])
        assertEquals(tw, p.widthM, 0.02)
        val lens = assertNotNull(p.lens)
        assertEquals(0.12, lens[0], 0.06); assertEquals(0.08, lens[1], 0.06); assertEquals(-0.15, lens[2], 0.1)
        // facts: a floor 1.1 m below the Kinect, no side walls seen (lower bounds only)
        val floor = RoomSurfaces.Plane(RoomSurfaces.Kind.FLOOR, doubleArrayOf(0.0, 1.0, 0.0), 1.1, 5000, doubleArrayOf(-1.5, -1.1, 1.0), doubleArrayOf(1.5, -1.1, 3.6))
        val wall2 = RoomSurfaces.Plane(RoomSurfaces.Kind.WALL, doubleArrayOf(0.0, 0.0, -1.0), 3.6, 5000, doubleArrayOf(-2.0, -1.1, 3.6), doubleArrayOf(2.0, 1.2, 3.6))
        val f = RoomMeasure.facts(RoomSurfaces.Result(listOf(floor, wall2), 9000), c)
        assertEquals(1.1, f["kinect_height"]!!.value, 1e-9)
        assertTrue(f["room_height"]!!.atLeast)
        assertEquals(2.3, f["room_height"]!!.value, 0.01)
        assertEquals(1.1 + 0.08, f["projector_height"]!!.value, 0.06)
        val bottom = 1.1 + ceilingPj.hand(0.5, 1.0, 3.6)[1]
        assertEquals(bottom, f["picture_bottom_above_floor"]!!.value, 0.03)
        assertTrue(f["picture_to_left_wall"]!!.atLeast)
    }
}
