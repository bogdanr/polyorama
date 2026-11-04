package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PointTrackTest {
    /** Depth-step noise: about +-1.2 cm per sample at 3 m (steps of 2-3 cm). */
    private fun noise(r: Random) = (r.nextFloat() - 0.5f) * 0.025f

    @Test fun stillPointReadsNearZero() {
        val r = Random(7)
        val p = PointTrack()
        val speeds = ArrayList<Float>()
        for (i in 0 until 90) {
            p.update(1000L + i * 33, 0.3f + noise(r), 1.2f + noise(r), 2.5f + noise(r), 0.5f, 0.5f, 1f)
            if (i > 15) speeds.add(kotlin.math.sqrt(p.smoothVel[0] * p.smoothVel[0] + p.smoothVel[1] * p.smoothVel[1] + p.smoothVel[2] * p.smoothVel[2]))
        }
        speeds.sort()
        val median = speeds[speeds.size / 2]
        assertTrue(median < 0.15f, "still: smoothed speed median $median m/s")
        // the drawn point stays put: within 1.5 cm of the truth
        assertTrue(abs(p.smooth[0] - 0.3f) < 0.015f && abs(p.smooth[2] - 2.5f) < 0.015f, "still: smooth at ${p.smooth.toList()}")
    }

    @Test fun steadyOneMetrePerSecond() {
        val p = PointTrack()
        var t = 0L
        for (i in 0 until 30) {
            t = 1000L + i * 33
            p.update(t, i * 0.033f, 1f, 2.5f, 0.5f, 0.5f, 1f)
            if (i >= 2) assertEquals(1f, p.vel[0], 0.05f, "raw velocity at sample $i")
        }
        assertEquals(1f, p.smoothVel[0], 0.05f, "smoothed velocity")
        // prediction 100 ms ahead lands within 3 cm of where the point will be
        val q = p.predict(100f)
        assertEquals(29 * 0.033f + 0.1f, q[0], 0.03f, "predicted x")
        assertEquals(1f, q[1], 0.01f)
    }

    /** p1 2026-10-19: a walker at ~1.3 m/s with a 150 ms lead; depth noise must not eat the lead. */
    @Test fun walkerWithDepthNoiseKeepsMostOfTheLead() {
        val r = Random(3)
        val p = PointTrack()
        val leads = ArrayList<Float>()
        for (i in 0 until 60) {
            val x = i * 0.033f * 1.3f
            p.update(1000L + i * 33, x + noise(r), 1f + noise(r), 2.5f + noise(r), 0.5f, 0.5f, 1f)
            if (i > 15) leads.add(p.predict(150f)[0] - x)
        }
        val mean = leads.average().toFloat()
        assertTrue(mean > 0.8f * 0.195f, "walker: mean lead $mean m (want ~0.195)")
    }

    /** p1 2026-10-19: \"jumpy when I stop\" at a 150 ms lead: the drawn point must not run past a stop. */
    @Test fun suddenStopBarelyOvershoots() {
        val p = PointTrack()
        var x = 0f
        var t = 1000L
        repeat(30) { t += 33; x += 0.033f * 1.3f; p.update(t, x, 1f, 2.5f, 0.5f, 0.5f, 1f) }
        val stop = x
        var worst = 0f
        repeat(15) { k ->
            t += 33
            p.update(t, stop, 1f, 2.5f, 0.5f, 0.5f, 1f)
            if (k >= 1) worst = maxOf(worst, p.predict(150f)[0] - stop)
        }
        assertTrue(worst < 0.05f, "stop: drawn point $worst m past the stop")
    }

    @Test fun reversalNeverOvershootsPastTheClamp() {
        val p = PointTrack()
        var x = 0f
        var t = 1000L
        repeat(20) { t += 33; x += 0.066f; p.update(t, x, 1f, 2.5f, 0.5f, 0.5f, 1f) } // 2 m/s
        val stop = x
        var worst = 0f
        repeat(20) {
            t += 33
            p.update(t, stop, 1f, 2.5f, 0.5f, 0.5f, 1f)
            worst = maxOf(worst, p.predict(120f)[0] - stop)
        }
        assertTrue(worst <= PointTrack.MAX_LEAD_M + 1e-4f, "overshoot $worst m")
        assertTrue(p.predict(120f)[0] - stop < 0.01f, "settled overshoot ${p.predict(120f)[0] - stop}")
    }

    @Test fun hiddenThenGone() {
        val p = PointTrack()
        p.update(1000, 0f, 1f, 2f, 0.5f, 0.5f, 1f)
        p.miss(1100, false)
        assertEquals(Visibility.HIDDEN, p.visibility)
        p.miss(1200, false)
        assertEquals(Visibility.OUT, p.visibility)
        p.update(1300, 0f, 1f, 2f, 0.5f, 0.5f, 1f)
        p.miss(1333, true)
        assertEquals(Visibility.OUT, p.visibility)
    }

    @Test fun gapRestartsVelocity() {
        val p = PointTrack()
        p.update(1000, 0f, 1f, 2f, 0.5f, 0.5f, 1f)
        p.update(1033, 0.03f, 1f, 2f, 0.5f, 0.5f, 1f)
        p.update(1600, 2f, 1f, 2f, 0.5f, 0.5f, 1f) // reappears far away after 0.5 s
        assertEquals(0f, p.vel[0], 1e-6f, "no velocity across a gap")
    }

    @Test fun predictedRingStaysStillAtRest() {
        // owner 2026-11-04: "the dots jump all over the place". At rest the lead must not amplify depth noise.
        val r = Random(11)
        val p = PointTrack()
        val xs = ArrayList<Float>()
        val out = FloatArray(3)
        for (i in 0 until 120) {
            val t = 1000L + i * 33
            p.update(t, 0.3f + noise(r), 1.2f + noise(r), 2.5f + noise(r), 0.5f, 0.5f, 1f)
            if (i > 20) { p.predictAt(t + 110, out); xs.add(out[0]) }
        }
        val m = xs.average().toFloat()
        val sd = kotlin.math.sqrt(xs.map { (it - m) * (it - m) }.average()).toFloat()
        assertTrue(sd < 0.004f, "predicted x at rest: sd ${sd * 100} cm")
    }

    @Test fun oneBadFrameNeverReachesTheDrawing() {
        // the head read on a raised hand for one frame (40 cm up), then back
        val p = PointTrack()
        for (i in 0 until 20) p.update(1000L + i * 33, 0f, 1.6f, 2.5f, 0.5f, 0.5f, 1f)
        p.update(1660, 0.1f, 2.0f, 2.5f, 0.5f, 0.5f, 1f)
        assertEquals(1.6f, p.smooth[1], 0.01f)
        p.update(1693, 0f, 1.6f, 2.5f, 0.5f, 0.5f, 1f)
        assertEquals(1.6f, p.smooth[1], 0.01f)
        assertEquals(1, p.gated)
    }

    @Test fun aRealJumpIsTakenOnTheNextFrame() {
        val p = PointTrack()
        for (i in 0 until 20) p.update(1000L + i * 33, 0f, 1.0f, 2.5f, 0.5f, 0.5f, 1f)
        p.update(1660, 0.5f, 1.0f, 2.5f, 0.5f, 0.5f, 1f)
        p.update(1693, 0.5f, 1.0f, 2.5f, 0.5f, 0.5f, 1f)
        assertEquals(0.5f, p.pos[0], 1e-4f)
        assertEquals(0f, p.vel[0], 1e-4f, "no velocity across the jump")
    }
}
