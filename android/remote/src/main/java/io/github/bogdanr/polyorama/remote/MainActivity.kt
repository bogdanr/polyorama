package io.github.bogdanr.polyorama.remote

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * The phone remote (plan phone-remote v2, S3): five tabs, all silent commands.
 *
 *   Now      – the wall strip (tap = lamp, long-press = keys here), group power, what runs, media
 *   Browse   – the walls' tiles, tap = start on the room without opening the menu
 *   Music    – the visual picker, never touching the wall menu
 *   Remote   – the D-pad, for people who want the menu on the wall
 *   Settings – the same five categories as the web UI and the wall (settings-ia plan v1)
 */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var tabs: Map<String, () -> TabView>

    private var tab = "now"
    private var current: TabView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        store.load()
        if (!store.paired) showPairing() else showShell()
    }

    override fun onResume() {
        super.onResume()
        current?.refresh()
    }

    // ---- pairing ---------------------------------------------------------------------------

    fun showPairing() {
        val p = Pairing(this, store) { name ->
            store.roomName = name
            showShell()
        }
        setContentView(p.view)
    }

    // ---- shell -----------------------------------------------------------------------------

    private fun showShell() {
        tabs = mapOf(
            "now" to { NowTab(this, store) },
            "browse" to { BrowseTab(this, store) },
            "music" to { MusicTab(this, store) },
            "remote" to { RemoteTab(this, store) },
            "settings" to { SettingsTab(this, store) },
        )
        content = FrameLayout(this)
        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Ui.BLACK)
            setPadding(0, Ui.dp(this@MainActivity, 6f), 0, Ui.dp(this@MainActivity, 6f))
        }
        val scroller = nav
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BLACK)
            addView(content, Ui.lp(h = 0, weight = 1f))
            addView(scroller, Ui.lp(h = Ui.dp(this@MainActivity, 62f)))
        }
        setContentView(root)
        buildNav()
        showTab()
        // Learn every wall on the LAN so one unreachable/old wall can't blank the app.
        // discover() blocks for a few seconds, so keep it off the main thread.
        Thread {
            val found = try { Net.discover() } catch (e: Exception) { false }
            if (found) runOnUiThread { if (!isFinishing) refreshCurrent() }
        }.start()
    }

    private fun showTab() {
        select(tab)
    }

    private fun refreshCurrent() {
        tabs[tab]?.let { make ->
            content.removeAllViews()
            val v = make()
            current = v
            content.addView(v.view)
            v.refresh()
        }
    }

    private fun buildNav() {
        nav.removeAllViews()
        val items = listOf(
            "now" to "Now", "browse" to "Browse", "music" to "Music", "remote" to "Remote",
            "settings" to "Settings",
        )
        for ((id, label) in items) {
            val on = id == tab
            val b = TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(if (on) Ui.accent(0) else Ui.DIM)
                setPadding(0, Ui.dp(this@MainActivity, 10f), 0, Ui.dp(this@MainActivity, 10f))
                setOnClickListener { select(id) }
            }
            nav.addView(b, Ui.lp(w = 0, weight = 1f))
        }
    }

    private fun select(id: String) {
        tab = id
        buildNav()
        val v = tabs[id]?.invoke() ?: return
        current = v
        content.removeAllViews()
        content.addView(v.view)
        v.refresh()
    }

    /** Called by tabs when the wall answers 401 (token revoked) or the address changed. */
    fun unpaired() {
        store.forget()
        showPairing()
    }

    /** A small toast-like line at the bottom of the content, used for errors and confirmations. */
    fun say(msg: String) {
        val t = TextView(this).apply {
            text = msg
            textSize = 14f
            setTextColor(Ui.TEXT)
            background = Ui.round(0xE6000000.toInt(), Ui.LINE, 12f, this@MainActivity)
            setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 10f))
        }
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; bottomMargin = Ui.dp(this@MainActivity, 16f) }
        content.addView(t, lp)
        t.animate().alpha(0f).setStartDelay(2200).setDuration(400).withEndAction { content.removeView(t) }.start()
    }
}

/** One tab: a view plus a refresh that re-reads the wall. */
interface TabView {
    val view: View
    fun refresh()
}

/** Small shared helper: read a string/int from a JSON object without throwing. */
fun JSONObject.str(k: String, d: String = ""): String = if (isNull(k)) d else optString(k, d)
fun JSONObject.num(k: String, d: Int = 0): Int = if (isNull(k)) d else optInt(k, d)
fun JSONObject.flag(k: String): Boolean = optBoolean(k, false)
