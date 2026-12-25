package io.github.bogdanr.polyorama.core.muse

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Muse lab plan, MS1-MS4: the new detectors on made-up signals (their tuning waits for the owner's lab recordings). */
class MuseSignalsTest {
    private val ppgN = MuseProtocol.PPG_PER_PACKET

    /** A pulse shape, 0..1, sharp rise then slow fall. */
    private fun pulse(phase: Double): Double { val p = phase - Math.floor(phase); return if (p < 0.15) p / 0.15 else exp(-(p - 0.15) * 4) }

    @Test
    fun opticsPulseSizeAndOxygenTrend() {
        val o = MuseOptics()
        val rate = MuseProtocol.PPG_HZ
        val hz = 1.2
        var redAc = 1200.0
        val amb = 5000.0
        var lastPeriod = -1L
        val buf = Array(3) { DoubleArray(ppgN) }
        for (packet in 0 until 64 * 90 / ppgN) {
            if (packet == 64 * 50 / ppgN) redAc = 800.0
            for (k in 0 until ppgN) {
                val i = packet.toLong() * ppgN + k
                val x = pulse(i * hz / rate)
                buf[MuseOptics.AMBIENT][k] = amb; buf[MuseOptics.IR][k] = amb + 100_000 + 2000 * x; buf[MuseOptics.RED][k] = amb + 80_000 + redAc * x
            }
            for (ch in 0..2) o.add(ch, packet and 0xFFFF, buf[ch])
            // a beat once per period, at its first sample (what MuseHeart reports, a little late, is as good)
            for (k in 0 until ppgN) {
                val i = packet.toLong() * ppgN + k
                val period = (i * hz / rate).toLong()
                if (period != lastPeriod) { lastPeriod = period; if (i > 0) o.beat(i) }
            }
            if (packet == 64 * 45 / ppgN) {
                assertEquals(0.02, o.pulseSize, 0.006, "infrared AC/DC (band-passed swing: a little under the raw one)")
                assertEquals(0.75, o.ratio, 0.05, "(1200/80000) / (2000/100000)")
                assertEquals(0.0, o.oxygenTrend, 0.03, "steady before the change")
            }
        }
        // red AC from 1200 to 800: R from 0.75 to 0.5, (0.75 - 0.5) / 0.75 = 0.33 "more oxygen"
        assertEquals(0.33, o.oxygenTrend, 0.04)
        assertEquals(1.0, o.pulseRel, 0.05)
    }

    @Test
    fun breathRateFromHeartAndLevel() {
        val b = MuseBreath()
        val rnd = Random(3)
        val bpm = 15.0
        for (t in 0 until (MuseBreath.HZ * 60).toInt()) {
            val s = t / MuseBreath.HZ
            val phase = 2 * PI * bpm / 60 * s
            b.put(MuseBreath.Source.HEART, 64 + 4 * sin(phase) + rnd.nextDouble(-2.0, 2.0))
            b.put(MuseBreath.Source.LEVEL, 500_000 + 300 * sin(phase - 1) + 2 * s + rnd.nextDouble(-150.0, 150.0))
            b.tick()
        }
        assertEquals(bpm, b.rate, 1.0, "breaths a minute")
        assertTrue(b.confidence > 0.5, "confidence ${b.confidence}")
        // a breath hold: nothing breathes for 40 s, the peak fades
        for (t in 0 until (MuseBreath.HZ * 40).toInt()) {
            b.put(MuseBreath.Source.HEART, 64 + rnd.nextDouble(-2.0, 2.0))
            b.put(MuseBreath.Source.LEVEL, 500_000 + rnd.nextDouble(-150.0, 150.0))
            b.tick()
        }
        assertTrue(b.rate.isNaN() || b.confidence < 0.5, "no clear rate while holding: ${b.rate} at ${b.confidence}")
    }

    /** Feeds [seconds] of four electrodes, [f] (sample index, channel) -> µV, into a history. */
    private fun history(seconds: Double, f: (Long, Int) -> Double): MuseHistory {
        val h = MuseHistory()
        val n = MuseProtocol.EEG_PER_PACKET
        val buf = DoubleArray(n)
        for (p in 0 until (seconds * MuseProtocol.EEG_HZ / n).toInt()) {
            for (ch in 0 until MuseHistory.CH) {
                for (k in 0 until n) buf[k] = f(p.toLong() * n + k, ch)
                h.add(ch, p and 0xFFFF, buf, (p * n * 1000L) / MuseProtocol.EEG_HZ)
            }
        }
        return h
    }

    @Test
    fun glanceIsAnOppositeSwingNotABlink() {
        val rate = MuseProtocol.EEG_HZ
        val rnd = Random(5)
        // AF7 up and AF8 down for 1 s at 6 s (a glance left and back), both up for 0.3 s at 12 s (a
        // blink), the other way at 15 s (a glance right and back)
        val h = history(20.0) { i, ch ->
            val s = i.toDouble() / rate
            val noise = rnd.nextDouble(-5.0, 5.0)
            val look = if (s in 6.0..7.0) 60.0 else if (s in 15.0..16.0) -60.0 else 0.0
            val blink = if (s in 12.0..12.3) 150.0 else 0.0
            noise + blink + when (ch) { 1 -> look; 2 -> -look; else -> 0.0 }
        }
        val g = MuseGlance()
        val out = ArrayList<MuseGlance.Event>()
        g.update(h, true, out)
        assertEquals(listOf(MuseGlance.Event.Left, MuseGlance.Event.Right), out, "two glances; the returns and the blink ignored")
        val g2 = MuseGlance(); val out2 = ArrayList<MuseGlance.Event>()
        g2.update(h, false, out2)
        assertTrue(out2.isEmpty(), "no events without contact")
    }

    @Test
    fun browsOnForeheadMuscleNotOnClench() {
        val rate = MuseProtocol.EEG_HZ
        val n = MuseProtocol.EEG_PER_PACKET
        val b = MuseBrows()
        val out = ArrayList<MuseBrows.Event>()
        fun run(seconds: Double, forehead: Double, ear: Double, blink: Boolean = false) {
            repeat((seconds * rate / n).toInt()) { b.add(forehead, ear, blink, n, out) }
        }
        run(20.0, 3.0, 3.0)
        run(1.0, 30.0, 6.0)      // eyebrows up
        run(3.0, 3.0, 3.0)
        assertEquals(listOf(MuseBrows.Event.Brows, MuseBrows.Event.BrowsEnd), out.toList())
        out.clear()
        run(1.0, 25.0, 40.0)     // a clench: the ears' muscle louder
        run(3.0, 3.0, 3.0)
        run(0.3, 30.0, 6.0, blink = true)
        run(3.0, 3.0, 3.0)
        assertTrue(out.isEmpty(), "no brows on a clench or a blink: $out")
    }

    /** What the owner's band shows (2026-12-25): a 0.2 s pulse per eye movement, no lasting level. */
    @Test
    fun glanceIsAPulseOnARealBand() {
        val rnd = Random(6)
        fun bump(s: Double, at: Double) = exp(-((s - at) / 0.08) * ((s - at) / 0.08))
        val h = history(20.0) { i, ch ->
            val s = i.toDouble() / MuseProtocol.EEG_HZ
            val v = 20 * (bump(s, 6.4) - bump(s, 7.9) - bump(s, 13.4) + bump(s, 14.9))
            rnd.nextDouble(-4.0, 4.0) + when (ch) { 1 -> v; 2 -> -v; else -> 0.0 }
        }
        val out = ArrayList<MuseGlance.Event>()
        MuseGlance().update(h, true, out)
        assertEquals(listOf(MuseGlance.Event.Left, MuseGlance.Event.Right), out)
    }

    @Test
    fun slowBreathingIsFound() {
        val b = MuseBreath(); val rnd = Random(8)
        for (t in 0 until (MuseBreath.HZ * 60).toInt()) {
            val s = t / MuseBreath.HZ
            b.put(MuseBreath.Source.LEVEL, 500_000 + 300 * sin(2 * PI * 5.0 / 60 * s) + 2 * s + rnd.nextDouble(-100.0, 100.0)); b.tick()
        }
        assertEquals(5.0, b.rate, 0.6)
    }

    /** One ear loses a packet now and then: the pair stays on the same moment, so blinks still count. */
    @Test
    fun blinksSurviveLostPackets() {
        val m = Muse(); val evs = ArrayList<Muse.Event>(); val n = MuseProtocol.EEG_PER_PACKET; val uv = DoubleArray(n)
        val at = listOf(6.0, 9.0, 12.0, 15.0, 18.0)
        for (p in 0 until 21 * MuseProtocol.EEG_HZ / n) for (ch in 0 until 4) {
            if (ch == 3 && p == 0 || ch == 0 && p in listOf(40, 90, 91, 180)) continue
            for (k in 0 until n) {
                val s = (p * n + k).toDouble() / MuseProtocol.EEG_HZ
                val blink = at.sumOf { a -> if (s in a..a + 0.3) 250 * sin(PI * (s - a) / 0.3) else 0.0 }
                uv[k] = 10 * sin(2 * PI * 10 * s) - if (ch == 0 || ch == 3) blink else 0.0
            }
            m.feed(MuseProtocol.EEG[ch], MuseDemo.eegPacket(p, uv), (p + 1) * n * 1000L / MuseProtocol.EEG_HZ, evs)
        }
        assertEquals(at.size, evs.count { it.name == "blink" }, "events: ${evs.map { it.name }}")
    }

    /** The band pushed into place leaves the ears at another level: blinks after it still count. */
    @Test
    fun blinksAreFoundAfterTheBandMoved() {
        val e = MuseEeg(); val evs = ArrayList<MuseEeg.Event>(); val n = MuseProtocol.EEG_PER_PACKET; val buf = DoubleArray(n)
        for (p in 0 until 20 * MuseProtocol.EEG_HZ / n) for (ch in 0 until 4) {
            for (k in 0 until n) {
                val i = p * n + k; val s = i.toDouble() / MuseProtocol.EEG_HZ
                val moved = if (s in 4.0..5.0) -700 * sin(PI * (s - 4.0) / 2) else if (s > 5) -700.0 else 0.0
                val blink = listOf(10.0, 13.0, 16.0).sumOf { a -> if (s in a..a + 0.3) 250 * sin(PI * (s - a) / 0.3) else 0.0 }
                buf[k] = 10 * sin(2 * PI * 10 * s) + if (ch == 0 || ch == 3) moved - blink else 0.0
            }
            e.addPacket(ch, buf, events = evs)
        }
        assertTrue(evs.count { it is MuseEeg.Event.Blink } >= 3, "blinks: ${evs.map { it.name }}")
    }

    /** The demo band's lab faces reach the wall's detectors: glances both ways, brows, a clench. */
    @Test
    fun demoGlancesAndFacesAreDetected() {
        val demo = MuseDemo(4)
        val muse = Muse()
        val seen = ArrayList<Pair<Double, String>>()
        var t = 0.0
        val evs = ArrayList<Muse.Event>()
        fun advance(to: Double) {
            while (t < to) {
                t += 0.02
                demo.until(t) { u, p -> evs.clear(); muse.feed(u, p, (t * 1000).toLong(), evs); evs.forEach { seen += t to it.name } }
            }
        }
        // eyes open from 0 to 15 s of the demo's loop (blinks at 0, 4.7, 9.4, 14.1 s), closed after
        advance(2.6)
        // (each return ends before the next blink: one that falls inside a blink is not seen)
        demo.gaze(2.6, 1); advance(4.0); demo.gaze(4.0, 0); advance(6.0)
        demo.gaze(6.0, -1); advance(7.5); demo.gaze(7.5, 0); advance(16.0)
        demo.face(16.0, "brows"); advance(20.0)
        demo.face(20.0, "clench"); advance(24.0)
        fun firstIn(name: String, from: Double, to: Double) = seen.any { it.second == name && it.first in from..to }
        assertTrue(firstIn("look_right", 2.6, 3.6), "glance right: $seen")
        assertTrue(firstIn("look_left", 6.0, 7.0), "glance left: $seen")
        assertTrue(seen.none { it.second.startsWith("look_") && (it.first in 4.0..6.0 || it.first > 7.5) }, "returns to the centre are no glances: $seen")
        assertTrue(firstIn("brows", 16.0, 17.5), "brows: $seen")
        assertTrue(firstIn("clench", 20.0, 21.5), "clench: $seen")
        assertTrue(seen.none { it.second == "brows" && it.first in 20.0..22.0 }, "a clench is no brows: $seen")
    }

    /**
     * Replays a real recording through [Muse] and prints what the new detectors say (no thresholds:
     * tuning waits for the lab's labelled parts). `MUSE_REPLAY=<file.bin>`.
     */
    @Test
    fun replay() {
        val path = System.getenv("MUSE_REPLAY") ?: return
        val m = Muse()
        val evs = ArrayList<Muse.Event>()
        val counts = HashMap<String, Int>()
        val snap = MuseSnap()
        var nextPrint = 0L
        var t0 = -1L
        Recording.read(File(path).inputStream()) { ti, u, p ->
            val t = ti.toLong()
            if (t0 < 0) t0 = t
            evs.clear()
            m.feed(u, p, t, evs)
            for (e in evs) if (e is Muse.Event.Glance || e is Muse.Event.Brows || e is Muse.Event.Eeg) { counts.merge(e.name, 1, Int::plus); println("EV $t ${e.name}") }
            if (t - t0 >= nextPrint) {
                nextPrint += 15_000
                m.snap(snap, t)
                println(String.format("%5.0f s  bpm %5.1f  pulse %.4f (x%.2f)  oxygen %+.3f  breath %5.1f/min (%.2f: %s)  gaze %+.2f  brows %s",
                    (t - t0) / 1000.0, snap.bpm, snap.pulseSize, snap.pulseRel, snap.oxygenTrend, snap.breathRate, snap.breathConfidence,
                    MuseBreath.Source.entries.joinToString(" ") { s -> "${s.name.lowercase()} %.1f@%.2f".format(m.breath.sourceRate[s.ordinal], m.breath.sourceQuality[s.ordinal]) },
                    snap.gaze, snap.brows))
            }
        }
        println("events: $counts; optics kept ${m.optics.kept} beats, dropped ${m.optics.dropped}, band moved ${m.optics.shifts}x")
        assertTrue(abs(m.glance.gaze) <= 1.0)
    }
}
