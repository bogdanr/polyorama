package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.FocusMotor
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.camkey.Combined
import io.github.bogdanr.polyorama.core.camkey.FocusSearch
import io.github.bogdanr.polyorama.core.camkey.Measure
import io.github.bogdanr.polyorama.core.camkey.Patterns

/**
 * "Auto focus" (HY450): the projector camera measures sharpness after every motor step; the lens is
 * moved by measurement only, never by the motor's count (relative, reset on reboot, and steps are
 * lost at the lens's end: plan camera-keystone-focus, owner 2026-11-04).
 *
 * The combined pattern stays on the wall; its dots are found once, then each reading fits only the
 * stripe patches in the middle of the picture (fine/coarse contrast ratio: free of room light and
 * camera gain). The search itself is [FocusSearch]: coarse strides both ways, then back to the peak by
 * measurement; a sweep with no real peak is reported as a failure and the lens goes back to the start.
 */
object FocusRun {
    @Volatile var running = false; private set
    @Volatile private var mem: Json.Obj? = null
    private const val FILE = "autofocus_last.json"

    fun result(svc: AgentService): Any? = mem ?: runCatching { java.io.File(svc.filesDir, FILE).takeIf { it.isFile }?.readText()?.let { Json.Raw(it) } }.getOrNull()

    fun unavailable(): String? = when {
        !FocusMotor.present -> "no focus motor"
        !ProjectorCamera.present() -> "no projector camera"
        else -> null
    }

    /** Safety cap on motor steps in one run (both sweeps plus the way back). */
    private const val MAX_STEPS = 500

    @Synchronized
    fun run(svc: AgentService, who: String): Json.Obj {
        unavailable()?.let { return Json.obj("error" to it) }
        running = true
        val t0 = System.currentTimeMillis()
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
                // Four frames averaged: one frame's sharpness is noisy by ~3 %.
                val f = ProjectorCamera.grab(2, 4).getOrNull() ?: return null
                val d = FloatArray(f.luma.size) { val v = f.luma[it] - df.luma[it]; if (v > 0) v else 0f }
                return m.sharpness(m.focus(d, f.w, f.h, first.matched, mid))
            }
            val lens = object : FocusSearch.Lens {
                override fun move(up: Boolean, n: Int): Boolean {
                    repeat(n) {
                        if (steps >= MAX_STEPS) return false
                        FocusMotor.focus(up, false)?.let { AgentLog.add("auto focus: motor: $it"); return false }
                        steps++
                        Thread.sleep(60)
                    }
                    return true
                }
                override fun sharpness() = measure()
            }
            val r = FocusSearch(lens).run()
            fun r3(v: Double) = Math.round(v * 1000) / 1000.0
            val s0 = r.start; val s = r.end; val best = r.best; val ok = r.ok
            val out = Json.obj("ok" to ok, "error" to r.error,
                "start" to r3(s0), "best" to r3(best), "end" to r3(s), "gain_pct" to r3(if (s0 > 0) (s / s0 - 1) * 100 else 0.0), "steps" to steps,
                "ms" to System.currentTimeMillis() - t0, "at" to System.currentTimeMillis(), "trace" to r.trace.takeLast(80))
            AgentLog.add("auto focus by $who: sharpness %.3f -> %.3f (best %.3f), %d steps, %s".format(s0, s, best, steps, if (ok) "ok" else r.error))
            return done(svc, out)
        } catch (e: Exception) {
            return done(svc, Json.obj("error" to "${e.javaClass.simpleName}: ${e.message}", "steps" to steps))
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
