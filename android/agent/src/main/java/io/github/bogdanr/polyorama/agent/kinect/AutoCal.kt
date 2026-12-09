package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.kinect.AutoCalFit
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.CalSample
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.ProjCalFit
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Automatic Kinect -> projector calibration (structured light), main-process half. The body layer
 * ([io.github.bogdanr.polyorama.agent.scene.BodyOverlayView]) draws [pattern]: Gray-code stripes and
 * their inverses over the whole picture; the `:kinect` process ([KinectCal], `kcal.c`) decodes them
 * in the colour camera and pairs every projector cell with the depth point that saw it.
 *
 * Two scans: the empty wall (hundreds of points at one distance), then the same with the person
 * standing still in the middle of the picture about a metre from the wall (the second distance the
 * projector model needs). Pattern minus inverse cancels the room light, so it works in a dark room and
 * in daylight as long as the camera sees the picture at all ([signal] says how well; too weak = a
 * clear message, never a bad calibration). About 7 s per scan.
 *
 * With a saved calibration [old], the wall scan also checks it ([AutoCalFit.check]); nobody stepping
 * in then keeps it ([Outcome.STILL_ALIGNED]) or saves a wall-only refresh ([AutoCalFit.refresh],
 * [Outcome.REFRESHED]). The check after power-on is not this: it is [QuickCheck] (~1 s of dots).
 *
 * Whatever happens after a good wall scan, something is saved (KC3, owner 2026-12-09: "Even if
 * calibration fails it should store at least partial calibration"): without an old calibration that
 * still fits, the wall alone gives a partial one ([AutoCalFit.partial], [Outcome.PARTIAL]); nobody in
 * front, too little of them lit (dark clothes, a small child) or a person round that doesn't fit ends
 * with it, improved by whatever points the person round did get. [wallOnly] skips the person round
 * (calibrating with nobody in the room).
 */
class AutoCal(
    private val link: KinectLink,
    private val people: () -> List<Float>,
    /** The nearest person's staples now (their outline), null = nobody / no outline. */
    private val outline: () -> BodyFrame.Staples? = { null },
    private val old: ProjCal? = null,
    /** Only the wall: nobody is asked to step in, a partial calibration (or the old one confirmed) is the result. */
    val wallOnly: Boolean = false,
    private val done: (AutoCal) -> Unit,
) {
    enum class Phase { INTRO, SCAN_WALL, PLACE, HOLD, SCAN_NEAR, SOLVING, DONE, FAILED }
    enum class Outcome { ALIGNED, STILL_ALIGNED, REFRESHED, PARTIAL, FAILED }

    /** What the body layer draws now. [axis] -1 = solid ([inverse] = black), 0 = columns, 1 = rows. */
    class Pattern(val id: Int, val axis: Int, val bit: Int, val inverse: Boolean)

    @Volatile var phase = Phase.INTRO; private set
    /** When [phase] began (elapsedRealtime), for the animations. */
    @Volatile var phaseAt = SystemClock.elapsedRealtime(); private set
    @Volatile var pattern: Pattern? = null; private set
    /** 0..1 within the current scan. */
    @Volatile var progress = 0f; private set
    /** How clearly the colour camera sees the picture: white minus black, levels (p90). */
    @Volatile var signal = -1f; private set
    /** HOLD: when the scan starts (elapsedRealtime). */
    @Volatile var holdUntil = 0L; private set
    /** INTRO: seconds until the Kinect's depth has warmed up (0 = ready). */
    @Volatile var warmLeftS = 0; private set
    /** PLACE / HOLD: the nearest person's distance from the Kinect (m), -1 = nobody. */
    @Volatile var personM = -1f; private set
    /** The wall's distance from the Kinect (m), after the first scan. */
    @Volatile var wallM = -1f; private set
    @Volatile var result: ProjCal? = null; private set
    @Volatile var error: String? = null; private set
    @Volatile var note: String? = null; private set
    /** The outline's measured sideways bias ([AutoCalFit.outlineBias]), fraction of the width; NaN = not measured. */
    @Volatile var biasX = Double.NaN; private set
    /** Mean miss on the surfaces (m) of the final points. */
    @Volatile var errorM = -1.0; private set
    /** Picture points (x, y, 0..1, then depth from the wall 0..1) used by the fit, for the result screen. */
    @Volatile var shown: FloatArray? = null; private set
    /** The wall fingerprint taken right after the wall scan (nobody in front), "" = none ([ProjCal.wall]). */
    @Volatile var wallPrint = ""; private set
    /** Accelerometer pitch of the scans so far (deg), saved with the calibration ([ProjCal.pitch]). */
    private var scanPitch = Double.NaN
    @Volatile var wallPoints = 0; private set
    @Volatile var nearPoints = 0; private set
    @Volatile var outcome: Outcome? = null; private set
    /** The saved calibration against the wall scan (fraction of the picture, median); -1 = not checked. */
    @Volatile var checkPct = -1.0; private set
    /** PLACE gives up at this time (elapsedRealtime), for the countdown. */
    @Volatile var placeUntil = 0L; private set
    @Volatile private var cancelled = false

    val finished get() = phase == Phase.DONE || phase == Phase.FAILED
    val scanning get() = phase == Phase.SCAN_WALL || phase == Phase.SCAN_NEAR

    private val lock = Object()
    @Volatile private var drawnId = -1
    private var nextId = 0

    fun start() { thread(name = "kinect-autocal", isDaemon = true) { run() } }

    fun cancel() { cancelled = true; synchronized(lock) { lock.notifyAll() } }

    /** Last time the body layer drew any calibration screen (elapsedRealtime). */
    @Volatile var drawnAt = 0L

    /** The body layer finished drawing pattern [id]. */
    fun onDrawn(id: Int) { synchronized(lock) { if (id > drawnId) { drawnId = id; lock.notifyAll() } } }

    /** Redraw request (set by [KinectFx]). */
    @Volatile var redraw: () -> Unit = {}

    private class Stop(msg: String) : Exception(msg)

    private fun to(p: Phase) { phase = p; phaseAt = SystemClock.elapsedRealtime(); redraw() }

    private fun check() { if (cancelled) throw Stop("cancelled") }

    private fun pause(ms: Long) {
        val until = SystemClock.elapsedRealtime() + ms
        while (true) {
            check()
            val left = until - SystemClock.elapsedRealtime()
            if (left <= 0) return
            synchronized(lock) { lock.wait(minOf(left, 50)) }
        }
    }

    private fun call(method: String, path: String, timeoutMs: Int = 4000): JSONObject {
        check()
        val r = link.call(method, path, timeoutMs)
        if (!r.ok) throw Stop("Kinect: ${r.text.trim().take(160)}")
        return runCatching { JSONObject(r.text) }.getOrElse { JSONObject() }
    }

    /** Puts [p] on the wall and waits until the body layer has drawn it. */
    private fun show(p: Pattern?) {
        pattern = p
        redraw()
        if (p == null) return
        val until = SystemClock.elapsedRealtime() + 600
        synchronized(lock) {
            while (drawnId < p.id && !cancelled) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0) break
                lock.wait(left)
            }
            if (drawnId < p.id && !cancelled) throw Stop("the wall stopped showing the calibration (another app came to the front?)")
        }
        check()
    }

    private fun solid(white: Boolean) = Pattern(nextId++, -1, 0, !white)

    private fun run() {
        try {
            to(Phase.INTRO)
            val t0 = SystemClock.elapsedRealtime()
            val st = call("POST", "/cal/start", 15_000)
            if (!st.optBoolean("ok")) throw Stop(st.optString("error", "the colour camera did not start"))
            pause(INTRO_MS - (SystemClock.elapsedRealtime() - t0))
            warmUp()
            if (drawnAt < t0) throw Stop("the calibration screen isn't showing (another app is in front of the launcher?)")
            val wall = scan(Phase.SCAN_WALL, 60, low = false)
            wallPoints = wall.size
            if (wall.size < MIN_WALL) throw Stop(if (wall.isEmpty()) "the Kinect doesn't see the picture (is it pointed at the projected wall?)"
                else "the Kinect sees only a small part of the picture (${wall.size} points)")
            val zs = wall.map { it.z }.sorted()
            wallM = zs[zs.size * 3 / 4].toFloat()
            AgentLog.add("kinect auto calibration: wall ${wall.size} points, wall at %.2f m".format(wallM))
            // The wall's direction and distance from depth alone (C2): later checks compare with it.
            wallPrint = runCatching { call("GET", "/surfaces?frames=6", 10_000).optString("wall") }.getOrDefault("")

            // What to keep if the person round doesn't happen or doesn't fit: the saved calibration if
            // this scan agrees with it, else its wall-only refresh, else a partial one from the wall.
            var fallback: ProjCal? = null
            var fallbackAs = Outcome.FAILED
            val chk = old?.let { AutoCalFit.check(it, wall) }
            if (old != null && chk != null) {
                checkPct = chk.medianPct
                AgentLog.add("kinect calibration check: %.2f %% of the picture (%.1f cm), %s".format(
                    chk.medianPct * 100, chk.medianM * 100, if (chk.ok) "ok" else "off"))
                if (chk.ok) {
                    fallback = old; fallbackAs = Outcome.STILL_ALIGNED
                } else {
                    val r = AutoCalFit.refresh(old, wall, NX, NY)
                    r.cal?.let { fallback = it; fallbackAs = Outcome.REFRESHED }
                    AgentLog.add("kinect calibration refresh: " + (r.cal?.let { "ok, ${r.note}" } ?: "failed: ${r.error}"))
                }
            }
            if (fallback == null) {
                val r = AutoCalFit.partial(wall, NX, NY, old)
                r.cal?.let { fallback = it; fallbackAs = Outcome.PARTIAL }
                AgentLog.add("kinect calibration partial (wall): " + (r.cal?.let { "ok, ${r.note}" } ?: "failed: ${r.error}"))
            }

            if (wallOnly) {
                val f = fallback ?: throw Stop("the wall alone couldn't be aligned")
                finishWith(fallbackAs, f, wall)
                return
            }
            // Second distance: the person, still, about a metre in front of the wall.
            to(Phase.PLACE)
            if (!waitForPerson(PLACE_TIMEOUT_MS)) {
                val f = fallback ?: throw Stop("nobody stepped in front of the wall, and the wall alone couldn't be aligned")
                finishWith(fallbackAs, f, wall)
                if (fallbackAs == Outcome.PARTIAL) note = "$note; nobody stepped in front of the wall"
                return
            }
            try {
                near(wall, fallback ?: old, fallback, fallbackAs)
            } catch (e: Stop) {
                // The second round failed (no depth spread, the points don't agree...): keep what the
                // wall alone gave rather than nothing (2026-10-18 p1: a knocked Kinect stayed off).
                val f = fallback
                if (cancelled || f == null) throw e
                AgentLog.add("kinect auto calibration: second round failed (${e.message}), keeping the wall result")
                finishWith(fallbackAs, f, wall)
                note = "$note; the second round failed: ${e.message}"
            }
        } catch (e: Stop) {
            error = e.message
            outcome = Outcome.FAILED
            to(Phase.FAILED)
        } catch (e: Throwable) {
            error = "${e.javaClass.simpleName}: ${e.message}"
            outcome = Outcome.FAILED
            to(Phase.FAILED)
        } finally {
            pattern = null
            runCatching { link.call("POST", "/cal/stop", 3000) }
            redraw()
            done(this)
        }
    }

    /**
     * Waits (on the intro screen, with a countdown) until the depth stream has run [KinectHost.DEPTH_WARM_S]:
     * right after the Kinect's IR projector starts its depth wanders (p1 2026-10-29: the wall turned
     * 4 deg in the first two minutes), and a calibration scanned then is off once it settles.
     */
    private fun warmUp() {
        while (true) {
            val s = call("GET", "/state").optDouble("depth_s", KinectHost.DEPTH_WARM_S)
            val left = (KinectHost.DEPTH_WARM_S - s).toInt()
            if (left <= 0) { warmLeftS = 0; redraw(); return }
            if (warmLeftS == 0) AgentLog.add("kinect auto calibration: depth started ${s.toInt()} s ago, warming up ${left} s")
            warmLeftS = left
            redraw()
            call("POST", "/cal/ae?on=1") // keeps the capture alive meanwhile
            pause(1000)
        }
    }

    /**
     * Second scan (the person about a metre from the wall) and the full fit. Too few points on the
     * person, or a full fit that fails: the partial fit on everything seen ([AutoCalFit.partial]), unless
     * the saved calibration ([fallback] as [STILL_ALIGNED] / [REFRESHED], a full one) still fits the wall.
     */
    private fun near(wall: List<CalSample>, seed: ProjCal?, fallback: ProjCal?, fallbackAs: Outcome) {
        call("POST", "/cal/start", 15_000)
        val near = scan(Phase.SCAN_NEAR, 90, low = true)
        // The person is still holding: their outline now is the one the scan lit (C0, the bias check).
        val outlines = ArrayList<BodyFrame.Staples>()
        repeat(3) { outline()?.let { outlines += it }; pause(120) }
        nearPoints = near.count { it.z < wallM - 0.3 }
        AgentLog.add("kinect auto calibration: second scan ${near.size} points, $nearPoints in front of the wall")

        to(Phase.SOLVING)
        val all = wall + near
        val why: String? = if (nearPoints < AutoCalFit.MIN_NEAR) "too little of you was in the light ($nearPoints points)" else null
        val r = if (why == null) AutoCalFit.fit(all, NX, NY, seed) else null
        val full = r?.cal?.let { c ->
            val e = AutoCalFit.errorM(c, AutoCalFit.trim(c, AutoCalFit.thin(all)))
            if (e > MAX_ERROR_M) { AgentLog.add("kinect auto calibration: full fit off by %.1f cm".format(e * 100)); null } else c
        }
        if (full == null) {
            val miss = why ?: r?.error ?: "the points don't agree well enough"
            // the person's points, to replay a failed round on the host
            AgentLog.add("kinect auto calibration near samples: " + near.filter { it.z < wallM - 0.3 }.joinToString(";") {
                String.format(java.util.Locale.US, "%.3f,%.3f,%.3f,%.3f,%.3f", it.nx, it.ny, it.x, it.y, it.z)
            })
            if (fallback != null && fallbackAs != Outcome.PARTIAL && !fallback.partial) throw Stop(miss)
            val p = AutoCalFit.partial(all, NX, NY, old)
            AgentLog.add("kinect auto calibration partial (wall + $nearPoints near): " + (p.cal?.let { "ok, ${p.note}" } ?: "failed: ${p.error}"))
            val pc = p.cal ?: throw Stop(miss)
            finishWith(Outcome.PARTIAL, pc, all)
            note = "$note; $miss"
            return
        }
        val c = full
        val used = AutoCalFit.trim(c, AutoCalFit.thin(all))
        errorM = AutoCalFit.errorM(c, used)
        note = r?.note
        shown = FloatArray(used.size * 3).also { a ->
            for ((i, p) in used.withIndex()) {
                val q = c.toPicture(p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
                a[3 * i] = q?.get(0) ?: p.nx.toFloat(); a[3 * i + 1] = q?.get(1) ?: p.ny.toFloat()
                a[3 * i + 2] = ((wallM - p.z) / 1.5).toFloat().coerceIn(0f, 1f)
            }
        }
        val bias = outlineBias(c, near, outlines)
        biasX = bias?.dx ?: Double.NaN
        result = c.copy(pitch = scanPitch,
            ox = bias?.dx?.takeIf { kotlin.math.abs(it) <= MAX_BIAS } ?: 0.0, ow = bias?.dw ?: 0.0, wall = wallPrint)
        outcome = Outcome.ALIGNED
        AgentLog.add("kinect auto calibration samples: " + used.take(400).joinToString(";") {
            String.format(java.util.Locale.US, "%.3f,%.3f,%.3f,%.3f,%.3f", it.nx, it.ny, it.x, it.y, it.z)
        })
        to(Phase.DONE)
    }

    /**
     * The drawn outline against the light on the person ([AutoCalFit.outlineBias]), median over the
     * [outlines] taken right after the scan; also logs the near points' signed miss under [c] (a fit
     * leaning to one side shows here). Null = not measurable (no outline, too few rows).
     */
    private fun outlineBias(c: ProjCal, near: List<CalSample>, outlines: List<BodyFrame.Staples>): AutoCalFit.OutlineBias? {
        val front = near.filter { it.z < wallM - 0.3 }
        if (front.isEmpty()) return null
        val mz = front.map { it.z }.sorted()[front.size / 2]
        val body = front.filter { kotlin.math.abs(it.z - mz) < 0.5 }
        var sx = 0.0; var sy = 0.0; var k = 0
        for (p in body) {
            val q = c.toPicture(p.x.toFloat(), p.y.toFloat(), p.z.toFloat()) ?: continue
            sx += q[0] - p.nx; sy += q[1] - p.ny; k++
        }
        val pitch = c.levelPitch(scanPitch.toFloat())
        val got = outlines.mapNotNull { st ->
            val n0 = st.outlineU.size
            val xs = FloatArray(n0); val ys = FloatArray(n0); var n = 0
            for (j in 0 until n0) {
                val mm = st.outlineMm[j]
                if (mm <= 0) continue
                val m = KinectCam.metres(st.outlineU[j] / 640f, st.outlineV[j] / 480f, mm / 1000f, pitch)
                val q = c.toPicture(m[0], m[1], m[2]) ?: continue
                xs[n] = q[0]; ys[n] = q[1]; n++
            }
            AutoCalFit.outlineBias(body, NX, NY, xs, ys, n)
        }
        val b = got.sortedBy { it.dx }.getOrNull(got.size / 2)
        AgentLog.add("kinect auto calibration: person %d points, signed miss x %+.2f %% y %+.2f %%; outline bias ".format(
            k, if (k > 0) sx / k * 100 else 0.0, if (k > 0) sy / k * 100 else 0.0) +
            (b?.let { "x %+.2f %% (wider %+.2f %% each side, %d rows, %d outlines)".format(it.dx * 100, it.dw * 100, it.rows, got.size) }
                ?: "not measured (${outlines.size} outlines)"))
        return b
    }

    /**
     * Ends without the second scan: [c] is the calibration to keep ([Outcome.STILL_ALIGNED] = [old],
     * nothing saved; [Outcome.REFRESHED] = the wall-only refresh, saved). The wall points show.
     */
    private fun finishWith(o: Outcome, c: ProjCal, wall: List<CalSample>) {
        outcome = o
        if (o == Outcome.REFRESHED || o == Outcome.PARTIAL) result = c.copy(pitch = scanPitch, wall = wallPrint.ifEmpty { c.wall })
        // an older calibration confirmed by this scan: pin it to the pitch it was just confirmed at, and
        // to the wall as it is now (the reference for the next checks)
        if (o == Outcome.STILL_ALIGNED && ((c.pitch.isNaN() && scanPitch.isFinite()) || wallPrint.isNotEmpty()))
            result = c.copy(pitch = if (c.pitch.isNaN()) scanPitch else c.pitch, wall = wallPrint.ifEmpty { c.wall })
        note = when (o) {
            Outcome.REFRESHED -> "refreshed from the wall (check was %.1f %% off)".format(checkPct * 100)
            Outcome.STILL_ALIGNED -> "check %.1f %%".format(checkPct * 100)
            Outcome.PARTIAL -> "partial (${c.n} points)"
            else -> note
        }
        val used = AutoCalFit.trim(c, AutoCalFit.thin(wall))
        errorM = AutoCalFit.errorM(c, used)
        shown = FloatArray(used.size * 3).also { a ->
            for ((i, p) in used.withIndex()) {
                val q = c.toPicture(p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
                a[3 * i] = q?.get(0) ?: p.nx.toFloat(); a[3 * i + 1] = q?.get(1) ?: p.ny.toFloat()
                a[3 * i + 2] = ((wallM - p.z) / 1.5).toFloat().coerceIn(0f, 1f)
            }
        }
        to(Phase.DONE)
    }

    /**
     * PLACE until someone stands 0.6 m or more in front of the wall for [STILL_MS], then HOLD; false
     * when nobody did within [timeoutMs] (someone already on the way gets the hold to finish).
     */
    private fun waitForPerson(timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        placeUntil = deadline
        var since = -1L
        var last = -1f
        while (true) {
            check()
            val now = SystemClock.elapsedRealtime()
            if (now > deadline && phase != Phase.HOLD) return false
            call("POST", "/cal/ae?on=1") // keeps the capture alive; the camera adapts meanwhile
            val d = people().filter { it > 0.8f && it < wallM - 0.6f }.minOrNull() ?: -1f
            personM = d
            if (d < 0f || (last > 0f && kotlin.math.abs(d - last) > 0.15f)) {
                since = -1
                if (phase != Phase.PLACE) to(Phase.PLACE)
            } else if (since < 0) {
                since = now
            }
            last = d
            if (since >= 0 && now - since >= STILL_MS) {
                if (phase != Phase.HOLD) { holdUntil = now + HOLD_MS; to(Phase.HOLD) }
                if (now >= holdUntil) return true
            }
            redraw()
            pause(100)
        }
    }

    /** One structured-light scan; the Kinect-metre points it found. */
    private fun scan(p: Phase, maxMoveMm: Int, low: Boolean): List<CalSample> {
        progress = 0f
        to(p)
        // White first: the camera's auto exposure settles on the lit picture, then it is locked so
        // every pattern and its inverse are seen with the same exposure.
        show(solid(true))
        pause(AE_SETTLE_MS)
        call("POST", "/cal/ae?on=0")
        pause(150)
        call("POST", "/cal/depth?on=1")
        val total = 1 + BX + BY
        var done = 0
        val ref = pair(solid(true), solid(false), -1, 0, REF_FRAMES)
        signal = ref
        done++; progress = done.toFloat() / total
        if (ref < MIN_SIGNAL) throw Stop("the camera barely sees the picture (signal %.0f); dim the room a little or close the curtains".format(ref))
        // the person round looks harder: dark clothes reflect a tenth of what the wall does
        val frames = maxOf(if (low) 5 else 0, when { ref < 12 -> 6; ref < 25 -> 4; else -> 3 })
        val cons = ArrayList<String>()
        for (axis in 0..1) for (b in (if (axis == 0) BX else BY) - 1 downTo 0) {
            val c = pair(Pattern(nextId++, axis, b, false), Pattern(nextId++, axis, b, true), axis, b, frames)
            cons += "%.0f".format(c)
            done++; progress = done.toFloat() / total
            redraw()
        }
        call("POST", "/cal/depth?on=0")
        show(solid(false))
        val minCon = maxOf(3f, ref * 0.25f)
        val (got, pd) = cells(p, "min_con=$minCon&min_px=6&max_move=$maxMoveMm", ref, frames, cons)
        // the calibration remembers the pitch its points were levelled with (mean of the scans)
        scanPitch = if (scanPitch.isNaN()) pd else (scanPitch + pd) / 2
        if (!low) { call("POST", "/cal/ae?on=1"); return got }
        // The same capture read again with a low contrast bar, fewer pixels a cell and more sway
        // allowed (KC3, owner 2026-12-09: "allow people to wear dark color cloaths and even allow kids"):
        // the person's cells it adds are checked by their neighbours and the fit like any others.
        val lowCon = maxOf(LOW_MIN_CON, ref * LOW_CON_SHARE)
        val (more, _) = cells(p, "min_con=$lowCon&min_px=3&max_move=${maxMoveMm + 60}", ref, frames, null)
        call("POST", "/cal/ae?on=1")
        val have = got.filter { it.z < wallM - 0.3 }.mapTo(HashSet()) { key(it) }
        val extra = more.filter { it.z < wallM - 0.3 && key(it) !in have }
        AgentLog.add("kinect auto calibration ${p.name.lowercase()}: ${have.size} cells on the person, +${extra.size} at contrast >= %.1f".format(lowCon))
        return got + extra
    }

    private fun key(p: CalSample) = Math.round(p.ny * NY - 0.5) * NX + Math.round(p.nx * NX - 0.5)

    /** The cells of the capture for query [args]; the samples and the pitch they were levelled with. */
    private fun cells(p: Phase, args: String, ref: Float, frames: Int, cons: List<String>?): Pair<List<CalSample>, Double> {
        val cells = call("GET", "/cal/cells?nx=$NX&ny=$NY&$args", 8000)
        val n = cells.optInt("n")
        val f = cells.optInt("fields", 6)
        val arr = cells.optJSONArray("cells")
        val a = FloatArray(maxOf(n, 0) * f) { arr?.optDouble(it, 0.0)?.toFloat() ?: 0f }
        if (cons != null) AgentLog.add("kinect auto calibration ${p.name.lowercase()}: signal %.0f, frames $frames, pair contrast [%s], %d cells, stats %s, depth frames %d"
            .format(ref, cons.joinToString(" "), n, cells.optJSONArray("stats")?.toString() ?: "-", cells.optInt("depth_frames")))
        val pd = cells.optDouble("pitch_deg", 0.0)
        return AutoCalFit.samples(a, n, f, pd.toFloat()) to pd
    }

    /** Pattern [a] then its inverse [b] into slots 0 / 1, then the bit; the pair's contrast. */
    private fun pair(a: Pattern, b: Pattern, axis: Int, bit: Int, frames: Int): Float {
        for ((slot, p) in listOf(0 to a, 1 to b)) {
            show(p)
            pause(SETTLE_MS)
            val got = call("POST", "/cal/grab?slot=$slot&frames=$frames&skip=$SKIP&timeout_ms=2000").optInt("got")
            if (got < frames) throw Stop("the colour camera stopped sending frames")
        }
        return call("POST", "/cal/bit?axis=$axis&bit=$bit").optDouble("contrast", 0.0).toFloat()
    }

    fun json(): Map<String, Any?> = mapOf(
        "mode" to if (wallOnly) "wall" else "auto",
        "partial" to (result?.partial == true),
        "outcome" to outcome?.name?.lowercase(),
        "check_pct" to (if (checkPct < 0) null else Math.round(checkPct * 1000) / 10.0),
        "place_left_s" to (if (phase == Phase.PLACE) ((placeUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 999) / 1000 else null),
        "phase" to phase.name.lowercase(),
        "progress" to Math.round(progress * 100) / 100.0,
        "signal" to (if (signal < 0) null else Math.round(signal * 10) / 10.0),
        "wall_m" to (if (wallM < 0) null else Math.round(wallM * 100) / 100.0),
        "person_m" to (if (personM < 0) null else Math.round(personM * 100) / 100.0),
        "wall_points" to wallPoints, "near_points" to nearPoints,
        "error_cm" to (if (errorM < 0) null else Math.round(errorM * 1000) / 10.0),
        "outline_bias_pct" to (if (biasX.isNaN()) null else Math.round(biasX * 1000) / 10.0),
        "error" to error, "note" to note,
    )

    companion object {
        /** Projector grid: 64 x 32 cells (6 + 5 Gray-code bits). */
        const val NX = 64
        const val NY = 32
        const val BX = 6
        const val BY = 5
        const val INTRO_MS = 3500L
        const val AE_SETTLE_MS = 900L
        /** After a pattern is drawn: the projector shows it a frame or two later. */
        const val SETTLE_MS = 40L
        /** Colour frames skipped after that (exposure that began before the pattern was up). */
        const val SKIP = 3
        const val REF_FRAMES = 4
        /** White minus black below this (levels) = the camera can't see the picture well enough. */
        const val MIN_SIGNAL = 5f
        const val STILL_MS = 800L
        const val HOLD_MS = 3000L
        const val PLACE_TIMEOUT_MS = 90_000L
        const val MAX_ERROR_M = 0.05
        /** Fewest wall points that still give a (partial) calibration. */
        const val MIN_WALL = 40
        /** The person round's second look: cells this bright against their inverse (levels), at least. */
        const val LOW_MIN_CON = 2f
        /** ... or this share of the white-minus-black signal, whichever is higher. */
        const val LOW_CON_SHARE = 0.06f
        /** A measured outline bias beyond this (fraction of the width) is a measuring error, not kept. */
        const val MAX_BIAS = 0.05
    }
}
