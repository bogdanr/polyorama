package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One Euro filter (Casiez et al. 2012): smooths hard when the signal is still, almost not at all
 * when it moves fast. The display side of body tracking v2 (2.3); events never use it.
 */
class OneEuro(
    /** Hz: cutoff when still (lower = steadier, more lag at rest). */
    var minCutoff: Float = 1.2f,
    /** Cutoff growth per unit/s of speed (higher = less lag when moving). */
    var beta: Float = 1.5f,
    /** Hz: cutoff of the derivative estimate. */
    var dCutoff: Float = 1.0f,
) {
    private var have = false
    private var x = 0f
    private var dx = 0f

    val value get() = x

    fun reset() { have = false }

    /** Filters [v] [dt] s after the previous sample; [deriv] = a better derivative if the caller has one. */
    fun filter(v: Float, dt: Float, deriv: Float = Float.NaN): Float {
        if (!have || dt <= 0f) { have = true; x = v; dx = 0f; return x }
        val raw = if (deriv.isNaN()) (v - x) / dt else deriv
        dx += alpha(dCutoff, dt) * (raw - dx)
        val cut = minCutoff + beta * abs(dx)
        x += alpha(cut, dt) * (v - x)
        return x
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }
}

/** Seen by the camera this frame, held through a short gap, or gone (out of view / never seen). */
enum class Visibility(val id: String) { SEEN("seen"), HIDDEN("hidden"), OUT("out") }

/**
 * One tracked body point in room metres (body tracking v2, the six points): raw position, raw and
 * smoothed velocity vectors, smoothed position and a prediction.
 *
 * - **Raw velocity**: least-squares slope over the last [SLOPE_N] raw samples (at 3 m the depth steps
 *   are 2–3 cm, one difference is too noisy). Events use it.
 * - **Smoothed** position and velocity: One Euro, for drawing and prediction.
 * - **Prediction**: smoothed position + smoothed velocity x lead, with the lead and the displacement
 *   clamped, so a sudden stop never throws the effect far past the hand. Drawing only, never rules.
 *
 * No garbage per update: every array is preallocated.
 */
class PointTrack {
    /** Raw room position of the newest sample (valid when [visibility] is SEEN, held when HIDDEN). */
    val pos = FloatArray(3)
    /** Raw velocity, m/s (room axes). */
    val vel = FloatArray(3)
    /** One Euro position. */
    val smooth = FloatArray(3)
    /** One Euro velocity, m/s. */
    val smoothVel = FloatArray(3)
    var visibility = Visibility.OUT
        private set
    /** Time of the newest raw sample, ms (CLOCK_BOOTTIME). */
    var tMs = 0L
        private set
    /** Image position of the newest sample, 0..1 (for drawing without a calibration). */
    var u = 0f
        private set
    var v = 0f
        private set
    var conf = 0f
        private set

    private val ht = LongArray(SLOPE_N)
    private val hp = Array(SLOPE_N) { FloatArray(3) }
    private var hn = 0
    private var hi = 0
    private val fp = Array(3) { OneEuro(POS_MIN_CUTOFF, POS_BETA) }
    private val fv = Array(3) { OneEuro(VEL_MIN_CUTOFF, VEL_BETA) }
    private var lastSeenMs = 0L
    private val sp = DoubleArray(3)
    private val stp = DoubleArray(3)
    /**
     * Prediction brake 0..1: drops at once when the raw velocity falls behind the smoothed one
     * (a stop), recovers over a few frames. The smoothed velocity needs ~100 ms to fall, which threw
     * the drawn point past a walker who stopped (p1, 150 ms lead: "jumpy when I stop").
     */
    var brake = 1f
        private set

    val speed get() = sqrt(vel[0] * vel[0] + vel[1] * vel[1] + vel[2] * vel[2])
    val seen get() = visibility == Visibility.SEEN
    val known get() = visibility != Visibility.OUT

    fun reset() {
        hn = 0; hi = 0
        visibility = Visibility.OUT
        for (f in fp) f.reset()
        for (f in fv) f.reset()
        vel.fill(0f); smoothVel.fill(0f)
        brake = 1f
    }

    /** A raw sample at [t] ms in room metres. */
    fun update(t: Long, x: Float, y: Float, z: Float, u: Float, v: Float, conf: Float) {
        if (hn > 0 && t <= ht[(hi - 1 + SLOPE_N) % SLOPE_N]) return
        if (visibility == Visibility.OUT || hn > 0 && t - lastSeenMs > GAP_RESET_MS) { reset() }
        val dt = if (hn > 0) (t - ht[(hi - 1 + SLOPE_N) % SLOPE_N]) / 1000f else 0f
        ht[hi] = t
        hp[hi][0] = x; hp[hi][1] = y; hp[hi][2] = z
        hi = (hi + 1) % SLOPE_N
        if (hn < SLOPE_N) hn++
        pos[0] = x; pos[1] = y; pos[2] = z
        this.u = u; this.v = v; this.conf = conf
        slope()
        for (k in 0..2) {
            smoothVel[k] = fv[k].filter(vel[k], dt)
            smooth[k] = fp[k].filter(pos[k], dt, vel[k])
        }
        val s2 = smoothVel[0] * smoothVel[0] + smoothVel[1] * smoothVel[1] + smoothVel[2] * smoothVel[2]
        val target = if (s2 < BRAKE_MIN_SPEED * BRAKE_MIN_SPEED) 1f else {
            val along = (vel[0] * smoothVel[0] + vel[1] * smoothVel[1] + vel[2] * smoothVel[2]) / s2
            ((along - BRAKE_FROM) / (BRAKE_FULL - BRAKE_FROM)).coerceIn(0f, 1f)
        }
        brake = if (target < brake) target else brake + BRAKE_RECOVER * (target - brake)
        tMs = t
        lastSeenMs = t
        visibility = Visibility.SEEN
    }

    /** No sample this frame at [t] ms; [outOfView]: the point left the picture (not just hidden). */
    fun miss(t: Long, outOfView: Boolean) {
        if (visibility == Visibility.OUT) return
        visibility = if (outOfView || t - lastSeenMs > HOLD_MS) Visibility.OUT else Visibility.HIDDEN
        if (visibility == Visibility.OUT) { vel.fill(0f); smoothVel.fill(0f) }
    }

    /**
     * Predicted room position [leadMs] after the newest sample (the feed + display latency), into
     * [out]. Hidden points coast on their velocity, clamped the same way.
     */
    fun predict(leadMs: Float, out: FloatArray = FloatArray(3)): FloatArray {
        val lead = leadMs.coerceIn(0f, MAX_LEAD_MS) / 1000f * brake
        var dx = smoothVel[0] * lead; var dy = smoothVel[1] * lead; var dz = smoothVel[2] * lead
        val d = sqrt(dx * dx + dy * dy + dz * dz)
        if (d > MAX_LEAD_M) { val k = MAX_LEAD_M / d; dx *= k; dy *= k; dz *= k }
        out[0] = smooth[0] + dx; out[1] = smooth[1] + dy; out[2] = smooth[2] + dz
        return out
    }

    /** Predicted position at absolute time [atMs] (CLOCK_BOOTTIME), e.g. when the light reaches the wall. */
    fun predictAt(atMs: Long, out: FloatArray = FloatArray(3)) = predict((atMs - tMs).toFloat(), out)

    /** Least-squares slope of the stored samples; 2 samples = plain difference, 1 = zero. */
    private fun slope() {
        if (hn < 2) { vel.fill(0f); return }
        val t0 = ht[(hi - 1 + SLOPE_N) % SLOPE_N]
        var st = 0.0; var stt = 0.0
        sp.fill(0.0); stp.fill(0.0)
        for (j in 0 until hn) {
            val i = (hi - 1 - j + SLOPE_N * 2) % SLOPE_N
            val tt = (ht[i] - t0) / 1000.0
            st += tt; stt += tt * tt
            for (k in 0..2) { val q = hp[i][k].toDouble(); sp[k] = sp[k] + q; stp[k] = stp[k] + tt * q }
        }
        val den = hn * stt - st * st
        if (den <= 1e-9) { vel.fill(0f); return }
        for (k in 0..2) vel[k] = ((hn * stp[k] - st * sp[k]) / den).toFloat()
    }

    companion object {
        /** Samples in the velocity slope (3 at 30 Hz = 67 ms of history). */
        const val SLOPE_N = 3
        /** A hidden point is held this long before it counts as gone. */
        const val HOLD_MS = 150L
        /** A gap longer than this restarts the filters (no velocity across the gap). */
        const val GAP_RESET_MS = 250L
        /** Prediction never looks further ahead than this... */
        const val MAX_LEAD_MS = 300f
        /** ...nor moves the point further than this (a walker at 1.5 m/s x 200 ms = 0.30 m). */
        const val MAX_LEAD_M = 0.35f
        /** Brake: raw speed along the smoothed velocity, as a share of it: <= FROM = no lead, >= FULL = full lead. */
        const val BRAKE_FROM = 0.25f
        const val BRAKE_FULL = 0.7f
        /** Below this smoothed speed, m/s, the brake is off (the lead is tiny anyway). */
        const val BRAKE_MIN_SPEED = 0.15f
        /** Share of the gap the brake recovers per frame (~4 frames to full again). */
        const val BRAKE_RECOVER = 0.35f
        const val POS_MIN_CUTOFF = 1.2f
        /** High: at 1 m/s the cutoff opens to ~11 Hz (lag ~1.4 cm); at rest the derivative is filtered, so it stays steady. */
        const val POS_BETA = 10f
        const val VEL_MIN_CUTOFF = 2.5f
        const val VEL_BETA = 0.3f
    }
}
