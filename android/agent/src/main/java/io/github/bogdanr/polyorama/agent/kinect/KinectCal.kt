package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import android.util.Log
import io.github.bogdanr.polyorama.kinect.KinectNative as N
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `:kinect` process half of the automatic projector calibration (structured light, native capture
 * in `kcal.c`). The main process ([AutoCal]) draws the stripes and drives the capture over the local
 * socket (`/cal/...` routes of [KinectService]); this keeps the colour + depth streams on while a
 * capture runs and turns its calls into native ones. Colour frames never leave the process.
 */
object KinectCal {
    private const val TAG = "polyorama-kinect"
    /** The streams stay on this long after the last `/cal/...` call (a crashed main process lets go). */
    private const val LEASE_MS = 20_000L

    @Volatile var until = 0L; private set
    val active get() = SystemClock.elapsedRealtime() < until

    private fun keep() { until = SystemClock.elapsedRealtime() + LEASE_MS; KinectHost.poke() }

    /** Starts (or restarts, clearing everything) a capture; waits for colour + depth frames. */
    fun start(): JSONObject {
        keep()
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var n = N.nativeNumbers()
        while (SystemClock.elapsedRealtime() < deadline) {
            n = N.nativeNumbers()
            // colour + depth streaming, both with fresh frames
            if (n[2] == 1.0 && n[6] == 1.0 && n[8] > 5 && n[9] in 0.0..300.0 && n[5] in 0.0..300.0) break
            keep()
            Thread.sleep(100)
        }
        val ok = n[2] == 1.0 && n[6] == 1.0 && n[8] > 5
        val r = if (ok) N.nativeCalStart() else -3
        Log.i(TAG, "calibration capture start: $r (video fps ${n[8]}, depth fps ${n[4]})")
        return JSONObject().apply {
            put("ok", r == 0)
            put("code", r)
            if (r != 0) put("error", when (r) {
                -1 -> "out of memory"
                -2 -> "this Kinect has no factory colour registration"
                else -> "the Kinect colour camera did not start (${KinectHost.state().optString("status")})"
            })
            put("video_fps", Math.round(n[8] * 10) / 10.0)
        }
    }

    fun stop() {
        N.nativeCalAutoExposure(true)
        N.nativeCalStop()
        until = 0
        KinectHost.poke()
        Log.i(TAG, "calibration capture stopped")
    }

    fun autoExposure(on: Boolean): Int { keep(); return N.nativeCalAutoExposure(on) }

    fun depth(on: Boolean): Int { keep(); N.nativeCalDepth(on); return N.nativeCalDepthFrames() }

    /** Adds the next [frames] colour frames (after [skip]) to [slot]; blocks until done or [timeoutMs]. */
    fun grab(slot: Int, frames: Int, skip: Int, timeoutMs: Long): Int {
        keep()
        N.nativeCalArm(slot, frames, skip)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var got = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            got = N.nativeCalGot(slot)
            if (got >= frames) break
            Thread.sleep(5)
        }
        return got
    }

    fun bit(axis: Int, bit: Int): Float { keep(); return N.nativeCalBit(axis, bit) }

    /** Correspondences of an [nx] x [ny] grid: flat [px, py, u, v, d, n] records + stats + pitch. */
    fun cells(nx: Int, ny: Int, minCon: Float, minPx: Int, maxMoveMm: Int): JSONObject {
        keep()
        val out = FloatArray(nx * ny * N.CAL_FIELDS)
        val st = IntArray(4)
        val n = N.nativeCalCells(nx, ny, minCon, minPx, maxMoveMm, out, st)
        return JSONObject().apply {
            put("n", n)
            put("fields", N.CAL_FIELDS)
            put("depth_frames", N.nativeCalDepthFrames())
            put("pitch_deg", KinectHost.pitchDeg())
            put("stats", JSONArray(st.toList()))
            val a = JSONArray()
            for (i in 0 until maxOf(n, 0) * N.CAL_FIELDS) a.put(Math.round(out[i] * 100000.0) / 100000.0)
            put("cells", a)
        }
    }

    /**
     * Quick check: bright spots of slot 0 minus slot 1 (the projected dots), each with its depth:
     * flat [x, y (colour cells), peak, area, u, v, d m, depth px] records (u, v, d = 0: no depth).
     */
    fun spots(minCon: Float, minPx: Int, maxPx: Int, radius: Float, maxMoveMm: Int): JSONObject {
        keep()
        val sp = FloatArray(64 * N.CAL_SPOT_FIELDS)
        val n = N.nativeCalSpots(minCon, minPx, maxPx, sp).coerceAtLeast(0)
        val dep = FloatArray(maxOf(n, 1) * 4)
        val withDepth = if (n > 0) N.nativeCalSpotDepth(sp, n, radius, maxMoveMm, dep) else 0
        return JSONObject().apply {
            put("n", n)
            put("with_depth", withDepth)
            put("pitch_deg", KinectHost.pitchDeg())
            put("pitch_samples", KinectHost.pitchSamples())
            val a = JSONArray()
            for (k in 0 until n) {
                for (j in 0 until N.CAL_SPOT_FIELDS) a.put(Math.round(sp[k * N.CAL_SPOT_FIELDS + j] * 10000.0) / 10000.0)
                for (j in 0 until 4) a.put(Math.round(dep[k * 4 + j] * 100000.0) / 100000.0)
            }
            put("spots", a)
        }
    }
}
