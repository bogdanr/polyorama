package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.game.Fight.Outcome
import io.github.bogdanr.polyorama.core.game.Fight.Touch
import io.github.bogdanr.polyorama.core.game.Fight.Zone
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.Facing
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FightSpaceTest {
    private fun FightMatch.startBoth(t: Long = 0): Long {
        tick(t, true, true)
        val go = t + FightMatch.COUNTDOWN_MS
        tick(go, true, true)
        assertEquals(FightMatch.Phase.FIGHT, phase)
        return go
    }

    // ---------------------------------------------------------------- distance and the middle line

    @Test fun oneMetreApartTheyCanTouch() {
        val sp = FightSpace()
        sp.place(0, -0.5f); sp.place(1, 0.5f)
        assertEquals(FightPose.APART, sp.x[1] - sp.x[0], 1e-4f)
        sp.place(0, -1.0f); sp.place(1, 1.0f)
        assertEquals(2 * FightPose.APART, sp.x[1] - sp.x[0], 1e-4f)
        // a wider setting: 1.5 m apart now touch
        sp.contactM = 1.5f
        sp.place(0, -0.75f); sp.place(1, 0.75f)
        assertEquals(FightPose.APART, sp.x[1] - sp.x[0], 1e-4f)
    }

    @Test fun pastTheMiddleLineAtMostHalfAMetreAndCounted() {
        val sp = FightSpace()
        sp.place(0, 0.02f)
        assertFalse(sp.over[0], "noise at the line is not over")
        sp.place(0, 0.3f)
        assertTrue(sp.over[0])
        assertEquals(0.3f * sp.k, sp.x[0], 1e-4f)
        sp.place(0, 1.4f) // the person walks to the far edge; the stick man stops at 50 cm
        assertEquals(sp.crossM * sp.k, sp.x[0], 1e-4f)
        sp.place(1, -2f)
        assertTrue(sp.over[1]); assertEquals(-sp.crossM * sp.k, sp.x[1], 1e-4f)
        // and never through each other
        sp.place(0, 0.5f); sp.place(1, -0.5f)
        sp.separate()
        assertTrue(sp.x[1] - sp.x[0] >= FightSpace.MIN_GAP - 1e-4f)
    }

    // ---------------------------------------------------------------- contact on the figures

    private fun punch(f: Fight, side: Int = 0, hand: Int = 1, zone: Zone = Zone.HEAD, upper: Boolean = false, t: Long = 0) =
        f.punch(side, hand, zone, upper, t)!!

    /** Left throws with hand 1 at progress [p] ([head] or body); right stands at [rightX]. */
    private fun space(p: Float, head: Boolean = true, rightX: Float = FightPose.APART / 2, setup: (FightPose.Input) -> Unit = {}): FightSpace {
        val sp = FightSpace()
        sp.inputs[0].punch[1] = p; sp.inputs[0].punchHead[1] = head
        sp.x[1] = rightX
        setup(sp.inputs[1])
        sp.build()
        return sp
    }

    @Test fun aFullPunchAtTheirDistanceLandsOnTheHeadOrBody() {
        val f = Fight()
        assertEquals(Touch.HEAD, space(1f).touch(punch(f)))
        assertEquals(Touch.BODY, space(1f, head = false).touch(punch(f, zone = Zone.BODY, t = 1000)))
        assertEquals(Touch.NONE, space(0.2f).touch(punch(f, t = 2000)), "a windup touches nothing")
    }

    @Test fun steppingBackGetsOutOfReach() {
        val f = Fight()
        assertEquals(Touch.NONE, space(1f, rightX = FightPose.APART / 2 + 0.15f).touch(punch(f)))
    }

    @Test fun aGuardBlocksADuckGoesUnder() {
        val f = Fight()
        assertEquals(Touch.GUARD, space(1f) { it.guard = true }.touch(punch(f)))
        assertEquals(Touch.OVER, space(1f) { it.crouch = 1f }.touch(punch(f, t = 1000)))
    }

    // ---------------------------------------------------------------- the engine judged on contact

    @Test fun landJudgesOnTouch() {
        val f = Fight()
        val p = punch(f)
        assertTrue(f.land(10) { Touch.NONE }.isEmpty())
        val r = f.land(120) { Touch.HEAD }.single()
        assertEquals(Outcome.HIT, r.outcome); assertEquals(Zone.HEAD, r.punch.zone)
        assertEquals(FightTuning.LIFE - FightTuning.HEAD_DAMAGE.toInt(), f.life[1])
        assertEquals(p.startMs, r.punch.startMs)

        // a head punch meeting the body counts as a body hit
        punch(f, hand = 0, t = 1000)
        assertEquals(Zone.BODY, f.land(1100) { Touch.BODY }.single().punch.zone)
        // the guard blocks, an uppercut goes through it
        punch(f, t = 2000)
        assertEquals(Outcome.BLOCKED, f.land(2100) { Touch.GUARD }.single().outcome)
        punch(f, hand = 0, upper = true, t = 3000)
        assertEquals(Outcome.HIT, f.land(3100) { Touch.GUARD }.single().outcome)
        // nothing touched: a miss at the end of the reach; over a ducked head: ducked
        punch(f, t = 4000)
        assertTrue(f.land(4000 + FightTuning.REACH_MS - 1) { Touch.NONE }.isEmpty())
        assertEquals(Outcome.DODGED, f.land(4000 + FightTuning.REACH_MS) { Touch.NONE }.single().outcome)
        punch(f, hand = 0, t = 5000)
        f.land(5100) { Touch.OVER }
        assertEquals(Outcome.DUCKED, f.land(5000 + FightTuning.REACH_MS) { Touch.NONE }.single().outcome)
    }

    @Test fun theDummyGuardsSomePunchesAndShowsIt() {
        val m = FightMatch()
        val left = listOf(GameSeats.Seen(1, 0))
        var now = 0L
        while (m.phase != FightMatch.Phase.FIGHT) { m.tick(now, left, Double.NaN, { Touch.NONE }, { false }); now += 100 }
        assertTrue(m.botSide[1])
        var guards = 0; var thrown = 0
        repeat(40) { k ->
            val at = now + k * 1000L
            m.tick(at, left, Double.NaN, { Touch.NONE }, { false })
            if (m.punch(0, k % 2, Zone.HEAD, false, at) != null) { thrown++; if (m.botGuard(1, at)) guards++ }
        }
        assertEquals(40, thrown)
        assertTrue(guards in 5..20, "guards: $guards of 40")
        assertFalse(m.botGuard(0, now), "a person never gets the dummy's guard")
    }

    @Test fun pastTheLineACountdownThenAHugePenaltyAndNoReward() {
        val m = FightMatch()
        val t0 = m.startBoth()
        val seen = listOf(GameSeats.Seen(1, 0), GameSeats.Seen(2, 1))
        var t = t0
        fun run(until: Long, over: (Int) -> Boolean) { while (t <= until) { m.tick(t, seen, 1.2, { Touch.NONE }, over); t += 16 } }
        m.fight.fireUntil[0] = t0 + 10_000 // left was on Fire
        run(t0 + FightTuning.OVER_LIMIT_MS - 20) { s -> s == 0 }
        assertEquals(FightTuning.LIFE, m.fight.life[0], "nothing during the countdown")
        assertTrue(m.overLine[0]); assertFalse(m.overLine[1])
        assertFalse(m.fight.onFire(0, t), "no Fire past the line")
        assertTrue(m.overLeftMs(0, t) in 0L..100L)
        assertEquals(null, m.punch(0, 0, Zone.HEAD, false, t), "a punch from past the line does not count")
        run(t0 + FightTuning.OVER_LIMIT_MS + 20) { s -> s == 0 }
        assertEquals(FightTuning.LIFE - FightTuning.OVER_PENALTY, m.fight.life[0])
        assertTrue(m.penaltyAt[0] > 0)
        // still over: it counts down again
        run(t0 + 2 * FightTuning.OVER_LIMIT_MS + 40) { s -> s == 0 }
        assertEquals(FightTuning.LIFE - 2 * FightTuning.OVER_PENALTY, m.fight.life[0])
        // back on the own side: the countdown stops and starts afresh next time
        run(t + 100) { false }
        assertFalse(m.overLine[0]); assertEquals(-1L, m.overLeftMs(0, t))
        assertTrue(m.punch(0, 0, Zone.HEAD, false, t) != null)
    }

    @Test fun theLinePenaltyCanKnockOut() {
        val m = FightMatch()
        val t0 = m.startBoth()
        val seen = listOf(GameSeats.Seen(1, 0), GameSeats.Seen(2, 1))
        var t = t0
        while (m.phase == FightMatch.Phase.FIGHT && t < t0 + 30_000) { m.tick(t, seen, 1.2, { Touch.NONE }, { s -> s == 1 }); t += 16 }
        assertEquals(FightMatch.Phase.ROUND_OVER, m.phase)
        assertEquals(0, m.roundWinner)
    }

    @Test fun aLostHandHoldsItsPlaceThenFades() {
        val sp = FightSpace()
        val p = person(-0.5f, 0.5f, 1f, 0f)
        sp.track(0, p, 0f, 0)
        val held = sp.inputs[0].track[FightPose.T_HAND1].copyOf()
        p.points[Staples.HAND1].miss(100, true)
        sp.track(0, p, 0f, 100); sp.track(0, p, 0f, 400)
        assertEquals(1f, sp.inputs[0].trackW[FightPose.T_HAND1], 1e-4f, "held")
        assertEquals(held.toList(), sp.inputs[0].track[FightPose.T_HAND1].toList())
        sp.track(0, p, 0f, 800)
        val w = sp.inputs[0].trackW[FightPose.T_HAND1]
        assertTrue(w < 1f && w > 0.2f, "fading: $w")
        sp.track(0, p, 0f, 1000); sp.track(0, p, 0f, 1200)
        assertTrue(sp.inputs[0].trackW[FightPose.T_HAND1] < 0.05f)
        assertEquals(1f, sp.inputs[0].trackW[FightPose.T_HAND0], 1e-4f, "the other hand is still tracked")
    }

    @Test fun theFeetStepTheyDoNotSlide() {
        val sp = FightSpace()
        var t = 0L
        sp.steps(0, t)
        val start = sp.inputs[0].track[FightPose.T_FOOT0][0] + sp.x[0]
        // the body glides right at 0.5 units/s: each foot stays put, then steps
        var steps = 0
        var prevLift = 0f
        var planted = start
        while (t < 1000) {
            t += 16; sp.x[0] += 0.5f * 0.016f
            sp.steps(0, t)
            val world = sp.inputs[0].track[FightPose.T_FOOT0][0] + sp.x[0]
            val lift = sp.inputs[0].track[FightPose.T_FOOT0][1]
            if (lift > 0f && prevLift == 0f) steps++
            if (lift == 0f && prevLift == 0f) assertEquals(planted, world, 1e-4f, "a planted foot does not slide")
            if (lift == 0f) planted = world
            prevLift = lift
            assertEquals(1f, sp.inputs[0].trackW[FightPose.T_FOOT0])
        }
        assertTrue(steps in 3..8, "front foot steps in 1 s: $steps")
        assertTrue(planted > start + 0.3f, "and it went along")
    }

    /** Left throws every [gapMs] with alternating hands; [lands] decides each one. Returns when right went down. */
    private fun koAfter(gapMs: Long, lands: (Int) -> Boolean): Long {
        val f = Fight()
        var t = 0L; var hand = 0; var n = 0
        while (!f.ko(1) && t < 300_000) {
            val ok = lands(n++)
            f.punch(0, hand, Zone.HEAD, false, t)?.let { f.land(t + 50) { if (ok) Touch.HEAD else Touch.NONE } }
            f.land(t + 500) { Touch.NONE }
            hand = 1 - hand; t += gapMs
        }
        return t
    }

    @Test fun aRoundLastsAtLeastThirtySeconds() {
        // the wall's pace (owner 2026-10-29): a punch every 0.55 s, half landing
        val wall = koAfter(550) { it % 2 == 0 }
        assertTrue(wall >= 30_000, "the wall's pace knocks out after ${wall / 1000.0} s")
        // the same hits with no miss in between (Fire whenever it comes)
        val clean = koAfter(1100) { true }
        assertTrue(clean >= 30_000, "a hit every 1.1 s knocks out after ${clean / 1000.0} s")
        // a frantic 1-2 every 0.55 s that all land is faster, but not a flash
        val frantic = koAfter(550) { true }
        assertTrue(frantic >= 15_000, "all-out after ${frantic / 1000.0} s")
    }

    // ---------------------------------------------------------------- posture from the body

    /** A person standing at room x [x], hands [reach] m from the shoulders towards ([dx], [dz]) at [handY] m. */
    private fun person(x: Float, reach: Float, dx: Float, dz: Float, t: Long = 0, handY: Float = 1.45f): BodyPerson {
        val p = BodyPerson(1, t)
        p.stature = 1.8f; p.x = x; p.z = 2f
        fun at(i: Int, px: Float, py: Float, pz: Float) = p.points[i].update(t, px, py, pz, 0.5f, 0.5f, 1f)
        at(Staples.PELVIS, x, 0.95f, 2f)
        at(Staples.HEAD, x, 1.65f, 2f)
        at(Staples.SHOULDER0, x, 1.45f, 2f); at(Staples.SHOULDER1, x, 1.45f, 2f)
        at(Staples.HAND0, x + dx * reach, handY, 2f + dz * reach)
        at(Staples.HAND1, x + dx * reach, handY, 2f + dz * reach)
        at(Staples.FOOT0, x + 0.1f, 0.05f, 2f); at(Staples.FOOT1, x - 0.1f, 0.05f, 2f)
        return p
    }

    @Test fun aPunchReachesOutWhicheverWayThePersonFaces() {
        val towardsOpponent = FightSpace(); towardsOpponent.track(0, person(-0.5f, 0.6f, 1f, 0f), 0f, 0)
        val towardsWall = FightSpace(); towardsWall.track(0, person(-0.5f, 0.6f, 0f, 1f), 0f, 0)
        val towardsCamera = FightSpace(); towardsCamera.track(0, person(-0.5f, 0.6f, 0f, -1f), 0f, 0)
        val h = FightPose.T_HAND1
        val want = (0.6f / 1.8f / FightSpace.ARM_REACH).coerceAtMost(FightSpace.REACH_GAIN_MAX) * FightSpace.FIG_ARM
        for (sp in listOf(towardsOpponent, towardsWall, towardsCamera)) {
            assertEquals(want, sp.inputs[0].track[h][0], 1e-3f)
            assertEquals(1f, sp.inputs[0].trackW[h], 1e-4f)
        }
        // and the figure's fist goes out that far (bones keep their length)
        towardsWall.build()
        val pose = towardsWall.poses[0]
        assertTrue(pose.hand[1][0] > pose.shoulder[0] + 0.25f, "fist out: ${pose.hand[1][0]}")
        assertEquals(FightPose.UPPER_ARM, hypot(pose.elbow[1][0] - pose.shoulder[0], pose.elbow[1][1] - pose.shoulder[1]), 1e-3f)
        assertEquals(FightPose.FOREARM, hypot(pose.hand[1][0] - pose.elbow[1][0], pose.hand[1][1] - pose.elbow[1][1]), 1e-3f)
    }

    @Test fun armsHeldWideStayBesideTheBody() {
        val h = FightPose.T_HAND0
        fun fwd(facingDeg: Float, dx: Float, dz: Float, side: Int = 0): Float {
            val sp = FightSpace()
            val p = person(if (side == 0) -0.5f else 0.5f, 0.6f, dx, dz)
            p.facing = Facing.RIGHT; p.facingDeg = facingDeg
            sp.track(side, p, 0f, 0)
            return sp.inputs[side].track[h][0]
        }
        val full = (0.6f / 1.8f / FightSpace.ARM_REACH).coerceAtMost(FightSpace.REACH_GAIN_MAX) * FightSpace.FIG_ARM
        // facing the opponent (+x): arms out to the sides (±z) are not a reach; a jab is
        assertEquals(0f, fwd(90f, 0f, 1f), 1e-3f)
        assertEquals(0f, fwd(90f, 0f, -1f), 1e-3f)
        assertEquals(full, fwd(90f, 1f, 0f), 1e-3f)
        // facing the wall (+z): wide arms point at and away from the opponent: one in front, one behind
        assertEquals(full, fwd(0f, 1f, 0f), 1e-3f)
        assertEquals(-full, fwd(0f, -1f, 0f), 1e-3f)
        // a punch at the wall while facing it reaches out
        assertEquals(full, fwd(0f, 0f, 1f), 1e-3f)
        // turned away from the opponent: only the part towards them counts
        assertEquals(0f, fwd(-90f, 0f, 1f).coerceAtLeast(0f), 1e-3f)
        assertEquals(-full, fwd(-90f, -1f, 0f), 1e-3f)
        // the right side mirrors: facing -x, arms wide stay beside
        assertEquals(0f, fwd(-90f, 0f, 1f, side = 1), 1e-3f)
        assertEquals(full, fwd(-90f, -1f, 0f, side = 1), 1e-3f)
    }

    /** Two people facing each other [apartM] apart; left's hand 1 [reachM] from its shoulders at shoulder height. */
    private fun duel(apartM: Float, reachM: Float, contactM: Float = 1f): FightSpace {
        val sp = FightSpace(); sp.contactM = contactM
        // a punch at the face: between the shoulders (1.45) and the head (1.65)
        sp.place(0, sp.track(0, person(-apartM / 2, reachM, 1f, 0f, handY = 1.56f), 0f, 0))
        val right = person(apartM / 2, 0.15f, -1f, 0f, handY = 1.0f) // hands down: no guard
        sp.place(1, sp.track(1, right, 0f, 0))
        sp.separate(); sp.build()
        return sp
    }

    @Test fun oneMetreApartAStraightArmReachesTheFace() {
        val f = Fight()
        // a straight arm (about 0.6 m from the shoulders for a 1.8 m person) touches; half of it does not
        assertEquals(Touch.HEAD, duel(1.0f, 0.62f).touch(punch(f)))
        assertEquals(Touch.NONE, duel(1.0f, 0.30f).touch(punch(f, t = 1000)))
        // a step back out of range: no touch
        assertEquals(Touch.NONE, duel(1.3f, 0.62f).touch(punch(f, t = 2000)))
        // a wider contact setting keeps the same feel further apart
        assertEquals(Touch.HEAD, duel(1.5f, 0.62f, contactM = 1.5f).touch(punch(f, t = 3000)))
    }

    @Test fun theRightSideMirrorsAndTheBodyLeadsThePlacement() {
        val sp = FightSpace()
        val px = sp.track(1, person(0.4f, 0.5f, -1f, 0f), 0f, 0)
        assertEquals(0.4f, px, 1e-4f)
        // right faces left: a hand towards -x is forward
        assertEquals(0.5f / 1.8f / FightSpace.ARM_REACH * FightSpace.FIG_ARM, sp.inputs[1].track[FightPose.T_HAND0][0], 1e-3f)
        // the head and pelvis heights in statures
        assertEquals(1.65f / 1.8f, sp.inputs[1].track[FightPose.T_HEAD][1], 1e-3f)
        assertEquals(0.95f / 1.8f, sp.inputs[1].track[FightPose.T_PELVIS][1], 1e-3f)
    }

    @Test fun aKickLiftsTheFrontFootAStandingFootStepsOnTheFloor() {
        val sp = FightSpace()
        val p = person(-0.5f, 0.2f, 1f, 0f)
        for (t in listOf(0L, 33L, 66L)) { sp.track(0, p, 0f, t); sp.steps(0, t) }
        sp.build()
        assertTrue(sp.poses[0].foot[0][1] < 0.01f, "standing: the foot is on the floor")
        assertEquals(0.1f / 1.8f, sp.footRaw[0][0], 0.02f) // the camera's foot 0, 10 cm from the pelvis
        // a kick: foot 1 up at 0.7 m, 0.7 m out towards the wall (any direction counts)
        var t = 100L
        repeat(6) {
            p.points[Staples.FOOT1].update(t, -0.5f, 0.7f, 2.7f, 0.5f, 0.5f, 1f)
            sp.track(0, p, 0f, t); sp.steps(0, t); t += 33
        }
        sp.build()
        val foot = sp.poses[0].foot[0]
        assertTrue(foot[1] > 0.25f, "the kick lifts the front foot: ${foot[1]}")
        assertTrue(foot[0] > sp.poses[0].hip[0] + 0.15f, "and points it at the opponent: ${foot[0]}")
        assertTrue(hypot(foot[0] - sp.poses[0].hip[0], foot[1] - sp.poses[0].hip[1]) <= FightPose.THIGH + FightPose.SHIN + 1e-3f, "the leg keeps its length")
        assertTrue(sp.footRaw[0][3] > 0.6f, "lift recorded: ${sp.footRaw[0][3]}")
    }

    @Test fun aDuckedHeadStaysOnTheNeck() {
        val sp = FightSpace()
        val p = person(-0.5f, 0.2f, 1f, 0f)
        fun at(i: Int, px: Float, py: Float, pz: Float) = p.points[i].update(0, px, py, pz, 0.5f, 0.5f, 1f)
        // ducked forward: the head point level with the shoulders and in front of them, even a bit lower
        at(Staples.PELVIS, -0.5f, 0.75f, 2f)
        at(Staples.SHOULDER0, -0.35f, 1.10f, 2f); at(Staples.SHOULDER1, -0.35f, 1.10f, 2f)
        at(Staples.HEAD, -0.15f, 1.02f, 2f)
        sp.track(0, p, 0f, 0); sp.build()
        val q = sp.poses[0]
        val torso = Math.atan2((q.neck[1] - q.pelvis[1]).toDouble(), (q.neck[0] - q.pelvis[0]).toDouble())
        val neckHead = Math.atan2((q.head[1] - q.neck[1]).toDouble(), (q.head[0] - q.neck[0]).toDouble())
        assertTrue(abs(neckHead - torso) <= FightPose.MAX_HEAD_TILT + 1e-3, "head in line with the torso: ${neckHead - torso}")
        assertTrue(abs(torso - Math.PI / 2) <= FightPose.MAX_LEAN + 1e-3, "torso lean ${Math.PI / 2 - torso}")
        assertTrue(q.head[1] > q.neck[1], "the head is above the neck")
        assertEquals(FightPose.HEAD_R + 0.01f, hypot(q.head[0] - q.neck[0], q.head[1] - q.neck[1]), 1e-3f)
    }

    @Test fun aCrouchIsTheRealCrouch() {
        val sp = FightSpace()
        val p = person(-0.5f, 0.2f, 1f, 0f)
        sp.track(0, p, 0f, 0); sp.build()
        val standing = sp.poses[0].head[1]
        // two frames: a crouch in one frame is held back by the point gate until the next confirms it
        for (t in longArrayOf(33, 66)) {
            fun at(i: Int, px: Float, py: Float, pz: Float) = p.points[i].update(t, px, py, pz, 0.5f, 0.5f, 1f)
            at(Staples.HEAD, -0.5f, 1.15f, 2f); at(Staples.PELVIS, -0.5f, 0.6f, 2f)
            at(Staples.SHOULDER0, -0.5f, 0.98f, 2f); at(Staples.SHOULDER1, -0.5f, 0.98f, 2f)
        }
        sp.track(0, p, 0f, 66); sp.build()
        assertTrue(sp.poses[0].head[1] < standing - 0.15f, "head ${sp.poses[0].head[1]} vs $standing")
        assertTrue(abs(sp.poses[0].foot[0][1]) < 0.06f, "feet stay down")
    }
}
