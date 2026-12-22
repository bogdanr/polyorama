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
 * - a window: an anthracite aluminium frame and sash drawn from a real profile ([WindowShaders], [WindowFrames]), nothing
 *   round it (owner: the plaster reveal and sill took too much room). OK on the remote turns the handle and swings this
 *   wall's sash into the room on its hinges, in perspective from the middle of the room ([WindowsOpen]); shut windows
 *   muffle the sound;
 * - a monitor: a thin outline, the camera's name and, for a camera far away, the place, its time and weather;
 * - a porthole: a turned brass ring bolted to the wall round a thick acrylic glass that bends the picture a little.
 * One wall has sound ([WindowsStore.soundHere]): of its biggest window with sound on, else the place's own, at the scene's
 * `sound` setting.
 */
internal class WindowsDraw(
    private val ctx: Context,
    /** Frames for `GET /api/scene/frame`: silent, and nothing of the wall's own scene is touched. */
    private val lab: Boolean = false,
) : SceneDraw {
    private class Feed(val key: String, val tex: Int, val st: SurfaceTexture, val surface: Surface, val live: LiveFeed) {
        val m = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        /** A new picture waits in the SurfaceTexture (set on the player thread): only then is it latched. */
        @Volatile var fresh = false
        /** The picture at 16 x 9, a little behind it: the colours the frame round it takes. */
        var glow = 0
        var glowAt = 0L
    }

    private class Tex(val id: Int, val w: Int, val h: Int, val text: String)

    private val feeds = LinkedHashMap<String, Feed>()
    /** A source's small stream picture width, once seen: a window wider than it takes the main stream. */
    private val subW = HashMap<String, Int>()
    /** Sources whose main stream would not play here: back to the small one. */
    private val mainFailed = HashSet<String>()
    private val labels = HashMap<String, Tex>()

    private var vprog = 0; private var tprog = 0; private var mprog = 0
    private var pprog = 0; private var vao = 0
    private val frames = WindowFrames { r, w, h -> drawPorthole(r, w, h) }

    override val wantFps: Int get() = 30

    override fun created() {
        // A new GL context: what the old one held is gone; the players start again into new textures.
        releaseAll(gl = false)
        tinyFbo = 0; tinyTex = 0
        frames.created()
        vprog = Gl.program(VS_VIDEO, FS_VIDEO)
        tprog = Gl.program(VS_PX, FS_TEX)
        mprog = Gl.program(VS_PX, FS_MONITOR)
        pprog = Gl.program(VS_PX, FS_PORTHOLE)
        vao = Gfx.vao()
    }

    override fun stopped() {
        val gl = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        releaseAll(gl)
        if (!lab) { status = emptyList(); WindowsOpen.reset(); WindowsAmbience.stop() }
        if (gl) frames.free() else frames.forget()
        titleOf = null; bad.clear(); waiting.clear(); deadSeen.clear()
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val sources = WindowsStore.sources
        // Home: which cameras work is known in a moment; until then nothing (a window opened now could be a dead one).
        val place = WindowsStore.place()
        val wait = place == null && WindowsStore.waiting()
        val panes = ((if (lab) labPanes else null) ?: if (wait) emptyList() else WindowsStore.here()).map { standIn(it, sources) }.filter { it.source in sources }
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
        if (panes.isEmpty() || w <= 0 || h <= 0) { if (!lab) WindowsAmbience.stop(); titleOf = WindowsStore.placeId(); return 0 }

        val open = if (lab) labOpen else WindowsOpen.step(now)
        // The room is heard from one wall (owner 2026-12-22), and a window opened on any wall lets the sound in there.
        val heard = WindowsOpen.heard
        val vol = if (lab || !WindowsStore.soundHere()) 0f else when (s.def?.let { d -> runCatching { d.option(s.params, "sound") }.getOrNull() }) { "off" -> 0f; "quiet" -> 0.35f; else -> 1f }
        val voice = PaneFit.voice(panes, sources)
        val voiced = if (voice >= 0) keyOf[voice] else null
        // A shut window lets a third of its camera's sound through; opening it lets the rest in.
        val through = if (voice >= 0 && panes[voice].style == Style.PVC) WindowsOpen.loudness(heard) else 1f
        for (f in feeds.values) f.live.volume(if (f.key == voiced) vol * through else 0f)
        // The place's own sound, unless a camera here has real sound; softer behind a shut window (not as much as a camera: it is quiet as it is).
        val behind = if (panes.any { it.style == Style.PVC }) 0.55f + 0.45f * heard.toFloat() else 1f
        if (!lab) WindowsAmbience.set(ctx, if (voice >= 0 || place == null) "" else place.ambience, vol * behind)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glBindVertexArray(vao)
        val scale = w / Design.W
        for (i in panes.indices) feeds[keyOf[i]]?.let { f -> latch(f); if (panes[i].style == Style.PVC) glow(f, PaneFit.rect(panes[i], w, h), w, h, now) }
        frames.prepare(panes, open, w, h)
        val framed = panes.indices.filter { panes[it].style == Style.PVC || panes[it].style == Style.PORTHOLE }
        var n = 0
        // Full-screen windows first: framed ones sit on top of them.
        for (i in panes.indices.sortedBy { if (panes[it].style == Style.FULL) 0 else 1 }) {
            val p = panes[i]
            val src = WindowsPlaces.enrich(sources.getValue(p.source))
            val f = feeds[keyOf[i]] ?: continue
            val r = PaneFit.rect(p, w, h)
            val g = PaneFit.glass(p, r, w)
            val a = fadeOf(f, now)
            when (p.style) {
                Style.PVC -> {
                    if (a > 0f) drawVideo(f, r.inset(WindowFrames.Geo(r, w, h).tf), w, h, a)
                    frames.draw(framed.indexOf(i), open, WindowFrames.Glow(f.glow, if (f.glowAt != 0L) a else 0f), w, h)
                }
                Style.PORTHOLE -> {
                    if (a > 0f) drawVideo(f, g, w, h, a, circle = true)
                    frames.draw(framed.indexOf(i), open, null, w, h)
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
        if (lab) { glBindVertexArray(0); labFeeds = feeds.values.map { it.live }; watchdog.removeCallbacks(labEnd); watchdog.postDelayed(labEnd, 20_000L); return n }
        if (now - checkedAt > CHECK_MS) { checkedAt = now; instead = bad.filterValues { it > now }.keys.toList(); for (p in panes) feeds[keyOf[panes.indexOf(p)]]?.let { check(p, it, w, h, now) } }
        glBindVertexArray(0)
        if (now - statusAt > 1000) { statusAt = now; status = feeds.values.map { it.live } }
        drawnAt = now
        watch(feeds.values.map { it.live })
        return n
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
        if (tinyFbo == 0) tinyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        if (tinyTex == 0) tinyTex = tinyTexture()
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

    /** The newest picture of [f]'s camera into its texture. */
    private fun latch(f: Feed) {
        if (f.live.paused) f.live.resume()
        if (f.fresh) { f.fresh = false; try { f.st.updateTexImage(); f.st.getTransformMatrix(f.m) } catch (e: Exception) { /* not yet attached */ } }
        noteSizes(f)
    }

    private fun fadeOf(f: Feed, now: Long): Float = if (f.live.showing && f.live.videoW > 0) smooth(((now - f.live.firstFrameMs) / FADE_MS).toFloat()) else 0f

    /** The colours behind window [r], several times a second, each mixed into the last ones so the frame never flickers. */
    private fun glow(f: Feed, r: PaneFit.Rect, w: Int, h: Int, now: Long) {
        if (fadeOf(f, now) <= 0f || now - f.glowAt < GLOW_MS) return
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        if (tinyFbo == 0) tinyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        if (f.glow == 0) f.glow = tinyTexture()
        glBindFramebuffer(GL_FRAMEBUFFER, tinyFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, f.glow, 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) {
            glViewport(0, 0, PictureCheck.W, PictureCheck.H)
            val glass = r.inset(WindowFrames.Geo(r, w, h).tf)
            drawVideo(f, PaneFit.Rect(0.0, 0.0, PictureCheck.W.toDouble(), PictureCheck.H.toDouble()), PictureCheck.W, PictureCheck.H, if (f.glowAt == 0L) 1f else 0.25f, fit = glass)
            f.glowAt = now
        }
        glBindFramebuffer(GL_FRAMEBUFFER, was)
        glViewport(0, 0, w, h)
    }

    private fun tinyTexture(): Int {
        val t = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, t)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, PictureCheck.W, PictureCheck.H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, 0)
        return t
    }

    private var titleOf: String? = null
    private var titleAt = 0L

    /** Where the room has just arrived, on the front wall for a few seconds: the place, its time and weather. */
    private fun drawTitle(p: io.github.bogdanr.polyorama.core.windows.WindowPlace?, w: Int, h: Int, scale: Float, now: Long) {
        val id = p?.id ?: WindowsStore.placeId()
        if (id != titleOf) { titleOf = id; titleAt = now }
        if (now - titleAt > TITLE_MS || WindowsStore.mySurface() != io.github.bogdanr.polyorama.core.room.Surface.FRONT) return
        if (p == null) {
            val t = label("title", ctx.getString(R.string.windows_home), scale * 1.3f, null)
            quad(t, w / 2.0 - t.w / 2, (48 * scale).toDouble(), w, h)
            return
        }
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
        if (gl) { glDeleteTextures(1, intArrayOf(f.tex), 0); if (f.glow != 0) glDeleteTextures(1, intArrayOf(f.glow), 0) }
    }

    private fun releaseAll(gl: Boolean) {
        for (f in feeds.values) release(f, gl)
        feeds.clear()
        watched = emptyList()
        if (gl) for (t in labels.values) glDeleteTextures(1, intArrayOf(t.id), 0)
        labels.clear()
    }

    // ---- the video ----------------------------------------------------------------------------------------------

    private fun drawVideo(f: Feed, g: PaneFit.Rect, w: Int, h: Int, alpha: Float, circle: Boolean = false, fit: PaneFit.Rect = g) {
        val c = PaneFit.cover(f.live.videoW, f.live.videoH, fit.w, fit.h, f.live.source.trim)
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
        private const val GLOW_MS = 120L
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

        @Volatile private var labPanes: List<Pane>? = null
        @Volatile private var labOpen = 0.0
        @Volatile private var labFeeds: List<LiveFeed> = emptyList()
        /** Nobody asks for test frames any more: their streams are let go (the next one takes them again). */
        private val labEnd = Runnable { labFeeds.forEach { it.pause() } }

        /** What the next test frames show: [panes] (JSON, as a wall's; null: this wall's own), [open] 0..1. */
        fun labView(panes: String?, open: Double) {
            labPanes = panes?.let { io.github.bogdanr.polyorama.core.windows.Windows.panes(it) }; labOpen = open.coerceIn(0.0, 1.0)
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

        private const val NOISE = """
            float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
            float vnoise(vec2 p) {
                vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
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
