package io.github.bogdanr.polyorama.agent.midi

import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Dark
import io.github.bogdanr.polyorama.agent.audio.Volume
import io.github.bogdanr.polyorama.agent.launcher.KeyLog
import io.github.bogdanr.polyorama.agent.launcher.QuickMenuActivity
import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceTargets
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.Favourites
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Which target a controller's surface plays on this wall (SMC-PAD plan PD2), from what is in front: the
 * Experimental synth's screen, VMS-1 running here with the menu closed, else the room (the remote). VMS-1's (PD4) and
 * the synth's (PD5) surfaces are one per device ([SurfaceTargets.perDevice]).
 */
class PadTargets(private val svc: AgentService) {
    val targets = SurfaceTargets { _ -> RemoteSurfaceTarget(PadRemote(svc)) { System.currentTimeMillis() } }
    /** The room's volume for VMS-1's K1 in Session and Songs: the remote's own way to it. */
    private val room by lazy { PadRemote(svc) }

    init {
        // PD5: the Experimental synth's surface, one per device (its held notes, octaves and the source it plays as)
        targets.perDevice(SurfaceTargets.Front.SYNTH) { addr ->
            io.github.bogdanr.polyorama.core.instrument.ExpSynthSurfaceTarget(
                io.github.bogdanr.polyorama.agent.instrument.PadSynth(svc, "midi:$addr")) { System.currentTimeMillis() }
        }
        // PD4: VMS-1's surface, one per device (its mode, held bass keys, octave and pen); it plays the wall's instrument,
        // whose one door takes every action to the wall that is heard
        targets.perDevice(SurfaceTargets.Front.VMS) { _ ->
            io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget({
                io.github.bogdanr.polyorama.agent.vms.VmsHost.let { if (it.active) it.vms else null }
            }, { io.github.bogdanr.polyorama.agent.vms.VmsHost.speakers() }, { room.volume() }, { room.setVolume(it) }) { System.currentTimeMillis() }
        }
    }

    /** What is in front now; the cluster's state is read only while VMS-1 runs (the menu over it is the remote's). */
    fun front(): SurfaceTargets.Front = SurfaceTargets.front(
        synthScreen = io.github.bogdanr.polyorama.agent.instrument.InstrumentActivity.current != null,
        vmsRunning = io.github.bogdanr.polyorama.agent.vms.VmsHost.active,
        menuOpen = io.github.bogdanr.polyorama.agent.vms.VmsHost.active && runCatching { svc.cluster.view().state.menu }.getOrDefault(false),
    )

    fun pick(d: MidiHub.Device): SurfaceTarget? = targets.pick(d.addr, front(), remoteOn())

    @Volatile private var remoteAt = 0L
    @Volatile private var remote = true

    /** The unit setting `midi_remote` (default on), read at most once a second (the hub asks per message). */
    fun remoteOn(): Boolean {
        val now = System.currentTimeMillis()
        if (now - remoteAt > 1000) { remoteAt = now; remote = runCatching { svc.settings.effective("midi_remote") != "false" }.getOrDefault(true) }
        return remote
    }
}

/**
 * The pad's remote, done the room's way (PD2): keys go where the IR remote's and the DualShock's go ([ApiServer.padKey]:
 * the wall the remote commands, a wall screen in front, the launcher's reducer), the volume is the room's ([Volume]),
 * Play and Stop reach the media session of that wall. Nothing here waits on the MIDI thread: the work runs in order on
 * one thread of its own.
 */
class PadRemote(private val svc: AgentService) : RemoteSurfaceTarget.Sink {

    override fun key(k: Key, repeat: Int) {
        // a held arrow's repeats are dropped while the keys before them still travel (a peer call each)
        if (repeat > 0 && queued.get() > 1) return
        bg("key") {
            KeyLog.note(System.currentTimeMillis(), "pad ${k.name.lowercase()}${if (repeat > 0) " r$repeat" else ""}")
            svc.lamp.touch("pad")
            svc.server?.padKey(k, repeat, false)?.let { AgentLog.add("pad: ${k.name.lowercase()} not sent: $it") }
        }
    }

    override fun wake(): Boolean {
        if (svc.lamp.lit && !Dark.on) return true
        // The keys go to the wall the remote commands: this wall's lamp only matters when that is this wall. Dark for a
        // video on another wall (VD1) or switched off while another wall is in use, swallowing every press left YouTube
        // with no arrows, no Play, no Home from the pad (owner 2026-12-04 21:28, p1 dark for the video on wall 3: "It
        // seems to be related if the lamps are on or not on the other projectors")
        if (svc.lamp.videoDark || svc.server?.activeUnit() != null) return true
        KeyLog.note(System.currentTimeMillis(), "pad: lamp-off key")
        bg("wake") { svc.lamp.keyOn("pad") }
        return false
    }

    override fun volume(): Int = Volume.room.let { if (it.known) it.level else -1 }

    override fun setVolume(level: Int) = bg("volume") {
        val r = Volume.room
        if (r.known) Volume.setRoom(svc, r.copy(level = level.coerceIn(0, 100), muted = false), "pad")
    }

    override fun mute() = bg("mute") { Volume.toggleMute("pad") }

    // Play and Pause act on the wall the remote commands: only it knows whether an app is in front ([transport]); a wall
    // on an older build (false) gets the menu's meaning from here, OK through the key path and the room's mute.
    override fun play() = bg("play") {
        when (svc.server?.onActive("/api/midi/remote?transport=play")) {
            null -> transport(svc, "play")
            false -> svc.server?.padKey(Key.OK, 0, false)
            true -> {}
        }
    }

    override fun record() = bg("record") {
        svc.tutorialOrNull?.event("start", Scenes.VMS.id, io.github.bogdanr.polyorama.core.tutorial.Input.PAD)   // PD8: the pad lesson's Rec step
        when (svc.server?.onActive("/api/midi/remote?transport=record")) {
            null -> transport(svc, "record")
            false -> startItem(svc, Scenes.VMS.id)
            true -> {}
        }
    }

    override fun pause() = bg("pause") {
        when (svc.server?.onActive("/api/midi/remote?transport=pause")) {
            null -> transport(svc, "pause")
            false -> Volume.toggleMute("pad")
            true -> {}
        }
    }

    override fun wall(d: Int) = bg("wall") {
        val v = svc.cluster.view()
        val i = v.live.indexOf(v.active)
        val to = if (i < 0) null else v.live.getOrNull(i + d)   // the room's ends stop, as Left/Right do while a scene runs
        if (to == null) return@bg
        svc.cluster.quietTarget(to)
        // An app in front there draws no menu or picker, so nothing showed which wall now has the remote: that wall
        // identifies itself (owner 2026-12-04: "when an arrow moves the active screen to the one that is already running
        // an app such as youtube we should still identify the projector, maybe with our identify functionality")
        when (svc.server?.onWall(to, "/api/midi/remote?arrived=1")) {
            null -> if (to == svc.cluster.prefs.wall) arrived(svc)
            else -> {}
        }
    }

    // The quick menu and the chip show on the wall the remote commands, where the pad's keys go (a quick menu here could
    // not be driven: its arrows would reach the other wall); here when that wall is this one, or it can't show them.
    override fun quickMenu() = bg("quick") {
        if (svc.server?.onActive("/api/midi/remote?quick=1") != true) toggleQuickMenu(svc)
    }

    override fun lampOff() = bg("lamp") {
        AgentLog.add("pad: Lamp held: the room's walls off")
        // the other walls first, this one last (as the menu's Standby all)
        val (r, err) = Actions.resolve(Actions.STANDBY, emptyMap())
        if (r != null) svc.actions.runAll(r, exempt = true, who = "pad", self = false) else AgentLog.add("pad: standby: $err")
        AgentLog.add("pad: lamp: ${svc.lamp.off("pad", manual = true)}")
    }

    override fun identify() = bg("identify") {
        val (r, err) = Actions.resolve(Actions.IDENTIFY, emptyMap())
        if (r != null) svc.actions.runAll(r, exempt = true, who = "pad", self = true) else AgentLog.add("pad: identify: $err")
    }

    override fun start(id: String) = run {
        svc.tutorialOrNull?.event("start", id, io.github.bogdanr.polyorama.core.tutorial.Input.PAD)   // PD8: the pad lesson's Fav / Rec steps
        startNow(id)
    }

    private fun startNow(id: String) = bg("start") { startItem(svc, id) }

    override fun favourites(): List<String> = runCatching {
        Favourites.parse(svc.settings.effective("favourites")).filter { it.startsWith(Favourites.ITEM) }.map { it.removePrefix(Favourites.ITEM) }
    }.getOrDefault(emptyList())

    override fun chip(c: RemoteSurfaceTarget.Chip?) = bg("chip") {
        val path = "/api/midi/remote?chip=" + (c?.let { "${it.text}&ring_ms=${it.ringMs}" + if (it.icon.isNotEmpty()) "&icon=${it.icon}" else "" } ?: "")
        if (svc.server?.onActive(path) != true) showChip(svc, c)
    }

    /**
     * `<` held for the menu (PD9): its icon ([c], null = away) where the menu will come: here when [local] (VMS-1, the synth
     * play on this wall), else on the wall the remote commands, as the other chips.
     */
    fun menuChip(local: Boolean, c: RemoteSurfaceTarget.Chip?) { if (local) showChip(svc, c) else chip(c) }

    /**
     * `<` held 3 s (PD9): Home, the menu from anything, here when [local] or on the wall the remote commands. Walls that were
     * dark only light up, as with any of the remote's pads. Called on the MIDI thread: the key goes on the queue.
     */
    fun menu(local: Boolean) {
        if (!local && !wake()) return
        bg("menu") {
            KeyLog.note(System.currentTimeMillis(), "pad home (< held)")
            svc.lamp.touch("pad")
            val err = if (local) svc.server?.hereKey(Key.HOME) else svc.server?.padKey(Key.HOME, 0, false)
            err?.let { AgentLog.add("pad: < held: home not sent: $it") }
        }
    }

    private val queued = AtomicInteger()

    private fun bg(what: String, f: () -> Unit) {
        queued.incrementAndGet()
        try {
            work.execute {
                try { f() } catch (e: Exception) { CrashLog.caught("pad $what", e) } finally { queued.decrementAndGet() }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) { queued.decrementAndGet() }
    }

    companion object {
        private val ui = Handler(Looper.getMainLooper())

        fun showChip(svc: AgentService, c: RemoteSurfaceTarget.Chip?) { ui.post { PadChip.show(svc, c) } }

        /** The remote just came to this wall from the pad's arrows: an app in front gets the Identify frame and number. */
        fun arrived(svc: AgentService): String =
            if (io.github.bogdanr.polyorama.agent.apps.AppKeys.foreign) { if (svc.identifyHere()) "identified" else "no_overlay" } else "menu"

        /** Starts catalogue item [id]; already on, the menu over it closes (Back) and nothing starts again. Blocking. */
        fun startItem(svc: AgentService, id: String) {
            val v = svc.cluster.view()
            if (Nav.runningId(v.state) == id) { if (v.state.menu) svc.server?.padKey(Key.BACK, 0, false); return }
            val r = svc.catalog.start(id, who = "pad")
            if (!r.ok) AgentLog.add("pad: start $id: ${r.error}")
        }

        /**
         * The pad's Play ([play] true) or Pause on this wall, the one the remote commands. With an app in front (YouTube,
         * Plex, HBO Max): its media session plays, or pauses (Pause on something paused plays it again, as a remote's
         * pause key does); an app without one gets the play/pause key. Otherwise the menu's: Play = OK, Pause = mute.
         * Returns what it did, for the log and `/api/midi/remote`.
         */
        fun transport(svc: AgentService, what: String): String {
            val play = what == "play"
            if (io.github.bogdanr.polyorama.agent.apps.AppKeys.foreign) {
                if (what == "record") return "app:none"
                val action = if (play) "play" else "toggle"
                val sent = runCatching { svc.media.access() && svc.media.send(action) }.getOrDefault(false)
                if (sent) return "app:$action"
                if (io.github.bogdanr.polyorama.agent.apps.AppKeys.press(Key.PLAY_PAUSE)) return "app:key"
            }
            if (what == "record") { startItem(svc, Scenes.VMS.id); return "vms" }
            if (play) { svc.server?.padKey(Key.OK, 0, false); return "ok" }
            Volume.toggleMute("pad"); return "mute"
        }

        fun toggleQuickMenu(svc: AgentService) {
            ui.post {
                try {
                    if (QuickMenuActivity.open) QuickMenuActivity.closeAll()
                    else svc.startActivity(Intent(svc, QuickMenuActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                } catch (e: Exception) { CrashLog.caught("pad quick menu", e) }
            }
        }

        /** One thread for every pad's remote: the keys keep their order. */
        private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "pad-remote").apply { isDaemon = true } }
    }
}
