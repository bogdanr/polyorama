package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.WifiJoin
import io.github.bogdanr.polyorama.core.remote.Key
import kotlin.concurrent.thread

/**
 * Settings › Connection › Wi-Fi networks on the wall, with the remote alone (owner 2026-11-13): every
 * network name once, the password typed with the on-screen keyboard, joined so that one join covers
 * all of that name's access points ([WifiJoin]). Without root it hands over to the firmware's own
 * Wi-Fi screen.
 */
class WifiActivity : Activity() {
    private enum class Mode { LIST, PASSWORD, JOINING, RESULT }

    private companion object {
        /** The list's last row: Android's own Wi-Fi screen (p7, 2026-11-14: a way out when our join can't connect). */
        const val SYSTEM_ROW = "\u0000android-wifi-screen"
    }

    private lateinit var prefs: LauncherPrefs
    private lateinit var view: WifiView
    private lateinit var pass: EditText
    private val handler = Handler(Looper.getMainLooper())

    private var mode = Mode.LIST
    private var sel = 0
    private var nets: List<WifiJoin.Net> = emptyList()
    private var target: WifiJoin.Net? = null
    @Volatile private var result: String? = null
    private var scannedAt = 0L

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        view = WifiView(this)
        pass = EditText(this).apply {
            // Shown as typed: with a remote, seeing each character is how a typo gets caught.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setTextColor(Design.TEXT); setHintTextColor(Design.DIM); setBackgroundColor(Color.BLACK)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            isSingleLine = true
            visibility = View.GONE
            setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { joinNow(); true } else false }
        }
        setContentView(FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(-1, -1))
            addView(pass, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        })
    }

    private val tick = object : Runnable {
        override fun run() {
            if (mode == Mode.LIST) {
                val now = System.currentTimeMillis()
                if (now - scannedAt > 10_000) { scannedAt = now; WifiJoin.scan(this@WifiActivity) }
                nets = WifiJoin.nets(this@WifiActivity) + WifiJoin.Net(SYSTEM_ROW, 0, "open", false)
                if (sel >= nets.size) sel = (nets.size - 1).coerceAtLeast(0)
            }
            if (mode == Mode.JOINING && result != null) mode = Mode.RESULT
            view.invalidate()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        if (!WifiJoin.canJoin()) { openSystemScreen(); return }
        scannedAt = 0L
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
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

    private fun showPassword(on: Boolean) {
        val imm = getSystemService(InputMethodManager::class.java)
        if (on) {
            pass.setText("")
            pass.setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.LABEL * resources.displayMetrics.widthPixels / Design.W)
            val s = resources.displayMetrics.widthPixels / Design.W
            pass.setPadding(((Design.SAFE + 40f) * s).toInt(), (230f * s).toInt(), ((Design.SAFE + 40f) * s).toInt(), (12f * s).toInt())
            pass.visibility = View.VISIBLE
            pass.requestFocus()
            handler.postDelayed({ imm?.showSoftInput(pass, InputMethodManager.SHOW_IMPLICIT) }, 150)
        } else {
            imm?.hideSoftInputFromWindow(pass.windowToken, 0)
            pass.visibility = View.GONE
        }
    }

    private fun choose(n: WifiJoin.Net) {
        if (n.ssid == SYSTEM_ROW) { openSystemScreen(); return }
        if (n.connected) return  // already on it: nothing to type (owner 2026-11-13)
        target = n
        when {
            n.security == null -> { result = "unsupported"; mode = Mode.RESULT }
            n.security == "open" -> joinNow()
            else -> { mode = Mode.PASSWORD; showPassword(true) }
        }
    }

    private fun joinNow() {
        val n = target ?: return
        val pw = pass.text.toString()
        if (n.security != "open" && pw.length < 8) return  // WPA needs 8+ characters; keep typing
        showPassword(false)
        result = null
        mode = Mode.JOINING
        thread(name = "wifi-join", isDaemon = true) { result = WifiJoin.join(applicationContext, n, pw) ?: "ok" }
        view.invalidate()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (mode == Mode.PASSWORD) {
            // The keyboard drives the field; Back leaves the password, as everywhere.
            if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (e.action == KeyEvent.ACTION_UP) { showPassword(false); mode = Mode.LIST; view.invalidate() }
                return true
            }
            return super.dispatchKeyEvent(e)
        }
        val key = KeyLog.map(e.keyCode) ?: return super.dispatchKeyEvent(e)
        if (e.action != KeyEvent.ACTION_DOWN) return true
        when (key) {
            Key.UP -> if (mode == Mode.LIST) sel = (sel - 1).coerceAtLeast(0)
            Key.DOWN -> if (mode == Mode.LIST) sel = (sel + 1).coerceAtMost((nets.size - 1).coerceAtLeast(0))
            Key.OK -> when (mode) {
                Mode.LIST -> nets.getOrNull(sel)?.let { choose(it) }
                Mode.RESULT -> if (result == "ok") finish() else { mode = Mode.LIST; result = null }
                else -> {}
            }
            Key.BACK -> when (mode) {
                Mode.LIST -> finish()
                Mode.RESULT -> { mode = Mode.LIST; result = null }
                else -> {}
            }
            else -> return super.dispatchKeyEvent(e)
        }
        view.invalidate()
        return true
    }

    private inner class WifiView(ctx: Context) : View(ctx) {
        private val accent get() = Design.accent(prefs.wall)
        private val good = Design.accent(3)
        private val left = Design.SAFE + 40f
        private val right = Design.W - Design.SAFE - 40f
        private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize = size; this.color = color; textAlign = align; typeface = Typeface.create(face, Typeface.NORMAL)
            }
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pSub = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pLabel = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pRight = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pCenter = paint(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        private fun hint(c: Canvas, res: Int) = c.drawText(context.getString(res), Design.W / 2, Design.H - Design.SAFE + 8f, pHint)

        private fun bars(c: Canvas, rssi: Int, x: Float, y: Float, on: Boolean) {
            val n = if (rssi >= -60) 3 else if (rssi >= -72) 2 else 1
            for (k in 1..3) {
                pBar.color = if (k <= n) (if (on) good else Design.DIM) else Design.FAINT
                c.drawRect(x + k * 14f, y - 6f * k - 6f, x + k * 14f + 8f, y, pBar)
            }
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            c.drawText(context.getString(R.string.wifi_title), left, 112f, pTitle)
            pBar.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, pBar)
            when (mode) {
                Mode.LIST -> list(c)
                Mode.PASSWORD -> {
                    c.drawText(context.getString(R.string.wifi_password_for, target?.ssid.orEmpty()), left, 178f, pSub)
                    pBar.color = accent
                    c.drawRect(left, 290f, right, 293f, pBar)
                    hint(c, R.string.wifi_hint_password)
                }
                Mode.JOINING -> {
                    c.drawText(context.getString(R.string.wifi_joining, target?.ssid.orEmpty()), Design.W / 2, 330f, pCenter)
                    val pulse = 0.5f + 0.5f * kotlin.math.sin(System.currentTimeMillis() / 300.0).toFloat()
                    pBar.color = Design.withAlpha(accent, pulse)
                    c.drawCircle(Design.W / 2, 400f, 10f, pBar)
                    postInvalidateDelayed(80)
                }
                Mode.RESULT -> {
                    val ok = result == "ok"
                    pCenter.color = if (ok) good else Design.ALERT
                    c.drawText(context.getString(when (result) {
                        "ok" -> R.string.wifi_connected_to
                        "timeout" -> R.string.wifi_failed_password
                        "unsupported" -> R.string.wifi_unsupported
                        else -> R.string.wifi_failed
                    }, target?.ssid.orEmpty()), Design.W / 2, 340f, pCenter)
                    pCenter.color = Design.TEXT
                    hint(c, if (ok) R.string.wifi_hint_done else R.string.wifi_hint_retry)
                }
            }
        }

        private fun list(c: Canvas) {
            c.drawText(context.getString(R.string.wifi_sub), left, 178f, pSub)
            if (nets.size <= 1) c.drawText(context.getString(R.string.wifi_searching), left, 196f + 40f, pSub)
            val visible = 6
            val first = (sel - visible / 2).coerceIn(0, (nets.size - visible).coerceAtLeast(0))
            for ((i, n) in nets.withIndex().drop(first).take(visible)) {
                val y = 260f + (i - first) * 64f
                val on = sel == i
                if (on) {
                    r.set(left - 20f, y - 40f, right + 20f, y + 18f)
                    pBar.color = Design.withAlpha(accent, 0.14f)
                    c.drawRoundRect(r, 14f, 14f, pBar)
                }
                pLabel.color = if (on) Design.TEXT else Design.DIM
                if (n.ssid == SYSTEM_ROW) { c.drawText(context.getString(R.string.wifi_system_screen), left, y, pLabel); continue }
                c.drawText(n.ssid.take(34), left, y, pLabel)
                pRight.color = if (n.connected) good else Design.DIM
                val state = when {
                    n.connected -> context.getString(R.string.wifi_connected)
                    n.security == null -> context.getString(R.string.wifi_enterprise)
                    n.security == "open" -> context.getString(R.string.wifi_open)
                    else -> ""
                }
                if (state.isNotEmpty()) c.drawText(state, right - 70f, y, pRight)
                bars(c, n.rssi, right - 56f, y, on || n.connected)
            }
            hint(c, R.string.wifi_hint_list)
        }
    }
}
