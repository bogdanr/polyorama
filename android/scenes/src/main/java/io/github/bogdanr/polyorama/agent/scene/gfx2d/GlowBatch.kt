package io.github.bogdanr.polyorama.agent.scene.gfx2d

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Discs and rings with soft edges: one instanced quad each, full colour inside, fading to black
 * over [feather] design px outside. Same coordinates, view and MAX blending as [RectBatch].
 *
 * Made for ChromaDepth glasses (owner 2026-11-28: lines "doubled 7 times"): their lens film acts
 * as a diffraction grating, so a sharp edge reaches the eye as a row of fainter copies a fixed
 * angle apart. An edge softer than that spacing makes the copies run together into one blur.
 */
class GlowBatch(private val max: Int) {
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
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 1, GL_FLOAT, false, STRIDE, 16)
        glEnableVertexAttribArray(3); glVertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, true, STRIDE, 20)
        for (a in 1..3) glVertexAttribDivisor(a, 1)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    fun begin() { buf.clear(); count = 0 }

    /** A disc of radius [r] at (cx, cy), soft over [feather] px outside it; [stroke] > 0: a ring that thick. */
    fun glow(cx: Float, cy: Float, r: Float, feather: Float, argb: Int, stroke: Float = 0f) {
        if (count >= max) return
        buf.putFloat(cx).putFloat(cy).putFloat(r).putFloat(stroke).putFloat(feather)
        buf.put((argb shr 16).toByte()).put((argb shr 8).toByte()).put(argb.toByte()).put((argb ushr 24).toByte())
        count++
    }

    /**
     * [over] = false: MAX blending, as [RectBatch]. [over] = true: each one painted over what is
     * already there (premultiplied), so a near thing drawn after a far one hides it: the caller
     * sorts far to near.
     */
    fun draw(v: LineBatch.View, over: Boolean = false) {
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
        if (over) { glBlendEquation(GL_FUNC_ADD); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) }
        else { glBlendEquation(GL_MAX); glBlendFunc(GL_ONE, GL_ONE) }
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count)
        glBlendEquation(GL_FUNC_ADD)
        glDisable(GL_BLEND)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    companion object {
        /** centre.xy, radius, stroke, feather, RGBA8. */
        const val STRIDE = 24

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_q;
layout(location = 1) in vec4 a_g;
layout(location = 2) in float a_f;
layout(location = 3) in vec4 a_col;
uniform vec2 u_res;
uniform vec3 u_view;
out highp vec2 v_p;
flat out highp vec3 v_rsf;
flat out lowp vec4 v_col;
void main() {
    vec2 c = a_g.xy * u_view.x + u_view.yz;
    float r = max(a_g.z * u_view.x, 0.75);
    float f = max(a_f * u_view.x, 0.5);
    float ext = r + f + 1.0;
    v_p = a_q * ext;
    v_rsf = vec3(r, a_g.w * u_view.x, f);
    v_col = a_col;
    vec2 p = c + v_p;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in highp vec2 v_p;
flat in highp vec3 v_rsf;
flat in lowp vec4 v_col;
out vec4 o;
void main() {
    float l = length(v_p);
    // distance outside the shape: the disc, or a ring of thickness v_rsf.y centred on the radius
    float d = v_rsf.y > 0.0 ? abs(l - v_rsf.x + v_rsf.y * 0.5) - v_rsf.y * 0.5 : l - v_rsf.x;
    float u = clamp((d + 0.5) / (v_rsf.z + 0.5), 0.0, 1.0);
    float cov = (1.0 - u) * (1.0 - u) * (1.0 + 2.0 * u);   // smooth fall to 0 at the feather's end
    cov *= v_col.a;
    if (cov < 0.004) discard;
    o = vec4(v_col.rgb * cov, cov);
}"""
    }
}
