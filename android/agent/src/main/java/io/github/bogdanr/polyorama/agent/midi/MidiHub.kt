package io.github.bogdanr.polyorama.agent.midi

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiFrames
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One pipeline for every MIDI device (SMC-PAD plan, PD0): Bluetooth ([io.github.bogdanr.polyorama.agent.bluetooth.Bt]
 * hands its packets to [feed]), USB ([UsbMidi], always open) and `POST /api/midi/inject` all come in here.
 *
 * Per device: a framer (running status, SysEx), its profile ([ControllerProfile]: the asset or an override, else a
 * generic one drawn from what it sent), the last value of each element and which ones were touched, a ring of the
 * last [LOG_MAX] messages, and a [Surface] when the profile has one. Messages no element of a written profile
 * explains go to `files/midi/unknown.jsonl` (at most 1 MB with its `.old`).
 *
 * Where a message goes, first match wins:
 * 1. [live]: Pad Live open for this device (PD1) takes it alone.
 * 2. The device's [Surface], when [targets] gives one for it (PD2 remote, PD4 VMS-1, PD5 synth).
 * 3. Today's paths, unchanged: VMS-1 on this wall ([io.github.bogdanr.polyorama.agent.vms.VmsHost.midi], a pad's
 *    profile playing its drums chromatically), then the Experimental synth ([io.github.bogdanr.polyorama.agent.instrument.InstrumentMidi]),
 *    then the Bluetooth test's synth window.
 *
 * Events: `midi` {addr, kind, ch, num, value, element, bank, hex} for every message, notes, transport and buttons at
 * once, knobs and the like at most every [COALESCE_MS] per element (the last value always comes); [watch] gets
 * every one unthrottled. A Bluetooth device's notes and knobs still go out as the `bluetooth` key/ctl events (CN8).
 *
 * Addresses: a Bluetooth device's MAC, `usb:<sha>:<port>` for a USB port; the source id the instruments use is
 * `midi:<addr>` (so `midi:usb:<sha>:<port>`, as before).
 */
class MidiHub(private val svc: AgentService) {
    /** A logged message: [msg] or a whole [sysex]; [element] when the profile explains it. */
    class Line(val ms: Long, val msg: MidiMsg?, val sysex: ByteArray?, val element: String?, val bank: Int)

    /** A device (a USB port counts as one). Read and changed under its own lock. */
    inner class Device(val addr: String, val transport: String, @Volatile var name: String, val legacy: String?) {
        val source get() = "midi:$addr"
        val framer = MidiFrames(transport = true) { sx -> sysex(this, sx) }
        val notes = LinkedHashSet<Int>()
        val ccs = LinkedHashSet<Int>()
        @Volatile var profile: ControllerProfile = generic(this)
        @Volatile var surface: Surface? = null
        /** The views its surface shows, built off the input's lock ([views]); null = none yet. */
        @Volatile var views: Views? = null
        /** Something played since [views] was built: the next reader builds anew (no sooner than [VIEW_MIN_NS]). */
        @Volatile var viewsStale = false
        /** Only one reader builds at a time; the input never takes this. */
        val viewLock = Any()
        /** When the packet being handled reached [feed] (ns), and when the last pad or key down did. */
        var packetNs = 0L
        @Volatile var hitNs = 0L
        /** The last [hitNs] the HUD has been counted for. */
        var hudNs = 0L
        val values = LinkedHashMap<String, Int>()
        val touched = LinkedHashSet<String>()
        var bank = 0
        val log = ArrayDeque<Line>()
        var unknown = 0
        var count = 0L
        var lastMs = 0L
        @Volatile var connected = true
        var nameAskedMs = 0L
    }

    /** Pad Live (PD1): true = it took the message. */
    @Volatile var live: ((Device, MidiMsg, ControllerProfile.Hit?) -> Boolean)? = null

    /** The device Pad Live shows now, or null; set by the screen ([io.github.bogdanr.polyorama.agent.launcher.MidiLiveActivity]). */
    @Volatile var liveAddr: String? = null
    /** Pad Live's model, for `GET /api/midi/state` `live`. */
    @Volatile var liveModel: io.github.bogdanr.polyorama.core.midi.LiveModel? = null

    /**
     * Which target each surface plays (PD2): the remote in the room, VMS-1's or the synth's surface when PD4/PD5 put
     * theirs in [PadTargets.targets]; null with an instrument in front that has none, or with `midi_remote` off.
     */
    val surfaces by lazy { PadTargets(svc) }

    /** What a device with a surface plays now (PD2/PD4/PD5); null = nothing, today's paths. */
    @Volatile var targets: (Device) -> SurfaceTarget? = { surfaces.pick(it) }

    /**
     * What device [d]'s surface would show now if Pad Live weren't open (Pad Live labels the pads with it), or null
     * when nothing would take it. The mode the surface is in when it already plays that target, else the first.
     */
    fun preview(d: Device): io.github.bogdanr.polyorama.core.midi.SurfaceView? = views(d)?.let { it.banks[it.bank] }

    /**
     * What device [d]'s surface would show in [bank] now (PD7: the pad's lights paint both banks), as [preview]; null when
     * nothing would take it.
     */
    fun lightsView(d: Device, bank: Int): io.github.bogdanr.polyorama.core.midi.SurfaceView? {
        val v = views(d) ?: return null
        val raw = v.banks.getOrNull(bank) ?: return null
        return if (v.live && bank == v.bank) runCatching { v.surface.cued(raw) }.getOrDefault(raw) else raw
    }

    /**
     * The view of the first connected device whose surface would play target [id] now (`synth`: the Experimental synth's
     * HUD, PD5), or null. Shown before the pad is touched too ([Surface.preview]: `modeAt` 0 until it plays).
     */
    fun surfaceFor(id: String, hud: Boolean = false): io.github.bogdanr.polyorama.core.midi.SurfaceView? {
        for (d in devices.values) {
            if (!d.connected) continue
            val v = views(d)?.takeIf { it.target.id == id } ?: continue
            // the time from a hit reaching the hub to the drawing thread having a view built after it
            if (hud) { val h = d.hitNs; if (h > d.hudNs && v.at >= h) { d.hudNs = h; lat.hud(System.nanoTime() - h) } }
            return v.banks[v.bank]
        }
        return null
    }

    /**
     * What a surface shows, both banks, as one reader built it: [banks] are [Surface.preview] of [target] (not cued);
     * [live] = [target] is what the surface plays, in [bank]. [at]: when the build began (ns).
     */
    class Views(val at: Long, val target: SurfaceTarget, val surface: Surface, val bank: Int, val live: Boolean,
                val banks: List<io.github.bogdanr.polyorama.core.midi.SurfaceView>)

    /**
     * [d]'s views, at most [VIEW_NS] old (or [VIEW_MIN_NS] after a hit). Built by whichever reader comes (the HUD's
     * drawing thread, the lights, Pad Live) WITHOUT the device's lock: the input path never waits behind a view. A build
     * that meets the input mid-change (a collection changed under it) keeps the last views; the next one is 
     * a few ms later.
     */
    private fun views(d: Device): Views? {
        fun fresh(v: Views?, now: Long) = v != null && now - v.at < (if (d.viewsStale) VIEW_MIN_NS else VIEW_NS)
        d.views.let { if (fresh(it, System.nanoTime())) return it }
        synchronized(d.viewLock) {
            val now = System.nanoTime()
            d.views.let { if (fresh(it, now)) return it }
            val s = d.surface ?: run { d.views = null; return null }
            val t = runCatching { targets(d) }.getOrNull() ?: run { d.views = null; return null }
            d.viewsStale = false
            return try {
                val bank = s.bank
                val live = t === s.target
                Views(now, t, s, bank, live, listOf(s.preview(t, 0), s.preview(t, 1))).also { d.views = it }
            } catch (e: RuntimeException) { d.views }
        }
    }

    private val devices = ConcurrentHashMap<String, Device>()
    private val watchers = CopyOnWriteArrayList<(Device, MidiMsg?, ControllerProfile.Hit?) -> Unit>()
    @Volatile private var profiles: List<ControllerProfile> = emptyList()
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "midi-hub").apply { isDaemon = true } }
    private val lastPub = ConcurrentHashMap<String, Long>()
    private val pendingPub = ConcurrentHashMap<String, Pub>()
    val usb = UsbMidi(svc, this)
    /** The SMC-PAD's own pad lights (PD7). */
    val lights = SmcPadLights(svc, this)

    /** How long each message takes in [feed] (framing, bookkeeping, routing), for `GET /api/midi/state` `latency`. */
    val lat = Latency()

    private val dir get() = File(svc.filesDir, "midi")
    private val overrides get() = File(dir, "profiles")
    private val unknownFile get() = File(dir, "unknown.jsonl")

    /** Off the boot thread: reading the assets took seconds while a wall was starting (p7, 2026-12-03). */
    fun start() {
        try { worker.execute { loadProfiles(); usb.start() } } catch (_: java.util.concurrent.RejectedExecutionException) {}
        lights.start()
    }

    fun stop() {
        lights.stop()
        usb.stop()
        worker.shutdownNow()
    }

    fun devices(): List<Device> = devices.values.sortedBy { it.addr }
    fun device(addr: String): Device? = devices[addr]

    /** Every message (and SysEx, with a null message), unthrottled: Pad Live, the LEDs. */
    fun watch(w: (Device, MidiMsg?, ControllerProfile.Hit?) -> Unit) { watchers += w }
    fun unwatch(w: (Device, MidiMsg?, ControllerProfile.Hit?) -> Unit) { watchers -= w }

    // ---- devices -----------------------------------------------------------------------------------

    /** A device is there (opened, plugged in). [name] picks its profile; [legacy] is the instruments' older id prefix. */
    fun attach(addr: String, transport: String, name: String, legacy: String? = null): Device {
        val d = devices.getOrPut(addr) { Device(addr, transport, name, legacy) }
        synchronized(d) {
            d.connected = true
            if (name.isNotBlank() && name != d.name) d.name = name
            assign(d)
        }
        return d
    }

    /** The device went: whatever it held is let go. */
    fun detach(addr: String) {
        val d = devices[addr] ?: return
        synchronized(d) { d.connected = false; d.surface?.releaseAll() }
    }

    private fun assign(d: Device) {
        val p = ControllerProfile.pick(profiles, d.name) ?: generic(d)
        if (p == d.profile && (d.surface != null) == p.surface) return
        d.profile = p
        // values of another profile's elements mean nothing in this one
        val ids = p.elements.mapTo(HashSet()) { it.id }
        d.values.keys.retainAll(ids); d.touched.retainAll(ids)
        d.surface?.releaseAll()
        d.surface = if (p.surface) Surface(p) { System.currentTimeMillis() }.also { s ->
            s.onHelp = { e -> help(d, s, e) }
            s.onMenu = { e -> menu(d, s, e) }
        } else null
    }

    // ---- the pad's help (PD8: `<` + `>` together, the cheat sheet for what it plays) ----------------------------------

    /** The help shows on another wall (the remote's sheet, on the wall the pad commands): tell it, not this one. */
    @Volatile private var helpElsewhere = false
    private var helpSentAt = 0L

    /** The surface's help opened, closed or asked for the lesson (under [d]'s lock, on the input thread: nothing waits here). */
    private fun help(d: Device, s: Surface, e: Surface.HelpEvent) {
        val t = s.target ?: return
        when (e) {
            Surface.HelpEvent.SHOW -> {
                AgentLog.add("midi: ${d.name.ifBlank { d.addr }}: help (${t.id})")
                svc.tutorialOrNull?.event("pad.help", t.id, io.github.bogdanr.polyorama.core.tutorial.Input.PAD)
                val remote = t.id == io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget.ID
                later {
                    // the remote's sheet goes where its keys go (as the chip and the quick menu do, DP2); here when that is
                    // this wall or it can't show it
                    helpElsewhere = remote && svc.server?.onActive("/api/midi/remote?help=1") == true
                    helpSentAt = System.currentTimeMillis()
                    // VMS-1 draws its own instructions in its picture's place (the view's `help`): no sheet over them
                    val own = t.id == io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.ID && io.github.bogdanr.polyorama.agent.vms.VmsHost.drawing
                    if (!helpElsewhere && !own) PadHelpHost.show(svc) { sheetOf(d) }
                }
                helpWatch(d)
            }
            Surface.HelpEvent.HIDE -> later {
                PadHelpHost.hide()
                if (helpElsewhere) { helpElsewhere = false; svc.server?.onActive("/api/midi/remote?help=0") }
            }
            Surface.HelpEvent.LESSON -> {
                val id = io.github.bogdanr.polyorama.core.midi.PadHelp.lessonOf(t.id)
                later {
                    // open, not startLesson: a lesson starts in its own place (VL1: another place family sets it aside), so
                    // VMS-1 or the synth opens first when it is not in front; open goes through startLesson (caps fresh)
                    val tut = svc.tutorialOrNull
                    val err = if (id.isEmpty()) "no lesson" else if (tut == null) "no tutorial" else tut.open(id, io.github.bogdanr.polyorama.core.tutorial.Input.PAD)
                    AgentLog.add("midi: help: lesson $id ${err?.let { "not started ($it)" } ?: "started"}")
                }
            }
        }
    }

    /** The sheet for what [d] plays now, or null when nothing is in front or the help is closed. */
    private fun sheetOf(d: Device): io.github.bogdanr.polyorama.core.midi.PadHelp.Sheet? = synchronized(d) {
        val s = d.surface ?: return null
        if (!s.helpOpen) return null
        val t = s.target ?: return null
        val v = s.view() ?: return null
        // (the pads' other bank's view: the sheet names PAD BANK's bank only where it is another sheet)
        io.github.bogdanr.polyorama.core.midi.PadHelp.sheet(t.id, v, runCatching { s.preview(t, 1 - s.bank) }.getOrNull())
    }

    /** While the help is up: its idle timeout, and the other wall's sheet kept alive while the pad is used. */
    private fun helpWatch(d: Device) {
        try {
            worker.schedule({
                val (open, at) = synchronized(d) { val s = d.surface; (s?.helpShowing() == true) to (s?.helpAt ?: 0L) }
                if (open) {
                    if (helpElsewhere && at > helpSentAt && System.currentTimeMillis() - helpSentAt > 5000) {
                        helpSentAt = System.currentTimeMillis(); svc.server?.onActive("/api/midi/remote?help=1")
                    }
                    helpWatch(d)
                }
            }, 500, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** Back on this wall (a remote key): the help closes, on every device that has it open. True if one was. */
    fun helpBack(): Boolean {
        var any = PadHelpHost.showing
        for (d in devices.values) synchronized(d) { d.surface?.let { if (it.helpOpen) { it.closeHelp(); any = true } } }
        if (remoteHelpOn) { remoteHelpOn = false; PadHelpHost.hide() }
        return any
    }

    /** OK held on this wall while the help shows: the lesson for what the pad plays (as pad 16). True if it was up. */
    fun helpOk(): Boolean {
        var any = false
        for (d in devices.values) synchronized(d) {
            val s = d.surface ?: return@synchronized
            if (s.helpOpen) { s.closeHelp(); help(d, s, Surface.HelpEvent.LESSON); any = true }
        }
        return any
    }

    /**
     * A remote key on this wall, before anything else sees it: with the pad's help up, Back closes it and OK held ([held]: a
     * key that repeats while held, the launcher's) starts the lesson (true = taken). The launcher's keys and the relayed
     * ones (`ApiServer.pressAt`).
     */
    fun helpKey(k: io.github.bogdanr.polyorama.core.remote.Key, repeat: Int, held: Boolean = true): Boolean {
        if (!PadHelpHost.showing && devices.values.none { it.surface?.helpOpen == true }) return false
        return when {
            k == io.github.bogdanr.polyorama.core.remote.Key.BACK && repeat == 0 -> helpBack()
            // OK held (the IR remote's repeats; the pad's OK pad does not repeat, so it still plays): the lesson
            held && k == io.github.bogdanr.polyorama.core.remote.Key.OK && repeat == 5 -> helpOk()
            held && k == io.github.bogdanr.polyorama.core.remote.Key.OK && repeat > 0 -> true
            else -> false
        }
    }

    /** The remote's sheet shown here for a pad on another wall ([handle] `remote?help=1`), and when it was last asked for. */
    @Volatile private var remoteHelpOn = false
    @Volatile private var remoteHelpAt = 0L

    private fun showRemoteHelp(on: Boolean) {
        if (!on) { remoteHelpOn = false; PadHelpHost.hide(); return }
        remoteHelpAt = System.currentTimeMillis()
        if (remoteHelpOn && PadHelpHost.showing) return
        remoteHelpOn = true
        val t = io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget(PadRemote(svc)) { System.currentTimeMillis() }
        PadHelpHost.show(svc) {
            // closes by itself when the pad's wall stops asking (it asks every 5 s while the pad is used)
            if (!remoteHelpOn || System.currentTimeMillis() - remoteHelpAt > Surface.HELP_IDLE_MS) { remoteHelpOn = false; null }
            else io.github.bogdanr.polyorama.core.midi.PadHelp.sheet(t.id, t.view(0, 0, 0).copy(target = t.label, modes = t.modes(), mode = t.modes()[0]))
        }
    }

    // ---- the pad's way back to the menu (PD9: `<` held 3 s, from anywhere) -----------------------------------------------

    /** The remote's paths for the menu's icon and Home (stateless but for its queue, which is shared). */
    private val padRemote by lazy { PadRemote(svc) }

    /**
     * `<` held on [d]'s surface (under its lock: nothing waits here). The remote's icon and Home go to the wall it commands,
     * where its keys go; VMS-1's and the synth's stay on this wall, where they play.
     */
    private fun menu(d: Device, s: Surface, e: io.github.bogdanr.polyorama.core.midi.MenuHold.Event) {
        val t = s.target ?: return
        val local = t.id != io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget.ID
        when (e) {
            io.github.bogdanr.polyorama.core.midi.MenuHold.Event.SHOW -> padRemote.menuChip(local, io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget.Chip(
                "", io.github.bogdanr.polyorama.core.midi.MenuHold.GO_MS - io.github.bogdanr.polyorama.core.midi.MenuHold.SHOW_MS,
                io.github.bogdanr.polyorama.core.midi.MenuHold.ICON))
            io.github.bogdanr.polyorama.core.midi.MenuHold.Event.CANCEL -> padRemote.menuChip(local, null)
            io.github.bogdanr.polyorama.core.midi.MenuHold.Event.GO -> {
                AgentLog.add("midi: ${d.name.ifBlank { d.addr }}: < held: the menu (${t.id})")
                svc.tutorialOrNull?.event("pad.menu", t.id, io.github.bogdanr.polyorama.core.tutorial.Input.PAD)
                padRemote.menuChip(local, null)
                padRemote.menu(local)
            }
        }
    }

    /** Runs [f] on the hub's worker (a peer call must not hold the input thread). */
    private fun later(f: () -> Unit) {
        try { worker.execute { try { f() } catch (e: Exception) { CrashLog.caught("midi help", e) } } } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun generic(d: Device) = ControllerProfile.generic(d.source, d.name.ifBlank { d.addr }, d.notes, d.ccs)

    // ---- bytes in ----------------------------------------------------------------------------------

    /** Bytes as a device sent them (one BLE packet, one USB buffer): several messages, running status, SysEx. */
    fun feed(addr: String, transport: String, bytes: ByteArray, off: Int, count: Int) {
        val d = devices[addr] ?: attach(addr, transport, nameOf(addr, transport))
        val in0 = System.nanoTime()
        synchronized(d) {
            d.packetNs = in0
            lat.waited(System.nanoTime() - in0)
            if (d.name.isBlank() && transport == "ble") {
                val now = System.currentTimeMillis()
                if (now - d.nameAskedMs > 5000) { d.nameAskedMs = now; nameOf(addr, transport).takeIf { it.isNotBlank() }?.let { d.name = it; assign(d) } }
            }
            d.framer.feed(bytes, off, count) { st, a, b ->
                try { message(d, MidiMsg(st, a, b)) } catch (e: Exception) { CrashLog.caught("midi hub", e) }
            }
        }
    }

    private fun nameOf(addr: String, transport: String) = if (transport == "ble") svc.bluetooth.midiName(addr) else ""

    /**
     * One message, on the input thread (Bluetooth's binder thread, USB's reader, an inject): the sound comes first
     * ([route]), then the in-memory bookkeeping; everything that writes JSON, publishes events or touches a file is
     * handed to the [worker] ([later]). Measured per message in [lat] (PD1: ~15 ms on the HY350 when the events
     * were written here).
     */
    private fun message(d: Device, m: MidiMsg) {
        val t0 = System.nanoTime()
        val c0 = android.os.Debug.threadCpuTimeNanos()
        var p = d.profile
        if (p.generic && learn(d, m)) { d.profile = generic(d); p = d.profile }
        val hit = p.find(m)
        route(d, m, hit)
        val t1 = System.nanoTime()
        if (d.surface != null && (m.noteOn || m.isCc && m.d2 > 0)) { d.hitNs = d.packetNs; d.viewsStale = true }
        val now = System.currentTimeMillis()
        d.count++; d.lastMs = now
        if (hit != null) {
            val e = hit.element
            d.values[e.id] = if (m.noteOff) 0 else m.value
            d.touched += e.id
            if (e.kind == ControllerProfile.Kind.PAD && m.noteOn) d.bank = hit.bank
        } else if (!p.generic && !p.isAftertouch(m)) d.unknown++
        log(d, Line(now, m, null, hit?.element?.id ?: AFTERTOUCH.takeIf { p.isAftertouch(m) }, hit?.bank ?: 0))
        if (watchers.isNotEmpty()) for (w in watchers) runCatching { w(d, m, hit) }
        val t2 = System.nanoTime()
        later(d, m, hit, now, unknown = hit == null && !p.generic && !p.isAftertouch(m))
        val t3 = System.nanoTime()
        lat.add(t3 - t0, t1 - t0, t2 - t1, t3 - t2, android.os.Debug.threadCpuTimeNanos() - c0)
    }

    private fun route(d: Device, m: MidiMsg, hit: ControllerProfile.Hit?) {
        // 1. Pad Live
        live?.let { if (it(d, m, hit)) return }
        // 2. the surface, when something it can play is in front
        d.surface?.let { s ->
            val t = runCatching { targets(d) }.getOrNull()
            // PD5: a control the synth learned for this device (or one it is learning) goes the old way
            if (t == null || !runCatching { t.yields(d.source, m) }.getOrDefault(false)) {
                s.target = t
                // PD8: a lesson holds the pad's Stop back (held: take the offer, put the lesson away)
                val tut = svc.tutorialOrNull
                if (t != null && tut != null && runCatching { tut.gate(s, m, hit) }.getOrDefault(false)) return
                val before = s.mode
                val bankBefore = s.bank
                if (s.input(m)) {
                    if (s.tick()) ticks(d)
                    if (t != null && tut != null) runCatching { tut.surfaced(d.addr, s, t, m, hit, before, bankBefore) }
                    return
                }
            }
        }
        // 3. today's paths, unchanged
        val chromatic = d.profile.vmsDrums == "chromatic"
        val handled = io.github.bogdanr.polyorama.agent.vms.VmsHost.midi(m.status, m.d1, m.d2, chromatic) ||
            svc.instrument.input.midi(d.source, d.name, d.legacy, m.status, m.d1, m.d2)
        if (!handled && m.status < 0xF0) svc.bluetooth.midiTest(m.status, m.d1, m.d2)
    }

    /**
     * What needs no hurry: the `midi` event, CN8's `bluetooth` key/ctl event, the unknown capture. The input thread
     * only puts the message in a ring (no allocation, no thread woken per message); the [worker] drains it every
     * [DRAIN_MS]. A full ring drops events (counted in `latency.dropped`), never the sound.
     */
    private fun later(d: Device, m: MidiMsg, hit: ControllerProfile.Hit?, now: Long, unknown: Boolean) {
        synchronized(pend) {
            if (pend.n == PEND) { dropped++; return }
            val i = (pend.head + pend.n) % PEND
            pend.d[i] = d; pend.m[i] = m; pend.h[i] = hit; pend.t[i] = now; pend.u[i] = unknown
            pend.n++
        }
        if (draining.compareAndSet(false, true)) try {
            worker.schedule(drain, DRAIN_MS, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) { draining.set(false) }
    }

    private class Pending {
        val d = arrayOfNulls<Device>(PEND); val m = arrayOfNulls<MidiMsg>(PEND); val h = arrayOfNulls<ControllerProfile.Hit>(PEND)
        val t = LongArray(PEND); val u = BooleanArray(PEND)
        var head = 0; var n = 0
    }
    private val pend = Pending()
    private val draining = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var dropped = 0L

    private val drain = Runnable {
        draining.set(false)
        while (true) {
            val d: Device; val m: MidiMsg; val hit: ControllerProfile.Hit?; val now: Long; val unknown: Boolean
            synchronized(pend) {
                if (pend.n == 0) return@Runnable
                val i = pend.head
                d = pend.d[i]!!; m = pend.m[i]!!; hit = pend.h[i]; now = pend.t[i]; unknown = pend.u[i]
                pend.d[i] = null; pend.m[i] = null; pend.h[i] = null
                pend.head = (i + 1) % PEND; pend.n--
            }
            try {
                val w0 = System.nanoTime()
                publish(d, m, hit, now)
                val w1 = System.nanoTime()
                // CN8: the row in Connections shows what a keyboard sends (not for USB: it is no Bluetooth device)
                if (d.transport != "usb") svc.bluetooth.midiSeen(d.addr, m.status, m.d1, m.d2)
                if (unknown) capture(d, m.hex(), m)
                lat.worker(w1 - w0, System.nanoTime() - w1)
            } catch (e: Exception) { CrashLog.caught("midi events", e) }
        }
    }

    /**
     * The pad says which PAD BANK it shows ([bank]: 0 = A, 1 = B; the SMC-PAD's status block, read by its lights, since
     * the button sends no MIDI): the surface's view, the wall's HUD and the pad's lights follow before a pad is played,
     * and a lesson that waits for PAD BANK hears of it (PD8, pad layout plan VP8).
     * Done on the hub's worker, so the lights' thread never waits behind the input.
     */
    fun padBankSeen(d: Device, bank: Int) {
        try {
            worker.execute {
                var told: Surface? = null
                var now = 0
                synchronized(d) {
                    val s = d.surface
                    val was = s?.bank
                    s?.bankSeen(bank); if (bank == 0 || bank == 1) d.bank = bank
                    if (s != null && s.bank != was) { told = s; now = s.bank }
                }
                d.viewsStale = true
                told?.let { s -> svc.tutorialOrNull?.let { tut -> runCatching { tut.padBank(s, runCatching { targets(d) }.getOrNull(), now) } } }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** Runs [f] under device [addr]'s lock (its surface is not thread-safe); nothing when there is no such device. */
    fun onDevice(addr: String?, f: () -> Unit) {
        val d = addr?.let { devices[it] } ?: return
        synchronized(d) { f() }
    }

    /**
     * A lesson's demo (PD8): a pad of device [addr] struck and let go ([status] a note-on, [note]) through the same path as
     * the device's own messages, off the caller's thread.
     */
    fun tap(addr: String, status: Int, note: Int) {
        val d = devices[addr] ?: return
        val off = (status and 0x0F) or 0x80
        worker.execute { feed(addr, d.transport, byteArrayOf(status.toByte(), note.toByte(), 100), 0, 3) }
        worker.schedule({ feed(addr, d.transport, byteArrayOf(off.toByte(), note.toByte(), 0), 0, 3) }, 160, TimeUnit.MILLISECONDS)
    }

    /**
     * A lesson's demo (PD8): pad [i] (0-15, pad 1 first) of device [addr] struck and let go in the pads' [bank] (0, or 1:
     * the notes its PAD BANK moves the pads to, where VMS-1 writes steps), by its profile's own notes.
     */
    fun tapPad(addr: String, i: Int, bank: Int) {
        val d = devices[addr] ?: return
        val e = d.profile.pads.firstOrNull { it.slot == i } ?: return
        val note = e.num(bank)
        if (note !in 0..127) return
        tap(addr, 0x90 or (e.ch - 1).coerceIn(0, 15), note)
    }

    /** A lesson's demo (PD8): button [role] of device [addr] pressed and let go. */
    fun tapRole(addr: String, role: String) {
        val d = devices[addr] ?: return
        val e = d.profile.role(role) ?: return
        val n = e.num(0)
        val st = 0xB0 or (e.ch - 1).coerceIn(0, 15)
        worker.execute { feed(addr, d.transport, byteArrayOf(st.toByte(), n.toByte(), 127), 0, 3) }
        worker.schedule({ feed(addr, d.transport, byteArrayOf(st.toByte(), n.toByte(), 0), 0, 3) }, 120, TimeUnit.MILLISECONDS)
    }

    /** A long press builds up: ask the surface again every 50 ms until it has fired. */
    private fun ticks(d: Device) {
        try {
            worker.schedule({ val more = synchronized(d) { d.surface?.tick() == true }; if (more) ticks(d) }, 50, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** A generic profile grows with each new note or controller; true when it did. */
    private fun learn(d: Device, m: MidiMsg): Boolean = when {
        m.noteOn && d.notes.size < 128 -> d.notes.add(m.d1)
        m.isCc && d.ccs.size < 32 && m.d1 != 64 && m.d1 < 120 -> d.ccs.add(m.d1)
        else -> false
    }

    private fun sysex(d: Device, bytes: ByteArray) {
        // PD7: the pad's answers to its lights (the poll's twice a second) stay out of the log and Pad Live
        if (lights.sysex(d, bytes)) return
        // the SMC-PAD on its DAW preset says its buttons and knobs in SysEx: the same controls, played as the profile's own
        // messages (owner 2026-12-20: on that preset VMS-1 took the pads only: no Play, no `<` `>`, no knob)
        if (d.profile.sysex == io.github.bogdanr.polyorama.core.midi.SmcPadDaw.ID) {
            val said = io.github.bogdanr.polyorama.core.midi.SmcPadDaw.translate(bytes, d.profile)
            if (said != null) { said.msg?.let { message(d, it) }; return }
        }
        log(d, Line(System.currentTimeMillis(), null, bytes, null, 0))
        for (w in watchers) runCatching { w(d, null, null) }
    }

    private fun log(d: Device, line: Line) {
        if (d.log.size >= LOG_MAX) d.log.removeFirst()
        d.log.addLast(line)
    }

    // ---- events ------------------------------------------------------------------------------------

    private class Pub(val d: Device, val m: MidiMsg, val hit: ControllerProfile.Hit?)

    /** On the [worker]: the `midi` event, its JSON written only when it goes out (knobs coalesce to [COALESCE_MS]). */
    private fun publish(d: Device, m: MidiMsg, hit: ControllerProfile.Hit?, now: Long) {
        if (Events.clients == 0) return
        val e = hit?.element
        val discrete = m.isNote || m.isTransport || m.type == 0xC0 || e?.kind == ControllerProfile.Kind.BUTTON
        if (discrete) { Events.publish("midi", eventJson(d, m, hit)); return }
        val key = d.addr + "|" + (e?.id ?: "${m.type}:${m.num}")
        val since = now - (lastPub[key] ?: 0L)
        if (since >= COALESCE_MS && pendingPub[key] == null) { lastPub[key] = now; Events.publish("midi", eventJson(d, m, hit)); return }
        if (pendingPub.put(key, Pub(d, m, hit)) == null) try {
            worker.schedule({
                pendingPub.remove(key)?.let { lastPub[key] = System.currentTimeMillis(); Events.publish("midi", eventJson(it.d, it.m, it.hit)) }
            }, maxOf(1L, COALESCE_MS - since), TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun eventJson(d: Device, m: MidiMsg, hit: ControllerProfile.Hit?): String {
        val e = hit?.element
        val id = e?.id ?: AFTERTOUCH.takeIf { d.profile.isAftertouch(m) }
        return StringBuilder(128).append("{\"addr\":").append(Json.quote(d.addr)).append(",\"kind\":\"").append(m.kind)
            .append("\",\"ch\":").append(m.ch).append(",\"num\":").append(m.num).append(",\"value\":").append(m.value)
            .append(",\"element\":").append(if (id == null) "null" else Json.quote(id)).append(",\"bank\":").append(hit?.bank ?: 0)
            .append(",\"hex\":\"").append(m.hex()).append("\"}").toString()   // PD6: the web's log shows the bytes as sent
    }

    // ---- what no profile explains ------------------------------------------------------------------

    /** On the [worker]: appends to `unknown.jsonl`, rotating it to `.old` past half of [UNKNOWN_MAX]. */
    private fun capture(d: Device, hex: String, m: MidiMsg?) {
        val line = Json.write(Json.obj("ms" to System.currentTimeMillis(), "addr" to d.addr, "name" to d.name, "profile" to d.profile.id,
            "hex" to hex, "kind" to m?.kind, "ch" to m?.ch, "num" to m?.num, "value" to m?.value)) + "\n"
        runCatching {
            dir.mkdirs()
            val f = unknownFile
            if (f.length() + line.length > UNKNOWN_MAX / 2) f.renameTo(File(dir, "unknown.old.jsonl"))
            f.appendText(line)
        }
    }

    // ---- profiles ----------------------------------------------------------------------------------

    /** Overrides (`files/midi/profiles`) first, then the assets; a broken override is logged and skipped. */
    @Synchronized fun loadProfiles() {
        val out = ArrayList<ControllerProfile>()
        overrides.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
            try { out += ControllerProfile.parse(f.readText()) } catch (e: Exception) { AgentLog.add("midi: override ${f.name}: ${e.message}") }
        }
        val assets = runCatching { svc.assets.list("midi")?.toList() }.getOrNull().orEmpty().filter { it.endsWith(".json") }.sorted()
        for (a in assets) try {
            val p = ControllerProfile.parse(svc.assets.open("midi/$a").bufferedReader().use { it.readText() })
            if (out.none { it.id == p.id }) out += p
        } catch (e: Exception) { AgentLog.add("midi: asset $a: ${e.message}") }
        profiles = out
        for (d in devices.values) synchronized(d) { assign(d) }
    }

    /** The profile [id] as the hub uses it: the override if there is one, else the asset. */
    fun profile(id: String): ControllerProfile? = profiles.firstOrNull { it.id == id }

    private fun isOverride(id: String) = File(overrides, "$id.json").exists()

    // ---- HTTP --------------------------------------------------------------------------------------

    class Out(val code: Int, val body: String)

    /**
     * `/api/midi/…` (SMC-PAD plan):
     * - `GET state[?addr=]`: devices, each with its profile and layout, element values, what was touched, the
     *   surface's mode and view, the LEDs' status.
     * - `GET log?addr=&n=`: the last n (≤ [LOG_MAX], default 100) messages of a device, oldest first.
     * - `GET profile?id=`: the profile in use; `POST profile` with the profile's JSON as the body saves an override
     *   (`?id=&clear=1` removes one).
     * - `POST live?addr=&open=1|0`: Pad Live on this wall for that device (no addr: [pickLive]), or closes it.
     * - `POST inject?addr=&hex=[&name=][&repeat=n][&gap_ms=][&reset_latency=1]`: bytes through the same path as a Bluetooth
     *   packet ([mayInject]), n times (for the `latency` numbers in `state`).
     */
    fun handle(m: String, p: String, q: Map<String, String>, body: ByteArray, mayInject: Boolean): Out {
        return try {
        when {
            m == "GET" && p == "/api/midi/state" -> Out(200, Json.write(state(q["addr"])) + "\n")
            m == "GET" && p == "/api/midi/log" -> {
                val d = devices[q["addr"].orEmpty()] ?: return Out(404, Json.of("error" to "no such device", "devices" to devices.keys.sorted()))
                val n = (q["n"]?.toIntOrNull() ?: 100).coerceIn(1, LOG_MAX)
                val lines = synchronized(d) { d.log.toList().takeLast(n) }
                Out(200, Json.of("addr" to d.addr, "name" to d.name, "count" to d.count, "lines" to lines.map { lineJson(it) }))
            }
            m == "GET" && p == "/api/midi/profile" -> {
                val pr = profile(q["id"].orEmpty()) ?: return Out(404, Json.of("error" to "no such profile", "profiles" to profiles.map { it.id }))
                Out(200, Json.write(pr.toJson() + ("override" to isOverride(pr.id))) + "\n")
            }
            m == "POST" && p == "/api/midi/profile" && q["clear"] == "1" -> {
                val id = q["id"].orEmpty()
                if (!ControllerProfile.ID.matches(id)) return Out(400, Json.of("error" to "id?"))
                val gone = File(overrides, "$id.json").delete()
                loadProfiles()
                Out(200, Json.of("id" to id, "removed" to gone))
            }
            m == "POST" && p == "/api/midi/profile" -> {
                val text = String(body, Charsets.UTF_8)
                val pr = try { ControllerProfile.parse(text) } catch (e: Exception) { return Out(400, Json.of("error" to (e.message ?: "bad profile"))) }
                overrides.mkdirs()
                val f = File(overrides, "${pr.id}.json"); val tmp = File(overrides, "${pr.id}.json.tmp")
                tmp.writeText(MiniJson.write(pr.toJson())); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                loadProfiles()
                AgentLog.add("midi: profile ${pr.id} overridden")
                Out(200, Json.of("id" to pr.id, "saved" to true, "elements" to pr.elements.size))
            }
            m == "POST" && p == "/api/midi/live" -> {
                if (q["open"] == "0") return Out(200, Json.of("open" to false, "closed" to io.github.bogdanr.polyorama.agent.launcher.MidiLiveActivity.close()))
                val addr = q["addr"]?.takeIf { it.isNotEmpty() } ?: pickLive()?.addr
                if (addr != null && devices[addr] == null) return Out(404, Json.of("error" to "no such device", "devices" to devices.keys.sorted()))
                io.github.bogdanr.polyorama.agent.launcher.MidiLiveActivity.open(svc, addr)
                Out(200, Json.of("open" to true, "addr" to addr))
            }
            // The pad's chip and quick menu, shown on the wall its remote commands (PD2): from a member (or a debug build)
            m == "POST" && p == "/api/midi/remote" -> {
                if (!mayInject) return Out(403, Json.of("error" to "debug builds or cluster members only"))
                val chip = q["chip"]
                val icon = q["icon"].orEmpty()
                when {
                    q["quick"] == "1" -> PadRemote.toggleQuickMenu(svc)
                    q["arrived"] == "1" -> return Out(200, Json.of("ok" to true, "did" to PadRemote.arrived(svc)))
                    q["transport"] == "play" || q["transport"] == "pause" || q["transport"] == "record" ->
                        return Out(200, Json.of("ok" to true, "did" to PadRemote.transport(svc, q["transport"]!!)))
                    q["help"] == "1" || q["help"] == "0" -> showRemoteHelp(q["help"] == "1")
                    // PD9: `<` held for the menu, a home icon in its ring (before the empty chip=, which hides)
                    chip != null && icon == io.github.bogdanr.polyorama.core.midi.MenuHold.ICON ->
                        PadRemote.showChip(svc, io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget.Chip("", (q["ring_ms"]?.toLongOrNull() ?: 0L).coerceIn(0L, 10_000L), icon))
                    chip != null && chip.isEmpty() -> PadRemote.showChip(svc, null)
                    chip != null && chip.startsWith("pad_r_") ->
                        PadRemote.showChip(svc, io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget.Chip(chip, (q["ring_ms"]?.toLongOrNull() ?: 0L).coerceIn(0L, 10_000L)))
                    else -> return Out(400, Json.of("error" to "quick=1, arrived=1, transport=play|pause|record, help=1|0, chip=<pad_r_ string key> [ring_ms=] or chip=&icon=home [ring_ms=] (chip= alone hides it)"))
                }
                Out(200, Json.of("ok" to true))
            }
            // Debug: the pad's config as read (owner 2026-12-04 wants Play, Pause and Rec lit in the synth: the five button
            // records turned out to hold what the buttons send, CC or an MMC SysEx, no light) and MIDI sent to a pad
            m == "GET" && p == "/api/midi/lights/config" -> {
                if (!mayInject) return Out(403, Json.of("error" to "debug builds or cluster members only"))
                val hex = lights.configHex(q["from"]?.toIntOrNull() ?: 0, (q["n"]?.toIntOrNull() ?: 211).coerceIn(1, 4096))
                    ?: return Out(409, Json.of("error" to "no config read yet"))
                Out(200, Json.of("hex" to hex))
            }
            // Debug: which bank of records lights the pads on show (SmcPadLights.probeAsk)
            m == "POST" && p == "/api/midi/lights/probe" -> {
                if (!mayInject) return Out(403, Json.of("error" to "debug builds or cluster members only"))
                lights.probeAsk = if (q["off"] == "1") SmcPadLights.PROBE_OFF else (q["preset"]?.toIntOrNull()?.minus(1) ?: -1)
                lights.probeTick++
                Out(200, Json.of("ok" to true))
            }
            m == "POST" && p == "/api/midi/send" -> {
                if (!mayInject) return Out(403, Json.of("error" to "debug builds or cluster members only"))
                val bytes = MidiMsg.parseHex(q["hex"].orEmpty()) ?: return Out(400, Json.of("error" to "hex: whole bytes, e.g. B0 1B 7F"))
                val ok = svc.bluetooth.sendMidi(q["addr"].orEmpty(), bytes)
                Out(if (ok) 200 else 409, Json.of("ok" to ok))
            }
            m == "POST" && p == "/api/midi/inject" -> {
                if (!mayInject) return Out(403, Json.of("error" to "debug builds or cluster members only"))
                val addr = q["addr"].orEmpty()
                if (addr.isEmpty() || addr.length > 64) return Out(400, Json.of("error" to "addr: a device's address (see GET /api/midi/state) or a test name"))
                val bytes = MidiMsg.parseHex(q["hex"].orEmpty()) ?: return Out(400, Json.of("error" to "hex: whole bytes, e.g. 99 24 64"))
                val known = devices[addr]
                val transport = known?.transport ?: if (addr.startsWith("usb:")) "usb" else if (MAC.matches(addr)) "ble" else "inject"
                if (known == null) attach(addr, transport, q["name"] ?: nameOf(addr, transport))
                else q["name"]?.let { if (it != known.name) attach(addr, transport, it) }
                val times = (q["repeat"]?.toIntOrNull() ?: 1).coerceIn(1, 2000)
                if (q["reset_latency"] == "1") lat.reset()
                val gap = (q["gap_ms"]?.toLongOrNull() ?: 0L).coerceIn(0L, 1000L)
                val at = ArrayList<Double>()
                repeat(times) { at += (svc.clock.showNs(System.nanoTime()) ?: 0L) / 1e6; feed(addr, transport, bytes, 0, bytes.size); if (gap > 0) Thread.sleep(gap) }
                if (q["times"] == "1") return Out(200, Json.write(linkedMapOf("at" to at)) + "\n")
                val d = devices[addr]!!
                Out(200, Json.write(deviceJson(d)) + "\n")
            }
            else -> Out(404, Json.of("error" to "no such midi call"))
        }
    } catch (e: Exception) {
        CrashLog.caught("midi api", e)
        Out(500, Json.of("error" to (e.message ?: e.javaClass.simpleName)))
    }
    }

    fun state(addr: String? = null): Map<String, Any?> = linkedMapOf(
        "devices" to devices().filter { addr == null || it.addr == addr }.map { deviceJson(it) },
        "profiles" to profiles.map { linkedMapOf("id" to it.id, "name" to it.name, "override" to isOverride(it.id)) },
        "midi_remote" to (svc.settings.effective("midi_remote") != "false"),
        "pad_lights" to lights.enabled(),
        "live" to liveAddr?.let { a -> linkedMapOf<String, Any?>("addr" to a) + (liveModel?.toJson() ?: emptyMap()) },
        "latency" to lat.json(),
    )

    /**
     * The device Pad Live shows when none is named: a connected one with a written profile first (the pad), then any
     * connected one, the one heard last first; null when there is none.
     */
    fun pickLive(): Device? = devices.values.filter { it.connected }
        .sortedWith(compareBy<Device>({ it.profile.generic }, { -it.lastMs })).firstOrNull()

    private fun deviceJson(d: Device): Map<String, Any?> = synchronized(d) {
        val p = d.profile
        val testable = p.elements.filter { it.msg != ControllerProfile.Msg.NONE }
        linkedMapOf(
            "addr" to d.addr, "source" to d.source, "live" to (liveAddr == d.addr), "name" to d.name, "transport" to d.transport, "connected" to d.connected,
            "profile" to p.id, "generic" to p.generic, "layout" to p.toJson(),
            "values" to LinkedHashMap(d.values), "touched" to d.touched.toList(),
            "tested" to testable.count { it.id in d.touched }, "testable" to testable.size,
            "bank" to d.bank, "bank_name" to p.banks.getOrElse(d.bank) { "" },
            "count" to d.count, "last_ms" to d.lastMs, "unknown" to d.unknown,
            "surface" to d.surface?.let { s -> s.view()?.toJson() },
            // PD7: off | connecting | on | unavailable, with the reason's code (and the gate, the counts)
            "led" to lights.json(d),
        )
    }

    private fun lineJson(l: Line): Map<String, Any?> = if (l.sysex != null) linkedMapOf("ms" to l.ms, "kind" to "sysex",
        "hex" to l.sysex.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }, "text" to "sysex ${l.sysex.size} bytes")
    else linkedMapOf("ms" to l.ms, "kind" to l.msg!!.kind, "ch" to l.msg.ch, "num" to l.msg.num, "value" to l.msg.value,
        "hex" to l.msg.hex(), "text" to l.msg.describe(), "element" to l.element, "bank" to l.bank)

    /**
     * The last [N] message times in [feed], ns, and their parts summed: `route` (Pad Live, a surface or today's
     * paths: what makes the sound), `book` (values, log, watchers), `post` (the hand-off to the worker).
     */
    inner class Latency {
        private val ring = LongArray(N)
        private val parts = LongArray(3)
        private var n = 0L
        private var cpu = 0L
        private var waits = 0L; private var waitSum = 0L; private var waitMax = 0L
        private val huds = LongArray(N); private var hudN = 0L
        /** The wait for the device's lock before a packet is handled (not in the message times). */
        fun waited(ns: Long) = synchronized(this) { waits++; waitSum += ns; if (ns > waitMax) waitMax = ns }
        /** A hit to the HUD's drawing thread having a view built after it. */
        fun hud(ns: Long) = synchronized(this) { huds[(hudN % N).toInt()] = ns; hudN++ }
        fun add(ns: Long, route: Long, book: Long, post: Long, cpuNs: Long) = synchronized(this) {
            ring[(n % N).toInt()] = ns; n++; parts[0] += route; parts[1] += book; parts[2] += post; cpu += cpuNs
        }
        private val work = LongArray(3)
        fun worker(event: Long, rest: Long) = synchronized(this) { work[0]++; work[1] += event; work[2] += rest }
        fun reset() = synchronized(this) { n = 0; cpu = 0; parts.fill(0); work.fill(0); waits = 0; waitSum = 0; waitMax = 0; hudN = 0 }
        fun json(): Map<String, Any?> {
            val (a, count, sum) = synchronized(this) { Triple(ring.copyOf(minOf(n, N.toLong()).toInt()), n, parts.copyOf()) }
            val wk = synchronized(this) { work.copyOf() }
            val (w, h) = synchronized(this) { longArrayOf(waits, waitSum, waitMax) to huds.copyOf(minOf(hudN, N.toLong()).toInt()) }
            if (a.isEmpty()) return linkedMapOf("n" to 0)
            a.sort()
            fun us(x: Double) = Math.round(x / 100.0) / 10.0
            val window = a.size
            return linkedMapOf("n" to count, "window" to window, "mean_us" to us(a.average()),
                "p50_us" to us(a[window / 2].toDouble()), "p95_us" to us(a[(window * 95 / 100).coerceAtMost(window - 1)].toDouble()),
                "max_us" to us(a.last().toDouble()),
                "parts_mean_us" to linkedMapOf("route" to us(sum[0].toDouble() / count), "book" to us(sum[1].toDouble() / count), "post" to us(sum[2].toDouble() / count)),
                "worker_mean_us" to linkedMapOf("n" to wk[0], "event" to us(wk[1].toDouble() / maxOf(1L, wk[0])), "seen_capture" to us(wk[2].toDouble() / maxOf(1L, wk[0]))),
                "lock_wait_us" to linkedMapOf("n" to w[0], "mean" to us(w[1].toDouble() / maxOf(1L, w[0])), "max" to us(w[2].toDouble())),
                "hud_us" to if (h.isEmpty()) linkedMapOf("n" to 0) else { h.sort(); linkedMapOf("n" to h.size, "mean" to us(h.average()),
                    "p50" to us(h[h.size / 2].toDouble()), "p95" to us(h[(h.size * 95 / 100).coerceAtMost(h.size - 1)].toDouble())) },
                "cpu_mean_us" to us(cpu.toDouble() / count), "queued" to synchronized(pend) { pend.n }, "dropped" to dropped)
        }
    }

    companion object {
        /** The element id a known channel pressure is logged and published with (no element of the profile draws it). */
        const val AFTERTOUCH = "aftertouch"
        const val LOG_MAX = 2000
        const val COALESCE_MS = 30L
        /** Events waiting for the worker before new ones are dropped. */
        private const val PEND = 2048
        /** How often the worker sends the events that came. */
        const val DRAIN_MS = 10L
        private const val N = 1024
        /** A surface's views are built again after this long ([views]), or after [VIEW_MIN_NS] once something was played. */
        const val VIEW_NS = 40_000_000L
        const val VIEW_MIN_NS = 12_000_000L
        /** unknown.jsonl and its .old together. */
        const val UNKNOWN_MAX = 1_048_576L
        private val MAC = Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}")
    }
}
