package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.FocusMotor
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.camkey.Combined
import io.github.bogdanr.polyorama.core.camkey.Patterns
import io.github.bogdanr.polyorama.core.camkey.Sharpness

/**
 * Dev measurement for the focus (plan focus-v2 FX8): `POST /api/dev/focus/sweep?pattern=…&dir=up|down&steps=…
 * [&cycle=1|2][&exposure=150]` shows [pattern] (after a frame of black), moves the lens [steps] steps while the camera
 * streams, and answers every frame's capture time, the count there and its sharpness by several measures, whole
 * frame and centre, plus the motor log. The host picks the pattern, measure and speed from these curves.
 */
object FocusSweep {
    @Synchronized
    fun run(svc: AgentService, pattern: String, up: Boolean, steps: Int, cycle: Int?, exposure: Int, fast: Int? = null): Json.Obj {
        FocusRun.unavailable()?.let { return Json.obj("error" to it) }
        if (FocusRun.running) return Json.obj("error" to "auto focus is running")
        val (w, h) = PatternOverlay.panel(svc)
        val luma = if (pattern == "combined") Combined(w, h).draw() else Patterns.named(pattern, w, h) ?: return Json.obj("error" to "unknown pattern")
        val cycle0 = FocusMotor.cycle()
        val drive = LensDrive()
        try {
            ProjectorCamera.exposure(exposure)
            PatternOverlay.show(svc, PatternOverlay.bitmap(Patterns.solid(w, h, 0), w, h)) ?: return Json.obj("error" to "overlay not allowed")
            ProjectorCamera.flush()
            val dark = ProjectorCamera.grabSettled().getOrElse { return Json.obj("error" to it.message) }
            PatternOverlay.show(svc, PatternOverlay.bitmap(luma, w, h))
            ProjectorCamera.flush()
            ProjectorCamera.grabSettled().getOrElse { return Json.obj("error" to it.message) }
            if (cycle != null && !FocusMotor.setCycle(cycle)) return Json.obj("error" to "motor_cycle refused")
            val fw = dark.w; val fh = dark.h
            val meter = io.github.bogdanr.polyorama.core.camkey.FocusMeter(fw, fh, dark.luma)
            val d = FloatArray(fw * fh); val buf = FloatArray(fw * fh); val bw = fw / 2; val bh = fh / 2; val b = FloatArray(bw * bh)
            val rows = mutableListOf<List<Any?>>()
            val t0 = System.nanoTime()
            drive.count()
            drive.go(up, steps, fast = fast)
            var after = 0
            val ms = mutableListOf<Long>()
            while (after < 3) {
                val f = ProjectorCamera.next(buf).getOrElse { return Json.obj("error" to it.message) }
                val tc = System.nanoTime()
                for (i in d.indices) { val v = f.luma[i] - dark.luma[i]; d[i] = if (v > 0) v else 0f }
                Sharpness.bin(d, fw, fh, 2, b)
                val cx0 = bw / 4; val cy0 = bh / 4; val cx1 = bw * 3 / 4; val cy1 = bh * 3 / 4
                fun r5(v: Double?) = v?.let { Math.round(it * 100000) / 100000.0 }
                rows += listOf((f.t - t0) / 1000, r5(drive.at(f.t)),
                    r5(Sharpness.lagEnergy(d, fw, fh, 1, step = 2)), r5(Sharpness.lagEnergy(b, bw, bh, 1)), r5(Sharpness.lagEnergy(b, bw, bh, 2)),
                    meter.read(f.luma).let { r5(it?.first) }, meter.read(f.luma).let { r5(it?.second) },
                    f.luma.let { l -> var s = 0.0; var i = 0; while (i < l.size) { s += l[i]; i += 64 }; r5(s / (l.size / 64)) })
                ms += (System.nanoTime() - tc) / 1_000_000
                if (drive.done) after++
            }
            return Json.obj("pattern" to pattern, "up" to up, "steps" to steps, "cycle" to FocusMotor.cycle(), "refused" to drive.refused,
                "cols" to listOf("t_us", "count", "raw1", "bin1", "bin2", "fine", "coarse", "mean"),
                "frames" to rows, "calc_ms_max" to ms.maxOrNull(), "calc_ms_mean" to ms.average(),
                "motor" to drive.log().map { listOf((it.first - t0) / 1000, it.second) })
        } finally {
            drive.halt()
            cycle0?.let { FocusMotor.setCycle(it) }
            PatternOverlay.hide()
        }
    }
}
