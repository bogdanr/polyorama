package io.github.bogdanr.polyorama.agent.scene.gfx2d

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Many small square points in one draw call (the sand of VMS-1's back walls: thousands of grains a frame). A point is
 * three numbers in [data]: x, y in design px and how far it is between the two colours of the batch (0 = [draw]'s
 * `rest`, 1 = its `air`). Whoever fills it writes [data] and [count] directly: one copy to the GPU, no call per point.
 */
class PointBatch(val max: Int) {
    val data = FloatArray(max * 3)
    var count = 0
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(max * 12).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var uRes = 0
    private var uView = 0
    private var uSize = 0
    private var uRest = 0
    private var uAir = 0
    private val airs = FloatArray(3 * AIRS)

    fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res"); uView = glGetUniformLocation(prog, "u_view"); uSize = glGetUniformLocation(prog, "u_size")
        uRest = glGetUniformLocation(prog, "u_rest"); uAir = glGetUniformLocation(prog, "u_air")
        val ids = IntArray(1)
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, max * 12, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    fun begin() { count = 0 }

    /** Draws the points [size] design px across, each by its third number, `k + up`: [rest]'s colour (ARGB) lying (up = 0), one of the three [air] colours, `k`, and larger the higher it flies (up towards 1); under zero, the same as the dim trail of a point. */
    fun draw(v: LineBatch.View, size: Float, rest: Int, air: IntArray) {
        val n = minOf(count, max)
        if (n == 0 || prog == 0) return
        buf.clear(); buf.put(data, 0, n * 3); buf.flip()
        glUseProgram(prog)
        glUniform2f(uRes, v.targetW.toFloat(), v.targetH.toFloat())
        glUniform3f(uView, v.scale, v.offX, v.offY)
        glUniform1f(uSize, maxOf(1.5f, size * v.scale))
        glUniform3f(uRest, (rest shr 16 and 255) / 255f, (rest shr 8 and 255) / 255f, (rest and 255) / 255f)
        for (k in 0 until AIRS) { val c = air[k % air.size]; airs[3 * k] = (c shr 16 and 255) / 255f; airs[3 * k + 1] = (c shr 8 and 255) / 255f; airs[3 * k + 2] = (c and 255) / 255f }
        glUniform3fv(uAir, AIRS, airs, 0)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, max * 12, null, GL_STREAM_DRAW)
        glBufferSubData(GL_ARRAY_BUFFER, 0, n * 12, buf)
        glEnable(GL_BLEND)
        glBlendEquation(GL_MAX)
        glBlendFunc(GL_ONE, GL_ONE)
        glDrawArrays(GL_POINTS, 0, n)
        glBlendEquation(GL_FUNC_ADD)
        glDisable(GL_BLEND)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    companion object {
        const val AIRS = 3
        const val VS = """#version 300 es
layout(location = 0) in vec3 a_p;
uniform vec2 u_res;
uniform vec3 u_view;
uniform float u_size;
uniform vec3 u_rest;
uniform vec3 u_air[3];
flat out lowp vec3 v_col;
void main() {
    vec2 p = a_p.xy * u_view.x + u_view.yz;
    float t = abs(a_p.z);
    int k = int(min(t, 2.5));
    float up = clamp(fract(t) * 1.02, 0.0, 1.0);
    bool trail = a_p.z < 0.0;
    v_col = mix(u_rest, u_air[k], min(1.0, up * 3.0)) * (trail ? 0.45 : 1.0);
    gl_PointSize = u_size * (trail ? 0.8 : 1.0 + 0.55 * up);
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision mediump float;
flat in lowp vec3 v_col;
out vec4 o;
void main() { o = vec4(v_col, 1.0); }"""
    }
}
