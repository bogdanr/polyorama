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

    private class Two(val main: FloatArray, val sub: FloatArray?)

    /** Both tracks of [seconds] from [fromS]; [split] = the room has a subwoofer. */
    private fun two(split: Boolean, occ: SnowGlobe.Occasion, fromS: Double, seconds: Double, since: Double = 1e9, firework: Boolean = false): Two {
        val s = SnowGlobeSynth(rate)
        val a = FloatArray(block); val b = if (split) FloatArray(block) else null
        val blocks = (seconds * rate / block).toInt()
        val main = FloatArray(blocks * block); val sub = if (split) FloatArray(blocks * block) else null
        val cue = if (firework) io.github.bogdanr.polyorama.core.scene.PaceAnchor((fromS * 1000).toLong() + 1000, SnowGlobe.Cue.FIREWORK.code.toLong(), 500) else null
        for (k in 0 until blocks) {
            val pos = (fromS * rate).toLong() + k * block
            val t = pos.toDouble() / rate
            s.render(a, block, pos, SnowGlobeSynth.Mix(42L, occ, 1, 0, 0.0, 0.3, 1_796_688_000_000L + ((t - fromS) * 1000).toLong(), 0L, 1,
                since + (t - fromS), cue?.let { SnowGlobe.cued(it, 0L, t) }), true, b)
            a.copyInto(main, k * block); b?.copyInto(sub!!, k * block)
        }
        return Two(main, sub)
    }

    private fun peak(x: FloatArray) = x.maxOf { kotlin.math.abs(it) }.toDouble()
    private fun rms(x: FloatArray) = kotlin.math.sqrt(x.sumOf { it.toDouble() * it } / x.size)
    private fun low(x: FloatArray): FloatArray { val f = io.github.bogdanr.polyorama.core.audio.Lr4(100.0, rate, false); return FloatArray(x.size) { f.process(x[it].toDouble()).toFloat() } }
    /** The loudest quarter of a second: the boom. */
    private fun boom(x: FloatArray) = (0..x.size - rate / 4 step block).maxOf { rms(x.copyOfRange(it, it + rate / 4)) }
    private fun db(x: Double) = 20 * kotlin.math.log10(x + 1e-12)

    @Test
    fun aFireworkIsFeltInTheSubwooferAndTheRestIsNoLouder() {
        val with = two(true, SnowGlobe.Occasion.CHRISTMAS, 20.0, 6.0, firework = true)
        val without = two(false, SnowGlobe.Occasion.CHRISTMAS, 20.0, 6.0, firework = true)
        println("firework: sub peak ${peak(with.sub!!)} rms ${rms(with.sub)}; speakers peak ${peak(with.main)} rms ${rms(with.main)}; one track peak ${peak(without.main)} rms ${rms(without.main)}; the boom under 100 Hz: ${db(boom(low(without.main)))} dB before, ${db(boom(with.sub))} now")
        assertTrue(peak(with.sub) in 0.3..0.95, "sub ${peak(with.sub)}")
        assertTrue(rms(low(with.sub)) > 0.9 * rms(with.sub), "only bass in the sub")
        assertTrue(db(boom(with.sub)) > db(boom(low(without.main))) + 12, "far more bass than before")
        assertTrue(rms(with.main) < 1.1 * rms(without.main), "the speakers are no louder: ${rms(with.main)} ${rms(without.main)}")
    }

    @Test
    fun farFireworksAndEverythingElseLeaveTheSubwooferAlone() {
        // an evening's first minutes with no moment of its own: only the village far off
        var t = 0.0
        while ((0..45).any { SnowGlobe.momentAt(42L, SnowGlobe.Occasion.NEW_YEAR, 1, t + it, null) != null } || Fireworks.distant(42L, t + 10).isEmpty()) t += 1.0
        val x = two(true, SnowGlobe.Occasion.NEW_YEAR, t, 40.0, since = -9000.0)
        assertTrue(peak(x.sub!!) == 0.0, "sub ${peak(x.sub)}")
        assertTrue(x.main.contentEquals(two(false, SnowGlobe.Occasion.NEW_YEAR, t, 40.0, since = -9000.0).main), "the rest sounds as it did")
    }

    @Test
    fun theFinaleStaysWithinTheSubwoofer() {
        val x = two(true, SnowGlobe.Occasion.NEW_YEAR, 100.0, SnowGlobe.FINALE_S + 5, since = -2.0)
        println("finale: sub peak ${peak(x.sub!!)} rms ${rms(x.sub)}; speakers peak ${peak(x.main)} rms ${rms(x.main)}")
        assertTrue(x.sub.all { it.isFinite() } && x.main.all { it.isFinite() })
        assertTrue(peak(x.sub) in 0.6..0.95 && peak(x.main) < 1.0, "${peak(x.sub)} ${peak(x.main)}")
    }
}
