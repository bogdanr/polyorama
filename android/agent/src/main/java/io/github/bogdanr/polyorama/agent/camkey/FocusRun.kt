package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.FocusGuard
import io.github.bogdanr.polyorama.agent.FocusMotor
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.camkey.FocusMeter
import io.github.bogdanr.polyorama.core.camkey.FocusScan
import io.github.bogdanr.polyorama.core.camkey.Patterns

/**
 * "Auto focus" (HY450, plan focus-v2 FX9): [Patterns.focus] on the wall, the lens swept while the camera streams
 * and every frame read ([FocusMeter], [FocusScan]); the lens is placed by the picture only, never by the motor's
 * count (relative, reset at every reboot, running on at the ends, steps lost going down: p3 2026-12-08).
 * A run of 2026-12-08 00:00 with the old search took 506 s on p3; this one takes seconds (the motor does ~50
 * steps a second, so a lens far out takes longer). Live state in [progress], [stop] ends a run where it is.
 */
object FocusRun {
    @Volatile var running = false; private set
    @Volatile private var mem: Json.Obj? = null
    @Volatile private var cancel = false
    /** While a run is on: phase, ms, start/now/best sharpness and the gain so far. */
    @Volatile var progress: Json.Obj? = null; private set
    private const val FILE = "autofocus_last.json"
    /** The way back to the last good focus is tried first when the lens has moved at least this far since. */
    private const val HINT_STEPS = 15

    fun result(svc: AgentService): Any? = mem ?: runCatching { java.io.File(svc.filesDir, FILE).takeIf { it.isFile }?.readText()?.let { Json.Raw(it) } }.getOrNull()

    fun unavailable(): String? = when {
        !FocusMotor.present -> "no focus motor"
        !ProjectorCamera.present() -> "no projector camera"
        else -> null
    }

    /** Starts a run in the background. Null = started, else why not. */
    fun start(svc: AgentService, who: String): String? {
        svc.lamp.atWork()
        unavailable()?.let { return it }
        if (running) return "auto focus is already running"
        Thread({ run(svc, who) }, "autofocus").apply { isDaemon = true; start() }
        return null
    }

    /** Ends a run at its next frame; false = none running. */
    fun stop(): Boolean { if (!running) return false; cancel = true; return true }

    fun run(svc: AgentService, who: String): Json.Obj {
        unavailable()?.let { return Json.obj("error" to it) }
        synchronized(this) {
            if (running) return Json.obj("error" to "auto focus is already running")
            running = true; cancel = false
        }
        val t0 = System.currentTimeMillis()
        progress = Json.obj("phase" to "start", "ms" to 0)
        val drive = LensDrive()
        val c0 = FocusMotor.count()
        try {
            // The camera sees nothing on a dark wall: whoever asks for focus wants to see the picture anyway.
            if (!svc.lamp.lit) AgentLog.add("auto focus: " + svc.lamp.on("auto focus by $who"))
            val (w, h) = PatternOverlay.panel(svc)
            ProjectorCamera.exposure(EXPOSURE)?.let { AgentLog.add("auto focus: exposure not held ($it), going on") }
            PatternOverlay.show(svc, PatternOverlay.bitmap(Patterns.solid(w, h, 0), w, h)) ?: return done(svc, who, t0, Json.obj("error" to "overlay not allowed"))
            ProjectorCamera.flush()
            val dark = ProjectorCamera.grabSettled().getOrElse { return done(svc, who, t0, Json.obj("error" to it.message)) }
            PatternOverlay.show(svc, PatternOverlay.bitmap(Patterns.focus(w, h), w, h))
            ProjectorCamera.flush()
            ProjectorCamera.grabSettled().getOrElse { return done(svc, who, t0, Json.obj("error" to it.message)) }
            val meter = FocusMeter(dark.w, dark.h, dark.luma)
            val buf = FloatArray(dark.w * dark.h)
            val readyMs = System.currentTimeMillis() - t0
            val rig = object : FocusScan.Rig {
                override fun move(up: Boolean, steps: Int, chunk: Int) = drive.go(up, steps, chunk)
                // Frames taken while it stopped wait in the camera's queue: dropped, so the next one is new.
                override fun halt() { drive.halt(); ProjectorCamera.flush() }
                override fun finish() { drive.await(); ProjectorCamera.flush() }
                override fun moving() = !drive.done
                override fun refused() = drive.refused
                override fun read(): FocusScan.Reading? {
                    val f = ProjectorCamera.next(buf).getOrNull() ?: return null
                    val (fine, coarse) = meter.read(f.luma) ?: return null
                    return FocusScan.Reading(fine, coarse)
                }
                override fun nowMs() = android.os.SystemClock.elapsedRealtime()
                override fun cancelled() = cancel
            }
            // The way back first: the lens moved this far (by the count) since the last good focus.
            val hint = FocusGuard.fromGoodNow()
            val firstUp = if (hint != null && Math.abs(hint) >= HINT_STEPS) hint < 0 else true
            // Not moved since a good run, and as sharp as then: nothing to do (the common case: a check).
            val known = lastBest(svc)?.takeIf { hint != null && Math.abs(hint) < HINT_STEPS }
            val r = FocusScan(rig, firstUp, known) { p ->
                progress = Json.obj("phase" to p.phase, "ms" to System.currentTimeMillis() - t0, "start" to r4(p.start), "now" to r4(p.now),
                    "best" to r4(p.best), "gain_pct" to r1(if (p.start > 0) (p.best / p.start - 1) * 100 else 0.0))
            }.run()
            if (r.ok) FocusGuard.markGood()
            return done(svc, who, t0, Json.obj("ok" to r.ok, "error" to r.error,
                "start" to r4(r.start), "best" to r4(r.best), "end" to r4(r.end),
                "gain_pct" to r1(if (r.start > 0) (r.end / r.start - 1) * 100 else 0.0), "at_end" to r.atEnd,
                "ready_ms" to readyMs, "scan_ms" to r.ms, "frames" to r.frames, "first" to if (firstUp) "up" else "down", "hint" to hint,
                "count" to listOf(c0, FocusMotor.count()),
                "trace" to r.trace.filterNot { FRAME.containsMatchIn(it) }, "frames_trace" to r.trace.filter { FRAME.containsMatchIn(it) }.takeLast(400)))
        } catch (e: Exception) {
            return done(svc, who, t0, Json.obj("error" to "${e.javaClass.simpleName}: ${e.message}"))
        } finally {
            drive.halt()
            PatternOverlay.hide()
            progress = null
            running = false
        }
    }

    private val FRAME = Regex("^[a-z] \\d")

    /** The best sharpness of the last good run (same picture and exposure, so comparable), null = none. */
    private fun lastBest(svc: AgentService): Double? = runCatching {
        val o = org.json.JSONObject(Json.write(result(svc) ?: return null))
        if (o.optBoolean("ok")) o.optDouble("best").takeIf { it > 0 && !it.isNaN() } else null
    }.getOrNull()
    private const val EXPOSURE = 150
    private fun r1(v: Double) = Math.round(v * 10) / 10.0
    private fun r4(v: Double) = Math.round(v * 10000) / 10000.0

    private fun done(svc: AgentService, who: String, t0: Long, o: Json.Obj): Json.Obj {
        val ms = System.currentTimeMillis() - t0
        val out = Json.obj(o.pairs + listOf("ms" to ms, "at" to System.currentTimeMillis(), "by" to who))
        mem = out
        runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(out)) }
        AgentLog.add("auto focus by $who: " + (o["error"]?.let { "failed: $it" } ?: "sharpness %s -> %s, ok".format(o["start"], o["end"])) +
            " (${"%.1f".format(ms / 1000.0)} s${if (o["at_end"] == true) ", sharpest at the end of travel" else ""})")
        return out
    }
}
