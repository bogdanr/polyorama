package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl

/**
 * A slowly changing disc kept in its own texture (snappy plan v1): [render] draws it there when
 * the caller says it changed, at the same sub-pixel position as on the target, and [copy] puts it
 * on the target pixel for pixel (premultiplied: the caller sets the blend). The Sun's surface
 * turns < 5 px/s on a 1080p wall, and drawing it was ~55 ms a frame there.
 */
class DiscCache {
    private var tex = 0
    private var fbo = 0
    private var size = 0
    private var prog = 0
    private var uOff = 0
    private var uRes = 0
    private var vao = 0
    var x = 0; private set
    var y = 0; private set
    private val iv = IntArray(4)

    /** Size of the square for a disc drawn on a quad [half] radii wide; 0 = too big to cache. */
    fun sizeFor(rPx: Float, half: Float): Int = (kotlin.math.ceil(2.0 * half * rPx).toInt() + 4).takeIf { it in 8..4096 } ?: 0

    /**
     * Redraws: [draw] gets the disc centre in the cache's own pixels and the cache size, and must
     * draw with the blend off (the output is stored as is).
     */
    fun render(cx: Float, cy: Float, sz: Int, draw: (Float, Float, Int) -> Unit) {
        glGetIntegerv(GL_FRAMEBUFFER_BINDING, iv, 0)
        val prev = iv[0]
        glGetIntegerv(GL_VIEWPORT, iv, 0)
        if (sz != size) alloc(sz)
        x = kotlin.math.floor(cx - sz / 2f).toInt()
        y = kotlin.math.floor(cy - sz / 2f).toInt()
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, sz, sz)
        val blend = glIsEnabled(GL_BLEND)
        glDisable(GL_BLEND)
        glClearColor(0f, 0f, 0f, 0f)
        glClear(GL_COLOR_BUFFER_BIT)
        draw(cx - x, cy - y, sz)
        glBindFramebuffer(GL_FRAMEBUFFER, prev)
        glViewport(iv[0], iv[1], iv[2], iv[3])
        if (blend) glEnable(GL_BLEND)
    }

    /** The cached disc onto a [resX] x [resY] target, at the integer offset it was drawn for. */
    fun copy(resX: Float, resY: Float) {
        if (tex == 0) return
        glUseProgram(prog)
        glUniform4f(uOff, x.toFloat(), y.toFloat(), size.toFloat(), 0f)
        glUniform2f(uRes, resX, resY)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
    }

    private fun alloc(sz: Int) {
        release()
        val t = IntArray(1)
        glGenTextures(1, t, 0); tex = t[0]
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, sz, sz)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glGenFramebuffers(1, t, 0); fbo = t[0]
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
        size = sz
        if (prog == 0) {
            prog = Gl.program(VS, FS)
            uOff = glGetUniformLocation(prog, "u_off")
            uRes = glGetUniformLocation(prog, "u_res")
            vao = Gfx.vao()
        }
    }

    /** Gives the texture back (scene stopped). GL thread. */
    fun release() {
        val live = android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT
        if (live && tex != 0) glDeleteTextures(1, intArrayOf(tex), 0)
        if (live && fbo != 0) glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        tex = 0; fbo = 0; size = 0
    }

    private companion object {
        const val VS = """#version 300 es
uniform vec4 u_off;
uniform vec2 u_res;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    gl_Position = vec4((u_off.xy + c * u_off.z) / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
uniform vec4 u_off;
uniform sampler2D u_tex;
out vec4 o;
void main() { o = texelFetch(u_tex, ivec2(gl_FragCoord.xy - u_off.xy), 0); }"""
    }
}
