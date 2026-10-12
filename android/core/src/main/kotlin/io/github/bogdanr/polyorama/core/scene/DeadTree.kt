package io.github.bogdanr.polyorama.core.scene

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * The dead trees of Halloween H1 "Cimitir" (plan cimitir-trees-sound v2, T1), grown from a
 * number so every wall grows the same tree.
 *
 * A tree is a list of short tapered pieces ([Seg]) in tree units: base at (0, 0), y up, the
 * crown inside |x| <= [HALF_W] and y <= [TOP], roots down to [BOTTOM]. What makes it read as
 * organic rather than as sticks: a crooked trunk flaring into the ground, limbs that bend along
 * their length (long low ones droop, young ends reach up), uneven taper and forking (2-3 children,
 * some pruned), a few dead stubs, knots, and roots that grip the hill.
 *
 * Every point carries a bend weight (0 at the base and on the roots .. 1 at the farthest tip,
 * by path length from the base), which the renderer uses to sway the tree in the wind: a joint
 * has the same weight on both sides, so the tree never comes apart.
 */
object DeadTree {
    enum class Type { OAK, SNAG, TWISTED }

    /** One tapered piece: from a to b, radius [ra] to [rb], bend weight [wa] to [wb]; [level] 0 = trunk, -1 = root. */
    data class Seg(
        val ax: Double, val ay: Double, val bx: Double, val by: Double,
        val ra: Double, val rb: Double, val wa: Double, val wb: Double, val level: Int,
    )

    data class Tree(val type: Type, val segs: List<Seg>)

    /** Bounds of every tree, outline included (the renderer's culling and quads rely on them). */
    const val HALF_W = 0.8
    const val TOP = 1.0
    const val BOTTOM = -0.08
    const val MAX_SEGS = 420
    /** Thinnest twig, tree units (~1 px on a 400 px tree). */
    private const val MIN_R = 0.0024

    fun type(variant: Double): Type = Type.values()[(variant * 3).toInt().coerceIn(0, 2)]

    private val cache = HashMap<Long, Tree>()

    /** The tree for [variant] 0..1 (cached: the same variant is the same tree everywhere). */
    fun grow(variant: Double): Tree {
        val key = (variant * (1L shl 40)).toLong()
        synchronized(cache) { cache[key]?.let { return it } }
        val t = Gen(key, type(variant)).run()
        synchronized(cache) { cache[key] = t }
        return t
    }

    /** A branch waiting to grow (breadth first: a full budget prunes the finest twigs evenly). */
    private class Bud(
        val x: Double, val y: Double, val ang: Double, val len: Double, val r: Double,
        val level: Int, val pl: Double, val maxLevel: Int, val stub: Boolean = false,
    )

    /** A raw piece before normalising: path lengths instead of weights. */
    private class Raw(
        var ax: Double, var ay: Double, var bx: Double, var by: Double,
        var ra: Double, var rb: Double, val pa: Double, val pb: Double, val level: Int,
    )

    private class Gen(val seed: Long, val type: Type) {
        private var n = 0L
        private fun u() = Rnd.unit(seed, 0x7EE, n++)
        /** Uniform in [-1, 1). */
        private fun s() = 2 * u() - 1
        private fun lerp(a: Double, b: Double, f: Double) = a + (b - a) * f

        private val raw = ArrayList<Raw>()
        private val buds = ArrayDeque<Bud>()

        /** A point along a limb: position, direction, path length, radius. */
        private class Pt(val x: Double, val y: Double, val ang: Double, val pl: Double, val r: Double)

        /**
         * One limb of [parts] pieces from ([x], [y]) at angle [ang0] (radians from vertical,
         * + = right), [len] long, tapering from [r0] to [r1]. [droop] > 0 bends it away from
         * vertical along its length (a heavy limb sagging), < 0 towards vertical (reaching up);
         * [wander] crooks every piece. Returns the points (first = start).
         */
        private fun limb(
            x: Double, y: Double, ang0: Double, len: Double, r0: Double, r1: Double, pl0: Double,
            level: Int, parts: Int, droop: Double, wander: Double,
        ): List<Pt> {
            val pts = ArrayList<Pt>(parts + 1)
            var px = x; var py = y; var ang = ang0; var pl = pl0
            pts += Pt(px, py, ang, pl, r0)
            val l = len / parts
            for (i in 0 until parts) {
                ang += wander * s()
                ang += if (droop >= 0) droop * sign(ang + 1e-9) / parts * (0.5 + abs(sin(ang))) else droop * ang / parts * 2
                ang = ang.coerceIn(-2.3, 2.3)
                val nx = px + l * sin(ang)
                val ny = py + l * cos(ang)
                val ra = lerp(r0, r1, i.toDouble() / parts)
                val rb = lerp(r0, r1, (i + 1.0) / parts)
                raw += Raw(px, py, nx, ny, ra, rb, pl, pl + l, level)
                px = nx; py = ny; pl += l
                pts += Pt(px, py, ang, pl, rb)
            }
            return pts
        }

        private fun full() = raw.size >= MAX_SEGS - 4

        /** A knot or burl: a short fat piece along the limb at [p]. */
        private fun knot(p: Pt, level: Int) {
            val l = p.r * 0.9
            raw += Raw(p.x - 0.5 * l * sin(p.ang), p.y - 0.5 * l * cos(p.ang), p.x + 0.5 * l * sin(p.ang), p.y + 0.5 * l * cos(p.ang),
                p.r * 1.32, p.r * 1.28, p.pl, p.pl, level)
        }

        /** Grows one branch and queues its children. */
        private fun grow(b: Bud) {
            if (full()) return
            val parts = when {
                b.stub -> 1
                b.level <= 1 -> 4
                b.level <= 3 -> 3
                else -> 2
            }
            val taper = if (b.stub) 0.82 else 0.64 + 0.12 * u()
            val tipR = max(MIN_R, b.r * taper).coerceAtMost(b.r)
            // Heavy low limbs sag (oaks most), young ends turn up to the light.
            val droop = when {
                b.stub -> 0.0
                b.level <= 2 && abs(b.ang) > 0.35 -> (if (type == Type.OAK) 0.22 else 0.14) * (0.6 + 0.8 * u())
                b.level >= 3 -> -0.18 * u()
                else -> 0.0
            }
            val wander = if (b.level <= 1) 0.16 else 0.22
            val pts = limb(b.x, b.y, b.ang, b.len, b.r, tipR, b.pl, b.level, parts, droop, wander)
            if (b.stub) return
            val end = pts.last()
            // A side shoot from the middle of thicker limbs (not every one: an uneven crown).
            if (b.level in 1 until b.maxLevel && pts.size > 2 && u() < 0.45) {
                val m = pts[1 + (u() * (pts.size - 2)).toInt()]
                val side = if (u() < 0.5) -1.0 else 1.0
                buds += Bud(m.x, m.y, m.ang + side * (0.6 + 0.5 * u()), b.len * (0.35 + 0.25 * u()), m.r * 0.55,
                    b.level + 1, m.pl, b.maxLevel, stub = b.level <= 2 && u() < 0.3)
            }
            if (b.level <= 1 && u() < 0.35) knot(pts[1 + (u() * (pts.size - 2)).toInt().coerceAtLeast(0)], b.level)
            if (b.level >= b.maxLevel || tipR <= MIN_R * 1.2) {
                // A last crooked twig, hair thin.
                if (!full()) limb(end.x, end.y, end.ang + 0.5 * s(), b.len * 0.45, tipR, min(MIN_R, tipR), end.pl, b.level + 1, 1, 0.0, 0.3)
                return
            }
            // Fork: a leader keeps roughly the direction and the thickness, one or two others
            // split off 20-45 degrees and thinner. Past level 2 some forks are pruned (ragged).
            val side = if (u() < 0.5) -1.0 else 1.0
            val nKids = if (u() < 0.28) 3 else 2
            buds += Bud(end.x, end.y, end.ang + 0.28 * s(), b.len * (0.70 + 0.12 * u()), tipR,
                b.level + 1, end.pl, b.maxLevel)
            for (k in 1 until nKids) {
                if (b.level >= 2 && u() < 0.22) continue
                val sd = if (k == 1) side else -side
                val a = end.ang + sd * (0.35 + 0.45 * u())
                val stub = b.level in 1..2 && u() < 0.12
                buds += Bud(end.x, end.y, a, b.len * (if (stub) 0.22 else 0.55 + 0.2 * u()), tipR * (0.6 + 0.15 * u()),
                    b.level + 1, end.pl, b.maxLevel, stub)
            }
        }

        /** Roots: thick near the trunk, bending down into the ground on both sides. */
        private fun roots(r0: Double) {
            val n = 3 + (u() * 3).toInt()
            for (i in 0 until n) {
                val sd = if (i % 2 == 0) -1.0 else 1.0
                val a = sd * (1.55 + 0.35 * u())
                val len = 0.09 + 0.09 * u()
                limb(0.0, 0.03 + 0.02 * u(), a, len, r0 * (0.75 + 0.2 * u()), r0 * 0.12, 0.0, -1, 3, 0.35, 0.18)
                // Every root ends in the ground.
                val last = raw.last()
                last.by = min(last.by, -0.012 - 0.02 * u())
            }
        }

        /** The trunk: crooked, flared at the base, with knots. Returns its points. */
        private fun trunk(len: Double, r0: Double, lean: Double, wander: Double, tipK: Double, parts: Int): List<Pt> {
            // Flare: the bottom widens into the roots.
            raw += Raw(0.0, 0.0, 0.0, 0.07, r0 * 1.75, r0, 0.0, 0.07, 0)
            val pts = limb(0.0, 0.07, lean, len - 0.07, r0, r0 * tipK, 0.07, 0, parts, 0.0, wander)
            val nk = 1 + (u() * 2).toInt()
            repeat(nk) { knot(pts[1 + (u() * (pts.size - 2)).toInt()], 0) }
            return pts
        }

        fun run(): Tree {
            val lean = 0.14 * s()
            when (type) {
                Type.OAK -> {
                    // Broad and gnarled: a short thick trunk splitting into 3 big limbs.
                    val r0 = 0.058
                    val t = trunk(0.40, r0, lean, 0.13, 0.66, 4)
                    val e = t.last()
                    val spread = listOf(-0.75 - 0.25 * u(), 0.15 * s(), 0.6 + 0.3 * u())
                    for (a in spread) buds += Bud(e.x, e.y, e.ang * 0.5 + a, 0.34 + 0.08 * u(), e.r * (0.72 + 0.1 * u()), 1, e.pl, 5)
                    // A low limb from the trunk.
                    val m = t[2]
                    buds += Bud(m.x, m.y, (if (u() < 0.5) -1 else 1) * (1.0 + 0.3 * u()), 0.30, m.r * 0.55, 2, m.pl, 5)
                    roots(r0)
                }
                Type.SNAG -> {
                    // Tall, leaning, the crown broken off: a few short limbs and stubs on a bare pole.
                    val r0 = 0.040
                    val t = trunk(0.88, r0, lean * 1.4 + 0.06 * sign(lean), 0.07, 0.5, 6)
                    val e = t.last()
                    // Splinters at the break.
                    for (k in 0 until 2) limb(e.x, e.y, e.ang + 0.5 * s(), 0.04 + 0.03 * u(), e.r * 0.8, e.r * 0.2, e.pl, 1, 1, 0.0, 0.0)
                    var side = if (u() < 0.5) -1.0 else 1.0
                    for (i in 2 until t.size - 1) {
                        val p = t[i]
                        side = -side
                        val stub = u() < 0.3
                        buds += Bud(p.x, p.y, p.ang + side * (0.6 + 0.6 * u()), if (stub) 0.05 + 0.03 * u() else 0.24 + 0.16 * u(),
                            p.r * (0.5 + 0.15 * u()), 1, p.pl, 4, stub)
                    }
                    roots(r0)
                }
                Type.TWISTED -> {
                    // Low and twisted, one long limb reaching out sideways, a small crown.
                    val r0 = 0.064
                    val t = trunk(0.32, r0, lean, 0.26, 0.72, 4)
                    val e = t.last()
                    val sd = if (u() < 0.5) -1.0 else 1.0
                    buds += Bud(e.x, e.y, sd * (1.05 + 0.2 * u()), 0.62, e.r * 0.78, 1, e.pl, 5)
                    buds += Bud(e.x, e.y, -sd * (0.15 + 0.3 * u()), 0.30, e.r * 0.7, 1, e.pl, 4)
                    buds += Bud(e.x, e.y, -sd * (0.75 + 0.3 * u()), 0.22, e.r * 0.5, 2, e.pl, 4)
                    roots(r0)
                }
            }
            while (buds.isNotEmpty() && !full()) grow(buds.removeFirst())
            return normalise()
        }

        /** Fits the tree in the bounds and turns path lengths into bend weights. */
        private fun normalise(): Tree {
            var maxX = 1e-9; var maxY = 1e-9; var maxPl = 1e-9
            for (r in raw) {
                maxX = max(maxX, max(abs(r.ax) + r.ra, abs(r.bx) + r.rb))
                maxY = max(maxY, max(r.ay + r.ra, r.by + r.rb))
                maxPl = max(maxPl, max(r.pa, r.pb))
            }
            val k = min(TOP / maxY, HALF_W / maxX)
            val segs = raw.map { r ->
                fun w(p: Double) = if (r.level < 0) 0.0 else (p / maxPl).coerceIn(0.0, 1.0).pow(1.5)
                Seg(r.ax * k, max(r.ay * k, BOTTOM + r.ra * k), r.bx * k, max(r.by * k, BOTTOM + r.rb * k),
                    r.ra * k, r.rb * k, w(r.pa), w(r.pb), r.level)
            }
            return Tree(type, segs)
        }
    }
}
