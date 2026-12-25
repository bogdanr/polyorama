package io.github.bogdanr.polyorama.core.remote

import io.github.bogdanr.polyorama.core.scene.PaceAnchor

import io.github.bogdanr.polyorama.core.light.LightState

/**
 * One IR remote, N projectors that may each hear a press or not (launcher plan L5).
 * Everything here is plain data shared by the agent and the host simulator.
 */

/** Remote keys the launcher handles. The agent maps Android keycodes onto these. */
enum class Key { UP, DOWN, LEFT, RIGHT, OK, BACK, MENU, HOME, PLAY_PAUSE, NEXT_WALL, VOL_UP, VOL_DOWN, MUTE }

/**
 * One key-down as heard by one unit. [origin] is the hearing unit's wall index, [seq] its own
 * counter (the transport sends each message twice; (origin, seq) drops the copy), [repeat] the
 * auto-repeat index while held (each unit counts the same IR repeat frames), [tMs] shared
 * (NTP show) time in ms.
 */
data class Press(
    val origin: Int,
    val seq: Long,
    val key: Key,
    val repeat: Int,
    val tMs: Long,
    val long: Boolean = false,
)

/**
 * What a wall currently shows on top of the black background. STATUS: every wall shows its own
 * status at once (owner 2026-10-12), Back/OK/Home close it everywhere. SCENE: every wall renders
 * its window of the running scene ([UiState.scene], art plan v3 1.6).
 */
enum class Overlay { MENU, AMBIENT, EXTERNAL, STATUS, SCENE, LIGHT }

/**
 * Replicated launcher state. Only the active wall writes it; newer = higher (rev, writer).
 * [focus] remembers the focused card per page. [appliedMs] is the shared time of the last press
 * applied: a wall that takes over replays the pooled presses after it.
 *
 * [target] is the wall the remote commands (-1 = not chosen yet: the centre wall). The owner picks
 * it with the wall picker ([picker], candidate [pick]): Up on the menu, Left/Right, OK.
 *
 * Scene state (art plan v3 1.6): [scene] id from [io.github.bogdanr.polyorama.core.scene.Scenes] ("" = none),
 * [seed], [sceneT0] (shared show ms it started at), [params] (option index per setting, in the
 * scene's order) and [strip] (the settings strip on the active wall: selected setting, -1 = closed).
 * Every wall renders f(seed, show time - sceneT0, params): no frames or positions are sent.
 *
 * Menu (menu plan v6-v8): [page] is the focused mood position ([io.github.bogdanr.polyorama.core.catalog.Mood]
 * ordinal), [menu] = the menu is open on the active wall over whatever runs (always true over an
 * empty room, overlay MENU), [bar] = the mood bar holds the focus (horizontal bars only).
 */
data class UiState(
    val rev: Long = 0,
    val writer: Int = -1,
    val page: Int = 0,
    val focus: List<Int> = emptyList(),
    val overlay: Overlay = Overlay.MENU,
    val appliedMs: Long = 0,
    val appliedKey: Key? = null,
    val appliedRepeat: Int = 0,
    val target: Int = -1,
    val picker: Boolean = false,
    val pick: Int = -1,
    val scene: String = "",
    val seed: Long = 0,
    val sceneT0: Long = 0,
    val params: List<Int> = emptyList(),
    val strip: Int = -1,
    /** The projector as a lamp (plan light-fixtures v3): rendered while [overlay] is LIGHT. */
    val light: LightState = LightState(),
    /** Shared show ms the light turned on at: the fade/sweep starts here on every wall. */
    val lightT0: Long = 0,
    val menu: Boolean = true,
    val bar: Boolean = false,
    /** The running scene's travel clock (plan travellers v1, T9): set when its speed changes. */
    val pace: PaceAnchor = PaceAnchor(),
    /** The room's volume (volume plan v2): one level for every wall, each plays it plus its own trim. */
    val vol: RoomVolume = RoomVolume(),
    /**
     * Archaeology (owner 2026-11-06): per wall number, the `item` option index it shows (-1 = none),
     * so each wall has its own artefact ([io.github.bogdanr.polyorama.core.archeology.ArchWalls]).
     */
    val picks: List<Int> = emptyList(),
) {
    fun focusOn(page: Int): Int = focus.getOrElse(page) { 0 }

    /**
     * [p] is already in this state: older than the last applied press (a copy that arrived after
     * the state did), or that press's twin from another unit. Shared clocks agree to a few ms
     * and real presses are >150 ms apart, so neither can hide a new press.
     */
    fun covers(p: Press, windowMs: Long): Boolean =
        p.tMs <= appliedMs ||
            (p.key == appliedKey && p.repeat == appliedRepeat && p.tMs - appliedMs <= windowMs)
    fun newerThan(o: UiState): Boolean = rev > o.rev || (rev == o.rev && writer > o.writer)

    /**
     * Indexes forced into [layout]'s range (plan light-fixtures v5, phase P). A state from the
     * network is not trusted: a page of 99 or -1 (bad datagram, or a peer on a build with more
     * pages) used to reach `pages[page]` on every wall and crash-loop the launcher. Only the
     * indexes change; rev/writer stay, so the state still orders the same against others.
     */
    fun sanitized(layout: Layout): UiState {
        // An empty mood is not in the bar: a page there (or out of range) goes to the first shown.
        val p = if (page in layout.shown) page else layout.homePage
        val f = List(layout.pages) { focusOn(it).coerceIn(0, maxOf(0, layout.cards[it] - 1)) }
        val t = target.coerceAtLeast(-1)
        val k = pick.coerceAtLeast(-1)
        val st = strip.coerceIn(-1, MAX_STRIP)
        val m = menu || overlay == Overlay.MENU
        val b = bar && m && !layout.bar.vertical
        return if (p == page && f == focus && t == target && k == pick && st == strip && m == menu && b == bar) this
        else copy(page = p, focus = f, target = t, pick = k, strip = st, menu = m, bar = b)
    }

    companion object {
        /** No scene has this many settings; the renderer checks the real count. */
        const val MAX_STRIP = 63
    }
}

/**
 * Link facts riding on the Hello (connection diagnostics plan v1, 1.3), no extra packets:
 * [t] the sender's monotonic ms at send, [upS] its uptime and [ageS] its agent's age (a smaller
 * value after a gap = reboot / app restart), [self] its own link diagnosis
 * ([io.github.bogdanr.polyorama.core.net.SelfState] id), and one [Echo] per peer it hears: that
 * peer's last [t] and how long it was held here. The peer gets its round trip from its own clock.
 */
data class HelloNet(val t: Long, val upS: Long, val ageS: Long, val self: String = "ok", val echoes: List<Echo> = emptyList()) {
    data class Echo(val wall: Int, val t: Long, val heldMs: Long)
}

sealed class Msg {
    abstract val from: Int

    /**
     * Sent every second by every agent: liveness plus the sender's copy of the state. [net] is
     * optional on the wire (a peer on an older build sends none and ignores ours). [card]: the sender
     * has a USB sound card (a last `u:1` token, the same way), for [RoomVolume.HOLD_STOP].
     */
    data class Hello(override val from: Int, val awake: Boolean, val state: UiState, val net: HelloNet? = null, val card: Boolean = false) : Msg()
    data class KeyMsg(override val from: Int, val press: Press) : Msg()
    data class StateMsg(override val from: Int, val state: UiState) : Msg()
}

/**
 * Line codec for UDP datagrams: `HY3 <type> <fields…>`, space separated, ASCII. Small, readable
 * in tcpdump, no dependency. Unknown or malformed datagrams decode to null.
 */
object MsgCodec {
    private const val MAGIC = "HY3"

    fun encode(m: Msg): String = when (m) {
        is Msg.Hello -> "$MAGIC H ${m.from} ${if (m.awake) 1 else 0} ${state(m.state)}" + (m.net?.let { " " + net(it) } ?: "") + pace(m.state) + vol(m.state) + picks(m.state) + (if (m.card) " u:1" else "")
        is Msg.KeyMsg -> m.press.let { p -> "$MAGIC K ${m.from} ${p.origin} ${p.seq} ${p.key} ${p.repeat} ${p.tMs} ${if (p.long) 1 else 0}" }
        is Msg.StateMsg -> "$MAGIC S ${m.from} ${state(m.state)}" + pace(m.state) + vol(m.state) + picks(m.state)
    }

    fun decode(s: String): Msg? = try {
        val f = s.trim().split(' ')
        if (f.size < 3 || f[0] != MAGIC) null else {
            val from = f[2].toInt()
            when (f[1]) {
                "H" -> Msg.Hello(from, f[3] == "1", picked(voled(paced(state(f, 4), f, 4), f, 4), f, 4), f.getOrNull(4 + STATE_FIELDS)?.let(::net), "u:1" in f.drop(4 + STATE_FIELDS))
                "K" -> Msg.KeyMsg(from, Press(f[3].toInt(), f[4].toLong(), Key.valueOf(f[5]), f[6].toInt(), f[7].toLong(), f[8] == "1"))
                "S" -> Msg.StateMsg(from, picked(voled(paced(state(f, 3), f, 3), f, 3), f, 3))
                else -> null
            }
        }
    } catch (e: RuntimeException) {
        null
    }

    /**
     * The travel clock rides as a last `p:` token, after a Hello's [HelloNet]: a peer on an older
     * build reads its fields by position and never sees it (it drops the anchor when it writes the
     * state, and a sped-up scene then jumps once).
     */
    private fun pace(u: UiState) = if (u.pace.none) "" else " " + u.pace.wire()

    private fun paced(u: UiState, f: List<String>, i: Int): UiState {
        val p = f.drop(i + STATE_FIELDS).firstNotNullOfOrNull { if (it.startsWith("p:")) PaceAnchor.parse(it) else null }
        return if (p == null) u else u.copy(pace = p)
    }

    /**
     * The room volume rides as a `v:` token after the travel clock, the same way: an older peer never
     * reads it, and a state without one keeps "not known" (the agent seeds it).
     */
    private fun vol(u: UiState) = if (!u.vol.known) "" else " " + u.vol.wire()

    private fun voled(u: UiState, f: List<String>, i: Int): UiState {
        val v = f.drop(i + STATE_FIELDS).firstNotNullOfOrNull { if (it.startsWith("v:")) RoomVolume.parse(it) else null }
        return if (v == null) u else u.copy(vol = v)
    }

    /**
     * The archaeology walls' artefacts ride as an `a:` token, the same way: an older peer never reads
     * it (and drops it when it writes; the walls then refill). At most [ArchWalls.MAX_WALLS] walls.
     */
    private fun picks(u: UiState) = if (u.picks.isEmpty()) "" else " a:" + u.picks.joinToString(",")

    private fun picked(u: UiState, f: List<String>, i: Int): UiState {
        val t = f.drop(i + STATE_FIELDS).firstOrNull { it.startsWith("a:") } ?: return u
        val p = t.drop(2).split(',').take(io.github.bogdanr.polyorama.core.archeology.ArchWalls.MAX_WALLS)
            .map { it.toIntOrNull()?.takeIf { v -> v >= -1 } ?: -1 }
        return u.copy(picks = p)
    }

    /**
     * The last applied key, except a volume key (volume plan v2): a peer on an older build can't read
     * one, and dropping the whole state would make this wall look gone to it. The input pool already
     * merges the copies of a volume press; the state's time ([UiState.appliedMs]) covers late ones.
     */
    private fun wireKey(k: Key?) = if (k == null || k in RoomVolume.KEYS) "-" else k.name

    /** Fields of a current [UiState] on the wire; what follows a Hello's state is its [HelloNet]. */
    private const val STATE_FIELDS = 20

    /** `n:<t>:<upS>:<ageS>:<self>:<wall>.<t>.<held>,…` (`-` = no echoes). */
    private fun net(n: HelloNet) = "n:${n.t}:${n.upS}:${n.ageS}:${n.self.ifEmpty { "ok" }}:" +
        n.echoes.joinToString(",") { "${it.wall}.${it.t}.${it.heldMs}" }.ifEmpty { "-" }

    /** Null when absent or malformed: the Hello itself stays valid. */
    private fun net(s: String): HelloNet? = try {
        val p = s.split(':')
        if (p.size < 6 || p[0] != "n") null else HelloNet(
            t = p[1].toLong(), upS = p[2].toLong(), ageS = p[3].toLong(), self = p[4],
            echoes = if (p[5] == "-") emptyList() else p[5].split(',').map { e ->
                val q = e.split('.'); HelloNet.Echo(q[0].toInt(), q[1].toLong(), q[2].toLong())
            },
        )
    } catch (e: RuntimeException) {
        null
    }

    private fun state(u: UiState) =
        "${u.rev} ${u.writer} ${u.page} ${u.focus.joinToString(",").ifEmpty { "-" }} ${u.overlay} ${u.appliedMs} " +
            "${wireKey(u.appliedKey)} ${u.appliedRepeat} ${u.target} ${if (u.picker) 1 else 0} ${u.pick} " +
            "${u.scene.ifEmpty { "-" }} ${u.seed} ${u.sceneT0} ${u.params.joinToString(",").ifEmpty { "-" }} ${u.strip} " +
            "${u.light.wire()} ${u.lightT0} ${if (u.menu) 1 else 0} ${if (u.bar) 1 else 0}"

    // Scene fields are optional on the wire: a peer still on the previous build sends without them.
    private fun state(f: List<String>, i: Int) = UiState(
        rev = f[i].toLong(),
        writer = f[i + 1].toInt(),
        page = f[i + 2].toInt(),
        focus = if (f[i + 3] == "-") emptyList() else f[i + 3].split(',').map { it.toInt() },
        overlay = Overlay.valueOf(f[i + 4]),
        appliedMs = f[i + 5].toLong(),
        appliedKey = f[i + 6].let { if (it == "-") null else Key.valueOf(it) },
        appliedRepeat = f[i + 7].toInt(),
        target = f[i + 8].toInt(),
        picker = f[i + 9] == "1",
        pick = f[i + 10].toInt(),
        scene = f.getOrNull(i + 11)?.let { if (it == "-") "" else it } ?: "",
        seed = f.getOrNull(i + 12)?.toLong() ?: 0,
        sceneT0 = f.getOrNull(i + 13)?.toLong() ?: 0,
        params = f.getOrNull(i + 14)?.let { if (it == "-") emptyList() else it.split(',').map { v -> v.toInt() } } ?: emptyList(),
        strip = f.getOrNull(i + 15)?.toInt() ?: -1,
        light = f.getOrNull(i + 16)?.let(LightState::parse) ?: LightState(),
        lightT0 = f.getOrNull(i + 17)?.toLong() ?: 0,
        // Menu fields (menu plan v8): a peer on an older build has a menu only over an empty room.
        menu = f.getOrNull(i + 18)?.let { it == "1" } ?: (f[i + 4] == Overlay.MENU.name),
        bar = f.getOrNull(i + 19) == "1",
    )
}
