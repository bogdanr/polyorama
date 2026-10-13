package io.github.bogdanr.polyorama.core.remote

import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes

/**
 * Pages left → right with their number of cards, and the page Home/Back return to.
 * The same layout is compiled into every unit's APK.
 */
data class Layout(val cards: List<Int>, val homePage: Int) {
    val pages: Int get() = cards.size
    init {
        require(cards.isNotEmpty() && cards.all { it > 0 }) { "every page needs a card" }
        require(homePage in cards.indices)
    }
}

/**
 * Which wall the remote commands, and which page each wall shows in panorama mode.
 *
 * The active wall is the chosen [UiState.target]. Until one is chosen it is the wall of the home
 * page (the centre). If the target is not live (asleep, off the network) the nearest live wall
 * stands in, the same on every unit since all apply the same rule to the same inputs.
 *
 * [pagesOf] spreads the pages over the live walls in wall order (one wall → every page on it;
 * 3 pages on 3 walls → one page each; 2 walls → 0,1 | 2). Panorama draws with [panoramaPage]:
 * the inactive walls show the neighbours of the active wall's page and move with it.
 *
 * "Wall order" is [order] when given: the projector numbers in the room's reading order (room
 * plan v7, S6; every unit derives it from the same replicated room). Empty = number order, as
 * before rooms existed. Numbers missing from [order] come after it, by number.
 */
object Walls {
    fun rank(wall: Int, order: List<Int>): Int = order.indexOf(wall).let { if (it >= 0) it else order.size + wall }

    fun sort(live: List<Int>, order: List<Int> = emptyList()): List<Int> =
        if (order.isEmpty()) live.sorted() else live.sortedBy { rank(it, order) }

    fun active(target: Int, layout: Layout, live: List<Int>, order: List<Int> = emptyList()): Int {
        if (live.isEmpty()) return -1
        if (target in live) return target
        if (target < 0) return wallFor(layout.homePage, layout.pages, live, order)
        val t = rank(target, order)
        return sort(live, order).minByOrNull { val r = rank(it, order); kotlin.math.abs(r - t) * 2 + if (r > t) 1 else 0 }!!
    }

    fun wallFor(page: Int, pages: Int, live: List<Int>, order: List<Int> = emptyList()): Int {
        require(live.isNotEmpty())
        val sorted = sort(live, order)
        return sorted[(page.coerceIn(0, pages - 1) * sorted.size) / pages]
    }

    fun pagesOf(wall: Int, pages: Int, live: List<Int>, order: List<Int> = emptyList()): List<Int> =
        (0 until pages).filter { wallFor(it, pages, live, order) == wall }

    /**
     * Panorama: the page row is one strip across the room, centred on the active wall. A wall
     * [n] places (in live order) right of the active one shows the page [n] after the current
     * one, so every wall slides along when the remote moves to another page. Null = no page
     * falls on this wall (past either end of the row, or the wall is not live).
     */
    fun panoramaPage(wall: Int, active: Int, page: Int, pages: Int, live: List<Int>, order: List<Int> = emptyList()): Int? {
        val sorted = sort(live, order)
        val me = sorted.indexOf(wall)
        val a = sorted.indexOf(active)
        if (me < 0 || a < 0) return null
        return (page + me - a).takeIf { it in 0 until pages }
    }
}

/** Something the active wall's agent must do after a press (launch a tile, open settings). */
sealed class Effect {
    data class Activate(val page: Int, val card: Int, val long: Boolean) : Effect()
    object Settings : Effect()
    /**
     * Left/Right while a scene runs with its strip closed: start the previous (-1) or next (+1)
     * scene of the catalogue. The agent does it, with that scene's remembered settings.
     */
    data class SwitchScene(val from: String, val dir: Int) : Effect()
}

/**
 * The launcher's navigation as a pure reducer, run only by the active wall ([writer]).
 * Pages scroll on the active wall; the wall itself changes only on purpose: the wall picker
 * (Up, Left/Right, OK) or the NEXT_WALL key. [live] = walls that can take the menu.
 */
object Nav {
    data class Result(val state: UiState, val effect: Effect? = null, val changed: Boolean = true)

    fun reduce(s: UiState, p: Press, layout: Layout, writer: Int, live: List<Int> = listOf(writer), order: List<Int> = emptyList()): Result {
        val clean = s.sanitized(layout)
        val focus = clean.focus
        val page = clean.page
        val f = focus[page]
        // The last scene (id, seed, settings) stays in the state behind the menu.
        fun next(to: Int, focusAt: Int) = s.copy(
            rev = s.rev + 1,
            writer = writer,
            page = to,
            focus = focus.toMutableList().also { it[to] = focusAt.coerceIn(0, layout.cards[to] - 1) },
            overlay = Overlay.MENU,
            appliedMs = maxOf(s.appliedMs, p.tMs),
            appliedKey = p.key,
            appliedRepeat = p.repeat,
            picker = false,
            pick = -1,
            strip = -1,
        )
        val none = Result(s, changed = false)
        val walls = Walls.sort(live, order)

        if (p.key == Key.HOME) return Result(next(layout.homePage, focus[layout.homePage]))
        when (s.overlay) {
            // An app is in front on the active wall: only Home brings the launcher back.
            Overlay.EXTERNAL -> return none
            // The first press only wakes the menu, it never acts.
            Overlay.AMBIENT -> return if (p.repeat == 0) Result(next(page, f)) else none
            // Status on every wall: Back / OK / Menu close it everywhere, other keys do nothing.
            Overlay.STATUS -> return if (p.repeat == 0 && (p.key == Key.BACK || p.key == Key.OK || p.key == Key.MENU)) {
                Result(next(page, f))
            } else none
            Overlay.SCENE -> return scene(s, p, writer) ?: Result(next(page, f))
            // The wall is a lamp: any press brings the menu back and turns the light off.
            // lightT0 = 0: the lamp goes at once (no fade-out), the user asked for the menu.
            Overlay.LIGHT -> return if (p.repeat == 0) Result(next(page, f).copy(light = s.light.copy(on = false), lightT0 = 0)) else none
            Overlay.MENU -> {}
        }

        // Wall picker: every wall shows its number, Left/Right moves the candidate, OK moves the
        // menu there. Held keys never move it (one press = one wall).
        if (s.picker) {
            val i = walls.indexOf(s.pick).let { if (it < 0) walls.indexOf(writer).coerceAtLeast(0) else it }
            fun pickAt(j: Int) = next(page, f).copy(picker = true, pick = walls[j])
            return when (p.key) {
                Key.LEFT -> if (i > 0 && p.repeat == 0) Result(pickAt(i - 1)) else none
                Key.RIGHT -> if (i < walls.size - 1 && p.repeat == 0) Result(pickAt(i + 1)) else none
                Key.NEXT_WALL -> if (p.repeat == 0) Result(pickAt((i + 1) % walls.size)) else none
                Key.OK, Key.DOWN -> if (p.repeat == 0) Result(next(page, f).copy(target = walls[i])) else none
                Key.BACK, Key.UP -> if (p.repeat == 0) Result(next(page, f)) else none
                Key.MENU, Key.PLAY_PAUSE, Key.HOME -> none
            }
        }

        return when (p.key) {
            Key.LEFT -> when {
                f > 0 -> Result(next(page, f - 1))
                // Holding the key stops at the edge of the page.
                page > 0 && p.repeat == 0 -> Result(next(page - 1, layout.cards[page - 1] - 1))
                else -> none
            }
            Key.RIGHT -> when {
                f < layout.cards[page] - 1 -> Result(next(page, f + 1))
                page < layout.pages - 1 && p.repeat == 0 -> Result(next(page + 1, 0))
                else -> none
            }
            Key.UP -> if (p.repeat == 0 && walls.size > 1) Result(next(page, f).copy(picker = true, pick = writer)) else none
            Key.NEXT_WALL -> if (p.repeat == 0 && walls.size > 1) {
                val i = walls.indexOf(writer)
                Result(next(page, f).copy(target = walls[(i + 1) % walls.size]))
            } else none
            Key.BACK -> if (page != layout.homePage) Result(next(layout.homePage, focus[layout.homePage])) else none
            Key.OK -> if (p.repeat == 0) Result(next(page, f), Effect.Activate(page, f, p.long)) else none
            Key.MENU -> if (p.repeat == 0) Result(next(page, f), Effect.Settings) else none
            Key.DOWN, Key.PLAY_PAUSE, Key.HOME -> none
        }
    }

    /**
     * Keys while a scene runs (art plan v3, "scene settings"). Strip closed: OK/Menu open it, Back
     * returns to the menu, Left/Right switch to the previous/next scene. Strip open: Left/Right
     * pick a setting, Up/Down change it, OK/Menu/Back close it. Null = unknown scene: back to the
     * menu.
     */
    private fun scene(s: UiState, p: Press, writer: Int): Result? {
        val def = Scenes.byId(s.scene) ?: return null
        val none = Result(s, changed = false)
        if (p.repeat != 0) return none // one press = one step; a held key never runs through options
        fun w(n: UiState) = Result(n.copy(rev = s.rev + 1, writer = writer, appliedMs = maxOf(s.appliedMs, p.tMs),
            appliedKey = p.key, appliedRepeat = p.repeat))
        val n = def.settings.size
        if (s.strip !in 0 until n) return when (p.key) {
            Key.OK, Key.MENU -> if (n > 0) w(s.copy(strip = 0)) else none
            Key.BACK -> w(s.copy(overlay = Overlay.MENU, strip = -1))
            // The state is written (rev + 1) only so the effect reaches the agent.
            Key.LEFT, Key.RIGHT -> if (Scenes.all.size > 1) w(s).copy(effect = Effect.SwitchScene(def.id, if (p.key == Key.LEFT) -1 else 1)) else none
            else -> none
        }
        val params = def.normalize(s.params)
        fun change(d: Int): Result {
            val v = (params[s.strip] + d).coerceIn(0, def.settings[s.strip].options.size - 1)
            return if (v == params[s.strip]) none else w(s.copy(params = params.toMutableList().also { it[s.strip] = v }))
        }
        return when (p.key) {
            Key.LEFT -> if (s.strip > 0) w(s.copy(strip = s.strip - 1)) else none
            Key.RIGHT -> if (s.strip < n - 1) w(s.copy(strip = s.strip + 1)) else none
            Key.UP -> change(+1)
            Key.DOWN -> change(-1)
            Key.OK, Key.MENU, Key.BACK -> w(s.copy(strip = -1))
            Key.PLAY_PAUSE, Key.NEXT_WALL, Key.HOME -> none
        }
    }

    /** Start [def] on every wall, from shared show time [t0Ms]. */
    fun startScene(s: UiState, writer: Int, def: SceneDef, params: List<Int>, seed: Long, t0Ms: Long) = s.copy(
        rev = s.rev + 1, writer = writer, overlay = Overlay.SCENE, scene = def.id, seed = seed, sceneT0 = t0Ms,
        params = def.normalize(params), strip = -1, picker = false,
    )

    /** New settings for the running scene (web UI / API). */
    fun sceneParams(s: UiState, writer: Int, def: SceneDef, params: List<Int>) =
        s.copy(rev = s.rev + 1, writer = writer, params = def.normalize(params))

    /** No input for a while: the active wall dims to ambient (plan L4 #6). */
    fun idle(s: UiState, writer: Int) = s.copy(rev = s.rev + 1, writer = writer, overlay = Overlay.AMBIENT, picker = false)

    /**
     * The projector as a lamp (plan light-fixtures v3). On = the wall shows the shaped light
     * (overlay LIGHT); off = back to the menu. [t0Ms] is the shared show time a fade starts at.
     *
     * `lightT0` (plan light-fixtures v7, 5.1/5.2) restarts only when something must fade: off→on
     * (fade in), a new content (its timelines start over), on→off (fade out over the menu). A
     * colour or brightness change on a lit lamp keeps it: no flash through black, and the Sun's
     * rotation and eruptions run on. Off→off keeps 0: nothing to fade.
     */
    fun light(s: UiState, writer: Int, l: LightState, t0Ms: Long): UiState {
        val n = l.normalized()
        val wasOn = s.overlay == Overlay.LIGHT && s.light.on
        val t0 = when {
            n.on && wasOn && n.content == s.light.content -> s.lightT0
            n.on -> t0Ms
            wasOn -> t0Ms
            else -> 0L
        }
        return s.copy(
            rev = s.rev + 1, writer = writer,
            overlay = if (n.on) Overlay.LIGHT else Overlay.MENU,
            light = n, lightT0 = t0, picker = false, pick = -1, strip = -1,
        )
    }

    /** The active wall launched an app (EXTERNAL) or came back to the front (MENU). */
    fun overlay(s: UiState, writer: Int, o: Overlay) = s.copy(rev = s.rev + 1, writer = writer, overlay = o)
}
