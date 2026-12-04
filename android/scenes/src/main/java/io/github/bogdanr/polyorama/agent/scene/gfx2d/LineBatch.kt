package io.github.bogdanr.polyorama.agent.scene.gfx2d

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Crisp solid lines for the wall (plan VMS-1 v1, 6.8): one instanced quad per segment, lit by the
 * exact distance to the segment, so caps and joins are round and the edge is 1 px wide. No MSAA
 * and no blur: the scene surface has neither, and the design system wants neither.
 *
 * Coordinates are design px (1280 x 720, y down) with a depth z for the harmonic turn: [View.yaw]
 * shears x by z, which is an orthographic turn about a vertical axis. Widths are design px too and
 * never go below 3 px on the panel, whatever the scale.
 *
 * Overlapping segments of one polyline must not add up, so the batch blends with MAX: a stroke
 * is as bright as its brightest part. That is right on black, the only background we draw on.
 */
class LineBatch(private val maxSegments: Int) {
    /** How design px land on the draw target: one uniform scale, centred (letterboxed). */
    class View {
        var targetW = 1; var targetH = 1
        var scale = 1f; var offX = 0f; var offY = 0f
        /** The turn: cos, sin of the yaw, the x it turns about, and how much depth lifts a line. */
        var yawCos = 1f; var yawSin = 0f; var pivotX = 0f; var lift = 0f

        /** Fits a [designW] x [designH] frame into a [w] x [h] target. */
        fun fit(w: Int, h: Int, designW: Float, designH: Float) {
            targetW = w; targetH = h
            scale = minOf(w / designW, h / designH)
            offX = (w - designW * scale) / 2f
            offY = (h - designH * scale) / 2f
        }
    }

    private var prog = 0
    private var vao = 0
    private var quad = 0
    private var inst = 0
    private var uRes = 0
    private var uView = 0
    private var uYaw = 0
    private val buf: ByteBuffer = ByteBuffer.allocateDirect(maxSegments * STRIDE).order(ByteOrder.nativeOrder())
    /** Segments added since [begin]. */
    var count = 0
        private set

    /** On every new GL context: the old names died with the old context, so nothing is deleted. */
    fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uView = glGetUniformLocation(prog, "u_view")
        uYaw = glGetUniformLocation(prog, "u_yaw")
        val ids = IntArray(2)
        glGenBuffers(2, ids, 0); quad = ids[0]; inst = ids[1]
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, quad)
        val q = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(0f, -1f, 0f, 1f, 1f, -1f, 1f, 1f)).also { it.position(0) }
        glBufferData(GL_ARRAY_BUFFER, 8 * 4, q, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        glBindBuffer(GL_ARRAY_BUFFER, inst)
        glBufferData(GL_ARRAY_BUFFER, maxSegments * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 3, GL_FLOAT, false, STRIDE, 0)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 3, GL_FLOAT, false, STRIDE, 12)
        glEnableVertexAttribArray(3); glVertexAttribPointer(3, 1, GL_FLOAT, false, STRIDE, 24)
        glEnableVertexAttribArray(4); glVertexAttribPointer(4, 4, GL_UNSIGNED_BYTE, true, STRIDE, 28)
        for (a in 1..4) glVertexAttribDivisor(a, 1)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    fun begin() { buf.clear(); count = 0 }

    /**
     * Dims the colours of the first [n] shapes added since [begin] to [k] of their brightness (0..1): a picture made quieter
     * under something drawn over it (the blend keeps the brightest, so a dark card cannot cover it).
     */
    fun dim(n: Int, k: Float) {
        val f = k.coerceIn(0f, 1f)
        if (f >= 1f) return
        for (i in 0 until minOf(n, count)) {
            val o = i * STRIDE + 28
            for (c in 0 until 3) buf.put(o + c, ((buf.get(o + c).toInt() and 255) * f).toInt().toByte())
        }
    }

    /** One segment from a to b, [width] design px wide, in [argb]. Dropped when the batch is full. */
    fun seg(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, width: Float, argb: Int) {
        if (count >= maxSegments) return
        buf.putFloat(ax).putFloat(ay).putFloat(az).putFloat(bx).putFloat(by).putFloat(bz).putFloat(width / 2f)
        buf.put((argb shr 16).toByte()).put((argb shr 8).toByte()).put(argb.toByte()).put((argb ushr 24).toByte())
        count++
    }

    /** The first [n] points of [xs], [ys] joined up, all at depth [z]. */
    fun polyline(xs: FloatArray, ys: FloatArray, n: Int, z: Float, width: Float, argb: Int) {
        for (i in 1 until n) seg(xs[i - 1], ys[i - 1], z, xs[i], ys[i], z, width, argb)
    }

    /** Draws what was added since [begin]; leaves blending off and the default blend equation. */
    fun draw(v: View) {
        if (count == 0 || prog == 0) return
        buf.flip()
        glUseProgram(prog)
        glUniform2f(uRes, v.targetW.toFloat(), v.targetH.toFloat())
        glUniform3f(uView, v.scale, v.offX, v.offY)
        glUniform4f(uYaw, v.yawCos, v.yawSin, v.pivotX, v.lift)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, inst)
        // A fresh store each frame, so the driver never waits for the last frame's draw to finish.
        glBufferData(GL_ARRAY_BUFFER, maxSegments * STRIDE, null, GL_STREAM_DRAW)
        glBufferSubData(GL_ARRAY_BUFFER, 0, count * STRIDE, buf)
        glEnable(GL_BLEND)
        glBlendEquation(GL_MAX)
        glBlendFunc(GL_ONE, GL_ONE)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count)
        glBlendEquation(GL_FUNC_ADD)
        glDisable(GL_BLEND)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    companion object {
        /** a.xyz, b.xyz, half width, RGBA8. */
        const val STRIDE = 32
        /** Half of the 3 px minimum stroke the design system asks for on the panel. */
        const val MIN_HALF_PX = 1.5f

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_q;
layout(location = 1) in vec3 a_a;
layout(location = 2) in vec3 a_b;
layout(location = 3) in float a_hw;
layout(location = 4) in vec4 a_col;
uniform vec2 u_res;
uniform vec3 u_view;
uniform vec4 u_yaw;
out highp vec2 v_l;
flat out highp float v_len;
flat out highp float v_hw;
flat out lowp vec4 v_col;
vec2 px(vec3 p) {
    float x = u_yaw.z + (p.x - u_yaw.z) * u_yaw.x + p.z * u_yaw.y;
    return vec2(x, p.y - p.z * u_yaw.w) * u_view.x + u_view.yz;
}
void main() {
    vec2 a = px(a_a);
    vec2 b = px(a_b);
    vec2 d = b - a;
    float len = length(d);
    vec2 dir = len > 0.0001 ? d / len : vec2(1.0, 0.0);
    vec2 nrm = vec2(-dir.y, dir.x);
    float hw = max(a_hw * u_view.x, $MIN_HALF_PX);
    float ext = hw + 1.0;
    float along = mix(-ext, len + ext, a_q.x);
    float across = a_q.y * ext;
    vec2 p = a + dir * along + nrm * across;
    v_l = vec2(along, across);
    v_len = len;
    v_hw = hw;
    v_col = a_col;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""

        /** Distance to the segment (a capsule), 1 px edge, premultiplied. */
        const val FS = """#version 300 es
precision highp float;
in highp vec2 v_l;
flat in highp float v_len;
flat in highp float v_hw;
flat in lowp vec4 v_col;
out vec4 o;
void main() {
    float dx = v_l.x - clamp(v_l.x, 0.0, v_len);
    float cov = clamp(v_hw - length(vec2(dx, v_l.y)) + 0.5, 0.0, 1.0) * v_col.a;
    if (cov < 0.004) discard;
    o = vec4(v_col.rgb * cov, cov);
}"""
    }
}
