package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*

/**
 * Crossfade between scenes (content packs v5). On a switch the outgoing scene draws one last
 * frame into a buffer ([capture]); that picture is then laid over the new scene with a falling
 * alpha ([draw]) for [DURATION_MS].
 *
 * Timed on the shared show clock from the new scene's start, so every wall fades together. If
 * the new scene isn't ready yet (a mood loading its pack) the old picture holds at full strength
 * and the fade starts when it is: a switch never shows black or a half-loaded frame.
 *
 * Cost: one full-screen textured quad while fading, one panel-size buffer only during the fade.
 */
class SceneFade {
    private var prog = 0
    private var uTex = 0
    private var uK = 0
    private var fbo = 0
    private var tex = 0
    private var fw = 0
    private var fh = 0
    private var startMs = 0L
    private var readyMs = -1L

    val active get() = fbo != 0 && startMs != 0L

    fun created() {
        fbo = 0; tex = 0; fw = 0; fh = 0; startMs = 0L
        prog = Gl.program(VS, FS)
        uTex = glGetUniformLocation(prog, "u_tex")
        uK = glGetUniformLocation(prog, "u_k")
    }

    /** Runs [drawOld] into the fade buffer ([w] x [h], the draw target's size). */
    fun capture(w: Int, h: Int, drawOld: () -> Unit) {
        if (fbo == 0) {
            fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            tex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        }
        if (w != fw || h != fh) {
            glBindTexture(GL_TEXTURE_2D, tex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
            fw = w; fh = h
        }
        val pf = Gl.target
        val pw = Gl.targetW
        val ph = Gl.targetH
        Gl.target(fbo, w, h)
        Gl.bindTarget()
        glClear(GL_COLOR_BUFFER_BIT)
        try { drawOld() } catch (e: Exception) { SceneStats.err("fade: ${e.message}") }
        Gl.target(pf, pw, ph)
        Gl.bindTarget()
    }

    /** Starts the fade for a new scene that started at show time [t0Ms]. */
    fun start(t0Ms: Long) {
        startMs = if (t0Ms > 0) t0Ms else 1L
        readyMs = -1L
    }

    /**
     * Strength of the old picture now: 1 until the new scene is [ready], then falling to 0 over
     * [DURATION_MS] counted from max(the scene's shared start, the moment it was ready here).
     */
    fun alpha(nowMs: Long, ready: Boolean): Float {
        if (!ready) return 1f
        if (readyMs < 0) readyMs = nowMs
        val from = maxOf(startMs, readyMs)
        val x = ((nowMs - from).toFloat() / DURATION_MS).coerceIn(0f, 1f)
        if (x >= 1f) { cancel(); return 0f }
        // Ease in-out: no visible "step" at either end.
        return 1f - x * x * (3f - 2f * x)
    }

    /** Lays the old picture over the bound target at strength [k]. */
    fun draw(k: Float) {
        if (k <= 0f || fbo == 0 || fw != Gl.targetW || fh != Gl.targetH) return
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(prog)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(uTex, 0)
        glUniform1f(uK, k)
        glBindVertexArray(0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisable(GL_BLEND)
    }

    /** Ends the fade and frees the buffer (8 MB at 1080p). */
    fun cancel() {
        startMs = 0L
        if (fbo != 0) {
            glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            glDeleteTextures(1, intArrayOf(tex), 0)
        }
        fbo = 0; tex = 0; fw = 0; fh = 0
    }

    companion object {
        const val DURATION_MS = 1500L

        private const val VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""
        private const val FS = """#version 300 es
precision mediump float;
in vec2 v_uv;
uniform sampler2D u_tex;
uniform float u_k;
out vec4 o;
void main() { o = vec4(texture(u_tex, v_uv).rgb, u_k); }"""
    }
}
