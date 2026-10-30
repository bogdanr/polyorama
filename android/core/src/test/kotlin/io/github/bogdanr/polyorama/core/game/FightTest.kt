package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.game.Fight.Defense
import io.github.bogdanr.polyorama.core.game.Fight.Outcome
import io.github.bogdanr.polyorama.core.game.Fight.Zone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FightTest {
    private val w = FightTuning.WINDUP_MS
    private val head = FightTuning.HEAD_DAMAGE
    private val body = FightTuning.BODY_DAMAGE
    /** Damage of a [base] punch at multiplier [m] (the engine rounds). */
    private fun dmg(base: Double, m: Double = 1.0) = Math.round(base * m).toInt()

    /** Left (side 0) throws one punch at [t] and it lands against [d]. */
    private fun Fight.land(t: Long, zone: Zone = Zone.HEAD, hand: Int = 0, uppercut: Boolean = false, d: Defense = Defense.NONE, side: Int = 0): Fight.Result {
        assertNotNull(punch(side, hand, zone, uppercut, t))
        val r = step(t + w) { d }
        assertEquals(1, r.size)
        return r[0]
    }

    // ---------------------------------------------------------------- resolution (plan "Resolution")

    @Test fun plainHitsDoHeadTenBodyEight() {
        val f = Fight()
        assertEquals(dmg(head), f.land(0, Zone.HEAD).damage)
        assertEquals(dmg(body), f.land(10_000, Zone.BODY).damage)
        assertEquals(FightTuning.LIFE - dmg(head) - dmg(body), f.life[1])
        assertEquals(100, f.life[0])
    }

    @Test fun outcomeIsDecidedAtImpactNotAtOnset() {
        val f = Fight()
        f.punch(0, 0, Zone.HEAD, false, 0)
        assertTrue(f.step(w - 1) { Defense.NONE }.isEmpty())
        // The defender ducks during the windup: it counts.
        assertEquals(Outcome.DUCKED, f.step(w) { Defense(ducking = true) }.single().outcome)
    }

    @Test fun stepBackDodgesEverythingEvenUppercuts() {
        val f = Fight()
        assertEquals(Outcome.DODGED, f.land(0, Zone.BODY, d = Defense(steppingBack = true)).outcome)
        assertEquals(Outcome.DODGED, f.land(1000, uppercut = true, d = Defense(steppingBack = true, guard = true)).outcome)
        assertEquals(100, f.life[1])
    }

    @Test fun duckMakesHeadPunchesMissButNotBodyOrUppercut() {
        val f = Fight()
        val duck = Defense(ducking = true)
        assertEquals(Outcome.DUCKED, f.land(0, Zone.HEAD, d = duck).outcome)
        assertEquals(Outcome.HIT, f.land(1000, Zone.BODY, d = duck).outcome)
        assertEquals(Outcome.HIT, f.land(2000, uppercut = true, d = duck).outcome)
    }

    @Test fun guardBlocksHeadPunchesNotBodyOrUppercut() {
        val f = Fight()
        val g = Defense(guard = true)
        assertEquals(Outcome.BLOCKED, f.land(0, Zone.HEAD, d = g).outcome)
        assertEquals(Outcome.HIT, f.land(1000, Zone.BODY, d = g).outcome)
        val up = f.land(2000, uppercut = true, d = g)
        assertEquals(Outcome.HIT, up.outcome)
        assertEquals(Zone.HEAD, up.punch.zone)
        assertEquals(dmg(head, FightTuning.UPPERCUT_BONUS), up.damage)
    }

    @Test fun duckWinsOverGuardInRuleOrder() {
        val f = Fight()
        assertEquals(Outcome.DUCKED, f.land(0, d = Defense(guard = true, ducking = true)).outcome)
    }

    // ---------------------------------------------------------------- named punches, cooldown

    @Test fun oneTwoNeedsTwoHandsWithinTheWindow() {
        val f = Fight()
        assertFalse(f.punch(0, 0, Zone.HEAD, false, 0)!!.oneTwo)
        val cross = f.punch(0, 1, Zone.HEAD, false, FightTuning.ONE_TWO_MS)!!
        assertTrue(cross.oneTwo)
        // A third punch starts a new pair.
        assertFalse(f.punch(0, 0, Zone.HEAD, false, FightTuning.ONE_TWO_MS + 400)!!.oneTwo)
        // Too slow: no 1-2.
        assertFalse(f.punch(0, 1, Zone.HEAD, false, 2 * FightTuning.ONE_TWO_MS + 401)!!.oneTwo)
        // Same hand twice: no 1-2.
        val g = Fight()
        g.punch(0, 0, Zone.HEAD, false, 0)
        assertFalse(g.punch(0, 0, Zone.HEAD, false, 400)!!.oneTwo)
    }

    @Test fun crossDoesFiftyPercentMore() {
        val f = Fight()
        f.punch(0, 0, Zone.HEAD, false, 0)
        f.punch(0, 1, Zone.HEAD, false, 300)
        val r = f.step(1000) { Defense.NONE }
        assertEquals(listOf(dmg(head), dmg(head, FightTuning.ONE_TWO_BONUS)), r.map { it.damage })
    }

    @Test fun eachHandCoolsDownIndependently() {
        val f = Fight()
        assertNotNull(f.punch(0, 0, Zone.HEAD, false, 0))
        assertNull(f.punch(0, 0, Zone.HEAD, false, FightTuning.HAND_COOLDOWN_MS - 1))
        assertNotNull(f.punch(0, 1, Zone.HEAD, false, 10))
        assertNotNull(f.punch(0, 0, Zone.HEAD, false, FightTuning.HAND_COOLDOWN_MS))
        // The other side is not affected.
        assertNotNull(f.punch(1, 0, Zone.HEAD, false, 1))
    }

    // ---------------------------------------------------------------- Fire, catch-up, cap

    @Test fun fireStartsAfterExactlyThreeHitsAndDoublesForSixSeconds() {
        val f = Fight()
        assertFalse(f.land(0).fireStarted)
        assertFalse(f.land(1000).fireStarted)
        val third = f.land(2000)
        assertTrue(third.fireStarted)
        val at = 2000 + w
        assertTrue(f.onFire(0, at))
        assertFalse(f.onFire(0, at + FightTuning.FIRE_MS))
        // Body x Fire (catch-up is 1: the left is ahead).
        assertEquals(dmg(body, FightTuning.FIRE_MULT), f.land(3000, Zone.BODY).damage)
        assertEquals(dmg(body), f.land(at + FightTuning.FIRE_MS, Zone.BODY).damage)
    }

    @Test fun aMissOrBeingHitBreaksTheStreak() {
        val f = Fight()
        f.land(0); f.land(1000)
        f.land(2000, d = Defense(guard = true))
        assertFalse(f.land(3000).fireStarted)
        f.land(4000)
        f.land(5000, side = 1)
        assertFalse(f.land(6000).fireStarted)
        assertEquals(1, f.streak[0])
    }

    @Test fun catchUpGivesTheFighterBehindUpToThirtyPercent() {
        assertEquals(1.0, Fight.catchUp(-20), 1e-9)
        assertEquals(1.0, Fight.catchUp(0), 1e-9)
        assertEquals(1.15, Fight.catchUp(15), 1e-9)
        assertEquals(1.3, Fight.catchUp(30), 1e-9)
        assertEquals(1.3, Fight.catchUp(90), 1e-9)
        val f = Fight()
        f.life[0] = 50
        assertEquals(dmg(head, 1.3), f.land(0).damage)
    }

    @Test fun allBonusesTogetherAreCappedAtThree() {
        val f = Fight()
        f.life[0] = 40 // catch-up 1.3
        f.fireUntil[0] = 100_000 // x2
        f.punch(0, 0, Zone.HEAD, true, 0) // uppercut 1.3
        val p = f.punch(0, 1, Zone.HEAD, true, 300)!! // + 1-2 1.5
        assertTrue(p.oneTwo && p.uppercut)
        assertEquals(FightTuning.MAX_MULT, f.mult(p, 300), 1e-9)
        val r = f.step(1000) { Defense.NONE }
        assertEquals(dmg(head, FightTuning.MAX_MULT), r[1].damage)
    }

    @Test fun koStopsLaterPunches() {
        val f = Fight()
        f.life[1] = 1
        f.punch(0, 0, Zone.HEAD, false, 0)
        f.punch(1, 0, Zone.HEAD, false, 10)
        val r = f.step(1000) { Defense.NONE }
        assertEquals(1, r.size)
        assertTrue(r[0].ko)
        assertEquals(0, f.life[1])
        assertEquals(100, f.life[0])
    }

    // ---------------------------------------------------------------- match

    private fun FightMatch.startBoth(t: Long = 0): Long {
        tick(t, true, true)
        assertEquals(FightMatch.Phase.COUNTDOWN, phase)
        val go = t + FightMatch.COUNTDOWN_MS
        tick(go, true, true)
        assertEquals(FightMatch.Phase.FIGHT, phase)
        return go
    }

    /** Left knocks right out from full life with head punches; returns the time after the KO. */
    private fun FightMatch.koRight(t0: Long): Long {
        var t = t0
        while (phase == FightMatch.Phase.FIGHT) {
            punch(0, ((t / 1000) % 2).toInt(), Zone.HEAD, false, t)
            tick(t + w, true, true)
            t += 1000
        }
        return t
    }

    @Test fun twoPeopleStartAFightAfterTheCountdown() {
        val m = FightMatch()
        m.startBoth()
        assertEquals(1, m.round)
        assertEquals(60L, m.secondsLeft(FightMatch.COUNTDOWN_MS))
    }

    @Test fun punchesOnlyCountWhileFighting() {
        val m = FightMatch()
        m.tick(0, true, true)
        assertNull(m.punch(0, 0, Zone.HEAD, false, 100))
    }

    @Test fun koWinsTheRoundAndBestOfThreeTheGame() {
        val m = FightMatch()
        var t = m.startBoth()
        t = m.koRight(t)
        assertEquals(FightMatch.Phase.ROUND_OVER, m.phase)
        assertEquals(0, m.roundWinner)
        assertEquals(1, m.stats.roundsWon[0])
        t += FightMatch.ROUND_PAUSE_MS
        m.tick(t, true, true)
        assertEquals(FightMatch.Phase.FIGHT, m.phase)
        assertEquals(2, m.round)
        assertEquals(100, m.fight.life[1])
        m.koRight(t)
        assertEquals(FightMatch.Phase.WON, m.phase)
        assertEquals(0, m.winner)
        assertEquals(1, m.stats.gamesWon[0])
    }

    @Test fun bestOfOneEndsAfterOneRound() {
        val m = FightMatch().apply { rounds = 1 }
        m.koRight(m.startBoth())
        assertEquals(FightMatch.Phase.WON, m.phase)
    }

    @Test fun theClockGivesTheRoundToMoreLifeAndReplaysADraw() {
        val m = FightMatch()
        var t = m.startBoth()
        m.punch(1, 0, Zone.BODY, false, t)
        m.tick(t + w, true, true)
        t += FightMatch.ROUND_MS
        m.tick(t, true, true)
        assertEquals(FightMatch.Phase.ROUND_OVER, m.phase)
        assertEquals(1, m.roundWinner)
        t += FightMatch.ROUND_PAUSE_MS
        m.tick(t, true, true)
        t += FightMatch.ROUND_MS
        m.tick(t, true, true)
        assertEquals(FightMatch.Phase.ROUND_OVER, m.phase)
        assertEquals(-1, m.roundWinner)
        assertEquals(listOf(0, 1), m.stats.roundsWon.toList())
        m.tick(t + FightMatch.ROUND_PAUSE_MS, true, true)
        assertEquals(3, m.round)
    }

    @Test fun theDummyComesAfterFiveSecondsAloneAndFights() {
        val m = FightMatch()
        m.tick(0, true, false)
        assertEquals(FightMatch.Phase.JOIN, m.phase)
        m.tick(GameSeats.BOT_AFTER_MS - 1, true, false)
        assertEquals(FightMatch.Phase.JOIN, m.phase)
        m.tick(GameSeats.BOT_AFTER_MS, true, false)
        assertEquals(FightMatch.Phase.COUNTDOWN, m.phase)
        assertTrue(m.botSide[1])
        var t = GameSeats.BOT_AFTER_MS + FightMatch.COUNTDOWN_MS
        var landed = 0
        while (t < GameSeats.BOT_AFTER_MS + FightMatch.COUNTDOWN_MS + 20_000) {
            landed += m.tick(t, true, false).count { it.punch.side == 1 }
            t += 16
        }
        assertTrue(landed in 7..13, "dummy punches in 20 s: $landed")
        assertTrue(m.stats.punches[1] >= landed)
    }

    @Test fun stepApartPausesPunches() {
        val m = FightMatch()
        val t = m.startBoth()
        val seen = listOf(GameSeats.Seen(1, 0), GameSeats.Seen(2, 1))
        m.tick(t, seen, 0.6, { Defense.NONE })
        assertTrue(m.tooClose)
        assertNull(m.punch(0, 0, Zone.HEAD, false, t))
        m.tick(t + 16, seen, 1.2, { Defense.NONE })
        assertFalse(m.tooClose)
        assertNotNull(m.punch(0, 0, Zone.HEAD, false, t + 16))
    }

    @Test fun anExhibitionOfTwoDummiesPlaysAWholeGameAndEnds() {
        val m = FightMatch()
        m.exhibition(0)
        assertEquals(FightMatch.Phase.COUNTDOWN, m.phase)
        assertTrue(m.botSide[0] && m.botSide[1])
        var t = 0L
        var won = -1L
        var best = 0
        while (t < 15 * 60_000L && m.phase != FightMatch.Phase.JOIN) {
            m.tick(t, false, false)
            if (m.phase == FightMatch.Phase.WON && won < 0) { won = t; best = m.stats.roundsWon.max() }
            t += 16
        }
        assertTrue(won > 0, "no winner")
        assertEquals(FightMatch.Phase.JOIN, m.phase)
        assertFalse(m.exhibition)
        assertEquals(m.need, best)
        // Nobody in view does not end it early, and a new game ends it.
        m.exhibition(t)
        m.newGame(t + 16)
        assertFalse(m.exhibition)
    }

    @Test fun everybodyGoneReturnsToJoin() {
        val m = FightMatch()
        val t = m.startBoth()
        m.tick(t + 16, false, false)
        m.tick(t + 16 + FightMatch.ABANDON_MS, false, false)
        assertEquals(FightMatch.Phase.JOIN, m.phase)
    }

    @Test fun statsCountWhatHappened() {
        val m = FightMatch()
        val t = m.startBoth()
        m.punch(0, 0, Zone.HEAD, true, t)
        m.punch(0, 1, Zone.BODY, false, t + 200)
        m.tick(t + 500, true, true) { Defense(guard = true) }
        m.punch(1, 0, Zone.HEAD, false, t + 600)
        m.tick(t + 900, true, true) { s -> if (s == 0) Defense(ducking = true) else Defense.NONE }
        with(m.stats) {
            assertEquals(2, punches[0]); assertEquals(1, punches[1])
            assertEquals(2, hits[0]); assertEquals(1, headHits[0]); assertEquals(1, bodyHits[0])
            assertEquals(1, uppercuts[0]); assertEquals(1, oneTwos[0])
            assertEquals(1, ducked[0]); assertEquals(2, bestStreak[0])
        }
    }
}
