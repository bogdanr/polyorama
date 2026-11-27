package io.github.bogdanr.polyorama.agent.entity

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.FerroFrame
import io.github.bogdanr.polyorama.agent.launcher.FerroRenderer
import io.github.bogdanr.polyorama.core.entity.AvatarLook
import io.github.bogdanr.polyorama.core.entity.MercuryLook
import io.github.bogdanr.polyorama.core.entity.EntityAvatar
import io.github.bogdanr.polyorama.core.entity.Gaze
import io.github.bogdanr.polyorama.core.entity.EntityMotion
import io.github.bogdanr.polyorama.core.entity.EntityState
import io.github.bogdanr.polyorama.core.muse.FerroRing
import kotlin.math.exp
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/**
 * The entity's stage (plan entity-v1, E1): centre stage over whatever the wall shows, from the
 * overlay right the volume card and the lamp already use. Two windows over every app:
 * - the avatar: a translucent GL surface that draws the veil (full black: nothing of the wall shows behind) and the
 *   avatar: Mercury, the chrome ring of Unwind ([FerroRing] `CHROME` through [FerroRenderer]), or a
 *   drawn one ([AvatarRenderer]: Red Eye, Abyss), chosen at each summon;
 * - the caption: one line at the bottom, what it heard (dim) or what it says (text colour),
 *   crossfading, never popping.
 * Windows exist only while it shows (nothing drawn, no GPU, when hidden). Every call is safe from
 * any thread; the work runs on the main thread. Not focusable: keys still go to the app below.
 * Not FLAG_NOT_TOUCHABLE: Android 12+ (the HY450) caps such a window at 80 % opacity.
 */
object EntityStage {
    private val main = Handler(Looper.getMainLooper())
    private val motion = EntityMotion()
    private val frame = FerroFrame()
    private var shown = EntityAvatar.MERCURY
    /** The surface draws Mercury (FerroRenderer): the chosen god is Mercury, or its pack is not here yet. */
    @Volatile private var ferro = true
    // a drawn god: its director, what it shows next, where it looks
    private var look: AvatarLook? = null
    private var drawn: AvatarFrame? = null
    private var values = FloatArray(0)
    private val gaze = Gaze()
    private val head = KinectHead()
    private var lastT = 0.0
    private var merc = MercuryLook(1)
    /** Mercury's performance when it speaks (the drawn gods carry their own). */
    /**
     * The pose the main thread made last, for the GL thread to draw ([drive]), and the one-frame
     * events (a beat, droplets) since the GL thread last took one: guarded by [lock].
     */
    private val lock = Any()
    private var pose: EntityMotion.Pose? = null
    private var pendingBeat = false
    private var pendingSpray = 0
    private var gl: GLSurfaceView? = null
    private var cap: Caption? = null
    private var wm: WindowManager? = null
    private var ticking = false
    private val t0 = SystemClock.elapsedRealtimeNanos()
    @Volatile var state: EntityState = EntityState.HIDDEN; private set
    /** True while it is on the stage: the launcher pauses its own GPU work behind the veil (body lab). */
    @Volatile var onStage = false; private set
    /** Called on the main thread when [onStage] changes. */
    var stageListener: (() -> Unit)? = null
    @Volatile private var lastError: String? = null

    private fun now() = (SystemClock.elapsedRealtimeNanos() - t0) / 1e9

    /**
     * Where it draws: null = two overlay windows over every app (the wall); a view group = inside
     * it (the phone's own full-screen stage, 16:9). Set before [summon], cleared after it is gone.
     */
    @Volatile var container: android.view.ViewGroup? = null
    private var inside: android.view.ViewGroup? = null

    /** May it draw over apps here? (Inside a container it always may.) */
    fun can(ctx: Context) = container != null || Settings.canDrawOverlays(ctx)

    fun summon(ctx: Context, avatar: EntityAvatar = EntityAvatar.MERCURY) = main.post {
        val app = ctx.applicationContext
        // another avatar: only from hidden or leaving (never swapped mid-conversation)
        val away = motion.state == EntityState.HIDDEN || motion.state == EntityState.DISMISS
        if (away && avatar != shown) { detach(); shown = avatar; if (motion.state == EntityState.DISMISS) motion.set(EntityState.HIDDEN, now()) }
        if (motion.state == EntityState.HIDDEN) {
            val built = lookFor(app, avatar)
            synchronized(lock) {
                look = built?.also { l -> drawn = AvatarFrame(l); values = FloatArray(l.names.size) }
                if (built == null) drawn = null
            }
            look?.credit?.let { SceneHost.current.log("entity: ${avatar.id} is $it") }
            // a god whose pack is still downloading is Mercury on a Mercury surface (never a blank veil:
            // owner 2026-11-07, "first I see a black screen"); a surface of the other kind is rebuilt
            if (gl != null && ferro != (drawn == null)) detach()
            val l = look
            if (l != null) motion.timing(l.summonS, l.dismissS, l.ritual) else motion.timing(EntityMotion.SUMMON_S, EntityMotion.DISMISS_S, false)
        }
        if (gl == null && !attach(app)) return@post
        if (motion.state == EntityState.HIDDEN) {
            synchronized(lock) {
                merc = MercuryLook((SystemClock.elapsedRealtime() % 100_000).toInt())
                pose = null; pendingBeat = false; pendingSpray = 0
            }
            cap?.set(null, Caption.Kind.HEARD)
        }
        set(EntityState.SUMMON)
        tick()
    }

    fun listen() = main.post { set(EntityState.LISTEN) }
    fun think() = main.post { set(EntityState.THINK) }
    fun speak() = main.post { set(EntityState.SPEAK) }
    fun dismiss() = main.post { set(EntityState.DISMISS); cap?.set(null, Caption.Kind.HEARD) }

    /** What it heard so far (the person's words, dim). */
    fun heard(text: String) = main.post { cap?.set(text, Caption.Kind.HEARD) }
    /** What it says now (one sentence). */
    fun says(text: String) = main.post { cap?.set(text, Caption.Kind.SAYS) }
    /** A tool did something: a ripple and one line saying what. */
    fun tool(text: String) = main.post { motion.tool(now()); cap?.set(text, Caption.Kind.TOOL) }

    /** The voice it hears: [level] 0..1, [dir] radians clockwise from the top (NaN unknown). Any thread. */
    fun hear(level: Double, dir: Double = Double.NaN) { val t = now(); main.post { motion.hear(level, dir, t) } }
    /** Its own voice: [level] 0..1. Any thread. */
    fun voice(level: Double) { val t = now(); main.post { motion.voice(level, t) } }
    /** A syllable in its own voice. Any thread. */
    fun syllable() = main.post { motion.syllable(); synchronized(lock) { merc.syllable() } }

    /**
     * A god's model pack (`files/entity/models/<name>.pack`: downloaded content, never in the APK or
     * git; owner rule, R2 `entity/` prefix), or null.
     */
    /** The last look built (a model god's pack is parsed and measured once, not at every summon). */
    private var cached: Triple<EntityAvatar, Long, AvatarLook?>? = null

    private fun lookFor(ctx: Context, avatar: EntityAvatar): AvatarLook? {
        val dir = java.io.File(ctx.filesDir, "entity/models")
        val stamp = dir.listFiles()?.sumOf { it.lastModified() + it.length() } ?: 0L
        cached?.let { (a, st, l) -> if (a == avatar && st == stamp) return l }
        val t = SystemClock.elapsedRealtime()
        val l = AvatarLook.of(avatar) { name -> pack(ctx, name) }
        if (l?.model != null) SceneHost.current.log("entity: ${avatar.id} model ready in ${SystemClock.elapsedRealtime() - t} ms")
        cached = Triple(avatar, stamp, l)
        return l
    }

    private fun pack(ctx: Context, name: String): ByteArray? {
        // missing or stale: fetched in the background, for the next summon (Mercury meanwhile)
        EntityModels.ensure(name)
        return runCatching { java.io.File(ctx.filesDir, "entity/models/$name.pack").takeIf { it.isFile }?.readBytes() }.getOrNull()
    }

    fun status(): Map<String, Any?> = mapOf("state" to state.id, "avatar" to shown.id, "credit" to look?.credit, "error" to lastError)

    private fun set(s: EntityState) {
        motion.set(s, now())
        state = motion.state
        SceneHost.current.log("entity: ${state.id}")
        tick()
    }

    /**
     * The main thread's frame: the conversation's pose, where it looks, the caption. The god itself is
     * posed on the GL thread ([drive]) for the moment each frame is drawn: posed here at 60 Hz and
     * drawn there at 30 fps, every drawn frame caught the motion at an uneven instant (a step, then a
     * double step), which reads as a tremor (owner 2026-11-07: "Parkinson's").
     */
    private val onFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            ticking = false
            val t = now()
            val p = motion.step(t)
            state = motion.state
            if (!motion.showing) { detach(); return }
            synchronized(lock) {
                if (!ferro) {
                    val seen = head.read()
                    gaze.step(t, (t - gazeT).coerceIn(0.0, 0.1), if (seen) head.x else null, if (seen) head.y else null, Gaze.DIST_M,
                        if (p.lean > 0.2) p.leanAt else Double.NaN)
                }
                gazeT = t
                pose = p
                if (p.beat) pendingBeat = true
                pendingSpray += p.spray
            }
            cap?.step(t, p.presence)
            tick()
        }
    }
    private var gazeT = 0.0

    /** On the GL thread, right before each frame: the god (or Mercury) posed for now, into its frame. */
    private fun drive() = synchronized(lock) {
        val p0 = pose ?: return@synchronized
        val t = now()
        val dt = (t - lastT).coerceIn(0.0, 0.1)
        lastT = t
        val p = if (pendingBeat || pendingSpray > 0 || p0.beat || p0.spray > 0) p0.copy(beat = pendingBeat, spray = pendingSpray) else p0
        pendingBeat = false; pendingSpray = 0
        if (ferro) mercury(p, t, dt)
        else {
            val l = look; val d = drawn
            if (l != null && d != null) { l.step(p, gaze, t, dt, values); d.put(values) }
        }
    }

    /** Mercury ([MercuryLook]) posed for now, into its frame. */
    private fun mercury(p: EntityMotion.Pose, t: Double, dt: Double) {
        val m = merc
        m.step(p, t, dt)
        frame.fade = p.presence; frame.veil = p.veil
        frame.zoom = p.zoom * ZOOM * m.zoom.toFloat()
        frame.cy = CY - m.lift.toFloat()
        frame.put(m.ring, Design.accent(0))
    }

    private fun tick() {
        if (ticking || gl == null) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(onFrame)
    }

    private fun attach(ctx0: Context): Boolean {
        val box = container
        // inside the phone's screen: its views belong to that activity's context
        val ctx = box?.context ?: ctx0
        if (!can(ctx)) { lastError = "no overlay permission"; SceneHost.current.log("entity: no overlay permission"); return false }
        val w = ctx.getSystemService(WindowManager::class.java)
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") w.defaultDisplay.getRealMetrics(dm)
        val boxW = box?.width?.takeIf { it > 0 }
        val s = (boxW ?: maxOf(dm.widthPixels, dm.heightPixels)) / Design.W
        frame.cx = Design.W / 2; frame.cy = CY
        frame.fade = 0f; frame.veil = 0f; frame.zoom = EntityMotion.ZOOM_FROM.toFloat() * ZOOM
        val failing = { main.post { lastError = "avatar frames failing"; set(EntityState.DISMISS) }; Unit }
        val v = GLSurfaceView(ctx).apply {
            setEGLContextClientVersion(3)
            // a rigged god's silhouette is geometry: 4x multisampled (nearly free on the Mali's tiles)
            setEGLConfigChooser(StageConfig(if (drawn?.look?.needsDepth == true) 16 else 0, if (drawn?.look?.model != null) 4 else 0))
            holder.setFormat(PixelFormat.TRANSLUCENT)
            // drawn at the design size, scaled up by the display hardware: on a 1080p panel the shader
            // costs 2.25x less (15 fps at 1080p on p1 with the body lab running) and the projector
            // softens the difference away
            if ((boxW ?: dm.widthPixels) > Design.W) holder.setFixedSize(Design.W.toInt(), Design.H.toInt())
            // over every app on the wall; inside the phone's screen, under its own buttons
            setZOrderOnTop(box == null)
            preserveEGLContextOnPause = false
            val d = drawn
            // a god whose shaders can't be read (a build without them) falls back to Mercury, never a crash
            ferro = d == null
            setRenderer(if (d == null) FerroRenderer(frame, "entity mercury", ::drive, failing)
                else runCatching { AvatarRenderer(ctx, d, failing, ::drive) }.getOrElse { e ->
                    SceneHost.current.caught("entity: ${shown.id} renderer", e); drawn = null; shown = EntityAvatar.MERCURY; ferro = true
                    FerroRenderer(frame, "entity mercury", ::drive, failing)
                })
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        val c = Caption(ctx, s)
        if (box != null) {
            box.addView(v, android.widget.FrameLayout.LayoutParams(-1, -1))
            box.addView(c, android.widget.FrameLayout.LayoutParams(-1, (CAPTION_H * s).toInt(), Gravity.BOTTOM))
            gl = v; cap = c; inside = box; lastError = null
            onStage = true; stageListener?.invoke()
            return true
        }
        return try {
            w.addView(v, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, Gravity.CENTER, "Polyorama entity"))
            w.addView(c, params(WindowManager.LayoutParams.MATCH_PARENT, (CAPTION_H * s).toInt(), Gravity.BOTTOM, "Polyorama entity caption"))
            gl = v; cap = c; wm = w; lastError = null
            onStage = true; stageListener?.invoke()
            true
        } catch (e: Exception) {
            lastError = "overlay refused: ${e.javaClass.simpleName}"
            SceneHost.current.log("entity: overlay refused (${e.javaClass.simpleName}: ${e.message})")
            runCatching { w.removeView(v) }; runCatching { w.removeView(c) }
            false
        }
    }

    private fun params(width: Int, height: Int, g: Int, name: String) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = g; title = name }

    private fun detach() {
        inside?.let { box ->
            gl?.let { it.onPause(); box.removeView(it) }
            cap?.let { box.removeView(it) }
            gl = null; cap = null; inside = null
            if (onStage) { onStage = false; stageListener?.invoke() }
            frame.hide(); drawn?.hide()
            SceneHost.current.log("entity: gone")
            return
        }
        val w = wm ?: return
        gl?.let { it.onPause(); runCatching { w.removeView(it) } }
        cap?.let { runCatching { w.removeView(it) } }
        gl = null; cap = null; wm = null
        if (onStage) { onStage = false; stageListener?.invoke() }
        frame.hide(); drawn?.hide()
        SceneHost.current.log("entity: gone")
    }

    /** The one caption line: crossfades from the old text to the new over [Design.FOCUS_MS]. */
    private class Caption(ctx: Context, val s: Float) : View(ctx) {
        enum class Kind { HEARD, SAYS, TOOL }
        private class Line(val layout: StaticLayout?, var alpha: Float)
        private var cur = Line(null, 0f)
        private var old = Line(null, 0f)
        private var shownText: String? = null
        private var stage = 0f
        private var last = 0.0
        private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)

        fun set(text: String?, kind: Kind) {
            val tx = text?.trim()?.takeIf { it.isNotEmpty() }
            if (tx == shownText) return
            shownText = tx
            old = cur
            cur = Line(tx?.let { layout(it, kind) }, 0f)
        }

        private fun layout(text: String, kind: Kind): StaticLayout {
            val p = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                typeface = light; textSize = Design.LABEL * s
                color = when (kind) { Kind.HEARD -> Design.DIM; Kind.SAYS -> Design.TEXT; Kind.TOOL -> Design.accent(3) }
            }
            val w = ((Design.W - 4 * Design.SAFE) * s).toInt()
            return StaticLayout.Builder.obtain(text, 0, text.length, p, w)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(0f, 1.1f).build()
        }

        fun step(t: Double, presence: Float) {
            val dt = (t - last).coerceIn(0.0, 0.1); last = t
            val k = (1 - exp(-dt / (Design.FOCUS_MS / 1000.0 / 2.5))).toFloat()
            cur.alpha += (1f - cur.alpha) * k
            old.alpha += (0f - old.alpha) * k
            stage = presence
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            for (l in arrayOf(old, cur)) {
                val lay = l.layout ?: continue
                val a = l.alpha * stage
                if (a < 0.01f) continue
                c.save()
                c.translate((width - lay.width) / 2f, height - Design.SAFE * s - lay.height)
                lay.paint.alpha = (255 * a).toInt()
                lay.draw(c)
                c.restore()
            }
        }
    }

    private const val CY = 320f
    private const val ZOOM = 0.8f
    private const val CAPTION_H = 200f
}

/** RGBA8 (+ [depth] bits of depth) with [samples]x multisampling when the GPU has it, else without. */
private class StageConfig(private val depth: Int, private val samples: Int) : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        fun pick(s: Int): EGLConfig? {
            val a = intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, depth, EGL10.EGL_RENDERABLE_TYPE, ES3_BIT,
                EGL10.EGL_SAMPLE_BUFFERS, if (s > 0) 1 else 0, EGL10.EGL_SAMPLES, s, EGL10.EGL_NONE)
            val n = IntArray(1)
            if (!egl.eglChooseConfig(display, a, null, 0, n) || n[0] <= 0) return null
            val cs = arrayOfNulls<EGLConfig>(n[0])
            egl.eglChooseConfig(display, a, cs, n[0], n)
            val v = IntArray(1)
            fun get(c: EGLConfig, k: Int) = if (egl.eglGetConfigAttrib(display, c, k, v)) v[0] else -1
            // exactly 8888 (the list puts deeper colour first)
            return cs.filterNotNull().firstOrNull { get(it, EGL10.EGL_RED_SIZE) == 8 && get(it, EGL10.EGL_ALPHA_SIZE) == 8 } ?: cs[0]
        }
        val msaa = if (samples > 0) pick(samples) else null
        SceneHost.current.log("entity: surface depth $depth, ${if (msaa != null) "${samples}x MSAA" else "no MSAA"}")
        return msaa ?: pick(0) ?: throw IllegalArgumentException("no EGL config")
    }

    companion object { const val ES3_BIT = 0x40 }   // EGL_OPENGL_ES3_BIT_KHR
}
