package io.github.bogdanr.polyorama.core.muse

import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MuseFieldTest {
    private val dt = 12.0 / 256
    private fun MuseField.run(s: Double, l: Double, r: Double, on: Boolean = true) { var t = 0.0; while (t < s) { add(l, r, on, on, dt); t += dt } }

    @Test
    fun aPermanentlyLouderEarIsTheMiddleOnceTheHeadTurned() {
        val f = MuseField()
        f.run(5.0, 10.0, 22.0)
        assertEquals(0.0, f.lean, 0.05) // nothing to compare with yet
        // one slow turn: the ratio swings 8 dB either way around +7 dB
        for (deg in 0..360 step 3) { val db = 7 + 8 * cos(Math.toRadians(deg.toDouble())); f.run(0.2, 20.0, 20 * Math.pow(10.0, db / 20)) }
        assertTrue(f.lean > 0.8, "${f.lean}")
        f.run(2.0, 20.0, 20 * Math.pow(10.0, -1 / 20.0)); assertTrue(f.lean < -0.7, "${f.lean}")
        f.run(2.0, 20.0, 20 * Math.pow(10.0, 7 / 20.0)); assertEquals(0.0, f.lean, 0.2)
    }

    @Test
    fun theLaptopPutAwayIsToldOnce() {
        val f = MuseField()
        f.run(5.0, 700.0, 670.0); assertEquals(0, f.relief)
        f.run(1.0, 3.0, 24.0); assertEquals(0, f.relief)
        f.run(10.0, 3.0, 24.0); assertEquals(1, f.relief)
        assertEquals(700.0, f.reliefFrom); assertEquals(24.0, f.reliefTo)
        // taking the band off is not that
        f.run(5.0, 700.0, 670.0); f.run(3.0, 0.0, 0.0, on = false); f.run(9.0, 3.0, 3.0); assertEquals(1, f.relief)
    }

    @Test
    fun theLowestIsHeldNotGlimpsed() {
        val f = MuseField()
        f.run(8.0, 50.0, 50.0); f.run(0.3, 2.0, 2.0); f.run(8.0, 50.0, 50.0)
        assertTrue(f.lowest > 35, "${f.lowest}")
        f.run(15.0, 5.0, 5.0); assertEquals(5.0, f.lowest, 0.5)
        f.run(1.0, 0.0, 0.0, on = false); assertTrue(f.level.isNaN())
    }

    @Test
    fun linesMeetTheHeadSquarelyAndRunStraightFarAway() {
        val near = FieldLines.line(1.0, 8.0, 0.05)
        assertEquals(2, near.size)
        val end = near[0].let { it[it.size - 2] to it[it.size - 1] }
        assertEquals(1.0, sqrt((end.first * end.first + end.second * end.second).toDouble()), 0.06)
        val far = FieldLines.line(-4.0, 8.0, 0.05).single()
        assertTrue(abs(far[1] + 4.0) < 0.1)
        assertTrue(far.filterIndexed { i, _ -> i % 2 == 1 }.max() < -3.6)
    }

    /** `MUSE_REC=<file.bin>`: the field of a recording, a line a second. */
    @Test
    fun replay() {
        val path = System.getenv("MUSE_REC") ?: return
        val m = Muse(); var next = -1
        Recording.read(File(path).inputStream()) { t, u, p ->
            m.feed(u, p, t.toLong())
            if (next < 0) next = t
            if (t >= next) { next += 1000; m.field.let { println("FIELD %d %.1f lean %.2f lowest %.1f relief %d yaw %.0f".format(t / 1000, it.level, it.lean, it.lowest, it.relief, m.pose.yaw)) } }
        }
    }
}
