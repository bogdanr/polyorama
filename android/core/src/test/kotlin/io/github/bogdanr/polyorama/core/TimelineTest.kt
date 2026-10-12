package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.sim.Simulator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TimelineTest {
    private val s = 1_000_000_000L

    @Test
    fun loopsAndWrapsErrors() {
        val tl = Timeline(t0Ns = 1000 * s, periodNs = 10 * s)
        assertEquals(0L, tl.positionNs(1000 * s))
        assertEquals(3 * s, tl.positionNs(1023 * s))
        assertEquals(7 * s, tl.positionNs(997 * s)) // before t0 still loops
        // Wall at 0.1 s while the timeline is at 9.9 s: 0.2 s ahead, not 9.8 s behind.
        val show = 1000 * s + 9_900_000_000L
        assertEquals(200_000_000L, tl.errorNs(100_000_000L, show))
        assertEquals(-200_000_000L, tl.errorNs(9_700_000_000L, show))
        assertEquals(2L, tl.loopIndex(1025 * s))
    }

    @Test
    fun startsOnAnAlignedBoundaryInTheFuture() {
        val now = 1_760_000_000_123_000_000L
        val tl = Timeline.startingAt(now, periodNs = 60 * s, leadNs = 2 * s)
        assertTrue(tl.t0Ns >= now + 2 * s)
        assertEquals(0L, tl.t0Ns % s)
        assertTrue(tl.t0Ns < now + 3 * s)
    }

    @Test
    fun shaderPhaseKeepsMicrosecondsAfterAMonth() {
        val tl = Timeline(t0Ns = 1_760_000_000_000_000_000L, periodNs = 0)
        val show = tl.t0Ns + 30L * 86_400 * s + 1_234_567L
        assertEquals(0.001234567, tl.phaseSeconds(show, 3600 * s), 1e-12)
    }
}

class SyncControllerTest {
    @Test
    fun seeksWhenFarAndTrimsSpeedWhenClose() {
        val c = SyncController()
        assertIs<SyncController.Action.Seek>(c.update(Double.NaN, 0))
        assertEquals(SyncController.Action.None, c.update(10.0, 500)) // settling
        // First measurement after the seek: landed 50 ms early (behind) -> lead grows by 50 ms,
        // and the remaining error is trimmed with the speed (+1 %, clamped).
        assertEquals(SyncController.Action.Speed(1.01), c.update(-50.0, 1500))
        assertEquals(350.0, c.seekLeadMs, 1e-9)
        assertEquals(1, c.seeks)
    }

    @Test
    fun speedSignAndClamp() {
        val c = SyncController()
        c.update(Double.NaN, 0) // initial seek
        c.update(0.0, 2000)     // consumes the seek check
        assertEquals(SyncController.Action.Speed(0.99), c.update(150.0, 2200)) // ahead -> slower, clamped 1 %
        assertEquals(SyncController.Action.Speed(1.0035), c.update(-10.0, 2400)) // behind -> faster (0.05 % steps)
        assertEquals(SyncController.Action.Speed(1.0), c.update(1.0, 2600)) // dead band
        assertEquals(SyncController.Action.None, c.update(-1.5, 2800))
        assertIs<SyncController.Action.Seek>(c.update(250.0, 3000))
    }
}

class SimulatorTest {
    @Test
    fun threeWallsStayWithinHalfAFrameWithSlowReplies() {
        val r = Simulator.run(Simulator.Config(nodes = 3, minutes = 20.0, slowReplyProb = 0.1, seed = 7))
        print(r.summary())
        assertTrue(r.spreadP95Ms <= 8.0, "p95 spread ${r.spreadP95Ms} ms")
        assertTrue(r.spreadMaxMs <= 17.0, "max spread ${r.spreadMaxMs} ms")
        assertEquals(0, r.seeksAfterWarmup)
    }

    @Test
    fun filterBeatsTheSpikeClockUnderCongestion() {
        // Whole congested bursts (every reply late one way): what moved the 0.4 spike's offset.
        val cfg = Simulator.Config(nodes = 3, minutes = 20.0, slowBurstProb = 0.15, seed = 3)
        val naive = Simulator.run(cfg.copy(naive = true))
        val filtered = Simulator.run(cfg)
        print(naive.summary()); print(filtered.summary())
        assertTrue(filtered.spreadMaxMs < naive.spreadMaxMs, "filtered ${filtered.spreadMaxMs} vs naive ${naive.spreadMaxMs}")
    }

    @Test
    fun scheduleStaysUnderTheRouterLimit() {
        // The router answers ~2 queries per client, then ~1 per 8 s (measured 2026-10-12).
        val cfg = Simulator.Config(nodes = 3, minutes = 20.0, seed = 5)
        val gentle = Simulator.run(cfg)
        print(gentle.summary())
        gentle.queries.forEach { (sent, answered) -> assertEquals(sent, answered, "every query answered") }
        gentle.acquiredAfterS.forEach { a -> assertTrue(a != null && a <= 120.0, "acquired after $a s") }
        assertTrue(gentle.spreadP95Ms <= 8.0, "p95 spread ${gentle.spreadP95Ms} ms")
    }

    @Test
    fun legacyScheduleIsLockedOut() {
        // H1's 8 queries every 2 s: the limiter never refills, like p1 on 2026-10-12.
        val r = Simulator.run(Simulator.Config(nodes = 2, minutes = 10.0, seed = 5, legacy = true))
        print(r.summary())
        r.queries.forEach { (sent, answered) -> assertTrue(answered <= 2, "answered $answered of $sent") }
        r.acquiredAfterS.forEach { assertEquals(null, it) }
    }
}

class NtpScheduleTest {
    @Test
    fun acquireLockedAndBackoff() {
        val s = NtpSchedule()
        assertEquals(20, s.next(answers = 2, acquiring = true))
        assertEquals(32, s.next(answers = 1, acquiring = false))
        assertEquals(listOf(4L, 8L, 16L, 32L, 64L, 128L, 128L), List(7) { s.next(0, false) })
        assertEquals(7, s.emptyRun)
        assertEquals(32, s.next(answers = 2, acquiring = false))
        assertEquals(0, s.emptyRun)
        assertTrue(s.lockedRate < 1.0 / 8, "locked rate ${s.lockedRate}/s stays under the router's 1 per 8 s")
    }
}
