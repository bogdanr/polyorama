package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.ProjectorKeystone
import io.github.bogdanr.polyorama.core.camkey.AutoAlign
import io.github.bogdanr.polyorama.core.camkey.Hom
import io.github.bogdanr.polyorama.core.camkey.RoomLines

/**
 * "Auto align" (web, phone app, projector menu): measure the wall, find the room's horizontal, put the
 * largest level rectangle on it as the whole-picture alignment (one edit = one history entry; the
 * projector's keystone follows it). Kinect-assisted for now (plan camera-keystone-focus CK8); the
 * projector camera alone after its one-time calibration (CK4).
 */
object AutoAlignRun {
    /** The last run's answer (kept in a file: the card shows it after a restart too). */
    @Volatile private var mem: Json.Obj? = null
    fun result(svc: AgentService): Any? = mem ?: runCatching { java.io.File(svc.filesDir, FILE).takeIf { it.isFile }?.readText()?.let { Json.Raw(it) } }.getOrNull()
    private const val FILE = "autoalign_last.json"
    @Volatile var running = false; private set

    /** Null = available; else why not (for the button's hint). */
    fun unavailable(svc: AgentService): String? = when {
        !ProjectorCamera.present() -> "no projector camera"
        !svc.kinect.present -> "needs the Kinect for now"
        else -> null
    }

    @Synchronized
    fun run(svc: AgentService, apply: Boolean, who: String): Json.Obj {
        unavailable(svc)?.let { return Json.obj("error" to it) }
        if (svc.room.tuningJson().let { Json.write(it).contains("\"active\":true") }) return Json.obj("error" to "a picture-adjustment session is open: keep or revert it first")
        running = true
        try {
            val t0 = System.currentTimeMillis()
            val cap = KinectRun.run(svc, 150)
            Json.write(cap).let { if (it.contains("\"error\":\"")) return done(cap) }
            val c = KinectRun.last ?: return done(Json.obj("error" to "no capture"))
            if (c.dots.size < 12) return done(Json.obj("error" to "only ${c.dots.size} dots on the wall"))
            val wall = AutoAlign.onPlane(c.dots.map { it.second })
            val f = AutoAlign.frame(wall)
            // The room's lines above the picture (the projector camera's lit frame).
            val withCam = c.dots.filter { it.third != null }
            var lines = emptyList<RoomLines.Line>()
            val white = c.white
            if (white != null && withCam.size >= 8) {
                val onp = c.dots.indices.filter { c.dots[it].third != null }
                val camToWall = Hom.fit(onp.map { c.dots[it].third!! }, onp.map { f.to2D(wall[it]) })
                val pw = Hom.fit(c.dots.map { it.first }, wall.map { f.to2D(it) })
                if (camToWall != null && pw != null) {
                    val tl = pw.map(0.0, 0.0); val tr = pw.map(c.w.toDouble(), 0.0)
                    val bl = pw.map(0.0, c.h.toDouble()); val br = pw.map(c.w.toDouble(), c.h.toDouble())
                    lines = RoomLines.find(white.luma, c.cw, c.ch, camToWall, maxOf(tl.first, bl.first), minOf(tr.first, br.first), maxOf(tl.second, tr.second))
                }
            }
            val ref = RoomLines.reference(lines)
            val ks = ProjectorKeystone.quad(ProjectorKeystone.current()).map { Pair(it.x, it.y) }
            val r = AutoAlign.solve(c.dots.map { it.first }, wall, c.w, c.h, ks, refDeg = ref ?: 0.0)
                ?: return done(Json.obj("error" to "could not solve the picture"))
            var applied: String? = null
            if (apply) {
                val e = svc.room.edit("corners", mapOf("unit" to svc.store.unitId, "c" to r.quad.joinToString(",") { "%.4f,%.4f".format(java.util.Locale.US, it.first, it.second) }), null, who)
                applied = e.error
            }
            fun r3(v: Double) = Math.round(v * 1000) / 1000.0
            val out = Json.obj("ok" to (applied == null), "error" to applied, "applied" to (apply && applied == null),
                "level_reference" to (if (ref != null) "room lines" else "gravity"), "reference_deg" to ref?.let { r3(it) },
                "lines" to lines.map { Json.obj("slope_deg" to r3(it.slopeDeg), "span_m" to r3(it.spanM), "rms_mm" to r3(it.rmsM * 1000), "height_m" to r3(it.heightM)) },
                "before" to Json.obj("width_m" to r3(r.nowW), "height_m" to r3(r.nowH), "edges_deg" to r.nowEdges.map { r3(it) }),
                "after" to Json.obj("width_m" to r3(r.widthM), "height_m" to r3(r.heightM), "aspect" to r3(r.aspect)),
                "quad" to r.quad.map { listOf(r3(it.first), r3(it.second)) },
                "plane_rms_mm" to r3(r.planeRms * 1000), "fit_median_mm" to r3(r.fitMedian * 1000),
                "dots" to c.dots.size, "ms" to System.currentTimeMillis() - t0, "at" to System.currentTimeMillis())
            AgentLog.add("auto align: ${if (apply && applied == null) "applied" else applied ?: "measured"}: %.2f x %.2f m (was %.2f x %.2f, top %+.2f°), level by %s".format(
                r.widthM, r.heightM, r.nowW, r.nowH, r.nowEdges[0], if (ref != null) "room lines %+.2f°".format(ref) else "gravity"))
            runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(out)) }
            return done(out)
        } finally { running = false }
    }

    private fun done(o: Json.Obj): Json.Obj { mem = o; return o }
}
