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
import io.github.bogdanr.polyorama.core.windows.WindowVeil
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
 * cropped round its middle. While there is none the glass keeps the last one, mists over and turns to night ([Glass]).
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
        /** Pictures since the stream was (re)opened, and when the last one came. */
        var pictures = 0
        var pictureAt = 0L
        /** It sends pictures now. (The first one of a stream is often blank, and stands still until the player has enough in hand.) */
        fun ok(now: Long, need: Int) = live.showing && live.videoW > 0 && pictures >= need && now - pictureAt < STILL_MS
    }

    /**
     * One window's glass: what is seen in it when its camera's picture is not ([WindowVeil]). It outlives the stream: the
     * main stream giving way to the small one, or another camera standing in, is the same mist coming and going.
     */
    private class Glass {
        val veil = WindowVeil()
        /** The last picture before it went, as it was in this glass (0 = none). */
        var hold = 0; var holdW = 0; var holdH = 0
        /** The mist, at a quarter of the glass each way (it is soft anyway, and four full windows of it would be 60 ms). */
        var fog = 0; var fogW = 0; var fogH = 0
        /** The feed it shows, and whether that one sent pictures at the last frame. */
        var key = ""; var ok = false
        var lostAt = 0L
        /** The picture at 16 x 9, a little behind it: the colours the frame round it takes. */
        var glow = 0
        var glowAt = 0L
        /** How much of the outside's light is left for the frame. */
        val light: Float get() = if (glowAt == 0L) 0f else ((1 - veil.dusk) * (1 - 0.35 * veil.mist)).toFloat()
        fun free(gl: Boolean) {
            if (gl) for (t in intArrayOf(hold, fog, glow)) if (t != 0) glDeleteTextures(1, intArrayOf(t), 0)
            hold = 0; fog = 0; glow = 0; glowAt = 0L
        }
    }

    /** A stream has started at its this-many-th picture (test frames are few and far between: the first). */
    private val enough = if (lab) 1 else 3
    private var glasses: List<Glass> = emptyList()
    /** Which windows [glasses] are for: other windows, other glass. */
    private var glassFor: Any? = null
    private var steppedAt = 0L

    private class Tex(val id: Int, val w: Int, val h: Int, val text: String)

    private val feeds = LinkedHashMap<String, Feed>()
    /** A source's small stream picture width, once seen: a window wider than it takes the main stream. */
    private val subW = HashMap<String, Int>()
    /** Sources whose main stream would not play here: back to the small one. */
    private val mainFailed = HashSet<String>()
    private val labels = HashMap<String, Tex>()

    private var vprog = 0; private var tprog = 0; private var mprog = 0
    private var pprog = 0; private var hprog = 0; private var gprog = 0; private var vao = 0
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
        hprog = Gl.program(VS_PX, FS_VEIL)
        gprog = Gl.program(VS_PX, FS_GLASS)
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
        val place = WindowsStore.place()
        val asked = (if (lab) labPanes else null) ?: WindowsStore.here()
        val panes = asked.map { standIn(it, sources) }.filter { it.source in sources }
        val want = LinkedHashMap<String, Pair<Source, Boolean>>()
        val keyOf = panes.map { p ->
            val src = sources.getValue(p.source)
            val r = PaneFit.rect(p, w, h)
            val main = src.id !in mainFailed && PaneFit.useMain(p, src.main.isNotEmpty(), PaneFit.glass(p, r, w).w, subW[src.id] ?: 0)
            val k = "${src.id}|${if (main) "main" else "sub"}"
            want[k] = src to main
            k
        }
        val now = SystemClock.elapsedRealtime()
        val layout = listOf(place?.id, asked, w, h)
        if (layout != glassFor) { glassFor = layout; glasses.forEach { it.free(gl = true) }; glasses = panes.map { Glass() }; steppedAt = now }
        // A window that turns to another stream keeps the last picture of the one it had.
        for (i in panes.indices) glasses[i].let { g -> if (g.key != keyOf[i]) { feeds[g.key]?.let { if (g.ok) keep(g, it, panes[i], w, h, now) }; g.key = keyOf[i]; g.ok = false } }
        reconcile(want)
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
        val dt = (now - steppedAt) / 1000.0; steppedAt = now
        for (i in panes.indices) feeds[keyOf[i]]?.let { f ->
            latch(f, now)
            look(glasses[i], f, panes[i], w, h, now, dt)
            if (panes[i].style == Style.PVC) glow(glasses[i], f, PaneFit.rect(panes[i], w, h), w, h, now)
        }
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
            val glass = glasses[i]
            drawPicture(glass, f, p, src, seen(p, w, h), w, h, tS)
            when (p.style) {
                Style.PVC -> frames.draw(framed.indexOf(i), open, WindowFrames.Glow(glass.glow, glass.light), w, h)
                Style.PORTHOLE -> frames.draw(framed.indexOf(i), open, null, w, h)
                Style.MONITOR -> drawMonitor(r, w, h)
                Style.FULL -> {}
            }
            drawLabels(p, src, glass, g, w, h, scale)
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
        if (!f.ok(now, enough)) {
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
    private fun latch(f: Feed, now: Long) {
        if (f.live.paused) f.live.resume()
        if (!f.live.showing) f.pictures = 0
        if (f.fresh) { f.fresh = false; try { f.st.updateTexImage(); f.st.getTransformMatrix(f.m); f.pictures++; f.pictureAt = now } catch (e: Exception) { /* not yet attached */ } }
        else if (f.live.showing && f.pictures >= 3 && now - f.pictureAt > STALL_MS) { f.live.stalled(now - f.pictureAt); f.pictures = 0 }
        noteSizes(f)
    }

    // ---- a picture that is not there ----------------------------------------------------------------------------------

    /** Where [p]'s picture is seen (a window's also behind its sash's bars, for when it opens). */
    private fun seen(p: Pane, w: Int, h: Int): PaneFit.Rect {
        val r = PaneFit.rect(p, w, h)
        return if (p.style == Style.PVC) r.inset(WindowFrames.Geo(r, w, h).tf) else PaneFit.glass(p, r, w)
    }

    /** [g] a moment later: its picture kept when it goes, the mist and the night on their way, one line in the log for a gap. */
    private fun look(g: Glass, f: Feed, p: Pane, w: Int, h: Int, now: Long, dt: Double) {
        val ok = f.ok(now, enough) && !(lab && labLost > 0)
        if (g.ok && !ok) keep(g, f, p, w, h, now)
        // Nothing to see through the mist but a night: it lifts on what is outside now.
        if (ok && !g.ok && (g.hold == 0 || g.veil.dusk >= 1.0)) keep(g, f, p, w, h, now)
        if (!ok && g.lostAt == 0L) g.lostAt = now
        f.live.lostAt = if (ok) 0L else g.lostAt
        if (ok && g.lostAt != 0L) {
            val gap = now - g.lostAt; g.lostAt = 0L
            if (f.live.gaps > 0 || f.live.failures > 0 || now - f.live.firstFrameMs > 5_000) {
                f.live.gapMs += gap
                if (!lab) AgentLog.add("windows: ${f.live.source.id}: no picture for ${gap / 1000}.${gap % 1000 / 100} s (${f.live.error.ifEmpty { "it stood still" }})")
            }
            f.live.gaps++
        }
        g.ok = ok
        g.veil.step(dt, ok)
        if (lab && labLost > 0) { val v = g.veil; v.step(1e4, true); v.step(labLost, false) }
        if (g.veil.clear && (g.hold != 0 || g.fog != 0)) { glDeleteTextures(2, intArrayOf(g.hold, g.fog), 0); g.hold = 0; g.fog = 0 }
    }

    /** [f]'s picture as [p]'s glass shows it, kept with its smaller copies (the mist looks at those). One too old is no last picture. */
    private fun keep(g: Glass, f: Feed, p: Pane, w: Int, h: Int, now: Long) {
        if (g.hold != 0) { glDeleteTextures(1, intArrayOf(g.hold), 0); g.hold = 0 }
        if (f.live.videoW <= 0 || now - f.pictureAt > OLD_MS) return
        val r = seen(p, w, h)
        val tw = r.w.toInt().coerceIn(16, 2048); val th = r.h.toInt().coerceIn(16, 2048)
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        if (tinyFbo == 0) tinyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        val t = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, t)
        glTexStorage2D(GL_TEXTURE_2D, 32 - Integer.numberOfLeadingZeros(max(tw, th)), GL_RGBA8, tw, th)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, tinyFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t, 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) {
            glViewport(0, 0, tw, th)
            glBindVertexArray(vao)
            glDisable(GL_BLEND)
            drawVideo(f, PaneFit.Rect(0.0, 0.0, tw.toDouble(), th.toDouble()), tw, th, 1f, circle = p.style == Style.PORTHOLE, fit = r)
            glBindTexture(GL_TEXTURE_2D, t); glGenerateMipmap(GL_TEXTURE_2D); glBindTexture(GL_TEXTURE_2D, 0)
            g.hold = t; g.holdW = tw; g.holdH = th
        } else glDeleteTextures(1, intArrayOf(t), 0)
        glBindFramebuffer(GL_FRAMEBUFFER, was)
        glViewport(0, 0, w, h)
        glEnable(GL_BLEND)
    }

    /** What is in the glass [r]: the camera; the last picture under it while it comes back; mist and night over them. */
    private fun drawPicture(g: Glass, f: Feed, p: Pane, src: Source, r: PaneFit.Rect, w: Int, h: Int, tS: Double) {
        val v = g.veil
        val round = p.style == Style.PORTHOLE
        if (g.hold != 0 && v.live < 1.0 && v.mist < 1.0) glass(g.hold, r, w, h, round)
        if (v.live > 0.0) drawVideo(f, r, w, h, smooth(v.live.toFloat()), circle = round)
        if (v.mist > 0.0 || v.dusk > 0.0) {
            fog(g, r, w, h, tS, v.mist.toFloat(), smooth(v.dusk.toFloat()), if (src.underwater) 3 else if (p.style == Style.PVC) 1 else 2)
            glass(g.fog, r, w, h, round)
        }
    }

    /** The mist and the night of [g] into its own small picture. [kind]: 1 glass (it mists over from its edges), 2 a screen or no frame (evenly), 3 water. */
    private fun fog(g: Glass, r: PaneFit.Rect, w: Int, h: Int, tS: Double, mist: Float, dusk: Float, kind: Int) {
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        if (tinyFbo == 0) tinyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        if (g.fog == 0) { g.fogW = (r.w / 4).toInt().coerceAtLeast(8); g.fogH = (r.h / 4).toInt().coerceAtLeast(8); g.fog = tinyTexture(g.fogW, g.fogH) }
        glBindFramebuffer(GL_FRAMEBUFFER, tinyFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, g.fog, 0)
        glViewport(0, 0, g.fogW, g.fogH)
        glDisable(GL_BLEND)
        glUseProgram(hprog)
        glUniform4f(glGetUniformLocation(hprog, "u_quad"), 0f, 0f, g.fogW.toFloat(), g.fogH.toFloat())
        glUniform2f(glGetUniformLocation(hprog, "u_res"), g.fogW.toFloat(), g.fogH.toFloat())
        glUniform3f(glGetUniformLocation(hprog, "u_size"), g.holdW.toFloat(), g.holdH.toFloat(), if (g.hold != 0) 1f else 0f)
        glUniform4f(glGetUniformLocation(hprog, "u_look"), mist, dusk, kind.toFloat(), (tS % 3600.0).toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, g.hold)
        glUniform1i(glGetUniformLocation(hprog, "u_hold"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindTexture(GL_TEXTURE_2D, 0)
        glEnable(GL_BLEND)
        glBindFramebuffer(GL_FRAMEBUFFER, was)
        glViewport(0, 0, w, h)
    }

    /** A picture of ours ([tex], the kept one or the mist) in the glass [r]. */
    private fun glass(tex: Int, r: PaneFit.Rect, w: Int, h: Int, round: Boolean) {
        glUseProgram(gprog)
        glUniform4f(glGetUniformLocation(gprog, "u_quad"), r.l.toFloat(), r.b.toFloat(), r.r.toFloat(), r.t.toFloat())
        glUniform2f(glGetUniformLocation(gprog, "u_res"), w.toFloat(), h.toFloat())
        glUniform1f(glGetUniformLocation(gprog, "u_circle"), if (round) (r.w / 2).toFloat() else 0f)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(glGetUniformLocation(gprog, "u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindTexture(GL_TEXTURE_2D, 0)
    }

    /** The colours behind window [r], several times a second, each mixed into the last ones so the frame never flickers. */
    private fun glow(g: Glass, f: Feed, r: PaneFit.Rect, w: Int, h: Int, now: Long) {
        if (!g.ok || now - g.glowAt < GLOW_MS) return
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        if (tinyFbo == 0) tinyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        if (g.glow == 0) g.glow = tinyTexture()
        glBindFramebuffer(GL_FRAMEBUFFER, tinyFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, g.glow, 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) {
            glViewport(0, 0, PictureCheck.W, PictureCheck.H)
            val glass = r.inset(WindowFrames.Geo(r, w, h).tf)
            drawVideo(f, PaneFit.Rect(0.0, 0.0, PictureCheck.W.toDouble(), PictureCheck.H.toDouble()), PictureCheck.W, PictureCheck.H, if (g.glowAt == 0L) 1f else 0.25f, fit = glass)
            g.glowAt = now
        }
        glBindFramebuffer(GL_FRAMEBUFFER, was)
        glViewport(0, 0, w, h)
    }

    private fun tinyTexture(w: Int = PictureCheck.W, h: Int = PictureCheck.H): Int {
        val t = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, t)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, 0)
        return t
    }

    private var titleOf: String? = null
    private var titleAt = 0L
    private var titleCam: String? = null

    /** Where the room has just arrived, on the front wall for a few seconds: the place, its time and weather. */
    private fun drawTitle(p: io.github.bogdanr.polyorama.core.windows.WindowPlace?, w: Int, h: Int, scale: Float, now: Long) {
        val cam = if (p == null) null else WindowsStore.soloSource()?.let { WindowsStore.sources[it] }
        val id = p?.id ?: WindowsStore.placeId()
        if (cam?.id != titleCam) { titleCam = cam?.id; titleAt = now }
        if (id != titleOf) { titleOf = id; titleAt = now }
        if (now - titleAt > TITLE_MS || WindowsStore.mySurface() != io.github.bogdanr.polyorama.core.room.Surface.FRONT) return
        if (p == null) {
            val t = label("title", ctx.getString(R.string.windows_home), scale * 1.3f, null)
            quad(t, w / 2.0 - t.w / 2, (48 * scale).toDouble(), w, h)
            return
        }
        val name = p.title(ctx.resources.configuration.locales[0]?.language ?: "en")
        // One camera at a time: its own name and place ("Jellies, Georgia Aquarium").
        val at = cam?.let { it.copy(place = listOf(it.name, it.place).filter { s -> s.isNotEmpty() }.distinct().joinToString(", ")) } ?: Source("place-${p.id}", name, "", place = name, tz = p.tz, lat = p.lat, lon = p.lon)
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
        val live = LiveFeed(ctx, src, main, patient = true)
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
        glasses.forEach { it.free(gl) }; glasses = emptyList(); glassFor = null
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
     * and the weather there. A window without a picture says nothing (owner 2026-12-23: the words over it looked like a
     * glitch): the web page names it.
     */
    private fun drawLabels(p: Pane, src: Source, glass: Glass, g: PaneFit.Rect, w: Int, h: Int, scale: Float) {
        val pad = (14 * scale).toDouble()
        val live = glass.veil.mist <= 0.0
        if (p.style == Style.MONITOR) {
            val name = label("name:${src.id}", (if (live) "● " else "○ ") + src.name, scale, if (live) Design.ALERT else Design.DIM)
            quad(name, g.l + pad, g.b + pad, w, h)
            val line = PlaceLine.text(src, System.currentTimeMillis(), WindowsPlaces.tempC(src))
            if (line.isNotEmpty()) {
                val c = label("place:${src.id}", line, scale, null)
                quad(c, g.r - pad - c.w, g.t - pad - c.h, w, h)
            }
        }
    }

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
        /** No new picture for this long: it stands still (a slow webcam sends one a second). */
        private const val STILL_MS = 2_500L
        /** ... and this long: the stream is opened again. */
        private const val STALL_MS = 15_000L
        /** A picture this old is not where the view left off. */
        private const val OLD_MS = 8_000L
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
        /** Test frames as after this many seconds without a picture (0: as it is). */
        @Volatile private var labLost = 0.0
        @Volatile private var labFeeds: List<LiveFeed> = emptyList()
        /** Nobody asks for test frames any more: their streams are let go (the next one takes them again). */
        private val labEnd = Runnable { labFeeds.forEach { it.pause() } }

        /** What the next test frames show: [panes] (JSON, as a wall's; null: this wall's own), [open] 0..1, [lost] s without a picture. */
        fun labView(panes: String?, open: Double, lost: Double) {
            labLost = lost.coerceIn(0.0, 600.0)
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

        /** A picture of ours in a glass (y up, premultiplied), round in a porthole. */
        private const val FS_GLASS = """#version 300 es
            precision highp float;
            in vec2 v_px;
            in vec2 v_uv;
            uniform sampler2D u_tex;
            uniform float u_circle;
            out vec4 o;
            void main() {
                vec2 q = vec2(v_uv.x, 1.0 - v_uv.y);
                o = texture(u_tex, q);
                if (u_circle > 0.0) o *= clamp((1.0 - length(q * 2.0 - 1.0)) * u_circle + 0.5, 0.0, 1.0);
            }
        """

        /**
         * What a glass shows when its camera's picture is away: the last one ([u_hold]) ever softer, its mist growing in
         * from the edges in the picture's own colours, then the night. Premultiplied; the live picture may be under it.
         */
        private const val FS_VEIL = """#version 300 es
            precision highp float;
            in vec2 v_px;
            in vec2 v_uv;
            uniform sampler2D u_hold;
            uniform vec4 u_quad;
            uniform vec3 u_size;   // the kept picture's px, and whether there is one
            uniform vec4 u_look;   // mist, dusk, kind, seconds
            out vec4 o;
            $NOISE
            // Smooth at any size (a cubic B-spline in four looks): a small copy drawn large shows no squares.
            vec3 soft(vec2 uv, float lod) {
                vec2 s = max(u_size.xy / exp2(lod), 1.0);
                vec2 p = uv * s - 0.5; vec2 i = floor(p); vec2 f = p - i; vec2 g = 1.0 - f;
                vec2 w0 = g * g * g / 6.0; vec2 w1 = (4.0 - 3.0 * f * f * (2.0 - f)) / 6.0;
                vec2 w3 = f * f * f / 6.0; vec2 w2 = 1.0 - w0 - w1 - w3;
                vec2 a = w0 + w1; vec2 b = w2 + w3;
                vec2 u0 = (i - 0.5 + w1 / a) / s; vec2 u1 = (i + 1.5 + w3 / b) / s;
                return (textureLod(u_hold, u0, lod).rgb * a.x + textureLod(u_hold, vec2(u1.x, u0.y), lod).rgb * b.x) * a.y
                     + (textureLod(u_hold, vec2(u0.x, u1.y), lod).rgb * a.x + textureLod(u_hold, u1, lod).rgb * b.x) * b.y;
            }
            void main() {
                vec2 q = vec2(v_uv.x, 1.0 - v_uv.y);
                float mist = u_look.x; float dusk = u_look.y;
                vec2 px = u_quad.zw - u_quad.xy;
                vec2 k = q * px / px.y;
                bool water = u_look.z > 2.5;
                vec3 b = u_size.z > 0.5 ? soft(q, 2.0 + 4.0 * smoothstep(0.0, 0.55, mist)) : vec3(0.0);
                float l = dot(b, vec3(0.30, 0.59, 0.11));
                float n = 0.6 * vnoise(k * 3.0 + vec2(u_look.w * 0.02, -u_look.w * 0.013)) + 0.4 * vnoise(k * 9.0 - u_look.w * 0.015);
                float m = smoothstep(0.0, 0.7, mist);
                if (u_look.z < 1.5) {
                    // breath on a cold glass: the corners and the bottom first, the middle last
                    vec2 e = min(q, 1.0 - q) * px / px.y;
                    float edge = min(e.x, min(e.y * 0.85, 0.5));
                    float r = 1.0 - (1.0 - clamp(e.x * 2.0, 0.0, 1.0)) * (1.0 - clamp(e.y * 2.0, 0.0, 1.0));
                    m = smoothstep(0.0, 0.42, mist * 1.75 - edge * 1.4 - 0.25 * r - n * 0.38);
                }
                vec3 fog = water ? mix(b, vec3(0.02, 0.13, 0.16) * (0.5 + 1.2 * l), 0.65 * mist) * (0.85 + 0.3 * n)
                    : mix(b, vec3(l) * vec3(0.96, 1.0, 1.04), 0.45 * mist) * (1.0 - 0.10 * mist) + (0.05 + 0.10 * l) * mist * (0.7 + 0.6 * n);
                vec3 night = water ? mix(vec3(0.002, 0.012, 0.018), vec3(0.004, 0.035, 0.048), q.y) * (0.8 + 0.4 * n) + l * vec3(0.0, 0.02, 0.03)
                    : mix(vec3(0.026, 0.038, 0.078), vec3(0.008, 0.013, 0.036), smoothstep(0.0, 1.0, q.y)) + l * vec3(0.022, 0.034, 0.066);
                vec3 c = mix(fog, night, dusk) + (hash(v_px) - 0.5) / 255.0;
                float a = max(m, dusk);
                o = vec4(max(c, 0.0) * a, a);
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
