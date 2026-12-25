package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.core.kinect.KinectMove
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.apps.AppKeys
import io.github.bogdanr.polyorama.agent.apps.FrontApp
import io.github.bogdanr.polyorama.core.lamp.VideoDark
import io.github.bogdanr.polyorama.core.kinect.AutoCalFit
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Costume
import io.github.bogdanr.polyorama.core.kinect.Costumes
import io.github.bogdanr.polyorama.core.kinect.Gestures
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import io.github.bogdanr.polyorama.core.kinect.Presence
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import io.github.bogdanr.polyorama.core.kinect.Trust
import io.github.bogdanr.polyorama.core.remote.Key
import kotlin.concurrent.thread

/**
 * Interactive Kinect effects in the agent's main process (plan `2026-10-14-polyorama-kinect-interactive-v1`,
 * phases 3-8). Consumes the 30 Hz body feed of the `:kinect` process ([KinectLink]) while one of the
 * interactive settings is on, and turns it into:
 *
 * - the body layer's input ([BodyOverlayView] in the launcher draws [frame], [costumes]);
 * - presence (7.1/7.2): hysteresis, `kinect_presence` event (also a heartbeat every 3 s, so every
 *   wall's [io.github.bogdanr.polyorama.agent.Lamp] knows the room; lamp plan 2026-10-18);
 * - gestures (8.1): the same keys as the remote, through the cluster ([Key]); none while Pong is
 *   open (players hold their arms up there).
 * - the Kinect -> projector calibration ([AutoCal], [cal]): projected stripes seen by the colour
 *   camera, so costumes and the magic mirror land on the body anywhere in the picture. A ~1 s dot
 *   check ([QuickCheck]) runs once per boot and once a day when the room has been empty for an hour
 *   (owner 2026-10-29); a small miss is touched up silently (and checked again), a big one marks it
 *   [stale] and the wall says so whenever an effect starts, until it is redone from the menu. Every
 *   check, calibration and touch-up goes to [history].
 *
 * Pong left this class: it is a game on the main wall now ([PongGame], plan kinect-pong-game v4).
 *
 * Nothing here touches the lamp: presence is reported to [io.github.bogdanr.polyorama.agent.Lamp],
 * which turns it on and off with the rest of the cluster's signals.
 */
class KinectFx(private val svc: AgentService) {
    @Volatile var mode = InteractiveMode.OFF; private set
    @Volatile var gesturesOn = false; private set
    @Volatile var presenceOn = false; private set
    @Volatile private var costumeAll = false

    /** Last feed frame and when it arrived (elapsedRealtime). */
    @Volatile var frame: BodyFrame? = null; private set
    @Volatile var frameAt = 0L; private set
    @Volatile var costumeMap: Map<Int, Costume> = emptyMap(); private set
    /** Track id of the engaged person, -1 = none; when it engaged (for the hand icon). */
    @Volatile var engaged = -1; private set
    @Volatile var lastGesture: String = ""; private set
    @Volatile var lastGestureAt = 0L; private set
    /** Where the Kinect is (body-tracking v2 1.3): sides for costumes, gestures and the uncalibrated picture. */
    @Volatile var room: RoomFrame = RoomFrame.DEFAULT; private set

    val presence = Presence()
    /** Last `kinect_presence` event (elapsedRealtime): repeated every [Lamp.PRESENCE_EVERY_MS]. */
    private var presenceSentAt = 0L

    private val costumes = Costumes()
    private val gestures = Gestures()

    // ---- latency (3.3): feed record time -> drawn, ms, moving average ----
    @Volatile var drawLagMs = 0.0
    @Volatile var feedLagMs = 0.0

    /** The launcher's body layer: redraw now. */
    @Volatile var onUpdate: (() -> Unit)? = null

    private val listener: (BodyFrame) -> Unit = { f -> onFrame(f) }
    private var listening = false

    // ---- calibration ----
    /** This unit's Kinect -> projector mapping; null = the plain [io.github.bogdanr.polyorama.core.kinect.Mirror]. */
    @Volatile var cal: ProjCal? = null; private set
    /** The finished calibration's result stays on the wall until then (elapsedRealtime). */
    @Volatile var calibShownUntil = 0L; private set
    /** The running (or just finished) automatic calibration (projected stripes, [AutoCal]). */
    @Volatile var auto: AutoCal? = null; private set
    val calibrating get() = auto?.finished == false
    /** The last quick dot check ([QuickCheck]), running or done. */
    @Volatile var quick: QuickCheck? = null; private set
    val checking get() = quick?.finished == false
    /** A quick check found the saved calibration off: re-align from the menu (kept across restarts). */
    @Volatile var stale = false; private set
    /** The "re-align" notice stays on the body layer until then (elapsedRealtime). */
    @Volatile var noticeUntil = 0L; private set

    /** The calibration's history ([CalHistory], plan kinect-calibration-v2 C1). */
    val history = CalHistory(java.io.File(svc.filesDir, "kinect_cal_history.jsonl"))

    /**
     * What a drift may come from, for every [history] line: the Kinect's pitch and tilt motor, the OEM
     * keystone (digest + auto keystone angle), the projector's own tilt sensor, the temperature, how
     * long the unit has been up and which boot it is.
     */
    fun calContext(): Map<String, Any?> {
        val room = runCatching { svc.room }.getOrNull()
        val mc = io.github.bogdanr.polyorama.agent.Sys.milliC(io.github.bogdanr.polyorama.agent.Sys.T_CPU)
        return mapOf(
            "pitch" to frame?.pitchDeg?.let { Math.round(it * 100) / 100.0 },
            "motor" to svc.kinect.tilt(),
            "keystone" to room?.keystone()?.ifEmpty { null },
            "keystone_angle" to io.github.bogdanr.polyorama.agent.Sys.getprop("persist.sys.keystoneAngle").ifEmpty { null },
            "proj_xyz" to room?.raw?.joinToString(",") { it.toInt().toString() },
            "temp_c" to (if (mc > 0) mc / 1000 else null),
            "up_s" to SystemClock.elapsedRealtime() / 1000,
            "boot" to svc.kinect.bootCount(),
        )
    }

    private fun pct(v: Double) = if (v.isNaN()) null else Math.round(v * 10000) / 100.0

    private fun keystoneNow(): String = runCatching { svc.room.keystone() }.getOrDefault("")

    // ---- the invisible wall check (C2) ----------------------------------------------------------

    /** Last wall check (elapsedRealtime, 0 = none since start), and whether one is running. */
    @Volatile private var wallAt = 0L
    @Volatile private var wallBusy = false
    /** No wall check before this (elapsedRealtime): one put off while the Kinect settles. */
    @Volatile private var wallNextAt = 0L
    /** The newest wall fingerprint and when it was taken (elapsedRealtime). */
    @Volatile private var lastPrint: Pair<Long, io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.Fingerprint>? = null
    /** The tilt motor just moved: a wall check soon, whoever is in the room. */
    @Volatile private var wallSoon = false
    /** A dot check the wall check asked for ("moved", "keystone"), run as soon as the wall allows. */
    @Volatile private var wantCheck: String? = null

    private fun retryWallSoon() { wallSoon = true; wallNextAt = SystemClock.elapsedRealtime() + 60_000 }

    /** A Kinect was (re)connected: look at the wall soon, it may stand elsewhere now. */
    fun kinectConnected() { if (cal != null) { wallSoon = true; wallAt = SystemClock.elapsedRealtime() } }

    /** The Kinect moved ([io.github.bogdanr.polyorama.core.kinect.KinectMove]): its wall then and now, the tilt reading now. */
    private class MovePlan(val ref: io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.Fingerprint,
                           val now: io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.Fingerprint, val pitch: Double)
    @Volatile private var movePlan: MovePlan? = null
    /** A move fix being checked again: the calibration before it and the one under test. */
    @Volatile private var moving: Pair<ProjCal, ProjCal>? = null
    /** The move's first estimate (wall only) while its dot check runs. */
    @Volatile private var moveStart: DoubleArray? = null

    /**
     * The wall check: nothing on the wall, only the depth ([io.github.bogdanr.polyorama.core.kinect.RoomSurfaces]).
     * Once after start (the feed running [WALL_FIRST_MS]) and then every [WALL_EVERY_MS] while nobody
     * was seen for [WALL_EMPTY_MS]. The wall ahead turned or moved since the calibration ([ProjCal.wall]),
     * or the OEM keystone changed ([ProjCal.kd]): a dot check is asked for.
     */
    private fun maybeWallCheck(now: Long) {
        val c = cal ?: return
        if (wallBusy || calibrating || checking) return
        val due = now >= wallNextAt && if (wallAt == 0L || wallSoon) now - maxOf(feedSince, wallAt) >= WALL_FIRST_MS
            else now - wallAt >= WALL_EVERY_MS && now - lastBodyAt >= WALL_EMPTY_MS
        if (!due) return
        wallAt = now
        wallSoon = false
        wallBusy = true
        thread(name = "kinect-wallcheck", isDaemon = true) {
            try { wallCheck(c) } catch (e: Exception) {
                AgentLog.add("kinect wall check: ${e.javaClass.simpleName}: ${e.message}, again in a minute")
                retryWallSoon()
            } finally { wallBusy = false }
        }
    }

    private fun wallCheck(c: ProjCal) {
        val r = svc.kinect.link.call("GET", "/surfaces?frames=8", 12_000)
        // Not an hour later: right after an agent restart or a reconnect the Kinect process isn't up yet
        // (the check had not run since 2026-11-04 on p1 while the Kinect was moved).
        if (!r.ok) { AgentLog.add("kinect wall check: ${r.text.trim().take(120)}, again in a minute"); retryWallSoon(); return }
        val o = org.json.JSONObject(r.text)
        if (o.optInt("pitch_samples") < QuickCheck.MIN_PITCH_SAMPLES || o.optDouble("depth_s", 0.0) < KinectHost.DEPTH_WARM_S) {
            // the tilt reading or the depth (warm-up) is still settling: again in a minute, whoever is in the room
            wallSoon = true
            wallNextAt = SystemClock.elapsedRealtime() + 60_000
            return
        }
        val fp = io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.Fingerprint.decode(o.optString("wall"))
        val ref = io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.Fingerprint.decode(c.wall)
        val ks = keystoneNow()
        val ksChanged = c.kd.isNotEmpty() && ks.isNotEmpty() && ks != c.kd
        val mv = if (fp != null && ref != null) ref.moved(fp) else null
        if (fp != null) lastPrint = SystemClock.elapsedRealtime() to fp
        history.add("wall", mapOf("wall" to fp?.encode(), "ref" to c.wall.ifEmpty { null },
            "turned_deg" to mv?.deg?.let { Math.round(it * 100) / 100.0 }, "moved_cm" to mv?.dm?.let { Math.round(it * 1000) / 10.0 },
            "moved" to mv?.moved, "keystone_changed" to ksChanged,
            "kinect_h_m" to o.opt("kinect_h_m"), "room_h_m" to o.opt("room_h_m"), "planes" to o.optJSONArray("planes")?.length()) + calContext())
        val live = o.optDouble("pitch_deg", Double.NaN)
        val tilted = live.isFinite() && c.pitch.isFinite() && kotlin.math.abs(live - c.pitch) >= KinectMove.MOVED_DEG
        val kinectMoved = mv?.moved == true || tilted
        if (kinectMoved && fp != null && ref != null && live.isFinite()) movePlan = MovePlan(ref, fp, live)
        val why = when { ksChanged -> "keystone"; kinectMoved -> "moved"; else -> null }
        if (why != null && wantCheck == null) {
            wantCheck = why
            AgentLog.add("kinect wall check: $why (turned %.2f deg, %.1f cm, tilt %.1f -> %.1f deg): dot check wanted".format(mv?.deg ?: 0.0, (mv?.dm ?: 0.0) * 100, c.pitch, live))
        }
    }

    /**
     * The tilt motor setting changed to [deg] (C4): the view turned about the motor's pivot, which the
     * calibration doesn't model yet. The wall check sees it within ~20 s and asks for a dot check
     * (touch-up, or "re-align"); the history keeps the move.
     */
    fun tiltChanged(deg: Int) {
        history.add("tilt", mapOf("deg" to deg) + calContext())
        if (cal != null) { wallSoon = true; wallAt = SystemClock.elapsedRealtime() }
    }

    /**
     * After a dot check said OK: a calibration without a wall fingerprint or keystone digest (older ones)
     * gets the current ones, and a "moved" that the dots didn't confirm moves the reference (else every
     * wall check would ask again).
     */
    private fun adoptReference(why: String) {
        val c = cal ?: return
        val fp = lastPrint?.takeIf { SystemClock.elapsedRealtime() - it.first < 2 * WALL_EVERY_MS }?.second
        val ks = keystoneNow()
        val wall = if (fp != null && (c.wall.isEmpty() || why == "moved")) fp.encode() else c.wall
        val kd = if (ks.isNotEmpty() && (c.kd.isEmpty() || why == "keystone")) ks else c.kd
        if (wall == c.wall && kd == c.kd) return
        val n = c.copy(wall = wall, kd = kd)
        svc.kinect.saveProjCal(n)
        cal = n
        AgentLog.add("kinect calibration: reference wall $wall, keystone $kd (after an OK check, $why)")
    }

    fun start() { cal = svc.kinect.projCal(); stale = cal != null && svc.kinect.projCalStale(); settingsChanged() }

    /** Re-reads the interactive settings (KinectBridge.apply) and starts/stops the feed. */
    @Synchronized
    fun settingsChanged() {
        val k = svc.kinect
        val enabled = k.enabled
        // No Kinect plugged in: no wall effect (the choice is kept and comes back with the Kinect).
        mode = if (enabled && k.present) InteractiveMode.of(k.fx("kinect_interactive")) else InteractiveMode.OFF
        gesturesOn = enabled && k.fx("kinect_gestures") == "true"
        presenceOn = enabled && k.fx("kinect_presence") == "true"
        costumeAll = k.fx("kinect_costume_all") == "true"
        // An effect just started on a unit whose alignment is off: say so (the menu row says how to fix).
        if (mode != InteractiveMode.OFF && wasMode == InteractiveMode.OFF && stale && cal != null) notice()
        wasMode = mode
        val want = mode != InteractiveMode.OFF || gesturesOn || presenceOn || calibrating
        if (want && !listening) { k.link.listen(listener, ::feedHz); listening = true }
        if (!want && listening) { k.link.unlisten(listener); listening = false; frame = null }
        if (!presenceOn) presence.reset()
        if (!gesturesOn) { gestures.reset(); engaged = -1 }
        AgentLog.add("kinect fx: mode=${mode.id} gestures=$gesturesOn presence=$presenceOn")
        onUpdate?.invoke()
    }

    private var wasMode = InteractiveMode.OFF

    /**
     * The body rate this needs now (owner 2026-12-04, YouTube stuttering on p3: "optimize the CPU usage when other
     * apps are in focus ... make sure that we don't lose important functionality"). Another app covering the wall
     * hides the body layer, so presence gets the rate it has with the screen off ([KinectLink.PRESENCE_HZ]: its
     * 1 s / 30 s hysteresis is in time, not frames):
     * - under a video app ([VideoDark.APPS]: YouTube, Plex, HBO Max, Netflix, Disney+, Prime Video; owner: "for sure
     *   it should apply to Plex, Youtube and HBO ... and maybe netflix too") whatever else is on, at
     *   [KinectLink.VIDEO_HZ] (owner: "In these videoplayer apps the kinect needs to use way less CPU"): the effects
     *   can't be seen and gestures drive our menu behind it, not the app;
     * - under any other app only when nothing but presence reads the body (no effect, no gestures).
     * Our own screen in front, a calibration or a check: [KinectLink.FULL_HZ] (coming back raises it at once,
     * [AppKeys.onForward]).
     */
    fun feedHz(): Int {
        if (calibrating || checking || !AppKeys.foreign) return KinectLink.FULL_HZ
        if (FrontApp.now(svc) in VideoDark.APPS) return KinectLink.VIDEO_HZ
        return if (mode == InteractiveMode.OFF && !gesturesOn) KinectLink.PRESENCE_HZ else KinectLink.FULL_HZ
    }

    private fun notice() {
        noticeUntil = SystemClock.elapsedRealtime() + NOTICE_MS
        AgentLog.add("kinect calibration: stale, notice on the wall")
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ onUpdate?.invoke() }, NOTICE_MS + 100)
    }

    /** Whether the launcher should show the body layer on this wall. */
    fun overlayWanted(): Boolean = mode != InteractiveMode.OFF || engaged >= 0 ||
        calibrating || checking || calibShownUntil > SystemClock.elapsedRealtime()

    // ---- calibration ----------------------------------------------------------------------------

    /**
     * Why an app that can't run without the Kinect should calibrate before it starts (owner 2026-12-12),
     * or null: never calibrated, flagged off by a dot check ([stale]), or the wall check saw the Kinect
     * or the picture move and the dot check hasn't run yet ([wantCheck]).
     */
    fun calibrationNeeded(): String? = when {
        cal == null -> "not calibrated"
        stale -> "the calibration is off"
        wantCheck != null -> "the ${if (wantCheck == "keystone") "picture" else "Kinect"} moved"
        else -> null
    }

    /** What starts once a calibration ends aligned ([calibrateThen]): its name and the start. */
    @Volatile private var pending: Pair<String, () -> Unit>? = null

    /**
     * Calibrates, then runs [start] ([what]: for the log) once the result has been shown. The automatic
     * calibration starts from the saved one, so a still-good one only takes its quick look. A failed or
     * cancelled calibration drops it. null = calibrating, else why not.
     */
    fun calibrateThen(what: String, start: () -> Unit): String? {
        if (!calibrating) startCalibration()?.let { return it }
        pending = what to start
        AgentLog.add("kinect calibration: $what starts after it")
        return null
    }

    /** Starts the automatic calibration on this wall; null = started, else why not. */
    fun startCalibration(wallOnly: Boolean = false): String? {
        if (!svc.kinect.enabled) return "the Kinect is disabled (kinect_enabled)"
        if (!svc.power.interactive) return "the projector is in standby"
        if (calibrating) return "a calibration is already running"
        quick?.takeIf { !it.finished }?.cancel()
        noticeUntil = 0
        calibShownUntil = 0
        // The stripes are drawn by the launcher's body layer: it has to be in front (the music
        // screen closes; HomeActivity keeps it closed while [calibrating]).
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            io.github.bogdanr.polyorama.agent.launcher.MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        }
        runCatching {
            svc.startActivity(android.content.Intent(svc, io.github.bogdanr.polyorama.agent.HomeActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        val people = { frame?.takeIf { SystemClock.elapsedRealtime() - frameAt < 1000 }?.people?.map { it.dist } ?: emptyList() }
        val outline = {
            frame?.takeIf { SystemClock.elapsedRealtime() - frameAt < 1000 }?.people
                ?.filter { (it.staples?.outlineU?.size ?: 0) > 2 }?.minByOrNull { it.dist }?.staples
        }
        val a = AutoCal(svc.kinect.link, people, outline, cal, wallOnly) { autoDone(it) }
        a.redraw = { onUpdate?.invoke() }
        auto = a
        AgentLog.add("kinect calibration: started (automatic${if (wallOnly) ", wall only" else ""})")
        settingsChanged()
        a.start()
        return null
    }

    /**
     * The ~1 s dot check ([QuickCheck]) against the saved calibration, on the body layer as it is now
     * (an effect has to be on and the launcher in front); null = started, else why not.
     */
    fun startQuickCheck(patches: Boolean = false, knobs: Map<String, Int> = emptyMap(), why: String = "manual",
                        under: ProjCal? = null): String? {
        val c = under ?: cal ?: return "not calibrated"
        if (!svc.kinect.enabled) return "the Kinect is disabled (kinect_enabled)"
        if (!svc.power.interactive) return "the projector is in standby"
        if (calibrating || checking) return "a calibration or check is already running"
        if (io.github.bogdanr.polyorama.agent.HomeActivity.current == null) return "the launcher isn't in front"
        quickWhy = why
        val q = QuickCheck(svc.kinect.link, c, patches, knobs) { quickDone(it) }
        q.redraw = { onUpdate?.invoke() }
        quick = q
        AgentLog.add("kinect quick check: started${if (patches) " (patches)" else ""}${if (knobs.isEmpty()) "" else " $knobs"}")
        q.start()
        return null
    }

    /**
     * The scheduled dot checks (`kinect_calib_check`, on by default), on a calibrated unit:
     * - once per boot (owner 2026-10-18: not after a wake from standby, not after an app update);
     * - once a day when the room has been empty for [EMPTY_MS] (owner 2026-10-29), at most every
     *   [DAILY_MS]: nobody sees the dots, and the history gets a point a day to show drift.
     * Either waits until the wall shows the launcher with the lamp lit (no music screen: never over
     * something someone is watching) for [QUICK_DELAY_MS]; the daily one simply tries again later.
     */
    private fun maybeQuickCheck(now: Long) {
        if (calibrating || checking || cal == null || now < quickRetryAt) { visibleSince = 0L; return }
        if (!bootChecked && svc.kinect.quickCheckedBoot() == svc.kinect.bootCount()) bootChecked = true
        val why = when {
            !bootChecked -> "boot"
            wantCheck != null -> wantCheck!!
            now - maxOf(lastBodyAt, feedSince) >= EMPTY_MS &&
                System.currentTimeMillis() - svc.kinect.quickCheckedAt() >= DAILY_MS -> "daily"
            else -> { visibleSince = 0L; return }
        }
        val visible = svc.kinect.fx("kinect_calib_check") != "false" && svc.lamp.lit &&
            io.github.bogdanr.polyorama.agent.HomeActivity.current != null &&
            io.github.bogdanr.polyorama.agent.launcher.MusicActivity.current == null
        if (!visible) { visibleSince = 0L; return }
        if (visibleSince == 0L) visibleSince = now
        if (now - visibleSince < QUICK_DELAY_MS) return
        visibleSince = 0L
        if (why == "boot") markBootChecked()
        if (why == wantCheck) wantCheck = null
        svc.kinect.setQuickCheckedAt(System.currentTimeMillis())
        // A moved Kinect: look under the wall's estimate of the move (and the new tilt), so the dots pair up.
        val plan = movePlan.takeIf { why == "moved" }
        val c0 = cal
        val under = if (plan != null && c0 != null) {
            val start = KinectMove.fromWalls(KinectMove.Wall.of(plan.ref, c0.pitch), KinectMove.Wall.of(plan.now, plan.pitch))
            moveStart = start
            KinectMove.apply(c0, start, plan.pitch)
        } else { moveStart = null; null }
        startQuickCheck(why = why, under = under)?.let { AgentLog.add("kinect quick check ($why) skipped: $it") }
    }
    /** A check gave up while the depth warmed up: none before this (elapsedRealtime). */
    @Volatile private var quickRetryAt = 0L
    /** Why the running/last check ran: boot, daily, manual, touch_up (the second look at a touch-up). */
    @Volatile private var quickWhy = "manual"
    /** A touch-up being checked again: the calibration before it and the one under test. */
    @Volatile private var touching: Pair<ProjCal, ProjCal>? = null
    /** Last frame with a person in it, and since when the feed has run without a gap (elapsedRealtime). */
    @Volatile private var lastBodyAt = 0L
    @Volatile private var feedSince = 0L
    /** This boot's check ran (or was given up); persisted per boot ([KinectBridge.bootCount]). */
    @Volatile private var bootChecked = false

    private fun markBootChecked() { bootChecked = true; svc.kinect.setQuickCheckedBoot(svc.kinect.bootCount()) }
    private var visibleSince = 0L

    private fun quickDone(q: QuickCheck) {
        val why = quickWhy
        if (q.warming) {
            // not a check: the same one again once the depth has warmed up
            when (why) {
                "boot" -> { bootChecked = false; svc.kinect.setQuickCheckedBoot(-2) }
                "daily" -> svc.kinect.setQuickCheckedAt(0)
                "moved", "keystone" -> if (wantCheck == null) wantCheck = why
            }
            if (why == "touch_up") { touching = null; setStale(true) }
            if (why == "move_check") { moving = null; movePlan = null }
            quickRetryAt = SystemClock.elapsedRealtime() + WARM_RETRY_MS
            AgentLog.add("kinect quick check ($why): the depth is warming up, again in ${WARM_RETRY_MS / 1000} s")
            onUpdate?.invoke()
            return
        }
        history.add("check", mapOf("why" to why, "verdict" to q.verdict?.name?.lowercase(), "spots" to q.spots,
            "median_pct" to pct(q.medianPct), "dx_pct" to pct(q.dx), "dy_pct" to pct(q.dy), "rounds" to q.rounds,
            "visible_ms" to q.visibleMs, "error" to q.error, "check_pitch" to q.pitchDeg.takeIf { it.isFinite() }) + calContext())
        val t = touching
        touching = null
        if (why == "touch_up" && t != null) { touchChecked(q, t.first, t.second); return }
        val mvg = moving
        moving = null
        if (why == "move_check" && mvg != null) { moveChecked(q, mvg.first, mvg.second); return }
        if (why == "moved" && moveFix(q)) return
        when (q.verdict) {
            AutoCalFit.Verdict.OFF -> if (!touchUp(q)) setStale(true)
            AutoCalFit.Verdict.OK -> { setStale(false); adoptReference(why) }
            else -> {}
        }
        // Off now, or still flagged from before and this check couldn't tell: the effect is on, say so.
        if (stale && cal != null && mode != InteractiveMode.OFF) notice()
        Events.publish("kinect_calibration", Json.write(calibJson()))
        onUpdate?.invoke()
    }

    /**
     * A small miss (C3, owner 2026-10-29): refine the calibration from the dots just seen
     * ([AutoCalFit.touchUp]) and look again with fresh dots before keeping it ([touchChecked]).
     * False = no touch-up possible (too few dots, too big a miss): the caller marks it stale.
     */
    private fun touchUp(q: QuickCheck): Boolean {
        val old = q.cal
        val next = AutoCalFit.touchUp(old, AutoCalFit.QUICK_DOTS, q.seen) ?: return false
        touching = old to next
        val why = startQuickCheck(why = "touch_up", under = next)
        if (why != null) {
            touching = null
            AgentLog.add("kinect calibration touch-up: not checked ($why)")
            return false
        }
        AgentLog.add("kinect calibration touch-up: %.2f %% off, checking the correction".format(q.medianPct * 100))
        return true
    }

    /**
     * The Kinect moved (not the projector): find its move from the dots just seen and the old wall
     * ([io.github.bogdanr.polyorama.core.kinect.KinectMove]), then look again with fresh dots before
     * keeping it. False = no move fix (the usual touch-up / stale path follows).
     */
    private fun moveFix(q: QuickCheck): Boolean {
        val plan = movePlan ?: return false
        val start = moveStart ?: return false
        val old = cal ?: return false
        val r = KinectMove.refine(old, start, plan.pitch, AutoCalFit.QUICK_DOTS, q.seen, KinectMove.Wall.of(plan.ref, old.pitch))
        if (r == null || !(r.after <= AutoCalFit.CHECK_OK_PCT)) {
            AgentLog.add("kinect move: no fit (%s), touch-up instead".format(r?.let { "%.2f %% left".format(it.after * 100) } ?: "too few dots"))
            movePlan = null
            return false
        }
        val next = r.cal.copy(wall = plan.now.encode())
        moving = old to next
        val why = startQuickCheck(why = "move_check", under = next)
        if (why != null) { moving = null; AgentLog.add("kinect move: not checked ($why)"); return false }
        AgentLog.add("kinect move: turned %.2f deg, shifted %.1f / %.1f / %.1f cm (dots %.2f %% -> %.2f %%), checking".format(
            r.cal.myDeg, r.cal.mx * 100, r.cal.mh * 100, r.cal.mz * 100, r.before * 100, r.after * 100))
        return true
    }

    private fun moveChecked(q: QuickCheck, before: ProjCal, after: ProjCal) {
        val ok = q.verdict == AutoCalFit.Verdict.OK
        history.add("kinect_move", mapOf("kept" to ok, "median_pct" to pct(q.medianPct),
            "yaw_deg" to after.myDeg, "shift_cm" to listOf(after.mx, after.mh, after.mz).map { Math.round(it * 1000) / 10.0 },
            "before" to before.encode(), "after" to after.encode()) + calContext())
        movePlan = null
        if (ok) {
            val kept = after.copy(kd = keystoneNow().ifEmpty { after.kd })
            svc.kinect.saveProjCal(kept)
            cal = kept
            setStale(false)
            AgentLog.add("kinect move: kept (check %.2f %%)".format(q.medianPct * 100))
            relearnAfterMove = true // the empty-room model is from before the move
        } else {
            setStale(true)
            AgentLog.add("kinect move: dropped (${q.verdict?.name?.lowercase()}), needs re-aligning")
        }
        if (stale && cal != null && mode != InteractiveMode.OFF) notice()
        Events.publish("kinect_calibration", Json.write(calibJson()))
        onUpdate?.invoke()
    }

    private fun touchChecked(q: QuickCheck, before: ProjCal, after: ProjCal) {
        val ok = q.verdict == AutoCalFit.Verdict.OK
        history.add("touch_up", mapOf("kept" to ok, "median_pct" to pct(q.medianPct),
            "before" to before.encode(), "after" to after.encode()) + calContext())
        if (ok) {
            // the setup moved and is fixed: today's wall and keystone are the reference from now on
            val fp = lastPrint?.takeIf { SystemClock.elapsedRealtime() - it.first < 2 * WALL_EVERY_MS }?.second
            val kept = after.copy(wall = fp?.encode() ?: after.wall, kd = keystoneNow().ifEmpty { after.kd })
            svc.kinect.saveProjCal(kept)
            cal = kept
            setStale(false)
            AgentLog.add("kinect calibration touch-up: kept (check %.2f %%)".format(q.medianPct * 100))
        } else {
            setStale(true)
            AgentLog.add("kinect calibration touch-up: dropped (${q.verdict?.name?.lowercase()}), needs re-aligning")
        }
        if (stale && cal != null && mode != InteractiveMode.OFF) notice()
        Events.publish("kinect_calibration", Json.write(calibJson()))
        onUpdate?.invoke()
    }

    /** Puts back the calibration from before the touch-up logged at [t] (ms); null = done, else why not. */
    fun undoTouchUp(t: Long): String? {
        val e = history.at(t) ?: return "no history event at $t"
        if (e.optString("event") != "touch_up" || !e.optBoolean("kept")) return "the event at $t is not a kept touch-up"
        val before = ProjCal.decode(e.optString("before")) ?: return "that touch-up has no calibration to go back to"
        if (calibrating || checking) return "a calibration or check is running"
        svc.kinect.saveProjCal(before)
        cal = before
        setStale(false)
        history.add("undo", mapOf("of" to t, "cal" to before.encode()) + calContext())
        AgentLog.add("kinect calibration: touch-up of $t undone")
        Events.publish("kinect_calibration", Json.write(calibJson()))
        onUpdate?.invoke()
        return null
    }

    private fun setStale(v: Boolean) {
        if (v != stale) AgentLog.add("kinect calibration: ${if (v) "needs re-aligning" else "aligned again"}")
        stale = v
        svc.kinect.setProjCalStale(v)
        if (!v) noticeUntil = 0
    }

    fun cancelCalibration() {
        pending?.let { AgentLog.add("kinect calibration: cancelled, ${it.first} does not start") }
        pending = null
        val a = auto ?: return
        if (a.finished) { auto = null; calibShownUntil = 0; onUpdate?.invoke() } else a.cancel()
    }

    private fun autoDone(a: AutoCal) {
        // the keystone the picture had while it was calibrated ([ProjCal.kd])
        val r = a.result?.let { it.copy(kd = keystoneNow().ifEmpty { it.kd }) }
        if (r != null) { svc.kinect.saveProjCal(r); cal = r }
        history.add("calibrate", mapOf("outcome" to a.outcome?.name?.lowercase(), "error" to a.error,
            "check_pct" to (if (a.checkPct < 0) null else pct(a.checkPct)), "error_cm" to (if (a.errorM < 0) null else Math.round(a.errorM * 1000) / 10.0),
            "outline_bias_pct" to pct(a.biasX), "wall_m" to (if (a.wallM < 0) null else Math.round(a.wallM * 100) / 100.0),
            "wall_points" to a.wallPoints, "near_points" to a.nearPoints, "cal" to r?.encode()) + calContext())
        // Any calibration that ended aligned (new, refreshed, or the old one confirmed) clears the flag.
        if (r != null || a.outcome == AutoCal.Outcome.STILL_ALIGNED) setStale(false)
        val show = when {
            a.outcome == AutoCal.Outcome.STILL_ALIGNED -> 3500L
            a.outcome == AutoCal.Outcome.PARTIAL -> 12000L
            r != null -> 9000L
            else -> 12000L
        }
        calibShownUntil = SystemClock.elapsedRealtime() + show
        val aligned = r != null || a.outcome == AutoCal.Outcome.STILL_ALIGNED
        // A calibration that ended aligned answers the move a wall check had seen.
        if (aligned) wantCheck = null
        val next = pending
        pending = null
        if (next != null) {
            if (aligned) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                AgentLog.add("kinect calibration: done, starting ${next.first}")
                runCatching { next.second() }.onFailure { AgentLog.add("kinect calibration: ${next.first} did not start: ${it.message}") }
            }, show + 200)
            else AgentLog.add("kinect calibration: not aligned, ${next.first} does not start")
        }
        AgentLog.add("kinect calibration (automatic): ${a.outcome?.name?.lowercase()} " +
            // Only the number goes through format(): the note can hold '%' (p1 2026-10-19: crash after a good calibration).
            (if (r != null) "saved ${r.encode()} (${String.format(java.util.Locale.US, "%.1f", a.errorM * 100)} cm, ${a.note})" else a.error.orEmpty()))
        Events.publish("kinect_calibration", Json.write(calibJson()))
        settingsChanged()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ onUpdate?.invoke() }, show + 100)
    }

    /** Forgets the calibration: back to the plain mirror. */
    fun clearCalibration() {
        history.add("clear", mapOf("cal" to cal?.encode()) + calContext())
        svc.kinect.saveProjCal(null)
        cal = null
        stale = false
        noticeUntil = 0
        AgentLog.add("kinect calibration: cleared")
        onUpdate?.invoke()
    }

    fun calibJson(): Json.Obj {
        val k = cal
        return Json.obj(
            "calibrated" to (k != null),
            "stale" to (k != null && stale),
            "check" to quick?.json()?.let { m -> Json.obj(*m.toList().toTypedArray()) },
            "model" to k?.let { Json.obj("kind" to it.kind,
                // s = +1: the Kinect faces the projector from the wall, d = their distance.
                "projector_m" to (if (it.s == 1) Math.round(it.d * 100) / 100.0 else null),
                "tilt" to (Math.abs(it.e) + Math.abs(it.g) > 0.05),
                "error_pct" to Math.round(it.rms * 1000) / 10.0, "points" to it.n,
                // from the wall alone (KC3): right on the wall, guessed a metre in front of it
                "partial" to it.partial,
                "outline_bias_pct" to (if (it.ox == 0.0) null else Math.round(it.ox * 1000) / 10.0)) },
            "session" to auto?.json()?.let { m -> Json.obj(*m.toList().toTypedArray()) },
        )
    }

    // ---- feed -----------------------------------------------------------------------------------

    private fun onFrame(f: BodyFrame) {
        val now = SystemClock.elapsedRealtime()
        feedLagMs = if (feedLagMs == 0.0) (now - f.tMs).toDouble() else feedLagMs * 0.9 + (now - f.tMs) * 0.1
        if (now - frameAt > FEED_GAP_MS) feedSince = now // the feed was off: emptiness counts from now
        // A "person" as big as the wall is the empty-room model not fitting any more (the Kinect was moved
        // since it was learned: p1 2026-11-06, a 4.6 m x 2.3 m 'person' at the wall, the body lab drew it and
        // presence kept the room 'occupied'). Not counted; seen alone for a while, the room is learned again.
        // And something that never moves is the room too, whatever its size ([Trust]; p3 2026-12-05).
        val real = trust.update(f.people.filter { !ghost(it) }.map { Trust.Blob(it.id, it.x, it.z) }, now)
        if (real > 0) lastBodyAt = now
        ghostCheck(f, real, now)
        frame = f
        frameAt = now
        if (presenceOn) presence(f, real, now)
        if (!svc.power.interactive) return
        if (calibrating) { onUpdate?.invoke(); return }
        maybeWallCheck(now)
        maybeQuickCheck(now)
        // Sides and the push direction follow the Kinect's mount (body-tracking v2 1.3).
        val room = svc.kinect.body.roomFor(f)
        this.room = room
        gestures.room = room
        costumes.room = room
        if (gesturesOn) gesture(f, now)
        if (mode == InteractiveMode.COSTUMES) costumeMap = costumes.update(f.people, now, costumeAll)
        onUpdate?.invoke()
    }

    // ---- presence (7.1 / 7.2) --------------------------------------------------------------------

    private var lastCount = -1
    private val trust = Trust()

    /** Wider or bigger than anyone with arms spread (~1.8 m, ~1 m²), or two people side by side (~1.5 m²). */
    private fun ghost(p: BodyFrame.Person) = p.width > GHOST_WIDTH_M || p.area > GHOST_AREA_M2

    @Volatile private var ghostSince = 0L
    @Volatile private var ghostLearnedAt = 0L

    /** A kept Kinect move: learn the empty room again once nobody real was seen for [RELEARN_EMPTY_MS]. */
    @Volatile private var relearnAfterMove = false

    private fun ghostCheck(f: BodyFrame, real: Int, now: Long) {
        if (relearnAfterMove && now - lastBodyAt >= RELEARN_EMPTY_MS && now - feedSince >= RELEARN_EMPTY_MS) {
            relearnAfterMove = false; ghostLearnedAt = now
            AgentLog.add("kinect: learning the empty room again after the move")
            thread(name = "kinect-relearn", isDaemon = true) { runCatching { svc.kinect.learn() } }
        }
        val only = real == 0 && f.people.isNotEmpty()
        if (!only) { ghostSince = 0L; return }
        if (ghostSince == 0L) ghostSince = now
        if (now - ghostSince < GHOST_MS || (ghostLearnedAt != 0L && now - ghostLearnedAt < GHOST_RELEARN_MS)) return
        ghostLearnedAt = now; ghostSince = 0L
        val p = f.people.maxBy { it.area }
        AgentLog.add("kinect: the empty-room model doesn't fit any more (a %.1f m x %.1f m 'person' at %.1f m): learning the room again".format(p.width, p.top - p.bottom, p.z))
        thread(name = "kinect-relearn", isDaemon = true) { runCatching { svc.kinect.learn() } }
    }

    private fun presence(f: BodyFrame, people: Int, now: Long) {
        val changed = presence.update(people, now)
        if (changed) AgentLog.add("kinect presence: ${if (presence.present) "someone in the room" else "room empty"} ($people of ${f.people.size}" +
            f.people.joinToString("") { " [%.1f m wide at x %.1f z %.1f]".format(it.width, it.x, it.z) } + ")")
        val count = if (presence.present) people else 0
        val beat = now - presenceSentAt >= io.github.bogdanr.polyorama.agent.Lamp.PRESENCE_EVERY_MS
        if (changed || beat || (presence.present && count != lastCount)) {
            presenceSentAt = now
            svc.lamp.report(svc.store.unitId, presence.present, count)
            // Every member's Lamp hears it through its MemberView link (0..N Kinects, one room).
            Events.publish("kinect_presence", Json.write(Json.obj("unit" to svc.store.unitId,
                "present" to presence.present, "count" to count)))
            if (changed || count != lastCount) svc.kinect.presenceChanged()
            lastCount = count
        }
    }

    /** For the bridge summary / HA: null while presence is off. */
    fun presenceJson(): Json.Obj? = if (!presenceOn) null else
        Json.obj("present" to presence.present, "count" to (if (presence.present) presence.count else 0))

    // ---- gestures (8.1) --------------------------------------------------------------------------

    /**
     * Something on this wall reads the body itself (owner 2026-11-27): Pong, Fight, Paint, the duck, Învățăm (a jump answers,
     * a step picks a lane), Sport, the instrument (its own dwell targets, or this unit's Kinect playing it). Then nobody
     * engages the gesture menu: a raised arm or a sideways step there must not also change the scene.
     */
    private fun bodyInUse(): Boolean = svc.pong.open || svc.fight.open || svc.paint.open || svc.duck.open || svc.hoops.open ||
        runCatching { svc.learn.wall.open }.getOrDefault(false) ||
        io.github.bogdanr.polyorama.agent.sport.SportActivity.current != null ||
        io.github.bogdanr.polyorama.agent.instrument.InstrumentActivity.current != null ||
        svc.instrumentIfBuilt?.kinectOn == true

    private fun gesture(f: BodyFrame, now: Long) {
        if (bodyInUse()) {
            // Whoever was engaged lets go quietly; no hand mark, no gesture events while the activity runs.
            if (gestures.engaged >= 0) { gestures.reset(); engaged = -1; led(1) }
            return
        }
        val g = gestures.update(f.people, now) ?: return
        engaged = gestures.engaged
        lastGesture = g.name.lowercase()
        lastGestureAt = now
        val key = when (g) {
            Gestures.G.SWIPE_LEFT -> Key.LEFT
            Gestures.G.SWIPE_RIGHT -> Key.RIGHT
            Gestures.G.PUSH -> Key.OK
            Gestures.G.BOTH_UP -> Key.BACK
            else -> null
        }
        AgentLog.add("kinect gesture: ${g.name.lowercase()}${key?.let { " -> $it" } ?: ""}")
        Events.publish("kinect_gesture", Json.write(Json.obj("unit" to svc.store.unitId, "gesture" to g.name.lowercase())))
        when (g) {
            Gestures.G.ENGAGE -> led(4)    // blinking green: engaged
            Gestures.G.DISENGAGE -> led(1) // green: camera active
            else -> {}
        }
        if (key != null) svc.cluster.local(key, 0, false)
    }

    private fun led(n: Int) = thread(name = "kinect-led") { svc.kinect.link.call("POST", "/led?n=$n", 2000) }

    companion object {
        /** Effect on, launcher in front this long before the quick check (exposure, start-up flashes and
         *  the first slow frames settle: at 4 s round 1 once saw only the launcher waking up). */
        const val QUICK_DELAY_MS = 8000L
        /** The daily check: the room empty this long (owner 2026-10-29: 1 h) ... */
        const val EMPTY_MS = 60 * 60_000L
        /** ... and the last scheduled check at least this long ago. */
        const val DAILY_MS = 20 * 3600_000L
        /** The wall check: first this long after the feed starts, then every [WALL_EVERY_MS] with nobody seen for [WALL_EMPTY_MS]. */
        /**
         * A 'person' this wide (m) or big (m²) is the background, not someone. Area is the silhouette's real
         * size (kbody.c: each depth cell's footprint at its depth): an adult ~0.6-0.8 m², arms spread ~1 m²
         * and 1.8 m wide, two people merged ~1.5 m²; the ghost on p1 was 12.5 m² (owner: 5 m² was too much).
         */
        const val GHOST_WIDTH_M = 2.2f
        const val GHOST_AREA_M2 = 2f
        /**
         * Seen alone this long: learn the empty room again (at most every [GHOST_RELEARN_MS]). "Alone" is
         * also a blob of any size that never moved ([Trust]), so someone who stands still from the first
         * frame gets a minute to move before the room is learned with them in it.
         */
        const val GHOST_MS = 60_000L
        const val GHOST_RELEARN_MS = 10 * 60_000L
        const val RELEARN_EMPTY_MS = 30_000L
        const val WALL_FIRST_MS = 20_000L
        const val WALL_EVERY_MS = 60 * 60_000L
        const val WALL_EMPTY_MS = 10 * 60_000L
        /** A dot check that met a warming Kinect is retried after this. */
        const val WARM_RETRY_MS = 30_000L
        /** No frame for this long = the feed was off (presence unknown meanwhile). */
        const val FEED_GAP_MS = 5000L
        /** How long the "re-align" notice stays on the wall. */
        const val NOTICE_MS = 12_000L
    }

    // ---- state ----------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val f = frame
        return Json.obj(
            "mode" to mode.id, "gestures" to gesturesOn, "presence" to presenceJson(),
            "feed_hz" to Math.round(svc.kinect.link.feedHz * 10) / 10.0,
            "people" to (f?.people?.size ?: 0), "frame_age_ms" to (if (f == null) null else SystemClock.elapsedRealtime() - frameAt),
            "feed_lag_ms" to Math.round(feedLagMs * 10) / 10.0, "draw_lag_ms" to Math.round(drawLagMs * 10) / 10.0,
            "costumes" to Json.obj(costumeMap.map { (id, c) -> id.toString() to c.name.lowercase() }),
            "engaged" to engaged, "last_gesture" to lastGesture,
        )
    }
}
