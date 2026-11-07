package io.github.bogdanr.polyorama.core.kinect

import io.github.bogdanr.polyorama.core.kinect.BodyEvent.Kind
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Events on synthetic bodies (the owner's ceiling mount: 2.3 m, looking at the wall). The real
 * clips (plan 0.4) replace these numbers for the 4.2 acceptance figures; these pin the logic.
 */
class BodyTrackerTest {
    private val room = RoomFrame.resolve(null, 2.3f, wallAhead = true)

    /** A person in room metres; every field can be moved between frames. */
    private class Body {
        var x = 0f; var z = 2.5f
        var head = floatArrayOf(0f, 1.75f, 2.5f)
        var pelvis = floatArrayOf(0f, 1.0f, 2.5f)
        var hands = arrayOf(floatArrayOf(-0.25f, 1.0f, 2.5f), floatArrayOf(0.25f, 1.0f, 2.5f))
        var feet = arrayOf(floatArrayOf(-0.12f, 0.02f, 2.5f), floatArrayOf(0.12f, 0.02f, 2.5f))
        var shoulders = arrayOf(floatArrayOf(-0.18f, 1.45f, 2.5f), floatArrayOf(0.18f, 1.45f, 2.5f))
        var knees = arrayOf(floatArrayOf(-0.1f, 0.5f, 2.5f), floatArrayOf(0.1f, 0.5f, 2.5f))
        var handSeen = booleanArrayOf(true, true)
        var height = 1.75f
        fun moveAll(dx: Float, dy: Float = 0f, dz: Float = 0f, feetToo: Boolean = true) {
            x += dx; z += dz
            for (p in listOf(head, pelvis) + hands.toList() + shoulders.toList() + (if (feetToo) feet.toList() + knees.toList() else emptyList())) { p[0] += dx; p[1] += dy; p[2] += dz }
        }
    }

    private var t = 10_000L
    private val rnd = Random(3)
    private var noiseM = 0f

    private fun n() = if (noiseM == 0f) 0f else (rnd.nextFloat() - 0.5f) * 2 * noiseM

    private fun frame(vararg bodies: Body, id0: Int = 1): BodyFrame {
        t += 33
        val people = bodies.mapIndexed { k, b ->
            val cam = FloatArray(3)
            fun xp(p: FloatArray, ok: Boolean = true): BodyFrame.XPoint {
                room.toCamera(p[0] + n(), p[1] + n(), p[2] + n(), cam)
                return BodyFrame.XPoint(cam[0], cam[1], cam[2], 0.5f, 0.5f, if (ok) 1f else 0f)
            }
            val pts = listOf(xp(b.head), xp(b.hands[0], b.handSeen[0]), xp(b.hands[1], b.handSeen[1]), xp(b.pelvis), xp(b.feet[0]), xp(b.feet[1]),
                xp(b.shoulders[0]), xp(b.shoulders[1]), xp(b.knees[0]), xp(b.knees[1]))
            val camFloor = room.toCamera(b.x, 0f, b.z)
            val zero = BodyFrame.Point(0f, 0f, 0f, 0f, 0f)
            val person = BodyFrame.Person(id0 + k, 1, BodyFrame.F_HEAD or BodyFrame.F_CHILD_KNOWN, camFloor[0], camFloor[2], b.z, 0f, 0f, 0.5f, 0.5f,
                b.height, 0f, zero, listOf(zero, zero), 0, 0, 10, 10)
            // shoulder axis along room x: camera yaw 0 (room axis = sx * camera x)
            person.staples = Staples(0x3f, 0f, 0.9f, pts, IntArray(0), IntArray(0), IntArray(0))
            person
        }
        return BodyFrame(1, t, -30f, 2.3f, false, true, 1f, people, 80, 60, null,
            BodyFrame.Ext(0f, 1f, 1f, 0f, 0))
    }

    private fun BodyTracker.run(b: Body, frames: Int, step: (Int) -> Unit = {}): List<BodyEvent> {
        val out = ArrayList<BodyEvent>()
        repeat(frames) { step(it); out.addAll(update(frame(b))) }
        return out
    }

    private fun List<BodyEvent>.of(k: Kind) = filter { it.kind == k }

    private fun settled(): Pair<BodyTracker, Body> {
        val tr = BodyTracker(room)
        val b = Body()
        tr.run(b, 20)
        return tr to b
    }

    @Test fun joinStatureFacingAndLeave() {
        val tr = BodyTracker(room)
        val b = Body()
        b.hands[0][2] = 2.8f; b.hands[1][2] = 2.8f // arms forward, towards the wall
        val ev = tr.run(b, 15)
        assertEquals(1, ev.of(Kind.JOINED).size)
        val p = assertNotNull(tr.person(1))
        assertEquals(1.75f + BodyPerson.CROWN_ABOVE_HEAD, p.stature, 0.01f) // crown = head point + 8 cm
        assertEquals(false, p.kid)
        assertEquals(Facing.WALL, p.facing)
        assertEquals(true, p.feetDown)
        assertEquals(0f, p.x, 1e-4f); assertEquals(2.5f, p.z, 1e-4f)
        // own left hand = room -x when facing the wall
        assertTrue(p.points[p.leftHand].pos[0] < 0f)
        var left = emptyList<BodyEvent>()
        repeat((EventTuning.leaveMs / 33 + 3).toInt()) { left = left + tr.update(frame()) }
        assertEquals(1, left.of(Kind.LEFT).size)
    }

    @Test fun liftedLegReadAsAHandIsNoFlick() {
        val (tr, b) = settled()
        // the Kinect's hand slot lands on the lifted knee (p1 2026-10-19: "hand fast" for a leg)
        val ev = tr.run(b, 8) {
            b.knees[1][1] += 0.08f; b.knees[1][2] -= 0.06f
            b.hands[1] = b.knees[1].copyOf()
        }
        assertTrue(ev.of(Kind.FLICK).isEmpty(), "a lifted leg gave flicks: ${ev.of(Kind.FLICK)}")
    }

    @Test fun shouldersAndKneesAreTracked() {
        val (tr, _) = settled()
        val p = assertNotNull(tr.person(1))
        for (k in intArrayOf(Staples.SHOULDER0, Staples.SHOULDER1, Staples.KNEE0, Staples.KNEE1))
            assertTrue(p.points[k].seen, "point $k not seen")
        assertEquals(1.45f, p.points[Staples.SHOULDER0].pos[1], 0.02f)
        assertEquals(0.5f, p.points[Staples.KNEE1].pos[1], 0.02f)
    }

    @Test fun stillNoisyPersonFiresNothing() {
        noiseM = 0.012f
        val tr = BodyTracker(room)
        val b = Body()
        val ev = tr.run(b, 30 * 60) // one minute
        val bad = ev.filter { it.kind != Kind.JOINED }
        assertTrue(bad.isEmpty(), "false events in a still minute: $bad")
    }

    @Test fun punchIsAFlickWithDirectionAndHeight() {
        val (tr, b) = settled()
        b.hands[1][1] = 1.5f // fist at head height (> 0.75 x 1.75)
        tr.run(b, 5)
        val ev = tr.run(b, 6) { b.hands[1][2] += 0.1f } // 3 m/s towards the wall
        val f = ev.of(Kind.FLICK)
        assertEquals(1, f.size, "one flick per punch: $ev")
        assertTrue(f[0].high)
        assertTrue(assertNotNull(f[0].vec)[2] > 0.9f, "towards the wall")
        assertEquals(Staples.HAND1, f[0].point)
    }

    @Test fun snapshotCopiesAndPredicts() {
        val (tr, b) = settled()
        // the right hand moves at 1 m/s along the wall
        tr.run(b, 15) { b.hands[1][0] += 0.033f }
        val snap = BodySnap()
        val p = assertNotNull(tr.person(1))
        val hand = p.hand(1)
        snap.fill(tr, tr.lastMs, -30f, tr.lastMs + 60)
        assertEquals(1, snap.n)
        val s = snap.people[0]
        assertEquals(1, s.id)
        assertTrue(s.seen(Staples.HAND1))
        val o = Staples.HAND1 * 3
        assertEquals(hand.pos[0], s.raw[o], 1e-6f)
        // 60 ms ahead at ~1 m/s: about 6 cm further along +x than the smoothed point
        val lead = s.pred[o] - s.smooth[o]
        assertTrue(lead in 0.03f..0.09f, "lead $lead m")
        // the copy doesn't follow later frames
        val before = s.raw[o]
        tr.run(b, 3) { b.hands[1][0] += 0.033f }
        assertEquals(before, s.raw[o])
    }

    @Test fun fistAndElbowOfOnePunchAreOneFlickFacingTheWall() {
        // p1 2026-10-19: both hand slots sat on the punching arm, fist + elbow 25 cm apart
        val (tr, b) = settled()
        b.hands[1][0] = 0.3f; b.hands[1][1] = 1.5f; b.hands[1][2] = 2.6f // fist
        b.hands[0][0] = 0.3f; b.hands[0][1] = 1.4f; b.hands[0][2] = 2.37f // elbow, 25 cm behind
        tr.run(b, 15)
        val ev = tr.run(b, 6) { b.hands[1][2] += 0.1f; b.hands[0][2] += 0.1f }
        assertEquals(1, ev.of(Kind.FLICK).size, "one flick per punch: $ev")
    }

    @Test fun fistAndElbowOfOnePunchAreOneFlickFacingTheOtherPlayer() {
        // facing the opponent: the punch goes sideways along the wall
        val (tr, b) = settled()
        b.hands[1][0] = 0.3f; b.hands[1][1] = 1.5f; b.hands[1][2] = 2.5f
        b.hands[0][0] = 0.06f; b.hands[0][1] = 1.4f; b.hands[0][2] = 2.5f
        tr.run(b, 15)
        val ev = tr.run(b, 6) { b.hands[1][0] += 0.1f; b.hands[0][0] += 0.1f }
        assertEquals(1, ev.of(Kind.FLICK).size, "one flick per punch: $ev")
    }

    @Test fun oneTwoIsTwoFlicks() {
        val (tr, b) = settled()
        b.hands[0][0] = -0.2f; b.hands[0][1] = 1.5f
        b.hands[1][0] = 0.2f; b.hands[1][1] = 1.5f
        tr.run(b, 5)
        val ev = tr.run(b, 10) {
            if (it < 6) b.hands[0][2] += 0.1f
            if (it >= 4) b.hands[1][2] += 0.1f
        }
        val f = ev.of(Kind.FLICK)
        assertEquals(listOf(Staples.HAND0, Staples.HAND1), f.map { it.point }, "jab then cross: $ev")
    }

    @Test fun lowPunchIsNotHigh() {
        val (tr, b) = settled()
        val ev = tr.run(b, 6) { b.hands[0][2] += 0.1f }
        val f = ev.of(Kind.FLICK).single()
        assertTrue(!f.high)
    }

    @Test fun fistAppearingFarOutIsAFlick() {
        val (tr, b) = settled()
        b.handSeen[0] = false
        tr.run(b, 5)
        b.handSeen[0] = true
        b.hands[0][0] = -0.1f; b.hands[0][1] = 1.3f; b.hands[0][2] = 3.1f // 0.6 m in front of the pelvis, body height
        val ev = tr.update(frame(b)).toList()
        val f = ev.of(Kind.FLICK).single()
        assertTrue(f.appeared)
    }

    @Test fun relaxedHandByTheHipAppearingIsNoFlick() {
        val (tr, b) = settled()
        b.handSeen[0] = false
        tr.run(b, 5)
        b.handSeen[0] = true
        b.hands[0][0] = -0.5f; b.hands[0][1] = 1.02f; b.hands[0][2] = 2.7f // beside the hip, out of reach test's way
        val ev = tr.update(frame(b)).toList()
        assertTrue(ev.of(Kind.FLICK).isEmpty(), "$ev")
    }

    @Test fun handFlickeringInAndOutIsNoFlick() {
        // p1 2026-10-19: a hand resting out to the side flickered in and out of the Kinect's view and
        // fired "flick 0.0 m/s" again and again. It comes back where it was, so it is no punch.
        val (tr, b) = settled()
        b.hands[0][0] = -0.7f; b.hands[0][1] = 1.4f
        val ev = ArrayList<BodyEvent>()
        repeat(30) { i ->
            b.handSeen[0] = i % 2 == 0            // seen one frame, gone the next, same place
            ev.addAll(tr.update(frame(b)))
        }
        assertTrue(ev.of(Kind.FLICK).isEmpty(), "$ev")
    }

    @Test fun punchAfterTheHandWasHiddenIsOneFlick() {
        // The arm is only reported once it is stretched out, so a punch is "the hand appears far out".
        // That still works when the hand really was out of view for a few frames and lands elsewhere.
        val (tr, b) = settled()
        b.handSeen[0] = false
        tr.run(b, 5)
        b.handSeen[0] = true
        b.hands[0][0] = -0.1f; b.hands[0][1] = 1.3f; b.hands[0][2] = 3.1f
        val ev = tr.run(b, 20) { if (it < 3) b.hands[0][2] += 0.05f }
        val f = ev.of(Kind.FLICK)
        assertEquals(1, f.size, "$ev")
        assertTrue(f[0].appeared)
    }

    @Test fun throwKeepsTheReleaseDirection() {
        val (tr, b) = settled()
        b.hands[1][1] = 1.6f
        tr.run(b, 5)
        // overarm throw: forward 4 m/s, up 2 m/s, then the arm stops
        val ev = tr.run(b, 10) { i -> if (i < 5) { b.hands[1][2] += 0.132f; b.hands[1][1] += 0.066f } }
        val th = ev.of(Kind.THROW).single()
        val v = assertNotNull(th.vec)
        val len = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        val truth = floatArrayOf(0f, 2f, 4f).let { a -> val l = sqrt(20f); floatArrayOf(a[0] / l, a[1] / l, a[2] / l) }
        val ang = Math.toDegrees(acos(((v[0] * truth[0] + v[1] * truth[1] + v[2] * truth[2]) / len).toDouble()))
        assertTrue(ang < 15, "throw direction off by $ang deg")
        assertEquals(sqrt(20f), th.speed, 0.4f)
    }

    @Test fun jumpHeightAndAirTime() {
        noiseM = 0.008f
        val (tr, b) = settled()
        val g = 9.81f
        val h = 0.30f
        val v0 = sqrt(2 * g * h)
        val air = 2 * v0 / g
        val baseP = b.pelvis[1]; val baseH = b.head[1]; val baseF = b.feet.map { it[1] }
        var tt = 0f
        val ev = ArrayList<BodyEvent>()
        var inAir = true
        while (tt < air + 0.4f) {
            tt += 0.033f
            val y = if (tt < air) v0 * tt - g * tt * tt / 2 else 0f
            inAir = tt < air
            b.pelvis[1] = baseP + y; b.head[1] = baseH + y
            b.feet[0][1] = baseF[0] + y; b.feet[1][1] = baseF[1] + y
            ev.addAll(tr.update(frame(b)))
        }
        assertTrue(!inAir)
        assertEquals(1, ev.of(Kind.TAKEOFF).size, "$ev")
        val j = ev.of(Kind.JUMP).single()
        assertEquals(h, j.value, 0.03f, "jump height")
        assertEquals(air * 1000, j.durationMs.toFloat(), 100f, "time in the air")
        assertTrue(ev.of(Kind.CROUCH).isEmpty())
    }

    @Test fun crouchAndBack() {
        val (tr, b) = settled()
        val down = tr.run(b, 10) { b.head[1] = maxOf(1.2f, b.head[1] - 0.06f); b.pelvis[1] = maxOf(0.6f, b.pelvis[1] - 0.04f) }
        val c = down.of(Kind.CROUCH).single()
        assertTrue(c.value > 0.22f)
        assertTrue(tr.person(1)!!.crouching)
        val up = tr.run(b, 12) { b.head[1] = minOf(1.75f, b.head[1] + 0.06f); b.pelvis[1] = minOf(1.0f, b.pelvis[1] + 0.04f) }
        assertEquals(1, up.of(Kind.CROUCH_END).size)
        assertTrue(up.of(Kind.JUMP).isEmpty() && up.of(Kind.TAKEOFF).isEmpty(), "standing up is no jump: $up")
    }

    @Test fun stepBackIsAStepAwayFromTheWall() {
        val (tr, b) = settled()
        val ev = tr.run(b, 10) { i -> if (i < 8) b.moveAll(0f, dz = -0.04f) } // 1.2 m/s back, 0.32 m
        val s = ev.of(Kind.STEP).single()
        assertTrue(assertNotNull(s.vec)[2] < -0.9f, "away from the wall")
        assertTrue(ev.of(Kind.FLICK).isEmpty() && ev.of(Kind.KICK).isEmpty(), "moving the whole body is no flick/kick: $ev")
    }

    @Test fun handsUpAndClap() {
        val (tr, b) = settled()
        val up = tr.run(b, 10) { b.hands[0][1] = 1.95f; b.hands[1][1] = 1.95f }
        assertEquals(1, up.of(Kind.HANDS_UP).size)
        tr.run(b, 5) { b.hands[0][1] = 1.3f; b.hands[1][1] = 1.3f; b.hands[0][0] = -0.3f; b.hands[1][0] = 0.3f }
        val clap = tr.run(b, 5) { b.hands[0][0] = minOf(-0.04f, b.hands[0][0] + 0.13f); b.hands[1][0] = maxOf(0.04f, b.hands[1][0] - 0.13f) }
        assertEquals(1, clap.of(Kind.CLAP).size, "$clap")
    }

    @Test fun kickNeedsALiftedFastFoot() {
        val (tr, b) = settled()
        val ev = tr.run(b, 6) { i -> if (i < 4) { b.feet[1][2] += 0.18f; b.feet[1][1] += 0.06f } } // ~5.7 m/s
        val k = ev.of(Kind.KICK).single()
        assertEquals(Staples.FOOT1, k.point)
        assertTrue(abs(assertNotNull(k.vec)[2]) > 0.7f)
    }

    /** p1 2026-10-19 (owner: "flick at pretty much every movement"): moving a hand at 2 m/s is no flick. */
    @Test fun casualHandMoveIsNoFlick() {
        val (tr, b) = settled()
        b.hands[1][1] = 1.4f
        tr.run(b, 5)
        val ev = tr.run(b, 10) { i -> if (i < 6) b.hands[1][2] += 0.066f } // 2 m/s
        assertTrue(ev.of(Kind.FLICK).isEmpty(), "$ev")
    }

    /** p1 2026-10-19: a walking foot swings at 2-4 m/s: no kick. */
    @Test fun walkingFootSwingIsNoKick() {
        val (tr, b) = settled()
        val ev = tr.run(b, 8) { i -> if (i < 4) { b.feet[1][2] += 0.1f; b.feet[1][1] += 0.04f } } // ~3.2 m/s
        assertTrue(ev.of(Kind.KICK).isEmpty(), "$ev")
    }

    /**
     * p1 2026-10-19 (owner: a ring 0.4 m above the hand): the Kinect's two hand slots swap when an
     * arm crosses the body, so each track jumps ~0.5 m in one frame and the prediction flies off.
     * The slots must stay on the same physical hand.
     */
    @Test fun handSlotsSwapDoesNotThrowThePrediction() {
        val (tr, b) = settled()
        // the Kinect now reports the two hands in the opposite slots for a few frames
        val ev = tr.run(b, 6) { b.hands = arrayOf(floatArrayOf(0.25f, 1.0f, 2.5f), floatArrayOf(-0.25f, 1.0f, 2.5f)) }
        val p = assertNotNull(tr.person(1))
        val h0 = p.points[Staples.HAND0].pos
        // HAND0 stays on the physical hand that was at x = -0.25, not the one at +0.25
        assertTrue(h0[0] < 0f, "HAND0 followed the swap: x=${h0[0]}")
        assertTrue(ev.of(Kind.FLICK).isEmpty(), "a slot swap is no punch: $ev")
    }

    /** p1 2026-10-19: depth jitter on the pelvis (a few cm) fired "takeoff #1" while standing. */
    @Test fun pelvisJitterWhileStandingIsNoTakeoff() {
        noiseM = 0.02f
        val (tr, b) = settled()
        val ev = tr.run(b, 30) { i -> b.pelvis[1] = 1.0f + if (i % 2 == 0) 0.05f else -0.03f }
        assertTrue(ev.of(Kind.TAKEOFF).isEmpty(), "$ev")
        assertTrue(!assertNotNull(tr.person(1)).inAir)
    }

    @Test fun aFewTallFramesNeverRaiseTheStature() {
        // p4 2026-11-04: a raised hand read as the head put a 1.74 m owner at 2.2 m, and the stature then
        // stuck there (the person read as crouching for good). Odd frames must not move the median.
        val (tr, b) = settled()
        val before = assertNotNull(tr.person(1)).stature
        tr.run(b, 6) { b.height = 2.14f }
        b.height = 1.75f
        tr.run(b, 30)
        val p = assertNotNull(tr.person(1))
        assertEquals(before, p.stature, 0.01f)
        assertTrue(!p.crouching, "standing, not crouching")
    }

    @Test fun statureFollowsAPersonWhoReallyIsShorter() {
        // a wrong first guess heals: the median of the last 3 s, not a ratchet
        val (tr, b) = settled()
        b.height = 1.30f; b.head[1] = 1.30f; b.pelvis[1] = 0.72f
        tr.run(b, 120)
        assertEquals(1.30f + BodyPerson.CROWN_ABOVE_HEAD, assertNotNull(tr.person(1)).stature, 0.02f)
    }

    @Test fun legsReadAsOneClusterKeepTheHiddenFootInPlace() {
        // p4 2026-11-04, standing sideways: the Kinect gave both feet the seen foot's point every other frame,
        // so the hidden foot jumped 10-15 cm back and forth. It now keeps its offset from the seen one.
        val (tr, b) = settled()
        val p = assertNotNull(tr.person(1))
        val hidden = p.points[Staples.FOOT1].pos.copyOf()
        var worst = 0f
        repeat(20) { i ->
            if (i % 2 == 0) { b.feet[1] = b.feet[0].copyOf(); b.knees[1] = b.knees[0].copyOf() }
            else { b.feet[1] = floatArrayOf(0.12f, 0.02f, 2.5f); b.knees[1] = floatArrayOf(0.1f, 0.5f, 2.5f) }
            tr.run(b, 1)
            val f1 = p.points[Staples.FOOT1].pos
            worst = maxOf(worst, kotlin.math.hypot(f1[0] - hidden[0], f1[2] - hidden[2]))
        }
        assertTrue(worst < 0.03f, "hidden foot moved ${worst * 100} cm")
    }
}
