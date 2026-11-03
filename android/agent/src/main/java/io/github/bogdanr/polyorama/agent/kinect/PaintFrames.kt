package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json

/**
 * Light painting's frame timing, so a slow wall shows up in numbers (owner 2026-11-03: "a
 * significant performance problem with painting, at least when it starts"): the gap between drawn
 * frames, the time a frame takes, the Kinect's frame gap and how old its newest frame is when it is
 * drawn. The last [N] of each; `GET /api/games/paint` -> `perf`. A gap over [SLOW_MS] is logged
 * (at most every [LOG_EVERY_MS]) with what the frame was doing, to line it up with other events.
 */
class PaintFrames {
    private val gap = LongArray(N)
    private val work = LongArray(N)
    private val age = LongArray(N)
    private val cam = LongArray(N)
    private var n = 0; private var na = 0; private var nc = 0
    private var lastStart = 0L
    private var lastCam = 0L
    private var openedAt = 0L
    private var loggedAt = 0L
    @Volatile var slow = 0
        private set

    @Synchronized fun reset() {
        n = 0; na = 0; nc = 0; lastStart = 0L; lastCam = 0L; slow = 0
        openedAt = SystemClock.elapsedRealtime()
    }

    /** One drawn frame: began at [startMs], took [workMs] (elapsedRealtime ms). GL thread. */
    @Synchronized fun frame(startMs: Long, workMs: Long) {
        if (lastStart != 0L) {
            val g = startMs - lastStart
            gap[n % N] = g; work[n % N] = workMs; n++
            if (g > SLOW_MS) {
                slow++
                if (startMs - loggedAt > LOG_EVERY_MS) {
                    loggedAt = startMs
                    AgentLog.add("paint: frame gap $g ms (${startMs - openedAt} ms after opening; frame work $workMs ms, camera frame age ${if (na > 0) age[(na - 1) % N] else -1} ms)")
                }
            }
        }
        lastStart = startMs
    }

    /** The body snapshot drawn this frame came from the camera frame at [frameMs]. */
    @Synchronized fun feed(frameMs: Long, now: Long) {
        age[na % N] = now - frameMs; na++
        if (frameMs != lastCam) { if (lastCam != 0L) { cam[nc % N] = frameMs - lastCam; nc++ }; lastCam = frameMs }
    }

    @Synchronized fun json(): Any {
        fun stats(a: LongArray, k: Int): Any? {
            val m = minOf(k, N)
            if (m == 0) return null
            val v = a.copyOf(m).also { it.sort() }
            return Json.obj("p50" to v[m / 2], "p95" to v[(m * 95 / 100).coerceAtMost(m - 1)], "max" to v[m - 1], "n" to m)
        }
        return Json.obj("frame_gap_ms" to stats(gap, n), "frame_work_ms" to stats(work, n),
            "camera_gap_ms" to stats(cam, nc), "camera_age_ms" to stats(age, na), "slow_frames" to slow)
    }

    companion object {
        const val N = 600
        const val SLOW_MS = 100L
        const val LOG_EVERY_MS = 2000L
    }
}
