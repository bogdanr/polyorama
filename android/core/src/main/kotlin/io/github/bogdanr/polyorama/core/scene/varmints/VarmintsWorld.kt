package io.github.bogdanr.polyorama.core.scene.varmints

import io.github.bogdanr.polyorama.core.scene.Rnd
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * All the creatures of the room. Who comes when is worked out from the scene's seed and clock alone, and each creature
 * lives by its own random numbers ([Critter]), so every wall sees the same ones without a word between them. Only one that
 * somebody here had to do with (a hand, a head, a stick, the mouse) goes its own way: its wall says where it is ([say]) and
 * the others put it there ([hear]).
 */
class VarmintsWorld(
    private val rigs: Map<String, Rig>, private val seed: Long, private val walls: Int, private val worldW: Double,
    density: String, private val allowed: List<Species>, private val size: Double,
) {
    class Live(val c: Critter, val puppet: Puppet) {
        internal var x0 = 0.0; internal var y0 = 0.0; internal var h0 = 0.0
        internal var fresh = true
        /** Where it is drawn (between two ticks). */
        var x = 0.0; internal set
        var y = 0.0; internal set
        /** How far it has stepped aside for another one. */
        internal var ox = 0.0; internal var oy = 0.0
        internal var heardCalls = 0
        internal var goneSaid = 0
    }

    val live = ArrayList<Live>()
    private val everS = when (density) { "rare" -> 26.0; "busy" -> 6.0; else -> 13.0 } / walls
    private var tick = Long.MIN_VALUE
    private var slot = 0L
    private var frameS = 0.0
    /** Keys of those that left or were taken over, so a late packet does not bring them back. */
    private val left = LinkedHashMap<Long, Double>()

    // ---- time -------------------------------------------------------------------------------------------------------

    /** When arrival number [k] is due: at the start one for each wall soon, then one now and then. */
    private fun due(k: Long): Double =
        if (k < walls) 0.4 + 1.8 * k / walls + 0.5 * Rnd.unit(seed, k, 1) else 6.0 + (k - walls + 0.8 * Rnd.unit(seed, k, 1)) * everS

    /** A pack of [n] dealt out before it is dealt again: number [k]. */
    private fun dealt(k: Long, n: Int, salt: Long): Int {
        val round = Math.floorDiv(k, n.toLong()); val at = Math.floorMod(k, n.toLong()).toInt()
        val a = IntArray(n) { it }
        for (i in n - 1 downTo 1) { val j = (Rnd.unit(seed, round, salt * 100 + i) * (i + 1)).toInt(); val t = a[i]; a[i] = a[j]; a[j] = t }
        return a[at]
    }

    /** Lets time go on to [tS] (the scene's clock, the same on every wall). [stimuli]: what the room does here. */
    fun advance(tS: Double, stimuli: Stimuli? = null) {
        val want = floor(tS / DT).toLong()
        if (tick == Long.MIN_VALUE || want < tick - 30 || want > tick + 90) {
            live.clear(); left.clear()
            tick = max(0, want - (Critter.LIFE_S / DT).toLong())
            slot = 0; while (due(slot) < tick * DT) slot++
            frameS = tS
        }
        while (tick < want) {
            tick++
            val t = tick * DT
            while (due(slot) <= t) { arrive(slot); slot++ }
            val it = live.iterator()
            while (it.hasNext()) {
                val l = it.next(); val c = l.c
                l.x0 = c.x; l.y0 = c.y; l.h0 = c.h
                if (stimuli != null && want - tick < 3) { val had = c.owned; c.sense(stimuli); if (c.owned && !had) c.claim++ }
                c.step(DT)
                if (c.foreign && t - c.foreignAt > SILENT_S) { c.orphan(); c.foreignAt = t }
                if (c.gone && (!c.owned || l.goneSaid >= 4)) { it.remove(); left[c.key] = t }
            }
            if (left.size > 60) left.remove(left.keys.first())
        }
        val f = (tS / DT - tick).coerceIn(0.0, 1.0)
        val dt = (tS - frameS).coerceIn(0.0, 0.1); frameS = tS
        for (l in live) {
            val c = l.c
            val k = if (hypot(c.x - l.x0, c.y - l.y0) > 200) 1.0 else f
            l.x = l.x0 + (c.x - l.x0) * k + l.ox; l.y = l.y0 + (c.y - l.y0) * k + l.oy
        }
        aside(dt)
        for (l in live) {
            val c = l.c
            val k = if (hypot(c.x - l.x0, c.y - l.y0) > 200) 1.0 else f
            l.puppet.step(c, l.x, l.y, l.h0 + Critter.wrap(c.h - l.h0) * k, dt, metre)
        }
    }

    /**
     * Those on the wall go round each other. Only where they are drawn: each one's own way stays what every wall works out.
     * The smaller gives way to the larger, and all to one that is steered.
     */
    private fun aside(dt: Double) {
        for (i in live.indices) {
            val a = live[i]; if (!grounded(a)) continue
            for (j in i + 1 until live.size) {
                val b = live[j]; if (!grounded(b)) continue
                val room = 0.85 * (a.puppet.rig.reach + b.puppet.rig.reach) * metre
                val dx = b.x - a.x; val dy = b.y - a.y; val d = hypot(dx, dy)
                if (d >= room) continue
                val ux = if (d > 1) dx / d else 1.0; val uy = if (d > 1) dy / d else 0.0
                val push = min((room - d) * 3, 90.0) * dt
                val ra = a.puppet.rig.reach; val rb = b.puppet.rig.reach
                val wa = if (a.c.mode == Critter.Mode.PILOT) 0.0 else if (b.c.mode == Critter.Mode.PILOT) 1.0 else rb / (ra + rb)
                shift(a, -ux * push * wa, -uy * push * wa); shift(b, ux * push * (1 - wa), uy * push * (1 - wa))
            }
        }
        // Back to its own way while it walks, not while it stands.
        for (l in live) { val k = min(1.0, (if (l.c.mode == Critter.Mode.PILOT) 3.0 else if (l.c.v > 2 || l.c.flies) 0.6 else 0.0) * dt); l.ox -= l.ox * k; l.oy -= l.oy * k }
    }
    private fun grounded(l: Live) = !l.c.gone && !l.c.floor && l.c.air < 0.3 && l.c.leap == 0.0
    private fun shift(l: Live, dx: Double, dy: Double) { l.ox += dx; l.oy += dy; l.x += dx; l.y += dy }

    /** As they lie over each other: big ones behind so that a small one is never lost, whatever flies in front. */
    fun ordered(): List<Live> = live.filter { !it.c.gone }.sortedWith(compareBy<Live> { it.c.air > 0.3 }.thenByDescending { it.puppet.rig.reach })

    /** Design px per metre a creature is drawn at on this wall (its [Varmints.scale] and the size setting). */
    var metre = Varmints.PX_PER_M * size

    private fun arrive(k: Long) {
        if (allowed.isEmpty()) return
        val sp = allowed[dealt(k, allowed.size, 7)]
        val wall = dealt(k, walls, 9)
        val n = if (sp.group && Rnd.unit(seed, k, 3) < 0.45) 2 + (Rnd.unit(seed, k, 4) * 2).toInt() else 1
        if (sp.move == Move.FLOOR && !firstOnFloor(k)) return
        for (i in 0 until n) add(k * 8 + i, sp)?.c?.enter(wall)
    }

    /** One animal after another along the floor is enough. Worked out from the clock alone, as every wall must agree. */
    private fun firstOnFloor(k: Long): Boolean {
        val every = FLOOR_S / max(1, walls / 2); val turn = floor(due(k) / every)
        var j = k - 1
        while (j >= 0 && floor(due(j) / every) == turn) { if (allowed[dealt(j, allowed.size, 7)].move == Move.FLOOR) return false; j-- }
        return true
    }

    private fun add(key: Long, sp: Species): Live? {
        val rig = rigs[sp.id] ?: return null
        val l = Live(Critter(key, sp, rig, seed, worldW, size), Puppet(rig, key))
        live += l
        return l
    }

    // ---- steering ---------------------------------------------------------------------------------------------------

    private var pilot: Live? = null
    /** Changes when another creature is taken (the pad gives a short buzz). */
    var taken = 0; private set

    /**
     * Someone at the wall that shows [from]..[to] pushes ([dx],[dy], right and up, up to 1): the creature nearest to
     * ([nx],[ny]) goes that way, and keeps being the one until it is left alone for a while. With none there one comes in.
     */
    fun steer(dx: Double, dy: Double, dt: Double, from: Double, to: Double, nx: Double = (from + to) / 2, ny: Double = Varmints.WALL_H / 2) {
        var p = pilot
        if (p != null && (p.c.gone || p !in live || p.c.foreign || p.c.mode != Critter.Mode.PILOT)) { p = null; pilot = null }
        if (p == null) {
            if (hypot(dx, dy) < 0.2) return
            // One that only runs along the floor is no answer to a push up or down.
            val climb = abs(dy) > 1.5 * abs(dx)
            p = live.filter { !it.c.gone && !(climb && it.c.floor) && it.c.x in from..to && (it.c.floor || it.c.y in 0.0..Varmints.WALL_H) }.minByOrNull { hypot(it.c.x - nx, it.c.y - ny) }
                ?: summon(from, to, climb) ?: return
            pilot = p; taken++; p.c.claim++
        }
        p.c.steer(dx, dy, dt)
    }

    /** The mouse at ([mx],[my]): the creature nearest to it comes along. */
    fun follow(mx: Double, my: Double, dt: Double, from: Double, to: Double) {
        val p = pilot?.takeIf { it in live && it.c.mode == Critter.Mode.PILOT }
        if (p == null) {
            val n = live.filter { !it.c.gone && it.c.x in from..to }.minByOrNull { hypot(it.c.x - mx, it.c.y - my) }
            val ax = mx - (n?.c?.x ?: (from + 1)); steer(if (ax < 0) -0.5 else 0.5, 0.0, dt, from, to, mx, my); return
        }
        val ex = mx - p.c.x; val ey = if (p.c.floor) 0.0 else p.c.y - my
        val d = hypot(ex, ey); val near = 0.55 * p.c.rig.length * metre
        val k = if (d < near) 0.0 else min(1.0, 0.3 + (d - near) / 320)
        p.c.steer(if (d > 0) ex / d * k else 0.0, if (d > 0) ey / d * k else 0.0, dt)
    }

    private var summons = 0L
    private fun summon(from: Double, to: Double, climb: Boolean): Live? {
        val could = allowed.filter { !(climb && it.move == Move.FLOOR) }
        if (could.isEmpty()) return null
        val key = -1 - Math.floorMod(Rnd.hash(seed, ++summons, tick), 1L shl 40)
        val l = add(key, could[(Rnd.unit(seed, tick, summons) * could.size).toInt()]) ?: return null
        val c = l.c; val out = c.rig.reach * metre
        if (c.floor) c.place(if (from <= 0.0) -out else if (to >= worldW) worldW + out else from, 0.0, if (from <= 0.0) 0.0 else if (to >= worldW) Math.PI else 0.0)
        else c.place((from + to) / 2, Varmints.WALL_H + out, Math.PI / 2)
        if (c.rig.k("climbs", 0.0) > 0) { c.x = (from + to) / 2; c.below() }
        if (c.flies) c.air = 1.0
        l.x0 = c.x; l.y0 = c.y; l.h0 = c.h
        return l
    }

    // ---- between the walls ------------------------------------------------------------------------------------------

    /** Which run of the scene this is: walls that do not agree on it do not listen to each other. */
    private val runId: Int = (Rnd.hash(seed, walls.toLong(), (size * 10).toLong()) xor allowed.size.toLong()).toInt()

    /** The creatures this wall has the say over, for the others; null = none. */
    fun say(unit: Int): ByteArray? {
        val mine = live.filter { it.c.owned && !it.c.foreign }.take(24)
        if (mine.isEmpty()) return null
        val b = ByteBuffer.allocate(HEAD + mine.size * EACH)
        b.put('v'.code.toByte()).put(VERSION).putInt(unit).putInt(runId).putInt((tick * DT * 1000).toInt()).put(mine.size.toByte())
        for (l in mine) {
            val c = l.c
            if (c.gone) l.goneSaid++
            b.putLong(c.key).put(Varmints.SPECIES.indexOf(c.sp).toByte()).put(c.claim.toByte()).put(if (c.gone) 1 else 0)
            b.putFloat(c.x.toFloat()).putFloat(c.y.toFloat()).putFloat(c.h.toFloat()).putFloat(c.v.toFloat())
            b.put((c.air * 100).toInt().toByte()).put((c.leap.coerceIn(0.0, 1.0) * 100).toInt().toByte()).put((c.crouch * 100).toInt().toByte())
        }
        return b.array()
    }

    /** What another wall says ([n] bytes of [data], its signature already checked); [unit] = this wall. */
    fun hear(data: ByteArray, n: Int, unit: Int) {
        if (n < HEAD || tick == Long.MIN_VALUE) return
        val b = ByteBuffer.wrap(data, 0, n)
        if (b.get() != 'v'.code.toByte() || b.get() != VERSION) return
        val from = b.int
        if (from == unit || b.int != runId) return
        val now = tick * DT
        if (abs(b.int / 1000.0 - now) > 3) return
        val count = b.get().toInt()
        if (count < 0 || n < HEAD + count * EACH) return
        repeat(count) {
            val key = b.long; val sp = Varmints.SPECIES.getOrNull(b.get().toInt()); val claim = b.get().toInt(); val gone = b.get().toInt() == 1
            val x = b.float.toDouble(); val y = b.float.toDouble(); val h = b.float.toDouble(); val v = b.float.toDouble()
            val air = b.get() / 100.0; val leap = b.get() / 100.0; val crouch = b.get() / 100.0
            if (sp == null || !(x + y + h + v).isFinite() || abs(x) > 1e5 || abs(y) > 1e4 || abs(v) > 1e4 || abs(h) > 100) return@repeat
            var l = live.firstOrNull { it.c.key == key }
            if (l == null) {
                if (gone || key in left || live.size > 60) return@repeat
                l = add(key, sp) ?: return@repeat
                l.c.place(x, y, h); l.x0 = l.c.x; l.y0 = l.c.y; l.h0 = h
            }
            val c = l.c
            if (c.owned && !c.foreign && (c.claim > claim || (c.claim == claim && unit > from))) return@repeat
            if (gone) { live.remove(l); left[key] = now; return@repeat }
            c.claim = claim
            c.take(x, y, h, v, air, leap, crouch, now)
        }
    }

    /** Creatures that called (chirped, croaked) since the last time, each once. */
    inline fun calls(f: (Live) -> Unit) { for (l in live) if (called(l)) f(l) }
    @PublishedApi internal fun called(l: Live): Boolean { val n = l.c.calls; val r = n != l.heardCalls; l.heardCalls = n; return r }

    companion object {
        const val DT = 1.0 / 30
        /** A wall not heard for this long no longer has the say over its creatures. */
        const val SILENT_S = 1.5
        private const val FLOOR_S = 36.0
        private const val VERSION: Byte = 2
        private const val HEAD = 1 + 1 + 4 + 4 + 4 + 1
        private const val EACH = 8 + 3 + 16 + 3
    }
}
