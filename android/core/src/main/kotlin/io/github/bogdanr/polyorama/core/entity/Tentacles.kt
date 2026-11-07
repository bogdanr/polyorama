package io.github.bogdanr.polyorama.core.entity

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Deep One's tentacles (plan entity-v1, E5b): [n] chains of [nodes] points (design px, y down),
 * each hanging from an anchor the bell moves. Verlet with water drag, a slight sink, segment length
 * constraints (they never stretch), a lazy curl from a slow current, and stiffness toward hanging
 * straight down from the anchor's direction. So they lag behind every stroke of the bell, trail when
 * it turns, and settle when it rests: secondary motion a keyframed wave can't fake. Pure; fixed
 * sub-steps of [STEP_S], so it is the same at any frame rate. Bounded by construction: lengths are
 * enforced every sub-step.
 */
class Tentacles(val n: Int, val nodes: Int, seed: Int = 11) {
    val x = Array(n) { DoubleArray(nodes) }
    val y = Array(n) { DoubleArray(nodes) }
    private val px = Array(n) { DoubleArray(nodes) }
    private val py = Array(n) { DoubleArray(nodes) }
    private val vx = Array(n) { DoubleArray(nodes) }
    private val vy = Array(n) { DoubleArray(nodes) }
    private val cxs = DoubleArray(nodes)
    private val cys = DoubleArray(nodes)
    /** Rest length of one segment, px, per chain. */
    val seg = DoubleArray(n)
    /** Each chain's own phase for the current (they don't move in step). */
    private val phase = DoubleArray(n) { (it * 2.399 + seed) % (2 * Math.PI) }
    private var acc = 0.0
    private var t = 0.0
    private var placed = false

    /** Each chain's length (px) from [lengths]. */
    fun setLengths(lengths: DoubleArray) { for (i in 0 until n) seg[i] = lengths[i] / (nodes - 1) }

    /**
     * Advances by [dt] with anchors at ([ax], [ay]) and the bell's down direction ([downX], [downY],
     * unit), [current] 0..1 how much the water moves them.
     */
    fun step(dt: Double, ax: DoubleArray, ay: DoubleArray, downX: Double, downY: Double, current: Double) {
        if (!placed) { place(ax, ay, downX, downY); placed = true }
        acc += min(dt, 0.1)
        while (acc >= STEP_S) { sub(ax, ay, downX, downY, current); acc -= STEP_S; t += STEP_S }
    }

    /** Hangs them straight from the anchors, at rest (on a new summon). */
    fun place(ax: DoubleArray, ay: DoubleArray, downX: Double, downY: Double) {
        for (i in 0 until n) for (k in 0 until nodes) {
            x[i][k] = ax[i] + downX * seg[i] * k; y[i][k] = ay[i] + downY * seg[i] * k
            px[i][k] = x[i][k]; py[i][k] = y[i][k]; vx[i][k] = 0.0; vy[i][k] = 0.0
        }
        placed = true
    }

    private fun sub(ax: DoubleArray, ay: DoubleArray, downX: Double, downY: Double, current: Double) {
        val h = STEP_S
        val keep = exp(-DRAG * h)
        for (i in 0 until n) {
            val xs = x[i]; val ys = y[i]; val pxs = px[i]; val pys = py[i]; val vxs = vx[i]; val vys = vy[i]
            // forces: its weight along the bell's down, a slow current curling the tips, water drag
            for (k in 1 until nodes) {
                val u = k.toDouble() / (nodes - 1)
                val cx = current * CURRENT * u * sin(t * 0.7 + phase[i] + u * 3.1)
                val cy = current * CURRENT * 0.35 * u * cos(t * 0.53 + phase[i] * 1.3 + u * 2.3)
                vxs[k] = vxs[k] * keep + (cx + downX * SINK) * h
                vys[k] = vys[k] * keep + (cy + downY * SINK) * h
                pxs[k] = xs[k]; pys[k] = ys[k]
                xs[k] += vxs[k] * h; ys[k] += vys[k] * h
            }
            xs[0] = ax[i]; ys[0] = ay[i]
            // bending: each node nudged toward the line of the segment before it
            for (k in 2 until nodes) {
                val bx = (xs[k - 1] - xs[k - 2]) / seg[i]; val by = (ys[k - 1] - ys[k - 2]) / seg[i]
                xs[k] += (xs[k - 1] + bx * seg[i] - xs[k]) * BEND
                ys[k] += (ys[k - 1] + by * seg[i] - ys[k]) * BEND
            }
            // follow the leader: every segment exactly its length, from the anchor out
            for (k in 1 until nodes) {
                val dx = xs[k] - xs[k - 1]; val dy = ys[k] - ys[k - 1]
                val d = max(hypot(dx, dy), 1e-6)
                val nx = xs[k - 1] + dx / d * seg[i]; val ny = ys[k - 1] + dy / d * seg[i]
                cxs[k] = nx - xs[k]; cys[k] = ny - ys[k]
                xs[k] = nx; ys[k] = ny
            }
            // DFTL (Mueller, Kim, Chentanez 2012): the velocity forgets the next node's correction,
            // or the constraint keeps pumping energy into the chain (it flew up over the bell)
            for (k in 1 until nodes) {
                val ncx = if (k + 1 < nodes) cxs[k + 1] else 0.0
                val ncy = if (k + 1 < nodes) cys[k + 1] else 0.0
                vxs[k] = (xs[k] - pxs[k]) / h - DAMP * ncx / h
                vys[k] = (ys[k] - pys[k]) / h - DAMP * ncy / h
            }
        }
    }

    /** The longest stretch of any segment over its rest length (tests: never more than a few %). */
    fun worstStretch(): Double {
        var w = 0.0
        for (i in 0 until n) for (k in 1 until nodes) w = max(w, hypot(x[i][k] - x[i][k - 1], y[i][k] - y[i][k - 1]) / seg[i])
        return w
    }

    fun finite(): Boolean { for (i in 0 until n) for (k in 0 until nodes) if (!x[i][k].isFinite() || !y[i][k].isFinite()) return false; return true }

    companion object {
        const val STEP_S = 1.0 / 120
        const val DRAG = 3.0
        const val SINK = 900.0
        const val CURRENT = 55.0
        const val BEND = 0.12
        const val DAMP = 0.9
    }
}
