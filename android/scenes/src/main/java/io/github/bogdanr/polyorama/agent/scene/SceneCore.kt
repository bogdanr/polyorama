package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Typeface
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.sky.SkyLayout

/**
 * The shared half of the scene renderer (plan phone-ui v5 round 2): what a drawer sees ([SceneSnap],
 * [SceneDraw], [Gl]) and what it asks of the device it runs on ([SceneHost]). The wall's renderer
 * (agent `SceneView`) and the phone's player (remote `PlayerActivity`) both draw through these.
 */

/** What to draw: the replicated scene state plus where this picture sits in the world. */
class SceneSnap(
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
    /**
     * What this projector points at (ceiling-floor plan v1, CF3). A scene without a picture for the
     * ceiling or the floor ([io.github.bogdanr.polyorama.core.room.SurfaceScenes]) is not drawn there.
     */
    val surface: io.github.bogdanr.polyorama.core.room.Kind = io.github.bogdanr.polyorama.core.room.Kind.WALL,
    /**
     * Where this picture really is in the room, seen from its middle (plan time-machine v1); null =
     * not known (the lab, a room that is not set up): scenes then take the pictures as a ring of walls.
     */
    val cabin: io.github.bogdanr.polyorama.core.room.Cabin.View? = null,
    /**
     * The scene has nothing for this picture by its own content (Ferestre on a wall with no window, plan
     * camera-windows v1): drawn black and the lamp goes off, as [darkSurface] does for a ceiling.
     */
    val blank: Boolean = false,
    /**
     * Every wall picture of the room that is on, by its angle from straight ahead in degrees (positive = to the right,
     * ±180 = behind), and which of them this one is ([aroundAt], -1 = none): for a scene that gives each wall a part
     * by where it is (VMS-1, plan vms-room-layout v1). Null = the room is not known.
     */
    val around: FloatArray? = null,
    val aroundAt: Int = -1,
) {
    /**
     * This is a scene on a ceiling or floor that has no picture for it, or one with nothing for this wall ([blank]):
     * the renderer shows black (and the lamp goes off, CF4). Patterns, lamps and shape trials are always drawn.
     */
    val darkSurface: Boolean get() = def != null && light == null && pattern == 0 && trial == null &&
        (blank || !io.github.bogdanr.polyorama.core.room.SurfaceScenes.shows(def.id, surface, params))

    /** World x (px) of this picture's left edge, for a world [wallW] px per wall. */
    fun left(wallW: Double) = x0 * wallW
    fun worldW(wallW: Double) = total * wallW
    /** Hero radius factor: a narrow (vertical) hero picture gets a smaller disc that fits. */
    val heroFit get() = minOf(1.0, heroSpan * SkyLayout.W / SkyLayout.H)

    /** The same picture placed elsewhere in the room. */
    fun at(p: ScenePlacement?) = if (p == null) this else SceneSnap(def, seed, t0Ms, params, wall, walls, light, lampT0Ms,
        p.x0, p.span, p.total, p.rotation, p.hero, p.heroSpan, trial, p.mesh, pattern, p.index, p.count, pace, p.surface, p.cabin, blank, p.around, p.aroundAt)
}

/** Where this projector's picture is (from the room); null = today's equal slices. */
class ScenePlacement(
    val x0: Double, val span: Double, val total: Double, val rotation: Int, val hero: Double, val heroSpan: Double,
    val mesh: FloatArray? = null, val index: Int = 0, val count: Int = 1,
    /** What the projector points at (CF3). */
    val surface: io.github.bogdanr.polyorama.core.room.Kind = io.github.bogdanr.polyorama.core.room.Kind.WALL,
    /** The picture's real place in the room ([SceneSnap.cabin]). */
    val cabin: io.github.bogdanr.polyorama.core.room.Cabin.View? = null,
    /** [SceneSnap.around], [SceneSnap.aroundAt]. */
    val around: FloatArray? = null,
    val aroundAt: Int = -1,
)

/** One scene's GL code. [created] runs on every new GL context, [draw] once per frame. */
interface SceneDraw {
    fun created()
    /** Draws the frame (already cleared to black); returns how many objects it drew. */
    fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int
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
    /**
     * Where in the room something is happening now, in wall widths along the strip (a creature
     * walking by); empty = everywhere or unknown. The phone, which shows one wall, follows it.
     */
    val interest: DoubleArray get() = EMPTY_INTEREST
}

val EMPTY_INTEREST = DoubleArray(0)

/**
 * What a drawer asks of the device it runs on. The wall answers from its services (agent
 * `AgentSceneHost`); the phone answers from what it fetched from the room, and has no Kinect.
 * Every answer has a quiet default, so a drawer never needs to know where it runs.
 */
interface SceneHost {
    /** The device's log (the wall's `/api/log`). */
    fun log(msg: String) {}
    /** A failure that was handled (the wall's crash report); default: a log line. */
    fun caught(where: String, t: Throwable) = log("$where: ${t.javaClass.simpleName}: ${t.message}")
    /** A cluster setting's effective value (e.g. `flora_jungle_mix`); null = unknown here. */
    fun setting(key: String): String? = null
    /**
     * The people in front of this picture, into [into]; false = no camera here or nobody. Keeps
     * the camera's feed alive while a scene asks for it.
     */
    fun bodies(into: BodySnap): Boolean = false
    /** Width of this picture on the wall in cm (the room's measure); 0 = unknown. */
    fun pictureWidthCm(): Int = 0
    /** Archaeology packs: fetched on first use. Null = this device cannot fetch them. */
    val arch: ArchSource? get() = null
    /** An installed mood pack's content, read off the GL thread; null = not here. */
    fun mood(id: String): MoodPack? = null
    /** What this device's bench chose for a mood (background scale and fps); null = defaults. */
    fun moodTuning(id: String): MoodTuning? = null
    /**
     * The Jungle's plant packs (fetched from the Polyorama bucket); null = not on this device.
     * The wall keeps one store for its life; the phone makes its own for the player.
     */
    val flora: io.github.bogdanr.polyorama.agent.scene.flora.FloraStore? get() = null
    /** The Snow Globe's pictures (plan snow-globe v1), fetched from the Polyorama bucket; null = not on this device. */
    val snowglobe: io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeStore? get() = null
    /** A Studio draft on trial under [id] (the wall's preview); null = none. */
    fun moodDraft(id: String): MoodPack? = null

    class MoodTuning(val scale: Float, val fps: Int)

    /** Where an artefact's pack is. */
    interface ArchSource {
        fun ensure(id: String)
        /** 0..1 while it downloads; null = not started. */
        fun progress(id: String): Float?
        /** Why the last fetch failed; null = it did not. */
        fun failed(id: String): String?
    }

    companion object {
        /** Set once at start by the app (the wall's service, the phone's player). */
        @Volatile var current: SceneHost = object : SceneHost {}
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
    @Volatile var targetFps = 30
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
        SceneHost.current.log("scene: $msg")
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

/** The gallery's fonts (the web UI's own files, `assets/web/fonts`), shared by the museum labels. */
object SceneFonts {
    @Volatile private var cache: Map<String, Typeface> = emptyMap()
    private fun get(ctx: Context, file: String, fallback: Typeface): Typeface = cache[file] ?: synchronized(this) {
        cache[file] ?: (try { Typeface.createFromAsset(ctx.assets, "web/fonts/$file") } catch (e: Exception) { fallback })
            .also { cache = cache + (file to it) }
    }
    fun serifItalic(ctx: Context) = get(ctx, "CormorantGaramond-MediumItalic.ttf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
    fun regular(ctx: Context) = get(ctx, "Jost-Regular.ttf", Typeface.create("sans-serif", Typeface.NORMAL))
    fun light(ctx: Context) = get(ctx, "Jost-Light.ttf", Typeface.create("sans-serif-light", Typeface.NORMAL))
}

/** The device's language (`ro`, `en`…), for the texts a scene draws. */
fun sceneLang(ctx: Context): String = ctx.resources.configuration.locales[0]?.language ?: "en"
