package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.kinect.AutoCalFit
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * The quick alignment check after the projector starts (owner 2026-10-18, replaces the old boot wall
 * scan): a few dots ([AutoCalFit.QUICK_DOTS]) flash for a fraction of a second, the Kinect's colour
 * camera finds them (`kc_spots`, slot 0 = dots minus slot 1 = without), their depth places them in
 * metres and the saved calibration [cal] says where they should have been ([AutoCalFit.spotCheck]).
 * It never changes the calibration itself: [KinectFx] decides (a small miss: a touch-up from [seen],
 * checked again by a second QuickCheck with it as [cal]; a big one: stale).
 *
 * The camera starts and its exposure settles on whatever the wall shows before anything is drawn;
 * the visible part is two short frames of the body layer (~0.5 s): the dots, then the same without
 * them. [patches] = black only behind the dots instead of the whole picture (less visible; the scene
 * must hold still meanwhile).
 */
class QuickCheck(
    private val link: KinectLink,
    val cal: ProjCal,
    val patches: Boolean = false,
    /** Test knobs (`POST /api/kinect/calibrate?mode=check&ae_ms=&settle_ms=&frames=`). */
    private val knobs: Map<String, Int> = emptyMap(),
    private val done: (QuickCheck) -> Unit,
) {
    private val aeMs = (knobs["ae_ms"] ?: AE_SETTLE_MS.toInt()).coerceIn(0, 10_000).toLong()
    private val settleMs = (knobs["settle_ms"] ?: AutoCal.SETTLE_MS.toInt()).coerceIn(0, 2000).toLong()
    private val frames = (knobs["frames"] ?: FRAMES).coerceIn(1, 30)

    /** What the body layer draws now: [NONE] = the normal effects, [PRIME] = those + invisible dots. */
    enum class Show { NONE, PRIME, DOTS, DARK }

    @Volatile var show = Show.NONE; private set
    /** Id of the current [show] (for [onDrawn]). */
    @Volatile var showId = 0; private set
    @Volatile var finished = false; private set
    @Volatile var verdict: AutoCalFit.Verdict? = null; private set
    /** Median miss (fraction of the picture), NaN = none. */
    @Volatile var medianPct = Double.NaN; private set
    @Volatile var spots = 0; private set
    /** Median signed miss (fraction of the picture, + = right / down), NaN = none. */
    @Volatile var dx = Double.NaN; private set
    @Volatile var dy = Double.NaN; private set
    /** The deciding round's dots as the Kinect found them (metres, levelled as the drawings), for a touch-up. */
    @Volatile var seen: List<FloatArray> = emptyList(); private set
    /** That round's Kinect pitch (deg), NaN = none. */
    @Volatile var pitchDeg = Double.NaN; private set
    @Volatile var error: String? = null; private set
    /** Gave up because the Kinect's depth is still warming up ([KinectHost.DEPTH_WARM_S]): no verdict, try later. */
    @Volatile var warming = false; private set
    /** When it finished (System.currentTimeMillis), for the status. */
    @Volatile var at = 0L; private set
    /** How long the dots / dark frames were on the wall (ms). */
    @Volatile var visibleMs = 0L; private set

    private val lock = Object()
    @Volatile private var drawnId = -1
    @Volatile private var cancelled = false

    /** Redraw request (set by [KinectFx]). */
    @Volatile var redraw: () -> Unit = {}

    fun start() { thread(name = "kinect-quickcheck", isDaemon = true) { run() } }

    fun cancel() { cancelled = true; synchronized(lock) { lock.notifyAll() } }

    /** The body layer finished drawing [showId] [id]. */
    fun onDrawn(id: Int) { synchronized(lock) { if (id > drawnId) { drawnId = id; lock.notifyAll() } } }

    private class Stop(msg: String) : Exception(msg)

    private fun call(method: String, path: String, timeoutMs: Int = 4000): JSONObject {
        if (cancelled) throw Stop("cancelled")
        val r = link.call(method, path, timeoutMs)
        if (!r.ok) throw Stop("Kinect: ${r.text.trim().take(160)}")
        return runCatching { JSONObject(r.text) }.getOrElse { JSONObject() }
    }

    private fun pause(ms: Long) {
        val until = SystemClock.elapsedRealtime() + ms
        while (true) {
            if (cancelled) throw Stop("cancelled")
            val left = until - SystemClock.elapsedRealtime()
            if (left <= 0) return
            synchronized(lock) { lock.wait(left) }
        }
    }

    /** Puts [s] on the wall and waits until the body layer has drawn it. */
    private fun put(s: Show) {
        val id = showId + 1
        showId = id
        show = s
        redraw()
        if (s == Show.NONE) return
        val until = SystemClock.elapsedRealtime() + 600
        synchronized(lock) {
            while (drawnId < id && !cancelled) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0) break
                lock.wait(left)
            }
        }
        if (cancelled) throw Stop("cancelled")
        if (drawnId < id) throw Stop("the body layer isn't on the wall")
    }

    private fun grab(slot: Int) {
        pause(settleMs)
        val got = call("POST", "/cal/grab?slot=$slot&frames=$frames&skip=${AutoCal.SKIP}&timeout_ms=3000").optInt("got")
        if (got < frames) throw Stop("the colour camera stopped sending frames")
    }

    private fun run() {
        try {
            val st = call("POST", "/cal/start", 15_000)
            if (!st.optBoolean("ok")) throw Stop(st.optString("error", "the colour camera did not start"))
            // Dots measured in the depth's warm-up would read as a moved setup (and be "touched up").
            val ds = call("GET", "/state").optDouble("depth_s", KinectHost.DEPTH_WARM_S)
            if (ds < KinectHost.DEPTH_WARM_S) { warming = true; throw Stop("the Kinect's depth is warming up (%.0f s)".format(ds)) }
            // Exposure settles on the normal picture (nothing drawn yet), then stays put for both frames.
            put(Show.PRIME)
            pause(aeMs)
            call("POST", "/cal/ae?on=0")
            pause(150)
            call("POST", "/cal/depth?on=1")
            // Round 1 decides unless it says OFF: then a second round must agree (a person walking
            // by, the launcher animating under a toast can each fake a moved picture once).
            var chk: AutoCalFit.SpotCheck
            try {
                chk = round(1)
                if (chk.verdict == AutoCalFit.Verdict.OFF) {
                    val again = round(2)
                    chk = if (again.verdict == AutoCalFit.Verdict.OFF) again
                        else AutoCalFit.SpotCheck(DoubleArray(0)) // the two disagree: say nothing
                    rounds = 2
                }
            } finally {
                put(Show.NONE)
            }
            call("POST", "/cal/depth?on=0")
            spots = chk.spots
            medianPct = chk.medianPct
            dx = chk.dx; dy = chk.dy
            if (chk.spots == 0) seen = emptyList()
            verdict = chk.verdict
            AgentLog.add("kinect quick check: ${chk.verdict.name.lowercase()} after $rounds round(s), visible $visibleMs ms")
        } catch (e: Stop) {
            error = e.message
            verdict = AutoCalFit.Verdict.UNSURE
            AgentLog.add("kinect quick check: unsure (${e.message})")
        } catch (e: Throwable) {
            error = "${e.javaClass.simpleName}: ${e.message}"
            verdict = AutoCalFit.Verdict.UNSURE
            AgentLog.add("kinect quick check: unsure ($error)")
        } finally {
            show = Show.NONE
            runCatching { link.call("POST", "/cal/stop", 3000) }
            at = System.currentTimeMillis()
            finished = true
            redraw()
            done(this)
        }
    }

    /** Rounds measured (2 = the first said OFF). */
    @Volatile var rounds = 1; private set

    /** One measurement: the dots, then black, then where the camera found them. */
    private fun round(no: Int): AutoCalFit.SpotCheck {
        val t0 = SystemClock.elapsedRealtime()
        // Black first: the switch from the normal picture is the slow frame (the round's first
        // grab waits a little longer for it), dots on black after it are quick.
        put(Show.DARK); if (no == 1) pause(FIRST_DARK_MS); grab(1)
        put(Show.DOTS); grab(0)
        put(Show.NONE) // the normal picture back while the spots are found (~0.1 s)
        visibleMs += SystemClock.elapsedRealtime() - t0
        val q = "/cal/spots?min_con=$MIN_CON&min_px=$MIN_PX&max_px=1500&radius=3&max_move=80"
        var r = call("GET", q, 8000)
        // The spots are turned into metres with the accelerometer's pitch: right after the Kinect
        // process starts it is unknown (0) or one noisy reading, which moves the whole picture by
        // several % (2026-10-18 16:27 p1: untouched unit judged 4.5 % off). The frames are already
        // taken, so wait for the pitch (nothing on the wall) and ask again.
        val until = SystemClock.elapsedRealtime() + PITCH_WAIT_MS
        while (r.optInt("pitch_samples") < MIN_PITCH_SAMPLES) {
            if (SystemClock.elapsedRealtime() > until) throw Stop("the Kinect tilt reading has not settled")
            pause(500)
            r = call("GET", q, 8000)
        }
        val n = r.optInt("n")
        val a = r.optJSONArray("spots")
        val pitch = r.optDouble("pitch_deg", 0.0).toFloat()
        fun v(k: Int, j: Int) = a?.optDouble(k * FIELDS + j, 0.0)?.toFloat() ?: 0f
        // Real dots are all about the same size: keep spots near the median size. Much smaller ones
        // are noise or a dot cut by the camera's edge (centre off), much bigger ones a lit person or
        // a lamp (2026-10-18 p1: one 640-cell blob as the reference hid every dot).
        val withDepth = (0 until n).filter { v(it, 6) > 0f }
        val med = withDepth.map { v(it, 3) }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
        val keep = withDepth.filter { v(it, 3) in med * MIN_AREA_FRAC..med * MAX_AREA_X }
        // levelled as the drawings are ([ProjCal.levelPitch]): the check judges where they land
        val lp = cal.levelPitch(pitch)
        val metres = keep.map { KinectCam.metres(v(it, 4), v(it, 5), v(it, 6), lp) }
        val chk = AutoCalFit.spotCheck(cal, AutoCalFit.QUICK_DOTS, metres)
        seen = metres
        pitchDeg = pitch.toDouble()
        val raw = (0 until n).joinToString("") { k ->
            String.format(java.util.Locale.US, " [%.1f,%.1f p%.0f a%.0f d%.2f%s]", v(k, 0), v(k, 1), v(k, 2), v(k, 3), v(k, 6),
                if (k in keep) "" else " x")
        }
        AgentLog.add("kinect quick check round $no: ${chk.verdict.name.lowercase()}, %d spots (%d used, %d off the picture), median %.2f %%, misses [%s]%s, pitch %.2f (%d), spots%s"
            .format(n, chk.spots, chk.outside, chk.medianPct * 100, chk.misses.joinToString(" ") { "%.2f".format(it * 100) },
                if (patches) " (patches)" else "", pitch, r.optInt("pitch_samples"), raw))
        return chk
    }

    fun json(): Map<String, Any?> = mapOf(
        "verdict" to verdict?.name?.lowercase(),
        "rounds" to rounds,
        "running" to !finished,
        "median_pct" to (if (medianPct.isNaN()) null else Math.round(medianPct * 1000) / 10.0),
        "spots" to spots,
        "dx_pct" to (if (dx.isNaN()) null else Math.round(dx * 1000) / 10.0),
        "dy_pct" to (if (dy.isNaN()) null else Math.round(dy * 1000) / 10.0),
        "visible_ms" to visibleMs,
        "patches" to patches,
        "error" to error,
        "at" to (if (at == 0L) null else at),
    )

    companion object {
        /** Colour frames per slot (after [AutoCal.SKIP]). */
        const val FRAMES = 4
        /** Extra wait on the very first black frame (window/GPU warm-up after a start). */
        const val FIRST_DARK_MS = 120L
        /** The camera's exposure settles on the normal picture first (nothing drawn yet). */
        const val AE_SETTLE_MS = 1200L
        /** A spot must stand out by this many levels (grey 0xB4 dots read only ~12 on p1 in room light). */
        const val MIN_CON = 6
        /** Smallest spot (colour cells; p1: real dots ~35-95, noise 3-10) and size range vs the median spot. */
        const val MIN_PX = 12
        const val MIN_AREA_FRAC = 0.4f
        const val MAX_AREA_X = 2.5f
        /** Floats per `/cal/spots` record: x, y, peak, area (colour cells), u, v, d, depth pixels. */
        const val FIELDS = 8
        /** Accelerometer readings (5 Hz, running mean) the pitch must rest on, and how long to wait. */
        const val MIN_PITCH_SAMPLES = 15
        const val PITCH_WAIT_MS = 6000L
        /** Dot radius (fraction of the picture width) and level: white, they are on for ~0.25 s only. */
        const val DOT_R = 0.02f
        const val DOT_GREY = 0xFF
        /** [patches]: black square behind each dot, side as a fraction of the picture height. */
        const val PATCH = 0.12f
    }
}
