package io.github.bogdanr.polyorama.agent.entity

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
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.FerroFrame
import io.github.bogdanr.polyorama.agent.launcher.FerroRenderer
import io.github.bogdanr.polyorama.core.entity.AvatarLook
import io.github.bogdanr.polyorama.core.entity.EntityAvatar
import io.github.bogdanr.polyorama.core.entity.Gaze
import io.github.bogdanr.polyorama.core.entity.EntityMotion
import io.github.bogdanr.polyorama.core.entity.EntityState
import io.github.bogdanr.polyorama.core.muse.FerroRing
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.exp

/**
 * The entity's stage (plan entity-v1, E1): centre stage over whatever the wall shows, from the
 * overlay right the volume card and the lamp already use. Two windows over every app:
 * - the avatar: a translucent GL surface that draws the veil (the wall dims to a quarter) and the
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
    // a drawn god: its director, what it shows next, where it looks
    private var look: AvatarLook? = null
    private var drawn: AvatarFrame? = null
    private var values = FloatArray(0)
    private val gaze = Gaze()
    private val head = KinectHead()
    private var lastT = 0.0
    private var ring = FerroRing(1, FerroRing.Look.CHROME, marking = false)
    private var gl: GLSurfaceView? = null
    private var cap: Caption? = null
    private var wm: WindowManager? = null
    private var ticking = false
    private val t0 = SystemClock.elapsedRealtime()
    @Volatile var state: EntityState = EntityState.HIDDEN; private set
    /** True while it is on the stage: the launcher pauses its own GPU work behind the veil (body lab). */
    @Volatile var onStage = false; private set
    /** Called on the main thread when [onStage] changes. */
    var stageListener: (() -> Unit)? = null
    @Volatile private var lastError: String? = null

    private fun now() = (SystemClock.elapsedRealtime() - t0) / 1000.0

    /** May it draw over apps here? */
    fun can(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun summon(ctx: Context, avatar: EntityAvatar = EntityAvatar.MERCURY) = main.post {
        val app = ctx.applicationContext
        // another avatar: only from hidden or leaving (never swapped mid-conversation)
        val away = motion.state == EntityState.HIDDEN || motion.state == EntityState.DISMISS
        if (away && avatar != shown) { detach(); shown = avatar; if (motion.state == EntityState.DISMISS) motion.set(EntityState.HIDDEN, now()) }
        if (motion.state == EntityState.HIDDEN) {
            look = lookFor(app, avatar)?.also { l -> drawn = AvatarFrame(l); values = FloatArray(l.names.size) }
            look?.credit?.let { AgentLog.add("entity: ${avatar.id} is $it") }
            if (look == null) drawn = null
            val l = look
            if (l != null) motion.timing(l.summonS, l.dismissS, l.ritual) else motion.timing(EntityMotion.SUMMON_S, EntityMotion.DISMISS_S, false)
        }
        if (gl == null && !attach(app)) return@post
        if (motion.state == EntityState.HIDDEN) {
            ring = FerroRing((SystemClock.elapsedRealtime() % 100_000).toInt(), FerroRing.Look.CHROME, marking = false)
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
    fun syllable() = main.post { motion.syllable() }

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
        if (l?.model != null) AgentLog.add("entity: ${avatar.id} model ready in ${SystemClock.elapsedRealtime() - t} ms")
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
        AgentLog.add("entity: ${state.id}")
        tick()
    }

    private val onFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            ticking = false
            val t = now()
            val p = motion.step(t)
            state = motion.state
            if (!motion.showing) { detach(); return }
            if (shown == EntityAvatar.MERCURY) {
                if (p.spray > 0) {
                    if (state == EntityState.SUMMON) ring.spray(p.spray, 190.0, 260.0, 17.0) else ring.spray(p.spray, 130.0, 70.0, 10.0)
                }
                if (p.beat) ring.beat(t)
                ring.lean(p.leanAt, p.lean * LEAN_PX)
                ring.update(t, p.breath, p.tension, p.sync, false, 0.0, 0.0)
                frame.fade = p.presence; frame.zoom = p.zoom * ZOOM; frame.veil = p.veil
                frame.put(ring, Design.accent(0))
            } else {
                val l = look; val d = drawn
                if (l != null && d != null) {
                    val dt = (t - lastT).coerceIn(0.0, 0.1)
                    val seen = head.read()
                    gaze.step(t, dt, if (seen) head.x else null, if (seen) head.y else null, Gaze.DIST_M,
                        if (p.lean > 0.2) p.leanAt else Double.NaN)
                    l.step(p, gaze, t, dt, values)
                    d.put(values)
                }
            }
            lastT = t
            cap?.step(t, p.presence)
            tick()
        }
    }

    private fun tick() {
        if (ticking || gl == null) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(onFrame)
    }

    private fun attach(ctx: Context): Boolean {
        if (!can(ctx)) { lastError = "no overlay permission"; AgentLog.add("entity: no overlay permission"); return false }
        val w = ctx.getSystemService(WindowManager::class.java)
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") w.defaultDisplay.getRealMetrics(dm)
        val s = maxOf(dm.widthPixels, dm.heightPixels) / Design.W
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
            if (dm.widthPixels > Design.W) holder.setFixedSize(Design.W.toInt(), Design.H.toInt())
            setZOrderOnTop(true)
            preserveEGLContextOnPause = false
            val d = drawn
            setRenderer(if (d == null) FerroRenderer(frame, "entity mercury", failing) else AvatarRenderer(ctx, d, failing))
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        val c = Caption(ctx, s)
        return try {
            w.addView(v, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, Gravity.CENTER, "Polyorama entity"))
            w.addView(c, params(WindowManager.LayoutParams.MATCH_PARENT, (CAPTION_H * s).toInt(), Gravity.BOTTOM, "Polyorama entity caption"))
            gl = v; cap = c; wm = w; lastError = null
            onStage = true; stageListener?.invoke()
            true
        } catch (e: Exception) {
            lastError = "overlay refused: ${e.javaClass.simpleName}"
            AgentLog.add("entity: overlay refused (${e.javaClass.simpleName}: ${e.message})")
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
        val w = wm ?: return
        gl?.let { it.onPause(); runCatching { w.removeView(it) } }
        cap?.let { runCatching { w.removeView(it) } }
        gl = null; cap = null; wm = null
        if (onStage) { onStage = false; stageListener?.invoke() }
        frame.hide(); drawn?.hide()
        AgentLog.add("entity: gone")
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
    private const val LEAN_PX = 34.0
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
        AgentLog.add("entity: surface depth $depth, ${if (msaa != null) "${samples}x MSAA" else "no MSAA"}")
        return msaa ?: pick(0) ?: throw IllegalArgumentException("no EGL config")
    }

    companion object { const val ES3_BIT = 0x40 }   // EGL_OPENGL_ES3_BIT_KHR
}
