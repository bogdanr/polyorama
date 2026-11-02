package io.github.bogdanr.polyorama.core.muse

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MuseRelaxTest {
    /** A pretend wearer: heart rate, muscle and alpha as functions of time, fed at 10 Hz. */
    private class Sim(val relax: MuseRelax) {
        val s = MuseSnap().apply { eegLive = true; heartLocked = true }
        var t = 0.0
        var hr: (Double) -> Double = { 62.0 }
        var emg: (Double) -> Double = { 7.0 }
        var alpha: (Double) -> Double = { 0.10 }
        val cues = ArrayList<Pair<Double, MuseRelax.Cue>>()
        private var lastBeat = 0.0
        private var nextBeat = 1.0
        private var nextBand = 0.0

        fun run(seconds: Double) {
            val end = t + seconds
            val out = ArrayList<MuseRelax.Cue>()
            while (t < end - 1e-9) {
                t += 0.1
                while (nextBeat <= t) {
                    val k = (s.ibiN % MuseHeart.LOG).toInt()
                    s.ibiT[k] = nextBeat; s.ibi[k] = nextBeat - lastBeat; s.ibiN++
                    lastBeat = nextBeat; nextBeat += 60.0 / hr(nextBeat)
                }
                s.heartNowS = t; s.bpm = hr(t)
                while (nextBand <= t) { s.bandsN++; s.alphaTp = alpha(t); nextBand += 0.25 }
                for (i in 0 until 4) s.emg[i] = emg(t)
                out.clear()
                relax.tick(t, s, out)
                for (c in out) cues += t to c
            }
        }
    }

    private fun pacer(t: Double, swing: Double) = 62 + swing / 2 * sin(2 * PI * t / MuseRelax.BREATH_S - 1.0)

    @Test
    fun theHeartFollowingThePacerIsInSync() {
        val sim = Sim(MuseRelax()).apply { hr = { pacer(it, 8.0) } }
        sim.run(120.0)
        assertTrue(sim.relax.sync > 0.7, "sync ${sim.relax.sync}")
    }

    @Test
    fun aHeartThatWandersIsNot() {
        val rnd = Random(3)
        val sim = Sim(MuseRelax()).apply { hr = { 62 + rnd.nextDouble(-4.0, 4.0) } }
        sim.run(120.0)
        assertTrue(sim.relax.sync < 0.3, "sync ${sim.relax.sync}")
        // a heart that hardly swings is not in sync either, however regular
        val flat = Sim(MuseRelax()).apply { hr = { pacer(it, 0.6) } }
        flat.run(120.0)
        assertTrue(flat.relax.sync < 0.2, "sync ${flat.relax.sync}")
    }

    @Test
    fun lettingTheJawGoLowersTension() {
        val sim = Sim(MuseRelax()).apply { emg = { if (it < 70) 8.0 else 5.0 } }
        sim.run(70.0)
        assertEquals(8.0, sim.relax.baseUv, 0.01)
        assertTrue(sim.relax.tension > 0.9, "tension ${sim.relax.tension}")
        sim.run(20.0)
        assertTrue(sim.relax.tension < 0.2, "tension ${sim.relax.tension}")
    }

    @Test
    fun closedEyesAreSeenInAlphaAndOpenAgain() {
        val sim = Sim(MuseRelax()).apply { alpha = { if (it in 80.0..140.0) 0.22 else 0.10 } }
        sim.run(79.0)
        assertFalse(sim.relax.eyesClosed)
        sim.run(10.0)
        assertTrue(sim.relax.eyesClosed)
        assertTrue(sim.cues.any { it.second == MuseRelax.Cue.EYES_CLOSED && it.first in 80.0..86.0 }, "${sim.cues}")
        sim.run(60.0)
        assertFalse(sim.relax.eyesClosed)
        assertTrue(sim.cues.any { it.second == MuseRelax.Cue.EYES_OPENED })
        // a blink right before keeps the eyes counted as open
        val b = Sim(MuseRelax()).apply { alpha = { if (it >= 80) 0.22 else 0.10 } }
        b.run(79.0)
        repeat(10) { b.relax.blink(b.t); b.run(1.0) }
        assertFalse(b.relax.eyesClosed)
    }

    @Test
    fun theHintToCloseTheEyesComesOnceAfterTwoMinutes() {
        val sim = Sim(MuseRelax())
        sim.run(200.0)
        val hints = sim.cues.filter { it.second == MuseRelax.Cue.CLOSE_EYES }
        assertEquals(1, hints.size)
        assertEquals(120.0, hints[0].first, 0.2)
    }

    @Test
    fun anAdaptiveSessionEndsOnceRelaxedForTwoMinutesButNotBeforeFour() {
        val sim = Sim(MuseRelax()).apply { hr = { pacer(it, 8.0) }; emg = { if (it < 60) 8.0 else 5.0 } }
        sim.run(400.0)
        val bell = sim.cues.first { it.second == MuseRelax.Cue.BELL }
        assertEquals(MuseRelax.MIN_S, bell.first, 1.0)
        assertEquals(MuseRelax.End.REACHED, sim.relax.end)
        assertEquals(MuseRelax.Phase.DONE, sim.relax.phase)
        val sum = sim.relax.summary()
        assertTrue(sum.relaxedMin >= 2.0, "relaxed ${sum.relaxedMin}")
        assertTrue(sum.tensionDrop > 0.8, "drop ${sum.tensionDrop}")
        assertEquals(62.0, sum.hrStart, 4.5)
    }

    @Test
    fun nothingRelaxedEndsAtTheCapAndFixedLengthsIgnoreGoals() {
        val sim = Sim(MuseRelax())
        sim.run(800.0)
        assertEquals(MuseRelax.End.CAP, sim.relax.end)
        assertEquals(MuseRelax.CAP_S, sim.cues.first { it.second == MuseRelax.Cue.BELL }.first, 0.2)
        val fixed = Sim(MuseRelax(MuseRelax.Length.M5)).apply { hr = { pacer(it, 8.0) }; emg = { if (it < 60) 8.0 else 5.0 } }
        fixed.run(400.0)
        assertEquals(MuseRelax.End.FIXED, fixed.relax.end)
        assertEquals(300.0, fixed.cues.first { it.second == MuseRelax.Cue.BELL }.first, 0.2)
    }

    @Test
    fun theEndWaitsForTheEyesToOpen() {
        val sim = Sim(MuseRelax(MuseRelax.Length.M5)).apply { alpha = { if (it >= 200) 0.22 else 0.10 } }
        sim.run(400.0)
        val bells = sim.cues.filter { it.second == MuseRelax.Cue.BELL }.map { it.first }
        assertEquals(2, bells.size, "$bells")
        assertEquals(330.0, bells[1], 0.3)
        assertEquals(360.0, sim.cues.first { it.second == MuseRelax.Cue.DONE }.first, 0.3)
        assertEquals(300.0, sim.relax.elapsed, 0.2)
    }

    @Test
    fun leavingEarlyIsStopped() {
        val sim = Sim(MuseRelax())
        sim.run(90.0)
        sim.relax.stop()
        assertEquals(MuseRelax.End.STOPPED, sim.relax.end)
        assertEquals(MuseRelax.Phase.DONE, sim.relax.phase)
    }

    @Test
    fun theProfilesKeepTheirShape() {
        var b = MuseProfiles.Book()
        val (b1, ana) = MuseProfiles.add(b, "  Ana  ")
        val (b2, dan) = MuseProfiles.add(b1, "Dan")
        b = b2.copy(last = dan.id)
        assertEquals("Ana", ana.name)
        assertTrue(ana.accent != dan.accent)
        assertFailsWith<MuseProfiles.Refused> { MuseProfiles.add(b, "ana") }
        assertFailsWith<MuseProfiles.Refused> { MuseProfiles.add(b, "Guest") }
        assertFailsWith<MuseProfiles.Refused> { MuseProfiles.add(b, " ") }
        b = MuseProfiles.update(b, ana.id) { it.copy(length = MuseRelax.Length.M8) }
        b = MuseProfiles.rename(b, dan.id, "Dani")
        val back = MuseProfiles.parse(MuseProfiles.write(b))
        assertEquals(b, back)
        val gone = MuseProfiles.delete(back, dan.id)
        assertEquals(listOf("Ana"), gone.profiles.map { it.name })
        assertEquals(null, gone.last)
        assertEquals(MuseProfiles.Book(), MuseProfiles.parse("not json"))
    }

    @Test
    fun aSessionLineRoundTrips() {
        val s = MuseSession("p1", "unwind", 1_762_000_000_000, 312.4, "reached", 64.0, 58.5, 0.42, 3.1, 1.2, 2.5)
        val back = MuseProfiles.parseSession(MuseProfiles.sessionLine(s))!!
        assertEquals(s.copy(score = back.score), back)
        assertTrue(back.score.isNaN())
        assertEquals(null, MuseProfiles.parseSession("{"))
    }

    @Test
    fun theDemoBandClosesItsEyesThroughTheRealPipeline() {
        val m = Muse(); val demo = MuseDemo(); val relax = MuseRelax(); val snap = MuseSnap()
        val evs = ArrayList<Muse.Event>(); val cues = ArrayList<Pair<Double, MuseRelax.Cue>>(); val out = ArrayList<MuseRelax.Cue>()
        // the session starts in the demo's first eyes-closed spell (15-30 s): the eyes-open level must
        // still come out of the open stretches
        var t = 0.0
        while (t < 180.0) {
            t += 0.1
            evs.clear()
            demo.until(t) { u, p -> m.feed(u, p, (t * 1000).toLong(), evs) }
            if (t < 18.0) continue
            for (e in evs) if (e.name == "blink" || e.name == "double_blink") relax.blink(t)
            m.snap(snap, (t * 1000).toLong())
            out.clear(); relax.tick(t, snap, out); for (c in out) cues += t to c
        }
        println("demo: baseOpen ${relax.baseOpen} alpha ${snap.alphaTp} cues $cues")
        assertTrue(cues.any { it.second == MuseRelax.Cue.EYES_CLOSED }, "$cues")
    }
}
