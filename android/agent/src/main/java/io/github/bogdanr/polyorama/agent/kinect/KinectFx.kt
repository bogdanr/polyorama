package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Costume
import io.github.bogdanr.polyorama.core.kinect.Costumes
import io.github.bogdanr.polyorama.core.kinect.Gestures
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import io.github.bogdanr.polyorama.core.kinect.Presence
import io.github.bogdanr.polyorama.core.kinect.Pong
import io.github.bogdanr.polyorama.core.remote.Key
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Interactive Kinect effects in the agent's main process (plan `2026-10-14-polyorama-kinect-interactive-v1`,
 * phases 3-8). Consumes the 30 Hz body feed of the `:kinect` process ([KinectLink]) while one of the
 * interactive settings is on, and turns it into:
 *
 * - the body layer's input ([BodyOverlayView] in the launcher draws [frame], [costumes], [pong]);
 * - presence (7.1/7.2): hysteresis, `kinect_presence` event, opt-in wake / standby when empty;
 * - gestures (8.1): the same keys as the remote, through the cluster ([Key]);
 * - pong (6.x): this unit is the authority while it has the Kinect; ball segments, paddles and score
 *   go to every member over the signed peer channel, which extrapolate on the shared show clock.
 *
 * Nothing here touches the lamp directly: wake and standby go through [AgentService.powerPolicy] and
 * [io.github.bogdanr.polyorama.agent.Power] like the API (the launcher stays the lamp owner).
 */
class KinectFx(private val svc: AgentService) {
    @Volatile var mode = InteractiveMode.OFF; private set
    @Volatile var gesturesOn = false; private set
    @Volatile var presenceOn = false; private set
    @Volatile private var costumeAll = false
    @Volatile private var presenceWake = false
    @Volatile private var presenceOffMin = 0

    /** Last feed frame and when it arrived (elapsedRealtime). */
    @Volatile var frame: BodyFrame? = null; private set
    @Volatile var frameAt = 0L; private set
    @Volatile var costumeMap: Map<Int, Costume> = emptyMap(); private set
    /** Track id of the engaged person, -1 = none; when it engaged (for the hand icon). */
    @Volatile var engaged = -1; private set
    @Volatile var lastGesture: String = ""; private set
    @Volatile var lastGestureAt = 0L; private set

    val presence = Presence()
    private var absentSince = -1L
    private var standbyDone = false

    private val costumes = Costumes()
    private val gestures = Gestures()

    // ---- pong ----
    val pong = Pong(16.0 / 9.0)
    private val pongLock = Any()
    /** A peer's game shown here until this time (elapsedRealtime). */
    @Volatile var remotePongUntil = 0L; private set
    @Volatile private var pongTicker = false
    private val sendExec = Executors.newSingleThreadExecutor { r -> Thread(r, "kinect-pong-send").apply { isDaemon = true } }
    private val pending = AtomicReference<String?>(null)
    private var sentRev = -1
    private var sentAt = 0L
    private var sentPadL = 0.5
    private var sentPadR = 0.5

    // ---- latency (3.3): feed record time -> drawn, ms, moving average ----
    @Volatile var drawLagMs = 0.0
    @Volatile var feedLagMs = 0.0

    /** The launcher's body layer: redraw now. */
    @Volatile var onUpdate: (() -> Unit)? = null

    private val listener: (BodyFrame) -> Unit = { f -> onFrame(f) }
    private var listening = false

    fun start() = settingsChanged()

    /** Re-reads the interactive settings (KinectBridge.apply) and starts/stops the feed. */
    @Synchronized
    fun settingsChanged() {
        val k = svc.kinect
        val enabled = k.enabled
        mode = if (enabled) InteractiveMode.of(k.fx("kinect_interactive")) else InteractiveMode.OFF
        gesturesOn = enabled && k.fx("kinect_gestures") == "true"
        presenceOn = enabled && k.fx("kinect_presence") == "true"
        costumeAll = k.fx("kinect_costume_all") == "true"
        presenceWake = k.fx("kinect_presence_wake") == "true"
        presenceOffMin = k.fx("kinect_presence_off_min").toIntOrNull() ?: 0
        val want = mode != InteractiveMode.OFF || gesturesOn || presenceOn
        if (want && !listening) { k.link.listen(listener); listening = true }
        if (!want && listening) { k.link.unlisten(listener); listening = false; frame = null }
        if (!presenceOn) { presence.reset(); absentSince = -1 }
        if (!gesturesOn) { gestures.reset(); engaged = -1 }
        if (mode == InteractiveMode.PONG) startPong() else pongTicker = false
        AgentLog.add("kinect fx: mode=${mode.id} gestures=$gesturesOn presence=$presenceOn")
        onUpdate?.invoke()
    }

    /** Whether the launcher should show the body layer on this wall. */
    fun overlayWanted(): Boolean = mode != InteractiveMode.OFF || remotePongUntil > SystemClock.elapsedRealtime() || engaged >= 0

    // ---- feed -----------------------------------------------------------------------------------

    private fun onFrame(f: BodyFrame) {
        val now = SystemClock.elapsedRealtime()
        feedLagMs = if (feedLagMs == 0.0) (now - f.tMs).toDouble() else feedLagMs * 0.9 + (now - f.tMs) * 0.1
        frame = f
        frameAt = now
        if (presenceOn) presence(f, now)
        if (!svc.power.interactive) return
        if (gesturesOn) gesture(f, now)
        when (mode) {
            InteractiveMode.COSTUMES -> costumeMap = costumes.update(f.people, now, costumeAll)
            InteractiveMode.PONG -> paddles(f)
            else -> {}
        }
        onUpdate?.invoke()
    }

    // ---- presence (7.1 / 7.2) --------------------------------------------------------------------

    private var lastCount = -1

    private fun presence(f: BodyFrame, now: Long) {
        val changed = presence.update(f.people.size, now)
        if (changed) {
            AgentLog.add("kinect presence: ${if (presence.present) "someone in the room" else "room empty"} (${f.people.size})")
            if (presence.present) { absentSince = -1; standbyDone = false } else absentSince = now
            if (presence.present && presenceWake && !svc.power.interactive) thread(name = "kinect-wake") {
                val d = svc.powerPolicy.wake(SystemClock.elapsedRealtime(), svc.power.interactive, false)
                AgentLog.add("kinect presence wake: ${if (d.run) svc.power.wake() else d.reason}")
            }
        }
        val count = if (presence.present) f.people.size else 0
        if (changed || (presence.present && count != lastCount)) {
            lastCount = count
            Events.publish("kinect_presence", Json.write(Json.obj("unit" to svc.store.unitId,
                "present" to presence.present, "count" to count)))
            svc.kinect.presenceChanged()
        }
        if (!presence.present && presenceOffMin > 0 && absentSince >= 0 && !standbyDone &&
            now - absentSince >= presenceOffMin * 60_000L && svc.power.interactive) {
            standbyDone = true
            thread(name = "kinect-standby") {
                val t = SystemClock.elapsedRealtime()
                val d = svc.powerPolicy.standby(t, svc.power.interactive, svc.standbyProblem(),
                    svc.awakeSinceElapsed.let { if (it < 0) -1 else t - it }, false)
                AgentLog.add("kinect presence: empty for $presenceOffMin min -> ${if (d.run) svc.power.standby() else d.reason}")
            }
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
        if (key != null) svc.cluster.local(key, 0, false)
    }

    private fun led(n: Int) = thread(name = "kinect-led") { svc.kinect.link.call("POST", "/led?n=$n", 2000) }

    // ---- pong (6.x) ------------------------------------------------------------------------------

    private fun walls(): Int = (svc.store.peerAddrs().size + 1).coerceAtLeast(svc.cluster.prefs.wall + 1)

    private fun startPong() {
        if (pongTicker) return
        pongTicker = true
        synchronized(pongLock) {
            pong.worldW = walls() * 16.0 / 9.0
            pong.serve(svc.showMs() + 1500, true)
        }
        thread(name = "kinect-pong", isDaemon = true) {
            while (pongTicker) {
                val now = svc.showMs()
                synchronized(pongLock) {
                    val w = walls() * 16.0 / 9.0
                    if (abs(w - pong.worldW) > 1e-6) { pong.worldW = w; pong.serve(now + 1000, true) }
                    pong.step(now)
                }
                maybeSend(now)
                onUpdate?.invoke()
                SystemClock.sleep(16)
            }
            // Game over: tell the others to stop drawing it.
            broadcast("P0")
        }
    }

    /** Paddle targets from the players: the wall-left half of the mirror image plays the left paddle. */
    private fun paddles(f: BodyFrame) {
        fun target(p: BodyFrame.Person): Double? {
            val hands = (0..1).filter { p.hasHand(it) }.map { p.hands[it] }
            val pt = hands.maxByOrNull { it.y } ?: if (p.hasHead) p.head else return null
            return Pong.paddleFromV(pt.v)
        }
        val left = f.people.filter { Costumes.centreU(it) < 0.5f }.minByOrNull { it.dist }?.let(::target)
        val right = f.people.filter { Costumes.centreU(it) >= 0.5f }.minByOrNull { it.dist }?.let(::target)
        synchronized(pongLock) {
            if (left != null) pong.padL = Pong.clampPad(pong.padL * 0.4 + left * 0.6)
            if (right != null) pong.padR = Pong.clampPad(pong.padR * 0.4 + right * 0.6)
        }
    }

    private fun maybeSend(now: Long) {
        val s: String
        synchronized(pongLock) {
            val moved = abs(pong.padL - sentPadL) > 0.02 || abs(pong.padR - sentPadR) > 0.02
            val due = pong.rev != sentRev || (moved && now - sentAt >= 100) || now - sentAt >= 1000
            if (!due) return
            sentRev = pong.rev; sentAt = now; sentPadL = pong.padL; sentPadR = pong.padR
            s = pong.encode()
        }
        broadcast(s)
    }

    /** Latest state wins: a slow peer never builds a queue. */
    private fun broadcast(s: String) {
        if (pending.getAndSet(s) != null) return
        sendExec.execute {
            val msg = pending.getAndSet(null) ?: return@execute
            val target = "/api/kinect/pong?s=" + URLEncoder.encode(msg, "UTF-8")
            for (addr in svc.store.peerAddrs()) Peers.request(addr, "POST", target, timeoutMs = 600, connectMs = 400)
        }
    }

    /** A peer's game (signed peer call). "P0" ends it. */
    fun remotePong(s: String): Boolean {
        if (pongTicker) return false // this unit is the authority
        if (s.trim() == "P0") { remotePongUntil = 0; onUpdate?.invoke(); return true }
        val ok = synchronized(pongLock) { pong.decode(s) }
        if (ok) { remotePongUntil = SystemClock.elapsedRealtime() + 3000; onUpdate?.invoke() }
        return ok
    }

    fun pongView(): Pong? = if (mode == InteractiveMode.PONG || remotePongUntil > SystemClock.elapsedRealtime()) pong else null

    fun ballAt(showMs: Long): DoubleArray = synchronized(pongLock) { pong.ballAt(showMs) }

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
            "pong" to pongView()?.let { p -> Json.obj("authority" to pongTicker, "score" to listOf(p.scoreL, p.scoreR), "world_w" to p.worldW) },
        )
    }
}
