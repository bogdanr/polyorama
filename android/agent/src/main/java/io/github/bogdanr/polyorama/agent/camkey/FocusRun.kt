package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.FocusMotor
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.camkey.Combined
import io.github.bogdanr.polyorama.core.camkey.FocusSearch
import io.github.bogdanr.polyorama.core.camkey.Patterns
import io.github.bogdanr.polyorama.core.camkey.Sharpness

/**
 * "Auto focus" (HY450): the projector camera measures sharpness after every move; the lens is moved by
 * measurement only, never by the motor's count (relative, reset at every reboot, and steps are lost at the
 * lens's ends: plan camera-keystone-focus, owner 2026-11-04 and 2026-12-04).
 *
 * The combined pattern stays on the wall; each reading is [Sharpness.gradient] of four averaged frames
 * minus a frame of black (plan focus-v1 FX2: no dot matching, so it reads a picture far out of focus too).
 * The search is [FocusSearch]: it reaches out until the picture changes, walks while it gets sharper and
 * closes in on the peak; it stops only when no step either way is sharper. Live state in [progress],
 * [stop] ends a run where it is.
 */
object FocusRun {
    @Volatile var running = false; private set
    @Volatile private var mem: Json.Obj? = null
    @Volatile private var cancel = false
    /** While a run is on: phase, steps, start/now/best sharpness and the gain so far. */
    @Volatile var progress: Json.Obj? = null; private set
    private const val FILE = "autofocus_last.json"
    /** Between single motor steps (the driver's own pace for a tap). */
    private const val STEP_MS = 60L

    fun result(svc: AgentService): Any? = mem ?: runCatching { java.io.File(svc.filesDir, FILE).takeIf { it.isFile }?.readText()?.let { Json.Raw(it) } }.getOrNull()

    fun unavailable(): String? = when {
        !FocusMotor.present -> "no focus motor"
        !ProjectorCamera.present() -> "no projector camera"
        else -> null
    }

    /**
     * Starts a run in the background (a long one takes minutes, longer than a relayed request waits: the
     * 05:12 run on p3 came back to the web as a SocketTimeoutException). Null = started, else why not.
     */
    fun start(svc: AgentService, who: String): String? {
        unavailable()?.let { return it }
        if (running) return "auto focus is already running"
        Thread({ run(svc, who) }, "autofocus").apply { isDaemon = true; start() }
        return null
    }

    /** Ends a run at its next step or reading; false = none running. */
    fun stop(): Boolean { if (!running) return false; cancel = true; return true }

    fun run(svc: AgentService, who: String): Json.Obj {
        unavailable()?.let { return Json.obj("error" to it) }
        synchronized(this) {
            if (running) return Json.obj("error" to "auto focus is already running")
            running = true; cancel = false
        }
        val t0 = System.currentTimeMillis()
        var steps = 0
        progress = Json.obj("phase" to "start", "steps" to 0)
        try {
            val (w, h) = PatternOverlay.panel(svc)
            val pat = Combined(w, h)
            val dark = PatternOverlay.bitmap(Patterns.solid(w, h, 0), w, h)
            val comb = PatternOverlay.bitmap(pat.draw(), w, h)
            // A held exposure keeps the readings comparable; a camera that refuses it (p3's 9876:abcd, 2026-12-04)
            // still focuses, the gradient is divided by the level anyway.
            ProjectorCamera.exposure(150)?.let { AgentLog.add("auto focus: exposure not held ($it), going on") }
            PatternOverlay.show(svc, dark) ?: return done(svc, who, t0, Json.obj("error" to "overlay not allowed"))
            ProjectorCamera.flush()
            val df = ProjectorCamera.grabSettled().getOrElse { return done(svc, who, t0, Json.obj("error" to it.message)) }
            PatternOverlay.show(svc, comb)
            ProjectorCamera.flush()
            ProjectorCamera.grabSettled().getOrElse { return done(svc, who, t0, Json.obj("error" to it.message)) }
            fun measure(): Double? {
                ProjectorCamera.flush()
                // Four frames averaged: one frame's sharpness is noisy by a few %.
                val f = ProjectorCamera.grab(2, 4).getOrNull() ?: return null
                val d = FloatArray(f.luma.size) { val v = f.luma[it] - df.luma[it]; if (v > 0) v else 0f }
                return Sharpness.gradient(d, f.w, f.h)
            }
            measure() ?: return done(svc, who, t0, Json.obj("error" to "the camera can't see the picture"))
            val lens = object : FocusSearch.Lens {
                override fun move(up: Boolean, n: Int): Int {
                    val p0 = FocusMotor.position()
                    var took = 0
                    for (k in 0 until n) {
                        if (cancel) break
                        if (FocusMotor.focus(up, false) != null) break // END or a failure: the lens is as far as it goes
                        took++; steps++
                        Thread.sleep(STEP_MS)
                    }
                    // The HY450 driver flags no end: its count stops moving instead (it lags a little behind a write).
                    if (took >= 4) {
                        Thread.sleep(150)
                        val p1 = FocusMotor.position()
                        if (p0 != null && p1 != null) { val moved = Math.abs(p1 - p0); if (moved < took / 2) took = moved }
                    }
                    return took
                }
                override fun sharpness() = measure()
                override fun cancelled() = cancel
            }
            val r = FocusSearch(lens, onProgress = { p ->
                progress = Json.obj("phase" to p.phase, "steps" to p.steps, "start" to r4(p.start), "now" to r4(p.now), "best" to r4(p.best),
                    "gain_pct" to r1(if (p.start > 0) (p.now / p.start - 1) * 100 else 0.0), "ms" to System.currentTimeMillis() - t0)
            }).run()
            return done(svc, who, t0, Json.obj("ok" to r.ok, "error" to r.error,
                "start" to r4(r.start), "best" to r4(r.best), "end" to r4(r.end),
                "gain_pct" to r1(if (r.start > 0) (r.end / r.start - 1) * 100 else 0.0), "steps" to r.steps,
                "trace" to r.trace.takeLast(120)))
        } catch (e: Exception) {
            return done(svc, who, t0, Json.obj("error" to "${e.javaClass.simpleName}: ${e.message}", "steps" to steps))
        } finally {
            PatternOverlay.hide()
            progress = null
            running = false
        }
    }

    private fun r1(v: Double) = Math.round(v * 10) / 10.0
    private fun r4(v: Double) = Math.round(v * 10000) / 10000.0

    private fun done(svc: AgentService, who: String, t0: Long, o: Json.Obj): Json.Obj {
        val ms = System.currentTimeMillis() - t0
        val out = Json.obj(o.pairs + listOf("ms" to ms, "at" to System.currentTimeMillis(), "by" to who))
        mem = out
        runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(out)) }
        AgentLog.add("auto focus by $who: " + (o["error"]?.let { "failed: $it" } ?: "sharpness %s -> %s, ok".format(o["start"], o["end"])) +
            " (${o["steps"] ?: 0} steps, ${ms / 1000} s)")
        return out
    }
}
