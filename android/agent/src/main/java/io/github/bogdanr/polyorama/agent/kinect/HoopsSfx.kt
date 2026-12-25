package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.game.hoops.HoopsSounds
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Drill
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Phase
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Sound
import io.github.bogdanr.polyorama.synth.Synth
import kotlin.concurrent.thread

/**
 * The music and the sounds of the basketball coach through the shared `:synth` engine. The player's ball is the drum: the bass,
 * the clap and the hat follow [HoopsWorld.pos], which follows the bounces, and stop when the ball stops; each good bounce one
 * after another plays the next higher note. Held only while the game screen is open.
 */
class HoopsSfx {
    private var held = false
    private var osc = emptyMap<Sound, Int>()
    private val presets = ArrayList<Int>()
    private var eighth = 0

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire(); held = true
            Synth.send("i${LEAD}iv4K149Z"); Synth.send("i${BASS}iv2K142Z"); Synth.send("i${CHIME}iv5K148Z") // DX7 marimba, bass 1, vibe 1
            thread(name = "hoops-sfx", isDaemon = true) { load() }
        } catch (e: Exception) { AgentLog.add("hoops: no sound (${e.javaClass.simpleName}: ${e.message})") }
    }

    private fun load() {
        val made = listOf(Sound.GOOD to HoopsSounds.bounce(), Sound.WALL to HoopsSounds.leak(), Sound.JUMP to HoopsSounds.jump())
        synchronized(this) {
            if (!held) return
            val m = HashMap<Sound, Int>()
            for ((k, s) in made.withIndex()) {
                val p = Synth.loadSample(s.second, s.second.size, 1, HoopsSounds.RATE)
                if (p < 0) continue
                presets += p; Synth.send("v${OSC0 + k}w7p${p}f440A0,1,8000,1,20,0Z"); m[s.first] = OSC0 + k
            }
            osc = m
            AgentLog.add("hoops: sound on (${m.size} of ${made.size} sounds, ${Synth.stats().latencyMs.toInt()} ms)")
        }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false; osc = emptyMap()
        try {
            for (k in 0 until 3) Synth.send("v${OSC0 + k}l0Z")
            Synth.panic()
            for (p in presets) Synth.unloadSample(p)
            presets.clear(); Synth.release()
        } catch (e: Exception) { AgentLog.add("hoops: sound stop failed (${e.message})") }
    }

    /** The band, an eighth at a time; [soft] while the coach speaks. */
    @Synchronized
    fun beat(w: HoopsWorld, soft: Boolean) {
        val e = Math.floor(w.pos * 2.0).toInt()
        if (e == eighth) return
        eighth = e
        if (!held) return
        val playing = w.phase == Phase.PLAY && w.drill != Drill.JUMP && w.t - w.bounceAt < 1.4f
        // while he shows, his own ball is heard
        if (w.phase == Phase.SHOW && !w.lesson && w.drill != Drill.PIVOT && w.drill != Drill.STOP && w.drill != Drill.EYES && w.drill != Drill.JUMP && e % 2 == 0) one(Sound.GOOD, 0.8)
        if (!playing && !(w.phase == Phase.PLAY && (w.drill == Drill.JUMP || w.drill == Drill.PIVOT || w.halt != HoopsWorld.Halt.RUN))) return
        val k = (if (soft) 0.55f else 1f) * (0.6f + 0.4f * w.hype); val q = Math.floorMod(e, 16)
        val n = RIFF[q]; if (n > 0) note(BASS, n + KEY[w.drill.ordinal], 0.62f * k, (w.coachBeat * 420).toLong(), 0)
        if (q % 2 == 1) note(DRUMS, 42, 0.34f * k, 50, 0)
        if (q % 4 == 2) note(DRUMS, 39, 0.5f * k, 90, 0)
    }

    @Synchronized
    fun play(s: HoopsWorld.Say, w: HoopsWorld) {
        if (!held) return
        when (s.sound) {
            Sound.GOOD -> { one(Sound.GOOD, 2.4); if (s.k > 0) { val i = (s.k - 1) % 15; note(LEAD, 57 + KEY[w.drill.ordinal] + 12 * (i / 5) + SCALE[i % 5], 0.7f, 200, 0) } }
            // flat and low: no joke, no punishment
            Sound.WRONG -> { note(BASS, 30, 0.8f, 160, 0); note(LEAD, 46, 0.55f, 120, 0) }
            Sound.TEN -> run(0.75f, 75, 69, 72, 76, 81)
            Sound.CATCH -> run(0.75f, 70, 76, 83)
            Sound.MISS -> { note(LEAD, 57, 0.6f, 160, 0); note(LEAD, 52, 0.6f, 260, 150) }
            // the signs of "eyes up" make no sound: that is the exercise
            Sound.SIGNAL -> if (w.drill != Drill.EYES) run(0.6f, 80, 72, 79)
            Sound.COUNT -> run(0.85f, 0, 69)
            Sound.GO -> run(0.95f, 0, 81)
            Sound.END -> run(0.7f, 110, 69, 72, 76)
            Sound.RECORD -> run(0.9f, 100, 69, 72, 76, 81, 76, 81, 84, 88)
            Sound.HELLO -> run(0.6f, 120, 64, 69, 72)
            Sound.WALL -> one(Sound.WALL, 1.6)
            Sound.JUMP -> one(Sound.JUMP, 0.6)
            Sound.WHISTLE -> { for (k in 0..5) note(CHIME, if (k % 2 == 0) 100 else 98, 0.6f, 40, k * 45L) }
            Sound.BELL -> { run(1f, 0, 93); run(0.7f, 90, 86, 98) }
        }
    }

    private fun one(s: Sound, gain: Double) { val o = osc[s] ?: return; send("v${o}Q0.5a${f(gain)}l1Z") }
    private fun run(vel: Float, gap: Long, vararg n: Int) { for ((k, x) in n.withIndex()) note(CHIME, x, vel, if (k == n.size - 1) 700 else 200, k * gap) }

    private fun f(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v)
    /** Sound is a nicety: it never stops the game. */
    private fun send(m: String) { try { Synth.send(m) } catch (e: Exception) { } }

    private fun note(i: Int, n: Int, vel: Float, ms: Long, after: Long) {
        try {
            val now = Synth.nowMs(); val v = f(vel.toDouble().coerceIn(0.05, 1.0))
            if (now < 0) { Synth.send("i${i}n${n}l${v}Z"); return }
            Synth.sendAt(now + after, "i${i}n${n}l${v}Z"); Synth.sendAt(now + after + ms, "i${i}n${n}l0Z")
        } catch (e: Exception) { }
    }

    private companion object {
        const val LEAD = 4; const val BASS = 5; const val CHIME = 6; const val DRUMS = 10
        /** Raw oscillators, where the duck's are too: only one game is open. */
        const val OSC0 = 480
        val SCALE = intArrayOf(0, 3, 5, 7, 10)
        /** Two bars of eighths; 0 = silence. */
        val RIFF = intArrayOf(33, 0, 33, 36, 0, 38, 33, 0, 33, 0, 40, 38, 0, 36, 31, 0)
        val KEY = intArrayOf(0, 2, -2, 3, 0, 5, 2, 0, 3, -2, 2, 5)
    }
}
