package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.core.vms.VmsMachine

/** The pages a phone has that are no view of the walls': the song's parts, the mixer, the room from above. */
enum class VmsHandPage { PARTS, DESK, ROOM }

/** VMS-1's picture: whichever view of whichever machine is on show, drawn by the phone and the wall alike. */
class VmsPicture {
    private val c = VmsCanvas()
    private val bass = BassPicture(c)
    private val drums = DrumPicture(c)
    private val mix = MixPicture(c)
    private val songList = SongsPicture(c)
    private val mixer = MixerPicture(c)
    private val session = SessionPicture(c)
    private val parts = PartsPicture(c, session)
    /** The phone's mixer; whoever has the fingers asks it what they hold. */
    val desk = DeskPicture(c)
    /** On a phone: the page of its own that is drawn instead of the view on show; null = the view. */
    @Volatile var hand: VmsHandPage? = null
    private val drumSource = DrumSourcePicture(c)
    private val sand = SandPicture(c)
    /** The sampler's pattern. */
    val clips = ClipPicture(c)
    /** The sampler's pads; a finger asks it where they are. */
    val pads = SamplerPicture(c)

    val labels: List<VmsLabel> get() = c.labels
    /** How many lines, boxes and grains the last frame drew: 0 = there is nothing but its words on the wall. */
    val drawn: Int get() = c.lines.count + c.rects.count + c.grains.count
    val handles: List<VmsHandle> get() = c.handles
    val targets: List<VmsTarget> get() = c.targets
    /**
     * The grid of the pattern on show, the picture it belongs to, and for the bass's the pitch of each row (top first).
     * Null while another picture is on show: a finger there is not on a step.
     */
    @Volatile var grid: VmsGrid? = null
        private set
    @Volatile var gridView: VmsView? = null
        private set
    val gridNotes: IntArray get() = bass.gridNotes
    var words: (String) -> String
        get() = c.words
        set(v) { c.words = v }
    /**
     * What the knobs of the pad that plays the instrument turn (pad layout plan VP4): every handle drawn that one of
     * them turns wears the knob's ring. The host sets it each frame; null = no pad plays.
     */
    var hints: VmsPadHints?
        get() = c.hints
        set(v) { c.hints = v }

    /**
     * The room's loudspeakers, for the Mix picture (pad layout plan VP6): with two or more it draws the room from above
     * and each machine's Where (and, past two, How wide) handle. The host sets it; null = the room cannot place a sound.
     */
    var room: VmsRoom? = null
    /**
     * The songs, for the Songs picture (pad layout plan VP3): the page on show and the song on each place. The host
     * sets it; null = this device keeps one session only, which the picture shows as "Song 1", playing.
     */
    var songs: VmsSongTiles? = null

    fun created() = c.created()

    /**
     * Draws what [vms] has on show into a [wPx] x [hPx] target that holds a [frameW] x [frameH] frame of design
     * units; the picture takes the [w] x [h] part of that frame that starts at ([ox], [oy]). Labels and handles are
     * in the picture's own units. With [railY] (the picture's units, so above it: negative) the rail is drawn there
     * too ([rail]): the machines with their slots, the transport, and the machine's pictures ([railTall]: on a line of
     * their own, [RAIL_LINE2] lower). [dim] < 1 makes the picture (not the rail) quieter; [overlay] draws last, over all of it.
     */
    fun draw(vms: VmsInstrument, now: VmsMoment, wPx: Int, hPx: Int, frameW: Float, frameH: Float, ox: Float, oy: Float, w: Float, h: Float,
             metrics: VmsMetrics, railX: Float = 0f, railY: Float = Float.NaN, railTall: Boolean = false,
             dim: Float = 1f, overlay: ((VmsCanvas) -> Unit)? = null, headY: Float = Float.NaN) {
        c.begin(wPx, hPx, frameW, frameH, ox, oy, metrics)
        c.bounds(w, h)
        lastRailX = railX; lastRailY = railY
        // (with several walls: this wall's own picture, and the cursor only while it is in it)
        val focus = vms.cursor
        val view = vms.shown
        // (a room dealt by importance, plan vms-room-layout v1: some walls have pictures that are no view's)
        val role = vms.role
        val page = hand
        val own = page != null || role != null && vms.only == null && when {
            role.sand -> { sand.draw(vms, role, w, h); true }
            role == io.github.bogdanr.polyorama.core.vms.VmsRole.BORN && vms.hand == VmsMachine.DRUMS -> { drumSource.draw(vms, w, h); true }
            role == io.github.bogdanr.polyorama.core.vms.VmsRole.BORN && vms.hand == VmsMachine.SAMPLER -> { pads.source(vms, w, h); true }
            role == io.github.bogdanr.polyorama.core.vms.VmsRole.MIXER -> { mixer.draw(vms, now, focus, room, w, h); true }
            role == io.github.bogdanr.polyorama.core.vms.VmsRole.FRONT && view == VmsView.MIX -> { session.draw(vms, now, room, w, h); true }
            else -> false
        }
        when (page) {
            VmsHandPage.PARTS -> parts.draw(vms, now, w, h)
            VmsHandPage.DESK -> desk.draw(vms, now, room, w, h)
            VmsHandPage.ROOM -> if (!desk.room(vms, now, room, w, h)) desk.draw(vms, now, room, w, h)
            null -> Unit
        }
        // (a hand on the shelf of kits: the wall the cursor is on shows what is on it, whichever of the sampler's pictures it has)
        if (!own && vms.shelf.open && view == vms.view && view.own == VmsMachine.SAMPLER) pads.draw(vms, null, w, h)
        else if (!own) when (view) {
            VmsView.VOICE -> drums.voice(vms.drums, now.drums, focus, w, h)
            VmsView.PATTERN -> drums.pattern(vms.drums, vms.clock, now.step, vms.gridRow, vms.gridStep, focus, w, h)
            VmsView.LINE -> bass.pattern(vms, now, focus, w, h)
            VmsView.SOURCE, VmsView.ENVELOPE, VmsView.FILTER ->
                bass.draw(BassPicture.Station.values()[view.ordinal - VmsView.SOURCE.ordinal], vms.bass.signal, vms.bass.settings, (focus as? VmsFocus.Bass)?.param, now.bass, w, h, vms.bass.pattern)
            VmsView.MIX -> mix.draw(vms, now, focus, room, w, h)
            VmsView.SONGS -> songList.draw(vms, songs, w, h)
            VmsView.PADS -> pads.draw(vms, focus, w, h)
            VmsView.TAPE -> if (!pads.deck(vms, w, h)) pads.draw(vms, focus, w, h)
            VmsView.CLIPS -> clips.draw(vms, now.step, focus, w, h) { a, b, high -> drums.under(vms.clock, a, b, high, focus, w, h) }
        }
        grid = if (own || vms.shelf.open && view == vms.view && view.own == VmsMachine.SAMPLER) null else when (view) { VmsView.PATTERN -> drums.grid; VmsView.LINE -> bass.grid; VmsView.CLIPS -> clips.grid; else -> null }
        gridView = view
        // (under a pad's cheat sheet the picture goes quiet; the rail stays)
        c.dimSoFar(dim)
        if (!railY.isNaN()) rail(vms, now, focus, railX, railY, railTall, w, h)
        else if (!headY.isNaN() && role != null && !role.sand && role != io.github.bogdanr.polyorama.core.vms.VmsRole.MIXER) head(vms, own, headY, w)
        overlay?.invoke(c)
        c.end()
    }

    /**
     * The rail over the picture (plan VMS-1 v1, section 3): the machines, the one on show in its colour, each with its
     * eight pattern slots under its name; the transport (Play, Record, the beat's four dots, the tempo); and on the
     * right the pictures of the machine on show, the current one white and larger. The cursor reaches the slots and
     * the transport; on a slot, one hint line at the foot says what OK does there.
     *
     * The Mix and the Songs are no machine's (pad layout plan VP6, VP3): the right side then names that one picture
     * alone; under the Mix, which is every machine's, both names wear their colours, under the Songs neither does.
     */
    private fun rail(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, x: Float, y: Float, tall: Boolean, w: Float, h: Float) {
        val base = y + RAIL_ICON_TO_TEXT
        val shown = vms.shown
        for ((i, mc) in VmsMachine.values().withIndex()) {
            val mx = RAIL_SAFE + i * RAIL_MACHINE
            val lit = when (shown) { VmsView.MIX -> true; VmsView.SONGS -> false; else -> mc == shown.own }
            c.label(mc.label, mx, base, if (lit) colorOf(mc) else Design.DIM, VmsLabel.LEFT, c.m.text)
            slots(vms, mc, mx, base + SLOT_DROP, focus)
        }
        transport(vms, now, focus, x, y, w)
        val views = shown.own?.let { VmsView.of(it) } ?: listOf(shown)
        var vx = w - RAIL_SAFE
        val line = if (tall) base + RAIL_LINE2 else base
        for (v in views.reversed()) {
            val on = v == shown
            c.label(v.label, vx, line, if (on) Design.TEXT else Design.DIM, VmsLabel.RIGHT, if (on) Design.LABEL.toFloat() else c.m.text)
            // (by how long each word is: three machines and the transport leave no room for equal places)
            vx -= c.words(v.label).length * (if (on) Design.LABEL.toFloat() else c.m.text) * 0.53f + RAIL_GAP
        }
        if (focus == VmsFocus.Slot) {
            val m = VmsMachine.values()[vms.slotCell / DrumEngine.SLOTS]
            val k = vms.slotCell % DrumEngine.SLOTS
            val hint = when {
                vms.slotState(m, k) == VmsInstrument.SLOT_EMPTY -> HINT_SLOT_EMPTY
                vms.clock.playing -> HINT_SLOT_PLAYING
                else -> HINT_SLOT_STOPPED
            }
            // (low in the margin: the pictures keep handles along their foot)
            c.label(hint, c.m.pad, h - 2f, Design.DIM)
        }
    }

    /**
     * What a wall beside the front says of itself, where the front has its rail ([y]: the words' baseline, above the
     * picture): the machine in hand in its colour, and the picture's name.
     */
    private fun head(vms: VmsInstrument, source: Boolean, y: Float, w: Float) {
        val mc = vms.hand
        c.label(mc.label, RAIL_SAFE, y, colorOf(mc), VmsLabel.LEFT, Design.LABEL.toFloat())
        c.label(if (source) VmsView.SOURCE.label else vms.shown.label, w - RAIL_SAFE, y, Design.TEXT, VmsLabel.RIGHT, Design.LABEL.toFloat())
    }

    private fun colorOf(m: VmsMachine) = RoomKit.colorOf(m)

    /**
     * Machine [m]'s eight slots from [x0], centred on [y]: an empty one is a faint outline, one with a pattern a dim
     * square, the one playing a square in the machine's colour; a queued one is outlined in that colour and fills up
     * as the bar line nears. The cursor's slot is ringed; held to be emptied, the ring closes round it.
     */
    private fun slots(vms: VmsInstrument, m: VmsMachine, x0: Float, y: Float, focus: VmsFocus?) {
        val col = colorOf(m)
        val left = vms.barLeft().toFloat()
        for (k in 0 until DrumEngine.SLOTS) {
            val cx = x0 + SLOT_CELL / 2 + k * SLOT_PITCH
            c.slot(vms.slotState(m, k), cx, y, SLOT_CELL, col, left)
            val cell = m.ordinal * DrumEngine.SLOTS + k
            if (focus == VmsFocus.Slot && vms.slotCell == cell) {
                val clearing = vms.clearing == VmsInstrument.SLOT_MARK + cell
                c.rects.box(cx, y, SLOT_CELL + 9f, SLOT_CELL + 9f, 4f, if (clearing) Design.FAINT else Design.BRIGHT, 3f)
                if (clearing) closing(cx, y, SLOT_CELL / 2 + 8f, vms.clearProgress)
            }
        }
    }

    /** A ring that closes round ([x], [y]) as a held press goes on, [progress] 0..1. */
    private fun closing(x: Float, y: Float, r: Float, progress: Float) {
        if (progress <= 0f) return
        val parts = Math.ceil(progress * 32.0).toInt()
        var px = x; var py = y - r
        for (i in 1..parts) {
            val a = 2 * Math.PI * minOf(i / 32.0, progress.toDouble())
            val qx = x + r * Math.sin(a).toFloat(); val qy = y - r * Math.cos(a).toFloat()
            c.line(px, py, qx, qy, 3f, Design.BRIGHT)
            px = qx; py = qy
        }
    }

    /**
     * Play as a triangle (bright while playing), Record as a disc (lit while on), the beat as four dots (the one the
     * beat is on in the colour of the machine on show; white under the Mix and the Songs, which are no machine's), the
     * tempo as a number.
     */
    private fun transport(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, x: Float, y: Float, wide: Float) {
        val u = c.m.stroke
        val s = 11f * u
        val on = focus == VmsFocus.Transport
        val color = if (now.step >= 0) Design.BRIGHT else if (on) Design.LIT else Design.DIM
        c.line(x - s * 0.7f, y - s, x - s * 0.7f, y + s, 3.2f, color)
        c.line(x - s * 0.7f, y - s, x + s, y, 3.2f, color)
        c.line(x - s * 0.7f, y + s, x + s, y, 3.2f, color)
        if (on) c.rects.ring(x, y, s * 2.1f, 3f * u, Design.BRIGHT)
        val rx = x + s * 3.6f
        val rec = focus == VmsFocus.Record
        if (vms.clock.recording) c.rects.disc(rx, y, s * 0.9f, Design.ALERT) else c.rects.ring(rx, y, s * 0.9f, 3f * u, if (rec) Design.LIT else Design.DIM)
        if (rec) c.rects.ring(rx, y, s * 2.1f, 3f * u, Design.BRIGHT)
        val beat = if (now.step >= 0) (now.step.toLong() / 4 % 4).toInt() else -1
        val beatColor = vms.shown.own?.let { colorOf(it) } ?: Design.TEXT
        for (b in 0..3) c.rects.disc(x + s * 6.0f + b * s * 1.3f, y, 3.2f * u, if (b == beat) beatColor else Design.FAINT)
        // (an upright wall has no room for it here; it stands under the patterns too)
        if (x + s * 11.4f + c.m.text * 1.7f < wide - RAIL_SAFE) c.label("${vms.clock.bpm.toInt()}", x + s * 11.4f, y + c.m.text * 0.36f, if (on || rec) Design.TEXT else Design.DIM)
    }

    private var lastRailX = 0f
    private var lastRailY = Float.NaN

    /**
     * Where a lesson's anchor `vms:<id>` lies in the last frame (SMC-PAD plan PD8), in the picture's units, as centre and
     * half sizes (cx, cy, hw, hh), or null when it is not in this wall's picture: `transport`, `record`, `slot` (the drum
     * slots) on the rail; `grid` / `line` the pattern on show; `level`, `cutoff`, `swing`, `voice` a handle drawn.
     */
    fun anchor(id: String, vms: VmsInstrument): FloatArray? {
        val u = c.m.stroke
        val s = 11f * u
        val railOk = !lastRailY.isNaN()
        return when (id) {
            "transport" -> if (railOk) floatArrayOf(lastRailX, lastRailY, s * 2.4f, s * 2.4f) else null
            "record" -> if (railOk) floatArrayOf(lastRailX + s * 3.6f, lastRailY, s * 2.4f, s * 2.4f) else null
            "slot" -> if (railOk) floatArrayOf(RAIL_SAFE + 4 * SLOT_PITCH, lastRailY + RAIL_ICON_TO_TEXT + SLOT_DROP, 4 * SLOT_PITCH + 8f, SLOT_CELL / 2 + 8f) else null
            "grid", "line" -> {
                val g = grid ?: return null
                if ((id == "grid") != (gridView == VmsView.PATTERN)) return null
                val x1 = g.cx(g.steps - 1) + g.pitch / 2; val x0 = g.cx(0) - g.pitch / 2
                val y0 = g.top; val y1 = g.top + g.rowH * g.rows
                floatArrayOf((x0 + x1) / 2, (y0 + y1) / 2, (x1 - x0) / 2 + 10f, (y1 - y0) / 2 + 10f)
            }
            else -> {
                val f = when (id) {
                    "level" -> VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.LEVEL)
                    "cutoff" -> VmsFocus.bass(io.github.bogdanr.polyorama.core.vms.BassParam.CUTOFF)
                    "swing" -> VmsFocus.Swing
                    "voice" -> VmsFocus.Voice
                    else -> return null
                }
                c.handles.firstOrNull { it.focus === f }?.let { floatArrayOf(it.x, it.y, 22f * u, 22f * u) }
            }
        }
    }

    companion object {
        /** The rail's layout, in design units (a 1280 x 720 frame): its margin, the room each machine's name and slots take. */
        const val RAIL_SAFE = 48f
        const val RAIL_MACHINE = 144f
        /** From the transport's middle down to the names' baseline. */
        const val RAIL_ICON_TO_TEXT = 10f
        /** On an upright wall the pictures' names stand on a second line, this much lower. */
        const val RAIL_LINE2 = 64f
        /** Between one picture's name and the next. */
        const val RAIL_GAP = 20f
        /** The slots: from the names' baseline down to their middle; their size, and the step from one to the next. */
        const val SLOT_DROP = 24f
        const val SLOT_CELL = 14f
        const val SLOT_PITCH = 17f
        /** What OK does on a slot, in one line (plan VMS-1 v1, section 5: the rail's slots). */
        const val HINT_SLOT_PLAYING = "OK plays this pattern from the next bar. Hold OK to empty it"
        const val HINT_SLOT_STOPPED = "OK plays this pattern. Hold OK to empty it"
        const val HINT_SLOT_EMPTY = "OK copies the pattern playing here, and plays it"
    }
}
