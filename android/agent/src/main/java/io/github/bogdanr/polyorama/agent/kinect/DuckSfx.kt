package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.game.duck.DuckSounds
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Sound
import io.github.bogdanr.polyorama.synth.Synth
import kotlin.concurrent.thread

/**
 * The duck's sounds (plan ball-games v1) through the shared `:synth` engine: [DuckSounds] loaded as samples, each on a raw
 * oscillator of its own ([OSC0] on, below Stick Fight's), and the piano on synth 4 for a feather won. Held only while the
 * game screen is open.
 */
class DuckSfx {
    private var held = false
    private var osc = emptyMap<Sound, Int>()
    private val presets = ArrayList<Int>()

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send(PIANO)
            thread(name = "duck-sfx", isDaemon = true) { load() }
        } catch (e: Exception) {
            AgentLog.add("duck: no sound (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    private fun load() {
        val made = listOf(Sound.QUACK to DuckSounds.quack(), Sound.SCOLD to DuckSounds.scold(), Sound.LAUGH to DuckSounds.laugh(),
            Sound.HIT to DuckSounds.hit(), Sound.SPLASH to DuckSounds.splash(), Sound.PLOP to DuckSounds.plop(),
            Sound.SURFACE to DuckSounds.surface(), Sound.THUD to DuckSounds.thud(), Sound.FLAP to DuckSounds.flap(),
            Sound.PEEP to DuckSounds.peep(), Sound.CROAK to DuckSounds.croak(), Sound.BUZZ to DuckSounds.buzz())
        synchronized(this) {
            if (!held) return
            val m = HashMap<Sound, Int>()
            for ((k, s) in made.withIndex()) {
                val p = Synth.loadSample(s.second, s.second.size, 1, DuckSounds.RATE)
                if (p < 0) continue
                presets += p
                Synth.send("v${OSC0 + k}w7p${p}f440A0,1,8000,1,20,0Z")
                m[s.first] = OSC0 + k
            }
            osc = m
            AgentLog.add("duck: sound on (${m.size} of ${made.size} sounds, ${Synth.stats().latencyMs.toInt()} ms)")
        }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        osc = emptyMap()
        try {
            for (k in 0 until 12) Synth.send("v${OSC0 + k}l0Z")
            Synth.panic()
            for (p in presets) Synth.unloadSample(p)
            presets.clear()
            Synth.release()
        } catch (e: Exception) { AgentLog.add("duck: sound stop failed (${e.message})") }
    }

    /** [at] = 0 left .. 1 right of the wall. */
    @Synchronized
    fun play(s: Sound, at: Double, strength: Double) {
        if (!held) return
        when (s) {
            // one step higher for each feather, up to the tenth
            Sound.FEATHER -> { val n = SCALE[((strength * 10).toInt() - 1).coerceIn(0, 9)]; note(n, 0.8f, 260, 180); note(n + 12, 0.45f, 300, 260) }
            Sound.LEVEL -> for ((k, n) in listOf(67, 72, 76, 79, 84).withIndex()) note(n, 0.9f, if (k == 4) 600 else 160, k * 120L)
            else -> {
                val o = osc[s] ?: return
                val a = GAIN.getOrDefault(s, 2.0) * strength
                try { Synth.send("v${o}Q${f(0.2 + 0.6 * at)}a${f(a)}l1Z") } catch (e: Exception) { /* sound is a nicety: never let it stop the game */ }
            }
        }
    }

    private fun f(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v)

    private fun note(n: Int, vel: Float, ms: Long, afterMs: Long) {
        try {
            val now = Synth.nowMs()
            if (now < 0) { Synth.send("i4n${n}l${vel}Z"); return }
            Synth.sendAt(now + afterMs, "i4n${n}l${vel}Z")
            Synth.sendAt(now + afterMs + ms, "i4n${n}l0Z")
        } catch (e: Exception) { /* as above */ }
    }

    private companion object {
        const val PIANO = "i4iv8K256Z"
        /** First raw osc; Stick Fight's start at 500. */
        const val OSC0 = 480
        val SCALE = intArrayOf(60, 62, 64, 67, 69, 72, 74, 76, 79, 84)
        val GAIN = mapOf(Sound.QUACK to 2.0, Sound.SCOLD to 2.2, Sound.LAUGH to 2.2, Sound.HIT to 3.0, Sound.SPLASH to 2.2,
            Sound.PLOP to 1.6, Sound.SURFACE to 1.2, Sound.THUD to 2.0, Sound.FLAP to 0.8, Sound.PEEP to 1.4, Sound.CROAK to 2.2, Sound.BUZZ to 1.4)
    }
}
