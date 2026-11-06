package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.graphics.PixelFormat
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Dark
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * The scene host (art plan v3 1.1, lane task H5): one GLES 3.0 surface, shown only while a
 * scene runs, at the scene's frame rate, dropping to 20 fps when the SoC is hot (1.8). Every
 * frame is f(seed, show time, settings), so the walls agree without sending anything but the
 * scene state.
 *
 * CPU (measured on p1, 2026-10-12): this HWC composes every layer on the GPU ("CLIENT"), so
 * SurfaceFlinger's cost grows with each full-screen layer it blends per frame. The surface is
 * therefore opaque and ordered *above* the launcher window, which it covers completely: SF
 * culls that window and blends one layer instead of two. Whatever must show over a scene (the
 * settings strip) lives in its own small panel window. Frames are paced on the GL thread
 * itself (no 60 Hz main-thread wakeups).
 */
class SceneView(ctx: Context) : GLSurfaceView(ctx) {
    /** What to draw: the replicated scene state plus where this wall sits in the world. */
    class Snap(
        val def: SceneDef?, val seed: Long, val t0Ms: Long, val params: List<Int>, val wall: Int, val walls: Int,
        /**
         * Set when this wall is a lamp (plan light-fixtures v3). [def] null = a plain shaped light;
         * [def] set = a light-capable scene run as the lamp (it takes brightness and fade from here).
         */
        val light: LightState? = null,
        /**
         * Show time the lamp's fade counts from (plan light-fixtures v7, 5.2): the replicated
         * `lightT0`. Differs from [t0Ms] while a lamp scene fades out: the Sun keeps its own
         * timeline (seed, rotation) and only the envelope runs down.
         */
        val lampT0Ms: Long = t0Ms,
        /**
         * Where this picture sits in the world strip, in wall widths (room plan v7, E4): it starts
         * at [x0], is [span] wide, the strip is [total] wide. Defaults: today's equal slices.
         */
        val x0: Double = wall.toDouble(),
        val span: Double = 1.0,
        val total: Double = walls.toDouble(),
        /** 90 / 270: a vertical projector; the frame is drawn upright and turned on the panel. */
        val rotation: Int = 0,
        /** Sky scenes: centre of the hero (Sun, Moon) and the width of the picture it sits on. */
        val hero: Double = SkyLayout.heroWall(walls) + 0.5,
        val heroSpan: Double = 1.0,
        /** A shape on trial on this wall only (plan light-shapes v2, S2): drawn instead of the mask. */
        val trial: ShapePreview.Trial? = null,
        /**
         * Advanced mode (room plan v8 D6): the warp mesh ([io.github.bogdanr.polyorama.core.room.Warp.mesh]);
         * null = the picture goes to the panel as today.
         */
        val mesh: FloatArray? = null,
        /** The alignment grid in this colour (ARGB) instead of content; 0 = none. */
        val pattern: Int = 0,
        /**
         * This picture's position in the room's strip, left to right, and how many pictures the
         * strip has ([wall] is the launcher's wall number, which the room may order differently).
         */
        val strip: Int = wall,
        val strips: Int = walls,
        /** The room's travel clock for a scene with a speed setting (plan travellers v1, T9). */
        val pace: io.github.bogdanr.polyorama.core.scene.PaceAnchor = io.github.bogdanr.polyorama.core.scene.PaceAnchor(),
    ) {
        /** World x (px) of this picture's left edge, for a world [wallW] px per wall. */
        fun left(wallW: Double) = x0 * wallW
        fun worldW(wallW: Double) = total * wallW
        /** Hero radius factor: a narrow (vertical) hero picture gets a smaller disc that fits. */
        val heroFit get() = minOf(1.0, heroSpan * SkyLayout.W / SkyLayout.H)

        /** The same picture placed elsewhere in the room. */
        fun at(p: Placement?) = if (p == null) this else Snap(def, seed, t0Ms, params, wall, walls, light, lampT0Ms,
            p.x0, p.span, p.total, p.rotation, p.hero, p.heroSpan, trial, p.mesh, pattern, p.index, p.count, pace)
    }

    /** Where this projector's picture is (from the room); null = today's equal slices. */
    class Placement(
        val x0: Double, val span: Double, val total: Double, val rotation: Int, val hero: Double, val heroSpan: Double,
        val mesh: FloatArray? = null, val index: Int = 0, val count: Int = 1,
    )

    @Volatile private var snap: Snap? = null
    private val renderer = SceneRenderer(ctx) { snap }

    init {
        setEGLContextClientVersion(3)
        // Depth 16 (archaeology draws its meshes straight into the wall's surface): on a tiled GPU it
        // stays on chip and is dropped at each swap, no other scene enables the depth test.
        setEGLConfigChooser(8, 8, 8, 0, 16, 0)
        holder.setFormat(PixelFormat.OPAQUE)
        setZOrderOnTop(true) // must be set before the surface exists
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY // paced in onDrawFrame; no surface (GONE) = no frames
        visibility = GONE
    }

    private var playT0 = Long.MIN_VALUE

    /** A frame now, not at the still scene's slow pace (a remote key on the artefact). */
    fun wake() = renderer.wake()

    fun play(s: Snap) {
        if (snap?.t0Ms != s.t0Ms || snap?.def?.id != s.def?.id) renderer.wake()
        // Snappy plan v1: when the started scene's state reached this wall (vs its first frame).
        if (s.t0Ms != playT0 && s.def != null) {
            playT0 = s.t0Ms
            val now = io.github.bogdanr.polyorama.agent.Perf.showMs()
            io.github.bogdanr.polyorama.agent.Perf.add("scene_play", s.def.id, (now - s.t0Ms).toDouble(), mapOf("t0" to s.t0Ms), show = now)
        }
        snap = s
        fitSurface(s)
        SceneAudio.play(s) // the Cimitir's sound; anything else silences it
        io.github.bogdanr.polyorama.agent.mood.MoodSound.play(s) // a mood's sound loop
        if (visibility != VISIBLE) visibility = VISIBLE
        // An ambient scene runs for hours: Android's screen timeout (5 min here) must not end it.
        // Standby (lockNow, the remote's power key) still overrides this.
        keepScreenOn = true
    }

    /** The surface size in use: "layout" (the view's size) or a fixed "<w>x<h>". */
    private var fixedSize = "layout"

    /**
     * The Cimitir on a wall above 720p (p4: 1920x1080 on a weak Mali) renders 1280x720 and the
     * display hardware scales it up for free: every pass costs 2.25x less, and the dark, soft scene
     * loses nothing (owner: "a dark scene on 720p projectors"). Every other scene keeps the full size.
     */
    private fun fitSurface(s: Snap) {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val auto = if (s.def?.id == "cemetery") kotlin.math.sqrt(1280.0 * 720.0 / (w.toLong() * h)) else 1.0
        val k = forceScale ?: auto
        // Above 1 only from the bench: a 720p wall renders 1080p to time the HY450's load.
        val key = if (k < 0.999 || k > 1.001) "${(w * k).toInt()}x${(h * k).toInt()}" else "layout"
        if (key == fixedSize) return
        fixedSize = key
        if (key == "layout") holder.setSizeFromLayout() else holder.setFixedSize((w * k).toInt(), (h * k).toInt())
    }

    /**
     * The scene keeps running but the menu is open on this wall. This surface sits above the
     * launcher window (opaque, on top), so it must go or the menu is never seen (Back and Menu
     * looked dead over a scene). The sound goes on; the surface is released (no GPU work) and
     * comes back on the same timeline with the next [play].
     */
    fun cover(s: Snap) {
        snap = s
        SceneAudio.play(s)
        io.github.bogdanr.polyorama.agent.mood.MoodSound.play(s)
        keepScreenOn = true
        if (visibility != GONE) visibility = GONE
    }

    /**
     * The dark pause (plan dark-pause v1 D1): one black frame, then the GL thread blocks (no draws,
     * no swaps, no SurfaceFlinger compositions). Surface, context, textures and the snap stay, so
     * the way back is this render-mode switch: the next vsync draws the live frame on the scene's
     * own timeline (scenes draw from the show clock). Any thread.
     */
    fun dark(wanted: Boolean) {
        darkWanted = wanted
        val on = wanted && !benchAwake
        renderer.dark = on
        renderMode = if (on) RENDERMODE_WHEN_DIRTY else RENDERMODE_CONTINUOUSLY
        requestRender()
        if (!on && visibility != VISIBLE) Dark.noFrame() // nothing on screen to measure
    }

    fun stop() {
        snap = null
        SceneAudio.stop()
        io.github.bogdanr.polyorama.agent.mood.MoodSound.play(null)
        keepScreenOn = false
        // Before the surface goes: the GL thread runs queued events ahead of losing it, so the
        // scene still has its context to free textures (the gallery's photos) with.
        if (visibility == VISIBLE) queueEvent { renderer.stopAll() }
        if (visibility != GONE) visibility = GONE // releases the surface: no GPU work behind the menu
        live = java.lang.ref.WeakReference(this)
    }

    private var darkWanted = false

    companion object {
        /** The bench's render scale (snappy plan v1, `POST /api/perf?action=scale&k=`); null = automatic. */
        @Volatile var forceScale: Double? = null
        /**
         * The bench keeps scenes drawing through a dark pause (`POST /api/perf?action=awake&on=1`):
         * GPU timing with the lamp off, nothing lit (the lamp and its black cover are untouched).
         */
        @Volatile var benchAwake = false
            set(v) { field = v; live?.get()?.let { sv -> sv.post { sv.dark(sv.darkWanted) } } }
        @Volatile private var live: java.lang.ref.WeakReference<SceneView>? = null
        const val FPS = 30
        /**
         * Scenes with their own rate. Fantome drift slowly: 20 fps (3 vsyncs) is smooth enough.
         * The Sun asks for 15 and 20 only while an eruption runs ([SceneDraw.wantFps]); the Moon
         * barely moves: 10 (6 vsyncs).
         */
        val SCENE_FPS = mapOf("ghosts" to 20, "cemetery" to 20, "sun" to 20, "moon" to 10, "gallery" to 15, "constellation" to 30,
            "embers" to 20, "skin" to 20, "crescendo" to 20,
            // Jungle: 30 only in gusts and while someone rustles; 20 breeze, 10 calm (FloraDraw.wantFps).
            "jungle" to 30,
            // Varmints: 20 fps is enough for a slow walk on the wall.
            "varmints" to 20,
            // Travellers: thin moving points step visibly at 20; 30 is cheap (one draw call).
            "travellers" to 30,
            // Archaeology: 30 while it turns; a still artefact asks for 5 (ArcheologyDraw.wantFps).
            "archeology" to 30)
        const val HOT_C = 82
        const val THERMAL_EVERY_NS = 5_000_000_000L
    }
}

/** Frame statistics for `GET /api/scene` (written by the GL thread). */
object SceneStats {
    @Volatile var gl = ""
    @Volatile var error = ""
    @Volatile var surface = ""
    @Volatile var frames = 0L
    @Volatile var fps = 0.0
    @Volatile var drawMs = 0.0
    /** Slowest frame of the last window (a shape's worst case, not just its mean). */
    @Volatile var drawMaxMs = 0.0
    @Volatile var drawn = 0
    @Volatile var targetFps = SceneView.FPS
    @Volatile var socC = -1
    private var windowStart = 0L
    private var windowFrames = 0
    private var windowNs = 0L
    private var windowMaxNs = 0L

    fun frame(startNs: Long, endNs: Long, objects: Int) {
        frames++
        drawn = objects
        windowFrames++
        windowNs += endNs - startNs
        windowMaxNs = maxOf(windowMaxNs, endNs - startNs)
        if (windowStart == 0L) windowStart = startNs
        val span = endNs - windowStart
        if (span >= 2_000_000_000L) {
            fps = windowFrames * 1e9 / span
            drawMs = windowNs / 1e6 / windowFrames
            drawMaxMs = windowMaxNs / 1e6
            windowStart = endNs; windowFrames = 0; windowNs = 0; windowMaxNs = 0
        }
    }

    fun err(msg: String) {
        error = msg
        AgentLog.add("scene: $msg")
    }
}

/** One scene's GL code. [created] runs on every new GL context, [draw] once per frame. */
interface SceneDraw {
    fun created()
    /** Draws the frame (already cleared to black); returns how many objects it drew. */
    fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int
    /**
     * Frame rate this wall needs after the last frame (0 = the scene's own): a scene whose
     * moving parts are elsewhere asks for less. Never above the scene's rate.
     */
    val wantFps: Int get() = 0
    /**
     * False while the scene is still loading (a mood reads its pack off the GL thread): the
     * renderer keeps the outgoing picture up until it is ready, so a switch never shows black.
     */
    val ready: Boolean get() = true
    /**
     * The scene stopped or another one replaced it (GL thread): free what only it uses (threads,
     * big textures). The context may not be current any more: check before deleting.
     */
    fun stopped() {}
}

/** A fresh drawer for the lab's offscreen frames (`GET /api/scene/frame`); scenes without one: null. */
internal fun labSceneDraw(ctx: Context, id: String): SceneDraw? = when (id) {
    "ghosts" -> GhostDraw()
    "cemetery" -> CemeteryDraw(ctx)
    "sun" -> SunDraw(ctx)
    "moon" -> MoonDraw(ctx)
    "constellation" -> ConstellationDraw(ctx)
    "jungle" -> io.github.bogdanr.polyorama.agent.scene.flora.FloraDraw(ctx)
    "travellers" -> TravellersDraw()
    "archeology" -> ArcheologyDraw(ctx, sync = true)
    else -> null
}

internal class SceneRenderer(private val ctx: Context, private val snap: () -> SceneView.Snap?) : GLSurfaceView.Renderer {
    private val draws: Map<String, SceneDraw> = mapOf(
        "ghosts" to GhostDraw(), "cemetery" to CemeteryDraw(ctx),
        "sun" to SunDraw(ctx), "moon" to MoonDraw(ctx), "gallery" to GalleryDraw(ctx),
        "constellation" to ConstellationDraw(ctx),
        "jungle" to io.github.bogdanr.polyorama.agent.scene.flora.FloraDraw(ctx),
        "varmints" to VarmintsDraw(ctx),
        "travellers" to TravellersDraw(),
        "archeology" to ArcheologyDraw(ctx),
    ) + io.github.bogdanr.polyorama.agent.adult.AdultDraw().let { a -> mapOf("embers" to a, "skin" to a, "crescendo" to a) } +
        io.github.bogdanr.polyorama.agent.video.VideoDraw(ctx).let { v -> mapOf("video" to v) }
    /** Every installed mood and Studio draft (content packs v5): one renderer for all of them. */
    private val moodDraw = io.github.bogdanr.polyorama.agent.mood.MoodDraw(ctx)

    private fun find(id: String?): SceneDraw? = when {
        id == null -> null
        else -> draws[id] ?: if (io.github.bogdanr.polyorama.core.mood.MoodRegistry.isMood(id) || ScenePreview.draft(id) != null) moodDraw else null
    }

    /**
     * Drawers set up in this GL context. Each one is set up the first time it draws, not all of
     * them when the surface comes (that read the moon's and the gallery's textures and built every
     * scene's shaders first: ~8 s on a HY450 before an artefact appeared, owner 2026-11-06).
     */
    private val made = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SceneDraw, Boolean>())

    /** [find], set up in this context first (GL thread). */
    private fun drawFor(id: String?): SceneDraw? = find(id)?.also { setUp(it) }

    private fun setUp(d: SceneDraw) {
        if (!made.add(d)) return
        val t0 = System.nanoTime()
        d.created()
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (ms > 200) AgentLog.add("scene: ${d.javaClass.simpleName} set up in $ms ms")
    }

    /** Frame rate a mood asks for (its manifest; the bench may have lowered it on this wall). */
    private fun ownFps(id: String?): Int = SceneView.SCENE_FPS[id]
        ?: id?.let { io.github.bogdanr.polyorama.core.mood.MoodRegistry.get(it)?.manifest?.fps ?: ScenePreview.draft(it)?.manifest?.fps }?.coerceIn(5, 60)
        ?: SceneView.FPS

    private val fade = SceneFade()
    /** The last snap drawn: the outgoing scene draws one more frame from it into the fade buffer. */
    private var lastSnap: SceneView.Snap? = null
    /** The scene drawn last, told when it is replaced or stopped ([SceneDraw.stopped]). */
    private var lastId: String? = null

    fun stopAll() {
        if (lastId == "gallery") AgentLog.add("scene: gallery stopped (view stopped)")
        lastId?.let { find(it)?.stopped() }
        lastId = null
        lastSnap = null
        fade.cancel()
    }
    private val lightDraw = LightDraw(ctx)
    private val lamp = Lamp.current
    private var w = 0
    private var h = 0
    private var fps = SceneView.FPS
    private var hot = false
    private var blank = 0 // consecutive frames with nothing drawn
    private var nextNs = 0L
    private var thermalNs = 0L
    /** Dark pause ([SceneView.dark]): draw black once, then nothing until it ends. */
    @Volatile var dark = false
    private var wasDark = false

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // The wall's frames at display priority, like the launcher's RenderThread (snappy plan v1:
        // the GL thread ran at normal priority, behind decoders and network threads).
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) } catch (_: Exception) {}
        glClearColor(0f, 0f, 0f, 1f)
        made.clear() // a new context: every drawer sets itself up again when it is next drawn
        // The lamp's drawer too (its shapes: 4.4 s on a HY450): set up when a lamp is first shown.
        fade.created()
        rotation.created()
        warp.created()
        SceneStats.gl = "${glGetString(GL_RENDERER)} / ${glGetString(GL_VERSION)}"
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width
        h = height
        glViewport(0, 0, w, h)
        SceneStats.surface = "${w}x$h"
    }

    /** Thermal state (1.8), checked every few seconds on this thread. */
    private fun thermal(now: Long) {
        if (now - thermalNs < SceneView.THERMAL_EVERY_NS) return
        thermalNs = now
        val soc = maxOf(Sys.milliC(Sys.T_CPU), Sys.milliC(Sys.T_GPU)) / 1000
        val h = soc >= SceneView.HOT_C
        if (h != hot) AgentLog.add("scene: SoC $soc °C, ${if (h) "hot: lower" else "cool: normal"} frame rate")
        hot = h
        SceneStats.socC = soc
    }

    /**
     * Frames per second for this frame. Every frame shown costs SurfaceFlinger a GPU composition
     * (~1.2% CPU per fps on this SoC, its HWC composes nothing itself), so: the scene's own rate,
     * 2/3 of it when hot, and [BLANK_FPS] while this wall shows nothing (a ghost elsewhere).
     * 30 and 20 fps are 2 and 3 vsyncs: even motion (24 would judder at 60 Hz).
     */
    private fun fpsFor(id: String?): Int {
        val own = ownFps(id)
        // A plain lamp that has settled only has to notice the next change (5.3); an animated
        // shape keeps its own rate (plan light-shapes v2).
        val want = if (id == "light") {
            if (lamp.animating) 0 else if (lightDraw.shapeFps > 0) lightDraw.shapeFps else Lamp.STILL_FPS
        } else find(id)?.wantFps ?: 0
        val base = if (want > 0) minOf(own, want) else own
        val f = if (hot) (if (base >= 30) 20 else if (base >= 20) 15 else base) else base
        SceneStats.targetFps = f
        return if (blank >= 2) BLANK_FPS else f
    }

    /**
     * Continuous mode would swap at the display's 60 Hz; every swap costs SurfaceFlinger a full
     * composition. Sleep until this frame's slot instead (a skipped draw would still swap).
     */
    private fun pace() {
        val period = 1_000_000_000L / fps
        val now = System.nanoTime()
        if (nextNs == 0L || now - nextNs > period) nextNs = now // first frame, or fell behind
        val waitNs = nextNs - now - SLACK_NS
        if (waitNs > 0) synchronized(paceLock) {
            // A new scene wakes this at once ([wake]): sleeping out the old scene's slot (500 ms at the
            // lamp's 2 fps, 200 ms at 5 fps) delayed its first frame by a different amount on every
            // wall (snappy plan v1: walls up to 600 ms apart).
            if (!woken) paceLock.wait(waitNs / 1_000_000L, (waitNs % 1_000_000L).toInt())
            if (woken) { woken = false; nextNs = System.nanoTime() }
        }
        nextNs += period
    }

    private val paceLock = Object()
    private var woken = false

    /** The state changed (a scene started or stopped): draw the next frame now, not at the old slot. */
    fun wake() = synchronized(paceLock) { woken = true; paceLock.notifyAll() }

    override fun onDrawFrame(gl: GL10?) {
        entryNs = System.nanoTime()
        if (dark) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glViewport(0, 0, w, h)
            glClear(GL_COLOR_BUFFER_BIT)
            wasDark = true
            return
        }
        if (wasDark) { wasDark = false; nextNs = 0L } // first live frame: no pacing wait
        thermal(System.nanoTime())
        moodDraw.hot = hot
        val s = snap()
        val light = s?.light != null && s.def == null
        val id = if (light) "light" else s?.def?.id
        // Scene to scene (both pictures, not the lamp or the grid): crossfade (content packs v5).
        val crossfade = id != lastId && lastId != null && lastId != "light" && id != null && !light &&
            s?.pattern == 0 && lastSnap?.pattern == 0 && w > 0 && h > 0
        if (id != lastId) {
            if (lastId == "gallery" || id == "gallery") AgentLog.add("scene: draw $lastId -> $id")
            val old = lastSnap
            if (crossfade && old != null) {
                // The outgoing scene's last picture, into the fade buffer (one extra frame, once).
                val rot0 = old.rotation
                val up0 = (rot0 != 0 || old.mesh != null)
                if (up0) rotation.target(w, h, rot0 != 0) else Gl.target(0, w, h)
                val tw = Gl.targetW
                val th = Gl.targetH
                fade.capture(tw, th) {
                    val nowNs = System.nanoTime()
                    val showNs = AgentService.instance?.clock?.showNs(nowNs) ?: (System.currentTimeMillis() * 1_000_000L)
                    drawFor(lastId)?.draw(old, (showNs - old.t0Ms * 1_000_000L) / 1e9, tw, th)
                }
                fade.start(s!!.t0Ms)
            } else fade.cancel()
            lastId?.let { find(it)?.stopped() }; lastId = id
            perfFirst = id != null
            perfReady = id != null
        }
        lastSnap = s
        fps = GpuTimer.forceFps.takeIf { it > 0 } ?: fpsFor(id)
        val paceIn = System.nanoTime()
        pace()
        val start = System.nanoTime()
        paceNs = start - paceIn
        preNs = paceIn - entryNs
        // A vertical projector (room plan v7): draw the upright frame into a buffer at world
        // scale (one world px per px: the scenes' own maths stays as it is), then turn it onto
        // the panel. A warped one (Advanced, plan v8 D6) draws upright too, and the warp mesh
        // (which already holds the turn) puts it on the panel.
        val rot = s?.rotation ?: 0
        val mesh = s?.mesh
        val upright = (rot != 0 || mesh != null) && w > 0 && h > 0
        if (upright) rotation.target(w, h, rot != 0) else Gl.target(0, w, h)
        Gl.bindTarget()
        glClear(GL_COLOR_BUFFER_BIT)
        if (s == null) return
        val showNs = AgentService.instance?.clock?.showNs(start) ?: (System.currentTimeMillis() * 1_000_000L)
        val tS = (showNs - s.t0Ms * 1_000_000L) / 1e9
        s.light?.let { lamp.update(it, s.lampT0Ms, showNs, start) }
        val draw = drawFor(s.def?.id)
        GpuTimer.mark("scene:${id ?: "-"}")
        var n = if (s.pattern != 0) 1
            else if (light) lightDraw.also { setUp(it) }.draw(s, tS, Gl.targetW, Gl.targetH)
            else draw?.draw(s, tS, Gl.targetW, Gl.targetH) ?: 0
        // The outgoing picture over the new one until the fade ends (held while the new one loads).
        if (fade.active) {
            GpuTimer.mark("fade")
            Gl.bindTarget()
            val k = fade.alpha(showNs / 1_000_000L, light || draw?.ready != false)
            fade.draw(k)
            n = maxOf(n, 1)
        }
        WallShot.take(Gl.target, Gl.targetW, Gl.targetH)
        if (upright) GpuTimer.mark("present")
        when {
            mesh != null && upright -> warp.present(rotation.texture, mesh, s.pattern, w, h)
            rot != 0 && upright -> rotation.present(rot, w, h)
        }
        blank = if (n == 0) blank + 1 else 0
        GpuTimer.end()
        val end = System.nanoTime()
        SceneStats.frame(start, end, n)
        perf(s, id, showNs, start, end, light || draw?.ready != false)
        Dark.firstFrame(end) // drawn (the swap follows): the resume measurement, when one is pending
    }

    private val rotation = RotationPass()
    private val warp = WarpPass()

    // Snappy plan v1: when a started scene reaches this wall's panel, in show time from its start.
    private var entryNs = 0L
    private var paceNs = 0L
    private var preNs = 0L
    private var perfFirst = false
    private var perfReady = false
    private var perfT0 = Long.MIN_VALUE

    private fun perf(s: SceneView.Snap, id: String?, showNs: Long, start: Long, end: Long, ready: Boolean) {
        io.github.bogdanr.polyorama.agent.Perf.frame(id, start, end, fps, entryNs, paceNs, preNs)
        if (id == null) return
        val showMs = showNs / 1_000_000L
        if (s.t0Ms != perfT0) { perfT0 = s.t0Ms; perfFirst = true; perfReady = true } // also a restart of the same scene
        if (perfFirst) {
            perfFirst = false
            io.github.bogdanr.polyorama.agent.Perf.add("scene_first", id, (showMs - s.t0Ms).toDouble(),
                mapOf("t0" to s.t0Ms, "wall" to s.wall, "ready" to ready), show = showMs)
        }
        if (perfReady && ready && !fade.active) {
            perfReady = false
            io.github.bogdanr.polyorama.agent.Perf.add("scene_ready", id, (showMs - s.t0Ms).toDouble(),
                mapOf("t0" to s.t0Ms, "wall" to s.wall), show = showMs)
        }
    }

    private companion object {
        /** Wake a little early: the swap then lands on the vsync of the slot. */
        const val SLACK_NS = 2_000_000L
        /** An empty wall still looks for arrivals 5 times a second (they fade in anyway). */
        const val BLANK_FPS = 5
    }
}

/** Small GL helpers shared by the scenes. */
object Gl {
    /**
     * Where scenes draw: the screen (0) or the upright buffer of a vertical projector. A scene
     * that draws into a buffer of its own comes back with [bindTarget], never framebuffer 0.
     */
    // Per GL thread: the wall's renderer and the lab (offscreen scene frames) each have their own.
    private class T { var fbo = 0; var w = 0; var h = 0 }
    private val tl = ThreadLocal.withInitial { T() }
    val target: Int get() = tl.get()!!.fbo
    val targetW: Int get() = tl.get()!!.w
    val targetH: Int get() = tl.get()!!.h

    fun target(fbo: Int, w: Int, h: Int) { val t = tl.get()!!; t.fbo = fbo; t.w = w; t.h = h }

    fun bindTarget() {
        glBindFramebuffer(GL_FRAMEBUFFER, target)
        glViewport(0, 0, targetW, targetH)
    }

    private fun shader(type: Int, src: String): Int {
        val s = glCreateShader(type)
        glShaderSource(s, src)
        glCompileShader(s)
        val ok = IntArray(1).also { glGetShaderiv(s, GL_COMPILE_STATUS, it, 0) }
        if (ok[0] == 0) SceneStats.err("shader: ${glGetShaderInfoLog(s)}")
        return s
    }

    fun program(vs: String, fs: String): Int {
        val p = glCreateProgram()
        glAttachShader(p, shader(GL_VERTEX_SHADER, vs))
        glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1).also { glGetProgramiv(p, GL_LINK_STATUS, it, 0) }
        if (ok[0] == 0) SceneStats.err("link: ${glGetProgramInfoLog(p)}")
        return p
    }
}

/**
 * A vertical projector (room plan v7, E4): the scene draws its upright frame into a buffer one
 * world px per px (h²/w x h: a 9:16 frame as tall as the world strip), and this pass turns it
 * onto the landscape panel, filtered. Only vertical projectors pay for it (one textured quad).
 *
 * [present] rotation 90: the frame's top lands on the panel's right edge; 270: on its left. Which
 * one a projector needs depends on the side it lies on (the user turns it if the sensor guessed
 * wrong).
 */
class RotationPass {
    private var fbo = 0
    private var tex = 0
    private var prog = 0
    private var uTex = 0
    private var uRot = 0
    private var fw = 0
    private var fh = 0

    fun created() {
        fbo = 0; tex = 0; fw = 0; fh = 0 // new context: the old names are gone
        prog = Gl.program(VS, FS)
        uTex = glGetUniformLocation(prog, "u_tex")
        uRot = glGetUniformLocation(prog, "u_rot")
    }

    /** The upright buffer's texture (for [WarpPass]). */
    val texture get() = tex

    /**
     * Makes the upright buffer for a [w] x [h] panel the draw target: turned ([rotated], a 9:16
     * frame as tall as the world strip) or as the panel (a warped horizontal picture).
     */
    fun target(w: Int, h: Int, rotated: Boolean = true) {
        val tw = if (rotated) (h.toLong() * h / w).toInt().coerceAtLeast(1) else w
        val th = h
        if (fbo == 0) {
            val ids = IntArray(1)
            glGenTextures(1, ids, 0); tex = ids[0]
            glGenFramebuffers(1, ids, 0); fbo = ids[0]
        }
        if (tw != fw || th != fh) {
            glBindTexture(GL_TEXTURE_2D, tex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, tw, th, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) SceneStats.err("rotation: framebuffer incomplete")
            fw = tw; fh = th
        }
        Gl.target(fbo, fw, fh)
    }

    /** Draws the upright buffer turned by [rot] onto the [w] x [h] panel. */
    fun present(rot: Int, w: Int, h: Int) {
        Gl.target(0, w, h)
        Gl.bindTarget()
        glDisable(GL_BLEND)
        glUseProgram(prog)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(uTex, 0)
        glUniform1i(uRot, rot)
        glBindVertexArray(0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private companion object {
        const val VS = """#version 300 es
out vec2 v_p;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_p = q;
    gl_Position = vec4(q * 2.0 - 1.0, 0.0, 1.0);
}"""
        // Panel point p (x right, y up) -> upright frame coordinate.
        const val FS = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform sampler2D u_tex;
uniform int u_rot;
out vec4 o;
void main() {
    vec2 c = u_rot == 90 ? vec2(1.0 - v_p.y, v_p.x) : vec2(v_p.y, 1.0 - v_p.x);
    o = texture(u_tex, c);
}"""
    }
}

/**
 * Advanced mode (room plan v8 D6, v9 D7): puts the upright picture on the panel through the
 * projector's warp mesh ([io.github.bogdanr.polyorama.core.room.Warp.mesh]). Mirrors
 * `Warp.shade` exactly: later triangles cover earlier ones, outside the mesh and outside the
 * picture the light is exactly 0, Black faces are 0, Dim is a quarter, Outline is a thin line,
 * all with hard edges (a soft edge would light a window frame). No blending, nothing added.
 *
 * [present] with a pattern colour draws the alignment grid instead of the picture: lines every
 * 1/16 of the picture, its border, and every face outlined, in the projector's colour.
 */
class WarpPass {
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var uTex = 0
    private var uPattern = 0
    private var uColor = 0
    private var uploaded: FloatArray? = null
    private var count = 0

    fun created() {
        prog = Gl.program(VS, FS)
        uTex = glGetUniformLocation(prog, "u_tex")
        uPattern = glGetUniformLocation(prog, "u_pattern")
        uColor = glGetUniformLocation(prog, "u_color")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        uploaded = null
    }

    private fun upload(mesh: FloatArray) {
        if (uploaded === mesh) return
        val fb = java.nio.ByteBuffer.allocateDirect(mesh.size * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(mesh).position(0)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, mesh.size * 4, fb, GL_STATIC_DRAW)
        val stride = STRIDE * 4
        // a_pos (2), a_uv (2), a_role (1), a_ab (2), a_size (2)
        val sizes = intArrayOf(2, 2, 1, 2, 2)
        var off = 0
        for (i in sizes.indices) {
            glEnableVertexAttribArray(i)
            glVertexAttribPointer(i, sizes[i], GL_FLOAT, false, stride, off * 4)
            off += sizes[i]
        }
        glBindVertexArray(0)
        count = mesh.size / STRIDE
        uploaded = mesh
    }

    fun present(tex: Int, mesh: FloatArray, pattern: Int, w: Int, h: Int) {
        upload(mesh)
        Gl.target(0, w, h)
        Gl.bindTarget()
        glClear(GL_COLOR_BUFFER_BIT) // true zero wherever no triangle lands
        glDisable(GL_BLEND)
        glUseProgram(prog)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(uTex, 0)
        glUniform1i(uPattern, if (pattern != 0) 1 else 0)
        glUniform3f(uColor, ((pattern shr 16) and 255) / 255f, ((pattern shr 8) and 255) / 255f, (pattern and 255) / 255f)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLES, 0, count)
        glBindVertexArray(0)
    }

    private companion object {
        val STRIDE = io.github.bogdanr.polyorama.core.room.Warp.STRIDE
        const val VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
layout(location = 1) in vec2 a_uv;
layout(location = 2) in float a_role;
layout(location = 3) in vec2 a_ab;
layout(location = 4) in vec2 a_size;
out vec2 v_uv;
flat out int v_role;
out vec2 v_ab;
flat out vec2 v_size;
void main() {
    v_uv = a_uv; v_role = int(a_role + 0.5); v_ab = a_ab; v_size = a_size;
    // Panel 0..1 with y down -> clip space.
    gl_Position = vec4(a_pos.x * 2.0 - 1.0, 1.0 - a_pos.y * 2.0, 0.0, 1.0);
}"""
        // Must match Warp.shade (core) and its DIM / OUTLINE / OUTLINE_PX.
        const val FS = """#version 300 es
precision highp float;
in vec2 v_uv;
flat in int v_role;
in vec2 v_ab;
flat in vec2 v_size;
uniform sampler2D u_tex;
uniform int u_pattern;
uniform vec3 u_color;
out vec4 o;
void main() {
    // v_role = Warp.code: role (0 picture, 1 black, 2 dim, 3 outline) + 8 oval + 16 face.
    bool face = v_role >= 16;
    int rest = face ? v_role - 16 : v_role;
    bool oval = rest >= 8;
    int role = oval ? rest - 8 : rest;
    float r = length(v_ab * 2.0 - 1.0);
    if (oval && r > 1.0) discard; // only the ellipse: what's under it stays
    bool inside = all(greaterThanEqual(v_uv, vec2(0.0))) && all(lessThanEqual(v_uv, vec2(1.0)));
    float edgePx = oval ? (1.0 - r) * min(v_size.x, v_size.y) * 0.5
        : min(min(v_ab.x, 1.0 - v_ab.x) * v_size.x, min(v_ab.y, 1.0 - v_ab.y) * v_size.y);
    if (u_pattern == 1) {
        // Alignment grid: picture lines every 1/16, its border thicker, faces outlined.
        if (!inside) { o = vec4(0.0, 0.0, 0.0, 1.0); return; }
        vec2 g = v_uv * 16.0;
        vec2 d = abs(g - floor(g + 0.5)) / max(fwidth(g), vec2(1e-6));
        float grid = (d.x < 1.0 || d.y < 1.0) ? 0.55 : 0.0;
        if (!face) {
            vec2 b = min(v_uv, 1.0 - v_uv) / max(fwidth(v_uv), vec2(1e-6));
            if (min(b.x, b.y) < 4.0) grid = 1.0;
            o = vec4(u_color * grid, 1.0);
        } else {
            o = edgePx < 3.0 ? vec4(1.0) : vec4(u_color * grid * 0.4, 1.0);
        }
        return;
    }
    vec3 c = inside ? texture(u_tex, vec2(v_uv.x, 1.0 - v_uv.y)).rgb : vec3(0.0);
    if (role == 1) c = vec3(0.0);
    else if (role == 2) c *= 0.25;
    else if (role == 3) c = edgePx < 2.5 ? vec3(0.85) : vec3(0.0);
    o = vec4(c, 1.0);
}"""
    }
}
