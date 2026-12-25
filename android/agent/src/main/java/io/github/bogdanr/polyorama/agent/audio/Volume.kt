package io.github.bogdanr.polyorama.agent.audio

import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.RoomVolume
import io.github.bogdanr.polyorama.core.remote.UiState
import kotlin.math.roundToInt

/**
 * The room's volume (volume plan v2; v1 was one volume per projector, and the IR remote moved all
 * of them at once, each on its own, each with Android's bar).
 *
 * One level for the room, in the replicated launcher state ([RoomVolume] in [UiState]): the
 * remote's volume keys go through the cluster remote like any key ([io.github.bogdanr.polyorama.agent.gamepad.PadKeys]
 * takes them over any app), so one press heard by three projectors is one step, applied by the
 * active wall and on every wall within a datagram. Each projector plays it plus its own trim
 * (`volume_trim`, unit setting) on Android's media stream; the active wall shows [VolumeOverlay].
 *
 * The state is the authority; the cluster setting `volume` is its saved copy: the projector that
 * made a change writes it [SAVE_MS] after the last press, and a fresh room starts from it. A
 * `volume` write from the web UI, the phone or HA becomes a state change ([setRoom]).
 *
 * Safe start (the Z-5500 has no volume knob of its own any more): the first level after an agent
 * start is reached in a short ramp from below, never a jump up. A USB sound card plugged in or out
 * (Android keeps one volume per output) gets the room's level again at once.
 *
 * With a USB sound card (the 5.1 speakers; owner 2026-12-25), three rules: a projector that boots starts the room at
 * [RoomVolume.START_MAX] at most, so does a video app opened on it, and a held volume Up stops at [RoomVolume.HOLD_STOP].
 *
 *   GET  /api/volume   {"volume":0-100,"muted":b,"trim":n,"heard":0-100,"level":n,"max":n}
 *   POST /api/volume   volume=0-100 | step=up|down [held=1: a key held down] | mute=1|0|toggle
 */
object Volume {
    private const val STREAM = AudioManager.STREAM_MUSIC
    private const val SAVE_MS = 1_000L
    private const val RAMP_MS = 1_200L
    private val main = Handler(Looper.getMainLooper())
    /**
     * Android's media volume is read and set here, never on the main thread: setStreamVolume took
     * seconds on p3 (HY450, 2026-12-04: main thread stuck 2.4-5.9 s in [set] while a held key
     * stepped the room), the key filter ([io.github.bogdanr.polyorama.agent.gamepad.PadKeys]) runs on
     * the main thread, Android gives it 500 ms, and the volume keys then went on to Android: its own
     * bar on that wall, and a "room N by Android" change for every wall.
     */
    private val audio = Handler(android.os.HandlerThread("volume").apply { start() }.looper)

    /** The room's volume as this unit last saw it (main thread writes). */
    @Volatile var room = RoomVolume(); private set
    /** The stream index we last set, and until when Android's own changes are expected (output switch). [audio] thread. */
    @Volatile private var applied = -1
    @Volatile private var quietUntil = 0L
    private var started = false
    private var ramped = false
    /** This unit has a USB sound card (main thread). */
    private var card = false
    private var videoOpen: io.github.bogdanr.polyorama.core.audio.VideoOpen? = null
    /** How long after the projector's start the room's level still counts as the boot's (the other walls may answer late). */
    private const val BOOT_MS = 180_000L

    private fun am(ctx: Context) = ctx.getSystemService(AudioManager::class.java)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)

    /** What Android plays now on this unit, 0-100. */
    fun percent(ctx: Context): Int {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(STREAM).coerceAtLeast(1)
        return (a.getStreamVolume(STREAM) * 100.0 / max).roundToInt()
    }

    /** The saved trim, inside today's ±5 steps (a wall trimmed ±30 before 2026-11-27 reads as ±25). */
    fun trim(ctx: Context): Int = clampTrim(prefs(ctx).getInt("volume_trim", 0))

    private fun clampTrim(v: Int): Int = SettingsRegistry.TRIM_MAX.let { v.coerceIn(-it, it) }

    fun setTrim(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt("volume_trim", clampTrim(v)).apply()
        main.post { apply(ctx, room); if (room.known) VolumeOverlay.show(ctx, RoomVolume.heard(room, trim(ctx)), room.muted) }
    }

    /** The step of Android's media stream this unit's sound is at, whatever output Android is on; null: not known yet. */
    fun index(ctx: Context): Int? = room.takeIf { it.known }?.let { (RoomVolume.heard(it, trim(ctx)) * am(ctx).getStreamMaxVolume(STREAM) / 100.0).roundToInt() }

    /** The room's level 0-100 for the settings rows (null before any wall knows it). */
    fun level(): Int? = room.takeIf { it.known }?.level

    fun muted() = room.known && room.muted

    /** From the web UI, the phone, HA or a step: a state change, shown and saved like a press. */
    fun setRoom(svc: AgentService, v: RoomVolume, who: String) {
        val now = svc.showMs()
        svc.cluster.setVolume(v.copy(tMs = now))
        AgentLog.add("volume: room ${if (v.muted) "muted" else v.level.toString()} by $who")
    }

    /** One step of the room's volume (the quick menu). */
    fun step(up: Boolean, who: String, repeat: Int = 0) {
        val svc = AgentService.instance ?: return
        room.press(if (up) Key.VOL_UP else Key.VOL_DOWN, repeat, 1, svc.cluster.cardInRoom())?.let { setRoom(svc, it, who) }
    }

    fun toggleMute(who: String) {
        val svc = AgentService.instance ?: return
        if (room.known) setRoom(svc, room.copy(muted = !room.muted), who)
    }

    fun start(svc: AgentService) {
        if (started) return
        started = true
        look(svc)
        svc.cluster.addListener { s, _ -> onState(svc, s) }
        // No wall said anything yet (the whole room just started): the saved level, else what Android plays.
        main.postDelayed({ seed(svc) }, 3_000)
        am(svc).registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = outputs(svc, added)
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = outputs(svc, removed)
        }, main)
        svc.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) == STREAM) audio.post { foreign(svc) }
            }
        }, IntentFilter("android.media.VOLUME_CHANGED_ACTION"))
    }

    private fun seed(svc: AgentService) {
        if (room.known) return
        val saved = svc.store.effectiveCluster("volume")?.toIntOrNull()
        val lv = (saved ?: (percent(svc) - trim(svc))).coerceIn(0, RoomVolume.MAX)
        svc.cluster.setVolume(RoomVolume(lv))
        AgentLog.add("volume: room starts at $lv (${if (saved != null) "saved" else "as Android had it"})")
    }

    /** Whether a USB sound card is there now. True when it just came. */
    private fun look(svc: AgentService): Boolean {
        val was = card
        card = try {
            am(svc).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        } catch (e: RuntimeException) { was }
        svc.cluster.setCard(card)
        return card && !was
    }

    /** Just booted with the card, and [v] is a level from before (saved, or the other walls'), not one somebody sets now. */
    private fun bootTooLoud(svc: AgentService, v: RoomVolume) = card && v.level > RoomVolume.START_MAX &&
        SystemClock.elapsedRealtime() < BOOT_MS && !(v.tMs > 0 && svc.showMs() - v.tMs < 3_000)

    private fun quieter(svc: AgentService, v: RoomVolume, why: String) {
        AgentLog.add("volume: ${v.level} -> ${RoomVolume.START_MAX}, $why (USB sound card)")
        svc.cluster.setVolume(RoomVolume(RoomVolume.START_MAX, v.muted, svc.showMs()))
    }

    /** What is in front, every 2 s from the lamp's loop: a video app opened on the card starts at [RoomVolume.START_MAX] at most. */
    fun front(svc: AgentService, pkg: String?, home: Boolean) = main.post {
        val opened = (videoOpen ?: io.github.bogdanr.polyorama.core.audio.VideoOpen(svc.packageName).also { videoOpen = it }).step(pkg, home)
        if (opened && card && room.level > RoomVolume.START_MAX) quieter(svc, room, "$pkg opened")
    }.let {}

    private fun onState(svc: AgentService, s: UiState) {
        val v = s.vol
        if (!v.known || v == room) return
        if (bootTooLoud(svc, v)) { quieter(svc, v, "the projector started"); return }
        val first = !room.known
        room = v
        apply(svc, v)
        svc.mirror?.volume(v)
        // A press or a web/HA change shows on the room's main wall (every wall plays it); a seed or an old state arriving does not.
        if (v.tMs > 0 && svc.showMs() - v.tMs < 3_000 && shows(svc)) {
            if (VolumeOverlay.can(svc)) VolumeOverlay.show(svc, v.level, v.muted)
            else am(svc).adjustStreamVolume(STREAM, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
        }
        // The wall that wrote it saves it, once the presses stop.
        if (s.writer == svc.cluster.prefs.wall && v.tMs > 0) { main.removeCallbacks(save); main.postDelayed(save, SAVE_MS) }
        if (!first) Events.publish("settings", Json.write(Json.obj("keys" to listOf("volume"), "scope" to "cluster", "volume" to v.level, "muted" to v.muted)))
    }

    /**
     * Whether the room's volume shows on this wall (owner 2026-11-17: "only on the main screen"; it was on every
     * wall at once): on the wall the remote commands, the one the menu opens on. A wall by itself is that wall.
     */
    private fun shows(svc: AgentService): Boolean = svc.cluster.view().active.let { it < 0 || it == svc.cluster.prefs.wall }

    private val save = Runnable {
        val svc = AgentService.instance ?: return@Runnable
        val lv = room.level
        if (room.known && svc.store.effectiveCluster("volume") != lv.toString()) svc.store.put(Keys.set("volume"), lv.toString(), "volume")
    }

    /** This unit plays [v]: room level + trim on the media stream; the first time, a ramp from below. Any thread. */
    private fun apply(ctx: Context, v: RoomVolume) {
        if (!v.known) return
        // Only the newest level counts: a held key's steps don't queue up behind a slow audio HAL.
        audio.removeCallbacksAndMessages(APPLY)
        audio.postAtTime({ applyNow(ctx, v) }, APPLY, SystemClock.uptimeMillis())
    }

    private val APPLY = Any()

    private fun applyNow(ctx: Context, v: RoomVolume) {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(STREAM)
        val want = (RoomVolume.heard(v, trim(ctx)) * max / 100.0).roundToInt()
        val cur = a.getStreamVolume(STREAM)
        audio.removeCallbacks(rampStep)
        if (!ramped && want > cur) { ramped = true; ramp(ctx, cur, want); return }
        ramped = true
        set(a, want)
    }

    private var rampStep = Runnable {}

    private fun ramp(ctx: Context, from: Int, to: Int) {
        val a = am(ctx)
        val steps = (to - from).coerceAtLeast(1)
        val every = (RAMP_MS / steps).coerceAtLeast(20)
        var at = from
        rampStep = object : Runnable {
            override fun run() {
                at++
                set(a, at)
                if (at < to) audio.postDelayed(this, every)
            }
        }
        audio.postDelayed(rampStep, every)
    }

    private fun set(a: AudioManager, index: Int) {
        applied = index
        if (a.getStreamVolume(STREAM) != index) a.setStreamVolume(STREAM, index, 0)
    }

    /** A USB card (or headphones) came or went: Android switched to that output's own volume. */
    private fun outputs(svc: AgentService, list: Array<out AudioDeviceInfo>) {
        if (list.none { it.isSink }) return
        if (look(svc) && room.known && bootTooLoud(svc, room)) quieter(svc, room, "the projector started")
        outputSwitched(svc)
    }

    /** Android's media sound goes to another output from now on (also by our own doing: [LiveOut]). */
    fun outputSwitched(svc: AgentService) {
        quietUntil = SystemClock.uptimeMillis() + 2_000
        for (ms in longArrayOf(300, 1_200)) main.postDelayed({ apply(svc, room) }, ms)
    }

    /**
     * Android's media volume moved and we didn't move it: Android took a volume key itself (the key
     * filter is off) or an app changed it. That is the room's new level, so the walls stay together.
     * [audio] thread.
     */
    private fun foreign(svc: AgentService) {
        val a = am(svc)
        val idx = a.getStreamVolume(STREAM)
        if (idx == applied || SystemClock.uptimeMillis() < quietUntil || !room.known) return
        val max = a.getStreamMaxVolume(STREAM).coerceAtLeast(1)
        val lv = ((idx * 100.0 / max).roundToInt() - trim(svc)).coerceIn(0, RoomVolume.MAX)
        applied = idx
        if (lv != room.level || room.muted) main.post { setRoom(svc, RoomVolume(lv), "Android") }
    }

    fun json(ctx: Context, v: RoomVolume = room): Json.Obj {
        val a = am(ctx)
        return Json.obj("volume" to v.level, "muted" to v.muted, "trim" to trim(ctx), "heard" to RoomVolume.heard(v, trim(ctx)),
            "level" to a.getStreamVolume(STREAM), "max" to a.getStreamMaxVolume(STREAM))
    }

    fun handle(svc: AgentService, method: String, q: Map<String, String>, who: String): Pair<Int, String> {
        if (method == "POST") {
            if (!room.known) return 503 to Json.of("error" to "the room's volume is not known yet")
            val v = q["volume"]?.toIntOrNull()
            val next = when {
                v != null && v in 0..100 -> room.copy(level = v, muted = false)
                q["step"] == "up" -> room.press(Key.VOL_UP, if (q["held"] == "1") 1 else 0, 1, svc.cluster.cardInRoom())
                q["step"] == "down" -> room.press(Key.VOL_DOWN, 0, 1)
                q["mute"] == "1" -> room.copy(muted = true)
                q["mute"] == "0" -> room.copy(muted = false)
                q["mute"] == "toggle" -> room.copy(muted = !room.muted)
                else -> return 400 to Json.of("error" to "volume=0-100, step=up|down or mute=1|0|toggle")
            }
            next?.let { setRoom(svc, it, who) }
            return 200 to Json.write(json(svc, next ?: room))
        } else if (method != "GET") return 405 to Json.of("error" to "GET or POST")
        return 200 to Json.write(json(svc))
    }
}
