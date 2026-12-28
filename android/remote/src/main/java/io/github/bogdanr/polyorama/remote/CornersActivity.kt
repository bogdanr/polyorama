package io.github.bogdanr.polyorama.remote

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.core.room.CornerPad
import io.github.bogdanr.polyorama.core.room.EdgeAxis
import io.github.bogdanr.polyorama.core.room.Homography
import io.github.bogdanr.polyorama.core.room.Pt
import io.github.bogdanr.polyorama.core.room.Warp
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.util.Locale
import kotlin.math.hypot

/**
 * The picture's corners by hand, the whole phone a trackpad: the eyes are on the wall, where the corner in hand is
 * lit. Touching a quarter of the screen takes that corner; the finger's travel moves it, finely when slow and far
 * when quick ([CornerPad]); the edge of the light holds it, with a tick, and a further pull goes past
 * ([EdgeAxis]). Two fingers move and resize the whole picture. Every change is saved when the finger lifts; Undo
 * takes back one, Back to how it was all of them.
 */
class CornersActivity : Activity() {
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean = RoomKeys.volume(this, e, own = false) || super.dispatchKeyEvent(e)

    companion object {
        private const val UNIT = "unit"; private const val NAME = "name"; private const val ACCENT = "accent"
        fun intent(ctx: Context, unit: String, name: String, accent: Int) =
            Intent(ctx, CornersActivity::class.java).putExtra(UNIT, unit).putExtra(NAME, name).putExtra(ACCENT, accent)
        /** One arrow tap, in panel widths: about two pixels of 1920. */
        private const val NUDGE = 0.001
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var unit: String
    private var accent = 0
    private lateinit var pad: Pad
    private lateinit var status: TextView
    private lateinit var undoButton: View
    private lateinit var backButton: View
    private var closed = false

    // ---- the corners -------------------------------------------------------------------------------
    /** TL, TR, BR, BL of the upright picture on the panel, 0..1; null until the wall answered. */
    private var quad: List<Pt>? = null
    private var first: List<Pt>? = null
    private var wasTuned = false
    private val undo = ArrayDeque<List<Pt>>()
    private var saved: List<Pt>? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Net.keepIn(this)
        unit = intent.getStringExtra(UNIT).orEmpty(); accent = intent.getIntExtra(ACCENT, T.PRIMARY)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.setBackgroundColor(Color.BLACK)
        val root = FrameLayout(this)
        pad = Pad(this)
        root.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val top = K.row(this).apply { setPadding(T.dp(context, 16f), T.dp(context, 10f), T.dp(context, 16f), 0) }
        top.addView(K.button(this, "Done", Glyph.CHECK, K.Style.FILLED, accent) { finish() })
        status = K.text(this, intent.getStringExtra(NAME).orEmpty(), T.LABEL, T.TEXT2)
        top.addView(status, K.margins(K.lp(w = 0, weight = 1f), this, l = 14f, r = 14f))
        undoButton = K.button(this, "Undo", Glyph.UNDO, K.Style.TONAL, T.TEXT) { undo() }
        backButton = K.button(this, "Back to how it was", null, K.Style.TONAL, T.TEXT) { asItWas() }
        top.addView(undoButton, K.margins(K.wrap(), this, r = 8f))
        top.addView(backButton, K.margins(K.wrap(), this, r = 8f))
        top.addView(K.button(this, "Full picture", null, K.Style.TONAL, T.TEXT) { change(Warp.defaultCorners(rotation)); save() })
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val arrows = K.row(this).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, T.dp(context, 14f)) }
        for ((g, d, x, y) in listOf(Arrow(Glyph.CHEVRON_LEFT, "Left", -1, 0), Arrow(Glyph.CHEVRON_UP, "Up", 0, -1), Arrow(Glyph.CHEVRON_DOWN, "Down", 0, 1), Arrow(Glyph.CHEVRON_RIGHT, "Right", 1, 0)))
            arrows.addView(repeatButton(g, d) { nudge(x, y) }, K.margins(LinearLayout.LayoutParams(T.dp(this, 52f), T.dp(this, 52f)), this, l = 5f, r = 5f))
        root.addView(arrows, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setContentView(root)
        immersive()
        buttons()
        load()
    }

    private data class Arrow(val g: Glyph, val desc: String, val dx: Int, val dy: Int)

    override fun onResume() { super.onResume(); keepGrid.run() }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(keepGrid)
        // Whatever is not saved yet lands before the grid goes.
        save()
        Net.post("/api/room/setup?on=0&unit=${enc(unit)}")
    }

    override fun onDestroy() { super.onDestroy(); closed = true; main.removeCallbacksAndMessages(null) }

    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    private fun say(s: String) { status.text = s }

    // ---- reading the wall --------------------------------------------------------------------------
    private var rev = -1L
    private var rotation = 0

    private fun load() {
        Net.get(Net.relay(unit, "/api/projector")) { p ->
            Net.get("/api/room") { room ->
                if (closed) return@get
                if (p == null || room == null) { say("The projector didn't answer"); return@get }
                takeRoom(room)
                val calib = objects(room.optJSONObject("advanced")?.optJSONArray("calibs")).firstOrNull { it.optString("unit_id") == unit }
                wasTuned = calib?.optBoolean("tuned") == true
                // By hand starts from what the wall shows: the hand corners in use, or what the tilt sensor made.
                val now = (if (wasTuned) pin(calib) else tilt(p)) ?: Warp.defaultCorners(rotation)
                quad = now; first = now; saved = now
                pad.invalidate(); buttons()
                say("Touch a quarter of the screen, look at the wall")
            }
        }
    }

    private fun takeRoom(room: JSONObject) {
        rev = room.optLong("rev", rev)
        objects(room.optJSONArray("projectors")).firstOrNull { it.optString("unit_id") == unit }?.let {
            rotation = it.optInt("rotation")
            if (direct == null && !directFailed) direct = Net.wallAt(it.optString("addr"))
        }
    }

    private fun objects(a: org.json.JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) }

    private fun pin(calib: JSONObject?): List<Pt>? {
        val pin = objects(calib?.optJSONArray("pins")).firstOrNull { it.optString("face") == "*" } ?: return null
        val a = pin.optJSONArray("pts") ?: return null
        if (a.length() < 4) return null
        val n = pin.optInt("cols", 1); val last = a.length() - 1
        fun at(i: Int) = a.optJSONArray(i)?.let { Pt(it.optDouble(0), it.optDouble(1)) }
        return listOf(at(0) ?: return null, at(n) ?: return null, at(last) ?: return null, at(last - n) ?: return null)
    }

    private fun tilt(p: JSONObject): List<Pt>? {
        val ks = p.optJSONObject("keystone") ?: return null
        if (ks.optString("follows") != "tilt") return null
        val a = ks.optJSONObject("tilt")?.optJSONArray("corners") ?: return null
        if (a.length() != 4) return null
        return (0 until 4).map { i -> a.optJSONArray(i)?.let { Pt(it.optDouble(0), it.optDouble(1)) } ?: return null }
    }

    // ---- changing it -------------------------------------------------------------------------------

    /** The new corners, on the wall at once. */
    private fun change(q: List<Pt>) {
        if (quad == null) return
        quad = q
        pad.invalidate(); preview()
    }

    /** A gesture starts: Undo comes back to here. */
    private fun mark() { val q = quad ?: return; if (undo.lastOrNull() != q) { undo.addLast(q); while (undo.size > 40) undo.removeFirst() } }

    private fun undo() {
        var q = undo.removeLastOrNull() ?: return
        while (q == quad && undo.isNotEmpty()) q = undo.removeLast()
        change(q); save(); buttons()
    }

    private fun asItWas() {
        val f = first ?: return
        mark(); change(f)
        if (wasTuned) save()
        // It was not by hand before: back to the tilt sensor (or to nothing).
        else { main.removeCallbacks(saveLater); saved = f; room("op=tune&on=0") }
        buttons()
    }

    private fun buttons() {
        fun on(v: View, yes: Boolean) { v.isEnabled = yes; v.alpha = if (yes) 1f else 0.35f }
        on(undoButton, undo.isNotEmpty()); on(backButton, quad != null && quad != first)
    }

    private fun c(q: List<Pt>) = q.joinToString(",") { String.format(Locale.US, "%.4f,%.4f", it.x, it.y) }

    private val saveLater = Runnable { save() }
    private fun save() {
        main.removeCallbacks(saveLater)
        val q = quad ?: return
        if (q == saved) return
        saved = q
        room("op=corners&c=${enc(c(q))}")
        buttons()
    }

    private fun room(args: String, retry: Boolean = true) {
        Net.post("/api/room?$args&unit=${enc(unit)}${if (rev >= 0) "&rev=$rev" else ""}") { r ->
            if (closed && r == null) return@post
            val why = r?.optString("error").orEmpty()
            when {
                r == null -> { say("Not saved: the room didn't answer"); saved = null }
                why.isEmpty() -> takeRoom(r)
                retry && r.has("rev") -> { takeRoom(r); room(args, false) }
                else -> { say("Not saved: $why"); saved = null }
            }
        }
    }

    private var previewBusy = false
    private var previewAgain = false
    private var direct: String? = null
    private var directFailed = false
    /** A wall from before 2026-12-28 shows a drag of one corner only (the whole picture once it is saved). */
    private var oneCorner = false

    /** Straight to its projector, one request at a time, always the newest corners. */
    private fun preview() {
        val q = quad ?: return
        if (previewBusy) { previewAgain = true; return }
        previewBusy = true
        val one = q[pad.corner]
        val path = "/api/room/preview?unit=${enc(unit)}&index=${if (pad.whole) -1 else pad.sel}" +
            (if (oneCorner) String.format(Locale.US, "&x=%.4f&y=%.4f", one.x, one.y) else "&c=${enc(c(q))}")
        val next = { previewBusy = false; if (previewAgain) { previewAgain = false; preview() } }
        val at = direct?.takeIf { !directFailed }
        if (at == null) { Net.post(Net.relay(unit, path)) { next() }; return }
        Net.postAt(at, path) { code, _ ->
            if (code == 0 || code == 401 || code == 403 || code == 404) { directFailed = true; Net.post(Net.relay(unit, path)) { next() } }
            else { if (code == 400) oneCorner = true; next() }
        }
    }

    private val keepGrid = object : Runnable {
        override fun run() {
            if (closed) return
            Net.post("/api/room/setup?on=1&unit=${enc(unit)}&align=1")
            main.postDelayed(this, 30_000)
        }
    }
    /** A shown drag runs out on the wall after 4 s: a finger resting on the glass keeps it. */
    private val keepShown = object : Runnable { override fun run() { preview(); main.postDelayed(this, 1_500) } }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** An arrow: one small step of the corner in hand; it stops on the edge, the next press goes past. True = stopped there. */
    private fun nudge(dx: Int, dy: Int): Boolean {
        val q = quad ?: return true
        val i = pad.corner
        fun step(v: Double, d: Double): Double { val n = v + d; return when { v > 0 && n < 0 -> 0.0; v < 1 && n > 1 -> 1.0; else -> n.coerceIn(-0.5, 1.5) } }
        val p = Pt(step(q[i].x, dx * NUDGE), step(q[i].y, dy * NUDGE * 16 / 9))
        change(q.mapIndexed { k, o -> if (k == i) p else o })
        main.removeCallbacks(saveLater); main.postDelayed(saveLater, 600)
        buttons()
        return (dx != 0 && (p.x == 0.0 || p.x == 1.0)) || (dy != 0 && (p.y == 0.0 || p.y == 1.0))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun repeatButton(g: Glyph, desc: String, step: () -> Boolean): View {
        val b = K.iconButton(this, g, desc, T.TEXT, fill = T.S3, sizeDp = 52f, iconDp = 22f) {}
        val again = object : Runnable {
            override fun run() { if (step()) b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) else main.postDelayed(this, 60) }
        }
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; mark(); step(); main.postDelayed(again, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; main.removeCallbacks(again) }
            }
            true
        }
        return b
    }

    /** The trackpad: the panel and the picture on it in the middle, faint, for the glance down. */
    @SuppressLint("ViewConstructor")
    private inner class Pad(ctx: Context) : View(ctx) {
        /** The corner in hand, in the wall's order: 0 TL, 1 TR, 2 BL, 3 BR of the upright picture. */
        var sel = 0; private set
        /** Two fingers: the whole picture. */
        var whole = false; private set
        /** [sel] in the quad's order (TL, TR, BR, BL). */
        val corner get() = intArrayOf(0, 1, 3, 2)[sel]

        private val mm = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_MM, 1f, resources.displayMetrics).coerceAtLeast(1f)
        private var ax: EdgeAxis? = null
        private var ay: EdgeAxis? = null
        private var lastX = 0f; private var lastY = 0f; private var lastT = 0L
        private var gap = 0f
        private var down = false

        private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = T.TEXT3; strokeWidth = T.dpf(ctx, 1.5f); pathEffect = DashPathEffect(floatArrayOf(T.dpf(ctx, 6f), T.dpf(ctx, 5f)), 0f) }
        private val split = Paint().apply { color = T.alpha(Color.WHITE, 0.10f); strokeWidth = T.dpf(ctx, 1f) }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.alpha(accent, 0.14f) }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accent; strokeWidth = T.dpf(ctx, 2f) }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.TEXT }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accent; strokeWidth = T.dpf(ctx, 3f) }
        private val lit = Paint().apply { color = T.alpha(accent, 0.10f) }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.TEXT2; textAlign = Paint.Align.CENTER; textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics) }

        init { contentDescription = "Trackpad for the picture's corners" }

        /** The screen's quarter for each corner of the upright picture, which may stand turned on the panel. */
        private fun cornerAt(x: Float, y: Float): Int {
            val q = quad ?: return 0
            val cx = q.sumOf { it.x } / 4; val cy = q.sumOf { it.y } / 4
            val right = x > width / 2f; val low = y > height / 2f
            // The corner lying furthest into that quarter of the panel.
            val i = (0 until 4).maxByOrNull { (if (right) 1 else -1) * (q[it].x - cx) * 16 / 9 + (if (low) 1 else -1) * (q[it].y - cy) } ?: 0
            return intArrayOf(0, 1, 3, 2)[i]
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (down && !whole) quad?.get(corner)?.let { p ->
                val l = if (p.x > 0.5) w / 2 else 0f; val t = if (p.y > 0.5) h / 2 else 0f
                c.drawRect(l, t, l + w / 2, t + h / 2, lit)
            }
            c.drawLine(w / 2, 0f, w / 2, h, split); c.drawLine(0f, h / 2, w, h / 2, split)
            val pw = minOf(w * 0.42f, h * 0.42f * 16 / 9); val ph = pw * 9 / 16
            val l = (w - pw) / 2; val t = (h - ph) / 2
            c.drawRect(l, t, l + pw, t + ph, panel)
            val q = quad ?: return
            fun x(p: Pt) = l + p.x.toFloat() * pw
            fun y(p: Pt) = t + p.y.toFloat() * ph
            val path = Path()
            q.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p), y(p)) else path.lineTo(x(p), y(p)) }
            path.close()
            c.drawPath(path, fill); c.drawPath(path, line)
            q.forEachIndexed { i, p ->
                c.drawCircle(x(p), y(p), T.dpf(context, 4f), dot)
                if (whole || i == corner) c.drawCircle(x(p), y(p), T.dpf(context, 10f), ring)
            }
            if (!down) c.drawText("Slow is fine, quick is far · two fingers: the whole picture", w / 2, t - T.dpf(context, 14f), small)
        }

        private fun spread(e: MotionEvent) = if (e.pointerCount < 2) 0f else hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
        private fun midX(e: MotionEvent) = if (e.pointerCount < 2) e.x else (e.getX(0) + e.getX(1)) / 2
        private fun midY(e: MotionEvent) = if (e.pointerCount < 2) e.y else (e.getY(0) + e.getY(1)) / 2

        private fun grab(e: MotionEvent) { lastX = midX(e); lastY = midY(e); lastT = e.eventTime; gap = spread(e) }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val q = quad ?: return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = true; whole = false
                    sel = cornerAt(e.x, e.y)
                    mark(); grab(e)
                    ax = EdgeAxis(q[corner].x); ay = EdgeAxis(q[corner].y)
                    main.removeCallbacks(saveLater); main.removeCallbacks(keepShown)
                    keepShown.run()
                    invalidate()
                }
                MotionEvent.ACTION_POINTER_DOWN -> { whole = true; grab(e); invalidate() }
                // One finger left of two: the picture stays; that finger takes nothing.
                MotionEvent.ACTION_POINTER_UP -> { ax = null; ay = null }
                MotionEvent.ACTION_MOVE -> move(e, q)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    down = false; whole = false
                    main.removeCallbacks(keepShown)
                    if (undo.lastOrNull() == quad) undo.removeLast()
                    save(); buttons(); invalidate()
                }
            }
            return true
        }

        private fun move(e: MotionEvent, q: List<Pt>) {
            val dx = (midX(e) - lastX) / mm.toDouble(); val dy = (midY(e) - lastY) / mm.toDouble()
            val k = CornerPad.gain(dx, dy, e.eventTime - lastT)
            if (whole) {
                if (e.pointerCount < 2) return
                val g = spread(e)
                val scale = if (gap > 0) 1 + (g / gap - 1) * 0.5 else 1.0
                grab(e)
                change(CornerPad.moveAll(q, dx * k, dy * k * 16 / 9, scale))
                return
            }
            val x = ax ?: return; val y = ay ?: return
            grab(e)
            val events = listOf(x.move(dx * k), y.move(dy * k * 16 / 9))
            if (EdgeAxis.Event.HIT in events) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (EdgeAxis.Event.PASSED in events) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); say("Past the edge of the light: that part of the picture is cut off") }
            val next = q.mapIndexed { i, p -> if (i == corner) Pt(x.value, y.value) else p }
            // A folded picture is no picture: the corner waits where the shape still holds.
            if (!Homography.convex(next)) { ax = EdgeAxis(q[corner].x); ay = EdgeAxis(q[corner].y); return }
            change(next)
        }
    }
}
