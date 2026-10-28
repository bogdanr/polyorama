package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.BodyTracker
import io.github.bogdanr.polyorama.core.kinect.PlayArea
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The body tracking v2 API for games and effects (plan 2026-10-18-polyorama-kinect-body-tracking-v2,
 * 5.1): one [BodyTracker] on the live feed, room coordinates, the seven events, prediction, latency.
 *
 * - Active while anyone listens ([listen] / [lease]); the last one leaving lets the feed go idle.
 * - The tracker runs on the feed thread (microseconds per frame). Readers on other threads (render
 *   threads) use [read] / [predict], which lock the hub briefly; they never wait for a frame.
 * - Event listeners run on the feed thread right after the frame: keep them short.
 */
class BodyHub(private val link: KinectLink, private val cal: () -> ProjCal?) {
    fun interface Listener { fun onFrame(frame: BodyFrame, events: List<BodyEvent>) }

    private val tracker = BodyTracker()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val lock = Any()
    @Volatile private var leaseUntil = 0L
    @Volatile private var attached = false
    @Volatile var frame: BodyFrame? = null; private set
    /** elapsedRealtime when [frame] arrived here. */
    @Volatile var frameAt = 0L; private set
    private val recent = ArrayDeque<BodyEvent>()
    private var calAt = 0L
    private var calCached: ProjCal? = null

    // latency (plan 2.1): EMA and the max of the last window, ms
    private val lat = Lat()

    /** Default lead for [predict]: feed lag + display (~1 frame at 60 Hz) + the projector, ms. */
    @Volatile var displayLeadMs = DEFAULT_DISPLAY_LEAD_MS

    private val feed: (BodyFrame) -> Unit = { f -> onFrame(f) }

    fun listen(l: Listener) { listeners.add(l); attach() }

    fun unlisten(l: Listener) { listeners.remove(l); maybeDetach() }

    /** Keeps the hub active for [ms] without a listener (HTTP polling, the body lab). */
    fun lease(ms: Long) {
        leaseUntil = maxOf(leaseUntil, SystemClock.elapsedRealtime() + ms)
        attach()
    }

    val active get() = attached

    private fun attach() {
        synchronized(lock) {
            if (attached) return
            attached = true
        }
        link.listen(feed)
    }

    private fun maybeDetach() {
        if (listeners.isNotEmpty() || SystemClock.elapsedRealtime() < leaseUntil) return
        synchronized(lock) {
            if (!attached) return
            attached = false
            tracker.reset()
        }
        link.unlisten(feed)
        frame = null
    }

    private fun onFrame(f: BodyFrame) {
        val now = SystemClock.elapsedRealtime()
        val evs: List<BodyEvent>
        synchronized(lock) {
            val want = resolveLocked(f, now)
            if (want !== tracker.room) tracker.room = want
            evs = tracker.update(f).toList()
            for (e in evs) { recent.addLast(e); if (recent.size > RECENT) recent.removeFirst() }
            lat.add(now, (now - f.tMs).toDouble(), f.ext)
            frame = f
            frameAt = now
        }
        for (l in listeners) runCatching { l.onFrame(f, evs) }
        if (listeners.isEmpty() && now >= leaseUntil) maybeDetach()
    }

    /** Runs [block] on the newest state under the hub's lock (keep it short: no drawing inside). */
    fun <T> read(block: (BodyTracker) -> T): T = synchronized(lock) { block(tracker) }

    /**
     * Predicted room position of [point] ([BodyFrame.Staples] index) of person [id] at
     * elapsedRealtime [atMs] (default: now + [displayLeadMs]) into [out]; false when unknown.
     */
    fun predict(id: Int, point: Int, out: FloatArray, atMs: Long = SystemClock.elapsedRealtime() + displayLeadMs): Boolean =
        synchronized(lock) {
            val p = tracker.person(id) ?: return false
            val tr = p.points[point]
            if (!tr.known) return false
            tr.predictAt(atMs, out)
            true
        }

    /** Room frame in use. */
    val room: RoomFrame get() = synchronized(lock) { tracker.room }

    private var roomCache: RoomFrame = RoomFrame.DEFAULT

    /** Caller holds [lock]. Same instance while nothing changed (the calibration is re-read every 5 s). */
    private fun resolveLocked(f: BodyFrame, now: Long): RoomFrame {
        if (now - calAt > 5000) { calCached = cal(); calAt = now }
        val r = roomCache
        val want = RoomFrame.resolve(calCached, f.mountH, pitchDeg = f.pitchDeg)
        if (want.sx != r.sx || want.sz != r.sz || want.mountH != r.mountH || want.cal !== r.cal || want.source != r.source) roomCache = want
        return roomCache
    }

    /**
     * Room frame for a frame read straight from the link (plan 1.3: Pong, costumes, gestures), without
     * attaching the hub. Shared instance: use its side helpers ([RoomFrame.wallU], signs), not
     * [RoomFrame.toWallPx] (scratch arrays; take a [RoomFrame.copy] for drawing).
     */
    fun roomFor(f: BodyFrame): RoomFrame = synchronized(lock) { resolveLocked(f, SystemClock.elapsedRealtime()) }

    /**
     * Copies the newest state into [into], predicted for elapsedRealtime [atMs] (render threads: call
     * at the start of each frame, then draw without the lock). False = no recent frame (> 1.5 s).
     */
    fun snapshot(into: BodySnap, atMs: Long = SystemClock.elapsedRealtime() + displayLeadMs): Boolean = synchronized(lock) {
        val f = frame ?: return false
        if (SystemClock.elapsedRealtime() - frameAt > 1500) return false
        into.fill(tracker, f.tMs, f.pitchDeg, atMs)
        true
    }

    /** Feed lag (frame arrival in `:kinect` -> here) and native step, ms, moving averages (no allocation). */
    val feedLagMs get() = lat.lag
    val stepMs get() = lat.step

    /** Recent events (at most 20) newer than [sinceMs] (frame time) into [out]. */
    fun eventsSince(sinceMs: Long, out: MutableList<BodyEvent>) = synchronized(lock) {
        for (e in recent) if (e.tMs > sinceMs) out.add(e)
    }

    // ------------------------------------------------------------------ HTTP

    /** `GET /api/kinect/body2`: people, points (raw, smoothed, predicted), recent events. */
    fun json(): JSONObject = synchronized(lock) {
        val f = frame
        val now = SystemClock.elapsedRealtime()
        JSONObject().apply {
            put("active", attached)
            val r = tracker.room
            put("room", JSONObject().apply {
                put("source", r.source.id); put("sx", r.sx); put("sz", r.sz); put("mount_h", r2(r.mountH))
                put("faces_wall", r.facesWall)
            })
            if (f == null) { put("frame", JSONObject.NULL); return@apply }
            put("frame", JSONObject().apply {
                put("seq", f.seq); put("t_ms", f.tMs); put("age_ms", now - f.tMs)
                put("v2", f.ext != null); put("learning", f.learning)
            })
            put("lead_ms", displayLeadMs)
            // play area (1.4): where a whole adult / kid is in view, horizontal m ahead of the camera
            put("pitch_deg", Math.round(f.pitchDeg * 10) / 10.0)
            val adult = PlayArea.of(r.mountH, f.pitchDeg, 1.8f)
            val kid = PlayArea.of(r.mountH, f.pitchDeg, 1.2f)
            put("play_area", JSONObject().apply {
                put("adult", adult?.let { JSONArray().put(r2(it.zNear)).put(r2(it.zFar)) } ?: JSONObject.NULL)
                put("kid", kid?.let { JSONArray().put(r2(it.zNear)).put(r2(it.zFar)) } ?: JSONObject.NULL)
            })
            val at = now + displayLeadMs
            put("people", JSONArray().apply { for (p in tracker.people) put(personJson(p, at).apply {
                put("move", areaMove(p, if (p.kid == true) kid else adult, r, f.pitchDeg).id)
            }) })
            put("events", JSONArray().apply { for (e in recent) put(eventJson(e)) })
        }
    }

    /** Play-area advice (1.4) for [p] in room terms. */
    private fun areaMove(p: BodyPerson, area: PlayArea?, r: RoomFrame, pitchDeg: Float): PlayArea.Move {
        val k = if (p.points[BodyFrame.Staples.PELVIS].known) BodyFrame.Staples.PELVIS else BodyFrame.Staples.HEAD
        val s = p.points[k].smooth
        val cam = r.toCamera(s[0], s[1], s[2])
        return PlayArea.toRoom(PlayArea.advise(area, cam[2], cam[0], p.cutTop, p.cutBottom, pitchDeg), r)
    }

    private fun personJson(p: BodyPerson, at: Long) = JSONObject().apply {
        put("id", p.id); put("x", r2(p.x)); put("z", r2(p.z))
        put("stature", r2(p.stature)); put("kid", p.kid ?: JSONObject.NULL)
        put("facing", p.facing.id); put("facing_deg", Math.round(p.facingDeg))
        put("posture", BodyFrame.POSTURES.getOrElse(p.posture) { "unknown" })
        put("crouching", p.crouching); put("in_air", p.inAir); put("feet_down", p.feetDown ?: JSONObject.NULL)
        put("left_hand", POINTS[p.leftHand])
        put("cut_top", p.cutTop); put("cut_bottom", p.cutBottom)
        put("outline", p.outlineU.size)
        val pred = FloatArray(3)
        put("points", JSONObject().apply {
            for (k in POINTS.indices) {
                val tr = p.points[k]
                put(POINTS[k], JSONObject().apply {
                    put("vis", tr.visibility.id)
                    if (tr.known) {
                        put("pos", arr(tr.pos)); put("vel", arr(tr.vel))
                        put("smooth", arr(tr.smooth)); put("pred", arr(tr.predictAt(at, pred)))
                        put("speed", r2(tr.speed))
                        put("conf", r2(tr.conf))
                        // mirrored from the other side of the pair (the joint itself is hidden)
                        if (tr.seen && tr.conf <= BodyFrame.Staples.CONF_MIRRORED + 0.01f) put("inferred", true)
                    }
                })
            }
        })
    }

    private fun eventJson(e: BodyEvent) = JSONObject().apply {
        put("kind", e.kind.id); put("id", e.personId); put("t_ms", e.tMs); put("conf", r2(e.conf))
        if (e.point >= 0) put("point", POINTS[e.point])
        e.pos?.let { put("pos", arr(it)) }
        e.vec?.let { put("vec", arr(it)) }
        if (e.speed != 0f) put("speed", r2(e.speed))
        if (e.value != 0f) put("value", Math.round(e.value * 1000) / 1000.0)
        if (e.high) put("high", true)
        if (e.appeared) put("appeared", true)
        if (e.durationMs > 0) put("ms", e.durationMs)
    }

    /** `GET /api/kinect/latency`: per-stage times of the feed, ms (EMA and the max of the last 5 s). */
    fun latencyJson(): JSONObject = synchronized(lock) {
        JSONObject().apply {
            put("active", attached)
            put("frames", lat.n)
            put("feed_hz", Math.round(link.feedHz * 10) / 10.0)
            put("feed_lag_ms", lat.json(lat.lag, lat.lagMax))
            put("wait_ms", lat.json(lat.wait, lat.waitMax))
            put("step_ms", lat.json(lat.step, lat.stepMax))
            put("fine_ms", lat.json(lat.fine, lat.fineMax))
            put("dropped", lat.dropped)
            put("display_lead_ms", displayLeadMs)
            put("note", "feed_lag = depth frame arrival in :kinect -> here (includes wait + step + socket); " +
                "the Kinect's own delay and the projector's are not in it (plan 0.3: 240 fps video)")
        }
    }

    private class Lat {
        var n = 0L
        var lag = 0.0; var wait = 0.0; var step = 0.0; var fine = 0.0
        var lagMax = 0.0; var waitMax = 0.0; var stepMax = 0.0; var fineMax = 0.0
        var dropped = 0L
        private var winAt = 0L
        private var wl = 0.0; private var ww = 0.0; private var ws = 0.0; private var wf = 0.0

        fun add(now: Long, lagMs: Double, e: BodyFrame.Ext?) {
            n++
            lag = ema(lag, lagMs); wl = maxOf(wl, lagMs)
            if (e != null) {
                wait = ema(wait, e.waitMs.toDouble()); ww = maxOf(ww, e.waitMs.toDouble())
                step = ema(step, e.thisStepMs.toDouble()); ws = maxOf(ws, e.thisStepMs.toDouble())
                fine = ema(fine, e.fineMs.toDouble()); wf = maxOf(wf, e.fineMs.toDouble())
                if (e.dropped > 0) dropped++
            }
            if (now - winAt >= 5000) {
                lagMax = wl; waitMax = ww; stepMax = ws; fineMax = wf
                wl = 0.0; ww = 0.0; ws = 0.0; wf = 0.0
                winAt = now
            }
        }

        private fun ema(a: Double, x: Double) = if (n <= 1) x else a * 0.9 + x * 0.1

        fun json(avg: Double, max: Double) = JSONObject().apply {
            put("avg", Math.round(avg * 10) / 10.0); put("max_5s", Math.round(max * 10) / 10.0)
        }
    }

    companion object {
        /** JSON names, in [BodyFrame.Staples] slot order. */
        val POINTS = listOf("head", "hand0", "hand1", "pelvis", "foot0", "foot1",
            "shoulder0", "shoulder1", "knee0", "knee1")
        /** Feed lag is in the frame time already; this covers the drawing and the projector (to be measured, plan 0.3). */
        // p1 (wall mount, 2026-10-19): a walker's outline was ~20 cm (~150 ms) behind with 50 ms;
        // the Kinect's own delay and the projector's picture path are the rest. Tunable: POST /api/kinect/latency.
        const val DEFAULT_DISPLAY_LEAD_MS = 110L
        const val MAX_DISPLAY_LEAD_MS = 250L
        private const val RECENT = 20
        private fun r2(v: Float) = Math.round(v * 100) / 100.0
        private fun arr(v: FloatArray) = JSONArray().apply { for (x in v) put(r2(x)) }
    }
}
