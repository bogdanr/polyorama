package io.github.bogdanr.polyorama.agent.tutorial

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.vms.VmsHost
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.tutorial.Anchor
import io.github.bogdanr.polyorama.core.tutorial.Demo
import io.github.bogdanr.polyorama.core.tutorial.Input
import io.github.bogdanr.polyorama.core.tutorial.Lessons
import io.github.bogdanr.polyorama.core.tutorial.PadWatch
import io.github.bogdanr.polyorama.core.tutorial.TutorialEvent
import io.github.bogdanr.polyorama.core.tutorial.TutorialState
import io.github.bogdanr.polyorama.core.tutorial.VmsWatch
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget
import java.io.File
import java.util.concurrent.Executors

/**
 * Where a scene's lesson targets are (SMC-PAD plan PD8): the launcher's focused card, … in the wall's design units
 * (1280 x 720), or null when the anchor is not on show. VMS-1 finds its own inside its GL picture ([VmsHost.lesson]).
 */
fun interface TutorialAnchors {
    fun rect(a: Anchor): RectF?
}

/**
 * The wall's tutorials (SMC-PAD plan PD8): one [TutorialState] for this wall, fed by every input path (the launcher's keys
 * and the phone's and the pad's through `ApiServer.pressAt`, the room's menu state, the pad's surfaces, VMS-1's ops, the
 * synth's pad actions), shown by [TutorialHost] (Canvas, over everything) or inside VMS-1's GL picture, kept in
 * `files/tutorial.json`.
 *
 * - Offers and tips follow the unit setting `tips` (default on) and stay off while the room is an Exhibit (`exhibit`).
 * - The pad's Stop is held back while a lesson or a pad offer shows ([gate]): held, it takes the offer (600 ms) or puts the
 *   lesson away (2 s); a short press is replayed as one, so Stop still stops and undoes.
 * - Back held 2 s puts a lesson away (its first press still does what Back does).
 * - What a lesson points at on the pad (pads, a knob, a button) goes into that surface's [Surface.cue], so the pad's own
 *   view (and with it the pad's lights, PD7) shows it.
 * - The pad's mode and its pads' bank are events too ([PadWatch]): the bank from a pad played in the other one
 *   ([surfaced]) and from the pad's own word for it ([padBank]: the SMC-PAD's PAD BANK sends no MIDI). While the pad
 *   is on its second bank the place has [PadWatch.CAP_SECOND], at once ([bankNow]).
 *
 * - A lesson stays in its place ([TutorialState.moved]): VMS-1 opened during the menu's lesson sets that one aside
 *   (and the menu brings it back); a pad's message only speaks for a lesson of the place its surface plays, and a demo
 *   only acts where its lesson is.
 * - The pad's input thread does no lesson work: [gate] (Stop held back) is all it waits for; what a message meant is
 *   handed to [feed], and what the place has ([capsNow]) is read on the tick, not per message (the hub measured 26 ms
 *   mean, 97 ms p95 per message on p3 with the lesson work there: `caps()` reads the settings, whose lock the main
 *   thread held for seconds).
 *
 * One lock; the state machine is called under it from the key, feed, VMS and main threads. Ticks on the main thread.
 */
class Tutorials(private val svc: AgentService) {
    private val st = TutorialState()
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val saver = Executors.newSingleThreadExecutor { r -> Thread(r, "tutorial-save").apply { isDaemon = true } }
    /** The pad's messages, in order, off its input thread. */
    private val feed = Executors.newSingleThreadExecutor { r -> Thread(r, "tutorial-feed").apply { isDaemon = true } }
    /** What the place has, read on the tick ([caps]). */
    @Volatile private var capsNow: Set<String> = emptySet()
    private var capsAt = 0L
    /** [capsNow] and what the pad's bank adds, which is never as old as the last tick ([bankNow]). */
    private val capsHere: Set<String> get() = capsNow + PadWatch.caps(padOnBank)
    private val file get() = File(svc.filesDir, "tutorial.json")
    private var saved = ""

    /** Anchors of another screen in front, when one sets them (the launcher's are read from [HomeActivity.current]). */
    @Volatile var anchors: TutorialAnchors? = null

    /** The pad a lesson is about: its address, its surface and the target it plays. */
    @Volatile private var padAddr: String? = null
    @Volatile private var padSurface: Surface? = null
    @Volatile private var padTarget: String = ""
    @Volatile private var padAt = 0L
    /** The bank that pad's pads are on (0, or 1 after PAD BANK); changed under [lock]. */
    @Volatile private var padOnBank = 0
    private var lastInput = Input.REMOTE

    /** VMS-1's instrument being watched, and its watch. */
    @Volatile private var watched: VmsInstrument? = null
    private var watch: VmsWatch? = null

    /** VMS-1's picture drew the lesson lately (the overlay then leaves it to the picture). */
    @Volatile private var sceneAt = 0L

    // skips and offers held: Back on a key path, Stop on the pad
    private var backSince = 0L
    private var backAt = 0L
    private var stopSince = 0L
    private var stopFired = false
    private var stopDevice: Surface? = null
    private var stopNum = -1

    private var lastUi: UiState? = null
    private var enabledAt = 0L
    private var enabledNow = true

    fun start() {
        try {
            if (file.isFile) synchronized(lock) { st.load(MiniJson.obj(file.readText())); saved = MiniJson.write(st.toJson()) }
        } catch (e: Exception) { AgentLog.add("tutorial: ${file.name} not read: ${e.message}") }
        main.post { svc.cluster.addListener(listener) }
        kick()
    }

    fun stop() { main.removeCallbacks(tick) }

    private fun now() = System.currentTimeMillis()

    /** `tips` on and no Exhibit, read at most once a second. */
    private fun enabled(): Boolean {
        val t = now()
        if (t - enabledAt > 1000) {
            enabledAt = t
            enabledNow = runCatching { svc.settings.effective("tips") != "false" && svc.settings.effective("exhibit") != "true" }.getOrDefault(true)
        }
        return enabledNow
    }

    /** What the place has: more than one wall, a favourite on a Fav pad, the beat running. (The pad's bank: [capsHere].) */
    private fun caps(): Set<String> {
        val c = HashSet<String>()
        runCatching { if (svc.cluster.view().live.size > 1) c += "walls" }
        runCatching {
            val favs = io.github.bogdanr.polyorama.core.scene.Favourites.parse(svc.settings.effective("favourites"))
                .filter { it.startsWith(io.github.bogdanr.polyorama.core.scene.Favourites.ITEM) }
                .map { it.removePrefix(io.github.bogdanr.polyorama.core.scene.Favourites.ITEM) }
                .filter { it != Scenes.VMS.id && it != io.github.bogdanr.polyorama.core.catalog.Catalog.INSTRUMENT }
            if (favs.isNotEmpty()) c += "fav"
        }
        watch?.let { c += it.caps() }
        return c
    }

    /** Where this wall is now, for arrivals and tips: VMS-1, the synth, the menu, or nowhere with lessons. */
    fun placeNow(): String {
        if (io.github.bogdanr.polyorama.agent.instrument.InstrumentActivity.current != null) return Lessons.SYNTH_PLACE
        val v = runCatching { svc.cluster.view() }.getOrNull() ?: return ""
        val s = v.state
        if (s.overlay == Overlay.SCENE && s.scene == Scenes.VMS.id && !s.menu && VmsHost.active) return Lessons.VMS_PLACE
        if (HomeActivity.current != null && s.menu && v.active == svc.cluster.prefs.wall) return Lessons.MENU_PLACE
        return ""
    }

    // ---- inputs ----------------------------------------------------------------------------------

    /**
     * A remote key on this wall from [input] (the launcher's IR or DualShock keys, the phone's and the pad's through
     * `pressAt`); [up] = released (the launcher only). True = the lesson took it (an offer's OK), so nothing else acts.
     */
    fun key(k: Key, repeat: Int, input: Input, up: Boolean = false): Boolean {
        val t = now()
        var took = false
        synchronized(lock) {
            if (up) { if (k == Key.BACK) { backSince = 0; st.hold = 0.0 }; return false }
            lastInput = input
            if (st.offering != null && repeat == 0) {
                if (k == Key.OK && st.offering?.offerText(input) != "tut_offer_stop") { st.accept(t, input); took = true; started() }
                else if (st.offering?.offerText(input) != "tut_offer_stop") st.dismiss()
            }
            if (!took && st.running && k == Key.BACK) {
                if (repeat == 0) { backSince = t; backAt = t }
                else if (backSince > 0) {
                    backAt = t
                    st.hold = ((t - backSince).toDouble() / TutorialState.SKIP_MS).coerceIn(0.0, 1.0)
                    if (st.hold >= 1.0) { st.skip(t); backSince = 0; AgentLog.add("tutorial: put away (Back held)") }
                }
            }
            if (!took) {
                val place = placeNow()
                moved(place, t)
                st.event(TutorialEvent(TutorialEvent.KEY, k.name, input), t)
                // the pad's own first lesson is the pad's ("The pad as a remote"); the menu's is for the other inputs
                if (place == Lessons.MENU_PLACE && input != Input.PAD || place == Lessons.VMS_PLACE) st.arrive(place, input, capsHere, t)
            }
        }
        kick()
        return took
    }

    /** Something happened ([TutorialEvent]): a quick menu, a start, a synth action. */
    fun event(kind: String, arg: String = "", input: Input? = null) {
        synchronized(lock) { st.event(TutorialEvent(kind, arg, input), now()) }
        kick()
    }

    /**
     * The pad's Stop, before the surface sees it (the hub, under the device's lock). True = held back: while a lesson or a
     * pad offer shows, Stop held takes the offer or puts the lesson away; let go early it is replayed as a short press.
     */
    fun gate(s: Surface, m: MidiMsg, hit: ControllerProfile.Hit?): Boolean {
        val e = hit?.element ?: return false
        if (e.kind != ControllerProfile.Kind.BUTTON || e.role != "stop" || !m.isCc) return false
        val t = now()
        synchronized(lock) {
            val offer = st.offering?.let { it.offerText(Input.PAD) == "tut_offer_stop" } == true
            if (m.d2 > 0) {
                if (!offer && !st.running) return false
                if (stopSince > 0) return true
                stopSince = t; stopFired = false; stopDevice = s; stopNum = m.d1
                kick()
                return true
            }
            if (stopSince == 0L) return false
            val fired = stopFired
            stopSince = 0; stopFired = false; st.hold = 0.0
            if (!fired) {
                // let go early: Stop as it was meant (stop, undo), outside the gate
                s.input(MidiMsg(m.status, m.d1, 127)); s.input(MidiMsg(m.status, m.d1, 0))
            }
            return true
        }
    }

    /** Stop held: the offer taken, or the lesson put away. Under [lock]. */
    private fun stopHeld(t: Long) {
        if (stopSince == 0L || stopFired) return
        val held = t - stopSince
        if (st.offering != null) {
            st.hold = (held.toDouble() / TutorialState.ACCEPT_MS).coerceIn(0.0, 1.0)
            if (held >= TutorialState.ACCEPT_MS) { stopFired = true; st.hold = 0.0; st.accept(t, Input.PAD); started() }
        } else if (st.running) {
            st.hold = (held.toDouble() / TutorialState.SKIP_MS).coerceIn(0.0, 1.0)
            if (held >= TutorialState.SKIP_MS) { stopFired = true; st.skip(t); AgentLog.add("tutorial: put away (Stop held)") }
        }
    }

    /**
     * A pad's message reached surface [s] playing [t] (the hub, after the surface acted; [before] = its mode before,
     * [bankBefore] = its pads' bank before): the arrival in the place, and what the lessons wait for (a pad of the
     * remote, a knob, a button, a mode, the pads' other bank).
     */
    fun surfaced(addr: String, s: Surface, t: SurfaceTarget, m: MidiMsg, hit: ControllerProfile.Hit?, before: Int, bankBefore: Int) {
        val e = hit?.element ?: return
        val time = now()
        val after = s.mode
        val bank = s.bank
        val tid = t.id
        val modes = if (after != before) t.modes() else emptyList()
        try { feed.execute { runCatching { surfacedNow(addr, s, tid, modes, m, e, after, before, bank, bankBefore, time) } } }
        catch (_: java.util.concurrent.RejectedExecutionException) { }
    }

    /**
     * The pad of surface [s] said its pads are on [bank] now, with no pad played (the hub, from the SMC-PAD's status
     * block: PAD BANK sends no MIDI). [t] = what the surface would play now. A lesson's step that waits for PAD BANK
     * hears it here.
     */
    fun padBank(s: Surface, t: SurfaceTarget?, bank: Int) {
        val time = now()
        val tid = t?.id.orEmpty()
        try {
            feed.execute {
                runCatching {
                    synchronized(lock) {
                        // (another pad than the one the lessons are about says nothing of that one's bank)
                        if (padSurface == null || padSurface === s) bankNow(bank)
                        val place = placeOf(tid)
                        st.event(PadWatch.bank(bank, if (place.isNotEmpty() && st.belongs(place)) Input.PAD else null), time)
                    }
                    kick()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { }
    }

    /**
     * Under [lock]: the pad's pads are on [bank]. What the place has follows at once, not at the next tick: the step that
     * comes up on the very next event is chosen by it ([io.github.bogdanr.polyorama.core.tutorial.Step.skipIf]).
     */
    private fun bankNow(bank: Int) {
        if (bank == padOnBank) return
        padOnBank = bank
        st.caps(capsHere)
    }

    /** [surfaced]'s work, on [feed]. */
    private fun surfacedNow(addr: String, s: Surface, tid: String, modes: List<String>, m: MidiMsg, e: ControllerProfile.Element,
                            after: Int, before: Int, bank: Int, bankBefore: Int, time: Long) {
        synchronized(lock) {
            padAddr = addr; padSurface = s; padTarget = tid; padAt = time; lastInput = Input.PAD
            bankNow(bank)
            val place = placeOf(tid)
            if (place.isNotEmpty()) { moved(place, time); st.arrive(place, Input.PAD, capsHere, time) }
            // the pad speaks for the lesson only when its surface plays that lesson's place: in VMS-1 its pads are drums,
            // not the menu's arrows, and must not turn the menu's lesson into the pad's words
            val who = if (place.isNotEmpty() && st.belongs(place)) Input.PAD else null
            when (e.kind) {
                ControllerProfile.Kind.PAD, ControllerProfile.Kind.KEY -> if (m.noteOn && tid == RemoteSurfaceTarget.ID)
                    RemoteSurfaceTarget.PADS.getOrNull(e.slot)?.let { st.event(TutorialEvent("pad.pad", it.label, who), time) }
                ControllerProfile.Kind.KNOB -> {
                    val label = if (tid == RemoteSurfaceTarget.ID) listOf("pad_r_volume").getOrElse(e.slot) { "" } else "k${e.slot + 1}"
                    st.event(TutorialEvent("pad.knob", label, who), time)
                }
                ControllerProfile.Kind.BUTTON -> if (m.d2 > 0) st.event(TutorialEvent("pad.button", e.role.ifEmpty { e.id }, who), time)
            }
            for (ev in PadWatch.changed(modes, before, after, bankBefore, bank, who)) st.event(ev, time)
        }
        kick()
    }

    private fun placeOf(targetId: String) = when (targetId) {
        RemoteSurfaceTarget.ID -> Lessons.PAD_PLACE; VmsSurfaceTarget.ID -> Lessons.VMS_PLACE; "synth" -> Lessons.SYNTH_PLACE; else -> ""
    }

    /** Under [lock]: the wall is in [place]; a lesson of another place is set aside, one of this place picks up. */
    private fun moved(place: String, t: Long) {
        val was = st.lesson?.id
        if (place.isNotEmpty() && st.moved(place, t)) {
            val l = st.lesson
            if (l != null) { AgentLog.add("tutorial: '${l.id}' picked up in $place"); started() }
            else AgentLog.add("tutorial: '$was' set aside ($place has lessons of its own)")
        }
    }

    /** VMS-1 did op [op] (any device): what it meant. Called on whichever thread performed it. */
    private fun vmsOp(op: Int, a: Int, b: Int, x: Double) {
        synchronized(lock) {
            val w = watch ?: return
            val t = now()
            for (e in w.op(op, a, b, x)) st.event(e, t)
        }
        kick()
    }

    /** VMS-1's instrument is replaced on each start: watch the one there is. */
    private fun bindVms() {
        val v = VmsHost.vms
        if (v === watched) return
        synchronized(lock) {
            watched?.observer = null
            watched = v
            watch = VmsWatch(v)
            v.observer = { op, a, b, x -> runCatching { vmsOp(op, a, b, x) } }
        }
    }

    private val listener = io.github.bogdanr.polyorama.agent.launcher.Cluster.Listener { s, effects -> ui(s, effects) }

    /** The room's menu changed (main thread): focus, open, shown, hidden, the wall picker, the wall the remote commands. */
    private fun ui(s: UiState, effects: List<Effect>) {
        val was = lastUi
        lastUi = s
        if (was == null) return
        val out = ArrayList<String>()
        if (s.page != was.page || s.focusOn(s.page) != was.focusOn(was.page)) out += "menu.focus"
        if (s.page != was.page) out += "menu.page"
        if (effects.any { it is Effect.Start || it is Effect.Activate } ||
            was.overlay == Overlay.MENU && s.overlay != Overlay.MENU && s.overlay != Overlay.AMBIENT) out += "menu.open"
        if (effects.any { it is Effect.Settings }) out += "menu.settings"
        val shown = s.menu && s.overlay != Overlay.EXTERNAL
        val wasShown = was.menu && was.overlay != Overlay.EXTERNAL
        if (shown && !wasShown) out += "menu.shown"
        if (!shown && wasShown) out += "menu.hidden"
        if (s.picker && !was.picker) out += "menu.picker"
        if (s.target != was.target && s.target >= 0) out += "wall"
        if (out.isEmpty()) return
        val t = now()
        synchronized(lock) { for (k in out) st.event(TutorialEvent(k), t) }
        kick()
    }

    // ---- lessons by hand (the API, System > Help) -------------------------------------------------

    /** Starts lesson [id] on this wall with [input] (null: the pad when one is connected to a surface here, else the remote). */
    fun startLesson(id: String, input: Input? = null): Boolean {
        val l = Lessons.byId(id) ?: return false
        val i = input ?: if (padSurface != null && Input.PAD in l.inputs) Input.PAD else if (Input.REMOTE in l.inputs) Input.REMOTE else l.inputs.first()
        capsNow = caps()
        val ok = synchronized(lock) { st.start(id, i, capsHere, now()).also { if (it) started() } }
        if (ok) AgentLog.add("tutorial: '$id' started (${i.id})")
        kick()
        return ok
    }

    /**
     * Lesson [id] asked for by hand where its instrument may not be open (System > Help > Lessons, the web, the phone):
     * VMS-1's and the synth's lessons start their instrument first, the way the menu starts it (for the room), then
     * run. An error text, or null.
     */
    fun open(id: String, input: Input? = null): String? {
        val l = Lessons.byId(id) ?: return "no such lesson"
        val needs = when (l.place) {
            Lessons.VMS_PLACE, Lessons.VMS_JAM_PLACE -> Scenes.VMS.id
            Lessons.SYNTH_PLACE -> io.github.bogdanr.polyorama.core.catalog.Catalog.INSTRUMENT
            else -> null
        }
        val here = placeNow()
        if (needs != null && here != l.place && !(l.place == Lessons.VMS_JAM_PLACE && here == Lessons.VMS_PLACE)) {
            val r = runCatching { svc.catalog.start(needs, who = "lesson", quiet = false) }.getOrNull()
            if (r?.ok != true) return r?.error ?: "could not open $needs"
        }
        return if (startLesson(id, input)) null else "the lesson could not start"
    }

    /** A lesson started (under [lock]): the pad goes to the lesson's first mode. */
    private fun started() {
        val l = st.lesson ?: return
        if (st.input == Input.PAD && l.padMode.isNotEmpty()) {
            val target = if (l.padMode.startsWith("pad_v_")) VmsSurfaceTarget.ID else "synth"
            padSurface?.let { s -> svc.midi.onDevice(padAddr) { s.jump(target, l.padMode) } }
        }
    }

    fun skip() { synchronized(lock) { st.skip(now()) }; kick() }

    /** Every lesson with what was done of it (System > Help > Lessons). */
    fun lessons(): List<Map<String, Any?>> = synchronized(lock) { st.list() }

    /** Every lesson offered again (the web's "Offer the lessons again"); what was learnt stays. */
    fun reset() { synchronized(lock) { st.offered.clear(); st.coach.shownAt.clear() }; kick() }

    /** The view now, for VMS-1's picture (which draws it instead of the overlay). */
    fun sceneView(): TutorialState.View? {
        val v = synchronized(lock) { st.view(now()) } ?: return null
        sceneAt = System.currentTimeMillis()
        return v
    }

    // ---- the tick --------------------------------------------------------------------------------

    /** Ticks soon (from any thread). */
    private fun kick() { main.post { main.removeCallbacks(tick); main.post(tick) } }

    private val tick = object : Runnable {
        override fun run() {
            var busy = false
            try { busy = step() } catch (e: Exception) { CrashLog.caught("tutorial", e) }
            main.postDelayed(this, if (busy) 50 else 1000)
        }
    }

    /** One tick: VMS-1 watched, Stop held, the demo, the overlay and the pad's cue, the file. True while something shows. */
    private fun step(): Boolean {
        bindVms()
        val t = now()
        var demo: Demo? = null
        var addr: String? = null
        val v: TutorialState.View?
        val json: String
        // what the place has, at most twice a second (it reads the settings and the cluster)
        if (t - capsAt >= 500) { capsAt = t; capsNow = caps() }
        val place = placeNow()
        val padPlace = placeOf(padTarget)
        val on = enabled()
        synchronized(lock) {
            st.enabled = on
            watch?.let { w -> for (e in w.poll()) st.event(e, t) }
            moved(place, t)
            // (also with no lesson running: an offer taken by Stop held starts with what the place has now)
            st.caps(capsHere)
            stopHeld(t)
            if (backSince > 0 && t - backAt > 400) { backSince = 0; st.hold = 0.0 }   // the remote's repeats stopped: let go
            demo = st.takeDemo(t)?.let { d ->
                // a demo acts only where its lesson is: the menu's lesson (which opens things) on the menu or over what it
                // opened, the others in their own place; the pad's taps only while the pad plays that place
                val here = if (place.isEmpty()) st.lesson?.place?.takeIf { st.family(it) == Lessons.MENU_PLACE }.orEmpty() else place
                val ok = st.belongs(here) && here.isNotEmpty() && (d.action == "key" || st.belongs(padPlace) && padPlace.isNotEmpty())
                if (ok) d else d.copy(acts = false)
            }
            addr = padAddr
            if (place.isEmpty() && t - padAt > 60_000) st.away()
            v = st.view(t)
            json = MiniJson.write(st.toJson())
        }
        demo?.let { perform(it, addr) }
        // the pad's cue: what the step points at on the pad
        val a = v?.anchor
        val cue = if (v != null && a != null && v.input == Input.PAD) when (a.kind) {
            Anchor.PADS -> a.pads.map { "pad:$it" }
            "button" -> a.id.split(',')
            "knob" -> listOf("knob:${a.id}")
            else -> emptyList()
        } else emptyList()
        padSurface?.let { if (it.cue != cue) it.cue = cue }
        val inScene = System.currentTimeMillis() - sceneAt < 400
        // the launcher in front (whenever it came up, before or after this service) rings its focused card
        val rect = v?.anchor?.let { a -> runCatching { anchors?.rect(a) ?: HomeActivity.current?.lessonAnchor(a) }.getOrNull() }
        TutorialHost.show(svc, if (inScene) null else v, rect, v?.anchor?.takeIf { v.input == Input.PAD })
        if (json != saved) { saved = json; saver.execute { write(json) } }
        return v != null || stopSince > 0 || backSince > 0
    }

    /** The wall shows a step itself ([Demo.acts]); otherwise only its ring breathes faster. */
    private fun perform(d: Demo, addr: String?) {
        if (!d.acts) return
        AgentLog.add("tutorial: demo ${d.action} ${d.arg}")
        when (d.action) {
            "key" -> Key.values().firstOrNull { it.name == d.arg }?.let { k -> svc.cluster.local(k, 0, false) }
            "pad" -> addr?.let { a -> d.arg.toIntOrNull()?.let { i -> svc.midi.tapPad(a, i, 0) } }
            // VMS-1's steps are the pads' second bank (PAD BANK): the wall writes one where the pad would
            "step" -> addr?.let { a -> d.arg.toIntOrNull()?.let { i -> svc.midi.tapPad(a, i, 1) } }
            "button" -> addr?.let { a -> svc.midi.tapRole(a, d.arg) }
        }
    }

    private fun write(text: String) {
        try {
            val f = file
            val tmp = File(f.path + ".tmp")
            java.io.FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) { AgentLog.add("tutorial: not saved: ${e.message}") }
    }

    // ---- HTTP --------------------------------------------------------------------------------------

    class Out(val code: Int, val body: String)

    /**
     * `GET /api/tutorial`: on, what shows (with its line in the wall's language), the lessons (done, where put away);
     * `POST /api/tutorial/start?id=<lesson>[&input=remote|ds4|pad|phone]`, `POST /api/tutorial/start?skip=1` or
     * `/api/tutorial/skip`: puts it away; `POST /api/tutorial/reset`: offered again.
     */
    @Volatile private var sheets: String? = null

    fun handle(m: String, p: String, q: Map<String, String>): Out {
        when {
            m == "GET" && p == "/api/tutorial" -> {
                val (v, list, on) = synchronized(lock) { Triple(st.view(now()), st.list(), st.enabled) }
                return Out(200, Json.write(Json.obj(
                    "enabled" to on,
                    "showing" to v?.let { x -> LinkedHashMap(x.toJson()).also { it["line"] = VmsHost.string(x.text) } },
                    "lessons" to list,
                )) + "\n")
            }
            // the pad's cheat sheets, every mode in both of the pads' banks (the web's How to play pages): the wall's own views, made once
            m == "GET" && p == "/api/tutorial/sheets" -> {
                val text = sheets ?: runCatching {
                    val profile = ControllerProfile.parse(svc.assets.open("midi/smc-pad.json").bufferedReader().use { it.readText() })
                    Json.write(Json.obj("profile" to profile.id, "sheets" to io.github.bogdanr.polyorama.core.tutorial.Sheets.of(profile))) + "\n"
                }.getOrElse { return Out(500, Json.of("error" to "sheets: ${it.message}")) }.also { sheets = it }
                return Out(200, text)
            }
            m == "POST" && (p == "/api/tutorial/skip" || p == "/api/tutorial/start" && q["skip"].let { it == "1" || it == "true" }) -> {
                skip()
                return Out(200, Json.of("ok" to true, "skipped" to true))
            }
            m == "POST" && p == "/api/tutorial/start" -> {
                val id = q["id"].orEmpty()
                if (Lessons.byId(id) == null) return Out(400, Json.of("error" to "id: one of ${Lessons.ALL.joinToString("|") { it.id }}"))
                val input = q["input"]?.let { Input.parse(it) ?: return Out(400, Json.of("error" to "input: remote|ds4|pad|phone")) }
                // open=1: VMS-1's and the synth's lessons open their instrument first (the web, the phone)
                if (q["open"] == "1" || q["open"] == "true") open(id, input)?.let { return Out(409, Json.of("error" to it)) }
                else if (!startLesson(id, input)) return Out(409, Json.of("error" to "the lesson could not start"))
                return Out(200, Json.of("ok" to true, "id" to id))
            }
            m == "POST" && p == "/api/tutorial/reset" -> { reset(); return Out(200, Json.of("ok" to true)) }
        }
        return Out(404, Json.of("error" to "no such tutorial call"))
    }
}
