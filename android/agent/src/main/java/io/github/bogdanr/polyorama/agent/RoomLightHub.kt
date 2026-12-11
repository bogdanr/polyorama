package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun
import io.github.bogdanr.polyorama.agent.camkey.FactoryKeystone
import io.github.bogdanr.polyorama.agent.camkey.FocusRun
import io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.Rooms
import io.github.bogdanr.polyorama.core.lamp.RoomLight
import io.github.bogdanr.polyorama.core.lamp.ScreenLight
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * The room's light (plan lamp-light-gate v1): this unit's own measurement, every member's, and the
 * one reading that counts for the room ([RoomLight.pick]: lowest unit id, Kinect before camera). The
 * lamp asks [blocksPresence] before someone walking in lights it; telemetry and HA show [json].
 *
 * Own measurements, with the lamp off or with the lamp on over a dark picture ([WallScreen], plan
 * lamp-light-gate v2; a boot no longer darkens the wall to measure):
 * - Kinect: the :kinect process takes a colour burst every minute (`KinectHost.lightTick`) and reports
 *   it in its `/state`; read here from the bridge's last state.
 * - HY450 camera: only when no Kinect of this room reports. A short grab at a fixed exposure.
 * A measurement counts only once the wall is known to have stayed in one measurable mode over the
 * whole burst plus [MARGIN_MS] each side ([ScreenLight.covers]): the screen meter and the lamp state
 * reach us up to a second late. One made with the lamp on loses the lamp's share ([RoomLight.corrected]).
 * Each unit classifies its own values (hysteresis) and sends the level as the `room_light` event,
 * repeated every [EVERY_MS] (with the measurement's age while the lamp is on).
 */
class RoomLightHub(private val svc: AgentService) {
    companion object {
        private const val TICK_MS = 2_000L
        /** The wall's mode must hold this long before and after a burst (the meter reads once a second). */
        private const val MARGIN_MS = 1_500L
        /** A burst's length when the :kinect process doesn't say (v1: a fixed 2.5 s settle). */
        private const val KINECT_BURST_MS = 2_500L
        const val EVERY_MS = 30_000L
        /**
         * HY450 camera: first grab after the lamp went off (after the Kinect's first burst, ~13 s, so
         * a Kinect unit doesn't report its camera first), then every minute.
         */
        private const val CAM_FIRST_MS = 30_000L
        /** Lamp on over a dark picture: the first camera grab after it became dark. */
        private const val CAM_LIT_FIRST_MS = 5_000L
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
    private var camMode = ScreenLight.Mode.NONE
    /** A measurement waiting for [MARGIN_MS] after it before it is judged. */
    private class Pending(val source: RoomLight.Source, val raw: Double, val lit: Boolean, val fromMs: Long, val toMs: Long)
    private val pending = ArrayList<Pending>()
    private var dropLogged = 0L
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
                SystemClock.elapsedRealtime(), o.optLong("age_ms", 0L), lit = o.optBoolean("lit"))
        } catch (_: Exception) {}
    }

    /** For `/api/lamp`, telemetry and Home Assistant. */
    fun json(): Json.Obj? {
        val now = SystemClock.elapsedRealtime()
        val r = current(now) ?: return null
        return Json.obj(
            "level" to r.level.id, "value" to Json.round1(r.value), "source" to r.source.id, "unit" to r.unit,
            "age_s" to RoomLight.age(r, now) / 1000, "lit" to r.lit, "gate" to gate().id, "blocks" to RoomLight.blocks(gate(), r, now),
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
        kinect(now)
        camera(now)
        judge(now, me)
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
                "level" to own.level.id, "value" to Json.round1(own.value), "age_ms" to RoomLight.age(own, now), "lit" to own.lit)))
        }
    }

    /** This unit's Kinect: a new burst result from the :kinect process' state, judged once [MARGIN_MS] passed. */
    private fun kinect(now: Long) {
        val l = svc.kinect.state?.optJSONObject("light") ?: return
        val seq = l.optInt("seq", -1)
        if (seq < 0 || seq == kinectSeq) return
        kinectSeq = seq
        val v = l.optDouble("value", Double.NaN)
        if (v.isNaN() || v < 0) return
        // When it was measured, on our clock: the state is as old as the bridge's last read.
        val at = svc.kinect.stateAt - l.optLong("age_ms", 0L)
        val dur = l.optLong("dur_ms", KINECT_BURST_MS)
        pending += Pending(RoomLight.Source.KINECT, v, l.optBoolean("lit"), at - dur - MARGIN_MS, at + MARGIN_MS)
    }

    /**
     * The HY450's own camera, only while no Kinect of this room reports, with the lamp off or over a dark
     * picture, and never while a camera keystone, auto-align or focus run holds the camera.
     */
    private fun camera(now: Long) {
        if (!ProjectorCamera.present()) return
        val mode = WallScreen.light.mode(now)
        if (mode != camMode) {
            camMode = mode
            camDue = now + if (mode == ScreenLight.Mode.OFF) CAM_FIRST_MS else CAM_LIT_FIRST_MS
        }
        if (mode == ScreenLight.Mode.NONE || now < camDue) return
        if (AutoAlignRun.running || FocusRun.running || FactoryKeystone.running) return
        if (ProjectorCamera.watched()) return // someone watches the live view (automatic exposure): next turn
        camDue = now + CAM_EVERY_MS
        val mine = svc.room.myRoom()
        val kinects = readings.values.any { it.source == RoomLight.Source.KINECT && roomOf(it.unit) == mine &&
            now - it.atMs <= RoomLight.FRESH_MS }
        if (kinects) return
        val lit = mode == ScreenLight.Mode.LIT_DARK
        val t0 = SystemClock.elapsedRealtime()
        val v = try { grab() } finally { if (lit) ProjectorCamera.close() } // the vendor's keystone finds it free
        val t1 = SystemClock.elapsedRealtime()
        if (v != null) pending += Pending(RoomLight.Source.CAMERA, v, lit, t0 - MARGIN_MS, t1 + MARGIN_MS)
    }

    /** Measurements whose window is over: kept if the wall held one measurable mode throughout. */
    private fun judge(now: Long, me: String) {
        val it = pending.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (now < p.toMs) continue
            it.remove()
            if (!WallScreen.light.covers(p.lit, p.fromMs, p.toMs, now)) {
                if (now - dropLogged > 60_000L) {
                    dropLogged = now
                    AgentLog.add("room light: ${p.source.id} reading dropped: the picture or the lamp changed during it")
                }
                continue
            }
            val t = RoomLight.thresholds(p.source)
            val v = RoomLight.corrected(p.raw, t, p.lit)
            val level = (if (p.source == RoomLight.Source.KINECT) kinectLevel else cameraLevel).update(v)
            val age = (now - (p.toMs - MARGIN_MS)).coerceAtLeast(0L)
            readings[me] = RoomLight.Reading(me, p.source, level, v, now, age, lit = p.lit).also(::save)
        }
    }

    /**
     * Median luma per 100 units of exposure: dim exposure first, daylight exposure when it saturates.
     * The median, not the mean (v2): with the lamp on, the menu's few lit cards are in the camera's view
     * and must not count; on an evenly lit wall the two are the same (v1's thresholds hold).
     */
    private fun grab(seen: MutableList<Pair<Int, Double>>? = null): Double? {
        for (exp in intArrayOf(CAM_EXP_DIM, CAM_EXP_DAY)) {
            ProjectorCamera.exposure(exp)?.let { AgentLog.add("room light: camera exposure: $it"); return null }
            val f = ProjectorCamera.grab(3, 2).getOrElse { AgentLog.add("room light: camera: ${it.message}"); return null }
            val med = median(f.luma)
            seen?.add(exp to med)
            if (med < 230 || exp == CAM_EXP_DAY) return med / exp * 100.0
        }
        return null
    }

    /** Median of 0..255 values, through a histogram (no sort of the 300k pixels). */
    private fun median(v: FloatArray): Double {
        if (v.isEmpty()) return 0.0
        val h = IntArray(256)
        for (x in v) h[x.toInt().coerceIn(0, 255)]++
        var n = 0
        for (i in 0 until 256) { n += h[i]; if (n * 2 >= v.size) return i + 0.5 }
        return 255.0
    }

    /**
     * Calibration (`POST /api/dev/room-light/camera`): one camera reading now, even where a Kinect
     * reports, to compare the two sources. Lamp off, or lamp on over a dark picture (then `value` is
     * the raw one and `corrected` takes the lamp's share off); changes no reading or level.
     */
    @Synchronized fun probeCamera(): Json.Obj {
        if (!ProjectorCamera.present()) return Json.obj("error" to "no projector camera")
        val mode = WallScreen.light.mode(SystemClock.elapsedRealtime())
        if (mode == ScreenLight.Mode.NONE) return Json.obj("error" to "lamp lit over a picture that isn't dark", "screen" to WallScreen.json())
        if (AutoAlignRun.running || FocusRun.running || FactoryKeystone.running) return Json.obj("error" to "camera busy")
        val lit = mode == ScreenLight.Mode.LIT_DARK
        val seen = mutableListOf<Pair<Int, Double>>()
        val v = try { grab(seen) } finally { if (lit) ProjectorCamera.close() }
        val c = v?.let { RoomLight.corrected(it, RoomLight.CAMERA, lit) }
        return Json.obj("value" to v?.let { Json.round1(it) }, "lit" to lit, "corrected" to c?.let { Json.round1(it) },
            "level" to c?.let { RoomLight.level(it, RoomLight.CAMERA).id },
            "medians" to seen.map { (e, m) -> Json.obj("exposure" to e, "median" to Json.round1(m)) })
    }
}
