package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.Prowl
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * Those who come to the children (owner 2026-12-23: "aduci niște îmbunătățiri semnificative"). Everyone of a world's
 * cast goes by at one distance, small, along its own lane, and nothing ever came near the box. A guest starts far off as
 * a dark shape, comes on until it is as big as the wall, stops, does what it came for, and goes off into the distance.
 *
 * It comes as things do in perspective: its distance shrinks evenly, so it grows slowly at first and then fast, its feet
 * go down the picture as it grows, and behind the trees it is behind them, before them once it has passed them.
 * All of it is f(seconds since the arrival), the same on every wall.
 */
/** What a visitor is heard as ([io.github.bogdanr.polyorama.core.timemachine.TimeMachineSynth]). */
enum class Cry { NONE, MAMMOTH, SAUROPOD, TRICERATOPS, AUROCHS, KNIGHTS, CAB, DONKEYS, DOG, ROBOT, DRAGON, BARGE, PLANE }

/** Somebody who comes up to the room and goes again: when, where, and what is told and heard of it. */
interface Visitor {
    /** The first time: seconds after the arrival; then every [every] seconds; there for [lenS]. */
    val at: Double
    val every: Double
    val lenS: Double
    val cry: Cry
    /** The facts told of it ([io.github.bogdanr.polyorama.core.timemachine.TimeMachineFacts.Fact.of]), one a visit, [tellS] seconds into it: while it is still far off, so that no words stand before it. */
    val about: String
    val tellS: Double
    fun dir(seed: Long, k: Long): Double
    fun place(seed: Long, k: Long): Double
    /** Where it is [u] seconds into a visit: heights along the room from where it stops, along its way. */
    fun along(u: Double): Double
    /** How near: 1 = at its closest. */
    fun near(u: Double): Double
    /** Strides taken (or beats of its wings, strokes of its oars) by [u]. */
    fun strides(u: Double): Double
    /** The seconds into a visit when it does what it came for. */
    val standAt: Double

    /** Which visit it is at [a] seconds after the arrival and how far into it; null = nobody is there. */
    fun round(a: Double): Pair<Long, Double>? {
        if (a < at) return null
        val k = floor((a - at) / every).toLong()
        val u = a - at - k * every
        return if (u < lenS) k to u else null
    }
}

class Guest(
    /** Who comes; the first leads, the others keep their place by it. */
    val party: List<Member>,
    /** The first time: seconds after the arrival; then every [every] seconds. */
    override val at: Double, override val every: Double,
    /** Strides a second of the one that leads. */
    val strides: Double,
    /** How many times farther than at its closest it is when it is first seen, and the height its feet are at there and close by. */
    val far: Double, val farY: Double, val nearY: Double = 0.015,
    /** Seconds it takes to come, then it walks by the room, stands, walks on by it, and goes. */
    val come: Double = 20.0, val along: Double = 4.0, val hold: Double = 11.0, val on: Double = 12.0, val go: Double = 16.0,
    /** The air it comes out of. */
    val haze: Int,
    /** What it does while it stands: seconds since it stopped → its mood (0..1). */
    val act: (Double) -> Double,
    /** Which way it goes: -1 = to the left, 0 = now one way, now the other. */
    val way: Int = 0,
    /** Its feet are in front of the trees from here down (heights). */
    val before: Double = 0.095,
    /** Where it stops, along its way from the middle of the picture ahead (heights): its head is to be there, not its hips. */
    val aside: Double = 0.0,
    override val cry: Cry = Cry.NONE, override val about: String = "", override val tellS: Double = 5.0,
) : Visitor {
    /** One of them: [gap] = how far behind the one that leads (in heights, as if at its closest); [late] = how long after it does what they do. */
    class Member(val puppet: Puppet, val size: Double, val gap: Double = 0.0, val color: Int = -1, val late: Double = 0.0) {
        val role = Role(puppet, Lane.NEAR, size, 0.0, color = color)
    }

    override val lenS = come + along + hold + on + go
    private val ramp = (0.9 / strides).coerceIn(0.9, 3.5)
    /** When it comes to a stand, and when it leaves again. */
    val standS = come + along
    val leaveS = standS + hold

    /** How far off it is at [u] (1 = at its closest). */
    private fun away(u: Double): Double {
        // at one speed, and slower only as it draws near
        fun p(x: Double): Double { val a = 0.6; val k = 2 / (1 + a); return if (x <= 0) 0.0 else if (x >= 1) 1.0 else if (x < a) k * x else k * (a + (x - a) - (x - a) * (x - a) / (2 * (1 - a))) }
        return 1 + (far - 1) * (1 - p(u / come) + (1 - p((lenS - u) / go)))
    }
    /** 1 = at its closest, 1 / [far] at its farthest. */
    fun size(u: Double): Double = 1 / away(u)

    /**
     * The way the first one goes, worked out once every [DT] seconds: the ground it has covered (heights, as if it were at
     * its closest all along), and where along the room and how big that is. The others go the same way over the same
     * ground, each its own distance behind: they come out of the distance after it and go back into it after it, and
     * nobody has to run to keep up.
     */
    private class Way(val ground: DoubleArray, val x: DoubleArray, val size: DoubleArray)
    private fun halt(u: Double) = Halt.once(u, strides, standS * strides - 0.5 * ramp * strides, hold - 0.5 * ramp, ramp)
    private val track: Way by lazy {
        val n = (lenS / DT).toInt() + 2
        val lead = party[0]; val step = lead.puppet.stride * lead.size / lead.puppet.height
        val q = DoubleArray(n); val x = DoubleArray(n); val z = DoubleArray(n) { size(it * DT) }
        var w = halt(0.0).walked
        for (i in 1 until n) { val v = halt(i * DT).walked; q[i] = q[i - 1] + (v - w) * step; x[i] = x[i - 1] + (v - w) * step * size((i - 0.5) * DT); w = v }
        val at = x[(standS / DT).toInt()]
        for (i in 0 until n) x[i] -= at
        Way(q, x, z)
    }
    /** The ground covered when it has come to a stand. */
    private val stood: Double by lazy { read(track.ground, standS + 0.5 * hold) }
    /** Where on its way somebody is who has covered [q] of ground: along the room, and its size. */
    private fun where(q: Double): Pair<Double, Double> {
        val g = track.ground
        if (q <= 0) return track.x[0] + q * track.size[0] to track.size[0]
        var lo = 0; var hi = g.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (g[m] <= q) lo = m else hi = m }
        val k = if (g[hi] > g[lo]) ((q - g[lo]) / (g[hi] - g[lo])).coerceIn(0.0, 1.0) else 0.0
        return track.x[lo] + (track.x[hi] - track.x[lo]) * k to track.size[lo] + (track.size[hi] - track.size[lo]) * k
    }
    /** The stride [m] is in when it has covered [q]: where it stands its feet are under it ([Puppet.rest]). */
    private fun phase(m: Member, q: Double): Double = if (m.puppet.stride <= 0) 0.0 else m.puppet.rest + (q - stood) / (m.puppet.stride * m.size / m.puppet.height)
    private fun read(a: DoubleArray, u: Double): Double { val i = (u / DT).toInt().coerceIn(0, a.size - 2); return a[i] + (a[i + 1] - a[i]) * (u / DT - i) }

    override fun along(u: Double) = aside + read(track.x, u)
    override fun near(u: Double) = size(u)
    override fun strides(u: Double) = phase(party[0], read(track.ground, u))
    override val standAt get() = standS
    /** Which way it goes the [k]-th time, and where round the room it stops (of the way round, from ahead): first right ahead. */
    override fun dir(seed: Long, k: Long): Double = if (way != 0) way.toDouble() else if (Rnd.unit(seed, 980L, k) < 0.5) -1.0 else 1.0
    override fun place(seed: Long, k: Long): Double = if (k == 0L) 0.0 else Rnd.unit(seed, 981L, k)

    internal fun actors(out: MutableList<Actor>, seed: Long, a: Double, s: Slice, ahead: Double) {
        val (k, u) = round(a) ?: return
        val dir = dir(seed, k)
        val stop = ahead + place(seed, k) * s.totalH + dir * aside
        val q = read(track.ground, u)
        val alpha = Ease.smooth(0.0, 3.5, u) * (1 - Ease.smooth(lenS - 3.5, lenS, u))
        for ((i, m) in party.withIndex()) {
            val how = halt(u); val since = u - standS - m.late
            val mood = max(how.look * 0.55, if (since > 0 && u < leaveS + m.late) act(since) else 0.0)
            val (along, g) = where(q - m.gap)
            val near = (g - 1 / far) / (1 - 1 / far)
            // out of the dark: a shape first, its colours only once it is near
            val air = 0.12 + 0.70 * (1 - Ease.smooth(0.05, 0.75, near))
            val x = Stage.wrap(stop + dir * along, s.totalH)
            Stage.passing(out, m.role, x, nearY + (farY - nearY) * (1 - g) / (1 - 1 / far), phase(m, q - m.gap), u + 7.0 * i + 100 * k, mood, alpha, how, g, dir, air, haze, before)
        }
    }

    companion object { private const val DT = 0.025 }
}

/** A guest that flies: its way through the sky is a curve of its own, given at [u] seconds into the visit. */
class Flyer(
    val puppet: Puppet, val size: Double, override val at: Double, override val every: Double, override val lenS: Double, val color: Int = -1, val haze: Int,
    /** At [u] seconds: how far along the room from the place it is about, how high (heights both), and its size (1 = [size]). */
    val path: (u: Double) -> Triple<Double, Double, Double>,
    /** Its wings' beat at [u] (cycles), and its mood. */
    val beat: (u: Double) -> Double, val act: (u: Double) -> Double = { 0.0 },
    /** Of its way up and down, how much it leans into it. */
    val lean: Double = 1.0, val way: Int = 0,
    /** Where in the picture it keeps to; null = behind the trees far off, before them once it is big. */
    val lane: Lane? = null, val clear: Double = 0.0,
    override val cry: Cry = Cry.NONE, override val about: String = "", override val tellS: Double = 5.0, override val standAt: Double = 0.0,
) : Visitor {
    val role = Role(puppet, Lane.SKY, size, 0.0, color = color)
    override fun along(u: Double) = path(u).first
    override fun near(u: Double) = path(u).third
    override fun strides(u: Double) = beat(u)
    override fun dir(seed: Long, k: Long): Double = if (way != 0) way.toDouble() else if (Rnd.unit(seed, 982L, k) < 0.5) -1.0 else 1.0
    override fun place(seed: Long, k: Long): Double = if (k == 0L) 0.0 else Rnd.unit(seed, 983L, k)
    internal fun actors(out: MutableList<Actor>, seed: Long, a: Double, s: Slice, ahead: Double) {
        val (k, u) = round(a) ?: return
        val dir = dir(seed, k)
        val (x, y, g) = path(u); val (x1, y1, _) = path(u + 0.04)
        val alpha = Ease.smooth(0.0, 2.5, u) * (1 - Ease.smooth(lenS - 2.5, lenS, u))
        // nose along the way it goes; right round, if it loops
        val tilt = lean * atan2(y1 - y, x1 - x)
        val air = clear + (0.65 - clear) * (1 - Ease.smooth(0.2, 0.7, g))
        out += Actor(role, Stage.wrap(ahead + place(seed, k) * s.totalH + dir * x, s.totalH), y, beat(u), u, act(u), alpha,
            size = size * g, dir = dir, air = air, haze = haze, lane = lane ?: if (g > 0.45) Lane.NEAR else Lane.SKY, depth = 0.12 + 0.6 * g, tilt = tilt)
    }
}

/**
 * The prowler seen ([Prowl]: until 2026-12-23 it was only heard): each foot comes down at the very moment its step
 * sounds, where it sounds. A shape between the trees at the side; then a wall high behind the box, breathing;
 * somebody spoke: it turns up its head and growls; the light: it runs.
 */
object Prowler {
    const val SIZE = 0.80
    private const val DT = 0.025
    /** Its size (1 = [SIZE]) when it is [near] (0..1). */
    fun scale(near: Double) = 0.20 + 0.80 * near.coerceIn(0.0, 1.0)
    /** Heights along the room of one step when it is [near]. */
    fun step(near: Double) = Tyrant.stride / 2 * SIZE * scale(near) / Tyrant.height

    val role = Role(Tyrant, Lane.NEAR, SIZE, 0.0, color = 0xFFE4EAFF.toInt())

    private class Way(val key: List<Any?>, val x: DoubleArray, val phase: DoubleArray, val near: DoubleArray, val standS: Double)
    @Volatile private var last: Way? = null

    /** Its strides at [t]: whole and half ones are feet coming down, each when its step sounds. */
    private fun keys(p: Prowl): Pair<List<DoubleArray>, Double> {
        val come = p.steps.filter { it.atS < p.leaveS - 0.2 && it.atS >= Prowl.ROUND_S - 0.5 }
        val go = p.steps.filter { it.atS >= p.leaveS - 0.2 }
        val l = ArrayList<DoubleArray>()
        var ph = 0.0
        // it is on its way before the first step that is seen
        val first = come.firstOrNull()?.atS ?: go.first().atS
        l += doubleArrayOf(first - 2 * Prowl.ROUND_GAP, -1.0)
        for (s in come) { l += doubleArrayOf(s.atS, ph); ph += 0.5 }
        val stand = (come.lastOrNull()?.atS ?: first) + 1.9
        val lift = max(stand + 0.05, go.first().atS - 1.1)
        if (come.isNotEmpty() && lift > stand + 0.2) { l += doubleArrayOf(stand, ph - 0.5 + Tyrant.rest); l += doubleArrayOf(lift, ph - 0.5 + Tyrant.rest) }
        for (s in go) { l += doubleArrayOf(s.atS, ph); ph += 0.5 }
        l += doubleArrayOf(go.last().atS + 6 * Prowl.LEAVE_GAP, ph - 0.5 + 3.0)
        return l to stand
    }

    private fun way(p: Prowl): Way {
        val key = listOf(p.side, p.leaveS, p.endS, p.steps.size, p.steps[2].atS)
        last?.let { if (it.key == key) return it }
        val (k, stand) = keys(p)
        val n = (p.endS / DT).toInt() + 2
        val ph = DoubleArray(n); val x = DoubleArray(n); val near = DoubleArray(n)
        // through every key, never back: each piece leaves and arrives at the mean pace of those beside it (monotone cubic)
        val slope = DoubleArray(k.size - 1) { (k[it + 1][1] - k[it][1]) / (k[it + 1][0] - k[it][0]) }
        val tan = DoubleArray(k.size) { i -> if (i == 0) slope[0] else if (i == k.size - 1) slope.last() else if (slope[i - 1] <= 0 || slope[i] <= 0) 0.0 else 2 * slope[i - 1] * slope[i] / (slope[i - 1] + slope[i]) }
        fun phase(t: Double): Double {
            if (t <= k[0][0]) return k[0][1] + (t - k[0][0]) * slope[0]
            var i = k.indexOfLast { it[0] <= t }; if (i >= k.size - 1) i = k.size - 2
            val h = k[i + 1][0] - k[i][0]; val u = ((t - k[i][0]) / h).coerceIn(0.0, 1.0)
            val a = u * u * (3 - 2 * u)
            return k[i][1] * (1 - a) + k[i + 1][1] * a + h * (tan[i] * u * (1 - u) * (1 - u) - tan[i + 1] * u * u * (1 - u))
        }
        for (i in 0 until n) { ph[i] = phase(i * DT); near[i] = p.near(i * DT) }
        // how near it is follows its steps smoothly
        val soft = DoubleArray(n) { i -> var s = 0.0; var m = 0; for (j in maxOf(0, i - 40)..minOf(n - 1, i + 40)) { s += near[j]; m++ }; s / m }
        for (i in 1 until n) x[i] = x[i - 1] + (ph[i] - ph[i - 1]) * 2 * step((soft[i] + soft[i - 1]) / 2)
        val at = x[(stand / DT).toInt().coerceIn(0, n - 1)]
        for (i in 0 until n) x[i] -= at
        return Way(key, x, ph, soft, stand).also { last = it }
    }
    private fun read(a: DoubleArray, t: Double): Double { val i = (t / DT).toInt().coerceIn(0, a.size - 2); return a[i] + (a[i + 1] - a[i]) * (t / DT - i).coerceIn(0.0, 1.0) }

    /** Where it stands, seen from the box (degrees), when it was already near; it was chased off before that: where its steps were. */
    internal fun actors(out: MutableList<Actor>, p: Prowl, t: Double, s: Slice, ahead: Double) {
        if (t < Prowl.ROUND_S - 2.5 || t > p.endS || p.chasedS != null && p.chasedS < Prowl.ROUND_S) return
        val w = way(p)
        val near = read(w.near, t); val g = scale(near)
        val behind = ahead + p.side * s.totalH * abs(p.az(minOf(w.standS, p.leaveS - 0.02))) / 360
        // its head over the box, not its hips
        val x = Stage.wrap(behind + p.side * (read(w.x, t) - 0.45 * g), s.totalH)
        val alpha = Ease.smooth(Prowl.ROUND_S - 2.2, Prowl.ROUND_S + 1.5, t) * (1 - Ease.smooth(p.endS - 7.0, p.endS - 3.0, t))
        val stood = Ease.smooth(w.standS - 1.2, w.standS, t) * (1 - Ease.smooth(p.leaveS - 1.1, p.leaveS - 0.5, t))
        val how = Halt(0.0, stood, 0.0, if (stood > 0) (t - w.standS).coerceAtLeast(0.0) else -1.0, 0.0, 0.0)
        // it draws breath and growls with its mouth open; else it only listens
        val mood = p.growlS?.let { Ease.pulse(t, it - 0.9, it + 0.7, it + 2.9, it + 4.4) } ?: 0.0
        val lit = p.light(t)
        Stage.passing(out, role, x, 0.228 + (0.0 - 0.228) * (g - 0.2) / 0.8, read(w.phase, t), t, mood, alpha, how, g, p.side.toDouble(),
            ((0.34 + 0.52 * (1 - Ease.smooth(0.25, 0.95, near))) * (1 - 0.85 * lit)), 0xFF060A16.toInt(), 0.10)
    }
}
