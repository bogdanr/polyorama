package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.FirstRun
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.WifiJoin
import io.github.bogdanr.polyorama.agent.gamepad.PadKeys
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.setup.FirstStart
import io.github.bogdanr.polyorama.core.setup.WallKeyboard
import kotlin.concurrent.thread

/**
 * Wi-Fi on the wall, with the remote alone (owner 2026-11-13): every network name once, the password typed on our own
 * keyboard ([WallKeyboard]), joined so that one join covers all of that name's access points ([WifiJoin]).
 *
 * Two ways in: Settings › Connection › Wi-Fi networks (without root it hands over to the firmware's own screen), and
 * with [FIRST] the first start of a projector nobody has set up ([FirstRun]): language, Wi-Fi, ready.
 */
class WifiActivity : Activity() {
    private enum class Mode { LANGUAGE, LIST, PASSWORD, JOINING, FAILED, READY }

    companion object {
        /** Extra: the first start (language first, a way on without Wi-Fi, a last page with what to know). */
        const val FIRST = "first"
        /** The list's last row: Android's own Wi-Fi screen (p7, 2026-11-14: a way out when our join can't connect), or at the first start going on without Wi-Fi. */
        private const val LAST_ROW = "\u0000last"
        private const val MIN_PASSWORD = 8
        private const val ROWS = 6
        private const val INTERNET_WAIT_MS = 8_000L
    }

    private lateinit var prefs: LauncherPrefs
    private lateinit var view: WifiView
    private val handler = Handler(Looper.getMainLooper())

    private var first = false
    private var mode = Mode.LIST
    private var modeAt = 0L
    /** The focused button on [Mode.LANGUAGE] and [Mode.FAILED]. */
    private var pick = 0
    private var sel = 0
    private var nets: List<WifiJoin.Net> = emptyList()
    private var target: WifiJoin.Net? = null
    private var kb = WallKeyboard()
    /** The last character came from a real keyboard: its Enter means "connect", not "press the focused key". */
    private var realKeys = false
    /** "ok" or why not; written by the join's thread through [handler]. */
    private var result: String? = null
    private var internet = true
    /** This projector's address, for the last page. */
    private var address: String? = null
    private var scannedAt = 0L
    private var listAt = 0L
    private var askedAt = 0L

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    private fun s(res: Int, vararg a: Any): String = L10n.of(this, prefs.lang).getString(res, *a)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        first = intent.getBooleanExtra(FIRST, false)
        view = WifiView(this)
        setContentView(view)
        if (first) pick = if (prefs.lang.resolved() == Lang.RO) 1 else 0
        go(if (first) Mode.LANGUAGE else Mode.LIST)
        if (io.github.bogdanr.polyorama.agent.Sys.devBuild(this) && intent.getBooleanExtra("ready", false)) { // to look at the last page without joining
            target = WifiJoin.Net("Wi-Fi", -50, "open", true); go(Mode.READY)
        }
        if (first) thread(name = "wifi-on", isDaemon = true) { WifiJoin.root("cmd wifi set-wifi-enabled enabled") }
    }

    private fun go(m: Mode) {
        mode = m
        modeAt = SystemClock.uptimeMillis()
        if (m == Mode.LIST) listAt = modeAt
        if (m == Mode.READY) address = AgentService.instance?.ipv4()
        PadKeys.digitsTaken = m == Mode.PASSWORD // a keyboard's 1-9 type here instead of picking a wall
        view.jump()
        view.invalidate()
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            // From the language page on, so the list is full when it opens.
            if (mode == Mode.LIST || mode == Mode.LANGUAGE) {
                if (now - scannedAt > 10_000 || scannedAt == 0L) { scannedAt = now; WifiJoin.scan(this@WifiActivity) }
                val at = nets.getOrNull(sel)?.ssid
                val shown = nets.filter { it.ssid != LAST_ROW }
                nets = (if (shown.isEmpty()) WifiJoin.nets(this@WifiActivity) else FirstStart.steady(shown, WifiJoin.nets(this@WifiActivity)) { it.ssid }) +
                    WifiJoin.Net(LAST_ROW, 0, "open", false)
                // The first networks arrive above the last row: the focus belongs on them.
                sel = if (shown.isEmpty()) 0 else nets.indexOfFirst { it.ssid == at }.coerceAtLeast(0)
                view.invalidate()
            }
            // The network was there after all (a slow start, a cable): the screen leaves by itself, nobody has to answer it.
            if (first && (mode == Mode.LIST || mode == Mode.LANGUAGE || mode == Mode.PASSWORD) && now - askedAt > 4_000) {
                askedAt = now
                thread(name = "first-start-check", isDaemon = true) {
                    if (FirstRun.answer(applicationContext) == FirstStart.Answer.DONE) handler.post {
                        if (mode == Mode.JOINING || mode == Mode.READY || isFinishing) return@post
                        FirstRun.done(this@WifiActivity, "found its network by itself"); finish()
                    }
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        if (!WifiJoin.canJoin()) { openSystemScreen(); return }
        if (first) FirstRun.showing = true
        PadKeys.digitsTaken = mode == Mode.PASSWORD
        scannedAt = 0L
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        PadKeys.digitsTaken = false
        KeyBus.detach(this)
        WifiJoin.done(this)
        super.onPause()
    }

    /** No root: the firmware's own Wi-Fi screen (it can save a network; we can't). */
    private fun openSystemScreen() {
        val i = listOf(
            Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),
            Intent("android.settings.panel.action.WIFI"),
            Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.connectivity.NetworkActivity"),
        ).firstOrNull { it.resolveActivity(packageManager) != null }
        if (i != null) runCatching { startActivity(i) }
        finish()
    }

    private fun choose(n: WifiJoin.Net) {
        if (n.ssid == LAST_ROW) {
            if (first) { target = null; go(Mode.READY) } else openSystemScreen()
            return
        }
        if (n.connected) return  // already on it: nothing to type (owner 2026-11-13)
        if (n.ssid != target?.ssid) kb = WallKeyboard() // the same network again: what was typed is still there to mend
        target = n
        when (n.security) {
            null -> { result = "unsupported"; pick = 0; go(Mode.FAILED) }
            "open" -> join()
            else -> { realKeys = false; go(Mode.PASSWORD) }
        }
    }

    private fun join() {
        val n = target ?: return
        val pw = kb.text
        if (n.security != "open" && pw.length < MIN_PASSWORD) return  // WPA needs 8+ characters; keep typing
        go(Mode.JOINING)
        val app = applicationContext
        thread(name = "wifi-join", isDaemon = true) {
            val r = try { WifiJoin.join(app, n, pw) ?: "ok" } catch (e: Exception) { "failed: ${e.message}" }
            var net = true
            if (r == "ok") {
                val until = SystemClock.uptimeMillis() + INTERNET_WAIT_MS
                while (!WifiJoin.internet(app) && SystemClock.uptimeMillis() < until) Thread.sleep(500)
                net = WifiJoin.internet(app)
                if (first) FirstRun.done(app, "joined a network")
            } else if (first) WifiJoin.forget(n.ssid) // never leave a wrong password saved: the next start would take it for set up
            handler.post {
                result = r; internet = net; pick = 0
                go(if (r == "ok") Mode.READY else Mode.FAILED)
            }
        }
    }

    /** The last page's button. */
    private fun finishUp() {
        if (first) FirstRun.done(this, if (target == null) "left without Wi-Fi" else "set up")
        finish()
    }

    /** The buttons of the failed page: mend the password (only when there is one to mend), another network. */
    private fun failedButtons(): List<Int> =
        if (result == "unsupported" || target?.security == "open") listOf(R.string.wifi_other_network)
        else listOf(R.string.wifi_check_password, R.string.wifi_other_network)

    private fun failedPick() = if (failedButtons()[pick] == R.string.wifi_check_password) { realKeys = false; go(Mode.PASSWORD) } else go(Mode.LIST)

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (down) AgentService.instance?.lamp?.touch("key")
        if (mode == Mode.PASSWORD && down) {
            val c = e.unicodeChar
            if (e.keyCode == KeyEvent.KEYCODE_DEL) { kb.delete(); view.invalidate(); return true }
            if (c in 32..126) { kb.type(c.toChar()); realKeys = true; view.invalidate(); return true }
        }
        val key = KeyLog.map(e.keyCode) ?: return super.dispatchKeyEvent(e)
        if (!down) return true
        when (key) {
            Key.UP -> arrow(0, -1)
            Key.DOWN -> arrow(0, 1)
            Key.LEFT -> arrow(-1, 0)
            Key.RIGHT -> arrow(1, 0)
            Key.OK -> ok(e.repeatCount)
            Key.BACK -> if (e.repeatCount == 0) back()
            else -> {}
        }
        view.invalidate()
        return true
    }

    private fun arrow(dx: Int, dy: Int) {
        realKeys = false
        when (mode) {
            Mode.LANGUAGE -> pick = Math.floorMod(pick + dx + dy, 2)
            Mode.FAILED -> pick = Math.floorMod(pick + dx + dy, failedButtons().size)
            Mode.LIST -> if (nets.isNotEmpty()) sel = Math.floorMod(sel + dy, nets.size)
            Mode.PASSWORD -> kb.move(dx, dy)
            else -> {}
        }
    }

    private fun ok(repeat: Int) {
        if (mode == Mode.PASSWORD) {
            if (realKeys) { if (repeat == 0) join() } else if (kb.ok(repeat) == WallKeyboard.Act.DONE) join()
            return
        }
        if (repeat > 0) return // a held OK never walks through the pages
        when (mode) {
            Mode.LANGUAGE -> { prefs.lang = if (pick == 1) Lang.RO else Lang.EN; AgentLog.add("first start: language ${prefs.lang}"); go(Mode.LIST) }
            Mode.LIST -> nets.getOrNull(sel)?.let { choose(it) }
            Mode.FAILED -> failedPick()
            Mode.READY -> finishUp()
            else -> {}
        }
    }

    private fun back() {
        when (mode) {
            Mode.LIST -> if (first) go(Mode.LANGUAGE) else finish()
            Mode.PASSWORD, Mode.FAILED -> go(Mode.LIST)
            Mode.READY -> if (!first) finish() else if (target == null) go(Mode.LIST)
            else -> {}
        }
    }

    /** What the remote is on, for Android's accessibility services (the screen is one drawn view). */
    private fun spoken(): String = when (mode) {
        Mode.LANGUAGE -> getString(if (pick == 1) R.string.lang_name_ro else R.string.lang_name_en)
        Mode.LIST -> nets.getOrNull(sel)?.let { if (it.ssid == LAST_ROW) s(if (first) R.string.first_skip else R.string.wifi_system_screen) else it.ssid }.orEmpty()
        Mode.PASSWORD -> kb.key.ch?.toString() ?: kb.key.act?.name?.lowercase().orEmpty()
        Mode.JOINING -> s(R.string.wifi_joining, target?.ssid.orEmpty())
        Mode.FAILED -> s(failedButtons()[pick])
        Mode.READY -> s(R.string.first_ready)
    }

    private inner class WifiView(ctx: Context) : View(ctx) {
        private val accent get() = Design.wall(prefs.wall)
        private val good = Design.accent(3)
        private val left = Design.SAFE + 40f
        private val right = Design.W - Design.SAFE - 40f
        private fun paint(size: Float, face: String = "sans-serif-light", align: Paint.Align = Paint.Align.LEFT) =
            TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize = size; color = Design.TEXT; textAlign = align; typeface = Typeface.create(face, Typeface.NORMAL)
            }
        private val pTitle = paint(Design.TITLE)
        private val pBig = paint(96f, "sans-serif-thin", Paint.Align.CENTER)
        private val pBody = paint(Design.BODY)
        private val pLabel = paint(Design.LABEL)
        private val pRight = paint(Design.BODY, align = Paint.Align.RIGHT)
        private val pMid = paint(Design.LABEL, align = Paint.Align.CENTER)
        private val pHint = paint(Design.BODY, align = Paint.Align.CENTER)
        private val pPass = paint(44f, "monospace")
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = Design.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val r = RectF()
        /** The focus, on its way from one row or key to the next. */
        private val focus = RectF()
        private val want = RectF()
        private var placed = false
        private val qr = QrArt()

        init { setBackgroundColor(Color.BLACK); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

        /** A new page: the focus starts where it belongs instead of flying in. */
        fun jump() { placed = false }

        private fun focusAt(c: Canvas, l: Float, t: Float, rr: Float, b: Float, color: Int, radius: Float) {
            want.set(l, t, rr, b)
            // A wrap to the far side jumps; a neighbour glides.
            if (!placed || kotlin.math.abs(want.centerX() - focus.centerX()) > 500f || kotlin.math.abs(want.centerY() - focus.centerY()) > 200f) { focus.set(want); placed = true }
            fun near(a: Float, b: Float) = if (kotlin.math.abs(a - b) < 1f) b else a + (b - a) * 0.45f
            focus.set(near(focus.left, want.left), near(focus.top, want.top), near(focus.right, want.right), near(focus.bottom, want.bottom))
            fill.color = color
            c.drawRoundRect(focus, radius, radius, fill)
            if (focus != want) postInvalidateOnAnimation()
        }

        /** Black or white, whichever reads on [bg]. */
        private fun on(bg: Int) = if (Color.red(bg) * 0.3f + Color.green(bg) * 0.59f + Color.blue(bg) * 0.11f > 110f) Color.BLACK else Color.WHITE

        private fun hint(c: Canvas, text: String) = c.drawText(text, Design.W / 2, Design.H - Design.SAFE + 8f, pHint)

        private fun header(c: Canvas, title: String, sub: String?) {
            c.drawText(TextUtils.ellipsize(title, pTitle, right - left, TextUtils.TruncateAt.END).toString(), left, 112f, pTitle)
            fill.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, fill)
            if (sub != null) c.drawText(sub, left, 178f, pBody)
        }

        private fun buttons(c: Canvas, labels: List<String>, y: Float) {
            val w = 440f; val gap = 40f; val h = 96f
            val x0 = Design.W / 2 - (labels.size * w + (labels.size - 1) * gap) / 2
            val i = pick.coerceIn(labels.indices)
            focusAt(c, x0 + i * (w + gap), y, x0 + i * (w + gap) + w, y + h, accent, 24f)
            for ((k, t) in labels.withIndex()) {
                val x = x0 + k * (w + gap)
                if (k != i) { line.color = Design.DIM; r.set(x, y, x + w, y + h); c.drawRoundRect(r, 24f, 24f, line) }
                pMid.color = if (k == i) on(accent) else Design.TEXT
                c.drawText(t, x + w / 2, y + h / 2 + 13f, pMid)
            }
            pMid.color = Design.TEXT
        }

        private fun wrapped(c: Canvas, text: String, x: Float, y: Float, w: Float, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): Float {
            val l = StaticLayout.Builder.obtain(text, 0, text.length, pBody, w.toInt()).setAlignment(align).setLineSpacing(4f, 1f).build()
            c.save(); c.translate(x, y); l.draw(c); c.restore()
            return l.height.toFloat()
        }

        private fun bars(c: Canvas, rssi: Int, x: Float, y: Float) {
            val n = if (rssi >= -60) 3 else if (rssi >= -72) 2 else 1
            for (k in 1..3) {
                fill.color = if (k <= n) Design.TEXT else Design.DIM
                c.drawRect(x + k * 14f, y - 8f * k, x + k * 14f + 9f, y, fill)
            }
        }

        private fun pulse(c: Canvas, x: Float, y: Float) {
            fill.color = Design.withAlpha(accent, 0.35f + 0.65f * (0.5f + 0.5f * kotlin.math.sin(SystemClock.uptimeMillis() / 300.0).toFloat()))
            c.drawCircle(x, y, 10f, fill)
            postInvalidateDelayed(50)
        }

        override fun onDraw(c: Canvas) {
            spoken().let { if (it != contentDescription) contentDescription = it }
            c.scale(width / Design.W, height / Design.H)
            val k = ((SystemClock.uptimeMillis() - modeAt) / Design.FOCUS_MS.toFloat()).coerceIn(0f, 1f)
            val fade = if (k < 1f) c.saveLayerAlpha(0f, 0f, Design.W, Design.H, (255 * (1 - (1 - k) * (1 - k))).toInt()) else -1
            when (mode) {
                Mode.LANGUAGE -> language(c)
                Mode.LIST -> list(c)
                Mode.PASSWORD -> password(c)
                Mode.JOINING -> {
                    c.drawText(fit(s(R.string.wifi_joining, target?.ssid.orEmpty()), pMid), Design.W / 2, 330f, pMid)
                    pulse(c, Design.W / 2, 400f)
                    if (SystemClock.uptimeMillis() - modeAt > 6_000) hint(c, s(R.string.wifi_joining_wait))
                }
                Mode.FAILED -> failed(c)
                Mode.READY -> ready(c)
            }
            if (fade >= 0) { c.restoreToCount(fade); postInvalidateOnAnimation() }
        }

        private fun fit(t: String, p: TextPaint) = TextUtils.ellipsize(t, p, right - left, TextUtils.TruncateAt.END).toString()

        private fun language(c: Canvas) {
            c.drawText("Polyorama", Design.W / 2, 210f, pBig)
            c.drawText(getString(R.string.first_language), Design.W / 2, 300f, pMid)
            buttons(c, listOf(getString(R.string.lang_name_en), getString(R.string.lang_name_ro)), 356f)
            c.drawText(getString(R.string.first_blurry), Design.W / 2, 556f, pHint)
            hint(c, getString(R.string.first_language_hint))
        }

        private fun list(c: Canvas) {
            header(c, s(if (first) R.string.first_wifi_title else R.string.wifi_title), s(if (first) R.string.first_wifi_sub else R.string.wifi_sub))
            if (nets.isEmpty()) return
            if (nets.size == 1) { // only the last row: nothing found yet
                val late = SystemClock.uptimeMillis() - listAt > 20_000
                pulse(c, left + 10f, 280f)
                c.drawText(s(if (late) R.string.wifi_none_found else R.string.wifi_searching), left + 40f, 290f, pBody)
            }
            val from = (sel - ROWS / 2).coerceIn(0, (nets.size - ROWS).coerceAtLeast(0))
            fun rowY(i: Int) = if (nets.size == 1) 376f else 260f + (i - from) * 64f
            val fy = rowY(sel)
            focusAt(c, left - 24f, fy - 43f, right + 24f, fy + 19f, accent, 16f)
            for (i in from until minOf(from + ROWS, nets.size)) {
                val n = nets[i]
                val y = rowY(i)
                val ink = if (i == sel) on(accent) else Design.TEXT
                pLabel.color = ink; pRight.color = ink; line.color = ink
                if (n.ssid == LAST_ROW) { c.drawText(s(if (first) R.string.first_skip else R.string.wifi_system_screen), left, y, pLabel); continue }
                val state = when {
                    n.connected -> s(R.string.wifi_connected)
                    n.security == null -> s(R.string.wifi_enterprise)
                    n.security == "open" -> s(R.string.wifi_open)
                    else -> ""
                }
                val room = right - 130f - left - if (state.isEmpty()) 0f else pRight.measureText(state)
                c.drawText(TextUtils.ellipsize(n.ssid, pLabel, room, TextUtils.TruncateAt.END).toString(), left, y, pLabel)
                if (state.isNotEmpty()) c.drawText(state, right - 80f, y, pRight)
                else { r.set(right - 116f, y - 31f, right - 80f, y + 5f); Icon.LOCK.draw(c, r, line) }
                if (i == sel) barsOn(c, n.rssi, right - 60f, y, ink) else bars(c, n.rssi, right - 60f, y)
            }
            pLabel.color = Design.TEXT
            fill.color = Design.TEXT
            if (from > 0) arrowMark(c, 212f - 8f, up = true)
            if (from + ROWS < nets.size) arrowMark(c, 260f + (ROWS - 1) * 64f + 34f, up = false)
            val weak = nets.getOrNull(sel)?.let { it.ssid != LAST_ROW && it.rssi < -75 } == true
            hint(c, s(if (weak) R.string.wifi_weak else if (first) R.string.first_wifi_hint else R.string.wifi_hint_list))
        }

        /** The bars on the lit row: missing ones are outlines, a shade would not show there. */
        private fun barsOn(c: Canvas, rssi: Int, x: Float, y: Float, ink: Int) {
            val n = if (rssi >= -60) 3 else if (rssi >= -72) 2 else 1
            fill.color = ink
            for (k in 1..3) if (k <= n) c.drawRect(x + k * 14f, y - 8f * k, x + k * 14f + 9f, y, fill) else c.drawRect(x + k * 14f, y - 3f, x + k * 14f + 9f, y, fill)
        }

        /** More rows that way. */
        private fun arrowMark(c: Canvas, y: Float, up: Boolean) {
            val d = if (up) -12f else 12f
            c.drawPath(Path().apply { moveTo(Design.W / 2 - 16f, y); lineTo(Design.W / 2 + 16f, y); lineTo(Design.W / 2, y + d); close() }, fill)
        }

        private fun password(c: Canvas) {
            header(c, s(R.string.wifi_password_for, target?.ssid.orEmpty()), null)
            // As typed, digits in colour: with a remote, seeing each character is how a typo gets caught (l and 1, O and 0).
            pPass.textSize = 44f
            val room = right - left - 20f
            val full = pPass.measureText(kb.text)
            if (full > room) pPass.textSize = 44f * room / full
            var x = left
            for (ch in kb.text) {
                pPass.color = if (ch.isDigit()) Design.accent(0) else Design.TEXT
                val w = pPass.measureText("0")
                if (ch == ' ') { fill.color = Design.DIM; c.drawRect(x + 3f, 214f, x + w - 3f, 218f, fill) } else c.drawText(ch.toString(), x, 212f, pPass)
                x += w
            }
            if (SystemClock.uptimeMillis() / 600 % 2 == 0L) { fill.color = Design.TEXT; c.drawRect(x + 4f, 176f, x + 8f, 222f, fill) }
            postInvalidateDelayed(300)
            val valid = kb.text.length >= MIN_PASSWORD
            fill.color = if (valid) good else accent
            c.drawRect(left, 236f, right, 240f, fill)
            pBody.color = Design.TEXT
            if (!valid) c.drawText(s(R.string.wifi_password_min, MIN_PASSWORD), left, 278f, pBody)

            val cw = (right - left) / WallKeyboard.COLS
            fun box(k: WallKeyboard.K, row: Int) { r.set(left + k.from * cw + 4f, 298f + row * 66f, left + (k.to + 1) * cw - 4f, 298f + row * 66f + 58f) }
            box(kb.key, kb.row)
            focusAt(c, r.left, r.top, r.right, r.bottom, accent, 14f)
            for ((ri, keys) in kb.rows.withIndex()) for (k in keys) {
                val here = ri == kb.row && k == kb.key
                box(k, ri)
                val ink = if (here) on(accent) else Design.TEXT
                val base = r.centerY() + 12f
                if (k.ch != null) { pMid.color = ink; c.drawText(k.ch.toString(), r.centerX(), base, pMid); continue }
                val lit = (k.act == WallKeyboard.Act.SHIFT && kb.page == WallKeyboard.Page.UPPER) || (k.act == WallKeyboard.Act.DONE && valid)
                if (!here) { line.color = if (lit) good else Design.DIM; c.drawRoundRect(r, 14f, 14f, line) }
                pHint.color = ink
                c.drawText(when (k.act) {
                    WallKeyboard.Act.SHIFT -> if (kb.locked) "ABC" else "Abc"
                    WallKeyboard.Act.SYMBOLS -> if (kb.page == WallKeyboard.Page.SYMBOLS) "abc" else "#+="
                    WallKeyboard.Act.SPACE -> s(R.string.key_space)
                    WallKeyboard.Act.DELETE -> s(R.string.key_delete)
                    else -> s(R.string.key_connect)
                }, r.centerX(), r.centerY() + 10f, pHint)
            }
            pMid.color = Design.TEXT; pHint.color = Design.TEXT
            hint(c, s(R.string.wifi_hint_password))
        }

        private fun failed(c: Canvas) {
            val ssid = target?.ssid.orEmpty()
            pMid.color = Design.ALERT
            c.drawText(fit(s(when (result) {
                "unsupported" -> R.string.wifi_unsupported
                "timeout" -> R.string.wifi_failed_password
                else -> R.string.wifi_failed
            }, ssid), pMid), Design.W / 2, 220f, pMid)
            pMid.color = Design.TEXT
            if (result == "timeout" && target?.security != "open")
                wrapped(c, s(R.string.wifi_failed_help), 160f, 260f, Design.W - 320f, Layout.Alignment.ALIGN_CENTER)
            buttons(c, failedButtons().map { s(it) }, 400f)
        }

        private fun ready(c: Canvas) {
            val ssid = target?.ssid
            val sub = when {
                ssid == null -> s(R.string.first_no_wifi)
                internet -> s(R.string.wifi_connected_to, ssid)
                else -> s(R.string.wifi_no_internet, ssid)
            }
            if (!first) {
                pMid.color = if (internet) good else Design.TEXT
                c.drawText(fit(sub, pMid), Design.W / 2, 340f, pMid)
                pMid.color = Design.TEXT
                hint(c, s(R.string.wifi_hint_done))
                return
            }
            header(c, s(R.string.first_ready), sub)
            if (ssid != null && internet) { // the tick after the title
                line.color = good
                val x = left + pTitle.measureText(s(R.string.first_ready)) + 28f
                c.drawPath(Path().apply { moveTo(x, 94f); lineTo(x + 14f, 110f); lineTo(x + 42f, 74f) }, line)
            }
            val ip = address
            val url = if (ssid != null && ip != null) "http://$ip:${AgentService.PORT}" else null
            if (url != null) qr.draw(c, url, right - 250f, 226f, 250f) // a phone's camera opens the page (HM7)
            val end = if (url != null) right - 290f else right
            var y = 236f
            fun tip(icon: Icon, text: String) {
                line.color = accent
                r.set(left, y - 4f, left + 56f, y + 52f)
                icon.draw(c, r, line)
                y += maxOf(56f, wrapped(c, text, left + 92f, y, end - left - 92f)) + 26f
            }
            tip(Icon.REMOTE, s(R.string.first_tip_remote))
            tip(Icon.POWER, s(R.string.first_tip_power))
            if (url != null) tip(Icon.GLOBE, s(R.string.first_tip_phone, url))
            buttons(c, listOf(s(R.string.first_start)), 560f)
        }
    }
}
