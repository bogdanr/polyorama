package io.github.bogdanr.polyorama.core.vms

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VmsBassTest {
    /** The C header the native test verifies on rendered audio, with adjacent string literals joined. */
    private fun header(): String {
        val f = listOf("../synth/src/test/native/vms_recipes.h", "synth/src/test/native/vms_recipes.h").map { File(it) }.first { it.exists() }
        return f.readText().replace(Regex("\"\\s*\\\\\\s*\\n\\s*\""), "").replace(Regex("\"\\s*\\n\\s*\""), "")
    }

    @Test fun wireStringsAreTheVerifiedOnes() {
        val h = header()
        assertTrue(h.contains("\"" + BassVoice.INIT + "\""), "bass init differs from vms_recipes.h")
        assertTrue(h.contains("#define VMS_BASS_NOTE_ON  \"i48m0Zi48n%dl%.2fZ\""))
        assertEquals("i48m0Zi48n33l0.60Z", BassVoice.noteOn(33))
        assertEquals("i48m0Zi48n33l1.00Z", BassVoice.noteOn(33, accent = true))
        assertTrue(h.contains("#define VMS_BASS_SLIDE    \"i48m%dZi48n%dZ\""))
        assertEquals("i48m60Zi48n36Z", BassVoice.slide(36, 60))
        assertTrue(h.contains("#define VMS_BASS_NOTE_OFF \"" + BassVoice.NOTE_OFF + "\""))
        assertTrue(h.contains("\"i48v2a%.3fZi48v3a%.3fZ\""))
        assertEquals("i48v2a0.660Zi48v3a0.440Z", BassVoice.wave(0.66, 0.44))
        assertTrue(h.contains("\"i48v0F%.1fZ\"") && h.contains("\"i48v0R%.2fZ\"") && h.contains("\"i48v0F,,,,%.2fZ\""))
        assertEquals("i48v0F345.5Z", BassVoice.cutoff(345.52))
        assertTrue(h.contains("\"i48v0A%dZ\"") && h.contains("\"i48v0A,,%dZ\"") && h.contains("\"i48v0A,,,%.3fZ\"") && h.contains("\"i48v0A,,,,%dZ\""))
        assertEquals("i48v2f880.00,1Zi48v3f883.00,1Zi48v4f440.00,1Z", BassVoice.octave(1))
        assertTrue(h.contains("\"y%dV1x0,0,0k0GC0GF0GH0h0Zy%dM0.3,250,1300,0.4,0.3Zy%dM0Z\""))
        assertEquals(BassVoice.FX_INIT, "y%dV1x0,0,0k0GC0GF0GH0h0Zy%dM0.3,250,1300,0.4,0.3Zy%dM0Z".replace("%d", "5"))
        // the volume the instrument's buses are played at is the one the native test measures the mix at
        assertTrue(h.contains("#define VMS_MIX         ${VmsInstrument.BUS_VOLUME}.0"))
        val port = object : SynthPort {
            val sent = ArrayList<String>()
            override fun send(wire: String) { sent.add(wire) }
            override fun sendAt(atMs: Long, wire: String) { sent.add(wire) }
            override fun nowMs() = 5000L
            override fun heardMs() = 5000L
            override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = 0; return 0 }
            override fun tapsSelect(bus: Int) = Unit
            override val sampleRate = 48000
        }
        val v = VmsInstrument(port).also { it.init() }
        assertEquals("y4V4Zy5V4Zy7V4Zy6V4Z", port.sent.last { it.contains("V") && !it.contains("x0") && !it.contains("iV") }, "after the buses are set up, each is given the instrument's volume")
        assertTrue(port.sent.indexOf("y4V4Zy5V4Zy7V4Zy6V4Z") > port.sent.indexOf(BassVoice.FX_INIT))
        v.leave()
        assertEquals("y4V1Zy5V1Zy7V1Zy6V1Z", port.sent.last(), "leaving, the buses are the engine's own again")
    }

    @Test fun numbersNeverUseAnExponent() {
        val s = BassSettings()
        for (p in BassParam.values()) for (n in listOf(0.0, 0.001, 0.5, 1.0)) {
            s.setNorm(p, n)
            assertTrue(!s.wire(p).contains(Regex("[0-9][eE][-+0-9]")), "${p.name} at $n: ${s.wire(p)}")
        }
    }

    @Test fun handlesMoveValuesBetweenTheirLimits() {
        val s = BassSettings()
        assertNotNull(s.setNorm(BassParam.CUTOFF, 1.0)); assertEquals(6000.0, s[BassParam.CUTOFF], 1e-6)
        assertNull(s.setNorm(BassParam.CUTOFF, 1.0), "an unchanged value sends nothing")
        s.setNorm(BassParam.CUTOFF, 0.0); assertEquals(60.0, s[BassParam.CUTOFF], 1e-6)
        s.setNorm(BassParam.CUTOFF, 0.5); assertEquals(600.0, s[BassParam.CUTOFF], 1e-3)   // logarithmic: the geometric middle
        assertEquals(0.5, s.norm(BassParam.CUTOFF), 1e-9)
        s.setNorm(BassParam.OCTAVE, 0.8); assertEquals(1.0, s[BassParam.OCTAVE])
        assertEquals("600 Hz", s.text(BassParam.CUTOFF))
        // struck at velocity 0.6 the filter rests 1.2 octaves above the setting, and starts 4 more above that
        s.setNorm(BassParam.ENV_AMOUNT, 4.0 / 6)
        assertEquals(600 * Math.pow(2.0, 1.2), s.cutoffAt(1000.0), 1e-6)
        assertEquals(600 * Math.pow(2.0, 5.2), s.cutoffAt(2.0), 1e-6)
    }

    @Test fun openLoudnessFollowsTheOscillatorLevels() {
        val s = BassSettings()
        s.setNorm(BassParam.WAVE, 1.0); s.setNorm(BassParam.SUB, 0.0)          // a saw alone, level 1.1
        assertEquals(0.8 * 0.6 * 1.1 / Math.sqrt(3.0), s.openLoudness(), 1e-9)
        s.setNorm(BassParam.WAVE, 0.0)                                          // a square alone, level 1.1
        assertEquals(0.8 * 0.6 * 1.1, s.openLoudness(), 1e-9)
    }

    /** A saw at 55 Hz plus a square one octave below, as the bass makes them. */
    private fun bassLike(n: Int, offset: Int, rate: Int = 48000): FloatArray = FloatArray(n) { i ->
        val t = (i + offset).toDouble() / rate
        var v = 0.0
        for (k in 1..200) v += -sin(2 * PI * 55.0 * k * t) / k * 2 / PI * 0.6
        for (k in 1..399 step 2) v += sin(2 * PI * 27.5 * k * t) / k * 4 / PI * 0.4
        v.toFloat()
    }

    @Test fun bandsAreExactAndTheWaveStandsStill() {
        val a = VmsAnalyser(48000)
        val s1 = VmsSignal(); val s2 = VmsSignal()
        val x1 = bassLike(8192, 0); val x2 = bassLike(8192, 777)
        a.update(x1, x1, x1, 8192, 8192, 27.5, s1)
        a.update(x2, x2, x2, 8192, 8192 + 777, 27.5, s2)
        assertTrue(s1.sounding && s2.sounding)
        // the same wave whatever moment it was captured at
        var worst = 0f
        for (i in 0 until VmsSignal.WAVE) worst = maxOf(worst, abs(s1.osc[i] - s2.osc[i]))
        assertTrue(worst < 0.12f, "standing wave moved by $worst")
        // 27.5 Hz is in the first band (31.5 Hz); 55 Hz in the third (50 Hz); the 40 Hz band holds nothing
        assertEquals(0, Bands.of(27.5)); assertEquals(2, Bands.of(55.0)); assertEquals(1, Bands.of(40.0))
        assertTrue(s1.bandsPost[0] > -12f, "sub band ${s1.bandsPost[0]}")
        assertTrue(s1.bandsPost[2] > -12f, "note band ${s1.bandsPost[2]}")
        assertEquals(VmsSignal.SILENT, s1.bandsPost[1], "the band between the sub and the note must be empty")
        // a saw falls about 3 dB per octave in third-octave bands: 1 kHz to 8 kHz is three octaves
        val drop = s1.bandsPost[Bands.of(1000.0)] - s1.bandsPost[Bands.of(8000.0)]
        assertTrue(drop in 6f..12f, "1 kHz to 8 kHz fell $drop dB")
        // silence is not sound
        val z = FloatArray(8192)
        a.update(z, z, z, 8192, 20000, 27.5, s1)
        assertTrue(!s1.sounding && s1.bandsPost.all { it == VmsSignal.SILENT })
    }

    /** A held note, frame after frame: the picture must not jump, even when the engine's pitch is a little off ours. */
    @Test fun aHeldNoteStandsStillFrameAfterFrame() {
        val a = VmsAnalyser(48000); val s = VmsSignal()
        val off = 1.002                                   // the engine plays 0.2 % sharp of what we think
        fun tap(end: Int) = FloatArray(8192) { i ->
            val t = (end - 8192 + i).toDouble() / 48000 * off
            var v = 0.0
            for (k in 1..60) v += -sin(2 * PI * 55.0 * k * t) / k * 2 / PI * 0.6
            for (k in 1..119 step 2) v += sin(2 * PI * 27.5 * k * t) / k * 4 / PI * 0.4
            v.toFloat()
        }
        var end = 20000
        var prev: FloatArray? = null
        var worst = 0f
        repeat(40) {
            val x = tap(end)
            a.update(x, x, x, 8192, end.toLong(), 27.5, s)
            prev?.let { p -> var sum = 0f; for (i in 0 until VmsSignal.WAVE) sum += abs(p[i] - s.osc[i]); worst = maxOf(worst, sum / VmsSignal.WAVE) }
            prev = s.osc.copyOf()
            end += 733 + it * 17                          // frames come at uneven moments
        }
        // averaged over the wave: a slip of a sample or two is about 0.01 (its edges are steep), a jump to the other
        // zero crossing about 0.5
        assertTrue(worst < 0.05f, "the standing wave moved by $worst between frames")
    }

    @Test fun loudnessIsSteadyOnALowNoteAndStartsWithIt() {
        val a = VmsAnalyser(48000); val s = VmsSignal()
        // the engine has been running for a while; the note begins at frame 10000, silence before it
        fun tap(end: Int) = bassLike(8192, end - 8192).also { x -> for (i in x.indices) if (end - 8192 + i < 10000) x[i] = 0f }
        a.noteOn(s, 10000)
        val x1 = tap(12000); a.update(x1, x1, x1, 8192, 12000, 27.5, s)
        val x2 = tap(17680); a.update(x2, x2, x2, 8192, 17680, 27.5, s)        // 160 ms after the note began
        assertEquals(7680 / (48000 * VmsSignal.HOP_MS / 1000), s.historyN)
        // the very first hop already holds the note: the body starts where the note starts, not a frame later
        assertTrue(s.history[0] > 0.2f, "first hop ${s.history[0]}")
        // once one whole period (36 ms) has gone by, the loudness no longer follows the wave's own shape
        val settled = s.history.slice(6 until s.historyN)
        assertTrue(settled.max() - settled.min() < 0.03f, "loudness wobbles: $settled")
        assertTrue(settled.all { it in 0.48f..0.60f }, "loudness $settled")
    }

    /** A key struck by hand sounds with the engine's next burst, a little after the time it was sent for. */
    @Test fun theBodyStartsWhereTheSoundBegins() {
        val a = VmsAnalyser(48000); val s = VmsSignal()
        fun tap(end: Int) = bassLike(8192, end - 8192).also { x -> for (i in x.indices) if (end - 8192 + i < 10700) x[i] = 0f }
        a.noteOn(s, 10000)                              // sent for frame 10000; it sounds from 10700 on
        val x0 = tap(10480); a.update(x0, x0, x0, 8192, 10480, 27.5, s)
        assertEquals(0, s.historyN, "not begun yet: no loudness yet")
        val x1 = tap(12000); a.update(x1, x1, x1, 8192, 12000, 27.5, s)
        assertTrue(a.late in 698..700, "found ${a.late} frames late")
        assertEquals(((12000 - 10000 - a.late) / 384).toInt(), s.historyN, "hops count from the sound's beginning")
        assertTrue(s.history[0] > 0.2f, "and the first one already holds the note: ${s.history[0]}")
    }

    @Test fun aStalledPictureKeepsTheBodyInTime() {
        val a = VmsAnalyser(48000); val s = VmsSignal()
        a.noteOn(s, 10000)
        val x1 = bassLike(8192, 12000 - 8192); a.update(x1, x1, x1, 8192, 12000, 27.5, s)
        // the next frame comes 500 ms later: the taps only reach back 170 ms
        val x2 = bassLike(8192, 36000 - 8192); a.update(x2, x2, x2, 8192, 36000, 27.5, s)
        assertEquals((36000 - 10000) / (48000 * VmsSignal.HOP_MS / 1000), s.historyN, "one value per hop since the note began, stall or not")
        assertTrue(s.history[s.historyN - 1] > 0.4f)
    }

    /** The engine seen through a fake synth: what is sent, and when the note is said to have begun. */
    @Test fun notesAreTimedOnTheEnginesClock() {
        val sent = ArrayList<Pair<Long, String>>()
        var clock = 5000L
        val port = object : SynthPort {
            override fun send(wire: String) { sent.add(-1L to wire) }
            override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
            override fun nowMs() = clock
            override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = clock * 48; return frames }
            override fun tapsSelect(bus: Int) = Unit
            override val sampleRate = 48000
        }
        val e = BassEngine(port)
        e.init()
        assertEquals(BassVoice.FX_INIT, sent[0].second); assertEquals(BassVoice.INIT, sent[1].second)
        assertTrue(e.step().sinceOnMs < 0, "no note yet")
        e.noteOn(40)
        assertEquals(5000L to BassVoice.noteOn(40), sent.last())
        clock = 5250
        var m = e.step()
        assertEquals(250.0, m.sinceOnMs, 1e-6); assertEquals(-1.0, m.heldMs, 0.0); assertEquals(40, m.note)
        e.noteOn(43)                                   // a second key while the first is down: a slide, not a strike
        assertEquals(5250L to BassVoice.slide(43, e.settings[BassParam.GLIDE].toInt()), sent.last())
        clock = 5400; e.noteOff()
        assertEquals(5400L to BassVoice.NOTE_OFF, sent.last())
        clock = 5500; m = e.step()
        assertEquals(500.0, m.sinceOnMs, 1e-6); assertEquals(400.0, m.heldMs, 1e-6)
    }
}
