package io.github.bogdanr.polyorama.core.snowglobe

import kotlin.test.Test
import kotlin.test.assertTrue

class SnowGlobeSynthTest {
    private val rate = 48000
    private val block = 960

    private fun render(sound: Int, occ: SnowGlobe.Occasion, fromS: Double, seconds: Double, epochMs: Long = 1_796_688_000_000L,
                       since: Double = 1e9, cue: io.github.bogdanr.polyorama.core.scene.PaceAnchor? = null): Triple<Double, Double, Int> {
        val s = SnowGlobeSynth(rate)
        val buf = FloatArray(block)
        var peak = 0.0; var sum = 0.0; var count = 0; var voices = 0
        var pos = (fromS * rate).toLong()
        val blocks = (seconds * rate / block).toInt()
        for (b in 0 until blocks) {
            val t = pos.toDouble() / rate
            val c = cue?.let { SnowGlobe.cued(it, 0L, t) }
            val m = SnowGlobeSynth.Mix(42L, occ, sound, 0, 0.0, 0.3, epochMs + ((t - fromS) * 1000).toLong(), 0L, 1, since + (t - fromS), c)
            s.render(buf, block, pos, m, true)
            for (x in buf) { assertTrue(x.isFinite()); peak = maxOf(peak, kotlin.math.abs(x.toDouble())); sum += x * x; count++ }
            voices = maxOf(voices, s.voices)
            pos += block
        }
        return Triple(peak, kotlin.math.sqrt(sum / count), voices)
    }

    @Test
    fun aCarolPlaysAndStaysBelowClipping() {
        // Find a moment inside a carol.
        var t = 0.0
        while (Carols.at(42L, SnowGlobe.Occasion.CHRISTMAS, t) == null) t += 1.0
        val (peak, rms, voices) = render(3, SnowGlobe.Occasion.CHRISTMAS, t + 5.0, 6.0)
        assertTrue(peak < 1.0, "peak $peak")
        assertTrue(rms > 0.003, "rms $rms")
        assertTrue(voices > 0)
    }

    @Test
    fun ambienceHasNoMusicButStillSounds() {
        var t = 0.0
        while (Carols.at(42L, SnowGlobe.Occasion.CHRISTMAS, t) == null) t += 1.0
        val (_, rmsAmb, _) = render(1, SnowGlobe.Occasion.CHRISTMAS, t + 5.0, 4.0)
        val (_, rmsFull, _) = render(3, SnowGlobe.Occasion.CHRISTMAS, t + 5.0, 4.0)
        assertTrue(rmsAmb > 0.0005 && rmsFull > rmsAmb * 1.5, "$rmsAmb $rmsFull")
    }

    @Test
    fun midnightRingsAndBursts() {
        val (peak, rms, voices) = render(1, SnowGlobe.Occasion.NEW_YEAR, 100.0, 12.0, since = -8.0)
        assertTrue(peak < 1.0 && rms > 0.002 && voices > 2, "$peak $rms $voices")
    }

    @Test
    fun everySongHasARootPerBar() {
        for (o in SnowGlobe.Occasion.values()) for (s in Carols.playlist(o)) {
            val bars = ((s.beats - s.pickup) / s.beatsPerBar)
            assertTrue(kotlin.math.abs(bars - kotlin.math.round(bars)) < 1e-9, "${s.id} bars $bars")
            assertTrue(s.roots.size == kotlin.math.round(bars).toInt() + (if (s.pickup > 0) 1 else 0), "${s.id} roots ${s.roots.size} bars $bars")
        }
    }

    @Test
    fun aShakenGlobeRingsAndAPadFireworkBooms() {
        // Ambience only (no music), at a time with no moment: the cue is what sounds.
        val quiet = render(1, SnowGlobe.Occasion.CHRISTMAS, 20.0, 2.0).second
        val shake = render(1, SnowGlobe.Occasion.CHRISTMAS, 20.0, 2.0,
            cue = io.github.bogdanr.polyorama.core.scene.PaceAnchor(20_000, SnowGlobe.Cue.SHAKE.code.toLong(), 900))
        assertTrue(shake.first < 1.0 && shake.second > quiet * 1.3 && shake.third > 3, "shake $shake vs $quiet")
        val fw = render(1, SnowGlobe.Occasion.CHRISTMAS, 20.0, 5.0,
            cue = io.github.bogdanr.polyorama.core.scene.PaceAnchor(20_000, SnowGlobe.Cue.FIREWORK.code.toLong(), 500))
        assertTrue(fw.first < 1.0 && fw.second > quiet, "firework $fw vs $quiet")
    }
}
