package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.entity.Endpointer
import io.github.bogdanr.polyorama.core.entity.SentenceSplit
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntityVoiceTest {
    private val rnd = Random(7)
    /** 20 ms blocks: room noise at [noise], plus a 200 Hz tone at [voice] (0 = none). */
    private fun block(noise: Double, voice: Double, t0: Int): ShortArray = ShortArray(320) { i ->
        val v = noise * (rnd.nextDouble() * 2 - 1) + voice * sin(2 * PI * 200 * (t0 + i) / 16000.0)
        (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
    }

    private fun run(e: Endpointer, ms: Int, noise: Double, voice: Double, at: IntArray): List<Pair<Int, Endpointer.Event>> {
        val out = ArrayList<Pair<Int, Endpointer.Event>>()
        repeat(ms / 20) { val ev = e.feed(block(noise, voice, at[0] * 16), 320); if (ev != Endpointer.Event.NONE) out += at[0] to ev; at[0] += 20 }
        return out
    }

    @Test fun startsAndEndsOnSpeech() {
        val e = Endpointer(); val at = intArrayOf(0)
        assertTrue(run(e, 1000, 0.01, 0.0, at).isEmpty(), "room noise alone is not speech")
        val s = run(e, 1500, 0.01, 0.3, at)
        assertEquals(Endpointer.Event.STARTED, s.single().second)
        assertTrue(s.single().first - 1000 <= 300, "starts within 0.3 s: ${s.single().first}")
        assertTrue(e.level > 0.5, "loud while speaking: ${e.level}")
        val q = run(e, 1500, 0.01, 0.0, at)
        assertEquals(Endpointer.Event.ENDED, q.single().second)
        assertTrue(q.single().first - 2500 in 700..1100, "ends ~0.85 s after the voice: ${q.single().first}")
    }

    @Test fun shortClickIsNotSpeechAndSilenceTimesOut() {
        val e = Endpointer(noSpeechMs = 3000); val at = intArrayOf(0)
        run(e, 500, 0.01, 0.0, at)
        assertTrue(run(e, 100, 0.01, 0.5, at).isEmpty(), "a 100 ms click does not start")
        val r = run(e, 3000, 0.01, 0.0, at)
        assertEquals(Endpointer.Event.NOTHING, r.single().second)
    }

    @Test fun sentencesStreamOut() {
        val s = SentenceSplit()
        assertTrue(s.add("Bună! Mâine va fi").isEmpty(), "too short to be a sentence alone yet")
        assertEquals(listOf("Bună! Mâine va fi soare,", "cam 18 grade."), s.add(" soare, cam 18 grade. Ia"))
        assertEquals(listOf(), s.add(" o umbrelă"))
        assertEquals("Ia o umbrelă", s.flush())
        assertNull(s.flush())
        assertEquals(listOf("It costs 3.5 euros today."), SentenceSplit().add("It costs 3.5 euros today. "))
        // the first piece may end at a comma (heard sooner); later ones only at a sentence end
        val f = SentenceSplit()
        assertEquals(listOf("Pot să-ți răspund la întrebări,"), f.add("Pot să-ți răspund la întrebări, să-ți spun vremea, "))
        assertEquals(listOf("să-ți spun vremea, și să aprind luminile."), f.add("și să aprind luminile. "))
    }
}
