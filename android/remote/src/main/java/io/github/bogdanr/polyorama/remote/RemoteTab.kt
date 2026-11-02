package io.github.bogdanr.polyorama.remote

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import io.github.bogdanr.polyorama.remote.ui.DPad
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.T
import io.github.bogdanr.polyorama.remote.ui.Touchpad

/**
 * Remote (phone UI plan v4, was plan S3.7): the wall menu, for people who want it.
 *
 *   Remote                       [touchpad]  Menu open
 *   [ 1 Centre | 2 Left | 3 Right ]      which projector the keys go to
 *   (   round D-pad   )  or  [ touchpad ]
 *   ( ↶ Back )  ( ⌂ Home )  ( ☰ Menu )
 *   [−]  Volume ────●──── 42  [+]   that projector's volume (volume plan v1)
 *
 * Nothing changes on the walls until a key is pressed, so it is safe to leave open. Media
 * controls live in the mini player, so this tab is only the pad. It never scrolls: the pad takes
 * whatever height is left between the wall picker and the keys.
 */
class RemoteTab(private val act: MainActivity) : TabView {
    override val view: View
    private val menuChip = K.text(act, "", T.CAPTION, T.TEXT2, T.MEDIUM)
    private val walls = FrameLayout(act)
    private val padHolder = FrameLayout(act)
    private val mode = K.iconButton(act, Glyph.TOUCHPAD, "Use the touchpad", T.TEXT2, T.S2, 36f, 18f) {
        touchMode = !touchMode
        showPad()
    }
    private val dpad = DPad(act) { send(it) }
    private val touch = Touchpad(act) { send(it) }
    private var touchMode = false
    private var wallSig = ""
    private val volBar = K.seekBar(act).apply { max = 100 }
    private val volText = K.text(act, "", T.LABEL, T.TEXT2, lines = 1)
    private val volRow = K.row(act).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
    private var volUnit: String? = null
    private var volDragging = false
    private var volBusy = false
    private var volNext = -1
    private val listener: () -> Unit = { render() }

    init {
        val head = K.row(act)
        head.addView(K.text(act, "Remote", T.DISPLAY, T.TEXT, T.MEDIUM), K.lp(w = 0, weight = 1f))
        head.addView(mode, K.margins(LinearLayout.LayoutParams(T.dp(act, 36f), T.dp(act, 36f)), act, r = 8f))
        head.addView(menuChip.apply {
            setPadding(T.dp(act, 10f), T.dp(act, 5f), T.dp(act, 10f), T.dp(act, 5f))
        })
        view = K.col(act).apply {
            setPadding(T.dp(act, 16f), T.dp(act, 12f), T.dp(act, 16f), T.dp(act, 16f))
            addView(head)
            addView(walls, K.margins(K.lp(), act, t = 16f))
            addView(padHolder, K.margins(K.lp(h = 0, weight = 1f), act, t = 16f, b = 16f))
            addView(keys())
            addView(volume(), K.margins(K.lp(), act, t = 12f))
        }
        showPad()
        RoomModel.listen(listener)
        render()
    }

    override fun onShown() = render()

    override fun onDestroy() = RoomModel.unlisten(listener)

    private fun keys(): View {
        val r = K.row(act).apply { gravity = Gravity.CENTER }
        fun key(g: Glyph, label: String, k: String) {
            val c = K.col(act).apply { gravity = Gravity.CENTER_HORIZONTAL }
            c.addView(K.iconButton(act, g, label, T.TEXT, T.S2, 56f, 24f) { send(k) },
                LinearLayout.LayoutParams(T.dp(act, 56f), T.dp(act, 56f)))
            c.addView(K.text(act, label, T.CAPTION, T.TEXT2), K.margins(K.wrap(), act, t = 4f))
            r.addView(c, K.lp(w = 0, weight = 1f))
        }
        key(Glyph.BACK, "Back", "back")
        key(Glyph.HOME, "Home", "home")
        key(Glyph.MENU, "Menu", "menu")
        return r
    }

    private fun volume(): View {
        volRow.addView(K.button(act, "−", style = K.Style.TEXT, accent = T.TEXT, heightDp = 44f) { volStep("down") })
        volRow.addView(volBar, K.lp(w = 0, weight = 1f))
        volRow.addView(volText, K.margins(K.wrap(), act, l = 4f, r = 4f))
        volRow.addView(K.button(act, "+", style = K.Style.TEXT, accent = T.TEXT, heightDp = 44f) { volStep("up") })
        volRow.contentDescription = "Volume"
        volBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                volText.text = "$p"
                if (fromUser) volSend(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar) { volDragging = true }
            override fun onStopTrackingTouch(sb: SeekBar) { volDragging = false; volSend(sb.progress) }
        })
        return volRow
    }

    /** One call in flight while dragging; the last position always goes out. */
    private fun volSend(p: Int) {
        if (volBusy) { volNext = p; return }
        volBusy = true
        Net.post(Net.relay(volUnit, "/api/volume?volume=$p")) { r ->
            volBusy = false
            if (r == null) act.say("The projector didn't answer", alert = true)
            val n = volNext; volNext = -1
            if (n >= 0) volSend(n)
        }
    }

    private fun volStep(dir: String) {
        Net.post(Net.relay(volUnit, "/api/volume?step=$dir")) { r -> if (r != null) volShow(r) }
    }

    private fun volLoad() {
        val unit = volUnit
        Net.get(Net.relay(unit, "/api/volume")) { r ->
            if (unit != volUnit) return@get
            if (r == null || !r.has("volume")) { volRow.visibility = View.GONE; return@get }
            volShow(r)
        }
    }

    private fun volShow(r: org.json.JSONObject) {
        volRow.visibility = View.VISIBLE
        if (!volDragging && !volBusy) { volBar.progress = r.num("volume"); volText.text = "${r.num("volume")}" }
    }

    private fun showPad() {
        padHolder.removeAllViews()
        val v: View = if (touchMode) touch else dpad
        padHolder.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        if (T.animate(act)) { v.alpha = 0f; v.animate().alpha(1f).setDuration(T.MEDIUM_MS).start() }
        // The button offers the other pad.
        mode.setImageDrawable(K.glyph(act, if (touchMode) Glyph.DPAD else Glyph.TOUCHPAD, T.TEXT2, 18f, 2f))
        mode.contentDescription = if (touchMode) "Use the D-pad" else "Use the touchpad"
    }

    private fun send(k: String) {
        Net.post("/api/remote/key?key=$k") { r ->
            if (r == null) act.say("The room didn't answer", alert = true)
            else if (r.optBoolean("ok", true) == false || r.has("error")) act.say(r.str("result", r.str("error", k)), alert = true)
        }
        if (k == "menu" || k == "back" || k == "home") RoomModel.refresh()
    }

    private fun render() {
        val room = RoomModel.room
        val open = room?.flag("menu") == true
        menuChip.text = if (open) "Menu open" else "Menu closed"
        menuChip.setTextColor(if (open) T.PRIMARY else T.TEXT2)
        menuChip.background = K.surface(act, if (open) T.tonal(T.PRIMARY) else T.S2, 100f)

        val units = RoomModel.units()
        val target = RoomModel.targetWall()
        val accent = RoomModel.targetUnit()?.let { T.parse(it.str("accent"), it.num("wall")) } ?: T.PRIMARY
        dpad.accent = accent
        touch.accent = accent
        volBar.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        volBar.thumbTintList = android.content.res.ColorStateList.valueOf(accent)
        // The volume follows the projector the keys go to (re-read on every refresh: the remote's keys move it too).
        volUnit = RoomModel.targetUnit()?.str("unit")?.ifEmpty { null }
        volLoad()
        val sig = units.joinToString { "${it.num("wall")}${it.str("name")}${RoomModel.online(it)}" } + "|$target"
        if (sig == wallSig) return
        wallSig = sig
        walls.removeAllViews()
        if (units.isEmpty()) return
        val options = units.filter { RoomModel.online(it) }.map { "${it.num("wall")}" to "${it.num("wall") + 1} · ${it.str("name", "Wall")}" }
        if (options.size <= 3) {
            walls.addView(K.segmented(act, options, "$target", accent) { w -> aim(w.toInt()) })
        } else {
            val (strip, row) = K.chipStrip(act)
            for (u in units.filter { RoomModel.online(it) }) {
                val w = u.num("wall")
                row.addView(K.chip(act, "${w + 1} · ${u.str("name", "Wall")}", w == target, T.parse(u.str("accent"), w)) { aim(w) }, K.chipLp(act))
            }
            walls.addView(strip)
        }
    }

    private fun aim(wall: Int) {
        Net.post("/api/remote/target?wall=$wall") { RoomModel.refresh() }
    }
}
