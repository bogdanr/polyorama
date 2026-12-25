package io.github.bogdanr.polyorama.core.remote

import io.github.bogdanr.polyorama.core.archeology.ArchWalls
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.scene.SceneDef

/**
 * One unit's share of the cluster remote (launcher plan L5), with no I/O: the agent feeds it the
 * keys this unit hears, the datagrams it receives and a 1 s tick, and sends what comes back.
 * The host simulator drives the same class.
 *
 *  - Every key this unit hears is pooled and sent to the peers (twice: UDP may drop one).
 *  - Only the **active wall** (the chosen target wall, [Walls.active]) applies presses and
 *    writes the [UiState]; the others render the state they receive.
 *  - A unit that becomes active (picked, or the previous wall dropped out) replays
 *    the pooled presses newer than the state's last applied press.
 *  - With no live peer (or [cluster] off) the unit is simply alone: it is the active wall.
 */
class RemoteNode(
    val wall: Int,
    layout: Layout,
    private val windowMs: Long = 120,
    private val liveTimeoutMs: Long = 3_000,
) {
    class Out(val send: List<Msg> = emptyList(), val effects: List<Effect> = emptyList(), val changed: Boolean = false) {
        operator fun plus(o: Out) = Out(send + o.send, effects + o.effects, changed || o.changed)
    }

    /** Off = no peers: no datagrams in or out, every page on this wall. */
    var cluster = true
    /** This unit's lamp/screen is on. A sleeping unit is not live and never active. */
    var awake = true
    /** This unit has a USB sound card (the 5.1 speakers). */
    var card = false
    /**
     * A screen of ours that takes the remote is in front here (Muse lab, Sport, a lesson). The room's state can still
     * come to say "menu" (another wall stood in for this one while the Wi-Fi was gone), and the menu hidden under the
     * screen then acted on the press as well (2026-12-25: OK started a recording and opened the lab again over it).
     */
    var screenInFront: () -> Boolean = { false }
    /** 0 = never: otherwise the active wall dims to ambient after this long without a press. */
    var idleMs = 0L
    /** Projector numbers in the room's reading order ([Walls]); empty = number order. */
    var order: List<Int> = emptyList()
    /**
     * Projectors on the ceiling or the floor (room plan v7): they don't take menu pages while a
     * wall projector is live; alone, they do. Every unit has the same room, so all agree.
     */
    var aside: Set<Int> = emptySet()

    /**
     * The menu this unit draws and reduces with (menu plan v8). It changes without a rebuild when
     * the bar moves, apps are added, a floor projector or a camera comes or goes: [relayout].
     */
    var layout: Layout = layout
        private set

    var state = UiState(rev = 0, writer = -1, page = layout.homePage, focus = List(layout.pages) { 0 })
        .sanitized(layout)
        private set
    val pool = InputPool(windowMs)
    var applied = 0
        private set

    private val peers = HashMap<Int, Long>()
    /** Walls that said they sleep (their Hello: awake = false). A wall merely not heard is not here. */
    private val asleep = HashSet<Int>()
    /** Peers that said they have a USB sound card. */
    private val cards = HashSet<Int>()
    /** While standing in for a target that is only unheard: since when, and whether an app was in front then. */
    private var standSinceMs = 0L
    private var standOverApp = false
    private var seq = 0L
    private var lastInputMs = Long.MIN_VALUE
    private var wasActive = false
    /** The latest time a caller gave: [write] fills the live walls' artefacts with it. */
    private var seenMs = 0L

    fun live(nowMs: Long): List<Int> {
        val all = everyLive(nowMs)
        return all.filter { it !in aside }.ifEmpty { all }
    }

    /**
     * Every live projector, the ceiling and the floor ([aside]) included: what the room does as a
     * whole (a video darkens them all) goes here; [live] is the remote's wall picker.
     */
    fun everyLive(nowMs: Long): List<Int> {
        seenMs = maxOf(seenMs, nowMs)
        val l = if (cluster) peers.filter { nowMs - it.value <= liveTimeoutMs }.keys.toMutableList() else mutableListOf()
        if (awake) l += wall
        return Walls.sort(l.distinct(), order)
    }

    /** A live projector of the room has a USB sound card: the volume keys mind it whichever wall applies them. */
    fun cardInRoom(nowMs: Long) = card || everyLive(nowMs).any { it != wall && it in cards }

    /** The wall the remote commands now, or -1 if nothing is awake. */
    fun activeWall(nowMs: Long): Int = Walls.active(state.target, live(nowMs), order)

    fun isActive(nowMs: Long) = activeWall(nowMs) == wall

    /**
     * A key heard by this unit's IR receiver. [tMs] is when the key happened (its input event time
     * in shared time), not when the main thread got to it: every receiver hears the same press at
     * once, and the pool merges the copies by this time (snappy plan v1, H1: a wall 230 ms behind
     * turned each press into two).
     */
    fun local(key: Key, repeat: Int, long: Boolean, nowMs: Long, tMs: Long = nowMs): Out {
        val p = Press(wall, ++seq, key, repeat, minOf(tMs, nowMs), long)
        val msg = Msg.KeyMsg(wall, p)
        val send = if (cluster) Out(send = listOf(msg, msg)) else Out()
        return send + handle(p, nowMs)
    }

    fun receive(m: Msg, nowMs: Long): Out {
        if (!cluster || m.from == wall) return Out()
        val out = when (m) {
            is Msg.Hello -> {
                if (m.awake) { peers[m.from] = nowMs; asleep -= m.from } else { peers.remove(m.from); asleep += m.from }
                if (m.card) cards += m.from else cards -= m.from
                merge(m.state)
            }
            is Msg.KeyMsg -> { peers.putIfAbsent(m.from, nowMs); handle(m.press, nowMs) }
            is Msg.StateMsg -> merge(m.state)
        }
        return out + settle(nowMs)
    }

    /** Call about once a second: liveness, idle dimming, takeover, and this unit's Hello. */
    fun tick(nowMs: Long): Out {
        peers.entries.removeIf { nowMs - it.value > 10 * liveTimeoutMs }
        var out = settle(nowMs)
        if (idleMs > 0 && state.menu && isActive(nowMs) && lastInputMs != Long.MIN_VALUE &&
            nowMs - lastInputMs > idleMs) {
            out += write(Nav.idle(mine(), wall))
        }
        if (cluster) out += Out(send = listOf(Msg.Hello(wall, awake, state, card = card)))
        return out
    }

    /** Up held over an app on this (active) wall: every wall's number over what runs ([Nav.pickOver]). */
    fun pickOver(nowMs: Long): Out =
        if (!isActive(nowMs)) Out() else mine().let { m -> Nav.pickOver(m, wall, live(nowMs))?.let { write(it, m) } } ?: Out()

    /** The active wall's launcher left the front for an app (EXTERNAL) or came back (MENU). */
    fun setOverlay(o: Overlay, nowMs: Long): Out =
        if (isActive(nowMs) && state.overlay != o) write(Nav.overlay(mine(), wall, o)) else Out()

    /**
     * Start a scene on every wall (art plan v3 1.6). From the active wall (a tile) or from any
     * wall (API, web UI): the state is newer either way, the active wall adopts it like any other.
     */
    fun startScene(def: SceneDef, params: List<Int>, seed: Long, nowMs: Long): Out =
        write(Nav.startScene(if (isActive(nowMs)) mine() else state, wall, def, params, seed, nowMs))

    /** A cue for the running scene (see [Nav.sceneCue]); no-op if [sceneId] is not what runs. */
    fun sceneCue(sceneId: String, cue: io.github.bogdanr.polyorama.core.scene.PaceAnchor): Out =
        if (state.scene == sceneId && state.overlay == Overlay.SCENE) write(Nav.sceneCue(state, wall, sceneId, cue)) else Out()

    /** Change the running scene's settings; no-op if [def] is not the scene in the state. */
    fun setSceneParams(def: SceneDef, params: List<Int>, nowMs: Long): Out =
        if (state.scene == def.id) write(Nav.sceneParams(state, wall, def, params, nowMs)) else Out()

    // ---- Silent commands (phone-remote plan v2, S1.2) -------------------------------------------
    // From the phone or the web UI on any wall: the content changes, a menu left open closes, the
    // target doesn't move.

    /** [def] starts on every wall without opening the menu. */
    fun quietStart(def: SceneDef, params: List<Int>, seed: Long, nowMs: Long): Out =
        write(Nav.quietStart(if (isActive(nowMs)) mine() else state, wall, layout, def, params, seed, nowMs))

    /** The ambient field on every wall, no menu (the phone's "Stop"). */
    fun quietAmbient(nowMs: Long): Out =
        write(Nav.quietAmbient(if (isActive(nowMs)) mine() else state, wall, layout))

    /** The next/previous item of the running carousel, for the caller to start quietly. */
    fun quietStep(d: Int, nowMs: Long): String? =
        Nav.quietStep(if (isActive(nowMs)) mine() else state, layout, d)

    /** The wall the remote commands (the phone's projector rail); the menu stays as it is. */
    fun quietTarget(target: Int): Out = write(Nav.quietTarget(state, wall, target))

    /** The mouse on this wall's menu ([Nav.point]); nothing on a wall the remote doesn't command (its menu isn't drawn). */
    fun point(page: Int, card: Int, open: Boolean, nowMs: Long, tMs: Long = nowMs): Out {
        if (!isActive(nowMs)) return Out()
        lastInputMs = maxOf(lastInputMs, nowMs)
        val base = mine(claim = state.menu && !state.picker)
        val r = Nav.point(base, layout, wall, page, card, open, minOf(tMs, nowMs))
        val effects = Out(effects = listOfNotNull(r.effect))
        return if (r.changed) write(r.state, base) + effects else effects
    }

    /** Back to the menu everywhere (the scene stays in the state, stopped). */
    fun stopScene(): Out =
        if (state.overlay == Overlay.SCENE) write(Nav.overlay(state, wall, Overlay.MENU).copy(strip = -1)) else Out()

    /**
     * The projector as a lamp (plan light-fixtures v3): from Home Assistant or the on-wall menu.
     * Like a scene, the state is newer either way and the active wall adopts it.
     */
    fun setLight(l: LightState, nowMs: Long, replay: Boolean = false): Out =
        write(Nav.light(if (isActive(nowMs)) mine() else state, wall, l, nowMs, replay))

    /**
     * The room's volume (volume plan v2) from any wall: the web UI, the phone, HA, or the seed at start.
     * Same value = nothing sent.
     */
    fun setVolume(v: RoomVolume, nowMs: Long): Out =
        if (v.level == state.vol.level && v.muted == state.vol.muted) Out()
        else write(Nav.volume(if (isActive(nowMs)) mine() else state, wall, v))

    /** A new menu layout (bar position, apps, floor, camera): the state is clamped to it. */
    fun relayout(l: Layout): Out {
        if (l == layout) return Out()
        layout = l
        state = state.sanitized(l)
        return Out(changed = true)
    }

    /** Carry the state over when the agent rebuilds the node after a settings change. */
    fun adopt(s: UiState) {
        if (s.newerThan(state)) state = keepVolume(s.sanitized(layout))
    }

    /** A state from a peer on an older build has no volume: the room's level stays what it was. */
    private fun keepVolume(s: UiState) = if (!s.vol.known && state.vol.known) s.copy(vol = state.vol) else s

    /**
     * Carry state, peer liveness and the input pool over from the node this one replaces. Without
     * the peers, a rebuilt node is alone for ~1 s, takes every page and writes over the active
     * wall (seen on p2 2026-10-12: closing Settings rebuilt the node).
     */
    fun adopt(old: RemoteNode) {
        adopt(old.state)
        if (cluster && old.cluster) { peers.putAll(old.peers); asleep += old.asleep; cards += old.cards }
        card = old.card
        standSinceMs = old.standSinceMs
        standOverApp = old.standOverApp
        old.pool.since(Long.MIN_VALUE).forEach { pool.offer(it) }
        lastInputMs = old.lastInputMs
        seq = old.seq
        order = old.order
        aside = old.aside
    }

    private fun handle(p: Press, nowMs: Long): Out {
        if (!pool.offer(p)) return Out()
        lastInputMs = maxOf(lastInputMs, nowMs)
        // Not active: settle() only records that. Just became active without noticing (a state
        // was merged in between): settle() replays the pool, p included.
        if (!isActive(nowMs) || !wasActive) return settle(nowMs)
        return apply(p, nowMs)
    }

    private fun apply(p: Press, nowMs: Long): Out {
        if (state.covers(p, windowMs)) return Out()
        if (state.overlay == Overlay.MENU && p.key != Key.HOME && screenInFront())
            return write(Nav.overlay(state, wall, Overlay.EXTERNAL)) + apply(p, nowMs)
        val base = mine(claim = usesMenuHere(p))
        val r = Nav.reduce(base, p, layout, wall, live(nowMs), order, cardInRoom(nowMs))
        // A key the scene takes itself (archaeology: turn, zoom) changes no menu state.
        if (!r.changed) return Out(effects = listOfNotNull(r.effect))
        applied++
        return write(r.state, base) + Out(effects = listOfNotNull(r.effect))
    }

    /**
     * The state as written by this (active) wall. Active without being the target = standing in.
     * For the default centre or a target that said it sleeps, the stand-in becomes the target, so
     * the menu doesn't jump back when the old target wakes up. For a target that is only not heard
     * (the Wi-Fi, a restart; owner 2026-12-17: the remote kept leaving p3 during a Plex film) the
     * target stays, and the remote goes back to it when it is heard again, unless [claim]: the
     * menu was used here ([usesMenuHere]).
     */
    private fun mine(claim: Boolean = false): UiState =
        if (state.target == wall || !(claim || takesOver())) state
        else ArchWalls.reconcile(state, state.copy(target = wall), live(seenMs), order)

    /** Standing in owns the remote at once: no target chosen yet (the centre), or the target said it sleeps. */
    private fun takesOver() = state.target < 0 || state.target in asleep

    /**
     * [p] uses the menu on this stand-in, so the remote stays here (owner 2026-12-17: "we don't hand
     * it back if we already used the remote on the wall where it moved"). Every wall hears every
     * press, so only a press that can't have been meant for the unheard target counts: the menu was
     * already open here, the stand-in has been in charge for [SEE_MS] (a press on its way to the old
     * target doesn't count), it didn't start over an app (keys for Plex reach that wall anyway), and
     * it is not a volume key or a press in the wall picker (which picks a wall itself).
     */
    private fun usesMenuHere(p: Press): Boolean =
        state.target != wall && state.menu && !state.picker && !standOverApp &&
            p.key !in RoomVolume.KEYS && p.tMs - standSinceMs >= SEE_MS

    /**
     * [s] becomes the state; [base] is what it was made from (archaeology: each wall's artefact
     * follows from the change, [ArchWalls]).
     */
    private fun write(s: UiState, base: UiState = state): Out {
        state = ArchWalls.reconcile(base, s, live(seenMs), order)
        return Out(send = if (cluster) listOf(Msg.StateMsg(wall, state)) else emptyList(), changed = true)
    }

    private fun merge(s: UiState): Out {
        if (!s.newerThan(state)) return Out()
        state = keepVolume(s.sanitized(layout)) // from the network: never trust an index (phase P)
        return Out(changed = true)
    }

    /**
     * Became active (page moved here, or the active wall dropped out): replay what it missed.
     * Only recent presses: a key ignored long ago must not act now, in a different state.
     */
    private fun settle(nowMs: Long): Out {
        val active = isActive(nowMs)
        var out = Out()
        if (active && !wasActive) {
            wasActive = true
            standSinceMs = nowMs
            standOverApp = state.overlay == Overlay.EXTERNAL
            for (p in pool.since(maxOf(state.appliedMs, nowMs - REPLAY_MS))) {
                if (!isActive(nowMs)) break // a replayed press moved the menu away again
                out += apply(p, nowMs)
            }
        }
        wasActive = isActive(nowMs)
        return out
    }

    companion object {
        const val REPLAY_MS = 3_000L
        /** A stand-in counts menu presses as its own only after this long in charge ([usesMenuHere]). */
        const val SEE_MS = 2_000L
    }
}
