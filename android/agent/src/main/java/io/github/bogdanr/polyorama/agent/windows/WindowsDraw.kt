package io.github.bogdanr.polyorama.agent.windows

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.Surface
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.core.windows.Pane
import io.github.bogdanr.polyorama.core.windows.PaneFit
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.Style
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The `windows` scene, Ferestre (plan camera-windows v1, owner 2026-12-11): this projector's windows, each a live
 * camera seen through a modern PVC window or on a monitor. Every wall draws only its own windows ([WindowsStore.here]);
 * a wall without one shows black and its lamp goes off ([SceneSnap.blank], set by the launcher).
 *
 * One player per camera on this wall ([LiveFeed]) plays into a SurfaceTexture; the picture fills its window's glass,
 * cropped round its middle, and fades up when its first frame comes. The frames are drawn in one shader each (crisp
 * edges, the design system's greys; no glow); a monitor names its camera and shows the time. One window has sound:
 * the biggest with sound on, at the scene's own `sound` setting.
 */
internal class WindowsDraw(private val ctx: Context) : SceneDraw {
    private class Feed(val key: String, val tex: Int, val st: SurfaceTexture, val surface: Surface, val live: LiveFeed) {
        val m = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        /** A new picture waits in the SurfaceTexture (set on the player thread): only then is it latched. */
        @Volatile var fresh = false
    }

    private class Tex(val id: Int, val w: Int, val h: Int, val text: String)

    private val feeds = LinkedHashMap<String, Feed>()
    /** A source's small stream picture width, once seen: a window wider than it takes the main stream. */
    private val subW = HashMap<String, Int>()
    /** Sources whose main stream would not play here: back to the small one. */
    private val mainFailed = HashSet<String>()
    private val labels = HashMap<String, Tex>()
    private var clock: Tex? = null

    private var vprog = 0; private var cprog = 0; private var tprog = 0; private var vao = 0

    override val wantFps: Int get() = 30

    override fun created() {
        // A new GL context: what the old one held is gone; the players start again into new textures.
        releaseAll(gl = false)
        vprog = Gl.program(VS_VIDEO, FS_VIDEO)
        cprog = Gl.program(VS_PX, FS_CHROME)
        tprog = Gl.program(VS_PX, FS_TEX)
        vao = Gfx.vao()
    }

    override fun stopped() {
        val gl = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        releaseAll(gl)
        status = emptyList()
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val sources = WindowsStore.sources
        val panes = WindowsStore.here().filter { it.source in sources }
        val want = LinkedHashMap<String, Pair<Source, Boolean>>()
        val keyOf = panes.map { p ->
            val src = sources.getValue(p.source)
            val r = PaneFit.rect(p, w, h)
            val main = src.id !in mainFailed && PaneFit.useMain(p, src.main.isNotEmpty(), PaneFit.glass(p, r, w).w, subW[src.id] ?: 0)
            val k = "${src.id}|${if (main) "main" else "sub"}"
            want[k] = src to main
            k
        }
        reconcile(want)
        if (panes.isEmpty() || w <= 0 || h <= 0) return 0

        val vol = when (s.def?.let { d -> runCatching { d.option(s.params, "sound") }.getOrNull() }) { "off" -> 0f; "quiet" -> 0.35f; else -> 1f }
        val voice = PaneFit.voice(panes, sources)
        val voiced = if (voice >= 0) keyOf[voice] else null
        for (f in feeds.values) f.live.volume(if (f.key == voiced) vol else 0f)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glBindVertexArray(vao)
        val now = SystemClock.elapsedRealtime()
        val scale = w / Design.W
        var n = 0
        // Full-screen windows first: framed ones sit on top of them.
        for (i in panes.indices.sortedBy { if (panes[it].style == Style.FULL) 0 else 1 }) {
            val p = panes[i]
            val src = sources.getValue(p.source)
            val f = feeds[keyOf[i]] ?: continue
            val r = PaneFit.rect(p, w, h)
            val g = PaneFit.glass(p, r, w)
            if (f.live.paused) f.live.resume()
            if (f.fresh) { f.fresh = false; try { f.st.updateTexImage(); f.st.getTransformMatrix(f.m) } catch (e: Exception) { /* not yet attached */ } }
            noteSizes(f)
            if (f.live.showing && f.live.videoW > 0) {
                val a = smooth(((now - f.live.firstFrameMs) / FADE_MS).toFloat())
                drawVideo(f, g, w, h, a)
            }
            if (p.style != Style.FULL) drawChrome(p, r, w, h)
            drawLabels(p, src, f, g, w, h, scale, now)
            n++
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        if (now - statusAt > 1000) { statusAt = now; status = feeds.values.map { it.live } }
        drawnAt = now
        watch(feeds.values.map { it.live })
        return n
    }

    // ---- players ------------------------------------------------------------------------------------------------

    private fun reconcile(want: Map<String, Pair<Source, Boolean>>) {
        for (k in feeds.keys.toList()) {
            val f = feeds.getValue(k)
            val (src, _) = want[k] ?: (null to false)
            // Gone, or its camera's address changed (edited): a new player.
            if (src == null || src != f.live.source) { release(f, gl = true); feeds.remove(k) }
        }
        for ((k, v) in want) if (k !in feeds) feeds[k] = open(k, v.first, v.second) ?: continue
    }

    private fun open(key: String, src: Source, main: Boolean): Feed? {
        val t = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        if (t == 0) return null
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        val st = SurfaceTexture(t)
        val surface = Surface(st)
        val live = LiveFeed(ctx, src, main)
        val f = Feed(key, t, st, surface, live)
        st.setOnFrameAvailableListener({ f.fresh = true }, android.os.Handler(LiveFeed.sharedLooper()))
        live.start(surface)
        AgentLog.add("windows: ${src.id}${if (main) " (main stream)" else ""} opened on this wall")
        return f
    }

    /** The small stream's size decides the main one; a main stream that keeps failing gives way to the small one. */
    private fun noteSizes(f: Feed) {
        val id = f.live.source.id
        if (!f.live.main && f.live.videoW > 0) subW[id] = f.live.videoW
        if (f.live.main && f.live.failures >= 2 && !f.live.showing && mainFailed.add(id))
            AgentLog.add("windows: $id: the main stream does not play here (${f.live.error}); the small one instead")
    }

    private fun release(f: Feed, gl: Boolean) {
        val st = f.st
        val surface = f.surface
        f.live.close()
        // The player lets go of the surface on its own thread first; then the surface goes (no frame into a dead one).
        android.os.Handler(LiveFeed.sharedLooper()).post { try { surface.release(); st.release() } catch (e: Exception) {} }
        if (gl) glDeleteTextures(1, intArrayOf(f.tex), 0)
    }

    private fun releaseAll(gl: Boolean) {
        for (f in feeds.values) release(f, gl)
        feeds.clear()
        watched = emptyList()
        if (gl) { for (t in labels.values) glDeleteTextures(1, intArrayOf(t.id), 0); clock?.let { glDeleteTextures(1, intArrayOf(it.id), 0) } }
        labels.clear(); clock = null
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    private fun drawVideo(f: Feed, g: PaneFit.Rect, w: Int, h: Int, alpha: Float) {
        val c = PaneFit.cover(f.live.videoW, f.live.videoH, g.w, g.h)
        glUseProgram(vprog)
        glUniform4f(glGetUniformLocation(vprog, "u_rect"), g.l.toFloat(), g.b.toFloat(), g.r.toFloat(), g.t.toFloat())
        glUniform2f(glGetUniformLocation(vprog, "u_res"), w.toFloat(), h.toFloat())
        glUniform4f(glGetUniformLocation(vprog, "u_crop"), c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat())
        glUniformMatrix4fv(glGetUniformLocation(vprog, "u_st"), 1, false, f.m, 0)
        glUniform1f(glGetUniformLocation(vprog, "u_alpha"), alpha)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, f.tex)
        glUniform1i(glGetUniformLocation(vprog, "u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    private fun drawChrome(p: Pane, r: PaneFit.Rect, w: Int, h: Int) {
        val pvc = p.style == Style.PVC
        val t = if (pvc) PaneFit.profile(r, w) else PaneFit.monitorLine(w)
        // The quad: the frame, and under a PVC window its sill.
        val ql = if (pvc) r.l - t * 0.7 else r.l
        val qr = if (pvc) r.r + t * 0.7 else r.r
        val qb = if (pvc) r.b - t * 0.9 else r.b
        glUseProgram(cprog)
        glUniform4f(glGetUniformLocation(cprog, "u_quad"), ql.toFloat(), qb.toFloat(), qr.toFloat(), r.t.toFloat())
        glUniform2f(glGetUniformLocation(cprog, "u_res"), w.toFloat(), h.toFloat())
        glUniform4f(glGetUniformLocation(cprog, "u_rect"), r.l.toFloat(), r.b.toFloat(), r.r.toFloat(), r.t.toFloat())
        glUniform1f(glGetUniformLocation(cprog, "u_t"), t.toFloat())
        glUniform1f(glGetUniformLocation(cprog, "u_style"), if (pvc) 0f else 1f)
        glUniform1f(glGetUniformLocation(cprog, "u_sash"), PaneFit.sashes(r).toFloat())
        rgb(cprog, "u_frame", if (pvc) Design.LIT else Design.TEXT)
        rgb(cprog, "u_sashc", Color.rgb(0xC6, 0xC6, 0xC6))
        rgb(cprog, "u_dark", Color.rgb(0x14, 0x14, 0x14))
        rgb(cprog, "u_shade", Design.DIM)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    /**
     * A monitor names its camera (a red dot while it is live) and shows the time; any window that has no picture
     * yet says so in the middle of its glass after a moment.
     */
    private fun drawLabels(p: Pane, src: Source, f: Feed, g: PaneFit.Rect, w: Int, h: Int, scale: Float, now: Long) {
        val pad = (16 * scale).toDouble()
        val live = f.live.showing
        if (p.style == Style.MONITOR) {
            val name = label("name:${src.id}", (if (live) "● " else "○ ") + src.name, scale, if (live) Design.ALERT else Design.DIM)
            quad(name, g.l + pad, g.b + pad, w, h)
            val hhmm = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())
            val c = clock?.takeIf { it.text == hhmm } ?: run {
                clock?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }
                chip(hhmm, scale, null).also { clock = it }
            }
            quad(c, g.r - pad - c.w, g.t - pad - c.h, w, h)
        }
        if (!live) {
            val waited = f.live.failures > 0 || now - (startedAt[f.key] ?: now.also { startedAt[f.key] = it }) > 3000
            if (waited) {
                val msg = ctx.getString(if (f.live.failures > 0) R.string.windows_no_signal else R.string.windows_connecting)
                val t = label("state:${src.id}", if (p.style == Style.PVC) "${src.name} · $msg" else msg, scale, null)
                quad(t, g.cx - t.w / 2, g.cy - t.h / 2, w, h)
            }
        } else startedAt.remove(f.key)
    }

    private val startedAt = HashMap<String, Long>()

    private fun label(key: String, text: String, scale: Float, dot: Int?): Tex {
        labels[key]?.takeIf { it.text == text }?.let { return it }
        labels.remove(key)?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }
        return chip(text, scale, dot).also { labels[key] = it }
    }

    /** A small black chip with white text (and the dot in [dot]'s colour), crisp: one texel per pixel. */
    private fun chip(text: String, scale: Float, dot: Int?): Tex {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.TEXT; textSize = Design.BODY * scale
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        val padX = 18 * scale; val padY = 10 * scale
        val tw = paint.measureText(text)
        val bw = (tw + padX * 2).toInt().coerceAtLeast(2)
        val bh = (paint.textSize * 1.25f + padY * 2).toInt().coerceAtLeast(2)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; alpha = 215 }
        c.drawRoundRect(RectF(0f, 0f, bw.toFloat(), bh.toFloat()), 10 * scale, 10 * scale, bg)
        val base = bh / 2f + paint.textSize * 0.36f
        if (dot != null && (text.startsWith("●") || text.startsWith("○"))) {
            val dp = Paint(paint).apply { color = dot }
            c.drawText(text.substring(0, 1), padX, base, dp)
            c.drawText(text.substring(1), padX + dp.measureText(text.substring(0, 1)), base, paint)
        } else c.drawText(text, padX, base, paint)
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, 0)
        bmp.recycle()
        return Tex(id, bw, bh, text)
    }

    private fun quad(t: Tex, x: Double, y: Double, w: Int, h: Int) {
        val l = Math.round(x).toFloat(); val b = Math.round(y).toFloat()
        glUseProgram(tprog)
        glUniform4f(glGetUniformLocation(tprog, "u_quad"), l, b, l + t.w, b + t.h)
        glUniform2f(glGetUniformLocation(tprog, "u_res"), w.toFloat(), h.toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, t.id)
        glUniform1i(glGetUniformLocation(tprog, "u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindTexture(GL_TEXTURE_2D, 0)
    }

    private fun rgb(prog: Int, name: String, c: Int) =
        glUniform3f(glGetUniformLocation(prog, name), Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)

    private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    companion object {
        private const val FADE_MS = 600.0
        /** Not drawn this long (the dark pause, the menu over the scene, a scene switch the GL thread has not reached): the streams pause. */
        private const val IDLE_MS = 6_000L
        @Volatile private var drawnAt = 0L
        @Volatile private var watched: List<LiveFeed> = emptyList()
        private val watchdog = android.os.Handler(LiveFeed.sharedLooper())
        private val check = object : Runnable {
            override fun run() {
                val list = watched
                if (list.isEmpty()) return
                if (SystemClock.elapsedRealtime() - drawnAt > IDLE_MS) {
                    if (list.any { !it.paused }) AgentLog.add("windows: not drawn for ${IDLE_MS / 1000} s: ${list.size} stream(s) paused")
                    list.forEach { it.pause() }
                }
                watchdog.postDelayed(this, 2_000L)
            }
        }

        /** The players the watchdog looks after (the GL thread's list, after every frame). */
        private fun watch(list: List<LiveFeed>) {
            val start = watched.isEmpty() && list.isNotEmpty()
            watched = list
            if (start) { watchdog.removeCallbacks(check); watchdog.postDelayed(check, 2_000L) }
        }
        /** This wall's players, for `GET /api/windows` (written by the GL thread once a second). */
        @Volatile var status: List<LiveFeed> = emptyList()
        private var statusAt = 0L

        // Attribute-less quads (gl_VertexID), as the other scenes: client-side arrays do not draw on this Mali.
        private const val QUAD = "const vec2 C[4] = vec2[4](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0));"

        private val VS_VIDEO = """
            #version 300 es
            uniform vec4 u_rect;  // l, b, r, t px (y up)
            uniform vec2 u_res;
            uniform vec4 u_crop;  // u0, v0 (top), u1, v1
            uniform mat4 u_st;
            out vec2 v_uv;
            $QUAD
            void main() {
                vec2 c = C[gl_VertexID];
                gl_Position = vec4(mix(u_rect.xy, u_rect.zw, c) / u_res * 2.0 - 1.0, 0.0, 1.0);
                // The decoder's picture is stored bottom-up, and getTransformMatrix() is the identity on these SoCs
                // (VideoGl, checked on p2): the flip happens here, as the video scene does it.
                float sy = mix(u_crop.y, u_crop.w, 1.0 - c.y);
                v_uv = (u_st * vec4(mix(u_crop.x, u_crop.z, c.x), 1.0 - sy, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        private const val FS_VIDEO = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;
            in vec2 v_uv;
            uniform samplerExternalOES u_tex;
            uniform float u_alpha;
            out vec4 o;
            void main() { o = vec4(texture(u_tex, v_uv).rgb * u_alpha, u_alpha); }
        """

        private val VS_PX = """
            #version 300 es
            uniform vec4 u_quad;  // l, b, r, t px
            uniform vec2 u_res;
            out vec2 v_px;
            out vec2 v_uv;
            $QUAD
            void main() {
                vec2 c = C[gl_VertexID];
                v_px = mix(u_quad.xy, u_quad.zw, c);
                v_uv = vec2(c.x, 1.0 - c.y);
                gl_Position = vec4(v_px / u_res * 2.0 - 1.0, 0.0, 1.0);
            }
        """.trimIndent()

        private const val FS_TEX = """#version 300 es
            precision mediump float;
            in vec2 v_px;
            in vec2 v_uv;
            uniform sampler2D u_tex;
            out vec4 o;
            void main() { o = texture(u_tex, v_uv); }
        """

        /**
         * A modern PVC window seen from the room: the outer frame, a thin shadow where the sash sits in it, the sash,
         * a dark gasket round the glass; two sashes meet on a mullion when the window is wide; a handle; the sill.
         * A monitor: one line round the picture. Premultiplied, every edge anti-aliased by its own distance.
         */
        private const val FS_CHROME = """#version 300 es
            precision highp float;
            in vec2 v_px;
            in vec2 v_uv;
            uniform vec4 u_rect;
            uniform float u_t;
            uniform float u_style;
            uniform float u_sash;
            uniform vec3 u_frame;
            uniform vec3 u_sashc;
            uniform vec3 u_dark;
            uniform vec3 u_shade;
            out vec4 o;
            float box(vec2 p, vec4 r) {
                vec2 c = (r.xy + r.zw) * 0.5; vec2 h = (r.zw - r.xy) * 0.5; vec2 d = abs(p - c) - h;
                return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
            }
            float rbox(vec2 p, vec4 r, float rad) { return box(p, vec4(r.xy + rad, r.zw - rad)) - rad; }
            float cover(float d) { float aa = max(fwidth(d), 0.6); return clamp(0.5 - d / aa, 0.0, 1.0); }
            vec4 over(vec4 dst, vec3 c, float a) { return vec4(c * a, a) + dst * (1.0 - a); }
            void main() {
                vec2 p = v_px;
                float t = u_t;
                vec4 col = vec4(0.0);
                if (u_style > 0.5) {
                    float ring = abs(box(p, vec4(u_rect.xy + t * 0.5, u_rect.zw - t * 0.5))) - t * 0.5;
                    o = over(col, u_frame, cover(ring));
                    return;
                }
                float lw = max(1.0, t * 0.045);
                // The sill: a ledge under the frame, a little wider, its shadow line on top.
                vec4 sill = vec4(u_rect.x - t * 0.6, u_rect.y - t * 0.8, u_rect.z + t * 0.6, u_rect.y);
                col = over(col, u_sashc, cover(box(p, sill)));
                col = over(col, u_shade, cover(box(p, vec4(sill.x, u_rect.y - lw * 1.5, sill.z, u_rect.y))));
                // The frame, a shadow line where the sash sits in it, the sash, the gasket round the glass.
                vec4 glass = vec4(u_rect.xy + t, u_rect.zw - t);
                float inFrame = cover(box(p, u_rect));
                float inGlass = cover(box(p, glass));
                vec4 sashR = vec4(u_rect.xy + t * 0.42, u_rect.zw - t * 0.42);
                float inSash = cover(box(p, sashR));
                col = over(col, u_frame, inFrame * (1.0 - inSash));
                col = over(col, u_sashc, inSash * (1.0 - inGlass));
                col = over(col, u_shade, cover(abs(box(p, sashR)) - lw) * inFrame);
                col = over(col, u_dark, cover(abs(box(p, glass)) - lw * 1.2) * inFrame);
                // Two sashes meet on a mullion in the middle (it covers the gasket where they cross).
                float cx = (u_rect.x + u_rect.z) * 0.5;
                if (u_sash > 1.5) {
                    vec4 mul = vec4(cx - t, glass.y, cx + t, glass.w);
                    float inMul = cover(box(p, mul));
                    col = over(col, u_sashc, inMul);
                    col = over(col, u_shade, cover(abs(p.x - cx) - lw) * inMul);
                    col = over(col, u_dark, cover(abs(box(p, mul)) - lw * 1.2) * inGlass);
                }
                // The handle on the sash's free edge: right of the mullion, or on the right of a single sash.
                float hx = u_sash > 1.5 ? cx + t * 0.5 : u_rect.z - t * 0.7;
                float hy = (u_rect.y + u_rect.w) * 0.5;
                vec4 plate = vec4(hx - t * 0.16, hy - t * 0.55, hx + t * 0.16, hy + t * 0.55);
                vec4 lever = vec4(hx - t * 0.11, hy - t * 1.6, hx + t * 0.11, hy);
                float hd = min(rbox(p, plate, t * 0.1), rbox(p, lever, t * 0.1));
                col = over(col, u_shade, cover(hd - lw));
                col = over(col, u_frame, cover(hd));
                o = col;
            }
        """
    }
}
