package io.github.bogdanr.polyorama.core.entity

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A drawn god's 3D creature (plan entity-v1, E5b), as `tools/entity/pack_model.py` packs it: a mesh
 * skinned on the CPU (a creature of ~1000-20000 vertices costs a few ms there), its animation as
 * skin matrices sampled at [fps], and its photophores (lights pinned to triangles). Parsed from
 * bytes; pure, so the host tests and the look-dev dump run exactly the code the wall runs.
 */
class ModelPack(bytes: ByteArray) {
    val vertices: Int
    val triangles: Int
    val joints: Int
    val frames: Int
    val fps: Double
    val duration: Double
    val lights: Int
    /** Bounds of the first frame, model units: min xyz, max xyz. */
    val lo = DoubleArray(3)
    val hi = DoubleArray(3)
    val pos: FloatArray
    val nrm: FloatArray
    val uv: FloatArray
    val jnt: ByteArray
    val wgt: FloatArray
    val tri: ShortArray
    /** frames x joints x 12 (a 3x4 row-major matrix). */
    val skin: FloatArray
    /** lights x 8: triangle, barycentric b0 b1 b2, r g b, size (texture px). */
    val light: FloatArray

    init {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "PGOD") { "not a god pack" }
        b.position(4)
        val version = b.int; require(version == 1) { "pack version $version" }
        val hl = b.int
        val h = String(bytes, 12, hl, Charsets.UTF_8)
        fun num(k: String) = Regex("\"$k\":\\s*([-0-9.eE]+)").find(h)?.groupValues?.get(1)?.toDouble() ?: error("pack header: $k")
        vertices = num("vertices").toInt(); triangles = num("triangles").toInt(); joints = num("joints").toInt()
        frames = num("frames").toInt(); fps = num("fps"); duration = num("duration"); lights = num("lights").toInt()
        Regex("\"bounds\":\\s*\\[\\[([^\\]]*)\\],\\s*\\[([^\\]]*)\\]\\]").find(h)?.let { m ->
            m.groupValues[1].split(',').forEachIndexed { i, s -> lo[i] = s.trim().toDouble() }
            m.groupValues[2].split(',').forEachIndexed { i, s -> hi[i] = s.trim().toDouble() }
        }
        var o = 12 + hl
        fun floats(n: Int): FloatArray { val a = FloatArray(n); b.position(o); b.asFloatBuffer().get(a); o += (n * 4 + 3) / 4 * 4; return a }
        fun shorts(n: Int): ShortArray { val a = ShortArray(n); b.position(o); b.asShortBuffer().get(a); o += (n * 2 + 3) / 4 * 4; return a }
        fun bytes(n: Int): ByteArray { val a = ByteArray(n); b.position(o); b.get(a); o += (n + 3) / 4 * 4; return a }
        pos = floats(vertices * 3); nrm = floats(vertices * 3); uv = floats(vertices * 2)
        jnt = bytes(vertices * 4); wgt = floats(vertices * 4); tri = shorts(triangles * 3)
        skin = floats(frames * joints * 12); light = floats(lights * 8)
    }

    /** The longest side of the creature, model units. */
    val length get() = maxOf(hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2])

    private val m = FloatArray(joints * 12)

    /**
     * Skins the mesh at [t] seconds into the loop (wraps; frames blended linearly) into [outPos],
     * [outNrm] (vertices x 3, model units).
     */
    fun pose(t: Double, outPos: FloatArray, outNrm: FloatArray) {
        val x = ((t * fps) % frames + frames) % frames
        val f0 = floor(x).toInt() % frames; val f1 = (f0 + 1) % frames; val k = (x - floor(x)).toFloat()
        val a = f0 * joints * 12; val c = f1 * joints * 12
        for (i in 0 until joints * 12) m[i] = skin[a + i] + (skin[c + i] - skin[a + i]) * k
        for (v in 0 until vertices) {
            val px = pos[3 * v]; val py = pos[3 * v + 1]; val pz = pos[3 * v + 2]
            val nx = nrm[3 * v]; val ny = nrm[3 * v + 1]; val nz = nrm[3 * v + 2]
            var ox = 0f; var oy = 0f; var oz = 0f; var mx = 0f; var my = 0f; var mz = 0f
            for (j in 0 until 4) {
                val w = wgt[4 * v + j]
                if (w <= 0f) continue
                val q = (jnt[4 * v + j].toInt() and 0xff) * 12
                ox += w * (m[q] * px + m[q + 1] * py + m[q + 2] * pz + m[q + 3])
                oy += w * (m[q + 4] * px + m[q + 5] * py + m[q + 6] * pz + m[q + 7])
                oz += w * (m[q + 8] * px + m[q + 9] * py + m[q + 10] * pz + m[q + 11])
                mx += w * (m[q] * nx + m[q + 1] * ny + m[q + 2] * nz)
                my += w * (m[q + 4] * nx + m[q + 5] * ny + m[q + 6] * nz)
                mz += w * (m[q + 8] * nx + m[q + 9] * ny + m[q + 10] * nz)
            }
            outPos[3 * v] = ox; outPos[3 * v + 1] = oy; outPos[3 * v + 2] = oz
            val l = sqrt(mx * mx + my * my + mz * mz).coerceAtLeast(1e-6f)
            outNrm[3 * v] = mx / l; outNrm[3 * v + 1] = my / l; outNrm[3 * v + 2] = mz / l
        }
    }

    /** Light [i]'s position on the posed mesh [p] (vertices x 3) into [out] at [o]. */
    fun lightAt(i: Int, p: FloatArray, out: FloatArray, o: Int) {
        val t = light[8 * i].toInt()
        val a = (tri[3 * t].toInt() and 0xffff) * 3; val b = (tri[3 * t + 1].toInt() and 0xffff) * 3; val c = (tri[3 * t + 2].toInt() and 0xffff) * 3
        val w0 = light[8 * i + 1]; val w1 = light[8 * i + 2]; val w2 = light[8 * i + 3]
        for (k in 0..2) out[o + k] = p[a + k] * w0 + p[b + k] * w1 + p[c + k] * w2
    }
}
