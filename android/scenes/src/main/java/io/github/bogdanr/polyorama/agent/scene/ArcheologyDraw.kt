package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import io.github.bogdanr.polyorama.scenes.R
import io.github.bogdanr.polyorama.agent.archeology.ArchInput
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx.Glsl
import io.github.bogdanr.polyorama.core.storage.Packed
import io.github.bogdanr.polyorama.core.archeology.ArchMesh
import io.github.bogdanr.polyorama.core.archeology.ArchView
import io.github.bogdanr.polyorama.core.archeology.Artefacts
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * "Archaeology" (plan archeology v1): one museum artefact, real size, lit like in a museum case
 * on the black wall.
 *
 * - The pack (`files/archeology/<id>/`, tools/archeology/pack.py) is read off the GL thread
 *   (memory-mapped) and uploaded a piece per frame: mesh, albedo, normal map.
 * - The picture is a window ([ArchView]): an off-axis frustum through the picture rectangle in
 *   metres, so the artefact at the wall plane is drawn at its true size; a tracked head (exactly
 *   one person in view) moves the eye, and the artefact shows its sides like a real object.
 * - Drawn into its own 4x (2x at 1080p) multisampled buffer with depth (the wall's surface has
 *   neither), resolved into a cached picture: while nothing moves only the cache is copied.
 * - Light is fixed in the room, not on the object: turning it moves the shading over the
 *   surface; `raking` lights it from the side at a grazing angle so inscriptions stand out.
 *
 * [sync] (the lab's offscreen frames, `GET /api/scene/frame`) loads and uploads at once.
 */
class ArcheologyDraw(private val ctx: Context, private val sync: Boolean = false) : SceneDraw {
    // ---- GL objects -------------------------------------------------------------------------
    private var prog = 0
    private var labelProg = 0
    private var emptyVao = 0
    private val u = HashMap<String, Int>()
    private val ul = HashMap<String, Int>()
    private var aniso = 0f

    /** One level of detail on the GPU. */
    private class MeshGpu(val vao: Int, val bufs: IntArray, val count: Int, val min: FloatArray, val ext: FloatArray, val tangents: Boolean,
                          val indexType: Int = GL_UNSIGNED_INT)

    /**
     * An artefact on the GPU: [still] = the detailed mesh drawn once the view rests (with MSAA),
     * [move] = a light one drawn while it turns, zooms or follows a head (may be [still] itself).
     */
    private class Gpu(val id: String, val dimsM: FloatArray) {
        var still: MeshGpu? = null
        var move: MeshGpu? = null
        var albedo = 0
        var normal = 0
        var normalXa = false
        /** The baked map is in object space (Blender axes): no tangent frame per pixel. */
        var normalObj = false
        var done = false
        val complete get() = done
    }
    private var gpu: Gpu? = null

    /** A pack read from disk, waiting for the GL thread. */
    private class Loaded(
        val id: String, val mesh: ArchMesh, val move: ArchMesh?, val albedo: Ktx?, val normal: Ktx?, val normalXa: Boolean, val normalObj: Boolean, val dimsM: FloatArray,
        val lod: Int, val moveLod: Int, val skip: Int, val loadMs: Long, val key: String,
        /** [mesh]'s indices as 16 bits when they fit, made here (off the GL thread), else null. */
        val idx16: ByteBuffer?,
    )
    @Volatile private var loaded: Loaded? = null
    private var stage = 0
    @Volatile private var loadingKey = ""
    @Volatile private var loadError: String? = null

    /** A framebuffer of renderbuffers (colour + optional depth), [samples] 0 = single-sampled. */
    private class Fbo {
        var fbo = 0; var color = 0; var depth = 0; var w = 0; var h = 0; var samples = -1
        fun ensure(w: Int, h: Int, want: Int, withDepth: Boolean) {
            val maxS = IntArray(1).also { glGetIntegerv(GL_MAX_SAMPLES, it, 0) }[0]
            val s = min(maxS, want)
            if (fbo != 0 && this.w == w && this.h == h && samples == s) return
            free()
            val ids = IntArray(2); glGenRenderbuffers(2, ids, 0)
            color = ids[0]; depth = if (withDepth) ids[1] else 0
            if (!withDepth) glDeleteRenderbuffers(1, intArrayOf(ids[1]), 0)
            glBindRenderbuffer(GL_RENDERBUFFER, color)
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, s, GL_RGBA8, w, h)
            if (withDepth) {
                glBindRenderbuffer(GL_RENDERBUFFER, depth)
                glRenderbufferStorageMultisample(GL_RENDERBUFFER, s, GL_DEPTH_COMPONENT24, w, h)
            }
            fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, color)
            if (withDepth) glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth)
            val st = glCheckFramebufferStatus(GL_FRAMEBUFFER)
            if (st != GL_FRAMEBUFFER_COMPLETE) SceneStats.err("archeology: framebuffer $st (${w}x$h x$s)")
            this.w = w; this.h = h; samples = s
        }
        fun free() {
            if (fbo != 0) glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            val rb = listOf(color, depth).filter { it != 0 }.toIntArray()
            if (rb.isNotEmpty()) glDeleteRenderbuffers(rb.size, rb, 0)
            fbo = 0; color = 0; depth = 0; w = 0; h = 0; samples = -1
        }
        fun forget() { fbo = 0; color = 0; depth = 0; w = 0; h = 0; samples = -1 }
    }
    /** The frame as drawn (multisampled, with depth), and its resolved copy kept while nothing changes. */
    private val renderFb = Fbo()
    private val cache = Fbo()
    private var cacheKey = ""

    // ---- Motion state (GL thread) -------------------------------------------------------------
    private var yaw = 0.0
    private var zoom = 1.0
    private var ex = 0.0; private var ey = 0.0
    private var yawV = 0.0; private var zoomV = 0.0
    private val dampOut = DoubleArray(2)

    /** One step of a critically damped spring from [x] (speed [v]) towards [target]: exact, so any frame time is stable. */
    private fun damp(x: Double, v: Double, target: Double, dt: Double): DoubleArray {
        val w = SPRING_W
        val x0 = x - target
        val e = exp(-w * dt)
        val t = (v + w * x0) * dt
        dampOut[0] = target + (x0 + t) * e
        dampOut[1] = (v - w * t) * e
        return dampOut
    }
    private var lastT = -1.0
    private var shownAt = -1.0
    private var swayW = 0.0
    private val headFilter = io.github.bogdanr.polyorama.core.paint.OneEuro(HEAD_MIN_CUTOFF, HEAD_BETA)
    private var headSeenMs = 0L
    private var headW = 0.0
    /** The Kinect frame the filter last took ([BodySnap.frameMs]): each frame once, at its own time. */
    private var headFrameMs = 0L
    private var upT0 = 0L
    /** The filtered head, glided each drawn frame (the Kinect's 30 steps a second, smoothed). */
    private var gx = 0.0; private var gy = 0.0
    private var liveAtMs = 0L
    private var cpuHead = 0.0; private var cpuRender = 0.0; private var cpuCopy = 0.0
    private var item: String? = null
    private var moving = true

    // Label
    private var labelTex = 0; private var labelW = 0; private var labelH = 0; private var labelKey = ""

    // Picture size (metres), re-read every 10 s
    private var picWm = 0f; private var picHm = 0f; private var picAtMs = 0L

    // Kinect
    private val snap = BodySnap()
    private val q = FloatArray(3)

    private val proj = FloatArray(16)
    private val mv = FloatArray(16)
    private val mvp = FloatArray(16)

    override fun created() {
        // A new context: every old id is gone with the old one.
        gpu = null; stage = 0; renderFb.forget(); cache.forget(); labelTex = 0; labelKey = ""; cacheKey = ""
        matcapTex = 0; matcapKey = ""
        prog = Gl.program(VS, FS)
        for (n in listOf("u_mvp", "u_vnormals", "u_mv", "u_proj", "u_nm", "u_min", "u_ext", "u_albedo", "u_normal", "u_hasNormal", "u_key", "u_keyCol",
            "u_fill", "u_fillCol", "u_amb", "u_spec", "u_alpha", "u_hasAlbedo", "u_tone", "u_gamma", "u_matcap", "u_feat")) u[n] = glGetUniformLocation(prog, n)
        labelProg = Gl.program(VS_RECT, FS_LABEL)
        for (n in listOf("u_res", "u_quad", "u_tex", "u_alpha")) ul[n] = glGetUniformLocation(labelProg, n)
        emptyVao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        aniso = if (glGetString(GL_EXTENSIONS)?.contains("GL_EXT_texture_filter_anisotropic") == true)
            FloatArray(1).also { glGetFloatv(MAX_ANISOTROPY, it, 0) }[0].coerceAtMost(8f) else 0f
    }

    override val wantFps: Int get() = if (moving) 0 else IDLE_FPS

    override val ready: Boolean get() = true

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val def = s.def ?: return 0
        val p = s.params
        val collection = def.option(p, "collection")
        val chosen = def.option(p, "item")
        val list = Artefacts.shown(collection)
        val art = Artefacts.itemOf(if (chosen in list) chosen else list.firstOrNull().orEmpty())
        val id = art?.id
        val dt = if (lastT < 0) 0.0 else (tS - lastT).coerceIn(0.0, 0.25)
        lastT = tS
        if (id != item) {
            item = id
            if (!sync) ArchInput.reset() // the lab keeps the bench's yaw/zoom
            yaw = 0.0; zoom = 1.0; yawV = 0.0; zoomV = 0.0; shownAt = -1.0
        }
        if (art == null || id == null) return drawMessage(ctx.getString(R.string.arch_none), w, h)
        val lang = sceneLang(ctx)
        ArchInput.turnMaxDeg = art.turnDeg ?: 0.0
        art.turnDeg?.let { ArchInput.yawDeg = ArchInput.yawDeg.coerceIn(-it, it) }
        if (id !in Artefacts.installed) {
            // First time on this unit: fetch the pack, say so quietly while it comes.
            val store = SceneHost.current.arch ?: return drawMessage(ctx.getString(R.string.arch_none), w, h)
            store.ensure(id)
            moving = true
            val pct = ((store.progress(id) ?: 0f) * 100).toInt() / 5 * 5
            val msg = if (store.failed(id) != null) ctx.getString(R.string.arch_fetch_failed, art.title(lang))
                else ctx.getString(R.string.arch_fetching, art.title(lang), pct)
            return drawMessage(msg, w, h)
        }
        val key = "$id/${ArchInput.benchLod}/${ArchInput.benchSkip}"
        if (ArchInput.reload) { ArchInput.reload = false; loadingKey = ""; if (gpu?.id == id) freeGpu() }
        if (gpu?.id != id && loadingKey != key && loaded?.key != key) startLoad(id, key)
        upload(key)
        val g = gpu?.takeIf { it.id == id && it.complete }
        if (g == null) { moving = true; return 0 }
        if (shownAt < 0) shownAt = tS

        // --- Motion: remote targets followed by a critically damped spring (owner 2026-11-06: the
        // ease-out started each tap at full speed, jerky): it speeds up gently, slows down gently,
        // and a held key's steps blend into one steady turn. Sway while nobody touches it.
        val yawT = Math.toRadians(ArchInput.yawDeg)
        damp(yaw, yawV, yawT, dt).let { yaw = it[0]; yawV = it[1] }
        damp(zoom, zoomV, ArchInput.zoom, dt).let { zoom = it[0]; zoomV = it[1] }
        // Values reach their target instead of creeping at it (a creeping value never lets the view rest).
        if (abs(yawT - yaw) < 2e-4 && abs(yawV) < 2e-3) { yaw = yawT; yawV = 0.0 }
        if (abs(ArchInput.zoom - zoom) < 1e-3 && abs(zoomV) < 1e-2) { zoom = ArchInput.zoom; zoomV = 0.0 }
        val idle = SystemClock.elapsedRealtime() - ArchInput.lastMs > SWAY_AFTER_MS && def.option(p, "turn") == "on"
        swayW += ((if (idle) 1.0 else 0.0) - swayW) * (1 - exp(-dt / 2.0))
        val sway = swayW * Math.toRadians(SWAY_DEG) * sin(2 * PI * tS / SWAY_PERIOD_S)
        // --- Parallax from one tracked head.
        val h0 = System.nanoTime()
        val head = if (!sync) head(w, h) else null
        cpuHead += ((System.nanoTime() - h0) / 1e6 - cpuHead) * 0.1
        // The head through a 1€ filter (Design: Kinect points shake by centimetres): steady while
        // someone stands, on time when they walk. A lost track (near the wall, a second person)
        // holds the last position HEAD_HOLD_MS, then the view eases home; a new person eases in.
        val nowMs = SystemClock.elapsedRealtime()
        // Fed once per Kinect frame with that frame's time: fed every drawn frame (twice per Kinect
        // frame), its speed estimate jumped between nothing and double, and the picture jerked.
        if (head != null) {
            if (snap.frameMs != headFrameMs) {
                val first = nowMs - headSeenMs > HEAD_HOLD_MS
                headFrameMs = snap.frameMs
                headFilter.filter(head[0], head[1], snap.frameMs)
                if (first) { gx = headFilter.x.toDouble(); gy = headFilter.y.toDouble() }
            }
            headSeenMs = nowMs
        } else if (nowMs - headSeenMs > HEAD_HOLD_MS) headFilter.reset()
        val glide = 1 - exp(-dt / HEAD_GLIDE_S)
        gx += (headFilter.x - gx) * glide
        gy += (headFilter.y - gy) * glide
        val tracking = nowMs - headSeenMs <= HEAD_HOLD_MS && headSeenMs > 0
        headW += ((if (tracking) 1.0 else 0.0) - headW) * (1 - exp(-dt / (if (tracking) HEAD_IN_S else BACK_S)))
        if (headW < 1e-3) headW = 0.0 else if (headW > 0.999) headW = 1.0
        // More turn side to side than the true parallax (owner 2026-11-06: walking along the wall
        // should show more of its sides); up and down true to life.
        ex = gx * GAIN_X * headW
        ey = gy * GAIN_Y * headW
        val nowLive = SystemClock.elapsedRealtime()
        if (nowLive - liveAtMs > 1000) {
            liveAtMs = nowLive
            ArchInput.live = mapOf("head" to head?.let { "%.3f,%.3f".format(it[0], it[1]) }, "eye" to "%.3f,%.3f".format(ex, ey),
                "yaw_deg" to "%.2f".format(Math.toDegrees(yaw)), "zoom" to "%.3f".format(zoom), "moving" to moving,
                "cpu_ms" to "head %.1f render %.1f copy %.1f".format(cpuHead, cpuRender, cpuCopy))
        }
        if (sync) { yaw = yawT; zoom = ArchInput.zoom }

        // --- Picture in metres; the artefact's scale (1 = real size).
        pictureSize(w, h)
        val real = def.option(p, "size") == "real"
        // Real size = the catalog's (the museum's) height; the scan is scaled to it.
        val fix = (art.hCm.toFloat() / 100f) / g.dimsM[1].coerceAtLeast(1e-4f)
        val wM = art.wCm.toFloat() / 100f; val hM = art.hCm.toFloat() / 100f; val dM = art.dCm.toFloat() / 100f
        // Room for the label beside the artefact (its width, the gap and the safe margin, in metres).
        val labelM = ((LABEL_W + LABEL_GAP) * h / WALL_H + Design.SAFE * w / Design.W) / w * picWm
        val base = ArchView.scale(wM, hM, picWm, picHm, real, labelM, dM)
        val scale = base * zoom.toFloat() * fix
        val light = def.option(p, "light")
        // The lab draws one frame: no fade-in there (it would be the first, fully dark frame).
        val fade = if (sync) 1.0 else smooth((tS - shownAt) / FADE_S)

        // Millimetres of eye movement and hundredths of a degree: below that the picture stands still.
        val frameKey = "$id ${"%.4f".format(yaw + sway)} ${"%.3f".format(zoom)} ${"%.3f".format(ex)} ${"%.3f".format(ey)} $w $h $light $real ${"%.3f".format(fade)}"
        // One mesh, one render size, whether it moves or not (owner 2026-11-06: no switch to a
        // detailed frame at rest, the picture must not shift), at the wall's native size (owner
        // 2026-11-06: 1080p on the HY450). The fine relief comes from the normal map baked from the full scan.
        val rs = ArchInput.benchScale.takeIf { it in 0.2..1.0 } ?: 1.0
        val rw = (w * rs).roundToInt().coerceAtLeast(16)
        val rh = (h * rs).roundToInt().coerceAtLeast(16)
        val samples = ArchInput.benchSamples.takeIf { it >= 0 } ?: SAMPLES
        val changed = frameKey != cacheKey
        // Bench bit 16: glFinish around our pass, so its wall time is its GPU time (stalls: bench only).
        val exact = ArchInput.benchFeat and 16 != 0
        if (exact) glFinish()
        val c0 = System.nanoTime()
        // Straight into the wall's surface (it has depth, SceneView): no buffer of our own and no
        // full-screen copy, the artefact drawn again each frame the wall asks for (5 a second when
        // still, wantFps). Our own buffer only for the lab, MSAA, a reduced scale or another target.
        val direct = !sync && Gl.target == 0 && samples == 0 && rw == w && rh == h && ArchInput.benchFeat and 128 == 0
        if (direct) {
            renderFb.free(); cache.free()
            GpuTimer.mark("arch:mesh")
            renderMesh(g, g.still!!, null, w, h, (yaw + sway).toFloat(), scale, light, fade.toFloat())
            cacheKey = frameKey
            if (exact) glFinish()
            val c1 = System.nanoTime()
            cpuRender += ((c1 - c0) / 1e6 - cpuRender) * 0.1
            cpuCopy = 0.0
            // Someone tracked: every frame (a still frame rate between steps made slow walks jerk).
            moving = changed || headW > 0
            Gl.bindTarget()
        } else {
        // Without MSAA the frame buffer itself is the kept picture: one full-screen copy a frame, not two.
        val kept = if (samples > 0) cache else renderFb
        if (changed || sync) {
            renderFb.ensure(rw, rh, samples, withDepth = true)
            if (samples > 0) cache.ensure(rw, rh, 0, withDepth = false) else cache.free()
            GpuTimer.mark("arch:mesh")
            renderMesh(g, g.still!!, renderFb, rw, rh, (yaw + sway).toFloat(), scale, light, fade.toFloat())
            if (samples > 0) {
                GpuTimer.mark("arch:resolve")
                blit(renderFb, cache, GL_NEAREST)
            }
            cacheKey = frameKey
            if (exact) glFinish()
        }
        val c1 = System.nanoTime()
        moving = changed || headW > 0
        GpuTimer.mark("arch:copy")
        glBindFramebuffer(GL_READ_FRAMEBUFFER, kept.fbo)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, Gl.target)
        glBlitFramebuffer(0, 0, kept.w, kept.h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, if (kept.w == w) GL_NEAREST else GL_LINEAR)
        val c2 = System.nanoTime()
        cpuRender += ((c1 - c0) / 1e6 - cpuRender) * 0.1
        cpuCopy += ((c2 - c1) / 1e6 - cpuCopy) * 0.1
        Gl.bindTarget()
        }
        // The museum label beside the artefact (the art gallery's look): it comes in after the
        // artefact and steps aside while someone zooms in.
        val inA = if (sync) 1.0 else smooth((tS - shownAt - 0.6) / FADE_S)
        // Gone by the first zoom step (owner: a dimmed label is unreadable on these projectors anyway).
        val la = inA * (1 - smooth((zoom - 1.0) / 0.12))
        if (la > 0.002) {
            if (inA < 0.999) moving = true
            // The artefact's footprint on the picture: half the diagonal of its plan (it turns), its height.
            val halfW = (kotlin.math.sqrt(wM * wM + dM * dM) / 2 * base) / picWm * w
            val halfH = (hM / 2 * base) / picHm * h
            drawLabel(art, lang, base, w, h, w / 2f + halfW, w / 2f - halfW, h / 2f - halfH, la.toFloat())
        }
        return 1
    }

    // ---- Kinect -----------------------------------------------------------------------------

    /** The one tracked person's head, metres from the picture's centre (x right, y up); null otherwise. */
    private fun head(w: Int, h: Int): FloatArray? {
        if (!SceneHost.current.bodies(snap) || snap.n != 1) return null
        val person = snap.people[0]
        val o = BodyFrame.Staples.HEAD * 3
        if (!person.known(BodyFrame.Staples.HEAD)) return null
        // A head at the edge of the Kinect's view (close to it, bending low) is guessed: hold the last one.
        if (person.cutTop) return null
        if (!snap.room.toWallPx(person.pred[o], person.pred[o + 1], person.pred[o + 2], snap.pitchDeg, w, h, q)) return null
        val ppm = q[2].takeIf { it > 1f } ?: return null
        return floatArrayOf(((q[0] - w / 2f) / ppm).coerceIn(-2f, 2f), ((h / 2f - q[1]) / ppm).coerceIn(-1.5f, 1.5f))
    }

    // ---- Picture size -------------------------------------------------------------------------

    private fun pictureSize(w: Int, h: Int) {
        val now = SystemClock.elapsedRealtime()
        if (picWm > 0 && now - picAtMs < 10_000) return
        picAtMs = now
        val host = SceneHost.current
        val widthCm = host.pictureWidthCm()
        val hCm = if (widthCm > 0) widthCm.toDouble() * h / w
            else host.setting("picture_h_cm")?.toDoubleOrNull() ?: 150.0
        picHm = (hCm / 100).toFloat()
        picWm = picHm * w / h
    }

    // ---- Drawing ------------------------------------------------------------------------------

    private fun blit(from: Fbo, to: Fbo, filter: Int) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, from.fbo)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, to.fbo)
        glBlitFramebuffer(0, 0, from.w, from.h, 0, 0, to.w, to.h, GL_COLOR_BUFFER_BIT, filter)
    }

    /** Draws the artefact into [fb], or into the wall's own surface (already cleared to black) when null. */
    private fun renderMesh(g: Gpu, m: MeshGpu, fb: Fbo?, w: Int, h: Int, yawR: Float, scale: Float, light: String, alpha: Float) {
        glBindFramebuffer(GL_FRAMEBUFFER, fb?.fbo ?: Gl.target)
        glViewport(0, 0, w, h)
        glClearColor(0f, 0f, 0f, 1f)
        glClearDepthf(1f)
        glDepthMask(true)
        // A clear on a tiled GPU: nothing read back. The wall's surface is cleared already, depth only.
        glClear(if (fb == null) GL_DEPTH_BUFFER_BIT else GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glEnable(GL_DEPTH_TEST)
        glDepthFunc(GL_LEQUAL)
        glDisable(GL_CULL_FACE) // scans are open shells: both sides
        glDisable(GL_BLEND)
        val ez = ArchView.EYE_M
        val depth = max(g.dimsM[2], max(g.dimsM[0], g.dimsM[1])) * scale
        ArchView.projection(proj, picWm, picHm, ex.toFloat(), ey.toFloat(), ez, max(0.05f, ez - depth * 2), ez + depth * 2 + 1f)
        ArchView.modelView(mv, yawR, 0f, scale, 0f, ex.toFloat(), ey.toFloat(), ez)
        glUseProgram(prog)
        ArchView.mul(mvp, proj, mv)
        glUniformMatrix4fv(u.getValue("u_mvp"), 1, false, mvp, 0)
        // Normal matrix: the rotation alone (the scale divided out), so normals stay unit length.
        val nm = floatArrayOf(mv[0], mv[1], mv[2], mv[4], mv[5], mv[6], mv[8], mv[9], mv[10])
        for (q in nm.indices) nm[q] /= scale
        glUniformMatrix3fv(u.getValue("u_nm"), 1, false, nm, 0)
        glUniform3fv(u.getValue("u_min"), 1, m.min, 0)
        glUniform3fv(u.getValue("u_ext"), 1, m.ext, 0)
        val it = Artefacts.catalog.item(g.id)
        // Tone levels (sRGB black/white) as a linear-light multiply-add: (lin - black^2) / (white^2 - black^2).
        val bt = ArchInput.benchTone
        val black = bt[0].takeIf { !it.isNaN() } ?: it?.black ?: 0f
        val white = bt[1].takeIf { !it.isNaN() } ?: it?.white ?: 1f
        val gam = bt[2].takeIf { !it.isNaN() } ?: it?.gamma ?: 1f
        // "bright" (a room in daylight) also lifts the whole artefact; the shoulder keeps highlights.
        val k = (it?.exposure ?: 1f) * (if (light == "bright") BRIGHT_GAIN else 1f) / max(white * white - black * black, 0.01f)
        glUniform3f(u.getValue("u_tone"), k, -black * black * k, 0f)
        glUniform1f(u.getValue("u_gamma"), gam)
        glUniform1f(u.getValue("u_alpha"), alpha)
        val l = lighting(light)
        ensureMatcap(l, it?.roughness ?: 0.7f, it?.specular ?: 0.25f)
        glUniform3f(u.getValue("u_keyCol"), l.keyCol[0], l.keyCol[1], l.keyCol[2])
        glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, matcapTex)
        glUniform1i(u.getValue("u_matcap"), 2)
        if (ArchInput.benchFeat and 1 != 0) glEnable(GL_CULL_FACE) // bench: hidden back faces skipped
        glUniform1f(u.getValue("u_feat"), when { ArchInput.benchFeat and 8 != 0 -> 2f; ArchInput.benchFeat and 4 != 0 -> 1f; else -> 0f })
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, g.albedo)
        glUniform1i(u.getValue("u_albedo"), 0)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, g.normal)
        glUniform1i(u.getValue("u_normal"), 1)
        val objMap = g.normal != 0 && g.normalObj && ArchInput.benchFeat and 12 == 0
        glUniform1f(u.getValue("u_hasNormal"), if (objMap) 2f else 0f)
        glUniform1f(u.getValue("u_vnormals"), if (objMap) 0f else 1f)
        glUniform1f(u.getValue("u_hasAlbedo"), if (g.albedo != 0) 1f else 0f)
        glBindVertexArray(m.vao)
        val drawn = if (ArchInput.benchFeat and 64 != 0) m.count / 12 * 3 else m.count // bench: a quarter of the triangles
        if (ArchInput.benchFeat and 32 == 0) glDrawElements(GL_TRIANGLES, drawn, m.indexType, 0)
        glBindVertexArray(0)
        // The depth buffer is only needed inside this pass: a tiled GPU then never writes it to
        // memory (8 MB a frame at 1080p).
        glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, intArrayOf(if (fb == null) GL_DEPTH else GL_DEPTH_ATTACHMENT), 0)
        glActiveTexture(GL_TEXTURE0)
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_CULL_FACE)
    }

    /** The room's lights, fixed to the viewer (a museum case): directions in eye space, colours linear. */
    /** [rim]: light grazing the silhouette from behind (strength at the very edge), so a dark artefact's outline stands off the black wall. */
    private class Lights(val key: FloatArray, val keyCol: FloatArray, val fill: FloatArray, val fillCol: FloatArray, val amb: Float, val name: String, val rim: Float = 0f)

    private fun unit(x: Float, y: Float, z: Float): FloatArray { val l = kotlin.math.sqrt(x * x + y * y + z * z); return floatArrayOf(x / l, y / l, z / l) }

    // Owner 2026-11-06: in a room with daylight the shadow sides sank into the black wall. Museum
    // has more fill and ambient and a rim; "bright" is flatter and stronger still.
    private fun lighting(light: String) = when (light) {
        "raking" -> Lights(unit(-0.95f, 0.12f, 0.28f), floatArrayOf(2.2f, 2.1f, 1.95f), unit(0.7f, 0.2f, 0.7f), floatArrayOf(0.06f, 0.06f, 0.07f), 0.06f, "raking", 0.25f)
        "bright" -> Lights(unit(-0.35f, 0.5f, 0.79f), floatArrayOf(1.05f, 1.0f, 0.93f), unit(0.7f, 0.1f, 0.7f), floatArrayOf(0.45f, 0.46f, 0.5f), 0.5f, "bright", 0.7f)
        else -> Lights(unit(-0.42f, 0.62f, 0.66f), floatArrayOf(1.0f, 0.95f, 0.87f), unit(0.75f, 0.05f, 0.66f), floatArrayOf(0.34f, 0.35f, 0.39f), 0.32f, "museum", 0.45f)
    }

    private var matcapTex = 0
    private var matcapKey = ""

    /**
     * The lighting of every eye-space normal, worked out once on the CPU (a "matcap", owner
     * 2026-11-06: native 1080p on the HY450's Mali-G31, where per-pixel arithmetic is the cost):
     * RGB = diffuse light / 2 (key, fill, sky-ground ambient), A = the key's highlight. The shader
     * looks it up with the normal's x, y. The viewer is taken as straight ahead (the eye is metres away).
     */
    private fun ensureMatcap(l: Lights, rough: Float, spec: Float) {
        val key = "${l.name} $rough $spec"
        if (matcapTex != 0 && key == matcapKey) return
        val n = MATCAP
        val buf = ByteBuffer.allocateDirect(n * n * 4).order(ByteOrder.nativeOrder())
        val shin = Math.pow(2.0, 10.0 * (1 - rough)).toFloat() + 2f
        val sScale = spec * (shin + 8f) / 100f
        val hx = l.key[0]; val hy = l.key[1]; val hz = l.key[2] + 1f
        val hl = kotlin.math.sqrt(hx * hx + hy * hy + hz * hz)
        for (j in 0 until n) for (i in 0 until n) {
            var x = (i + 0.5f) / n * 2 - 1; var y = (j + 0.5f) / n * 2 - 1
            val rr = x * x + y * y
            if (rr > 1f) { val q = 1f / kotlin.math.sqrt(rr); x *= q; y *= q }
            val z = kotlin.math.sqrt(max(0f, 1f - x * x - y * y))
            val dk = max(0f, x * l.key[0] + y * l.key[1] + z * l.key[2])
            val df = max(0f, x * l.fill[0] + y * l.fill[1] + z * l.fill[2])
            val hemi = 0.725f + 0.275f * y
            // Rim: strongest where the surface turns away from the viewer (z -> 0), a little from above.
            val rimT = 1f - z
            val rim = l.rim * rimT * rimT * rimT * (0.75f + 0.25f * y)
            val sp = sScale * Math.pow(max(0f, (x * hx + y * hy + z * hz) / hl).toDouble(), shin.toDouble()).toFloat() * dk
            for (c in 0 until 3) {
                val d = l.amb * hemi + dk * l.keyCol[c] + df * l.fillCol[c] + rim
                buf.put((d / 2f * 255f).roundToInt().coerceIn(0, 255).toByte())
            }
            buf.put((sp * 255f).roundToInt().coerceIn(0, 255).toByte())
        }
        buf.position(0)
        if (matcapTex == 0) matcapTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, matcapTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, n, n, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        matcapKey = key
    }

    // ---- Label ----------------------------------------------------------------------------------

    /**
     * The label beside the artefact: on its right ([right] = its right edge, px), else on its left
     * ([left] = its left edge) when the right has no room; its bottom level with the artefact's
     * ([bottom], GL px from the bottom), kept inside the safe margin.
     */
    private fun drawLabel(art: io.github.bogdanr.polyorama.core.archeology.ArchCatalog.Item, lang: String, scale: Float,
                          w: Int, h: Int, right: Float, left: Float, bottom: Float, alpha: Float) {
        val k = h / WALL_H
        val key = "${art.id} $lang ${(scale * 100).roundToInt()} $w $h"
        if (key != labelKey) {
            if (labelTex != 0) glDeleteTextures(1, intArrayOf(labelTex), 0)
            labelTex = labelTexture(art, lang, scale, k)
            labelKey = key
        }
        if (labelTex == 0) return
        val gap = LABEL_GAP * k
        val safe = Design.SAFE * w / Design.W
        val x = when {
            right + gap + labelW <= w - safe -> right + gap
            left - gap - labelW >= safe -> left - gap - labelW
            else -> w - safe - labelW
        }
        val y = bottom.coerceIn(safe, max(safe, h - safe - labelH))
        quad(labelTex, x, y, labelW, labelH, w, h, alpha)
    }

    private fun quad(tex: Int, x: Float, y: Float, qw: Int, qh: Int, w: Int, h: Int, alpha: Float) {
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(labelProg)
        glBindVertexArray(emptyVao)
        glUniform2f(ul.getValue("u_res"), w.toFloat(), h.toFloat())
        glUniform4f(ul.getValue("u_quad"), x, y, qw.toFloat(), qh.toFloat())
        glUniform1f(ul.getValue("u_alpha"), alpha)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(ul.getValue("u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
    }

    private fun paint(tf: android.graphics.Typeface, size: Float, white: Float) =
        TextPaint(TextPaint.ANTI_ALIAS_FLAG or android.graphics.Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = tf; textSize = size
            val v = (255 * white).roundToInt().coerceIn(0, 255)
            color = android.graphics.Color.rgb(v, v, v)
        }

    /**
     * The art gallery's museum label (ArtDraw), for an artefact: CULTURE, *Title, date*, the
     * explanation (one or two paragraphs, dimmer), the museum; "shown at n %" only when it is not
     * real size. No credits (owner 2026-11-06: they distract; they live in the catalog). Text sizes
     * in wall units of a 720-high wall, like the gallery.
     */
    private fun labelTexture(art: io.github.bogdanr.polyorama.core.archeology.ArchCatalog.Item, lang: String, scale: Float, k: Float): Int {
        val fonts = SceneFonts
        val body = BODY * k
        val pMeta = paint(fonts.regular(ctx), body * 0.86f, 1f).apply { letterSpacing = 0.1f }
        val pTitle = paint(fonts.serifItalic(ctx), TITLE * k, 1f)
        val pBody = paint(if (body >= 19f) fonts.light(ctx) else fonts.regular(ctx), body, DESC_WHITE)
        val pSmall = paint(fonts.regular(ctx), body * 0.86f, DESC_WHITE)
        val wpx = (LABEL_W * k).roundToInt()
        val parts = ArrayList<Pair<StaticLayout, Float>>()
        fun add(text: String, p: TextPaint, lines: Int, gapBefore: Float) {
            if (text.isBlank()) return
            val l = StaticLayout.Builder.obtain(text, 0, text.length, p, wpx).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(p.textSize * 0.22f, 1f).setMaxLines(lines).setEllipsize(android.text.TextUtils.TruncateAt.END)
                .setIncludePad(false).build()
            parts += l to if (parts.isEmpty()) 0f else gapBefore
        }
        add(art.culture(lang).uppercase(), pMeta, 2, 0f)
        add(listOf(art.title(lang), art.date(lang)).filter { it.isNotBlank() }.joinToString(", "), pTitle, 3, body * 0.3f)
        for ((i, para) in art.text(lang).withIndex()) add(para, pBody, 12, body * if (i == 0) 0.9f else 0.6f)
        add(art.museum(lang), pSmall, 2, body * 0.9f)
        if (scale < 0.99f) add(ctx.getString(R.string.arch_scaled_size, (scale * 100).roundToInt()), pSmall, 2, body * 0.3f)
        val hpx = parts.sumOf { (it.first.height + it.second).toDouble() }.roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(wpx, hpx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        var y = 0f
        for ((l, gap) in parts) { y += gap; c.save(); c.translate(0f, y); l.draw(c); c.restore(); y += l.height }
        labelW = wpx; labelH = hpx
        return upload(bmp)
    }

    private fun upload(bmp: Bitmap): Int {
        val tex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, tex)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        return tex
    }

    /** One quiet centred line (no artefacts yet, one on its way): Design.DIM, the gallery's font. */
    private fun drawMessage(text: String, w: Int, h: Int): Int {
        val k = h / WALL_H
        val key = "msg $text $w"
        if (key != labelKey) {
            if (labelTex != 0) glDeleteTextures(1, intArrayOf(labelTex), 0)
            val p = paint(SceneFonts.light(ctx), Design.BODY * w / Design.W, DESC_WHITE)
            val wpx = (900 * k).roundToInt()
            val l = StaticLayout.Builder.obtain(text, 0, text.length, p, wpx).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            val bmp = Bitmap.createBitmap(wpx, l.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            l.draw(Canvas(bmp))
            labelW = wpx; labelH = bmp.height
            labelTex = upload(bmp)
            labelKey = key
        }
        quad(labelTex, (w - labelW) / 2f, (h - labelH) / 2f, labelW, labelH, w, h, 1f)
        return 1
    }

    // ---- Loading ----------------------------------------------------------------------------------

    private fun startLoad(id: String, key: String) {
        loadingKey = key
        loadError = null
        val job = { load(id, key) }
        if (sync) job() else Thread(job, "arch-load").apply { isDaemon = true }.start()
    }

    private fun load(id: String, key: String) {
        val t0 = SystemClock.elapsedRealtime()
        try {
            val dir = File(ctx.filesDir, "archeology/$id")
            val meta = JSONObject(File(dir, "meta.json").readText())
            val lods = meta.getJSONArray("lods")
            val n = lods.length()
            fun tris(i: Int) = lods.getJSONObject(i).getInt("tris")
            val lod = ArchInput.benchLod.takeIf { it in 0 until n } ?: (0 until n).firstOrNull { tris(it) <= TRIS } ?: (n - 1)
            val moveLod = lod
            val mesh = ArchMesh.parse(map(File(dir, lods.getJSONObject(lod).getString("file"))))
            val move: ArchMesh? = null
            val skip = ArchInput.benchSkip.takeIf { it >= 0 } ?: 0
            // two at a time: unpacking them is most of the wait (up to 0.7 s each on a HY450 with its lamp off)
            val second = java.util.concurrent.FutureTask { File(dir, "normal.ktx").takeIf { Packed.size(it) > 0 }?.let { Ktx.parse(map(it)) } }
            Thread(second, "arch-load-2").apply { isDaemon = true }.start()
            val albedo = File(dir, "albedo.ktx").takeIf { Packed.size(it) > 0 }?.let { Ktx.parse(map(it)) }
            val normal = second.get()
            val layout = meta.optJSONObject("textures")?.optJSONObject("normal")?.optString("layout")
            val xa = layout == "xa"
            val obj = layout == "object"
            require(albedo != null || mesh.hasColours) { "no albedo and no vertex colours" }
            val d = meta.getJSONObject("dims_cm")
            val dims = floatArrayOf(d.getDouble("w").toFloat() / 100, d.getDouble("h").toFloat() / 100, d.getDouble("d").toFloat() / 100)
            if (loadingKey != key) return // superseded
            val idx16 = shortIndices(mesh)
            loaded = Loaded(id, mesh, move, albedo, normal, xa, obj, dims, lod, moveLod, skip, SystemClock.elapsedRealtime() - t0, key, idx16)
        } catch (e: Exception) {
            loadError = e.message
            SceneHost.current.log("archeology: load $id failed: ${e.message}")
        }
    }

    /** [f] mapped and read in here (the loader thread): left to fault in, the GL thread read the
     *  textures from storage during the upload (1.3 s on a HY450 before the first artefact). */
    private fun map(f: File): ByteBuffer = try {
        RandomAccessFile(f, "r").use { r -> r.channel.map(FileChannel.MapMode.READ_ONLY, 0, r.length()).load().order(ByteOrder.LITTLE_ENDIAN) }
    } catch (_: java.io.FileNotFoundException) {
        // Kept gzipped: into shared memory, not the Java heap (two textures are 28 MB); it goes with its buffer, as a mapped file does.
        Packed.read(f) { n -> android.os.SharedMemory.create(null, n).use { it.mapReadWrite() } }.order(ByteOrder.LITTLE_ENDIAN)
    }

    /** One piece per frame (mesh, albedo, normal map), or everything at once for the lab. */
    private fun upload(key: String) {
        val l = loaded ?: return
        if (l.key != key) { loaded = null; return }
        do {
            when (stage) {
                0 -> {
                    upT0 = System.nanoTime()
                    freeGpu()
                    gpu = Gpu(l.id, l.dimsM).also { it.still = uploadMesh(l.mesh, l.idx16) }
                    stage = 1
                }
                1 -> {
                    gpu?.let { it.move = l.move?.let { m -> uploadMesh(m, shortIndices(m)) } ?: it.still }
                    stage = 2
                }
                2 -> { gpu?.albedo = l.albedo?.let { texture(it, l.skip, srgb = true) } ?: 0; stage = 3 }
                3 -> {
                    gpu?.normal = l.normal?.let { texture(it, l.skip + (if (ArchInput.benchFeat and 2 != 0) 1 else 0), srgb = false) } ?: 0
                    gpu?.normalXa = l.normalXa
                    gpu?.normalObj = l.normalObj
                    gpu?.done = true
                    stage = 0
                    loaded = null
                    loadingKey = ""
                    cacheKey = ""
                    val g = gpu
                    ArchInput.stats = mapOf("id" to l.id, "lod" to l.lod, "tris" to (g?.still?.count ?: 0) / 3, "verts" to l.mesh.vertexCount,
                        "move_lod" to l.moveLod, "move_tris" to (g?.move?.count ?: 0) / 3,
                        "tex_px" to ((l.albedo?.px ?: 0) shr l.skip), "tex_format" to l.albedo?.format?.let { "0x" + it.toString(16) },
                        "vertex_colours" to l.mesh.hasColours, "normal_map" to (l.normal != null), "load_ms" to l.loadMs,
                        "msaa" to renderFb.samples)
                    SceneHost.current.log("archeology: ${l.id} lod${l.lod} ${(g?.still?.count ?: 0) / 3} tris (moving: lod${l.moveLod}), albedo ${(l.albedo?.px ?: 0) shr l.skip} px, read ${l.loadMs} ms, upload ${(System.nanoTime() - upT0) / 1_000_000} ms")
                    return
                }
            }
            // All at once: nothing of this artefact is on the wall yet (the old one is freed at
            // stage 0), so a longer frame shows nothing, and one piece per frame at the blank
            // wall's 5 fps made the first artefact wait a second more (owner 2026-11-06).
        } while (true)
    }

    /**
     * 16-bit indices when they fit (every 50k-triangle mesh: half the index traffic), with bulk
     * copies: an index at a time through the buffers took 1.2 s on a HY450's GL thread, the first
     * artefact's whole wait (owner 2026-11-06).
     */
    private fun shortIndices(mesh: ArchMesh): ByteBuffer? {
        if (mesh.vertexCount > 65535) return null
        val n = mesh.indexCount
        val ints = IntArray(n)
        mesh.indices.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(ints)
        val shorts = ShortArray(n) { ints[it].toShort() }
        val dst = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
        dst.asShortBuffer().put(shorts)
        return dst.position(0) as ByteBuffer
    }

    private fun uploadMesh(mesh: ArchMesh, idx16: ByteBuffer?): MeshGpu {
        val ids = IntArray(4); glGenBuffers(4, ids, 0)
        val vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, ids[0])
        glBufferData(GL_ARRAY_BUFFER, mesh.vertices.remaining(), mesh.vertices, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 4, GL_UNSIGNED_SHORT, true, ArchMesh.STRIDE, 0)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(1, 2, GL_SHORT, true, ArchMesh.STRIDE, 8)
        glEnableVertexAttribArray(2)
        glVertexAttribPointer(2, 2, GL_UNSIGNED_SHORT, true, ArchMesh.STRIDE, 12)
        // Tangents and per-vertex colours are no longer read (object-space normal maps, baked
        // albedo): not uploaded, so the GPU never fetches them.
        val tan = mesh.tangents
        glDisableVertexAttribArray(3)
        glDisableVertexAttribArray(4)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ids[2])
        val short = idx16 != null
        if (idx16 != null) {
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, mesh.indexCount * 2, idx16, GL_STATIC_DRAW)
        } else {
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, mesh.indices.remaining(), mesh.indices, GL_STATIC_DRAW)
        }
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        return MeshGpu(vao, ids, mesh.indexCount, mesh.min.copyOf(), FloatArray(3) { mesh.max[it] - mesh.min[it] }, tan != null,
            if (short) GL_UNSIGNED_SHORT else GL_UNSIGNED_INT)
    }

    /** Uploads [k]'s ETC2 levels from [skip] on: level [skip] becomes the base. */
    private fun texture(k: Ktx, skip: Int, srgb: Boolean): Int {
        val s = skip.coerceIn(0, max(0, k.levels.size - 3))
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        // ASTC packs (the sRGB variant sits 0x20 above each linear ASTC format); ETC2 from v1 packs.
        val fmt = when {
            k.format in ASTC_FIRST..ASTC_LAST -> if (srgb) k.format + ASTC_SRGB_OFFSET else k.format
            srgb -> GL_COMPRESSED_SRGB8_ETC2
            else -> GL_COMPRESSED_RGB8_ETC2
        }
        for (i in s until k.levels.size) {
            val side = k.px shr i
            val data = k.levels[i]
            glCompressedTexImage2D(GL_TEXTURE_2D, i - s, fmt, side, side, 0, data.remaining(), data)
        }
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, k.levels.size - 1 - s)
        // Bilinear in the nearest mip level: half the texel reads of trilinear (bench p1, 1080p).
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        // Anisotropy costs several taps per pixel on a Mali-G31: a little, only where it shows (bench: aniso=).
        val an = ArchInput.benchAniso.takeIf { it >= 1 }?.toFloat() ?: ANISO
        if (aniso > 1f && an > 1f) glTexParameterf(GL_TEXTURE_2D, TEXTURE_MAX_ANISOTROPY, min(aniso, an))
        return id
    }

    private fun freeGpu() {
        val g = gpu ?: return
        gpu = null
        for (m in listOfNotNull(g.still, g.move).distinct()) {
            glDeleteBuffers(m.bufs.size, m.bufs, 0)
            glDeleteVertexArrays(1, intArrayOf(m.vao), 0)
        }
        val t = listOf(g.albedo, g.normal).filter { it != 0 }.toIntArray()
        if (t.isNotEmpty()) glDeleteTextures(t.size, t, 0)
    }

    override fun stopped() {
        loaded = null; loadingKey = ""; stage = 0; item = null
        if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) {
            gpu = null; renderFb.forget(); cache.forget(); labelTex = 0; labelKey = ""; matcapTex = 0; matcapKey = ""; return
        }
        freeGpu()
        renderFb.free(); cache.free()
        if (matcapTex != 0) glDeleteTextures(1, intArrayOf(matcapTex), 0)
        matcapTex = 0; matcapKey = ""
        if (labelTex != 0) glDeleteTextures(1, intArrayOf(labelTex), 0)
        labelTex = 0; labelKey = ""; cacheKey = ""
    }

    private fun smooth(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }

    /** A KTX 1 file of ETC2 RGB levels (tools/archeology/pack.py); [levels] are views into the mapped file. */
    class Ktx(val px: Int, val format: Int, val levels: List<ByteBuffer>) {
        companion object {
            fun parse(b: ByteBuffer): Ktx {
                val id = ByteArray(12).also { b.position(0); b.get(it) }
                require(id[1] == 'K'.code.toByte() && id[5] == '1'.code.toByte()) { "not a KTX 1 file" }
                val endian = b.int
                require(endian == 0x04030201) { "KTX byte order" }
                b.int; b.int; b.int // glType, glTypeSize, glFormat
                val internal = b.int
                require(internal == GL_COMPRESSED_RGB8_ETC2 || internal in ASTC_FIRST..ASTC_LAST) { "KTX format 0x${internal.toString(16)}" }
                b.int // base internal format
                val w = b.int; b.int; b.int; b.int; b.int
                val n = b.int
                val kv = b.int
                b.position(b.position() + kv)
                val levels = ArrayList<ByteBuffer>()
                for (i in 0 until n) {
                    val size = b.int
                    val d = b.duplicate(); d.limit(b.position() + size)
                    levels += d.slice()
                    b.position(b.position() + ((size + 3) and 3.inv()))
                }
                return Ktx(w, internal, levels)
            }
        }
    }

    private companion object {
        /** The most triangles drawn automatically (bench: `POST /api/archeology/bench?lod=`). */
        /**
         * The one mesh drawn and its MSAA (bench p1 HY450, Rosetta moving, 1280 x 720): 25k 15 ms /
         * 16 fps, 50k 18 ms / 19 fps, 150k 31 ms / 14 fps without MSAA; MSAA 2x or 4x adds 10-25 ms
         * (~11 fps). The relief beyond 50k triangles is in the baked normal map.
         */
        const val TRIS = 50_000
        const val SAMPLES = 0
        const val ANISO = 2f
        const val IDLE_FPS = 5
        /** The remote's spring (rad/s): a 15° tap settles in about half a second. */
        const val SPRING_W = 8.0
        /** Extra light on the artefact with the "bright" option. */
        const val BRIGHT_GAIN = 1.4f
        /** The gallery's label (ArtDraw, Hang): wall units of a 720-high wall; a little wider for two paragraphs. */
        const val WALL_H = 720f
        const val BODY = 14.5f
        const val TITLE = 21f
        const val DESC_WHITE = 0.7f
        const val LABEL_W = 300f
        const val LABEL_GAP = 18f
        /** 1€ filter on the head in metres: 0.5 Hz at rest (no tremor), opening up with speed (m/s). */
        const val HEAD_MIN_CUTOFF = 0.5f
        const val HEAD_BETA = 0.9f
        const val HEAD_HOLD_MS = 1200L
        const val HEAD_GLIDE_S = 0.06
        const val GAIN_X = 1.8
        const val GAIN_Y = 1.0
        const val HEAD_IN_S = 0.6
        const val BACK_S = 0.6
        const val FADE_S = 0.8
        const val SWAY_AFTER_MS = 8_000L
        const val SWAY_DEG = 18.0
        const val SWAY_PERIOD_S = 36.0
        const val MAX_ANISOTROPY = 0x84FF
        /** GL_COMPRESSED_RGBA_ASTC_4x4_KHR .. 12x12; + 0x20 = the SRGB8_ALPHA8 variant. */
        const val ASTC_FIRST = 0x93B0
        const val ASTC_LAST = 0x93BD
        const val ASTC_SRGB_OFFSET = 0x20
        /** The lighting lookup's size: smooth at any zoom (bilinear), 64 KB. */
        const val MATCAP = 128
        const val TEXTURE_MAX_ANISOTROPY = 0x84FE

        /**
         * Vertex cost rules (bench p1: 50k triangles cost ~14 ms on the Mali-G31 before a pixel is
         * drawn): only what the pixel shader reads leaves this shader, in mediump (a tiled GPU
         * writes every output of every vertex to memory); no per-vertex pow.
         */
        const val VS = """#version 300 es
layout(location = 0) in vec4 a_pos;
layout(location = 1) in vec2 a_nrm;
layout(location = 2) in vec2 a_uv;
uniform highp mat4 u_mvp;
uniform highp mat3 u_nm;
uniform highp vec3 u_min;
uniform highp vec3 u_ext;
uniform float u_vnormals;
out mediump vec3 v_n;
out mediump vec2 v_uv;
void main() {
    vec3 p = u_min + a_pos.xyz * u_ext;
    gl_Position = u_mvp * vec4(p.x, p.y, p.z, 1.0);
    v_uv = a_uv;
    if (u_vnormals > 0.5) {
        // Octahedral normal (only when there is no object-space map to read instead).
        vec3 n;
        n.x = a_nrm.x;
        n.y = a_nrm.y;
        n.z = 1.0 - abs(a_nrm.x) - abs(a_nrm.y);
        if (n.z < 0.0) {
            float x = (1.0 - abs(a_nrm.y)) * (a_nrm.x >= 0.0 ? 1.0 : -1.0);
            float y = (1.0 - abs(a_nrm.x)) * (a_nrm.y >= 0.0 ? 1.0 : -1.0);
            n.x = x;
            n.y = y;
        }
        v_n = u_nm * normalize(n);
    } else {
        v_n = vec3(0.0, 0.0, 1.0);
    }
}"""

        /**
         * Per-pixel cost rules (bench p1: a zoomed artefact fills the frame, so every operation
         * counts): mediump; sRGB handled as x^2 / sqrt (close to 2.2 on a projector); tone levels
         * as one multiply-add; the shoulder as a rational curve instead of exp; no dither (the
         * scans are textured, they never band).
         */
        const val FS = """#version 300 es
precision mediump float;
uniform sampler2D u_albedo;
uniform sampler2D u_normal;
uniform sampler2D u_matcap;
uniform float u_hasNormal;
uniform float u_hasAlbedo;
uniform vec3 u_tone;
uniform float u_gamma;
uniform vec3 u_keyCol;
uniform float u_alpha;
uniform float u_feat; // bench: 1 = no normal map, 2 = no normal map and no albedo
// Shared with the vertex shader: the same precision there and here, or the program fails to link (Mali L0001).
uniform highp mat3 u_nm;
in mediump vec3 v_n;
in mediump vec2 v_uv;
out vec4 o;
void main() {
    vec3 n;
    if (u_hasNormal > 1.5 && u_feat < 0.5) {
        // Object-space map (Blender axes x, y, z -> GL x, z, -y), turned into eye space.
        vec3 b = texture(u_normal, v_uv).rgb * 2.0 - 1.0;
        n = u_nm * vec3(b.x, b.z, -b.y);
    } else {
        n = v_n;
    }
    if (!gl_FrontFacing) n = -n;
    // All the lighting in one lookup (ensureMatcap): RGB = diffuse / 2, A = highlight.
    vec4 L = texture(u_matcap, n.xy * 0.5 + 0.5);
    vec3 alb = u_hasAlbedo > 0.5 && u_feat < 1.5 ? texture(u_albedo, v_uv).rgb : vec3(0.5);
    // Tone levels as one multiply-add in linear light (u_tone = scale, offset); gamma only when set.
    alb = clamp(alb * u_tone.x + u_tone.y, 0.0, 1.0);
    // Gamma near 1 as a quadratic blend (x^g ~ x + (g-1)(x^2 - x)): no pow per pixel.
    alb = alb + (u_gamma - 1.0) * (alb * alb - alb);
    vec3 c = (alb * L.rgb * 2.0 + L.a * u_keyCol) * u_alpha;
    // Linear up to 0.7, then a soft shoulder towards white (the projector's useful range).
    vec3 over = max(c - 0.7, 0.0);
    c = c - over + over / (1.0 + over / 0.3);
    o = vec4(sqrt(c), 1.0);
}"""

        const val VS_RECT = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_quad;
out vec2 v_uv;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_uv = q;
    vec2 px = u_quad.xy + q * u_quad.zw;
    gl_Position = vec4(px / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS_LABEL = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform float u_alpha;
in vec2 v_uv;
out vec4 o;
void main() {
    o = texture(u_tex, vec2(v_uv.x, 1.0 - v_uv.y)) * u_alpha;
}"""
    }
}
