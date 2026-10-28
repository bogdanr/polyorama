package io.github.bogdanr.polyorama.agent.scene

import android.graphics.Bitmap
import android.opengl.GLES30.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The frame this wall really shows, as PNG (`GET /api/moods/shot`, content packs v5): what an
 * agent or the Studio looks at to check its work on the real projector. The GL thread only
 * reads the pixels after the next frame ([take]); the PNG is made on the caller's thread.
 * Nothing is kept: one request, one read.
 */
object WallShot {
    private class Ask(val maxW: Int) { val done = CompletableFuture<Grab>() }
    class Grab(val w: Int, val h: Int, val rgba: ByteBuffer)

    @Volatile private var ask: Ask? = null

    /** Called by the scene renderer after a frame, with the buffer it drew into still bound. */
    internal fun take(fbo: Int, w: Int, h: Int) {
        val a = ask ?: return
        ask = null
        if (w <= 0 || h <= 0) { a.done.completeExceptionally(IllegalStateException("no picture")); return }
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        a.done.complete(Grab(w, h, buf))
    }

    /** Waits for the next drawn frame (null when nothing draws on this wall within [timeoutMs]). */
    fun png(maxW: Int = 1280, timeoutMs: Long = 2500): ByteArray? {
        val a = Ask(maxW).also { ask = it }
        val g = try { a.done.get(timeoutMs, TimeUnit.MILLISECONDS) } catch (e: Exception) { ask = null; return null }
        val px = IntArray(g.w * g.h)
        g.rgba.position(0)
        val row = ByteArray(g.w * 4)
        for (y in 0 until g.h) {
            g.rgba.get(row)
            val o = (g.h - 1 - y) * g.w
            for (x in 0 until g.w) {
                px[o + x] = (0xFF shl 24) or ((row[x * 4].toInt() and 255) shl 16) or ((row[x * 4 + 1].toInt() and 255) shl 8) or (row[x * 4 + 2].toInt() and 255)
            }
        }
        var bmp = Bitmap.createBitmap(px, g.w, g.h, Bitmap.Config.ARGB_8888)
        if (g.w > a.maxW) {
            val s = Bitmap.createScaledBitmap(bmp, a.maxW, g.h * a.maxW / g.w, true)
            bmp.recycle(); bmp = s
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }
}
