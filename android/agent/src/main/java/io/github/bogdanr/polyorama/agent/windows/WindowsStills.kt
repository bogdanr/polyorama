package io.github.bogdanr.polyorama.agent.windows

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.os.Handler
import android.view.Surface
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.windows.Source
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A still of any camera, for the web page's thumbnails (owner 2026-12-12: the cameras that are not the NVR's had none).
 * The stream plays for a moment into a texture of an off-screen GL context of its own, its first picture is read back
 * and kept as a JPEG for [KEEP_MS]. One at a time (a decoder each); sound off.
 */
object WindowsStills {
    private const val KEEP_MS = 10 * 60_000L
    private const val WAIT_MS = 20_000L
    private const val W = 480
    private val lock = Any()

    private fun file(ctx: Context, id: String) = File(ctx.filesDir, "windows/stills2/$id.jpg")

    /** The camera's still: kept, or grabbed now (up to ~20 s). Null when the stream gave no picture and none is kept. */
    fun jpeg(ctx: Context, src: Source): ByteArray? {
        val f = file(ctx, src.id)
        if (f.isFile && System.currentTimeMillis() - f.lastModified() < KEEP_MS) return f.readBytes()
        synchronized(lock) {
            if (f.isFile && System.currentTimeMillis() - f.lastModified() < KEEP_MS) return f.readBytes()
            val b = try { grab(ctx, src) } catch (e: Exception) {
                AgentLog.add("windows: still of ${src.id}: ${e.javaClass.simpleName}: ${e.message}"); null
            }
            if (b == null) return f.takeIf { it.isFile }?.readBytes()
            f.parentFile?.mkdirs()
            f.writeBytes(b)
            return b
        }
    }

    private const val VS = """#version 300 es
        uniform mat4 u_st;
        out vec2 v_uv;
        const vec2 C[4] = vec2[4](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0));
        void main() {
            vec2 c = C[gl_VertexID];
            gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
            // Read back bottom row first into a bitmap's top row: the picture's top (v = 1 in the decoder's texture) goes there.
            v_uv = (u_st * vec4(c.x, 1.0 - c.y, 0.0, 1.0)).xy;
        }"""
    private const val FS = """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision mediump float;
        in vec2 v_uv;
        uniform samplerExternalOES u_tex;
        out vec4 o;
        void main() { o = vec4(texture(u_tex, v_uv).rgb, 1.0); }"""

    private fun grab(ctx: Context, src: Source): ByteArray? {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(dpy, IntArray(2), 0, IntArray(2), 1)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40 /* ES3 */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val cfg = cfgs[0] ?: throw IllegalStateException("no EGL config")
        val egl = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val pb = EGL14.eglCreatePbufferSurface(dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, pb, pb, egl)
        val tex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        val st = SurfaceTexture(tex)
        val surface = Surface(st)
        val first = CountDownLatch(1)
        st.setOnFrameAvailableListener({ first.countDown() }, Handler(LiveFeed.sharedLooper()))
        val feed = LiveFeed(ctx, src, main = false)
        try {
            feed.start(surface)
            if (!first.await(WAIT_MS, TimeUnit.MILLISECONDS)) { AgentLog.add("windows: still of ${src.id}: no picture in ${WAIT_MS / 1000} s (${feed.error.ifEmpty { feed.state }})"); return null }
            // The first picture of a stream is often a decoder's blank one: take one a moment after it is shown.
            val until = System.currentTimeMillis() + 3000
            while (!feed.showing && System.currentTimeMillis() < until) Thread.sleep(50)
            Thread.sleep(600)
            st.updateTexImage()
            val m = FloatArray(16); st.getTransformMatrix(m)
            val h = if (feed.videoW > 0 && feed.videoH > 0) (W * feed.videoH / feed.videoW).coerceIn(90, 480) and 1.inv() else 270
            val out = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, out)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, W, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            val fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, out, 0)
            glViewport(0, 0, W, h)
            val prog = io.github.bogdanr.polyorama.agent.scene.Gl.program(VS, FS)
            val vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
            glUseProgram(prog); glBindVertexArray(vao)
            glUniformMatrix4fv(glGetUniformLocation(prog, "u_st"), 1, false, m, 0)
            glActiveTexture(GL_TEXTURE0); glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            glUniform1i(glGetUniformLocation(prog, "u_tex"), 0)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            val buf = ByteBuffer.allocateDirect(W * h * 4).order(ByteOrder.nativeOrder())
            glReadPixels(0, 0, W, h, GL_RGBA, GL_UNSIGNED_BYTE, buf)
            val e = glGetError()
            if (e != GL_NO_ERROR) AgentLog.add("windows: still of ${src.id}: GL error $e")
            glDeleteProgram(prog); glDeleteVertexArrays(1, intArrayOf(vao), 0)
            glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteTextures(1, intArrayOf(out), 0)
            // A picture with nothing in it (black, one colour): not a still; asked again next time.
            var lo = 255; var hi = 0
            var i = 0
            while (i < W * h * 4) { val v = buf.get(i).toInt() and 0xFF; if (v < lo) lo = v; if (v > hi) hi = v; i += 4 * 37 }
            if (hi - lo < 12) { AgentLog.add("windows: still of ${src.id}: an empty picture (levels $lo..$hi)"); return null }
            val bmp = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
            buf.rewind(); bmp.copyPixelsFromBuffer(buf)
            val o = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, o)
            bmp.recycle()
            return o.toByteArray()
        } finally {
            feed.close()
            // The player lets go of the surface on its own thread first, as the scene does.
            Handler(LiveFeed.sharedLooper()).post { try { surface.release(); st.release() } catch (e: Exception) {} }
            glDeleteTextures(1, intArrayOf(tex), 0)
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(dpy, pb)
            EGL14.eglDestroyContext(dpy, egl)
        }
    }
}
