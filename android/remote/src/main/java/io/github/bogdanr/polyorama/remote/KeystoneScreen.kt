package io.github.bogdanr.polyorama.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.util.Locale

/**
 * Settings › Projectors › Keystone on the phone (owner 2026-11-27: "a much better UX"). One place,
 * three ways, instead of an Auto keystone switch, "Correct keystone" and "Keystone off":
 *
 *   Automatic   the tilt sensor squares the picture after every move (`auto_keystone`, the wall's sync)
 *   By hand     the picture's four corners on the panel, dragged or nudged; the walls show the
 *               alignment grid while this is open and the projector follows live (the same
 *               whole-picture pin as the web's Room › Setup › Align: `POST /api/room op=corner`)
 *   Off         flat corners, nothing follows the sensor (`POST /api/keystone/off`)
 *
 * Which one is on is read back from the wall: a fine-tuned whole picture = By hand, else the auto
 * switch. Nothing here touches the tilt sensor's zero point.
 */
class KeystoneScreen(
    private val act: MainActivity,
    private val unit: String,
    private val wallName: String,
    private val accent: Int,
) {
    private val main = Handler(Looper.getMainLooper())
    private val sheet = Sheet(act, "Keystone", wallName)
    private val modeBox = K.col(act)
    private val body = K.col(act)
    /** Auto align / Auto focus (CH4): only on a projector whose camera can run them. */
    private val camBox = K.col(act)
    private var mode = ""          // "" until the wall answered
    private var busy = false
    private var rev = -1L
    private var rotation = 0
    private var model = ""
    private var aligning = false
    private var closed = false
    private lateinit var board: Board

    fun show() {
        sheet.content.addView(modeBox)
        sheet.content.addView(body, K.margins(K.lp(), act, t = 14f))
        sheet.content.addView(camBox, K.margins(K.lp(), act, t = 18f))
        sheet.onDismiss = { closed = true; grid(false); main.removeCallbacksAndMessages(null) }
        body.addView(K.text(act, "Reading the projector…", T.BODY, T.TEXT2))
        sheet.show()
        load()
    }

    // ---- reading the wall --------------------------------------------------------------------------

    private fun load() {
        Net.get(Net.relay(unit, "/api/projector")) { p ->
            if (closed) return@get
            Net.get("/api/room") { room ->
                if (closed) return@get
                if (p == null || room == null) {
                    body.removeAllViews()
                    body.addView(K.text(act, "The projector didn't answer.", T.BODY, T.ALERT))
                    return@get
                }
                val ks = p.optJSONObject("keystone")
                model = ks?.optString("model").orEmpty()
                takeRoom(room)
                mode = when {
                    calib(room)?.optBoolean("tuned") == true -> "hand"
                    ks?.optBoolean("auto") == true -> "auto"
                    else -> "off"
                }
                render(ks)
                cameraButtons()
            }
        }
    }

    /**
     * The projector camera's two runs (owner 2026-12-10: on the phone and the wall too, only where there is a
     * camera). Asked of the wall each time: a projector without one says why not, and nothing is shown.
     */
    private fun cameraButtons() {
        Net.get(Net.relay(unit, "/api/align/auto")) { a ->
            Net.get(Net.relay(unit, "/api/focus/auto")) { f ->
                if (closed) return@get
                camBox.removeAllViews()
                val align = a?.optBoolean("available") == true
                val focus = f?.optBoolean("available") == true
                if (!align && !focus) return@get
                camBox.addView(K.text(act, "With the projector's camera · keep out of the picture for a few seconds", T.CAPTION, T.TEXT2))
                val r = K.row(act)
                if (align) r.addView(K.button(act, "Auto align", style = K.Style.TONAL, accent = accent) { autoAlign() }, K.lp(w = 0, weight = 1f))
                if (focus) r.addView(K.button(act, "Auto focus", style = K.Style.TONAL, accent = accent) { autoFocus() },
                    K.margins(K.lp(w = 0, weight = 1f), act, l = if (align) 10f else 0f))
                camBox.addView(r, K.margins(K.lp(), act, t = 8f))
            }
        }
    }

    /** Takes seconds (measures, then writes the alignment): straight to the wall, with time to answer. */
    private fun autoAlign() {
        act.say("Aligning…")
        val at = direct?.takeIf { !directFailed }
        Thread {
            fun relayed() = Net.execAt(Net.base, "POST", Net.relay(unit, "/api/align/auto"), readMs = 90_000)
            // The wall refusing this phone's token directly (401/403) or an old build (404): through the paired wall.
            val (code, r) = if (at != null) Net.execAt(at, "POST", "/api/align/auto", readMs = 90_000).let { if (it.first in setOf(401, 403, 404)) relayed() else it }
                else relayed()
            main.post {
                if (closed) return@post
                val why = r?.optString("error", "").orEmpty()
                when {
                    code == 0 || r == null -> act.say("The projector didn't answer", alert = true)
                    why.isNotEmpty() -> act.say(why, alert = true)
                    else -> { act.say("Aligned"); load() }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun autoFocus() {
        Net.post(Net.relay(unit, "/api/focus/auto")) { r ->
            val why = r?.optString("error", "").orEmpty()
            when {
                r == null -> act.say("The projector didn't answer", alert = true)
                why.isNotEmpty() -> act.say(why, alert = true)
                else -> act.say("Focusing: a pattern shows for a few seconds")
            }
        }
    }

    private fun takeRoom(room: JSONObject) {
        rev = room.optLong("rev", rev)
        val ps = room.optJSONArray("projectors")
        for (i in 0 until (ps?.length() ?: 0)) ps?.optJSONObject(i)?.takeIf { it.optString("unit_id") == unit }?.let {
            rotation = it.optInt("rotation")
            if (direct == null && !directFailed) direct = Net.wallAt(it.optString("addr"))
        }
        if (::board.isInitialized) board.set(corners(room))
    }

    private fun calib(room: JSONObject): JSONObject? {
        val a = room.optJSONObject("advanced")?.optJSONArray("calibs") ?: return null
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("unit_id") == unit }
    }

    /** The whole picture's corners on the panel in pin order (TL, TR, BL, BR), 0..1. */
    private fun corners(room: JSONObject): Array<DoubleArray> {
        val pin = calib(room)?.optJSONArray("pins")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("face") == "*" } }
        val pts = pin?.optJSONArray("pts")
        if (pin == null || pts == null || pts.length() < 4) {
            // Where the upright picture's corners land (core Warp.defaultCorners), in pin order.
            val d = when (rotation) {
                90 -> arrayOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(1.0, 1.0), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 0.0))
                270 -> arrayOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(1.0, 1.0))
                else -> arrayOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(1.0, 1.0), doubleArrayOf(0.0, 1.0))
            }
            return arrayOf(d[0], d[1], d[3], d[2])
        }
        val n = pin.optInt("cols", 1)
        val last = pts.length() - 1
        fun at(i: Int) = pts.optJSONArray(i)?.let { doubleArrayOf(it.optDouble(0), it.optDouble(1)) } ?: doubleArrayOf(0.0, 0.0)
        return arrayOf(at(0), at(n), at(last - n), at(last))
    }

    // ---- the screen ----------------------------------------------------------------------------------

    private fun render(ks: JSONObject?) {
        modeBox.removeAllViews()
        modeBox.addView(K.segmented(act, listOf("auto" to "Automatic", "hand" to "By hand", "off" to "Off"), mode, accent) { m -> choose(m) })
        body.removeAllViews()
        when (mode) {
            "auto" -> {
                body.addView(K.text(act, "The tilt sensor squares the picture by itself every time the projector is moved.", T.BODY, T.TEXT2))
                val t = ks?.optJSONObject("tilt")
                val pitch = t?.optDouble("pitch", Double.NaN) ?: Double.NaN
                val roll = t?.optDouble("roll", Double.NaN) ?: Double.NaN
                if (!pitch.isNaN()) body.addView(K.text(act, tiltWords(pitch, roll), T.BODY, T.TEXT),
                    K.margins(K.lp(), act, t = 12f))
                if (ks?.optBoolean("oem_auto") == true) body.addView(K.text(act,
                    "The projector's own auto keystone is on in its menu, so it does the correcting.", T.CAPTION, T.TEXT2),
                    K.margins(K.lp(), act, t = 10f))
                body.addView(K.text(act, "Not quite right on this wall? Choose By hand and move the corners.", T.CAPTION, T.TEXT3),
                    K.margins(K.lp(), act, t = 12f))
            }
            "hand" -> renderHand()
            "off" -> body.addView(K.text(act,
                "No correction: the picture is the projector's full rectangle. Moving the projector changes nothing.", T.BODY, T.TEXT2))
        }
        grid(mode == "hand")
    }

    private fun tiltWords(pitch: Double, roll: Double): String {
        fun f(v: Double) = String.format(Locale.US, "%.1f°", Math.abs(v))
        val up = when { Math.abs(pitch) < 0.3 -> "level"; pitch > 0 -> "tilted ${f(pitch)} up"; else -> "tilted ${f(pitch)} down" }
        val side = if (roll.isNaN() || Math.abs(roll) < 0.3) "" else ", leaning ${f(roll)} to the ${if (roll > 0) "right" else "left"}"
        return "Now: $up$side."
    }

    private fun renderHand() {
        board = Board(act, accent, onPreview = { i, x, y -> preview(i, x, y) }, onSave = { i, x, y -> saveCorner(i, x, y) })
        Net.get("/api/room") { r -> if (r != null && !closed) takeRoom(r) }
        body.addView(K.text(act, "Drag a corner, or nudge it with the small arrows beside it (hold to keep moving). The walls show the alignment grid while this is open.",
            T.CAPTION, T.TEXT2), K.margins(K.lp(), act, b = 10f))
        body.addView(board, K.lp(h = T.dp(act, 240f)))
        val pad = K.row(act).apply { gravity = Gravity.CENTER }
        fun nudge(g: Glyph, desc: String, dx: Int, dy: Int) = repeatButton(g, desc) { board.nudge(dx * NUDGE, dy * NUDGE) }
        pad.addView(nudge(Glyph.CHEVRON_LEFT, "Left", -1, 0))
        pad.addView(K.col(act).apply {
            addView(nudge(Glyph.CHEVRON_UP, "Up", 0, -1))
            addView(nudge(Glyph.CHEVRON_DOWN, "Down", 0, 1), K.margins(K.wrap(), act, t = 8f))
        }, K.margins(K.wrap(), act, l = 12f, r = 12f))
        pad.addView(nudge(Glyph.CHEVRON_RIGHT, "Right", 1, 0))
        body.addView(pad, K.margins(K.lp(), act, t = 14f))
        body.addView(K.button(act, "Square again", Glyph.UNDO, K.Style.TONAL, accent = T.TEXT) {
            room("op=corners_reset") { act.say("The picture is square again") }
        }, K.margins(K.lp(), act, t = 16f))
    }

    /** A round arrow that repeats while held: one tap = one small step, holding keeps moving. */
    @SuppressLint("ClickableViewAccessibility")
    private fun repeatButton(g: Glyph, desc: String, step: () -> Unit): View {
        val b = K.iconButton(act, g, desc, T.TEXT, fill = T.S3, sizeDp = 52f, iconDp = 22f) {}
        val again = object : Runnable { override fun run() { step(); main.postDelayed(this, 70) } }
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; step(); main.postDelayed(again, 400); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; main.removeCallbacks(again); true }
                else -> true
            }
        }
        return b
    }

    // ---- changing it -------------------------------------------------------------------------------

    private fun choose(m: String) {
        if (m == mode || busy) return
        busy = true
        val from = mode
        mode = m
        fun done(why: String?) {
            busy = false
            if (closed) return
            if (why != null) { act.say(why, alert = true); mode = from }
            load()
        }
        when (m) {
            // The hand corners are kept (turned off), so By hand brings them back.
            "auto" -> room("op=tune&on=0", quiet = true) {
                Net.post(Net.relay(unit, "/api/settings?auto_keystone=true")) { r ->
                    r?.optString("error")?.takeIf { it.isNotEmpty() }?.let { return@post done(it) }
                    Net.post(Net.relay(unit, "/api/keystone/correct")) { done(null) }
                }
            }
            "hand" -> room("op=tune&on=1") { done(null) }
            else -> room("op=tune&on=0", quiet = true) {
                Net.post(Net.relay(unit, "/api/keystone/off")) { r -> done(r?.optString("error")?.takeIf { it.isNotEmpty() }) }
            }
        }
    }

    /**
     * One room edit for this projector. A stale revision is retried once with the one the wall
     * sends back; an open picture-adjustment session on the web is said, not overridden.
     */
    private fun room(args: String, quiet: Boolean = false, retry: Boolean = true, ok: () -> Unit) {
        Net.post("/api/room?$args&unit=${enc(unit)}${if (rev >= 0) "&rev=$rev" else ""}") { r ->
            if (closed) return@post
            val why = r?.optString("error").orEmpty()
            when {
                r == null -> { act.say("The room didn't answer", alert = true); busy = false }
                why.isEmpty() -> { takeRoom(r); ok() }
                r.optString("code") == "active_session" -> {
                    act.say("A picture adjustment is open on the web page: finish it there first", alert = true); busy = false; load()
                }
                retry && r.has("rev") -> { takeRoom(r); room(args, quiet, false, ok) }
                // Turning off a hand alignment that isn't there is fine.
                quiet && why.contains("not fine-tuned") -> ok()
                else -> { act.say(why, alert = true); busy = false; load() }
            }
        }
    }

    private var previewBusy = false
    private var previewNext: Triple<Int, Double, Double>? = null
    /** This projector's own address: a drag step goes straight there (through the paired wall it crossed the Wi-Fi twice). */
    private var direct: String? = null
    private var directFailed = false

    /** A corner being moved, shown on its projector at once and unsaved; the newest always lands. */
    private fun preview(i: Int, x: Double, y: Double) {
        if (previewBusy) { previewNext = Triple(i, x, y); return }
        previewBusy = true
        val path = "/api/room/preview?unit=${enc(unit)}&index=$i&x=${f4(x)}&y=${f4(y)}"
        val next = {
            previewBusy = false
            previewNext?.let { (a, b, c) -> previewNext = null; preview(a, b, c) }
        }
        val at = direct?.takeIf { !directFailed }
        if (at == null) { Net.post(Net.relay(unit, path)) { next() }; return }
        Net.postAt(at, path) { code, _ ->
            // Not reachable from the phone, or an older build there: the relay from now on.
            if (code == 0 || code == 401 || code == 403 || code == 404) { directFailed = true; Net.post(Net.relay(unit, path)) { next() } }
            else next()
        }
    }

    private var saveWant: Triple<Int, Double, Double>? = null
    private val saveLater = Runnable { saveWant?.let { (i, x, y) -> saveWant = null; room("op=corner&index=$i&x=${f4(x)}&y=${f4(y)}") {} } }

    /** Saved once the corner rests (a drag let go, or the arrows released for a moment). */
    private fun saveCorner(i: Int, x: Double, y: Double) {
        saveWant = Triple(i, x, y)
        main.removeCallbacks(saveLater)
        main.postDelayed(saveLater, 500)
    }

    /** The walls show the alignment grid while By hand is open (renewed: the wall drops it after 45 s). */
    private val keepGrid = object : Runnable {
        override fun run() {
            if (closed || !aligning) return
            Net.post("/api/room/setup?on=1&unit=${enc(unit)}&align=1")
            main.postDelayed(this, 30_000)
        }
    }

    private fun grid(on: Boolean) {
        if (on == aligning) return
        aligning = on
        main.removeCallbacks(keepGrid)
        if (on) keepGrid.run()
        else {
            // Whatever the drag left unsaved lands first.
            main.removeCallbacks(saveLater); saveLater.run()
            Net.post("/api/room/setup?on=0&unit=${enc(unit)}")
        }
    }

    private fun f4(v: Double) = String.format(Locale.US, "%.4f", v)
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    companion object {
        /** One arrow tap, in panel widths (about 2-4 pixels of the projector's panel). */
        const val NUDGE = 0.002
    }

    /**
     * The projector's panel (16:9, with a margin: corners may go a little outside it) and the
     * picture's four corners on it. Touch picks the nearest corner and moves it by the finger's
     * travel (not to the finger), so a small correction stays small. Beside each corner, on the
     * picture's side, four small arrows nudge that corner one step, repeating while held (owner
     * 2026-11-28: "buttons on the corners where I could do fine adjustments").
     */
    @SuppressLint("ViewConstructor")
    private class Board(
        ctx: Context,
        private val accent: Int,
        private val onPreview: (Int, Double, Double) -> Unit,
        private val onSave: (Int, Double, Double) -> Unit,
    ) : View(ctx) {
        private var pts = Array(4) { DoubleArray(2) }
        private var sel = 0
        private var dragging = false
        private var lastX = 0f
        private var lastY = 0f
        private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = T.TEXT3; strokeWidth = T.dpf(ctx, 1.5f); pathEffect = android.graphics.DashPathEffect(floatArrayOf(T.dpf(ctx, 6f), T.dpf(ctx, 5f)), 0f) }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = T.alpha(accent, 0.14f) }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accent; strokeWidth = T.dpf(ctx, 2f) }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = T.TEXT }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accent; strokeWidth = T.dpf(ctx, 3f) }
        private val bg = K.surface(ctx, T.S2, T.R_MEDIUM)

        private val padFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = T.alpha(accent, 0.28f) }
        private val padOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = accent }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = T.TEXT }
        /** The arrow being held: corner, dx, dy. */
        private var held: Triple<Int, Int, Int>? = null
        private val again = object : Runnable {
            override fun run() { held?.let { (_, dx, dy) -> nudge(dx * NUDGE, dy * NUDGE); postDelayed(this, 70) } }
        }

        init { background = bg; contentDescription = "The picture's corners" }

        // One corner's arrow pad: a 3 × 3 grid (up, left, right, down) inside the picture, next to the corner.
        private fun cell() = T.dpf(context, 21f)
        private fun padOrigin(f: FloatArray, i: Int): FloatArray {
            val c = cell(); val size = 3 * c; val off = T.dpf(context, 11f)
            val x = sx(f, pts[i][0]); val y = sy(f, pts[i][1])
            val right = i == 0 || i == 2   // pin order TL, TR, BL, BR: the pad sits toward the picture
            val below = i == 0 || i == 1
            return floatArrayOf(if (right) x + off else x - off - size, if (below) y + off else y - off - size)
        }
        private val dirs = listOf(Triple(1, 0, 0 to -1), Triple(0, 1, -1 to 0), Triple(2, 1, 1 to 0), Triple(1, 2, 0 to 1))

        private fun arrowAt(f: FloatArray, px: Float, py: Float): Triple<Int, Int, Int>? {
            val c = cell()
            for (i in 0 until 4) {
                val o = padOrigin(f, i)
                for ((cx, cy, d) in dirs) {
                    val l = o[0] + cx * c; val t = o[1] + cy * c
                    if (px >= l && px < l + c && py >= t && py < t + c) return Triple(i, d.first, d.second)
                }
            }
            return null
        }

        private fun drawPads(cv: Canvas, f: FloatArray) {
            val c = cell(); val inset = T.dpf(context, 1.5f); val r = T.dpf(context, 5f)
            for (i in 0 until 4) {
                val o = padOrigin(f, i)
                for ((cx, cy, d) in dirs) {
                    val l = o[0] + cx * c + inset; val t = o[1] + cy * c + inset; val w = c - 2 * inset
                    val on = held?.let { it.first == i && it.second == d.first && it.third == d.second } == true
                    cv.drawRoundRect(l, t, l + w, t + w, r, r, if (on) padOn else padFill)
                    val mx = l + w / 2; val my = t + w / 2; val a = w * 0.22f
                    val tri = Path()
                    when {
                        d.second < 0 -> { tri.moveTo(mx, my - a); tri.lineTo(mx - a, my + a * 0.7f); tri.lineTo(mx + a, my + a * 0.7f) }
                        d.second > 0 -> { tri.moveTo(mx, my + a); tri.lineTo(mx - a, my - a * 0.7f); tri.lineTo(mx + a, my - a * 0.7f) }
                        d.first < 0 -> { tri.moveTo(mx - a, my); tri.lineTo(mx + a * 0.7f, my - a); tri.lineTo(mx + a * 0.7f, my + a) }
                        else -> { tri.moveTo(mx + a, my); tri.lineTo(mx - a * 0.7f, my - a); tri.lineTo(mx - a * 0.7f, my + a) }
                    }
                    tri.close(); cv.drawPath(tri, arrowPaint)
                }
            }
        }

        fun set(p: Array<DoubleArray>) { if (!dragging) { pts = p.map { it.clone() }.toTypedArray(); invalidate() } }

        fun nudge(dx: Double, dy: Double) {
            val p = pts[sel]
            p[0] = (p[0] + dx).coerceIn(-0.5, 1.5); p[1] = (p[1] + dy).coerceIn(-0.5, 1.5)
            invalidate()
            onPreview(sel, p[0], p[1])
            onSave(sel, p[0], p[1])
        }

        // The panel's rectangle inside the view: 16:9, centred, with room for corners outside it.
        private fun frame(): FloatArray {
            val m = T.dpf(context, 22f)
            val w0 = width - 2 * m; val h0 = height - 2 * m
            val w = Math.min(w0, h0 * 16f / 9f); val h = w * 9f / 16f
            val l = (width - w) / 2f; val t = (height - h) / 2f
            return floatArrayOf(l, t, w, h)
        }

        private fun sx(f: FloatArray, x: Double) = (f[0] + x * f[2]).toFloat()
        private fun sy(f: FloatArray, y: Double) = (f[1] + y * f[3]).toFloat()

        override fun onDraw(c: Canvas) {
            val f = frame()
            c.drawRect(f[0], f[1], f[0] + f[2], f[1] + f[3], panel)
            val path = Path()
            for ((k, i) in intArrayOf(0, 1, 3, 2).withIndex()) {
                val x = sx(f, pts[i][0]); val y = sy(f, pts[i][1])
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            c.drawPath(path, fill)
            c.drawPath(path, line)
            drawPads(c, f)
            for (i in 0 until 4) {
                val x = sx(f, pts[i][0]); val y = sy(f, pts[i][1])
                c.drawCircle(x, y, T.dpf(context, if (i == sel) 7f else 5f), dot)
                if (i == sel) c.drawCircle(x, y, T.dpf(context, 13f), ring)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val f = frame()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    arrowAt(f, e.x, e.y)?.let { a ->
                        sel = a.first; held = a
                        nudge(a.second * NUDGE, a.third * NUDGE)
                        postDelayed(again, 400)
                        return true
                    }
                    sel = (0 until 4).minByOrNull { i ->
                        val dx = sx(f, pts[i][0]) - e.x; val dy = sy(f, pts[i][1]) - e.y; dx * dx + dy * dy
                    } ?: 0
                    lastX = e.x; lastY = e.y; dragging = true
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (held != null) return true
                    val p = pts[sel]
                    p[0] = (p[0] + (e.x - lastX) / f[2]).coerceIn(-0.5, 1.5)
                    p[1] = (p[1] + (e.y - lastY) / f[3]).coerceIn(-0.5, 1.5)
                    lastX = e.x; lastY = e.y
                    invalidate()
                    onPreview(sel, p[0], p[1])
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (held != null) {
                        held = null; removeCallbacks(again); invalidate()
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return true
                    }
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    onSave(sel, pts[sel][0], pts[sel][1])
                }
            }
            return true
        }
    }
}
