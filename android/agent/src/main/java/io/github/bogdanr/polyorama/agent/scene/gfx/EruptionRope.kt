package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.core.sky.Sun
import io.github.bogdanr.polyorama.core.sky.V3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Sun's eruption as it is photographed (owner 2026-11-03: "sun eruptions look weird ... make
 * them photorealistic"): a twisted flux rope of fine threads, not a comb of strokes.
 *
 *  - Activation and rise: the filament's rope arches up from its two footpoints, threads wound
 *    round its axis, knots of brighter plasma along them.
 *  - Launch: the top flies out and balloons sideways while the legs stay rooted; the twist
 *    relaxes, the threads part, material drains back down the legs, the rope fades as it expands.
 *  - After: a small arcade of post-eruption loops over the footpoints.
 *  - H-alpha only: two flare ribbons on the disc either side of the filament channel, knotty,
 *    drifting apart; the rope in front of the disc reads as a dark filament (absorption), above
 *    the limb as bright emission.
 *  - Eclipse: the Moon hides everything on the disc; the rope glows H-alpha pink above the limb.
 *  - Visible light: nothing (prominences and ribbons do not show in white light).
 *
 * Geometry in solar radii, view frame (x right, y up, z towards the viewer), orthographic. Each
 * thread is a polyline drawn as thin Gaussian strokes (premultiplied, one blend for emission and
 * absorption). Draws into the bound target after the disc.
 */
class EruptionRope {
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private val u = HashMap<String, Int>()
    private var buf = ByteBuffer.allocateDirect(MAX_SEG * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var n = 0

    fun created() {
        prog = Gl.program(VS, FS)
        for (k in listOf("u_body", "u_emit", "u_absorb", "u_ribbon", "u_absorbOn")) u[k] = glGetUniformLocation(prog, k)
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, MAX_SEG * STRIDE, null, GL_STREAM_DRAW)
        for (i in 0..1) {
            glEnableVertexAttribArray(i)
            glVertexAttribPointer(i, 4, GL_FLOAT, false, STRIDE, i * 16)
            glVertexAttribDivisor(i, 1)
        }
        glBindVertexArray(0)
    }

    /**
     * [style] 0 H-alpha, 1 visible, 2 eclipse. Disc centre ([cx], [cy]) px (wall coordinates, y
     * up), radius [rPx]. [e] the running eruption, [seed] for the threads' own variety.
     */
    /** Starts a frame's batch: [quiet] and [draw] add to it, [flush] draws it. */
    fun begin() { n = 0; buf.clear() }

    /**
     * A quiescent prominence as a hedgerow (how they look in H-alpha and at totality): fine, nearly
     * radial threads rising from the filament line [a]-[b] (view frame), heights under an uneven
     * envelope up to [height], swaying slowly, knots drifting up and down them. In front of the
     * disc (H-alpha) it is a dark filament.
     */
    fun quiet(a0: V3, b0: V3, height: Double, k: Float, key: Long, tS: Double, cx: Float, cy: Float, rPx: Float) {
        val a = a0.unit(); val b = b0.unit()
        val wPx = max(0.8f, rPx * 0.0034f)
        val threads = 44
        for (j in 0 until threads) {
            val r1 = hash(key, j * 5L); val r2 = hash(key, j * 5L + 1); val r3 = hash(key, j * 5L + 2)
            val s = (j + r1) / threads
            val foot = (a * (1 - s) + b * s).unit()
            // Uneven envelope: tallest in the middle, ragged top.
            val env = sin(PI * s).pow(0.6) * (0.55 + 0.45 * hash(key, 777L + (s * 9).toInt()))
            val top = height * env * (0.55 + 0.45 * r2)
            val lean = (r3 - 0.5) * 0.5 + 0.12 * sin(tS * 0.15 + j)
            val tang = (b - a).unit()
            var prev: FloatArray? = null; var prevB = 0f; var prevFront = false
            for (i in 0..14) {
                val v = i / 14.0
                val hh = top * v
                val p = foot * (1.0 + hh) + tang * (lean * hh + 0.004 * sin(v * 9 + j + tS * 0.3))
                val knot = 0.45 + 0.55 * (0.5 + 0.5 * sin(v * 11 + j * 1.9 - tS * 0.25 * (if (j % 2 == 0) 1 else -1))).pow(2.0)
                val bb = (k * knot * smooth(0.0, 0.15, v) * (1.0 - smooth(0.7, 1.0, v)) * (0.5 + 0.5 * r1)).toFloat()
                val q = floatArrayOf(cx + (p.x * rPx).toFloat(), cy + (p.y * rPx).toFloat())
                val front = p.z > 0
                if (prev != null) add(prev, q, prevB, bb, wPx, if (front || prevFront) 1 else 0, 0)
                prev = q; prevB = bb; prevFront = front
            }
        }
    }

    fun draw(e: Sun.Eruption, style: Int, cx: Float, cy: Float, rPx: Float, seed: Long, tS: Double, gain: Float) {
        if (style == 1) return
        val t = e.tS
        val c = e.curtain
        val a = c.a.unit(); val b = c.b.unit()
        val span = (b - a)
        val T = span.unit()
        val mid = (a + b).unit()
        val nrm = cross(T, mid).unit()            // across the filament channel, on the surface
        val launched = t >= Sun.CME_S
        // Apex height over the surface: the rise, then the flight (the CME's own distance).
        val h = if (!launched) max(c.height, 0.06) else max(c.height, e.cmeDist - 1.0 + 0.55)
        val activ = smooth(0.0, 2.5, t)
        val gone = 1.0 - smooth(Sun.CME_S + 5.0, Sun.CME_S + 17.0, t)
        val ropeK = activ * gone
        val px = { p: V3 -> floatArrayOf(cx + (p.x * rPx).toFloat(), cy + (p.y * rPx).toFloat()) }
        val wPx = max(0.9f, rPx * 0.0042f)          // one thread's half-width

        if (ropeK > 0.003) {
            val threads = 36
            val pts = 56
            val rho = min(0.022 + 0.07 * h, 0.30)   // the rope's radius
            val twist = 1.7 * (1.0 - 0.75 * smooth(0.2, 1.4, h))
            val widen = 1.15 * smooth(0.35, 2.5, h)  // the top balloons once it flies
            val axis = Array(pts) { i ->
                val s = i / (pts - 1.0)
                val base = (a * (1 - s) + b * s).unit()
                val arch = sin(PI * s).pow(0.75)
                base * (1.0 + h * arch) + T * ((s - 0.5) * widen * arch * h * 0.9)
            }
            for (k in 0 until threads) {
                val r1 = hash(seed, k * 3L); val r2 = hash(seed, k * 3L + 1); val r3 = hash(seed, k * 3L + 2)
                val phi0 = 2 * PI * k / threads + r1 * 0.8
                val rr = rho * sqrt(0.15 + 0.85 * r2)
                val lvl = 0.45 + 0.55 * r3
                var prev: FloatArray? = null; var prevB = 0f; var prevFront = false
                for (i in 0 until pts) {
                    val s = i / (pts - 1.0)
                    val p0 = axis[i]
                    val tan = (axis[min(i + 1, pts - 1)] - axis[max(i - 1, 0)]).unit()
                    // The arch lies in the plane of the channel's axis and the radial: its normal is
                    // always across the rope (a frame from the radial flipped where the legs rise).
                    val n1 = nrm
                    val n2 = cross(tan, n1).unit()
                    val ph = phi0 + twist * 2 * PI * s + 0.25 * sin(s * 17 + k * 2.3 + t * 0.6)
                    // The rope is thin at its rooted ends, full in its body.
                    val girth = 0.35 + 0.65 * sin(PI * s).pow(0.4)
                    val p = p0 + n1 * (cos(ph) * rr * girth) + n2 * (sin(ph) * rr * girth)
                    // Knots of denser plasma; after the launch they drain down the legs.
                    val fromTop = kotlin.math.abs(s - 0.5) * 2
                    val drain = if (launched) (t - Sun.CME_S) * 0.9 else 0.0
                    val knot = 0.5 + 0.5 * sin(fromTop * 26 - drain * 6 + k * 1.7).let { it * it }
                    val ends = smooth(0.0, 0.06, s) * smooth(0.0, 0.06, 1 - s)
                    // Expansion thins the plasma: the flying top fades first.
                    val thin = 1.0 / (1.0 + 2.2 * max(0.0, h - 0.6) * sin(PI * s))
                    val bb = (lvl * knot * ends * thin * ropeK).toFloat()
                    val q = px(p)
                    val front = p.z > 0
                    if (prev != null && (bb > 0.002f || prevB > 0.002f)) add(prev, q, prevB, bb, wPx, if (front || prevFront) 1 else 0, 0)
                    prev = q; prevB = bb; prevFront = front
                }
            }
        }

        // Post-eruption arcade: small bright loops across the channel.
        val loops = e.loops
        if (loops > 0.01) {
            val m = 11
            for (j in 0 until m) {
                val s = 0.08 + 0.84 * j / (m - 1.0)
                val base = (a * (1 - s) + b * s).unit()
                val sep = 0.022 + 0.01 * hash(seed, 900L + j)
                val hh = 0.035 + 0.035 * hash(seed, 950L + j)
                for (strand in 0 until 3) {
                    val off = (strand - 1) * 0.004
                    var prev: FloatArray? = null; var prevB = 0f
                    for (i in 0..20) {
                        val v = i / 20.0
                        val ang = PI * v
                        val p = (base + T * off + nrm * (-cos(ang) * sep)).unit() * (1.0 + hh * sin(ang))
                        val bb = (loops * (0.55 + 0.45 * hash(seed, 990L + j * 3 + strand)) * 0.9).toFloat()
                        val q = px(p)
                        if (prev != null) add(prev, q, prevB, bb, wPx * 0.9f, if (p.z > 0) 1 else 0, 0)
                        prev = q; prevB = bb
                    }
                }
            }
        }

        // H-alpha flare ribbons: either side of the channel, drifting apart, knotty.
        if (style == 0 && e.flare > 0.01) {
            val apart = 0.012 + 0.05 * smooth(Sun.FLARE_S, Sun.FLARE_S + 20.0, t)
            for (side in listOf(-1.0, 1.0)) for (strand in 0 until 2) {
                var prev: FloatArray? = null; var prevB = 0f
                val jit = (strand - 0.5) * 0.004
                for (i in 0..40) {
                    val s = 0.05 + 0.9 * i / 40.0
                    val wig = 0.006 * sin(s * 31 + side * 3 + strand) + 0.004 * sin(s * 73 + strand * 1.3)
                    val p = ((a * (1 - s) + b * s).unit() + nrm * (side * (apart + jit + wig))).unit()
                    val knot = 0.35 + 0.65 * (0.5 + 0.5 * sin(s * 47 + strand * 2.1 + side)).pow(3.0)
                    // Edge-on near the limb: ribbons stay dim knotty threads, never a bar.
                    val bb = (0.30 * e.flare * knot * smooth(0.0, 0.1, s) * smooth(0.0, 0.1, 1 - s)).toFloat()
                    val q = px(p)
                    if (prev != null) add(prev, q, prevB, bb, wPx * 0.8f, 1, 1)
                    prev = q; prevB = bb
                }
            }
        }
    }

    /** Draws the batch ([begin], [quiet], [draw]); [style] 0 H-alpha, 1 visible (nothing), 2 eclipse. */
    fun flush(style: Int, cx: Float, cy: Float, rPx: Float, gain: Float) {
        if (n == 0 || style == 1) return
        buf.flip()
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(prog)
        glUniform3f(u["u_body"]!!, cx, cy, rPx)
        val g = gain
        when (style) {
            2 -> glUniform3f(u["u_emit"]!!, 1.0f * g, 0.30f * g, 0.50f * g)   // H-alpha pink against the dark sky
            else -> glUniform3f(u["u_emit"]!!, 0.42f * g, 0.15f * g, 0.025f * g) // the disc's own orange, dimmer
        }
        glUniform4f(u["u_absorb"]!!, 0.10f, 0.025f, 0.0f, 0.16f) // many threads: a translucent filament
        glUniform3f(u["u_ribbon"]!!, 0.9f * g, 0.62f * g, 0.25f * g)
        glUniform1i(u["u_absorbOn"]!!, if (style == 0) 1 else 0)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, n * STRIDE, buf, GL_STREAM_DRAW)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n)
        glBindVertexArray(0)
    }

    private fun add(p: FloatArray, q: FloatArray, b0: Float, b1: Float, w: Float, front: Int, kind: Int) {
        if (n >= MAX_SEG) return
        buf.put(p[0]).put(p[1]).put(q[0]).put(q[1])
        buf.put(b0).put(b1).put(w).put((front + 2 * kind).toFloat())
        n++
    }

    private fun cross(a: V3, b: V3) = V3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)
    private fun smooth(e0: Double, e1: Double, x: Double): Double {
        val k = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0); return k * k * (3 - 2 * k)
    }
    private fun hash(seed: Long, k: Long): Double {
        var z = seed * 0x9E3779B97F4A7C15uL.toLong() + k * 0xBF58476D1CE4E5B9uL.toLong()
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
        z = z xor (z ushr 31)
        return (z ushr 11) * (1.0 / (1L shl 53))
    }

    private companion object {
        const val STRIDE = 8 * 4
        const val MAX_SEG = 4096

        const val VS = """#version 300 es
layout(location = 0) in vec4 a_seg;   // p0.xy, p1.xy (wall px, y up)
layout(location = 1) in vec4 a_k;     // b0, b1, half-width px, flags (front + 2 kind)
out float v_d;                        // px across the stroke
out float v_b;
out vec2 v_wp;
flat out float v_w;
flat out int v_flags;
void main() {
    vec2 p0 = a_seg.xy, p1 = a_seg.zw;
    vec2 dir = p1 - p0;
    float len = max(length(dir), 1e-3);
    dir /= len;
    vec2 nr = vec2(-dir.y, dir.x);
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    float reach = a_k.z * 2.6 + 1.0;
    float side = (c.y * 2.0 - 1.0) * reach;
    vec2 wp = mix(p0, p1, c.x) + nr * side;
    v_d = side; v_b = mix(a_k.x, a_k.y, c.x); v_wp = wp; v_w = a_k.z; v_flags = int(a_k.w + 0.5);
    gl_Position = vec4(wp / vec2(1280.0, 720.0) * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in float v_d;
in float v_b;
in vec2 v_wp;
flat in float v_w;
flat in int v_flags;
uniform vec3 u_body;     // disc centre, radius (wall px)
uniform vec3 u_emit;
uniform vec4 u_absorb;   // rgb, opacity
uniform vec3 u_ribbon;
uniform int u_absorbOn;
out vec4 o;
void main() {
    float a = exp(-(v_d * v_d) / (v_w * v_w)) * v_b;
    if (a < 0.002) discard;
    bool inside = length(v_wp - u_body.xy) < u_body.z;
    bool front = (v_flags & 1) != 0;
    bool surface = (v_flags & 2) != 0;
    if (surface) {                       // flare ribbons: on the visible disc only
        if (!inside || !front) discard;
        o = vec4(u_ribbon * a, 0.0);
        return;
    }
    if (inside) {
        if (front && u_absorbOn == 1) { float k = a * u_absorb.a; o = vec4(u_absorb.rgb * k, k); return; }
        discard;                         // behind the disc, or the Moon is in front (eclipse)
    }
    o = vec4(u_emit * a, 0.0);           // above the limb: emission, additive
}"""
    }
}
