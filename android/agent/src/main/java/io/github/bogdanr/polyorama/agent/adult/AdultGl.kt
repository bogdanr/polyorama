package io.github.bogdanr.polyorama.agent.adult

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.hypot

/**
 * GL resources of [AdultDraw]: programs, the body fields (the Kinect grid made smooth on the
 * GPU), the low-res backdrop buffer and a batch of soft glows. One per context.
 */
internal class AdultGl {
    var progBlur = 0; var progBlit = 0; var progVig = 0; var progBack = 0
    var progEmbers = 0; var progSkin = 0; var progGlow = 0
    private var quadVao = 0
    private var glowVao = 0; private var glowVbo = 0
    private var labelTex = 0; private var labelW = 0; private var labelH = 0
    var rampTex = 0; private set
    /** Fields: tmp, narrow, wide (FIELD_W x FIELD_H). */
    private val fTex = IntArray(3); private val fFbo = IntArray(3)
    val narrow get() = fTex[1]
    val wide get() = fTex[2]
    private var backTex = 0; private var backFbo = 0; private var backW = 0; private var backH = 0
    private var rampKey = ""
    /** Uniform locations per program (a JNI call and a driver lookup each, otherwise). */
    private val uniforms = HashMap<Int, HashMap<String, Int>>()

    fun u(prog: Int, name: String): Int =
        uniforms.getOrPut(prog) { HashMap() }.getOrPut(name) { glGetUniformLocation(prog, name) }

    fun created() {
        uniforms.clear()
        progBlur = Gl.program(AdultShaders.QUAD_VS, AdultShaders.BLUR_FS)
        progBlit = Gl.program(AdultShaders.QUAD_VS, AdultShaders.BLIT_FS)
        progVig = Gl.program(AdultShaders.QUAD_VS, AdultShaders.VIGNETTE_FS)
        progBack = Gl.program(AdultShaders.QUAD_VS, AdultShaders.BACK_FS)
        progEmbers = Gl.program(AdultShaders.QUAD_VS, AdultShaders.EMBERS_FS)
        progSkin = Gl.program(AdultShaders.QUAD_VS, AdultShaders.SKIN_FS)
        progGlow = Gl.program(AdultShaders.GLOW_VS, AdultShaders.GLOW_FS)
        val ids = IntArray(2)
        glGenVertexArrays(2, ids, 0); quadVao = ids[0]; glowVao = ids[1]
        glGenBuffers(2, ids, 0)
        val quadVbo = ids[0]; glowVbo = ids[1]

        glBindVertexArray(quadVao)
        glBindBuffer(GL_ARRAY_BUFFER, quadVbo)
        val q = floats(8).put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).also { it.position(0) }
        glBufferData(GL_ARRAY_BUFFER, 32, q, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)

        glBindVertexArray(glowVao)
        glBindBuffer(GL_ARRAY_BUFFER, glowVbo)
        glBufferData(GL_ARRAY_BUFFER, GLOW_MAX * GLOW_STRIDE, null, GL_STREAM_DRAW)
        for (i in 0..2) glEnableVertexAttribArray(i)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, GLOW_STRIDE, 0)
        glVertexAttribPointer(1, 2, GL_FLOAT, false, GLOW_STRIDE, 8)
        glVertexAttribPointer(2, 4, GL_FLOAT, false, GLOW_STRIDE, 16)
        glBindVertexArray(0)

        labelTex = 0; labelW = 0; labelH = 0; backTex = 0; backFbo = 0; backW = 0; backH = 0
        rampTex = tex(); rampKey = ""
        for (i in 0..2) {
            fTex[i] = tex()
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, FIELD_W, FIELD_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            fFbo[i] = fbo(fTex[i])
        }
    }

    private fun tex(): Int {
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(GL_TEXTURE_2D, ids[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun fbo(t: Int): Int {
        val ids = IntArray(1)
        glGenFramebuffers(1, ids, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, ids[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t, 0)
        return ids[0]
    }

    /** The two heat ramps (A row 0, B row 1), rebuilt only when the palette (or [key]) changes. */
    fun ramp(id: String, pal: Palettes.Pair, key: String = id) {
        if (key == rampKey) return
        rampKey = key
        val b = ByteBuffer.allocateDirect(RAMP_N * 2 * 4).order(ByteOrder.nativeOrder())
        for (r in listOf(pal.a, pal.b)) for (i in 0 until RAMP_N) {
            val c = r.at(i / (RAMP_N - 1f))
            b.put(((c shr 16) and 255).toByte()).put(((c shr 8) and 255).toByte()).put((c and 255).toByte()).put(-1)
        }
        b.position(0)
        glBindTexture(GL_TEXTURE_2D, rampTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, RAMP_N, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, b)
    }

    // ---- Quad passes --------------------------------------------------------------------------

    fun quad(prog: Int, x: Float, y: Float, w: Float, h: Float, resW: Int, resH: Int, flipU: Boolean = false) {
        glUseProgram(prog)
        glUniform4f(u(prog, "u_rect"), x, y, w, h)
        glUniform2f(u(prog, "u_res"), resW.toFloat(), resH.toFloat())
        glUniform1f(u(prog, "u_flipU"), if (flipU) 1f else 0f)
        glBindVertexArray(quadVao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
    }

    fun bindTex(prog: Int, name: String, unit: Int, t: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, t)
        glUniform1i(u(prog, name), unit)
    }

    /**
     * The body grid ([rgba], [w] x [h]: r = A, g = B, b = hand heat, a = heat marks) into the
     * narrow (sigma ~1 cell: smooth outlines) and wide (sigma ~3 cells: depth, aura) fields.
     */
    fun fields(rgba: ByteBuffer, w: Int, h: Int) {
        if (labelTex == 0 || labelW != w || labelH != h) {
            if (labelTex == 0) labelTex = tex()
            glBindTexture(GL_TEXTURE_2D, labelTex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            labelW = w; labelH = h
        }
        rgba.position(0)
        glBindTexture(GL_TEXTURE_2D, labelTex)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, rgba)
        glDisable(GL_BLEND)
        glViewport(0, 0, FIELD_W, FIELD_H)
        val cu = 1f / w; val cv = 1f / h
        blur(labelTex, 0, 0.5f * cu, 0f)
        blur(fTex[0], 1, 0f, 0.5f * cv)
        blur(fTex[1], 0, 1.5f * cu, 0f)
        blur(fTex[0], 2, 0f, 1.5f * cv)
    }

    private fun blur(src: Int, dst: Int, dx: Float, dy: Float) {
        glBindFramebuffer(GL_FRAMEBUFFER, fFbo[dst])
        glUseProgram(progBlur)
        bindTex(progBlur, "u_tex", 0, src)
        glUniform2f(u(progBlur, "u_dir"), dx, dy)
        quad(progBlur, 0f, 0f, FIELD_W.toFloat(), FIELD_H.toFloat(), FIELD_W, FIELD_H)
    }

    /** The backdrop at a quarter size ([setup] sets its uniforms), then filtered up onto the target. */
    fun backdrop(w: Int, h: Int, setup: (Int) -> Unit) {
        val bw = maxOf(16, w / 4); val bh = maxOf(16, h / 4)
        if (backTex == 0 || bw != backW || bh != backH) {
            if (backTex == 0) { backTex = tex(); backFbo = 0 }
            glBindTexture(GL_TEXTURE_2D, backTex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, bw, bh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            if (backFbo == 0) backFbo = fbo(backTex)
            backW = bw; backH = bh
        }
        glDisable(GL_BLEND)
        glBindFramebuffer(GL_FRAMEBUFFER, backFbo)
        glViewport(0, 0, bw, bh)
        glUseProgram(progBack)
        bindTex(progBack, "u_ramp", 1, rampTex)
        setup(progBack)
        quad(progBack, 0f, 0f, bw.toFloat(), bh.toFloat(), bw, bh)
        Gl.bindTarget()
        glUseProgram(progBlit)
        bindTex(progBlit, "u_tex", 0, backTex)
        quad(progBlit, 0f, 0f, w.toFloat(), h.toFloat(), w, h)
    }

    fun vignette(w: Int, h: Int) {
        glEnable(GL_BLEND)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        quad(progVig, 0f, 0f, w.toFloat(), h.toFloat(), w, h)
        glDisable(GL_BLEND)
    }

    // ---- Glows (additive) ---------------------------------------------------------------------

    // Filled as a plain array and sent in one bulk copy: per-element NIO puts cost more CPU on
    // this SoC than everything the GPU does for the scene.
    private val glow: FloatBuffer = floats(GLOW_MAX * GLOW_STRIDE / 4)
    private val glowA = FloatArray(GLOW_MAX * GLOW_STRIDE / 4)
    private var nGlow = 0
    /** Target height: callers give canvas-style y (down), flipped here. */
    var th = 0f

    fun beginGlow(h: Int) { nGlow = 0; th = h.toFloat() }

    private fun v(x: Float, y: Float, lx: Float, ly: Float, r: Float, g: Float, b: Float) {
        val o = nGlow * 8
        val a = glowA
        a[o] = x; a[o + 1] = th - y; a[o + 2] = lx; a[o + 3] = ly
        a[o + 4] = r; a[o + 5] = g; a[o + 6] = b; a[o + 7] = 1f
        nGlow++
    }

    /** A soft round light: [col] (ARGB, alpha ignored) times [a] at the centre, nothing at [rad]. */
    fun disc(x: Float, y: Float, rad: Float, col: Int, a: Float) {
        if (a <= 0.004f || rad < 0.5f || nGlow + 6 > GLOW_MAX) return
        val k = a.coerceAtMost(1f) / 255f
        val r = ((col shr 16) and 255) * k; val g = ((col shr 8) and 255) * k; val b = (col and 255) * k
        v(x - rad, y - rad, -1f, -1f, r, g, b); v(x + rad, y - rad, 1f, -1f, r, g, b); v(x + rad, y + rad, 1f, 1f, r, g, b)
        v(x - rad, y - rad, -1f, -1f, r, g, b); v(x + rad, y + rad, 1f, 1f, r, g, b); v(x - rad, y + rad, -1f, 1f, r, g, b)
    }

    /** A soft line through [pts] (x, y pairs), [half] px from its centre line to nothing. */
    fun ribbon(pts: FloatArray, n: Int, half: Float, col: Int, a: Float) {
        if (a <= 0.004f || n < 2 || nGlow + 6 * (n - 1) > GLOW_MAX) return
        val k = a.coerceAtMost(1f) / 255f
        val r = ((col shr 16) and 255) * k; val g = ((col shr 8) and 255) * k; val b = (col and 255) * k
        fun nx(i: Int): FloatArray {
            val i0 = maxOf(0, i - 1); val i1 = minOf(n - 1, i + 1)
            val dx = pts[i1 * 2] - pts[i0 * 2]; val dy = pts[i1 * 2 + 1] - pts[i0 * 2 + 1]
            val l = hypot(dx, dy).coerceAtLeast(1e-3f)
            return floatArrayOf(-dy / l * half, dx / l * half)
        }
        var na = nx(0)
        for (i in 0 until n - 1) {
            val nb = nx(i + 1)
            val ax = pts[i * 2]; val ay = pts[i * 2 + 1]; val bx = pts[i * 2 + 2]; val by = pts[i * 2 + 3]
            v(ax + na[0], ay + na[1], 0f, 1f, r, g, b); v(ax - na[0], ay - na[1], 0f, -1f, r, g, b); v(bx + nb[0], by + nb[1], 0f, 1f, r, g, b)
            v(ax - na[0], ay - na[1], 0f, -1f, r, g, b); v(bx - nb[0], by - nb[1], 0f, -1f, r, g, b); v(bx + nb[0], by + nb[1], 0f, 1f, r, g, b)
            na = nb
        }
    }

    fun flushGlow(w: Int, h: Int) {
        if (nGlow == 0) return
        glow.clear(); glow.put(glowA, 0, nGlow * 8); glow.position(0)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(progGlow)
        glUniform2f(u(progGlow, "u_res"), w.toFloat(), h.toFloat())
        glBindVertexArray(glowVao)
        glBindBuffer(GL_ARRAY_BUFFER, glowVbo)
        glBufferData(GL_ARRAY_BUFFER, GLOW_MAX * GLOW_STRIDE, null, GL_STREAM_DRAW)
        glBufferSubData(GL_ARRAY_BUFFER, 0, nGlow * GLOW_STRIDE, glow)
        glDrawArrays(GL_TRIANGLES, 0, nGlow)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        nGlow = 0
    }

    companion object {
        const val FIELD_W = 160
        const val FIELD_H = 120
        const val RAMP_N = 64
        const val GLOW_STRIDE = 32
        const val GLOW_MAX = 6 * 700

        fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
