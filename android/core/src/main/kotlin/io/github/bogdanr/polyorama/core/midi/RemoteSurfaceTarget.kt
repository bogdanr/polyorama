package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The SMC-PAD as Polyorama's remote (SMC-PAD plan PD2): what the pad does when nothing musical is in front.
 * The pads, knobs and buttons become the room's remote keys — the same [Key]s the IR remote and the DualShock
 * give, through the agent's key path ([Sink.key]) — plus a few things a remote has no key for.
 *
 * Pads, top row first (pad 13 is top-left, pad 1 bottom-left), the same in bank A and B:
 *
 * | Home  | Up   | Menu  | Quick menu |
 * | Left  | OK   | Right | Mute       |
 * | Back  | Down | Lamp  | Identify   |
 * | VMS-1 | Synth| Fav 1 | Fav 2      |
 *
 * Up, Left, OK, Right and Down make the cross a remote's D-pad has; held, an arrow repeats like a held remote key.
 * Lamp turns the room's walls off once held [LAMP_MS] (a ring fills on the wall's chip); with the walls off, any
 * press lights them again and does nothing else (as a remote key does). Fav 1 and 2 start the room's first two
 * favourites (the phone's star) that are neither VMS-1 nor the synth.
 *
 * Knobs: K1 the room's volume (value scaling, so it never jumps); K2-K8 do nothing (owner 2026-12-04: "Knobs 2 and 3
 * should not be up/down left/right in the main menu. We have the pads which make more sense"). Buttons ([Sink.play],
 * [Sink.pause]): in the menu Play = OK and Pause (the "stop" role) = mute on/off (owner 2026-12-04: "I see Play more
 * like an alias for OK and maybe pause makes sense as mute"); with an app in front of the wall the remote commands
 * (YouTube, Plex, HBO Max), Play plays and Pause pauses (again: plays) what it shows (owner 2026-12-04: "have play /
 * pause work as expected"). Rec = VMS-1 from the menu, nothing with an app in front (owner 2026-12-04: "Rec should not
 * start the synth when other apps are in focus"); `<` `>` = the wall to the left/right takes the remote. `<` held 3 s is
 * the menu from anywhere ([MenuHold], the surface's own, PD9), so `<` moves the remote when it is let go.
 */
class RemoteSurfaceTarget(private val sink: Sink, private val clock: () -> Long) : SurfaceTarget {
    /** What the agent does for the pad: the room's own paths, never a new one. Called on the MIDI thread: don't block. */
    interface Sink {
        /** A remote key ([repeat] = auto-repeats while held), exactly as the IR remote's or the DualShock's. */
        fun key(k: Key, repeat: Int)
        /** True when the walls are lit; false = they were dark and this press lit them (so it does nothing else). */
        fun wake(): Boolean
        /** The room's volume 0-100, -1 when no wall knows it yet. */
        fun volume(): Int
        fun setVolume(level: Int)
        fun mute()
        /** Play: what an app in front of the remote's wall shows plays; in the menu, OK. */
        fun play()
        /** Pause: what an app in front of the remote's wall shows pauses, or plays again if paused; in the menu, mute. */
        fun pause()
        /** Rec: VMS-1 starts, unless an app is in front of the remote's wall (then nothing). */
        fun record()
        /** The wall [d] places along (−1 left, +1 right) takes the remote. */
        fun wall(d: Int)
        fun quickMenu()
        /** Every wall of the room goes dark (the standby action). */
        fun lampOff()
        fun identify()
        /** Starts a catalogue item. */
        fun start(id: String)
        /** The catalogue ids of the room's favourites, newest first. */
        fun favourites(): List<String>
        /** One line on the wall ([Chip]), or null to take it away. */
        fun chip(c: Chip?)
    }

    /**
     * A small card on the wall: [text] a string key; [ringMs] > 0 = a ring fills over that long from now; [icon] a mark in
     * the ring instead of words ("home": `<` held for the menu, PD9).
     */
    data class Chip(val text: String, val ringMs: Long = 0, val icon: String = "")

    /** What a pad does. [label] is its string key (`values`, the web's tables). */
    /**
     * What a pad does. [label] is its string key (`values`, the web's tables); [accent] its colour, one of the six
     * accents (0 = cyan: the D-pad), or -1 = white (Home, Back, Menu and the other keys of the room).
     */
    enum class Act(val label: String, val key: Key? = null, val accent: Int = -1) {
        HOME("pad_r_home", Key.HOME), UP("pad_r_up", Key.UP, 0), MENU("pad_r_menu", Key.MENU), QUICK("pad_r_quick"),
        LEFT("pad_r_left", Key.LEFT, 0), OK("pad_r_ok", Key.OK, 0), RIGHT("pad_r_right", Key.RIGHT, 0), MUTE("pad_r_mute"),
        BACK("pad_r_back", Key.BACK), DOWN("pad_r_down", Key.DOWN, 0), LAMP("pad_r_lamp", accent = 1), IDENTIFY("pad_r_identify"),
        VMS("pad_r_vms", accent = 2), SYNTH("pad_r_synth", accent = 3), FAV1("pad_r_fav", accent = 4), FAV2("pad_r_fav", accent = 5);

        val repeats get() = this == UP || this == DOWN || this == LEFT || this == RIGHT
        val color: Int get() = if (accent < 0) SurfaceView.WHITE else SurfaceView.ACCENTS[accent]
    }

    override val id = ID
    override val label = "pad_r_title"
    override fun modes() = MODES

    /** The pad held that repeats, when its next repeat is due, how many came. */
    private var held: Act? = null
    private var heldSlot = -1
    private var nextAt = 0L
    private var repeats = 0
    /** Lamp's long press fired: its release says nothing. */
    private var lampDone = false
    /** Pads whose press only lit the walls: their release does nothing either. */
    private val swallowed = HashSet<Int>()
    /** K1: the exact level the knob is at (the room's is whole numbers), what it was sent as, and when. */
    private var volExact = 0.0
    private var volSent = -1
    private var volAt = Long.MIN_VALUE / 2

    override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) {
        val act = PADS.getOrNull(i) ?: return
        if (!down) {
            if (swallowed.remove(i)) return
            if (heldSlot == i) { held = null; heldSlot = -1 }
            // let go too soon: the line stays a moment, the ring goes (after a long press the walls are going dark)
            if (act == Act.LAMP && !lampDone) sink.chip(Chip(LAMP_TEXT))
            if (act == Act.LAMP) lampDone = false
            return
        }
        if (!sink.wake()) { swallowed += i; return }
        act.key?.let { k ->
            sink.key(k, 0)
            if (act.repeats) { held = act; heldSlot = i; repeats = 0; nextAt = clock() + REPEAT_DELAY_MS }
            return
        }
        when (act) {
            Act.QUICK -> sink.quickMenu()
            Act.MUTE -> sink.mute()
            Act.LAMP -> sink.chip(Chip(LAMP_TEXT, LAMP_MS))
            Act.IDENTIFY -> sink.identify()
            Act.VMS -> sink.start(Scenes.VMS.id)
            Act.SYNTH -> sink.start(Catalog.INSTRUMENT)
            Act.FAV1, Act.FAV2 -> favourite(if (act == Act.FAV1) 0 else 1)?.let { sink.start(it) } ?: sink.chip(Chip(FAV_NONE))
            else -> {}
        }
    }

    /** The room's [n]th favourite that is not on a pad already (VMS-1, the synth), or null. */
    private fun favourite(n: Int): String? = sink.favourites().filter { it != Scenes.VMS.id && it != Catalog.INSTRUMENT }.distinct().getOrNull(n)

    override fun holdMs(mode: Int, bank: Int, control: String): Long =
        if (control == "pad:$LAMP_SLOT") LAMP_MS else 0L   // the transport buttons act on the press: no long press

    override fun closesHelp(mode: Int, bank: Int, i: Int) = PADS.getOrNull(i) == Act.BACK

    override fun padLong(mode: Int, bank: Int, i: Int) {
        if (PADS.getOrNull(i) != Act.LAMP || i in swallowed) return
        lampDone = true
        sink.chip(null)
        sink.lampOff()
    }

    override fun tick(): Boolean {
        val a = held ?: return false
        val now = clock()
        while (now >= nextAt) {
            repeats++
            sink.key(a.key!!, repeats)
            nextAt += REPEAT_MS
            if (now - nextAt > REPEAT_MS * 4) nextAt = now + REPEAT_MS  // a late tick: one repeat, not a burst
        }
        return true
    }

    override fun knob(mode: Int, page: Int, i: Int, delta: Double) {
        when (i) {
            0 -> {
                val lv = sink.volume()
                if (lv < 0) return
                val nv = (volBase(lv) + delta).coerceIn(0.0, 1.0)
                val to = (nv * 100).roundToInt()
                volExact = nv; volAt = clock()
                if (to != lv && to != volSent) { volSent = to; sink.setVolume(to) } else if (to == lv) volSent = lv
            }
        }
    }

    /** Where K1 counts from: its own exact level while it is the one moving the volume, else the room's. */
    private fun volBase(lv: Int): Double =
        if (clock() - volAt < VOL_TRUST_MS || abs(volExact * 100 - lv) < 1.0) volExact else lv / 100.0

    override fun knobValue(mode: Int, page: Int, i: Int): Double = when (i) {
        0 -> sink.volume().let { if (it < 0) Double.NaN else volBase(it) }
        else -> Double.NaN
    }


    override fun button(id: String, down: Boolean, long: Boolean) {
        if (!down || long) return
        if (!sink.wake()) return
        when (id) {
            "prev" -> sink.wall(-1)
            "next" -> sink.wall(+1)
            "play" -> sink.play()
            "stop" -> sink.pause()
            "record" -> sink.record()
        }
    }

    override fun view(mode: Int, bank: Int, page: Int): SurfaceView {
        val lv = sink.volume()
        val favs = sink.favourites().filter { it != Scenes.VMS.id && it != Catalog.INSTRUMENT }.distinct()
        return SurfaceView(
            pads = PADS.map { a ->
                val none = (a == Act.FAV1 && favs.isEmpty()) || (a == Act.FAV2 && favs.size < 2)
                SurfaceView.Pad(label = a.label, color = a.color, level = if (none) SurfaceView.Level.OFF else SurfaceView.Level.LIT)
            },
            knobs = listOf(
                SurfaceView.Knob("pad_r_volume", if (lv < 0) Double.NaN else lv / 100.0, if (lv < 0) "" else lv.toString()),
            ) + List(7) { SurfaceView.Knob(UNUSED) },
            buttons = linkedMapOf(
                "prev" to SurfaceView.Button("pad_r_prev"), "next" to SurfaceView.Button("pad_r_next"),
                "play" to SurfaceView.Button("pad_r_play_ok"), "stop" to SurfaceView.Button("pad_r_pause_mute"),
                "record" to SurfaceView.Button("pad_r_vms"),
            ),
        )
    }

    companion object {
        const val ID = "remote"
        private val MODES = listOf("pad_r_title")
        /** The pads as they lie, top row first; [PADS] is them in profile order (pad 1 bottom-left first). */
        val ROWS: List<List<Act>> = listOf(
            listOf(Act.HOME, Act.UP, Act.MENU, Act.QUICK),
            listOf(Act.LEFT, Act.OK, Act.RIGHT, Act.MUTE),
            listOf(Act.BACK, Act.DOWN, Act.LAMP, Act.IDENTIFY),
            listOf(Act.VMS, Act.SYNTH, Act.FAV1, Act.FAV2),
        )
        val PADS: List<Act> = List(16) { ROWS[3 - it / 4][it % 4] }
        val LAMP_SLOT = PADS.indexOf(Act.LAMP)

        /** Lamp held this long turns the walls off. */
        const val LAMP_MS = 1000L
        /** A held arrow repeats after this, then every [REPEAT_MS] (about a remote's IR repeat). */
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 100L
        /** K1 keeps its own fine level this long after it moved the volume (the room's catches up). */
        const val VOL_TRUST_MS = 1500L
        const val LAMP_TEXT = "pad_r_lamp_hold"
        const val FAV_NONE = "pad_r_fav_none"
        const val UNUSED = "pad_r_unused"
    }
}
