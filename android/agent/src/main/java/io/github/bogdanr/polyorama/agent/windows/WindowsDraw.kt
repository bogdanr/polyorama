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
import io.github.bogdanr.polyorama.core.windows.PictureCheck
import io.github.bogdanr.polyorama.core.windows.PlaceLine
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.Style
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The `windows` scene, Ferestre (plan camera-windows v1, owner 2026-12-11): this projector's windows, each a live
 * camera seen through a window, on a monitor or through a porthole. Every wall draws only its own windows
 * ([WindowsStore.here]); a wall without one shows black and its lamp goes off ([SceneSnap.blank], set by the launcher).
 *
 * One player per camera on this wall ([LiveFeed]) plays into a SurfaceTexture; the picture fills its window's glass,
 * cropped round its middle, and fades up when its first frame comes.
 *
 * The looks (owner 2026-12-12, "ceva fotorealist modern gen schuco antracit", "hublou extrem de fotorealist"):
 * - a window: an anthracite aluminium frame and sash (powder-coat grain, rounded edges catching the room's light, mitred
 *   corners, the insulated glass's spacer, a satin handle), nothing round it (owner: the plaster reveal and sill took
 *   too much room). OK on the remote turns the handle and swings the sash into the room on its hinges, in perspective
 *   from the middle of the room ([WindowsOpen]); a shut window muffles its camera's sound;
 * - a monitor: a thin outline, the camera's name and, for a camera far away, the place, its time and weather;
 * - a porthole: a turned brass ring bolted to the wall round a thick acrylic glass that bends the picture a little.
 * One window has sound: the biggest with sound on, at the scene's own `sound` setting.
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

    private var vprog = 0; private var tprog = 0; private var mprog = 0
    private var sprog = 0; private var aprog = 0; private var pprog = 0; private var lprog = 0; private var vao = 0

    override val wantFps: Int get() = 30

    override fun created() {
        // A new GL context: what the old one held is gone; the players start again into new textures.
        releaseAll(gl = false)
        tinyFbo = 0; tinyTex = 0; layerFbo = 0; layerTex = 0; layerKey = null
        lprog = Gl.program(VS_PX, FS_LAYER)
        vprog = Gl.program(VS_VIDEO, FS_VIDEO)
        tprog = Gl.program(VS_PX, FS_TEX)
        mprog = Gl.program(VS_PX, FS_MONITOR)
        sprog = Gl.program(VS_QUAD4, FS_SURFACE)
        aprog = Gl.program(VS_QUAD4, FS_ALU)
        pprog = Gl.program(VS_PX, FS_PORTHOLE)
        vao = Gfx.vao()
    }

    override fun stopped() {
        val gl = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        releaseAll(gl)
        status = emptyList()
        WindowsOpen.reset()
        WindowsAmbience.stop()
        if (gl && layerTex != 0) { glDeleteTextures(1, intArrayOf(layerTex), 0); glDeleteFramebuffers(1, intArrayOf(layerFbo), 0) }
        layerTex = 0; layerFbo = 0; layerKey = null
        titleOf = null; bad.clear(); waiting.clear(); deadSeen.clear()
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val sources = WindowsStore.sources
        val panes = WindowsStore.here().map { standIn(it, sources) }.filter { it.source in sources }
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
        val now = SystemClock.elapsedRealtime()
        if (panes.isEmpty() || w <= 0 || h <= 0) { WindowsAmbience.stop(); titleOf = WindowsStore.placeId(); return 0 }

        val open = WindowsOpen.step(now)
        val vol = when (s.def?.let { d -> runCatching { d.option(s.params, "sound") }.getOrNull() }) { "off" -> 0f; "quiet" -> 0.35f; else -> 1f }
        val voice = PaneFit.voice(panes, sources)
        val voiced = if (voice >= 0) keyOf[voice] else null
        // A shut window lets a third of its camera's sound through; opening it lets the rest in.
        val through = if (voice >= 0 && panes[voice].style == Style.PVC) WindowsOpen.loudness(open) else 1f
        for (f in feeds.values) f.live.volume(if (f.key == voiced) vol * through else 0f)
        // The place's own sound, unless a camera here has real sound; softer behind a shut window (not as much as a camera: it is quiet as it is).
        val place = WindowsStore.place()
        val behind = if (panes.any { it.style == Style.PVC }) 0.55f + 0.45f * open.toFloat() else 1f
        WindowsAmbience.set(ctx, if (voice >= 0 || place == null) "" else place.ambience, vol * behind)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glBindVertexArray(vao)
        val scale = w / Design.W
        val still = frames(panes, open, w, h)
        var n = 0
        // Full-screen windows first: framed ones sit on top of them.
        for (i in panes.indices.sortedBy { if (panes[it].style == Style.FULL) 0 else 1 }) {
            val p = panes[i]
            val src = WindowsPlaces.enrich(sources.getValue(p.source))
            val f = feeds[keyOf[i]] ?: continue
            val r = PaneFit.rect(p, w, h)
            val g = PaneFit.glass(p, r, w)
            if (f.live.paused) f.live.resume()
            if (f.fresh) { f.fresh = false; try { f.st.updateTexImage(); f.st.getTransformMatrix(f.m) } catch (e: Exception) { /* not yet attached */ } }
            noteSizes(f)
            val a = if (f.live.showing && f.live.videoW > 0) smooth(((now - f.live.firstFrameMs) / FADE_MS).toFloat()) else 0f
            when (p.style) {
                Style.PVC -> {
                    val t = PaneFit.profile(r, w)
                    val geo = WinGeo(r, t, w, h)
                    if (a > 0f) drawVideo(f, r.inset(geo.tf), w, h, a)
                    if (still) drawFrames(if (open == 0.0) r else null, w, h) else drawWindow(geo, open, w, h)
                }
                Style.PORTHOLE -> {
                    if (a > 0f) drawVideo(f, g, w, h, a, circle = true)
                    if (still) drawFrames(r, w, h) else drawPorthole(r, w, h)
                }
                Style.MONITOR -> {
                    if (a > 0f) drawVideo(f, g, w, h, a)
                    drawMonitor(r, w, h)
                }
                Style.FULL -> if (a > 0f) drawVideo(f, g, w, h, a)
            }
            drawLabels(p, src, f, g, w, h, scale, now)
            n++
        }
        drawTitle(place, w, h, scale, now)
        glDisable(GL_BLEND)
        if (now - checkedAt > CHECK_MS) { checkedAt = now; instead = bad.filterValues { it > now }.keys.toList(); for (p in panes) feeds[keyOf[panes.indexOf(p)]]?.let { check(p, it, w, h, now) } }
        glBindVertexArray(0)
        if (now - statusAt > 1000) { statusAt = now; status = feeds.values.map { it.live } }
        drawnAt = now
        watch(feeds.values.map { it.live })
        return n
    }

    // ---- the frames, kept ---------------------------------------------------------------------------------------------

    /**
     * A window that does not move is the same picture every frame, and its aluminium or brass costs more than the video
     * (p2, 2026-12-22: 20 fps with one window). So the frames at rest are drawn once into [layerTex] and only laid over
     * the video. Not while a window turns, nor when an open sash could cover another window.
     */
    private var layerFbo = 0; private var layerTex = 0
    private var layerKey: Any? = null

    private fun frames(panes: List<Pane>, open: Double, w: Int, h: Int): Boolean {
        val framed = panes.filter { it.style == Style.PVC || it.style == Style.PORTHOLE }
        if (framed.isEmpty() || (open != 0.0 && open != 1.0)) return false
        val rects = framed.map { PaneFit.rect(it, w, h) }
        if (framed.size > 1) {
            if (open != 0.0 && framed.any { it.style == Style.PVC }) return false
            for (i in rects.indices) for (j in 0 until i) { val a = rects[i]; val b = rects[j]; if (a.l < b.r && b.l < a.r && a.b < b.t && b.b < a.t) return false }
        }
        val key = listOf(framed.map { it.style }, rects.map { listOf(it.l, it.b, it.r, it.t) }, open, w, h)
        if (key == layerKey) return layerTex != 0
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        if (layerTex != 0) glDeleteTextures(1, intArrayOf(layerTex), 0)
        layerTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        if (layerFbo == 0) layerFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, layerTex)
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, w, h)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glBindTexture(GL_TEXTURE_2D, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, layerFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, layerTex, 0)
        val ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
        if (ok) {
            glViewport(0, 0, w, h)
            glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
            for ((i, p) in framed.withIndex()) if (p.style == Style.PVC) drawWindow(WinGeo(rects[i], PaneFit.profile(rects[i], w), w, h), open, w, h) else drawPorthole(rects[i], w, h)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, was)
        glViewport(0, 0, w, h)
        if (!ok) { glDeleteTextures(1, intArrayOf(layerTex), 0); layerTex = 0 }
        layerKey = key
        return ok
    }

    /** The kept frames over the picture, only where [r] is; null = everywhere (an open sash reaches past its frame). */
    private fun drawFrames(r: PaneFit.Rect?, w: Int, h: Int) {
        glUseProgram(lprog)
        if (r == null) glUniform4f(glGetUniformLocation(lprog, "u_quad"), 0f, 0f, w.toFloat(), h.toFloat())
        else glUniform4f(glGetUniformLocation(lprog, "u_quad"), r.l.toFloat() - 2, r.b.toFloat() - 2, r.r.toFloat() + 2, r.t.toFloat() + 2)
        glUniform2f(glGetUniformLocation(lprog, "u_res"), w.toFloat(), h.toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, layerTex)
        glUniform1i(glGetUniformLocation(lprog, "u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindTexture(GL_TEXTURE_2D, 0)
    }

    // ---- a camera instead of another, and the place's name -----------------------------------------------------------

    /** Cameras that are black, off air or do not come, until when others stand in for them. */
    private val bad = HashMap<String, Long>()
    /** Since when a camera has had no picture. */
    private val waiting = HashMap<String, Long>()
    private val deadSeen = HashMap<String, Int>()
    private var checkedAt = 0L

    /** [p] on the first of its cameras that works; all of them bad: its own. */
    private fun standIn(p: Pane, sources: Map<String, Source>): Pane {
        if (p.alt.isEmpty()) return p
        val now = SystemClock.elapsedRealtime()
        val id = (listOf(p.source) + p.alt).firstOrNull { it in sources && (bad[it] ?: 0L) < now } ?: p.source
        return if (id == p.source) p else p.copy(source = id, alt = p.alt + p.source)
    }

    /** Every few seconds, for a window that has another camera to turn to: is there a picture, and is it one? */
    private fun check(p: Pane, f: Feed, w: Int, h: Int, now: Long) {
        if (p.alt.isEmpty()) return
        val id = p.source
        if (!f.live.showing) {
            val since = now - waiting.getOrPut(id) { now }
            if (since > NO_PICTURE_MS || (f.live.failures >= 2 && since > REFUSED_MS)) turn(id, "no picture (${f.live.error.ifEmpty { "it does not come" }})", now)
            return
        }
        waiting.remove(id)
        val n = if (now - f.live.firstFrameMs > 2000 && PictureCheck.dead(tiny(f, w, h) ?: return)) (deadSeen[id] ?: 0) + 1 else 0
        deadSeen[id] = n
        if (n >= 3) turn(id, "a black or flat picture", now)
    }

    private fun turn(id: String, why: String, now: Long) {
        bad[id] = now + BAD_MS; waiting.remove(id); deadSeen.remove(id)
        AgentLog.add("windows: $id: $why; another camera for ${BAD_MS / 60_000} min")
    }

    private var tinyFbo = 0; private var tinyTex = 0
    private val tinyPx = java.nio.ByteBuffer.allocateDirect(PictureCheck.W * PictureCheck.H * 4)

    /** The camera's picture at 16 x 9, read back; null when this GPU will not. */
    private fun tiny(f: Feed, w: Int, h: Int): ByteArray? {
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        if (tinyFbo == 0) {
            tinyTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, tinyTex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, PictureCheck.W, PictureCheck.H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glBindTexture(GL_TEXTURE_2D, 0)
            tinyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        }
        glBindFramebuffer(GL_FRAMEBUFFER, tinyFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tinyTex, 0)
        try {
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return null
            glViewport(0, 0, PictureCheck.W, PictureCheck.H)
            drawVideo(f, PaneFit.Rect(0.0, 0.0, PictureCheck.W.toDouble(), PictureCheck.H.toDouble()), PictureCheck.W, PictureCheck.H, 1f)
            tinyPx.position(0)
            glReadPixels(0, 0, PictureCheck.W, PictureCheck.H, GL_RGBA, GL_UNSIGNED_BYTE, tinyPx)
            return ByteArray(tinyPx.capacity()).also { tinyPx.position(0); tinyPx.get(it) }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, was)
            glViewport(0, 0, w, h)
        }
    }

    private var titleOf: String? = null
    private var titleAt = 0L

    /** Where the room has just arrived, on the front wall for a few seconds: the place, its time and weather. */
    private fun drawTitle(p: io.github.bogdanr.polyorama.core.windows.WindowPlace?, w: Int, h: Int, scale: Float, now: Long) {
        val id = p?.id ?: WindowsStore.placeId()
        if (id != titleOf) { titleOf = id; titleAt = now }
        if (p == null || now - titleAt > TITLE_MS || WindowsStore.mySurface() != io.github.bogdanr.polyorama.core.room.Surface.FRONT) return
        val name = p.title(ctx.resources.configuration.locales[0]?.language ?: "en")
        val at = Source("place-${p.id}", name, "", place = name, tz = p.tz, lat = p.lat, lon = p.lon)
        val t = label("title", PlaceLine.text(at, System.currentTimeMillis(), WindowsPlaces.tempC(at)).ifEmpty { name }, scale * 1.3f, null)
        quad(t, w / 2.0 - t.w / 2, (48 * scale).toDouble(), w, h)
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
        if (gl) for (t in labels.values) glDeleteTextures(1, intArrayOf(t.id), 0)
        labels.clear()
    }

    // ---- the video ----------------------------------------------------------------------------------------------

    private fun drawVideo(f: Feed, g: PaneFit.Rect, w: Int, h: Int, alpha: Float, circle: Boolean = false) {
        val c = PaneFit.cover(f.live.videoW, f.live.videoH, g.w, g.h, f.live.source.trim)
        glUseProgram(vprog)
        glUniform4f(glGetUniformLocation(vprog, "u_rect"), g.l.toFloat(), g.b.toFloat(), g.r.toFloat(), g.t.toFloat())
        glUniform2f(glGetUniformLocation(vprog, "u_res"), w.toFloat(), h.toFloat())
        glUniform4f(glGetUniformLocation(vprog, "u_crop"), c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat())
        glUniformMatrix4fv(glGetUniformLocation(vprog, "u_st"), 1, false, f.m, 0)
        glUniform1f(glGetUniformLocation(vprog, "u_alpha"), alpha)
        glUniform1f(glGetUniformLocation(vprog, "u_circle"), if (circle) (g.w / 2).toFloat() else 0f)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, f.tex)
        glUniform1i(glGetUniformLocation(vprog, "u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    // ---- the window -------------------------------------------------------------------------------------------------

    /**
     * A window's geometry: the frame [r] on the picture is set [depth] px into the wall; the eye looks at the wall's
     * middle from [dist] px away. Points are (x, y) on the picture and z towards the room (0 = the wall's face).
     */
    private class WinGeo(val r: PaneFit.Rect, val t: Double, w: Int, h: Int) {
        val ex = w / 2.0
        val ey = h * 0.55
        val dist = w * 1.2
        val depth = dist * 0.11
        /** The fixed frame's and the sash's profile widths (px). */
        val tf = t * 0.42
        val ts = t - tf
        /** The frame's world size factor: it is [depth] behind the picture's plane. */
        val k = (dist + depth) / dist
        /** A point at depth z (world x, y): on the picture, and its perspective weight. */
        fun proj(x: Double, y: Double, z: Double): DoubleArray {
            val s = dist / (dist - z)
            return doubleArrayOf(ex + (x - ex) * s, ey + (y - ey) * s, (dist - z) / dist)
        }
        /** The world point behind picture point (px, py) at the frame's depth. */
        fun wx(px: Double) = ex + (px - ex) * k
        fun wy(py: Double) = ey + (py - ey) * k
    }

    private val pts = FloatArray(8)
    private val ws = FloatArray(4)

    private fun quad4(prog: Int, c: List<DoubleArray>, w: Int, h: Int) {
        for (i in 0 until 4) { pts[i * 2] = c[i][0].toFloat(); pts[i * 2 + 1] = c[i][1].toFloat(); ws[i] = (if (c[i].size > 2) c[i][2] else 1.0).toFloat() }
        glUniform2fv(glGetUniformLocation(prog, "u_p"), 4, pts, 0)
        glUniform1fv(glGetUniformLocation(prog, "u_w"), 4, ws, 0)
        glUniform2f(glGetUniformLocation(prog, "u_res"), w.toFloat(), h.toFloat())
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun pt(x: Double, y: Double) = doubleArrayOf(x, y, 1.0)

    /** One face of the reveal or the sill: corners in strip order (frame side first), how lit it is at either end. */
    private fun face(kind: Int, c: List<DoubleArray>, lit0: Double, lit1: Double, aa: FloatArray, w: Int, h: Int) {
        val sizeX = max(hyp(c[0], c[1]), hyp(c[2], c[3]))
        val sizeY = max(hyp(c[0], c[2]), hyp(c[1], c[3]))
        if (sizeX < 0.5 || sizeY < 0.5) return
        glUniform1f(glGetUniformLocation(sprog, "u_kind"), kind.toFloat())
        glUniform2f(glGetUniformLocation(sprog, "u_light"), lit0.toFloat(), lit1.toFloat())
        glUniform2f(glGetUniformLocation(sprog, "u_size"), sizeX.toFloat(), sizeY.toFloat())
        glUniform4fv(glGetUniformLocation(sprog, "u_aa"), 1, aa, 0)
        quad4(sprog, c, w, h)
    }

    private fun hyp(a: DoubleArray, b: DoubleArray) = Math.hypot(a[0] - b[0], a[1] - b[1])

    /**
     * The aluminium: the fixed frame round the opening, then the sash (two on a wide window, meeting in the middle),
     * swung into the room by [open] (the handle turns first, as a real one does).
     */
    private fun drawWindow(g: WinGeo, open: Double, w: Int, h: Int) {
        val r = g.r
        glUseProgram(aprog)
        // The fixed frame: flat in the wall.
        alu(listOf(pt(r.l, r.b), pt(r.r, r.b), pt(r.l, r.t), pt(r.r, r.t)), r.w, r.h, g.tf, kind = 0, rot = 0.0, mirror = 1.0,
            handle = -1.0, w = w, h = h)
        val handleTurn = smooth(((open / 0.3)).toFloat()).toDouble() * Math.PI / 2
        val theta = PaneFit.swing(((open - 0.3) / 0.7))
        val s = r.inset(g.tf)
        val two = PaneFit.sashes(r) == 2
        val sashes = if (two) listOf(Triple(s.l, s.cx, false), Triple(s.cx, s.r, true)) else listOf(Triple(s.l, s.r, false))
        for ((i, sash) in sashes.withIndex()) {
            val (l, rr, rightHinge) = sash
            val hasHandle = if (two) i == 1 else true
            drawSash(g, l, rr, s.b, s.t, rightHinge, theta, if (hasHandle) handleTurn else -1.0, w, h)
        }
    }

    /** One sash from picture x [l]..[rr], y [b]..[t]; hinged on its left (or right) edge, swung [theta] into the room. */
    private fun drawSash(g: WinGeo, l: Double, rr: Double, b: Double, t: Double, rightHinge: Boolean, theta: Double, handle: Double, w: Int, h: Int) {
        val z0 = -g.depth
        val wl = g.wx(l); val wr = g.wx(rr); val wb = g.wy(b); val wt = g.wy(t)
        val width = wr - wl
        val hx = if (rightHinge) wr else wl
        val dir = if (rightHinge) -1.0 else 1.0
        val c = cos(theta); val sn = sin(theta)
        // Local x runs from the hinge to the free edge.
        fun at(s: Double, y: Double, back: Double = 0.0): DoubleArray {
            // back: behind the sash's face, along its normal.
            val x = hx + dir * (s * c + back * sn)
            val z = z0 + s * sn - back * c
            return g.proj(x, y, z)
        }
        val corners = listOf(at(0.0, wb), at(width, wb), at(0.0, wt), at(width, wt))
        // The free edge's face, seen once the sash turns.
        if (theta > 0.02) {
            glUseProgram(sprog)
            val d = g.ts * g.k * 1.4
            val lit = 0.34 + 0.22 * c
            face(3, listOf(at(width, wb), at(width, wt), at(width, wb, d), at(width, wt, d)), lit, lit * 0.7, floatArrayOf(1f, 1f, 1f, 1f), w, h)
            glUseProgram(aprog)
        }
        val sizeX = width / g.k; val sizeY = (wt - wb) / g.k
        alu(corners, sizeX, sizeY, g.ts, kind = 1, rot = dir * theta, mirror = dir, handle = handle, w = w, h = h)
    }

    private fun alu(c: List<DoubleArray>, sizeX: Double, sizeY: Double, band: Double, kind: Int, rot: Double, mirror: Double,
                    handle: Double, w: Int, h: Int) {
        glUniform2f(glGetUniformLocation(aprog, "u_size"), sizeX.toFloat(), sizeY.toFloat())
        glUniform1f(glGetUniformLocation(aprog, "u_band"), band.toFloat())
        glUniform1f(glGetUniformLocation(aprog, "u_kind"), kind.toFloat())
        glUniform1f(glGetUniformLocation(aprog, "u_rot"), rot.toFloat())
        glUniform1f(glGetUniformLocation(aprog, "u_mirror"), mirror.toFloat())
        glUniform1f(glGetUniformLocation(aprog, "u_handle"), handle.toFloat())
        quad4(aprog, c, w, h)
    }

    // ---- the porthole and the monitor --------------------------------------------------------------------------------

    private fun drawPorthole(r: PaneFit.Rect, w: Int, h: Int) {
        val rad = PaneFit.portholeRadius(r)
        glUseProgram(pprog)
        glUniform4f(glGetUniformLocation(pprog, "u_quad"), (r.cx - rad).toFloat(), (r.cy - rad).toFloat(), (r.cx + rad).toFloat(), (r.cy + rad).toFloat())
        glUniform2f(glGetUniformLocation(pprog, "u_res"), w.toFloat(), h.toFloat())
        glUniform3f(glGetUniformLocation(pprog, "u_c"), r.cx.toFloat(), r.cy.toFloat(), rad.toFloat())
        glUniform1f(glGetUniformLocation(pprog, "u_glass"), PaneFit.PORTHOLE_GLASS.toFloat())
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawMonitor(r: PaneFit.Rect, w: Int, h: Int) {
        glUseProgram(mprog)
        glUniform4f(glGetUniformLocation(mprog, "u_quad"), r.l.toFloat(), r.b.toFloat(), r.r.toFloat(), r.t.toFloat())
        glUniform2f(glGetUniformLocation(mprog, "u_res"), w.toFloat(), h.toFloat())
        glUniform4f(glGetUniformLocation(mprog, "u_rect"), r.l.toFloat(), r.b.toFloat(), r.r.toFloat(), r.t.toFloat())
        glUniform1f(glGetUniformLocation(mprog, "u_t"), PaneFit.monitorLine(w).toFloat())
        rgb(mprog, "u_frame", Design.TEXT)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    // ---- labels -----------------------------------------------------------------------------------------------------

    /**
     * A monitor names its camera (a red dot while it is live) and, for a camera far away, says where it is, the time
     * and the weather there; any window that has no picture yet says so in the middle of its glass after a moment.
     */
    private fun drawLabels(p: Pane, src: Source, f: Feed, g: PaneFit.Rect, w: Int, h: Int, scale: Float, now: Long) {
        val pad = (14 * scale).toDouble()
        val live = f.live.showing
        if (p.style == Style.MONITOR) {
            val name = label("name:${src.id}", (if (live) "● " else "○ ") + src.name, scale, if (live) Design.ALERT else Design.DIM)
            quad(name, g.l + pad, g.b + pad, w, h)
            val line = PlaceLine.text(src, System.currentTimeMillis(), WindowsPlaces.tempC(src))
            if (line.isNotEmpty()) {
                val c = label("place:${src.id}", line, scale, null)
                quad(c, g.r - pad - c.w, g.t - pad - c.h, w, h)
            }
        }
        if (!live) {
            val waited = f.live.failures > 0 || now - (startedAt[f.key] ?: now.also { startedAt[f.key] = it }) > 3000
            if (waited) {
                val msg = ctx.getString(if (f.live.failures > 0) R.string.windows_no_signal else R.string.windows_connecting)
                val t = label("state:${src.id}", if (p.style != Style.MONITOR) "${src.name} · $msg" else msg, scale, null)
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

    /**
     * White text (and the dot in [dot]'s colour) on a small see-through chip (owner 2026-12-12: the black under the
     * text took too much of the picture; at most half covering now), crisp: one texel per pixel.
     */
    private fun chip(text: String, scale: Float, dot: Int?): Tex {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.TEXT; textSize = Design.BODY * scale
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setShadowLayer(3f * scale, 0f, 1f * scale, Color.argb(200, 0, 0, 0))
        }
        val padX = 10 * scale; val padY = 4 * scale
        val tw = paint.measureText(text)
        val bw = (tw + padX * 2).toInt().coerceAtLeast(2)
        val bh = (paint.textSize * 1.2f + padY * 2).toInt().coerceAtLeast(2)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; alpha = CHIP_ALPHA }
        c.drawRoundRect(RectF(0f, 0f, bw.toFloat(), bh.toFloat()), 8 * scale, 8 * scale, bg)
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
        private const val TITLE_MS = 5_000L
        private const val CHECK_MS = 4_000L
        private const val NO_PICTURE_MS = 25_000L
        /** A camera whose address answers with an error gets less time. */
        private const val REFUSED_MS = 4_000L
        /** How long another camera stands in before the first one is tried again. */
        private const val BAD_MS = 10 * 60_000L
        /** The cameras others stand in for now, for `GET /api/windows`. */
        @Volatile var instead: List<String> = emptyList()
            private set
        /** The chip under a label: 45 % black. */
        private const val CHIP_ALPHA = 115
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
                    WindowsAmbience.stop()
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
            out vec2 v_q;
            out vec2 v_uv;
            $QUAD
            void main() {
                vec2 c = C[gl_VertexID];
                v_q = c;
                gl_Position = vec4(mix(u_rect.xy, u_rect.zw, c) / u_res * 2.0 - 1.0, 0.0, 1.0);
                // The decoder's picture is stored bottom-up, and getTransformMatrix() is the identity on these SoCs
                // (VideoGl, checked on p2): the flip happens here, as the video scene does it.
                float sy = mix(u_crop.y, u_crop.w, 1.0 - c.y);
                v_uv = (u_st * vec4(mix(u_crop.x, u_crop.z, c.x), 1.0 - sy, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        /**
         * The camera's picture. In a porthole ([u_circle] = the glass radius, px) it is round, and the thick acrylic
         * bends it: a little larger in the middle, the colours parting slightly towards the rim, darker at the edge.
         */
        private const val FS_VIDEO = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 v_q;
            in vec2 v_uv;
            uniform samplerExternalOES u_tex;
            uniform float u_alpha;
            uniform vec4 u_crop;  // u0, v0 (top), u1, v1
            uniform mat4 u_st;
            uniform float u_circle;
            out vec4 o;
            vec2 uvOf(vec2 q) {
                q = clamp(q, 0.0, 1.0);
                float sy = mix(u_crop.y, u_crop.w, 1.0 - q.y);
                return (u_st * vec4(mix(u_crop.x, u_crop.z, q.x), 1.0 - sy, 0.0, 1.0)).xy;
            }
            void main() {
                if (u_circle <= 0.0) { o = vec4(texture(u_tex, v_uv).rgb * u_alpha, u_alpha); return; }
                vec2 d = v_q * 2.0 - 1.0;
                float rr = length(d);
                float a = clamp((1.0 - rr) * u_circle + 0.5, 0.0, 1.0);
                if (a <= 0.0) { o = vec4(0.0); return; }
                float r2 = rr * rr;
                vec2 q = d * (0.86 + 0.14 * r2);
                float ca = 0.012 * r2 * rr;
                vec3 c;
                // Near the middle the colours part by less than half a pixel: one look at the video is enough.
                if (ca * rr * u_circle < 0.5) c = texture(u_tex, uvOf(q * 0.5 + 0.5)).rgb;
                else {
                c.r = texture(u_tex, uvOf(q * (1.0 + ca) * 0.5 + 0.5)).r;
                c.g = texture(u_tex, uvOf(q * 0.5 + 0.5)).g;
                c.b = texture(u_tex, uvOf(q * (1.0 - ca) * 0.5 + 0.5)).b;
                }
                c *= 1.0 - 0.42 * smoothstep(0.45, 1.0, rr);
                c *= vec3(0.96, 1.0, 1.0);
                a *= u_alpha;
                o = vec4(c * a, a);
            }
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

        /** The kept frames, pixel for pixel. */
        private const val FS_LAYER = """#version 300 es
            precision mediump float;
            uniform sampler2D u_tex;
            out vec4 o;
            void main() { o = texelFetch(u_tex, ivec2(gl_FragCoord.xy), 0); }
        """

        /** A monitor: one line round the picture, every edge anti-aliased by its own distance. */
        private const val FS_MONITOR = """#version 300 es
            precision highp float;
            in vec2 v_px;
            in vec2 v_uv;
            uniform vec4 u_rect;
            uniform float u_t;
            uniform vec3 u_frame;
            out vec4 o;
            float box(vec2 p, vec4 r) {
                vec2 c = (r.xy + r.zw) * 0.5; vec2 h = (r.zw - r.xy) * 0.5; vec2 d = abs(p - c) - h;
                return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
            }
            void main() {
                float ring = abs(box(v_px, vec4(u_rect.xy + u_t * 0.5, u_rect.zw - u_t * 0.5))) - u_t * 0.5;
                float aa = max(fwidth(ring), 0.6);
                float a = clamp(0.5 - ring / aa, 0.0, 1.0);
                o = vec4(u_frame * a, a);
            }
        """

        /** Any four corners on the picture (strip order), each with its perspective weight: perspective-correct uv. */
        private val VS_QUAD4 = """
            #version 300 es
            uniform vec2 u_p[4];
            uniform float u_w[4];
            uniform vec2 u_res;
            out vec2 v_uv;
            $QUAD
            void main() {
                int i = gl_VertexID;
                v_uv = C[i];
                float w = u_w[i];
                gl_Position = vec4((u_p[i] / u_res * 2.0 - 1.0) * w, 0.0, w);
            }
        """.trimIndent()

        private const val NOISE = """
            float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
            float vnoise(vec2 p) {
                vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
            }
        """

        /** The sash's edge, seen once it turns: anthracite, lit by [u_light] along it; u_aa: which edges are smoothed. */
        private const val FS_SURFACE = """#version 300 es
            precision highp float;
            in vec2 v_uv;
            uniform float u_kind;
            uniform vec2 u_light;
            uniform vec2 u_size;
            uniform vec4 u_aa;
            out vec4 o;
            $NOISE
            void main() {
                vec2 px = v_uv * u_size;
                vec3 c = vec3(0.22, 0.243, 0.26) * (0.97 + hash(floor(px)) * 0.06) * mix(u_light.x, u_light.y, v_uv.y);
                float a = 1.0;
                if (u_aa.x > 0.5) a = min(a, clamp(px.x + 0.5, 0.0, 1.0));
                if (u_aa.y > 0.5) a = min(a, clamp(u_size.x - px.x + 0.5, 0.0, 1.0));
                if (u_aa.z > 0.5) a = min(a, clamp(px.y + 0.5, 0.0, 1.0));
                if (u_aa.w > 0.5) a = min(a, clamp(u_size.y - px.y + 0.5, 0.0, 1.0));
                o = vec4(c * a, a);
            }
        """

        /**
         * Anthracite aluminium (RAL 7016, satin powder coat): u_kind 0 the fixed frame (a ring u_band wide), 1 a sash
         * (its ring, the glazing bead, the black gasket, then the double glass: the spacer, a faint tint and
         * reflection). Each profile is a height across its width; its slope bends the normal, lit by the room
         * (from the upper left) and by the window's own light on the faces that look into it. The sash's normal turns
         * with it (u_rot); u_mirror = -1 when its local x runs leftwards on the picture. u_handle >= 0: the handle on
         * the free edge, its lever turned that many radians from pointing down.
         */
        private const val FS_ALU = """#version 300 es
            precision highp float;
            in vec2 v_uv;
            uniform vec2 u_size;
            uniform float u_band;
            uniform float u_kind;
            uniform float u_rot;
            uniform float u_mirror;
            uniform float u_handle;
            out vec4 o;
            $NOISE
            const vec3 ANTH = vec3(0.22, 0.243, 0.26);
            const vec3 LDIR = vec3(-0.35, 0.55, 0.75);
            vec3 lit(vec3 n, vec3 alb, float spec, float pw, vec2 inward) {
                n.x *= u_mirror;
                float cr = cos(u_rot); float sr = sin(u_rot);
                n = vec3(n.x * cr - n.z * sr, n.y, n.x * sr + n.z * cr);
                vec3 L = normalize(LDIR);
                float dif = max(dot(n, L), 0.0);
                float sp = pow(max(dot(n, normalize(L + vec3(0.0, 0.0, 1.0))), 0.0), pw) * spec;
                float win = max(dot(n.xy, vec2(inward.x * u_mirror, inward.y)), 0.0) * 0.45;
                return alb * (0.30 + 0.85 * dif + win) + vec3(sp);
            }
            float rbox(vec2 p, vec2 c, vec2 h, float r) { vec2 d = abs(p - c) - h + r; return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r; }
            float seg(vec2 p, vec2 a, vec2 b) { vec2 pa = p - a; vec2 ba = b - a; float t = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0); return length(pa - ba * t); }
            void main() {
                vec2 p = v_uv * u_size;
                float dl = p.x; float dr = u_size.x - p.x; float db = p.y; float dt = u_size.y - p.y;
                float dx = min(dl, dr); float dy = min(db, dt);
                float d = min(dx, dy);
                vec2 g = dx < dy ? vec2(dl < dr ? 1.0 : -1.0, 0.0) : vec2(0.0, db < dt ? 1.0 : -1.0);
                float u = d / u_band;
                float px = max(fwidth(p.x), 0.5);
                vec4 col = vec4(0.0);
                if (u < 1.0) {
                    float s = 0.0; float ao = 1.0; vec3 alb = ANTH; float spec = 0.30;
                    if (u_kind < 0.5) {
                        if (u < 0.12) s = 1.5 * (1.0 - u / 0.12);
                        else if (u > 0.86 && u < 0.92) s = -1.3;
                        else if (u >= 0.92) { ao = 0.30; }
                    } else {
                        if (u < 0.10) s = 1.7 * (1.0 - u / 0.10);
                        else if (u > 0.64 && u < 0.69) s = -1.6;
                        else if (u >= 0.69 && u < 0.90) s = -0.12;
                        else if (u >= 0.90) { alb = vec3(0.035); s = -0.4; spec = 0.12; }
                        // the shadow line where the glazing bead meets the sash
                        ao *= 1.0 - 0.45 * (1.0 - smoothstep(0.0, 1.5, abs(u - 0.69) * u_band));
                    }
                    vec3 n = normalize(vec3(-g * s, 1.0));
                    vec3 c = lit(n, alb, spec * 1.5, 32.0, g);
                    // the room's light falls from above: the top of the window a little brighter than its foot
                    c *= ao * (0.975 + 0.05 * hash(floor(p))) * (0.90 + 0.16 * v_uv.y);
                    // the mitre where two profiles meet at a corner
                    if (dx < u_band && dy < u_band) c *= 0.62 + 0.38 * smoothstep(0.0, 1.2, abs(dx - dy));
                    float a = clamp(d + 0.5, 0.0, 1.0);
                    col = vec4(c * a, a);
                } else if (u_kind > 0.5) {
                    float gd = d - u_band;
                    float sp = 1.0 - smoothstep(u_band * 0.22, u_band * 0.22 + 1.0, gd);
                    vec3 sc = vec3(0.12, 0.12, 0.13) + 0.25 * (1.0 - smoothstep(0.0, 1.2, abs(gd - u_band * 0.22)));
                    col = vec4(sc * sp * 0.95, sp * 0.95);
                    // the glass: a faint tint and a soft reflection across it
                    vec2 q = v_uv - 0.5;
                    float band = abs(dot(q, normalize(vec2(1.0, 1.4))) + 0.12);
                    float refl = 0.07 * (1.0 - smoothstep(0.0, 0.25, band)) + 0.03 * (1.0 - v_uv.y);
                    // low-e double glazing: about a tenth darker, a touch green-grey, and the room faintly in it
                    vec4 gl = vec4(vec3(0.80, 0.84, 0.84) * refl, 0.10 + refl);
                    col = col + gl * (1.0 - col.a);
                }
                vec2 hc = vec2(u_size.x - u_band * 0.5, u_size.y * 0.5);
                // the handle (only near it: most of the sash is glass)
                if (u_handle >= 0.0 && length(p - hc) < u_band * 2.8) {
                    vec2 dir = vec2(-sin(u_handle), -cos(u_handle));
                    vec2 tip = hc + dir * u_band * 2.3;
                    float ros = rbox(p, hc, vec2(u_band * 0.2, u_band * 0.62), u_band * 0.12);
                    float lev = seg(p, hc, tip) - u_band * 0.15;
                    float hd = min(ros, lev);
                    // its shadow on the sash, down and to the right
                    vec2 so = vec2(0.14 * u_mirror, -0.16) * u_band;
                    float shd = min(rbox(p - so, hc, vec2(u_band * 0.2, u_band * 0.62), u_band * 0.12), seg(p - so, hc, tip) - u_band * 0.15);
                    float sa = 0.45 * (1.0 - smoothstep(-u_band * 0.05, u_band * 0.12, shd));
                    col = vec4(col.rgb * (1.0 - sa), col.a + sa * (1.0 - col.a));
                    float ha = clamp(0.5 - hd / px, 0.0, 1.0);
                    if (ha > 0.0) {
                        vec3 n;
                        if (lev < ros) {
                            vec2 ba = tip - hc; float t = clamp(dot(p - hc, ba) / dot(ba, ba), 0.0, 1.0);
                            vec2 off = (p - (hc + ba * t)) / (u_band * 0.15);
                            n = normalize(vec3(off, sqrt(max(0.0, 1.0 - dot(off, off))) + 0.15));
                        } else {
                            float e = clamp(-ros / (u_band * 0.08), 0.0, 1.0);
                            vec2 gr = normalize(vec2(dFdx(ros), dFdy(ros)) + 1e-6);
                            n = normalize(vec3(gr * (1.0 - e) * 0.9, 1.0));
                        }
                        vec3 c = lit(n, vec3(0.62, 0.63, 0.64), 0.7, 28.0, vec2(0.0));
                        col = vec4(c * ha, ha) + col * (1.0 - ha);
                    }
                }
                o = col;
            }
        """

        /**
         * A ship's porthole bolted to the wall: a turned brass flange with twelve hex bolts, a rounded clamping ring,
         * and the glass inside it (the picture is drawn first): the ring's shadow on the glass near the light, a soft
         * reflection. Brass lit from the upper left, with the radial streak turned metal shows.
         */
        private const val FS_PORTHOLE = """#version 300 es
            precision highp float;
            in vec2 v_px;
            in vec2 v_uv;
            uniform vec3 u_c;
            uniform float u_glass;
            out vec4 o;
            $NOISE
            const float PI = 3.14159265;
            float hex(vec2 p, float r) { p = abs(p); return max(dot(p, vec2(0.8660254, 0.5)), p.y) - r; }
            void main() {
                vec2 d = v_px - u_c.xy;
                float R = u_c.z;
                float r = length(d);
                float rn = r / R;
                if (rn > 1.0 + 1.0 / R) { o = vec4(0.0); return; }
                vec3 L = normalize(vec3(-0.45, 0.6, 0.66));
                vec2 l2 = normalize(L.xy);
                // the glass; well inside it only the faint sheen (most of the porthole's pixels)
                float e = (u_glass - rn) * R;
                float sheen = 0.035 * (1.0 - smoothstep(0.0, 0.5, length(d / R - l2 * 0.35)));
                if (e > R * 0.17) { o = vec4(vec3(sheen), sheen); return; }
                vec2 dir = r > 0.0 ? d / r : vec2(0.0, 1.0);
                float ang = atan(d.y, d.x);
                float shade = (1.0 - smoothstep(0.0, R * 0.10, e)) * (0.45 + 0.35 * dot(dir, l2));
                float refl = 0.10 * smoothstep(u_glass - 0.16, u_glass - 0.08, rn) * (1.0 - smoothstep(u_glass - 0.08, u_glass - 0.03, rn))
                    * pow(max(dot(dir, l2), 0.0), 3.0);
                // the thick glass's own edge catches the light on the far side
                float rim = (1.0 - smoothstep(0.0, 2.5, e)) * 0.30 * max(0.0, -dot(dir, l2));
                vec4 glass = vec4(vec3(1.0) * (refl + sheen + rim), shade * 0.8 + refl + sheen + rim);
                // the metal
                vec3 n = vec3(0.0, 0.0, 1.0);
                float groove = 1.0;
                if (rn < 0.885) {
                    float t = clamp((rn - (u_glass + 0.885) * 0.5) / ((0.885 - u_glass) * 0.5), -1.0, 1.0);
                    n = vec3(dir * t, sqrt(max(0.0, 1.0 - t * t)));
                    groove = 1.0 - 0.5 * (1.0 - smoothstep(0.0, 1.5, (0.885 - rn) * R));
                } else if (rn > 0.975) {
                    float t = (rn - 0.975) / 0.025;
                    n = normalize(vec3(dir * t * 1.2, 1.0));
                }
                // turned: fine circular grooves, and the bright streak through the middle towards the light
                float grooves = 0.92 + 0.08 * hash(vec2(floor(r * 1.3), 7.0));
                float aniso = pow(abs(cos(ang - atan(l2.y, l2.x))), 14.0);
                // aged brass: a little patina in patches
                vec3 brass = vec3(0.60, 0.45, 0.24) * grooves * (0.86 + 0.14 * vnoise(d / R * 5.0));
                // the bolts
                float step = 2.0 * PI / 12.0;
                float k = floor(ang / step + 0.5);
                vec2 bc = vec2(cos(k * step), sin(k * step)) * R * 0.935;
                vec2 bp = d - bc;
                float bs = R * 0.032;
                float bd = hex(bp, bs);
                float bshadow = hex(bp - vec2(0.25, -0.30) * bs, bs);
                float occl = 1.0 - 0.5 * (1.0 - smoothstep(-bs * 0.1, bs * 0.35, bshadow));
                if (bd < 0.0) {
                    vec2 q = bp / bs;
                    float e2 = clamp(-bd / (bs * 0.35), 0.0, 1.0);
                    n = normalize(vec3(q * 0.35 + normalize(bp + 1e-6) * (1.0 - e2) * 0.8, 1.0));
                    aniso = 0.0; occl = 1.0;
                }
                float dif = max(dot(n, L), 0.0);
                float sp = pow(max(dot(n, normalize(L + vec3(0.0, 0.0, 1.0))), 0.0), 36.0);
                // polished metal mirrors the room: brighter towards the light, darker away from it
                vec3 rv = reflect(vec3(0.0, 0.0, -1.0), n);
                float env = smoothstep(-0.6, 0.9, dot(rv.xy, l2) * 0.8 + dot(d / R, l2) * 0.6);
                vec3 c = brass * (0.16 + 0.55 * dif + 0.45 * env) + vec3(0.95, 0.80, 0.55) * (sp * 0.7 + aniso * 0.40 * n.z * n.z);
                c *= groove * occl;
                float aOut = clamp((1.0 - rn) * R + 0.5, 0.0, 1.0);
                float aIn = clamp((rn - u_glass) * R + 0.5, 0.0, 1.0);
                vec4 metal = vec4(c, 1.0) * aOut;
                o = mix(glass, metal, aIn);
            }
        """
    }
}
