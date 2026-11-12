package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.WallScreen
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * How much light the drawn frame sends at the wall (plan lamp-light-gate v2): the mean linear light,
 * 0 black .. 1 full white, about once a second while a scene draws with the lamp on ([WallScreen.wantsMeter]).
 * It decides whether the room's light may be measured with the lamp on ([WallScreen]).
 *
 * Never stalls the GL thread: the frame is halved on the GPU until it is small (each linear blit
 * of a halving averages exactly 2×2 pixels, so the small frame is a true box average), read into a
 * pixel buffer behind a fence, and mapped on a later frame once the GPU is done.
 * The mean is taken over the small frame's pixels through the sRGB curve (a close bound, not exact).
 */
object WallMeter {
    private const val EVERY_NS = 1_000_000_000L
    /** Halve until the frame is at most this wide (1280 -> 80, 1920 -> 120). */
    private const val SMALL_W = 120
    /** Give up after this many failed reads in a row (the frame wrapper's rule: never break the wall). */
    private const val MAX_FAILS = 5

    private var fbos = IntArray(0)
    private var texs = IntArray(0)
    private var sizes = emptyList<Pair<Int, Int>>()
    private var forW = 0
    private var forH = 0
    private var pbo = 0
    private var sync = 0L
    private var lastNs = 0L
    /** When the frame being read was taken: a read still in flight when the scene changes says nothing about the new one. */
    private var blitAtMs = 0L
    private var fails = 0
    @Volatile private var off = false

    /** sRGB code -> linear light. */
    private val lin = FloatArray(256) { i ->
        val c = i / 255.0
        (if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)).toFloat()
    }

    /** A new GL context: the old names are gone. */
    fun created() { fbos = IntArray(0); texs = IntArray(0); sizes = emptyList(); forW = 0; forH = 0; pbo = 0; sync = 0L; fails = 0 }

    /** Called by the wall's renderer after a frame is drawn into [src] ([w]×[h]). GL thread. */
    internal fun after(src: Int, w: Int, h: Int, nowNs: Long) {
        if (off || w <= 0 || h <= 0) return
        if (sync == 0L && (nowNs - lastNs < EVERY_NS || !WallScreen.wantsMeter)) return
        try {
            if (sync != 0L) { collect(); return }
            lastNs = nowNs
            blitAtMs = android.os.SystemClock.elapsedRealtime()
            start(src, w, h)
            fails = 0
        } catch (e: Throwable) {
            sync = 0L
            CrashLog.caught("wall meter", e)
            if (++fails >= MAX_FAILS) { off = true; io.github.bogdanr.polyorama.agent.AgentLog.add("wall meter: off after $fails failures") }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, src)
            glViewport(0, 0, w, h)
        }
    }

    private fun start(src: Int, w: Int, h: Int) {
        if (w != forW || h != forH) build(w, h)
        var rw = w; var rh = h
        glBindFramebuffer(GL_READ_FRAMEBUFFER, src)
        for (i in fbos.indices) {
            val (dw, dh) = sizes[i]
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbos[i])
            glBlitFramebuffer(0, 0, rw, rh, 0, 0, dw, dh, GL_COLOR_BUFFER_BIT, GL_LINEAR)
            glBindFramebuffer(GL_READ_FRAMEBUFFER, fbos[i])
            rw = dw; rh = dh
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo)
        glReadPixels(0, 0, rw, rh, GL_RGBA, GL_UNSIGNED_BYTE, 0)
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        sync = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        glGetError().let { if (it != GL_NO_ERROR) error("GL error 0x%x".format(it)) }
    }

    /** The read is mapped only once the GPU signalled it: no wait. */
    private fun collect() {
        val r = glClientWaitSync(sync, 0, 0)
        if (r == GL_TIMEOUT_EXPIRED) return
        glDeleteSync(sync); sync = 0L
        if (r == GL_WAIT_FAILED) error("fence wait failed")
        val (rw, rh) = sizes.last()
        val n = rw * rh
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo)
        val b = (glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, n * 4, GL_MAP_READ_BIT) as? ByteBuffer)
        if (b == null) { glBindBuffer(GL_PIXEL_PACK_BUFFER, 0); error("map failed") }
        b.order(ByteOrder.nativeOrder())
        var sum = 0.0
        for (i in 0 until n) {
            val o = i * 4
            sum += 0.2126 * lin[b.get(o).toInt() and 255] + 0.7152 * lin[b.get(o + 1).toInt() and 255] + 0.0722 * lin[b.get(o + 2).toInt() and 255]
        }
        glUnmapBuffer(GL_PIXEL_PACK_BUFFER)
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        WallScreen.meter(sum / n, blitAtMs)
    }

    private fun build(w: Int, h: Int) {
        if (fbos.isNotEmpty()) { glDeleteFramebuffers(fbos.size, fbos, 0); glDeleteTextures(texs.size, texs, 0) }
        if (pbo != 0) glDeleteBuffers(1, intArrayOf(pbo), 0)
        val s = mutableListOf<Pair<Int, Int>>()
        var cw = w; var ch = h
        while (cw > SMALL_W) { cw = maxOf(1, cw / 2); ch = maxOf(1, ch / 2); s += cw to ch }
        if (s.isEmpty()) s += cw to ch
        sizes = s
        fbos = IntArray(s.size).also { glGenFramebuffers(it.size, it, 0) }
        texs = IntArray(s.size).also { glGenTextures(it.size, it, 0) }
        for (i in s.indices) {
            glBindTexture(GL_TEXTURE_2D, texs[i])
            glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, s[i].first, s[i].second)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glBindFramebuffer(GL_FRAMEBUFFER, fbos[i])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texs[i], 0)
        }
        glBindTexture(GL_TEXTURE_2D, 0)
        val (rw, rh) = s.last()
        pbo = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo)
        glBufferData(GL_PIXEL_PACK_BUFFER, rw * rh * 4, null, GL_STREAM_READ)
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        forW = w; forH = h
    }
}
