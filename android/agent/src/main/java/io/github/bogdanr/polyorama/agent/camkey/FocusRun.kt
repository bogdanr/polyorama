package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Hy450
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.camkey.Combined
import io.github.bogdanr.polyorama.core.camkey.Measure
import io.github.bogdanr.polyorama.core.camkey.Patterns

/**
 * "Auto focus" (HY450): the projector camera measures sharpness after every motor step; the lens is
 * moved by measurement only, never by the motor's count (relative, reset on reboot, and steps are
 * lost at the lens's end: plan camera-keystone-focus, owner 2026-11-04).
 *
 * The combined pattern stays on the wall; its dots are found once, then each step fits only the
 * stripe patches in the middle of the picture (fine/coarse contrast ratio: free of room light and
 * camera gain). Search: try one direction; if it gets sharper, follow it past the peak until it is
 * clearly worse; if not, the other way. Then come back (the gears give ~7 steps of play when turning
 * back) until the sharpness is back at the peak. Owner's rule: no change and sharp enough = stop.
 * It never ends less sharp than it started: it returns to the start's sharpness if the search fails.
 */
object FocusRun {
    @Volatile var running = false; private set
    @Volatile private var mem: Json.Obj? = null
    private const val FILE = "autofocus_last.json"

    fun result(svc: AgentService): Any? = mem ?: runCatching { java.io.File(svc.filesDir, FILE).takeIf { it.isFile }?.readText()?.let { Json.Raw(it) } }.getOrNull()

    fun unavailable(): String? = when {
        !Sys.HY450 -> "no focus motor"
        !ProjectorCamera.present() -> "no projector camera"
        else -> null
    }

    /** Clearly worse than the peak (the single-frame sharpness is noisy by ~3 %). */
    private const val WORSE = 0.90
    /** Back at the peak. */
    private const val AT_PEAK = 0.97
    /** Steps past the best before giving up on a direction; the play when turning back. */
    private const val PAST = 5
    private const val PLAY = 7
    private const val MAX_STEPS = 90

    @Synchronized
    fun run(svc: AgentService, who: String): Json.Obj {
        unavailable()?.let { return Json.obj("error" to it) }
        running = true
        val t0 = System.currentTimeMillis()
        val trace = mutableListOf<String>()
        var steps = 0
        try {
            val (w, h) = PatternOverlay.panel(svc)
            val pat = Combined(w, h)
            val dark = PatternOverlay.bitmap(Patterns.solid(w, h, 0), w, h)
            val comb = PatternOverlay.bitmap(pat.draw(), w, h)
            ProjectorCamera.exposure(150)?.let { return done(svc, Json.obj("error" to it)) }
            PatternOverlay.show(svc, dark) ?: return done(svc, Json.obj("error" to "overlay not allowed"))
            ProjectorCamera.flush()
            val df = ProjectorCamera.grabSettled().getOrElse { return done(svc, Json.obj("error" to it.message)) }
            PatternOverlay.show(svc, comb)
            ProjectorCamera.flush()
            val f0 = ProjectorCamera.grabSettled().getOrElse { return done(svc, Json.obj("error" to it.message)) }
            val m = Measure(pat)
            val first = m.run(f0.luma, df.luma, f0.w, f0.h)
            if (first.error != null) return done(svc, Json.obj("error" to "the camera can't read the picture: ${first.error}"))
            val mid: (Int, Int) -> Boolean = { i, j -> i in 3..11 && j in 1..6 }
            fun measure(): Double? {
                ProjectorCamera.flush()
                val f = ProjectorCamera.grab(2, 2).getOrNull() ?: return null
                val d = FloatArray(f.luma.size) { val v = f.luma[it] - df.luma[it]; if (v > 0) v else 0f }
                return m.sharpness(m.focus(d, f.w, f.h, first.matched, mid))
            }
            fun step(up: Boolean): Boolean {
                if (steps >= MAX_STEPS) return false
                Hy450.focus(up, false)?.let { trace += "motor: $it"; return false }
                steps++
                Thread.sleep(60)
                return true
            }
            val s0 = measure() ?: return done(svc, Json.obj("error" to "no sharpness reading"))
            trace += "start %.3f".format(s0)
            var best = s0
            var bestDir: Boolean? = null
            // Try a direction: follow it while it gets sharper; stop PAST steps after the best or when clearly worse.
            fun explore(up: Boolean, minSteps: Int): Boolean {
                var since = 0; var improved = false; var k = 0
                while (true) {
                    if (!step(up)) break
                    k++
                    val s = measure() ?: break
                    trace += "${if (up) "+" else "-"} %.3f".format(s)
                    if (s > best * 1.01) { best = s; bestDir = up; since = 0; improved = true } else since++
                    if (k >= minSteps && (since >= PAST || s < best * WORSE)) break
                }
                return improved
            }
            // Down first (sharp is often near the lens's end on short throws), past the gear play.
            if (!explore(false, PLAY + 2)) {
                // Not sharper that way: back past the start and the other way.
                explore(true, 2 * PLAY + 4)
            }
            // Back to the peak, by measurement only.
            val back = bestDir?.let { !it } ?: !(trace.lastOrNull()?.startsWith("+") ?: false)
            var s = measure() ?: best
            var k = 0
            while (s < best * AT_PEAK && k < 3 * PLAY + 10) {
                if (!step(back)) break
                k++
                s = measure() ?: break
                trace += "${if (back) "+" else "-"} %.3f".format(s)
            }
            val ok = s >= best * AT_PEAK
            fun r3(v: Double) = Math.round(v * 1000) / 1000.0
            val out = Json.obj("ok" to ok, "error" to (if (ok) null else "could not get back to the sharpest point"),
                "start" to r3(s0), "best" to r3(best), "end" to r3(s), "gain_pct" to r3((s / s0 - 1) * 100), "steps" to steps,
                "ms" to System.currentTimeMillis() - t0, "at" to System.currentTimeMillis(), "trace" to trace.takeLast(60))
            AgentLog.add("auto focus by $who: sharpness %.3f -> %.3f (best %.3f), %d steps, %s".format(s0, s, best, steps, if (ok) "ok" else "not back at the peak"))
            return done(svc, out)
        } catch (e: Exception) {
            return done(svc, Json.obj("error" to "${e.javaClass.simpleName}: ${e.message}", "steps" to steps, "trace" to trace.takeLast(60)))
        } finally {
            PatternOverlay.hide()
            running = false
        }
    }

    private fun done(svc: AgentService, o: Json.Obj): Json.Obj {
        mem = o
        runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(o)) }
        return o
    }
}
