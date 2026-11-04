package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyEvent.Kind
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FightMovesTest {
    /** A standing person [stature] tall (crown) at floor x, shoulders and head where a body has them. */
    private fun person(stature: Float, x: Float = 0f, id: Int = 1, t: Long = 0): BodyPerson {
        val p = BodyPerson(id, t)
        p.stature = stature
        p.x = x; p.z = 2f
        val headY = stature - BodyPerson.CROWN_ABOVE_HEAD
        p.points[Staples.HEAD].update(t, x, headY, 2f, 0.5f, 0.2f, 1f)
        p.points[Staples.SHOULDER0].update(t, x - 0.18f * stature, 0.82f * stature, 2f, 0.4f, 0.3f, 1f)
        p.points[Staples.SHOULDER1].update(t, x + 0.18f * stature, 0.82f * stature, 2f, 0.6f, 0.3f, 1f)
        p.points[Staples.PELVIS].update(t, x, 0.52f * stature, 2f, 0.5f, 0.5f, 1f)
        return p
    }

    private fun flick(p: BodyPerson, point: Int, y: Float, t: Long = 100, vec: FloatArray = floatArrayOf(0f, 0f, 1f)) =
        BodyEvent(Kind.FLICK, p.id, t, 0.9f, point, floatArrayOf(p.x, y, 2.4f), vec, 4f, 0f, high = false)

    @Test fun highIsHighForYouKidAndAdult() {
        val kid = person(1.15f)     // shoulders 0.94
        val adult = person(1.80f)   // shoulders 1.48
        val m = FightMoves()
        // A kid's fist at 1.00 m is above the kid's shoulders: a head punch, though it is at an adult's belly.
        assertEquals(Fight.Zone.HEAD, m.update(kid, listOf(flick(kid, Staples.HAND1, 1.00f)), 100).single().zone)
        // An adult's fist at 1.20 m is below the adult's shoulders: a body punch, though it is above a kid's head.
        assertEquals(Fight.Zone.BODY, FightMoves().update(adult, listOf(flick(adult, Staples.HAND1, 1.20f)), 100).single().zone)
        assertEquals(Fight.Zone.HEAD, FightMoves().update(adult, listOf(flick(adult, Staples.HAND1, 1.50f)), 100).single().zone)
        assertEquals(Fight.Zone.BODY, FightMoves().update(kid, listOf(flick(kid, Staples.HAND1, 0.70f)), 100).single().zone)
    }

    @Test fun withoutShouldersTheStatureDecides() {
        val p = BodyPerson(1, 0)
        p.stature = 1.80f
        p.points[Staples.HEAD].update(0, 0f, 1.72f, 2f, 0.5f, 0.2f, 1f)
        val m = FightMoves()
        assertEquals(Fight.Zone.HEAD, m.update(p, listOf(flick(p, Staples.HAND0, 1.45f)), 100).single().zone) // line 1.476 - 0.05
        assertEquals(Fight.Zone.BODY, m.update(p, listOf(flick(p, Staples.HAND0, 1.30f, t = 500)), 500).single().zone)
    }

    @Test fun handsAreTheOwnLeftAndRight() {
        val p = person(1.8f)
        p.leftHand = Staples.HAND1
        val m = FightMoves()
        assertEquals(0, m.update(p, listOf(flick(p, Staples.HAND1, 1.5f)), 100).single().hand)
        assertEquals(1, m.update(p, listOf(flick(p, Staples.HAND0, 1.5f, t = 600)), 600).single().hand)
    }

    @Test fun uppercutRisesToTheHead() {
        val p = person(1.8f)
        val up = floatArrayOf(0f, 0.8f, 0.6f)
        val r = FightMoves().update(p, listOf(flick(p, Staples.HAND0, 1.68f, vec = up)), 100).single()
        assertTrue(r.uppercut); assertEquals(Fight.Zone.HEAD, r.zone)
        // Rising but ending at the chest: a plain body punch.
        assertFalse(FightMoves().update(p, listOf(flick(p, Staples.HAND0, 1.20f, vec = up)), 100).single().uppercut)
        // Straight punch at head height: no uppercut.
        assertFalse(FightMoves().update(p, listOf(flick(p, Staples.HAND0, 1.68f)), 100).single().uppercut)
    }

    @Test fun otherPeoplesEventsAndFeetAreIgnored() {
        val p = person(1.8f)
        val m = FightMoves()
        val other = BodyEvent(Kind.FLICK, 9, 100, 1f, Staples.HAND0, floatArrayOf(0f, 1.5f, 2f), floatArrayOf(0f, 0f, 1f), 4f)
        val kick = BodyEvent(Kind.KICK, 1, 100, 1f, Staples.FOOT0, floatArrayOf(0f, 0.4f, 2f), floatArrayOf(0f, 0f, 1f), 5f)
        assertTrue(m.update(p, listOf(other, kick), 100).isEmpty())
    }

    @Test fun aHandAtTheFaceIsAGuardThatHoldsBriefly() {
        val p = person(1.8f)
        val m = FightMoves()
        m.update(p, emptyList(), 0)
        assertFalse(m.guard)
        p.points[Staples.HAND0].update(33, 0.08f, 1.62f, 1.9f, 0.5f, 0.25f, 1f)
        m.update(p, emptyList(), 33)
        assertTrue(m.guard)
        assertTrue(m.defense.guard)
        // The fist hides: the guard holds for a moment, then drops.
        p.points[Staples.HAND0].miss(66, false)
        m.update(p, emptyList(), 66 + MoveTuning.guardHoldMs - 33)
        assertTrue(m.guard)
        m.update(p, emptyList(), 33 + MoveTuning.guardHoldMs + 1)
        assertFalse(m.guard)
    }

    @Test fun aHandAtTheChestIsNoGuard() {
        val p = person(1.8f)
        p.points[Staples.HAND0].update(33, 0.1f, 1.30f, 1.9f, 0.5f, 0.4f, 1f)
        val m = FightMoves()
        m.update(p, emptyList(), 33)
        assertFalse(m.guard)
        assertTrue(abs(m.handLift[0] - (1.30f - 0.82f * 1.8f)) < 1e-4f)
    }

    @Test fun crouchIsADuck() {
        val p = person(1.8f)
        val m = FightMoves()
        m.update(p, emptyList(), 0)
        assertFalse(m.ducking); assertEquals(0f, m.crouch, 1e-3f)
        p.crouching = true
        // a real duck takes a few frames; one 45 cm drop in a frame is held back by the gate until confirmed
        p.points[Staples.HEAD].update(33, 0f, 1.72f - 0.45f, 2f, 0.5f, 0.3f, 1f)
        p.points[Staples.HEAD].update(66, 0f, 1.72f - 0.45f, 2f, 0.5f, 0.3f, 1f)
        m.update(p, emptyList(), 66)
        assertTrue(m.ducking); assertTrue(m.defense.ducking)
        assertEquals(1f, m.crouch, 1e-3f)
    }

    private fun step(p: BodyPerson, dx: Float, dz: Float, t: Long): BodyEvent {
        val d = hypot(dx, dz)
        return BodyEvent(Kind.STEP, p.id, t, 1f, Staples.PELVIS, floatArrayOf(p.x, 1f, p.z), floatArrayOf(dx / d, 0f, dz / d), 1f, 0.2f)
    }

    @Test fun stepAwayFromTheOpponentDodgesForAMoment() {
        val p = person(1.8f, x = -0.6f) // the opponent stands at +0.6
        val m = FightMoves()
        m.update(p, listOf(step(p, -1f, 0f, 100)), 100, oppX = 0.6f, oppZ = 2f)
        assertTrue(m.steppingBack)
        m.update(p, emptyList(), 100 + MoveTuning.stepBackMs, 0.6f, 2f)
        assertTrue(m.steppingBack)
        m.update(p, emptyList(), 101 + MoveTuning.stepBackMs, 0.6f, 2f)
        assertFalse(m.steppingBack)
        // A step towards the opponent is no dodge.
        val n = FightMoves()
        n.update(p, listOf(step(p, 1f, 0f, 100)), 100, 0.6f, 2f)
        assertFalse(n.steppingBack)
    }

    @Test fun againstTheDummyAwayFromTheWallOrOutwards() {
        val p = person(1.8f, x = -0.5f)
        val m = FightMoves()
        m.update(p, listOf(step(p, 0f, -1f, 100)), 100)
        assertTrue(m.steppingBack)
        val n = FightMoves()
        n.update(p, listOf(step(p, -1f, 0f, 100)), 100)
        assertTrue(n.steppingBack)
        val o = FightMoves()
        o.update(p, listOf(step(p, 0f, 1f, 100)), 100)
        assertFalse(o.steppingBack)
    }

    // ---------------------------------------------------------------- pose

    private fun len(a: FloatArray, b: FloatArray) = hypot(a[0] - b[0], a[1] - b[1])

    @Test fun poseKeepsItsBonesAndFacesTheOpponent() {
        val inp = FightPose.Input()
        val p = FightPose().build(inp)
        for (k in 0..1) {
            assertEquals(FightPose.UPPER_ARM, len(p.shoulder, p.elbow[k]), 1e-3f)
            assertEquals(FightPose.FOREARM, len(p.elbow[k], p.hand[k]), 1e-3f)
            assertEquals(FightPose.THIGH, len(p.hip, p.knee[k]), 1e-3f)
            assertEquals(FightPose.SHIN, len(p.knee[k], p.foot[k]), 1e-3f)
            assertTrue(p.hand[k][0] > p.neck[0], "fists in front")
            assertTrue(p.knee[k][0] > minOf(p.hip[0], p.foot[k][0]) - 1e-3f, "knees bend forward")
            assertTrue(p.elbow[k][1] < p.hand[k][1] + 0.05f, "elbows hang")
        }
        assertTrue(p.head[1] in 0.85f..1.0f)
    }

    @Test fun aPunchReachesOutAtImpactAndComesBack() {
        val inp = FightPose.Input()
        val rest = FightPose().build(inp).hand[1][0]
        inp.punch[1] = 1f
        val out = FightPose().build(inp)
        assertTrue(out.hand[1][0] > rest + 0.12f)
        inp.punch[1] = 0.2f
        assertTrue(FightPose().build(inp).hand[1][0] < rest)   // windup pulls back
        assertEquals(0f, FightPose.progress(0, 135, 400))
        assertEquals(0.5f, FightPose.progress(0, 100, 50), 1e-4f)
        assertEquals(1.5f, FightPose.progress(0, 100, 180), 1e-4f)
    }

    @Test fun atTheirDistanceAPunchMeetsTheOpponent() {
        val opp = FightPose().build(FightPose.Input().apply { facing = -1 })
        val oppHeadX = FightPose.APART + opp.head[0]; val oppHeadY = opp.head[1]
        val oppChestX = FightPose.APART + opp.neck[0] + (opp.pelvis[0] - opp.neck[0]) * 0.3f
        val head = FightPose().build(FightPose.Input().apply { punch[1] = 1f; punchHead[1] = true }).hand[1].copyOf()
        assertTrue(head[0] >= oppHeadX - FightPose.HEAD_R - 0.02f && head[0] <= oppHeadX + FightPose.HEAD_R, "head punch ends at ${head[0]}, face at ${oppHeadX - FightPose.HEAD_R}")
        assertTrue(abs(head[1] - oppHeadY) < 0.12f, "head punch at the height of the head")
        val body = FightPose().build(FightPose.Input().apply { punch[1] = 1f; punchHead[1] = false }).hand[1].copyOf()
        assertTrue(body[0] >= oppChestX - 0.06f, "body punch ends at ${body[0]}, chest at $oppChestX")
        assertTrue(body[1] < head[1] - 0.05f, "body punch lower than a head punch")
        // At rest they keep a gap: the fists do not touch.
        val rest = FightPose().build(FightPose.Input()).hand.maxOf { it[0] }
        assertTrue(rest < FightPose.APART - opp.hand.maxOf { -it[0] } - 0.1f)
    }

    @Test fun theWinnerCheersWithBothFistsUp() {
        val p = FightPose().build(FightPose.Input().apply { cheer = 1f })
        for (k in 0..1) assertTrue(p.hand[k][1] > p.head[1] + FightPose.HEAD_R, "fist $k over the head")
        assertEquals(FightPose.UPPER_ARM, len(p.shoulder, p.elbow[0]), 1e-3f)
    }

    @Test fun mirroredForTheRightSideCrouchLowersKoLiesDown() {
        val inp = FightPose.Input().apply { facing = -1 }
        val p = FightPose().build(inp)
        assertTrue(p.hand[1][0] < p.neck[0])
        val standing = p.head[1]
        inp.crouch = 1f
        assertTrue(FightPose().build(inp).head[1] < standing - 0.15f)
        inp.crouch = 0f; inp.ko = 1f
        val ko = FightPose().build(inp)
        assertTrue(ko.head[1] < 0.25f)
        assertTrue(ko.head[0] > 0.5f, "falls away from the opponent")
    }
}
