package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KinectBridge
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import java.util.Locale
import kotlin.concurrent.thread

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = align
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

/**
 * Settings → Kinect (plan kinect-lab v1, phase 4, D7): this unit's depth or IR view on the wall,
 * the people count and the mount, driven by the remote. Frames come from the probe through
 * [KinectBridge] on loopback (4.2), at most [FPS] per second, only while the screen is open.
 *
 *  - ▲ ▼: tilt the Kinect's motor by [TILT_STEP]° (the same UNIT setting as the web UI).
 *  - ◀ ▶: depth / infrared / colour.
 *  - OK: learn the empty room (the view must be empty for ~5 s).
 *  - Back: close (the probe closes the Kinect ~15 s later unless an experiment keeps it on).
 */
class KinectActivity : Activity() {
    private lateinit var board: Board
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var kind = "depth"
    @Volatile private var frame: Bitmap? = null
    @Volatile private var frameErr = ""
    @Volatile private var toast = ""
    @Volatile private var toastUntil = 0L
    private var worker: Thread? = null

    private val bridge: KinectBridge? get() = AgentService.instance?.let { s -> runCatching { s.kinect }.getOrNull() }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        kind = savedInstanceState?.getString("kind") ?: "depth"
        board = Board(this)
        setContentView(board)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("kind", kind)
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this) // the phone's D-pad drives this screen while it is in front
        running = true
        worker = thread(name = "kinect-view", isDaemon = true) { pump() }
    }

    override fun onPause() {
        KeyBus.detach(this)
        running = false
        worker?.interrupt()
        worker = null
        super.onPause()
    }

    /** Fetches frames while the screen is open; decoding stays off the UI thread. */
    private fun pump() {
        while (running) {
            val t0 = System.currentTimeMillis()
            val b = bridge
            if (b == null) {
                frameErr = getString(R.string.kinect_st_no_probe)
            } else if (b.enabled) {
                val r = b.frame(kind, 320, 75, overlay = true)
                if (r.ok && r.type.startsWith("image/")) {
                    BitmapFactory.decodeByteArray(r.body, 0, r.body.size)?.let { frame = it; frameErr = "" }
                } else {
                    frameErr = r.text.trim().take(160).ifEmpty { "HTTP ${r.code}" }
                }
            } else {
                frame = null
                frameErr = getString(R.string.kinect_st_disabled)
            }
            ui.post { board.invalidate() }
            val wait = 1000L / FPS - (System.currentTimeMillis() - t0)
            try { Thread.sleep(if (frameErr.isEmpty()) wait.coerceAtLeast(50) else 1500) } catch (_: InterruptedException) { return }
        }
    }

    private fun say(s: String) {
        toast = s
        toastUntil = System.currentTimeMillis() + 4000
        ui.post { board.invalidate() }
    }

    private fun tilt(d: Int) {
        val b = bridge ?: return
        val now = b.value("kinect_tilt")?.toIntOrNull() ?: 0
        val next = (now + d * TILT_STEP).coerceIn(-27, 27)
        if (next == now) return
        thread(name = "kinect-tilt") {
            val err = b.apply("kinect_tilt", next.toString())
            say(err ?: "${getString(R.string.cs_kinect_tilt)} $next°")
        }
    }

    private fun learn() {
        val b = bridge ?: return
        say(getString(R.string.kinect_learn_hint))
        thread(name = "kinect-learn") {
            val r = b.learn()
            if (!r.ok) say(r.text.trim().take(120))
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = e.keyCode
        val ours = k in KEYS
        if (e.action != KeyEvent.ACTION_DOWN) return ours || super.dispatchKeyEvent(e)
        when (k) {
            KeyEvent.KEYCODE_DPAD_UP -> tilt(1)
            KeyEvent.KEYCODE_DPAD_DOWN -> tilt(-1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val order = listOf("depth", "ir", "rgb")
                kind = order[Math.floorMod(order.indexOf(kind) + if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1, order.size)]
                board.invalidate()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (e.repeatCount == 0) learn()
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    private inner class Board(ctx: Context) : View(ctx) {
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pLabel = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pValue = paint(Design.LABEL, Design.TEXT, "sans-serif")
        private val pBig = paint(96f, Design.TEXT, "sans-serif-light")
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pInfo = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.RIGHT)
        private val pBadge = paint(Design.BODY * 0.8f, Color.WHITE, "sans-serif")
        private val pWait = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pImg = Paint(Paint.FILTER_BITMAP_FLAG)
        private val pEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Design.withAlpha(Design.DIM, 0.6f) }
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        private fun statusText(s: String): String {
            val id = resources.getIdentifier("kinect_st_$s", "string", packageName)
            return if (id != 0) getString(id) else s
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            val wall = AgentService.instance?.cluster?.prefs?.wall ?: 0
            c.drawText(getString(R.string.kinect_title), left, 112f, pTitle)
            pFill.color = Design.accent(wall)
            c.drawRect(left, 132f, left + 56f, 136f, pFill)

            val b = bridge
            val st = b?.state
            val status = b?.status ?: "no_probe"
            c.drawText("${statusText(status)}  ·  ${getString(when (kind) { "ir" -> R.string.kinect_view_ir; "rgb" -> R.string.kinect_view_rgb; else -> R.string.kinect_view_depth })}",
                right, 112f, pInfo)

            // The view: 4:3, left part of the board.
            val top = 170f
            val bottom = Design.H - Design.SAFE - 70f
            val h = bottom - top
            val w = h * 4f / 3f
            r.set(left, top, left + w, bottom)
            val f = frame
            if (f != null && frameErr.isEmpty()) {
                c.drawBitmap(f, null, r, pImg)
                // "Camera active" mark, as in the web UI.
                pFill.color = Design.withAlpha(Color.BLACK, 0.6f)
                c.drawRoundRect(RectF(r.left + 12f, r.top + 12f, r.left + 250f, r.top + 52f), 20f, 20f, pFill)
                pFill.color = Color.rgb(0xFF, 0x5A, 0x4A)
                c.drawCircle(r.left + 34f, r.top + 32f, 7f, pFill)
                c.drawText(getString(R.string.kinect_live), r.left + 50f, r.top + 40f, pBadge)
            } else {
                c.drawRoundRect(r, 12f, 12f, pEdge)
                val msg = if (status == "blocked") getString(R.string.kinect_blocked_title)
                    else frameErr.ifEmpty { getString(R.string.kinect_waiting) }
                c.drawText(msg.take(60), r.centerX(), r.centerY(), pWait)
            }

            // The side: people, mount, health.
            val sx = r.right + 48f
            var y = top + 30f
            val people = st?.optJSONObject("people")
            c.drawText(getString(R.string.kinect_people), sx, y, pLabel); y += 96f
            c.drawText(people?.let { "${it.optInt("count")}" } ?: "–", sx, y, pBig); y += 36f
            people?.optString("background")?.takeIf { it.isNotEmpty() }?.let { bg ->
                val id = resources.getIdentifier("kinect_bg_$bg", "string", packageName)
                if (id != 0) c.drawText(getString(id), sx, y, pLabel)
            }
            y += 60f
            val m = st?.optJSONObject("mount")
            c.drawText(getString(R.string.kinect_mount), sx, y, pLabel); y += 44f
            val tilt = b?.value("kinect_tilt") ?: "0"
            val pitch = m?.let { String.format(Locale.US, "%.1f°", it.optDouble("pitch_deg")) } ?: "–"
            c.drawText("${getString(R.string.cs_kinect_tilt)} $tilt°  ·  ${getString(R.string.kinect_pitch)} $pitch", sx, y, pValue); y += 44f
            val mh = people?.optDouble("mount_h_m", 0.0) ?: 0.0
            if (mh > 0.5) { c.drawText("${getString(R.string.kinect_mount_h)} ${String.format(Locale.US, "%.2f m", mh)}", sx, y, pLabel); y += 44f }
            y += 30f
            c.drawText(getString(R.string.kinect_health), sx, y, pLabel); y += 44f
            if (st != null) {
                c.drawText(String.format(Locale.US, "%.0f fps  ·  CPU %.0f %%", st.optDouble("depth_fps", 0.0), st.optDouble("cpu_pct", 0.0)), sx, y, pValue)
            }

            val now = System.currentTimeMillis()
            if (now < toastUntil) c.drawText(toast, right, Design.H - Design.SAFE - 56f, pInfo)
            c.drawText(getString(R.string.kinect_remote_hint), left, Design.H - Design.SAFE - 16f, pHint)
        }
    }

    private companion object {
        const val FPS = 4
        const val TILT_STEP = 3
        val KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        )
    }
}
