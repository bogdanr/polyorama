package io.github.bogdanr.polyorama.agent

import android.content.ComponentName
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.journey.MediaListener
import io.github.bogdanr.polyorama.core.lamp.LampPolicy
import io.github.bogdanr.polyorama.core.lamp.RoomPower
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
 * While off, everything that only makes pixels or sound pauses in place ([Dark]); with another app in
 * front a black screen ([LampOffActivity]) stops it and swallows the key that turns the lamp back on. The remote is also read from the
 * kernel's IR decoder ([IrKeys]), so a key turns the lamp on even over an app the black screen could
 * not cover. Only decoded frames count: stray infrared (a Kinect's projector) never wakes a wall.
 *
 * Deep standby stays only as the guard's recovery. A short Power press toggles the lamp where the
 * agent can read the power key ([PowerKey]); elsewhere Android handles it (sleep or its power menu)
 * and [screenOff] relights a lamp that was off.
 */
class Lamp(private val svc: AgentService) {
    companion object {
        /** Keys act at once ([IrKeys], [LampOffActivity]) and presence pokes the loop ([report]). */
        private const val POLL_MS = 1000L
        /** Kinect units send their presence at least this often (freshness is [LampPolicy.FRESH_MS]). */
        const val PRESENCE_EVERY_MS = 3000L
        /**
         * A lamp-off from here is logged with its heat (the fan runs with the lamp). Bench p2 2026-10-18:
         * 66 -> 76-77 °C plateau in 10 min off (CPU 6 %). Hot in the dark: [LampPolicy.HotDark].
         */
        private const val HOT_MC = 80_000
        private const val PLAYBACK_EVERY_MS = 2000L
        /** The clocks below are saved this often, so an agent restart can't restart the countdowns. */
        private const val SAVE_EVERY_MS = 30_000L
        /** A failed automatic lamp-off is tried again after these (then the last one, repeated). */
        private val OFF_RETRY_MS = longArrayOf(30_000L, 60_000L, 120_000L)
        private const val CLOCK_FILE = "lamp_clock.txt"
        private val VIDEO_OPEN = setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING)
    }

    /** The lamp is off by our own lamp-off (Android awake). */
    val off: Boolean get() = svc.guard.lampOff

    /** Lit: Android awake and no lamp-off. */
    val lit: Boolean get() = svc.power.interactive && !off

    /** When the lamp came on. An agent restart doesn't relight anything: assume it has been on for a while. */
    @Volatile var litSinceMs = SystemClock.elapsedRealtime() - 60_000; private set
    @Volatile var offSinceMs = -1L; private set
    @Volatile var lastActivityMs = SystemClock.elapsedRealtime(); private set
    @Volatile var lastActivity = "start"; private set
    /** Last real input of a person (key, command, action, a lamp-on asked for): the cap counts from here. */
    @Volatile var lastHumanMs = SystemClock.elapsedRealtime(); private set
    /** The lamp went off by the cap: presence can't relight it, only a person (lamp failsafes v1). */
    @Volatile var capOff = false; private set
    private var savedAt = 0L
    private var offFails = 0
    private var offRetryAtMs = 0L
    private var noListenerLogged = false
    /** Since when the launcher shows the "Lamp off" idle (black), -1 = not showing it. */
    @Volatile private var blackIdleSinceMs = -1L
    /** Since when this wall is a ceiling or floor with nothing to show (CF4), -1 = it isn't. */
    @Volatile private var surfaceDarkSinceMs = -1L
    /** The lamp is off because of [surfaceDarkSinceMs]: a scene with a picture here relights it. */
    @Volatile private var surfaceOff = false
    /** Why the lamp is as it is (status, HA, logs). */
    @Volatile var reason = "start"; private set
    @Volatile var decision: LampPolicy.Decision? = null; private set
    @Volatile private var manualUntilMs = 0L
    /** A dark pause with the lamp left lit (`POST /api/dev/dark`): tests D1 where [off] can't (p4). */
    @Volatile private var trialDark = false

    @Volatile var playing = false; private set
    @Volatile var playingWhat: String? = null; private set
    /** A video app's media session is playing or paused ([io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS]). */
    @Volatile var videoOpen = false; private set

    /**
     * Dark for a video on another wall ([io.github.bogdanr.polyorama.core.lamp.VideoDark], owner
     * 2026-12-04): until this time (elapsedRealtime) remote keys and presence don't relight this wall;
     * the video's wall renews it, and it runs out by itself if that wall goes quiet. 0 = not dark for a video.
     */
    @Volatile private var videoDarkUntilMs = 0L
    @Volatile private var videoDarkFrom = -1
    /** Why it is dark: "video" or "lesson" (a child's lesson on [videoDarkFrom], learn/LessonRoom). */
    @Volatile private var videoDarkCause = "video"
    /**
     * A person lit this wall since the last darken (Power, a key, phone, web): the hold of a video or a lesson leaves it
     * lit. Not kept across a restart, so a wall restarted while dark for a film or a lesson goes dark again and takes
     * the lease at the next hold (lessons 2026-12-11; films 2026-12-19: an update restarted five dark walls mid-film,
     * they forgot why they were dark and a volume press for the film lit the room).
     */
    @Volatile private var litByPerson = false
    val videoDark: Boolean get() = SystemClock.elapsedRealtime() < videoDarkUntilMs
    /** The wall whose video keeps this one dark, or -1. */
    val videoDarkWall: Int get() = if (videoDark) videoDarkFrom else -1
    private var videoKeyLogged = 0L
    /** The active wall's side: darkens and lights the other walls ([VideoRoom]). */
    private val videoRoom = VideoRoom(svc)
    private var playbackAt = 0L

    /** Kinect reports of every unit (this one too), stamped with this unit's clock. */
    private val reports = ConcurrentHashMap<String, LampPolicy.Report>()
    private val arrival = LampPolicy.Arrival()
    private val hot = LampPolicy.HotDark(relight = !Sys.FAN_ALONE)
    private val fanCool = LampPolicy.FanCool()

    private val irKeys = IrKeys(::irKey)
    /** The Power key as the lamp switch (plan power-key v1). */
    private val powerKey = PowerKey(svc, ::powerPress)
    /** When a remote key last turned the lamp on (-1 = never): the same Power frame must not turn it off again. */
    @Volatile private var litByKeyAtMs = -1L

    private val poke = LinkedBlockingQueue<Unit>()
    @Volatile private var running = true
    private var lastPublished: String? = null

    fun start() {
        restoreClocks()
        svc.roomLight.restore() // before the first arrival: an agent restart must not light a bright room
        thread(name = "lamp", isDaemon = true) { loop() }
        irKeys.start()
        powerKey.start()
    }

    /**
     * At agent start, before the guard's first tick: a unit found awake, disarmed and dark is a
     * lamp-off from before a restart (update, crash). Keep it off instead of the guard waiting for a
     * fan that won't spin and then running a sleep/wake recovery.
     */
    fun adopt() {
        if (!svc.power.interactive || Sys.getprop(Sys.PROP_GUARD) != Guard.DISARMED || Sys.read(Sys.BL) != Sys.BL_OFF) return
        if (!svc.guard.turnLampOff("adopted at start")) return
        if (!Sys.lampPin(false)) AgentLog.add("lamp: its own switch did not go off")
        offSinceMs = SystemClock.elapsedRealtime()
        reason = "off: kept across an agent restart"
        AgentLog.add("lamp: found off at start, kept off")
        darken()
    }
    fun stop() { running = false; poke.offer(Unit) }
    /** Run a step now (the wall picker opened: the dark walls light at once). */
    fun nudge() { poke.offer(Unit) }

    /**
     * A video wall's word ([VideoRoom]): dark = lamp off and keys ignored, hold = still dark,
     * wake = lit again (only when it was the video that darkened it).
     */
    fun videoDark(what: io.github.bogdanr.polyorama.core.lamp.VideoDark.Step, fromWall: Int, cause: String = "video"): String {
        val now = SystemClock.elapsedRealtime()
        val lease = io.github.bogdanr.polyorama.core.lamp.VideoDark.LEASE_MS
        return when (what) {
            io.github.bogdanr.polyorama.core.lamp.VideoDark.Step.DARKEN -> {
                videoDarkUntilMs = now + lease; videoDarkFrom = fromWall; videoDarkCause = cause
                litByPerson = false
                if (lit) off("$cause on wall ${fromWall + 1}", manual = false) else "already dark"
            }
            io.github.bogdanr.polyorama.core.lamp.VideoDark.Step.HOLD -> when {
                // Dark for it but lit: the darken's off failed (the lamp was still relighting, 2026-12-12); try again
                // (not a wall that heat relit).
                videoDark -> {
                    videoDarkUntilMs = now + lease
                    if (lit && !litByPerson && reason != "on: hot") off("$cause on wall ${fromWall + 1}", manual = false) else "held"
                }
                // Not dark for it, and no person lit this wall since: it restarted (an install, a crash) or its lease ran
                // out while the video's wall was out of reach. Dark again, keys ignored again (lessons 2026-12-11,
                // films 2026-12-19). Heat that relit it keeps it lit.
                !litByPerson -> {
                    videoDarkUntilMs = now + lease; videoDarkFrom = fromWall; videoDarkCause = cause
                    AgentLog.add("lamp: dark again for the $cause on wall ${fromWall + 1} (its hold, this wall had forgotten it)")
                    if (lit && reason != "on: hot") off("$cause on wall ${fromWall + 1}", manual = false) else if (lit) "lit by heat" else "already dark"
                }
                else -> "lit by a person"
            }
            io.github.bogdanr.polyorama.core.lamp.VideoDark.Step.WAKE -> if (videoDark) {
                videoDarkUntilMs = 0
                if (off) on("$cause on wall ${fromWall + 1} ended") else "already lit"
            } else "not dark for a video"
            io.github.bogdanr.polyorama.core.lamp.VideoDark.Step.NONE -> "dark|hold|wake"
        }
    }

    // ---- the switch -------------------------------------------------------------------------------


    /** Lamp off, Android stays awake. [manual]: a person asked (presence can't undo it for 2 min). */
    @Synchronized
    fun off(why: String, manual: Boolean): String {
        if (!svc.power.interactive) return "already off (standby)"
        if (off) {
            // A person's off over a dark surface's: it stays off when a scene with a picture here starts.
            if (manual) { manualUntilMs = SystemClock.elapsedRealtime() + LampPolicy.MANUAL_HOLD_MS; surfaceOff = false }
            return "already off"
        }
        // Hot is no reason to stay lit (owner 2026-12-12; a refusal above 80 °C left walls on after Power):
        // with the fan stopped the dark-heat rule ([LampPolicy.HotDark]) relights only after a minute at 90 °C.
        val mc = Sys.milliC(Sys.T_CPU)
        if (!Sys.FAN_ALONE && mc >= HOT_MC) AgentLog.add("lamp off at SoC ${mc / 1000} °C: the fan stops; relit only after a minute at ${LampPolicy.HotDark.RELIGHT_MC / 1000} °C")
        val t0 = SystemClock.elapsedRealtime()
        if (!svc.guard.turnLampOff(why)) return offFailed(manual, "refused: ${svc.guard.lastEvent}")
        var bl = Sys.read(Sys.BL)
        while (bl != Sys.BL_OFF && SystemClock.elapsedRealtime() - t0 < 3000) { Thread.sleep(20); bl = Sys.read(Sys.BL) }
        if (bl != Sys.BL_OFF) {
            // The disarm didn't switch the lamp off: give the watchdog back (the guard re-arms after the fan check).
            svc.guard.lampOffEnded(relitWithPq = false)
            svc.pokeGuard()
            return offFailed(manual, note("lamp did not switch off (bl_power=$bl): watchdog given back"))
        }
        if (!Sys.lampPin(false)) {
            Sys.lampPin(true)
            on("switch failed")
            return offFailed(manual, note("lamp off undone: its own switch did not go off"))
        }
        // HY300 Pro+: its firmware powers the projector off ~14 s after the fan stops. The lamp is dark
        // already (the wait is not seen); if the vendor's handler cannot be stopped, light it again.
        FanErrorGuard.disarm()?.let { why2 ->
            on("fan-error guard")
            return offFailed(manual, note("lamp off undone: $why2"))
        }
        // HY450C: init's fan2power stops nothing there; the fan's own pin does (and dark cooling brings it back).
        if (Sys.HY450C && !Sys.fanOff()) AgentLog.add("lamp off: HY450C fan did not switch off (${FanPin.state})")
        offFails = 0
        offRetryAtMs = 0
        offSinceMs = SystemClock.elapsedRealtime()
        if (manual) { manualUntilMs = offSinceMs + LampPolicy.MANUAL_HOLD_MS; surfaceOff = false }
        reason = "off: $why"
        darken()
        WallScreen.lamp(false)
        ColourTestOverlay.hide() // a test field must not be what the wall shows when the lamp comes back
        poke.offer(Unit)
        svc.updaterIfStarted?.lampOff()
        return note("lamp off ($why) after ${offSinceMs - t0} ms")
    }

    /** An automatic off failed: try again later, not every second (the lamp would flap with the watchdog). */
    private fun offFailed(manual: Boolean, msg: String): String {
        if (manual) return msg
        val wait = OFF_RETRY_MS[offFails.coerceAtMost(OFF_RETRY_MS.size - 1)]
        offFails++
        offRetryAtMs = SystemClock.elapsedRealtime() + wait
        Events.publish("alarm", Json.write(Json.obj("what" to "lamp_off_failed", "detail" to msg, "retry_s" to wait / 1000)))
        return "$msg; retry in ${wait / 1000} s"
    }

    /** Lamp on: PQ 19 after a lamp-off, the normal wake from standby. */
    @Synchronized
    fun on(why: String): String {
        val now = SystemClock.elapsedRealtime()
        if (LampPolicy.litHere(why)) workUntilMs = now + LampPolicy.WORK_HOLD_MS
        // Any other light (a person on the phone or web, Power, a wake fanned out by a key on the
        // video's wall) ends a video's dark; heat relights for safety and keeps it.
        // A child's lesson: another wall's wake (a key there wakes the room, RoomPower WAKE, or the older "wake" action)
        // does not light this one; Power (the room's switch) and a person here (phone, web) do, and the lesson then leaves it lit (2026-12-11: p2 relit p6 and p8).
        if (videoDark && videoDarkCause == "lesson" && (why.startsWith("by peer") || why.startsWith("key on wall"))) {
            AgentLog.add("lamp: wake $why ignored, dark for the lesson on wall ${videoDarkFrom + 1}")
            return "dark for the lesson on wall ${videoDarkFrom + 1}"
        }
        if (LampPolicy.byPerson(why)) litByPerson = true
        if (why != "hot") videoDarkUntilMs = 0
        // Presence and heat light the lamp by themselves: only the idle clock, not a person's input.
        if (why == "presence" || why == "hot") touchQuiet(why) else touch(why)
        if (Sys.lampPinOff() && !Sys.lampPin(true)) AgentLog.add("lamp on: its own switch did not go on")
        if (!svc.power.interactive) {
            reason = "on: $why"
            litSinceMs = now
            return note("wake ($why): ${svc.power.wake()}")
        }
        if (!off) {
            if (!trialDark) return "already on"
            trialDark = false
            Dark.set(0)
            return "trial dark pause ended"
        }
        // Un-pause first: the scene's next frame is queued before the light arrives.
        Dark.set(0)
        WallScreen.lamp(true) // before the light: a lamp-off light reading must not overlap it
        val rc = runCatching {
            if (TvSystem.movedCodes) TvSystem.fwLightOn(svc) ?: error(TvSystem.fwError ?: "setBacklightEnable unavailable") else TvSystem.lightOn()
        }
        // HY450: init switched the fan off with the lamp, and nothing else switches it back.
        if (Sys.HY450 && !Sys.fanOn()) AgentLog.add("lamp on: HY450 fan did not switch on")
        // PQ 19 failed: the guard's recovery (sleep, disarm, wake) relights it a little later.
        svc.guard.lampOffEnded(relitWithPq = rc.isSuccess)
        svc.pokeGuard()
        FanErrorGuard.rearmLater()
        LampOffActivity.dismiss()
        litSinceMs = SystemClock.elapsedRealtime()
        offSinceMs = -1
        surfaceOff = false
        reason = "on: $why"
        poke.offer(Unit)
        return note(rc.fold({ "lamp on ($why): pq19 rc=$it after ${litSinceMs - now} ms, bl_power=${Sys.read(Sys.BL)}" },
            { "lamp on ($why): pq19 failed (${it.message}); the guard recovers it" }))
    }

    /**
     * A key turned this wall on: the person wants the room, so the other walls come on too. One press
     * reaches both the black screen and [IrKeys]: synchronized, so only the first one fans out.
     */
    @Synchronized
    fun keyOn(source: String) {
        if (lit) { touch(source); return }
        // Dark for a video on another wall: the remote is driving that video (OK = pause), not this
        // wall. Up held there lights the room; Power still lights this wall.
        if (videoDark && source != "power key") {
            val now = SystemClock.elapsedRealtime()
            if (now - videoKeyLogged > 60_000) { videoKeyLogged = now; AgentLog.add("lamp: $source ignored, dark for the video on wall ${videoDarkFrom + 1}") }
            return
        }
        // A ceiling or floor with nothing to show stays dark: the remote drives the walls, and every
        // key would light it for nothing (CF4). Leaving the scene relights it ([surfaceDark]).
        if (surfaceOff && surfaceDarkSinceMs >= 0) { touch(source); return }
        on(source)
        val power = source == "power key"
        if (!power) litByKeyAtMs = SystemClock.elapsedRealtime()
        // The room comes on (only the room: a key in one room must not light another).
        tellRoom(if (power) RoomPower.Word.ON else RoomPower.Word.WAKE)
    }

    /**
     * A short Power press ([PowerKey]): one decision for the room ([RoomPower.press]): any wall of the
     * room lit -> the room goes off, all dark -> the room comes on. Android stays awake. The off is a
     * manual off (presence waits 2 min). The [device]'s own button on a dark projector lights it alone.
     */
    @Synchronized
    fun powerPress(device: String) {
        val now = SystemClock.elapsedRealtime()
        if (RoomPower.lightsAlone(device, svc.power.interactive, lit)) {
            roomToldAtMs = now // pressed again while the lamp warms up: the same press, not "room off"
            AgentLog.add("lamp: own button, this wall alone -> ${on("power key")}")
            return
        }
        val others = othersLit()
        when (RoomPower.press(svc.power.interactive, lit, others, now, roomToldAtMs, litByKeyAtMs)) {
            LampPolicy.PowerPress.ON -> { decided(RoomPower.Word.ON, now); keyOn("power key") }
            LampPolicy.PowerPress.OFF -> {
                decided(RoomPower.Word.OFF, now)
                tellRoom(RoomPower.Word.OFF)
                AgentLog.add("lamp: Power, room off (this wall ${if (lit) "lit" else "dark"}, another lit: $others) -> ${off("power key", manual = true)}")
            }
            LampPolicy.PowerPress.NONE -> touch("power key")
        }
    }

    /** This wall's decision for a Power press: a peer's reading of the same press within [RoomPower.SAME_PRESS_MS] follows it. */
    private fun decided(w: RoomPower.Word, now: Long) { pressWord = w; pressWordAtMs = now; roomToldAtMs = now }
    @Volatile private var pressWord: RoomPower.Word? = null
    @Volatile private var pressWordAtMs = -1L
    /** When a Power word for the room was last decided here or heard from a wall (-1 = never). */
    @Volatile private var roomToldAtMs = -1L
    private var roomKeyLogged = 0L

    /**
     * A word from another wall of the room (`POST /api/lamp/room`): Power off / on, or a key that lit a
     * dark room. Ignored when this wall decided the other way for the same press ([RoomPower.follow]).
     */
    @Synchronized
    fun roomWord(w: RoomPower.Word, fromWall: Int): String {
        val now = SystemClock.elapsedRealtime()
        if (!RoomPower.follow(w, now, pressWord, pressWordAtMs))
            return note("lamp: ${w.word} from wall ${fromWall + 1} ignored, this wall decided ${pressWord?.word} for the same press")
        if (w != RoomPower.Word.WAKE) { pressWord = w; pressWordAtMs = now; roomToldAtMs = now }
        val by = if (w == RoomPower.Word.WAKE) "key on wall ${fromWall + 1}" else "power key on wall ${fromWall + 1}"
        return when (w) {
            RoomPower.Word.OFF -> off(by, manual = true)
            RoomPower.Word.ON, RoomPower.Word.WAKE -> if (lit) { touch(by); "already on" } else on(by)
        }
    }

    /** The other members of this wall's room. */
    private fun roomPeers() = runCatching {
        val room = svc.room.myRoom()
        svc.store.members().filter { it.room == room && it.unitId != svc.store.unitId }
    }.getOrElse { emptyList() }

    /** Another wall of the room is lit (from its last `lamp` event). */
    fun othersLit(): Boolean = roomPeers().any { m ->
        svc.memberView.connected(m.unitId) &&
            svc.memberView.state(m.unitId)["lamp"]?.let { runCatching { org.json.JSONObject(it).optBoolean("on") }.getOrNull() } == true
    }

    /** Tells every other wall of the room [w], all at once (one that doesn't answer doesn't hold the rest up). */
    private fun tellRoom(w: RoomPower.Word) {
        val me = svc.cluster.prefs.wall
        val addrs = roomPeers().mapNotNull { m -> svc.store.addrOf(m.unitId)?.let { m.wall to it } }
        for ((wall, addr) in addrs) thread(name = "lamp-room-${wall + 1}", isDaemon = true) {
            val r = io.github.bogdanr.polyorama.agent.launcher.Peers.call(addr, "POST", "/api/lamp/room?do=${w.word}&from=$me", 4000)
            if (r.startsWith("error") || !r.contains("\"ok\":true")) AgentLog.add("lamp: room ${w.word} -> wall ${wall + 1}: ${r.take(120)}")
        }
    }

    /** A key from the IR decoder ([IrKeys]). Power is [PowerKey]'s where it reads the key itself. */
    private fun irKey(device: String, code: Int) {
        val k = RoomPower.key(device, code)
        if (k == RoomPower.Key.POWER && powerKey.active) return
        remoteKey(k)
    }

    /** A key that reached the black screen or the dark launcher (an Android key code). */
    fun screenKey(keyCode: Int) {
        val k = RoomPower.androidKey(keyCode)
        if (k == RoomPower.Key.POWER && powerKey.active) return
        remoteKey(k)
    }

    /**
     * A remote key: lamp on if it is off, otherwise it holds the lamp. While another wall of the room
     * is lit only Home and Power light this one ([RoomPower.keyLights]): the volume and the arrows are
     * that wall's (YouTube). [key] HOME by default: the pad's PS button is meant to wake.
     */
    fun remoteKey(key: RoomPower.Key = RoomPower.Key.HOME) {
        if (!off) { touch("remote key"); return }
        if (!RoomPower.keyLights(key, othersLit())) {
            val now = SystemClock.elapsedRealtime()
            if (now - roomKeyLogged > 60_000) { roomKeyLogged = now; AgentLog.add("lamp: remote key ignored, another wall of the room is lit (Home lights this one)") }
            return
        }
        keyOn("remote key")
    }

    /** A sign of a person (key, command): the auto-off and the cap count from now. */
    fun touch(why: String) {
        val now = SystemClock.elapsedRealtime()
        lastActivityMs = now
        lastHumanMs = now
        lastActivity = why
        if (capOff) { capOff = false; saveClocks(now) }
    }

    /**
     * Android went to sleep. With the lamp off that is the Power key (nothing else sleeps an awake
     * unit: the screen timeout is "never" and the guard's recovery never runs during a lamp-off), and
     * the person wants light: wake it again, the normal wake relights the lamp and the guard re-arms.
     */
    fun screenOff() {
        val wasOff = off
        if (wasOff) svc.guard.lampOffEnded(relitWithPq = false)
        Dark.set(0) // asleep: the launcher's own pause/resume takes over
        LampOffActivity.dismiss()
        if (wasOff) thread(name = "lamp-power-key") {
            Thread.sleep(300)
            AgentLog.add("lamp: Power pressed while off -> ${on("power key")}")
        }
    }

    /**
     * The dark pause (plan dark-pause v1 D1). With our launcher in front it *is* the lamp-off: no
     * Activity switch, so the relight is one render-mode switch. Another app in front (Plex,
     * YouTube…) still gets the black screen, which stops it.
     */
    private fun darken() {
        Dark.set(1)
        if (HomeActivity.current == null) LampOffActivity.show(svc)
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

    /**
     * Someone walked in, but the room is too bright for the picture (plan lamp-light-gate v1): the lamp
     * stays off. Only this arrival is swallowed; a key or a command still turns it on.
     * A boot never turns the lamp off to measure the room any more (owner 2026-11-12, plan lamp-light-gate
     * v2): the room is measured with the lamp on while the wall is dark ([ScreenLight]), and the light
     * only keeps presence from lighting an unlit lamp.
     */
    private fun brightRoom(now: Long): Boolean {
        if (!svc.roomLight.blocksPresence(now)) return false
        val r = svc.roomLight.current(now)
        reason = "presence: room ${r?.level?.id ?: "?"}"
        AgentLog.add("lamp: someone entered, room ${r?.level?.id} (${r?.source?.id} of ${r?.unit}) -> lamp stays off " +
            "(presence_max_light ${svc.roomLight.gate().id})")
        publish(force = true)
        return true
    }

    // ---- the loop ---------------------------------------------------------------------------------

    private fun loop() {
        while (running) {
            try { step() } catch (e: Throwable) { AgentLog.add("lamp: ${e.javaClass.simpleName}: ${e.message}") }
            poke.poll(POLL_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        WallScreen.lamp(lit) // the room-light meter's view of the lamp (wakes from standby, adopt, Power)
        if (now - playbackAt >= PLAYBACK_EVERY_MS) { playbackAt = now; readPlayback() }
        val room = room(now)
        val onArrival = LampPolicy.OnArrival.of(svc.settings.effective("presence_on"))
        if (arrival.update(room, now, manualUntilMs, capOff) && onArrival != LampPolicy.OnArrival.OFF && !lit && !videoDark &&
            surfaceDarkSinceMs < 0 && !brightRoom(now)) {
            AgentLog.add("lamp: someone entered -> ${on("presence")}")
            if (onArrival == LampPolicy.OnArrival.LIGHT) {
                val l = svc.cluster.view().state.light
                if (!l.on) svc.cluster.setLight(l.copy(on = true).normalized())
            }
        }
        if (room == true) touchQuiet("presence")
        // Only the way back is reconciled here: a lamp-off sets the dark level itself (darken).
        if (!off && Dark.on && !trialDark) Dark.set(0)
        hotInTheDark(now)
        fanWithTheLamp(now)
        videoRoom.step(this, now)
        if (off && now - cpuCheckedAtMs >= 60_000) { cpuCheckedAtMs = now; DarkCpu.recheck() }
        val d = LampPolicy.autoOff(LampPolicy.Input(
            nowMs = now, lit = lit, litSinceMs = litSinceMs, lastActivityMs = lastActivityMs,
            room = room, playing = playing,
            offAfterMin = LampPolicy.offAfterMin(svc.settings.effective("standby_idle_min")),
            lastHumanMs = lastHumanMs,
        ))
        decision = d
        if (!d.off && now >= offRetryAtMs && blackIdleOff(now, room)) AgentLog.add("lamp idle off: ${off("idle: lamp off", manual = false)}")
        surfaceStep(now)
        if (d.off && now >= offRetryAtMs) {
            val r = off(d.reason, manual = false)
            if (d.cap && off) { capOff = true; saveClocks(now) }
            AgentLog.add("lamp auto-off: $r")
        }
        if (now - savedAt >= SAVE_EVERY_MS) saveClocks(now)
        if (lit != loggedLit) { loggedLit = lit; LampLog.add(svc, lit, reason, room, LampPolicy.count(reports.values, now), lastActivity, (now - lastHumanMs) / 1000) }
        publish(force = false)
    }
    private var loggedLit: Boolean? = null

    /** Dev: pause in the dark at [level] (0 ends it) without touching the lamp. */
    @Synchronized
    fun trialDark(level: Int): String {
        if (off) return "refused: the lamp is off"
        trialDark = level > 0
        Dark.set(level.coerceIn(0, 2))
        return "dark ${Dark.level} (lamp untouched)"
    }

    /**
     * HY450C: only we switch its fan ([FanPin]). A lamp lit by anything else (the remote's Power, the
     * vendor's wake) must not run without it, and a lamp that was off before we started (the bootloader
     * leaves the fan on) must not keep it running.
     */
    private fun fanWithTheLamp(now: Long) {
        litFan(now)
        if (!Sys.HY450C || now - fanForcedAtMs < 5000) return
        val bl = Sys.read(Sys.BL)
        if (bl == "0") {
            darkFanTried = false
            // A fan just switched on with the lamp reads 0 while it spins up.
            if (!FanPin.low && (now - litSinceMs < 5000 || Sys.fanRpm() != 0)) return
            fanForcedAtMs = now
            AgentLog.add("lamp: lit with the fan stopped -> fan on (${if (Sys.fanOn()) "ok" else "FAILED: ${FanPin.state}"})")
        } else if (off && bl == Sys.BL_OFF && !fanCool.on && !FanPin.low && !darkFanTried && (Sys.fanRpm() ?: 0) > 0) {
            darkFanTried = true // once per lamp-off: without root it cannot be stopped
            fanForcedAtMs = now
            AgentLog.add("lamp: off with the fan running -> fan off (${if (Sys.fanOff()) "ok" else "FAILED: ${FanPin.state}"})")
        }
    }
    /** Every wall with a fan switch: lit means the fan runs ([LampPolicy.LitFan]). */
    private fun litFan(now: Long) {
        if (!Sys.HY450) return
        when (litFan.update(lit, litSinceMs, !lit || Sys.read(Sys.PRJ_FAN) != "0", now) { Sys.fanRpm() }) {
            LampPolicy.LitFan.Action.NONE -> {}
            LampPolicy.LitFan.Action.FAN_ON -> {
                val r = "lamp: lit with the fan stopped (switch ${Sys.read(Sys.PRJ_FAN)}, ${Sys.fanRpm()} rpm) -> fan on (${if (Sys.fanOn()) "ok" else "FAILED"})"
                AgentLog.add(r)
                Events.publish("alarm", Json.write(Json.obj("what" to "lit_fan_stopped", "detail" to r)))
            }
            LampPolicy.LitFan.Action.LAMP_OFF -> {
                val r = off("the fan does not turn", manual = false)
                if (off) { capOff = true; saveClocks(now) } // presence must not light it again: a person looks first
                AgentLog.add("lamp: the fan does not turn with the lamp lit (${Sys.fanRpm()} rpm, under ${LampPolicy.LitFan.MIN_RPM}) -> $r")
                Events.publish("alarm", Json.write(Json.obj("what" to "lit_fan_dead", "detail" to r)))
            }
        }
    }
    private val litFan = LampPolicy.LitFan()
    private var fanForcedAtMs = -5000L
    private var cpuCheckedAtMs = 0L
    private var darkFanTried = false

    /** Fan stopped with the lamp (D2): shed first, light the lamp for the fan only as the last resort (HY450: the fan alone). */
    private fun hotInTheDark(now: Long) {
        // Awake or woken by another way than [on]: the light and the fan must not stay off.
        if (!off && Sys.lampPinOff()) synchronized(this) { if (!off) AgentLog.add("lamp: its own switch on (${if (Sys.lampPin(true)) "ok" else "FAILED"})") }
        val mc = Sys.milliC(Sys.T_CPU)
        if (Sys.FAN_ALONE) coolInTheDark(mc)
        // A person's input keeps a hot relight lit; presence alone doesn't (it would hold it for good).
        when (hot.update(off, mc, now, lastHumanMs)) {
            LampPolicy.HotDark.Action.SHED -> { Dark.set(2); AgentLog.add("lamp: SoC ${mc / 1000} °C in the dark: shedding (Kinect presence slower)") }
            LampPolicy.HotDark.Action.UNSHED -> if (off) { Dark.set(1); AgentLog.add("lamp: SoC ${mc / 1000} °C in the dark: back to the normal dark pause") }
            LampPolicy.HotDark.Action.RELIGHT -> {
                AgentLog.add("lamp: SoC ${mc / 1000} °C for a minute with the fan stopped -> ${on("hot")}")
                hot.noteRelit(lastHumanMs)
                Events.publish("thermal", Json.write(Json.obj("action" to "relight", "soc_c" to mc / 1000)))
            }
            LampPolicy.HotDark.Action.REDARK -> {
                AgentLog.add("lamp: SoC ${mc / 1000} °C, cooled after the hot relight -> ${off("cooled after a hot relight", manual = false)}")
                Events.publish("thermal", Json.write(Json.obj("action" to "redark", "soc_c" to mc / 1000)))
            }
            LampPolicy.HotDark.Action.NONE -> {}
        }
    }

    /** HY450: the fan alone, between the alarm's critical level (85 °C at most) and 10 °C below its warning. */
    private fun coolInTheDark(mc: Int) {
        val a = svc.telemetry.alarm
        when (fanCool.update(off, mc, a.warnMc, a.critMc)) {
            true -> {
                AgentLog.add("lamp: SoC ${mc / 1000} °C in the dark -> fan on (${if (Sys.fanOn()) "ok" else "FAILED"}), lamp stays off")
                Events.publish("thermal", Json.write(Json.obj("action" to "fan_on", "soc_c" to mc / 1000)))
            }
            false -> {
                AgentLog.add("lamp: SoC ${mc / 1000} °C in the dark -> fan off (${if (Sys.fanOff()) "ok" else "FAILED"})")
                Events.publish("thermal", Json.write(Json.obj("action" to "fan_off", "soc_c" to mc / 1000)))
            }
            // A lamp-off while cooling: init switched the fan off with the lamp.
            null -> if (fanCool.on && Sys.read(Sys.PRJ_FAN) != "1") Sys.fanOn()
        }
    }

    /** Presence or playback holds the lamp; it isn't a "key" (no fan-out), only the clock. */
    private fun touchQuiet(why: String) { lastActivityMs = SystemClock.elapsedRealtime(); lastActivity = why }

    private fun readPlayback() {
        val sessions = try {
            svc.getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(svc, MediaListener::class.java))
        } catch (e: Exception) { null }
        val p = sessions?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        videoOpen = sessions?.any {
            it.packageName in io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS && it.playbackState?.state in VIDEO_OPEN
        } == true
        sessions?.firstOrNull { it.packageName == io.github.bogdanr.polyorama.agent.cast.DialServer.YT_PKG }?.let { yt ->
            val md = yt.metadata
            svc.dial?.sense?.note {
                track(md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE), md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST),
                    md?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM), md?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
                    yt.playbackState?.state == PlaybackState.STATE_PLAYING)
            }
        }
        // Plex for Android TV (2026-12-12, p3) plays a film with no media session at all: the lamp saw
        // nothing playing and the other walls stayed lit on the clock. A video app in front while
        // media audio plays counts as playing (never with our own screen in front: our ambient sound).
        val silentVideo = if (p == null && sessions != null) frontVideoPlaying() else null
        if (silentVideo != null) videoOpen = true
        // Without listener access nothing counts as playing: audio output alone also hears this
        // wall's own sound (ambient scenes, synth), which kept the lamp on for good (lamp failsafes v1).
        if (sessions == null && !noListenerLogged) {
            noListenerLogged = true
            AgentLog.add("lamp: no notification-listener access, playback can't hold the lamp (hy300-install grants it)")
        }
        val was = playing
        val mirror = if (svc.mirror?.playing == true) "a phone's screen" else null
        playing = p != null || silentVideo != null || mirror != null
        playingWhat = mirror ?: p?.packageName ?: silentVideo
        if (playing != was) AgentLog.add("lamp: ${if (playing) "playing (${playingWhat})" else "nothing playing"}")
        // A phone that reached YouTube through YouTube's servers (its remembered TV), not our DIAL:
        // its volume should still move the room's (plan cast-v1 CA3).
        if (playing && !was && playingWhat == io.github.bogdanr.polyorama.agent.cast.DialServer.YT_PKG) svc.dial?.lounge?.follow(null)
        if (playing) touchQuiet("playing $playingWhat")
        io.github.bogdanr.polyorama.agent.audio.AudioPriority.step(playing, playingWhat)
        audioProfile()
        io.github.bogdanr.polyorama.agent.audio.Volume.front(svc, io.github.bogdanr.polyorama.agent.apps.FrontApp.now(svc), HomeActivity.current != null)
        runCatching { svc.roomReceiver.step(playing || svc.getSystemService(android.media.AudioManager::class.java)?.isMusicActive != false) }
        io.github.bogdanr.polyorama.agent.apps.FilmQuiet.on = playing && playingWhat in io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS
    }

    /** A rooted HY450's audio buffers follow what is in front ([io.github.bogdanr.polyorama.core.audio.AudioProfile]). */
    private fun audioProfile() {
        val ll = io.github.bogdanr.polyorama.agent.audio.LowLatencyAudio
        if (ll.profile == null) return
        val ours = io.github.bogdanr.polyorama.agent.gamepad.PadKeys.oursInFront() || HomeActivity.current != null
        val video = !ours && io.github.bogdanr.polyorama.agent.apps.FrontApp.now(svc) in io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS
        val am = svc.getSystemService(android.media.AudioManager::class.java)
        val sound = playing || am?.isMusicActive != false
        // A USB sound card has its own mixer, which neither profile changes: no restart for nothing.
        val usb = runCatching {
            am?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)?.any {
                it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE || it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
            }
        }.getOrNull() == true
        ll.step(svc, video, ours, sound, usb)
    }

    /** The video app ([io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS]) in front while media audio plays, or null. */
    private fun frontVideoPlaying(): String? {
        if (io.github.bogdanr.polyorama.agent.gamepad.PadKeys.oursInFront() || HomeActivity.current != null) return null
        val pkg = io.github.bogdanr.polyorama.agent.apps.FrontApp.now(svc)
            ?.takeIf { it in io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS } ?: return null
        val am = svc.getSystemService(android.media.AudioManager::class.java) ?: return null
        return if (am.isMusicActive) pkg else null
    }

    /**
     * This wall is a ceiling or floor and the room's scene has no picture for it ([on] = true), or
     * it has one / no scene runs any more (ceiling-floor plan v1, CF4). Any thread: the lamp loop
     * acts on it ([surfaceStep]).
     */
    fun surfaceDark(on: Boolean) {
        val was = surfaceDarkSinceMs >= 0
        if (on == was) return
        surfaceDarkSinceMs = if (on) SystemClock.elapsedRealtime() else -1L
        AgentLog.add("lamp: ${if (on) "nothing to show on this surface" else "this surface has a picture"}")
        poke.offer(Unit)
    }

    /**
     * A screen of ours draws over the scene ([on]: Agentul T's held wall, plan hacker v1): the room's scene may have no
     * picture for this surface, but the wall has one, so a dark surface waits. Let go: the wait starts again from now.
     */
    fun holdPicture(on: Boolean) {
        if (pictureHeld == on) return
        pictureHeld = on
        if (!on && surfaceDarkSinceMs >= 0) surfaceDarkSinceMs = SystemClock.elapsedRealtime()
        poke.offer(Unit)
    }
    @Volatile private var pictureHeld = false

    /** Someone sets this projector's corners, or it fits itself: no picture for its surface is no reason to go dark. */
    fun atWork() {
        workUntilMs = SystemClock.elapsedRealtime() + LampPolicy.WORK_HOLD_MS
        touchQuiet("alignment")
    }
    @Volatile private var workUntilMs = 0L

    /** Dark surface: lamp off after the wait; a picture again: back on if that was why it was off. */
    private fun surfaceStep(now: Long) {
        val since = if (pictureHeld) -1L else surfaceDarkSinceMs
        if (since < 0) {
            if (surfaceOff) {
                surfaceOff = false
                if (off && !capOff) AgentLog.add("lamp: a picture for this surface -> ${on("surface content")}")
            }
            return
        }
        // Lit for the heat (HotDark): the heat rule darkens it again once cool.
        if (!lit || now < offRetryAtMs || reason == "on: hot") return
        if (!LampPolicy.surfaceDarkOff(now, since, litSinceMs, maxOf(manualUntilMs, workUntilMs))) return
        val r = off("nothing to show on this surface", manual = false)
        if (off) surfaceOff = true
        AgentLog.add("lamp surface off: $r")
    }

    /** The launcher shows (or stopped showing) the idle view set to "Lamp off". */
    fun blackIdle(showing: Boolean) {
        if (!showing) blackIdleSinceMs = -1
        else if (blackIdleSinceMs < 0) blackIdleSinceMs = SystemClock.elapsedRealtime()
    }

    /**
     * Idle set to "Lamp off": black pixels need no light. Off after [LampPolicy.MIN_OFF_MIN] of black
     * idle and no use, unless something holds the lamp (playing, someone in the room).
     */
    private fun blackIdleOff(now: Long, room: Boolean?): Boolean {
        val since = blackIdleSinceMs
        if (!lit || since < 0 || playing || room == true) return false
        val quiet = LampPolicy.MIN_OFF_MIN * 60_000L
        return now - since >= quiet && now - maxOf(lastActivityMs, litSinceMs) >= quiet
    }

    // ---- clocks across agent restarts ---------------------------------------------------------------

    /**
     * Saves the countdowns (`elapsedRealtime`, so they survive an agent restart but not a reboot):
     * a crash or update loop faster than the timer must not keep the lamp on for good.
     */
    private fun saveClocks(now: Long) {
        savedAt = now
        runCatching {
            java.io.File(svc.filesDir, CLOCK_FILE).writeText("$now $lastActivityMs $lastHumanMs ${if (capOff) 1 else 0} $litSinceMs\n")
        }.onFailure { AgentLog.add("lamp: clocks not saved: ${it.message}") }
    }

    private fun restoreClocks() {
        val now = SystemClock.elapsedRealtime()
        val f = java.io.File(svc.filesDir, CLOCK_FILE)
        val v = runCatching { f.readText().trim().split(' ').map { it.toLong() } }.getOrNull()
        if (v == null || v.size < 5) return
        val (at, activity, human, cap, litSince) = v
        if (at > now) return // rebooted since: the lamp's session started again with the boot
        lastActivityMs = minOf(activity, now)
        lastHumanMs = minOf(human, now)
        // Still lit since before the restart: the cap keeps counting from that lamp-on.
        if (lit) litSinceMs = minOf(litSince, litSinceMs)
        capOff = cap == 1L && off
        lastActivity = "before restart"
        AgentLog.add("lamp: clocks restored (input ${(now - lastHumanMs) / 1000} s ago${if (capOff) ", cap off" else ""})")
    }

    // ---- status -----------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val now = SystemClock.elapsedRealtime()
        val d = decision
        return Json.obj(
            "on" to lit, "off" to off, "standby" to !svc.power.interactive,
            "reason" to reason,
            "video_dark" to videoDark, "video_dark_from" to if (videoDark) videoDarkFrom else null,
            "video_dark_for" to if (videoDark) videoDarkCause else null,
            "auto_off" to d?.reason, "auto_off_in_s" to d?.secondsLeft,
            "room" to room(now), "people" to LampPolicy.count(reports.values, now),
            "kinects" to reports.count { now - it.value.atMs <= LampPolicy.FRESH_MS },
            "playing" to playingWhat,
            "last_activity" to lastActivity, "last_activity_s" to (now - lastActivityMs) / 1000,
            "last_input_s" to (now - lastHumanMs) / 1000,
            "cap_in_s" to d?.capLeft, "cap_off" to capOff,
            "off_retry_s" to ((offRetryAtMs - now) / 1000).takeIf { it > 0 },
            "manual_hold_s" to ((manualUntilMs - now) / 1000).coerceAtLeast(0),
            "ir" to irKeys.readable,
            "power_key" to powerKey.json(),
            "dark" to Dark.level,
            "cpu" to DarkCpu.state,
            "fan_error_guard" to FanErrorGuard.state,
            "dark_resume_ms" to Dark.resumeMs.takeIf { it >= 0 },
            "fan_cooling" to fanCool.on,
            "fan_pin" to (if (Sys.HY450C) FanPin.state else null),
            "surface_dark" to (surfaceDarkSinceMs >= 0),
            "light" to svc.roomLight.json(),
            "screen" to WallScreen.json(),
        )
    }

    /** The `lamp` event: on every state change at once, the countdown at most every 30 s. */
    private fun publish(force: Boolean) {
        val key = "$lit|$off|$reason|${room()}|$playingWhat|${decision?.reason}"
        if (!force && key == lastPublished) return
        lastPublished = key
        Events.publish("lamp", Json.write(json()))
    }
}
