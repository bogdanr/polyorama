package io.github.bogdanr.polyorama.agent.mood

import android.content.Context
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30.*
import android.view.Display
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.mood.MoodIssue
import io.github.bogdanr.polyorama.core.mood.MoodPack
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The mood lab (content packs v5): a small offscreen GL context of its own, on its own thread,
 * where a pack is compiled (and its binaries cached, so the wall only loads them), measured on
 * this GPU at this panel's size, and drawn to a PNG for the Studio and agents (`frame.png`).
 * Nothing here touches the wall's own context: a pack being checked never costs the show a frame
 * beyond sharing the GPU for the few seconds of a bench.
 */
class MoodLab private constructor(private val ctx: Context) {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "mood-lab").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ectx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var renderer: MoodRenderer? = null
    private var fbo = 0
    private var tex = 0
    private var depth = 0
    private var fw = 0
    private var fh = 0

    /** This projector's panel (benches run at its real size). */
    val panel: Pair<Int, Int> by lazy {
        val d = (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        val p = android.graphics.Point()
        @Suppress("DEPRECATION") d?.getRealSize(p)
        val w = maxOf(p.x, p.y).takeIf { it > 0 } ?: 1280
        val h = minOf(p.x, p.y).takeIf { it > 0 } ?: 720
        w to h
    }

    class Compile(val ok: Boolean, val issues: List<MoodIssue>, val ms: Long)

    enum class Verdict { OK, LOWER, REFUSE }

    /** What this projector will do with a mood: its background scale and frame rate here. */
    class Bench(
        val verdict: Verdict, val scale: Float, val fps: Int, val meanMs: Double, val maxMs: Double,
        val w: Int, val h: Int, val why: String, val tries: List<Pair<Float, Double>>,
    ) {
        fun json(): Json.Obj = Json.obj(
            "verdict" to verdict.name.lowercase(), "scale" to scale, "fps" to fps,
            "mean_ms" to Math.round(meanMs * 10) / 10.0, "max_ms" to Math.round(maxMs * 10) / 10.0,
            "panel" to "${w}x$h", "why" to why,
            "tries" to tries.map { Json.obj("scale" to it.first, "mean_ms" to Math.round(it.second * 10) / 10.0) },
        )
        fun summary() = "${verdict.name.lowercase()} ${(scale * 100).toInt()}% @${fps}fps ${"%.1f".format(meanMs)} ms"
    }

    private fun <T> onLab(timeoutS: Long, f: () -> T): T = exec.submit(Callable {
        ensure()
        f()
    }).get(timeoutS, TimeUnit.SECONDS)

    private fun ensure() {
        if (ectx != EGL14.EGL_NO_CONTEXT) return
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(dpy, v, 0, v, 1)
        val attrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE,
        )
        val cfg = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, attrs, 0, cfg, 0, 1, n, 0)
        if (n[0] == 0) throw IllegalStateException("mood lab: no EGL config")
        ectx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        surf = EGL14.eglCreatePbufferSurface(dpy, cfg[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ectx)) throw IllegalStateException("mood lab: eglMakeCurrent failed")
        renderer = MoodRenderer(ctx).also { it.created() }
        AgentLog.add("moods: lab ready (${glGetString(GL_RENDERER)}, panel ${panel.first}x${panel.second})")
    }

    private fun target(w: Int, h: Int) {
        if (fbo == 0) {
            fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            tex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        }
        if (w != fw || h != fh) {
            glBindTexture(GL_TEXTURE_2D, tex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
            // a depth buffer as the walls' own (16 bits): scenes that draw in depth (Prism's city) need one
            if (depth == 0) depth = IntArray(1).also { glGenRenderbuffers(1, it, 0) }[0]
            glBindRenderbuffer(GL_RENDERBUFFER, depth)
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, w, h)
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth)
            fw = w; fh = h
        }
    }

    /** Frees the lab's big buffers after a job (it may sit idle for days). */
    private fun idle() {
        renderer?.trim()
        if (fbo != 0) { glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteTextures(1, intArrayOf(tex), 0) }
        if (depth != 0) glDeleteRenderbuffers(1, intArrayOf(depth), 0)
        fbo = 0; tex = 0; fw = 0; fh = 0; depth = 0
    }

    /** Compiles every program of [p] on this GPU (and caches the binaries). */
    fun compile(p: MoodPack): Compile = try {
        onLab(60) {
            val t0 = System.nanoTime()
            val mp = renderer!!.load(p)
            val issues = mp.issues + memory(p)
            val ok = mp.ok && issues.none { it.level == MoodIssue.Level.ERROR }
            mp.release()
            Compile(ok, issues, (System.nanoTime() - t0) / 1_000_000)
        }
    } catch (e: Exception) {
        Compile(false, listOf(MoodIssue.error("engine", "compile: ${e.cause?.message ?: e.message}")), 0)
    }

    /** Same as [compile]: done at install so starting the mood is a binary load. */
    fun cache(p: MoodPack) { compile(p) }

    fun forget(@Suppress("UNUSED_PARAMETER") id: String) { /* binaries are keyed by source; old ones age out (ProgramCache.MAX_FILES) */ }

    /** Atlas memory (decoded RGBA plus mips): the one hard memory limit. */
    private fun memory(p: MoodPack): List<MoodIssue> {
        val name = p.manifest?.sprites?.atlas ?: return emptyList()
        val b = p.files[name] ?: return emptyList()
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
        val bytes = o.outWidth.toLong() * o.outHeight * 4 * 4 / 3
        return when {
            o.outWidth <= 0 -> listOf(MoodIssue.error(name, "not an image this projector can read"))
            o.outWidth > 4096 || o.outHeight > 4096 -> listOf(MoodIssue.error(name, "${o.outWidth}x${o.outHeight}: the GPU takes at most 4096 px a side"))
            bytes > ATLAS_MAX -> listOf(MoodIssue.error(name, "${bytes / 1048576} MB in GPU memory: at most ${ATLAS_MAX / 1048576} MB"))
            bytes > ATLAS_WARN -> listOf(MoodIssue.warn(name, "${bytes / 1048576} MB in GPU memory: these projectors have little RAM; 2048 px or less is plenty"))
            else -> emptyList()
        }
    }

    /**
     * Measures [p] at this panel's size: its background at 50 %, then lower if it doesn't fit
     * its frame time (with headroom for the system's own composition). A frame above
     * [RUNAWAY_MS] stops at once (a runaway shader can reset a Mali GPU).
     */
    fun bench(p: MoodPack, params: List<Int> = emptyList()): Bench? = try {
        onLab(30) {
            val (w, h) = panel
            target(w, h)
            val mp = renderer!!.load(p)
            try { benchLoaded(p, mp, params, w, h) } finally {
                mp.release()
                idle()
            }
        }
    } catch (e: Exception) {
        AgentLog.add("moods: bench failed: ${e.message}")
        null
    }

    private fun benchLoaded(p: MoodPack, mp: MoodProgram, params: List<Int>, w: Int, h: Int): Bench {
        if (!mp.ok) return Bench(Verdict.REFUSE, 0f, 0, 0.0, 0.0, w, h, "does not compile", emptyList())
        val m = p.manifest!!
        val want = m.fps.coerceIn(5, 60)
        val tries = mutableListOf<Pair<Float, Double>>()
        var worst = 0.0
        for (scale in SCALES) {
            val r = measure(mp, params, w, h, scale)
                ?: return Bench(Verdict.REFUSE, scale, 0, RUNAWAY_MS, RUNAWAY_MS, w, h,
                    "one frame took over ${RUNAWAY_MS.toInt()} ms on this GPU (stopped to protect it)", tries)
            val mean = r.first
            val max = r.second
            tries += scale to mean
            worst = maxOf(worst, max)
            for (fps in listOf(want, 20, 15, 10).filter { it <= want }.distinct()) {
                if (mean <= budget(fps)) {
                    val v = if (scale == SCALES[0] && fps == want) Verdict.OK else Verdict.LOWER
                    val why = if (v == Verdict.OK) "fits" else "runs here with the background at ${(scale * 100).toInt()} % and $fps fps"
                    return Bench(v, scale, fps, mean, max, w, h, why, tries)
                }
            }
            if (m.scale != null) break // the pack fixed its own scale: the engine won't change it
            if (mp.bg == 0 && mp.raw == 0) break // only sprites: the scale changes nothing
        }
        val last = tries.lastOrNull()?.second ?: 0.0
        return Bench(Verdict.REFUSE, SCALES.last(), 10, last, worst, w, h,
            "too slow here: ${"%.0f".format(last)} ms a frame even at the lowest quality (10 fps needs under ${budget(10).toInt()} ms)", tries)
    }

    /** Mean and max ms of a few frames (glFinish each); null on a runaway frame. */
    private fun measure(mp: MoodProgram, params: List<Int>, w: Int, h: Int, scale: Float): Pair<Double, Double>? {
        val r = renderer!!
        // Warm up (first use of the buffers, driver work), then time.
        r.draw(mp, MoodFrame(1.0, 7, params, 0.0, 1.0, 1.0), fbo, w, h, scale)
        glFinish()
        val times = mutableListOf<Double>()
        val deadline = System.nanoTime() + MEASURE_NS
        var i = 0
        while (i < 40 && (i < 6 || System.nanoTime() < deadline)) {
            val t0 = System.nanoTime()
            r.draw(mp, MoodFrame(2.0 + i * 0.37, 7, params, 0.0, 1.0, 1.0), fbo, w, h, scale)
            glFinish()
            val ms = (System.nanoTime() - t0) / 1e6
            if (ms > RUNAWAY_MS) return null
            times += ms
            i++
        }
        times.sort()
        val keep = times.dropLast(times.size / 10) // the slowest tenth is the system's, not the pack's
        return keep.average() to times.last()
    }

    /** A frame as PNG: [x0]/[span]/[total] place the picture in the room (one wall: 0, 1, 1). */
    fun frame(p: MoodPack, params: List<Int>, tS: Double, seed: Long, w: Int, h: Int, x0: Double, span: Double, total: Double, scale: Float = MoodRenderer.BG_SCALE): Result<ByteArray> = try {
        onLab(30) {
            val cw = w.coerceIn(16, 1920)
            val ch = h.coerceIn(16, 1080)
            target(cw, ch)
            val mp = renderer!!.load(p)
            try {
                if (!mp.ok) Result.failure(IllegalArgumentException(mp.issues.joinToString("\n")))
                else {
                    val r = renderer!!
                    // raw.glsl may read the previous frame: run a short lead-in for it.
                    if (mp.raw != 0) {
                        for (k in 8 downTo 1) r.draw(mp, MoodFrame(tS - k / 20.0, seed, params, x0, span, total), fbo, cw, ch, scale)
                    }
                    r.draw(mp, MoodFrame(tS, seed, params, x0, span, total), fbo, cw, ch, scale)
                    Result.success(png(cw, ch))
                }
            } finally {
                mp.release()
                idle()
            }
        }
    } catch (e: Exception) {
        Result.failure(e)
    }

    private var labDraw: io.github.bogdanr.polyorama.agent.scene.SceneDraw? = null
    private var labDrawId: String? = null

    /** Where unit [unit] of this room shows a scene (its slice, its view from the room's middle). */
    private fun placeOf(unit: String) =
        io.github.bogdanr.polyorama.agent.AgentService.instance?.roomOrNull?.placement(unit, withMesh = false)
            ?: throw IllegalArgumentException("unit $unit: not in this room")

    /**
     * A scene's frame at show time [tS] as PNG, drawn here offscreen (`GET /api/scene/frame`): any
     * moment (mid-eruption, a phase), the lamp on or off, the wall untouched. One wall alone, or
     * [wall] of a room of [walls] equal slices. [leadS] seconds of frames before [tS] let easing
     * scenes settle.
     */
    fun sceneFrame(
        def: io.github.bogdanr.polyorama.core.scene.SceneDef, params: List<Int>, tS: Double, seed: Long, w: Int, h: Int, leadS: Double,
        wall: Int = 0, walls: Int = 1,
        surface: io.github.bogdanr.polyorama.core.room.Kind = io.github.bogdanr.polyorama.core.room.Kind.WALL,
        unit: String? = null,
    ): Result<ByteArray> = try {
        onLab(60) {
            val cw = w.coerceIn(16, 1920)
            val ch = h.coerceIn(16, 1080)
            target(cw, ch)
            if (labDrawId != def.id) {
                labDraw?.stopped()
                labDraw = io.github.bogdanr.polyorama.agent.scene.labSceneDraw(ctx, def.id)?.also { it.created() }
                labDrawId = def.id
            }
            val d = labDraw ?: throw IllegalArgumentException("${def.id}: no offscreen frame for this scene")
            io.github.bogdanr.polyorama.agent.scene.Gl.target(fbo, cw, ch)
            val snap = io.github.bogdanr.polyorama.agent.scene.SceneSnap(def, seed, 0L, params, wall, walls).let {
                // [unit]: that unit's own place in this room, as its wall shows it (to see the room from a desk)
                if (unit != null) it.at(placeOf(unit))
                // a ceiling or a floor: its own world, one picture over the middle of the room
                else if (surface == io.github.bogdanr.polyorama.core.room.Kind.WALL) it
                else it.at(io.github.bogdanr.polyorama.agent.scene.ScenePlacement(0.0, 1.0, 1.0, 0, 0.5, 1.0, surface = surface))
            }
            if (snap.darkSurface) throw IllegalArgumentException("${def.id}: no picture for the ${surface.id}")
            val steps = (leadS * 10).toInt().coerceIn(0, 100)
            for (k in steps downTo 0) {
                io.github.bogdanr.polyorama.agent.scene.Gl.bindTarget()
                glClearColor(0f, 0f, 0f, 1f)
                glClear(GL_COLOR_BUFFER_BIT)
                d.draw(snap, tS - k / 10.0, cw, ch)
            }
            glFinish()
            Result.success(png(cw, ch))
        }
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * How fast a scene draws on this unit, the lamp on or off (`GET /api/scene/frame?bench=<n>`,
     * owner 2026-12-03: "You need to measure the framerate every time you make a scene"): [frames]
     * frames at 30 a second from [tS], offscreen at [w] x [h] (the wall's own size by default),
     * each waited for to the end of the GPU's work. The wall also composes its frame and runs
     * the room, so a scene should keep well under its frame's time ([budget]).
     */
    fun sceneBench(
        def: io.github.bogdanr.polyorama.core.scene.SceneDef, params: List<Int>, tS: Double, seed: Long, w: Int, h: Int, frames: Int,
        wall: Int = 0, walls: Int = 1,
        surface: io.github.bogdanr.polyorama.core.room.Kind = io.github.bogdanr.polyorama.core.room.Kind.WALL,
        unit: String? = null,
    ): Result<io.github.bogdanr.polyorama.agent.Json.Obj> = try {
        onLab(120) {
            val cw = w.coerceIn(16, 1920)
            val ch = h.coerceIn(16, 1080)
            target(cw, ch)
            if (labDrawId != def.id) {
                labDraw?.stopped()
                labDraw = io.github.bogdanr.polyorama.agent.scene.labSceneDraw(ctx, def.id)?.also { it.created() }
                labDrawId = def.id
            }
            val d = labDraw ?: throw IllegalArgumentException("${def.id}: no offscreen frame for this scene")
            io.github.bogdanr.polyorama.agent.scene.Gl.target(fbo, cw, ch)
            val snap = io.github.bogdanr.polyorama.agent.scene.SceneSnap(def, seed, 0L, params, wall, walls).let {
                if (unit != null) it.at(placeOf(unit))
                else if (surface == io.github.bogdanr.polyorama.core.room.Kind.WALL) it
                else it.at(io.github.bogdanr.polyorama.agent.scene.ScenePlacement(0.0, 1.0, 1.0, 0, 0.5, 1.0, surface = surface))
            }
            if (snap.darkSurface) throw IllegalArgumentException("${def.id}: no picture for the ${surface.id}")
            val ms = DoubleArray(frames)
            var drawn = 0
            for (k in -3 until frames) {
                val t0 = System.nanoTime()
                io.github.bogdanr.polyorama.agent.scene.Gl.bindTarget()
                glClearColor(0f, 0f, 0f, 1f)
                glClear(GL_COLOR_BUFFER_BIT)
                drawn = d.draw(snap, tS + k / 30.0, cw, ch)
                glFinish()
                if (k >= 0) ms[k] = (System.nanoTime() - t0) / 1e6
            }
            ms.sort()
            val mean = ms.average()
            Result.success(io.github.bogdanr.polyorama.agent.Json.obj(
                "scene" to def.id, "w" to cw, "h" to ch, "frames" to frames, "objects" to drawn,
                "mean_ms" to Math.round(mean * 100) / 100.0,
                "p95_ms" to Math.round(ms[(frames * 95 / 100).coerceAtMost(frames - 1)] * 100) / 100.0,
                "max_ms" to Math.round(ms[frames - 1] * 100) / 100.0,
                "fps_possible" to Math.round(1000.0 / mean * 10) / 10.0,
            ))
        }
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** Reads the bound target into a PNG (rows flipped: GL is bottom-up). */
    private fun png(w: Int, h: Int): ByteArray {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        val px = IntArray(w * h)
        buf.position(0)
        val row = ByteArray(w * 4)
        for (y in 0 until h) {
            buf.get(row)
            val o = (h - 1 - y) * w
            for (x in 0 until w) {
                val r = row[x * 4].toInt() and 255
                val g = row[x * 4 + 1].toInt() and 255
                val b = row[x * 4 + 2].toInt() and 255
                px[o + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    companion object {
        @Volatile var instance: MoodLab? = null
            private set

        fun start(ctx: Context): MoodLab = instance ?: synchronized(this) { instance ?: MoodLab(ctx.applicationContext).also { instance = it } }

        /** Background scales tried, best first. */
        val SCALES = floatArrayOf(0.5f, 0.35f, 0.25f)
        const val RUNAWAY_MS = 200.0
        const val MEASURE_NS = 900_000_000L
        const val ATLAS_MAX = 48L * 1024 * 1024
        const val ATLAS_WARN = 16L * 1024 * 1024

        /**
         * Frame time a mood may use at [fps]: 70 % of the slot (the wall also composes the frame
         * and runs the cluster). Advice for agents and the Studio's meter too.
         */
        fun budget(fps: Int) = 1000.0 / fps * 0.7
    }
}
