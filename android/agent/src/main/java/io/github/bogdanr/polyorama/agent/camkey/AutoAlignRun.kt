package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.ProjectorKeystone
import io.github.bogdanr.polyorama.core.camkey.AutoAlign
import io.github.bogdanr.polyorama.core.camkey.CameraSense
import io.github.bogdanr.polyorama.core.camkey.Hom
import io.github.bogdanr.polyorama.core.camkey.RoomLines
import io.github.bogdanr.polyorama.core.room.AutoKeystone
import io.github.bogdanr.polyorama.core.room.Pt
import io.github.bogdanr.polyorama.agent.TvSystem

/**
 * "Auto align" (web, phone app, projector menu): measure the wall, find the room's horizontal, put the
 * largest level rectangle on it as the whole-picture alignment (one edit = one history entry; the
 * projector's keystone follows it). The projector's own camera first where it has one (owner
 * 2026-11-28); the Kinect (plan camera-keystone-focus CK8) when the camera can't measure or isn't there.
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
            fun failed(o: Json.Obj) = Json.write(o).contains("\"error\":\"")
            // The projector's own camera goes first where it has one (owner 2026-11-28: "the built in camera
            // should have priority on keystone and focus corrections"): it sees its own picture wherever the
            // projector points, while a Kinect may be aimed elsewhere (p3 2026-11-28: tilted 22° down, it saw
            // 25 of the 40 dots and could name none, so Auto align changed nothing). The Kinect is the
            // fallback when the camera can't measure, and the only way on a wall without the camera keystone.
            // Applying on a plain wall: the tilt sensor's sides-vertical corners at once, no pattern (owner
            // 2026-11-28: "Trebuie să dureze 1 secundă ... în 0.1 s alinierea cu senzorul de înclinare și apoi
            // să verifici cu camera"; the camera, then the Kinect, then the sensor took ~45 s and three sets of
            // flashes on p3). Then one short camera pass in the background adds the sideways angle when it can
            // measure it. Measuring only (the 3D plan's sideways angle) keeps the cameras first.
            if (apply && svc.room.tiltAngles() != null) {
                val o = verticals(svc, true, who, t0, null)
                if (!failed(o)) {
                    done(o)
                    // Then the camera, where there is one, adds what the sensor can't know: the sideways angle (owner
                    // 2026-12-28: "use the built-in camera when that is available"). It needs its light on the wall.
                    if (FactoryKeystone.present(svc) && svc.lamp.lit) refineLater(svc, who)
                    return o
                }
            }
            var cameraWhy: String? = null
            if (FactoryKeystone.present(svc)) {
                val o = factory(svc, apply, who, t0)
                if (!failed(o)) return if (apply) done(o) else o
                cameraWhy = o["error"]?.toString()
                if (!svc.kinect.present) return done(verticals(svc, apply, who, t0, "the projector camera: $cameraWhy"))
                AgentLog.add("auto align: the projector camera could not measure ($cameraWhy): trying the Kinect")
            }
            fun kinectFailed(why: String) = done(verticals(svc, apply, who, t0, (cameraWhy?.let { "the projector camera: $it; " } ?: "") + "the Kinect: $why"))
            val cap = KinectRun.run(svc, 150)
            if (failed(cap)) return kinectFailed(cap["error"]?.toString() ?: "capture failed")
            val c = KinectRun.last ?: return kinectFailed("no capture")
            if (c.dots.size < 12) return kinectFailed("it placed only ${c.dots.size} of the pattern's dots: is the whole picture in its view?")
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
                ?: return kinectFailed("could not solve the picture")
            var applied: String? = null
            if (apply) {
                // "Yours": the alignment before the first auto align (or one changed by hand since the last).
                val cur = pin(svc)
                val auto = quadFile(svc, AUTO)
                if (cur != null && (quadFile(svc, MANUAL) == null || auto == null || !near(cur, auto))) saveQuad(svc, MANUAL, cur)
                val e = svc.room.edit("corners", corners(svc, r.quad), null, who)
                applied = e.error
                if (applied == null) { saveQuad(svc, AUTO, r.quad); takeOver(); svc.room.syncSoon() }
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
     * After the sides-vertical corners: the projector's camera once (its pattern ~1.5 s; a run that can't
     * measure ends when the vendor does, not after the full wait), and with its sideways angle the corners
     * square the top and bottom too. Nothing measured: the sensor's corners stay. [running] meanwhile, so
     * the button says it is still measuring and no second run starts.
     */
    private fun refineLater(svc: AgentService, who: String) {
        Thread({
            synchronized(this) { // after run() has returned and let go
                running = true
                try {
                    // The sensor's corners go on first: a wall that changes while the camera looks is not measured.
                    val before = ProjectorKeystone.current()
                    for (i in 0 until 20) { Thread.sleep(100); if (!ProjectorKeystone.current().contentEquals(before)) { Thread.sleep(500); break } }
                    val o = factory(svc, true, who, System.currentTimeMillis(), putBack = false)
                    if (Json.write(o).contains("\"error\":\"")) {
                        AgentLog.add("auto align: the camera check could not measure (${o["error"]}): the tilt sensor's corners stay")
                        mem?.let { mem = it + Json.obj("camera_check" to o["error"]?.toString()) }
                        mem?.let { m -> runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(m)) } }
                    } else done(o + Json.obj("camera_check" to "sideways angle added"))
                } catch (e: Exception) {
                    AgentLog.add("auto align: the camera check failed: ${e.message}")
                } finally { running = false }
            }
        }, "align-camera-check").apply { isDaemon = true }.start()
    }

    /**
     * An applied Auto align is this wall's alignment: the OEM auto keystone (the HY450's camera one, the
     * HY300's tilt one) is turned off, or the agent leaves the projector's corners alone and the result
     * never reaches the picture (p3 2026-11-28: `persist.sys.tpryxcrt` was 1, its own camera run gave up,
     * and the corners stayed flat whatever was aligned).
     */
    private fun takeOver() {
        val prop = if (io.github.bogdanr.polyorama.agent.Sys.H726) io.github.bogdanr.polyorama.agent.Hy450.AUTO_KEYSTONE else "persist.sys.tpryauto"
        if (io.github.bogdanr.polyorama.agent.Sys.getprop(prop) != "1") return
        if (io.github.bogdanr.polyorama.agent.Sys.H726) io.github.bogdanr.polyorama.agent.Hy450.setBoth(prop, false)
        else io.github.bogdanr.polyorama.agent.Sys.setprop(prop, "0")
        AgentLog.add("auto align: the projector's own auto keystone turned off (the alignment is ours now)")
    }

    /**
     * Puts the corners back as they were before the vendor's run and sees that they stay: its service writes
     * its own corners a few seconds after its measurement is in the log (p7 2026-11-15: a measure-only run
     * put ours back first, then the vendor's landed and stayed on a wall that had none).
     */
    private fun restore(svc: AgentService, before: IntArray) {
        var steady = 0
        repeat(12) {
            if (ProjectorKeystone.current().contentEquals(before)) steady++ else { steady = 0; ProjectorKeystone.write(svc, before) }
            if (steady >= 4) return
            Thread.sleep(600)
        }
        AgentLog.add("projector keystone: the corners did not settle back after the camera run")
    }

    /**
     * After a measure-only run nothing else puts the corners back on a wall without an alignment, and with
     * its autofocus on the vendor corrects once more when its settings are back (p7: its corners landed
     * again after [restore] had seen them steady for 2 s). Watches for [WATCH_MS] and puts [before] back,
     * a few times at most: someone setting corners by hand meanwhile is not fought.
     */
    private fun keepRestored(svc: AgentService, before: IntArray) {
        Thread({
            var puts = 0
            val end = System.currentTimeMillis() + WATCH_MS
            while (System.currentTimeMillis() < end && puts < 3) {
                runCatching { Thread.sleep(1000) }
                if (running || FactoryKeystone.running) return@Thread // another run owns the corners now
                if (!ProjectorKeystone.current().contentEquals(before)) {
                    ProjectorKeystone.write(svc, before); puts++
                    AgentLog.add("projector keystone: the vendor set its corners again ${(WATCH_MS - (end - System.currentTimeMillis())) / 1000} s after the camera run: put back")
                }
            }
        }, "keystone-restore").apply { isDaemon = true }.start()
    }
    private const val WATCH_MS = 40_000L

    /**
     * No Kinect: the projector's own camera keystone (owner 2026-11-09: "like the projector does out of the
     * box"), run once on demand, then kept as this wall's alignment like a Kinect result. It squares the
     * picture by the tilt sensor and the camera; a result that is not a sane picture is put back.
     */
    /** The edit's arguments. */
    private fun corners(svc: AgentService, q: List<Pair<Double, Double>>): Map<String, String> {
        val a = mutableMapOf("unit" to svc.store.unitId, "c" to q.joinToString(",") { "%.4f,%.4f".format(java.util.Locale.US, it.first, it.second) })
        return a
    }

    /**
     * Which way the camera's up/down angle points: hung from the ceiling the camera's up is the room's down
     * (p1 2026-11-10), and p2's recovered firmware flips it again. The tilt sensor knows which way is down;
     * too level to tell: the mount.
     */
    private fun cameraPitch(duY: Double, ceiling: Boolean, sensorElev: Double?): Double {
        if (sensorElev != null && Math.abs(sensorElev) >= 2.0 && Math.abs(duY) >= 1.0)
            return if (Math.signum(sensorElev) == Math.signum(duY)) duY else -duY
        return if (ceiling) -duY else duY
    }

    /**
     * No Kinect: the projector's own camera measures the wall (owner 2026-11-09: "like the projector does
     * out of the box"), and our keystone model ([AutoKeystone.cornersFacing]) makes the corners, kept as
     * this wall's alignment like a Kinect result.
     *
     * Pitch and roll come from the tilt sensor, only the sideways angle from the camera (room-auto RA2). The
     * owner's tape on p1, p2 and p7 (2026-11-15, three camera runs each at the taped pose): the tilt sensor
     * is within 1.7° of the tape; the camera's up/down angle repeats within 0.2° but is 6.6° too steep on p1,
     * 4.3° too shallow on p2 and 1.7° on p7, and its distance 12 % long, 30 % short and 2 % short. Its
     * sideways angle agrees with the tape in size and, as it reads it, in direction on all three (it used to
     * be flipped together with the up/down angle, which turned p1's the wrong way). Not on a plain wall, or
     * no steady tilt reading: the camera's up/down angle, as before.
     *
     * [apply] false only measures (RA1): the corners are back as they were and no alignment is written.
     */
    private fun factory(svc: AgentService, apply: Boolean, who: String, t0: Long, putBack: Boolean = true): Json.Obj {
        val before = ProjectorKeystone.current()
        val r = FactoryKeystone.run(svc)
        // Its own corners (sensor mixed in) never stay. After Auto align's sensor corners the keystone sync
        // puts the alignment back by itself ([putBack] false): restoring the corners from before the run
        // fought it for 7 s on p3 ("did not settle back", 2026-11-28).
        if (putBack) restore(svc, before)
        if (r.error != null) return Json.obj("error" to r.error)
        val duY = r.pitch ?: return Json.obj("error" to "the projector's camera could not measure the wall")
        val ceiling = runCatching { TvSystem.MIRRORS.getOrNull(TvSystem.getMirror()) }.getOrNull()?.endsWith("ceiling") == true
        val sensor = svc.room.sensorJson()
        val elev = sensor["elevation"] as? Double
        val camera = cameraPitch(duY, ceiling, elev)
        val tilt = svc.room.tiltAngles()
        val pitch = tilt?.first ?: camera
        val roll = tilt?.second ?: 0.0
        val yaw = r.yaw ?: 0.0
        CameraSense.doubt(yaw, camera, tilt?.let { elev })?.let { why ->
            AgentLog.add("projector camera: %s (%.1f° sideways, %.1f° up/down, the sensor %s): not used".format(why, yaw, camera, elev?.let { "%.1f°".format(it) } ?: "-"))
            return Json.obj("error" to why)
        }
        val o = svc.room.optics.let { if (ceiling) it.copy(center = -it.center) else it }
        val q = AutoKeystone.cornersFacing(pitch, yaw, o, roll) ?: listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))
        val quad = q.map { Pair(it.x, it.y) }
        fun r3(v: Double) = Math.round(v * 1000) / 1000.0
        fun out(ok: Boolean, error: String?, applied: Boolean) = Json.obj("ok" to ok, "error" to error, "applied" to applied, "source" to "projector camera",
            "pitch_deg" to r3(pitch), "pitch_from" to (if (tilt != null) "tilt sensor" else "camera"), "roll_deg" to r3(roll), "yaw_deg" to r3(yaw),
            "camera_deg" to r3(camera), "sensor_deg" to elev, "sensor_roll_deg" to (sensor["roll"] as? Double), "distance_m" to r.distMm?.let { r3(it / 1000) }, "ceiling" to ceiling,
            "quad" to quad.map { listOf(r3(it.first), r3(it.second)) }, "ms" to System.currentTimeMillis() - t0, "at" to System.currentTimeMillis())
        val line = "wall %.1f° up/down (%s; camera %.1f°), %.1f° sideways%s, %s m".format(pitch, if (tilt != null) "tilt sensor" else "camera", camera, yaw,
            if (ceiling) ", ceiling" else "", r.distMm?.let { "%.2f".format(it / 1000) } ?: "-")
        if (!apply) {
            val o2 = out(true, null, false)
            AgentLog.add("camera measure: $line")
            remember(svc, o2)
            rememberSide(svc, elev, yaw)
            keepRestored(svc, before)
            return o2
        }
        val cur = pin(svc)
        val auto = quadFile(svc, AUTO)
        if (cur != null && (quadFile(svc, MANUAL) == null || auto == null || !near(cur, auto))) saveQuad(svc, MANUAL, cur)
        val e = svc.room.edit("corners", corners(svc, quad), null, who)
        if (e.error == null) { saveQuad(svc, AUTO, quad); saveQuad(svc, CAMERA, quad); takeOver(); svc.room.syncSoon() }
        val o2 = out(e.error == null, e.error, e.error == null)
        AgentLog.add("auto align (projector camera): ${e.error ?: "applied"}: $line, in ${System.currentTimeMillis() - t0} ms")
        runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(o2)) }
        return o2
    }

    /**
     * The last resort when no camera could measure the wall (owner 2026-11-28: "for keystone we only need
     * left and right to be two parallel lines; that is the most important thing"): the tilt sensor alone
     * makes the picture's left and right edges vertical. A panel edge lands vertical on a vertical surface
     * when the plane of its rays holds the vertical, and that depends only on gravity and the lens, not on
     * the wall: so it holds across a corner, a fold or several planes, where the dots disagree (p3: the
     * vendor gave up with "NearStatus_noCamImg", the Kinect saw half the pattern). The sideways angle is not
     * known, so the top and bottom edges may still slope a little. [why] = why the cameras failed (null:
     * not tried, the fast path).
     */
    private fun verticals(svc: AgentService, apply: Boolean, who: String, t0: Long, why: String?): Json.Obj {
        if (apply) svc.room.refit()
        val tilt = svc.room.tiltAngles() ?: return Json.obj("error" to (why?.let { "$it; " } ?: "") + "the tilt sensor: not on a plain wall or no steady reading")
        // The same corners the tilt auto keystone uses, already searched by the sync thread (memoised).
        val quad = (svc.room.sidesVertical()
            ?: listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))).map { Pair(it.x, it.y) }
        fun r3(v: Double) = Math.round(v * 1000) / 1000.0
        var error: String? = null
        val tq = System.currentTimeMillis()
        if (apply) {
            val cur = pin(svc)
            val auto = quadFile(svc, AUTO)
            if (cur != null && (quadFile(svc, MANUAL) == null || auto == null || !near(cur, auto))) saveQuad(svc, MANUAL, cur)
            error = svc.room.edit("corners", corners(svc, quad), null, who).error
            if (error == null) { saveQuad(svc, AUTO, quad); saveQuad(svc, CAMERA, quad); takeOver(); svc.room.syncSoon() }
        }
        val out = Json.obj("ok" to (error == null), "error" to error, "applied" to (apply && error == null), "source" to "tilt sensor",
            "edges" to "left and right vertical", "cameras" to why, "pitch_deg" to r3(tilt.first), "roll_deg" to r3(tilt.second),
            "quad" to quad.map { listOf(r3(it.first), r3(it.second)) }, "ms" to System.currentTimeMillis() - t0, "at" to System.currentTimeMillis())
        AgentLog.add("auto align (tilt sensor, sides vertical): ${error ?: if (apply) "applied" else "measured"}: %.1f° up/down, %.1f° roll, corners %d ms, edit %d ms%s".format(
            tilt.first, tilt.second, tq - t0, System.currentTimeMillis() - tq, why?.let { "; cameras: $it" } ?: ""))
        if (apply) runCatching { java.io.File(svc.filesDir, FILE).writeText(Json.write(out)) }
        return out
    }

    // ---- Yours vs auto ------------------------------------------------------------------------

    private const val MANUAL = "align_manual.txt"
    private const val AUTO = "align_auto.txt"
    /** The corners the projector camera's angles made (not the Kinect's): they must not teach the tilt sensor. */
    private const val CAMERA = "align_camera.txt"
    private const val MEASURES = "camera_measures.jsonl"
    private const val MEASURES_KEPT = 20

    /** [pins] (TL, TR, BR, BL) are what the projector camera's own angles made: no hand alignment. */
    fun fromCamera(svc: AgentService, pins: List<Pt>): Boolean =
        quadFile(svc, CAMERA)?.let { near(pins.map { p -> Pair(p.x, p.y) }, it) } == true

    /** Measure-only runs, oldest first (the last [MEASURES_KEPT]): how well the camera repeats and how far it is from the tilt sensor. */
    fun measures(svc: AgentService): Any = Json.Raw("[" + runCatching { java.io.File(svc.filesDir, MEASURES).readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList()).joinToString(",") + "]")

    /**
     * The camera's sideways angle for the 3D plan (room-auto RA3): the median of the measure-only runs taken
     * at the pose the projector has now (tilt within [SAME_POSE_DEG] of [elevation]; one run in five on p7 was
     * 3° off, and runs from before a move say nothing). Null: no run at this pose. The camera's distance is
     * left out on purpose: 12 % long on p1 and 30 % short on p2 against the tape (2026-11-15).
     */
    fun side(svc: AgentService, elevation: Double?): Json.Obj? {
        elevation ?: return null
        val runs = runCatching { java.io.File(svc.filesDir, SIDES).readLines() }.getOrDefault(emptyList())
            .mapNotNull { l -> l.split(' ').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 3 } }
            .filter { Math.abs(it[1] - elevation) <= SAME_POSE_DEG }
        if (runs.isEmpty()) return null
        val yaws = runs.map { it[2] }.sorted()
        val median = if (yaws.size % 2 == 1) yaws[yaws.size / 2] else (yaws[yaws.size / 2 - 1] + yaws[yaws.size / 2]) / 2
        return Json.obj("yaw_deg" to Math.round(median * 10) / 10.0, "runs" to runs.size,
            "spread_deg" to Math.round((yaws.last() - yaws.first()) * 10) / 10.0, "at" to runs.maxOf { it[0] }.toLong())
    }
    /**
     * The 3D plan asks a camera unit for its sideways angle (room-auto RA3): up to [PLAN_RUNS] measure-only
     * runs at the pose it has now, by themselves, one after the other (about 15 s of patterns each; the
     * corners are put back, nothing is written). Refused, with the reason, when it can't or needn't.
     */
    fun measureForPlan(svc: AgentService, who: String): Json.Obj {
        fun no(why: String) = Json.obj("started" to false, "why" to why)
        unavailable(svc)?.let { return no(it) }
        if (!FactoryKeystone.present(svc)) return no("the Kinect measures this wall")
        if (running || planRuns) return no("a measurement is running")
        if (!svc.lamp.lit) return no("the lamp is off")
        if (svc.room.aligning()) return no("an alignment is open")
        svc.room.tiltAngles() ?: return no("not on a plain wall")
        val elev = svc.room.sensorJson()["elevation"] as? Double ?: return no("no tilt reading")
        val have = (side(svc, elev)?.get("runs") as? Int) ?: 0
        if (have >= PLAN_RUNS) return no("measured at this pose already")
        planRuns = true
        Thread({
            try {
                for (i in have until PLAN_RUNS) {
                    if (!svc.lamp.lit || Json.write(run(svc, false, who)).contains("\"error\":\"")) break
                    Thread.sleep(1500)
                }
            } catch (_: Exception) {
            } finally { planRuns = false }
        }, "plan-measure").apply { isDaemon = true }.start()
        AgentLog.add("camera measure for the 3D plan: ${PLAN_RUNS - have} runs, asked by $who")
        return Json.obj("started" to true, "runs" to PLAN_RUNS - have)
    }
    @Volatile private var planRuns = false
    private const val PLAN_RUNS = 3
    private const val SIDES = "camera_sides.txt"
    /** p7's tilt sensor reads 1.3° steeper hot in the dark than with the lamp on (2026-11-15); a re-aim is more than this. */
    private const val SAME_POSE_DEG = 2.0

    /** One line per measure-only run: time, the tilt sensor's elevation then, the camera's sideways angle. */
    private fun rememberSide(svc: AgentService, elevation: Double?, yaw: Double) = runCatching {
        elevation ?: return@runCatching
        val f = java.io.File(svc.filesDir, SIDES)
        val old = if (f.isFile) f.readLines().filter { it.isNotBlank() } else emptyList()
        f.writeText((old + "%d %.2f %.3f".format(java.util.Locale.US, System.currentTimeMillis(), elevation, yaw)).takeLast(MEASURES_KEPT).joinToString("\n") + "\n")
    }

    private fun remember(svc: AgentService, o: Json.Obj) = runCatching {
        val f = java.io.File(svc.filesDir, MEASURES)
        val old = if (f.isFile) f.readLines().filter { it.isNotBlank() } else emptyList()
        f.writeText((old + Json.write(o)).takeLast(MEASURES_KEPT).joinToString("\n") + "\n")
    }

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
     * Puts "mine" or "auto" on the wall to compare them: one edit each, and the history keeps no second copy of
     * either (both are already in it).
     */
    fun compare(svc: AgentService, which: String, who: String): Json.Obj {
        val q = quadFile(svc, if (which == "auto") AUTO else MANUAL) ?: return Json.obj("error" to "nothing to compare yet: run Auto align first")
        val a = mutableMapOf("unit" to svc.store.unitId, "c" to q.joinToString(",") { "%.4f,%.4f".format(java.util.Locale.US, it.first, it.second) })
        val e = svc.room.edit("corners", a, null, who)
        return Json.obj("ok" to (e.error == null), "error" to e.error, "showing" to showing(svc))
    }
}
