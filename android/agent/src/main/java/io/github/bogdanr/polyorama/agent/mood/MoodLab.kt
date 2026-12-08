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
import io.github.bogdanr.polyorama.core.mood.MoodBench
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

    /** The size moods are drawn at here (a panel larger than 720p draws them at 1280x720): what is benched. */
    val drawn: Pair<Int, Int> by lazy { MoodBench.surface(panel.first, panel.second) }

    class Compile(val ok: Boolean, val issues: List<MoodIssue>, val ms: Long)

    /**
     * What this projector will do with a mood: its background scale and frame rate here (the rule
     * is core [MoodBench]). [slow]: it plays under [MoodBench.FLOOR_FPS] and should be simplified;
     * [poor]: its background is drawn very small and looks soft.
     */
    class Bench(
        val verdict: MoodBench.Verdict, val scale: Float, val fps: Int, val meanMs: Double, val maxMs: Double,
        val w: Int, val h: Int, val why: String, val tries: List<Pair<Float, Double>>,
        val slow: Boolean = false, val poor: Boolean = false,
    ) {
        fun json(): Json.Obj = Json.obj(
            "verdict" to verdict.name.lowercase(), "scale" to scale, "fps" to fps,
            "mean_ms" to Math.round(meanMs * 10) / 10.0, "max_ms" to Math.round(maxMs * 10) / 10.0,
            "slow" to slow, "poor" to poor, "floor_fps" to MoodBench.FLOOR_FPS,
            "panel" to "${w}x$h", "why" to why, // the size the mood is drawn at here (1280x720 at most)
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
     * Measures [p] at the size it is drawn at on this panel ([drawn]): its background at 50 %,
     * then lower if it doesn't fit its frame time (with headroom for the system's own
     * composition). A frame above [RUNAWAY_MS] stops at once (a runaway shader can reset a Mali GPU).
     *
     * The wall keeps the frame it shows while this measures (`SceneView.hold`: a second or so, up
     * to about three for a mood tried at every background size): the lab shares the GPU with the
     * wall's own picture, and the pack will play instead of it, not beside it.
     */
    fun bench(p: MoodPack, params: List<Int> = emptyList()): Bench? = try {
        onLab(30) {
            val (w, h) = drawn
            target(w, h)
            val mp = renderer!!.load(p)
            try {
                io.github.bogdanr.polyorama.agent.scene.SceneView.hold(HOLD_MS)
                benchLoaded(p, mp, params, w, h)
            } finally {
                io.github.bogdanr.polyorama.agent.scene.SceneView.release()
                mp.release()
                idle()
            }
        }
    } catch (e: Exception) {
        AgentLog.add("moods: bench failed: ${e.message}")
        null
    }

    private fun benchLoaded(p: MoodPack, mp: MoodProgram, params: List<Int>, w: Int, h: Int): Bench {
        if (!mp.ok) return Bench(MoodBench.Verdict.REFUSE, 0f, 0, 0.0, 0.0, w, h, "does not compile", emptyList())
        val m = p.manifest!!
        val want = m.fps.coerceIn(5, 60)
        val background = mp.bg != 0 || mp.raw != 0
        // The pack fixed its own scale: the engine won't change it. Only sprites: the scale changes nothing.
        val scales = when {
            m.scale != null -> listOf(m.scale!!.toFloat())
            !background -> listOf(MoodBench.BASE_SCALE)
            else -> MoodBench.SCALES.toList()
        }
        // The slowest frame at each size measured: the one reported is the chosen size's.
        val worstAt = HashMap<Float, Double>()
        stopped = null; fixedMs = 0.0
        val c = MoodBench.choose(want, scales, background) { scale ->
            measure(mp, params, w, h, scale)?.also { worstAt[scale] = it.second }?.first
        }
        val worst = worstAt[c.scale] ?: worstAt.values.maxOrNull() ?: 0.0
        val runaway = c.verdict == MoodBench.Verdict.REFUSE && c.fps == 0
        // The numbers behind a stop, or which part of the mood is heavy: so the next change shows.
        val why = when {
            runaway -> stopped ?: c.why
            c.verdict != MoodBench.Verdict.OK || c.slow || c.poor -> listOfNotNull(c.why, MoodBench.where(c.tries, fixedMs)).joinToString(". ")
            else -> c.why
        }
        return Bench(c.verdict, c.scale, c.fps, c.meanMs, if (runaway) MoodBench.RUNAWAY_MS else worst, w, h, why, c.tries, c.slow, c.poor)
    }

    /** The last bench on the lab thread: why its small frames stopped it, and the part of a frame that did not shrink with it. */
    private var stopped: String? = null
    private var fixedMs = 0.0

    /** One frame at [fw] x [fh], timed to the end of the GPU's work (glFinish). */
    private fun frameMs(mp: MoodProgram, params: List<Int>, tS: Double, fw: Int, fh: Int, scale: Float): Double {
        val t0 = System.nanoTime()
        renderer!!.draw(mp, MoodFrame(tS, 7, params, 0.0, 1.0, 1.0), fbo, fw, fh, scale)
        glFinish()
        return (System.nanoTime() - t0) / 1e6
    }

    /**
     * Mean and max ms of a few frames (glFinish each); null on a runaway frame.
     *
     * The figure comes from warm frames only: one full frame is drawn and thrown away (first use
     * of the buffers), then up to 40 are timed over about a second, at moments spread over the
     * mood's first ten minutes ([MOMENTS]: a mood may cost more once its sprites have spread or
     * its scene has changed), and the slowest tenth is dropped (the system's, not the pack's).
     *
     * A small frame first (plan studio-inputs v1, P4): the first full-size frame of a runaway
     * shader could hold the GPU for seconds before the [MoodBench.RUNAWAY_MS] check saw it (a
     * raymarcher pasted from the web: many times the budget). So a frame at 1/64 of the panel is
     * drawn first, and when it says "far too slow", one at 1/16 to be sure; a full frame is only
     * drawn when neither does. These are a safety check, not the measurement, and one sample can
     * be wrong both ways (owner 2026-12-05: "Maybe the first frame takes longer because it's
     * cold"): the first small frame is thrown away (the driver finishes a program at its first
     * use), and the fastest of three counts, so a hiccup of the wall's own picture, which shares
     * the GPU, is not taken for the pack's cost.
     */
    private fun measure(mp: MoodProgram, params: List<Int>, w: Int, h: Int, scale: Float): Pair<Double, Double>? {
        val sw = maxOf(16, w / 8)
        val sh = maxOf(9, h / 8)
        fun best(n: Int, fw: Int, fh: Int): Double {
            var b = Double.MAX_VALUE
            for (i in 0 until n) {
                b = minOf(b, frameMs(mp, params, MOMENTS[i % MOMENTS.size], fw, fh, scale))
                if (b <= 1.0) break // plainly light: no need to look again
            }
            return b
        }
        // Small frames until they are warm: the first ones are not the pack's cost. The driver finishes
        // a program at its first uses, and the GPU's clock comes up only after some work (seen on p1,
        // 2026-12-05, with one thrown away and the best of three: 39 ms for 1/64 of the panel, then
        // 5 ms for 1/16). At least four, then until WARM_NS has passed, sixteen at most; the best of
        // the last three counts.
        val warm = ArrayDeque<Double>()
        val t0 = System.nanoTime()
        var n = 0
        while (n < 16 && (n < 4 || System.nanoTime() - t0 < WARM_NS)) {
            val ms = frameMs(mp, params, if (n == 0) 1.0 else MOMENTS[n % MOMENTS.size], sw, sh, scale)
            // Even 1/64 of a frame far over the limit: nothing more is drawn.
            if (ms > MoodBench.RUNAWAY_MS * 4) return null
            warm += ms
            if (warm.size > 3) warm.removeFirst()
            n++
        }
        var small = warm.min()
        if (small > MoodBench.RUNAWAY_MS) return null
        val smallShare = (sw.toDouble() * sh) / (w.toDouble() * h)
        if (MoodBench.runawayGuess(small, smallShare)) {
            val mw = maxOf(32, w / 4)
            val mh = maxOf(18, h / 4)
            frameMs(mp, params, 1.0, mw, mh, scale) // this size's buffers
            val mid = best(2, mw, mh)
            val midShare = (mw.toDouble() * mh) / (w.toDouble() * h)
            // The smaller frame no faster than the larger one: look at it once more, now that more has been drawn.
            if (small > mid * 0.8) small = minOf(small, best(2, sw, sh))
            // The two sizes together: a cost that grows with the picture is a runaway; one that does not
            // (the sprites' own work) is only heavy, and is measured like any other (MoodBench.fullGuess).
            val full = MoodBench.fullGuess(small, smallShare, mid, midShare)
            if (mid > MoodBench.RUNAWAY_MS || MoodBench.runawayGuess(small, smallShare, mid, midShare)) {
                AgentLog.add("moods: bench stopped before a full frame: ${"%.1f".format(small)} ms at 1/64 of the panel, ${"%.1f".format(mid)} ms at 1/16, a full one about ${"%.0f".format(full)} ms")
                stopped = MoodBench.runawayWhy(small, mid, full)
                return null
            }
            val fixed = MoodBench.parts(small, smallShare, mid, midShare).fixedMs
            fixedMs = maxOf(fixedMs, fixed)
            AgentLog.add("moods: bench: ${"%.1f".format(small)} ms at 1/64 of the panel and ${"%.1f".format(mid)} ms at 1/16 (${"%.0f".format(fixed)} ms at any size): not a runaway, measuring in full")
        }
        // Warm up at full size (first use of the buffers), then time.
        if (frameMs(mp, params, 1.0, w, h, scale) > MoodBench.RUNAWAY_MS * 4) return null
        val times = mutableListOf<Double>()
        val deadline = System.nanoTime() + MEASURE_NS
        var i = 0
        while (i < 40 && (i < 6 || System.nanoTime() < deadline)) {
            val ms = frameMs(mp, params, MOMENTS[i % MOMENTS.size] + (i / MOMENTS.size) * 0.37, w, h, scale)
            if (ms > MoodBench.RUNAWAY_MS) return null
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
        /** The room's anchor (a Snow Globe cue in the lab: `cue=shake&cue_at=<s>`). */
        pace: io.github.bogdanr.polyorama.core.scene.PaceAnchor = io.github.bogdanr.polyorama.core.scene.PaceAnchor(),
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
            val snap = io.github.bogdanr.polyorama.agent.scene.SceneSnap(def, seed, 0L, params, wall, walls, pace = pace).let {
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
        /** The room's anchor (a Snow Globe cue in the lab: `cue=shake&cue_at=<s>`). */
        pace: io.github.bogdanr.polyorama.core.scene.PaceAnchor = io.github.bogdanr.polyorama.core.scene.PaceAnchor(),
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
            val snap = io.github.bogdanr.polyorama.agent.scene.SceneSnap(def, seed, 0L, params, wall, walls, pace = pace).let {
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

        /** Time given to the timed frames at one background size (at least six frames, forty at most). */
        const val MEASURE_NS = 500_000_000L
        /** The longest the wall's picture is held for one bench, whatever happens in it. */
        const val HOLD_MS = 6_000L
        /** How long small frames are drawn before one is believed (the GPU's clock, the driver's first uses). */
        const val WARM_NS = 200_000_000L
        /** Show seconds the bench draws at: the start, the first minutes, ten minutes in. */
        val MOMENTS = doubleArrayOf(2.0, 11.0, 61.0, 181.0, 421.0, 601.0)
        const val ATLAS_MAX = 48L * 1024 * 1024
        const val ATLAS_WARN = 16L * 1024 * 1024

        /** Frame time a mood may use at [fps] (core [MoodBench.budget]). */
        fun budget(fps: Int) = MoodBench.budget(fps)
    }
}
