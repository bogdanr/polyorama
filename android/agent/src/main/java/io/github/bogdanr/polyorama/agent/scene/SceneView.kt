package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.graphics.PixelFormat
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.scene.SceneDef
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
    )

    @Volatile private var snap: Snap? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        holder.setFormat(PixelFormat.OPAQUE)
        setZOrderOnTop(true) // must be set before the surface exists
        preserveEGLContextOnPause = true
        setRenderer(SceneRenderer(ctx) { snap })
        renderMode = RENDERMODE_CONTINUOUSLY // paced in onDrawFrame; no surface (GONE) = no frames
        visibility = GONE
    }

    fun play(s: Snap) {
        snap = s
        if (visibility != VISIBLE) visibility = VISIBLE
        // An ambient scene runs for hours: Android's screen timeout (5 min here) must not end it.
        // Standby (lockNow, the remote's power key) still overrides this.
        keepScreenOn = true
    }

    fun stop() {
        snap = null
        keepScreenOn = false
        if (visibility != GONE) visibility = GONE // releases the surface: no GPU work behind the menu
    }

    companion object {
        const val FPS = 30
        /**
         * Scenes with their own rate. Fantome drift slowly: 20 fps (3 vsyncs) is smooth enough.
         * The Sun asks for 15 and 20 only while an eruption runs ([SceneDraw.wantFps]); the Moon
         * barely moves: 10 (6 vsyncs).
         */
        val SCENE_FPS = mapOf("ghosts" to 20, "cemetery" to 20, "sun" to 20, "moon" to 10)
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
    @Volatile var drawn = 0
    @Volatile var targetFps = SceneView.FPS
    @Volatile var socC = -1
    private var windowStart = 0L
    private var windowFrames = 0
    private var windowNs = 0L

    fun frame(startNs: Long, endNs: Long, objects: Int) {
        frames++
        drawn = objects
        windowFrames++
        windowNs += endNs - startNs
        if (windowStart == 0L) windowStart = startNs
        val span = endNs - windowStart
        if (span >= 2_000_000_000L) {
            fps = windowFrames * 1e9 / span
            drawMs = windowNs / 1e6 / windowFrames
            windowStart = endNs; windowFrames = 0; windowNs = 0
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
}

private class SceneRenderer(private val ctx: Context, private val snap: () -> SceneView.Snap?) : GLSurfaceView.Renderer {
    private val draws: Map<String, SceneDraw> = mapOf(
        "ghosts" to GhostDraw(), "cemetery" to CemeteryDraw(),
        "sun" to SunDraw(), "moon" to MoonDraw(ctx),
    )
    private val lightDraw = LightDraw(ctx)
    private val lamp = Lamp.current
    private var w = 0
    private var h = 0
    private var fps = SceneView.FPS
    private var hot = false
    private var blank = 0 // consecutive frames with nothing drawn
    private var nextNs = 0L
    private var thermalNs = 0L

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        glClearColor(0f, 0f, 0f, 1f)
        draws.values.forEach { it.created() }
        lightDraw.created()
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
        val own = SceneView.SCENE_FPS[id] ?: SceneView.FPS
        // A plain lamp that has settled only has to notice the next change (5.3).
        val want = if (id == "light") (if (lamp.animating) 0 else Lamp.STILL_FPS) else draws[id]?.wantFps ?: 0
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
        if (waitNs > 0) Thread.sleep(waitNs / 1_000_000L, (waitNs % 1_000_000L).toInt())
        nextNs += period
    }

    override fun onDrawFrame(gl: GL10?) {
        thermal(System.nanoTime())
        val s = snap()
        val light = s?.light != null && s.def == null
        fps = fpsFor(if (light) "light" else s?.def?.id)
        pace()
        val start = System.nanoTime()
        glClear(GL_COLOR_BUFFER_BIT)
        if (s == null) return
        val showNs = AgentService.instance?.clock?.showNs(start) ?: (System.currentTimeMillis() * 1_000_000L)
        val tS = (showNs - s.t0Ms * 1_000_000L) / 1e9
        s.light?.let { lamp.update(it, s.lampT0Ms, showNs, start) }
        val n = if (light) lightDraw.draw(s, tS, w, h)
            else s.def?.let { draws[it.id] }?.draw(s, tS, w, h) ?: 0
        blank = if (n == 0) blank + 1 else 0
        SceneStats.frame(start, System.nanoTime(), n)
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
