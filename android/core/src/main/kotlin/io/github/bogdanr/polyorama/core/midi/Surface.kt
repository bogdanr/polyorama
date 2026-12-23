package io.github.bogdanr.polyorama.core.midi

/**
 * The Push/MPC brain of a controller with a profile (SMC-PAD plan): the device's messages in, calls on a
 * [SurfaceTarget] and a [SurfaceView] out.
 *
 * - **Modes:** `<` and `>` (button roles prev/next) step through the target's modes, round and round. A
 *   target with one mode gets them as buttons instead. The surface remembers each target's mode.
 * - **Banks:** read from the pad's note range (the SMC-PAD's PAD BANK sends no message of its own):
 *   bank A = the play layer, bank B = the function layer of the same mode. A pad is released in the bank
 *   it was pressed in. A pad that says which bank it shows without being played (the SMC-PAD's status block,
 *   read for its lights) is believed at once ([bankSeen]).
 * - **Knob banks:** the knobs have their own ([knobBank]), read from the controller number a knob sends (the
 *   SMC-PAD's KNOB BANK sends nothing: CC 30-37, then 38-45). The target's knob page is that bank, whatever
 *   bank the pads are in (owner 2026-12-20: "if I press to use bank 2, bank 1 is still selected": the page
 *   followed the pads' bank, so KNOB BANK did nothing and PAD BANK moved the knobs).
 * - **Knobs (absolute):** Ableton's value scaling. A turn always moves the parameter the way the knob
 *   turned, so it never jumps, and the step is scaled so that the knob reaching 0 or 127 brings the
 *   parameter to its own end ([scale]). A stepped parameter moves one step per [STEP_UNITS] knob units.
 *   A knob's first message only tells where it is. Relative knobs (1-63 up, 65-127 down) move 1/127 a unit.
 * - **Buttons:** a CC value above 0 is a press, 0 the release. Held for the target's [SurfaceTarget.holdMs]
 *   it becomes a long press; the view shows it filling ([SurfaceView.hold]) after [HOLD_SHOW_MS].
 * - **Help (PD8, owner 2026-12-04):** `<` and `>` pressed together (within [CHORD_MS]), or a button with role `help`,
 *   open or close the cheat sheet for what is in front ([helpOpen], [onHelp]). The first arrow's mode step is taken back
 *   (a target with one mode, the remote, gets its arrow only after [CHORD_WAIT_MS], so its wall never moves). While it is
 *   open the pads still play, except pad 16, which asks for the lesson ([HelpEvent.LESSON]); a pad the target says closes
 *   it ([SurfaceTarget.closesHelp]: the remote's Back) closes it and still plays; [HELP_IDLE_MS] without input closes it.
 * - **The menu (PD9, owner 2026-12-04):** `<` held [MenuHold.GO_MS], whatever the target, is Home ([onMenu]; the icon
 *   shows after [MenuHold.SHOW_MS]). A mode step it made on the press is taken back once the icon shows, so the target
 *   keeps its mode. A one-mode target (the remote) gets `<` only as a tap, pressed and released when it is let go before
 *   the icon showed (the remote must not move to the left wall and then go home there). The chord wins: `<` and `>`
 *   together are the help, never the menu.
 *
 * Not thread-safe: the hub calls it under its device's lock. [clock] is in ms.
 */
class Surface(val profile: ControllerProfile, private val clock: () -> Long) {
    private class Holding(val control: String, val since: Long, /** 0 = no long press, only the longer one. */ val ms: Long, val bank: Int, var fired: Boolean = false, val more: Long = 0, var moreFired: Boolean = false)

    var target: SurfaceTarget? = null
        set(t) {
            if (t === field) return
            releaseAll()
            closeHelp()   // the sheet was the old target's
            field?.let { modeOf[it.id] = mode }
            if (knobsLeft) { knobsLeft = false; knobBank = 1 }
            leftFrom = -1; leftWas = false
            field = t
            mode = t?.let { modeOf[it.id] }?.coerceIn(0, maxOf(0, t.modes().size - 1)) ?: 0
            t?.let { pendingJump.remove(it.id) }?.let { k -> t.modes().indexOf(k).takeIf { it >= 0 }?.let { mode = it } }
            modeAt = clock()
            attach()
        }
    /** The target was told it is played ([SurfaceTarget.attached]); [releaseAll] takes it back. */
    private var attached = false

    private fun attach() {
        val t = target ?: return
        if (attached) return
        attached = true
        t.attached(mode, bank, knobBank)
    }
    var mode = 0
        private set
    var bank = 0
        private set
    /** The knob bank last turned in (0, or 1 = KNOB BANK 2), and when it last changed. */
    var knobBank = 0
        private set
    var knobBankAt = 0L
        private set
    /** When [mode] last changed. */
    var modeAt = 0L
        private set

    private val modeOf = HashMap<String, Int>()
    private val raw = HashMap<String, Int>()
    private val steps = HashMap<String, Int>()
    private val holds = LinkedHashMap<String, Holding>()
    private val padBank = HashMap<Int, Int>()

    /** What the help does: opened, closed, or pad 16 asked for the lesson (called under the device's lock). */
    enum class HelpEvent { SHOW, HIDE, LESSON }

    /** The help sheet is up ([toggleHelp]); see [helpShowing] for the idle timeout. */
    var helpOpen = false
        private set
    /** When the pad was last used while the help was open. */
    var helpAt = 0L
        private set
    @Volatile var onHelp: ((HelpEvent) -> Unit)? = null

    /** `<` held for the menu (PD9): the icon shows, goes, or Home is due (called under the device's lock). */
    @Volatile var onMenu: ((MenuHold.Event) -> Unit)? = null
    private val menu = MenuHold(clock).also { h -> h.onEvent = { e -> menuEvent(e) } }
    /** The mode (and its time) before `<`'s step, taken back when `<` turns out to be held for the menu; -1 = none. */
    private var menuFrom = -1
    private var menuFromAt = 0L

    /**
     * The knobs count as the first bank's although the pad's KNOB BANK is lit: an arrow left what that bank had opened
     * ([SurfaceTarget.arrowLeaves]). Over when a knob of the first bank turns (the button was pressed) or the mode changes.
     */
    private var knobsLeft = false
    /** The arrow held now was such a way out, and what the knobs' bank was before; -1 = it was not. Taken back when the press becomes the help or the menu. */
    private var leftFrom = -1

    private fun page(t: SurfaceTarget, to: Int) { knobBank = to; knobBankAt = clock(); t.pageChanged(mode, to) }

    /** What the arrow left is opened again. */
    private fun unleave(t: SurfaceTarget): Boolean {
        if (leftFrom < 0) return false
        val to = leftFrom; leftFrom = -1; knobsLeft = false
        page(t, to)
        return true
    }

    /** Another mode: the knobs are on the bank the pad's button says again. */
    private fun knobsAsLit(t: SurfaceTarget) { leftWas = knobsLeft; if (knobsLeft) { knobsLeft = false; page(t, 1) } }
    /** An arrow's step taken back finds the knobs as they were: still off what they had left. */
    private var leftWas = false
    private fun knobsAsBefore(t: SurfaceTarget) { if (leftWas) { leftWas = false; knobsLeft = true; page(t, 0) } }

    /** `<` and `>` held: since when. */
    private val arrows = HashMap<String, Long>()
    /** The arrows held now are a chord: their releases do nothing. */
    private var chorded = false
    /** The mode (and its time) before the last arrow's step, to take it back if the press becomes a chord. */
    private var stepFrom = -1
    private var stepFromAt = 0L
    /** A one-mode target's arrow waiting [CHORD_WAIT_MS] for its partner. */
    private var waiting: String? = null
    private var waitingAt = 0L
    /** Pad 16's press asked for the lesson: its release is not the target's. */
    private var swallowed = -1

    /** Plays [m] on the target; false when there is no target or [m] is none of the profile's elements. */
    fun input(m: MidiMsg): Boolean {
        val t = target ?: return false
        if (profile.isAftertouch(m)) { attach(); return t.pressure(mode, m.d1) }
        val hit = profile.find(m) ?: return false
        attach()      // (a device that went and came back plays the same target again)
        tick()
        val e = hit.element
        if (helpOpen) { if (clock() - helpAt >= HELP_IDLE_MS) closeHelp() else helpAt = clock() }
        when (e.kind) {
            ControllerProfile.Kind.PAD, ControllerProfile.Kind.KEY -> {
                if (!m.isNote) return false
                val i = e.slot
                if (helpOpen && m.noteOn && e.kind == ControllerProfile.Kind.PAD && i == HELP_LESSON_PAD) {
                    swallowed = i
                    closeHelp()
                    onHelp?.invoke(HelpEvent.LESSON)
                    return true
                }
                if (!m.noteOn && swallowed == i) { swallowed = -1; return true }
                if (helpOpen && m.noteOn && runCatching { t.closesHelp(mode, hit.bank, i) }.getOrDefault(false)) closeHelp()
                if (m.noteOn) {
                    if (hit.bank != bank) { bank = hit.bank; t.bankChanged(mode, bank) }
                    padBank[i] = bank
                    t.pad(mode, bank, i, m.d2, true)
                    val ms = t.holdMs(mode, bank, "pad:$i")
                    if (ms > 0) holds["pad:$i"] = Holding("pad:$i", clock(), ms, bank)
                } else {
                    val b = padBank.remove(i) ?: hit.bank
                    holds.remove("pad:$i")
                    t.pad(mode, b, i, 0, false)
                }
            }
            ControllerProfile.Kind.KNOB -> {
                if (!m.isCc) return false
                knob(t, e, m.d2, hit.bank)
            }
            ControllerProfile.Kind.BUTTON -> {
                if (!m.isCc && !m.isNote) return false
                val down = if (m.isNote) m.noteOn else m.d2 > 0
                button(t, e.role.ifEmpty { e.id }, down)
            }
        }
        if (e.kind != ControllerProfile.Kind.KNOB && target === t) t.wantsMode()?.let { jump(t.id, it) }
        return true
    }

    /**
     * [sent]: the knob bank its number belongs to (the SMC-PAD's KNOB BANK sends CC 38-45 for the same knobs). It is the
     * page of the target's knobs from this message on, the one that only says where the knob stands included.
     */
    private fun knob(t: SurfaceTarget, e: ControllerProfile.Element, v: Int, sent: Int = 0) {
        val i = e.slot
        val key = if (sent == 0) e.id else "${e.id}@$sent"
        if (sent == 0) knobsLeft = false
        val kb = if (knobsLeft) 0 else sent
        if (kb != knobBank) page(t, kb)
        val stepped = t.knobSteps(mode, kb, i) > 1
        val units: Int = if (e.mode == ControllerProfile.KnobMode.RELATIVE) {
            if (v in 1..63) v else if (v in 65..127) v - 128 else 0
        } else {
            // its first message only tells where it is; each knob bank has its own last value (no jump on KNOB BANK)
            val last = raw.put(key, v) ?: return
            // an endless knob that stops counting at its end and still says so: one more unit that way, for a
            // stepped parameter (a scroll must not die at 127); a continuous one is at its own end already
            if (v == last && stepped) (if (v >= 127) 1 else if (v <= 0) -1 else 0) else v - last
        }
        if (units == 0) return
        if (stepped) {
            val per = t.knobStepUnits(mode, kb, i).coerceAtLeast(1)
            var acc = steps[key] ?: 0
            if (acc != 0 && (acc > 0) != (units > 0)) acc = 0    // turned back: start counting again
            acc += units
            var n = 0
            while (acc >= per) { acc -= per; n++ }
            while (acc <= -per) { acc += per; n-- }
            steps[key] = acc
            if (n != 0) t.knob(mode, kb, i, n.toDouble())
            return
        }
        val p = t.knobValue(mode, kb, i)
        val delta = if (e.mode == ControllerProfile.KnobMode.RELATIVE || p.isNaN()) units / 127.0
            else scale(p, v - units, v) - p
        if (delta != 0.0) t.knob(mode, kb, i, delta)
    }

    /**
     * The device says which bank its pads show ([b]: 0 = A, 1 = B) without a pad being played: the view is that bank's
     * from now on. Pads still held stay in the bank they were pressed in; a pad played later says its own bank, as ever.
     */
    fun bankSeen(b: Int) {
        if ((b != 0 && b != 1) || b == bank) return
        bank = b
        target?.bankChanged(mode, b)
    }

    private fun button(t: SurfaceTarget, id: String, down: Boolean) {
        val modes = t.modes().size
        if (id == HELP) { if (down) toggleHelp(); return }
        if (id == "prev" || id == "next") { arrow(t, id, down, modes); return }
        if (down) {
            if (id in holds) return          // a repeat of a press already held
            t.button(id, true, false)
            val ms = t.holdMs(mode, bank, id)
            val more = t.holdMore(mode, bank, id)
            if (ms > 0 || more > 0) holds[id] = Holding(id, clock(), ms, bank, more = more)
        } else {
            val h = holds.remove(id)
            var long = h?.fired == true
            if (h != null && !long && h.ms > 0 && clock() - h.since >= h.ms) { t.button(id, true, true); long = true }
            if (h != null) more(t, h, clock())
            t.button(id, false, long || h?.moreFired == true)
        }
    }

    /** `<` held for the menu: its step taken back when the icon shows or Home is due; the help closes before Home. */
    private fun menuEvent(e: MenuHold.Event) {
        if (e != MenuHold.Event.CANCEL) {
            val t = target; val from = menuFrom
            menuFrom = -1
            if (t != null) unleave(t)
            if (t != null && from >= 0 && from != mode) { releaseHeld(t); mode = from; modeAt = menuFromAt; knobsAsBefore(t); t.modeChanged(mode) }
        }
        if (e == MenuHold.Event.GO) closeHelp()
        onMenu?.invoke(e)
    }

    /**
     * `<` or `>`: a mode step (several modes) or the target's button (one mode: `>` after [CHORD_WAIT_MS], `<` when let go
     * before the menu's icon showed); both together within [CHORD_MS] = the help, with the first one's step taken back.
     * `<` held is also the menu ([MenuHold]).
     */
    private fun arrow(t: SurfaceTarget, id: String, down: Boolean, modes: Int) {
        val now = clock()
        if (down) {
            if (id in arrows) return             // a repeat of a press already held
            val other = arrows[if (id == "prev") "next" else "prev"]
            arrows[id] = now
            if (other != null && now - other <= CHORD_MS && !chorded) {
                chorded = true
                menu.reset(); menuFrom = -1             // the help, not the menu
                if (unleave(t)) stepFrom = -1
                else if (modes > 1) {
                    if (stepFrom >= 0 && stepFrom != mode) { releaseHeld(t); mode = stepFrom; modeAt = stepFromAt; knobsAsBefore(t); t.modeChanged(mode) }
                } else if (waiting != null) waiting = null
                stepFrom = -1
                toggleHelp()
                return
            }
            val forMenu = id == MenuHold.ROLE
            if (forMenu) { menu.down(); menuFrom = -1 }
            leftFrom = -1
            if (modes > 1 && t.arrowLeaves(mode)) {
                stepFrom = -1
                releaseHeld(t)
                leftFrom = knobBank
                knobsLeft = knobsLeft || knobBank == 1
                page(t, 0)
            } else if (modes > 1) {
                stepFrom = mode; stepFromAt = modeAt
                if (forMenu) { menuFrom = mode; menuFromAt = modeAt }
                releaseHeld(t)
                mode = Math.floorMod(mode + if (id == "next") 1 else -1, modes)
                modeAt = now
                knobsAsLit(t)
                t.modeChanged(mode)
            } else if (!forMenu) {
                // a target's own arrow (the remote's walls) waits for its partner: a chord must not move the wall
                // (`<` waits for its release instead: held, it is the menu)
                waiting?.let { w -> t.button(w, true, false) }
                waiting = id; waitingAt = now
            }
            return
        }
        arrows.remove(id)
        if (chorded) { if (arrows.isEmpty()) chorded = false; return }
        if (id == MenuHold.ROLE) {
            val tap = menu.up()
            menuFrom = -1
            // one mode: `<` let go before the icon showed is the target's `<`; later, or after Home, nothing
            if (modes == 1 && tap) { t.button(id, true, false); t.button(id, false, false) }
            return
        }
        if (modes > 1) return
        if (waiting == id) { waiting = null; t.button(id, true, false) }
        t.button(id, false, false)
    }

    /** Opens the help, or closes it when it is open. */
    fun toggleHelp() {
        if (helpOpen) { closeHelp(); return }
        helpOpen = true; helpAt = clock()
        onHelp?.invoke(HelpEvent.SHOW)
    }

    /** Closes the help (Back, the timeout, pad 16); nothing when it is closed. */
    fun closeHelp() {
        if (!helpOpen) return
        helpOpen = false
        onHelp?.invoke(HelpEvent.HIDE)
    }

    /** True while the help is up; closes it once [HELP_IDLE_MS] passed with no input (poll it while it shows). */
    fun helpShowing(): Boolean {
        if (helpOpen && clock() - helpAt >= HELP_IDLE_MS) closeHelp()
        return helpOpen
    }

    /**
     * Fires the long presses that are due and lets the target run its own timers ([SurfaceTarget.tick]: a held
     * arrow repeating); true while either still waits (call again in ~50 ms).
     */
    fun tick(): Boolean {
        val t = target ?: return false
        val now = clock()
        var pending = t.tick()
        if (menu.tick()) pending = true
        waiting?.let { w -> if (now - waitingAt >= CHORD_WAIT_MS) { waiting = null; t.button(w, true, false) } else pending = true }
        for (h in holds.values.toList()) {
            if (h.more > 0 && !h.moreFired) { more(t, h, now); if (!h.moreFired) pending = true }
            if (h.fired || h.ms <= 0) continue
            if (now - h.since >= h.ms) {
                h.fired = true
                if (h.control.startsWith("pad:")) t.padLong(mode, h.bank, h.control.removePrefix("pad:").toInt())
                else t.button(h.control, true, true)
            } else pending = true
        }
        return pending
    }

    /** The longer press of [h] when it is due, and still is one. */
    private fun more(t: SurfaceTarget, h: Holding, now: Long) {
        if (h.more <= 0 || h.moreFired || now - h.since < h.more || t.holdMore(mode, h.bank, h.control) <= 0) return
        h.moreFired = true
        t.buttonMore(h.control)
    }

    /** How far [h] is: to its long press, or past it to the longer one; null = nothing to show. */
    private fun progress(t: SurfaceTarget, h: Holding, now: Long): SurfaceView.Hold? {
        val held = now - h.since
        if (h.ms > 0 && !h.fired) return if (held >= HOLD_SHOW_MS) SurfaceView.Hold(h.control, (held.toDouble() / h.ms).coerceIn(0.0, 1.0)) else null
        val from = maxOf(h.ms, MORE_FROM_MS)
        if (h.more <= 0 || h.moreFired || held < from || t.holdMore(mode, h.bank, h.control) <= 0) return null
        return SurfaceView.Hold(h.control, ((held - from).toDouble() / (h.more - from)).coerceIn(0.0, 1.0), more = true)
    }

    /** Pads still held let go in the mode they were pressed in, before the mode changes (a held key must not hang). */
    private fun releaseHeld(t: SurfaceTarget) {
        if (padBank.isEmpty()) return
        for ((i, b) in padBank) t.pad(mode, b, i, 0, false)
        padBank.clear()
        holds.keys.removeIf { it.startsWith("pad:") }
    }

    /**
     * Puts the surface in mode [modeKey] (a mode's string key) of the target [targetId], now if it plays that target,
     * else the next time it does (SMC-PAD plan PD8: a lesson starts where its first step's pads mean what it says).
     * False: the target is playing and has no such mode.
     */
    fun jump(targetId: String, modeKey: String): Boolean {
        val t = target
        if (t == null || t.id != targetId) {
            // (the index is checked against the target's modes when it comes back: an unknown key keeps the old mode)
            pendingJump[targetId] = modeKey
            return true
        }
        val m = t.modes().indexOf(modeKey)
        if (m < 0) return false
        if (m == mode) return true
        releaseHeld(t)
        mode = m
        modeAt = clock()
        knobsAsLit(t)
        t.modeChanged(mode)
        return true
    }

    private val pendingJump = HashMap<String, String>()

    /** The knobs of the bank the knobs are not on, for a device that has two (the SMC-PAD's KNOB BANK). */
    private fun otherKnobs(t: SurfaceTarget, m: Int): List<SurfaceView.Knob> = if (knobBanks < 2) emptyList() else t.knobs(m, 1 - knobBank)

    /** How many banks the device's knobs have: the most numbers any knob of the profile answers to. */
    private val knobBanks = minOf(profile.banks.size, profile.knobs.maxOfOrNull { it.nums.size } ?: 1)

    /** Lets go of everything held (the device went, or the target changed). */
    fun releaseAll() {
        val t = target
        if (t != null) {
            for ((i, b) in padBank) t.pad(mode, b, i, 0, false)
            for (h in holds.values) if (!h.control.startsWith("pad:")) t.button(h.control, false, h.fired || h.moreFired)
        }
        menu.reset(); menuFrom = -1
        if (attached) { attached = false; t?.detached() }
        padBank.clear(); holds.clear(); steps.clear()
        arrows.clear(); chorded = false; waiting = null; stepFrom = -1; swallowed = -1
    }

    /**
     * What a lesson points at on this device ([SurfaceView.cue]: "pad:<i>", "knob:<i>", a button's role), drawn into every
     * view (the pads pulse every [CUE_MS]). Empty = nothing. Set from any thread.
     */
    @Volatile var cue: List<String> = emptyList()

    /** The view now, or null with no target. */
    fun view(): SurfaceView? = rawView()?.let { cued(it) }

    /** [v] with a lesson's cued pads in this moment's phase (bright, then lit, [CUE_MS] each), as the pad's lights draw it. */
    fun cued(v: SurfaceView): SurfaceView = v.cued(cue, (clock() / CUE_MS) % 2 == 0L)

    private fun rawView(): SurfaceView? {
        val t = target ?: return null
        val now = clock()
        val hold = holds.values.sortedBy { it.since }.firstNotNullOfOrNull { progress(t, it, now) }
        return t.view(mode, bank, knobBank).copy(
            target = t.label, modes = t.modes(), mode = t.modes().getOrElse(mode) { "" }, modeIndex = mode, bank = bank, knobBank = knobBank,
            knobsOther = otherKnobs(t, mode),
            hold = hold,
            modeAt = modeAt,
            help = helpOpen,
            held = if (helpOpen) padBank.keys.toSet() else emptySet(),
        )
    }

    /**
     * What [t] would show if it were the target, in the mode the surface remembers for it, without switching to it
     * (Pad Live's labels and the synth's corner chip before the pad is touched). [SurfaceView.modeAt] is 0 then.
     * [bank]: another bank than the one played last (PD7: the pad's lights keep both banks painted).
     */
    /**
     * What this surface would show for [t] in [bank]: the live view when [t] is what it plays in that bank ([cued]: with a
     * lesson's pulsing pads, as the pad's lights draw it), else [t]'s remembered mode.
     */
    fun preview(t: SurfaceTarget, bank: Int = this.bank, cued: Boolean = false): SurfaceView {
        if (t === target && bank == this.bank) return if (cued) view()!! else rawView()!!
        val m = if (t === target) mode else (modeOf[t.id] ?: 0).coerceIn(0, maxOf(0, t.modes().size - 1))
        return t.view(m, bank, knobBank).copy(target = t.label, modes = t.modes(), mode = t.modes().getOrElse(m) { "" }, modeIndex = m, bank = bank, knobBank = knobBank,
            knobsOther = otherKnobs(t, m),
            modeAt = if (t === target) modeAt else 0)
    }

    companion object {
        /** A lesson's cued pads change between bright and lit this often. */
        const val CUE_MS = 400L
        /** A long press, by default. */
        const val LONG_MS = 600L
        /** A press shows its ring once held this long (a tap shows none). */
        const val HOLD_SHOW_MS = 150L
        /** The ring of a longer press ([SurfaceTarget.holdMore]) starts no earlier than this: before it the hand may be there for a pad. */
        const val MORE_FROM_MS = 1000L
        /** Knob units per step of a stepped parameter. */
        const val STEP_UNITS = 8
        /** How long the wall names a new mode before it shrinks to a corner chip. */
        const val BANNER_MS = 2000L
        /** `<` and `>` this close together are the help chord. */
        const val CHORD_MS = 300L
        /**
         * A one-mode target's arrow is held back this long, waiting for its partner: as long as the chord itself. At 150 ms
         * an arrow pressed 150-300 ms before its partner moved the remote to the next wall and then opened the help there
         * (owner 2026-12-04: "in the last 2 hours it switched my active wall from P3 to some other wall maybe 10 times").
         */
        const val CHORD_WAIT_MS = CHORD_MS
        /** The help closes after this long with no input. */
        const val HELP_IDLE_MS = 120_000L
        /** Pad 16 (index 15, top-right) starts the lesson while the help is up. */
        const val HELP_LESSON_PAD = 15
        /** The button role that opens the help by itself (a pad with a button that sends something for it). */
        const val HELP = "help"

        /**
         * Ableton's value scaling: parameter [p] (0..1) after an absolute knob went [from] → [to] (0..127).
         * Up: the rest of the range above [p] is shared out over the knob's travel left above [from]; down,
         * the same below. So it moves the way the knob turned and lands on 1 at 127 and on 0 at 0.
         */
        fun scale(p: Double, from: Int, to: Int): Double {
            val q = p.coerceIn(0.0, 1.0)
            return when {
                to > from -> if (from >= 127) q else q + (to - from) * (1 - q) / (127 - from)
                to < from -> if (from <= 0) q else q - (from - to) * q / from
                else -> q
            }.coerceIn(0.0, 1.0)
        }
    }
}
