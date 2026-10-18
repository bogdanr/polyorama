package io.github.bogdanr.polyorama.agent

import android.content.ComponentName
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.journey.MediaListener
import io.github.bogdanr.polyorama.core.lamp.LampPolicy
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The one lamp switch of a wall (lamp plan 2026-10-18). Every caller goes through [on] / [off]: the
 * menu, `POST /api/power`, the `standby`/`wake` actions, `/api/cluster`, the HA light, the Kinect and
 * the auto-off timer.
 *
 * "Off" is the fast lamp-off: the watchdog is disarmed ([Guard.turnLampOff]), init switches the light
 * source off (`bl_power=5`) and the fan stops, while Android keeps running (~220 ms). "On" is tvserver
 * PQ 19 = 1 (~210 ms); the guard re-arms once the fan is back. Android never goes to deep standby on
 * these paths, so any remote key, any Kinect of the cluster and Home Assistant can turn the lamp on.
 *
 * While off, a black screen ([LampOffActivity]) sits in front: it stops the launcher's rendering (the
 * fan is off) and swallows the key that turns the lamp back on. The remote's IR interrupt counter is
 * watched too, so a key turns the lamp on even over an app the black screen could not cover.
 *
 * Deep standby stays only as the guard's recovery and for a Power press (Android sleeps by itself;
 * the next Power press wakes it with the lamp).
 */
class Lamp(private val svc: AgentService) {
    companion object {
        /** Poll while off: a key must turn the lamp on at once. */
        private const val OFF_POLL_MS = 120L
        private const val ON_POLL_MS = 1000L
        /** Kinect units send their presence at least this often (freshness is [LampPolicy.FRESH_MS]). */
        const val PRESENCE_EVERY_MS = 3000L
        /**
         * With the fan stopped, the SoC must not cook: light the lamp (the fan runs with it). Bench p2
         * 2026-10-18: 66 -> 76-77 °C plateau in 10 min off (CPU 6 %); 80 stays clear of the 85 alarm.
         */
        private const val HOT_MC = 80_000
        private const val PLAYBACK_EVERY_MS = 2000L
        private const val IR_KEY_EDGES = 4L
        private const val IR_WINDOW_MS = 1500L
    }

    /** The lamp is off by our own lamp-off (Android awake). */
    val off: Boolean get() = svc.guard.lampOff

    /** Lit: Android awake and no lamp-off. */
    val lit: Boolean get() = svc.power.interactive && !off

    @Volatile var litSinceMs = SystemClock.elapsedRealtime(); private set
    @Volatile var offSinceMs = -1L; private set
    @Volatile var lastActivityMs = SystemClock.elapsedRealtime(); private set
    @Volatile var lastActivity = "start"; private set
    /** Why the lamp is as it is (status, HA, logs). */
    @Volatile var reason = "start"; private set
    @Volatile var decision: LampPolicy.Decision? = null; private set
    @Volatile private var manualUntilMs = 0L

    @Volatile var playing = false; private set
    @Volatile var playingWhat: String? = null; private set
    private var playbackAt = 0L

    /** Kinect reports of every unit (this one too), stamped with this unit's clock. */
    private val reports = ConcurrentHashMap<String, LampPolicy.Report>()
    private val arrival = LampPolicy.Arrival()

    private var irCount = -1L
    private val irEdges = ArrayDeque<Pair<Long, Long>>()
    /** The lamp switching makes the receiver count too: no key reading until then. */
    @Volatile private var irQuietUntil = 0L
    @Volatile var irReadable: Boolean? = null; private set

    private val poke = LinkedBlockingQueue<Unit>()
    @Volatile private var running = true
    private var lastPublished: String? = null

    fun start() { thread(name = "lamp", isDaemon = true) { loop() } }

    /**
     * At agent start, before the guard's first tick: a unit found awake, disarmed and dark is a
     * lamp-off from before a restart (update, crash). Keep it off instead of the guard waiting for a
     * fan that won't spin and then running a sleep/wake recovery.
     */
    fun adopt() {
        if (!svc.power.interactive || Sys.getprop(Sys.PROP_GUARD) != Guard.DISARMED || Sys.read(Sys.BL) != "5") return
        if (!svc.guard.turnLampOff("adopted at start")) return
        offSinceMs = SystemClock.elapsedRealtime()
        reason = "off: kept across an agent restart"
        AgentLog.add("lamp: found off at start, kept off")
        LampOffActivity.show(svc)
    }
    fun stop() { running = false; poke.offer(Unit) }

    // ---- the switch -------------------------------------------------------------------------------

    /** Lamp off, Android stays awake. [manual]: a person asked (presence can't undo it for 2 min). */
    @Synchronized
    fun off(why: String, manual: Boolean): String {
        if (!svc.power.interactive) return "already off (standby)"
        if (off) { if (manual) manualUntilMs = SystemClock.elapsedRealtime() + LampPolicy.MANUAL_HOLD_MS; return "already off" }
        val t0 = SystemClock.elapsedRealtime()
        if (!svc.guard.turnLampOff(why)) return "refused: ${svc.guard.lastEvent}"
        var bl = Sys.read(Sys.BL)
        while (bl != "5" && SystemClock.elapsedRealtime() - t0 < 3000) { Thread.sleep(20); bl = Sys.read(Sys.BL) }
        if (bl != "5") {
            // The disarm didn't switch the lamp off: give the watchdog back (the guard re-arms after the fan check).
            svc.guard.lampOffEnded(relitWithPq = false)
            svc.pokeGuard()
            return note("lamp did not switch off (bl_power=$bl): watchdog given back")
        }
        offSinceMs = SystemClock.elapsedRealtime()
        irQuietUntil = offSinceMs + IR_WINDOW_MS
        if (manual) manualUntilMs = offSinceMs + LampPolicy.MANUAL_HOLD_MS
        reason = "off: $why"
        LampOffActivity.show(svc)
        poke.offer(Unit)
        return note("lamp off ($why) after ${offSinceMs - t0} ms")
    }

    /** Lamp on: PQ 19 after a lamp-off, the normal wake from standby. */
    @Synchronized
    fun on(why: String): String {
        val now = SystemClock.elapsedRealtime()
        touch(why)
        if (!svc.power.interactive) {
            reason = "on: $why"
            litSinceMs = now
            return note("wake ($why): ${svc.power.wake()}")
        }
        if (!off) return "already on"
        val rc = runCatching { TvSystem.lightOn() }
        // PQ 19 failed: the guard's recovery (sleep, disarm, wake) relights it a little later.
        svc.guard.lampOffEnded(relitWithPq = rc.isSuccess)
        svc.pokeGuard()
        LampOffActivity.dismiss()
        litSinceMs = SystemClock.elapsedRealtime()
        offSinceMs = -1
        reason = "on: $why"
        poke.offer(Unit)
        return note(rc.fold({ "lamp on ($why): pq19 rc=$it after ${litSinceMs - now} ms, bl_power=${Sys.read(Sys.BL)}" },
            { "lamp on ($why): pq19 failed (${it.message}); the guard recovers it" }))
    }

    /** A key turned this wall on: the person wants the room, so the other walls come on too. */
    fun keyOn(source: String) {
        if (lit) { touch(source); return }
        on(source)
        thread(name = "lamp-key-all") {
            val (r, _) = io.github.bogdanr.polyorama.core.actions.Actions.resolve(io.github.bogdanr.polyorama.core.actions.Actions.WAKE, emptyMap())
            if (r != null) svc.actions.runAll(r, exempt = true, who = "key", self = false)
        }
    }

    /** A sign of a person (key, command): the auto-off counts from now. */
    fun touch(why: String) {
        lastActivityMs = SystemClock.elapsedRealtime()
        lastActivity = why
    }

    /**
     * Android went to sleep. With the lamp off that is the Power key (nothing else sleeps an awake
     * unit: the screen timeout is "never" and the guard's recovery never runs during a lamp-off), and
     * the person wants light: wake it again, the normal wake relights the lamp and the guard re-arms.
     */
    fun screenOff() {
        val wasOff = off
        if (wasOff) svc.guard.lampOffEnded(relitWithPq = false)
        LampOffActivity.dismiss()
        if (wasOff) thread(name = "lamp-power-key") {
            Thread.sleep(300)
            AgentLog.add("lamp: Power pressed while off -> ${on("power key")}")
        }
    }

    private fun note(msg: String): String {
        AgentLog.add(msg)
        publish(force = true)
        return msg
    }

    // ---- presence from 0..N Kinects ---------------------------------------------------------------

    /** One unit's Kinect said [present] (this unit's own, or a member's `kinect_presence` event). */
    fun report(unit: String, present: Boolean, count: Int) {
        reports[unit] = LampPolicy.Report(present, count, SystemClock.elapsedRealtime())
        if (present) poke.offer(Unit)
    }

    fun room(now: Long = SystemClock.elapsedRealtime()): Boolean? = LampPolicy.room(reports.values, now)

    // ---- the loop ---------------------------------------------------------------------------------

    private fun loop() {
        while (running) {
            try { step() } catch (e: Throwable) { AgentLog.add("lamp: ${e.javaClass.simpleName}: ${e.message}") }
            poke.poll(if (off) OFF_POLL_MS else ON_POLL_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        if (ir(now)) { if (off) keyOn("remote key") else touch("remote key") }
        if (now - playbackAt >= PLAYBACK_EVERY_MS) { playbackAt = now; readPlayback() }
        val room = room(now)
        val onArrival = LampPolicy.OnArrival.of(svc.settings.effective("presence_on"))
        if (arrival.update(room, now, manualUntilMs) && onArrival != LampPolicy.OnArrival.OFF && !lit) {
            AgentLog.add("lamp: someone entered -> ${on("presence")}")
            if (onArrival == LampPolicy.OnArrival.LIGHT) {
                val l = svc.cluster.view().state.light
                if (!l.on) svc.cluster.setLight(l.copy(on = true).normalized())
            }
        }
        if (room == true) touchQuiet("presence")
        if (off && Sys.milliC(Sys.T_CPU) >= HOT_MC) AgentLog.add("lamp: CPU hot with the fan stopped -> ${on("hot")}")
        val d = LampPolicy.autoOff(LampPolicy.Input(
            nowMs = now, lit = lit, litSinceMs = litSinceMs, lastActivityMs = lastActivityMs,
            room = room, playing = playing,
            offAfterMin = svc.settings.effective("standby_idle_min")?.toIntOrNull() ?: 10,
        ))
        decision = d
        if (d.off) AgentLog.add("lamp auto-off: ${off(d.reason, manual = false)}")
        publish(force = false)
    }

    /** Presence or playback holds the lamp; it isn't a "key" (no fan-out), only the clock. */
    private fun touchQuiet(why: String) { lastActivityMs = SystemClock.elapsedRealtime(); lastActivity = why }

    /**
     * A remote key: the IR interrupt count rose by [IR_KEY_EDGES] or more within [IR_WINDOW_MS]. The
     * receiver also counts stray light (1–2 now and then, and when the lamp changes); a key press is
     * ~8 at once (bench p2 2026-10-18).
     */
    private fun ir(now: Long): Boolean {
        val n = try {
            File("/proc/interrupts").useLines { lines ->
                lines.firstOrNull { it.contains("RemoteIR") }?.trim()?.split(Regex("\\s+"))?.drop(1)
                    ?.takeWhile { it.all(Char::isDigit) }?.sumOf { it.toLong() }
            }
        } catch (e: Exception) { null }
        if (n == null) { if (irReadable != false) { irReadable = false; AgentLog.add("lamp: IR counter not readable") }; return false }
        irReadable = true
        if (irCount >= 0 && n > irCount) irEdges.addLast(now to (n - irCount))
        irCount = n
        while (irEdges.isNotEmpty() && now - irEdges.first().first > IR_WINDOW_MS) irEdges.removeFirst()
        if (now < irQuietUntil) { irEdges.clear(); return false }
        if (irEdges.sumOf { it.second } < IR_KEY_EDGES) return false
        irEdges.clear()
        return true
    }

    private fun readPlayback() {
        val sessions = try {
            svc.getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(svc, MediaListener::class.java))
        } catch (e: Exception) { null }
        val p = sessions?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        // Audio output counts only when the sessions can't be read (no listener access): it also
        // hears this wall's own sound (ambient scenes, synth), which must not keep the lamp on.
        val audio = sessions == null && svc.getSystemService(AudioManager::class.java).isMusicActive
        val was = playing
        playing = p != null || audio
        playingWhat = p?.packageName ?: if (audio) "audio" else null
        if (playing != was) AgentLog.add("lamp: ${if (playing) "playing (${playingWhat})" else "nothing playing"}")
        if (playing) touchQuiet("playing $playingWhat")
    }

    // ---- status -----------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val now = SystemClock.elapsedRealtime()
        val d = decision
        return Json.obj(
            "on" to lit, "off" to off, "standby" to !svc.power.interactive,
            "reason" to reason,
            "auto_off" to d?.reason, "auto_off_in_s" to d?.secondsLeft,
            "room" to room(now), "people" to LampPolicy.count(reports.values, now),
            "kinects" to reports.count { now - it.value.atMs <= LampPolicy.FRESH_MS },
            "playing" to playingWhat,
            "last_activity" to lastActivity, "last_activity_s" to (now - lastActivityMs) / 1000,
            "manual_hold_s" to ((manualUntilMs - now) / 1000).coerceAtLeast(0),
            "ir" to irReadable,
        )
    }

    /** The `lamp` event: on every state change at once, the countdown at most every 30 s. */
    private fun publish(force: Boolean) {
        val j = json()
        val key = "$lit|$off|$reason|${room()}|$playingWhat|${decision?.reason}"
        if (!force && key == lastPublished) return
        lastPublished = key
        Events.publish("lamp", Json.write(j))
    }
}
