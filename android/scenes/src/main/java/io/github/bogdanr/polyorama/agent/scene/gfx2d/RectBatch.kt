package io.github.bogdanr.polyorama.agent.scene.gfx2d

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Crisp solid boxes, discs and rings (plan VMS-1 v1, 6.8): one instanced quad each, lit by the
 * exact distance to a rounded box, 1 px edge. A box whose radius is half its size is a disc; with a
 * stroke it is a ring. Same coordinates, view and MAX blending as [LineBatch].
 */
class RectBatch(private val max: Int) {
    private var prog = 0
    private var vao = 0
    private var quad = 0
    private var inst = 0
    private var uRes = 0
    private var uView = 0
    private val buf: ByteBuffer = ByteBuffer.allocateDirect(max * STRIDE).order(ByteOrder.nativeOrder())
    var count = 0
        private set

    fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uView = glGetUniformLocation(prog, "u_view")
        val ids = IntArray(2)
        glGenBuffers(2, ids, 0); quad = ids[0]; inst = ids[1]
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, quad)
        val q = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f)).also { it.position(0) }
        glBufferData(GL_ARRAY_BUFFER, 8 * 4, q, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        glBindBuffer(GL_ARRAY_BUFFER, inst)
        glBufferData(GL_ARRAY_BUFFER, max * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE, 0)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 2, GL_FLOAT, false, STRIDE, 16)
        glEnableVertexAttribArray(3); glVertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, true, STRIDE, 24)
        for (a in 1..3) glVertexAttribDivisor(a, 1)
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
            val o = i * STRIDE + 24
            for (c in 0 until 3) buf.put(o + c, ((buf.get(o + c).toInt() and 255) * f).toInt().toByte())
        }
    }

    /** A box centred at (cx, cy), [w] by [h] design px, corners rounded by [radius]; [stroke] > 0 draws only its outline. */
    fun box(cx: Float, cy: Float, w: Float, h: Float, radius: Float, argb: Int, stroke: Float = 0f) {
        if (count >= max) return
        buf.putFloat(cx).putFloat(cy).putFloat(w / 2f).putFloat(h / 2f).putFloat(radius).putFloat(stroke)
        buf.put((argb shr 16).toByte()).put((argb shr 8).toByte()).put(argb.toByte()).put((argb ushr 24).toByte())
        count++
    }

    /** A box given by its corner (x, y). */
    fun rect(x: Float, y: Float, w: Float, h: Float, radius: Float, argb: Int) = box(x + w / 2f, y + h / 2f, w, h, radius, argb)

    fun disc(cx: Float, cy: Float, r: Float, argb: Int) = box(cx, cy, 2 * r, 2 * r, r, argb)

    fun ring(cx: Float, cy: Float, r: Float, stroke: Float, argb: Int) = box(cx, cy, 2 * r, 2 * r, r, argb, stroke)

    fun draw(v: LineBatch.View) {
        if (count == 0 || prog == 0) return
        buf.flip()
        glUseProgram(prog)
        glUniform2f(uRes, v.targetW.toFloat(), v.targetH.toFloat())
        glUniform3f(uView, v.scale, v.offX, v.offY)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, inst)
        glBufferData(GL_ARRAY_BUFFER, max * STRIDE, null, GL_STREAM_DRAW)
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
        /** centre.xy, half size.xy, radius, stroke, RGBA8. */
        const val STRIDE = 28

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_q;
layout(location = 1) in vec4 a_box;
layout(location = 2) in vec2 a_rs;
layout(location = 3) in vec4 a_col;
uniform vec2 u_res;
uniform vec3 u_view;
out highp vec2 v_p;
flat out highp vec2 v_half;
flat out highp vec2 v_rs;
flat out lowp vec4 v_col;
void main() {
    vec2 c = a_box.xy * u_view.x + u_view.yz;
    vec2 hs = max(a_box.zw * u_view.x, vec2(0.75));   // "half" is a reserved word in GLSL ES
    v_p = a_q * (hs + 1.0);
    v_half = hs;
    v_rs = vec2(min(a_rs.x * u_view.x, min(hs.x, hs.y)), a_rs.y * u_view.x);
    v_col = a_col;
    vec2 p = c + v_p;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in highp vec2 v_p;
flat in highp vec2 v_half;
flat in highp vec2 v_rs;
flat in lowp vec4 v_col;
out vec4 o;
void main() {
    vec2 q = abs(v_p) - (v_half - v_rs.x);
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - v_rs.x;
    float cov = v_rs.y > 0.0 ? clamp(v_rs.y * 0.5 + 0.5 - abs(d + v_rs.y * 0.5), 0.0, 1.0) : clamp(0.5 - d, 0.0, 1.0);
    cov *= v_col.a;
    if (cov < 0.004) discard;
    o = vec4(v_col.rgb * cov, cov);
}"""
    }
}
