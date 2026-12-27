package io.github.bogdanr.polyorama.remote

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.bogdanr.polyorama.remote.ui.AutoGrid
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject

/**
 * Home (phone UI plan v4): the room at a glance.
 *
 *   Living room                         ● 4 of 4 on
 *   ┌ hero: what the walls show, with ⏮ ⏹ ⏭ ──────────┐   or "The walls are resting" + favourites
 *   Walls                                   Identify
 *   ┌ 1 Centre  ⏻ ┐┌ 2 Left  ⏻ ┐                        tap = wall sheet, ⏻ = lamp, long = keys
 *   [All off] [Menu]                                      quick actions
 *   ┌ Playing on Left: title — artist  ⏮ ⏯ ⏭ ┐          only while a media session exists
 *
 * Sections rebuild only when their data changed, so the 2.5 s poll never flickers the screen.
 * Sized so a room of four walls fits on one phone screen without scrolling (header included).
 */
class HomeTab(private val act: MainActivity, private val store: Store) : TabView {
    override val view: View
    private val scroll: ScrollView
    private val title = K.text(act, "", T.DISPLAY, T.TEXT, T.MEDIUM, lines = 1)
    private val statusDot = K.dot(act, T.OK)
    private val status = K.text(act, "", T.LABEL, T.TEXT2, lines = 1)
    private val hero = FrameLayout(act)
    /** "Walls · Identify": rebuilt when the accent changes, so its action takes the new colour. */
    private val wallsHeader = FrameLayout(act)
    private val walls = AutoGrid(act, minCellDp = 150f, minColumns = 2, gapDp = 10f)
    private val actions = K.row(act)
    private val media = FrameLayout(act)
    private val sigs = HashMap<String, String>()
    private val listener: () -> Unit = { render() }

    init {
        val root = K.col(act).apply {
            setPadding(T.dp(act, 16f), T.dp(act, 12f), T.dp(act, 16f), T.dp(act, 16f))
        }
        root.addView(title, K.wrap())
        root.addView(K.row(act).apply {
            addView(statusDot)
            addView(status, K.margins(K.lp(w = 0, weight = 1f), act, l = 8f))
        }, K.margins(K.lp(), act, t = 4f, b = 14f))
        root.addView(hero, K.lp())
        root.addView(wallsHeader, K.lp())
        root.addView(walls, K.lp())
        root.addView(actions, K.margins(K.lp(), act, t = 12f))
        root.addView(media, K.margins(K.lp(), act, t = 14f))
        scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(root)
        }
        view = scroll
        RoomModel.listen(listener)
        render()
    }

    override fun onShown() = render()

    override fun onAccentChanged() { sigs.clear(); render() }

    override fun onReselect() { scroll.smoothScrollTo(0, 0) }

    override fun onDestroy() = RoomModel.unlisten(listener)

    /** Rebuild [key]'s section only when [sig] differs from the last render. */
    private inline fun section(key: String, sig: String, build: () -> Unit) {
        if (sigs[key] == sig) return
        sigs[key] = sig
        build()
    }

    /** The room's name; with more rooms in the home it carries a ▾ and a tap changes the room. */
    private fun renderTitle() {
        val name = RoomModel.roomName.ifEmpty { store.roomName.ifEmpty { "Your room" } }
        val more = RoomModel.rooms.size > 1
        section("title", "$name|$more") {
            title.text = name
            title.gravity = Gravity.CENTER_VERTICAL
            title.minHeight = if (more) T.dp(act, 48f) else 0
            title.compoundDrawablePadding = T.dp(act, 10f)
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                if (more) K.glyph(act, Glyph.CHEVRON_DOWN, T.TEXT2, 20f, 2.4f) else null, null)
            title.contentDescription = if (more) act.getString(R.string.room_switch_desc, name) else name
            if (more) { K.pressable(title, 12f, scale = false); K.onTap(title) { pickRoom() } }
            else { title.foreground = null; title.setOnClickListener(null); title.isClickable = false }
        }
    }

    private fun pickRoom() {
        val s = Sheet(act, act.getString(R.string.room_switch_title))
        var shown = ""
        val fill = {
            // With no answer from this room its word about the others is old: every room may be tried.
            val sure = RoomModel.connected
            val sig = "$sure|${Net.room}|${RoomModel.rooms}"
            if (sig != shown) {
                shown = sig
                s.content.removeAllViews()
                s.content.addView(K.group(act, RoomModel.rooms.map { r ->
                    val here = r.id == Net.room
                    val off = sure && !r.online && !here
                    val count = act.resources.getQuantityString(R.plurals.room_projectors, r.walls.size, r.walls.size)
                    K.listRow(act, r.name, if (off) act.getString(R.string.room_switch_offline) else count, Glyph.ROOM,
                        accent = if (here) T.PRIMARY else T.TEXT2,
                        onTap = if (off) null else { -> s.dismiss(); act.switchRoom(r.id) }).apply {
                        if (here) addView(K.icon(act, Glyph.CHECK, T.PRIMARY, 20f, 2.4f))
                        isSelected = here
                        isEnabled = !off
                        if (off) alpha = 0.45f
                    }
                }))
            }
        }
        fill()
        RoomModel.listen(fill)
        s.onDismiss = { RoomModel.unlisten(fill) }
        RoomModel.refreshRooms()
        s.show()
    }

    private fun render() {
        if (view.visibility != View.VISIBLE) return   // hidden tabs render when shown
        val units = RoomModel.units()
        section("wallsHeader", "${T.PRIMARY}") {
            wallsHeader.removeAllViews()
            wallsHeader.addView(K.sectionHeader(act, "Walls", "Identify") {
                RoomModel.identify(null)
                act.say("Each wall shows its number")
            })
        }
        renderTitle()
        if (!RoomModel.loaded) {
            status.text = if (RoomModel.connected) "Connecting…" else "Not connected"
            statusDot.background = K.oval(if (RoomModel.connected) T.TEXT3 else T.ALERT)
            section("hero", "skeleton") { hero.removeAllViews(); hero.addView(K.skeleton(act, 200f, T.R_LARGE)) }
            section("walls", "skeleton") {
                walls.removeAllViews()
                repeat(4) { walls.addView(K.skeleton(act, 104f)) }
            }
            return
        }
        val lit = RoomModel.litCount()
        val online = units.count { RoomModel.online(it) }
        status.text = when {
            !RoomModel.connected -> "Not connected"
            units.isEmpty() -> "No walls"
            lit == 0 -> "All ${units.size} walls are off"
            else -> "$lit of ${units.size} walls on" + if (online < units.size) " · ${units.size - online} offline" else ""
        }
        statusDot.background = K.oval(if (!RoomModel.connected || online < units.size) T.ALERT else if (lit > 0) T.OK else T.TEXT3)

        val item = RoomModel.runningItem()
        // Resting: the room's favourites first (catalogue items; art and visuals live in the
        // Library), else the first few scenes and games.
        val startable = RoomModel.items().filter { it.str("kind") in setOf("scene", "ambient", "game", "instrument") && !it.optBoolean("off") }
        val favs = RoomModel.favourites().orEmpty().filter { it.startsWith("item:") }
            .mapNotNull { ref -> startable.firstOrNull { "item:${it.str("id")}" == ref } }
        val ideas = favs.take(6).ifEmpty { startable.filter { it.str("kind") != "instrument" }.take(4) }
        section("hero", "${item?.toString()}|${lit}|${ideas.joinToString { it.str("id") }}|${T.PRIMARY}") { renderHero(item, ideas) }

        val wallSig = units.joinToString(";") {
            "${it.str("unit")}|${it.str("name")}|${RoomModel.online(it)}|${RoomModel.lampOn(it)}|${it.optBoolean("target")}|" +
                "${it.str("app_label")}|${RoomModel.tempC(it)}|${RoomModel.runningItem()?.str("label")}"
        }
        section("walls", wallSig) { renderWalls(units) }
        section("actions", "$lit|$online") { renderActions(lit, online) }
        val s = RoomModel.session()
        section("media", "${s?.toString()}|${RoomModel.targetWall()}") { renderMedia(s) }
    }

    // ---- hero ----------------------------------------------------------------------------------

    private fun renderHero(item: JSONObject?, ideas: List<JSONObject>) {
        hero.removeAllViews()
        val accent = T.PRIMARY
        val card = K.card(act, padDp = 18f, radiusDp = T.R_LARGE).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(T.alpha(accent, 0.22f), T.S1, T.S1)).apply { cornerRadius = T.dpf(act, T.R_LARGE) }
        }
        if (item != null) {
            // Icon, then caption + title + mood; the transport below. The item's hint lives in the
            // Library's details sheet, which keeps this card short enough for the walls to fit.
            val top = K.row(act)
            top.addView(act.art(Glyph.of(item.str("icon")) ?: Glyph.SPARK, accent, 60f, 18f),
                LinearLayout.LayoutParams(T.dp(act, 60f), T.dp(act, 60f)))
            top.addView(K.col(act).apply {
                addView(K.text(act, "ON THE WALLS", T.CAPTION, accent, T.MEDIUM).apply { letterSpacing = 0.12f })
                addView(K.text(act, item.str("label", item.str("id")), T.TITLE, T.TEXT, T.MEDIUM, lines = 1), K.margins(K.lp(), act, t = 2f))
                addView(K.text(act, "${RoomModel.moodLabel(item.str("mood"))} · ${placement(item)}", T.LABEL, T.TEXT2, lines = 1),
                    K.margins(K.lp(), act, t = 2f))
            }, K.margins(K.lp(w = 0, weight = 1f), act, l = 14f))
            card.addView(top)
            val transport = K.row(act).apply { gravity = Gravity.CENTER }
            transport.addView(K.iconButton(act, Glyph.PREV, "Previous", fill = T.S3, sizeDp = 46f, iconDp = 18f) { act.step("prev") })
            transport.addView(K.iconButton(act, Glyph.STOP, "Stop", color = Color.BLACK, fill = accent, sizeDp = 56f, iconDp = 20f) { act.stopAll() },
                K.margins(LinearLayout.LayoutParams(T.dp(act, 56f), T.dp(act, 56f)), act, l = 28f, r = 28f))
            transport.addView(K.iconButton(act, Glyph.NEXT, "Next", fill = T.S3, sizeDp = 46f, iconDp = 18f) { act.step("next") })
            card.addView(transport, K.margins(K.lp(), act, t = 14f))
        } else {
            card.addView(K.text(act, "The walls are resting", T.TITLE, T.TEXT, T.MEDIUM))
            card.addView(K.text(act, "A soft glow is on. Pick a scene, a game or music visuals.", T.BODY - 1f, T.TEXT2),
                K.margins(K.lp(), act, t = 6f))
            if (ideas.isNotEmpty()) {
                val (strip, row) = K.chipStrip(act)
                for (it in ideas) row.addView(K.chip(act, it.str("label"), false, g = Glyph.of(it.str("icon"))) {
                    if (it.str("id") == "instrument") act.instrumentOnWalls() else start(it)
                }, K.chipLp(act))
                card.addView(strip, K.margins(K.lp(), act, t = 16f))
            }
            card.addView(K.button(act, "Open the library", Glyph.LIBRARY, K.Style.FILLED) { act.select("library") },
                K.margins(K.wrap(), act, t = 16f))
        }
        hero.addView(card)
        fadeIn(card)
    }

    private fun placement(item: JSONObject) = when (item.str("placement")) {
        "room" -> "whole room"
        "camera" -> "camera wall"
        "projector" -> "one wall"
        else -> "on the wall"
    }

    private fun start(item: JSONObject) {
        val id = item.str("id")
        Net.post("/api/catalog/start?id=${java.net.URLEncoder.encode(id, "UTF-8")}") { r ->
            if (r?.optBoolean("ok", false) == true) act.say("Started ${item.str("label", id)}")
            else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't start ${item.str("label", id)}", alert = true)
            RoomModel.refresh(catalogToo = true)
        }
    }

    // ---- walls ---------------------------------------------------------------------------------

    private fun renderWalls(units: List<JSONObject>) {
        walls.removeAllViews()
        if (units.isEmpty()) {
            walls.columns = 1
            walls.addView(K.emptyState(act, Glyph.ROOM, "No walls yet", "This room has no projectors in it."))
            return
        }
        walls.columns = 0
        for (u in units) walls.addView(wallCard(u))
    }

    private fun wallCard(u: JSONObject): View {
        val wall = u.num("wall", 0)
        val accent = T.parse(u.str("accent"), wall)
        val online = RoomModel.online(u)
        val on = RoomModel.lampOn(u)
        val target = u.optBoolean("target", false)
        val temp = RoomModel.tempC(u)
        val name = u.str("name").ifEmpty { "Wall ${wall + 1}" }
        val state = when {
            !online -> "Offline"
            !on -> "Lamp off"
            u.str("app_label").isNotEmpty() -> u.str("app_label")
            else -> RoomModel.runningItem()?.str("label") ?: "Ambient glow"
        }
        val card = K.col(act).apply {
            background = K.surface(act, if (on && online) T.S1 else T.BG, T.R_MEDIUM,
                if (target) accent else T.OUTLINE, if (target) 1.5f else 1f)
            setPadding(T.dp(act, 14f), T.dp(act, 12f), T.dp(act, 10f), T.dp(act, 12f))
            contentDescription = "$name, $state" + if (target) ", remote keys go here" else ""
        }
        val top = K.row(act)
        top.addView(K.text(act, "${wall + 1}", T.HEADLINE, if (on && online) Color.BLACK else accent, T.BOLD).apply {
            gravity = Gravity.CENTER
            background = if (on && online) K.oval(accent) else K.surface(act, 0, 100f, accent, 1.5f)
        }, LinearLayout.LayoutParams(T.dp(act, 34f), T.dp(act, 34f)))
        // The wall the Remote tab drives: a remote mark beside the number (plus the accent border).
        if (target) top.addView(K.icon(act, Glyph.REMOTE, accent, 16f, 2f), K.margins(K.wrap(), act, l = 8f))
        top.addView(K.fill(act))
        if (online) {
            top.addView(K.iconButton(act, Glyph.POWER, if (on) "Turn $name off" else "Turn $name on",
                color = if (on) accent else T.TEXT2, fill = if (on) T.tonal(accent) else T.S2, sizeDp = 36f, iconDp = 18f) {
                toggle(u, on)
            })
        }
        card.addView(top)
        card.addView(K.text(act, name, T.HEADLINE - 1f, if (online) T.TEXT else T.TEXT2, T.MEDIUM, lines = 1), K.margins(K.lp(), act, t = 10f))
        val line = K.row(act)
        line.addView(K.text(act, state, T.LABEL, if (!online) T.ALERT else T.TEXT2, lines = 1), K.lp(w = 0, weight = 1f))
        if (temp != null && online) {
            val hot = temp >= 80
            line.addView(K.text(act, "$temp°", T.CAPTION, if (hot) T.ALERT else T.TEXT3, if (hot) T.MEDIUM else T.REGULAR))
        }
        card.addView(line, K.margins(K.lp(), act, t = 2f))
        K.pressable(card, T.R_MEDIUM)
        K.onTap(card) { wallSheet(u) }
        card.setOnLongClickListener {
            K.haptic(it, strong = true)
            aim(u)
            true
        }
        return card
    }

    private fun toggle(u: JSONObject, on: Boolean) {
        val name = u.str("name", "Wall ${u.num("wall") + 1}")
        RoomModel.power(u, !on) { r ->
            val refused = r == null || r.optBoolean("ok", true) == false || r.has("error")
            when {
                refused -> act.say(r?.str("result")?.ifEmpty { null } ?: r?.str("error")?.ifEmpty { null }
                    ?: "$name didn't answer", alert = true)
                on -> act.snack("$name is off", "Undo") { RoomModel.power(u, true) {} }
                else -> act.say("$name is on")
            }
        }
    }

    private fun aim(u: JSONObject) {
        Net.post("/api/remote/target?wall=${u.num("wall")}") { RoomModel.refresh() }
        act.say("Remote keys go to ${u.str("name", "wall ${u.num("wall") + 1}")}")
    }

    private fun wallSheet(u: JSONObject) {
        val wall = u.num("wall", 0)
        val accent = T.parse(u.str("accent"), wall)
        val name = u.str("name", "Wall ${wall + 1}")
        val online = RoomModel.online(u)
        val on = RoomModel.lampOn(u)
        val temp = RoomModel.tempC(u)
        val sub = listOfNotNull("Projector ${wall + 1}", if (!online) "offline" else if (on) "lamp on" else "lamp off",
            temp?.let { "$it °C" }).joinToString(" · ")
        val sheet = Sheet(act, name, sub)
        val rows = ArrayList<View>()
        if (online) {
            val lamp = K.listRow(act, "Lamp", if (on) "On" else "Off", Glyph.LAMP, accent = accent)
            lamp.addView(K.switch(act, on, accent) { v -> sheet.dismiss(); toggle(u, !v) })
            rows += lamp
            rows += K.listRow(act, "Send remote keys here", "The Remote tab drives this wall", Glyph.REMOTE, accent = accent,
                chevron = !u.optBoolean("target")) { sheet.dismiss(); aim(u) }
            rows += K.listRow(act, "Open the menu on this wall", null, Glyph.MENU, accent = accent) {
                sheet.dismiss()
                Net.post("/api/remote/target?wall=$wall") { Net.post("/api/remote/key?key=menu") { RoomModel.refresh() } }
            }
            rows += K.listRow(act, "Identify", "Shows the wall's number for a few seconds", Glyph.IDENTIFY, accent = accent) {
                sheet.dismiss(); RoomModel.identify(u)
            }
            val app = u.str("app_label")
            // The app goes to another projector; YouTube carries on with the same video at the same place.
            if (app.isNotEmpty()) for (o in RoomModel.units()) {
                if (o.str("unit") == u.str("unit") || !RoomModel.online(o)) continue
                val ow = o.num("wall", 0)
                val on = o.str("name", "Wall ${ow + 1}")
                rows += K.listRow(act, "Move $app to $on", "Projector ${ow + 1}", Glyph.REMOTE, accent = T.parse(o.str("accent"), ow)) {
                    sheet.dismiss()
                    act.say("Moving $app to $on")
                    Net.post("/api/apps/move?unit=${u.str("unit")}&to=${o.str("unit")}") { r ->
                        if (r?.optBoolean("ok", false) == true) act.say(if (r.optBoolean("resumed")) "$app is on $on, at the same place" else "$app is on $on")
                        else act.say(r?.str("error") ?: "No answer", alert = true)
                        RoomModel.refresh()
                    }
                }
            }
            if (app.isNotEmpty()) rows += K.listRow(act, "Close $app", "Back to the room's picture", Glyph.CLOSE, accent = accent) {
                sheet.dismiss()
                Net.post("/api/apps/close?unit=${u.str("unit")}") { r ->
                    if (r?.optBoolean("ok", false) == true) act.say("Closed $app") else act.say(r?.str("error") ?: "No answer", alert = true)
                    RoomModel.refresh()
                }
            }
        } else {
            rows += K.listRow(act, "This wall doesn't answer", "Check that it is plugged in and on the Wi-Fi.", Glyph.WARNING, accent = T.ALERT)
        }
        sheet.content.addView(K.group(act, rows))
        sheet.show()
    }

    // ---- quick actions + media -----------------------------------------------------------------

    private fun renderActions(lit: Int, online: Int) {
        actions.removeAllViews()
        if (online == 0) return
        val allOff = lit > 0
        actions.addView(K.button(act, if (allOff) "All off" else "All on", Glyph.POWER_ALL, K.Style.TONAL,
            accent = if (allOff) T.TEXT else T.PRIMARY) { groupPower(!allOff) }, K.lp(w = 0, weight = 1f))
        actions.addView(View(act), LinearLayout.LayoutParams(T.dp(act, 10f), 1))
        actions.addView(K.button(act, "Wall menu", Glyph.MENU, K.Style.TONAL, accent = T.TEXT) {
            Net.post("/api/remote/key?key=menu") { r ->
                if (r == null || r.has("error")) act.say(r?.str("error") ?: "No answer", alert = true)
                else act.say("Menu opened on ${RoomModel.targetUnit()?.str("name") ?: "the wall"}")
                RoomModel.refresh()
            }
        }, K.lp(w = 0, weight = 1f))
    }

    private fun groupPower(on: Boolean) {
        RoomModel.powerAll(on) { refusals ->
            when {
                refusals.isNotEmpty() -> act.say(refusals.joinToString("\n"), alert = true)
                !on -> act.snack("All walls are off", "Undo") { RoomModel.powerAll(true) {} }
                else -> act.say("All walls are on")
            }
        }
    }

    private fun renderMedia(s: JSONObject?) {
        media.removeAllViews()
        if (s == null) return
        val unit = RoomModel.targetUnit()
        val card = K.card(act)
        card.addView(K.text(act, "PLAYING ON ${unit?.str("name")?.uppercase() ?: "THE WALL"}", T.CAPTION, T.TEXT2, T.MEDIUM).apply { letterSpacing = 0.1f })
        val row = K.row(act)
        row.addView(act.art(Glyph.MUSIC, T.parse(unit?.str("accent"), unit?.num("wall") ?: 0), 52f), LinearLayout.LayoutParams(T.dp(act, 52f), T.dp(act, 52f)))
        row.addView(K.col(act).apply {
            addView(K.text(act, s.str("title", s.str("app", "Something")), T.HEADLINE, T.TEXT, T.MEDIUM, lines = 1))
            val sub = listOf(s.str("artist"), s.str("app")).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) addView(K.text(act, sub, T.LABEL, T.TEXT2, lines = 1), K.margins(K.lp(), act, t = 3f))
        }, K.margins(K.lp(w = 0, weight = 1f), act, l = 14f))
        card.addView(row, K.margins(K.lp(), act, t = 12f))
        val relay = RoomModel.relayFor(unit?.str("unit"))
        val playing = s.optBoolean("playing", false)
        val transport = K.row(act).apply { gravity = Gravity.CENTER }
        fun b(g: Glyph, desc: String, action: String, enabled: Boolean, big: Boolean = false) {
            val v = K.iconButton(act, g, desc, if (big) Color.BLACK else T.TEXT, if (big) T.PRIMARY else 0,
                if (big) 56f else 48f, 20f) { act.media(relay, action, s) }
            v.isEnabled = enabled
            v.alpha = if (enabled) 1f else 0.35f
            transport.addView(v, K.margins(LinearLayout.LayoutParams(T.dp(act, if (big) 56f else 48f), T.dp(act, if (big) 56f else 48f)), act, l = 10f, r = 10f))
        }
        b(Glyph.PREV, "Previous", "prev", s.optBoolean("can_prev", true))
        b(if (playing) Glyph.PAUSE else Glyph.PLAY_TRI, if (playing) "Pause" else "Play", "toggle", true, big = true)
        b(Glyph.NEXT, "Next", "next", s.optBoolean("can_next", true))
        card.addView(transport, K.margins(K.lp(), act, t = 12f))
        media.addView(card)
        fadeIn(card)
    }

    private fun fadeIn(v: View) {
        if (!T.animate(act)) return
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(T.MEDIUM_MS).start()
    }
}
