package io.github.bogdanr.polyorama.core.gamepad

import kotlin.math.sqrt

/**
 * The lines Controller Live draws the DualShock 4 with (Controller Live plan, CL4), as 3D segments in
 * each part's own coordinates, so the GPU only has to place them:
 *  - [fixed]: what never changes with the view: creases (faces meeting at more than ~37°) and the
 *    open borders of a part (where one part meets another); the port slot under PS is drawn as just
 *    an oval and a small circle;
 *  - [contours]: the outline as seen from the camera this frame, where the surface turns away. It
 *    is found inside each triangle from smooth normals (one per corner, averaged over the faces
 *    around it that are within 60°), so it is a smooth curve, not the zigzag of triangle edges.
 *
 * A segment is 7 floats: part index, then the two ends x, y, z. Pure Kotlin, no Android.
 */
class Ds4Lines(private val mesh: Ds4Mesh) {
    val fixed: FloatArray
    val fixedCount: Int

    /** Per part, per triangle corner: its smooth normal and that normal · the corner (12 floats a triangle). */
    private val corner: Array<FloatArray>

    private var out = FloatArray(7 * 8192)
    private var outN = 0

    private fun seg(part: Int, ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float) {
        if (outN + 7 > out.size) out = out.copyOf(out.size * 2)
        out[outN] = part.toFloat(); out[outN + 1] = ax; out[outN + 2] = ay; out[outN + 3] = az
        out[outN + 4] = bx; out[outN + 5] = by; out[outN + 6] = bz
        outN += 7
    }

    // Made once when the screen opens, before the JIT has seen any of it: plain arrays and one sort,
    // no maps (with maps of boxed keys this took 6 s on a HY300). The converter welds the vertices,
    // so the same place is the same vertex (tools/ds4_mesh.py).
    init {
        corner = Array(mesh.parts.size) { pi ->
            val p = mesh.parts[pi]
            val nt = p.idx.size / 3
            val nv = p.pos.size / 3
            val fn = FloatArray(nt * 3)
            val area = FloatArray(nt)
            for (t in 0 until nt) {
                val a = vi(p, t, 0); val b = vi(p, t, 1); val c = vi(p, t, 2)
                val ux = p.pos[3 * b] - p.pos[3 * a]; val uy = p.pos[3 * b + 1] - p.pos[3 * a + 1]; val uz = p.pos[3 * b + 2] - p.pos[3 * a + 2]
                val wx = p.pos[3 * c] - p.pos[3 * a]; val wy = p.pos[3 * c + 1] - p.pos[3 * a + 1]; val wz = p.pos[3 * c + 2] - p.pos[3 * a + 2]
                val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
                val l = sqrt(nx * nx + ny * ny + nz * nz)
                area[t] = l
                if (l > 1e-12f) { fn[3 * t] = nx / l; fn[3 * t + 1] = ny / l; fn[3 * t + 2] = nz / l }
            }
            // faces around each vertex
            val start = IntArray(nv + 1)
            for (t in 0 until nt) for (k in 0..2) start[vi(p, t, k) + 1]++
            for (v in 0 until nv) start[v + 1] += start[v]
            val faces = IntArray(start[nv]); val fill = start.copyOf()
            for (t in 0 until nt) for (k in 0..2) { val v = vi(p, t, k); faces[fill[v]++] = t }
            // a vertex whose faces all lie within 30° of their mean (so within 60° of each other) has one
            // normal for all its corners; only the others need their faces sorted out per corner
            val vn = FloatArray(nv * 3)
            val sharp = BooleanArray(nv)
            for (t in 0 until nt) for (k in 0..2) {
                val v = vi(p, t, k)
                vn[3 * v] += fn[3 * t] * area[t]; vn[3 * v + 1] += fn[3 * t + 1] * area[t]; vn[3 * v + 2] += fn[3 * t + 2] * area[t]
            }
            for (v in 0 until nv) {
                val l = sqrt(vn[3 * v] * vn[3 * v] + vn[3 * v + 1] * vn[3 * v + 1] + vn[3 * v + 2] * vn[3 * v + 2]).coerceAtLeast(1e-12f)
                vn[3 * v] /= l; vn[3 * v + 1] /= l; vn[3 * v + 2] /= l
            }
            for (t in 0 until nt) for (k in 0..2) {
                val v = vi(p, t, k)
                if (fn[3 * t] * vn[3 * v] + fn[3 * t + 1] * vn[3 * v + 1] + fn[3 * t + 2] * vn[3 * v + 2] < MEAN_COS) sharp[v] = true
            }
            val cn = FloatArray(nt * 12)
            for (t in 0 until nt) for (k in 0..2) {
                val v = vi(p, t, k)
                var sx = vn[3 * v]; var sy = vn[3 * v + 1]; var sz = vn[3 * v + 2]
                if (sharp[v]) { sx = 0f; sy = 0f; sz = 0f }
                if (sharp[v]) for (j in start[v] until start[v + 1]) {
                    val f = faces[j]
                    if (fn[3 * f] * fn[3 * t] + fn[3 * f + 1] * fn[3 * t + 1] + fn[3 * f + 2] * fn[3 * t + 2] < SMOOTH_COS && f != t) continue
                    sx += fn[3 * f] * area[f]; sy += fn[3 * f + 1] * area[f]; sz += fn[3 * f + 2] * area[f]
                }
                val l = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-12f)
                val o = 12 * t + 4 * k
                cn[o] = sx / l; cn[o + 1] = sy / l; cn[o + 2] = sz / l
                cn[o + 3] = cn[o] * p.pos[3 * v] + cn[o + 1] * p.pos[3 * v + 1] + cn[o + 2] * p.pos[3 * v + 2]
            }
            // edges: every triangle side as (low vertex, high vertex, face), sorted, so a side's faces sit together
            val keys = LongArray(nt * 3)
            var nk = 0
            for (t in 0 until nt) for (k in 0..2) {
                val a = vi(p, t, k); val b = vi(p, t, (k + 1) % 3)
                if (a == b) continue
                keys[nk++] = (minOf(a, b).toLong() shl 42) or (maxOf(a, b).toLong() shl 21) or t.toLong()
            }
            java.util.Arrays.sort(keys, 0, nk)
            var i = 0
            while (i < nk) {
                val side = keys[i] ushr 21
                var j = i + 1
                while (j < nk && keys[j] ushr 21 == side) j++
                val f = (keys[i] and 0x1FFFFF).toInt()
                val line = when (j - i) {
                    1 -> area[f] > 1e-12f                                       // an open border
                    2 -> {                                                      // a crease
                        val g = (keys[i + 1] and 0x1FFFFF).toInt()
                        area[f] > 1e-12f && area[g] > 1e-12f &&
                            fn[3 * f] * fn[3 * g] + fn[3 * f + 1] * fn[3 * g + 1] + fn[3 * f + 2] * fn[3 * g + 2] < CREASE_COS
                    }
                    else -> true
                }
                val a = (side ushr 21).toInt(); val b = (side and 0x1FFFFF).toInt()
                if (line && !(quiet(p, a, j - i == 2) && quiet(p, b, j - i == 2)))
                    seg(pi, p.pos[3 * a], p.pos[3 * a + 1], p.pos[3 * a + 2], p.pos[3 * b], p.pos[3 * b + 1], p.pos[3 * b + 2])
                i = j
            }
            cn
        }
        // the light strip's thin line along the touchpad's far edge, just above the touchpad
        val strip = mesh.parts.indexOfFirst { it.role == Ds4Mesh.Role.LIGHTSTRIP }
        if (strip >= 0) {
            val pad = mesh.part(Ds4Mesh.Role.TOUCHPAD)
            val x0 = pad.min[0] + 0.03f; val x1 = pad.max[0] - 0.03f
            var px = 0f; var py = 0f
            for (k in 0..STRIP_STEPS) {
                val x = x0 + (x1 - x0) * k / STRIP_STEPS
                val y = surfaceY(pad, x, STRIP_Z) + 0.004f
                if (k > 0) seg(strip, px, py, STRIP_Z, x, y, STRIP_Z)
                px = x; py = y
            }
        }
        for ((pi, loop) in PORTS) {
            for (k in 0 until loop.size / 3) {
                val j = (k + 1) % (loop.size / 3)
                seg(pi, loop[3 * k], loop[3 * k + 1], loop[3 * k + 2], loop[3 * j], loop[3 * j + 1], loop[3 * j + 2])
            }
        }
        fixed = out.copyOf(outN)
        fixedCount = outN / 7
        out = FloatArray(0)
    }

    private val PORTS: List<Pair<Int, FloatArray>>
        get() {
            val shell = mesh.parts.indexOfFirst { it.role == Ds4Mesh.Role.SHELL_TOP }
            return listOf(shell to ring(0f, PORT_Y, 0.045f, 0.0135f, 40), shell to ring(-0.078f, PORT_Y, 0.0115f, 0.0115f, 24))
        }

    /** An ellipse on the plug between the shells under PS (the ports, drawn plain: see tools/ds4_mesh.py). */
    private fun ring(cx: Float, cy: Float, rx: Float, ry: Float, n: Int): FloatArray {
        val f = FloatArray(n * 3)
        for (k in 0 until n) {
            val a = 2 * Math.PI * k / n
            val y = cy + ry * kotlin.math.sin(a).toFloat()
            f[3 * k] = cx + rx * kotlin.math.cos(a).toFloat()
            f[3 * k + 1] = y
            // on the plug's slant (top 0.024, 0.226 -> bottom -0.029, 0.2405), a hair in front of it
            f[3 * k + 2] = 0.226f + (0.024f - y) / 0.053f * 0.0145f + 0.002f
        }
        return f
    }

    /**
     * The outline seen from the camera into [out] (7 floats per segment); returns how many. [view] is
     * the pad → view rotation ([PadCamera.m]), [parts] each part's 3×4 transform this frame.
     */
    fun contours(view: FloatArray, parts: Array<FloatArray>, out: FloatArray): Int {
        // the camera in pad units: view (0, 0, CAMERA) back through the view rotation, plus the centre
        val cx = view[6] * PadCamera.CAMERA + PadCamera.CENTRE_X
        val cy = view[7] * PadCamera.CAMERA + PadCamera.CENTRE_Y
        val cz = view[8] * PadCamera.CAMERA + PadCamera.CENTRE_Z
        var n = 0
        val s = FloatArray(3)
        // which side of each corner's tangent plane the camera is on, one triangle after the other: the
        // outline crosses the triangles where that changes (every frame, on the GL thread: keep it lean)
        for ((pi, p) in mesh.parts.withIndex()) {
            val m = parts[pi]
            // ... and in the part's own coordinates (its transform is a rotation and a shift)
            val dx = cx - m[3]; val dy = cy - m[7]; val dz = cz - m[11]
            val lx = m[0] * dx + m[4] * dy + m[8] * dz
            val ly = m[1] * dx + m[5] * dy + m[9] * dz
            val lz = m[2] * dx + m[6] * dy + m[10] * dz
            val cn = corner[pi]; val pos = p.pos
            var o = 0
            for (t in 0 until p.idx.size / 3) {
                val s0 = cn[o] * lx + cn[o + 1] * ly + cn[o + 2] * lz - cn[o + 3]
                val s1 = cn[o + 4] * lx + cn[o + 5] * ly + cn[o + 6] * lz - cn[o + 7]
                val s2 = cn[o + 8] * lx + cn[o + 9] * ly + cn[o + 10] * lz - cn[o + 11]
                o += 12
                if ((s0 > 0) == (s1 > 0) && (s1 > 0) == (s2 > 0)) continue
                s[0] = s0; s[1] = s1; s[2] = s2
                if (7 * (n + 1) > out.size) return n
                if (shell[pi] && inSlotTri(pos, p, t)) continue
                // the two edges where the sign changes, a point on each
                out[7 * n] = pi.toFloat()
                var w = 7 * n + 1
                for (k in 0..2) {
                    val j = (k + 1) % 3
                    if ((s[k] > 0) == (s[j] > 0)) continue
                    val a = vi(p, t, k); val b = vi(p, t, j)
                    val f = s[k] / (s[k] - s[j])
                    for (c in 0..2) out[w + c] = pos[3 * a + c] + (pos[3 * b + c] - pos[3 * a + c]) * f
                    w += 3
                }
                n++
            }
        }
        return n
    }

    /**
     * Kept quiet, as on the wall the place between the sticks read as clutter: the slot under PS
     * (its edges and the plug's give way to the two port rings) and, for [crease]s, the face around
     * the filled grille (a smooth face on a DS4).
     */
    private fun quiet(p: Ds4Mesh.Part, v: Int, crease: Boolean): Boolean {
        if (p.role != Ds4Mesh.Role.SHELL_TOP && p.role != Ds4Mesh.Role.SHELL_BOTTOM) return false
        val x = kotlin.math.abs(p.pos[3 * v]); val y = p.pos[3 * v + 1]; val z = p.pos[3 * v + 2]
        return inSlot(x, y, z) || crease && x < 0.15f && y > 0.08f && z > -0.03f && z < 0.13f
    }

    private fun inSlot(ax: Float, y: Float, z: Float) = ax < 0.14f && kotlin.math.abs(y) < 0.04f && z > 0.2f && z < 0.26f

    /** Height of the part's upward-facing surface over x, z (the highest triangle there). */
    private fun surfaceY(p: Ds4Mesh.Part, x: Float, z: Float): Float {
        var best = -Float.MAX_VALUE
        for (t in 0 until p.idx.size / 3) {
            val a = vi(p, t, 0); val b = vi(p, t, 1); val c = vi(p, t, 2)
            val ax = p.pos[3 * a]; val az = p.pos[3 * a + 2]
            val bx = p.pos[3 * b] - ax; val bz = p.pos[3 * b + 2] - az
            val cx = p.pos[3 * c] - ax; val cz = p.pos[3 * c + 2] - az
            val d = bx * cz - bz * cx
            if (kotlin.math.abs(d) < 1e-12f) continue
            val px = x - ax; val pz = z - az
            val u = (px * cz - pz * cx) / d; val v = (bx * pz - bz * px) / d
            if (u < 0 || v < 0 || u + v > 1) continue
            val y = p.pos[3 * a + 1] + u * (p.pos[3 * b + 1] - p.pos[3 * a + 1]) + v * (p.pos[3 * c + 1] - p.pos[3 * a + 1])
            if (y > best) best = y
        }
        return if (best > -Float.MAX_VALUE) best else p.max[1]
    }

    private val shell = BooleanArray(mesh.parts.size) { mesh.parts[it].role == Ds4Mesh.Role.SHELL_TOP || mesh.parts[it].role == Ds4Mesh.Role.SHELL_BOTTOM }

    private fun inSlotTri(pos: FloatArray, p: Ds4Mesh.Part, t: Int): Boolean {
        for (k in 0..2) {
            val v = vi(p, t, k)
            if (!inSlot(kotlin.math.abs(pos[3 * v]), pos[3 * v + 1], pos[3 * v + 2])) return false
        }
        return true
    }

    private fun vi(p: Ds4Mesh.Part, t: Int, k: Int) = p.idx[3 * t + k].toInt() and 0xFFFF

    companion object {
        /** Faces meeting at more than ~37° make a line. */
        const val CREASE_COS = 0.80f
        /** Corner normals average the faces within 60°. */
        const val SMOOTH_COS = 0.5f
        const val MEAN_COS = 0.866f
        /** Height of the ports' centre on the plug. */
        const val PORT_Y = -0.002f
        /** Where the light strip shows through the touchpad's top, and how finely its line follows it. */
        const val STRIP_Z = -0.319f
        const val STRIP_STEPS = 24
    }
}
