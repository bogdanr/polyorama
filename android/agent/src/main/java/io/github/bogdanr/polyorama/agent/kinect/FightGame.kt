package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.game.Fight
import io.github.bogdanr.polyorama.core.game.FightMatch
import io.github.bogdanr.polyorama.core.game.FightMoves
import io.github.bogdanr.polyorama.core.game.FightPose
import io.github.bogdanr.polyorama.core.game.FightProfile
import io.github.bogdanr.polyorama.core.game.FightSpace
import io.github.bogdanr.polyorama.core.game.FightTuning
import io.github.bogdanr.polyorama.core.game.GameSeats
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.BodyTracker
import kotlin.concurrent.thread
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Stick Fight on the Kinect wall (plan `2026-10-18-polyorama-kinect-stick-fight-v4`, 3.1): runs on
 * the unit with the camera, only while [open] (FightActivity in front), like [PongGame].
 *
 * - Body: the body tracking v2 hub ([BodyHub]); every frame each seated person's [FightMoves] turns
 *   their FLICKs into punches (thrown into the match at once).
 * - The figures ([space], owner 2026-10-29): every tick each person's stick man takes their posture
 *   and their place in the room (1 m apart = close enough to touch, `fight_contact_m`); the dummy
 *   steps in and out; punches land where the drawn fists touch, and standing past the middle line
 *   costs life. The screen draws these same figures.
 * - Seats: Pong's ([GameSeats]): the halves of the wall (left of the camera's axis = side 0), locked
 *   for the game, the training dummy after 5 s alone.
 * - The match ([FightMatch]) ticks at 60 Hz on the show clock; drawing reads it under [lock].
 *
 * Settings (cluster, group `games`): `fight_rounds`, `fight_bot`; colours from `pong_colors`.
 */
class FightGame(private val svc: AgentService) {
    val lock = Any()
    val match = FightMatch()
    val fight: Fight get() = match.fight
    val moves = arrayOf(FightMoves(), FightMoves())
    /** Each seat's side view read from the outline (owner 2026-10-31): the figure's posture and the punches. */
    private val profiles = arrayOf(FightProfile(), FightProfile())
    /** Both stick men, built every tick (read under [lock]). */
    val space = FightSpace()
    private val botAt = LongArray(2)

    // ---- trace (tuning at the wall): `GET /api/games/fight?trace=1` ---------------------------------
    private class Sample(val t: Long, val phase: String, val v: FloatArray)
    private val samples = ArrayDeque<Sample>()
    private var sampleTick = 0
    /** Closest a punch's fist came to the opponent (arena units) while in flight. */
    private val minGap = HashMap<Fight.Punch, Float>()
    private val punchLog = ArrayDeque<Json.Obj>()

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
            space.reset()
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

    /** Two dummies play one game ([FightMatch.exhibition]): a check of the whole game at the wall. */
    fun exhibition() {
        if (!open) return
        readSettings()
        synchronized(lock) { match.exhibition(svc.showMs()); clearSides() }
        AgentLog.add("fight: exhibition (dummy vs dummy)")
        onUpdate?.invoke()
    }

    private fun clearSides() {
        for (s in 0..1) { lastPunch[s].fill(null); hitAt[s] = 0; koAt[s] = 0; kid[s] = false }
        pops.clear()
        space.reset(); botAt.fill(0)
    }

    private fun readSettings() {
        val s = svc.settings
        synchronized(lock) {
            match.rounds = s.effective("fight_rounds")?.toIntOrNull()?.takeIf { it in FightMatch.ROUNDS } ?: 3
            match.bot = s.effective("fight_bot") != "false"
            space.contactM = s.effective("fight_contact_m")?.toFloatOrNull()?.takeIf { it in 0.5f..2.5f } ?: 1.0f
        }
    }

    // ---- feed (the hub's thread) ----------------------------------------------------------------

    private fun onFrame(f: BodyFrame, evs: List<BodyEvent>) {
        if (!open) return
        val now = SystemClock.elapsedRealtime()
        frameAt = now
        if (f.people.isNotEmpty()) seenAt = now
        val show = svc.showMs()
        val thrown = ArrayList<Fight.Punch>(2)
        svc.kinect.body.read { tr ->
            synchronized(lock) {
                // With a known floor, a new player stands at least MIN_PLAYER_M tall: lower shapes are
                // floor patches, a chair, a bag (owner 2026-10-31, ceiling Kinect: "it detects people
                // where there are no people"). A seated player keeps the seat while ducking.
                val seated = (0..1).mapNotNull { s -> match.seats[s].takeIf { it.kind == GameSeats.Kind.HUMAN }?.track }
                val people = tr.people.filter { p ->
                    val r = p.raw ?: return@filter false
                    p.id in seated || r.height < 0f || r.height >= MIN_PLAYER_M
                }
                // the halves meet on the camera's axis: the middle line of the arena ([FightSpace])
                seen = people.sortedBy { it.raw!!.dist }.map { p ->
                    GameSeats.Seen(p.id, if (p.x < 0f) 0 else 1,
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
                    val p = seat[s]
                    if (p == null) { profiles[s].reset(); continue }
                    kid[s] = p.kid == true
                    val o = seat[1 - s]
                    profiles[s].update(p, tr.room, f.pitchDeg, if (s == 0) 1f else -1f, f.tMs)
                    val flicks = moves[s].update(p, evs, f.tMs, o?.x ?: Float.NaN, o?.z ?: Float.NaN)
                    // the profile sees every punch the camera sees in profile; the hand points' flicks
                    // only when it can't read the outline (a person facing the camera)
                    val fromProfile = moves[s].profilePunches(profiles[s], f.tMs)
                    val punches = if (profiles[s].valid) fromProfile else flicks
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
            svc.kinect.body.read { tr -> synchronized(lock) { figures(tr, now, t, stale) } }
            synchronized(lock) {
                trace(now)
                val before = match.phase
                res = match.tick(now, if (stale) emptyList() else seen, if (stale) Double.NaN else apart,
                    { p -> space.touch(p) }, { s -> space.over[s] })
                if (before != FightMatch.Phase.FIGHT && match.phase == FightMatch.Phase.FIGHT) { koAt.fill(0); hitAt.fill(0) }
                for (r in res) {
                    logPunch(r, now)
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

    /**
     * Both stick men for this tick (under [lock], inside the hub's read): a seated person's posture
     * and place, the dummy's footwork, the join screen's demo; then the game's own parts (punch
     * windups for joints the camera lost, the hit, KO, the winner's cheer).
     */
    private fun figures(tr: BodyTracker, now: Long, rt: Long, stale: Boolean) {
        // less lead than the body lab: a punch's prediction overshoots and the arm jerks
        val lead = minOf(svc.kinect.body.displayLeadMs.toFloat(), MAX_LEAD_MS)
        val join = match.phase == FightMatch.Phase.JOIN
        for (s in 0..1) {
            val i = space.inputs[s]
            i.timeS = now / 1000f
            val seat = match.seats[s]
            val person = if (!stale && seat.kind == GameSeats.Kind.HUMAN) tr.person(seat.track) else null
            if (person != null) {
                space.place(s, space.track(s, person, lead, rt, profiles[s]))
                kid[s] = person.kid == true
            } else {
                space.untrack(s, rt)
                if (seat.kind == GameSeats.Kind.BOT && !join) botStep(s, rt) else if (seat.kind != GameSeats.Kind.HUMAN) space.home(s)
                if (seat.kind != GameSeats.Kind.HUMAN) space.scale[s] = 1f
            }
            if (join) {
                i.hit = 0f; i.ko = 0f; i.cheer = 0f; i.guard = false; i.steppingBack = false
                if (person == null) demoPose(i, s, now) else { i.crouch = 0f; i.punch.fill(0f); i.handLift.fill(Float.NaN) }
                continue
            }
            if (person != null) {
                val mv = moves[s]
                i.crouch = mv.crouch; i.guard = mv.guard; i.steppingBack = false
                i.handLift[0] = mv.handLift[0]; i.handLift[1] = mv.handLift[1]
            } else {
                i.crouch = 0f; i.guard = match.botGuard(s, now); i.steppingBack = false; i.handLift.fill(Float.NaN)
            }
            for (k in 0..1) {
                val p = lastPunch[s][k]
                i.punch[k] = if (p == null) 0f else FightPose.progress(p.startMs, p.impactMs, now)
                i.punchHead[k] = p?.zone != Fight.Zone.BODY
                i.uppercut[k] = p?.uppercut == true
            }
            i.hit = if (hitAt[s] == 0L) 0f else (1f - (now - hitAt[s]) / 260f).coerceIn(0f, 1f)
            i.hitHead = hitHead[s]
            i.ko = if (koAt[s] == 0L || match.phase == FightMatch.Phase.FIGHT) 0f else ((now - koAt[s]) / 600f).coerceIn(0f, 1f)
            i.cheer = if (match.phase == FightMatch.Phase.WON && s == match.winner) ((now - match.phaseAt) / 400f).coerceIn(0f, 1f) else 0f
            if (i.ko > 0f) i.untrack() // the fall is animated
        }
        // a blocked punch shows the defender's guard
        if (!join) for (p in pops) if (p.kind == "blocked" && now - p.atMs in 0L..450L) space.inputs[1 - p.side].guard = true
        space.separate()
        for (s in 0..1) space.steps(s, rt)
        space.build()
    }

    private fun trace(now: Long) {
        for (p in fight.inFlight) { val g = space.gap(p); val m = minGap[p]; if (m == null || g < m) minGap[p] = g }
        if (minGap.size > 64) minGap.keys.retainAll(fight.inFlight.toSet())
        if (++sampleTick % 2 != 0) return
        val v = FloatArray(TRACE_FIELDS.size)
        var n = 0
        val pt = FloatArray(2)
        for (s in 0..1) {
            val i = space.inputs[s]; val p = space.poses[s]
            v[n++] = space.roomX[s]; v[n++] = space.x[s]; v[n++] = if (space.over[s]) 1f else 0f
            for (h in 0..1) {
                val j = FightPose.T_HAND0 + h
                v[n++] = i.track[j][0]; v[n++] = i.track[j][1]; v[n++] = i.trackW[j]
            }
            for (h in 0..1) { space.at(s, p.hand[h], pt); v[n++] = pt[0]; v[n++] = pt[1] }
            space.at(s, p.head, pt); v[n++] = pt[0]; v[n++] = pt[1]
            v[n++] = i.trackW[FightPose.T_NECK]; v[n++] = i.trackW[FightPose.T_PELVIS]
            v[n++] = i.track[FightPose.T_PELVIS][1]
            for (q in 0 until 4) v[n++] = space.footRaw[s][q]
        }
        samples.addLast(Sample(now, match.phase.id, v))
        while (samples.size > TRACE_SAMPLES) samples.removeFirst()
    }

    private fun logPunch(r: Fight.Result, now: Long) {
        val p = r.punch
        val g = minGap.remove(p) ?: minGap.entries.firstOrNull { it.key.startMs == p.startMs && it.key.side == p.side && it.key.hand == p.hand }?.let { minGap.remove(it.key) }
        punchLog.addLast(Json.obj(
            "t" to p.startMs, "landed_ms" to now - p.startMs, "side" to p.side, "hand" to p.hand, "zone" to p.zone.id,
            "uppercut" to p.uppercut, "bot" to match.botSide[p.side], "outcome" to r.outcome.id, "damage" to r.damage,
            "min_gap" to g?.let { Math.round(it * 1000) / 1000.0 },
        ))
        while (punchLog.size > 200) punchLog.removeFirst()
    }

    /** `GET /api/games/fight?trace=1`: the last [TRACE_SAMPLES] samples (30 Hz) and the last 200 punches. */
    fun trace(): Json.Obj = synchronized(lock) {
        Json.obj(
            "contact_m" to space.contactM.toDouble(), "k" to space.k.toDouble(), "apart" to FightPose.APART.toDouble(),
            "fields" to listOf("t", "phase") + TRACE_FIELDS,
            "samples" to samples.map { smp -> listOf<Any?>(smp.t, smp.phase) + smp.v.map { if (it.isNaN()) null else Math.round(it * 1000) / 1000.0 } },
            "punches" to punchLog.toList(),
        )
    }

    /** The dummy keeps about touching distance from its opponent, a little behind when they move, and sways. */
    private fun botStep(s: Int, rt: Long) {
        val dt = if (botAt[s] == 0L) 0f else ((rt - botAt[s]) / 1000f).coerceIn(0f, 0.1f)
        botAt[s] = rt
        val home = if (s == 0) -FightPose.APART / 2 else FightPose.APART / 2
        // just inside touching distance: the dummy can be hit, and a step back escapes it for a moment
        val chase = space.x[1 - s] + (if (s == 0) -1f else 1f) * (FightPose.APART - 0.02f)
        val lim = space.crossM * space.k
        val want = (0.85f * chase + 0.15f * home + 0.03f * sin(rt / 650f + s * 2f))
            .let { if (s == 0) it.coerceIn(-space.edge(), lim) else it.coerceIn(-lim, space.edge()) }
        val step = BOT_SPEED * dt
        space.x[s] += (want - space.x[s]).coerceIn(-step, step)
    }

    /** JOIN: a demo loop (plan "Screen"): the two trade punches, duck and guard by themselves. */
    private fun demoPose(i: FightPose.Input, s: Int, now: Long) {
        val cyc = (now + s * 1300L) % 5200L
        i.untrack()
        i.crouch = if (cyc in 3000L..3700L) 0.8f else 0f
        i.guard = cyc in 1200L..2400L
        i.handLift.fill(Float.NaN)
        for (k in 0..1) {
            val start = if (k == 0) 200L else 650L
            i.punch[k] = FightPose.progress(start, start + FightTuning.WINDUP_MS * 2, cyc, 300L)
            i.punchHead[k] = k == 0
            i.uppercut[k] = false
        }
    }

    // referee sounds: what was last announced
    private var lastCount = 0
    private var lastPhase = FightMatch.Phase.JOIN
    private val lastWarn = intArrayOf(-1, -1)
    private val lastPenalty = LongArray(2)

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
        val rev: Int; val phase: FightMatch.Phase; val w: Int; val goAt: Long
        val now = svc.showMs()
        val left = LongArray(2); val pen = LongArray(2)
        synchronized(lock) {
            rev = match.rev; phase = match.phase; w = match.winner; goAt = match.goAt
            for (s in 0..1) { left[s] = match.overLeftMs(s, now); pen[s] = match.penaltyAt[s] }
        }
        if (phase == FightMatch.Phase.WON && rev != sfxWonRev) { sfxWonRev = rev; if (w >= 0) sfx.won(w) }
        // the count to a round: 3, 2, 1 beeps, the bell on FIGHT!
        val counting = phase == FightMatch.Phase.COUNTDOWN || (phase == FightMatch.Phase.ROUND_OVER && goAt - now <= 3000)
        val n = if (counting) ((goAt - now + 999) / 1000).toInt().coerceIn(1, 3) else 0
        if (n != 0 && n != lastCount) sfx.beep()
        lastCount = n
        if (phase == FightMatch.Phase.FIGHT && lastPhase != FightMatch.Phase.FIGHT) sfx.bell()
        lastPhase = phase
        // past the middle line: a warning each second of its countdown, the buzzer with the penalty
        for (s in 0..1) {
            val sec = if (left[s] < 0) -1 else ((left[s] + 999) / 1000).toInt()
            if (sec > 0 && sec != lastWarn[s]) sfx.warn()
            lastWarn[s] = sec
            if (pen[s] != 0L && pen[s] != lastPenalty[s]) sfx.buzz()
            lastPenalty[s] = pen[s]
        }
    }

    /** `POST /api/games/fight?action=sound`: every sound in turn, so the wall can be checked from the host. */
    fun soundCheck() = thread(name = "fight-sfx", isDaemon = true) {
        if (!open) { AgentLog.add("fight: sound check skipped (the game screen is not open)"); return@thread }
        AgentLog.add("fight: sound check (countdown, bell, whoosh, head, body, blocked, warn, buzz, fire, ko, won)")
        for (k in 0..2) { sfx.beep(); SystemClock.sleep(1000) }
        sfx.bell(); SystemClock.sleep(1200)
        sfx.whoosh(); SystemClock.sleep(700)
        sfx.headHit(); SystemClock.sleep(700)
        sfx.bodyHit(); SystemClock.sleep(700)
        sfx.blocked(); SystemClock.sleep(700)
        for (k in 0..2) { sfx.warn(); SystemClock.sleep(1000) }
        sfx.buzz(); SystemClock.sleep(1000)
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
                "damage" to two(st.damage), "penalties" to two(st.penalties),
            ),
            "sides" to (0..1).map { s ->
                val seat = match.seats[s]
                val m = moves[s]
                Json.obj(
                    "seat" to seat.kind.id, "player" to match.present(s), "bot" to match.botSide[s],
                    "waiting" to seat.waiting, "kid" to kid[s],
                    "stature_m" to seat.stature.takeIf { !it.isNaN() }?.let { Math.round(it * 100) / 100.0 },
                    "guard" to m.guard, "ducking" to m.ducking, "stepping_back" to m.steppingBack,
                    "over_line" to match.overLine[s], "x" to Math.round(space.x[s] * 1000) / 1000.0,
                )
            },
        )
    }

    private fun side(s: Int) = when (s) { 0 -> "left"; 1 -> "right"; else -> null }

    companion object {
        /** The dummy's footwork, arena units a second (≈ 0.9 m/s at 1 m contact). */
        const val BOT_SPEED = 0.5f
        /** Joints are predicted at most this far ahead (ms). */
        const val MAX_LEAD_MS = 100f
        /** A new player's least height above a known floor (m): a small child is ~1 m. */
        const val MIN_PLAYER_M = 0.9f
        const val TRACE_SAMPLES = 900
        private val TRACE_FIELDS = (0..1).flatMap { s ->
            listOf("room_x", "fig_x", "over", "h0_fwd", "h0_up", "h0_w", "h1_fwd", "h1_up", "h1_w",
                "fist0_x", "fist0_y", "fist1_x", "fist1_y", "head_x", "head_y", "neck_w", "pelvis_w", "pelvis_up",
                "foot0_fwd", "foot0_lift_m", "foot1_fwd", "foot1_lift_m").map { "s${s}_$it" }
        }
        const val POP_MS = 900L
    }
}
