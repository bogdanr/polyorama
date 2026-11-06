package io.github.bogdanr.polyorama.agent.camkey

import android.content.Context
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.camkey.Combined
import io.github.bogdanr.polyorama.core.camkey.Measure
import io.github.bogdanr.polyorama.core.camkey.Patterns
import java.io.File

/**
 * Dev endpoints for the camera keystone / autofocus bring-up (plan camera-keystone-focus CK6):
 * the agent draws the spike's patterns itself and grabs them with its own camera, so the spike's
 * host tools (`decode.py`, `mod_ratio.py`, ...) run on the same frames, and the timing of one
 * pattern in-process can be measured (goal: keystone + focus in ~1 s).
 *
 *  - `GET  /api/dev/camera/info`: controls.
 *  - `POST /api/dev/camera/run?patterns=white,black,gx00,...&skip=4&n=2&exposure=80&keep=0`: shows each,
 *    grabs, stores `<name>.pgm` (16 bit); answers per pattern shown_ms (drawn on the panel),
 *    grab_ms and the per-frame mean luma (to see when the camera saw the new pattern).
 *  - `GET  /api/dev/camera/frame?name=gx00`: a stored frame (PGM).
 *  - `POST /api/dev/camera/hide`: removes the pattern.
 */
object CamDev {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "camkey").apply { mkdirs() }

    fun info(): String = ProjectorCamera.info()

    @Synchronized
    fun run(ctx: Context, names: List<String>, skip: Int, n: Int, exposure: Int?, keep: Boolean): Json.Obj {
        if (!ProjectorCamera.present()) return Json.obj("error" to "no projector camera")
        exposure?.let { ProjectorCamera.exposure(it)?.let { e -> return Json.obj("error" to e) } }
        val (w, h) = PatternOverlay.panel(ctx)
        val t0 = System.currentTimeMillis()
        val rows = mutableListOf<Json.Obj>()
        try {
            for (name in names) {
                if (name == "live") { // the wall as it is: no pattern
                    PatternOverlay.hide(); Thread.sleep(250); ProjectorCamera.flush()
                    val f = ProjectorCamera.grab(skip, n).getOrElse { return Json.obj("error" to it.message) }
                    File(dir(ctx), "live.pgm").writeBytes(ProjectorCamera.pgm16(f))
                    rows += Json.obj("name" to name, "grab_ms" to f.ms); continue
                }
                val luma = Patterns.named(name, w, h) ?: return Json.obj("error" to "unknown pattern $name")
                val tb = System.currentTimeMillis()
                val bmp = PatternOverlay.bitmap(luma, w, h)
                val made = System.currentTimeMillis() - tb
                val shown = PatternOverlay.show(ctx, bmp) ?: return Json.obj("error" to "overlay not allowed (SYSTEM_ALERT_WINDOW)")
                val stale = ProjectorCamera.flush()
                val f = ProjectorCamera.grab(skip, n).getOrElse { return Json.obj("error" to it.message) }
                File(dir(ctx), "$name.pgm").writeBytes(ProjectorCamera.pgm16(f))
                rows += Json.obj("name" to name, "make_ms" to made, "shown_ms" to shown, "flushed" to stale, "grab_ms" to f.ms,
                    "means" to f.means.map { Math.round(it * 10) / 10.0 })
            }
        } finally {
            if (!keep) PatternOverlay.hide()
        }
        return Json.obj("panel" to listOf(w, h), "camera" to listOf(ProjectorCamera.W, ProjectorCamera.H),
            "total_ms" to System.currentTimeMillis() - t0, "patterns" to rows)
    }

    /** Pattern bitmaps made once per panel size (making one costs ~60 ms). */
    private val made = HashMap<String, android.graphics.Bitmap>()
    private fun bmp(name: String, w: Int, h: Int, make: () -> ByteArray) = made.getOrPut("$name@${w}x$h") { PatternOverlay.bitmap(make(), w, h) }

    /**
     * The fast run (plan "1-s plan"): the dark room, then [Combined]; one frame each after the queue is
     * flushed and [skip] frames have passed; measured on the unit. Answers timings, the dots, the
     * camera → panel residual and the sharpness (whole picture and 3 × 3 regions).
     */
    @Synchronized
    fun measure(ctx: Context, skip: Int, n: Int, exposure: Int?, keep: Boolean): Json.Obj {
        if (!ProjectorCamera.present()) return Json.obj("error" to "no projector camera")
        exposure?.let { ProjectorCamera.exposure(it)?.let { e -> return Json.obj("error" to e) } }
        val (w, h) = PatternOverlay.panel(ctx)
        val pat = Combined(w, h)
        val dark = bmp("black", w, h) { Patterns.solid(w, h, 0) }; val comb = bmp("combined", w, h) { pat.draw() }
        val t0 = System.currentTimeMillis()
        val frames = mutableListOf<ProjectorCamera.Frame>(); val shownMs = mutableListOf<Long>()
        try {
            // The dark frame must be clean of what was on before (it is subtracted); the combined one only
            // needs to be mostly in: coming from black, a partial frame just scales it, which moves no dot
            // and no fine/coarse ratio.
            for ((b, steady) in listOf(dark to 0.05f, comb to 0.15f)) {
                shownMs += PatternOverlay.show(ctx, b) ?: return Json.obj("error" to "overlay not allowed (SYSTEM_ALERT_WINDOW)")
                ProjectorCamera.flush()
                frames += (if (skip > 0) ProjectorCamera.grab(skip, n) else ProjectorCamera.grabSettled(steady = steady)).getOrElse { return Json.obj("error" to it.message) }
            }
        } finally { if (!keep) PatternOverlay.hide() }
        val tc = System.currentTimeMillis()
        val r = Measure(pat).run(frames[1].luma, frames[0].luma, frames[1].w, frames[1].h)
        val tm = System.currentTimeMillis()
        File(dir(ctx), "m_dark.pgm").writeBytes(ProjectorCamera.pgm16(frames[0])); File(dir(ctx), "m_comb.pgm").writeBytes(ProjectorCamera.pgm16(frames[1]))
        fun r3(v: Double?) = v?.takeIf { !it.isNaN() }?.let { Math.round(it * 1000) / 1000.0 }
        val corners = r.camToPanel?.inverse()?.let { p2c -> listOf(Pair(0.0, 0.0), Pair(w.toDouble(), 0.0), Pair(w.toDouble(), h.toDouble()), Pair(0.0, h.toDouble()))
            .map { val (x, y) = p2c.map(it.first, it.second); listOf(r3(x), r3(y)) } }
        return Json.obj("error" to r.error, "capture_ms" to tc - t0, "measure_ms" to tm - tc, "shown_ms" to shownMs,
            "means" to frames.map { f -> f.means.map { Math.round(it * 10) / 10.0 } },
            "dots_found" to r.found, "dots_matched" to r.matched.size, "residual_median_px" to r3(r.residualMedian), "residual_max_px" to r3(r.residualMax),
            "sharpness" to r3(r.sharpness), "measure_parts_ms" to r.ms, "regions" to r.regions.map { r3(it) }, "patches" to r.cells.size,
            "panel_corners_in_camera" to corners)
    }

    fun frame(ctx: Context, name: String): ByteArray? =
        name.takeIf { Regex("[a-z0-9_]{1,16}").matches(it) }?.let { File(dir(ctx), "$it.pgm") }?.takeIf { it.isFile }?.readBytes()
}
