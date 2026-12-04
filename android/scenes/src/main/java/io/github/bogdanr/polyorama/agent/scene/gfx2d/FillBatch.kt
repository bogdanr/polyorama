package io.github.bogdanr.polyorama.agent.scene.gfx2d

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Solid areas: one triangle strip of points in design px (the coordinates and view of
 * [LineBatch]), each with its colour, painted over what is already there. For a filled outline
 * (Prism's layers: the land under a crest): add the crest's point and the point below it in turn.
 * Several areas go in one strip, each started with [next]: one draw for all of them (a draw costs
 * this SoC's driver about a millisecond of the processor, 2026-12-03).
 */
class FillBatch(private val max: Int) {
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var uRes = 0
    private var uView = 0
    private val buf: ByteBuffer = ByteBuffer.allocateDirect(max * STRIDE).order(ByteOrder.nativeOrder())
    /** The points as they go to the GPU, three ints each (x, y as float bits, RGBA8), copied in one go at [draw]: a put per value cost a fifth of a frame. */
    private val staged = IntArray(max * 3)
    var count = 0
        private set

    /** On every new GL context. */
    fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uView = glGetUniformLocation(prog, "u_view")
        val ids = IntArray(1)
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, max * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, STRIDE, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, STRIDE, 8)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    fun begin() { count = 0; join = false }

    private var join = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastC = 0

    /** Starts another area in the same strip: two points that draw nothing join it to the last one. */
    fun next() {
        if (count == 0) return
        put(lastX, lastY, lastC)
        join = true
    }

    private fun put(x: Float, y: Float, argb: Int) {
        if (count >= max) return
        val o = count * 3
        staged[o] = java.lang.Float.floatToRawIntBits(x)
        staged[o + 1] = java.lang.Float.floatToRawIntBits(y)
        // bytes R, G, B, A in memory order
        staged[o + 2] = RGBA8(argb)
        count++
    }

    /** The strip's next point. Dropped when the batch is full. */
    fun point(x: Float, y: Float, argb: Int) {
        // an area that starts on an odd point would turn its triangles over: harmless, nothing is culled
        if (join) { put(x, y, argb); join = false }
        put(x, y, argb)
        lastX = x; lastY = y; lastC = argb
    }

    /** Draws the strip added since [begin] over what is there, opaque (no blending: every colour here is solid). */
    fun draw(v: LineBatch.View) {
        if (count < 3 || prog == 0) return
        buf.clear()
        buf.asIntBuffer().put(staged, 0, count * 3)
        buf.limit(count * STRIDE)
        glUseProgram(prog)
        glUniform2f(uRes, v.targetW.toFloat(), v.targetH.toFloat())
        glUniform3f(uView, v.scale, v.offX, v.offY)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        // a new store of just this size (the old one stays with the GPU until drawn): no 2 MB
        // orphan each draw, and a scene may draw several batches a frame (Prism's city: two)
        glBufferData(GL_ARRAY_BUFFER, count * STRIDE, buf, GL_STREAM_DRAW)
        glDisable(GL_BLEND)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, count)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    companion object {
        /** x, y, RGBA8. */
        const val STRIDE = 12

        private val LITTLE = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

        /** [argb] as an int whose bytes in memory are R, G, B, A. */
        fun RGBA8(argb: Int): Int {
            val r = (argb shr 16) and 0xFF; val g = (argb shr 8) and 0xFF; val b = argb and 0xFF; val a = argb ushr 24
            return if (LITTLE) r or (g shl 8) or (b shl 16) or (a shl 24) else (r shl 24) or (g shl 16) or (b shl 8) or a
        }

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_p;
layout(location = 1) in vec4 a_col;
uniform vec2 u_res;
uniform vec3 u_view;
out lowp vec4 v_col;
void main() {
    vec2 p = a_p * u_view.x + u_view.yz;
    v_col = a_col;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision mediump float;
in lowp vec4 v_col;
out vec4 o;
void main() { o = vec4(v_col.rgb * v_col.a, v_col.a); }"""
    }
}
