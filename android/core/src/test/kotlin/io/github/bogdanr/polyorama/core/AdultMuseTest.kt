package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.adult.Bio
import io.github.bogdanr.polyorama.core.adult.BodyHold
import io.github.bogdanr.polyorama.core.adult.BodyScene
import io.github.bogdanr.polyorama.core.adult.CrescendoScore
import io.github.bogdanr.polyorama.core.adult.HeartBaseline
import io.github.bogdanr.polyorama.core.adult.IntimacyFeed
import io.github.bogdanr.polyorama.core.adult.IntimacyState
import io.github.bogdanr.polyorama.core.adult.NightLog
import io.github.bogdanr.polyorama.core.adult.Phase
import io.github.bogdanr.polyorama.core.adult.Rhythm
import io.github.bogdanr.polyorama.core.adult.SimDirector
import io.github.bogdanr.polyorama.core.adult.SimMode
import io.github.bogdanr.polyorama.core.adult.SimScript
import io.github.bogdanr.polyorama.core.adult.Sparks
import io.github.bogdanr.polyorama.core.adult.Tease
import io.github.bogdanr.polyorama.core.adult.Voice
import io.github.bogdanr.polyorama.core.adult.Wearer
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Adult-muse plan v1: the headband and the microphones in the adult scenes, zero-touch. */
class AdultMuseTest {
    private fun bio(bpm: Float, motion: Float = 0.01f, locked: Boolean = true, phase: Float = 0f, clench: Boolean = false,
                    pitch: Float = 0f, rate: Float = 0f, calm: Float = 0.5f, eeg: Boolean = false) =
        Bio(bpm, locked, phase, motion, rate, pitch, clench, calm, eeg)

    private fun person(id: Int, x: Float, z: Float = 2f, hu: Float = 80f, hv: Float = 30f) = BodyFrame.Person(
        id, 1, BodyFrame.F_HEAD, x, z, z, 1.7f, 0f, 0.5f, 0.5f, 1.7f, 0.2f,
        BodyFrame.Point(hu, hv, z, 1.7f, 1f), emptyList(), 40, 10, 60, 100,
    )

    /** Runs [script] for [minutes] at 15 Hz; [bioAt] gives the band's reading at a second. */
    private fun run(script: SimScript, minutes: Int, bioAt: (Float) -> Bio?): List<IntimacyState> {
        val d = SimDirector().also { it.mode = SimMode.TWO; it.script = script; it.seed = 1 }
        val f = IntimacyFeed()
        val out = ArrayList<IntimacyState>()
        var ms = 0L
        while (ms <= minutes * 60_000L) {
            val t = ms / 1000f
            out += f.step(d.apply(BodyScene.empty(ms), t), bio = bioAt(t))
            ms += 66
        }
        return out
    }

    // ---- Without the band nothing changes ---------------------------------------------------------

    @Test
    fun noBandAndAnUntrustedPulseGiveTheSameNight() {
        val none = run(SimScript.EMBRACE, 15) { null }
        val unlocked = run(SimScript.EMBRACE, 15) { bio(130f, locked = false) }
        assertEquals(none.map { it.encode() }, unlocked.map { it.encode() })
        // The peer push carries no headband keys then.
        for (k in listOf("q=", "bp=", "sp=", "vb=", "tn=")) assertFalse(none.last().encode().contains("&$k"), k)
        assertEquals(0f, none.last().bio)
        assertEquals(-1f, none.last().beatPhase)
    }

    // ---- Her resting rate ---------------------------------------------------------------------------

    @Test
    fun aHotStartDoesNotBecomeTheBaseline() {
        val b = HeartBaseline()
        repeat(600) { b.step(1f, bio(105f, motion = 0.1f), 0.1f, Phase.BUILD, it.toFloat()) }
        assertTrue(b.bpm < 78f, "after a hot start ${b.bpm}")
        // Later she settles in the afterglow at 64: the baseline follows her down.
        repeat(300) { b.step(1f, bio(64f), 0.3f, Phase.AFTERGLOW, 61f + it) }
        assertTrue(b.bpm < 68f, "after resting at 64: ${b.bpm}")
        assertTrue(b.confidence > 0.5f)
    }

    @Test
    fun theBaselineStaysPlausibleAndRemembersTheLastNight() {
        val b = HeartBaseline()
        repeat(1200) { b.step(1f, bio(42f), 0f, Phase.REST, 0f) }
        assertTrue(b.bpm >= HeartBaseline.LO)
        val next = HeartBaseline(60f, 1f)
        assertEquals(72f + (60f - 72f) * HeartBaseline.CARRY, next.prior, 0.01f)
        assertEquals(next.prior, next.bpm)
        assertEquals(HeartBaseline.PRIOR, HeartBaseline(60f, 0f).prior)
    }

    @Test
    fun noBandLeavesThePrior() {
        val b = HeartBaseline()
        repeat(600) { b.step(1f, null, 0f, Phase.REST, 0f) }
        assertEquals(HeartBaseline.PRIOR, b.bpm)
    }

    // ---- Her pulse drives the night -----------------------------------------------------------------

    @Test
    fun herRisingPulseBringsThePeakSooner() {
        fun firstPeak(xs: List<IntimacyState>) = xs.indexOfFirst { it.phase == Phase.PEAK }.let { if (it < 0) Int.MAX_VALUE else it }
        val none = run(SimScript.EMBRACE, 30) { null }
        val withBand = run(SimScript.EMBRACE, 30) { t -> bio((75f + t / 10f).coerceAtMost(150f), phase = (t * 1.5f) % 1f) }
        assertTrue(firstPeak(withBand) < firstPeak(none), "band ${firstPeak(withBand)} vs none ${firstPeak(none)}")
        val st = withBand[withBand.size / 3]
        assertTrue(st.bio > 0.99f)
        assertTrue(st.rise > 0f)
        assertTrue(st.beatPhase >= 0f)
    }

    @Test
    fun herRealRateBecomesTheHeartbeat() {
        val xs = run(SimScript.STILL, 2) { bio(88f) }
        assertEquals(88f, xs.last().bpm, 0.5f)
    }

    @Test
    fun aLostPulseFadesOutWithoutAJump() {
        val xs = run(SimScript.STILL, 4) { t -> if (t < 120f) bio(118f) else null }
        val after = xs.filterIndexed { i, _ -> i * 0.066f > 120f }
        var worst = 0f
        for (i in 1 until xs.size) worst = maxOf(worst, abs(xs[i].bpm - xs[i - 1].bpm))
        assertTrue(worst < 2f, "largest heartbeat step $worst bpm")
        assertTrue(after[30].bio in 0.3f..0.9f, "fading ${after[30].bio}")
        assertEquals(0f, after.last().bio)
        assertEquals(-1f, after.last().beatPhase)
    }

    @Test
    fun thePeakCueNeedsAHighThenAFall() {
        val r = io.github.bogdanr.polyorama.core.adult.HeartRise()
        var fired = false
        repeat(40) { fired = fired || r.step(1f, bio(130f), 72f) }
        assertFalse(fired) // high alone is not a peak
        repeat(10) { fired = fired || r.step(1f, bio(108f), 72f) }
        assertTrue(fired)
    }

    // ---- Sparks, head back, tease ---------------------------------------------------------------------

    @Test
    fun clenchSparksAreDebounced() {
        val s = Sparks()
        for (i in 0 until 60) s.step(0.25f, bio(80f, clench = i % 2 == 0), 1f) // 15 s of rapid flicker
        assertTrue(s.sparks in 8..11, "sparks ${s.sparks}")
        val off = Sparks()
        for (i in 0 until 60) off.step(0.25f, bio(80f, clench = i % 2 == 0), 0f) // band not trusted
        assertEquals(0, off.sparks)
    }

    @Test
    fun aHeadHeldBackEasesInAndLoweringItEasesOut() {
        val s = Sparks()
        repeat(40) { s.step(0.25f, bio(80f, pitch = 10f), 1f) } // her posture
        repeat(4) { s.step(0.25f, bio(80f, pitch = 45f), 1f) } // 1 s: not yet
        assertTrue(s.back < 0.05f)
        repeat(40) { s.step(0.25f, bio(80f, pitch = 45f), 1f) }
        assertTrue(s.back > 0.9f)
        repeat(40) { s.step(0.25f, bio(80f, pitch = 10f), 1f) }
        assertTrue(s.back < 0.05f)
        // Lying down is a new posture, not a head thrown back.
        val lying = Sparks()
        repeat(40) { lying.step(0.25f, bio(80f, pitch = 0f), 1f) }
        repeat(2400) { lying.step(0.25f, bio(80f, pitch = 20f + it / 120f), 1f) }
        assertTrue(lying.back < 0.05f, "lying ${lying.back}")
        // Lying down suddenly reads as "back" for a while, then becomes the posture.
        val sudden = Sparks()
        repeat(40) { sudden.step(0.25f, bio(80f, pitch = 0f), 1f) }
        repeat(240) { sudden.step(0.25f, bio(80f, pitch = 70f), 1f) }
        assertTrue(sudden.back < 0.1f, "after lying down ${sudden.back}")
    }

    @Test
    fun teaseHoldsBackThenRaisesTheBar() {
        val t = Tease()
        repeat(100) { t.step(0.1f, 0.70f, 1f) }
        assertTrue(t.hold > 0.9f)
        repeat(350) { t.step(0.1f, 0.40f, 1f) }
        assertEquals(1, t.rounds)
        assertEquals(Tease.START + Tease.STEP, t.threshold, 1e-4f)
        assertTrue(t.hold < 0.1f)
    }

    @Test
    fun teaseIsOffUnlessTheOwnerTurnsItOn() {
        val xs = run(SimScript.EMBRACE, 3) { bio(140f) }
        assertTrue(xs.all { it.teaseHold == 0f && it.teaseNear == 0f })
    }

    // ---- Who wears it ---------------------------------------------------------------------------------

    @Test
    fun theWearerIsTheHeadThatMovesWithTheBand() {
        val w = Wearer()
        val rnd = java.util.Random(3)
        for (i in 0 until 400) {
            val her = 20f + 15f * sin(i * 0.3f) + rnd.nextFloat() * 3f
            val him = 20f + 15f * sin(i * 0.11f + 1f) + rnd.nextFloat() * 3f
            w.step(her * 1.8f + rnd.nextFloat(), mapOf(1 to him, 2 to her))
        }
        assertEquals(2, w.id)
    }

    @Test
    fun twoHeadsMovingAlikeLeaveTheWearerUnknown() {
        val w = Wearer()
        for (i in 0 until 400) {
            val v = 20f + 15f * sin(i * 0.3f)
            w.step(v, mapOf(1 to v, 2 to v + 0.01f * (i % 3)))
        }
        assertEquals(-1, w.id)
    }

    // ---- Voice --------------------------------------------------------------------------------------

    @Test
    fun voiceIgnoresTheSpeakerAndOurOwnBeat() {
        val v = Voice()
        v.ownBeat(1000)
        v.step(1100, 0.1f, listOf(Voice.Ev(1050, "voice", 25f, 10f, false)), emptyList(), emptySet())
        assertEquals(0f, v.mic)
        v.step(1200, 0.1f, listOf(Voice.Ev(1150, "voice", 25f, 10f, true)), emptyList(), emptySet())
        assertEquals(0f, v.mic)
        v.step(2000, 0.1f, listOf(Voice.Ev(1900, "voice", 25f, 10f, false)), emptyList(), emptySet())
        assertTrue(v.mic > 0.2f)
        assertEquals(1, v.heard)
        // It fades when the room is quiet.
        val m = v.mic
        v.step(12_000, 10f, emptyList(), emptyList(), emptySet())
        assertTrue(v.mic < m * 0.2f)
    }

    @Test
    fun voiceLearnsTheMicrophoneSideThenBloomsOnTheRightPerson() {
        val v = Voice()
        val alone = listOf(person(7, x = -1f))
        // The array reports +30° while the only real person stands at -27°: the sign is -1.
        for (i in 0 until 6) v.step(i * 2000L, 0.1f, listOf(Voice.Ev(i * 2000L, "voice", 20f, 30f, false)), alone, setOf(7))
        assertEquals(-1, v.sign)
        val pair = listOf(person(1, x = -1f), person(2, x = 1f))
        val n = v.blooms
        v.step(20_000, 0.1f, listOf(Voice.Ev(20_000, "voice", 20f, -27f, false)), pair, setOf(1, 2))
        assertEquals(n + 1, v.blooms)
        assertEquals(2, v.bloomId)
    }

    @Test
    fun noBloomWhileTheSideIsUnknown() {
        val v = Voice()
        val pair = listOf(person(1, x = -1f), person(2, x = 1f))
        v.step(1000, 0.1f, listOf(Voice.Ev(1000, "voice", 20f, 27f, false)), pair, setOf(1, 2))
        assertEquals(0, v.blooms)
        assertEquals(0, v.sign)
        assertTrue(v.mic > 0f) // the level still counts
    }

    @Test
    fun rhythmFoldsDoubleTimeAndGoesQuiet() {
        val r = Rhythm()
        r.beat(0, 90f, 0.5f)
        r.beat(500, 180f, 0.5f)
        assertEquals(90f, r.now(600), 1f)
        r.beat(700, 100f, 0.1f) // not confident: ignored
        assertEquals(90f, r.now(800), 1f)
        assertEquals(0f, r.now(500 + Rhythm.STALE_MS + 1))
    }

    // ---- The night log and the push -----------------------------------------------------------------

    @Test
    fun theNightLogCapsAndKnowsWhenANightIsWorthKeeping() {
        val log = NightLog()
        repeat(9 * 60) { log.step(1f, IntimacyState(level = 0.2f, phase = Phase.BUILD), 0f) }
        assertFalse(log.worthSaving())
        log.step(1f, IntimacyState(level = 1f, phase = Phase.PEAK), 0f)
        assertFalse(log.worthSaving()) // too short still
        repeat(120) { log.step(1f, IntimacyState(level = 0.4f, phase = Phase.AFTERGLOW), 0f) }
        assertTrue(log.worthSaving())
        repeat(NightLog.MAX_S) { log.step(1f, IntimacyState(), 0f) }
        assertEquals(NightLog.MAX_S, log.samples.size)
        assertFalse(log.bio)
    }

    @Test
    fun theHeadbandFieldsTravelToTheSideWalls() {
        val s = IntimacyState(level = 0.5f, bpm = 96f, bio = 1f, rise = 0.4f, beatPhase = 0.25f, sparks = 3, wearer = 2,
            voiceBlooms = 4, voiceSide = 1, teaseNear = 0.5f, teaseHold = 0.2f)
        assertEquals(s, IntimacyState.decode(s.encode()))
        // An older member's push still decodes, without them.
        val old = IntimacyState.decode("p=2&s=0&d=0.300&t=0.500&to=0&ta=0&tu=-1&tv=-1&n=0&e=0.1&l=0.4&ph=build&k=0&b=70")!!
        assertEquals(0f, old.bio); assertEquals(-1f, old.beatPhase); assertEquals(0, old.sparks)
    }

    @Test
    fun theScoreSplitsIntoHeartAndPad() {
        val s = IntimacyState(level = 0.7f, phase = Phase.BUILD)
        assertEquals(CrescendoScore.beat(8, 1000, 800, s, 1f),
            (CrescendoScore.heart(1000, 800, s, 1f) + CrescendoScore.pad(8, 1000, s, 1f)).sortedBy { it.first })
        assertTrue(CrescendoScore.pad(9, 1000, s, 1f).isEmpty())
        val thin = CrescendoScore.pad(8, 1000, s, 1f, thin = 1f)
        assertTrue(thin.size < CrescendoScore.pad(8, 1000, s, 1f).size) // no octave doubling while held back
    }

    @Test
    fun bodyHoldKeepsTheCoupleWhileTheBedStillMoves() {
        val h = BodyHold()
        fun scene(vararg ps: BodyFrame.Person, cells: Int = 0) = BodyScene(0L, -27f, 2.2f, BodyScene.W, BodyScene.H,
            ByteArray(BodyScene.W * BodyScene.H) { if (it < cells) 1 else 0 }, ps.toList())
        val a = person(1, -0.3f); val b = person(2, 0.3f)
        // Nobody yet: nothing to hold.
        assertEquals(0, h.step(0, scene(), 0.5f).people.size)
        assertEquals(2, h.step(1000, scene(a, b, cells = 400), 0.5f).people.size)
        // The tracker loses one, then both, while the depth moves: both stay, the mask too.
        assertEquals(2, h.step(2000, scene(a, cells = 300), 0.5f).people.size)
        val lost = h.step(3000, scene(cells = 20), 0.6f)
        assertEquals(2, lost.people.size)
        assertEquals(400, lost.cells.count { it.toInt() != 0 })
        assertTrue(h.holding); assertEquals(0.6f, h.moving)
        // A visible person near a held one replaces it (no doubles).
        assertEquals(2, h.step(4000, scene(person(7, -0.25f), cells = 300), 0.5f).people.size)
        // Still moving for minutes: held. Then 90 s without motion: let go.
        var t = 5000L
        while (t < 5 * 60_000L) { assertEquals(2, h.step(t, scene(), 0.4f).people.size); t += 1000 }
        while (t < 5 * 60_000L + BodyHold.QUIET_MS) { h.step(t, scene(), 0.0f); t += 1000 }
        assertEquals(0, h.step(t + 1000, scene(), 0.0f).people.size)
        assertFalse(h.holding)
        // Back to the old behaviour without any motion reading.
        val h2 = BodyHold()
        h2.step(0, scene(a, b), -1f)
        assertEquals(0, h2.step(1000, scene(), -1f).people.size)
        assertEquals(0f, BodyHold.level(0)); assertEquals(1f, BodyHold.level(400))
    }
}
