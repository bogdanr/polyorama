package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The time tunnel as things in space (plan time-machine v1): strands and sparks of light on a tube
 * around the way the machine flies, rings of light running down it, and clock dials that come at
 * the room and pass through it. Every wall is a window from the middle of the room, so the hero wall
 * looks down the tube, the side walls see it rush past and the walls behind see it leave.
 *
 * Geometry, not a full-screen shader: the first tunnel computed every pixel and a Mali-G31 drew it
 * at 8 frames a second. Lines only cost where they are, stay sharp at any size, and the vertex
 * shader moves them (the buffers are built once): the frame costs the CPU nothing.
 *
 * Space: x right, y up, z = the way the machine flies; one unit = one wall width = the tube's
 * radius. The tube repeats every [LOOP] units; things live from [BEHIND] behind the room to
 * LOOP - BEHIND ahead of it, fading in far ahead and out behind.
 */
class TimeTunnel {
    private var streaks = 0
    private var ring = 0
    private var dial = 0
    private var sign = 0
    private var vaoStreaks = 0
    private var vaoRing = 0
    private var vaoDial = 0
    private var vaoHand = 0
    private var dialVerts = 0
    private var vaoGate = 0
    private var gateVerts = 0
    private val locs = HashMap<String, Int>()

    private fun loc(p: Int, n: String) = locs.getOrPut("$p/$n") { glGetUniformLocation(p, n) }

    fun created(program: (String, String) -> Int) {
        locs.clear()
        streaks = program(STREAK_VS, STREAK_FS)
        ring = program(RING_VS, STREAK_FS)
        dial = program(DIAL_VS, DIAL_FS)
        sign = program(SIGN_VS, SIGN_FS)
        vaoStreaks = streakBuffer()
        vaoRing = ringBuffer()
        val d = dialLines()
        dialVerts = d.size / LINE_STRIDE
        vaoDial = lineBuffer(d)
        vaoHand = lineBuffer(lines { seg(0f, -0.06f, 0f, 1f, 0.012f) })
        // a milestone's ring: two circles close together
        val g = lines {
            for (r in floatArrayOf(1.0f, 0.93f)) for (i in 0 until 96) {
                val a0 = 2 * PI * i / 96; val a1 = 2 * PI * (i + 1) / 96
                seg((r * cos(a0)).toFloat(), (r * sin(a0)).toFloat(), (r * cos(a1)).toFloat(), (r * sin(a1)).toFloat(), if (r == 1.0f) 0.010f else 0.004f)
            }
        }
        gateVerts = g.size / LINE_STRIDE
        vaoGate = lineBuffer(g)
    }

    // ---- buffers ----------------------------------------------------------------------------------

    private fun floats(a: FloatArray) = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(a).also { it.position(0) }

    /** One instance per strand or spark: where on the tube, how long, how wide, how hot. */
    private fun streakBuffer(): Int {
        val a = FloatArray(STREAKS * 8)
        for (i in 0 until STREAKS) {
            fun r(k: Long) = Rnd.unit(4711, k, i.toLong()).toFloat()
            val spark = i >= STRANDS
            val shell = r(1)
            val radius = if (spark) 0.80f + 0.5f * r(2) else if (shell < 0.45f) 1.0f + 0.25f * r(9) else if (shell < 0.80f) 1.7f + 0.4f * r(9) else 2.9f
            val o = i * 8
            a[o] = r(3)                                             // around the tube, 0..1
            a[o + 1] = r(4) * LOOP                                  // along it
            a[o + 2] = if (spark) 0.5f + 1.2f * r(5) else 5f + 12f * r(5) * r(5)   // length at full speed
            a[o + 3] = radius
            a[o + 4] = (if (spark) 0.0035f else 0.0030f + 0.0075f * r(6) * r(6)) / radius  // half width, radians
            a[o + 5] = if (spark) 1.3f else 1f                      // sparks are a little quicker
            a[o + 6] = if (spark) 1f else r(7) * r(7)               // heat: most strands warm, a few white hot
            a[o + 7] = if (spark) 1.0f else 0.35f + 0.65f * r(8)    // strength
        }
        val ids = IntArray(2)
        glGenVertexArrays(1, ids, 0); glGenBuffers(1, ids, 1)
        glBindVertexArray(ids[0])
        glBindBuffer(GL_ARRAY_BUFFER, ids[1])
        glBufferData(GL_ARRAY_BUFFER, a.size * 4, floats(a), GL_STATIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, 32, 0); glVertexAttribDivisor(0, 1)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, 32, 16); glVertexAttribDivisor(1, 1)
        glBindVertexArray(0)
        return ids[0]
    }

    /** A band around the tube: (angle, 0 = its bright front edge / 1 = the end of its tail). */
    private fun ringBuffer(): Int {
        val a = FloatArray((RING_SEGS + 1) * 4)
        for (i in 0..RING_SEGS) {
            val ang = (2 * PI * i / RING_SEGS).toFloat()
            a[i * 4] = ang; a[i * 4 + 1] = 0f; a[i * 4 + 2] = ang; a[i * 4 + 3] = 1f
        }
        val ids = IntArray(2)
        glGenVertexArrays(1, ids, 0); glGenBuffers(1, ids, 1)
        glBindVertexArray(ids[0])
        glBindBuffer(GL_ARRAY_BUFFER, ids[1])
        glBufferData(GL_ARRAY_BUFFER, a.size * 4, floats(a), GL_STATIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        glBindVertexArray(0)
        return ids[0]
    }

    private class Lines { val v = ArrayList<Float>() }

    /** A line from a to b, [half] wide to each side (tube radii), as two triangles that the shader widens on screen. */
    private fun Lines.seg(ax: Float, ay: Float, bx: Float, by: Float, half: Float) {
        fun put(px: Float, py: Float, qx: Float, qy: Float, side: Float) { v += px; v += py; v += qx; v += qy; v += side; v += half }
        // at a: sides +1 / -1; at b the line runs the other way, so the same edge is -1 / +1
        put(ax, ay, bx, by, 1f); put(ax, ay, bx, by, -1f); put(bx, by, ax, ay, -1f)
        put(ax, ay, bx, by, -1f); put(bx, by, ax, ay, 1f); put(bx, by, ax, ay, -1f)
    }

    private fun lines(build: Lines.() -> Unit): FloatArray = Lines().apply(build).v.toFloatArray()

    /** A clock dial across the tube: three rings, sixty ticks, twelve long ones. Its hands are drawn apart (they turn). */
    private fun dialLines() = lines {
        fun circle(r: Float, half: Float) {
            val n = 96
            for (i in 0 until n) {
                val a0 = 2 * PI * i / n; val a1 = 2 * PI * (i + 1) / n
                seg((r * cos(a0)).toFloat(), (r * sin(a0)).toFloat(), (r * cos(a1)).toFloat(), (r * sin(a1)).toFloat(), half)
            }
        }
        circle(0.94f, 0.007f); circle(0.76f, 0.005f); circle(0.30f, 0.004f)
        for (i in 0 until 60) {
            val a = 2 * PI * i / 60
            val long = i % 5 == 0
            val r0 = if (long) 0.79f else 0.89f
            seg((r0 * cos(a)).toFloat(), (r0 * sin(a)).toFloat(), (0.94f * cos(a)).toFloat(), (0.94f * sin(a)).toFloat(), if (long) 0.011f else 0.005f)
        }
    }

    private fun lineBuffer(a: FloatArray): Int {
        val ids = IntArray(2)
        glGenVertexArrays(1, ids, 0); glGenBuffers(1, ids, 1)
        glBindVertexArray(ids[0])
        glBindBuffer(GL_ARRAY_BUFFER, ids[1])
        glBufferData(GL_ARRAY_BUFFER, a.size * 4, floats(a), GL_STATIC_DRAW)
        val stride = LINE_STRIDE * 4
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, stride, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 8)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 2, GL_FLOAT, false, stride, 16)
        glBindVertexArray(0)
        return ids[0]
    }

    // ---- the frame --------------------------------------------------------------------------------

    /**
     * Draws the tunnel's lines, light added to what is there. [view] = where this picture is in
     * the room, [span] its width (wall widths), [w] x [h] its pixels.
     */
    /** A milestone of the flight: words (a texture, [aspect] = its width / height) on a ring, [z] ahead of the room. */
    class Gate(val tex: Int, val aspect: Float, val z: Float)

    fun draw(f: TimeMachine.Frame, tS: Double, dir: Int, view: io.github.bogdanr.polyorama.core.room.Cabin.View, span: Double, w: Int, h: Int, hot: FloatArray, warm: FloatArray, power: Float,
             gates: List<Gate> = emptyList(), chroma: Float = 1f, light: FloatArray = FULL) {
        if (streaks == 0 || power <= 0.003f) return
        val basis = FloatArray(9) { view.basis()[it].toFloat() }
        // How far in front of this picture a dial at z is, at the least (its points are within a radius
        // of the tube's axis): a dial is drawn only while all of it is in front (the ceiling and the floor never).
        fun clear(z: Float) = z * basis[8] - abs(basis[6]) - abs(basis[7])
        val kx = (2 / span).toFloat()
        val ky = (2 / span * w / h).toFloat()
        val travel = f.travel.toFloat()
        val speed = f.speed.toFloat()
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        // In depth colours no pixel gets more light than the glasses take ([light]): where lines cross,
        // the brighter one shows instead of their sum.
        val depth = chroma > 0.5f
        if (depth) glBlendEquation(GL_MAX)

        fun common(p: Int) {
            glUseProgram(p)
            glUniformMatrix3fv(loc(p, "u_basis"), 1, false, basis, 0)
            glUniform2f(loc(p, "u_k"), kx, ky)
            glUniform3f(loc(p, "u_wall"), view.dist.toFloat(), view.across.toFloat(), view.rise.toFloat())
            glUniform3f(loc(p, "u_hot"), hot[0], hot[1], hot[2])
            glUniform3f(loc(p, "u_warm"), warm[0], warm[1], warm[2])
            glUniform1f(loc(p, "u_power"), power)
            glUniform1f(loc(p, "u_chroma"), chroma)
            glUniform3f(loc(p, "u_light"), light[0], light[1], light[2])
        }

        common(streaks)
        glUniform1f(loc(streaks, "u_travel"), travel)
        glUniform1f(loc(streaks, "u_speed"), speed)
        // In depth colours: fewer and shorter strands, apart on black (through the glasses separate
        // things on black have depth, a mesh of long lines has none).
        glUniform2f(loc(streaks, "u_thin"), if (depth) DEPTH_KEEP else 1f, if (depth) DEPTH_LENGTH else 1f)
        glBindVertexArray(vaoStreaks)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, STREAKS)

        // Rings of light down the tube, one every RING_GAP: on the side walls they sweep past.
        common(ring)
        glBindVertexArray(vaoRing)
        var z = -(travel % RING_GAP)
        while (z > -BEHIND) z -= RING_GAP
        z += RING_GAP
        while (z < LOOP - BEHIND) {
            glUniform3f(loc(ring, "u_ring"), z, 0.03f + 0.10f * speed, fadeAt(z) * 0.30f)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, (RING_SEGS + 1) * 2)
            z += RING_GAP
        }

        // Dials: one every DIAL_GAP, from far ahead, through the room, away behind.
        common(dial)
        glUniform2f(loc(dial, "u_res"), w.toFloat(), h.toFloat())
        val gap = TimeMachine.DIAL_GAP.toFloat()
        val base = Math.floor((travel / gap).toDouble()).toInt()
        for (i in -1..3) {
            val id = base + i
            val zc = id * gap - travel
            val az = abs(zc)
            // It comes out of the light ahead, is clearest in the middle of its way, and fades as it
            // reaches the room. A wall sees it only while the whole dial is in front of that wall.
            val vis = smooth(30f, 16f, az) * smooth(0.6f, 2.2f, az)
            if (vis <= 0.01f || clear(zc) < 0.08f) continue
            val turn = if (Rnd.unit(99, 1, Math.floorMod(id, 128).toLong()) < 0.5) -1.0 else 1.0
            val rot = (turn * tS * 0.12 + Rnd.unit(99, 2, Math.floorMod(id, 128).toLong()) * 2 * PI).toFloat()
            glUniform4f(loc(dial, "u_dial"), zc, rot, 1f, vis * 0.9f)
            glBindVertexArray(vaoDial)
            glDrawArrays(GL_TRIANGLES, 0, dialVerts)
            // the hands spin as the years go by: backwards into the past
            glBindVertexArray(vaoHand)
            for (k in 0..1) {
                val a = (-dir * tS * (if (k == 0) 1.7 else 0.31) * 2 * PI + Rnd.unit(99, 3L + k, Math.floorMod(id, 128).toLong()) * 2 * PI).toFloat()
                glUniform4f(loc(dial, "u_dial"), zc, a, if (k == 0) 0.70f else 0.46f, vis * 0.9f)
                glDrawArrays(GL_TRIANGLES, 0, 6)
            }
        }
        // Milestones: a ring (with its years when it has a sign), coming out of the light, through the room and away.
        for (g in gates) {
            val az = abs(g.z)
            val vis = smooth(34f, 20f, az) * smooth(0.5f, 2.0f, az)
            if (vis <= 0.01f || clear(g.z) < 0.08f) continue
            common(dial)
            glUniform2f(loc(dial, "u_res"), w.toFloat(), h.toFloat())
            glUniform4f(loc(dial, "u_dial"), g.z, 0f, 0.86f, vis)
            glBindVertexArray(vaoGate)
            glDrawArrays(GL_TRIANGLES, 0, gateVerts)
            if (g.tex == 0) continue
            common(sign)
            glUniform4f(loc(sign, "u_sign"), g.z, 0.40f, 0.40f / g.aspect, vis)
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, g.tex)
            glUniform1i(loc(sign, "u_tex"), 1)
            glBindVertexArray(vaoStreaks)        // any array: the quad is made from the vertex number
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            glActiveTexture(GL_TEXTURE0)
        }
        glBindVertexArray(0)
        glBlendEquation(GL_FUNC_ADD)
        glDisable(GL_BLEND)
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    /** Things appear far ahead and fade out behind the room. */
    private fun fadeAt(z: Float) = smooth(LOOP - BEHIND, LOOP - BEHIND - 18f, z) * smooth(-BEHIND, -BEHIND + 10f, z)

    private companion object {
        const val LOOP = 64f
        const val BEHIND = 20f
        const val RING_GAP = 8f
        const val STRANDS = 1100
        const val STREAKS = STRANDS + 700
        const val RING_SEGS = 96
        const val LINE_STRIDE = 6
        val FULL = floatArrayOf(1f, 1f, 1f)
        /** In depth colours: the part of the strands that is drawn, and their length against the plain tunnel's. */
        const val DEPTH_KEEP = 0.5f
        const val DEPTH_LENGTH = 0.35f

        /**
         * The colour of a thing by how far it is from the eye, for ChromaDepth glasses (owner
         * 2026-11-27: "Avem ochelari ChromaDepth"), inside what the owner's pair measured (plan
         * 3d-glasses v1, 2026-11-28): the five colours the glasses put in order, each pure, red
         * nearest, then yellow, green, cyan, and blue farthest (the mixes between them read as
         * brown, not as depth, so a thing is between two only briefly); never white (it fringes),
         * never red with blue (it splits in two); and no light above the room's u_light
         * ([io.github.bogdanr.polyorama.core.stereo.Chroma.Light]): above it the lens film repeats
         * every bright edge in a row of fainter copies. Without the glasses it is a rainbow tunnel,
         * and the colour still says how near a thing is.
         */
        const val CHROMA = """
uniform vec3 u_light;
vec3 chroma(float d) {
    // 0 = as near as the tube's wall, 4 = twenty times as far
    float t = clamp(log(max(d / 1.2, 1.0)) / log(20.0), 0.0, 1.0) * 4.0;
    float i = min(floor(t), 3.0);
    float f = smoothstep(0.35, 0.65, t - i);
    vec3 a = i < 0.5 ? vec3(1.0, 0.0, 0.0) : i < 1.5 ? vec3(1.0, 1.0, 0.0) : i < 2.5 ? vec3(0.0, 1.0, 0.0) : vec3(0.0, 1.0, 1.0);
    vec3 b = i < 0.5 ? vec3(1.0, 1.0, 0.0) : i < 1.5 ? vec3(0.0, 1.0, 0.0) : i < 2.5 ? vec3(0.0, 1.0, 1.0) : vec3(0.0, 0.0, 1.0);
    return mix(a, b, f) * u_light;
}
"""

        /** A point of the tunnel's space on this wall: turned to the wall, then seen through it. */
        const val PROJECT = """
uniform mat3 u_basis;  // the picture's right, up and the way into it (Cabin.View.basis): a wall, the ceiling or the floor
uniform vec2 u_k;      // 2 / the picture's width; 2 / its height
uniform vec3 u_wall;   // the surface's distance; the picture's middle to its right and up from the point straight in front
vec4 project(vec3 p) {
    vec3 l = p * u_basis;
    return vec4((l.x * u_wall.x - u_wall.y * l.z) * u_k.x, (l.y * u_wall.x - u_wall.z * l.z) * u_k.y, 0.0, l.z);
}
"""

        const val STREAK_VS = """#version 300 es
layout(location = 0) in vec4 a_a;   // around (0..1), along, length, radius
layout(location = 1) in vec4 a_b;   // half width (radians), speed, heat, strength
uniform float u_travel;
uniform float u_speed;
uniform vec2 u_thin;   // the part of the strands that is drawn, their length (sparks: all, as they are)
$PROJECT
out vec3 v_st;     // across (-1..1), along (0 = head, 1 = tail), heat
out float v_a;
out float v_d;     // how far from the eye (tube radii)
void main() {
    float side = float(gl_VertexID & 1) * 2.0 - 1.0;
    float end = float((gl_VertexID >> 1) & 1);
    float z = mod(a_a.y - u_travel * a_b.y, 64.0) - 20.0;
    bool strand = gl_InstanceID < $STRANDS;
    float zz = z + end * a_a.z * mix(0.10, 1.0, u_speed) * (strand ? u_thin.y : 1.0);
    // Far away a strand is thinner than a pixel: there it is drawn wider and fainter instead (it would flicker).
    float far = 1.0 + 0.07 * max(zz, 0.0);
    float phi = (a_a.x + 0.0035 * zz) * 6.2831853 + side * a_b.x * far;
    vec3 q = vec3(a_a.w * cos(phi), a_a.w * sin(phi), zz);
    gl_Position = project(q);
    v_d = length(q);
    v_st = vec3(side, end, a_b.z);
    v_a = a_b.w * smoothstep(44.0, 26.0, z) * smoothstep(-20.0, -10.0, z) / far;
    if (strand && fract(float(gl_InstanceID) * 0.6180340) >= u_thin.x) v_a = 0.0;
}"""

        const val STREAK_FS = """#version 300 es
precision mediump float;
uniform vec3 u_hot;
uniform vec3 u_warm;
uniform float u_power;
uniform float u_chroma;
in vec3 v_st;
in float v_a;
in float v_d;
out vec4 o;
$CHROMA
void main() {
    float across = 1.0 - v_st.x * v_st.x;
    float along = 1.0 - v_st.y;
    float a = across * along * sqrt(along) * v_a * u_power;
    // hot in the middle of the line, its colour towards the edges; or the colour of its depth (a spark a little paler)
    vec3 c = mix(u_warm, u_hot, clamp(v_st.z + across * across * 0.6, 0.0, 1.0));
    c = mix(c, chroma(v_d), u_chroma);
    // the colours are the panel's own; only the strength is light (so a faint line keeps its colour)
    o = vec4(c * sqrt(a), 1.0);
}"""

        const val RING_VS = """#version 300 es
layout(location = 0) in vec2 a_p;   // angle, 0 = the front edge / 1 = the end of the tail
uniform vec3 u_ring;                // where along the tube, the tail's length, strength
$PROJECT
out vec3 v_st;
out float v_a;
out float v_d;
void main() {
    vec3 q = vec3(cos(a_p.x), sin(a_p.x), u_ring.x + a_p.y * u_ring.y);
    gl_Position = project(q);
    v_d = length(q);
    // a bright front edge and a short tail (v_st.y squared in the fragment shader's falloff)
    v_st = vec3(0.0, sqrt(a_p.y), 0.7);
    v_a = u_ring.z;
}"""

        const val DIAL_VS = """#version 300 es
layout(location = 0) in vec2 a_p;   // this end of the line, in the dial's plane
layout(location = 1) in vec2 a_q;   // its other end
layout(location = 2) in vec2 a_s;   // which side of the line (+-1), half width (tube radii)
uniform vec4 u_dial;                // where along the tube, turned by, scale, strength
uniform vec2 u_res;
$PROJECT
out float v_s;
out float v_px;
out float v_a;
out float v_d;
vec4 at(vec2 p) {
    float c = cos(u_dial.y), s = sin(u_dial.y);
    return project(vec3((p.x * c - p.y * s) * u_dial.z, (p.x * s + p.y * c) * u_dial.z, u_dial.x));
}
void main() {
    vec4 A = at(a_p);
    v_d = length(vec3(a_p * u_dial.z, u_dial.x));
    vec4 B = at(a_q);
    vec2 d = (B.xy / B.w - A.xy / A.w) * u_res;
    vec2 n = normalize(vec2(-d.y, d.x) + 1e-6);
    // as wide as the line really is from here, but never under a pixel and a half (it would break up)
    float px = max(1.5, a_s.y * u_wall.x * u_k.x / A.w * u_res.x * 0.5) + 1.0;
    A.xy += n * a_s.x * px * 2.0 / u_res * A.w;
    gl_Position = A;
    v_s = a_s.x;
    v_px = px;
    v_a = u_dial.w;
}"""

        const val SIGN_VS = """#version 300 es
uniform vec4 u_sign;                // where along the tube, half width, half height, strength
$PROJECT
out vec2 v_uv;
out float v_a;
out float v_d;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_d = abs(u_sign.x);
    v_uv = vec2(c.x, 1.0 - c.y);
    v_a = u_sign.w;
    // above the light at the end of the tunnel (in the middle the words would drown in it)
    gl_Position = project(vec3((c * 2.0 - 1.0) * u_sign.yz + vec2(0.0, 0.44), u_sign.x));
}"""

        const val SIGN_FS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform vec3 u_hot;
uniform float u_power;
uniform float u_chroma;
in vec2 v_uv;
in float v_a;
in float v_d;
out vec4 o;
$CHROMA
void main() {
    float a = min(1.0, texture(u_tex, v_uv).a * 1.8) * v_a * u_power;
    o = vec4(mix(u_hot, chroma(v_d), u_chroma) * a, 1.0);
}"""

        const val DIAL_FS = """#version 300 es
precision mediump float;
uniform vec3 u_hot;
uniform float u_power;
uniform float u_chroma;
in float v_s;
in float v_px;
in float v_a;
in float v_d;
out vec4 o;
$CHROMA
void main() {
    float a = clamp((1.0 - abs(v_s)) * v_px, 0.0, 1.0) * v_a * u_power;
    o = vec4(mix(u_hot, chroma(v_d), u_chroma) * sqrt(a), 1.0);
}"""
    }
}
