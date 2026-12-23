package io.github.bogdanr.polyorama.agent.scene

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.ClapEar
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.timemachine.Prowl
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import io.github.bogdanr.polyorama.core.timemachine.film.Mystery

/**
 * What the room does to the time machine's world (plan time-machine v2). On the wall with a Kinect its microphones open
 * while something prowls round the children, or a world asks them something ([Mystery.listen]), and in that moment a voice, a
 * clap or a bang goes to every wall as [TimeMachine.Cue.HEARD]. Only "there was a sound" is used: nothing is recorded or kept.
 * Without a Kinect nobody is ever heard, and the prowler goes away by itself.
 */
object TimeMachineInput {
    @Volatile private var snap: SceneSnap? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile private var ear: ClapEar? = null
    /** What the microphones caught last while it listened (for `GET /api/timemachine`). */
    @Volatile private var lastSound = ""

    /** Every frame's state from [SceneView.play]. */
    fun play(s: SceneSnap?) {
        snap = s
        val want = s?.def?.id == Scenes.TIMEMACHINE.id && s.surface == Kind.WALL
        if (want && !running) start() else if (!want && running) stop()
    }

    fun stop() = synchronized(this) {
        if (!running) return
        running = false
        thread?.interrupt(); thread = null
    }

    private fun start() = synchronized(this) {
        if (running) return
        running = true
        thread = Thread(::loop, "timemachine-input").apply { isDaemon = true; start() }
    }

    /** The prowl now on this wall and how far into it (null = none), with what the room did so far. */
    private fun now(): Pair<Prowl, Double>? {
        val s = snap ?: return null
        val def = s.def?.takeIf { it.id == Scenes.TIMEMACHINE.id } ?: return null
        val svc = AgentService.instance ?: return null
        val trip = TimeMachine.trip(def, s.params, s.t0Ms, s.pace)
        return Prowl.at(trip, s.seed, TimeMachine.did(s.pace), (svc.showMs() - trip.startMs) / 1000.0)
    }

    /** What the microphones are asked for now: from when to when they count, how far into it we are; null = nothing is listened to. */
    private class Ask(val from: Double, val to: Double, val t: Double, val open: Boolean) {
        fun at(t: Double) = open && t >= from && t < to
        /** The microphones need some seconds to learn how quiet the room is. */
        val soon: Boolean get() = open && t > from - 22 && t < to
    }

    private fun ask(): Ask? {
        now()?.let { (p, t) -> return Ask(Prowl.LISTEN_S, Prowl.LISTEN_END_S, t, p.heardS == null && p.chasedS == null) }
        val s = snap ?: return null
        val def = s.def?.takeIf { it.id == Scenes.TIMEMACHINE.id } ?: return null
        val svc = AgentService.instance ?: return null
        val trip = TimeMachine.trip(def, s.params, s.t0Ms, s.pace)
        return Mystery.at(trip, TimeMachine.did(s.pace), (svc.showMs() - trip.startMs) / 1000.0)?.takeIf { it.first.listen.second > 0 }
            ?.let { (m, t, _) -> Ask(m.listen.first, m.listen.second, t, !m.answered) }
    }

    /** Tells every wall that [cue] happened now. False when it would change nothing. */
    fun cue(cue: TimeMachine.Cue): Boolean {
        val t = if (cue == TimeMachine.Cue.HEARD) ask()?.takeIf { it.at(it.t) }?.t ?: return false
            else now()?.takeIf { (p, t) -> p.chasedS == null && t < p.leaveS }?.second ?: return false
        val svc = AgentService.instance ?: return false
        svc.cluster.sceneAnchor(Scenes.TIMEMACHINE.id) { anchor, t0, now -> TimeMachine.cued(anchor, t0, cue, now) }
        AgentLog.add("time machine: ${cue.name.lowercase()} at ${Math.round(t * 10) / 10.0} s")
        return true
    }

    fun json(): String {
        val n = now()
        return Json.of("running" to running, "prowl" to n?.let { (p, t) ->
            Json.obj("round" to p.round, "s" to Math.round(t * 10) / 10.0, "az" to Math.round(p.az(t)), "near" to Math.round(p.near(t) * 100) / 100.0,
                "listening" to p.listening(t), "found" to p.found, "leaves_s" to Math.round(p.leaveS * 10) / 10.0)
        }, "ear" to (if (ear == null) "none" else if (ear?.live == true) "on" else "off"), "last_sound" to lastSound)
    }

    private fun loop() {
        var mine: ClapEar? = null
        try {
            while (running) {
                val n = ask()
                val want = n?.soon == true
                if (want && mine == null) {
                    val kb = AgentService.instance?.kinect
                    if (kb != null && kb.enabled && kb.state?.optBoolean("present") == true)
                        mine = ClapEar(kb, "time machine", setOf("voice_start", "voice", "clap", "onset")).also { it.start(); ear = it }
                } else if (!want && mine != null) { mine.stop(); mine = null; ear = null }
                val e = mine
                if (e != null && n != null) {
                    while (true) {
                        val c = e.claps.poll() ?: break
                        val at = n.t - (SystemClock.elapsedRealtime() - c.atMs) / 1000.0
                        if (!n.at(at) || !n.at(n.t)) continue
                        lastSound = "${c.kind} ${Math.round(c.aboveDb)} dB over the room at ${Math.round(at * 10) / 10.0} s" + if (c.fromSpeaker) " (a speaker)" else ""
                        AgentLog.add("time machine: heard $lastSound")
                        if (c.fromSpeaker || (c.kind == "onset" && c.aboveDb < BANG_DB)) continue
                        cue(TimeMachine.Cue.HEARD)
                    }
                }
                Thread.sleep(if (e != null) 60 else 500)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            io.github.bogdanr.polyorama.agent.CrashLog.caught("time machine input", t)
        } finally {
            mine?.stop(); ear = null
        }
    }

    /** A knock counts from this far over the room's quiet; a rustle in the box does not. */
    private const val BANG_DB = 18.0
}
