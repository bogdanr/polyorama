package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.core.room.ProjectorColors
import io.github.bogdanr.polyorama.agent.launcher.Design
import android.content.Context
import io.github.bogdanr.polyorama.agent.scene.ScenePlacement as Placement
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.Rooms
import io.github.bogdanr.polyorama.core.cluster.Walls
import io.github.bogdanr.polyorama.core.room.Advanced
import io.github.bogdanr.polyorama.core.room.Arrange
import io.github.bogdanr.polyorama.core.room.Face
import io.github.bogdanr.polyorama.core.room.Shape
import io.github.bogdanr.polyorama.core.room.Pt
import io.github.bogdanr.polyorama.core.room.Role
import io.github.bogdanr.polyorama.core.room.Warp
import io.github.bogdanr.polyorama.core.room.Dir
import io.github.bogdanr.polyorama.core.room.Geometry
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.room.Pose
import io.github.bogdanr.polyorama.core.room.PoseClassifier
import io.github.bogdanr.polyorama.core.room.PoseFilter
import io.github.bogdanr.polyorama.core.room.PoseSensor
import io.github.bogdanr.polyorama.core.room.Room
import io.github.bogdanr.polyorama.core.room.PlannerImport
import io.github.bogdanr.polyorama.core.room.RoomPlan
import io.github.bogdanr.polyorama.core.room.Surface
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The room on this unit (room plan v7; home + rooms v3): where every projector points, shared
 * through the cluster document, plus this unit's tilt sensor.
 *
 *  - `room.<id>`: what people chose for one room ([Room.encode]); `pose.<unit>`: what each unit's
 *    sensor says ("off" = detection switched off on that unit). Every unit resolves the same
 *    room from them. A home has 1..N rooms; each unit works on the room it belongs to.
 *  - `rooms`: the ordered room ids of the home.
 *  - `room.setup.<id>`: a setup screen is open somewhere; every wall of that room then shows its
 *    number tag.
 *
 * The sensor: only [PoseSensor.PATH], read only. Nothing here writes to the sensor or to
 * `sensor_offset` (README "Firmware facts and safety").
 */
class RoomService(private val svc: AgentService) {
    private val prefs = svc.getSharedPreferences("agent", Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var running = true
    private val filter = PoseFilter()
    val history = RoomHistory(File(svc.filesDir, "room_history.txt"))

    /** Last raw reading (x, y, z counts), for the API. */
    @Volatile var raw: DoubleArray? = null
        private set
    @Volatile var sensorError: String? = null
        private set

    /** This unit's stable pose (null until it has held for a few seconds, or no sensor). */
    val pose: Pose? get() = filter.pose

    var detect: Boolean
        get() = prefs.getBoolean(PREF_DETECT, true)
        set(v) {
            val e = prefs.edit().putBoolean(PREF_DETECT, v)
            if (v && !detect) e.putBoolean(PREF_MIRROR_PIN, false) // back to automatic: the mirror too
            e.apply()
            publishPose()
        }

    /** The user chose the projection mode (front/rear/ceiling) himself: the sensor leaves it alone. */
    fun pinMirror() = prefs.edit().putBoolean(PREF_MIRROR_PIN, true).apply()

    val mirrorPinned get() = prefs.getBoolean(PREF_MIRROR_PIN, false)

    fun onChange(l: () -> Unit) { listeners += l }
    fun offChange(l: () -> Unit) { listeners -= l }

    fun start() {
        for (r in rooms()) setupFocus(r) // what is there now is left over from before the start ([SetupSession])
        svc.store.onChange { es ->
            val my = myRoom()
            // History holds rooms that were kept: not every step inside a live tuning session (the owner
            // toggled, reset and restored in one session and got a dozen entries, 2026-11-05). "Keep"
            // records the session's result ([tuning]); "Revert" records nothing.
            if (es.any { it.key == Keys.room(my) } && liveSession(my) == null) history.record(svc.store.doc.get(Keys.room(my)))
            if (es.any { it.key.startsWith(Keys.ROOM) || it.key.startsWith(Keys.POSE) || it.key.startsWith(Keys.MEMBER) || it.key.startsWith(Keys.ROOM_KEYSTONE) || it.key == Keys.ROOMS }) changed()
        }
        publishPose()
        publishColors()
        // Built now (on the boot thread), so the launcher's first frame needs no wait (fast start).
        try { heldByHand(geometry(myRoom())); mesh() } catch (e: Exception) { AgentLog.add("room: mesh: ${e.message}") }
        thread(name = "room-pose", isDaemon = true) { loop() }
        thread(name = "room-keystone", isDaemon = true) {
            while (running) { try { publishKeystone() } catch (_: Exception) {}; Thread.sleep(10_000) }
        }
        thread(name = "room-keystone-sync", isDaemon = true) {
            while (running) {
                try { syncKeystone() } catch (e: Exception) { CrashLog.caught("keystone sync", e) }
                try { alignInFront() } catch (e: Exception) { CrashLog.caught("align in front", e) }
                Thread.sleep(if (ProjectorKeystone.live && svc.power.interactive && !Dark.on) SYNC_LIVE_MS else SYNC_MS)
            }
        }
    }

    fun stop() { running = false }

    /** The accelerometer model (HY450 boards differ: [PoseSensor.chipAxes]); null = unknown. */
    private val chip: Int? by lazy { runCatching { File(PoseSensor.TYPE_PATH).readText().trim().toInt() }.getOrNull() }

    // Softwinner / AOSP-TV firmware (e.g. p10, h713m) has no `prj343x/xyz_data` sysfs node: the
    // accelerometer (msa3s02) reports only through the Android sensor HAL. Read it there instead,
    // mapped into the pipeline frame (gravity on -z at level, +y = lens up). The map x=ax, y=-ay,
    // z=-az was measured on p10 at rest (HAL -0.06,-2.94,9.22 m/s² -> elevation +17.6°, roll 0°,
    // ~1 g -> front wall), matching the HY300's lens mount. Signs confirmed by a tilt test.
    private val halSensor: Boolean = !File(PoseSensor.PATH).exists()
    @Volatile private var halXyz: DoubleArray? = null
    @Volatile private var halName: String? = null

    private fun startHalSensor() {
        val sm = svc.getSystemService(Context.SENSOR_SERVICE) as? android.hardware.SensorManager
        val s = sm?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
        if (sm == null || s == null) { sensorError = "no accelerometer (HAL)"; AgentLog.add("room: no HAL accelerometer"); return }
        halName = s.name
        val k: Double = PoseClassifier.ONE_G.toDouble() / 9.80665
        sm.registerListener(object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                val a = e.values
                halXyz = doubleArrayOf(a[0].toDouble() * k, -a[1].toDouble() * k, -a[2].toDouble() * k)
            }
            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        }, s, android.hardware.SensorManager.SENSOR_DELAY_UI)
        AgentLog.add("room: sensor via HAL (${s.name})")
    }

    private fun loop() {
        val f = File(PoseSensor.PATH)
        if (halSensor) startHalSensor()
        var logged = false
        while (running) {
            try {
                // The HY450's chip sits turned around the lens axis: upright it reads z +1 g, the
                // HY300's -1 g (p4 upright read "upside down", 2026-11-02). Turn it to the HY300's axes.
                // The HY300 Pro+ reads the same way (p9 by hand, 2026-11-18): [Sys.HY450], not [Sys.H726].
                // On HAL-only firmware the reading is already mapped in [startHalSensor].
                val v = if (halSensor) halXyz?.copyOf()
                        else PoseFilter.parse(f.readText())?.let { if (Sys.HY450) PoseSensor.chipAxes(chip, doubleArrayOf(-it[0], it[1], -it[2])) else it }
                if (v != null) {
                    raw = v
                    sensorError = null
                    val before = filter.pose
                    if (filter.feed(v[0], v[1], v[2], android.os.SystemClock.elapsedRealtime())) {
                        AgentLog.add("room: pose ${filter.pose?.encode()} (xyz ${v.joinToString(",") { it.toInt().toString() }})")
                        publishPose()
                        followFlip(before, filter.pose)
                        if (before != null) bumped()
                    }
                }
            } catch (e: Exception) {
                sensorError = "${e.javaClass.simpleName}: ${e.message}"
                if (!logged) { AgentLog.add("room: sensor: $sensorError"); logged = true }
            }
            // Lamp off (awake, fan stopped): as slow as asleep, every wake-up is heat (DarkCpu).
            Thread.sleep(if (svc.power.interactive && !Dark.on) PoseSensor.AWAKE_MS else PoseSensor.SLEEP_MS)
        }
    }

    /**
     * Hung upside down / put back upright while running: the picture follows (front <-> ceiling,
     * rear <-> rear ceiling), unless detection is off or the user pinned the mode. Only on a
     * change seen here, never on the first pose after start: an install or a reboot never flips a
     * unit that is already set up.
     */
    private fun followFlip(before: Pose?, now: Pose?) {
        if (before == null || now == null || before.upsideDown == now.upsideDown) return
        if (!detect || mirrorPinned) return
        try {
            val cur = TvSystem.MIRRORS.getOrNull(TvSystem.getMirror()) ?: return
            val rear = cur.startsWith("rear")
            val want = if (now.upsideDown) (if (rear) "rear_ceiling" else "ceiling") else (if (rear) "rear" else "front")
            if (want == cur) return
            TvSystem.setMirror(TvSystem.MIRRORS.indexOf(want))
            if (Sys.getprop("persist.sys.tpryauto") == "1") Sys.exec("am", "broadcast", "-a", "android.intent.projective_mode")
            AgentLog.add("room: mirror $cur -> $want (upside down: ${now.upsideDown})")
        } catch (e: Exception) {
            AgentLog.add("room: mirror: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * The projector moved on its own (sensor): its fine-tuning gets "check alignment" (plan v8
     * D5.6). Nothing is corrected automatically, nothing is dropped either: the picture and the
     * projector's keystone keep the alignment until the owner accepts or changes it ([Mapping.inUse]).
     */
    private fun bumped() {
        val me = svc.store.unitId
        val room = myRoom()
        val cur = geometry(room).room
        val next = Advanced.bump(cur, me)
        if (next == cur) return
        synchronized(this) { save(next, cur, room, "bump", "sensor") }
        AgentLog.add("room: moved while fine-tuned: check alignment")
    }

    // ---- The projector's keystone follows the fine-tuning (plan alignment-keystone-v1 A1) -------

    /** The projector's corners are the ones we wrote: they are the fine-tuning, drawn through by [mesh]. */
    fun keystoneOurs(): Boolean {
        val mine = prefs.getString(PREF_KS_OURS, null) ?: return false
        return mine == ProjectorKeystone.current().joinToString(",")
    }

    // ---- Our auto keystone from the tilt sensor (plan alignment-keystone-v1 A2) ----------------

    /** On by default; a hand alignment always wins over it. */
    var autoKeystone: Boolean
        get() = prefs.getBoolean(PREF_AUTO_KS, true)
        set(v) { prefs.edit().putBoolean(PREF_AUTO_KS, v).apply(); syncWant = null }

    /** This projector's lens. */
    val optics get() = io.github.bogdanr.polyorama.core.room.AutoKeystone.let { if (Sys.HY350_MAX) it.HY350 else if (Sys.HY450C) it.HY450C else if (Sys.H726) it.HY450 else it.HY300 }

    /** Smoothed lens pitch and roll (deg; roll off its upright / upside-down zero), null until read. */
    @Volatile private var tiltNow: Pair<Double, Double>? = null

    private fun tilt() {
        val v = raw ?: return
        val (x, y, z) = Triple(v[0], v[1], v[2])
        val gs = kotlin.math.sqrt(x * x + y * y + z * z) / PoseClassifier.ONE_G
        if (gs < 0.85 || gs > 1.15) return // being moved: keep the last steady reading (p2 reads 0.93 g at rest)
        val p = PoseClassifier.elevation(x, y, z)
        val r0 = PoseClassifier.roll(x, z)
        val r = if (kotlin.math.abs(r0) > 90) (if (r0 > 0) r0 - 180 else r0 + 180) else r0
        val live = ProjectorKeystone.live
        val k = if (live) TILT_EMA_LIVE else TILT_EMA
        // Live corners: a real move is taken at once (the smoothing is for the sensor's noise at rest, and
        // lagged a lift by ~7 s on p9, owner: "maybe 10-20 seconds to correct", 2026-11-18).
        tiltNow = tiltNow?.let { (op, or) ->
            if (live && maxOf(kotlin.math.abs(p - op), kotlin.math.abs(r - or)) > TILT_SNAP) Pair(p, r)
            else Pair(op + (p - op) * k, or + (r - or) * k)
        } ?: Pair(p, r)
    }

    /** The corners our auto keystone wants now (null = flat or not for this pose), the sensor offset learned from a hand alignment taken off. */
    private fun autoTarget(): List<Pt>? = if (autoKeystone) sidesVertical() else null

    /**
     * The tilt sensor's corners (left and right edges vertical on a vertical surface), whatever the auto
     * keystone switch says; null = flat, or not on a plain wall. Memoised by [AutoKeystone.corners], and
     * kept warm every sync tick, so Auto align answers at once (it took 2.2 s of search on p3, 2026-11-28).
     */
    fun sidesVertical(): List<Pt>? {
        forgetOldLens()
        val pose = pose ?: return null
        if (pose.kind != Kind.WALL || pose.rotation != 0) return null
        val (p, r) = tiltNow ?: return null
        val o = optics.let { if (pose.upsideDown) it.copy(center = -it.center) else it }
        fun q(v: Double) = Math.round(v / TILT_STEP) * TILT_STEP
        val (hp, hr) = heldTilt(q(p - prefs.getFloat(PREF_TILT_P0, DEFAULT_P0)), q(r - prefs.getFloat(PREF_TILT_R0, DEFAULT_R0)))
        return io.github.bogdanr.polyorama.core.room.AutoKeystone.corners(hp, hr, o)
    }

    /**
     * The angles the keystone is made from: the last ones used, until the projector has really been
     * re-aimed. Where a keystone write reloads the display (an H713 without root) the agent restarts with
     * it, and its first reading after the restart landed one [TILT_STEP] beside the one before: p9 wrote
     * two almost equal corner sets in turn, a display restart every minute or two, until the projector
     * powered itself off (2026-11-18). A change below [TILT_HOLD] keeps the angles in use; they are kept
     * across restarts. An H713 that sets its corners live holds only [TILT_HOLD_LIVE] (each write is 16
     * persistent props: not on every flicker of the sensor); the H726 follows every step.
     */
    private fun heldTilt(p: Double, r: Double): Pair<Double, Double> {
        if (Sys.H726) return Pair(p, r)
        val hold = if (ProjectorKeystone.live) TILT_HOLD_LIVE else TILT_HOLD
        val hp = prefs.getFloat(PREF_TILT_HELD_P, Float.NaN).toDouble()
        val hr = prefs.getFloat(PREF_TILT_HELD_R, Float.NaN).toDouble()
        if (!hp.isNaN() && !hr.isNaN() && kotlin.math.abs(p - hp) < hold && kotlin.math.abs(r - hr) < hold) return Pair(hp, hr)
        prefs.edit().putFloat(PREF_TILT_HELD_P, p.toFloat()).putFloat(PREF_TILT_HELD_R, r.toFloat()).apply()
        AgentLog.add("keystone: tilt %.1f°, %.1f° (was %s)".format(p, r, if (hp.isNaN()) "none" else "%.1f°, %.1f°".format(hp, hr)))
        return Pair(p, r)
    }

    /**
     * The lens pitch and roll our keystone works from (deg, the learned sensor offset taken off). Null: not
     * read yet, or not a plain wall (ceiling, floor, on its side), where the sensor can't say what is upright.
     */
    fun tiltAngles(): Pair<Double, Double>? {
        forgetOldLens()
        val pose = pose ?: return null
        if (pose.kind != Kind.WALL || pose.rotation != 0) return null
        val (p, r) = tiltNow ?: return null
        return Pair(p - prefs.getFloat(PREF_TILT_P0, DEFAULT_P0), r - prefs.getFloat(PREF_TILT_R0, DEFAULT_R0))
    }

    /**
     * What this projector can say about how it sits, for the 3D plan (room-auto RA3): the pose and the lens
     * angles from the tilt sensor, the lens figures, and the camera's sideways angle to its wall when it was
     * measured at this pose. Where it stands along the wall, how high, and which wall: nothing here knows.
     */
    fun measuredJson(): Json.Obj {
        fun r1(v: Double) = Math.round(v * 10) / 10.0
        val v = raw
        return Json.obj(
            "unit" to svc.store.unitId,
            "model" to (if (Sys.H726) "hy450" else "hy300"),
            // The 3D plan's catalog entry for this projector (`model` stays the family: older plans read it).
            "plan_model" to (if (Sys.HY350_MAX) "hy350max" else if (Sys.H726) "hy450max" else "hy300"),
            "pose" to pose?.let { Json.obj("kind" to it.kind.id, "rotation" to it.rotation, "upside_down" to it.upsideDown) },
            "tilt" to tiltAngles()?.let { Json.obj("pitch_deg" to r1(it.first), "roll_deg" to r1(it.second)) },
            "lens" to optics.let { Json.obj("throw_ratio" to it.throwRatio, "center" to it.center) },
            "camera" to io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.side(svc, v?.let { PoseClassifier.elevation(it[0], it[1], it[2]) }),
        )
    }

    /** Offsets learned with the HY450's guessed lens (before 2026-11-15) are dropped once: they were the lens's error, not the sensor's. */
    private fun forgetOldLens() {
        if (!Sys.H726 || prefs.getInt(PREF_TILT_LENS, 1) >= 2) return
        prefs.edit().remove(PREF_TILT_P0).remove(PREF_TILT_R0).remove(PREF_TILT_FROM).putInt(PREF_TILT_LENS, 2).apply()
        AgentLog.add("keystone: tilt sensor offset reset (measured HY450 lens)")
    }

    /** A hand alignment the projector now holds: the angles it stands for, minus the sensor's, is the sensor's offset. */
    private fun learnTilt(pins: List<Pt>) {
        forgetOldLens()
        // "3:" = the HY450's measured lens (2026-11-15): what the old lens figures taught is taught again.
        val key = "3:" + pins.joinToString(";") { "%.4f,%.4f".format(it.x, it.y) }
        if (prefs.getString(PREF_TILT_FROM, null) == key) return // this alignment taught already
        prefs.edit().putString(PREF_TILT_FROM, key).apply()
        // Corners made from the projector camera's angles say what the camera read, not where the sensor sits:
        // they "taught" p2 -3.4° and p7 -4.9° while the tape put both sensors within 1° (2026-11-15).
        if (io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.fromCamera(svc, pins)) return
        val (p, r) = tiltNow ?: return
        val up = pose?.upsideDown == true
        val f = io.github.bogdanr.polyorama.core.room.AutoKeystone.implied(pins, optics.let { if (up) it.copy(center = -it.center) else it })
        // Only a plain keystone teaches: a hand alignment that also fits the picture to the room's edges doesn't.
        if (f.error > 1e-4 || kotlin.math.abs(f.yaw) > 3) { AgentLog.add("keystone: alignment not plain keystone, sensor offset kept (fit $f)"); return }
        // Far beyond a crooked sensor and the lens figures' error: the alignment did more than keystone.
        val dp = (p - f.pitch).takeIf { kotlin.math.abs(it) <= MAX_TILT_OFFSET }
        val dr = (r - f.roll).takeIf { kotlin.math.abs(it) <= MAX_TILT_OFFSET }
        val e = prefs.edit()
        dp?.let { e.putFloat(PREF_TILT_P0, it.toFloat()) }
        dr?.let { e.putFloat(PREF_TILT_R0, it.toFloat()) }
        e.apply()
        AgentLog.add("keystone: tilt sensor offset from the alignment: pitch ${dp?.let { "%.1f°".format(it) } ?: "kept (%.1f° too far)".format(p - f.pitch)}, roll ${dr?.let { "%.1f°".format(it) } ?: "kept (%.1f° too far)".format(r - f.roll)}")
    }

    /**
     * Auto keystone on and the projector really re-aimed since its hand alignment: the alignment is turned
     * off (kept, turning fine-tuning on brings it back) and the tilt sensor squares the picture, as the
     * vendor's own auto keystone does (owner 2026-11-18, p9 laser-aligned pointing up, then put level: the
     * picture "came back crooked"; "don't we have a switch for autokeystone?"). Auto keystone off: the
     * alignment always stays. A move is measured, never inferred: the sensor's angles when this alignment
     * was first seen are its reference, and only a change of [REAIM_DEG] from them, held for [REAIM_MS]
     * (not while being carried), counts; sensor offsets play no part (on walls aligned by camera they were
     * never learned). Only a plain keystone alignment; one that also fits the picture to the room (seams,
     * edges) is left alone. Turned back on by hand, it stays at that aim (the reference moves there).
     */
    private fun setAsideIfReaimed(room: String, g: Geometry, manual: List<Pt>): Boolean {
        if (!autoKeystone) { reaimSince = 0; return false }
        val pose = pose ?: return false
        if (pose.kind != Kind.WALL || pose.rotation != 0) return false
        val (p, r) = tiltNow ?: return false
        val key = manual.joinToString(";") { "%.4f,%.4f".format(java.util.Locale.US, it.x, it.y) }
        val ref = prefs.getString(PREF_REAIM, null)?.split("@")?.takeIf { it.size == 3 && it[0] == key }
        if (ref == null) { prefs.edit().putString(PREF_REAIM, "$key@$p@$r").apply(); reaimSince = 0; return false }
        val (rp, rr) = ref[1].toDouble() to ref[2].toDouble()
        if (kotlin.math.abs(p - rp) < REAIM_DEG && kotlin.math.abs(r - rr) < REAIM_DEG) { reaimSince = 0; return false }
        val f = io.github.bogdanr.polyorama.core.room.AutoKeystone.implied(manual, optics.let { if (pose.upsideDown) it.copy(center = -it.center) else it })
        if (f.error > 1e-4 || kotlin.math.abs(f.yaw) > 3) return false
        val t = android.os.SystemClock.elapsedRealtime()
        if (reaimSince == 0L) { reaimSince = t; return false }
        if (t - reaimSince < REAIM_MS) return false
        reaimSince = 0
        val cur = g.room
        val next = io.github.bogdanr.polyorama.core.room.Advanced.tune(cur, g, svc.store.unitId, false, keystone())
        if (next == cur) return false
        prefs.edit().putString(PREF_REAIM, "$key@$p@$r").apply()
        synchronized(this) { save(next, cur, room, "reaim", "sensor") }
        AgentLog.add("keystone: re-aimed (sensor pitch %.1f° -> %.1f°, roll %.1f° -> %.1f°): hand alignment off, auto keystone takes over".format(rp, p, rr, r))
        syncSoon()
        return true
    }
    private var reaimSince = 0L

    /** Re-read and apply without waiting for the reading to settle (the HY300 still waits for its screen). */
    fun syncSoon() { syncWant = null; syncSince = 0; soon = true }
    @Volatile private var soon = false

    /** What the projector's corners follow now: "alignment" (by hand), "tilt" (our auto keystone), or null (not ours). */
    fun keystoneSource(): String? {
        if (!keystoneOurs()) return null
        return if (heldByHand(geometry(myRoom()))) "alignment" else "tilt"
    }

    /**
     * The corners the projector holds from us were a hand alignment's (not the tilt sensor's). Recorded
     * when they are written: the room alone can't tell once that alignment is turned off or squared
     * again, and corners taken for the tilt sensor's were left on the wall (owner, p1, 2026-11-15).
     * Corners from before it was recorded: what the room says.
     */
    private fun heldByHand(g: Geometry): Boolean {
        if (!keystoneOurs()) return false
        val from = prefs.getString(PREF_KS_FROM, null)
            ?: (if (squaring(g, g.room.mapping)) FROM_TILT else FROM_HAND).also { prefs.edit().putString(PREF_KS_FROM, it).apply() }
        return from == FROM_HAND
    }

    /** No whole-picture pin of the owner's on this unit (faces only, or nothing): the tilt sensor squares the picture. */
    private fun squaring(g: Geometry, mapping: io.github.bogdanr.polyorama.core.room.Mapping): Boolean {
        val me = svc.store.unitId
        val tuned = mapping.inUse(g, me, keystone().ifEmpty { null })
        val pin = mapping.calib(me)?.takeIf { tuned }?.pin(io.github.bogdanr.polyorama.core.room.Pin.WHOLE)
        return pin == null || pin.pts == Warp.wholePin(0).pts
    }

    /** Status for the projector card: our auto keystone and what it reads. */
    fun autoJson(): Json.Obj = Json.obj(
        "lens" to optics.let { Json.obj("throw_ratio" to it.throwRatio, "center" to it.center) },
        "on" to autoKeystone,
        "pitch" to tiltNow?.first?.let { Math.round(it * 10) / 10.0 },
        "roll" to tiltNow?.second?.let { Math.round(it * 10) / 10.0 },
        "offset_pitch" to prefs.getFloat(PREF_TILT_P0, DEFAULT_P0).toDouble(),
        "offset_roll" to prefs.getFloat(PREF_TILT_R0, DEFAULT_R0).toDouble(),
        // What it would set (also while a hand alignment wins), TL, TR, BR, BL on the panel.
        "corners" to autoTarget()?.map { listOf(Math.round(it.x * 1000) / 1000.0, Math.round(it.y * 1000) / 1000.0) },
    )

    /** This unit's whole picture (with a corner being dragged) still fits inside the projector's corners; squared by the tilt sensor: its faces do. */
    private fun insideProjector(g: Geometry): Boolean {
        val me = svc.store.unitId
        val mapping = liveMapping(g)
        val spot = g.room.spot(me) ?: return true
        // A hand alignment's corners square nothing: with the alignment off they have to go.
        if (squaring(g, mapping)) return !heldByHand(g) && Warp.mayBeSquared(g, mapping, me, ProjectorKeystone.quad(ProjectorKeystone.current()), keystone().ifEmpty { null })
        val c = mapping.calib(me)?.takeIf { it.tuned }?.pin(io.github.bogdanr.polyorama.core.room.Pin.WHOLE)
        val q = c?.corners ?: Warp.defaultCorners(spot.rotation)
        val undo = io.github.bogdanr.polyorama.core.room.Homography.inverse(ProjectorKeystone.quad(ProjectorKeystone.current())) ?: return false
        return q.map(undo).all { it.x in -INSIDE_EPS..1 + INSIDE_EPS && it.y in -INSIDE_EPS..1 + INSIDE_EPS }
    }

    /** The room's mapping, or the corner drag being previewed. */
    private fun liveMapping(g: Geometry) =
        preview?.takeIf { (at, _) -> android.os.SystemClock.elapsedRealtime() - at < PREVIEW_MS }?.second?.mapping ?: g.room.mapping

    private var syncWant: String? = null
    private var syncSince = 0L
    private var syncFailed: Pair<String, Long>? = null

    /**
     * Whole-picture corners go to the projector's own keystone, so video, photos and other apps
     * follow the alignment too; our scenes draw through its inverse ([Warp.mesh]). Automatic: a
     * target that has been steady for a while is written: live on the HY450 and a rooted HY300; an
     * HY300 without root reloads its display (~20 s black), so it waits until the alignment screen is closed.
     * Never fights: the OEM auto keystone on, or corners someone set in the OEM menu, are left alone.
     */
    private fun syncKeystone() {
        // The OEM auto keystone would fight ours: someone turned it on in the OEM menu, leave it all alone.
        val oemAuto = Sys.getprop(if (Sys.H726) Hy450.AUTO_KEYSTONE else "persist.sys.tpryauto") == "1"
        // The tilt is read anyway: Auto align's last resort needs it on a wall whose OEM auto is on (p3 2026-11-28).
        if (oemAuto) { tilt(); runCatching { sidesVertical() }; return }
        val room = myRoom()
        val g = geometry(room)
        val ours = keystoneOurs()
        // Read every tick, so corners written by an older build are told apart before the room changes.
        val held = heldByHand(g)
        val now = ProjectorKeystone.current()
        val aligning = setupFocus(room) != null
        val manual = Warp.keystoneTarget(g, g.room.mapping, svc.store.unitId, keystone().ifEmpty { null })
        tilt()
        runCatching { sidesVertical() } // warm for Auto align (memoised: free while the tilt holds)
        // The built-in camera after a move (CH7, off by default): focus and the sideways angle, once it rests.
        io.github.bogdanr.polyorama.agent.camkey.AfterMove.tick(svc, tiltNow)
        if (!aligning && manual != null && setAsideIfReaimed(room, g, manual)) return // next tick: the room without it
        // Faces the owner placed (boxes) keep their spot: squared only while they all stay inside the picture.
        val target = if (!aligning) manual ?: autoTarget()?.takeIf { Warp.mayBeSquared(g, g.room.mapping, svc.store.unitId, it, keystone().ifEmpty { null }) }
            else {
                // While the alignment screen is open our warp shows the drag, inside what the projector's
                // corners leave. A corner going beyond them (or "Square again") needs the whole panel back:
                // flat at once. The projector takes the new corners after the screen closes.
                if (!ours || insideProjector(g)) { syncWant = null; return }
                // The hand alignment was turned off (or squared again) and the projector still holds it:
                // straight to what the picture is without it, the tilt sensor's corners.
                if (held && squaring(g, liveMapping(g))) autoTarget()?.takeIf { Warp.mayBeSquared(g, g.room.mapping, svc.store.unitId, it, keystone().ifEmpty { null }) }
                else null
            }
        // Just started: no sensor reading yet. Keep the corners as they are rather than flat for a moment (p9
        // went flat for 4 s on every agent start once corners were written live, 2026-11-18).
        if (target == null && !aligning && autoKeystone && (tiltNow == null || pose == null) && sensorError == null) return
        val byHand = manual != null && target == manual
        // A hand alignment that is no longer in use doesn't wait for a drag to rest: it leaves at once.
        val handover = held && squaring(g, g.room.mapping)
        val want = ProjectorKeystone.native(target)
        if (want.contentEquals(now)) {
            syncWant = null
            if (ours && target != null) (if (byHand) FROM_HAND else FROM_TILT).let { if (prefs.getString(PREF_KS_FROM, null) != it) { prefs.edit().putString(PREF_KS_FROM, it).apply(); changed() } }
            // Already holding a hand alignment from before A2: learn the sensor offset from it once.
            if (byHand && tiltNow != null) learnTilt(manual!!)
            return
        }
        if (target == null && !ours) return // someone else's corners (or already flat): not ours to undo
        val w = want.joinToString(",")
        val t = android.os.SystemClock.elapsedRealtime()
        if (w != syncWant) { syncWant = w; syncSince = t; if (!soon) return }
        soon = false
        val steady = if (aligning || handover) SYNC_STEADY_ALIGN_MS else if (ProjectorKeystone.live) SYNC_STEADY_LIVE_MS else SYNC_STEADY_MS
        if (t - syncSince < steady) return
        syncFailed?.let { (f, at) -> if (f == w && t - at < SYNC_RETRY_MS) return }
        // The digest the fine-tuning was made on, before our corners change the OEM props.
        if (!ours) prefs.edit().putString(PREF_KS_BASE, keystone()).apply()
        prefs.edit().putString(PREF_KS_OURS, w).putString(PREF_KS_FROM, if (byHand) FROM_HAND else FROM_TILT).apply()
        writing = true
        val why = try { ProjectorKeystone.write(svc, want) } finally { ks = null; writing = false }
        if (why != null) {
            syncFailed = w to t
            AgentLog.add("keystone: sync failed: $why")
            if (!ProjectorKeystone.current().contentEquals(want)) prefs.edit().remove(PREF_KS_OURS).remove(PREF_KS_FROM).apply()
        } else {
            AgentLog.add("keystone: follows the ${if (byHand) "alignment" else "tilt sensor"} (${if (target == null) "flat" else w})")
            if (byHand) learnTilt(manual!!)
            if (!aligning) kinectCheckAfterKeystone() // mid-alignment the corners move again soon
            if (target == null) prefs.edit().remove(PREF_KS_OURS).remove(PREF_KS_BASE).remove(PREF_KS_FROM).apply()
        }
        syncWant = null
        Events.publish("settings", Json.write(Json.obj("keys" to listOf("keystone"), "scope" to "unit")))
        changed()
    }

    /**
     * New projector corners move every projector pixel, so a Kinect calibrated through the old ones
     * is off: run its ~0.5 s quick check (a small miss is touched up, a big one marks it stale).
     * Once per sync, never per corner drag; after the HY300's display restart.
     */
    private fun kinectCheckAfterKeystone() {
        if (!svc.kinect.enabled) return
        thread(name = "keystone-kinect-check", isDaemon = true) {
            Thread.sleep(if (Sys.H726) 3_000L else 30_000L)
            // Right after a start the calibration may still be loading: wait for it too.
            for (i in 0 until 9) {
                val why = if (svc.kinectFx.cal == null) "not calibrated" else svc.kinectFx.startQuickCheck(why = "keystone") ?: return@thread
                if (why.contains("disabled") || why.contains("standby")) return@thread
                Thread.sleep(10_000L)
            }
            if (svc.kinectFx.cal != null) AgentLog.add("keystone: no Kinect check after the new corners")
        }
    }

    // ---- OEM keystone (read only) --------------------------------------------------------------

    @Volatile private var ks: Pair<Long, String>? = null
    /** [syncKeystone] is putting our corners on: until all are there, the props are neither ours nor anyone's. */
    @Volatile private var writing = false

    /**
     * A short digest of the OEM keystone corners (`persist.sys.keystone.*`, getprop only). A
     * fine-tuning made on another keystone is stale: someone changed it in the OEM menu.
     */
    fun keystone(): String {
        val now = android.os.SystemClock.elapsedRealtime()
        ks?.let { (t, v) -> if (now - t < 3_000) return v }
        // Corners we put there ourselves (A1) are the fine-tuning, not someone's change in the OEM menu.
        if (writing || keystoneOurs()) prefs.getString(PREF_KS_BASE, null)?.let { ks = now to it; return it }
        val v = try {
            val s = KEYSTONE_PROPS.joinToString(";") { Sys.getprop(it).orEmpty() }
            if (s.replace(";", "").isBlank()) "" else Integer.toHexString(s.hashCode())
        } catch (e: Exception) { "" }
        ks = now to v
        return v
    }

    /** The keystone digest of [unit] as it last published it (others' come through the doc). */
    private fun keystoneOf(unit: String): String? =
        if (unit == svc.store.unitId) keystone().ifEmpty { null } else svc.store.doc.get(Keys.ROOM_KEYSTONE + unit)

    private fun publishKeystone() {
        val v = keystone().ifEmpty { return }
        val k = Keys.ROOM_KEYSTONE + svc.store.unitId
        if (svc.store.doc.get(k) != v) svc.store.put(k, v, "keystone digest")
    }

    /** This unit's warp mesh for the panel, null = none needed (zero cost). Cached per input. */
    fun mesh(): FloatArray? {
        val room = myRoom()
        val g = geometry(room)
        val align = aligning(room)
        val pv = preview?.takeIf { (at, _) -> android.os.SystemClock.elapsedRealtime() - at < PREVIEW_MS }?.second
        val mapping = pv?.mapping ?: g.room.mapping
        // Corners from the tilt sensor square the picture by themselves: only faces are drawn through them.
        // A hand alignment's corners still on the projector (it was just turned off) are undone instead.
        val squared = squaring(g, mapping) && !heldByHand(g)
        val hw = if (keystoneOurs()) ProjectorKeystone.current() else null
        if (mapping.empty && !align && hw == null) return null
        val ksNow = keystone().ifEmpty { null }
        val key = svc.store.doc.get(Keys.room(room)).orEmpty() + "|" + units(room) + "|" + poses(room) + "|" + ksNow + "|" + align + "|" + hw?.joinToString(",") + "|" + squared + "|" + (if (pv != null) previewKey else null)
        meshCache?.let { (k, m) -> if (k == key) return m }
        val compute = {
            val t = System.nanoTime()
            Warp.mesh(g, mapping, svc.store.unitId, PANEL_W, PANEL_H, ksNow, force = align, projector = hw?.let(ProjectorKeystone::quad), squared = squared)
                .also { meshNs = System.nanoTime() - t }
        }
        // On the main thread (the launcher's render) the mesh is built in the background: it took
        // seconds there on p4 at a cold start and at each keystone change (fast start). The last
        // mesh stays on the wall meanwhile; the listeners re-render when the new one is ready.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            // A drag step being built now ([buildSteps]) brings its own redraw: no second build beside it.
            if (meshPending != key && !building) {
                meshPending = key
                meshPool.execute {
                    try {
                        val m = compute()
                        meshCache = key to m
                    } catch (e: Exception) { AgentLog.add("room: mesh: ${e.message}") }
                    if (meshPending == key) meshPending = null
                    for (l in listeners) try { l() } catch (_: Throwable) {}
                }
            }
            return meshCache?.second
        }
        val m = compute()
        meshCache = key to m
        return m
    }

    @Volatile private var meshPending: String? = null
    private val meshPool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "room-mesh").apply { isDaemon = true } }

    @Volatile private var meshCache: Pair<String, FloatArray?>? = null
    /** How long the last mesh's own maths took (ns): the drag log tells it from the rest of [mesh]. */
    @Volatile private var meshNs = 0L

    /**
     * The wall being aligned by hand shows the drag: the drag is drawn by our warp, which an app in front
     * hides (owner 2026-11-28, p11 under YouTube: "doesn't work at all"). Its launcher comes forward
     * when the alignment opens; the app it covered comes back when the alignment closes, now through
     * the projector's new corners. Polled by the sync loop: the session also ends by running out.
     */
    private fun alignInFront() {
        val room = myRoom()
        val on = aligning(room) && setupFocus(room) == svc.store.unitId
        if (on == alignOn) return
        alignOn = on
        if (on) {
            if (HomeActivity.current != null) return
            alignApp = io.github.bogdanr.polyorama.agent.launcher.Apps.front(svc)?.takeIf { it != svc.packageName }
            val r = svc.catalog.closeApp("alignment")
            AgentLog.add("room: aligning here: launcher in front${alignApp?.let { " (over $it)" } ?: ""}${r.error?.let { ": $it" } ?: ""}")
        } else {
            val app = alignApp ?: return
            alignApp = null
            // Only if nothing else took the wall meanwhile (a scene, another app).
            if (HomeActivity.current == null) return
            val r = svc.catalog.launchApp(app, "alignment")
            AgentLog.add("room: alignment closed: $app back${r.error?.let { " failed: $it" } ?: ""}")
        }
    }
    private var alignOn = false
    private var alignApp: String? = null

    /** A corner being dragged on this unit: the room it would make, unsaved, and when (elapsedRealtime). */
    @Volatile private var preview: Pair<Long, Room>? = null
    /** [preview]'s part of the mesh key, made once per drag step (encoding the room on every frame stalled the main thread). */
    @Volatile private var previewKey = 0
    /** Each drag step's cost on this wall: arrival to its mesh ready, the edit, the mesh's own maths (ms); logged when the drag rests. */
    private val dragMs = java.util.concurrent.ConcurrentLinkedQueue<LongArray>()

    /**
     * `POST /api/room/preview`: while a corner is dragged, this unit alone redraws with it at once,
     * nothing saved, pushed or recorded (a full edit took ~0.6 s: the lead, the store's fsync on
     * every unit, the whole room back). Letting go sends the real `corner` edit, which lands on
     * the same pins. Null = shown, else why not. Answered as soon as the corner is checked: the mesh
     * is built by one worker that always takes the newest step, so the phone's next step travels
     * while this one is built (owner 2026-11-28: "the latency is too big").
     */
    fun preview(index: Int, at: Pt): String? {
        val t0 = System.nanoTime()
        val room = myRoom()
        val g = geometry(room)
        val me = svc.store.unitId
        if (g.room.spot(me) == null) return "not in the room"
        val next = try { Advanced.moveCorner(g.room, g, me, index, at, keystone()) } catch (e: Exception) { return e.message ?: "corner" }
        val t1 = System.nanoTime()
        // A newer step replaces one not yet built: only the newest is worth drawing.
        if (stepWant.getAndSet(Step(next, t0, t1)) == null) previewPool.execute(::buildSteps)
        return null
    }

    private class Step(val room: Room, val t0: Long, val t1: Long)
    @Volatile private var building = false
    private val stepWant = java.util.concurrent.atomic.AtomicReference<Step?>(null)
    private val previewPool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "room-drag").apply { isDaemon = true } }

    /** The drag worker: builds the newest step's mesh, off the main thread, so the launcher's one redraw finds it ready. */
    private fun buildSteps() {
        while (true) {
            val st = stepWant.getAndSet(null) ?: return
            building = true
            try { synchronized(previewLock) {
                previewKey = st.room.encode().hashCode()
                preview = android.os.SystemClock.elapsedRealtime() to st.room
                meshNs = 0
                val m = try { mesh() } catch (e: Exception) { AgentLog.add("room: mesh: ${e.message}"); null }
                if (m != null) toDraw = m to st.t0
            } } finally { building = false }
            val t2 = System.nanoTime()
            dragMs.add(longArrayOf((t2 - st.t0) / 1_000_000, (st.t1 - st.t0) / 1_000_000, meshNs / 1_000_000))
            for (l in listeners) try { l() } catch (_: Throwable) {}
            // When it runs out, the saved room (with the final edit) takes over.
            previewEnd.removeCallbacksAndMessages(null)
            previewEnd.postDelayed({ preview = null; for (l in listeners) try { l() } catch (_: Throwable) {} }, PREVIEW_MS + 50)
            previewRest.removeCallbacksAndMessages(null)
            previewRest.postDelayed(::logDrag, DRAG_REST_MS)
        }
    }

    /** One line per drag (when it rests): how many steps reached this wall and what each cost it. */
    private fun logDrag() {
        val steps = generateSequence { dragMs.poll() }.toList()
        if (steps.isEmpty()) return
        fun med(i: Int) = steps.map { it[i] }.sorted()[steps.size / 2]
        val drawn = generateSequence { drawnMs.poll() }.toList().sorted()
        AgentLog.add("room: drag shown here: ${steps.size} steps built, %d ms median (the edit %d, the warp maths %d), %d ms max; drawn %d, %s".format(
            med(0), med(1), med(2), steps.maxOf { it[0] }, drawn.size,
            if (drawn.isEmpty()) "none" else "%d ms median, %d ms max from arrival".format(drawn[drawn.size / 2], drawn.last())))
    }
    private val previewLock = Any()
    /** The last drag step's mesh and its arrival (nanoTime), until a frame draws it ([meshDrawn]). */
    @Volatile private var toDraw: Pair<FloatArray, Long>? = null
    private val drawnMs = java.util.concurrent.ConcurrentLinkedQueue<Long>()

    /** The scene drew a frame with [mesh] (GL thread): a drag step reached the wall's light. */
    fun meshDrawn(mesh: FloatArray?) {
        val (m, t0) = toDraw ?: return
        if (m !== mesh) return
        toDraw = null
        drawnMs.add((System.nanoTime() - t0) / 1_000_000)
    }
    private val previewRest = android.os.Handler(android.os.Looper.getMainLooper())

    private val previewEnd = android.os.Handler(android.os.Looper.getMainLooper())

    /** Our `pose.<unit>` entry: the pose, "off", or nothing while unknown. */
    private fun publishPose() {
        val v = if (!detect) OFF else pose?.encode() ?: return
        if (svc.store.doc.get(Keys.pose(svc.store.unitId)) != v) svc.store.put(Keys.pose(svc.store.unitId), v, "room pose")
    }

    // ---- The room ----------------------------------------------------------------------------

    /** The room this unit belongs to (`main` until someone assigns another one). */
    fun myRoom(): String = svc.store.member(svc.store.unitId)?.room?.takeIf { Rooms.valid(it) } ?: Keys.DEFAULT_ROOM

    /** Members of [room] in projector-number order (numbers are per room). */
    fun units(room: String = myRoom()): List<String> =
        svc.store.members().filter { it.room == room }.sortedWith(compareBy({ it.wall }, { it.unitId })).map { it.unitId }

    fun numbers(room: String = myRoom()): Map<String, Int> =
        svc.store.members().filter { it.room == room }.associate { it.unitId to it.wall }

    fun poses(room: String = myRoom()): Map<String, Pose> =
        units(room).mapNotNull { u -> Pose.decode(svc.store.doc.get(Keys.pose(u)))?.let { u to it } }.toMap()

    fun detectOn(unit: String) = svc.store.doc.get(Keys.pose(unit)) != OFF

    fun stored(room: String = myRoom()): Room =
        Room.decode(svc.store.doc.get(Keys.room(room))).let { if (it.id == room) it else it.copy(id = room) }

    @Volatile private var cache: Pair<String, Geometry>? = null

    /** The resolved room's geometry, recomputed only when its inputs change. */
    fun geometry(room: String = myRoom()): Geometry {
        val key = svc.store.doc.get(Keys.room(room)).orEmpty() + "|" + units(room).joinToString(",") + "|" + poses(room)
        cache?.let { (k, g) -> if (k == key) return g }
        val g = Geometry(Arrange.resolve(stored(room), units(room), poses(room)))
        cache = key to g
        return g
    }

    /** Has anyone ever set this room? Without one the room is today's row on the front wall. */
    fun configured(room: String = myRoom()) = svc.store.doc.get(Keys.room(room)) != null

    fun slice(room: String = myRoom()): Geometry.Slice? = geometry(room).slice(svc.store.unitId)

    /** Every unit placed in this room (its picture's place in the scenes' world). */
    fun placedUnits(): List<String> = geometry(myRoom()).tiles.map { it.spot.unitId }.distinct()

    fun mySpot(room: String = myRoom()) = geometry(room).room.spot(svc.store.unitId)

    /**
     * Where this unit's picture sits in a scene's world (room plan v7, E4), null = not in the
     * room yet (today's slices). Walls share one strip; the ceiling and the floor are worlds of
     * their own. The hero (Sun, Moon) goes to the ceiling when there is one ("sky on the
     * ceiling"), else to the middle wall picture; never on the floor.
     */
    fun placement(): Placement? = placement(svc.store.unitId, withMesh = true)

    /**
     * [placement] for any unit of this room (the phone's player draws every wall's picture, plan
     * phone-ui v5 round 2); [withMesh] only for this unit's own panel.
     */
    fun placement(me: String, withMesh: Boolean): Placement? {
        val room = myRoom()
        val g = geometry(room)
        val sl = g.slice(me) ?: return null
        val hasCeiling = g.tiles.any { it.spot.surface.kind == Kind.CEILING }
        val off = -100.0 // a hero far outside this world: not drawn
        val mesh = if (!withMesh) null else try { mesh() } catch (e: Exception) { AgentLog.add("room: mesh: ${e.message}"); null }
        // The middle wall picture holds the hero (unless the ceiling does); its centre in the strip.
        val walls = g.tiles.mapNotNull { t -> g.slice(t.spot.unitId)?.takeIf { it.kind == Kind.WALL } }.sortedBy { it.index }
        val mid = walls.getOrNull((walls.size - 1).coerceAtLeast(0) / 2)
        // The picture's real place in the room (plan time-machine v1): the way ahead goes through the
        // middle of the front wall (null hero), or the middle wall picture in a room without one (the
        // strip's middle is not ahead when the pictures go all round: in the living room it is on the
        // right wall); the ceiling and the floor look up and down from the same eye.
        val heroUnit = if (g.tiles.any { it.spot.surface == io.github.bogdanr.polyorama.core.room.Surface.FRONT }) null
            else mid?.let { m -> g.tiles.firstOrNull { t -> g.slice(t.spot.unitId)?.let { it.kind == Kind.WALL && it.index == m.index } == true }?.spot?.unitId }
        // Which pictures show now (a projector off or away: the Snow Globe fits each wall to the ones that are on).
        val on = g.tiles.map { it.spot.unitId }.filter { svc.store.online(it) }.toSet()
        val views = try { io.github.bogdanr.polyorama.core.room.Cabin.views(g, heroUnit, on) } catch (e: Exception) { null }
        val cabin = views?.get(me)
        // Every wall picture that is on, by its angle from straight ahead (a scene that gives each wall a part by where it is).
        val ring = views?.entries?.filter { it.value.pitch == 0 && it.key in on }?.sortedBy { it.key }
        val around = ring?.map { io.github.bogdanr.polyorama.core.vms.VmsRoles.angle(it.value.yaw, it.value.across, it.value.dist) }?.toFloatArray()
        val aroundAt = ring?.indexOfFirst { it.key == me } ?: -1
        return when (sl.kind) {
            Kind.CEILING -> {
                // Its own world, as wide as its picture; the hero in the middle.
                val span = g.room.spot(me)?.let { Geometry.span(it) } ?: 1.0
                Placement(0.0, span, span, sl.rotation, span / 2, span, mesh, surface = Kind.CEILING, cabin = cabin)
            }
            Kind.FLOOR -> {
                val span = g.room.spot(me)?.let { Geometry.span(it) } ?: 1.0
                Placement(0.0, span, span, sl.rotation, off, span, mesh, surface = Kind.FLOOR, cabin = cabin)
            }
            Kind.WALL -> {
                val hero = if (hasCeiling || mid == null) off else mid.x0 + mid.span / 2
                Placement(sl.x0, sl.span, sl.total, sl.rotation, hero, mid?.span ?: 1.0, mesh, sl.index, sl.count, cabin = cabin, around = around, aroundAt = aroundAt)
            }
        }
    }

    // ---- Edits -------------------------------------------------------------------------------

    class Edit(val room: Room?, val error: String?, val conflict: Boolean = false, val code: String = "invalid_operation")

    /**
     * One edit from the web UI or the remote's room screen, on the resolved room. [rev]: the
     * revision the editor saw (null = don't check, the remote: it always edits what it shows).
     */
    @Synchronized
    fun edit(op: String, a: Map<String, String>, rev: Long?, who: String, room: String = myRoom()): Edit {
        if (room !in rooms()) return Edit(null, "room: an existing room")
        closeIdleTuning(room)
        val live = liveSession(room)
        if (live != null && a["session"] != live.optString("id")) return Edit(null, "A live tuning session owns this room; resume it before editing", conflict = true, code = "active_session")
        if (live != null) touchTuning(room, live)
        val cur = geometry(room).room
        if (rev != null && rev != cur.rev) return Edit(cur, "the room changed meanwhile (rev ${cur.rev})", conflict = true, code = "revision_conflict")
        val poses = poses(room)
        fun unit(k: String = "unit"): String? = a[k]?.takeIf { it in units(room) }
        val u = unit()
        fun num(k: String): Double? = a[k]?.toDoubleOrNull()?.takeIf { it.isFinite() }
        fun pt(): Pt? { return Pt(num("x") ?: return null, num("y") ?: return null) }
        val g = geometry(room)
        val next: Room = try { when (op) {
            "layout_simple" -> {
                if (activeLayout(room) == "simple") return Edit(cur, null)
                svc.store.put(workKey(room, "detailed"), cur.encode(), "preserve detailed layout")
                val baseline = svc.store.doc.get(workKey(room, "simple"))?.let(Room::decode) ?: cur.copy(mapping = io.github.bogdanr.polyorama.core.room.Mapping())
                if (baseline.spots.map { it.unitId }.toSet() != units(room).toSet()) return Edit(null, "The devices changed; review simple placement first")
                baseline
            }
            "layout_detailed" -> {
                if (activeLayout(room) == "detailed") return Edit(cur, null)
                val draft = svc.store.doc.get(workKey(room, "detailed"))?.let(Room::decode) ?: return Edit(null, "No saved detailed layout")
                if (!detailedReady(draft, room)) return Edit(null, "Align and accept every projector before activating the detailed layout")
                svc.store.put(workKey(room, "simple"), cur.encode(), "preserve simple layout")
                draft
            }
            "place" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val s = Surface.byId(a["surface"]) ?: return Edit(null, "surface: left|front|right|back|ceiling|floor")
                val row = a["row"]?.toIntOrNull()?.coerceIn(0, Room.MAX) ?: 0
                val col = a["col"]?.toIntOrNull()?.coerceIn(0, Room.MAX) ?: Room.MAX
                Arrange.place(cur, u, s, row, col, a["new_row"] == "1", poses[u])
            }
            "move" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val d = runCatching { Dir.valueOf(a["dir"].orEmpty().uppercase()) }.getOrNull() ?: return Edit(null, "dir: left|right|up|down")
                Arrange.move(cur, u, d, poses[u])
            }
            "rotate" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val r = a["rotation"]?.toIntOrNull() ?: Arrange.nextRotation(cur.spot(u)?.rotation ?: 0)
                if (r !in Room.ROTATIONS) return Edit(null, "rotation: 0|90|270")
                Arrange.rotate(cur, u, r, poses[u])
            }
            "unpin" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                Arrange.unpin(cur, u)
            }
            // The measured width of a projector's picture (real-size art, art gallery plan).
            "width" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val cm = a["width_cm"]?.toIntOrNull()?.takeIf { it in 0..Room.MAX_WIDTH_CM }
                    ?: cur.spot(u)?.widthCm ?: return Edit(null, "width_cm: 0..${Room.MAX_WIDTH_CM} (0 = not measured)")
                val bottom = a["bottom_cm"]?.let { b -> b.toIntOrNull()?.takeIf { it in 0..Room.MAX_WIDTH_CM } ?: return Edit(null, "bottom_cm: 0..${Room.MAX_WIDTH_CM}") }
                Arrange.width(cur, u, cm, bottom)
            }
            "swap" -> {
                val o = unit("other") ?: return Edit(null, "other: a member's unit id")
                u ?: return Edit(null, "unit: a member's unit id")
                Arrange.swap(cur, u, o, poses)
            }
            // Back to the start: today's row on the front wall, the sensors decide the rest.
            // Advanced edits are kept (plan v8 D5.3: Easy never deletes Advanced work).
            "reset" -> cur.copy(spots = emptyList())
            // ---- Advanced (plan v8 A3.1) ----
            "feature_add" -> {
                val s = Shape.byId(a["shape"]) ?: return Edit(null, "shape: " + Shape.values().joinToString("|") { it.id })
                u ?: return Edit(null, "unit: the projector it is on")
                Advanced.addFeature(cur, g, s, u, pt()).first
            }
            "feature_place" -> Advanced.placeFeature(cur, a["id"].orEmpty(), num("x") ?: return Edit(null, "x"), num("y") ?: return Edit(null, "y"), num("w"), num("h"))
            "feature_remove" -> Advanced.removeFeature(cur, a["id"].orEmpty())
            "feature_edge" -> Advanced.moveEdge(cur, a["id"].orEmpty(), a["a"]?.toIntOrNull() ?: -1, a["b"]?.toIntOrNull() ?: -1,
                Pt(num("ax") ?: return Edit(null, "ax, ay, bx, by"), num("ay") ?: return Edit(null, "ax, ay, bx, by")),
                Pt(num("bx") ?: return Edit(null, "ax, ay, bx, by"), num("by") ?: return Edit(null, "ax, ay, bx, by")))
            "feature_point" -> Advanced.movePoint(cur, a["id"].orEmpty(), a["index"]?.toIntOrNull() ?: -1, pt() ?: return Edit(null, "x, y"))
            "feature_oval" -> Advanced.setOval(cur, a["id"].orEmpty(), a["on"] != "0")
            "feature_label" -> Advanced.setLabel(cur, a["id"].orEmpty(), a["label"])
            "face_role" -> Advanced.setRole(cur, a["id"].orEmpty(), a["face"].orEmpty(), Role.byId(a["role"]) ?: return Edit(null, "role: continue|black|dim|outline"))
            "face_grid" -> Advanced.faceGrid(cur, a["id"].orEmpty(), a["face"].orEmpty(), a["n"]?.toIntOrNull() ?: -1)
            "grid_point" -> Advanced.moveGridPoint(cur, a["id"].orEmpty(), a["face"].orEmpty(), a["index"]?.toIntOrNull() ?: -1, pt() ?: return Edit(null, "x, y"))
            "face_flatten" -> Advanced.flatten(cur, a["id"].orEmpty(), a["face"].orEmpty())
            "tune" -> Advanced.tune(cur, g, u ?: return Edit(null, "unit"), a["on"] != "0", keystoneOf(u).orEmpty())
            "accept" -> Advanced.accept(cur, g, u ?: return Edit(null, "unit"), keystoneOf(u).orEmpty())
            "corner" -> Advanced.moveCorner(cur, g, u ?: return Edit(null, "unit"), a["index"]?.toIntOrNull() ?: -1, pt() ?: return Edit(null, "x, y"), keystoneOf(u).orEmpty())
            "corners" -> {
                // TL, TR, BR, BL: "x0,y0,x1,y1,x2,y2,x3,y3" (panel 0..1)
                val v = a["c"].orEmpty().split(',').mapNotNull { it.trim().toDoubleOrNull() }
                if (v.size != 8) return Edit(null, "c: 8 numbers (TL, TR, BR, BL)")
                Advanced.setCorners(cur, g, u ?: return Edit(null, "unit"), (0 until 4).map { Pt(v[2 * it], v[2 * it + 1]) }, keystoneOf(u).orEmpty())
            }
            "corners_reset" -> Advanced.resetCorners(cur, u ?: return Edit(null, "unit"))
            "advanced_clear" -> { history.keep(cur.encode(), "before start over"); Advanced.clear(cur) }
            // "Apply to my room" from the Planner (overlaps-objects L3): Easy spots + Advanced seeds
            // in one edit; the room before it goes to the history, so it can be undone.
            "planner", "planner_stage" -> {
                if (a["spots"].isNullOrBlank() && a["features"] == null) return Edit(null, "spots and/or features")
                val r = try { PlannerImport.apply(cur, units(room), a["spots"], a["features"]) } catch (e: PlannerImport.Bad) { return Edit(null, e.message) }
                history.keep(cur.encode(), "before Planner import")
                r
            }
            "history" -> {
                val text = history.get(a["id"].orEmpty()) ?: return Edit(null, "id: a history entry")
                Room.decode(text).takeIf { it.spots.isNotEmpty() } ?: return Edit(null, "history: unreadable entry")
            }
            // Undo on the web screen: a room it saw before (its own [Room.encode] text).
            "restore" -> {
                val r = Room.decode(a["room"])
                if (r.spots.isEmpty() || r.spots.any { !Room.validUnit(it.unitId) }) return Edit(null, "room: an encoded room")
                r
            }
            else -> return Edit(null, "op: place|move|rotate|unpin|swap|reset|restore|history|feature_add|feature_place|feature_remove|feature_point|feature_oval|feature_label|face_role|face_grid|grid_point|face_flatten|tune|accept|corner|corners|corners_reset|advanced_clear|planner|planner_stage|layout_simple|layout_detailed")
        } } catch (e: Advanced.Refused) { return Edit(null, e.message) }
        if (op == "planner_stage") {
            // A linked plan is still a draft. Projection is changed only by an explicit live
            // session and accepted as a room-wide detailed layout when alignment is complete.
            if (a["spots"].orEmpty().lines().filter { it.isNotBlank() }.map { it.substringBefore(' ') }.toSet() != units(room).toSet()) return Edit(null, "Link every projector before staging the detailed layout")
            val encoded = next.encode()
            if (encoded.length > MAX_ROOM_CHARS) return Edit(null, "The draft is too big; use fewer features or coarser grids")
            svc.store.put(workKey(room, "detailed"), encoded, "mapped detailed draft by $who")
            return Edit(cur, null)
        }
        if (op == "planner" && activeLayout(room) == "simple") svc.store.put(workKey(room, "simple"), cur.encode(), "before legacy plan apply")
        if (!save(next, cur, room, op, who)) return Edit(cur, "the room is too big (fewer features or coarser grids)")
        if (op == "planner") svc.store.put(workKey(room, "active"), "detailed", "legacy plan applied")
        if (op == "layout_simple" || op == "layout_detailed") svc.store.put(workKey(room, "active"), if (op == "layout_simple") "simple" else "detailed", "layout activation")
        return Edit(geometry(room).room, null)
    }

    private fun save(next: Room, cur: Room, room: String, op: String, who: String): Boolean {
        val saved = Arrange.resolve(next.copy(rev = cur.rev + 1, id = room, name = cur.name.ifEmpty { roomName(room) }), units(room), poses(room))
        val text = saved.encode()
        if (text.length > MAX_ROOM_CHARS) return false
        svc.store.put(Keys.room(room), text, "room $op by $who")
        return true
    }

    // ---- Recoverable web alignment sessions (web workspaces UX4) ------------------------------

    private fun workKey(room: String, suffix: String) = "room.workspace.$room.$suffix"
    /** The open picture-adjustment session's id in this unit's room, null = none. */
    fun liveSessionId(): String? = liveSession(myRoom())?.optString("id")?.ifEmpty { null }

    private fun liveSession(room: String): JSONObject? = svc.store.doc.get(workKey(room, "tuning"))?.let { runCatching { JSONObject(it) }.getOrNull() }
    private fun activeLayout(room: String): String = svc.store.doc.get(workKey(room, "active"))
        ?: if (geometry(room).room.mapping.calibs.any { it.tuned }) "detailed" else "simple"

    private fun detailedReady(r: Room, room: String): Boolean =
        io.github.bogdanr.polyorama.core.room.LayoutReadiness.detailed(r, units(room), poses(room), ::keystoneOf)

    /** When the open session was last used: its start, a resume or an edit made inside it. */
    private fun lastTouch(live: JSONObject) = maxOf(live.optLong("started_ms"), live.optLong("touched_ms"))

    /** An edit inside the session keeps it alive (written at most once a minute: the store is shared by every wall). */
    private fun touchTuning(room: String, live: JSONObject, now: Long = System.currentTimeMillis()) {
        if (now - lastTouch(live) < 60_000L) return
        live.put("touched_ms", now)
        svc.store.put(workKey(room, "tuning"), live.toString(), "picture adjustment session in use")
    }

    /** The open session, unless nobody used it for [TUNING_IDLE_MS]: then it no longer holds anything up. */
    fun tuningInUse(now: Long = System.currentTimeMillis()): Boolean =
        liveSession(myRoom())?.let { now - lastTouch(it) < TUNING_IDLE_MS } ?: false

    /**
     * A picture-adjustment session nobody used for [TUNING_IDLE_MS] is over: it is kept as it is, by itself.
     * The walls have shown its work all along, so nothing changes on them; the room from before it is in the
     * history. It was left open for a day and met the owner with a banner and three buttons on every visit,
     * while holding up renames, moves and the camera's measurements (2026-11-16). A session staging a
     * detailed layout from the plan is left alone: keeping an unfinished one puts the earlier layout back.
     */
    @Synchronized
    fun closeIdleTuning(room: String = myRoom(), now: Long = System.currentTimeMillis()) {
        val live = liveSession(room) ?: return
        if (room != myRoom() || now - lastTouch(live) < TUNING_IDLE_MS || !live.optBoolean("incremental")) return
        val problem = tuning("keep", live.optString("id"), "nobody for ${(now - lastTouch(live)) / 60_000} min")
        AgentLog.add("room: picture adjustment session closed by itself (kept)" + (problem?.let { ": $it" } ?: ""))
    }

    fun tuningJson(): Json.Obj {
        val room = myRoom()
        val live = liveSession(room)
        return Json.obj("active" to (live != null), "session" to live?.optString("id"),
            "incremental" to live?.optBoolean("incremental"), "idle_ms" to live?.let { System.currentTimeMillis() - lastTouch(it) },
            "started_ms" to live?.optLong("started_ms"), "room" to room, "layout" to activeLayout(room),
            "result" to svc.store.doc.get(workKey(room, "result")),
            "detailed_saved" to (svc.store.doc.get(workKey(room, "detailed")) != null))
    }

    /** The snapshot survives browser/agent restarts. A second start cannot replace it. */
    @Synchronized
    fun tuning(action: String, session: String?, who: String, incremental: Boolean = false): String? {
        val room = myRoom()
        val live = liveSession(room)
        if (action == "start") {
            if (live != null && live.optBoolean("incremental") && System.currentTimeMillis() - lastTouch(live) >= TUNING_IDLE_MS) {
                closeIdleTuning(room)
                return if (liveSession(room) == null) tuning(action, session, who, incremental) else "A live tuning session is already active; resume or revert it"
            }
            if (live != null) return "A live tuning session is already active; resume or revert it"
            val cur = geometry(room).room
            val obj = JSONObject().put("id", java.util.UUID.randomUUID().toString()).put("started_ms", System.currentTimeMillis())
                .put("snapshot", cur.encode()).put("layout", activeLayout(room)).put("incremental", incremental)
            svc.store.put(mapOf(workKey(room, "tuning") to obj.toString(), workKey(room, "active") to activeLayout(room)), "live tuning started by $who")
            val draft = svc.store.doc.get(workKey(room, "detailed"))?.let(Room::decode)
            if (!incremental && draft != null && draft.spots.map { it.unitId }.toSet() == units(room).toSet()) {
                if (!save(draft, cur, room, "resume detailed draft for tuning", who)) {
                    svc.store.put(workKey(room, "tuning"), null, "tuning start failed")
                    return "Could not load the detailed draft"
                }
            }
            return null
        }
        if (live == null || session != live.optString("id")) return "This live tuning session is no longer active"
        if (action == "resume") {
            live.put("touched_ms", System.currentTimeMillis())
            if (incremental) live.put("incremental", true)
            svc.store.put(workKey(room, "tuning"), live.toString(), "picture adjustment session resumed by $who")
            return null
        }
        val cur = geometry(room).room
        val before = Room.decode(live.optString("snapshot"))
        when (action) {
            "revert" -> {
                if (!save(before, cur, room, "tuning revert", who)) return "Could not restore the starting configuration"
                svc.store.put(workKey(room, "result"), "reverted", "tuning reverted")
            }
            "keep" -> {
                if (live.optBoolean("incremental")) {
                    svc.store.put(workKey(room, "result"), "active", "picture adjustments kept")
                } else {
                    svc.store.put(workKey(room, "detailed"), cur.encode(), "detailed alignment draft")
                    // One active layout per room: partial tuning is retained as a draft, then the
                    // previous working layout is restored until every projector has been accepted.
                    if (detailedReady(cur, room)) {
                        if (live.optString("layout") == "simple") svc.store.put(workKey(room, "simple"), before.encode(), "simple baseline")
                        svc.store.put(workKey(room, "active"), "detailed", "detailed layout activated")
                        svc.store.put(workKey(room, "result"), "active", "tuning accepted")
                    } else {
                        if (!save(before, cur, room, "unfinished tuning saved as draft", who)) return "Could not restore the working layout"
                        svc.store.put(workKey(room, "result"), "draft", "partial tuning saved")
                    }
                }
            }
            else -> return "action: start|resume|keep|revert"
        }
        setup(false, null, room = room)
        svc.store.put(workKey(room, "tuning"), null, "live tuning $action by $who")
        if (action == "keep") history.record(svc.store.doc.get(Keys.room(room)))
        return null
    }

    // ---- The 3D plan (one-app plan P2) ---------------------------------------------------------

    /** The room's stored Planner document, or null when nobody saved one yet. */
    fun plan(room: String = myRoom()): RoomPlan.Stored? = RoomPlan.decode(svc.store.doc.get(Keys.plan(room)))

    fun planJson(p: RoomPlan.Stored, room: String): Json.Obj =
        Json.obj("room" to room, "rev" to p.rev, "saved_ms" to p.ms, "by" to p.by, "doc" to Json.Raw(p.json))

    /**
     * Saves the Planner document [text] for [room]. [baseRev]: the plan revision the editor
     * started from (0 = none; null = overwrite). The document must be a Planner room
     * (`format: polyorama.room3d`); it is stored compact.
     */
    @Synchronized
    fun savePlan(text: String?, baseRev: Long?, who: String, room: String = myRoom()): RoomPlan.Save {
        if (!Rooms.valid(room) || room !in rooms()) return RoomPlan.Save.Bad("room: an id")
        val json = try {
            val o = JSONObject(text.orEmpty())
            if (o.optString("format") != RoomPlan.FORMAT) return RoomPlan.Save.Bad("doc: format ${RoomPlan.FORMAT}")
            o.toString()
        } catch (e: Exception) { return RoomPlan.Save.Bad("doc: a Planner room (${e.message})") }
        val r = RoomPlan.save(plan(room), json, baseRev, who, System.currentTimeMillis())
        if (r is RoomPlan.Save.Ok && r.next.rev != plan(room)?.rev) {
            svc.store.put(Keys.plan(room), RoomPlan.encode(r.next), "plan by $who")
            AgentLog.add("room plan: rev ${r.next.rev} by $who ($room)")
        }
        return r
    }

    // ---- Rooms of the home (home + rooms v3) -------------------------------------------------

    /** The home's rooms in display order; a home that never made one has its default room. */
    fun rooms(): List<String> = Rooms.ids(svc.store.doc).ifEmpty { listOf(myRoom()) }

    /** What a room is called on screen. */
    fun roomName(id: String): String = stored(id).name.ifEmpty { if (id == Keys.DEFAULT_ROOM) "Room" else id }

    /**
     * Makes a room and returns its id (null when the name is empty). [id] is for tests and for a
     * room the caller already named; otherwise it comes from the name.
     */
    @Synchronized
    fun createRoom(name: String, id: String? = null): String? {
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return null
        val taken = rooms().toMutableSet()
        var rid = id?.takeIf { Rooms.valid(it) && it !in taken } ?: Rooms.slug(clean)
        var n = 2
        while (rid in taken) rid = (Rooms.slug(clean).take(20) + "-$n").also { n++ }
        val room = Room(id = rid, name = clean)
        svc.store.put(mapOf(Keys.room(rid) to room.encode(), Keys.ROOMS to Rooms.encode(rooms() + rid)), "room created: $clean")
        AgentLog.add("rooms: created '$clean' ($rid)")
        return rid
    }

    /** Renames a room; the id never changes. */
    @Synchronized
    fun renameRoom(id: String, name: String): String? {
        if (!Rooms.valid(id)) return "room: an id"
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return "name: a room name"
        val cur = stored(id)
        svc.store.put(Keys.room(id), cur.copy(name = clean).encode(), "room renamed: $clean")
        return null
    }

    /** Removes an empty room. Returns an error when projectors are still in it. */
    @Synchronized
    fun deleteRoom(id: String): String? {
        if (!Rooms.valid(id)) return "room: an id"
        if (units(id).isNotEmpty()) return "room: still has projectors"
        if (rooms().size <= 1) return "room: the last one"
        svc.store.put(mapOf(Keys.room(id) to null, Keys.plan(id) to null, Keys.ROOMS to Rooms.encode(rooms() - id)), "room deleted: $id")
        return null
    }

    /**
     * Puts a projector in a room (or in a new one when [room] is not a known id). Its number
     * stays the unit's own; ordering within the room falls back to the join time on a clash.
     * Returns an error, or null on success.
     */
    @Synchronized
    fun assign(unit: String, room: String): String? {
        val m = svc.store.member(unit) ?: return "unit: a member's unit id"
        val rid = if (Rooms.valid(room) && room in rooms()) room else return "room: a room id"
        if (m.room == rid) return null
        svc.store.put(Keys.member(unit), m.copy(room = rid).encode(), "room assignment: $unit -> $rid")
        AgentLog.add("rooms: ${m.name.ifEmpty { unit }} -> $rid (wall ${m.wall + 1})")
        return null
    }

    /** Lowest free projector number (0..[Walls.MAX]) in [room], ignoring [except]. */
    fun nextFreeWall(room: String, except: String? = null): Int =
        Walls.nextFree(svc.store.members(), room, except)

    /**
     * Set [unit]'s projector number to [wall] within its room (wall-swap plan). If another wall there
     * already holds [wall], the two swap. Written to the shared document, so an offline wall adopts
     * its new number when it next syncs. Returns an error, or null on success.
     */
    @Synchronized
    fun setWall(unit: String, wall: Int): String? {
        if (svc.store.member(unit) == null) return "unit: a member's unit id"
        val changes = Walls.assign(svc.store.members(), unit, wall)
        // Our own prefs copy follows through the member listener (ClusterStore.followOwnNumber).
        for (mm in changes) svc.store.put(Keys.member(mm.unitId), mm.encode(), "wall: ${mm.unitId} -> ${mm.wall}")
        if (changes.isNotEmpty()) {
            AgentLog.add("rooms: wall $unit -> $wall (${changes.size} changed)")
            svc.store.syncSoon()
        }
        return null
    }

    // ---- Setup session -------------------------------------------------------------------------

    /**
     * Opens (or keeps open) the setup tags on every wall for [ms]; [unit]: the one being moved;
     * [align]: every projector shows the alignment grid instead (Advanced, plan v8 A5.2).
     */
    fun setup(on: Boolean, unit: String?, ms: Long = SETUP_MS, align: Boolean = false, room: String = myRoom()) {
        val v = if (on) "${svc.showMs() + ms} ${unit?.takeIf { it in units(room) } ?: "-"}${if (align) " align" else ""}" else null
        svc.store.put(Keys.roomSetup(room), v, "room setup")
    }

    /** The open setup session shows the alignment grid. */
    fun aligning(room: String = myRoom()): Boolean = setupFocus(room) != null && svc.store.doc.get(Keys.roomSetup(room))?.split(' ')?.getOrNull(2) == "align"

    /** The open setup session: the unit being moved ("" = none), or null when closed. */
    fun setupFocus(room: String = myRoom()): String? {
        return setups.focus(room, svc.store.doc.get(Keys.roomSetup(room)), android.os.SystemClock.elapsedRealtime(), svc.showMs())
    }
    private val setups = io.github.bogdanr.polyorama.core.room.SetupSession(SETUP_MS)

    /** Projector number -> its own colour in [room] (wall projectors by number, ceiling/floor white). */
    fun colors(room: String = myRoom()): Map<Int, Int> = ProjectorColors.byNumber(geometry(room).room, numbers(room))

    /** Hands this room's projector colours to [Design.wall] (identity drawn on the wall). */
    private fun publishColors() {
        try { Design.setWalls(colors()) } catch (e: Exception) { AgentLog.add("room: colours: ${e.message}") }
    }

    private fun changed() {
        publishColors()
        val room = myRoom()
        Events.publish("room", Json.write(Json.obj("rev" to stored(room).rev, "room" to room, "setup" to setupFocus(room), "align" to aligning(room))))
        for (l in listeners) try { l() } catch (e: Throwable) { AgentLog.add("room listener: ${e.javaClass.simpleName}: ${e.message}") }
    }

    // ---- JSON ----------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val room = myRoom()
        val g = geometry(room)
        val nums = numbers(room)
        val members = svc.store.members().associateBy { it.unitId }
        fun rect(r: Geometry.Rect) = Json.obj("x" to r.x, "y" to r.y, "w" to r.w, "h" to r.h)
        return Json.obj(
            "rev" to g.room.rev,
            "encoded" to g.room.encode(),
            "configured" to configured(room),
            "room_id" to room,
            "room_name" to roomName(room),
            "rooms" to rooms().map { id -> Json.obj("id" to id, "name" to roomName(id), "projectors" to units(id).size) },
            "self" to svc.store.unitId,
            "setup" to setupFocus(room),
            "order" to g.order,
            "advanced" to advancedJson(g),
            "workspace" to Json.obj(
                "active" to activeLayout(room),
                "detailed_saved" to (svc.store.doc.get(workKey(room, "detailed")) != null),
                "tuning" to (liveSession(room) != null),
            ),
            "surfaces" to Json.obj(g.surfaces.map { (s, r) -> s.id to rect(r) }),
            "projectors" to g.tiles.map { t ->
                val u = t.spot.unitId
                val p = Pose.decode(svc.store.doc.get(Keys.pose(u)))
                val sl = g.slice(u)
                Json.obj(
                    "unit_id" to u, "number" to (nums[u]?.plus(1)), "name" to members[u]?.name,
                    "online" to svc.store.online(u),
                    // Where to reach it directly: an alignment drag goes straight there, not through the relay.
                    "addr" to (if (u == svc.store.unitId) svc.ipv4() else svc.store.addrOf(u))?.substringBefore(':'),
                    "surface" to t.spot.surface.id, "row" to t.spot.row, "col" to t.spot.col,
                    "rotation" to t.spot.rotation, "pin_kind" to t.spot.pinKind, "pin_rotation" to t.spot.pinRotation, "width_cm" to t.spot.widthCm, "bottom_cm" to t.spot.bottomCm,
                    "detect" to detectOn(u),
                    "detected" to p?.let { Json.obj("kind" to it.kind.id, "rotation" to it.rotation, "upside_down" to it.upsideDown) },
                    "net" to rect(t.net),
                    "slice" to sl?.let { Json.obj("x0" to it.x0, "span" to it.span, "total" to it.total) },
                    "picture" to rect(t.onSurface),
                    "alignment" to g.room.mapping.alignment(g, u, keystoneOf(u)).id,
                )
            },
        )
    }

    private fun advancedJson(g: Geometry): Json.Obj {
        val m = g.room.mapping
        fun pt(p: Pt) = listOf(p.x, p.y)
        return Json.obj(
            "summary" to m.summary(g, numbers(g.room.id).mapValues { it.value + 1 }),
            // Points in the anchor picture's units. A face's grid points include its 4 corners
            // (row by row from the top-left); moving one of those moves the shape's point.
            "features" to m.features.map { f ->
                Json.obj("id" to f.id, "shape" to f.shape.id, "anchor" to f.anchor, "oval" to f.oval, "label" to f.label,
                    "pts" to f.pts.map(::pt),
                    "edges" to f.shape.edges.map { listOf(it.first, it.second) },
                    "faces" to f.shape.faces.map { (n, idx) ->
                        val x = f.face(n)!!
                        Json.obj("name" to n, "role" to x.role.id, "idx" to idx.toList(), "n" to x.grid.cols,
                            "grid" to x.grid.offs.indices.map { i -> pt(x.grid.point(x.quad, i)) },
                            "outline" to outline(x).map(::pt))
                    })
            },
            "calibs" to m.calibs.map { c ->
                Json.obj("unit_id" to c.unitId, "tuned" to c.tuned, "bumped" to c.bumped,
                    "alignment" to m.alignment(g, c.unitId, keystoneOf(c.unitId)).id,
                    "pins" to c.pins.map { p -> Json.obj("face" to p.face, "cols" to p.cols, "rows" to p.rows, "pts" to p.pts.map(::pt)) })
            },
            // Where every face lands on each projector (0..1, upright), for the editor's overlay.
            "faces_on" to Json.obj(g.tiles.map { t ->
                t.spot.unitId to Warp.facesOn(g, m, t.spot.unitId).map { (k, fv) -> Json.obj("face" to k, "role" to fv.role.id, "oval" to fv.oval, "uv" to outline(fv).map(::pt)) }
            }),
        )
    }

    /** A face's edge as drawn (bends and ovals included), for outlines in the editor. */
    private fun outline(x: Face): List<Pt> {
        val n = 24
        if (x.oval) return (0 until n * 2).map { i -> val t = 2 * Math.PI * i / (n * 2); x.map(0.5 + 0.5 * Math.cos(t), 0.5 + 0.5 * Math.sin(t)) }
        if (x.grid.flat) return x.quad
        val k = n / 4
        return (0 until k).map { x.map(it.toDouble() / k, 0.0) } + (0 until k).map { x.map(1.0, it.toDouble() / k) } +
            (0 until k).map { x.map(1 - it.toDouble() / k, 1.0) } + (0 until k).map { x.map(0.0, 1 - it.toDouble() / k) }
    }

    fun historyJson(): Json.Obj {
        val room = myRoom()
        val nums = numbers(room).mapValues { it.value + 1 }
        return Json.obj("entries" to history.list().map { e ->
            val r = Arrange.resolve(e.room, units(room), poses(room))
            val g = Geometry(r)
            Json.obj("id" to e.id, "time" to e.time, "label" to e.label, "rev" to r.rev,
                "projectors" to r.spots.size, "summary" to r.mapping.summary(g, nums))
        })
    }

    /** This unit's sensor, for `GET /api/room/sensor` (read only). */
    fun sensorJson(): Json.Obj = Json.obj(
        "path" to if (halSensor) "sensor-hal:${halName ?: "accelerometer"}" else PoseSensor.PATH,
        "chip" to chip,
        "xyz" to raw?.map { it.toInt() },
        // Live angles for the calibrate screens: lens elevation (+ up), roll around the lens, and
        // the reading's size in g (far from 1 = the projector is being moved).
        "elevation" to raw?.let { Math.round(PoseClassifier.elevation(it[0], it[1], it[2]) * 10) / 10.0 },
        "roll" to raw?.let { Math.round(PoseClassifier.roll(it[0], it[2]) * 10) / 10.0 },
        "g" to raw?.let { Math.round(Math.sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) / PoseClassifier.ONE_G * 100) / 100.0 },
        "pose" to pose?.let { Json.obj("kind" to it.kind.id, "rotation" to it.rotation, "upside_down" to it.upsideDown) },
        "detect" to detect,
        "mirror_pinned" to mirrorPinned,
        "error" to sensorError,
    )

    companion object {
        const val OFF = "off"
        private const val PREF_DETECT = "room_detect"
        private const val PREF_MIRROR_PIN = "room_mirror_pinned"
        /** A picture-adjustment session nobody used for this long closes itself, kept ([closeIdleTuning]). */
        const val TUNING_IDLE_MS = 30 * 60_000L
        /** A setup session lasts this long without a sign of life from its screen. */
        const val SETUP_MS = 45_000L
        /** The room text stays well inside one cluster-doc value. */
        const val MAX_ROOM_CHARS = 48_000
        /** The DLP panel (outline widths are in its pixels). */
        /** How long a dragged corner stays shown without a newer one (the final edit lands well before). */
        private const val PREVIEW_MS = 4_000L
        /** A drag that sent nothing for this long has rested ([logDrag]). */
        private const val DRAG_REST_MS = 1_500L
        private const val PREF_AUTO_KS = "keystone_auto"
        private const val PREF_TILT_P0 = "keystone_tilt_p0"
        private const val PREF_TILT_R0 = "keystone_tilt_r0"
        private const val PREF_TILT_FROM = "keystone_tilt_from"
        private const val PREF_TILT_LENS = "keystone_tilt_lens"
        private const val PREF_TILT_HELD_P = "keystone_tilt_held_p"
        private const val PREF_TILT_HELD_R = "keystone_tilt_held_r"
        /** How far the tilt must move before a display-reloading projector gets new corners (degrees). */
        private const val TILT_HOLD = 1.0
        /** A hand alignment is set aside when the aim differs from the one it stands for by this much (degrees), for [REAIM_MS]. */
        private const val REAIM_DEG = 2.0
        private const val REAIM_MS = 3_000L
        /** A hand alignment and the sensor's angles it was first seen (or last set aside) at: "corners@pitch@roll". */
        private const val PREF_REAIM = "keystone_reaim"
        /** The same for an H713 that sets its corners live ([ProjectorKeystone.live]). */
        private const val TILT_HOLD_LIVE = 0.4
        /** Learned offsets also absorb the lens figures' error near the aligned pose: allow that much. */
        private const val MAX_TILT_OFFSET = 12.0
        /**
         * Offsets before any hand alignment taught one: the HY300 sensor reads ~2.8° of roll and ~4° less
         * pitch than its picture shows (owner's p1-p3 alignments, 2026-10-31). HY450: none known yet.
         * HY300 Pro+: same board, mounted the same as the HY300's, but its firmware's sensor driver reports the
         * axes swapped (`xyz_data` = value.y, value.x, -value.z), so the HY300's offsets are not its own. p9 after the owner's laser alignment (2026-11-18, one unit): the sensor reads 3.2° LESS
         * pitch and 2.4° less roll than the picture shows. With the HY300's +4.0° / +2.8° its picture came
         * out turned by 4.6° and under-corrected by 7° of pitch (owner: "rotated", then "still skewed").
         */
        private val DEFAULT_P0 get() = if (Sys.H726) 0f else if (Sys.HY300_PLUS) -3.2f else 4.0f
        private val DEFAULT_R0 get() = if (Sys.H726) 0f else if (Sys.HY300_PLUS) -2.4f else 2.8f
        /** Sensor smoothing per sync tick (1 s), and the angle steps a new correction needs. */
        private const val TILT_EMA = 0.3
        /** Live corners cost nothing to change: follow the sensor faster at rest, and jump to a change beyond [TILT_SNAP] degrees. */
        private const val TILT_EMA_LIVE = 0.5
        private const val TILT_SNAP = 1.0
        private const val TILT_STEP = 0.2
        private const val PREF_KS_OURS = "keystone_ours"
        private const val PREF_KS_BASE = "keystone_base"
        /** What the corners we wrote came from ([heldByHand]). */
        private const val PREF_KS_FROM = "keystone_from"
        private const val FROM_HAND = "alignment"
        private const val FROM_TILT = "tilt"
        private const val SYNC_MS = 1_000L
        /** Corners set live, lamp on: twice a second (the pose loop reads the sensor every 0.5 s). */
        private const val SYNC_LIVE_MS = 500L
        /** Corners set live (H726, rooted H713): a drag on the phone pauses between moves, wait for them to rest. */
        private const val SYNC_STEADY_LIVE_MS = 1_500L
        private const val SYNC_STEADY_MS = 8_000L
        /** Going flat while aligning: right away, but not on a single stray preview. */
        private const val SYNC_STEADY_ALIGN_MS = 500L
        /** A pinned corner this close to the projector's edge (fraction of the panel) still fits. */
        private const val INSIDE_EPS = 0.003
        private const val SYNC_RETRY_MS = 10 * 60_000L
        const val PANEL_W = 1280
        const val PANEL_H = 720
        private val KEYSTONE_PROPS = listOf("persist.sys.keystone.lt", "persist.sys.keystone.rt", "persist.sys.keystone.lb", "persist.sys.keystone.rb")
    }
}
