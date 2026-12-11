package io.github.bogdanr.polyorama.agent.kinect

import android.graphics.Color
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.game.Pong
import io.github.bogdanr.polyorama.core.game.PongBoard
import io.github.bogdanr.polyorama.core.game.PongHeight
import io.github.bogdanr.polyorama.core.game.PongLevel
import io.github.bogdanr.polyorama.core.game.GameSeats
import io.github.bogdanr.polyorama.core.game.PongMatch
import io.github.bogdanr.polyorama.core.game.PongReach
import io.github.bogdanr.polyorama.core.game.PongStature
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Costumes
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import kotlin.concurrent.thread

/**
 * Pong on the main wall (plan `2026-10-17-polyorama-kinect-pong-game-v4`, phase 2): the game runs
 * on the unit that has the Kinect, only while [open] (PongActivity in front). Nothing goes to the
 * other walls.
 *
 * - Players: outside a game the nearest person in the wall's left half and in its right half (the
 *   depth image is already a mirror, see [io.github.bogdanr.polyorama.core.kinect.Mirror]); from the
 *   first serve the seats ([PongMatch.seats]) hold their tracks to the end of the game.
 * - Heights (seats plan v3): every person in view has a [PongStature]; the seats lock their stature,
 *   the court scale and both goals at the first serve.
 * - Paddles: the head, absolute (owner 2026-10-18): the paddle is at the player's head height on one
 *   court scale shared by both players; each goal is open only over its player's range.
 * - The match ([PongMatch]) ticks at 60 Hz on the show clock; drawing reads it under [lock].
 *
 * Settings (cluster, group `games`): `pong_difficulty`, `pong_points`, `pong_colors`, `pong_bot`.
 */
class PongGame(private val svc: AgentService) {
    val lock = Any()
    val match = PongMatch()
    val pong: Pong get() = match.pong
    val reach = PongReach()

    /** PongActivity is in front: the feed runs, the match ticks. */
    @Volatile var open = false; private set
    /** Last frame used (for the silhouettes) and when it came (elapsedRealtime). */
    @Volatile var frame: BodyFrame? = null; private set
    @Volatile var frameAt = 0L; private set
    /** Where the Kinect is (body-tracking v2 1.3): sides of the seats and of the drawn silhouettes. */
    @Volatile var room: RoomFrame = RoomFrame.DEFAULT; private set
    /** Last time anyone was in view (elapsedRealtime). */
    @Volatile var seenAt = 0L; private set
    /** Stature per track id (everyone in view, PS3.1); read under [lock]. */
    private val statures = HashMap<Int, PongStature>()
    /** Everyone in view in the last frame, nearest first (the match's input). */
    private var seen: List<GameSeats.Seen> = emptyList()

    @Volatile var level = PongLevel.NORMAL; private set
    @Volatile var colors = "walls"; private set

    /** Something changed (frame, tick): the screen redraws. */
    @Volatile var onUpdate: (() -> Unit)? = null

    /** Hit, miss and end-of-game sounds (owner 2026-10-18), held while the screen is open. */
    private val sfx = PongSfx()
    private var sfxHitAt = 0L
    private var sfxMissAt = 0L
    private var sfxWonRev = -1

    /** Rises with every `pong` event: a board can tell it missed none (Phase 7.2). */
    @Volatile var boardSeq = 0; private set
    private var lastPublishAt = 0L
    private var lastBoardAsk = 0L
    /** Boards are up on the other walls; false while the screen idles on JOIN (see [loop]). */
    private var boardsOpen = false
    /** When the match last entered JOIN (0 = not in JOIN): boards close after [IDLE_BOARD_MS]. */
    private var joinSince = 0L

    private var targetL = Double.NaN
    private var targetR = Double.NaN
    /** The court's height scale, m [lo, hi]: fixed from the first serve to the winner screen (PS3.2). */
    val court: DoubleArray get() = match.court
    private var ticker = false
    private var clearedOld = false
    private var publishedRev = -1
    private val listener: (BodyFrame) -> Unit = { f -> onFrame(f) }

    /** True when this unit has a camera that answers (where the game can run). */
    fun hasCamera() = svc.cluster.kinectSource()

    /**
     * Another member of the room has a Kinect (plan v4 4.4): the Pong card stays lit on walls without one.
     * Read from the members' entries ([io.github.bogdanr.polyorama.core.cluster.Member.cams], CH5), when they
     * change: no polling (it asked every member once a minute); the menu is rebuilt when it changes.
     */
    @Volatile var elsewhere = false; private set

    init {
        thread(name = "pong-elsewhere", isDaemon = true) {
            SystemClock.sleep(20_000)
            svc.store.onChange { es -> if (es.any { it.key.startsWith(io.github.bogdanr.polyorama.core.cluster.Keys.MEMBER) }) recheck() }
            recheck()
        }
    }

    private fun recheck() {
        val room = svc.room.myRoom()
        val e = !hasCamera() && svc.store.others().any { it.room == room && io.github.bogdanr.polyorama.core.cluster.Cams.KINECT in it.cams }
        if (e != elsewhere) { elsewhere = e; svc.cluster.relayout() }
    }

    /**
     * Picked on a wall without the camera (plan v4 4.2): open the game on the wall that has one.
     * Returns that wall (0-based), or null if no member could. Never on the main thread.
     */
    fun openElsewhere(): Int? {
        for (m in svc.store.others().filter { it.room == svc.room.myRoom() }) {
            val addr = svc.store.addrOf(m.unitId) ?: continue
            val st = Peers.request(addr, "GET", "/api/games/pong", timeoutMs = 1500)
            if (!st.ok || !st.text.replace(" ", "").contains("\"here\":true")) continue
            val r = Peers.request(addr, "POST", "/api/games/pong?action=open", timeoutMs = 2500)
            AgentLog.add("pong: open on ${m.name} (wall ${m.wall + 1}): ${r.code}")
            if (r.ok) return m.wall
        }
        return null
    }

    /** The screen came to the front. */
    @Synchronized
    fun start() {
        if (open) return
        readSettings()
        // A new session: the games-won tally (Phase 7 scoreboards) starts again at 0-0.
        synchronized(lock) {
            match.toJoin(svc.showMs()); match.stats.resetSession(); reach.forget(0); reach.forget(1)
            statures.clear(); seen = emptyList()
        }
        targetL = Double.NaN; targetR = Double.NaN
        seenAt = SystemClock.elapsedRealtime()
        open = true
        sfxHitAt = 0L; sfxMissAt = 0L; sfxWonRev = -1
        joinSince = 0L; boardsOpen = true
        // Before the ticker starts: its first iteration must not fire a second ask on top of this one.
        lastBoardAsk = SystemClock.elapsedRealtime()
        sfx.start()
        svc.kinect.link.listen(listener)
        if (!ticker) { ticker = true; thread(name = "pong", isDaemon = true) { loop() } }
        if (!clearedOld) { clearedOld = true; clearOldCourts() }
        AgentLog.add("pong: open (${level.id}, ${match.points} points, colors $colors, bot ${match.bot})")
        publish(force = true)
        askBoards(close = false)
    }

    /** The screen left the front. */
    @Synchronized
    fun stop() {
        if (!open) return
        open = false
        ticker = false
        sfx.stop()
        svc.kinect.link.unlisten(listener)
        frame = null
        AgentLog.add("pong: closed at ${pong.scoreL}-${pong.scoreR}")
        publish(force = true)
        boardsOpen = false
        askBoards(close = true)
    }

    /** OK on the remote, the web UI or the API: a new game now (any phase). */
    fun newGame() {
        if (!open) return
        readSettings()
        synchronized(lock) { match.newGame(svc.showMs()) }
        AgentLog.add("pong: new game")
        onUpdate?.invoke()
    }

    /** LEFT/RIGHT on the remote while players join: the next / previous difficulty (cluster setting). */
    fun stepLevel(d: Int): PongLevel {
        val all = PongLevel.values()
        val next = all[Math.floorMod(level.ordinal + d, all.size)]
        svc.store.put(Keys.set("pong_difficulty"), next.id, "pong difficulty (remote)")
        level = next
        synchronized(lock) { pong.level = next }
        onUpdate?.invoke()
        return next
    }

    /** Settings can change at any time; they take effect at the next game (difficulty: at once in JOIN). */
    private fun readSettings() {
        val s = svc.settings
        level = PongLevel.of(s.effective("pong_difficulty"))
        colors = s.effective("pong_colors") ?: "walls"
        synchronized(lock) {
            pong.level = level
            match.points = s.effective("pong_points")?.toIntOrNull()?.takeIf { it in PongMatch.POINTS } ?: 7
            match.bot = s.effective("pong_bot") != "false"
        }
    }

    // ---- feed -----------------------------------------------------------------------------------

    private fun onFrame(f: BodyFrame) {
        if (!open) return
        val now = SystemClock.elapsedRealtime()
        frame = f
        frameAt = now
        if (f.people.isNotEmpty()) seenAt = now
        val lv = level
        // Left/right of the room, wherever the Kinect is mounted (body-tracking v2 1.3).
        val room = svc.kinect.body.roomFor(f)
        this.room = room
        synchronized(lock) {
            // Heights for everyone in view (PS3.1); tracks gone for a while are dropped.
            for (p in f.people) statures.getOrPut(p.id) { PongStature() }.update(p, f.mountH, now)
            statures.values.removeAll { now - it.seenAt > FORGET_MS }
            seen = f.people.sortedBy { it.dist }.map { p ->
                val st = statures.getValue(p.id)
                PongMatch.Seen(p.id, if (Costumes.centreU(p, room) < 0.5f) 0 else 1, st.stature, st.band(lv))
            }
            // Paddles: the seated person's head on the match's court (fixed during a game, PS3.2).
            val c = match.court
            for (side in 0..1) {
                val seat = match.seats[side]
                val p = if (seat.kind == PongMatch.SeatKind.HUMAN) f.people.firstOrNull { it.id == seat.track } else null
                val head = p?.let { reach.update(side, it, f.mountH, lv) }
                val t = when {
                    p == null -> Double.NaN
                    head == null -> if (side == 0) targetL else targetR   // no head this frame: the paddle holds
                    else -> PongReach.toY(head, c)
                }
                if (side == 0) targetL = t else targetR = t
            }
        }
        onUpdate?.invoke()
    }

    private fun loop() {
        var lastSettings = 0L
        AgentLog.add("pong: ticker start")
        while (ticker) {
            val t = SystemClock.elapsedRealtime()
            // Difficulty changed elsewhere (web UI) while players join: follow it.
            if (t - lastSettings > 1000) {
                lastSettings = t
                if (match.phase == PongMatch.Phase.JOIN) readSettings()
            }
            val now = svc.showMs()
            val stale = t - frameAt > 1500
            synchronized(lock) {
                // Paddles glide to their targets (feed at 30 Hz, ticks at 60 Hz); only seated people move one.
                if (!stale && !targetL.isNaN() && match.present(0)) pong.padL = pong.clampPad(0, pong.padL + (targetL - pong.padL) * 0.5)
                if (!stale && !targetR.isNaN() && match.present(1)) pong.padR = pong.clampPad(1, pong.padR + (targetR - pong.padR) * 0.5)
                match.tick(now, if (stale) emptyList() else seen)
            }
            sound()
            publish(force = false)
            // Boards follow the rally while it runs, not only the score (Phase 7.2: at most 2x/s).
            if (match.phase == PongMatch.Phase.PLAY || match.phase == PongMatch.Phase.POINT) {
                if (t - lastPublishAt > 500) publish(force = true)
            }
            // Boards follow the game, not the screen: the screen stays open on JOIN for ever (owner
            // 2026-10-18), so after 10 s with nobody playing the other walls go back to their own
            // screen; the first serve brings the boards back. Every 5 s while they are up, a board
            // that closed or missed the open call comes back (Phase 7.3).
            val playing = match.phase != PongMatch.Phase.JOIN
            if (playing) joinSince = 0L else if (joinSince == 0L) joinSince = t
            val idle = !playing && t - joinSince > IDLE_BOARD_MS
            if (idle) {
                if (boardsOpen) { boardsOpen = false; AgentLog.add("pong: boards off (nobody playing)"); askBoards(close = true) }
            } else {
                if (!boardsOpen) { boardsOpen = true; lastBoardAsk = t; AgentLog.add("pong: boards on"); askBoards(close = false) }
                else if (t - lastBoardAsk > 5000) { lastBoardAsk = t; askBoards(close = false) }
            }
            onUpdate?.invoke()
            SystemClock.sleep(16)
        }
        AgentLog.add("pong: ticker end")
    }

    /** A `pong` event on every phase change and point (web UI live score, Home Assistant). */
    private fun publish(force: Boolean) {
        val rev = match.rev
        if (!force && rev == publishedRev) return
        publishedRev = rev
        boardSeq++
        lastPublishAt = SystemClock.elapsedRealtime()
        Events.publish("pong", Json.write(json(brief = true)))
    }

    /**
     * The sounds (owner 2026-10-18): a blip on every hit, a thud on a miss, a fanfare when a game
     * ends. Watched here, on the match's counters, so the screen and the API don't matter.
     */
    private fun sound() {
        val hitAt: Long; val missAt: Long; val hit: Int; val miss: Int
        val wonRev: Int; val winner: Int; val phase: PongMatch.Phase
        synchronized(lock) {
            hitAt = pong.lastHitAt; missAt = pong.lastMissAt; hit = pong.lastHit; miss = pong.lastMiss
            wonRev = match.rev; winner = match.winner; phase = match.phase
        }
        if (hitAt != 0L && hitAt != sfxHitAt) { sfxHitAt = hitAt; if (hit >= 0) sfx.hit(hit) }
        if (missAt != 0L && missAt != sfxMissAt) { sfxMissAt = missAt; if (miss >= 0) sfx.miss(miss) }
        if (phase == PongMatch.Phase.WON && wonRev != sfxWonRev) {
            sfxWonRev = wonRev
            if (winner >= 0) sfx.won(winner)
        }
    }

    /**
     * `POST /api/games/pong?action=sound`: play the three sounds now, 700 ms apart, so the wall can be
     * checked from the host (the owner hears them, we see the log). Needs the screen open.
     */
    fun soundCheck() = thread(name = "pong-sfx", isDaemon = true) {
        if (!open) { AgentLog.add("pong: sound check skipped (the game screen is not open)"); return@thread }
        AgentLog.add("pong: sound check (hit, hit, miss, end)")
        sfx.hit(0); SystemClock.sleep(700)
        sfx.hit(1); SystemClock.sleep(700)
        sfx.miss(0); SystemClock.sleep(900)
        sfx.won(0)
    }

    /**
     * Ask every other wall to show (or close) its scoreboard (Phase 7.3). Roles come from the room
     * order ([PongBoard.roles]); each wall decides for itself if it is free. Never on the caller's
     * thread: the ticker calls this.
     */
    private fun askBoards(close: Boolean) = thread(name = "pong-board", isDaemon = true) {
        try {
            val members = svc.store.members().filter { it.room == svc.room.myRoom() }
            val roles = PongBoard.roles(members.map { it.wall }, svc.cluster.prefs.wall)
            for (m in svc.store.others().filter { it.room == svc.room.myRoom() }) {
                val addr = svc.store.addrOf(m.unitId) ?: continue
                val role = roles[m.wall] ?: PongBoard.SHARED
                val target = if (close) "/api/games/pong/board?action=close&from=${svc.store.unitId}"
                else "/api/games/pong/board?action=open&from=${svc.store.unitId}&role=$role"
                val r = Peers.request(addr, "POST", target, timeoutMs = 1500, connectMs = 1000)
                if (!r.ok || !r.text.contains("\"ok\":true")) {
                    AgentLog.add("pong: board ${if (close) "close" else role} on ${m.name} (wall ${m.wall + 1}): ${r.code} ${r.text.take(80)}")
                }
            }
        } catch (e: Exception) {
            AgentLog.add("pong: boards ${if (close) "close" else "open"} failed (${e.message})")
        }
    }

    /** Units still on the old version drew a shared court from peers: tell them once it's over. */
    private fun clearOldCourts() = thread(name = "pong-clear", isDaemon = true) {
        for (addr in svc.store.peerAddrs()) Peers.request(addr, "POST", "/api/kinect/pong?s=P0", timeoutMs = 1500, connectMs = 1000)
    }

    // ---- colours (3.2) --------------------------------------------------------------------------

    /** The two side colours for [scheme] on wall [wall]. */
    fun sideColors(wall: Int, scheme: String = colors): IntArray = when (scheme) {
        "classic" -> intArrayOf(Color.WHITE, Color.WHITE)
        "neon" -> intArrayOf(Color.rgb(0xFF, 0x2B, 0xD6), Color.rgb(0x39, 0xFF, 0x88))
        "warm" -> intArrayOf(Color.rgb(0xFF, 0x6A, 0x3D), Color.rgb(0xFF, 0xD2, 0x3F))
        else -> intArrayOf(Design.accent(wall), Design.accent(wall + 1))
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    // ---- state ----------------------------------------------------------------------------------

    /**
     * The height shown for [side]'s seated player (PS4.1): live (hysteresis) outside a game, the locked
     * stature during one. Null = nobody seated.
     */
    fun heightOf(side: Int): Height? = synchronized(lock) {
        val seat = match.seats[side]
        if (seat.kind != PongMatch.SeatKind.HUMAN) return null
        val st = statures[seat.track]
        if (match.locked) {
            val m = seat.stature
            val cm = if (m.isNaN()) -1 else PongHeight.bucketCm(m)
            val kid = if (!m.isNaN()) PongHeight.isKid(m) else st?.isKid()
            Height(m, cm, kid, steady = true, locked = true)
        } else {
            st ?: return null
            Height(st.stature, st.heightCm(), st.isKid(), st.steady || !st.floor, locked = false)
        }
    }

    /**
     * One player's height label: [statureM] (NaN = no floor), [cm] = lower edge of the 10 cm step
     * (-1 = no centimetres), [kid] (null = unknown), [steady] (false = still measuring), [locked].
     */
    class Height(val statureM: Double, val cm: Int, val kid: Boolean?, val steady: Boolean, val locked: Boolean)

    /** `GET /api/games/pong` (5.2); [brief] = the event form (no bands). */
    fun json(brief: Boolean = false): Json.Obj = synchronized(lock) {
        val p = pong
        val cols = sideColors(svc.cluster.prefs.wall)
        val now = svc.showMs()
        val st = match.stats
        fun r2(v: Double) = Math.round(v * 100) / 100.0
        Json.obj(
            "open" to open, "here" to hasCamera(),
            // The boards on the other walls belong to a game, not to the screen: false while the
            // screen idles on JOIN (they close themselves on it, Phase 7.5).
            "boards" to boardsOpen,
            "phase" to match.phase.id, "score" to listOf(p.scoreL, p.scoreR),
            "winner" to (if (match.winner < 0) null else if (match.winner == 0) "left" else "right"),
            "points" to match.points, "difficulty" to level.id, "colors" to colors, "bot" to match.bot,
            "speed" to Math.round(p.speed * 100) / 100.0, "boost" to Math.round(p.seg.boost * 100) / 100.0,
            // The court's height scale: bottom and top edge of the wall as head heights, m (PS3.3).
            "court_m" to court.map { Math.round(it * 100) / 100.0 },
            "court_locked" to match.locked,
            // WON: when the next game starts by itself (show ms) and in how many ms.
            "next_game_at" to match.nextGameAt.takeIf { it > 0 },
            "next_game_in_ms" to match.nextGameAt.takeIf { it > 0 }?.let { maxOf(0L, it - now) },
            // Scoreboards on the other walls (Phase 7.2): a sequence number for every event and the
            // game's counters, so a board can show the rally, the best returns and the session tally.
            "board_seq" to boardSeq,
            "stats" to Json.obj(
                "hits" to listOf(st.hits[0], st.hits[1]),
                "best_speed" to listOf(r2(st.bestSpeed[0]), r2(st.bestSpeed[1])),
                "rally" to st.rally, "longest_rally" to st.longestRally, "top_speed" to r2(st.topSpeed),
                "history" to st.history.toList(),
                "games_won" to listOf(st.gamesWon[0], st.gamesWon[1]),
            ),
            "sides" to (0..1).map { s ->
                val seat = match.seats[s]
                val b = seat.band?.takeIf { seat.kind == PongMatch.SeatKind.HUMAN }
                val ht = heightOf(s)
                Json.obj(
                    "seat" to seat.kind.id,
                    "player" to match.present(s), "bot" to match.botSide[s], "color" to hex(cols[s]),
                    "waiting" to seat.waiting,
                    "lost_ms" to match.lostFor(s, now).takeIf { it > 0 },
                    "stature_m" to ht?.statureM?.takeIf { !it.isNaN() }?.let { Math.round(it * 100) / 100.0 },
                    "height_cm" to ht?.cm?.takeIf { it >= 0 }?.let { listOf(it, it + PongHeight.BUCKET_CM) },
                    "class" to ht?.kid?.let { if (it) "kid" else "adult" },
                    "steady" to ht?.steady,
                    "locked" to (ht?.locked ?: false),
                    // The head is the paddle, at its real height: this player's range and open goal.
                    "control" to "head",
                    "range_m" to b?.let { listOf(Math.round(it.lo * 100) / 100.0, Math.round(it.hi * 100) / 100.0) },
                    "measured" to b?.floor,
                    "goal" to p.goal[s].map { Math.round(it * 1000) / 1000.0 },
                )
            },
        )
    }

    companion object {
        /**
         * A track not seen for this long loses its stature.
         *
         * The screen no longer leaves when the room empties (owner 2026-10-18: "it should stay open
         * so it can start automatically when someone enters the room"); it closes on BACK or when
         * another screen takes the front.
         */
        const val FORGET_MS = 30_000L

        /** JOIN with nobody playing for this long: the other walls get their own screen back. */
        const val IDLE_BOARD_MS = 10_000L
    }
}
