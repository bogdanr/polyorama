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
        internal var goneTicks = 0
        /** Lights up for a moment when it is taken, so that everyone sees which one it is. */
        var glow = 0.0; internal set
        /** Someone at another wall leads it. */
        internal var ledThere = false
        /** Its place round the one who called. */
        internal var sx = 0.0; internal var sy = 0.0
        internal val dot get() = c.air < 0.3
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
            gather(t)
            val it = live.iterator()
            while (it.hasNext()) {
                val l = it.next(); val c = l.c
                l.x0 = c.x; l.y0 = c.y; l.h0 = c.h
                if (stimuli != null && want - tick < 3) { val had = c.owned; c.sense(stimuli); if (c.owned && !had) c.claim++ }
                c.step(DT)
                if (c.foreign && t - c.foreignAt > SILENT_S) { c.orphan(); l.ledThere = false; c.foreignAt = t }
                if (c.gone && ++l.goneTicks > 0 && (!c.owned || l.goneSaid >= 4 || l.goneTicks > 60)) { it.remove(); left[c.key] = t }
            }
            apart()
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
        for (l in live) l.glow = max(0.0, l.glow - dt / 0.7)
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
                if (a.c.mode == Critter.Mode.COME && (b.c.mode == Critter.Mode.COME || b.c.mode == Critter.Mode.PILOT) || a.c.mode == Critter.Mode.PILOT && b.c.mode == Critter.Mode.COME) continue // [apart]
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
            take(p)
        }
        p.c.steer(dx, dy, dt)
    }

    private fun take(l: Live) {
        pilot?.takeIf { it !== l && it in live }?.c?.release()
        pilot = l; taken++; l.c.claim++; l.c.lead(); l.glow = 1.0; l.ledThere = false
    }
    private fun led(): Live? = pilot?.takeIf { it in live && !it.c.gone && !it.c.foreign && it.c.mode == Critter.Mode.PILOT }
    private fun shown(l: Live) = !l.c.gone && !l.ledThere && (l.c.floor || l.c.y in 0.0..Varmints.WALL_H)

    /** Another one: the next to the right ([dir] 1) or to the left (-1), round and round on the picture where the last one is. */
    fun next(dir: Int, from: Double, to: Double) {
        val cur = led()
        val a = if (cur == null) from else floor(cur.c.x / Varmints.WALL_W) * Varmints.WALL_W; val b = if (cur == null) to else a + Varmints.WALL_W
        var all = live.filter { shown(it) && it.c.x in a..b }
        if (all.none { it !== cur }) all = live.filter { shown(it) && it.c.x in 0.0..worldW }
        if (all.none { it !== cur }) { summon(from, to, false)?.let { take(it) }; return }
        all = all.sortedBy { it.c.x }
        take(if (cur == null) all.minBy { abs(it.c.x - (from + to) / 2) } else all[Math.floorMod(all.indexOf(cur) + dir, all.size)])
    }

    /** The one at ([px],[py]) is taken; false = there is none, or it is the one already. */
    fun pick(px: Double, py: Double): Boolean {
        val l = live.filter { shown(it) }.minByOrNull { off(it, px, py) } ?: return false
        if (l === led() || off(l, px, py) > max(45.0, l.puppet.rig.reach * metre)) return false
        take(l); return true
    }
    private fun off(l: Live, px: Double, py: Double) = hypot(l.x - px, (if (l.c.floor) Varmints.WALL_H - 0.4 * l.puppet.rig.reach * metre else l.y) - py)

    private fun anyone(from: Double, to: Double): Live? = led() ?: run { next(1, from, to); led() }

    /** The one that is led does its trick, [p] 0..1 hard (0 = no more). */
    fun trick(p: Double, from: Double, to: Double) {
        val l = (if (p > 0.05) anyone(from, to) else led()) ?: return
        l.c.asked = if (p > 0.05) p.coerceIn(0.0, 1.0) else 0.0
        if (p > 0.05) l.c.hold()
    }

    // ---- called together --------------------------------------------------------------------------------------------

    private var calling = false
    private var callUntil = -1.0
    private var callAt: Live? = null; private var callX = 0.0; private var callY = 0.0
    /** Goes up at each call, for the pad's buzz. */
    var called = 0; private set

    /** The one that is led calls the others; they come for as long as [on] and stay a little longer. */
    fun call(on: Boolean, from: Double, to: Double) {
        if (on && !calling) {
            val l = anyone(from, to) ?: return
            called++
            // Hardly anyone there: some come in from outside.
            val n = guests(l).size
            val a = floor(l.c.x / Varmints.WALL_W) * Varmints.WALL_W
            for (i in n until 4) summon(a, a + Varmints.WALL_W, true, i)
        }
        calling = on
    }

    private fun rad(l: Live) = max(16.0, (if (l.c.floor) 0.95 else 0.9) * l.puppet.rig.reach * metre) + 5
    /** The middle of the room it takes up: one on the floor stands on it, the others have theirs round them. */
    private fun midY(l: Live, y: Double = l.c.y) = if (l.c.floor) Varmints.WALL_H - 0.3 * l.puppet.rig.reach * metre else y

    /** Who comes: the nearest ones, as many as there is room for. */
    private fun guests(host: Live): List<Live> {
        var room = 0.42 * Varmints.WALL_W * Varmints.WALL_H; var floorRoom = 1.7 * Varmints.WALL_W - 2 * rad(host)
        return live.filter { it !== host && !it.c.gone && !it.ledThere && it.c.mode != Critter.Mode.FLEE && abs(it.c.x - host.c.x) < 1.7 * Varmints.WALL_W }
            .sortedWith(compareBy<Live> { it.c.mode != Critter.Mode.COME }.thenBy { hypot(it.c.x - host.c.x, it.c.y - host.c.y) })
            .filter { l -> val r = rad(l)
                if (l.c.floor) { floorRoom -= 2 * r; (floorRoom > 0).also { if (!it) floorRoom += 2 * r } }
                else if (l.c.sp.move == Move.SWOOP) true
                else { room -= 4 * r * r; (room > 0).also { if (!it) room += 4 * r * r } } }.take(14)
    }

    /** Those who were called: each has a place of its own round the one that called, and goes there round the others. */
    private fun gather(t: Double) {
        if (calling) callUntil = t + STAY_S
        val host = if (t < callUntil) led() else null
        val here = if (host != null) guests(host) else emptyList()
        for (l in live) if (l.c.mode == Critter.Mode.COME && l !in here) l.c.release()
        if (host == null) { callUntil = -1.0; callAt = null; return }
        host.c.hold()
        // Round one in the air there is no standing: they gather under where it mostly is.
        val flies = host.c.flies; val k = if (!flies || callAt !== host) 1.0 else if (hypot(host.c.x - callX, host.c.y - callY) > 260) 0.03 else 0.0
        callAt = host; callX += (host.c.x - callX) * k; callY += (midY(host) - callY) * k
        val hx = callX; val hy = if (flies) callY.coerceIn(0.3 * Varmints.WALL_H, 0.7 * Varmints.WALL_H) else callY; val hr = if (flies) 30.0 else rad(host)
        for (l in here) if (l.c.mode != Critter.Mode.COME) {
            // From where it is drawn; its place is on the side it comes from.
            l.c.x += l.ox; if (!l.c.floor) l.c.y += l.oy; l.ox = 0.0; l.oy = 0.0; l.c.claim++
            val dx = l.c.x - hx; val dy = midY(l) - hy; val d = max(1.0, hypot(dx, dy)); val far = hr + rad(l) + 12
            l.sx = if (l.c.floor) hx + (if (dx < 0) -far else far) else hx + dx / d * far; l.sy = hy + dy / d * far
        }
        val a = floor(hx / Varmints.WALL_W).coerceIn(0.0, walls - 1.0) * Varmints.WALL_W; val b = a + Varmints.WALL_W
        val seated = here.filter { it.c.sp.move != Move.SWOOP }
        repeat(10) {
            for (l in seated) {
                val r = rad(l); val far = hr + r + 12
                if (l.c.floor) {
                    val dir = if (l.sx < hx) -1 else 1
                    val want = hx + dir * far
                    l.sx += (want - l.sx) * (if ((want - l.sx) * dir > 0) 0.6 else 0.05)
                    l.sy = Varmints.WALL_H
                } else {
                    var dx = l.sx - hx; var dy = l.sy - hy; val d = max(1.0, hypot(dx, dy)); dx /= d; dy /= d
                    val go = (far - d) * (if (d < far) 0.6 else 0.10); l.sx += dx * go; l.sy += dy * go
                }
            }
            for (i in seated.indices) for (j in i + 1 until seated.size) {
                val p = seated[i]; val q = seated[j]; val room = rad(p) + rad(q) + 6
                val dx = q.sx - p.sx; val dy = midY(q, q.sy) - midY(p, p.sy)
                if (p.c.floor && q.c.floor) {
                    val o = room - abs(dx); if (o <= 0) continue
                    // The one further out makes room.
                    val s = if (dx == 0.0) 1.0 else kotlin.math.sign(dx)
                    if (abs(p.sx - hx) > abs(q.sx - hx)) p.sx -= s * o else q.sx += s * o
                    continue
                }
                val d = hypot(dx, dy); if (d >= room) continue
                val ux = if (d > 0.5) dx / d else 1.0; val uy = if (d > 0.5) dy / d else 0.0; val o = room - d
                val wp = if (p.c.floor) 0.0 else if (q.c.floor) 1.0 else 0.5
                p.sx -= ux * o * wp; q.sx += ux * o * (1 - wp)
                if (!p.c.floor) p.sy -= uy * o * wp; if (!q.c.floor) q.sy += uy * o * (1 - wp)
            }
            for (l in seated) if (!l.c.floor) { val r = rad(l); l.sx = l.sx.coerceIn(a + r, b - r); l.sy = l.sy.coerceIn(r, Varmints.WALL_H - r) }
        }
        val fly = here.filter { it.c.sp.move == Move.SWOOP }
        for ((i, l) in fly.withIndex()) {
            // One that never lands circles beside the party, on the side where there is more room.
            val g = 1.7 * t + i * Critter.TAU / fly.size
            l.sx = a + (if (hx - a > Varmints.WALL_W / 2) 0.30 else 0.70) * Varmints.WALL_W + 290 * kotlin.math.cos(g)
            l.sy = (if (hy > Varmints.WALL_H / 2) 0.34 else 0.62) * Varmints.WALL_H + 170 * kotlin.math.sin(g)
        }
        val order = seated.sortedBy { kotlin.math.atan2(it.sy - hy, it.sx - hx) }
        for (l in here) {
            val c = l.c
            var wx = l.sx - c.x; var wy = l.sy - c.y; val far = hypot(wx, wy); if (far > 1) { wx /= far; wy /= far }
            for (o in live) {
                // On the wall they go round each other, and so do those in the air.
                if (o === l || o.c.gone || l.c.floor || (o.c.air > 0.3) == l.dot) continue
                val room = 1.3 * (rad(l) + rad(o)); val dx = c.x - o.c.x; val dy = c.y - midY(o); val d = max(1.0, hypot(dx, dy))
                if (d >= room) continue
                // Round it, on the side that is nearer to where it is going.
                val k = (room - d) / room * 3 * (if (l.dot) min(1.0, far / 60) else 1.0); val ux = dx / d; val uy = dy / d
                val s = if (-uy * (l.sx - c.x) + ux * (l.sy - c.y) >= 0) 1 else -1
                wx += k * (ux - 1.2 * s * uy); wy += k * (uy + 1.2 * s * ux)
            }
            c.come(l.sx, l.sy, hx, hy, wx, wy, t)
            // One after the other shows what it can do.
            val turn = order.indexOf(l)
            val u = t * 0.42 - turn / max(4.0, order.size.toDouble()); c.asked = if (c.arrived && u - floor(u) < 0.24) 0.9 else 0.0
        }
    }

    /** Those who were called do not run into each other, nor into the one that called. */
    private fun apart() {
        if (callUntil < 0) return
        val host = led()
        for (i in live.indices) for (j in i + 1 until live.size) {
            val p = live[i]; val q = live[j]
            val pc = p.c.mode == Critter.Mode.COME; val qc = q.c.mode == Critter.Mode.COME
            if (!(pc && (qc || q === host) || qc && p === host) || p.c.air > 0.3 || q.c.air > 0.3 || p.c.leap > 0 || q.c.leap > 0) continue
            val room = 0.97 * (rad(p) + rad(q)); val dx = q.c.x - p.c.x; val dy = midY(q) - midY(p)
            val both = p.c.floor && q.c.floor; val d = if (both) abs(dx) else hypot(dx, dy)
            if (d >= room) continue
            val push = min((room - d) * 0.35, 9.0)
            val ux = if (d > 0.5) dx / d else 1.0; val uy = if (both || d <= 0.5) 0.0 else dy / d
            val wp = if (!pc) 0.0 else if (!qc) 1.0 else if (both) 0.5 else if (p.c.floor) 0.0 else if (q.c.floor) 1.0 else 0.5
            p.c.x -= ux * push * wp; q.c.x += ux * push * (1 - wp)
            if (!p.c.floor) p.c.y -= uy * push * wp; if (!q.c.floor) q.c.y += uy * push * (1 - wp)
        }
    }

    /** The mouse at ([mx],[my]): the creature nearest to it comes along. */
    fun follow(mx: Double, my: Double, dt: Double, from: Double, to: Double) {
        val p = led()
        if (p == null) {
            val n = live.filter { !it.c.gone && it.c.x in from..to }.minByOrNull { hypot(it.c.x - mx, it.c.y - my) }
            val ax = mx - (n?.c?.x ?: (from + 1)); steer(if (ax < 0) -0.5 else 0.5, 0.0, dt, from, to, mx, my); return
        }
        val ex = mx.coerceIn(0.0, worldW) - p.c.x; val ey = if (p.c.floor) 0.0 else p.c.y - my
        val d = hypot(ex, ey); val near = 0.55 * p.c.rig.length * metre
        val k = if (d < near) 0.0 else min(1.0, 0.3 + (d - near) / 320)
        p.c.steer(if (d > 0) ex / d * k else 0.0, if (d > 0) ey / d * k else 0.0, dt)
    }

    private var summons = 0L
    private fun summon(from: Double, to: Double, climb: Boolean, edge: Int = 0): Live? {
        val could = allowed.filter { !(climb && it.move == Move.FLOOR) }
        if (could.isEmpty()) return null
        val key = -1 - Math.floorMod(Rnd.hash(seed, ++summons, tick), 1L shl 40)
        val l = add(key, could[(Rnd.unit(seed, tick, summons) * could.size).toInt()]) ?: return null
        val c = l.c; val out = c.rig.reach * metre
        if (c.floor) c.place(if (from <= 0.0) -out else if (to >= worldW) worldW + out else from, 0.0, if (from <= 0.0) 0.0 else if (to >= worldW) Math.PI else 0.0)
        else if (edge % 2 == 1) c.place(from + (to - from) * (0.25 + 0.17 * edge), -out, -Math.PI / 2)
        else c.place((from + to) / 2 + edge * 0.15 * (to - from), Varmints.WALL_H + out, Math.PI / 2)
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
            b.putLong(c.key).put(Varmints.SPECIES.indexOf(c.sp).toByte()).put(c.claim.toByte()).put(((if (c.gone) 1 else 0) or (if (c.mode == Critter.Mode.PILOT) 2 else 0)).toByte())
            b.putFloat(c.x.toFloat()).putFloat(c.y.toFloat()).putFloat(c.h.toFloat()).putFloat(c.v.toFloat())
            b.put((c.air * 100).toInt().toByte()).put((c.leap.coerceIn(0.0, 1.0) * 100).toInt().toByte()).put((c.crouch * 100).toInt().toByte())
            b.put((c.act * 100).toInt().toByte()).put((c.glee * 100).toInt().toByte()).put((l.glow * 100).toInt().toByte())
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
            val key = b.long; val sp = Varmints.SPECIES.getOrNull(b.get().toInt()); val claim = b.get().toInt(); val how = b.get().toInt(); val gone = how and 1 != 0
            val x = b.float.toDouble(); val y = b.float.toDouble(); val h = b.float.toDouble(); val v = b.float.toDouble()
            val air = b.get() / 100.0; val leap = b.get() / 100.0; val crouch = b.get() / 100.0
            val act = b.get() / 100.0; val glee = b.get() / 100.0; val glow = b.get() / 100.0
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
            c.take(x, y, h, v, air, leap, crouch, act, glee, now)
            l.ledThere = how and 2 != 0; l.glow = glow
        }
    }

    /** Creatures that called (chirped, croaked) since the last time, each once. */
    inline fun calls(f: (Live) -> Unit) { for (l in live) if (called(l)) f(l) }
    @PublishedApi internal fun called(l: Live): Boolean { val n = l.c.calls; val r = n != l.heardCalls; l.heardCalls = n; return r }

    companion object {
        const val DT = 1.0 / 30
        /** A wall not heard for this long no longer has the say over its creatures. */
        const val SILENT_S = 1.5
        /** Those who were called stay this long after the last call. */
        const val STAY_S = 6.0
        private const val FLOOR_S = 36.0
        private const val VERSION: Byte = 3
        private const val HEAD = 1 + 1 + 4 + 4 + 4 + 1
        private const val EACH = 8 + 3 + 16 + 6
    }
}
