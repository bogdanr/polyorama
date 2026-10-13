package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.CemeterySound
import io.github.bogdanr.polyorama.core.scene.CemeterySynth
import io.github.bogdanr.polyorama.core.scene.Events
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** Plan cimitir-trees-sound v2, S1.3-S1.5: the synthesised stream of one wall. */
class CemeterySynthTest {
    private val seed = 4242L
    private val walls = 3
    private val n = 960
    private val rate = CemeterySynth.RATE

    /** Renders [secs] s of [wall] from show time [fromS]; returns the samples. */
    private fun run(wall: Int, fromS: Double, secs: Double, sound: Int = 2, wind: Int = 2, playing: Boolean = true,
                    synth: CemeterySynth = CemeterySynth(seed, wall)): FloatArray {
        val blocks = (secs * rate / n).toInt()
        val all = FloatArray(blocks * n)
        val buf = FloatArray(n)
        var pos = (fromS * rate).toLong()
        for (b in 0 until blocks) {
            val m = CemeterySound.mix(seed, sound, 2, wind, true, wall, walls, pos.toDouble() / rate)
            synth.render(buf, n, pos, m, true, playing)
            buf.copyInto(all, b * n)
            pos += n
        }
        return all
    }

    private fun rms(a: FloatArray, from: Int = 0, to: Int = a.size): Double {
        var s = 0.0
        for (i in from until to) s += a[i].toDouble() * a[i]
        return kotlin.math.sqrt(s / (to - from))
    }

    @Test fun deterministic() {
        assertContentEquals(run(1, 100.0, 3.0), run(1, 100.0, 3.0))
    }

    @Test fun boundedAndFinite() {
        val a = run(0, 0.0, 120.0, sound = 3)
        for (v in a) assertTrue(v.isFinite() && abs(v) <= 1f, "sample $v")
        assertTrue(rms(a) > 1e-3, "audible: ${rms(a)}")
    }

    @Test fun offIsSilent() {
        for (v in run(0, 50.0, 5.0, sound = 0)) assertTrue(v == 0f)
    }

    @Test fun louderSettingIsLouder() {
        val q = rms(run(2, 300.0, 10.0, sound = 1))
        val l = rms(run(2, 300.0, 10.0, sound = 3))
        assertTrue(l > 2 * q, "quiet $q loud $l")
    }

    @Test fun gustyIsWindierThanCalm() {
        val calm = rms(run(1, 200.0, 30.0, wind = 0))
        val gusty = rms(run(1, 200.0, 30.0, wind = 2))
        println("wind rms calm=$calm gusty=$gusty")
        assertTrue(gusty > 1.5 * calm, "calm $calm gusty $gusty")
        assertTrue(gusty in 0.01..0.08, "the bed stays a background: $gusty")
    }

    @Test fun cawsStandOutOfTheWind() {
        val e = Events.between(seed, Cemetery.KIND_CROWS, Cemetery.CROWS_EVERY_S[2], 0.0, 1e5).first()
        val synth = CemeterySynth(seed, 0)
        var loudest = 0.0
        for (w in 0 until walls) {
            val a = run(w, e.startS, Cemetery.CROWS_S, synth = CemeterySynth(seed, w))
            var b = 0
            while (b + n <= a.size) { loudest = maxOf(loudest, rms(a, b, b + n)); b += n }
        }
        val bed = rms(run(0, e.startS - 40, 20.0, synth = synth))
        println("caw block rms max=$loudest bed=$bed")
        assertTrue(loudest > 2 * bed, "caw $loudest bed $bed")
    }

    @Test fun stopFadesOut() {
        val s = CemeterySynth(seed, 0)
        run(0, 10.0, 1.0, synth = s)
        val tail = run(0, 11.0, 0.5, playing = false, synth = s)
        assertTrue(s.silent)
        assertTrue(abs(tail[tail.size - 1]) < 1e-3)
        // no click at the stop: the first faded block continues the stream smoothly
        assertTrue(abs(tail[0]) < 0.2)
    }
}
