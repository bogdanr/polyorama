package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.remote.Key
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VmsDrumTest {
    init { DrumAnalyser.warm(48000) }

    private fun header(): String {
        val f = listOf("../synth/src/test/native/vms_recipes.h", "synth/src/test/native/vms_recipes.h").map { File(it) }.first { it.exists() }
        return f.readText().replace(Regex("\"\\s*\\\\\\s*\\n\\s*\""), "").replace(Regex("\"\\s*\\n\\s*\""), "")
    }

    /** A synth that only keeps what it is sent, with a clock the test moves and taps the test fills. */
    private class Fake(var clock: Long = 5000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        var watched = -1
        /** The watched bus's sound at an engine frame. */
        var sound: (Long) -> Float = { 0f }
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int {
            val e = clock * 48
            val n = minOf(e, frames.toLong()).toInt()            // a young engine has made fewer frames than are asked for
            for (i in 0 until n) dst[i] = sound(e - n + i)
            end[0] = e
            return n
        }
        override fun tapsSelect(bus: Int) { watched = bus }
        override val sampleRate = 48000
        fun timed() = sent.filter { it.first >= 0 }
    }

    @Test fun wireStringsAreTheVerifiedOnes() {
        val h = header()
        for (v in DrumVoice.values()) assertTrue(h.contains("\"" + v.init(4) + "\""), "${v.name} differs from vms_recipes.h")
        assertTrue(DrumVoice.KICK.init(7).startsWith("i40iv1y7if8u"))
        assertTrue(h.contains("#define VMS_DRUM_HIT    \"i%dl%.2fZ\""))
        assertEquals("i40l0.60Z", DrumVoice.KICK.hit(false)); assertEquals("i47l1.00Z", DrumVoice.PERC.hit(true))
        assertTrue(h.contains("#define VMS_DRUM_CHOKE  \"i%dl0Z\"")); assertEquals("i43l0Z", DrumVoice.OPEN_HAT.off)
        assertTrue(h.contains("\"i%diV%.3fZ\"")); assertEquals("i41iV0.500Z", DrumVoice.SNARE.wire(DrumParam.LEVEL, 0.5))
        assertTrue(h.contains("\"i%dv0A,,%dZ\"")); assertEquals("i44v0A,,280Z", DrumVoice.LOW_TOM.wire(DrumParam.DECAY, 280.4))
        assertTrue(h.contains("\"i%dv1f%.2fZ\"")); assertEquals("i40v1f50.00Z", DrumVoice.KICK.wire(DrumParam.TUNE, 50.0))
        assertEquals("i46v1f880.00Z", DrumVoice.CLAP.wire(DrumParam.TUNE, 12.0), "a sample's Tune is in semitones round its recorded pitch")
        assertTrue(h.contains("\"i40v1f,,,,%.2fZ\"") && h.contains("\"i%dv1f,,,,%.2fZ\"")); assertEquals("i45v1f,,,,0.80Z", DrumVoice.HIGH_TOM.wire(DrumParam.TONE, 0.8))
        assertTrue(h.contains("\"i41v2a%.3fZ\"")); assertEquals("i41v2a0.500Z", DrumVoice.SNARE.wire(DrumParam.TONE, 0.5))
        assertTrue(h.contains("\"i%dv0F%.1fZ\"")); assertEquals("i42v0F7000.0Z", DrumVoice.HAT.wire(DrumParam.TONE, 7000.0))
        assertTrue(h.contains("\"i%dv0R%.2fZ\"")); assertEquals("i43v0R1.20Z", DrumVoice.OPEN_HAT.wire(DrumParam.TUNE, 1.2))
        assertTrue(h.contains("\"i%dv1p%dZ\"")); assertEquals("i46v1p9Z", DrumVoice.CLAP.wire(DrumParam.TONE, 0.0)); assertEquals("i47v1p10Z", DrumVoice.PERC.wire(DrumParam.TONE, 0.0))
        assertEquals("y%dV1x0,0,0k0GC0GF0GH0h0Zy%dM0.3,250,1300,0.4,0.3Zy%dM0Z".replace("%d", "7"), DrumVoice.fxInit(7))
    }

    @Test fun handlesMoveValuesBetweenTheirLimitsWithoutExponents() {
        val s = DrumSettings()
        for (v in DrumVoice.values()) for (p in DrumParam.values()) {
            assertEquals(v.default(p), v.value(p, v.norm(p, v.default(p))), 1e-6, "${v.name} ${p.name}: the default survives its handle")
            for (n in listOf(0.0, 0.001, 0.37, 1.0)) {
                s.setNorm(v, p, n)
                assertTrue(s[v, p] >= v.lo(p) - 1e-9 && s[v, p] <= v.hi(p) + 1e-9)
                assertFalse(s.wire(v, p).contains(Regex("[0-9][eE][-+0-9]")), "${v.name} ${p.name} at $n: ${s.wire(v, p)}")
            }
        }
        assertNull(s.setNorm(DrumVoice.KICK, DrumParam.DECAY, 1.0), "an unchanged value sends nothing")
        assertEquals("1.5 s", s.text(DrumVoice.KICK, DrumParam.DECAY))
        s.setNorm(DrumVoice.CLAP, DrumParam.TONE, 0.6); assertEquals(1.0, s[DrumVoice.CLAP, DrumParam.TONE], 0.0, "samples come whole")
        assertEquals("i46v1p3Z", s.wire(DrumVoice.CLAP, DrumParam.TONE))
    }

    @Test fun theClockHandsOutEachStepOnceForItsExactTime() {
        val c = VmsClock()
        val got = ArrayList<Pair<Long, Long>>()
        c.advance(1000) { s, t -> got.add(s to t) }
        assertTrue(got.isEmpty(), "stopped: nothing")
        c.start(1000)                                   // 120 bpm: a step every 125 ms, the first 40 ms after the press
        c.advance(1000) { s, t -> got.add(s to t) }
        assertEquals(listOf(0L to 1040L), got)
        for (now in longArrayOf(1003, 1050, 1051, 1170, 1250, 1300, 1421)) c.advance(now) { s, t -> got.add(s to t) }   // an uneven caller
        assertEquals(listOf(0L to 1040L, 1L to 1165L, 2L to 1290L, 3L to 1415L, 4L to 1540L), got)
        assertEquals(1.0, c.position(1165), 1e-9)
        c.tempo(150.0)                                  // 100 ms a step from the next step (5, due at 1665) on
        got.clear()
        c.advance(1800) { s, t -> got.add(s to t) }
        // steps 5 (1665) and 6 (1765) were due while nobody asked: 5 is more than a step late and is dropped, 6 sounds now
        assertEquals(listOf(6L to 1800L, 7L to 1865L), got)
        c.stop(); assertEquals(-1.0, c.position(2000), 0.0)
        c.tempo(500.0); assertEquals(200.0, c.bpm, 0.0)
    }

    @Test fun thePatternPlaysOnTheGridAndVoicesAreToldToRest() {
        val port = Fake(10_000)
        val clock = VmsClock()
        val e = DrumEngine(port, clock)
        e.init()
        assertEquals(DrumVoice.fxInit(4), port.sent[0].second); assertEquals(DrumVoice.fxInit(7), port.sent[1].second)
        assertEquals(DrumVoice.KICK.init(7), port.sent[2].second, "the looked-at voice starts on the bus the taps watch")
        assertEquals(DrumVoice.SNARE.init(4), port.sent[4].second)
        port.sent.clear()
        e.pattern.load("x...x...........", "....x...........", "x.x.............", "..x.............", "................", "................", "................", "................", "x...............")
        clock.start(port.clock)
        var t = port.clock
        var i = 0
        while (t < 10_000 + 2100) { port.clock = t; e.pump(); t += listOf(7L, 23L, 29L, 4L)[i++ % 4] }   // an uneven pump, a little over one bar
        val hits = port.timed()
        fun at(step: Int) = 10_040L + step * 125
        assertEquals(listOf(at(0) to "i40l1.00Z", at(4) to "i40l0.60Z", at(16) to "i40l1.00Z"), hits.filter { it.second.startsWith("i40l") && it.second != "i40l0Z" })
        assertEquals(listOf(at(4) to "i41l0.60Z"), hits.filter { it.second.startsWith("i41l") })
        assertTrue(hits.any { it == at(0) to "i42l1.00Z" }, "an accent is the whole step's: every voice on it is struck hard")
        // every closed hat chokes the open one at the very same time, before it sounds
        val hat = hits.indexOfFirst { it == at(2) to "i42l0.60Z" }
        assertTrue(hat > 0 && hits[hat - 1] == at(2) to "i43l0Z", "the closed hat does not choke the open one")
        assertEquals(at(2) to "i43l0.60Z", hits.first { it.second == "i43l0.60Z" })
        // a voice that has rung out is told so once, after its decay; a struck one is not cut short
        val rests = port.sent.filter { it.first < 0 }.map { it.second }
        assertEquals(1, rests.count { it == "i41l0Z" }, "snare told to rest once")
        assertEquals(2, rests.count { it == "i40l0Z" }, "kick: after its two hits 500 ms apart it rests once, then once more after the next bar's")
        // an edit is played from the next pass on; stopped, a new hit is heard at once
        clock.stop(); port.sent.clear()
        e.toggle(DrumVoice.HIGH_TOM, 3)
        assertEquals(listOf(port.clock to "i45l0.60Z"), port.timed())
        e.toggle(DrumVoice.HIGH_TOM, 3); assertEquals(DrumPattern.OFF, e.pattern[DrumVoice.HIGH_TOM, 3]); assertEquals(1, port.timed().size, "a step is a hit or silent, nothing between")
        // the accents are a row of their own: the step's accent is heard on the looked-at voice, and makes every hit on it a hard one
        e.toggleAccent(3); assertEquals(port.clock to "i40l1.00Z", port.timed().last())
        e.toggle(DrumVoice.HIGH_TOM, 3); assertEquals(port.clock to "i45l1.00Z", port.timed().last())
        e.toggleAccents(); e.toggle(DrumVoice.HIGH_TOM, 3); e.toggle(DrumVoice.HIGH_TOM, 3)
        assertEquals(port.clock to "i45l0.60Z", port.timed().last(), "with the accents switched off a hit is a plain one")
        assertTrue(e.pattern.accent(3), "and the accent is still in the pattern")
    }

    @Test fun movingAHandleStrikesItsVoiceUnlessThePatternPlaysIt() {
        val port = Fake()
        val clock = VmsClock()
        val e = DrumEngine(port, clock)
        e.init(); port.sent.clear()
        e.set(DrumVoice.SNARE, DrumParam.TUNE, 0.2)
        assertEquals(listOf(-1L to e.settings.wire(DrumVoice.SNARE, DrumParam.TUNE), 5000L to "i41l0.60Z"), port.sent)
        port.clock += 50; e.set(DrumVoice.SNARE, DrumParam.TUNE, 0.3)
        assertEquals(1, port.timed().size, "not again within a fifth of a second")
        port.clock += 300; e.set(DrumVoice.SNARE, DrumParam.TUNE, 0.4)
        assertEquals(2, port.timed().size)
        clock.start(port.clock); port.clock += 300; port.sent.clear()
        e.set(DrumVoice.SNARE, DrumParam.TUNE, 0.5); assertTrue(port.timed().isEmpty(), "the pattern plays the snare")
        e.set(DrumVoice.LOW_TOM, DrumParam.TUNE, 0.5); assertEquals(listOf(port.clock to "i44l0.60Z"), port.timed())
    }

    @Test fun theLookedAtVoiceHasABusOfItsOwnAndItsHitIsCollectedFromItsOwnFrame() {
        val port = Fake()
        val e = DrumEngine(port, VmsClock())
        e.init(); port.sent.clear()
        e.select(DrumVoice.SNARE)
        assertEquals(listOf("i40y4Z", "i41y7Z"), port.sent.map { it.second })
        assertTrue(e.step().sinceHitMs < 0, "no hit yet")
        // the snare is struck at 5000 ms = frame 240000: a 200 Hz tone that dies away over 60 ms
        val t0 = 5000L * 48
        port.sound = { f -> if (f < t0) 0.3f else (0.8 * exp(-(f - t0) / 2880.0) * sin(2 * PI * 200 * (f - t0) / 48000.0)).toFloat() }
        e.hit(DrumVoice.SNARE, accent = true)
        val s = e.signal
        port.clock = 5010; var m = e.step()
        assertEquals(10.0, m.sinceHitMs, 1e-6)
        assertEquals(250.0, s.windowMs, 0.0, "the window is the shortest that holds the decay (180 ms)")
        val per = 250.0 / DrumSignal.COLS                // ms a slice
        val reached = (10 / per).toInt()
        assertTrue(s.lo[reached - 1] <= s.hi[reached - 1] && s.lo[reached + 1] > s.hi[reached + 1], "slices are filled as the sound happens")
        assertTrue(s.hi[2] > 0.5f && s.lo[5] < -0.4f, "the first wave of the tone is there, at full height: ${s.hi[2]} ${s.lo[5]}")
        assertTrue(s.lo[0] > -0.05f, "what the taps held before the hit (0.3) is not in its picture")
        port.clock = 5040; e.step(); port.clock = 5300; m = e.step()      // the second frame comes late: 260 ms, the taps reach back 170
        assertEquals(300.0, m.sinceHitMs, 1e-6)
        val seen = (0 until DrumSignal.COLS).count { s.lo[it] <= s.hi[it] }
        assertTrue(seen in 280..420, "the slices nobody saw stay empty, the others are there: $seen")
        for (c in 1 until reached) assertTrue(s.lo[c] <= s.hi[c - 1] && s.hi[c] >= s.lo[c - 1], "neighbouring slices meet at $c")
        // its spectrum: the 200 Hz band is the loudest, far above the highs
        val b200 = Bands.of(200.0)
        assertEquals(b200, (0 until Bands.N).maxByOrNull { s.bands[it] })
        assertTrue(s.bands[b200] > -10f && s.bands[b200] < -2f, "200 Hz band at ${s.bands[b200]} dB (a tone of 0.8 that dies away)")
        assertTrue(s.bands[Bands.of(4000.0)] < s.bands[b200] - 30)
        // another voice: the picture starts empty
        e.select(DrumVoice.KICK); e.step()
        assertTrue((0 until DrumSignal.COLS).all { s.lo[it] > s.hi[it] } && s.bands.all { it <= VmsSignal.SILENT })
    }

    /** The first hit on an engine that has just started: it has made fewer frames than the taps are asked for. */
    @Test fun theFirstHitOnAYoungEngineHasItsWholePicture() {
        val port = Fake(10)
        val v = VmsInstrument(port)
        v.init()
        v.show(VmsView.VOICE)
        var t = 10L
        while (t < 130) { v.pump(); v.step(); t += 20 }          // the engine's clock stands still at first (seen on a wall: 21 ms for over 100 ms)
        port.clock = 10
        val t0 = 10L * 48
        port.sound = { f -> if (f < t0) 0f else (0.7 * exp(-(f - t0) / 4800.0) * sin(2 * PI * 60 * (f - t0) / 48000.0)).toFloat() }
        v.drums.hit(DrumVoice.KICK, accent = true)             // struck at the very engine time the taps were chosen at
        t = 30
        while (t < 10 + 420) { port.clock = t; v.pump(); v.step(); t += 20 }
        val s = v.drums.signal
        val per = s.windowMs / DrumSignal.COLS
        assertTrue((0 until (300 / per).toInt()).all { s.lo[it] <= s.hi[it] }, "the hit's slices are all there")
        assertEquals(Bands.of(60.0), (0 until Bands.N).maxByOrNull { s.bands[it] }, "and its spectrum: ${s.bands.toList()}")
    }

    /** A pad struck by hand sounds a little after the time it was sent for: the picture starts where the sound does. */
    @Test fun aHitsPictureStartsWhereItsSoundBegins() {
        val port = Fake()
        val e = DrumEngine(port, VmsClock())
        e.init()
        val late = 5000L * 48 + 700                       // the sound begins 700 frames (14.6 ms) after the time the hit was sent for
        port.sound = { f -> if (f < late) 0f else (0.7 * exp(-(f - late) / 4800.0) * sin(2 * PI * 60 * (f - late) / 48000.0)).toFloat() }
        e.hit(DrumVoice.KICK)
        port.clock = 5010; var m = e.step()
        assertTrue((0 until DrumSignal.COLS).all { e.signal.lo[it] > e.signal.hi[it] }, "nothing yet: the sound has not begun")
        port.clock = 5030; m = e.step()
        assertEquals(30 - 700 / 48.0, m.sinceHitMs, 0.05, "time counts from the sound's beginning")
        assertTrue(e.signal.lo[0] <= e.signal.hi[0] && e.signal.hi[3] > 0.05f, "and so do the slices")
        // a hit that never sounds (level 0) still gets its time, after the search has run out
        port.sound = { 0f }; port.clock = 6000; e.hit(DrumVoice.KICK)
        port.clock = 6020; e.step(); port.clock = 6100; m = e.step()
        assertEquals(100.0, m.sinceHitMs, 1e-6)
    }

    @Test fun aFullScaleSineReadsZeroDecibels() {
        val a = DrumAnalyser(48000)
        val s = DrumSignal()
        val x = FloatArray(8192) { sin(2 * PI * 1000 * it / 48000.0).toFloat() }
        a.hit(s, 0, 125.0, false)
        a.update(x, 8192, 8192, 0, s)
        assertEquals(0f, s.bands[Bands.of(1000.0)], 0.3f)
        assertTrue(s.bands[Bands.of(250.0)] < -30f && s.bands[Bands.of(8000.0)] < -30f)
    }

    @Test fun theCursorWalksTheWholeInstrument() {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init()
        assertEquals(DrumVoice.FOCUS_BUS, port.watched); assertEquals(VmsView.PATTERN, v.view); assertEquals(VmsFocus.Transport, v.focus)
        port.sent.clear()
        v.key(Key.OK, 0); assertTrue(v.clock.playing, "OK on the transport plays")
        v.key(Key.OK, 1); assertTrue(v.clock.playing, "held, it does not stop again")
        v.key(Key.UP, 0); assertEquals(121.0, v.clock.bpm, 0.0)
        v.key(Key.OK, 0); assertFalse(v.clock.playing)
        v.key(Key.LEFT, 0); assertEquals(VmsFocus.Slot, v.focus, "before the transport only the slots (SMC-PAD plan PD3)")
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.Transport, v.focus)
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.Record, v.focus); assertEquals(VmsView.PATTERN, v.view, "Record is on the rail too")
        v.key(Key.OK, 0); assertTrue(v.clock.recording); v.key(Key.OK, 0); assertFalse(v.clock.recording)
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.Voice, v.focus); assertEquals(VmsView.VOICE, v.view)
        port.sent.clear()
        v.key(Key.DOWN, 0); assertEquals(DrumVoice.SNARE, v.drums.voice)
        assertEquals(listOf("i40y4Z", "i41y7Z", "i41l0.60Z"), port.sent.map { it.second }, "the next voice down, looked at and heard")
        v.key(Key.UP, 0); v.key(Key.UP, 0); assertEquals(DrumVoice.KICK, v.drums.voice)
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.drum(DrumParam.TUNE), v.focus)
        val tune = v.drums.settings[DrumVoice.KICK, DrumParam.TUNE]
        v.key(Key.UP, 0); assertTrue(v.drums.settings[DrumVoice.KICK, DrumParam.TUNE] > tune)
        repeat(4) { v.key(Key.RIGHT, 0) }
        assertEquals(VmsFocus.Grid, v.focus); assertEquals(VmsView.PATTERN, v.view); assertEquals(0, v.gridStep)
        v.key(Key.RIGHT, 0); v.key(Key.RIGHT, 0); assertEquals(2, v.gridStep)
        v.key(Key.DOWN, 0); assertEquals(DrumVoice.SNARE, v.drums.voice, "Down in the grid is the next row")
        port.sent.clear()
        v.key(Key.OK, 0); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.SNARE, 2]); assertEquals("i41l0.60Z", port.sent.last().second)
        v.key(Key.OK, 3); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.SNARE, 2], "a held OK presses once")
        repeat(14) { v.key(Key.RIGHT, 0) }
        assertEquals(VmsFocus.Tempo, v.focus)
        v.key(Key.LEFT, 0); assertEquals(VmsFocus.Grid, v.focus); assertEquals(15, v.gridStep, "back into the grid at its near end")
        v.key(Key.RIGHT, 0); v.key(Key.RIGHT, 0); assertEquals(VmsFocus.Swing, v.focus, "swing beside the tempo")
        v.key(Key.RIGHT, 0)
        assertEquals(VmsFocus.bass(BassParam.WAVE), v.focus); assertEquals(VmsView.SOURCE, v.view); assertEquals(BassVoice.BUS, port.watched, "the taps follow the machine on show")
        repeat(11) { v.key(Key.RIGHT, 0) }
        assertEquals(VmsFocus.bass(BassParam.DRIVE), v.focus); assertEquals(VmsView.FILTER, v.view)
        // OK on a bass handle plays its note for a while
        port.sent.clear()
        v.key(Key.OK, 0); assertEquals(port.clock to BassVoice.noteOn(v.bass.note), port.sent.last())
        port.clock += 300; v.pump(); assertTrue(v.bass.sounding)
        port.clock += 500; v.pump(); assertFalse(v.bass.sounding)
        // a picture picked by hand: the cursor goes to it
        v.show(VmsView.VOICE); assertEquals(VmsFocus.drum(DrumParam.TUNE), v.focus); assertEquals(DrumVoice.FOCUS_BUS, port.watched)
        v.show(VmsView.PATTERN); assertEquals(VmsFocus.Grid, v.focus)
    }

    @Test fun aKeyboardPlaysTheMachineOnShow() {
        assertEquals(DrumVoice.KICK, VmsInstrument.drumOf(36)); assertEquals(DrumVoice.SNARE, VmsInstrument.drumOf(38))
        assertEquals(DrumVoice.PERC, VmsInstrument.drumOf(48)); assertEquals(DrumVoice.KICK, VmsInstrument.drumOf(50))
        assertNull(VmsInstrument.drumOf(37)); assertEquals(DrumVoice.PERC, VmsInstrument.drumOf(35))
        val port = Fake()
        val v = VmsInstrument(port)
        v.init(); port.sent.clear()
        assertTrue(v.midi(0x90, 40, 100))
        assertEquals(DrumVoice.HAT, v.drums.voice); assertEquals(port.clock to "i42l0.60Z", port.sent.last())
        assertTrue(v.midi(0x80, 40, 0)); assertFalse(v.midi(0xB0, 1, 64))
        v.midi(0x99, 36, 127); assertEquals(port.clock to "i40l1.00Z", port.sent.last(), "a hard hit is an accent")
        v.show(VmsView.FILTER); port.sent.clear()
        v.midi(0x90, 45, 90); assertEquals(port.clock to BassVoice.noteOn(45, BassVoice.levelOf(90)), port.sent.last(), "as hard as it was struck (SMC-PAD plan PD3)")
        v.midi(0x90, 48, 90); assertTrue(port.sent.last().second.startsWith("i48m"), "a second key glides")
        v.midi(0x80, 48, 0); assertEquals(45, v.bass.note)
        v.midi(0x80, 45, 0); assertFalse(v.bass.sounding)
    }

    /** SMC-PAD plan PD0: a pad's notes all play drums, 36-43 = voices 1-8 and again from 44, on the wall that hears them too. */
    @Test fun aPadPlaysTheDrumsChromatically() {
        for (n in 36..67) assertEquals(DrumEngine.VOICES[(n - 36) % 8], VmsInstrument.drumOf(n, chromatic = true), "note $n")
        assertNull(VmsInstrument.drumOf(37), "a keyboard keeps the white keys")
        val v = VmsInstrument(Fake()); v.init()
        val mirror = VmsInstrument(Fake()); mirror.init()
        v.sink = { op, a, b, x -> mirror.perform(op, a, b, x) }
        assertTrue(v.midi(0x99, 37, 100, chromaticDrums = true))
        assertEquals(DrumEngine.VOICES[1], v.drums.voice); assertEquals(DrumEngine.VOICES[1], mirror.drums.voice)
        v.midi(0x99, 51, 100, chromaticDrums = true)
        assertEquals(DrumEngine.VOICES[7], v.drums.voice); assertEquals(DrumEngine.VOICES[7], mirror.drums.voice)
        v.midi(0x99, 42, 100)
        assertEquals(DrumEngine.VOICES[7], v.drums.voice, "a black key from a keyboard plays nothing")
    }

    @Test fun aNewEngineTakesOverWhatWasMade() {
        val a = VmsInstrument(Fake())
        a.drums.settings.setNorm(DrumVoice.KICK, DrumParam.DECAY, 0.9); a.drums.pattern[DrumVoice.PERC, 5] = DrumPattern.HIT; a.drums.pattern.accent(5, true)
        a.bass.settings.setNorm(BassParam.CUTOFF, 0.8); a.clock.tempo(97.0); a.voice(DrumVoice.CLAP); a.focus(VmsFocus.bass(BassParam.CUTOFF))
        val port = Fake()
        val b = VmsInstrument(port).also { it.adopt(a); it.init() }
        assertEquals(a.drums.settings[DrumVoice.KICK, DrumParam.DECAY], b.drums.settings[DrumVoice.KICK, DrumParam.DECAY], 0.0)
        assertEquals(DrumPattern.HIT, b.drums.pattern[DrumVoice.PERC, 5]); assertTrue(b.drums.pattern.accent(5)); assertEquals(97.0, b.clock.bpm, 0.0)
        assertEquals(a.bass.settings[BassParam.CUTOFF], b.bass.settings[BassParam.CUTOFF], 1e-9)
        assertEquals(VmsView.FILTER, b.view); assertEquals(BassVoice.BUS, port.watched)
        assertTrue(port.sent.any { it.second == DrumVoice.CLAP.init(7) } && port.sent.any { it.second == DrumVoice.KICK.init(4) })
        assertTrue(abs(b.norm(VmsFocus.Tempo) - (97.0 - 60) / 140) < 1e-9)
    }
}
