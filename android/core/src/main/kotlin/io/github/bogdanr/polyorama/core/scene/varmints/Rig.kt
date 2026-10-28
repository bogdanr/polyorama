package io.github.bogdanr.polyorama.core.scene.varmints

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The rigs: one locomotion engine per [Plan], all pure functions of (species, distance
 * travelled, time). Distance, not time, drives the gait, so feet stay **planted** while the body
 * moves — the single most important realism cue for a crawler, and the reason a white silhouette
 * reads as an animal instead of a blob.
 *
 * Views: [Habitat.WALL] and [Habitat.AIR] creatures are seen from above (dorsal: legs splay
 * sideways, a "lifted" leg foreshortens); [Habitat.FLOOR] walkers are seen in profile, standing
 * on y = 0 (the skirting line).
 *
 * Every leg is two capsules with an explicit knee. The knee is what makes a limb read as a limb:
 * a straight stick from hip to foot looks like a scratch, a kinked one looks like a leg.
 *
 * Single-threaded by design (GL thread or the host sheet): the gait result is written into a
 * scratch array instead of allocating per leg per frame.
 */
object Rig {
    private const val TAU = 2.0 * PI
    private val SIDES = intArrayOf(-1, 1)

    /** Scratch: foot offset along the stride (0) and lift 0..1 (1). */
    private val st = DoubleArray(2)

    /**
     * Writes the creature's pose for [dist] units travelled at [t] seconds into [out].
     *
     * [thread] is the length of silk paid out above the creature (creature units, 0 = none); it
     * only matters for a spider hanging from the top edge, which is the one creature whose
     * support is part of its silhouette.
     */
    fun pose(sp: Species, dist: Double, t: Double, out: PoseBuf, thread: Double = 0.0) {
        out.clear()
        when (sp.plan) {
            Plan.HEXAPOD -> hexapod(sp, dist, t, out)
            Plan.OCTOPOD -> octopod(sp, dist, t, out, thread)
            Plan.MYRIAPOD -> myriapod(sp, dist, t, out)
            Plan.QUAD -> quad(sp, dist, t, out)
            Plan.BIRD -> bird(sp, dist, t, out)
            Plan.BAT -> bat(sp, dist, t, out)
            Plan.MOTH -> moth(sp, dist, t, out)
            Plan.FLY -> fly(sp, dist, t, out)
            Plan.SLIDER -> slider(sp, dist, t, out)
        }
    }

    // --- shared maths ---------------------------------------------------------

    /**
     * One leg's gait cycle into [st]: [st][0] = foot offset **in creature units** along the
     * stride (backward while planted), [st][1] = lift (0..1). [stance] = fraction of the cycle
     * the foot is down; [amp] = half the distance the body covers while the foot is down, so a
     * planted foot stays put in world space (no sliding).
     */
    private fun stepAt(cycle: Double, stance: Double, amp: Double) {
        val c = cycle - floor(cycle)
        if (c < stance) {
            st[0] = (1.0 - 2.0 * (c / stance)) * amp
            st[1] = 0.0
        } else {
            val u = (c - stance) / (1.0 - stance)
            st[0] = (-1.0 + 2.0 * u) * amp
            st[1] = sin(PI * u)
        }
    }

    /** Test hook: the gait's foot offset (creature units) and lift at [cycle]. */
    fun gait(cycle: Double, stance: Double, amp: Double): DoubleArray {
        stepAt(cycle, stance, amp)
        return doubleArrayOf(st[0], st[1])
    }

    private fun strideOf(sp: Species): Double = if (sp.stride > 1e-3) sp.stride else 0.4

    /**
     * A two-segment limb with a knee [knee] of the way from the hip to the foot, pushed sideways
     * by [bendX]/[bendY] so the femur and the tibia are not collinear.
     */
    private fun limb(
        o: PoseBuf,
        hx: Double, hy: Double, fx: Double, fy: Double,
        knee: Double, bendX: Double, bendY: Double,
        r0: Double, r1: Double, r2: Double,
    ) {
        val kx = hx + (fx - hx) * knee + bendX
        val ky = hy + (fy - hy) * knee + bendY
        o.cap(hx, hy, kx, ky, r0, r1)
        o.cap(kx, ky, fx, fy, r1, r2)
    }

    /** An ellipse spanning ([bx],[by]) to ([tx],[ty]) with half width [w]: a wing. */
    private fun wingEll(o: PoseBuf, bx: Double, by: Double, tx: Double, ty: Double, w: Double) {
        val dx = tx - bx
        val dy = ty - by
        val len = hypot(dx, dy)
        if (len < 1e-6) return
        o.ell(bx + dx * 0.5, by + dy * 0.5, len * 0.5, w, atan2(dy, dx))
    }

    // --- body plans -----------------------------------------------------------

    /** Knee and foot offsets along x for the three leg pairs, front to back. */
    private val HEX_KNEE = doubleArrayOf(0.13, -0.10, 0.02)
    private val HEX_FOOT = doubleArrayOf(0.07, 0.04, -0.19)

    /** Cockroach, beetle, ant, ladybug: dorsal, three legs a side, alternating tripod. */
    private fun hexapod(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val cycle = dist / strideOf(sp)
        val bob = 0.010 * sin(TAU * 2 * cycle)
        // abdomen, pronotum (the shield behind the head) and head
        o.ell(-0.20, bob, sp.wid * 0.98, sp.hgt * 1.05)
        o.ell(0.14, bob, sp.wid * 0.66, sp.hgt * 0.92)
        o.ell(sp.neck, bob + 0.01, sp.head, sp.head * 0.90)
        // antennae: two segments, so they bend like a real one; the two sides sweep out of step
        for (side in SIDES) {
            val s = side.toDouble()
            val sw = Secondary.sweep(t, 1.7, 0.06, if (side > 0) 0.0 else 0.9)
            val ax = sp.neck + sp.head * 0.60
            val ay = bob + s * sp.head * 0.30
            val mx = ax + sp.antenna * 0.55
            val my = ay + s * (sp.antenna * 0.22 + sw * 0.3)
            val ex = ax + sp.antenna
            val ey = ay + s * (sp.antenna * 0.42 + sw)
            o.cap(ax, ay, mx, my, 0.014, 0.010)
            o.cap(mx, my, ex, ey, 0.010, 0.005)
        }
        // legs: three pairs, alternating tripod, each with a knee
        for (side in SIDES) {
            val s = side.toDouble()
            for (i in 0 until 3) {
                val hipX = 0.24 - i * 0.20
                val hipY = bob + s * sp.hgt * 0.45
                val off = if ((i + (if (side > 0) 1 else 0)) % 2 == 0) 0.0 else 0.5
                stepAt(cycle + off, 0.6, strideOf(sp) * 0.30)
                val footX = hipX + HEX_FOOT[i] + st[0]
                val footY = s * (sp.spread - sp.lift * 0.35 * st[1])
                limb(o, hipX, hipY, footX, footY, 0.55,
                    HEX_KNEE[i] - HEX_FOOT[i] * 0.55, 0.0, 0.026, 0.019, 0.008)
            }
        }
        // detail: the wing-case seam down the back and the eye
        o.darkCap(-0.44, bob, 0.02, bob, 0.006, 0.006)
        o.darkEll(sp.neck + sp.head * 0.35, bob + 0.035, 0.016, 0.016)
        // ladybug spots: one centre spot and a ring around it, spread over the dome
        if (sp.spots > 0) {
            o.darkEll(-0.20, bob, 0.026, 0.026)
            for (k in 0 until sp.spots) {
                val a = k * TAU / sp.spots + 0.4
                o.darkEll(-0.20 + cos(a) * sp.wid * 0.60, bob + sin(a) * sp.hgt * 0.62,
                    0.024, 0.024)
            }
        }
    }

    /** Knee and foot offsets along x for the four leg pairs, front to back. */
    private val OCT_KNEE_DX = doubleArrayOf(0.16, 0.07, -0.07, -0.16)
    private val OCT_FOOT_DX = doubleArrayOf(0.26, 0.11, -0.11, -0.26)
    /** How far out the knee sits, as a fraction of the foot's reach: the leg arches. */
    private val OCT_KNEE_Y = doubleArrayOf(0.88, 0.82, 0.82, 0.88)

    /** House spider, wolf spider: dorsal, one peanut body, four legs a side, alternating tetrapod. */
    private fun octopod(sp: Species, dist: Double, t: Double, o: PoseBuf, thread: Double = 0.0) {
        val cycle = dist / strideOf(sp)
        val bob = 0.008 * sin(TAU * 2 * cycle)
        // abdomen and cephalothorax overlap: one body with a waist, not two eggs
        o.ell(-0.18, bob, sp.wid * 1.05, sp.hgt * 1.10)
        o.ell(0.10, bob, sp.wid * 0.70, sp.hgt * 0.90)
        for (side in SIDES) {
            val s = side.toDouble()
            for (i in 0 until 4) {
                val hipX = 0.18 - i * 0.065
                val hipY = bob + s * sp.hgt * 0.35
                val off = if ((i + (if (side > 0) 1 else 0)) % 2 == 0) 0.0 else 0.5
                stepAt(cycle + off, 0.55, strideOf(sp) * 0.275)
                val footX = hipX + OCT_FOOT_DX[i] + st[0]
                val footY = s * (sp.spread - sp.lift * 0.35 * st[1])
                // the knee is further out than the foot and offset in x, so the femur and the
                // tibia form a visible arch instead of one straight stick
                val kx = hipX + OCT_KNEE_DX[i] + st[0] * 0.5
                val ky = bob + s * sp.spread * OCT_KNEE_Y[i]
                o.cap(hipX, hipY, kx, ky, 0.026, 0.018)
                o.cap(kx, ky, footX, footY, 0.018, 0.007)
            }
        }
        // a spider hanging on its thread: the silk is part of the silhouette
        Secondary.thread(o, thread, t)
        // cardiac mark down the abdomen, and the two front eyes
        o.darkCap(-0.32, bob, -0.02, bob, 0.010, 0.006)
        o.darkEll(0.20, bob + 0.035, 0.014, 0.014)
        o.darkEll(0.20, bob - 0.035, 0.014, 0.014)
        // wolf spider: two longitudinal bands down the body
        for (k in 0 until sp.stripes) {
            val y = (k - (sp.stripes - 1) / 2.0) * sp.hgt * 0.50
            o.darkCap(-0.34, y, 0.20, y, 0.012, 0.008)
        }
    }

    /** House centipede, millipede: a segmented body on a travelling wave, metachronal legs. */
    private fun myriapod(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val n = 12
        val cycle = dist / strideOf(sp)
        for (i in 0 until n) {
            val u = i / (n - 1.0)
            val x = 0.52 - u * 1.04
            val y = 0.035 * sin(x * 5.0 - dist * 2.2)
            val taper = 0.55 + 0.45 * sin(PI * (0.15 + 0.85 * u))
            o.ell(x, y, 0.075, sp.hgt * taper + 0.02)
        }
        // head and long antennae at the front
        val hy = 0.035 * sin(0.52 * 5.0 - dist * 2.2)
        o.ell(0.56, hy, sp.head, sp.head * 0.9)
        val sw = 0.05 * sin(t * 2.3)
        o.cap(0.58, hy + 0.02, 0.58 + sp.antenna, hy + 0.10 + sw, 0.012, 0.005)
        o.cap(0.58, hy - 0.02, 0.58 + sp.antenna * 0.9, hy - 0.08 - sw, 0.012, 0.005)
        for (i in 0 until n) {
            val u = i / (n - 1.0)
            val x = 0.52 - u * 1.04
            val y = 0.035 * sin(x * 5.0 - dist * 2.2)
            for (side in SIDES) {
                stepAt(cycle + i * 0.09 + (if (side > 0) 0.05 else 0.0), 0.55, strideOf(sp) * 0.275)
                val hipY = y + side * 0.04
                val footX = x + st[0]
                val footY = side * (sp.spread - sp.lift * 0.40 * st[1])
                limb(o, x, hipY, footX, footY, 0.55, 0.0, 0.0, 0.016, 0.012, 0.005)
            }
        }
        // dorsal line and eye
        o.darkCap(-0.50, 0.0, 0.50, 0.0, 0.006, 0.006)
        o.darkEll(0.60, hy + 0.02, 0.012, 0.012)
    }

    /** Rat, mouse, fox: profile, four legs, bound/walk, a lagging tail and whiskers. */
    private fun quad(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val cycle = dist / strideOf(sp)
        val bob = 0.02 * sin(TAU * 2 * cycle)
        val bodyY = sp.legLen * 0.95 + sp.hgt * 0.55 + bob
        o.ell(0.0, bodyY, sp.wid, sp.hgt)
        o.ell(sp.wid * 0.42, bodyY - sp.hgt * 0.08, sp.wid * 0.55, sp.hgt * 0.86)
        o.ell(sp.neck, bodyY + sp.hgt * 0.52, sp.head, sp.head * 0.86)
        // snout: short and blunt for a mouse, long and pointed for a fox
        val sx = sp.neck + sp.head * 0.55
        val sy = bodyY + sp.hgt * 0.45
        val ex = sp.neck + sp.head * 1.25 + sp.snout
        val ey = bodyY + sp.hgt * 0.30
        o.cap(sx, sy, ex, ey, sp.head * 0.52, if (sp.snout > 0) 0.012 else sp.head * 0.22)
        // ear: round for a rodent, a tall triangle for a fox
        if (sp.pointedEars) {
            o.tri(sp.neck - sp.head * 0.35, bodyY + sp.hgt * 0.60,
                sp.neck - sp.head * 0.05, bodyY + sp.hgt * 0.60 + sp.ears * 2.0,
                sp.neck + sp.head * 0.30, bodyY + sp.hgt * 0.62)
        } else {
            o.ell(sp.neck - sp.head * 0.25, bodyY + sp.hgt * 0.55 + sp.head * 0.95,
                sp.ears * 0.55, sp.ears, -0.25)
        }
        // legs: front pair, then back pair (bound = the back pair follows the front)
        for (side in SIDES) {
            for (i in 0 until 2) {
                val restX = if (i == 0) sp.wid * 0.55 else -sp.wid * 0.55
                val off = if (i == 0) 0.0 else 0.45
                stepAt(cycle + off + (if (side > 0) 0.06 else 0.0), 0.62, strideOf(sp) * 0.31)
                val hipY = bodyY - sp.hgt * 0.55
                val footX = restX + st[0]
                val footY = sp.lift * st[1]
                limb(o, restX, hipY, footX, footY, 0.52,
                    if (i == 0) 0.05 else -0.05, 0.0, 0.045, 0.030, 0.016)
            }
        }
        // tail: a lagging chain that whips with speed; a fox's brush is thick and lifted
        if (sp.tail > 0) {
            val thick = if (sp.bushy > 0) 1.0 + sp.bushy * 3.0 else 1.0
            val rise = if (sp.bushy > 0) 0.45 else -0.12
            Secondary.tail(o, -sp.wid * 0.85, bodyY + sp.hgt * 0.20, sp.tail, -1.0, t,
                sp.speed, thick = thick, rise = rise, bushy = sp.bushy)
        }
        // whiskers: three thin lines from the snout, swept by the head's own motion
        val wy = bodyY + sp.hgt * 0.30
        val wx = sp.neck + sp.head * 1.2
        val ws = Secondary.sweep(t, 2.6, 0.10)
        for (k in 0 until 3) {
            val a = 0.25 - k * 0.22 + ws * (0.6 + 0.2 * k)
            o.cap(wx, wy, wx + 0.30 * cos(a), wy + 0.30 * sin(a), 0.008, 0.003)
        }
        // detail: eye
        o.darkEll(sp.neck + sp.head * 0.30, bodyY + sp.hgt * 0.62, 0.020, 0.020)
        if (!sp.pointedEars) {
            o.darkEll(sp.neck - sp.head * 0.25, bodyY + sp.hgt * 0.55 + sp.head * 0.95,
                sp.ears * 0.30, sp.ears * 0.62, -0.25)
        }
    }

    /** Pigeon, crow: profile, two legs, a head bob, folded wing and a tail fan. */
    private fun bird(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val cycle = dist / strideOf(sp)
        val bob = 0.010 * sin(TAU * 2 * cycle)
        val bodyY = sp.legLen * 0.95 + sp.hgt * 0.55 + bob
        // body and breast
        o.ell(0.0, bodyY, sp.wid, sp.hgt, -0.12)
        o.ell(sp.wid * 0.50, bodyY - sp.hgt * 0.10, sp.wid * 0.52, sp.hgt * 0.86, -0.10)
        // neck and head; the head nods once per step (the pigeon's signature)
        val nod = 0.030 * sin(TAU * cycle)
        val hx = sp.neck
        val hy = bodyY + sp.hgt * 1.05 + nod
        o.cap(sp.wid * 0.50, bodyY + sp.hgt * 0.45, hx, hy, sp.head * 0.70, sp.head * 0.55)
        o.ell(hx, hy, sp.head, sp.head * 0.92)
        // beak: short and stubby for a pigeon, long and heavy for a crow ([snout])
        val beakBase = sp.head * 0.20 + sp.snout * 0.45
        o.tri(hx + sp.head * 0.55, hy + beakBase,
            hx + sp.head * 0.55, hy - sp.head * 0.14,
            hx + sp.head * 1.65 + sp.snout * 2.0, hy + sp.head * 0.02)
        // folded wing
        o.ell(-sp.wid * 0.12, bodyY + sp.hgt * 0.12, sp.wid * 0.66, sp.hgt * 0.60, -0.18)
        // tail: four tapered feathers, longer on a crow
        for (k in -2..1) {
            o.cap(-sp.wid * 0.72, bodyY + sp.hgt * 0.18,
                -sp.wid - sp.wings * 0.62 - sp.snout * 1.5,
                bodyY + sp.hgt * 0.02 + k * 0.028,
                0.040, 0.010)
        }
        // legs: alternating, with a forward knee and three toes
        for (i in 0 until 2) {
            val restX = if (i == 0) 0.05 else -0.07
            stepAt(cycle + if (i == 0) 0.0 else 0.5, 0.6, strideOf(sp) * 0.30)
            val hipY = bodyY - sp.hgt * 0.42
            val footX = restX + st[0]
            val footY = sp.lift * st[1]
            limb(o, restX, hipY, footX, footY, 0.50, 0.045, 0.0, 0.028, 0.020, 0.011)
            o.cap(footX, footY, footX + 0.075, footY, 0.011, 0.006)
            o.cap(footX, footY, footX - 0.045, footY, 0.011, 0.006)
        }
        // detail: eye and two feather lines on the wing
        o.darkEll(hx + sp.head * 0.35, hy + sp.head * 0.22, 0.016, 0.016)
        o.darkCap(-sp.wid * 0.35, bodyY + sp.hgt * 0.30, 0.02, bodyY + sp.hgt * 0.06, 0.006, 0.006)
        o.darkCap(-sp.wid * 0.38, bodyY + sp.hgt * 0.46, -0.02, bodyY + sp.hgt * 0.26, 0.006, 0.006)
    }

    /** Bat: dorsal, membrane wings whose fingers are drawn as black lines inside the white. */
    private fun bat(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val flap = 0.35 + 0.65 * Secondary.flap(t, 9.0)
        o.ell(0.0, 0.0, sp.wid * 1.05, sp.hgt * 0.72)
        o.ell(sp.neck, 0.0, sp.head, sp.head * 0.90)
        // ears: broad triangles, not tall horns
        for (side in SIDES) {
            val s = side.toDouble()
            o.tri(sp.neck - sp.head * 0.45, s * sp.head * 0.55,
                sp.neck + sp.head * 0.05, s * (sp.head * 0.55 + sp.ears * 1.05),
                sp.neck + sp.head * 0.55, s * sp.head * 0.55)
        }
        // wings: shoulder -> wrist, then four fingers fanning back; the tips form a scalloped
        // trailing edge. The finger bones are carved back to black inside the membrane.
        //
        // As the wing rises the whole hand foreshortens in x ([spread]) — without it the upstroke
        // is a flat radial fan, which is exactly what the first version looked like.
        val spread = 0.40 + 0.60 * (flap - 0.35) / 0.65
        for (side in SIDES) {
            val s = side.toDouble()
            val shX = sp.neck - sp.head * 0.40
            val shY = s * sp.hgt * 0.55
            val wrX = shX - sp.wings * 0.22 * spread
            val wrY = s * sp.wings * 0.42 * flap
            val f1x = shX - sp.wings * 0.42 * spread; val f1y = s * sp.wings * 0.62 * flap
            val f2x = shX - sp.wings * 0.72 * spread; val f2y = s * sp.wings * 0.72 * flap
            val f3x = shX - sp.wings * 0.98 * spread; val f3y = s * sp.wings * 0.62 * flap
            val f4x = shX - sp.wings * 1.12 * spread; val f4y = s * sp.wings * 0.40 * flap
            o.tri(shX, shY, wrX, wrY, f1x, f1y)
            o.tri(wrX, wrY, f1x, f1y, f2x, f2y)
            o.tri(wrX, wrY, f2x, f2y, f3x, f3y)
            o.tri(wrX, wrY, f3x, f3y, f4x, f4y)
            o.tri(shX, shY, wrX, wrY, f4x, f4y)
            o.darkCap(wrX, wrY, f1x, f1y, 0.007, 0.004)
            o.darkCap(wrX, wrY, f2x, f2y, 0.007, 0.004)
            o.darkCap(wrX, wrY, f3x, f3y, 0.007, 0.004)
            o.darkCap(wrX, wrY, f4x, f4y, 0.007, 0.004)
            o.darkCap(shX, shY, wrX, wrY, 0.006, 0.005)
        }
        o.darkEll(sp.neck + sp.head * 0.30, sp.head * 0.22, 0.012, 0.012)
        o.darkEll(sp.neck + sp.head * 0.30, -sp.head * 0.22, 0.012, 0.012)
    }

    /**
     * Moth, butterfly: dorsal, facing +x. One broad swept **forewing** per side — a fat triangle
     * from the thorax to the leading apex and back to the trailing corner, with the outer margin
     * rounded — plus a rounded **hindwing** lobe that overlaps the forewing's trailing corner, so
     * the two never read as separate blobs (the "clover" failure of the first versions).
     *
     * Not a triangle fan: an SDF union of triangles that share an edge leaves a grey seam on every
     * spoke, so a fan reads as folded paper. A fat triangle plus one ellipse per wing shares no
     * edges at all.
     */
    private fun moth(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val flap = 0.55 + 0.45 * Secondary.flap(t, 9.0)
        val isMoth = sp.swallowtail <= 0.0
        val w = sp.wings * flap
        // fat furry body: abdomen, thorax, head — a spindle, not a stick
        o.ell(-0.12, 0.0, 0.22, 0.085)
        o.ell(0.08, 0.0, 0.14, 0.100)
        o.ell(0.22, 0.0, 0.075, 0.075)
        for (side in SIDES) {
            val s = side.toDouble()
            val rx0 = 0.12
            val ry0 = s * 0.03
            // forewing: leading apex forward-out, tornus back-out; swept back, not straight up
            val ax = rx0 + 0.95 * w
            val ay = ry0 + s * 0.55 * w
            val tx = rx0 - 0.75 * w
            val ty = ry0 + s * 0.28 * w
            o.tri(rx0, ry0, ax, ay, tx, ty)
            // fill the wedge between the wing's inner edge and the body, so the wing is attached
            // along the body instead of floating above it (the "propeller" failure)
            o.tri(rx0, ry0, tx, ty, tx, ry0)
            wingEll(o, ax, ay, tx, ty, 0.18 * w)          // round the outer margin
            // butterfly only: a small hindwing lobe behind the forewing, plus a swallowtail
            if (!isMoth) {
                val hx = tx - 0.08 * w
                val hy = ty + s * 0.04 * w
                o.ell(hx, hy, 0.26 * w, 0.20 * w, s * 0.35)
                o.cap(hx - 0.18 * w, hy + s * 0.06 * w,
                    hx - 0.18 * w - sp.swallowtail, hy + s * (0.06 * w + sp.swallowtail * 0.5),
                    0.012, 0.004)
            }
            // two veins inside the forewing
            o.darkCap(rx0 + 0.05 * w, ry0 + s * 0.10 * w,
                rx0 + 0.72 * w, ry0 + s * 0.30 * w, 0.006, 0.004)
            o.darkCap(rx0 + 0.05 * w, ry0 + s * 0.10 * w,
                rx0 - 0.30 * w, ry0 + s * 0.55 * w, 0.006, 0.004)
        }
        // antennae: feathery (moth) or clubbed (butterfly), swept forward, gently swaying
        for (side in SIDES) {
            val s = side.toDouble()
            val sw = Secondary.sweep(t, 1.9, 0.05, if (side > 0) 0.0 else 1.2)
            val ax = 0.24
            val ay = s * 0.03
            val ex = ax + sp.antenna * 1.10
            val ey = ay + s * sp.antenna * 0.55 + sw
            if (isMoth) {
                o.cap(ax, ay, ex, ey, 0.020, 0.006)
                o.cap(ax + sp.antenna * 0.30, ay + s * sp.antenna * 0.15,
                    ax + sp.antenna * 0.60, ay + s * sp.antenna * 0.32, 0.008, 0.003)
            } else {
                o.cap(ax, ay, ex, ey, 0.008, 0.005)
                o.ell(ex, ey, 0.016, 0.016)
            }
        }
        // eyes
        o.darkEll(0.25, 0.045, 0.018, 0.018)
        o.darkEll(0.25, -0.045, 0.018, 0.018)
    }

    /** Fly, mosquito, wasp, hornet: dorsal, blurred wings, striped abdomen, compound eyes. */
    private fun fly(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val cycle = dist / strideOf(sp)
        val hx = sp.neck + sp.head * 0.85
        // body: abdomen, a narrow waist, thorax, head — distinct masses, not one blob
        o.ell(-0.18, 0.0, 0.17, sp.hgt * 1.15)
        o.ell(-0.31, 0.0, 0.09, sp.hgt * 0.80)
        o.ell(-0.02, 0.0, 0.055, sp.hgt * 0.75)
        o.ell(0.09, 0.0, 0.12, sp.hgt * 1.35)
        o.ell(hx, 0.0, sp.head * 1.50, sp.head * 1.50)
        // compound eyes: two big dark lobes on the front of the head — the fly's clearest cue
        val er = if (sp.eye > 0) sp.eye else sp.head * 0.80
        o.darkEll(hx + sp.head * 0.10, sp.head * 0.95, er, er * 1.10)
        o.darkEll(hx + sp.head * 0.10, -sp.head * 0.95, er, er * 1.10)
        // wings: two narrow blades from the thorax, swept back ~40 deg, clear of the body
        val wl = sp.wings * 1.15
        val sweep = 0.72 + 0.05 * sin(t * 40.0)
        val half = 0.045 * Secondary.blur(t, 40.0)
        for (side in SIDES) {
            val s = side.toDouble()
            val bx = 0.10
            val by = s * 0.10
            wingEll(o, bx, by, bx - wl * cos(sweep - half), by + s * wl * sin(sweep - half),
                sp.wings * 0.12)
            wingEll(o, bx, by, bx - wl * cos(sweep + half), by + s * wl * sin(sweep + half),
                sp.wings * 0.09)
            if (sp.wings4) {
                val l2 = wl * 0.88
                wingEll(o, 0.02, by, -l2 * cos(sweep + half), by + s * l2 * sin(sweep + half),
                    sp.wings * 0.08)
            }
            for (i in 0 until 3) {
                val restX = 0.10 - i * 0.11
                stepAt(cycle + i * 0.3, 0.6, strideOf(sp) * 0.30)
                limb(o, restX, s * sp.hgt * 0.60, restX + st[0] * 0.2,
                    s * (sp.spread - 0.03 * st[1]), 0.55, 0.03 - i * 0.03, 0.0,
                    0.014, 0.010, 0.005)
            }
        }
        // abdomen stripes: bands that follow the taper, not full-height bars
        for (k in 0 until sp.stripes) {
            val x = -0.06 - k * 0.05
            val kk = (x + 0.18) / 0.17
            val hh = sp.hgt * 1.15 * sqrt(max(0.0, 1.0 - kk * kk)) * 0.75
            o.darkCap(x, -hh, x, hh, 0.012, 0.012)
        }
        // stinger
        if (sp.stripes > 0) {
            o.tri(-0.40, 0.0, -0.37, 0.022, -0.52, 0.0)
        }
    }

    /**
     * Slug: a fat, blunt-fronted body on a slow wave, a raised mantle shield over the front half,
     * two prominent eyestalks and a fading slime trail.
     *
     * Three things make a slug and not a caterpillar or a knife blade: the body is *continuous*
     * (many heavily overlapping ellipses, never a row of beads), it is **fat** (a slug is roughly
     * 2:1, not 4:1), and the eyestalks stick out clearly at the front. The first version failed
     * all three and read as a segmented caterpillar; the second as a pointed leaf.
     */
    private fun slider(sp: Species, dist: Double, t: Double, o: PoseBuf) {
        val n = 24
        for (i in 0 until n) {
            val u = i / (n - 1.0)                  // 0 = head, 1 = tail
            val x = 0.36 - u * 0.72
            val y = 0.012 * sin(x * 3.0 - dist * 1.8)
            // a zero-height ellipse makes the SDF divide by zero (NaN), which blacks out the
            // whole creature, so the profile never reaches zero
            val w = 0.165 * when {
                u < 0.15 -> sqrt(max(0.04, 1.0 - ((0.15 - u) / 0.15).pow(2)))
                u < 0.65 -> 1.0
                else -> sqrt(max(0.04, 1.0 - ((u - 0.65) / 0.35).pow(2)))
            }
            o.ell(x, y, 0.090, w)
        }
        // the mantle: a shield over the front half. A mantle *wider* than the body turns the
        // silhouette into a lens (the third failure), so it is the same width and shown only by
        // the groove behind it.
        o.darkCap(-0.03, -0.13, -0.03, 0.13, 0.009, 0.009)
        // eyestalks: two thick, fleshy tentacles with a dark eye at the tip — the slug's clearest
        // cue. Thin stalks read as insect antennae; they must reach outside the body silhouette.
        val sway = 0.03 * sin(t * 1.3)
        for (side in SIDES) {
            val s = side.toDouble()
            val tx = 0.42 + sp.antenna * 1.10
            val ty = s * (0.06 + sp.antenna * 0.40) + sway
            o.cap(0.40, s * 0.05, tx, ty, 0.032, 0.020)
            o.darkEll(tx, ty, 0.022, 0.022)
        }
        // the slime trail: a short, wet smear behind that dissolves instead of ending in a hard
        // edge. Long and thin it reads as a needle growing out of the tail, so it stays short.
        Secondary.slime(o, -0.38, 0.0, 0.12, t, dist, r0 = 0.040)
    }
}
