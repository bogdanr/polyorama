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

    /** VMS-1's "Where" and "How wide" for one instrument: a point at an angle, the whole room, and the blend between. */
    @Test fun `a placed sound is a point, the whole room, or between, at the same power`() {
        val tone = sine(1000.0, 48_000)
        fun placed(az: Double, width: Double) = run(RoomMix(rate).apply { setup = flat() }) { m, at -> m.addPlaced(tone.copyOfRange(at, at + 960), 960, az, width, 1.0) }
        fun power(x: DoubleArray) = Ch.MAINS.sumOf { x[it.ordinal] * x[it.ordinal] }
        val point = placed(30.0, 0.0)
        assertTrue(point[Ch.FR.ordinal] > 0.3 && Ch.MAINS.filter { it != Ch.FR }.all { point[it.ordinal] < 0.01 }, "a point at the right front speaker: ${point.toList()}")
        val room = placed(30.0, 1.0)
        val levels = Ch.MAINS.map { room[it.ordinal] }
        assertTrue(levels.max() / levels.min() < 1.05, "the whole room: every speaker alike, wherever it was: $levels")
        val between = placed(30.0, 0.5)
        assertTrue(between[Ch.FR.ordinal] > between[Ch.RL.ordinal] * 2 && between[Ch.RL.ordinal] > 0.05, "half wide: everywhere, most where it is: ${between.toList()}")
        for (x in listOf(room, between)) assertEquals(power(point), power(x), power(point) * 0.05, "as loud whatever its width")
        // a pair of speakers: the knob is a pan, left to right, with nothing behind
        val pair = RoomMix(rate).apply { setup = flat().let { f -> f.copy(speakers = f.speakers.map { it.copy(on = it.ch == Ch.FL || it.ch == Ch.FR || it.ch.isLfe) }) } }
        assertEquals(-30.0, pair.azOf(0.0), 1e-9); assertEquals(0.0, pair.azOf(0.5), 1e-9); assertEquals(30.0, pair.azOf(1.0), 1e-9)
        // around the room: the middle is the front, the ends are behind
        val around = RoomMix(rate).apply { setup = flat() }
        assertEquals(0.0, around.azOf(0.5), 1e-9); assertEquals(-90.0, around.azOf(0.25), 1e-9); assertEquals(180.0, kotlin.math.abs(around.azOf(1.0)), 1e-9)
    }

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

    // ---- The new Sound page (plan room-sound-v2, RS1): probe, spoken names, levels by ear ----

    @Test fun `the probe is bursts of full-range noise that a sub and a small speaker both get`() {
        val v = FxSynth.Voice(Fx(1, "probe", 0, durS = 3.0), rate)
        val mono = FloatArray(rate * 3); val sub = FloatArray(rate * 3)
        v.render(mono, sub, 0, mono.size)
        assertTrue(v.done)
        val on = RoomMix.rms(mono, (0.05 * rate).toInt(), (0.3 * rate).toInt())
        val off = RoomMix.rms(mono, ((FxSynth.PROBE_ON_S + 0.02) * rate).toInt(), (0.1 * rate).toInt())
        assertTrue(on in 0.03..0.12, "about -24 dBFS while it sounds: $on")
        assertTrue(off < 1e-6, "silent between the bursts: $off")
        // Below 100 Hz and above 1 kHz both carry sound.
        val lp = Lr4(100.0, rate, false); val hp = Lr4(1000.0, rate, true)
        val low = FloatArray(mono.size) { lp.process(mono[it].toDouble()).toFloat() }
        val high = FloatArray(mono.size) { hp.process(mono[it].toDouble()).toFloat() }
        assertTrue(RoomMix.rms(low, rate, rate) > 0.008, "bass for the sub")
        assertTrue(RoomMix.rms(high, rate, rate) > 0.008, "treble for a satellite")
    }

    @Test fun `comparing two speakers plays the reference first, then the other, in turn`() {
        val list = Fx.compare(10, 1000, Ch.FL, Ch.C, rounds = 2, stepS = 1.0)
        assertEquals(listOf(Ch.FL, Ch.C, Ch.FL, Ch.C), list.map { it.ch })
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L), list.map { it.atMs })
        assertTrue(list.all { it.sound == "pink" && it.lengthS < 1.0 })
        assertEquals(4, list.map { it.id }.toSet().size)
    }

    @Test fun `a clip plays in its own channel from its own sample, across blocks, once`() {
        val mix = RoomMix(rate).apply { setup = SoundSetup.usbOn(unit).copy(masterDb = 0.0, crossoverHz = 40.0) }
        val p = ClipPlayer()
        val pcm = sine(1000.0, 2000)
        p.add(Clip(7, pcm, atSample = 1500, ch = Ch.RL))
        p.add(Clip(7, pcm, atSample = 1500, ch = Ch.RL)) // the same clip twice is one clip
        assertEquals(1, p.count)
        val heard = FloatArray(4800)
        for (b in 0 until 5) {
            mix.clear(960); p.render(mix, b * 960L, 960)
            System.arraycopy(mix.bus[Ch.RL.ordinal], 0, heard, b * 960, 960)
            assertTrue(Ch.entries.filter { it != Ch.RL }.all { c -> mix.bus[c.ordinal].take(960).all { it == 0f } })
        }
        assertTrue(p.idle)
        assertTrue(heard.take(1500).all { it == 0f } && heard.drop(3500).all { it == 0f })
        for (i in 0 until 2000) assertEquals(pcm[i], heard[1500 + i])
    }

    @Test fun `a recording is cut to its sound, levelled and brought to the output rate`() {
        val src = ShortArray(22050) { i -> if (i in 5000 until 16025) (8000 * sin(2 * PI * 440 * i / 22050.0)).toInt().toShort() else 0 }
        val out = ClipPlayer.prepare(src, 22050, 48000, peak = 0.4)
        val seconds = out.size / 48000.0
        assertTrue(seconds in 0.5..0.56, "0.5 s of sound and a little air, not the second of silence: $seconds")
        assertEquals(0.4, out.maxOf { abs(it) }.toDouble(), 0.01)
        assertEquals(0f, out.first()); assertTrue(abs(out.last()) < 0.01f)
        assertEquals(0, ClipPlayer.prepare(ShortArray(1000), 22050, 48000).size)
    }

    // ---- Bass tools and effects (plan room-sound-v2, RS2-RS3) ----

    /** The strongest frequency of [x] around sample [at], by zero crossings over a short window. */
    private fun pitch(x: FloatArray, at: Int, span: Int): Double {
        var n = 0
        for (i in at + 1 until at + span) if (x[i - 1] < 0 && x[i] >= 0) n++
        return n * rate.toDouble() / span
    }

    @Test fun `a sweep glides from one frequency to the other, the same time per octave`() {
        val v = FxSynth.Voice(Fx(1, "sweep", 0, az = 20.0, toAz = 160.0, durS = 6.0, ch = Ch.LFE, raw = true), rate)
        val mono = FloatArray(rate * 6); val sub = FloatArray(rate * 6)
        v.render(mono, sub, 0, mono.size)
        assertEquals(40.0, pitch(mono, 2 * rate - rate / 4, rate / 2), 4.0)    // a third of the way: one octave up
        assertEquals(80.0, pitch(mono, 4 * rate - rate / 4, rate / 2), 6.0)
        assertEquals(40.0, FxSynth.sweepHz(20.0, 160.0, 1.0 / 3), 0.01)
        assertEquals(FxSynth.TONE_LEVEL, mono.maxOf { abs(it) }.toDouble(), 0.01)
        val steady = FxSynth.Voice(Fx(2, "sine", 0, az = 48.0, durS = 2.0, ch = Ch.LFE), rate)
        val m2 = FloatArray(rate * 2); steady.render(m2, FloatArray(rate * 2), 0, m2.size)
        assertEquals(48.0, pitch(m2, rate / 2, rate), 1.5)
    }

    @Test fun `a raw sound goes past the crossover, an ordinary one through it`() {
        val setup = SoundSetup.usbOn(unit).copy(masterDb = 0.0, crossoverHz = 120.0)
        val low = sine(50.0, 960 * 40)
        val managed = run(RoomMix(rate).apply { this.setup = setup }) { mix, from -> mix.addDirect(Ch.FL, low.copyOfRange(from, from + 960), 960, 1.0) }
        val raw = run(RoomMix(rate).apply { this.setup = setup }) { mix, from -> mix.addRaw(Ch.FL, low.copyOfRange(from, from + 960), 960, 1.0) }
        assertTrue(managed[Ch.FL.ordinal] < 0.03 && managed[Ch.LFE.ordinal] > 0.3, "50 Hz for the front left goes to the sub: ${managed.toList()}")
        assertTrue(raw[Ch.FL.ordinal] > 0.3 && raw[Ch.LFE.ordinal] < 0.001, "raw: the front left plays it alone: ${raw.toList()}")
    }

    @Test fun `a cut makes the sub play one note softer and leaves its neighbours`() {
        val base = SoundSetup.usbOn(unit).copy(masterDb = 0.0)
        fun level(setup: SoundSetup, hz: Double): Double {
            val x = sine(hz, 960 * 60)
            return run(RoomMix(rate).apply { this.setup = setup }, blocks = 60) { mix, from -> mix.addRaw(Ch.LFE, x.copyOfRange(from, from + 960), 960, 1.0) }[Ch.LFE.ordinal]
        }
        val cut = base.copy(subCuts = listOf(Cut(48.0, -9.0, 5.0)))
        assertEquals(-9.0, 20 * kotlin.math.log10(level(cut, 48.0) / level(base, 48.0)), 0.6)
        assertEquals(0.0, 20 * kotlin.math.log10(level(cut, 90.0) / level(base, 90.0)), 0.7)
        val limited = base.copy(subLowHz = 35.0)
        assertTrue(20 * kotlin.math.log10(level(limited, 20.0) / level(base, 20.0)) < -15, "nothing much below the lowest note")
        assertEquals(0.0, 20 * kotlin.math.log10(level(limited, 70.0) / level(base, 70.0)), 1.0)
    }

    @Test fun `the sub's cuts and lowest note are kept in the setup, sorted and bounded`() {
        val s = SoundSetup.parse(SoundSetup.usbOn(unit).copy(subCuts = listOf(Cut(63.0, -9.0, 4.0), Cut(41.0)), subLowHz = 30.0).encode())
        assertEquals(listOf(Cut(41.0, -6.0, 5.0), Cut(63.0, -9.0, 4.0)), s.subCuts)
        assertEquals(30.0, s.subLowHz)
        assertEquals(emptyList(), SoundSetup.parse("""{"speakers":[]}""").subCuts)
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse("""{"speakers":[],"sub_cuts":[{"hz":900}]}""") }
        assertFailsWith<IllegalArgumentException> { SoundSetup.parse("""{"speakers":[],"sub_low":5}""") }
    }

    @Test fun `a raw effect says so between units, an ordinary one reads as before`() {
        val f = Fx(5, "sweep", 1000, az = 20.0, toAz = 160.0, durS = 24.0, ch = Ch.LFE, raw = true)
        assertEquals(f, Fx.decode(Fx.encode(f)))
        assertEquals(9, Fx.encode(f.copy(raw = false)).split(' ').size)
        assertEquals(f.copy(raw = false), Fx.decode(Fx.encode(f.copy(raw = false))))
    }

    @Test fun `a level changed under a sound does not restart the crossover`() {
        val mix = RoomMix(rate).apply { setup = SoundSetup.usbOn(unit).copy(masterDb = 0.0) }
        val x = sine(60.0, 960 * 12)
        var jump = 0.0
        var last = 0f
        for (b in 0 until 12) {
            if (b == 6) mix.setup = mix.setup.copy(speakers = mix.setup.speakers.map { if (it.ch == Ch.C) it.copy(trimDb = -3.0) else it })
            mix.clear(960); mix.addDirect(Ch.FL, x.copyOfRange(b * 960, b * 960 + 960), 960, 1.0)
            val out = mix.finish(960)[Ch.LFE.ordinal]
            if (b >= 5) for (i in 0 until 960) { jump = maxOf(jump, abs(out[i] - last).toDouble()); last = out[i] } else last = out[959]
        }
        assertTrue(jump < 0.01, "the sub's 60 Hz stays smooth across the change: $jump")
    }

    @Test fun `the heartbeat rings low and long, and thunder's weight is in the bass`() {
        fun render(sound: String, secs: Int): Pair<FloatArray, FloatArray> {
            val v = FxSynth.Voice(Fx(3, sound, 0), rate)
            val mono = FloatArray(rate * secs); val sub = FloatArray(rate * secs)
            v.render(mono, sub, 0, mono.size)
            return mono to sub
        }
        val (hm, hs) = render("heartbeat", 4)
        // 80 ms into the first thump the sub still sounds (the old one had died to a click by then).
        assertTrue(RoomMix.rms(hs, (0.07 * rate).toInt(), (0.03 * rate).toInt()) > 0.15, "the thump rings")
        assertTrue(pitch(hs, (0.03 * rate).toInt(), (0.1 * rate).toInt()) in 35.0..65.0, "deep: 40-60 Hz")
        assertTrue(RoomMix.rms(hs, (0.6 * rate).toInt(), (0.2 * rate).toInt()) < 0.01, "quiet between beats")
        assertTrue(hm.maxOf { abs(it) } < 0.9 && hs.maxOf { abs(it) } < 1.0)
        // Thunder, a close strike (plan room-sound-v2, RS3d): it hits at once and stays loud for a quarter of a
        // second, the weight is 45-700 Hz with a strong sub, little above 1.4 kHz, and the roll goes on for seconds.
        val (tm, ts) = render("thunder", 7)
        fun band(lo: Double, hi: Double, from: Int, n: Int): Double {
            val l = Lr4(hi, rate, false); val h = Lr4(lo, rate, true)
            val y = FloatArray(tm.size) { l.process(h.process(tm[it].toDouble())).toFloat() }
            return RoomMix.rms(y, from, n)
        }
        val loud = RoomMix.rms(tm, 0, rate)
        assertTrue(loud in 0.2..0.42 && tm.maxOf { abs(it) } <= 0.93f, "loud without peaks: rms $loud peak ${tm.maxOf { abs(it) }}")
        assertTrue(RoomMix.rms(tm, rate / 40, rate / 40) > 0.6 * loud, "it hits at once: ${RoomMix.rms(tm, rate / 40, rate / 40)} 25-50 ms in")
        val hold = (1 until 5).map { RoomMix.rms(tm, it * rate / 20, rate / 20) }
        assertTrue(hold.min() > 0.5 * loud, "and stays: 50-250 ms $hold against $loud")
        val all = RoomMix.rms(tm, rate, rate * 3 / 2)
        assertTrue(band(45.0, 700.0, rate, rate * 3 / 2) > 0.75 * all, "the roll's weight is 45-700 Hz")
        val high = band(1400.0, 12000.0, rate, rate * 3 / 2)
        assertTrue(high < 0.2 * all && high > 0.01 * all, "a little above 1.4 kHz, never hiss: $high of $all")
        val late = RoomMix.rms(tm, rate * 9 / 2, rate / 2)
        assertTrue(late > loud * 0.03 && late < loud * 0.7, "still rolling at 4.5 s, softer: $late of $loud")
        // The level wanders: tenth-of-a-second pieces between 1 and 4.5 s differ by more than 6 dB.
        val pieces = (10 until 45).map { RoomMix.rms(tm, it * rate / 10, rate / 10) }
        assertTrue(pieces.max() / pieces.min() > 2.0, "peals and flutter: ${pieces.min()}..${pieces.max()}")
        val subLoud = RoomMix.rms(ts, 0, rate)
        assertTrue(subLoud in 0.12..0.4 && ts.maxOf { abs(it) } <= 0.96f, "the sub takes the shock: rms $subLoud peak ${ts.maxOf { abs(it) }}")
        assertTrue(abs(tm.last()) < 0.01f && abs(ts.last()) < 0.01f, "it ends in silence")
        // The same on every unit: an effect that leaves from two projectors must be one sound.
        val (tm2, _) = render("thunder", 7)
        assertTrue(tm.contentEquals(tm2))
    }

    @Test fun `a channel left silent is left out, and comes back whole`() {
        val setup = SoundSetup.usbOn(unit).copy(masterDb = 0.0)
        val x = sine(400.0, 960 * 120)
        fun play(mix: RoomMix, b: Int, ch: Ch) { mix.clear(960); mix.addDirect(ch, x.copyOfRange(b * 960, b * 960 + 960), 960, 1.0) }
        val mix = RoomMix(rate).apply { this.setup = setup }
        // Front left plays for 10 blocks, then nothing for a second and a half, then the rear right.
        for (b in 0 until 10) { play(mix, b, Ch.FL); mix.finish(960) }
        var tail = 0.0
        for (b in 10 until 85) { mix.clear(960); val out = mix.finish(960); if (b > 10 + RoomMix.QUIET_BLOCKS + 1) for (c in out) tail = maxOf(tail, c.take(960).maxOf { abs(it) }.toDouble()) }
        assertEquals(0.0, tail, "silence is silence once the filters have rung out")
        val fresh = RoomMix(rate).apply { this.setup = setup }
        var diff = 0.0
        for (b in 85 until 100) {
            play(mix, b, Ch.RR); play(fresh, b, Ch.RR)
            val a = mix.finish(960); val f = fresh.finish(960)
            for (c in a.indices) for (i in 0 until 960) diff = maxOf(diff, abs(a[c][i] - f[c][i]).toDouble())
        }
        assertTrue(diff < 1e-4, "after the pause it sounds as a mix that never played: $diff")
    }

    @Test fun `a voice clip keeps its level at the output rate and can be stopped`() {
        val src = ShortArray(22050) { (16384 * sin(2 * PI * 300 * it / 22050.0)).toInt().toShort() }
        val out = ClipPlayer.resample(src, 22050, 48000, 0.5)
        assertEquals(48000, out.size)
        assertEquals(0.25, out.maxOf { abs(it) }.toDouble(), 0.01)
        assertEquals(0, ClipPlayer.resample(ShortArray(0), 22050, 48000).size)
        val p = ClipPlayer()
        p.add(Clip(1, out, 0, Ch.C)); p.add(Clip(2, out, 0, Ch.C))
        p.cancel(1)
        assertEquals(1, p.count)
    }

    @Test fun `the rears' late share of stereo is not the sub's`() {
        // 12 ms late is half a turn at 41.7 Hz: added to the sub it took 8 dB off the bass there.
        fun sub(mode: MusicMode): Double {
            val mix = RoomMix(48000, 960).apply { setup = SoundSetup(music = mode, crossoverHz = 100.0, masterDb = 0.0) }
            val l = FloatArray(960); var e = 0.0
            for (b in 0 until 100) {
                for (i in 0 until 960) l[i] = (0.25 * sin(2 * PI * 41.7 * (b * 960 + i) / 48000)).toFloat()
                mix.clear(960); mix.addStereo(l, l, 960, 1.0)
                val out = mix.finish(960)
                if (b >= 50) e += RoomMix.rms(out[Ch.LFE.ordinal], 0, 960)
            }
            return e / 50
        }
        val plain = sub(MusicMode.STEREO)
        assertEquals(plain, sub(MusicMode.WIDE), plain * 0.01)
        assertEquals(plain, sub(MusicMode.MATRIX), plain * 0.01)
        // A pair alone gets no late copy of itself.
        val mix = RoomMix(48000, 960).apply { setup = SoundSetup(speakers = Ch.entries.map { Speaker(it, on = it == Ch.FL || it == Ch.FR) }, music = MusicMode.WIDE, masterDb = 0.0) }
        val l = FloatArray(960) { if (it == 0) 0.5f else 0f }
        mix.clear(960); mix.addStereo(l, l, 960, 1.0)
        val out = mix.finish(960)
        assertEquals(1, out[Ch.FL.ordinal].count { it != 0f })
    }
}
