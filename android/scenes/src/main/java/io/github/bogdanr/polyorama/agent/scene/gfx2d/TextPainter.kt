package io.github.bogdanr.polyorama.agent.scene.gfx2d

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.scene.Gl
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Words on the scene surface, where no view can sit on top (plan VMS-1 v1, 6.8): each string is drawn
 * once with the system's light typeface at its exact pixel size, kept as a texture, and placed 1:1 so
 * it stays sharp. A picture has a dozen strings and they change rarely (a value while it is being
 * set); the least recently used are dropped beyond [KEEP].
 */
class TextPainter {
    private class Entry(val tex: Int, val w: Int, val h: Int, val ascent: Int, var used: Long)

    private val cache = HashMap<String, Entry>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); color = Color.WHITE }
    private var prog = 0
    private var vao = 0
    private var quad = 0
    private var uRes = 0
    private var uRect = 0
    private var uCol = 0
    private var tick = 0L

    /** On every new GL context: the old textures died with the old context. */
    fun created() {
        cache.clear()
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uRect = glGetUniformLocation(prog, "u_rect")
        uCol = glGetUniformLocation(prog, "u_col")
        val ids = IntArray(1)
        glGenBuffers(1, ids, 0); quad = ids[0]
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, quad)
        val q = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(0f, 0f, 0f, 1f, 1f, 0f, 1f, 1f)).also { it.position(0) }
        glBufferData(GL_ARRAY_BUFFER, 8 * 4, q, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    /** One string: [x], [y] is its baseline in target px; [align] 0 left, 1 centre, 2 right; [sizePx] the letter size. */
    fun draw(text: String, x: Float, y: Float, sizePx: Int, argb: Int, align: Int, targetW: Int, targetH: Int) {
        if (prog == 0 || text.isEmpty() || sizePx < 4) return
        val e = entry(text, sizePx) ?: return
        e.used = ++tick
        val left = Math.round(when (align) { 1 -> x - e.w / 2f; 2 -> x - e.w; else -> x })
        val top = Math.round(y) - e.ascent
        glUseProgram(prog)
        glUniform2f(uRes, targetW.toFloat(), targetH.toFloat())
        glUniform4f(uRect, left.toFloat(), top.toFloat(), e.w.toFloat(), e.h.toFloat())
        glUniform4f(uCol, Color.red(argb) / 255f, Color.green(argb) / 255f, Color.blue(argb) / 255f, 1f)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, e.tex)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        glBindTexture(GL_TEXTURE_2D, 0)
    }

    private fun entry(text: String, sizePx: Int): Entry? {
        val key = "$sizePx|$text"
        cache[key]?.let { return it }
        paint.textSize = sizePx.toFloat()
        val fm = paint.fontMetricsInt
        val w = Math.ceil(paint.measureText(text).toDouble()).toInt() + 2
        val h = fm.descent - fm.ascent + 2
        if (w <= 2 || w > 2048 || h > 512) return null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        Canvas(bmp).drawText(text, 1f, (1 - fm.ascent).toFloat(), paint)
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(GL_TEXTURE_2D, ids[0])
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        bmp.recycle()
        if (cache.size >= KEEP) {
            val old = cache.entries.minByOrNull { it.value.used }
            if (old != null) { glDeleteTextures(1, intArrayOf(old.value.tex), 0); cache.remove(old.key) }
        }
        return Entry(ids[0], w, h, 1 - fm.ascent, tick).also { cache[key] = it }
    }

    companion object {
        /** (The pad's instructions are the frame with most words: about 75.) */
        const val KEEP = 112
        const val VS = """#version 300 es
layout(location = 0) in vec2 a_q;
uniform vec2 u_res;
uniform vec4 u_rect;
out vec2 v_uv;
void main() {
    v_uv = a_q;
    vec2 p = u_rect.xy + a_q * u_rect.zw;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""
        const val FS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform vec4 u_col;
in vec2 v_uv;
out vec4 o;
void main() {
    float a = texture(u_tex, v_uv).a;
    o = vec4(u_col.rgb * a, a);
}"""
    }
}
