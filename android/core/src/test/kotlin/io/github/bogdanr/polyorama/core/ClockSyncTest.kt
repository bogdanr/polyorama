package io.github.bogdanr.polyorama.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ClockSyncTest {
    private val s = 1_000_000_000L
    private val ms = 1_000_000L
    private val off0 = 1_760_000_000_000_000_000L - 500 * s

    /** One exchange at local time [mono] with a true offset [off], [up]/[down] path delays. */
    private fun sample(mono: Long, off: Long, up: Long = 2 * ms, down: Long = 2 * ms): NtpSample {
        val t2 = mono + up + off
        return NtpSample(mono, t2, t2, mono + up + down)
    }

    private fun burst(mono: Long, off: Long, up: Long = 2 * ms, down: Long = 2 * ms) =
        List(8) { k -> sample(mono + k * 40 * ms, off, up, down) }

    @Test
    fun firstFixSteps() {
        val c = ClockSync()
        assertFalse(c.synced)
        c.addBurst(burst(100 * s, off0), 101 * s)
        assertTrue(abs(c.offsetNs(101 * s)!! - off0) < ms / 10)
        assertEquals(1, c.status(101 * s).steps)
    }

    @Test
    fun slowRepliesAreGatedOut() {
        // The 0.4 failure: a burst where every reply is late in one direction (25 ms).
        val c = ClockSync()
        var t = 100 * s
        repeat(4) { c.addBurst(burst(t, off0), t); t += 30 * s }
        val before = c.offsetNs(t)!!
        val ev = c.addBurst(burst(t, off0, down = 52 * ms), t)
        assertTrue(ev.startsWith("burst rejected: rtt"), ev)
        assertEquals(1, c.status(t).rejectedRtt)
        assertEquals(before, c.offsetNs(t))
    }

    @Test
    fun oneAsymmetricBurstWithNormalRttIsASuspect() {
        // Fast but biased (e.g. a route change): beyond the offset gate, not believed alone.
        val c = ClockSync(offsetGateMinNs = 5 * ms)
        var t = 100 * s
        repeat(4) { c.addBurst(burst(t, off0, up = 1 * ms, down = 1 * ms), t); t += 30 * s }
        val ev = c.addBurst(burst(t, off0 + 20 * ms, up = 1 * ms, down = 1 * ms), t)
        assertTrue(ev.startsWith("burst suspect"), ev)
        assertTrue(abs(c.offsetNs(t)!! - off0) < ms)
    }

    @Test
    fun realChangeIsAcceptedAfterConfirmationAndSlewed() {
        val c = ClockSync(slewPpm = 500.0)
        var t = 100 * s
        repeat(4) { c.addBurst(burst(t, off0), t); t += 30 * s }
        val jump = 40 * ms // below the 100 ms step threshold: must slew, not step
        c.addBurst(burst(t, off0 + jump), t); t += 30 * s
        val ev = c.addBurst(burst(t, off0 + jump), t)
        assertTrue(ev.startsWith("slew"), ev)
        // Never faster than 500 ppm = 0.5 ms/s.
        val a = c.offsetNs(t)!!
        val b = c.offsetNs(t + 10 * s)!!
        assertTrue(b - a in 4_900_000L..5_000_000L, "slewed ${(b - a) / 1e6} ms in 10 s")
        // ...and it gets there.
        assertTrue(abs(c.offsetNs(t + 120 * s)!! - (off0 + jump)) < ms)
        assertEquals(1, c.status(t).steps)
    }

    @Test
    fun hugeChangeSteps() {
        val c = ClockSync()
        var t = 100 * s
        repeat(4) { c.addBurst(burst(t, off0), t); t += 30 * s }
        c.addBurst(burst(t, off0 + 2 * s), t); t += 30 * s
        val ev = c.addBurst(burst(t, off0 + 2 * s), t)
        assertTrue(ev.startsWith("step"), ev)
        assertTrue(abs(c.offsetNs(t)!! - (off0 + 2 * s)) < ms)
    }

    @Test
    fun congestedFirstBurstIsReplacedDuringAcquisition() {
        val c = ClockSync()
        var t = 100 * s
        c.addBurst(burst(t, off0, down = 42 * ms), t) // biased by -20 ms, nothing to compare with
        assertTrue(c.acquiring)
        t += 2 * s
        val ev = c.addBurst(burst(t, off0), t)
        assertTrue(ev.startsWith("acquire 2/4"), ev)
        assertTrue(abs(c.offsetNs(t)!! - off0) < ms / 10)
        repeat(2) { t += 2 * s; c.addBurst(burst(t, off0), t) }
        assertFalse(c.acquiring)
        assertEquals(1, c.status(t).steps)
    }

    @Test
    fun learnsCrystalDrift() {
        // The local crystal runs 40 ppm fast: offset falls by 40 µs per second.
        val ppm = 40.0
        val c = ClockSync()
        var t = 100 * s
        fun offAt(m: Long) = off0 - ((m - 100 * s) * ppm * 1e-6).toLong()
        repeat(20) { c.addBurst(burst(t, offAt(t)), t); t += 30 * s }
        val st = c.status(t)
        assertTrue(abs(st.freqPpm + ppm) < 1.0, "freq ${st.freqPpm}")
        // Extrapolates between bursts: 25 s after the last one, still within 0.5 ms.
        val later = t + 25 * s
        assertTrue(abs(c.offsetNs(later)!! - offAt(later)) < ms / 2, "err ${(c.offsetNs(later)!! - offAt(later)) / 1e6} ms")
    }

    @Test
    fun showTimeIsMonotonicAcrossSlews() {
        val c = ClockSync()
        var t = 100 * s
        repeat(4) { c.addBurst(burst(t, off0), t); t += 30 * s }
        c.addBurst(burst(t, off0 - 60 * ms), t); t += 30 * s
        c.addBurst(burst(t, off0 - 60 * ms), t)
        var prev = c.showNs(t)!!
        for (k in 1..2000) {
            val now = assertNotNull(c.showNs(t + k * 50 * ms))
            assertTrue(now > prev); prev = now
        }
    }
}
