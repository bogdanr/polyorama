package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.audio.Biquad
import io.github.bogdanr.polyorama.core.dsp.Spectrum
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Muse plan v1, MU1: protocol, DSP and the derived readings on synthetic signals. */
class MuseTest {
    private val rate = MuseProtocol.EEG_HZ

    /** A Muse EEG packet carrying [uv] (12 values). */
    private fun eegPacket(seq: Int, uv: DoubleArray): ByteArray {
        val p = ByteArray(20)
        p[0] = (seq shr 8).toByte(); p[1] = seq.toByte()
        val raw = IntArray(12) { (Math.round(uv[it] / MuseProtocol.EEG_UV_PER_LSB) + 0x800).toInt().coerceIn(0, 0xFFF) }
        for (k in 0 until 6) {
            val a = raw[2 * k]; val b = raw[2 * k + 1]; val i = 2 + 3 * k
            p[i] = (a shr 4).toByte(); p[i + 1] = (((a and 0xF) shl 4) or (b shr 8)).toByte(); p[i + 2] = b.toByte()
        }
        return p
    }

    private fun imuPacket(seq: Int, v: DoubleArray, scale: Double): ByteArray {
        val p = ByteArray(20)
        p[0] = (seq shr 8).toByte(); p[1] = seq.toByte()
        for (k in 0 until 9) { val x = Math.round(v[k] / scale).toInt(); p[2 + 2 * k] = (x shr 8).toByte(); p[3 + 2 * k] = x.toByte() }
        return p
    }

    /** Feeds [seconds] of [signal](channel, t) to the four scalp channels, packet by packet. */
    private fun feedEeg(e: MuseEeg, seconds: Double, t0: Double = 0.0, signal: (Int, Double) -> Double): List<MuseEeg.Event> {
        val evs = ArrayList<MuseEeg.Event>()
        val packets = (seconds * rate / 12).toInt()
        val buf = DoubleArray(12)
        for (pk in 0 until packets) for (c in 0 until 4) {
            for (k in 0 until 12) buf[k] = signal(c, t0 + (pk * 12 + k).toDouble() / rate)
            e.addPacket(c, buf, events = evs)
        }
        return evs
    }

    private val rnd = Random(7)
    private fun noise(sd: Double) = (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * 2 * sd

    @Test
    fun commandsAreFramed() {
        assertContentEquals(byteArrayOf(4, 'p'.code.toByte(), '5'.code.toByte(), '0'.code.toByte(), '\n'.code.toByte()), MuseProtocol.command("p50"))
        assertContentEquals(byteArrayOf(2, 'h'.code.toByte(), '\n'.code.toByte()), MuseProtocol.command("h"))
    }

    @Test
    fun eegPacketsDecode() {
        val uv = DoubleArray(12) { (it - 6) * 37.0 }
        val p = eegPacket(0x1234, uv)
        assertEquals(0x1234, MuseProtocol.seq(p))
        val out = DoubleArray(12)
        assertTrue(MuseProtocol.eeg(p, out))
        for (k in 0 until 12) assertEquals(uv[k], out[k], MuseProtocol.EEG_UV_PER_LSB)
    }

    @Test
    fun imuAndTelemetryDecode() {
        val v = doubleArrayOf(0.1, -0.2, 0.98, 0.0, 0.5, -1.0, 0.3, 0.3, 0.3)
        val out = DoubleArray(9)
        assertTrue(MuseProtocol.imu(imuPacket(1, v, MuseProtocol.ACCEL_G_PER_LSB), MuseProtocol.ACCEL_G_PER_LSB, out))
        for (k in 0 until 9) assertEquals(v[k], out[k], 1e-3)
        val t = byteArrayOf(0, 1, (40000 shr 8).toByte(), 40000.toByte(), 0x07, 0xD0.toByte(), 0, 0, 0, 30)
        val tel = MuseProtocol.telemetry(t)!!
        assertEquals(40000 / 512.0, tel.batteryPct, 1e-9)
        assertEquals(30, tel.temperature)
    }

    @Test
    fun controlRepliesJoinAcrossPackets() {
        val r = MuseProtocol.ControlReader()
        fun pk(s: String) = byteArrayOf(s.length.toByte()) + s.toByteArray() + ByteArray(19 - s.length)
        assertEquals(null, r.feed(pk("{\"fw\":\"1.2.13\",")))
        assertEquals("{\"fw\":\"1.2.13\",\"rc\":0}", r.feed(pk("\"rc\":0}")))
    }

    @Test
    fun sequenceGapsAreCounted() {
        val g = MuseProtocol.SeqGaps()
        for (s in listOf(65533, 65534, 65535, 0, 3, 4)) g.add(s)
        assertEquals(2, g.lost)
        assertEquals(6, g.packets)
    }

    @Test
    fun spectrumFindsASineInItsBand() {
        val s = Spectrum(256, rate)
        val x = DoubleArray(256) { 20 * sin(2 * PI * 10 * it / rate) }
        s.compute(x)
        // A sine of amplitude A carries A²/2 of power.
        assertEquals(200.0, s.band(8.0, 13.0), 20.0)
        assertTrue(s.band(13.0, 30.0) < 5)
    }

    @Test
    fun notchRemovesMainsHum() {
        val f = Biquad.notch(50.0, rate)
        var peak = 0.0
        for (i in 0 until rate * 4) { val y = f.process(100 * sin(2 * PI * 50 * i / rate)); if (i > rate * 2) peak = maxOf(peak, abs(y)) }
        assertTrue(peak < 5, "50 Hz left: $peak")
    }

    @Test
    fun alphaIsSeenAndContactJudged() {
        val e = MuseEeg()
        feedEeg(e, 4.0) { _, t -> 15 * sin(2 * PI * 10 * t) + noise(3.0) }
        assertTrue(e.rel[Band.ALPHA.ordinal] > 0.7, "alpha ${e.rel.toList()}")
        assertEquals(List(4) { Fit.GOOD }, e.fits())
        assertEquals(-1, e.worst())
        // an electrode lifted off the skin: railed at the ADC end
        feedEeg(e, 2.0) { c, t -> if (c == 0) 999.0 else 15 * sin(2 * PI * 10 * t) + noise(3.0) }
        assertEquals(Fit.OFF, e.ch[0].fit)
        assertEquals(0, e.worst())
    }

    @Test
    fun calmRisesWithAlphaAfterTheBaseline() {
        val e = MuseEeg()
        // eyes open: little alpha, more beta
        feedEeg(e, MuseEeg.BASELINE_S + 2) { _, t -> 5 * sin(2 * PI * 10 * t) + 8 * sin(2 * PI * 20 * t) + noise(4.0) }
        assertEquals(0.0, e.baselineLeftS)
        val before = e.calm
        // eyes closed: alpha up
        feedEeg(e, 8.0) { _, t -> 20 * sin(2 * PI * 10 * t) + 8 * sin(2 * PI * 20 * t) + noise(4.0) }
        assertTrue(e.calm > 0.8 && e.calm > before, "calm $before -> ${e.calm}")
        assertTrue(e.focus < 0.5, "focus ${e.focus}")
    }

    @Test
    fun blinksAndDoubleBlinks() {
        val e = MuseEeg()
        val bg: (Int, Double) -> Double = { _, t -> 8 * sin(2 * PI * 10 * t) + noise(3.0) }
        feedEeg(e, 3.0, signal = bg)
        // one firm blink at 3.5 s: behind the ears the pair swings up and back down over 300 ms, 300 µV (the
        // owner's firm blinks, 2026-10-31)
        fun bump(t: Double, at: Double) = if (t in at..at + 0.3) 150 * sin(2 * PI * (t - at) / 0.3) else 0.0
        val one = feedEeg(e, 2.0, 3.0) { c, t -> bg(c, t) + if (c == 0 || c == 3) bump(t, 3.5) else 0.0 }
        assertEquals(listOf("blink"), one.map { it.name })
        val two = feedEeg(e, 2.0, 5.0) { c, t -> bg(c, t) + if (c == 0 || c == 3) bump(t, 5.3) + bump(t, 5.9) else 0.0 }
        assertEquals(listOf("blink", "double_blink"), two.map { it.name })
    }

    @Test
    fun onlyFirmBlinksCountNotNormalOnesSidewaysLooksOrNods() {
        val e = MuseEeg()
        val bg: (Int, Double) -> Double = { _, t -> 8 * sin(2 * PI * 10 * t) + noise(3.0) }
        feedEeg(e, 6.0, signal = bg)
        // a normal blink (the pair swings ~30 µV) is ignored, a firm one (~300 µV) counts
        fun blink(t: Double, at: Double, uv: Double = 150.0) = if (t in at..at + 0.25) uv * sin(2 * PI * (t - at) / 0.25) else 0.0
        val normal = feedEeg(e, 6.0, 6.0) { c, t -> bg(c, t) + if (c == 0 || c == 3) blink(t, 7.0, 15.0) + blink(t, 10.0) else 0.0 }
        assertEquals(listOf("blink"), normal.map { it.name })
        // a sideways look: the same swing, but TP9 and TP10 move apart
        val look = feedEeg(e, 3.0, 12.0) { c, t -> bg(c, t) + when (c) { 0 -> blink(t, 13.0); 3 -> -blink(t, 13.0); else -> 0.0 } }
        assertEquals(emptyList(), look.map { it.name })
        // the same blink while the head turns
        e.headMoving()
        val nod = feedEeg(e, 0.3, 15.0) { c, t -> bg(c, t) + if (c == 0 || c == 3) blink(t, 15.05) else 0.0 }
        assertEquals(emptyList(), nod.map { it.name })
    }

    @Test
    fun jawClenchStartsAndEnds() {
        val e = MuseEeg()
        val bg: (Int, Double) -> Double = { _, t -> 8 * sin(2 * PI * 10 * t) + noise(3.0) }
        feedEeg(e, 3.0, signal = bg)
        val evs = feedEeg(e, 3.0, 3.0) { c, t ->
            bg(c, t) + if ((c == 0 || c == 3) && t in 3.5..4.5) noise(70.0) else 0.0
        }
        assertEquals(listOf("clench", "clench_end"), evs.map { it.name })
    }

    @Test
    fun heartRateFromAPulse() {
        val h = MuseHeart()
        val bpm = 72.0
        var beats = 0
        for (i in 0 until 64 * 20) {
            val t = i / 64.0
            val ph = (t * bpm / 60) % 1.0
            // a beat is a sharp dip in the light that comes back slowly; plus slow drift
            val pulse = -1000 * exp(-ph * 6) + 300 * cos(2 * PI * 0.1 * t)
            if (h.add(500_000 + pulse + noise(20.0))) beats++
        }
        assertEquals(bpm, h.bpm, 2.0)
        // 24 beats in 20 s, minus the 2 s the filters settle
        assertTrue(beats in 20..23, "beats $beats")
        assertTrue(h.locked)
    }

    private fun exp(x: Double) = kotlin.math.exp(x)

    @Test
    fun poseFromGravityAndANod() {
        val p = MusePose()
        val r = Math.toRadians(30.0)
        repeat(104) { p.add(0.0, sin(r), cos(r), 0.0, 0.0, 0.0) }
        assertEquals(30.0, p.roll, 1.0)
        assertEquals(0.0, p.pitch, 1.0)
        // nod: chin down fast then up (pitch rate on gyro y)
        val g = ArrayList<String>()
        p.reset()
        for (i in 0 until 52) {
            val gy = if (i in 5..12) -120.0 else if (i in 13..20) 120.0 else 0.0
            p.add(0.0, 0.0, 1.0, 0.0, gy, 0.0)?.let { g += it.name }
        }
        assertEquals(listOf("nod"), g)
        // a held tilt to the right
        p.reset(); g.clear()
        repeat(52) { p.add(0.0, sin(r), cos(r), 0.0, 0.0, 0.0)?.let { g += it.name } }
        assertEquals(listOf("tilt_right"), g)
    }

    @Test
    fun aBandWornUpsideDownIsNoticedAndAHeadTiltIsNot() {
        val p = MusePose()
        fun sit(s: Int, x: Double, y: Double, z: Double) = repeat(s * MuseProtocol.IMU_HZ) { p.add(x, y, z, 0.0, 0.0, 0.0) }
        sit(10, -0.48, -0.11, -0.87) // the owner's sitting of 2026-12-25 10:34
        assertTrue(p.upsideDown)
        sit(5, -0.40, -0.10, 0.89)   // the night before, the right way up
        assertTrue(!p.upsideDown)
        sit(10, 0.0, 0.9, 0.4); assertTrue(!p.upsideDown)   // the ear to the shoulder
        sit(10, 1.0, 0.0, -0.1); assertTrue(!p.upsideDown)  // lying down
    }

    @Test
    fun theGyroTurnsWithGravityNotAgainstIt() {
        // A head tilting at 60°/s as the band reports it: its gyro x reads against the roll (AXES).
        val p = MusePose()
        var worst = 0.0
        for (i in 0..52) {
            val deg = 60.0 * i / MuseProtocol.IMU_HZ
            val r = Math.toRadians(deg)
            p.add(0.0, sin(r), cos(r), -60.0, 0.0, 0.0)
            worst = maxOf(worst, kotlin.math.abs(p.roll - deg))
        }
        assertTrue(worst < 1.5, "the pose lags the head by $worst°")
    }

    @Test
    fun recordingReplaysThroughTheSameDecoder() {
        val out = ByteArrayOutputStream()
        Recording.Writer(out).use { w ->
            for (pk in 0 until 64) for (c in 0 until 4) {
                val uv = DoubleArray(12) { 15 * sin(2 * PI * 10 * (pk * 12 + it).toDouble() / rate) }
                w.add(pk * 47, MuseProtocol.EEG[c], eegPacket(pk, uv))
            }
            w.add(3000, MuseProtocol.TELEMETRY, byteArrayOf(0, 1, (40000 shr 8).toByte(), 40000.toByte(), 0, 0, 0, 0, 0, 30))
        }
        val m = Muse()
        var n = 0
        Recording.read(ByteArrayInputStream(out.toByteArray())) { t, u, p -> m.feed(u, p, t.toLong()); n++ }
        assertEquals(257, n)
        assertEquals(78.125, m.batteryPct, 1e-6)
        assertEquals(0.0, m.lostPct)
        val s = MuseSnap().also { m.snap(it, 3000) }
        assertTrue(s.rel[Band.ALPHA.ordinal] > 0.8)
        assertTrue(sqrt(s.eeg[0].map { it * it }.average()) > 5)
    }

    @Test
    fun theDemoBandTellsItsStoryThroughTheRealPipeline() {
        val demo = MuseDemo()
        val m = Muse()
        val evs = ArrayList<Muse.Event>()
        val s = MuseSnap()
        var calmOpen = 0.0
        var calmClosed = 0.0
        var allGoodSeen = false
        // two 40 s loops, 20 ms steps; the baseline is learned in the first 30 s
        for (step in 1..4000) {
            val t = step * 0.02
            demo.until(t) { u, p -> m.feed(u, p, (t * 1000).toLong(), evs) }
            if (step % 50 == 0) { m.snap(s, (t * 1000).toLong()); if (s.allGood) allGoodSeen = true }
            if (step == 2250) calmOpen = m.eeg.calm      // 45 s: eyes open
            if (step == 3450) calmClosed = m.eeg.calm    // 69 s: eyes closed since 55 s
        }
        val names = evs.map { it.name }
        assertTrue(allGoodSeen, "fit never good")
        assertTrue(names.count { it == "blink" || it == "double_blink" } >= 6, "blinks: $names")
        assertTrue("clench" in names, "no clench: ${names.distinct()}")
        assertTrue("nod" in names, "no nod: ${names.distinct()}")
        assertTrue(calmClosed > calmOpen + 0.3, "calm open $calmOpen closed $calmClosed")
        assertEquals(64.0, m.heart.bpm, 4.0)
        assertEquals(0.0, m.lostPct)
        assertEquals(82.0, m.batteryPct, 0.1)
    }
}
