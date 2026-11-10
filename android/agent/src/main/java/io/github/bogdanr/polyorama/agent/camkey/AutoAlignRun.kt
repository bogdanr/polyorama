package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.ProjectorKeystone
import io.github.bogdanr.polyorama.core.camkey.AutoAlign
import io.github.bogdanr.polyorama.core.camkey.Hom
import io.github.bogdanr.polyorama.core.camkey.RoomLines
import io.github.bogdanr.polyorama.core.room.AutoKeystone
import io.github.bogdanr.polyorama.core.room.Pt
import io.github.bogdanr.polyorama.agent.TvSystem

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

    /** Null = available; else why not (for the button's hint). Without a Kinect: the projector's own camera keystone. */
    fun unavailable(svc: AgentService): String? = when {
        !ProjectorCamera.present() -> "no projector camera"
        !svc.kinect.present && !FactoryKeystone.present(svc) -> "needs the Kinect for now"
        else -> null
    }

    @Synchronized
    fun run(svc: AgentService, apply: Boolean, who: String): Json.Obj {
        unavailable(svc)?.let { return Json.obj("error" to it) }
        running = true
        try {
            val t0 = System.currentTimeMillis()
            if (!svc.kinect.present) return done(factory(svc, apply, who, t0))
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
                // "Yours": the alignment before the first auto align (or one changed by hand since the last).
                val cur = pin(svc)
                val auto = quadFile(svc, AUTO)
                if (cur != null && (quadFile(svc, MANUAL) == null || auto == null || !near(cur, auto))) saveQuad(svc, MANUAL, cur)
                val e = svc.room.edit("corners", corners(svc, r.quad), null, who)
                applied = e.error
                if (applied == null) saveQuad(svc, AUTO, r.quad)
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

    /**
     * No Kinect: the projector's own camera keystone (owner 2026-11-09: "like the projector does out of the
     * box"), run once on demand, then kept as this wall's alignment like a Kinect result. It squares the
     * picture by the tilt sensor and the camera; a result that is not a sane picture is put back.
     */
    /** The edit's arguments; inside an open adjustment session it is a step of it (Keep / Revert decide, owner 2026-11-09). */
    private fun corners(svc: AgentService, q: List<Pair<Double, Double>>): Map<String, String> {
        val a = mutableMapOf("unit" to svc.store.unitId, "c" to q.joinToString(",") { "%.4f,%.4f".format(java.util.Locale.US, it.first, it.second) })
        svc.room.liveSessionId()?.let { a["session"] = it }
        return a
    }

    /**
     * The camera turns with the projector: hung from the ceiling its up is the room's down and its left
     * the room's right (p1 2026-11-10: aimed 12.6° down by its tilt sensor, the camera said 10.6° up;
     * the vendor's own corners were right for a second, then ours were the opposite). Upright: as read.
     */
    private fun facing(duY: Double, duR: Double, ceiling: Boolean, sensorElev: Double?): Pair<Double, Double> {
        // The tilt sensor knows which way is down (p2 2026-11-10: its recovered firmware flips the picture in
        // the keystone engine, so its camera read the opposite of p1's for the same mount). The camera gives
        // the angle, the sensor the direction; the sideways angle turns with it. Too level to tell: the mount.
        if (sensorElev != null && Math.abs(sensorElev) >= 2.0 && Math.abs(duY) >= 1.0)
            return if (Math.signum(sensorElev) == Math.signum(duY)) Pair(duY, duR) else Pair(-duY, -duR)
        return if (ceiling) Pair(-duY, -duR) else Pair(duY, duR)
    }

    /**
     * No Kinect: the projector's own camera measures the wall (owner 2026-11-09: "like the projector does
     * out of the box"). Only its camera angles are used: the vendor mixes in its tilt sensor, which on
     * p2 reads the projector 90° off and turned the picture instead of squaring it. Our keystone model
     * ([AutoKeystone.cornersFacing]) makes the corners, kept as this wall's alignment like a Kinect result.
     */
    private fun factory(svc: AgentService, apply: Boolean, who: String, t0: Long): Json.Obj {
        if (!apply) return Json.obj("error" to "the projector's camera keystone only runs to apply")
        val before = ProjectorKeystone.current()
        val r = FactoryKeystone.run(svc)
        ProjectorKeystone.write(svc, before) // its own corners (sensor mixed in) never stay
        if (r.error != null) return Json.obj("error" to r.error)
        val duY = r.pitch ?: return Json.obj("error" to "the projector's camera could not measure the wall")
        val ceiling = runCatching { TvSystem.MIRRORS.getOrNull(TvSystem.getMirror()) }.getOrNull()?.endsWith("ceiling") == true
        val elev = svc.room.sensorJson()["elevation"] as? Double
        val (pitch, yaw) = facing(duY, r.yaw ?: 0.0, ceiling, elev)
        val o = AutoKeystone.HY450.let { if (ceiling) it.copy(center = -it.center) else it }
        val q = AutoKeystone.cornersFacing(pitch, yaw, o) ?: listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))
        val quad = q.map { Pair(it.x, it.y) }
        val cur = pin(svc)
        val auto = quadFile(svc, AUTO)
        if (cur != null && (quadFile(svc, MANUAL) == null || auto == null || !near(cur, auto))) saveQuad(svc, MANUAL, cur)
        val e = svc.room.edit("corners", corners(svc, quad), null, who)
        if (e.error == null) saveQuad(svc, AUTO, quad)
        fun r3(v: Double) = Math.round(v * 1000) / 1000.0
        val out = Json.obj("ok" to (e.error == null), "error" to e.error, "applied" to (e.error == null), "source" to "projector camera",
            "pitch_deg" to r3(pitch), "yaw_deg" to r3(yaw), "camera_deg" to r3(duY), "sensor_deg" to elev, "distance_m" to r.distMm?.let { r3(it / 1000) }, "ceiling" to ceiling,
            "quad" to quad.map { listOf(r3(it.first), r3(it.second)) }, "ms" to System.currentTimeMillis() - t0, "at" to System.currentTimeMillis())
        AgentLog.add("auto align (projector camera): ${e.error ?: "applied"}: wall %.1f° up/down, %.1f° sideways%s, in %d ms".format(pitch, yaw, if (ceiling) ", ceiling" else "", System.currentTimeMillis() - t0))
        runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(out)) }
        return out
    }

    // ---- Yours vs auto ------------------------------------------------------------------------

    private const val MANUAL = "align_manual.txt"
    private const val AUTO = "align_auto.txt"

    /** This unit's whole-picture pin, TL, TR, BR, BL (panel 0..1); null = none (square). */
    fun pin(svc: AgentService): List<Pair<Double, Double>>? {
        val text = svc.store.doc.get(io.github.bogdanr.polyorama.core.cluster.Keys.room(svc.room.myRoom())) ?: return null
        val l = text.lineSequence().firstOrNull { it.startsWith("pin ${svc.store.unitId} * 1x1 ") } ?: return null
        val p = l.split(' ').drop(4).take(4).mapNotNull { xy -> xy.split(',').takeIf { it.size == 2 }?.let { Pair(it[0].toDouble(), it[1].toDouble()) } }
        return if (p.size == 4) listOf(p[0], p[1], p[3], p[2]) else null // rows TL TR / BL BR
    }

    private fun near(a: List<Pair<Double, Double>>, b: List<Pair<Double, Double>>) =
        a.indices.all { Math.abs(a[it].first - b[it].first) < 0.002 && Math.abs(a[it].second - b[it].second) < 0.002 }

    private fun saveQuad(svc: AgentService, name: String, q: List<Pair<Double, Double>>) =
        runCatching { java.io.File(svc.filesDir, name).writeText(q.joinToString(",") { "%.4f,%.4f".format(java.util.Locale.US, it.first, it.second) }) }

    private fun quadFile(svc: AgentService, name: String): List<Pair<Double, Double>>? = runCatching {
        val v = java.io.File(svc.filesDir, name).readText().split(',').map { it.trim().toDouble() }
        (0 until 4).map { Pair(v[2 * it], v[2 * it + 1]) }
    }.getOrNull()

    /** Which one is on the wall now: "mine", "auto" or null (neither: changed since). */
    fun showing(svc: AgentService): String? {
        val cur = pin(svc) ?: return null
        return when {
            quadFile(svc, AUTO)?.let { near(cur, it) } == true -> "auto"
            quadFile(svc, MANUAL)?.let { near(cur, it) } == true -> "mine"
            else -> null
        }
    }

    fun compareJson(svc: AgentService) = Json.obj("mine" to (quadFile(svc, MANUAL) != null), "auto" to (quadFile(svc, AUTO) != null), "showing" to showing(svc))

    /**
     * Puts "mine" or "auto" on the wall to compare them. Inside an open session it is a step of that
     * session (Keep / Revert decide); outside, one edit each, and the history keeps no second copy of
     * either (both are already in it).
     */
    fun compare(svc: AgentService, which: String, who: String): Json.Obj {
        val q = quadFile(svc, if (which == "auto") AUTO else MANUAL) ?: return Json.obj("error" to "nothing to compare yet: run Auto align first")
        val a = mutableMapOf("unit" to svc.store.unitId, "c" to q.joinToString(",") { "%.4f,%.4f".format(java.util.Locale.US, it.first, it.second) })
        svc.room.liveSessionId()?.let { a["session"] = it }
        val e = svc.room.edit("corners", a, null, who)
        return Json.obj("ok" to (e.error == null), "error" to e.error, "showing" to showing(svc))
    }
}
