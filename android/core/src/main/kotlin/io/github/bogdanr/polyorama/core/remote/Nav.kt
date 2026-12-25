package io.github.bogdanr.polyorama.core.remote

import io.github.bogdanr.polyorama.core.scene.PaceAnchor

import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes

/** Where the mood bar sits (menu plan v8, cluster setting `menu_bar`). */
enum class Bar {
    BOTTOM, TOP, LEFT, RIGHT;

    /** Left/right: Up/Down change the mood directly and the bar never takes the focus. */
    val vertical: Boolean get() = this == LEFT || this == RIGHT
    val id: String get() = name.lowercase()

    companion object {
        fun parse(s: String?): Bar = values().firstOrNull { it.id.equals(s, ignoreCase = true) } ?: BOTTOM
    }
}

/**
 * The menu as the active wall sees it (menu plan v6-v8): one row of item ids per [Mood] position,
 * indexed by [Mood.ordinal] (an empty mood is not shown in the bar), where the bar sits, and the
 * ids that can't run on this setup ([off]: they need a camera; dimmed, skipped while running).
 *
 * Built by the agent from the catalogue, the room and the unit's apps; it may differ between units
 * (each has its own apps), which is fine: only the active wall reduces and draws the menu, and a
 * state from another wall is clamped by [UiState.sanitized].
 */
data class Layout(
    val rows: List<List<String>>,
    val bar: Bar = Bar.BOTTOM,
    val off: Set<String> = emptySet(),
) {
    init {
        require(rows.size == Mood.values().size) { "one row per mood position" }
        require(rows[Mood.APPS.ordinal].isNotEmpty()) { "Apps always holds System" }
    }

    val pages: Int get() = rows.size
    val cards: List<Int> get() = rows.map { it.size }
    /** Positions in the bar, in order: the moods that have items, then Apps. */
    val shown: List<Int> = rows.indices.filter { rows[it].isNotEmpty() }
    /** Where a fresh state starts: the first mood with items (Calm). */
    val homePage: Int get() = shown.first()

    fun item(page: Int, card: Int): String? = rows.getOrNull(page)?.getOrNull(card)

    /** (position, index) of [id] in a mood row (never in Apps), or null. */
    fun find(id: String): Pair<Int, Int>? {
        for (m in rows.indices) {
            if (m == Mood.APPS.ordinal) continue
            val i = rows[m].indexOf(id)
            if (i >= 0) return m to i
        }
        return null
    }

    companion object {
        /** The bare minimum: the catalogue on one wall, no floor, no apps (tests, simulator). */
        fun of(bar: Bar = Bar.BOTTOM, apps: List<String> = listOf("system")) = Layout(Catalog.rows(floor = false, apps = apps), bar)
    }
}

/**
 * Which wall the remote commands.
 *
 * The active wall is the chosen [UiState.target]. Until one is chosen it is the centre wall (the
 * middle of the live walls in wall order). If the target is not live (asleep, off the network) the
 * nearest live wall stands in, the same on every unit since all apply the same rule to the same
 * inputs. The menu is drawn on the active wall only (menu plan v6); the other walls keep showing
 * what runs, or preview the focused item.
 *
 * "Wall order" is [order] when given: the projector numbers in the room's reading order (room
 * plan v7, S6; every unit derives it from the same replicated room). Empty = number order, as
 * before rooms existed. Numbers missing from [order] come after it, by number.
 */
object Walls {
    fun rank(wall: Int, order: List<Int>): Int = order.indexOf(wall).let { if (it >= 0) it else order.size + wall }

    fun sort(live: List<Int>, order: List<Int> = emptyList()): List<Int> =
        if (order.isEmpty()) live.sorted() else live.sortedBy { rank(it, order) }

    fun active(target: Int, live: List<Int>, order: List<Int> = emptyList()): Int {
        if (live.isEmpty()) return -1
        if (target in live) return target
        if (target < 0) return centre(live, order)
        val t = rank(target, order)
        return sort(live, order).minByOrNull { val r = rank(it, order); kotlin.math.abs(r - t) * 2 + if (r > t) 1 else 0 }!!
    }

    /**
     * The default wall: the one at a third of the live walls in wall order (the middle of three,
     * the first of two). Same rule as before the menu plan (the wall of the middle page of three),
     * so units on mixed builds still agree on the active wall.
     */
    fun centre(live: List<Int>, order: List<Int> = emptyList()): Int {
        require(live.isNotEmpty())
        val sorted = sort(live, order)
        return sorted[sorted.size / 3]
    }
}

/** Something the active wall's agent must do after a press (launch an item, open settings). */
sealed class Effect {
    /** OK on the item at ([page] = mood position, [card]) of the active wall's layout. */
    data class Activate(val page: Int, val card: Int, val long: Boolean) : Effect()
    object Settings : Effect()
    /**
     * A key while something runs (no menu): start catalogue item [id] (a scene id or
     * [Catalog.AMBIENT]), with its remembered settings. The agent does it.
     */
    data class Start(val id: String) : Effect()
    /**
     * An arrow while a scene that handles its own arrows runs, strip closed (archaeology: turn
     * and zoom the artefact). [repeat] counts the auto-repeats of a held key. Changes no state.
     */
    /** [scene]: whose key it is (empty = Archaeology, the first scene to take keys). */
    data class SceneKey(val key: Key, val repeat: Int, val scene: String = "") : Effect()
}

/**
 * The launcher's navigation as a pure reducer, run only by the active wall ([writer]); menu plan
 * v6-v8. The room keeps running behind the menu; the menu is a mood bar plus the focused mood's
 * item row, and the same keys work while something runs without the menu:
 *
 *  - menu, bar at the bottom/top: Up/Down move between the bar and the items, Left/Right move
 *    inside the focused row (on the bar: change mood, the items follow at once);
 *  - menu, bar left/right: Up/Down change the mood, Left/Right the item; the bar never has focus;
 *  - OK starts the focused item; Back closes the menu at once, whatever runs keeps running;
 *  - running, no menu: Left/Right = the wall to the left/right takes the remote and the menu
 *    (wall order, stops at the ends; owner 2026-11-11: arrows changing the scene was the wrong
 *    scheme; the scene changes only from the menu); alone, nothing. Up/Down belong to the scene (owner 2026-12-04:
 *    they jumped to another mood's item, a mistake): Archaeology and VMS-1 take them, elsewhere they do nothing.
 *    OK = the scene's settings strip, Back/Menu = the menu, focused on what runs;
 *  - Home is the same everywhere and at once (owner 2026-11-14): whatever runs or is open (a scene, the ambient
 *    field, an app in front, status, the lamp, a settings strip, the wall picker) is left, on every wall, and the
 *    main menu is there, on the item that ran. Back and Menu open the menu over what runs; Home ends it.
 *
 * The wall changes only on purpose: Left/Right while running, the wall picker (Up past the top of
 * the menu, Left/Right, OK) or the NEXT_WALL key. [live] = walls that can take the menu.
 */
object Nav {
    data class Result(val state: UiState, val effect: Effect? = null, val changed: Boolean = true)

    private val APPS = Mood.APPS.ordinal

    /** The catalogue item running in [s] (scene or ambient field), or null. */
    fun runningId(s: UiState): String? = when (s.overlay) {
        Overlay.SCENE -> Scenes.byId(s.scene)?.id
        // The empty room shows Travellers (plan travellers v1): the menu and carousel start there.
        Overlay.AMBIENT -> Catalog.TRAVELLERS
        else -> null
    }

    fun reduce(s: UiState, p: Press, layout: Layout, writer: Int, live: List<Int> = listOf(writer), order: List<Int> = emptyList(), card: Boolean = false): Result {
        val clean = s.sanitized(layout)
        val none = Result(s, changed = false)
        val walls = Walls.sort(live, order)

        /** Written by this press (rev + 1, the press recorded). */
        fun w(n: UiState) = n.copy(rev = s.rev + 1, writer = writer, appliedMs = maxOf(s.appliedMs, p.tMs),
            appliedKey = p.key, appliedRepeat = p.repeat)

        /** The menu at ([page], [card]); [bar] = the bar holds the focus (never with a vertical bar). */
        fun at(base: UiState, page: Int, card: Int, bar: Boolean = false) = w(base.copy(
            page = page,
            focus = base.focus.toMutableList().also { it[page] = card.coerceIn(0, maxOf(0, layout.cards[page] - 1)) },
            bar = bar && !layout.bar.vertical,
            menu = true, picker = false, pick = -1, strip = -1,
        ))

        /** Open the menu on what runs (its mood, its card), else where it was left. */
        fun open(base: UiState = clean): UiState {
            val here = runningId(base)?.let { layout.find(it) }
            return if (here != null) at(base, here.first, here.second) else at(base, base.page, base.focusOn(base.page))
        }

        // Volume (plan v2): the room's, on every wall, over anything (an app in front, a scene, the
        // lamp); the menu and the overlay stay as they are.
        if (p.key in RoomVolume.KEYS) return s.vol.press(p.key, p.repeat, p.tMs, card)?.let { Result(w(s.copy(vol = it))) } ?: none

        // Home: the main menu, from anything. The menu opens on what ran, and nothing runs behind it any more.
        if (p.key == Key.HOME) {
            val lit = s.overlay == Overlay.LIGHT
            val there = open(clean).copy(overlay = Overlay.MENU, light = if (lit) s.light.copy(on = false) else clean.light, lightT0 = if (lit) 0 else clean.lightT0)
            // (a held Home, or one more press on the menu itself, changes nothing)
            return if (clean.menu && clean.overlay == Overlay.MENU && !clean.picker && clean.strip < 0 && !clean.bar) Result(clean, changed = false) else Result(there)
        }

        // The wall picker over an app (owner 2026-12-04): Up held over YouTube or Plex on the active
        // wall shows every wall's number over what runs, with the menu closed. Left/Right pick,
        // OK moves the remote there (its app, or its launcher, gets the keys), Back/Up cancel.
        if (clean.picker && !clean.menu) return pickOver(clean, p, walls, writer, ::w)

        when (s.overlay) {
            // An app is in front on the active wall: only Home brings the launcher back, menu open.
            Overlay.EXTERNAL -> return if (p.key == Key.HOME) Result(open(clean.copy(overlay = Overlay.MENU))) else none
            // Status on every wall: Back / OK / Menu / Home close it everywhere, other keys do nothing.
            Overlay.STATUS -> return if (p.repeat == 0 && p.key in setOf(Key.BACK, Key.OK, Key.MENU, Key.HOME)) {
                Result(open(clean.copy(overlay = Overlay.MENU)))
            } else none
            // The wall is a lamp: any press brings the menu back and turns the light off.
            // lightT0 = 0: the lamp goes at once (no fade-out), the user asked for the menu.
            Overlay.LIGHT -> return if (p.repeat == 0) {
                Result(open(clean.copy(overlay = Overlay.MENU, light = s.light.copy(on = false), lightT0 = 0)))
            } else none
            Overlay.SCENE, Overlay.AMBIENT -> {
                // A scene this build doesn't know (a newer peer's): the menu over an empty room.
                if (s.overlay == Overlay.SCENE && Scenes.byId(s.scene) == null) {
                    return if (p.repeat == 0) Result(open(clean.copy(overlay = Overlay.MENU))) else none
                }
                if (!s.menu) return running(clean, p, walls, writer, ::w) { Result(open()) }
            }
            Overlay.MENU -> {}
        }
        return menu(clean, p, layout, walls, writer, ::w, ::at, ::open)
    }

    private fun pickOver(clean: UiState, p: Press, walls: List<Int>, writer: Int, w: (UiState) -> UiState): Result {
        val none = Result(clean, changed = false)
        if (p.repeat != 0) return none
        val i = walls.indexOf(clean.pick).let { if (it < 0) walls.indexOf(writer).coerceAtLeast(0) else it }
        fun pickAt(j: Int) = Result(w(clean.copy(pick = walls[j])))
        fun close(target: Int = clean.target) = Result(w(clean.copy(picker = false, pick = -1, target = target)))
        return when (p.key) {
            Key.LEFT -> if (i > 0) pickAt(i - 1) else none
            Key.RIGHT -> if (i < walls.size - 1) pickAt(i + 1) else none
            Key.NEXT_WALL -> pickAt((i + 1) % walls.size)
            Key.OK, Key.DOWN -> close(walls.getOrElse(i) { writer })
            Key.BACK, Key.UP, Key.MENU -> close()
            Key.PLAY_PAUSE, Key.HOME, Key.VOL_UP, Key.VOL_DOWN, Key.MUTE -> none
        }
    }

    /**
     * Open the wall picker over what runs, the menu closed (Up held over an app on the active
     * wall). Alone, or with the picker already open, nothing changes (null).
     */
    fun pickOver(s: UiState, writer: Int, live: List<Int>): UiState? =
        if (live.size < 2 || s.picker) null
        else s.copy(rev = s.rev + 1, writer = writer, picker = true, pick = writer, menu = false, bar = false, strip = -1)

    private fun menu(
        clean: UiState, p: Press, layout: Layout, walls: List<Int>, writer: Int,
        w: (UiState) -> UiState,
        at: (UiState, Int, Int, Boolean) -> UiState,
        open: (UiState) -> UiState,
    ): Result {
        val none = Result(clean, changed = false)
        val page = clean.page
        val f = clean.focusOn(page)
        val onBar = clean.bar && !layout.bar.vertical
        val shown = layout.shown
        val pos = shown.indexOf(page)
        val n = layout.cards[page]
        fun here(bar: Boolean = onBar) = at(clean, page, f, bar)
        /** Another mood position, on its remembered item; Up/Down from a vertical bar, Left/Right on a bar. */
        fun mood(d: Int): Result = shown.getOrNull(pos + d)?.let { Result(at(clean, it, clean.focusOn(it), onBar)) } ?: none
        /**
         * Another item; past the end of the row, the next mood's first item (past the start, the
         * previous mood's last), Apps included. The ends of the bar stop.
         */
        fun item(d: Int): Result {
            if (onBar) return none
            if (f + d in 0 until n) return Result(at(clean, page, f + d, false))
            val next = shown.getOrNull(pos + d) ?: return none
            return Result(at(clean, next, if (d > 0) 0 else layout.cards[next] - 1, false))
        }
        val picker = { if (p.repeat == 0 && walls.size > 1) Result(here().copy(picker = true, pick = writer)) else none }

        // Wall picker: every wall shows its number, Left/Right moves the candidate, OK moves the
        // menu there. Held keys never move it (one press = one wall).
        if (clean.picker) {
            val i = walls.indexOf(clean.pick).let { if (it < 0) walls.indexOf(writer).coerceAtLeast(0) else it }
            fun pickAt(j: Int) = here().copy(picker = true, pick = walls[j])
            return when (p.key) {
                Key.LEFT -> if (i > 0 && p.repeat == 0) Result(pickAt(i - 1)) else none
                Key.RIGHT -> if (i < walls.size - 1 && p.repeat == 0) Result(pickAt(i + 1)) else none
                Key.NEXT_WALL -> if (p.repeat == 0) Result(pickAt((i + 1) % walls.size)) else none
                Key.OK, Key.DOWN -> if (p.repeat == 0) Result(here().copy(target = walls[i])) else none
                Key.BACK, Key.UP -> if (p.repeat == 0) Result(here()) else none
                Key.MENU, Key.PLAY_PAUSE, Key.HOME, Key.VOL_UP, Key.VOL_DOWN, Key.MUTE -> none
            }
        }

        when (p.key) {
            // Back closes the menu at once (menu plan v8); with nothing behind it, the room comes
            // alive with the ambient field rather than staying on an empty menu.
            Key.BACK -> return if (p.repeat != 0) none else Result(w(clean.copy(
                overlay = if (clean.overlay == Overlay.MENU) Overlay.AMBIENT else clean.overlay,
                menu = false, bar = false, picker = false, pick = -1,
            )))
            Key.HOME -> return Result(open(clean))
            Key.MENU -> return if (p.repeat == 0) Result(here(), Effect.Settings) else none
            Key.NEXT_WALL -> return if (p.repeat == 0 && walls.size > 1) {
                val i = walls.indexOf(writer)
                Result(here().copy(target = walls[(i + 1) % walls.size]))
            } else none
            Key.OK -> return when {
                p.repeat != 0 -> none
                onBar -> Result(here(false))
                else -> Result(here(), Effect.Activate(page, f, p.long))
            }
            Key.PLAY_PAUSE -> return none
            else -> {}
        }

        if (layout.bar.vertical) return when (p.key) {
            // The bar reads top → bottom (Calm … Party, Apps): Up = the position above.
            Key.UP -> if (pos == 0) picker() else mood(-1)
            Key.DOWN -> mood(+1)
            Key.LEFT -> item(-1)
            Key.RIGHT -> item(+1)
            else -> none
        }
        // Horizontal bar: the items sit above a bottom bar, below a top bar.
        val toBar = if (layout.bar == Bar.BOTTOM) Key.DOWN else Key.UP
        return when {
            p.key == Key.LEFT -> if (onBar) mood(-1) else item(-1)
            p.key == Key.RIGHT -> if (onBar) mood(+1) else item(+1)
            p.key == toBar -> if (onBar) {
                // Past the top of the menu (a top bar): the wall picker.
                if (layout.bar == Bar.TOP) picker() else none
            } else if (p.repeat == 0) Result(here(true)) else none
            // Away from the bar: into the items, or past the top of the menu (bottom bar).
            else -> if (onBar) Result(here(false)) else if (layout.bar == Bar.BOTTOM) picker() else none
        }
    }

    /**
     * The mouse on the menu (plan mouse v1): item [card] of mood [page] takes the focus (-1 = the item that mood
     * remembers), and [open] also starts it, as OK does. Only on an open menu; the wall picker keeps the remote's keys.
     *
     * No press is recorded: [UiState.appliedKey] null says a pointer moved the focus last (the row then stays where it is
     * under the pointer, [MenuRow]). [UiState.appliedMs] stops [POINT_SLACK_MS] before [tMs]: a key reaches the launcher
     * a little after the mouse does (the key filter), and an Enter pressed just before the pointer moved must still count.
     */
    fun point(s: UiState, layout: Layout, writer: Int, page: Int, card: Int, open: Boolean, tMs: Long): Result {
        val clean = s.sanitized(layout)
        val none = Result(s, changed = false)
        if (!clean.menu || clean.picker || clean.overlay !in MENU_OVER || page !in layout.shown) return none
        val c = if (card < 0) clean.focusOn(page) else card
        if (c >= layout.cards[page]) return none
        val effect = if (open) Effect.Activate(page, c, false) else null
        if (page == clean.page && c == clean.focusOn(page) && !clean.bar) return Result(s, effect, changed = false)
        return Result(clean.copy(
            rev = s.rev + 1, writer = writer, appliedMs = maxOf(s.appliedMs, tMs - POINT_SLACK_MS), appliedKey = null, appliedRepeat = 0,
            page = page, focus = clean.focus.toMutableList().also { it[page] = c }, bar = false, strip = -1,
        ), effect)
    }

    private val MENU_OVER = setOf(Overlay.MENU, Overlay.SCENE, Overlay.AMBIENT)
    const val POINT_SLACK_MS = 300L

    /**
     * Keys while something runs with the menu closed. A scene's settings strip (art plan v3) keeps
     * its keys while open: Left/Right pick a setting, Up/Down change it, OK/Menu/Back close it.
     * Closed: Left/Right = the neighbouring wall ([side]; alone: nothing), Up/Down = the scene's own
     * (Archaeology, VMS-1; nothing elsewhere: never another scene or mood, owner 2026-12-04),
     * OK = the strip (or the menu when there is none), Back/Menu/Home = the menu. A held key never
     * runs through items or walls.
     */
    private fun running(
        s: UiState, p: Press, walls: List<Int>, writer: Int,
        w: (UiState) -> UiState, menu: () -> Result,
    ): Result {
        val none = Result(s, changed = false)
        val def = if (s.overlay == Overlay.SCENE) Scenes.byId(s.scene) else null
        if (s.overlay == Overlay.SCENE && def == null) return menu() // unknown scene: the menu
        if (p.key == Key.HOME) return menu()
        val n = def?.settings?.size ?: 0
        // Archaeology (plan archeology v1): the arrows turn and zoom the artefact, held keys too.
        if (def?.id == Scenes.ARCHEOLOGY.id && s.strip !in 0 until n &&
            (p.key == Key.LEFT || p.key == Key.RIGHT || p.key == Key.UP || p.key == Key.DOWN)
        ) return Result(s, Effect.SceneKey(p.key, p.repeat), changed = false)
        // VMS-1 (plan VMS-1 v1): the arrows are its cursor and OK plays the note, held keys too. Back, Menu and Home stay the room's.
        if (def != null && Scenes.isVms(def.id) && (p.key == Key.LEFT || p.key == Key.RIGHT || p.key == Key.UP || p.key == Key.DOWN || p.key == Key.OK))
            return Result(s, Effect.SceneKey(p.key, p.repeat, def.id), changed = false)
        if (p.repeat != 0) return none
        // Ferestre (owner 2026-12-12: "să deschidem fereastra cu telecomanda"): OK opens or shuts the room's windows; Up
        // and Down go to the next and the previous place (owner 2026-12-22). Its one setting (sound) is set from the phone or the web page.
        if (def?.id == Scenes.WINDOWS.id && s.strip !in 0 until n && (p.key == Key.OK || p.key == Key.UP || p.key == Key.DOWN))
            return Result(s, Effect.SceneKey(p.key, p.repeat, def.id), changed = false)
        if (def != null && s.strip in 0 until n) {
            val params = def.normalize(s.params)
            fun change(d: Int): Result {
                val st = def.settings[s.strip]
                // In menu order ([Setting.order]), not index order.
                var k = st.order.indexOf(params[s.strip])
                do k += d while (k in st.order.indices && Scenes.skipOption(def, st.key, st.options[st.order[k]], params))
                val v = st.order.getOrNull(k) ?: return none
                return if (v == params[s.strip]) none else Result(w(paced(s, def, params.toMutableList().also { it[s.strip] = v }, p.tMs)))
            }
            return when (p.key) {
                Key.LEFT -> if (s.strip > 0) Result(w(s.copy(strip = s.strip - 1))) else none
                Key.RIGHT -> if (s.strip < n - 1) Result(w(s.copy(strip = s.strip + 1))) else none
                Key.UP -> change(+1)
                Key.DOWN -> change(-1)
                Key.OK, Key.MENU, Key.BACK -> Result(w(s.copy(strip = -1)))
                Key.PLAY_PAUSE, Key.NEXT_WALL, Key.HOME, Key.VOL_UP, Key.VOL_DOWN, Key.MUTE -> none
            }
        }
        return when (p.key) {
            Key.OK -> if (n > 0) Result(w(s.copy(strip = 0))) else menu()
            Key.BACK, Key.MENU -> menu()
            Key.LEFT -> side(s, walls, writer, -1, w)
            Key.RIGHT -> side(s, walls, writer, +1, w)
            // Reserved for what happens inside the scene (owner 2026-12-04); they used to start another mood's item.
            // Anaglyph and ChromaDepth: the next / previous shape, round in menu order (owner the same day).
            Key.UP, Key.DOWN -> if (def != null && def.id in Scenes.UP_DOWN_SHAPE) shape(s, def, if (p.key == Key.UP) 1 else -1, p.tMs, w) else none
            Key.PLAY_PAUSE, Key.NEXT_WALL, Key.HOME, Key.VOL_UP, Key.VOL_DOWN, Key.MUTE -> none
        }
    }

    /** Scene [def]'s `shape` [d] steps on in menu order, round from the last to the first ([Scenes.UP_DOWN_SHAPE]). */
    private fun shape(s: UiState, def: SceneDef, d: Int, tMs: Long, w: (UiState) -> UiState): Result {
        val i = def.index("shape")
        if (i < 0) return Result(s, changed = false)
        val params = def.normalize(s.params)
        val st = def.settings[i]
        var k = st.order.indexOf(params[i]).coerceAtLeast(0)
        var left = st.order.size
        do { k = Math.floorMod(k + d, st.order.size); left-- } while (left > 0 && Scenes.skipOption(def, st.key, st.options[st.order[k]], params))
        val v = st.order[k]
        return if (v == params[i]) Result(s, changed = false) else Result(w(paced(s, def, params.toMutableList().also { it[i] = v }, tMs)))
    }

    /** The usable items of mood row [page]: (index in the row, id), camera items left out without one. */
    private fun usable(layout: Layout, page: Int) =
        layout.rows[page].withIndex().filter { it.value !in layout.off }.map { it.index to it.value }

    /**
     * The previous/next item of the running carousel, as (page, card, id): past the end of a mood,
     * the next mood's first item (past the start, the previous mood's last). Never Apps; round the
     * whole catalogue, so Left/Right is an endless carousel.
     */
    private fun next(s: UiState, layout: Layout, d: Int): Triple<Int, Int, String>? {
        val id = runningId(s) ?: return null
        val all = (0 until APPS).flatMap { m -> usable(layout, m).map { (card, item) -> Triple(m, card, item) } }
        if (all.size < 2) return null
        val i = all.indexOfFirst { it.third == id }.takeIf { it >= 0 } ?: return null
        return all[Math.floorMod(i + d, all.size)]
    }

    /**
     * Left/Right while running: the remote (and the menu, when it opens) moves to
     * the wall beside this one in wall order. The ends stop: the room's left edge is not its right.
     */
    private fun side(s: UiState, walls: List<Int>, writer: Int, d: Int, w: (UiState) -> UiState): Result {
        val i = walls.indexOf(writer)
        val to = walls.getOrNull(if (i < 0) -1 else i + d) ?: return Result(s, changed = false)
        return Result(w(s.copy(target = to)))
    }

    /**
     * Start [def] on every wall, from shared show time [t0Ms]; the menu closes. A scene with a
     * journey ([SceneDef.trip], the time machine) that is already running is not started again:
     * the new settings are a trip from where it is (owner 2026-11-27: "Întoarcerea acasă nu face
     * călătoria prin timp": picking Home started the scene anew, and a new scene begins at home).
     */
    fun startScene(s: UiState, writer: Int, def: SceneDef, params: List<Int>, seed: Long, t0Ms: Long): UiState {
        if (def.trip != null && s.overlay == Overlay.SCENE && s.scene == def.id && s.sceneT0 != 0L)
            return paced(s, def, params, t0Ms).copy(rev = s.rev + 1, writer = writer, strip = -1, picker = false, menu = false, bar = false)
        return s.copy(
            rev = s.rev + 1, writer = writer, overlay = Overlay.SCENE, scene = def.id, seed = seed, sceneT0 = t0Ms,
            params = def.normalize(params), strip = -1, picker = false, menu = false, bar = false, pace = PaceAnchor(),
        )
    }

    /**
     * A cue for the running scene [sceneId] (the Snow Globe, plan snow-globe v1 SG8: someone shook the pad, jumped...):
     * it rides in [UiState.pace], stamped with the shared show ms it happened, so every wall plays it at once.
     */
    fun sceneCue(s: UiState, writer: Int, sceneId: String, cue: PaceAnchor): UiState =
        if (s.overlay != Overlay.SCENE || s.scene != sceneId) s else s.copy(rev = s.rev + 1, writer = writer, pace = cue)

    /** New settings for the running scene (web UI / API). */
    fun sceneParams(s: UiState, writer: Int, def: SceneDef, params: List<Int>, nowMs: Long) =
        paced(s, def, params, nowMs).copy(rev = s.rev + 1, writer = writer)

    /**
     * [s] with new [params]; when they change the scene's speed, the travel clock is re-anchored at
     * [nowMs] (shared show ms) so everything carries on from where it is (plan travellers v1, T9).
     */
    fun paced(s: UiState, def: SceneDef, params: List<Int>, nowMs: Long): UiState {
        val next = def.normalize(params)
        // A journey (plan time-machine v1): the anchor says when the destination changed and from where.
        def.trip?.let { key ->
            val i = def.index(key)
            val old = def.normalize(s.params)[i]
            if (next[i] == old || s.sceneT0 == 0L) return s.copy(params = next)
            return s.copy(params = next, pace = io.github.bogdanr.polyorama.core.timemachine.TimeMachine.changed(def, s.params, s.sceneT0, s.pace, nowMs, old))
        }
        val pace = def.pace ?: return s.copy(params = next)
        val old = pace.rate(def, s.params)
        if (pace.rate(def, next) == old || s.sceneT0 == 0L) return s.copy(params = next)
        return s.copy(params = next, pace = s.pace.changed(s.sceneT0, nowMs, old))
    }

    // ---- Silent commands (phone-remote plan v2, S1.2) -------------------------------------------
    //
    // The phone and the web UI change what runs without opening the menu: the walls crossfade, a
    // menu left open closes (it would hide what was just started), the target wall doesn't move.
    // The menu's remembered item follows what runs, so a later IR press opens on it (Nav.open).

    /**
     * Remember [id] as the focused item of its mood. [page], [focus] and [bar] move; [menu],
     * [target] and the picker stay as they are. An id the layout doesn't hold (an app, or an item
     * this build doesn't know) leaves the state alone.
     */
    fun quiet(s: UiState, layout: Layout, id: String): UiState {
        val here = layout.find(id) ?: return s
        val f = List(layout.pages) { s.focusOn(it) }.toMutableList()
        f[here.first] = here.second
        return s.copy(page = here.first, focus = f, bar = false)
    }

    /**
     * [def] starts on every wall without opening the menu, focused on it. A menu already open
     * closes, as it does for a start from the wall (the scene steps aside under an open menu), and
     * the picker closes: the choice is made.
     */
    fun quietStart(s: UiState, writer: Int, layout: Layout, def: SceneDef, params: List<Int>, seed: Long, t0Ms: Long) =
        quiet(startScene(s, writer, def, params, seed, t0Ms), layout, def.id)

    /** The ambient field on every wall; no menu opens, and one left open closes. */
    fun quietAmbient(s: UiState, writer: Int, layout: Layout) = quiet(
        s.copy(
            rev = s.rev + 1, writer = writer, overlay = Overlay.AMBIENT, bar = false,
            strip = -1, picker = false, pick = -1, menu = false,
        ),
        layout, Catalog.TRAVELLERS,
    )

    /** The next/previous item of the running carousel ([next]) as an id, for the caller to start. */
    fun quietStep(s: UiState, layout: Layout, d: Int): String? = next(s, layout, d)?.third

    /** The room's volume from the web UI, the phone or HA (volume plan v2); nothing else moves. */
    fun volume(s: UiState, writer: Int, v: RoomVolume) = s.copy(rev = s.rev + 1, writer = writer, vol = v)

    /** The wall the remote commands, without touching the menu (the phone's projector rail). */
    fun quietTarget(s: UiState, writer: Int, wall: Int) = s.copy(rev = s.rev + 1, writer = writer, target = wall)

    /**
     * No input for a while (plan L4 #6): an open menu closes over what runs; an empty menu dims to
     * the ambient field.
     */
    fun idle(s: UiState, writer: Int) = s.copy(
        rev = s.rev + 1, writer = writer, picker = false, pick = -1, menu = false, bar = false,
        overlay = if (s.overlay == Overlay.MENU) Overlay.AMBIENT else s.overlay,
    )

    /**
     * The projector as a lamp (plan light-fixtures v3). On = the wall shows the shaped light
     * (overlay LIGHT); off = back to the menu. [t0Ms] is the shared show time a fade starts at.
     *
     * `lightT0` (plan light-fixtures v7, 5.1/5.2) restarts only when something must fade: off→on
     * (fade in), a new content (its timelines start over), on→off (fade out over the menu). A
     * colour or brightness change on a lit lamp keeps it: no flash through black, and the Sun's
     * rotation and eruptions run on. Off→off keeps 0: nothing to fade.
     *
     * A new entrance on a lit lamp, or [replay], plays the entrance again on every wall (owner
     * 2026-11-28: 'when I click it so I can see it on walls how it behaves').
     */
    fun light(s: UiState, writer: Int, l: LightState, t0Ms: Long, replay: Boolean = false): UiState {
        val n = l.normalized()
        val wasOn = s.overlay == Overlay.LIGHT && s.light.on
        val t0 = when {
            n.on && wasOn && n.content == s.light.content && n.transition == s.light.transition && !replay -> s.lightT0
            n.on -> t0Ms
            wasOn -> t0Ms
            else -> 0L
        }
        return s.copy(
            rev = s.rev + 1, writer = writer,
            overlay = if (n.on) Overlay.LIGHT else Overlay.MENU,
            light = n, lightT0 = t0, picker = false, pick = -1, strip = -1, menu = !n.on, bar = false,
        )
    }

    /**
     * The active wall launched an app (EXTERNAL), came back to the front (MENU), or something else
     * took the room (AMBIENT, STATUS): the menu closes, except over an empty room.
     */
    fun overlay(s: UiState, writer: Int, o: Overlay) =
        s.copy(rev = s.rev + 1, writer = writer, overlay = o, menu = o == Overlay.MENU, bar = false, picker = false)
}
