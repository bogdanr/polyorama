package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.kinect.AutoCalFit
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Costume
import io.github.bogdanr.polyorama.core.kinect.Costumes
import io.github.bogdanr.polyorama.core.kinect.Gestures
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import io.github.bogdanr.polyorama.core.kinect.Presence
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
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
 *   camera, so costumes and the magic mirror land on the body anywhere in the picture. After each
 *   power-on a ~1 s dot check ([QuickCheck]) only marks it [stale]; the wall then says so whenever an
 *   effect starts, until it is redone from the menu (never recalibrates by itself).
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

    fun start() { cal = svc.kinect.projCal(); stale = cal != null && svc.kinect.projCalStale(); settingsChanged() }

    /** Re-reads the interactive settings (KinectBridge.apply) and starts/stops the feed. */
    @Synchronized
    fun settingsChanged() {
        val k = svc.kinect
        val enabled = k.enabled
        mode = if (enabled) InteractiveMode.of(k.fx("kinect_interactive")) else InteractiveMode.OFF
        gesturesOn = enabled && k.fx("kinect_gestures") == "true"
        presenceOn = enabled && k.fx("kinect_presence") == "true"
        costumeAll = k.fx("kinect_costume_all") == "true"
        // An effect just started on a unit whose alignment is off: say so (the menu row says how to fix).
        if (mode != InteractiveMode.OFF && wasMode == InteractiveMode.OFF && stale && cal != null) notice()
        wasMode = mode
        val want = mode != InteractiveMode.OFF || gesturesOn || presenceOn || calibrating
        if (want && !listening) { k.link.listen(listener); listening = true }
        if (!want && listening) { k.link.unlisten(listener); listening = false; frame = null }
        if (!presenceOn) presence.reset()
        if (!gesturesOn) { gestures.reset(); engaged = -1 }
        AgentLog.add("kinect fx: mode=${mode.id} gestures=$gesturesOn presence=$presenceOn")
        onUpdate?.invoke()
    }

    private var wasMode = InteractiveMode.OFF

    private fun notice() {
        noticeUntil = SystemClock.elapsedRealtime() + NOTICE_MS
        AgentLog.add("kinect calibration: stale, notice on the wall")
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ onUpdate?.invoke() }, NOTICE_MS + 100)
    }

    /** Whether the launcher should show the body layer on this wall. */
    fun overlayWanted(): Boolean = mode != InteractiveMode.OFF || engaged >= 0 ||
        calibrating || calibShownUntil > SystemClock.elapsedRealtime()

    // ---- calibration ----------------------------------------------------------------------------

    /** Starts the automatic calibration on this wall; null = started, else why not. */
    fun startCalibration(): String? {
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
        val a = AutoCal(svc.kinect.link, people, cal) { autoDone(it) }
        a.redraw = { onUpdate?.invoke() }
        auto = a
        AgentLog.add("kinect calibration: started (automatic)")
        settingsChanged()
        a.start()
        return null
    }

    /**
     * The ~1 s dot check ([QuickCheck]) against the saved calibration, on the body layer as it is now
     * (an effect has to be on and the launcher in front); null = started, else why not.
     */
    fun startQuickCheck(patches: Boolean = false, knobs: Map<String, Int> = emptyMap()): String? {
        val c = cal ?: return "not calibrated"
        if (!svc.kinect.enabled) return "the Kinect is disabled (kinect_enabled)"
        if (!svc.power.interactive) return "the projector is in standby"
        if (calibrating || checking) return "a calibration or check is already running"
        if (mode == InteractiveMode.OFF) return "no effect on the wall (kinect_interactive is off)"
        if (io.github.bogdanr.polyorama.agent.HomeActivity.current == null) return "the launcher isn't in front"
        val q = QuickCheck(svc.kinect.link, c, patches, knobs) { quickDone(it) }
        q.redraw = { onUpdate?.invoke() }
        quick = q
        AgentLog.add("kinect quick check: started${if (patches) " (patches)" else ""}${if (knobs.isEmpty()) "" else " $knobs"}")
        q.start()
        return null
    }

    /**
     * Quick check once per boot (`kinect_calib_check`, on by default; owner 2026-10-18: not after a
     * wake from standby, not after an app update), on a calibrated unit: the first time an effect is
     * on and visible (the launcher in front, no music screen: never over something someone is
     * watching) for [QUICK_DELAY_MS]. Nothing periodic after that.
     */
    private fun maybeQuickCheck(now: Long) {
        if (bootChecked || calibrating || checking) return
        if (svc.kinect.quickCheckedBoot() == svc.kinect.bootCount()) { bootChecked = true; return }
        val visible = svc.kinect.fx("kinect_calib_check") != "false" && cal != null && mode != InteractiveMode.OFF &&
            io.github.bogdanr.polyorama.agent.HomeActivity.current != null &&
            io.github.bogdanr.polyorama.agent.launcher.MusicActivity.current == null
        if (!visible) { visibleSince = 0L; return }
        if (visibleSince == 0L) visibleSince = now
        if (now - visibleSince < QUICK_DELAY_MS) return
        visibleSince = 0L
        markBootChecked()
        startQuickCheck()?.let { AgentLog.add("kinect quick check skipped: $it") }
    }
    /** This boot's check ran (or was given up); persisted per boot ([KinectBridge.bootCount]). */
    @Volatile private var bootChecked = false

    private fun markBootChecked() { bootChecked = true; svc.kinect.setQuickCheckedBoot(svc.kinect.bootCount()) }
    private var visibleSince = 0L

    private fun quickDone(q: QuickCheck) {
        when (q.verdict) {
            AutoCalFit.Verdict.OFF -> setStale(true)
            AutoCalFit.Verdict.OK -> setStale(false)
            else -> {}
        }
        // Off now, or still flagged from before and this check couldn't tell: the effect is on, say so.
        if (stale && cal != null && mode != InteractiveMode.OFF) notice()
        Events.publish("kinect_calibration", Json.write(calibJson()))
        onUpdate?.invoke()
    }

    private fun setStale(v: Boolean) {
        if (v != stale) AgentLog.add("kinect calibration: ${if (v) "needs re-aligning" else "aligned again"}")
        stale = v
        svc.kinect.setProjCalStale(v)
        if (!v) noticeUntil = 0
    }

    fun cancelCalibration() {
        val a = auto ?: return
        if (a.finished) { auto = null; calibShownUntil = 0; onUpdate?.invoke() } else a.cancel()
    }

    private fun autoDone(a: AutoCal) {
        val r = a.result
        if (r != null) { svc.kinect.saveProjCal(r); cal = r }
        // Any calibration that ended aligned (new, refreshed, or the old one confirmed) clears the flag.
        if (r != null || a.outcome == AutoCal.Outcome.STILL_ALIGNED) setStale(false)
        val show = when {
            a.outcome == AutoCal.Outcome.STILL_ALIGNED -> 3500L
            r != null -> 9000L
            else -> 12000L
        }
        calibShownUntil = SystemClock.elapsedRealtime() + show
        AgentLog.add("kinect calibration (automatic): ${a.outcome?.name?.lowercase()} " +
            // Only the number goes through format(): the note can hold '%' (p1 2026-10-19: crash after a good calibration).
            (if (r != null) "saved ${r.encode()} (${String.format(java.util.Locale.US, "%.1f", a.errorM * 100)} cm, ${a.note})" else a.error.orEmpty()))
        Events.publish("kinect_calibration", Json.write(calibJson()))
        settingsChanged()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ onUpdate?.invoke() }, show + 100)
    }

    /** Forgets the calibration: back to the plain mirror. */
    fun clearCalibration() {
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
                "error_pct" to Math.round(it.rms * 1000) / 10.0, "points" to it.n) },
            "session" to auto?.json()?.let { m -> Json.obj(*m.toList().toTypedArray()) },
        )
    }

    // ---- feed -----------------------------------------------------------------------------------

    private fun onFrame(f: BodyFrame) {
        val now = SystemClock.elapsedRealtime()
        feedLagMs = if (feedLagMs == 0.0) (now - f.tMs).toDouble() else feedLagMs * 0.9 + (now - f.tMs) * 0.1
        frame = f
        frameAt = now
        if (presenceOn) presence(f, now)
        if (!svc.power.interactive) return
        if (calibrating) { onUpdate?.invoke(); return }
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

    private fun presence(f: BodyFrame, now: Long) {
        val changed = presence.update(f.people.size, now)
        if (changed) AgentLog.add("kinect presence: ${if (presence.present) "someone in the room" else "room empty"} (${f.people.size})")
        val count = if (presence.present) f.people.size else 0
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

    private fun gesture(f: BodyFrame, now: Long) {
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
        // Pong (plan v4 2.3): players raise their arms to play; that must not change the scene.
        if (key != null && !svc.pong.open && !svc.fight.open) svc.cluster.local(key, 0, false)
    }

    private fun led(n: Int) = thread(name = "kinect-led") { svc.kinect.link.call("POST", "/led?n=$n", 2000) }

    companion object {
        /** Effect on, launcher in front this long before the quick check (exposure, start-up flashes and
         *  the first slow frames settle: at 4 s round 1 once saw only the launcher waking up). */
        const val QUICK_DELAY_MS = 8000L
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
