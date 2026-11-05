package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.ProjectorKeystone
import io.github.bogdanr.polyorama.agent.kinect.AutoCal
import io.github.bogdanr.polyorama.core.camkey.Combined
import io.github.bogdanr.polyorama.core.camkey.Measure
import io.github.bogdanr.polyorama.core.camkey.Patterns
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/**
 * Kinect-assisted capture (plan camera-keystone-focus CK8): black, then a sparse dot grid with the
 * big-dot L; the Kinect's colour camera and the projector's camera grab the same two patterns.
 * Each dot gets its panel point, its projector-camera point and its place on the wall in metres
 * (Kinect depth, levelled with the Kinect's accelerometer: up = the accel vector in the depth
 * camera's axes, x right, y up, z forward; the sign checked against the floor plane on p1,
 * 2026-11-05). No person needed. Raw data only: the keystone solve is tried on the host first.
 */
object KinectRun {
    /** The last capture: each dot's panel point, wall metres and projector-camera point (null = not seen), the lit frame. */
    class Capture(val w: Int, val h: Int, val white: ProjectorCamera.Frame?, val cw: Int, val ch: Int,
        val dots: List<Triple<Pair<Double, Double>, DoubleArray, Pair<Double, Double>?>>)
    @Volatile var last: Capture? = null; private set

    private fun call(svc: AgentService, method: String, path: String, timeoutMs: Int = 4000): JSONObject {
        val r = svc.kinect.call(method, path, timeoutMs)
        if (!r.ok) throw IllegalStateException("Kinect $path: ${r.text.trim().take(160)}")
        return runCatching { JSONObject(r.text) }.getOrElse { JSONObject() }
    }

    @Synchronized
    fun run(svc: AgentService, exposure: Int?): Json.Obj {
        if (!svc.kinect.present) return Json.obj("error" to "no Kinect connected")
        exposure?.let { ProjectorCamera.exposure(it)?.let { e -> return Json.obj("error" to e) } }
        val (w, h) = PatternOverlay.panel(svc)
        val pat = Combined(w, h, cols = 8, rows = 5, r = 26.0, rFid = 40.0, patches = false, margin = 90.0)
        val dark = PatternOverlay.bitmap(Patterns.solid(w, h, 0), w, h)
        val dots = PatternOverlay.bitmap(pat.draw(), w, h)
        val white = PatternOverlay.bitmap(Patterns.solid(w, h, 255), w, h)
        val t0 = System.currentTimeMillis()
        val camFrames = mutableListOf<ProjectorCamera.Frame>()
        val spots: JSONObject
        try {
            val st = call(svc, "POST", "/cal/start", 15_000)
            if (!st.optBoolean("ok")) return Json.obj("error" to st.optString("error", "the Kinect colour camera did not start"))
            Thread.sleep(1200) // its exposure settles on the normal picture, then stays put
            call(svc, "POST", "/cal/ae?on=0"); Thread.sleep(150)
            call(svc, "POST", "/cal/depth?on=1")
            for ((slot, b) in listOf(1 to dark, 0 to dots)) {
                PatternOverlay.show(svc, b) ?: return Json.obj("error" to "overlay not allowed")
                ProjectorCamera.flush()
                camFrames += ProjectorCamera.grabSettled().getOrElse { return Json.obj("error" to it.message) }
                Thread.sleep(AutoCal.SETTLE_MS)
                val got = call(svc, "POST", "/cal/grab?slot=$slot&frames=4&skip=${AutoCal.SKIP}&timeout_ms=3000").optInt("got")
                if (got < 4) return Json.obj("error" to "the Kinect colour camera stopped sending frames")
            }
            PatternOverlay.show(svc, white) ?: return Json.obj("error" to "overlay not allowed")
            ProjectorCamera.flush()
            camFrames += ProjectorCamera.grabSettled().getOrElse { return Json.obj("error" to it.message) }
            PatternOverlay.hide()
            var s = call(svc, "GET", "/cal/spots?min_con=6&min_px=8&max_px=3000&radius=3&max_move=80", 8000)
            val until = System.currentTimeMillis() + 8000
            while (s.optInt("pitch_samples") < 10 && System.currentTimeMillis() < until) { Thread.sleep(500); s = call(svc, "GET", "/cal/spots?min_con=6&min_px=8&max_px=3000&radius=3&max_move=80", 8000) }
            spots = s
            call(svc, "POST", "/cal/depth?on=0")
        } catch (e: Exception) {
            return Json.obj("error" to e.message)
        } finally {
            PatternOverlay.hide()
            runCatching { svc.kinect.call("POST", "/cal/stop", 3000) }
        }
        val accel = runCatching { JSONObject(svc.kinect.call("GET", "/state").text).optJSONObject("mount")?.optJSONArray("accel") }.getOrNull()
            ?: runCatching { JSONObject(Json.write(svc.kinect.summary())).optJSONObject("mount")?.optJSONArray("accel") }.getOrNull()

        // Kinect spots → dots → named by the L.
        val n = spots.optInt("n"); val a = spots.optJSONArray("spots")
        fun v(k: Int, j: Int) = a?.optDouble(k * 8 + j, 0.0) ?: 0.0
        val kd = (0 until n).map { Measure.Dot(v(it, 0), v(it, 1), v(it, 3).toInt()) }
        val m = Measure(pat)
        val kNamed = runCatching { m.grid(kd) }.getOrNull().orEmpty()
        val byPos = (0 until n).associateBy { Pair(v(it, 0), v(it, 1)) }
        // Projector camera.
        val cam = m.run(camFrames[1].luma, camFrames[0].luma, camFrames[1].w, camFrames[1].h)

        val ax = accel?.let { doubleArrayOf(it.optDouble(0), it.optDouble(1), it.optDouble(2)) }
        val rows = mutableListOf<Json.Obj>()
        for (j in 0 until pat.rows) for (i in 0 until pat.cols) {
            val g = Pair(i, j)
            val ks = kNamed[g]?.let { byPos[it] }
            val wall = ks?.takeIf { v(it, 6) > 0 }?.let { k -> level(v(k, 4), v(k, 5), v(k, 6), ax) }
            rows += Json.obj("i" to i, "j" to j, "panel" to pat.dot(i, j).toList(),
                "kinect_px" to kNamed[g]?.toList(), "kinect_uvd" to ks?.let { listOf(v(it, 4), v(it, 5), v(it, 6)) },
                "wall_m" to wall?.toList(), "camera_px" to cam.matched[g]?.toList())
        }
        val out = Json.obj("panel_size" to listOf(w, h), "keystone" to ProjectorKeystone.current().toList(),
            "keystone_quad" to ProjectorKeystone.quad(ProjectorKeystone.current()).map { listOf(it.x, it.y) },
            "accel" to ax?.toList(), "pitch_deg" to spots.optDouble("pitch_deg"), "kinect_spots" to n, "kinect_named" to kNamed.size,
            "camera_matched" to cam.matched.size, "camera_error" to cam.error, "capture_ms" to System.currentTimeMillis() - t0, "dots" to rows)
        File(File(svc.cacheDir, "camkey").apply { mkdirs() }, "kinect_${System.currentTimeMillis()}.json").writeText(Json.write(out))
        last = Capture(w, h, camFrames.getOrNull(2), camFrames[1].w, camFrames[1].h,
            (0 until pat.rows).flatMap { j -> (0 until pat.cols).map { i -> Pair(i, j) } }.mapNotNull { g ->
                val ks = kNamed[g]?.let { byPos[it] }
                val wall = ks?.takeIf { v(it, 6) > 0 }?.let { k -> level(v(k, 4), v(k, 5), v(k, 6), ax) } ?: return@mapNotNull null
                Triple(pat.dot(g.first, g.second), wall, cam.matched[g])
            })
        return out
    }

    /** Depth image (u, v in 0..1, d m along the axis) → metres levelled by gravity: x right, y up, z forward. */
    private fun level(u: Double, v: Double, d: Double, accel: DoubleArray?): DoubleArray {
        // KinectCam's depth model: 160 × 120, focal 145 px.
        val xc = (u - 0.5) * 160 * d / 145; val yc = -(v - 0.5) * 120 * d / 145; val zc = d
        val up = accel?.let { val l = sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]); doubleArrayOf(it[0] / l, it[1] / l, it[2] / l) } ?: return doubleArrayOf(xc, yc, zc)
        // x' = camera x minus its up part; z' = x' × up (forward, levelled).
        val dx = up[0]; var x0 = 1 - dx * up[0]; var x1 = -dx * up[1]; var x2 = -dx * up[2]
        val xl = sqrt(x0 * x0 + x1 * x1 + x2 * x2); x0 /= xl; x1 /= xl; x2 /= xl
        val z0 = x1 * up[2] - x2 * up[1]; val z1 = x2 * up[0] - x0 * up[2]; val z2 = x0 * up[1] - x1 * up[0]
        return doubleArrayOf(xc * x0 + yc * x1 + zc * x2, xc * up[0] + yc * up[1] + zc * up[2], xc * z0 + yc * z1 + zc * z2)
    }

    private fun Pair<Double, Double>.toList() = listOf(first, second)
    private fun DoubleArray.toList() = map { Math.round(it * 10000) / 10000.0 }
}
