package io.github.bogdanr.polyorama.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Room sound plan, phases 1–2: the setup codec, panning, bass management, upmix, effects. */
class RoomSoundTest {
    private val rate = 48_000
    private val unit = "abc123"

    private fun sine(f: Double, n: Int, from: Int = 0) = FloatArray(n) { (0.5 * sin(2 * PI * f * (from + it) / rate)).toFloat() }

    /** RMS per channel of [blocks] blocks of [src] through [mix], after the filters settle. */
    private fun run(mix: RoomMix, blocks: Int = 40, n: Int = 960, feed: (RoomMix, Int) -> Unit): DoubleArray {
        val sum = DoubleArray(Ch.entries.size)
        var counted = 0
        for (b in 0 until blocks) {
            mix.clear(n)
            feed(mix, b * n)
            val out = mix.finish(n)
            if (b >= blocks / 2) { for (c in Ch.entries.indices) sum[c] += RoomMix.rms(out[c], 0, n).let { it * it }; counted++ }
        }
        return DoubleArray(sum.size) { kotlin.math.sqrt(sum[it] / counted) }
    }

    private fun flat() = SoundSetup.usbOn(unit).copy(masterDb = 0.0)

    @Test
    fun encodeDecodeRoundTrip() {
        val s = SoundSetup.usbOn(unit).copy(crossoverHz = 90.0, music = MusicMode.MATRIX, by = "web",
            speakers = SoundSetup.usbOn(unit).speakers.map { if (it.ch == Ch.C) it.copy(on = false) else if (it.ch == Ch.RR) it.copy(trimDb = -3.0, distM = 1.8, invert = true) else it })
        assertEquals(s, SoundSetup.parse(s.encode()))
        assertEquals(s, SoundSetup.decode(s.encode()))
        assertNull(SoundSetup.decode("garbage"))
    }

    @Test
    fun parseRejectsBadSetups() {
        val ok = SoundSetup.usbOn(unit).encode()
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse(ok.replace("\"crossover\":120", "\"crossover\":20")) }
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse(ok.replace("\"index\":1", "\"index\":0")) } // FL and FR on one wire
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse(ok.replaceFirst("\"out\":\"usb\",\"index\":0", "\"out\":\"jack\",\"index\":0")) } // two outputs on one unit
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse(ok.replace("\"index\":5", "\"index\":9")) }
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse("""{"speakers":[{"ch":"XX"}]}""") }
        // Missing speakers are off; a split over jacks is fine (one output per unit).
        val split = SoundSetup.parse("""{"speakers":[
            {"ch":"FL","feed":{"unit":"a","out":"jack","index":0}},{"ch":"FR","feed":{"unit":"a","out":"jack","index":1}},
            {"ch":"C","feed":{"unit":"b","out":"jack","index":0}},{"ch":"LFE","feed":{"unit":"b","out":"jack","index":1}}]}""")
        assertTrue(!split.on(Ch.RL) && split.on(Ch.LFE))
        assertEquals(listOf(Ch.C, Ch.LFE), split.feedsOf("b").map { it.first })
        assertEquals(setOf("a", "b"), split.units())
    }

    @Test
    fun distancesBecomeDelaysAndLevels() {
        val s = flat().let { b -> b.copy(speakers = b.speakers.map { if (it.ch == Ch.RL) it.copy(distM = 1.5) else it }) }
        val d = s.delaysMs()
        assertEquals((2.5 - 1.5) / 343 * 1000, d[Ch.RL.ordinal], 1e-9)
        assertEquals(0.0, d[Ch.FL.ordinal], 1e-9)
        assertEquals(1.5 / 2.5, s.gains()[Ch.RL.ordinal], 1e-9)
        assertEquals(1.0, s.gains()[Ch.FL.ordinal], 1e-9)
    }

    @Test
    fun panningIsConstantPowerAndFollowsTheAngle() {
        val sp = SoundSetup().speakers.filter { !it.ch.isLfe }.map { it.ch to it.az }
        for (az in -180..180 step 7) {
            val g = Pan.gains(az.toDouble(), sp)
            assertEquals(1.0, g.sumOf { it * it }, 1e-9, "energy at $az")
            assertEquals(0.0, g[Ch.LFE.ordinal])
        }
        assertEquals(1.0, Pan.gains(30.0, sp)[Ch.FR.ordinal], 1e-9)
        assertEquals(1.0, Pan.gains(0.0, sp)[Ch.C.ordinal], 1e-9)
        val back = Pan.gains(180.0, sp)
        assertEquals(back[Ch.RL.ordinal], back[Ch.RR.ordinal], 1e-9)
        val left = Pan.gains(-70.0, sp)
        assertTrue(left[Ch.FL.ordinal] > 0.5 && left[Ch.RL.ordinal] > 0.5 && left[Ch.FR.ordinal] == 0.0)
    }

    @Test
    fun bassGoesToTheSubAndTheRestStaysPut() {
        val mix = RoomMix(rate).apply { setup = flat() }
        val low = run(mix) { m, at -> m.addDirect(Ch.FL, sine(40.0, 960, at), 960, 1.0) }
        assertTrue(low[Ch.LFE.ordinal] > 0.3, "40 Hz on the sub: ${low.toList()}")
        assertTrue(low[Ch.FL.ordinal] < 0.02, "40 Hz off the satellite: ${low.toList()}")
        val mix2 = RoomMix(rate).apply { setup = flat() }
        val high = run(mix2) { m, at -> m.addDirect(Ch.FL, sine(1000.0, 960, at), 960, 1.0) }
        assertEquals(0.5 / kotlin.math.sqrt(2.0), high[Ch.FL.ordinal], 0.01)
        assertTrue(high[Ch.LFE.ordinal] < 0.005)
        // At the crossover the two halves add back to the input (Linkwitz-Riley: in phase, -6 dB each).
        val mix3 = RoomMix(rate).apply { setup = flat().copy(crossoverHz = 100.0) }
        var sum = 0.0; var n = 0
        for (b in 0 until 40) {
            mix3.clear(960); mix3.addDirect(Ch.FL, sine(100.0, 960, b * 960), 960, 1.0)
            val o = mix3.finish(960)
            if (b >= 20) for (i in 0 until 960) { val y = (o[Ch.FL.ordinal][i] + o[Ch.LFE.ordinal][i]).toDouble(); sum += y * y; n++ }
        }
        assertEquals(0.5 / kotlin.math.sqrt(2.0), kotlin.math.sqrt(sum / n), 0.01)
    }

    @Test
    fun missingSpeakersFoldIntoTheirNeighbours() {
        val noCentre = flat().let { b -> b.copy(speakers = b.speakers.map { if (it.ch == Ch.C || it.ch == Ch.LFE) it.copy(on = false) else it }) }
        val mix = RoomMix(rate).apply { setup = noCentre }
        val r = run(mix) { m, at -> m.addDirect(Ch.C, sine(1000.0, 960, at), 960, 1.0); m.addDirect(Ch.LFE, sine(40.0, 960, at), 960, 1.0) }
        assertEquals(0.0, r[Ch.C.ordinal], 1e-9)
        assertEquals(0.0, r[Ch.LFE.ordinal], 1e-9)
        assertTrue(r[Ch.FL.ordinal] > 0.3 && abs(r[Ch.FL.ordinal] - r[Ch.FR.ordinal]) < 1e-6)
    }

    @Test
    fun stereoMusicSpreadsByMode() {
        fun music(mode: MusicMode) = run(RoomMix(rate).apply { setup = flat().copy(music = mode) }) { m, at ->
            m.addStereo(sine(1000.0, 960, at), FloatArray(960), 960, 1.0)
        }
        val st = music(MusicMode.STEREO)
        assertTrue(st[Ch.FL.ordinal] > 0.3 && st[Ch.RL.ordinal] < 1e-6 && st[Ch.FR.ordinal] < 1e-6)
        val wide = music(MusicMode.WIDE)
        assertTrue(wide[Ch.RL.ordinal] > 0.1 && wide[Ch.RL.ordinal] < wide[Ch.FL.ordinal] && wide[Ch.RR.ordinal] < 1e-6)
        val mx = music(MusicMode.MATRIX)
        assertTrue(mx[Ch.C.ordinal] > 0.05 && mx[Ch.RL.ordinal] > 0.05 && mx[Ch.RR.ordinal] > 0.05)
    }

    @Test
    fun limiterKeepsTheOutputInRange() {
        val mix = RoomMix(rate).apply { setup = flat() }
        for (b in 0 until 10) {
            mix.clear(960)
            val loud = FloatArray(960) { (3 * sin(2 * PI * 60 * (b * 960 + it) / rate)).toFloat() }
            for (c in Ch.MAINS) mix.addDirect(c, loud, 960, 1.0)
            val o = mix.finish(960)
            for (c in o) for (i in 0 until 960) assertTrue(abs(c[i]) <= 1.0f)
        }
        assertTrue(mix.limiter < 0.5)
    }

    @Test
    fun effectsAreDeterministicAndLandWhereAsked() {
        val f = Fx(42, "whoosh", 1000, az = -90.0, toAz = 90.0, durS = 1.0)
        assertEquals(f, Fx.decode(Fx.encode(f)))
        assertNull(Fx.decode("1 nope 2 0 - 0 1 1 -"))
        fun render(): Array<FloatArray> {
            val mix = RoomMix(rate).apply { setup = flat() }
            val fp = FxPlayer(rate).apply { add(f) }
            val all = Array(Ch.entries.size) { FloatArray(rate * 2) }
            var pos = fp.sampleAt(900)
            var k = 0
            while (k + 960 <= all[0].size) {
                mix.clear(960); fp.render(mix, pos, 960)
                val o = mix.finish(960)
                for (c in all.indices) System.arraycopy(o[c], 0, all[c], k, 960)
                pos += 960; k += 960
            }
            assertTrue(fp.idle)
            return all
        }
        val a = render(); val b = render()
        for (c in a.indices) assertTrue(a[c].contentEquals(b[c]), "channel $c differs between two renders")
        // Silence before its start (100 ms in), left early, right late.
        assertEquals(0.0, RoomMix.rms(a[Ch.FL.ordinal], 0, 4800), 1e-9)
        val early = 4800 + 9600; val late = 4800 + 38400
        assertTrue(RoomMix.rms(a[Ch.RL.ordinal], early, 2400) + RoomMix.rms(a[Ch.FL.ordinal], early, 2400) > 3 * RoomMix.rms(a[Ch.FR.ordinal], early, 2400))
        assertTrue(RoomMix.rms(a[Ch.FR.ordinal], late, 2400) + RoomMix.rms(a[Ch.RR.ordinal], late, 2400) > 3 * RoomMix.rms(a[Ch.FL.ordinal], late, 2400))
    }

    @Test
    fun speakerWalkPlaysOneChannelAtATime() {
        val walk = Fx.walk(1, 0, flat())
        assertEquals(listOf(Ch.FL, Ch.C, Ch.FR, Ch.RR, Ch.RL, Ch.LFE), walk.map { it.ch })
        val mix = RoomMix(rate).apply { setup = flat() }
        val fp = FxPlayer(rate).apply { walk.forEach { add(it) } }
        // Half a second into the third step: only FR sounds.
        val at = fp.sampleAt(walk[2].atMs + 500)
        var pos = 0L
        while (pos < at) { mix.clear(960); fp.render(mix, pos, 960); mix.finish(960); pos += 960 }
        mix.clear(960); fp.render(mix, pos, 960)
        val o = mix.finish(960)
        val fr = RoomMix.rms(o[Ch.FR.ordinal], 0, 960)
        assertTrue(fr > 0.01, "FR $fr")
        // The others silent; the sub only gets the band's tail below the crossover (< -30 dB).
        for (c in Ch.entries) if (c != Ch.FR) assertTrue(RoomMix.rms(o[c.ordinal], 0, 960) < if (c.isLfe) fr / 30 else 1e-6, "$c")
        assertNotNull(Ch.of("lfe"))
    }
}
