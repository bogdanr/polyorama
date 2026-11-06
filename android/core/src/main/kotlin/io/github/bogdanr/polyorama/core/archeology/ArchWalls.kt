package io.github.bogdanr.polyorama.core.archeology

import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.remote.Walls
import io.github.bogdanr.polyorama.core.scene.Scenes

/**
 * One artefact per wall (owner 2026-11-06). The strip's `item` is what the active wall shows; the
 * other walls show other artefacts of the same collection, kept in [UiState.picks] (per wall
 * number, the `item` option index it shows, -1 = none yet) so every wall agrees:
 *
 *  - the active wall changes its artefact: only it changes; picking one another wall already
 *    shows swaps the two;
 *  - the remote moves to another wall: nothing on the walls changes, the strip's `item` becomes
 *    what that wall shows;
 *  - a new start or another collection: the active wall shows the chosen one, the others the
 *    next artefacts of the collection, in wall order after it.
 *
 * Run by the wall that writes the state ([io.github.bogdanr.polyorama.core.remote.RemoteNode]),
 * so the picks travel with it; the others only read them ([paramsFor]).
 */
object ArchWalls {
    private val def get() = Scenes.ARCHEOLOGY

    /** Most wall numbers a state keeps picks for (a state from the network is clamped to it). */
    const val MAX_WALLS = 32

    /** The `item` option indexes of [params]' collection, in slot order. */
    private fun items(params: List<Int>): List<Int> {
        val opts = def.settings[def.index("item")].options
        return Artefacts.shown(def.option(params, "collection")).map { opts.indexOf(it) }.filter { it >= 0 }
    }

    /** [s] (written over [old]) with picks for every [live] wall and the strip on the active wall's. */
    fun reconcile(old: UiState, s: UiState, live: List<Int>, order: List<Int> = emptyList()): UiState {
        if (s.scene != def.id) return if (s.picks.isEmpty()) s else s.copy(picks = emptyList())
        val itemAt = def.index("item")
        val collAt = def.index("collection")
        val params = def.normalize(s.params)
        val items = items(params)
        if (items.isEmpty()) return s // no catalog here yet: leave the walls as they are
        val active = Walls.active(s.target, live, order).takeIf { it >= 0 } ?: return s
        val oldParams = def.normalize(old.params)
        val fresh = old.scene != s.scene || old.sceneT0 != s.sceneT0 || oldParams[collAt] != params[collAt]
        val picks = HashMap<Int, Int>()
        if (!fresh) s.picks.forEachIndexed { w, v -> if (v in items) picks[w] = v }

        var sel = params[itemAt]
        val oldActive = Walls.active(old.target, live, order)
        val mine = picks[active]
        if (!fresh && active != oldActive && mine != null) {
            sel = mine // the remote moved here: the strip follows this wall
        } else {
            if (sel !in items) sel = mine ?: items.first()
            val prev = mine ?: oldParams[itemAt]
            if (!fresh && sel != prev) {
                // Picked what another wall shows: that wall takes this one's.
                picks.entries.firstOrNull { it.key != active && it.value == sel }?.let { h ->
                    if (prev in items) h.setValue(prev) else picks.remove(h.key)
                }
            }
        }
        picks[active] = sel

        // Live walls without one: the next artefacts after the active wall's, in wall order after it.
        val sorted = Walls.sort(live.filter { it in 0 until MAX_WALLS }, order)
        val from = sorted.indexOf(active).coerceAtLeast(0)
        val used = picks.values.toMutableSet()
        var k = items.indexOf(sel)
        for (i in 1..sorted.size) {
            val w = sorted[(from + i) % sorted.size]
            if (w in picks) continue
            val step = (1..items.size).firstOrNull { items[(k + it) % items.size] !in used } ?: 1 // more walls than artefacts: repeat
            k = (k + step) % items.size
            picks[w] = items[k]; used += items[k]
        }
        val list = List((picks.keys.maxOrNull() ?: -1) + 1) { picks[it] ?: -1 }
        val outParams = params.toMutableList().also { it[itemAt] = sel }
        return if (list == s.picks && outParams == s.params) s else s.copy(params = outParams, picks = list)
    }

    /** [params] with the `item` that [wall] shows ([picks]); unchanged when it has none. */
    fun paramsFor(params: List<Int>, picks: List<Int>, wall: Int): List<Int> {
        val p = picks.getOrNull(wall)?.takeIf { it >= 0 } ?: return params
        return def.normalize(params).toMutableList().also { it[def.index("item")] = p }
    }
}
