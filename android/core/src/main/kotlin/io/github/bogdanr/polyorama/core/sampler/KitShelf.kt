package io.github.bogdanr.polyorama.core.sampler

import io.github.bogdanr.polyorama.core.vms.SynthPort

/**
 * Choosing another kit for the sampler while it plays (owner 2026-12-23: a knob, K4). The kits stand in a row; a hand
 * turns along it ([browse]) and sees each one's creatures and name, and hears nothing change. Where it rests, that kit
 * is the one: it takes the pads on the next bar line, or at once while the beat stands still. Turned back to the one
 * that plays, nothing happens. The first small turn only opens the shelf, so a knob that is brushed changes nothing.
 *
 * The device that is heard has the kits: it makes the chosen one ready ([SamplerEngine.prepare]) and turns to it. The
 * others know the names, the place and the creatures from its state ([save], [restore]).
 */
class KitShelf(private val e: SamplerEngine, private val port: SynthPort) {
    /** [LOOKING]: a hand turns, or rests on the kit that plays. [COMING]: chosen, waits for the bar. [HERE]: it has just come. The order travels between devices. */
    enum class State { CLOSED, LOOKING, COMING, HERE }

    @Volatile var state = State.CLOSED
        private set
    val open: Boolean get() = state != State.CLOSED
    /** The place looked at, in [names]. */
    @Volatile var at = 0
        private set
    /** On a device that follows: the names, the kit that plays, and the creatures of the one looked at as far as they came. */
    @Volatile private var far: List<String>? = null
    @Volatile private var farKit = 0
    private var farPads = Array(SamplerEngine.PADS) { SamplerEngine.Pad(it) }
    @Volatile private var farHas = 0
    @Volatile private var movedAt = 0L
    /** A song's kit, which takes over as soon as it is ready. */
    @Volatile private var late: String? = null
    private var turn = 0

    val names: List<String> get() = far ?: e.kits
    val name: String get() = names.getOrElse(at) { e.kit }
    /** The kit on the pads. */
    val playing: String get() = far?.getOrNull(farKit) ?: e.kit
    /** How many ms ago the state last changed or a hand last turned. */
    val since: Long get() = port.nowMs() - movedAt

    /** The pad [i] of the kit looked at; null while its creature is not known yet. */
    fun pad(i: Int): SamplerEngine.Pad? = when {
        far != null -> if (state == State.HERE || name == playing) e.pads[i] else if (farHas and (1 shl i) != 0) farPads[i] else null
        name == e.kit -> e.pads[i]
        e.coming == name && i < e.comingCount -> e.comingPads?.get(i)
        else -> null
    }

    /** A hand moves [by] kits along the shelf (0 = only opens it); [round]: past an end it goes on at the other. [heard]: this device has the kits. */
    fun browse(by: Int, round: Boolean, heard: Boolean) {
        if (heard) { far = null; if (!open) e.relist() }
        val all = names
        if (all.isEmpty()) return
        if (!open) at = all.indexOf(playing).coerceAtLeast(0)
        val was = name
        at = if (round) Math.floorMod(at + by, all.size) else (at + by).coerceIn(0, all.size - 1)
        movedAt = port.nowMs(); state = State.LOOKING; late = null
        if (name != was) farHas = 0
        if (heard) { if (name == e.kit) e.unready() else e.prepare(name) }
    }

    /** A song brings its kit: from engine time [atMs] (-1 = now) if it is ready ([SamplerEngine.prepare] when the song was chosen), else as soon as it is. [turn] is told when. */
    fun song(kit: String, atMs: Long, turn: (Long) -> Unit) {
        state = State.CLOSED; late = null
        if (kit == e.kit) { e.unready(); return }
        if (e.isReady(kit)) turn(atMs) else { late = kit; e.prepare(kit) }
    }

    /** The beat is at a bar line, heard at [atMs]: a kit that waits for it takes over ([turn]). */
    fun bar(atMs: Long, turn: (Long) -> Unit) { if (state == State.COMING && e.isReady(name)) { turn(atMs); came() } }

    private fun came() { state = State.HERE; movedAt = port.nowMs() }

    /** Often, on the device that is heard. [running]: the beat runs, so what is chosen waits for its bar line. */
    fun tick(running: Boolean, turn: (Long) -> Unit) {
        far = null
        late?.let { if (e.isReady(it)) { late = null; turn(-1) } }
        val rest = since
        when (state) {
            State.LOOKING -> if (name == e.kit) { if (rest > CLOSE_MS) state = State.CLOSED } else if (rest > SETTLE_MS) state = State.COMING
            // (a kit that cannot be read is given up)
            State.COMING -> if (e.coming != name) state = State.CLOSED else if (!running && e.isReady(name)) { turn(-1); came() }
            State.HERE -> if (rest > HERE_MS) state = State.CLOSED
            State.CLOSED -> if (late == null) e.tidy()
        }
    }

    // ---- for the devices that follow ----

    /** What changes while a hand is on the shelf: a few bytes with every state. */
    fun save(o: java.io.DataOutputStream) {
        o.writeByte(state.ordinal); o.writeByte(at); o.writeByte(names.indexOf(playing).coerceAtLeast(0))
        o.writeByte(if (open && far == null) e.comingCount else 0)
    }

    /** The names, and while the shelf is open [PADS_A_STATE] of the creatures on it, in turn: with a state that is sent. */
    fun saveNames(o: java.io.DataOutputStream) {
        var n = names
        while (n.sumOf { it.length + 1 } > NAMES_MOST) n = n.dropLast(1)
        o.writeUTF(n.joinToString(" "))
        val ks = if (!open || far != null) emptyList() else (0 until SamplerEngine.PADS).filter { pad(it) != null }.let { all -> List(minOf(PADS_A_STATE, all.size)) { all[Math.floorMod(turn++, all.size)] } }
        o.writeByte(ks.size)
        for (k in ks) { o.writeByte(k); e.saveShape(o, pad(k)!!) }
    }

    fun restore(i: java.io.DataInputStream) {
        val s = State.values().getOrElse(i.readUnsignedByte()) { State.CLOSED }
        val k = i.readUnsignedByte(); farKit = i.readUnsignedByte(); i.readUnsignedByte()
        if (far == null) far = emptyList()
        if (k != at) farHas = 0
        // (it came: the creatures that were on the shelf are the pads' now, without waiting for each to be sent again)
        if (s == State.HERE && state != State.HERE) for (p in 0 until SamplerEngine.PADS) if (farHas and (1 shl p) != 0) e.takeShape(p, farPads[p])
        if (s != state || k != at) movedAt = port.nowMs()
        at = k; state = s
    }

    fun restoreNames(i: java.io.DataInputStream) {
        i.readUTF().let { t -> if (t.isNotEmpty()) far = t.split(' ') }
        repeat(i.readUnsignedByte()) { val k = i.readUnsignedByte(); val p = SamplerEngine.Pad(k); e.restoreShape(i, p); if (k < SamplerEngine.PADS && state != State.HERE) { farPads[k] = p; farHas = farHas or (1 shl k) } }
    }

    companion object {
        /** A hand that rested this long has chosen. */
        const val SETTLE_MS = 600L
        /** Resting on the kit that plays, the shelf closes after this long; and this long after another one came. */
        const val CLOSE_MS = 1800L
        const val HERE_MS = 1300L
        private const val PADS_A_STATE = 4
        private const val NAMES_MOST = 500

        /** The home's own kit, as it is called on show: a word for each device to put in its language. */
        const val HOME_TITLE = "My sounds"
        /** A kit's name as it is shown: "electro-a" is "Electro A". */
        fun title(name: String): String = if (name == SamplerStore.HOME) HOME_TITLE else name.split('-').filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }
}
