package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.game.Fight
import io.github.bogdanr.polyorama.core.game.FightMatch
import io.github.bogdanr.polyorama.core.game.FightMoves
import io.github.bogdanr.polyorama.core.game.GameSeats
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.Costumes
import kotlin.concurrent.thread
import kotlin.math.hypot

/**
 * Stick Fight on the Kinect wall (plan `2026-10-18-polyorama-kinect-stick-fight-v4`, 3.1): runs on
 * the unit with the camera, only while [open] (FightActivity in front), like [PongGame].
 *
 * - Body: the body tracking v2 hub ([BodyHub]); every frame each seated person's [FightMoves] turns
 *   their body and events into punches (thrown into the match at once: the windup starts on the
 *   wall) and a defence (read by the match when a punch lands).
 * - Seats: Pong's ([GameSeats]): the halves of the wall, locked for the game, the training dummy
 *   after 5 s alone.
 * - The match ([FightMatch]) ticks at 60 Hz on the show clock; drawing reads it under [lock].
 *
 * Settings (cluster, group `games`): `fight_rounds`, `fight_bot`; colours from `pong_colors`.
 */
class FightGame(private val svc: AgentService) {
    val lock = Any()
    val match = FightMatch()
    val fight: Fight get() = match.fight
    val moves = arrayOf(FightMoves(), FightMoves())

    @Volatile var open = false; private set
    /** Last time anyone was in view (elapsedRealtime). */
    @Volatile var seenAt = 0L; private set
    @Volatile private var frameAt = 0L

    /** Per side, read under [lock] by the screen: kid (drawn smaller), the newest punch per hand, the last hit taken. */
    val kid = BooleanArray(2)
    val lastPunch = Array(2) { arrayOfNulls<Fight.Punch>(2) }
    val hitAt = LongArray(2)
    val hitHead = BooleanArray(2)
    /** When each side was knocked out (show ms), 0 = standing. */
    val koAt = LongArray(2)
    /** Words over the fighters ("JAB! CROSS!", "BLOCKED", ...): newest last, the screen drops old ones. */
    class Pop(val side: Int, val kind: String, val atMs: Long)
    val pops = ArrayList<Pop>()

    @Volatile var onUpdate: (() -> Unit)? = null

    private var seen: List<GameSeats.Seen> = emptyList()
    private var apart = Double.NaN
    private val sfx = FightSfx()
    private var sfxWonRev = -1
    private var ticker = false
    private var publishedRev = -1
    private val listener = BodyHub.Listener { f, evs -> onFrame(f, evs) }

    fun hasCamera() = svc.cluster.kinectSource()

    @Synchronized
    fun start() {
        if (open) return
        readSettings()
        synchronized(lock) {
            match.toJoin(svc.showMs()); match.stats.resetSession()
            for (m in moves) m.reset()
            clearSides()
            seen = emptyList(); apart = Double.NaN
        }
        seenAt = SystemClock.elapsedRealtime()
        open = true
        sfxWonRev = -1
        sfx.start()
        svc.kinect.body.listen(listener)
        if (!ticker) { ticker = true; thread(name = "fight", isDaemon = true) { loop() } }
        AgentLog.add("fight: open (best of ${match.rounds}, dummy ${match.bot})")
        publish(force = true)
    }

    @Synchronized
    fun stop() {
        if (!open) return
        open = false
        ticker = false
        sfx.stop()
        svc.kinect.body.unlisten(listener)
        AgentLog.add("fight: closed (${match.phase.id}, rounds ${match.stats.roundsWon[0]}-${match.stats.roundsWon[1]})")
        publish(force = true)
    }

    fun newGame() {
        if (!open) return
        readSettings()
        synchronized(lock) { match.newGame(svc.showMs()); clearSides() }
        AgentLog.add("fight: new game")
        onUpdate?.invoke()
    }

    private fun clearSides() {
        for (s in 0..1) { lastPunch[s].fill(null); hitAt[s] = 0; koAt[s] = 0; kid[s] = false }
        pops.clear()
    }

    private fun readSettings() {
        val s = svc.settings
        synchronized(lock) {
            match.rounds = s.effective("fight_rounds")?.toIntOrNull()?.takeIf { it in FightMatch.ROUNDS } ?: 3
            match.bot = s.effective("fight_bot") != "false"
        }
    }

    // ---- feed (the hub's thread) ----------------------------------------------------------------

    private fun onFrame(f: BodyFrame, evs: List<BodyEvent>) {
        if (!open) return
        val now = SystemClock.elapsedRealtime()
        frameAt = now
        if (f.people.isNotEmpty()) seenAt = now
        val room = svc.kinect.body.roomFor(f)
        val show = svc.showMs()
        val thrown = ArrayList<Fight.Punch>(2)
        svc.kinect.body.read { tr ->
            synchronized(lock) {
                val people = tr.people.filter { it.raw != null }
                seen = people.sortedBy { it.raw!!.dist }.map { p ->
                    GameSeats.Seen(p.id, if (Costumes.centreU(p.raw!!, room) < 0.5f) 0 else 1,
                        if (p.stature > 0f) p.stature.toDouble() else Double.NaN)
                }
                val seat = arrayOfNulls<BodyPerson>(2)
                for (s in 0..1) {
                    val st = match.seats[s]
                    if (st.kind == GameSeats.Kind.HUMAN) seat[s] = tr.person(st.track)
                }
                val a = seat[0]; val b = seat[1]
                apart = if (a != null && b != null) hypot((a.x - b.x).toDouble(), (a.z - b.z).toDouble()) else Double.NaN
                for (s in 0..1) {
                    val p = seat[s] ?: continue
                    kid[s] = p.kid == true
                    val o = seat[1 - s]
                    val punches = moves[s].update(p, evs, f.tMs, o?.x ?: Float.NaN, o?.z ?: Float.NaN)
                    for (pm in punches) match.punch(s, pm.hand, pm.zone, pm.uppercut, show)?.let {
                        lastPunch[s][it.hand] = it
                        if (it.oneTwo) pops.add(Pop(s, "jab_cross", show))
                        if (it.uppercut) pops.add(Pop(s, "uppercut", show))
                        thrown.add(it)
                    }
                }
            }
        }
        // The whoosh at the onset: late through the projector's audio path, but tied to the move.
        if (thrown.isNotEmpty()) sfx.whoosh()
        onUpdate?.invoke()
    }

    // ---- ticker ---------------------------------------------------------------------------------

    private fun loop() {
        var lastSettings = 0L
        while (ticker) {
            val t = SystemClock.elapsedRealtime()
            if (t - lastSettings > 1000) {
                lastSettings = t
                if (match.phase == FightMatch.Phase.JOIN) readSettings()
            }
            val now = svc.showMs()
            val stale = t - frameAt > 1500
            val res: List<Fight.Result>
            synchronized(lock) {
                val before = match.phase
                res = match.tick(now, if (stale) emptyList() else seen, if (stale) Double.NaN else apart) { s -> moves[s].defense }
                if (before != FightMatch.Phase.FIGHT && match.phase == FightMatch.Phase.FIGHT) { koAt.fill(0); hitAt.fill(0) }
                for (r in res) {
                    val d = 1 - r.punch.side
                    if (match.botSide[r.punch.side]) lastPunch[r.punch.side][r.punch.hand] = r.punch
                    when (r.outcome) {
                        Fight.Outcome.HIT -> { hitAt[d] = now; hitHead[d] = r.punch.zone == Fight.Zone.HEAD }
                        Fight.Outcome.BLOCKED -> pops.add(Pop(r.punch.side, "blocked", now))
                        else -> pops.add(Pop(r.punch.side, "miss", now))
                    }
                    if (r.fireStarted) pops.add(Pop(r.punch.side, "fire", now))
                    if (r.ko) koAt[d] = now
                }
                // Bot punches start inside the match: show their windup too.
                for (s in 0..1) if (match.botSide[s]) for (p in fight.inFlight) if (p.side == s) lastPunch[s][p.hand] = p
                pops.removeAll { now - it.atMs > POP_MS }
            }
            sound(res)
            publish(force = false)
            onUpdate?.invoke()
            SystemClock.sleep(16)
        }
    }

    private fun sound(res: List<Fight.Result>) {
        for (r in res) {
            when (r.outcome) {
                Fight.Outcome.HIT -> if (r.punch.zone == Fight.Zone.HEAD) sfx.headHit() else sfx.bodyHit()
                Fight.Outcome.BLOCKED -> sfx.blocked()
                else -> {}
            }
            if (r.fireStarted) sfx.fire()
            if (r.ko) sfx.ko()
        }
        val rev: Int; val phase: FightMatch.Phase; val w: Int
        synchronized(lock) { rev = match.rev; phase = match.phase; w = match.winner }
        if (phase == FightMatch.Phase.WON && rev != sfxWonRev) { sfxWonRev = rev; if (w >= 0) sfx.won(w) }
    }

    /** `POST /api/games/fight?action=sound`: every sound in turn, so the wall can be checked from the host. */
    fun soundCheck() = thread(name = "fight-sfx", isDaemon = true) {
        if (!open) { AgentLog.add("fight: sound check skipped (the game screen is not open)"); return@thread }
        AgentLog.add("fight: sound check (whoosh, head, body, blocked, fire, ko, won)")
        sfx.whoosh(); SystemClock.sleep(700)
        sfx.headHit(); SystemClock.sleep(700)
        sfx.bodyHit(); SystemClock.sleep(700)
        sfx.blocked(); SystemClock.sleep(700)
        sfx.fire(); SystemClock.sleep(1000)
        sfx.ko(); SystemClock.sleep(1200)
        sfx.won(0)
    }

    private fun publish(force: Boolean) {
        val rev = match.rev
        if (!force && rev == publishedRev) return
        publishedRev = rev
        Events.publish("fight", Json.write(json()))
    }

    /** `GET /api/games/fight`. */
    fun json(): Json.Obj = synchronized(lock) {
        val now = svc.showMs()
        val st = match.stats
        fun two(a: IntArray) = listOf(a[0], a[1])
        Json.obj(
            "open" to open, "here" to hasCamera(),
            "phase" to match.phase.id, "round" to match.round, "rounds" to match.rounds, "bot" to match.bot,
            "seconds_left" to match.secondsLeft(now),
            "round_winner" to side(match.roundWinner), "winner" to side(match.winner),
            "step_apart" to match.tooClose,
            "apart_m" to apart.takeIf { !it.isNaN() }?.let { Math.round(it * 100) / 100.0 },
            "life" to listOf(fight.life[0], fight.life[1]),
            "fire" to listOf(fight.onFire(0, now), fight.onFire(1, now)),
            "stats" to Json.obj(
                "punches" to two(st.punches), "hits" to two(st.hits), "head" to two(st.headHits), "body" to two(st.bodyHits),
                "blocked" to two(st.blocked), "ducked" to two(st.ducked), "dodged" to two(st.dodged),
                "uppercuts" to two(st.uppercuts), "one_twos" to two(st.oneTwos), "fires" to two(st.fires),
                "best_streak" to two(st.bestStreak), "rounds_won" to two(st.roundsWon), "games_won" to two(st.gamesWon),
            ),
            "sides" to (0..1).map { s ->
                val seat = match.seats[s]
                val m = moves[s]
                Json.obj(
                    "seat" to seat.kind.id, "player" to match.present(s), "bot" to match.botSide[s],
                    "waiting" to seat.waiting, "kid" to kid[s],
                    "stature_m" to seat.stature.takeIf { !it.isNaN() }?.let { Math.round(it * 100) / 100.0 },
                    "guard" to m.guard, "ducking" to m.ducking, "stepping_back" to m.steppingBack,
                )
            },
        )
    }

    private fun side(s: Int) = when (s) { 0 -> "left"; 1 -> "right"; else -> null }

    companion object {
        const val POP_MS = 900L
    }
}
