package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PongTest {
    private val none = BodyFrame.Point(0f, 0f, 0f, 0f, 0f)

    /**
     * A person 2 m away; [height] above the floor (-1 = unknown), head at camera-relative [headY],
     * blob from [top] to [bottom] (camera-relative), one hand at camera-relative [handY] (null = none).
     */
    private fun person(
        id: Int = 1, height: Float = 1.8f, headY: Float = -0.2f, top: Float = -0.2f, bottom: Float = -2.0f,
        handY: Float? = null, handL: Float? = null, posture: Int = 1,
    ): BodyFrame.Person {
        var f = BodyFrame.F_HEAD
        if (handY != null) f = f or BodyFrame.F_HAND_R
        if (handL != null) f = f or BodyFrame.F_HAND_L
        fun h(y: Float?) = if (y == null) none else BodyFrame.Point(0.5f, 0.3f, 2f, y, 1f)
        return BodyFrame.Person(id, posture, f, 0f, 2f, 2f, top, bottom, 0.4f, 0.5f, height, 0f,
            BodyFrame.Point(0.5f, 0.2f, 2f, headY, 1f), listOf(h(handL), h(handY)), 70, 20, 90, 110)
    }

    // ---- head control (owner 2026-10-18: absolute head height, hit the ball with the face) --------

    @Test fun headRangeTable() {
        fun check(h: Double, lv: PongLevel, lo: Double, hi: Double) {
            val b = PongReach.band(h, lv, true)
            assertEquals(lo, b.lo, 1e-6, "$lv H=$h lo"); assertEquals(hi, b.hi, 1e-6, "$lv H=$h hi")
        }
        // hard (owner): crouch to 0.5·H, jump to 1.2·H
        check(1.10, PongLevel.HARD, 0.55, 1.32)
        check(1.80, PongLevel.HARD, 0.90, 2.16)
        // easy: no jump, a small crouch
        check(1.10, PongLevel.EASY, 0.77, 1.10)
        check(1.80, PongLevel.NORMAL, 1.08, 1.98)
    }

    @Test fun oneCourtScaleForAChildAndAnAdult() {
        val child = PongReach.band(1.1, PongLevel.HARD, true)
        val adult = PongReach.band(1.8, PongLevel.HARD, true)
        val c = PongReach.court(listOf(child, adult))!!
        // the wall runs from the child's lowest crouch to the adult's highest jump
        assertEquals(0.55, c[0], 1e-6); assertEquals(2.16, c[1], 1e-6)
        // the same head height is the same court y for both
        assertEquals(PongReach.toY(1.2, c), (1.2 - 0.55) / (2.16 - 0.55), 1e-9)
        // the child's goal: closed above their jump; the adult's: closed below their crouch
        assertEquals(0.0, PongReach.toY(child.lo, c), 1e-9)
        assertTrue(PongReach.toY(child.hi, c) < 0.5)
        assertTrue(PongReach.toY(adult.lo, c) > 0.2)
        assertEquals(1.0, PongReach.toY(adult.hi, c), 1e-9)
        // nobody: no scale; one tiny player: never shorter than MIN_COURT_M
        assertNull(PongReach.court(emptyList()))
        val tiny = PongReach.court(listOf(PongReach.band(0.9, PongLevel.EASY, true)))!!
        assertEquals(PongReach.MIN_COURT_M, tiny[1] - tiny[0], 1e-9)
    }

    @Test fun theBallBouncesOffAClosedGoal() {
        val p = Pong(PongLevel.NORMAL).apply { reset(0); serve(0, true) }
        // right goal: only the bottom 0.3 open (setGoal widens 0..0 to MIN_GOAL); the ball arrives high
        p.setGoal(1, 0.0, 0.0)
        assertEquals(0.0, p.goal[1][0], 1e-9); assertEquals(Pong.MIN_GOAL, p.goal[1][1], 1e-9)
        p.padR = p.clampPad(1, 0.0)
        assertEquals(Pong.HALF, p.padR, 1e-9)
        assertTrue(p.ballAt(1950)[1] > 0.6)
        assertEquals(Pong.Event.POST_RIGHT, p.step(5000))
        assertEquals(0, p.scoreL); assertTrue(p.live); assertTrue(p.seg.vx < 0)
        // the same ball into an open goal is a point
        val q = Pong(PongLevel.NORMAL).apply { reset(0); serve(0, true); padR = Pong.HALF }
        assertEquals(Pong.Event.POINT_LEFT, q.step(5000))
        assertEquals(1, q.scoreL)
    }

    @Test fun paddleStaysInsideTheOpenGoal() {
        val p = Pong()
        p.setGoal(0, 0.4, 0.9)
        assertEquals(0.4, p.clampPad(0, 0.0), 1e-9)
        assertEquals(1 - Pong.HALF, p.clampPad(0, 1.0), 1e-9)
        assertEquals(0.6, p.clampPad(0, 0.6), 1e-9)
    }

    @Test fun floorModeTheHeadHeightIsThePaddle() {
        val r = PongReach()
        // 1.8 m adult standing (camera 2.0 m up): head at 1.8 m, range at normal 1.08..1.98 m
        var y = 0.0
        for (i in 0 until 60) y = r.update(0, person(height = 1.8f, headY = -0.2f), 2.0f, PongLevel.NORMAL)!!
        assertEquals(1.8, y, 1e-6)
        val b = r.band(0)!!
        assertTrue(b.floor); assertEquals(1.8, b.h, 1e-6); assertEquals(1.08, b.lo, 1e-6)
        // crouched to 1.2 m: the head is at 1.2 m, at once
        assertEquals(1.2, r.update(0, person(height = 1.2f, headY = -0.8f), 2.0f, PongLevel.NORMAL)!!, 1e-6)
        // hands play no part
        assertEquals(1.8, r.update(0, person(height = 1.8f, headY = -0.2f, handY = 0.3f), 2.0f, PongLevel.NORMAL)!!, 1e-6)
    }

    @Test fun aLongCrouchOrAJumpDoesNotMoveTheStandingHeight() {
        val r = PongReach()
        for (i in 0 until 300) r.update(0, person(height = 1.8f, headY = -0.2f), 2.0f, PongLevel.HARD)   // 10 s standing
        for (i in 0 until 150) r.update(0, person(height = 1.2f, headY = -0.8f), 2.0f, PongLevel.HARD)   // 5 s crouched
        assertEquals(1.8, r.band(0)!!.h, 1e-6)
        for (i in 0 until 12) r.update(0, person(height = 2.1f, headY = 0.1f), 2.0f, PongLevel.HARD)     // a jump
        assertEquals(1.8, r.band(0)!!.h, 1e-6)
    }

    @Test fun withoutAFloorHeadIsEstimatedFromTheBody() {
        val r = PongReach()
        // no mount height: H from the blob (top -0.2 .. bottom -1.9 = 1.7 m); standing head = 1.7 m
        var y = 0.0
        for (i in 0 until 30) y = r.update(1, person(height = -1f, headY = -0.2f, top = -0.2f, bottom = -1.9f), 0f, PongLevel.NORMAL)!!
        val b = r.band(1)!!
        assertFalse(b.floor)
        assertEquals(1.7, b.h, 1e-6)
        assertEquals(1.7, y, 1e-6)
        // the head 0.4 m lower: 1.3 m
        assertEquals(1.3, r.update(1, person(height = -1f, headY = -0.6f, top = -0.2f, bottom = -1.9f), 0f, PongLevel.NORMAL)!!, 1e-5)
        // no head seen: null (the paddle holds), the band is still known
        val noHead = person(height = -1f, top = -0.2f, bottom = -1.9f).let {
            BodyFrame.Person(it.id, it.posture, 0, it.x, it.z, it.dist, it.top, it.bottom, it.width, it.area, it.height, it.energy,
                it.head, it.hands, it.u0, it.v0, it.u1, it.v1)
        }
        assertNull(r.update(1, noHead, 0f, PongLevel.NORMAL))
        assertNotNull(r.band(1))
        // a new player on the side starts fresh (a 1.0 m child), not from the adult's height
        r.update(1, person(id = 9, height = -1f, headY = -0.9f, top = -0.9f, bottom = -1.9f), 0f, PongLevel.NORMAL)
        assertEquals(1.0, r.band(1)!!.h, 1e-6)
        // a blob that makes no sense as a height (feet cut, 0.5 m): the default height
        r.update(1, person(id = 10, height = -1f, top = -0.2f, bottom = -0.7f), 0f, PongLevel.NORMAL)
        assertEquals(PongReach.DEFAULT_H, r.band(1)!!.h, 1e-6)
    }

    // ---- speed and catch-up ----------------------------------------------------------------------

    /** Time for the ball to go from one paddle to the other at the current segment speed, s. */
    private fun crossing(p: Pong) = (p.xR - p.xL - 2 * Pong.R) / abs(p.seg.vx)

    @Test fun hardIsFasterAndReachesFurther() {
        val n = Pong(PongLevel.NORMAL).apply { serve(0, true) }
        val h = Pong(PongLevel.HARD).apply { serve(0, true) }
        assertEquals(2.0, crossing(n), 0.05)
        assertTrue(crossing(h) <= 1.6, "hard crossing ${crossing(h)}")
        assertTrue(PongLevel.HARD.low < PongLevel.NORMAL.low && PongLevel.HARD.high > PongLevel.NORMAL.high)
    }

    @Test fun catchUpFactor() {
        assertEquals(1.0, CatchUp.factor(0), 1e-9)
        assertEquals(1.0, CatchUp.factor(-2), 1e-9)
        assertEquals(1.1, CatchUp.factor(1), 1e-9)
        assertEquals(1.3, CatchUp.factor(3), 1e-9)
        assertEquals(1.3, CatchUp.factor(5), 1e-9)
    }

    @Test fun serveTowardsTheLeaderCarriesTheBoost() {
        val p = Pong(PongLevel.NORMAL)
        p.setScore(4, 1)
        p.serve(0, toRight = false) // towards the left player, who leads by 3
        assertEquals(1.3, p.seg.boost, 1e-9)
        assertEquals(-Pong.BASE * 1.3, p.seg.vx, 1e-9)
        p.serve(0, toRight = true) // towards the player who is behind
        assertEquals(1.0, p.seg.boost, 1e-9)
        assertEquals(Pong.BASE, p.seg.vx, 1e-9)
        p.setScore(3, 3)
        p.serve(0, toRight = false)
        assertEquals(1.0, p.seg.boost, 1e-9)
    }

    /** Puts the receiving paddle on the ball at contact and steps there. */
    private fun hit(p: Pong): Pong.Event? {
        val s = p.seg
        val toLeft = s.vx < 0
        val xHit = if (toLeft) p.xL + Pong.R else p.xR - Pong.R
        val tc = s.t0 + ((xHit - s.x0) / s.vx * 1000).toLong()
        val y = p.ballAt(tc)[1]
        if (toLeft) p.padL = y else p.padR = y
        return p.step(tc + 1)
    }

    @Test fun returnTowardsTheLeaderIsFasterWithTheSameAngle() {
        val p = Pong(PongLevel.NORMAL)
        p.setScore(2, 1) // left leads by 1
        p.serve(0, toRight = true) // to the right player (behind): no boost
        val vyBefore = abs(p.seg.vy)
        assertEquals(Pong.Event.HIT_RIGHT, hit(p))
        assertEquals(1.1, p.seg.boost, 1e-9)
        assertEquals(-Pong.BASE * 1.06 * 1.1, p.seg.vx, 1e-9)
        // paddle hit dead centre: the angle (vy / vx without the boost) is unchanged, only the speed grows
        assertEquals(vyBefore * 1.1, abs(p.seg.vy), 1e-9)
        // the left (leading) player's return to the right gets no boost
        assertEquals(Pong.Event.HIT_LEFT, hit(p))
        assertEquals(1.0, p.seg.boost, 1e-9)
        assertEquals(Pong.BASE * 1.06 * 1.06, p.seg.vx, 1e-9)
    }

    @Test fun boostMayPassTheRallyCapButNotBeyondIt() {
        val p = Pong(PongLevel.NORMAL)
        p.setScore(5, 0)
        p.serve(0, toRight = true)
        var maxSpeed = 0.0
        repeat(60) { assertNotNull(hit(p)); maxSpeed = maxOf(maxSpeed, p.speed) }
        assertEquals(PongLevel.NORMAL.rallyMax, p.rally, 1e-9)
        assertEquals(PongLevel.NORMAL.rallyMax * 1.3, maxSpeed, 1e-9)
        assertEquals(0, p.scoreR) // all returned
    }

    @Test fun missScoresAndStopsTheBall() {
        val p = Pong(PongLevel.NORMAL)
        p.serve(0, toRight = false)
        val s = p.seg
        val tc = s.t0 + ((p.xL + Pong.R - s.x0) / s.vx * 1000).toLong()
        val y = p.ballAt(tc)[1]
        p.padL = Pong.clampPad(if (y > 0.5) Pong.HALF else 1 - Pong.HALF)
        assertNull(p.step(tc - 5))
        assertEquals(Pong.Event.POINT_RIGHT, p.step(tc + 1))
        assertEquals(1, p.scoreR); assertEquals(0, p.lastMiss)
        assertFalse(p.live)
        assertNull(p.step(tc + 2000))
    }

    @Test fun foldStaysInside() {
        for (y in listOf(-3.0, -0.2, 0.0, 0.5, 1.0, 1.7, 9.3)) {
            val f = Pong.fold(y)
            assertTrue(f >= Pong.R - 1e-9 && f <= 1 - Pong.R + 1e-9, "fold($y)=$f")
        }
    }

    // ---- match -----------------------------------------------------------------------------------

    /** Ticks [m] every 16 ms from [t0] for [ms], both players present, never touching the ball. */
    private fun runMissing(m: PongMatch, t0: Long, ms: Long, stopAt: PongMatch.Phase? = null): Long {
        var t = t0
        while (t < t0 + ms) {
            val b = m.pong.ballAt(t)
            val away = Pong.clampPad(if (b[1] > 0.5) Pong.HALF else 1 - Pong.HALF)
            m.pong.padL = away; m.pong.padR = away
            m.tick(t, left = true, right = true)
            if (stopAt != null && m.phase == stopAt) return t
            t += 16
        }
        return t
    }

    @Test fun matchJoinCountdownPlayWinNewGame() {
        val m = PongMatch().apply { points = 2 }
        assertEquals(PongMatch.Phase.JOIN, m.phase)
        m.tick(0, left = true, right = false)
        assertEquals(PongMatch.Phase.JOIN, m.phase)
        m.tick(100, left = true, right = true)
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        m.tick(100 + PongMatch.COUNTDOWN_MS, left = true, right = true)
        assertEquals(PongMatch.Phase.PLAY, m.phase)
        assertTrue(m.pong.live)
        val t = runMissing(m, 3200, 60_000, PongMatch.Phase.WON)
        assertEquals(PongMatch.Phase.WON, m.phase)
        assertEquals(2, m.pong.score(m.winner))
        assertTrue(m.pong.score(1 - m.winner) < 2)
        // OK (newGame) skips the celebration: a new game at 0-0 with a countdown
        m.tick(t + 100, true, true)
        assertEquals(PongMatch.Phase.WON, m.phase)
        m.newGame(t + 200)
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        assertEquals(0, m.pong.scoreL + m.pong.scoreR)
        assertEquals(-1, m.winner)
    }

    @Test fun pauseAfterAPointThenServeTowardsTheLoser() {
        val m = PongMatch().apply { points = 7 }
        m.tick(0, true, true)
        val t = runMissing(m, PongMatch.COUNTDOWN_MS, 30_000, PongMatch.Phase.POINT)
        assertEquals(PongMatch.Phase.POINT, m.phase)
        val loser = m.pong.lastMiss
        assertTrue(m.pong.seg.t0 > t)
        assertEquals(if (loser == 1) 1.0 else -1.0, Math.signum(m.pong.seg.vx))
        m.tick(m.pong.seg.t0, true, true)
        assertEquals(PongMatch.Phase.PLAY, m.phase)
    }

    /** Plays a 1-point game with both players present until the winner screen; returns its start. */
    private fun wonGame(m: PongMatch): Long {
        m.points = 1
        m.tick(0, true, true)
        runMissing(m, PongMatch.COUNTDOWN_MS, 30_000, PongMatch.Phase.WON)
        assertEquals(PongMatch.Phase.WON, m.phase)
        return m.phaseAt
    }

    @Test fun winnerScreenStartsAgainByItselfAfterCelebrationAndCountdown() {
        val m = PongMatch()
        val w = wonGame(m)
        val total = PongMatch.CELEBRATE_MS + PongMatch.REMATCH_MS
        assertEquals(w + total, m.nextGameAt)
        m.tick(w + PongMatch.CELEBRATE_MS - 1, true, true)
        assertFalse(m.rematchCountdown(w + PongMatch.CELEBRATE_MS - 1))
        m.tick(w + PongMatch.CELEBRATE_MS, true, true)
        assertTrue(m.rematchCountdown(w + PongMatch.CELEBRATE_MS))
        m.tick(w + total - 1, true, true)
        assertEquals(PongMatch.Phase.WON, m.phase)
        m.tick(w + total, true, true)
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        assertEquals(0L, m.nextGameAt)
    }

    @Test fun winnerScreenWithNobodyGoesToJoin() {
        // nobody during the celebration: it still celebrates; at the countdown it goes to JOIN at once
        val m = PongMatch()
        val w = wonGame(m)
        m.tick(w + 1000, false, false)
        assertEquals(PongMatch.Phase.WON, m.phase)
        m.tick(w + PongMatch.CELEBRATE_MS, false, false)
        assertEquals(PongMatch.Phase.JOIN, m.phase)
    }

    @Test fun leavingDuringTheRematchCountdownGivesTheSeatBack() {
        val m = PongMatch().apply { bot = true }
        val w = wonGame(m)
        m.tick(w + PongMatch.CELEBRATE_MS + 1000, true, false)   // the right player walks away
        assertEquals(PongMatch.SeatKind.OPEN, m.seats[1].kind)
        assertEquals(PongMatch.Phase.WON, m.phase)
        m.tick(w + PongMatch.CELEBRATE_MS + PongMatch.REMATCH_MS, true, false)
        // the left player stayed: a new game against the bot
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        assertEquals(PongMatch.SeatKind.BOT, m.seats[1].kind)
        assertTrue(m.present(0))
        // without the bot a lone player goes back to JOIN
        val off = PongMatch().apply { bot = false }
        val w2 = wonGame(off)
        off.tick(w2 + PongMatch.CELEBRATE_MS + PongMatch.REMATCH_MS, true, false)
        assertEquals(PongMatch.Phase.JOIN, off.phase)
    }

    @Test fun newGameSkipsAtAnyTime() {
        val m = PongMatch()
        m.newGame(0)
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        val w = wonGame(PongMatch().also { it.newGame(0) })
        assertTrue(w > 0)
        val n = PongMatch()
        val t = wonGame(n)
        n.newGame(t + 1)
        assertEquals(PongMatch.Phase.COUNTDOWN, n.phase); assertEquals(t + 1 + PongMatch.COUNTDOWN_MS, n.goAt)
    }

    @Test fun botTakesAnEmptySideAfterFiveSeconds() {
        val m = PongMatch().apply { bot = true }
        m.tick(0, left = true, right = false)
        m.tick(PongMatch.BOT_AFTER_MS - 1, left = true, right = false)
        assertEquals(PongMatch.Phase.JOIN, m.phase)
        m.tick(PongMatch.BOT_AFTER_MS, left = true, right = false)
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        assertTrue(m.botSide[1]); assertFalse(m.botSide[0])
        // a person stepping in before the first serve still gets that side (the bot only stood in)
        m.tick(PongMatch.BOT_AFTER_MS + 100, left = true, right = true)
        assertFalse(m.botSide[1]); assertTrue(m.present(1)); assertFalse(m.seats[1].waiting)
        m.tick(PongMatch.BOT_AFTER_MS + PongMatch.COUNTDOWN_MS, left = true, right = true)
        assertEquals(PongMatch.Phase.PLAY, m.phase)
        assertTrue(m.present(0) && m.present(1))
        // once the ball is in play the bot keeps a side it took, and a newcomer waits
        m.tick(PongMatch.BOT_AFTER_MS + PongMatch.COUNTDOWN_MS + 500, left = true, right = false)
        m.tick(PongMatch.BOT_AFTER_MS + PongMatch.COUNTDOWN_MS + 500 + PongMatch.BOT_AFTER_MS, left = true, right = false)
        assertTrue(m.botSide[1])
        m.tick(PongMatch.BOT_AFTER_MS + PongMatch.COUNTDOWN_MS + 1000 + PongMatch.BOT_AFTER_MS, left = true, right = true)
        assertTrue(m.botSide[1]); assertTrue(m.seats[1].waiting); assertFalse(m.present(1))

        val off = PongMatch().apply { bot = false }
        off.tick(0, true, false); off.tick(20_000, true, false)
        assertEquals(PongMatch.Phase.JOIN, off.phase)
    }

    // ---- waiting for a second player (PS9, owner 2026-10-18) -------------------------------------

    @Test fun aLonePlayerWaitsFiveSecondsForCompanyBeforeTheBot() {
        val m = PongMatch().apply { bot = true }
        // an empty room for half a minute: the bot's clock never starts, nobody to play against
        m.tick(0, false, false)
        m.tick(30_000, left = true, right = false)
        assertEquals(PongMatch.Phase.JOIN, m.phase)
        m.tick(30_000 + PongMatch.BOT_AFTER_MS - 1, left = true, right = false)
        assertEquals(PongMatch.Phase.JOIN, m.phase)
        assertFalse(m.botSide[1])
        m.tick(30_000 + PongMatch.BOT_AFTER_MS, left = true, right = false)
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        assertTrue(m.botSide[1])
    }

    @Test fun twoPeopleWalkingInTogetherBothPlay() {
        val m = PongMatch().apply { bot = true }
        m.tick(0, left = true, right = false)
        m.tick(2000, left = true, right = true)          // the second one arrives within the 5 s
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        assertFalse(m.botSide[0] || m.botSide[1])
        assertTrue(m.present(0) && m.present(1))
    }

    @Test fun theJoinScreenCountsDownToTheBot() {
        val m = PongMatch().apply { bot = true }
        m.tick(0, left = true, right = false)
        assertEquals(5, m.botInSec(1, 0))            // the whole wait, rounded up
        assertEquals(3, m.botInSec(1, 2000))
        assertEquals(1, m.botInSec(1, 4001))
        assertEquals(0, m.botInSec(1, PongMatch.BOT_AFTER_MS)) // the bot is taking the side
        assertEquals(0, m.botInSec(0, 2000))         // a side with a player never counts down
        // Two people walking in together: no countdown on either side.
        val two = PongMatch().apply { bot = true }
        two.tick(0, left = true, right = true)
        assertEquals(0, two.botInSec(0, 1000))
        assertEquals(0, two.botInSec(1, 1000))
        // An empty room: nothing to count down to.
        val empty = PongMatch().apply { bot = true }
        empty.tick(0, left = false, right = false)
        assertEquals(0, empty.botInSec(0, 1000))
        assertEquals(0, empty.botInSec(1, 1000))
    }

    @Test fun aServeWaitsForAPlayerWhoSteppedOut() {
        val m = PongMatch().apply { points = 7 }
        m.tick(0, true, true)
        val t = runMissing(m, PongMatch.COUNTDOWN_MS, 30_000, PongMatch.Phase.POINT)
        val to = if (m.pong.seg.vx > 0) 1 else 0
        var tt = t
        while (tt < t + 3000) {
            m.tick(tt, left = to != 0, right = to != 1)  // the player the serve goes to steps out
            tt += 16
        }
        assertEquals(PongMatch.Phase.POINT, m.phase)
        assertTrue(m.pong.seg.t0 >= tt - 32, "the serve kept being pushed back")
        assertEquals(Pong.W / 2, m.pong.seg.x0, 1e-9)          // the ball waits in the middle
        // back in view: the serve goes at once, and the bot never took the side
        assertEquals(PongMatch.SeatKind.HUMAN, m.seats[to].kind)
        m.tick(tt, left = true, right = true)
        assertEquals(PongMatch.Phase.PLAY, m.phase)
    }

    @Test fun emptyRoomAbandonsTheGame() {
        val m = PongMatch()
        m.tick(0, true, true); m.tick(PongMatch.COUNTDOWN_MS, true, true)
        assertEquals(PongMatch.Phase.PLAY, m.phase)
        m.tick(4000, false, false)
        m.tick(4000 + PongMatch.ABANDON_MS, false, false)
        assertEquals(PongMatch.Phase.JOIN, m.phase)
    }

    // ---- stature (PS1) -----------------------------------------------------------------------------

    /** Feeds [st] [ms] of frames at 30 Hz from [t0] with head height [h] (camera 2 m up). */
    private fun feed(st: PongStature, t0: Long, ms: Long, h: Float, handY: Float? = null, posture: Int = 1): Long {
        var t = t0
        while (t < t0 + ms) { st.update(person(height = h, headY = h - 2f, handY = handY, posture = posture), 2.0f, t); t += 33 }
        return t
    }

    @Test fun statureIsTheHeadPointPlusTheHeadTop() {
        val st = PongStature()
        var t = feed(st, 0, 500, 1.66f)
        assertFalse(st.steady)                         // not a full second of samples yet
        t = feed(st, t, 1000, 1.66f)
        assertTrue(st.steady)
        assertEquals(1.74, st.stature, 1e-6)
        assertEquals(170, st.heightCm()); assertEquals(false, st.isKid())
        // a child: 1.12 + 0.08 = 1.20 m
        val kid = PongStature()
        feed(kid, 0, 2000, 1.12f)
        assertEquals(1.20, kid.stature, 1e-6); assertEquals(120, kid.heightCm()); assertEquals(true, kid.isKid())
    }

    @Test fun statureSteadyThroughACrouchAJumpAndARaisedHand() {
        val st = PongStature()
        var t = feed(st, 0, 3000, 1.66f)
        assertEquals(1.74, st.stature, 1e-6)
        // a held crouch (even read as standing): never lowers a steady stature
        t = feed(st, t, 4000, 1.10f)
        assertEquals(1.74, st.stature, 1e-6)
        // a jump: the head shoots up and comes back down
        for (h in listOf(1.80f, 1.95f, 2.05f, 2.08f, 2.05f, 1.95f, 1.80f, 1.66f)) { st.update(person(height = h, headY = h - 2f), 2.0f, t); t += 33 }
        t = feed(st, t, 2000, 1.66f)
        assertEquals(1.74, st.stature, 1e-6)
        // a hand above the head: no samples (a hand raised high doesn't count as the head)
        t = feed(st, t, 3000, 1.90f, handY = 0.2f)
        assertEquals(1.74, st.stature, 1e-6)
        // sitting: no samples either
        feed(st, t, 3000, 1.90f, posture = 2)
        assertEquals(1.74, st.stature, 1e-6)
    }

    @Test fun bucketClassAndHysteresis() {
        assertEquals(170, PongHeight.bucketCm(1.70)); assertEquals(170, PongHeight.bucketCm(1.799))
        assertEquals(120, PongHeight.bucketCm(1.20)); assertEquals(110, PongHeight.bucketCm(1.10))
        assertTrue(PongHeight.isKid(1.39)); assertFalse(PongHeight.isKid(1.40))
        val st = PongStature()
        var t = feed(st, 0, 2000, 1.62f)               // 1.70 m
        assertEquals(170, st.heightCm())
        t = feed(st, t, 2100, 1.605f)                  // 1.685 m: within the 2 cm hysteresis, still 170
        assertEquals(1.685, st.stature, 1e-6); assertEquals(170, st.heightCm())
        feed(st, t, 2100, 1.59f)                       // 1.67 m: below it, 160 (a small drop is allowed)
        assertEquals(1.67, st.stature, 1e-6); assertEquals(160, st.heightCm())
        // the class word at the kid boundary holds within the hysteresis
        val k = PongStature()
        t = feed(k, 0, 2000, 1.31f)                    // 1.39 m: kid
        assertEquals(true, k.isKid())
        feed(k, t, 2100, 1.33f)                        // 1.41 m: still kid (< 1.42)
        assertEquals(true, k.isKid())
    }

    @Test fun withoutAFloorThereAreNoCentimetres() {
        val st = PongStature()
        repeat(60) { st.update(person(height = -1f, top = -0.2f, bottom = -1.4f), 0f, it * 33L) }
        assertTrue(st.stature.isNaN()); assertEquals(-1, st.heightCm())
        assertEquals(1.2, st.approx, 1e-6); assertEquals(true, st.isKid())
        assertFalse(st.band(PongLevel.NORMAL).floor)
    }

    // ---- seats (PS2) -------------------------------------------------------------------------------

    private fun seen(id: Int, half: Int, stature: Double, lv: PongLevel = PongLevel.NORMAL) =
        PongMatch.Seen(id, half, stature, PongReach.band(stature - PongHeight.HEAD_TOP_M, lv, true))

    /** A child (left, 1.20 m) and an adult (right, 1.80 m) start playing; returns the time of the first serve. */
    private fun kidAndAdultPlaying(m: PongMatch): Long {
        m.tick(0, listOf(seen(1, 0, 1.20), seen(2, 1, 1.80)))
        assertEquals(PongMatch.Phase.COUNTDOWN, m.phase)
        m.tick(PongMatch.COUNTDOWN_MS, listOf(seen(1, 0, 1.20), seen(2, 1, 1.80)))
        assertEquals(PongMatch.Phase.PLAY, m.phase); assertTrue(m.locked)
        return PongMatch.COUNTDOWN_MS
    }

    @Test fun courtAndGoalsAreFixedThroughAGame() {
        val m = PongMatch()
        val t0 = kidAndAdultPlaying(m)
        val court = m.court.copyOf(); val goals = m.pong.goal.map { it.copyOf() }
        assertEquals(1.12 * 0.6, court[0], 1e-6); assertEquals(1.72 * 1.1, court[1], 1e-6)
        // the adult leaves for 6 s (the bot takes over after 5 s) and a tall stranger walks through the left half
        var t = t0
        while (t < t0 + 20_000) {
            val people = when {
                t < t0 + 3000 -> listOf(seen(1, 0, 1.20))
                t < t0 + 6000 -> listOf(seen(1, 0, 1.20), seen(7, 0, 1.95))
                else -> listOf(seen(1, 0, 1.20), seen(2, 1, 1.80))
            }
            m.tick(t, people)
            if (m.phase == PongMatch.Phase.WON) break
            assertTrue(court.contentEquals(m.court), "court at $t")
            for (s in 0..1) assertTrue(goals[s].contentEquals(m.pong.goal[s]), "goal $s at $t")
            t += 16
        }
    }

    @Test fun aLostPlayerIsFoundAgainByHeightAndAStrangerIsNot() {
        val m = PongMatch()
        val t0 = kidAndAdultPlaying(m)
        // the kid's track is lost; a new track 1.95 m in their half: not them
        m.tick(t0 + 100, listOf(seen(9, 0, 1.95), seen(2, 1, 1.80)))
        assertFalse(m.present(0)); assertEquals(1, m.seats[0].track); assertTrue(m.seats[0].waiting)
        assertEquals(100L, m.lostFor(0, t0 + 200))
        // the kid comes back as track 5 (1.24 m, within 10 cm): the seat is theirs again
        m.tick(t0 + 2000, listOf(seen(9, 0, 1.95), seen(5, 0, 1.24), seen(2, 1, 1.80)))
        assertTrue(m.present(0)); assertEquals(5, m.seats[0].track)
        assertEquals(1.20, m.seats[0].stature, 1e-9)       // the locked stature stays
        // the adult's track is lost; the kid's new track never takes the adult's seat
        m.tick(t0 + 2100, listOf(seen(5, 0, 1.24)))
        assertFalse(m.present(1)); assertEquals(5, m.seats[0].track)
        // the adult found again in the left half (they wandered): still the right paddle
        m.tick(t0 + 2200, listOf(seen(5, 0, 1.24), seen(11, 0, 1.83)))
        assertTrue(m.present(1)); assertEquals(11, m.seats[1].track); assertEquals(5, m.seats[0].track)
    }

    @Test fun botTakeoverIsFinalAndNobodySwitchesSides() {
        val m = PongMatch().apply { bot = true }
        val t0 = kidAndAdultPlaying(m)
        m.tick(t0 + 100, listOf(seen(1, 0, 1.20)))                         // the adult goes
        m.tick(t0 + 100 + PongMatch.BOT_AFTER_MS - 1, listOf(seen(1, 0, 1.20)))
        assertEquals(PongMatch.SeatKind.HUMAN, m.seats[1].kind)
        m.tick(t0 + 100 + PongMatch.BOT_AFTER_MS, listOf(seen(1, 0, 1.20)))
        assertEquals(PongMatch.SeatKind.BOT, m.seats[1].kind)
        // the adult comes back: the bot keeps the side, the adult waits
        m.tick(t0 + 100 + PongMatch.BOT_AFTER_MS + 500, listOf(seen(1, 0, 1.20), seen(2, 1, 1.80)))
        assertEquals(PongMatch.SeatKind.BOT, m.seats[1].kind); assertTrue(m.seats[1].waiting)
        // the players swap halves: each keeps their own paddle
        val n = PongMatch()
        val u = kidAndAdultPlaying(n)
        n.tick(u + 500, listOf(seen(2, 0, 1.80), seen(1, 1, 1.20)))
        assertEquals(1, n.seats[0].track); assertEquals(2, n.seats[1].track)
        assertTrue(n.present(0) && n.present(1))
        // and every seat is open again at the next game
        m.newGame(t0 + 20_000)
        assertEquals(PongMatch.SeatKind.OPEN, m.seats[1].kind)
    }

    @Test fun pongIsNoLongerAnInteractiveEffect() {
        assertEquals(InteractiveMode.OFF, InteractiveMode.of("pong"))
        assertFalse("pong" in InteractiveMode.ids)
        assertEquals(PongLevel.NORMAL, PongLevel.of("nonsense"))
        assertEquals(PongLevel.HARD, PongLevel.of("hard"))
    }

    // ---- stats for the scoreboards (Phase 7, 7.1) ------------------------------------------------

    /** Ticks [m] every 16 ms with both paddles on the ball (always returned) until [hits] more hits. */
    private fun runReturning(m: PongMatch, t0: Long, hits: Int): Long {
        var t = t0
        val target = m.stats.hits.sum() + hits
        while (m.stats.hits.sum() < target) {
            val y = Pong.clampPad(m.pong.ballAt(t)[1])
            m.pong.padL = y; m.pong.padR = y
            m.tick(t, left = true, right = true)
            t += 16
            check(t < t0 + 120_000) { "no hits" }
        }
        return t
    }

    /** Join and count down: play starts; returns the time. */
    private fun startPlaying(m: PongMatch): Long {
        m.tick(0, true, true)
        m.tick(PongMatch.COUNTDOWN_MS, true, true)
        assertEquals(PongMatch.Phase.PLAY, m.phase)
        return PongMatch.COUNTDOWN_MS + 16
    }

    @Test fun statsCountHitsRallyAndSpeeds() {
        val m = PongMatch(Pong(PongLevel.NORMAL))
        var t = startPlaying(m)
        val s = m.stats
        assertEquals(1.0, s.topSpeed, 1e-9) // the serve
        t = runReturning(m, t, 5)
        assertEquals(5, s.hits.sum())
        assertEquals(5, s.rally); assertEquals(5, s.longestRally)
        // served to the right: the right player returns first, so hits go R L R L R
        assertEquals(2, s.hits[0]); assertEquals(3, s.hits[1])
        // level score: no catch-up, hit n flies at the rally speed 1.06^n
        assertEquals(Math.pow(1.06, 5.0), s.topSpeed, 1e-9)
        assertEquals(Math.pow(1.06, 4.0), s.bestSpeed[0], 1e-9)
        assertEquals(Math.pow(1.06, 5.0), s.bestSpeed[1], 1e-9)
        assertTrue(s.history.isEmpty())
    }

    @Test fun statsLongestRallyAcrossPointsAndHistory() {
        val m = PongMatch().apply { points = 7 }
        var t = startPlaying(m)
        t = runReturning(m, t, 4)
        t = runMissing(m, t, 30_000, PongMatch.Phase.POINT)
        val s = m.stats
        assertEquals(0, s.rally) // a new rally waits for the serve
        assertEquals(4, s.longestRally)
        assertEquals(listOf(m.pong.scoreL - m.pong.scoreR), s.history)
        // a shorter rally keeps the longest
        t = runReturning(m, m.pong.seg.t0, 2)
        assertEquals(2, s.rally); assertEquals(4, s.longestRally)
        runMissing(m, t, 30_000, PongMatch.Phase.POINT)
        assertEquals(2, s.history.size)
        assertEquals(m.pong.scoreL - m.pong.scoreR, s.history.last())
    }

    @Test fun statsHistoryHasOnePointPerPointPlayedAndGamesWonSurvivesNewGame() {
        val m = PongMatch().apply { points = 2 }
        var t = startPlaying(m)
        t = runMissing(m, t, 60_000, PongMatch.Phase.WON)
        val s = m.stats
        assertEquals(m.pong.scoreL + m.pong.scoreR, s.history.size)
        val first = m.winner
        assertEquals(1, s.gamesWon[first]); assertEquals(0, s.gamesWon[1 - first])
        // a new game clears the game stats, not the tally
        m.newGame(t + 100)
        assertTrue(s.history.isEmpty()); assertEquals(0, s.hits.sum()); assertEquals(0, s.longestRally)
        assertEquals(0.0, s.topSpeed, 0.0)
        m.tick(t + 100 + PongMatch.COUNTDOWN_MS, true, true)
        runMissing(m, t + 116 + PongMatch.COUNTDOWN_MS, 60_000, PongMatch.Phase.WON)
        assertEquals(2, s.gamesWon.sum())
        // a new session (the screen opened again) clears everything
        s.resetSession()
        assertEquals(0, s.gamesWon.sum())
    }

    @Test fun statsSpeedIncludesCatchUp() {
        val st = PongStats()
        st.hit(1, 1.06 * 1.3)
        assertEquals(1.06 * 1.3, st.bestSpeed[1], 1e-9)
        assertEquals(0.0, st.bestSpeed[0], 0.0)
        assertEquals(1.06 * 1.3, st.topSpeed, 1e-9)
    }

    // ---- scoreboards on the other walls (Phase 7.3) ---------------------------------------------

    @Test fun boardRolesTwoWallsShare() {
        assertEquals(mapOf(1 to PongBoard.SHARED), PongBoard.roles(listOf(0, 1), 0))
        assertEquals(mapOf(0 to PongBoard.SHARED), PongBoard.roles(listOf(0, 1), 1))
    }

    @Test fun boardRolesThreeWallsLeftAndRight() {
        // Room order decides, wherever the game wall sits: the room's left wall is the left player.
        assertEquals(mapOf(1 to PongBoard.LEFT, 2 to PongBoard.RIGHT), PongBoard.roles(listOf(0, 1, 2), 0))
        assertEquals(mapOf(0 to PongBoard.LEFT, 2 to PongBoard.RIGHT), PongBoard.roles(listOf(0, 1, 2), 1))
        assertEquals(mapOf(0 to PongBoard.LEFT, 1 to PongBoard.RIGHT), PongBoard.roles(listOf(0, 1, 2), 2))
    }

    @Test fun boardRolesFourWallsExtraShare() {
        // Four walls: left, right, and the two further walls share.
        assertEquals(mapOf(1 to PongBoard.LEFT, 2 to PongBoard.RIGHT, 3 to PongBoard.SHARED),
            PongBoard.roles(listOf(0, 1, 2, 3), 0))
        assertEquals(mapOf(0 to PongBoard.LEFT, 2 to PongBoard.RIGHT, 3 to PongBoard.SHARED),
            PongBoard.roles(listOf(0, 1, 2, 3), 1))
        assertEquals(mapOf(0 to PongBoard.LEFT, 1 to PongBoard.RIGHT, 3 to PongBoard.SHARED),
            PongBoard.roles(listOf(0, 1, 2, 3), 2))
    }

    @Test fun boardRolesFiveWallsShareTheRest() {
        assertEquals(mapOf(1 to PongBoard.LEFT, 2 to PongBoard.RIGHT, 3 to PongBoard.SHARED, 4 to PongBoard.SHARED),
            PongBoard.roles(listOf(0, 1, 2, 3, 4), 0))
    }
}
