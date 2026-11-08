package io.github.bogdanr.polyorama.core.entity

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Poses a [GodModel] (plan entity-v1, E5b): its animation sampled into local TRS ([sample]), blended
 * with another pose ([blend]: e.g. a walk into the cycle's mean, which is a stand), turned by a few
 * extra rotations about stage axes (a head toward a person: [turn]), then the node hierarchy
 * ([solve]) and the bones' skin matrices ([palette]) the GPU skins with. ~1000 nodes cost well
 * under a millisecond; no allocation per frame. Pure, so host tests pose exactly what the wall draws.
 */
class Rig(val model: GodModel) {
    private val n = model.nodes
    /** Local TRS per node (t xyz, q xyzw, s xyz). */
    val local = FloatArray(n * 10)
    /** World 3x4 per node, row major (model units, the model's own axes: y up). */
    val world = FloatArray(n * 12)
    private val col = IntArray(n)
    /** Extra rotations: node, axis xyz (model space), angle. */
    private val turns = FloatArray(MAX_TURNS * 5)
    private var turnN = 0

    init {
        var c = 0
        for (i in 0 until n) {
            col[i] = c
            val t = model.track[i].toInt()
            if (t and 1 != 0) c += 3
            if (t and 2 != 0) c += 4
            if (t and 4 != 0) c += 3
        }
        System.arraycopy(model.rest, 0, local, 0, n * 10)
    }

    /**
     * The animation at [t] s (wraps) into [out] (n x 10): a Catmull-Rom spline through the frames
     * (rotations in one hemisphere, then normalised), so speed changes smoothly across the keys: a
     * line from key to key turns its corners every 1/fps s, which reads as a stutter (owner
     * 2026-11-07, the Eternal packed at 15 fps).
     */
    fun sample(t: Double, out: FloatArray = local) {
        val f = model.frames
        System.arraycopy(model.rest, 0, out, 0, n * 10)
        if (f < 1 || model.channels == 0) return
        val x = ((t * model.fps) % f + f) % f
        val f1 = floor(x).toInt() % f; val f2 = (f1 + 1) % f; val f0 = (f1 + f - 1) % f; val f3 = (f1 + 2) % f
        val k = (x - floor(x)).toFloat()
        // the spline's weights for the four keys around [k]
        val k2 = k * k; val k3 = k2 * k
        val w0 = -0.5f * k3 + k2 - 0.5f * k
        val w1 = 1.5f * k3 - 2.5f * k2 + 1f
        val w2 = -1.5f * k3 + 2f * k2 + 0.5f * k
        val w3 = 0.5f * k3 - 0.5f * k2
        val a0 = f0 * model.channels; val a1 = f1 * model.channels; val a2 = f2 * model.channels; val a3 = f3 * model.channels
        val d = model.frameData
        for (i in 0 until n) {
            val tr = model.track[i].toInt()
            if (tr == 0) continue
            var c = col[i]; val o = i * 10
            if (tr and 1 != 0) { for (j in 0..2) out[o + j] = w0 * d[a0 + c + j] + w1 * d[a1 + c + j] + w2 * d[a2 + c + j] + w3 * d[a3 + c + j]; c += 3 }
            if (tr and 2 != 0) {
                // each key in the hemisphere of the one before it
                val s0 = if (dot4(d, a0 + c, a1 + c) < 0) -1f else 1f
                val s2 = if (dot4(d, a2 + c, a1 + c) < 0) -1f else 1f
                val s3 = if (dot4(d, a3 + c, a2 + c) * s2 < 0) -1f else 1f
                for (j in 0..3) out[o + 3 + j] = w0 * s0 * d[a0 + c + j] + w1 * d[a1 + c + j] + w2 * s2 * d[a2 + c + j] + w3 * s3 * d[a3 + c + j]
                norm4(out, o + 3); c += 4
            }
            if (tr and 4 != 0) { for (j in 0..2) out[o + 7 + j] = w0 * d[a0 + c + j] + w1 * d[a1 + c + j] + w2 * d[a2 + c + j] + w3 * d[a3 + c + j] }
        }
    }

    private fun dot4(d: FloatArray, a: Int, b: Int) = d[a] * d[b] + d[a + 1] * d[b + 1] + d[a + 2] * d[b + 2] + d[a + 3] * d[b + 3]

    /** The cycle's mean pose (every frame averaged; for a walk, a stand) into [out]. */
    fun mean(out: FloatArray) {
        val f = model.frames
        System.arraycopy(model.rest, 0, out, 0, n * 10)
        if (f < 1 || model.channels == 0) return
        val tmp = FloatArray(n * 10)
        val acc = DoubleArray(n * 10)
        for (fr in 0 until f) {
            sample(fr / model.fps, tmp)
            for (i in 0 until n) {
                val o = i * 10
                // rotations summed in one hemisphere (the first frame's)
                val s = if (fr > 0 && acc[o + 3] * tmp[o + 3] + acc[o + 4] * tmp[o + 4] + acc[o + 5] * tmp[o + 5] + acc[o + 6] * tmp[o + 6] < 0) -1.0 else 1.0
                for (j in 0..9) acc[o + j] += if (j in 3..6) s * tmp[o + j] else tmp[o + j].toDouble()
            }
        }
        for (i in 0 until n * 10) out[i] = (acc[i] / f).toFloat()
        for (i in 0 until n) norm4(out, i * 10 + 3)
    }

    /** [a] toward [b] by [w] (0 = a, 1 = b) into [out] (may be [a]). */
    fun blend(a: FloatArray, b: FloatArray, w: Float, out: FloatArray = local) {
        for (i in 0 until n) {
            val o = i * 10
            for (j in 0..2) out[o + j] = a[o + j] + (b[o + j] - a[o + j]) * w
            val dot = a[o + 3] * b[o + 3] + a[o + 4] * b[o + 4] + a[o + 5] * b[o + 5] + a[o + 6] * b[o + 6]
            val s = if (dot < 0) -1f else 1f
            for (j in 3..6) out[o + j] = a[o + j] + (s * b[o + j] - a[o + j]) * w
            norm4(out, o + 3)
            for (j in 7..9) out[o + j] = a[o + j] + (b[o + j] - a[o + j]) * w
        }
    }

    /** Clears the extra rotations. */
    fun clearTurns() { turnN = 0 }

    /** Turns [node] by [angle] rad about [axis] (model space, unit) on top of its animation. */
    fun turn(node: Int, ax: Float, ay: Float, az: Float, angle: Float) {
        if (node < 0 || turnN >= MAX_TURNS || angle == 0f) return
        val o = turnN * 5
        turns[o] = node.toFloat(); turns[o + 1] = ax; turns[o + 2] = ay; turns[o + 3] = az; turns[o + 4] = angle
        turnN++
    }

    private val q = FloatArray(4)
    private val r = FloatArray(4)

    /** The hierarchy from [local] (and the turns) into [world]. */
    fun solve() {
        for (i in 0 until n) {
            val o = i * 10
            q[0] = local[o + 3]; q[1] = local[o + 4]; q[2] = local[o + 5]; q[3] = local[o + 6]
            val p = model.parent[i]
            for (k in 0 until turnN) {
                if (turns[k * 5].toInt() != i) continue
                // the axis in the parent's frame (its rotation without scale), then q' = turn * q
                var ax = turns[k * 5 + 1]; var ay = turns[k * 5 + 2]; var az = turns[k * 5 + 3]
                if (p >= 0) {
                    val w = p * 12
                    val c0 = len(world[w], world[w + 4], world[w + 8]); val c1 = len(world[w + 1], world[w + 5], world[w + 9]); val c2 = len(world[w + 2], world[w + 6], world[w + 10])
                    // R^T axis, R's columns normalised
                    val bx = (world[w] * ax + world[w + 4] * ay + world[w + 8] * az) / c0
                    val by = (world[w + 1] * ax + world[w + 5] * ay + world[w + 9] * az) / c1
                    val bz = (world[w + 2] * ax + world[w + 6] * ay + world[w + 10] * az) / c2
                    val l = len(bx, by, bz).coerceAtLeast(1e-6f); ax = bx / l; ay = by / l; az = bz / l
                }
                val h = turns[k * 5 + 4] / 2; val s = sin(h)
                r[0] = ax * s; r[1] = ay * s; r[2] = az * s; r[3] = cos(h)
                mulq(r, q)
            }
            // local matrix: R * S, then T
            val x = q[0]; val y = q[1]; val z = q[2]; val w = q[3]
            val sx = local[o + 7]; val sy = local[o + 8]; val sz = local[o + 9]
            val m00 = (1 - 2 * (y * y + z * z)) * sx; val m01 = 2 * (x * y - z * w) * sy; val m02 = 2 * (x * z + y * w) * sz
            val m10 = 2 * (x * y + z * w) * sx; val m11 = (1 - 2 * (x * x + z * z)) * sy; val m12 = 2 * (y * z - x * w) * sz
            val m20 = 2 * (x * z - y * w) * sx; val m21 = 2 * (y * z + x * w) * sy; val m22 = (1 - 2 * (x * x + y * y)) * sz
            val tx = local[o]; val ty = local[o + 1]; val tz = local[o + 2]
            val d = i * 12
            if (p < 0) {
                world[d] = m00; world[d + 1] = m01; world[d + 2] = m02; world[d + 3] = tx
                world[d + 4] = m10; world[d + 5] = m11; world[d + 6] = m12; world[d + 7] = ty
                world[d + 8] = m20; world[d + 9] = m21; world[d + 10] = m22; world[d + 11] = tz
            } else {
                mul34(world, p * 12, m00, m01, m02, tx, m10, m11, m12, ty, m20, m21, m22, tz, world, d)
            }
        }
    }

    /** Each bone's skin matrix (world x inverse bind), 3x4 row major, into [out] (bones x 12). */
    fun palette(out: FloatArray) {
        val ib = model.ibm
        for (j in 0 until model.bones) {
            val b = j * 12
            mul34(world, model.boneNode[j] * 12, ib[b], ib[b + 1], ib[b + 2], ib[b + 3], ib[b + 4], ib[b + 5], ib[b + 6], ib[b + 7],
                ib[b + 8], ib[b + 9], ib[b + 10], ib[b + 11], out, b)
        }
    }

    /** A point [x], [y], [z] in [node]'s frame, in model space, into [out] at [o]. */
    fun at(node: Int, x: Float, y: Float, z: Float, out: FloatArray, o: Int = 0) {
        val w = node * 12
        out[o] = world[w] * x + world[w + 1] * y + world[w + 2] * z + world[w + 3]
        out[o + 1] = world[w + 4] * x + world[w + 5] * y + world[w + 6] * z + world[w + 7]
        out[o + 2] = world[w + 8] * x + world[w + 9] * y + world[w + 10] * z + world[w + 11]
    }

    /** Skins the mesh on the CPU with [pal] into [out] (vertices x 3): tests and bounds only. */
    fun skin(pal: FloatArray, out: FloatArray) {
        val m = model
        for (v in 0 until m.vertices) {
            val px = m.pos[3 * v]; val py = m.pos[3 * v + 1]; val pz = m.pos[3 * v + 2]
            var ox = 0f; var oy = 0f; var oz = 0f
            for (j in 0 until 4) {
                val wt = m.wgt[4 * v + j]
                if (wt <= 0f) continue
                val b = (m.jnt[4 * v + j].toInt() and 0xffff) * 12
                ox += wt * (pal[b] * px + pal[b + 1] * py + pal[b + 2] * pz + pal[b + 3])
                oy += wt * (pal[b + 4] * px + pal[b + 5] * py + pal[b + 6] * pz + pal[b + 7])
                oz += wt * (pal[b + 8] * px + pal[b + 9] * py + pal[b + 10] * pz + pal[b + 11])
            }
            out[3 * v] = ox; out[3 * v + 1] = oy; out[3 * v + 2] = oz
        }
    }

    private fun len(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)

    companion object {
        const val MAX_TURNS = 32

        private fun norm4(a: FloatArray, o: Int) {
            val l = sqrt(a[o] * a[o] + a[o + 1] * a[o + 1] + a[o + 2] * a[o + 2] + a[o + 3] * a[o + 3]).coerceAtLeast(1e-9f)
            a[o] /= l; a[o + 1] /= l; a[o + 2] /= l; a[o + 3] /= l
        }

        /** a = r * a (quaternions xyzw). */
        private fun mulq(r: FloatArray, a: FloatArray) {
            val x = r[3] * a[0] + r[0] * a[3] + r[1] * a[2] - r[2] * a[1]
            val y = r[3] * a[1] - r[0] * a[2] + r[1] * a[3] + r[2] * a[0]
            val z = r[3] * a[2] + r[0] * a[1] - r[1] * a[0] + r[2] * a[3]
            val w = r[3] * a[3] - r[0] * a[0] - r[1] * a[1] - r[2] * a[2]
            a[0] = x; a[1] = y; a[2] = z; a[3] = w
        }

        /** A (the 3x4 at [a] from [o]) times B (the 3x4 given) into [out] from [d]; last rows 0 0 0 1. */
        private fun mul34(a: FloatArray, o: Int, b00: Float, b01: Float, b02: Float, b03: Float, b10: Float, b11: Float, b12: Float, b13: Float,
                          b20: Float, b21: Float, b22: Float, b23: Float, out: FloatArray, d: Int) {
            for (r in 0..2) {
                val a0 = a[o + r * 4]; val a1 = a[o + r * 4 + 1]; val a2 = a[o + r * 4 + 2]; val a3 = a[o + r * 4 + 3]
                out[d + r * 4] = a0 * b00 + a1 * b10 + a2 * b20
                out[d + r * 4 + 1] = a0 * b01 + a1 * b11 + a2 * b21
                out[d + r * 4 + 2] = a0 * b02 + a1 * b12 + a2 * b22
                out[d + r * 4 + 3] = a0 * b03 + a1 * b13 + a2 * b23 + a3
            }
        }
    }
}
