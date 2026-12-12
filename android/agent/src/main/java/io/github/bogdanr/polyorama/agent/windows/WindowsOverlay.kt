package io.github.bogdanr.polyorama.agent.windows

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.Windows
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * A camera over whatever the wall shows, for a few seconds (plan camera-windows v1, owner 2026-12-12: "Home Assistant
 * trebuie să poată afișa o cameră peste orice. Inclusiv youtube și plex ... overlay la camere timp de 10s și apoi te
 * întorci la ce era înainte"). Nothing underneath stops or restarts: it is a window above every app, click-through
 * (the remote keeps the app below), drawn as a monitor in the middle of the wall. The NVR's last still shows at once;
 * the live picture takes over when its first frame comes.
 *
 * Its sound plays through this projector, unless the Windows scene's sound is off in the menu; while it plays the
 * app below is asked to pause (transient audio focus: YouTube and Plex pause and go on by themselves). It never
 * touches the lamp: Home Assistant decides whether a wall lights. Main thread only inside.
 */
object WindowsOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private var box: FrameLayout? = null
    private var video: TextureView? = null
    private var still: ImageView? = null
    private var chrome: Chrome? = null
    private var feed: LiveFeed? = null
    private var focus: AudioFocusRequest? = null
    private var size = 0.8
    private var failed = false
    private val hide = Runnable { hideNow("time") }
    private val tick = object : Runnable { override fun run() { chrome?.invalidate(); if (root?.visibility == View.VISIBLE) main.postDelayed(this, 10_000) } }

    /** What it shows now (a source id), and until when (elapsed ms); null = nothing. For `GET /api/windows`. */
    @Volatile var showing: String? = null; private set
    @Volatile var untilMs = 0L; private set
    /** The overlay's player, for `GET /api/windows`. */
    val player: LiveFeed? get() = feed

    fun can(ctx: Context) = !failed && Settings.canDrawOverlays(ctx)

    /** [src] over everything for [seconds], [sizeFrac] of the wall's width, at [volume] (0 = silent). Any thread. */
    fun show(ctx: Context, src: Source, seconds: Int, sizeFrac: Double, volume: Float) {
        val app = ctx.applicationContext
        showing = src.id
        untilMs = SystemClock.elapsedRealtime() + seconds * 1000L
        main.post {
            val r = root ?: attach(app) ?: return@post
            main.removeCallbacks(hide)
            size = sizeFrac.coerceIn(0.3, 1.0)
            // A camera without sound (or the menu's sound off) never asks the app below to pause.
            val v = if (src.sound) volume else 0f
            if (feed?.source != src) play(app, src, v) else feed?.volume(v)
            if (v <= 0f) dropFocus(app)
            chrome?.set(src.name)
            fit()
            if (r.visibility != View.VISIBLE || r.alpha < 1f) {
                r.visibility = View.VISIBLE
                r.animate().cancel()
                r.animate().alpha(1f).setDuration(Design.FOCUS_MS).start()
            }
            main.removeCallbacks(tick); main.post(tick)
            main.postDelayed(hide, seconds * 1000L)
        }
    }

    fun hide() = main.post { hideNow("asked") }

    private fun hideNow(why: String) {
        val r = root ?: return
        main.removeCallbacks(hide)
        showing = null; untilMs = 0L
        r.animate().cancel()
        r.animate().alpha(0f).setDuration(Design.PAGE_MS).withEndAction {
            r.visibility = View.GONE
            feed?.close(); feed = null
            still?.setImageDrawable(null)
            dropFocus(r.context)
        }.start()
        AgentLog.add("windows: camera overlay hidden ($why)")
    }

    private fun play(ctx: Context, src: Source, volume: Float) {
        feed?.close()
        val v = video ?: return
        still?.let { s -> s.setImageDrawable(null); s.alpha = 1f; s.visibility = View.VISIBLE }
        val f = LiveFeed(ctx, src, main = false, looper = Looper.getMainLooper())
        f.onFirstFrame = { still?.animate()?.alpha(0f)?.setDuration(Design.FOCUS_MS)?.start() }
        f.onSize = { _, _ -> fit() }
        // The app below is asked to pause only while the camera's sound really plays (its stream has sound).
        f.onAudio = { on -> if (on && volume > 0f) takeFocus(ctx) else dropFocus(ctx) }
        f.volume(volume)
        feed = f
        f.start(v)
        if (src.still.isNotEmpty()) thread(name = "windows-still", isDaemon = true) {
            val bmp = fetchStill(src.still) ?: return@thread
            main.post { if (feed === f && !f.showing) still?.setImageBitmap(bmp) }
        }
        AgentLog.add("windows: camera overlay ${src.id} (${Windows.redact(src.url)})")
    }

    /** The box: [size] of the wall's width at the picture's shape (16:9 until it is known), at most 90 % of its height. */
    private fun fit() {
        val r = root ?: return
        val b = box ?: return
        val sw = r.width.takeIf { it > 0 } ?: r.resources.displayMetrics.widthPixels
        val sh = r.height.takeIf { it > 0 } ?: r.resources.displayMetrics.heightPixels
        val f = feed
        val aspect = if (f != null && f.videoW > 0 && f.videoH > 0) f.videoW.toDouble() / f.videoH else 16.0 / 9.0
        var w = sw * size
        var h = w / aspect
        if (h > sh * 0.9) { h = sh * 0.9; w = h * aspect }
        val lp = b.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w.toInt() || lp.height != h.toInt()) { lp.width = w.toInt(); lp.height = h.toInt(); b.layoutParams = lp }
    }

    private fun attach(ctx: Context): FrameLayout? {
        if (!can(ctx)) { AgentLog.add("windows: no permission to draw over apps: the camera overlay cannot show"); return null }
        val r = FrameLayout(ctx).apply { visibility = View.GONE; alpha = 0f }
        val b = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK) }
        val v = TextureView(ctx)
        val s = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val dm = ctx.resources.displayMetrics
        val c = Chrome(ctx, maxOf(dm.widthPixels, dm.heightPixels) / Design.W)
        val fill = { FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT) }
        b.addView(v, fill()); b.addView(s, fill()); b.addView(c, fill())
        r.addView(b, FrameLayout.LayoutParams((dm.widthPixels * size).toInt(), (dm.widthPixels * size * 9 / 16).toInt(), Gravity.CENTER))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Click-through and never focused: the app below keeps the remote.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Polyorama camera" }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(r, lp)
            root = r; box = b; video = v; still = s; chrome = c
            r.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
            r
        } catch (e: Exception) {
            failed = true
            AgentLog.add("windows: overlay refused (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }

    // ---- sound -----------------------------------------------------------------------------------------------------

    private fun takeFocus(ctx: Context) {
        if (focus != null) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { }
            .build()
        val got = am.requestAudioFocus(req)
        focus = req
        if (got != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) AgentLog.add("windows: the overlay's sound did not get audio focus ($got)")
    }

    private fun dropFocus(ctx: Context) {
        val f = focus ?: return
        focus = null
        ctx.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(f)
    }

    private fun fetchStill(url: String): Bitmap? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 2500; c.readTimeout = 3000
        c.setRequestProperty("User-Agent", LiveFeed.UA)
        try { if (c.responseCode == 200) c.inputStream.use { BitmapFactory.decodeStream(it) } else null } finally { c.disconnect() }
    } catch (e: Exception) { null }

    /** The monitor round the picture: its line, the camera's name with the red live dot, the time. */
    private class Chrome(ctx: Context, val s: Float) : View(ctx) {
        private var name = ""
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Design.TEXT; strokeWidth = Design.STROKE * s }
        private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; alpha = 215 }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.TEXT; textSize = Design.BODY * s; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.ALERT }
        private val r = RectF()

        fun set(n: String) { if (n != name) { name = n; invalidate() } }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val half = line.strokeWidth / 2
            c.drawRect(half, half, w - half, h - half, line)
            val pad = 18 * s; val inner = 16 * s
            val ch = text.textSize * 1.25f + 20 * s
            // Bottom left: the red dot and the camera's name.
            val tw = text.measureText(name)
            val dotR = text.textSize * 0.22f
            r.set(pad, h - pad - ch, pad + inner * 2 + dotR * 2 + 10 * s + tw, h - pad)
            c.drawRoundRect(r, 10 * s, 10 * s, chip)
            c.drawCircle(r.left + inner + dotR, r.centerY(), dotR, dot)
            c.drawText(name, r.left + inner + dotR * 2 + 10 * s, r.centerY() + text.textSize * 0.36f, text)
            // Top right: the time.
            val hhmm = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())
            val cw = text.measureText(hhmm) + inner * 2
            r.set(w - pad - cw, pad, w - pad, pad + ch)
            c.drawRoundRect(r, 10 * s, 10 * s, chip)
            c.drawText(hhmm, r.left + inner, r.centerY() + text.textSize * 0.36f, text)
        }
    }
}
