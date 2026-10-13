package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.GhostAudio
import io.github.bogdanr.polyorama.core.scene.GhostSound
import io.github.bogdanr.polyorama.core.scene.GhostSynth
import io.github.bogdanr.polyorama.core.scene.Ghosts
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Plan ghosts-sound v3: only the big pass ghost sings, on its wall, its mouth following the voice. */
class GhostSoundTest {
    private val seed = 4242L
    private val walls = 3
    private val worldW = walls * Ghosts.WALL_W
    private fun firstPass(passes: Int = 2) = Events.between(seed, Ghosts.KIND_PASS, Ghosts.PASS_EVERY_S[passes], 0.0, 1e4).first()

    @Test fun ghostsSceneHasSoundSettingDefaultNormal() {
        val s = Scenes.GHOSTS.settings.last()
        assertEquals("sound", s.key)
        assertEquals("normal", s.options[s.default])
    }

    @Test fun silentWithoutPassOrWithPassesNever() {
        for (t in listOf(0.0, 3.3, 77.0, 500.0)) for (w in 0 until walls)
            assertNull(GhostSound.voice(seed, 0, t, w, walls))
        val e = firstPass()
        assertNull(GhostSound.voice(seed, 2, e.startS - 0.5, 0, walls)?.takeIf { it.gain > 0 })
    }

    @Test fun voiceIsOnOneWallAtATimeAndFollowsTheGhost() {
        val e = firstPass()
        var seams = 0
        var t = e.startS
        while (t < e.startS + Ghosts.PASS_S) {
            val p = Ghosts.pass(seed, 2, t, worldW)!!
            val g = (0 until walls).map { GhostSound.voice(seed, 2, t, it, walls)?.gain ?: 0.0 }
            val a = p.alpha / 0.92
            assertTrue(kotlin.math.abs(g.sum() - a) < 1e-6, "shares add up to the fade at $t: $g")
            if (g.count { it > 1e-6 } > 1) seams++
            if (a > 0.5 && p.x in 50.0..worldW - 50.0) {
                val loud = g.indices.maxBy { g[it] }
                assertEquals((p.x / Ghosts.WALL_W).toInt(), loud, "voice on the ghost's wall at $t")
            }
            t += 0.01
        }
        // 2 seams, each crossed in <= HOP_S (80 ms) = <= 8 steps of 10 ms (+1 for rounding).
        assertTrue(seams <= 2 * 9, "crossfade steps $seams")
    }

    @Test fun everyWallPicksTheSameVariant() {
        val e = firstPass()
        val t = e.startS + 6.0
        val v = (0 until walls).map { GhostSound.voice(seed, 2, t, it, walls)!!.variant }.toSet()
        assertEquals(1, v.size)
    }

    @Test fun mouthFollowsTheVoice() {
        for (variant in 0 until GhostSynth.VARIANTS) {
            var t = 0.0
            while (t < Ghosts.PASS_S) {
                for (style in 0..1) {
                    val m = GhostSynth.mouth(style, variant, t)
                    assertTrue(m in 0.0..1.0, "mouth $m at $t")
                }
                t += 0.02
            }
            // Scary: shut on the inhale (~4.5 s), gaping on the shriek (~7 s).
            assertTrue(GhostSynth.mouth(GhostSynth.SCARY, variant, 4.9) < 0.1)
            assertTrue(GhostSynth.mouth(GhostSynth.SCARY, variant, 7.0) > 0.65)
            // Cute: open while singing (~2.5 s), nearly shut after the last phrase.
            assertTrue(GhostSynth.mouth(GhostSynth.CUTE, variant, 2.5) > 0.5)
            assertTrue(GhostSynth.mouth(GhostSynth.CUTE, variant, 11.8) < 0.1)
        }
        val e = firstPass()
        val p = Ghosts.pass(seed, 2, e.startS + 4.9, worldW, GhostSynth.SCARY)!!
        assertTrue(p.mouth < 0.1)
        assertEquals(1.0, Ghosts.pass(seed, 2, e.startS + 4.9, worldW)!!.mouth)
    }

    @Test fun rendersThePassOnlyOnceVoicesAreInstalled() {
        val rate = GhostSynth.RATE
        val e = firstPass()
        val p = Ghosts.pass(seed, 2, e.startS + 6.0, worldW)!!
        val wall = (p.x / Ghosts.WALL_W).toInt().coerceIn(0, walls - 1)
        val pos = Math.round((e.startS + 6.0) * rate)
        val out = FloatArray(960)
        val a = GhostAudio(rate)
        fun run(blocks: Int): Double {
            var peak = 0.0
            for (b in 0 until blocks) {
                a.render(out, 960, pos + b * 960L, seed, GhostSynth.SCARY, 2, 2, wall, walls, true)
                for (v in out) peak = maxOf(peak, kotlin.math.abs(v.toDouble()))
            }
            return peak
        }
        assertEquals(0.0, run(20))
        val tone = ShortArray((Ghosts.PASS_S * rate).toInt()) { (10000 * kotlin.math.sin(it * 0.05)).toInt().toShort() }
        a.install(GhostSynth.SCARY, Array(GhostSynth.VARIANTS) { tone })
        assertTrue(run(20) > 0.05)
        // Another wall far from the ghost stays silent.
        val far = if (wall == 0) 2 else 0
        val b = GhostAudio(rate).apply { install(GhostSynth.SCARY, Array(GhostSynth.VARIANTS) { tone }) }
        var peak = 0.0
        for (k in 0 until 20) {
            b.render(out, 960, pos + k * 960L, seed, GhostSynth.SCARY, 2, 2, far, walls, true)
            for (v in out) peak = maxOf(peak, kotlin.math.abs(v.toDouble()))
        }
        assertEquals(0.0, peak)
    }
}
