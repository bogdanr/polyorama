package io.github.bogdanr.polyorama.core.sampler

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TakeTest {
    private val rate = 48000
    private fun ms(v: Int) = rate * v / 1000
    private val rnd = java.util.Random(11)
    private fun tone(n: Int, hz: Double = 440.0, amp: Double = 0.5) = ShortArray(n) { (32767 * amp * sin(2 * PI * hz * it / rate)).toInt().toShort() }
    private fun noise(n: Int, amp: Double) = ShortArray(n) { (32767 * amp * (rnd.nextDouble() * 2 - 1)).toInt().toShort() }
    /** Claps (a burst that dies in 30 ms) at [atMs] over a floor of noise. */
    private fun claps(n: Int, vararg atMs: Int, floor: Double = 0.01) = noise(n, floor).also { x ->
        for (a in atMs) for (i in 0 until ms(80)) { val k = ms(a) + i; if (k < n) x[k] = (x[k] + 30000 * exp(-i / (rate * 0.012)) * (rnd.nextDouble() * 2 - 1)).toInt().coerceIn(-32767, 32767).toShort() }
    }
    private fun peak(x: ShortArray, from: Int = 0, to: Int = x.size) = (from until to).maxOf { abs(x[it].toInt()) }

    // ---- the engine's strings ----

    @Test fun theStringsAreTheOnesTheEngineTestRuns() {
        val header = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "synth/src/test/native/sampler_recipes.h") }.first { it.exists() }.readText()
        fun macro(name: String) = Regex("#define $name\\s+\"([^\"]+)\"").find(header)!!.groupValues[1]
        assertEquals(macro("SMP_PAD_INIT"), SamplerVoice.INIT); assertEquals(macro("SMP_PAD_SAMPLE"), SamplerVoice.SAMPLE)
        assertEquals(macro("SMP_PAD_HIT"), SamplerVoice.HIT); assertEquals(macro("SMP_PAD_OFF"), SamplerVoice.OFF)
        assertEquals(macro("SMP_PAD_LEVEL"), SamplerVoice.LEVEL); assertEquals(macro("SMP_PAD_TUNE"), SamplerVoice.TUNE)
        assertEquals(macro("SMP_PAD_PAN"), SamplerVoice.PAN); assertEquals(macro("SMP_BUS_LEVEL"), SamplerVoice.BUS_LEVEL)
        assertEquals(SamplerVoice.BUS, Regex("#define SMP_BUS (\\d+)").find(header)!!.groupValues[1].toInt())
        assertEquals(SamplerVoice.PAD0, Regex("#define SMP_PAD0 (\\d+)").find(header)!!.groupValues[1].toInt())
    }

    @Test fun numbersAreWrittenTheWayTheEngineReadsThem() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("ro", "RO"))      // a comma for the decimal point
            assertEquals("i83l0.50Z", SamplerVoice.hit(3, 0.5f))
            assertEquals("i80v0f880.00,0Z", SamplerVoice.tune(0, 12f))
            assertEquals("i95iV0.250Z", SamplerVoice.level(15, 0.25f))
            assertEquals("i80iv1y6if8uv0w7p1001ww4a1,,1,1A0,1,0,1,15,0f440,0Z", SamplerVoice.init(0, 1001))
        } finally { java.util.Locale.setDefault(before) }
    }

    // ---- a cut ----

    @Test fun aCutPlaysItsPartLoudAndEndsInSilence() {
        val take = tone(rate, amp = 0.1)
        val r = Slice.render(take, 1, rate, Cut(0.25f, 0.75f))
        assertEquals(rate / 2, r.frames); assertEquals(-1, r.loopEnd)
        assertTrue(peak(r.pcm) in 29000..29600, "peak ${peak(r.pcm)}")
        assertEquals(0, r.pcm[0].toInt()); assertEquals(0, r.pcm.last().toInt())
        assertTrue(abs(r.pcm[r.frames - ms(5)].toInt()) < 16000)                  // inside the fade out
        val quiet = Slice.render(take, 1, rate, Cut(normalise = false))
        assertTrue(peak(quiet.pcm) in 3200..3300)
    }

    @Test fun backwardsIsTheSamePartFromItsEnd() {
        val take = ShortArray(rate) { (it / 2).toShort() }                       // a ramp: its place is its value
        val r = Slice.render(take, 1, rate, Cut(0.5f, 1f, reverse = true, mode = PadMode.LOOP, normalise = false))
        assertEquals(take.last(), r.pcm[0]); assertEquals(take[rate / 2], r.pcm.last())
        assertEquals(0, r.loopEnd)                                               // a loop goes round, with its ends as they are
    }

    @Test fun stereoStaysStereoAndACutIsNeverNothing() {
        val take = ShortArray(2 * rate) { if (it % 2 == 0) 1000 else -2000 }
        val r = Slice.render(take, 2, rate, Cut(0.4f, 0.4f, normalise = false))
        assertEquals(2, r.channels); assertEquals(Slice.minFrames(rate), r.frames)
        assertTrue(r.pcm[r.frames] > 0 && r.pcm[r.frames + 1] < 0)
        assertEquals(0, Slice.render(ShortArray(0), 1, rate, Cut()).frames)
        assertEquals(10, Slice.render(ShortArray(10) { 9 }, 1, rate, Cut(0.9f, 0.2f)).frames)   // shorter than the least, ends swapped
    }

    @Test fun aWhisperComesUpButNotANoiseFloor() {
        val r = Slice.render(tone(rate, amp = 0.001), 1, rate, Cut())
        assertTrue(peak(r.pcm) in 1900..2300, "peak ${peak(r.pcm)}")
    }

    @Test fun beginningsAreFoundAndAChopFollowsThem() {
        val x = claps(rate * 2, 200, 700, 1250, 1600)
        val on = Slice.onsets(x, rate)
        assertEquals(4, on.size, on.joinToString())
        for ((i, at) in intArrayOf(200, 700, 1250, 1600).withIndex()) assertTrue(abs(on[i] - ms(at)) <= ms(6), "onset $i at ${on[i] * 1000 / rate} ms")
        val cuts = Slice.chop(x, rate)
        assertEquals(4, cuts.size)
        assertTrue(abs(cuts[1].start * 2000 - 698) < 8 && abs(cuts[1].end * 2000 - 1248) < 8, "${cuts[1]}")
        assertEquals(1f, cuts.last().end)
        // steady noise has no beginnings: equal pieces
        assertEquals(16, Slice.chop(noise(rate, 0.3), rate).size)
        assertEquals(0, Slice.onsets(ShortArray(rate), rate).size)
    }

    @Test fun aHandleSnapsToWhereTheSoundCrossesZero() {
        val x = tone(rate, hz = 100.0)                                            // crosses up every 480 frames
        assertEquals(960, Slice.zeroNear(x, 1000, 100))
        assertEquals(1000, Slice.zeroNear(ShortArray(rate) { 5 }, 1000, 100))
    }

    // ---- holding to record ----

    private fun feed(r: HoldRecorder, x: ShortArray, from: Int, to: Int) {
        var i = from
        while (i < to) { val n = minOf(512, to - i); r.feed(x.copyOfRange(i, i + n)); i += n }
    }

    @Test fun whatIsHeldIsTheTake() {
        val x = claps(rate * 3, 1000, 1400)                                       // a quiet room, a clap at 1.0 s and at 1.4 s
        val r = HoldRecorder(rate)
        feed(r, x, 0, ms(950)); r.press()                                        // pressed just before the clap
        assertTrue(r.holding)
        feed(r, x, ms(950), ms(2000))
        assertTrue(abs(r.seconds - 1.05f) < 0.02f)
        assertEquals(Family.TICK, r.soFar()!!.family)
        val take = assertNotNull(r.release())
        assertTrue(take.lead.size in ms(300)..ms(500), "the room before the take: ${take.lead.size}")
        // it begins at the clap (3 ms before it), not at the press, and ends at the release
        assertTrue(abs(take.pcm.size - ms(1003)) <= ms(8), "length ${take.pcm.size * 1000 / rate} ms")
        assertTrue(peak(take.pcm, 0, ms(15)) > 8000, "the clap is not at the start")
        assertTrue(!take.clipped && !r.holding)
    }

    @Test fun aSoundThatBeganJustBeforeThePressIsKeptWhole() {
        val x = claps(rate * 2, 1000)
        val r = HoldRecorder(rate)
        feed(r, x, 0, ms(1060)); r.press()                                       // the hand was 60 ms late
        feed(r, x, ms(1060), ms(1700))
        val take = assertNotNull(r.release())
        assertTrue(peak(take.pcm, 0, ms(15)) > 8000, "the clap's beginning was lost")
    }

    @Test fun inARoomThatIsNeverQuietTheTakeIsExactlyTheHold() {
        val x = noise(rate * 3, 0.3)                                              // a party
        val r = HoldRecorder(rate)
        feed(r, x, 0, ms(1000)); r.press()
        feed(r, x, ms(1000), ms(1800))
        val take = assertNotNull(r.release())
        assertTrue(abs(take.pcm.size - ms(800)) <= 512, "length ${take.pcm.size * 1000 / rate} ms")
    }

    @Test fun aSlowWayInIsTakenOff() {
        val x = claps(rate * 3, 1000)
        val r = HoldRecorder(rate)
        // the press is heard 150 ms late, the release 150 ms late: the take is still press to release
        feed(r, x, 0, ms(1090)); r.press(lagMs = 150)                             // really pressed at 940 ms
        feed(r, x, ms(1090), ms(1650))
        val take = assertNotNull(r.release(lagMs = 150))                          // really let go at 1500 ms
        assertTrue(peak(take.pcm, 0, ms(15)) > 8000, "the clap is not at the start")
        assertTrue(abs(take.pcm.size - ms(503)) <= ms(8), "length ${take.pcm.size * 1000 / rate} ms")
    }

    @Test fun aTapIsNotASoundAndAHoldEndsByItself() {
        val x = noise(rate * 40, 0.2)
        val r = HoldRecorder(rate)
        feed(r, x, 0, ms(500)); r.press(); feed(r, x, ms(500), ms(600))
        assertNull(r.release()); assertNull(r.release())
        feed(r, x, ms(600), ms(1000)); r.press()
        feed(r, x, ms(1000), rate * 35)
        assertTrue(r.full)
        val take = assertNotNull(r.release())
        assertEquals(HoldRecorder.MOST_S * rate, take.pcm.size)
        r.press(); r.cancel(); assertTrue(!r.holding)
    }

    @Test fun aTakeThatHitTheCeilingSaysSo() {
        val x = tone(rate * 2, amp = 1.0)
        val r = HoldRecorder(rate)
        feed(r, x, 0, ms(500)); r.press(); feed(r, x, ms(500), ms(1200))
        assertTrue(assertNotNull(r.release()).clipped)
        assertTrue(r.level > 0.9f)
    }

    @Test fun pressedAtOnceWithNothingHeardYet() {
        val r = HoldRecorder(16000)                                               // a Kinect's rate
        r.press(lagMs = 40)
        r.feed(ShortArray(16000) { ((it % 100) * 200).toShort() })
        assertEquals(16000, assertNotNull(r.release()).pcm.size)
    }
}

class CleanTest {
    private val rate = 16000
    private val rnd = java.util.Random(5)
    /** A room: a hum at 60 Hz and hiss; in it, from [from], a voice-like tone with harmonics that comes and goes. */
    private fun room(n: Int, from: Int, voice: Double, hiss: Double = 0.004) = ShortArray(n) { i ->
        val t = i.toDouble() / rate
        var v = 0.01 * kotlin.math.sin(2 * PI * 60 * t) + hiss * (rnd.nextDouble() * 2 - 1)
        if (i >= from) v += voice * (0.5 + 0.5 * kotlin.math.sin(2 * PI * 3 * t)) * (1..6).sumOf { h -> kotlin.math.sin(2 * PI * 210 * h * t) / h }
        (v * 32767).toInt().toShort()
    }

    @Test fun theRoomGoesAndTheVoiceStays() {
        val all = room(rate * 3, rate / 2, 0.02)
        val lead = all.copyOfRange(0, rate / 2); val take = all.copyOfRange(rate / 2, all.size)
        val clean = Clean.far(take, rate, lead)
        assertEquals(take.size, clean.size)
        // silence before a voice: the same room with no voice in it, cleaned by the same noise
        val empty = Clean.far(room(rate * 2, Int.MAX_VALUE, 0.0), rate, lead)
        fun rms(x: ShortArray, a: Int, b: Int) = kotlin.math.sqrt((a until b).sumOf { x[it].toDouble() * x[it] } / (b - a))
        val roomBefore = rms(lead, 0, lead.size); val roomAfter = rms(empty, rate / 2, rate)
        assertTrue(roomAfter < roomBefore / 5, "the room: $roomBefore -> $roomAfter")
        val voiceBefore = rms(take, rate, rate * 2); val voiceAfter = rms(clean, rate, rate * 2)
        assertTrue(voiceAfter > voiceBefore * 0.6, "the voice: $voiceBefore -> $voiceAfter")
        assertTrue(Clean.range(clean, rate) > Clean.range(take, rate) + 3, "${Clean.range(take, rate)} -> ${Clean.range(clean, rate)}")
    }

    @Test fun aLoudCloseSoundIsLeftAsItIs() {
        val x = ShortArray(rate) { (20000 * kotlin.math.sin(2 * PI * 440 * it / rate)).toInt().toShort() }
        val c = Clean.far(x, rate)
        var worst = 0
        for (i in rate / 4 until rate * 3 / 4) worst = maxOf(worst, abs(c[i] - x[i]))
        assertTrue(worst < 3500, "a plain tone changed by $worst")
        assertEquals(10, Clean.far(ShortArray(10), rate).size)
    }

    /** The owner's own take, when it is there: `SAMPLER_TAKE=in.wav SAMPLER_TAKE_OUT=out.wav`. */
    @Test fun aRealTake() {
        val f = System.getenv("SAMPLER_TAKE")?.let(::File)?.takeIf { it.isFile } ?: return
        val w = Wav.read(f.readBytes())!!
        val x = w.mono()
        val c = Clean.far(x, w.rate, guess = true)
        println("real take ${f.name}: ${"%.1f".format(Clean.range(x, w.rate))} dB -> ${"%.1f".format(Clean.range(c, w.rate))} dB over the room; peak ${x.maxOf { abs(it.toInt()) }} -> ${c.maxOf { abs(it.toInt()) }}")
        System.getenv("SAMPLER_TAKE_OUT")?.let { File(it).writeBytes(Wav.write(Slice.render(c, 1, w.rate, Cut()).pcm, 1, w.rate)) }
    }
}
