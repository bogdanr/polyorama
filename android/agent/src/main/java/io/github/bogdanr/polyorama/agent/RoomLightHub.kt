package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.Rooms
import io.github.bogdanr.polyorama.core.lamp.RoomLight
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * The room's light (plan lamp-light-gate v1): this unit's own measurement, every member's, and the
 * one reading that counts for the room ([RoomLight.pick]: lowest unit id, Kinect before camera). The
 * lamp asks [blocksPresence] before someone walking in lights it; telemetry and HA show [json].
 *
 * Own measurements, only with the lamp off:
 * - Kinect: the :kinect process takes a colour burst every minute (`KinectHost.lightTick`) and reports
 *   it in its `/state`; read here from the bridge's last state.
 * - HY450 camera: only when no Kinect of this room reports. A short grab at a fixed exposure.
 * Each unit classifies its own values (hysteresis) and sends the level as the `room_light` event,
 * repeated every [EVERY_MS] (with the measurement's age while the lamp is on).
 */
class RoomLightHub(private val svc: AgentService) {
    companion object {
        private const val TICK_MS = 5_000L
        const val EVERY_MS = 30_000L
        /**
         * HY450 camera: first grab after the lamp went off (after the Kinect's first burst, ~13 s, so
         * a Kinect unit doesn't report its camera first), then every minute.
         */
        private const val CAM_FIRST_MS = 30_000L
        private const val CAM_EVERY_MS = 60_000L
        /** Manual exposures: a dim room first, daylight when that saturates (camera-keystone spike). */
        private const val CAM_EXP_DIM = 313
        private const val CAM_EXP_DAY = 80
    }

    private val readings = ConcurrentHashMap<String, RoomLight.Reading>()
    private val kinectLevel = RoomLight.Classifier(RoomLight.KINECT)
    private val cameraLevel = RoomLight.Classifier(RoomLight.CAMERA)
    private var kinectSeq = -1
    private var publishedAt = 0L
    private var lastKey = ""
    private var camDue = 0L
    private var camWasLit = true
    @Volatile private var running = true

    fun start() { thread(name = "room-light", isDaemon = true) { loop() } }

    private val file get() = java.io.File(svc.filesDir, "room_light.txt")

    /**
     * The last own reading survives an agent restart (an update): otherwise someone already in a bright
     * room would light the lamp the moment the agent comes back (seen on p1, 2026-11-08). Called by the
     * lamp before its first decision; older than [RoomLight.VALID_MS] is ignored.
     */
    fun restore() {
        val saved = runCatching { RoomLight.decode(file.readText(), SystemClock.elapsedRealtime(), System.currentTimeMillis()) }
            .getOrNull() ?: return
        // Its level again from its value: the thresholds may have changed with the update.
        val r = saved.copy(level = RoomLight.level(saved.value, RoomLight.thresholds(saved.source)))
        readings[r.unit] = r
        (if (r.source == RoomLight.Source.KINECT) kinectLevel else cameraLevel).seed(r.level)
        AgentLog.add("room light: restored ${r.level.id} (${r.source.id}, ${r.ageMs / 1000} s old)")
    }

    private fun save(r: RoomLight.Reading) {
        runCatching { file.writeText(RoomLight.encode(r, System.currentTimeMillis() - r.ageMs) + "\n") }
    }

    fun stop() { running = false }

    private fun roomOf(unit: String): String =
        svc.store.member(unit)?.room?.takeIf { Rooms.valid(it) } ?: Keys.DEFAULT_ROOM

    /** The reading that counts for this unit's room, null = none (no gate). */
    fun current(now: Long = SystemClock.elapsedRealtime()): RoomLight.Reading? {
        val mine = svc.room.myRoom()
        return RoomLight.pick(readings.values.filter { roomOf(it.unit) == mine }, now)
    }

    fun gate(): RoomLight.Gate = RoomLight.Gate.of(svc.settings.effective("presence_max_light"))

    /** True: the room is too bright for presence to light the lamp (keys and commands still do). */
    fun blocksPresence(now: Long = SystemClock.elapsedRealtime()): Boolean = RoomLight.blocks(gate(), current(now), now)

    /** A member's `room_light` event (MemberView). */
    fun heard(unit: String, d: String) {
        try {
            val o = org.json.JSONObject(d)
            val src = RoomLight.Source.of(o.optString("source")) ?: return
            val level = RoomLight.Level.of(o.optString("level")) ?: return
            readings[unit] = RoomLight.Reading(unit, src, level, o.optDouble("value", 0.0),
                SystemClock.elapsedRealtime(), o.optLong("age_ms", 0L))
        } catch (_: Exception) {}
    }

    /** For `/api/lamp`, telemetry and Home Assistant. */
    fun json(): Json.Obj? {
        val now = SystemClock.elapsedRealtime()
        val r = current(now) ?: return null
        return Json.obj(
            "level" to r.level.id, "value" to Json.round1(r.value), "source" to r.source.id, "unit" to r.unit,
            "age_s" to RoomLight.age(r, now) / 1000, "gate" to gate().id, "blocks" to RoomLight.blocks(gate(), r, now),
        )
    }

    // ---- own measurements ---------------------------------------------------------------------

    private fun loop() {
        while (running) {
            try { tick() } catch (e: Throwable) { AgentLog.add("room light: ${e.javaClass.simpleName}: ${e.message}") }
            Thread.sleep(TICK_MS)
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val me = svc.store.unitId
        kinect(now, me)
        camera(now, me)
        // Our own reading stays ours between bursts (5 min apart when hot): heard again now, with its
        // measurement age, like a member's heartbeat. Without this it went stale after FRESH_MS and the
        // room flipped to the camera, then to no reading at all (p1 2026-11-09).
        // Past VALID_MS it is dropped, so a Kinect that stopped measuring lets the camera take over.
        readings[me]?.let { o -> if (RoomLight.age(o, now) > RoomLight.VALID_MS) readings.remove(me) else readings[me] = o.copy(atMs = now, ageMs = RoomLight.age(o, now)) }
        val own = readings[me] ?: return
        // The level at once on a change; else the heartbeat that keeps it fresh for the others.
        val key = "${own.source.id}|${own.level.id}"
        if (key != lastKey || now - publishedAt >= EVERY_MS) {
            if (key != lastKey) AgentLog.add("room light: ${own.level.id} (${own.source.id} %.2f)".format(own.value))
            lastKey = key; publishedAt = now
            Events.publish("room_light", Json.write(Json.obj("unit" to me, "source" to own.source.id,
                "level" to own.level.id, "value" to Json.round1(own.value), "age_ms" to RoomLight.age(own, now))))
        }
    }

    /** This unit's Kinect: a new burst result from the :kinect process' state. */
    private fun kinect(now: Long, me: String) {
        val l = svc.kinect.state?.optJSONObject("light") ?: return
        val seq = l.optInt("seq", -1)
        if (seq < 0 || seq == kinectSeq) return
        kinectSeq = seq
        val v = l.optDouble("value", Double.NaN)
        if (v.isNaN() || v < 0) return
        val level = kinectLevel.update(v)
        readings[me] = RoomLight.Reading(me, RoomLight.Source.KINECT, level, v, now, l.optLong("age_ms", 0L)).also(::save)
    }

    /** The HY450's own camera, only while no Kinect of this room reports and the lamp is off. */
    private fun camera(now: Long, me: String) {
        if (!ProjectorCamera.present()) return
        if (svc.lamp.lit) { camWasLit = true; return }
        if (camWasLit) { camWasLit = false; camDue = now + CAM_FIRST_MS }
        if (now < camDue) return
        camDue = now + CAM_EVERY_MS
        val mine = svc.room.myRoom()
        val kinects = readings.values.any { it.source == RoomLight.Source.KINECT && roomOf(it.unit) == mine &&
            now - it.atMs <= RoomLight.FRESH_MS }
        if (kinects) return
        val v = grab() ?: return
        val level = cameraLevel.update(v)
        readings[me] = RoomLight.Reading(me, RoomLight.Source.CAMERA, level, v, now, 0L).also(::save)
    }

    /** Mean luma per 100 units of exposure: dim exposure first, daylight exposure when it saturates. */
    private fun grab(seen: MutableList<Pair<Int, Double>>? = null): Double? {
        for (exp in intArrayOf(CAM_EXP_DIM, CAM_EXP_DAY)) {
            ProjectorCamera.exposure(exp)?.let { AgentLog.add("room light: camera exposure: $it"); return null }
            val f = ProjectorCamera.grab(3, 2).getOrElse { AgentLog.add("room light: camera: ${it.message}"); return null }
            val mean = f.luma.average()
            seen?.add(exp to mean)
            if (mean < 230 || exp == CAM_EXP_DAY) return mean / exp * 100.0
        }
        return null
    }

    /**
     * Calibration (`POST /api/dev/room-light/camera`): one camera reading now, even where a Kinect
     * reports, to compare the two sources. Lamp off only; changes no reading or level.
     */
    @Synchronized fun probeCamera(): Json.Obj {
        if (!ProjectorCamera.present()) return Json.obj("error" to "no projector camera")
        if (svc.lamp.lit) return Json.obj("error" to "lamp lit")
        val seen = mutableListOf<Pair<Int, Double>>()
        val v = grab(seen)
        return Json.obj("value" to v?.let { Json.round1(it) }, "level" to v?.let { RoomLight.level(it, RoomLight.CAMERA).id },
            "means" to seen.map { (e, m) -> Json.obj("exposure" to e, "mean" to Json.round1(m)) })
    }
}
