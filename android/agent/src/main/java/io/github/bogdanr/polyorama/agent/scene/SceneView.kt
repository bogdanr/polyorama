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
    @Volatile private var snap: SceneSnap? = null
    private val renderer = SceneRenderer(ctx, { snap }) { id, nowNs -> adapt(id, nowNs) }

    init {
        // The bench's "awake" ([benchAwake]) reaches this view even if it was never stopped since the agent started.
        live = java.lang.ref.WeakReference(this)
        io.github.bogdanr.polyorama.agent.vms.VmsHost.attach(context)
        SceneHost.current = AgentSceneHost // the drawers ask the wall (shared :scenes)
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

    fun play(s: SceneSnap) {
        if (snap?.t0Ms != s.t0Ms || snap?.def?.id != s.def?.id) renderer.wake()
        // Snappy plan v1: when the started scene's state reached this wall (vs its first frame).
        if (s.t0Ms != playT0 && s.def != null) {
            playT0 = s.t0Ms
            val now = io.github.bogdanr.polyorama.agent.Perf.showMs()
            io.github.bogdanr.polyorama.agent.Perf.add("scene_play", s.def!!.id, (now - s.t0Ms).toDouble(), mapOf("t0" to s.t0Ms), show = now)
        }
        snap = s
        surfaceDark(s.darkSurface)
        fitSurface(s)
        SceneAudio.play(s) // the Cimitir's sound; anything else silences it
        SnowGlobeInput.play(s) // the Snow Globe's pad and Kinect cues (only while it runs)
        VarmintsInput.play(s) // the creatures' pad and mouse, and the other walls (only while they run)
        TimeMachineInput.play(s) // the time machine's ear (only while it runs)
        io.github.bogdanr.polyorama.agent.mood.MoodSound.play(s) // a mood's sound loop
        if (visibility != VISIBLE) visibility = VISIBLE
        // An ambient scene runs for hours: Android's screen timeout (5 min here) must not end it.
        // Standby (lockNow, the remote's power key) still overrides this.
        keepScreenOn = true
    }

    /**
     * A ceiling or floor whose scene has no picture for it draws black ([SceneSnap.darkSurface]);
     * the lamp goes off after a wait and comes back with a scene that has one (CF4, [io.github.bogdanr.polyorama.agent.Lamp.surfaceDark]).
     */
    private fun surfaceDark(on: Boolean) {
        try { io.github.bogdanr.polyorama.agent.AgentService.instance?.lamp?.surfaceDark(on) } catch (e: Exception) { AgentLog.add("scene: surface dark: ${e.message}") }
    }

    /** The surface size in use: "layout" (the view's size) or a fixed "<w>x<h>". */
    private var fixedSize = "layout"

    /**
     * The Cimitir on a wall above 720p (p4: 1920x1080 on a weak Mali) renders 1280x720 and the
     * display hardware scales it up for free: every pass costs 2.25x less, and the dark, soft scene
     * loses nothing (owner: "a dark scene on 720p projectors"). The Jungle too (plan flora-jungle v4):
     * soft photographic sprites in the dark, 46 ms of GPU a frame at 1080p on p1 (2026-11-06).
     * Every other scene keeps the full size.
     */
    private fun fitSurface(s: SceneSnap) {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val id = s.def?.id
        val ak = "$id|${s.t0Ms}"
        if (ak != adaptKey) { adaptKey = ak; adaptStep = 0; adaptStartNs = 0L; adaptSlowNs = 0L; adaptGoodNs = 0L; adaptUpNs = 0L; adaptRetryS = ADAPT_RETRY_S }
        val auto = when {
            id in ADAPTIVE -> kotlin.math.sqrt(ADAPT_PIXELS[adaptStep].coerceAtMost(w.toDouble() * h) / (w.toLong() * h))
            id in SCALED_720 -> kotlin.math.sqrt(1280.0 * 720.0 / (w.toLong() * h))
            // A mood (installed, or a Studio draft on trial) is drawn with 1280x720 pixels at most: at
            // 1920x1080 none reached 20 frames a second on the Mali-G31 (core MoodBench.SURFACE_PIXELS;
            // the mood lab benches at the same size).
            id != null && (io.github.bogdanr.polyorama.core.mood.MoodRegistry.isMood(id) || ScenePreview.draft(id) != null) ->
                io.github.bogdanr.polyorama.core.mood.MoodBench.surfaceScale(w, h)
            else -> 1.0
        }
        val k = forceScale ?: auto
        // Above 1 only from the bench: a 720p wall renders 1080p to time the HY450's load.
        val key = if (k < 0.999 || k > 1.001) "${(w * k).toInt()}x${(h * k).toInt()}" else "layout"
        if (key == fixedSize) return
        fixedSize = key
        if (key == "layout") holder.setSizeFromLayout() else holder.setFixedSize((w * k).toInt(), (h * k).toInt())
    }

    // An adaptive scene: at the panel's size until it is seen not to keep its rate there.
    @Volatile private var adaptStep = 0
    private var adaptKey = ""
    @Volatile private var adaptStartNs = 0L
    @Volatile private var adaptSlowNs = 0L
    // Back up: since when it has kept its rate at the smaller size, when it last went up, how long to wait next time.
    private var adaptGoodNs = 0L
    private var adaptUpNs = 0L
    private var adaptRetryS = ADAPT_RETRY_S

    /**
     * After every frame (the GL thread): a scene of [ADAPTIVE] that has not kept its frame rate for [ADAPT_SLOW_S]
     * (its first [ADAPT_WARM_S], when pictures load, not counted) goes a step down [ADAPT_PIXELS]: the panel's size,
     * 1600x900, 1280x720; and a step back up after [ADAPT_RETRY_S] at full rate. The Snow Globe (owner 2026-12-08: "let's try to make it fast
     * enough for 1080p"): measured live on 2026-12-08, the walls with the faster Mali-G31 (ares: p6, p8) keep 30 at
     * 1920x1080, those with the slower one (hermes, 600 MHz: p1) draw 21 there and 30 at 1280x720.
     */
    private fun adapt(id: String?, nowNs: Long) {
        if (id !in ADAPTIVE || forceScale != null) return
        if (adaptStartNs == 0L) adaptStartNs = nowNs
        if (nowNs - adaptStartNs < ADAPT_WARM_S * 1_000_000_000L) return
        val sec = 1_000_000_000L
        if (SceneStats.fps >= SceneStats.targetFps * 0.87) {
            adaptSlowNs = 0L
            // Back up a step after a good while at the smaller size: what slowed the wall is often gone (an update
            // installing, pictures loading, a screenshot; all eight walls sat at 1280x720 for that on 2026-12-08).
            // If the bigger size does not hold, the next try waits four times as long.
            if (adaptStep == 0) return
            if (adaptGoodNs == 0L) { adaptGoodNs = nowNs; return }
            if (nowNs - adaptGoodNs < adaptRetryS * sec) return
            adaptStep--
            adaptUpNs = nowNs; adaptGoodNs = 0L
            adaptStartNs = nowNs - (ADAPT_WARM_S - ADAPT_SETTLE_S) * sec
            SceneHost.current.log("scene $id: ${SceneStats.targetFps} frames a second for ${adaptRetryS} s, up to ${if (adaptStep == 0) "the panel's size" else "${ADAPT_PIXELS[adaptStep].toInt()} pixels"}")
            post { snap?.let { fitSurface(it) } }
            return
        }
        adaptGoodNs = 0L
        if (adaptStep >= ADAPT_PIXELS.size - 1 || width.toDouble() * height <= ADAPT_PIXELS[adaptStep + 1]) return
        if (adaptSlowNs == 0L) { adaptSlowNs = nowNs; return }
        if (nowNs - adaptSlowNs < ADAPT_SLOW_S * sec) return
        adaptStep++
        if (adaptUpNs != 0L && nowNs - adaptUpNs < ADAPT_HELD_S * sec) adaptRetryS = (adaptRetryS * 4).coerceAtMost(3600L)
        // The next step is judged afresh, once the new size has settled.
        adaptStartNs = nowNs - (ADAPT_WARM_S - ADAPT_SETTLE_S) * sec; adaptSlowNs = 0L
        SceneHost.current.log("scene $id: ${"%.1f".format(SceneStats.fps)} of ${SceneStats.targetFps} frames a second, down to ${ADAPT_PIXELS[adaptStep].toInt()} pixels")
        post { snap?.let { fitSurface(it) } }
    }

    /**
     * The scene keeps running but the menu is open on this wall. This surface sits above the
     * launcher window (opaque, on top), so it must go or the menu is never seen (Back and Menu
     * looked dead over a scene). The sound goes on; the surface is released (no GPU work) and
     * comes back on the same timeline with the next [play].
     */
    fun cover(s: SceneSnap) {
        release() // the surface is about to go or to change: the GL thread must not be held (hold)
        snap = s
        surfaceDark(false) // the menu is on this wall: it needs the light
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
        release() // the surface is about to go or to change: the GL thread must not be held (hold)
        darkWanted = wanted
        val on = wanted && !benchAwake
        renderer.dark = on
        renderMode = if (on) RENDERMODE_WHEN_DIRTY else RENDERMODE_CONTINUOUSLY
        requestRender()
        if (!on && visibility != VISIBLE) Dark.noFrame() // nothing on screen to measure
    }

    fun stop() {
        release() // the surface is about to go or to change: the GL thread must not be held (hold)
        snap = null
        surfaceDark(false)
        SceneAudio.stop()
        SnowGlobeInput.stop()
        VarmintsInput.stop()
        TimeMachineInput.stop()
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
        /** Scenes drawn at 1280x720 on a bigger panel ([fitSurface]). */
        private val SCALED_720 = setOf("cemetery", "jungle", "vms", "sampler", "timemachine")
        /** Scenes drawn at the panel's size while they keep their frame rate there, at 1280x720 once they do not ([adapt]). */
        private val ADAPTIVE = setOf("snowglobe")
        /** The sizes an adaptive scene goes down through (pixels): the panel's own, 1600x900, 1280x720. */
        private val ADAPT_PIXELS = doubleArrayOf(1e12, 1600.0 * 900, 1280.0 * 720)
        private const val ADAPT_SETTLE_S = 6L
        private const val ADAPT_WARM_S = 45L
        /** Back up a step after this long at full rate; a size that then holds for [ADAPT_HELD_S] is kept. */
        private const val ADAPT_RETRY_S = 150L
        private const val ADAPT_HELD_S = 90L
        private const val ADAPT_SLOW_S = 8L
        /**
         * The bench keeps scenes drawing through a dark pause (`POST /api/perf?action=awake&on=1`):
         * GPU timing with the lamp off, nothing lit (the lamp and its black cover are untouched).
         */
        /**
         * The mood lab is timing a pack on this GPU ([hold]): the wall keeps the frame it shows
         * until then. The lab shares the GPU with the wall's own picture, and its figure must be
         * the pack's alone, because the pack will play instead of that picture, not beside it
         * (seen on p1, 2026-12-05, with Ghosts playing: a mood of 21 ms was timed at 110 to 155 ms,
         * the same mood between 105 and 181 from one check to the next, and refused each time).
         */
        @Volatile var holdUntilNs = 0L
        /** Holds the wall's picture for [ms] at most; [release] ends it sooner. Any thread. */
        fun hold(ms: Long) { holdUntilNs = System.nanoTime() + ms * 1_000_000L }
        fun release() { holdUntilNs = 0L }
        @Volatile var benchAwake = false
            set(v) { field = v; live?.get()?.let { sv -> sv.post { sv.dark(sv.darkWanted) } } }
        @Volatile private var live: java.lang.ref.WeakReference<SceneView>? = null
        const val FPS = 30
        /**
         * Scenes with their own rate. Fantome drift slowly: 20 fps (3 vsyncs) is smooth enough.
         * The Sun asks for 15 and 20 only while an eruption runs ([SceneDraw.wantFps]); the Moon
         * barely moves: 10 (6 vsyncs).
         */
        val SCENE_FPS = mapOf("windows" to 30, "ghosts" to 20, "cemetery" to 20, "sun" to 20, "moon" to 10, "gallery" to 15, "constellation" to 30,
            "embers" to 20, "skin" to 20, "crescendo" to 20,
            // Jungle: 30 only in gusts and while someone rustles; 20 breeze, 10 calm (FloraDraw.wantFps).
            "jungle" to 30,
            // Varmints: running feet and wings need 30; an empty wall asks for 10 (VarmintsDraw.wantFps).
            "varmints" to 30,
            // Travellers: thin moving points step visibly at 20; 30 is cheap (one draw call).
            "travellers" to 30,
            // Archaeology: 30 while it turns; a still artefact asks for 5 (ArcheologyDraw.wantFps).
            "archeology" to 30,
            // VMS-1: every motion is designed for 30 (plan VMS-1 v1, 6.8); only its sand asks for 60 (VmsDraw.wantFps).
            "vms" to 60, "sampler" to 30,
            // The stereo test card (plan stereo-test-card v1): its swinging dots step visibly below 60.
            "stereo" to 60,
            // Solids: slow turning lines; 30 is smooth and cheap.
            "solids" to 30,
            // ChromaDepth calibration (plan 3d-glasses v1): one slow hoop.
            "chroma" to 30,
            // Prism: beads turning in depth; at 30 their turn steps visibly.
            "prism" to 60,
            // The time machine: the tunnel and the counter move fast; 30 throughout.
            "timemachine" to 30,
            // Snow Globe: snow falls everywhere all the time; every motion is designed for 30 (plan snow-globe v1).
            "snowglobe" to 30)
        const val HOT_C = 82
        const val BEHIND_ENTITY_FPS = 2
        const val THERMAL_EVERY_NS = 5_000_000_000L
    }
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
    "varmints" -> VarmintsDraw(ctx, live = false)
    "archeology" -> ArcheologyDraw(ctx, sync = true)
    "vms", "sampler" -> io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw()
    "stereo" -> StereoDraw(ctx)
    "solids" -> SolidsDraw(ctx)
    "chroma" -> ChromaDraw(ctx)
    "prism" -> PrismDraw()
    "timemachine" -> TimeMachineDraw(ctx)
    "snowglobe" -> io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeDraw(ctx)
    "windows" -> io.github.bogdanr.polyorama.agent.windows.WindowsDraw(ctx, lab = true)
    else -> null
}

internal class SceneRenderer(private val ctx: Context, private val snap: () -> SceneSnap?,
                             private val drawn: (String?, Long) -> Unit = { _, _ -> }) : GLSurfaceView.Renderer {
    private val draws: Map<String, SceneDraw> = mapOf(
        "ghosts" to GhostDraw(), "cemetery" to CemeteryDraw(ctx),
        "sun" to SunDraw(ctx), "moon" to MoonDraw(ctx), "gallery" to GalleryDraw(ctx),
        "constellation" to ConstellationDraw(ctx),
        "jungle" to io.github.bogdanr.polyorama.agent.scene.flora.FloraDraw(ctx),
        "varmints" to VarmintsDraw(ctx),
        "travellers" to TravellersDraw(),
        "archeology" to ArcheologyDraw(ctx),
        "vms" to io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw(),
        "sampler" to io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw(),
        "stereo" to StereoDraw(ctx),
        "solids" to SolidsDraw(ctx),
        "chroma" to ChromaDraw(ctx),
        "prism" to PrismDraw(),
        "timemachine" to TimeMachineDraw(ctx),
        "snowglobe" to io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeDraw(ctx),
    ) + io.github.bogdanr.polyorama.agent.adult.AdultDraw().let { a -> mapOf("embers" to a, "skin" to a, "crescendo" to a) } +
        io.github.bogdanr.polyorama.agent.video.VideoDraw(ctx).let { v -> mapOf("video" to v) } +
        mapOf("windows" to io.github.bogdanr.polyorama.agent.windows.WindowsDraw(ctx))
    /** Every installed mood and Studio draft (content packs v5): one renderer for all of them. */
    private val moodDraw = io.github.bogdanr.polyorama.agent.mood.MoodDraw(ctx)

    /**
     * A ceiling or floor whose scene has no picture for it (ceiling-floor plan v1, CF3,
     * [SceneSnap.darkSurface]): draws nothing, so the scene fades out to black like any switch and
     * the wall drops to [BLANK_FPS]. The lamp follows (CF4, HomeActivity -> Lamp.surfaceDark).
     */
    private val darkDraw = object : SceneDraw {
        override fun created() {}
        override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int) = 0
    }

    private fun find(id: String?): SceneDraw? = when {
        id == null -> null
        id == DARK -> darkDraw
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
    private var lastSnap: SceneSnap? = null
    /** The warp mesh of the last frame drawn (a new one is reported: an alignment drag step reached the light). */
    private var lastMesh: FloatArray? = null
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
        WallMeter.created()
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
        // the entity on the stage (plan entity-v1, E5b): its god needs the GPU; behind its veil
        // (88 % black) the scene is barely seen, so it ticks over slowly until the god leaves
        if (io.github.bogdanr.polyorama.agent.entity.EntityStage.onStage) return minOf(f, SceneView.BEHIND_ENTITY_FPS)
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
    fun wake() {
        // A scene starting or stopping does not wait for the mood lab: its hold ends here (the lab's
        // figure may then be a little high; a wall that does not answer a key would be worse).
        SceneView.release()
        synchronized(paceLock) { woken = true; paceLock.notifyAll() }
    }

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
        // The mood lab is timing a pack (SceneView.hold): nothing is drawn here until it is done.
        if (SceneView.holdUntilNs != 0L) {
            var held = false
            while (true) {
                val left = SceneView.holdUntilNs - System.nanoTime()
                if (left <= 0L) break
                held = true
                try { Thread.sleep(minOf(20L, left / 1_000_000L + 1)) } catch (e: InterruptedException) { break }
            }
            if (held) nextNs = 0L // the next frame now, on the scene's own clock
        }
        thermal(System.nanoTime())
        moodDraw.hot = hot
        val s = snap()
        val light = s?.light != null && s.def == null
        val id = if (light) "light" else if (s?.darkSurface == true) DARK else s?.def?.id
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
        if (mesh !== lastMesh) { lastMesh = mesh; AgentService.instance?.roomOrNull?.meshDrawn(mesh) }
        val upright = (rot != 0 || mesh != null) && w > 0 && h > 0
        if (upright) rotation.target(w, h, rot != 0) else Gl.target(0, w, h)
        Gl.bindTarget()
        glClear(GL_COLOR_BUFFER_BIT)
        if (s == null) return
        val showNs = AgentService.instance?.clock?.showNs(start) ?: (System.currentTimeMillis() * 1_000_000L)
        val tS = (showNs - s.t0Ms * 1_000_000L) / 1e9
        s.light?.let { lamp.update(it, s.lampT0Ms, showNs, start) }
        val draw = if (light) null else drawFor(id)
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
        WallMeter.after(Gl.target, Gl.targetW, Gl.targetH, System.nanoTime())
        if (upright) GpuTimer.mark("present")
        when {
            mesh != null && upright -> warp.present(rotation.texture, mesh, s.pattern, w, h)
            rot != 0 && upright -> rotation.present(rot, w, h)
        }
        blank = if (n == 0) blank + 1 else 0
        GpuTimer.end()
        val end = System.nanoTime()
        SceneStats.frame(start, end, n)
        drawn(id, end)
        perf(s, id.takeIf { it != DARK }, showNs, start, end, light || draw?.ready != false)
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

    private fun perf(s: SceneSnap, id: String?, showNs: Long, start: Long, end: Long, ready: Boolean) {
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
        /** The id drawn on a ceiling or floor with nothing for it ([darkDraw]). */
        const val DARK = "(dark surface)"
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
    private var uMark = 0
    private var uploaded: FloatArray? = null
    private var count = 0

    fun created() {
        prog = Gl.program(VS, FS)
        uTex = glGetUniformLocation(prog, "u_tex")
        uPattern = glGetUniformLocation(prog, "u_pattern")
        uColor = glGetUniformLocation(prog, "u_color")
        uMark = glGetUniformLocation(prog, "u_mark")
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
        glUniform1i(uMark, if (pattern != 0) mark else -1)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLES, 0, count)
        glBindVertexArray(0)
    }

    companion object {
        /** The corner a hand is on (0 TL, 1 TR, 2 BL, 3 BR of the upright picture), drawn bright on the grid; -1 none. */
        @Volatile var mark = -1

        private val STRIDE = io.github.bogdanr.polyorama.core.room.Warp.STRIDE
        private const val VS = """#version 300 es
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
        private const val FS = """#version 300 es
precision highp float;
in vec2 v_uv;
flat in int v_role;
in vec2 v_ab;
flat in vec2 v_size;
uniform sampler2D u_tex;
uniform int u_pattern;
uniform vec3 u_color;
uniform int u_mark;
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
            if (u_mark >= 0) {
                // The corner in hand: a white angle along its two edges.
                vec2 m = vec2((u_mark & 1) == 1 ? 1.0 - v_uv.x : v_uv.x, u_mark >= 2 ? 1.0 - v_uv.y : v_uv.y);
                vec2 e = m / max(fwidth(v_uv), vec2(1e-6));
                if (min(e.x, e.y) < 10.0 && max(m.x, m.y * 0.5625) < 0.12) { o = vec4(1.0); return; }
            }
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
