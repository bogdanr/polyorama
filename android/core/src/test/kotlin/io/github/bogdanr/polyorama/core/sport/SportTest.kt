package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.learn.Child
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DAY = 86_400_000L
private const val T0 = 1_780_000_000_000L

class RepCounterTest {
    /** A head at 30 frames a second with the tracker's noise (3 mm). */
    private class Rig(val full: Float = 0.62f, val c: RepCounter = RepCounter(full)) {
        var t = 1000L
        val rnd = Random(4)
        val events = ArrayList<RepCounter.Event>()
        fun at(y: Float, x: Float = 0f) { events += c.move(x, y + rnd.nextGaussian().toFloat() * 0.003f, 2.5f, t); t += 33 }
        fun hold(y: Float, ms: Int, x: Float = 0f) { repeat(ms / 33) { at(y, x) } }
        fun dip(d: Float, downMs: Int, upMs: Int, x: Float = 0f, base: Float = 1.63f) {
            val a = downMs / 33; val b = upMs / 33
            for (i in 1..a) { val u = i / a.toFloat(); at(base - d * (1 - Math.cos(PI * u).toFloat()) / 2, x * u) }
            for (i in 1..b) { val u = i / b.toFloat(); at(base - d * (1 + Math.cos(PI * u).toFloat()) / 2, x * (1 - u)) }
        }
        fun count(e: RepCounter.Event) = events.count { it == e }
    }

    @Test fun tenSquatsAreTen() {
        val r = Rig()
        r.hold(1.63f, 900)
        assertEquals(1, r.count(RepCounter.Event.READY))
        repeat(10) { r.dip(0.62f, 1500, 800); r.hold(1.63f, 300) }
        assertEquals(10, r.c.reps.size)
        assertTrue(r.c.reps.all { it.full && abs(it.depthM - 0.62f) < 0.03f && it.upMs in 500..900 && it.upSpeed in 0.6f..1.5f }, "${r.c.reps}")
    }

    @Test fun repsWithoutAPauseAtTheTopCountToo() {
        val r = Rig()
        r.hold(1.63f, 900)
        repeat(8) { r.dip(0.60f, 900, 600) }
        r.hold(1.63f, 500)
        assertEquals(8, r.c.reps.size)
    }

    @Test fun theStartPositionIsFoundAgainInTheSplitStanceAndInThePlank() {
        val split = Rig(full = 0.37f)
        split.hold(1.63f, 900); split.dip(0.04f, 200, 100); split.hold(1.54f, 1300)
        assertEquals(1.54f, split.c.base, 0.01f)
        repeat(6) { split.dip(0.37f, 1200, 700, base = 1.54f); split.hold(1.54f, 200) }
        assertEquals(6, split.c.reps.size)
        val plank = Rig(full = 0.27f)
        plank.hold(1.63f, 900)
        repeat(30) { plank.at(1.63f - 1.1f * it / 30) }
        plank.hold(0.53f, 1200)
        assertEquals(2, plank.count(RepCounter.Event.READY))
        repeat(7) { plank.dip(0.26f, 900, 600, base = 0.53f) }
        plank.hold(0.53f, 300)
        assertEquals(7, plank.c.reps.size)
    }

    @Test fun shallowBentOrWalkedAreNotRepetitions() {
        val r = Rig()
        r.hold(1.63f, 900)
        r.dip(0.32f, 900, 700); r.hold(1.63f, 400)
        assertEquals(1, r.count(RepCounter.Event.SHALLOW))
        r.dip(0.70f, 1200, 1000, x = 0.6f); r.hold(1.63f, 400) // down to the floor with the hands
        assertEquals(1, r.count(RepCounter.Event.OTHER))
        r.dip(0.05f, 400, 400)
        assertEquals(0, r.c.reps.size)
    }

    /** A row: the hands go up first, and that way's speed is the one that counts. */
    @Test fun aRowsSpeedIsTheWayUp() {
        val r = Rig(full = 0.36f, c = RepCounter(0.36f, liftsFirst = true, stillM = 0.06f))
        r.hold(0f, 900)
        repeat(6) { r.dip(0.36f, 600, 1700, base = 0f); r.hold(0f, 200) }
        assertEquals(6, r.c.reps.size)
        assertTrue(r.c.reps.all { it.upMs in 400..800 && it.downMs > 1100 && it.upSpeed in 0.6f..1.1f }, "${r.c.reps}")
    }

    @Test fun aJumpIsNotASquatAndIsMeasuredEvenWhenCutOff() {
        for (cut in listOf(9f, 1.85f)) {
            val r = Rig(); val j = JumpMeter(); var got = 0f
            fun both(y: Float, seen: Boolean = true) { val v = j.move(y, seen && y < cut, r.t); if (v > 0) got = v; if (y < cut) r.at(y) else r.t += 33 }
            repeat(30) { both(1.63f) }
            for (i in 1..14) both(1.63f - 0.5f * sin(PI * i / 14).toFloat())
            val v = 2.43f; var s = 0f // 30 cm
            while (true) { s += 0.033f; val y = 1.63f + v * s - 4.905f * s * s; if (y < 1.6f) break; both(y) }
            repeat(20) { both(1.63f) }
            assertEquals(0, r.c.reps.size, "cut $cut")
            assertEquals(0.30f, got, 0.015f, "cut $cut")
        }
    }
}

class SwingCounterTest {
    /** The head as the camera gives it on the floor: it trembles, and for a frame or two it is a shoulder or a hand. */
    private class Floor(val c: Counter = Counter.of(Exercise.PUSH, 1.74f)) {
        var t = 1000L; var k = 0; val rnd = Random(7); var y = 1.6f
        val events = ArrayList<RepCounter.Event>()
        fun at(v: Float) {
            y = v; k++
            val seen = if (v < 0.9f) v + rnd.nextGaussian().toFloat() * 0.015f + (if (k % 17 < 2) -0.15f else 0f) else v
            events += c.move(0f, seen, 2.6f, t); t += 33
        }
        fun hold(ms: Int) { val v = y; repeat(ms / 33) { at(v) } }
        fun to(v: Float, ms: Int) { val a = y; val n = ms / 33; for (i in 1..n) at(a + (v - a) * (1 - cos(PI * i / n).toFloat()) / 2) }
        fun count(e: RepCounter.Event) = events.count { it == e }
    }

    /** The owner's first set, 2026-12-23, that the wall counted as none: he begins a second after his hands touch the floor, rests on nothing, then stands up over his knees. */
    @Test fun threeFromStandingToStanding() {
        val f = Floor()
        f.hold(1000); f.to(0.67f, 1000); f.hold(300); f.to(0.58f, 300); f.hold(900)
        f.to(0.24f, 500); f.hold(300); f.to(0.55f, 500); f.hold(300); f.to(0.22f, 700); f.hold(200); f.to(0.54f, 600); f.hold(200); f.to(0.24f, 500); f.hold(300); f.to(0.64f, 800)
        assertEquals(3, f.c.reps.size, "${f.c.reps}")
        f.hold(700); f.to(0.79f, 250); f.to(0.57f, 400); f.to(1.6f, 800); f.hold(1000)
        assertEquals(3, f.c.reps.size, "${f.c.reps}")
        assertTrue(f.c.reps.all { it.depthM in 0.25f..0.42f && it.upSpeed > 0.2f }, "${f.c.reps}")
        assertTrue(f.events.indexOfLast { it == RepCounter.Event.UP } > f.events.indexOfLast { it == RepCounter.Event.REP })
    }

    /** Ten in a row, the arms bending less as he tires; the first push up from lying down is not one, nor is half of one. */
    @Test fun lyingDownFirstAndHalvesDoNotCount() {
        val f = Floor()
        f.hold(1000); f.to(0.2f, 1500); f.hold(1500); f.to(0.6f, 700); f.hold(500)
        assertEquals(0, f.c.reps.size, "${f.c.reps}")
        for (i in 0 until 10) { f.to(0.24f, 900); f.to(0.60f - 0.004f * i, 600 + 60 * i); f.hold(150) }
        assertEquals(10, f.c.reps.size, "${f.c.reps}")
        f.to(0.44f, 500); f.to(0.57f, 400); f.hold(400)
        assertEquals(10, f.c.reps.size)
        assertEquals(1, f.count(RepCounter.Event.READY))
    }
}

class ArmSignalTest {
    /** The hand is lost against the body at the top of a curl, seen again on the way down: still one repetition each. */
    @Test fun curlsWhoseTopIsHiddenAreCounted() {
        val full = 0.30f
        val s = ArmSignal(Track.NEAR, full, 1.74f); val c = RepCounter(full, liftsFirst = true, stillM = 0.06f)
        var t = 1000L; val rnd = Random(2)
        fun at(up: Float) { val y = if (up > 0.22f) null else -0.65f + up + rnd.nextGaussian().toFloat() * 0.01f; val v = s.near(y, t); if (!v.isNaN()) c.move(0f, -v, 0f, t); t += 33 }
        repeat(30) { at(0f) }
        repeat(7) {
            for (i in 0..18) at(0.38f * (1 - Math.cos(PI * i / 18).toFloat()) / 2)
            repeat(8) { at(0.38f) }
            for (i in 0..50) at(0.38f * (1 + Math.cos(PI * i / 50).toFloat()) / 2)
            repeat(12) { at(0f) }
        }
        assertEquals(7, c.reps.size)
    }

    private class Arms(val ex: Exercise) {
        val full = Counter.fullM(ex, 1.74f); val s = ArmSignal(ex.track, full, 1.74f); val c = Counter.of(ex, 1.74f)
        var t = 1000L; var y = 0f; val rnd = Random(3)
        fun at(head: Float, edge: Float) { y = edge; val v = s.beside(head, edge + rnd.nextGaussian().toFloat() * 0.015f); if (!v.isNaN()) c.move(0f, -v, 0f, t); t += 33 }
        fun hold(head: Float, ms: Int) { val e = y; repeat(ms / 33) { at(head, e) } }
        fun to(head: Float, edge: Float, ms: Int) { val a = y; val n = ms / 33; for (i in 1..n) at(head, a + (edge - a) * i / n) }
    }

    /** The owner's first rows, 2026-12-23: he takes the bar, six rows, he stands up with it, and only the six count. */
    @Test fun sixRowsAndTheBarPutDown() {
        val a = Arms(Exercise.ROW_BAR)
        a.y = 1.1f; a.hold(1.6f, 1000); a.y = 0.44f; a.hold(0.93f, 700); a.hold(1.1f, 800)
        repeat(6) { a.to(1.15f, 0.78f, 100); a.to(1.2f, 1.22f, 350); a.hold(1.2f, 250); a.to(1.15f, 0.78f, 450); a.to(1.1f, 0.46f, 60); a.hold(1.1f, 700) }
        assertEquals(6, a.c.reps.size, "${a.c.reps}")
        assertTrue(a.c.reps.all { it.full && it.upMs > 200 && it.upSpeed in 0.3f..4f }, "${a.c.reps}")
        a.to(0.95f, 0.46f, 600); a.to(1.4f, 1.08f, 500); a.hold(1.6f, 2000); a.y = 0.44f; a.hold(1.0f, 1000)
        assertEquals(6, a.c.reps.size, "${a.c.reps}")
    }

    /** Over the picture's edge the hands are simply up; half way up and back is not a press. */
    @Test fun pressesOutOfThePictureAreCounted() {
        val a = Arms(Exercise.PRESS)
        a.y = 1.40f; a.hold(1.6f, 1000)
        repeat(5) { a.to(1.6f, 1.80f, 500); a.y = Float.POSITIVE_INFINITY; a.hold(1.6f, 400); a.y = 1.80f; a.to(1.6f, 1.45f, 900); a.hold(1.6f, 300) }
        assertEquals(5, a.c.reps.size, "${a.c.reps}")
        a.to(1.6f, 1.60f, 400); a.to(1.6f, 1.45f, 400); a.hold(1.6f, 500)
        assertEquals(5, a.c.reps.size, "${a.c.reps}")
    }
}

class SportPeopleTest {
    private fun adult(id: String, cm: Int?) = Who.Adult(SportAdult(id, "A$id", 1, listOfNotNull(cm?.let { Child.Sample(T0, it) })))
    private fun kid(id: String, cm: Int) = Who.Kid(Child(id, "K$id", 2, 2, stature = listOf(Child.Sample(T0, cm))))

    @Test fun theWallKnowsTheTallFromTheSmall() {
        val all = listOf(adult("aaaa", 174), kid("kkkk", 128), kid("mmmm", 118))
        Who.guess(173.0, all, T0).let { assertEquals("aaaa", it.best?.id); assertTrue(it.sure) }
        Who.guess(127.0, all, T0).let { assertEquals("kkkk", it.best?.id); assertTrue(it.sure) }
        // Between the two children it proposes but asks; nobody that tall is known.
        Who.guess(123.0, all, T0).let { assertFalse(it.sure) }
        Who.guess(190.0, all, T0).let { assertNull(it.best) }
        // Someone whose height is not known yet could be anyone.
        assertFalse(Who.guess(173.0, all + adult("bbbb", null), T0).sure)
    }

    @Test fun onlyAdultsTrainAndGuestsAreNotKept() {
        assertTrue(adult("aaaa", 174).trains && adult("aaaa", 174).kept)
        assertTrue(!kid("kkkk", 128).trains && kid("kkkk", 128).kept)
        assertTrue(!Who.Guest("x").trains && !Who.Guest("x").kept)
        for (g in listOf(null, 0, 3, 8)) assertTrue(Programme.play(g).steps.none { it is Step.Work && it.max })
    }

    @Test fun theProfileSurvivesTheClusterKey() {
        val a = SportAdult("abcd", "Ștefan & co=", 3).withStature(T0, 174).withStature(T0 + DAY, 175)
        assertEquals(a, SportAdult.decode("abcd", a.encode()))
        assertNull(SportAdult.decode("abcd", "accent=1"))
    }
}

class GearTest {
    @Test fun weightsAreReadAsPeopleWriteThem() {
        assertEquals(listOf(5f, 7.5f, 10f), Gear.parse("10, 5 7.5"))
        assertEquals(listOf(2f, 4f, 6f, 8f), Gear.parse("2-8"))
        assertEquals(listOf(10f, 15f, 20f), Gear.parse("10–20/5"))
        assertEquals(emptyList(), Gear.parse("multe, -"))
        assertEquals((0..20).map { 2.5f + it } + 24f, Gear.parse("2.5-22.5/1, 24"))
        val g = Gear(listOf(5f, 7.5f), listOf(10f), listOf(20f, 30f), true, adjust = true)
        assertEquals(g, Gear.decode(g.encode()))
        assertEquals(Gear(), Gear.decode(null))
    }

    @Test fun onlyWhatTheHouseHasIsAsked() {
        val none = Programme.plan(SportState(emptyList()), T0)
        assertEquals(setOf(Exercise.SQUAT, Exercise.PUSH), none.steps.filterIsInstance<Step.Work>().map { it.ex }.toSet())
        val g = Gear(hand = Gear.parse("2-20/2"), bar = Gear.parse("10-60/5"), vest = listOf(10f), band = true)
        val all = Programme.plan(SportState(emptyList()), T0, g)
        assertEquals(listOf(Group.LEGS, Group.PUSH, Group.PULL, Group.PRESS), all.steps.filterIsInstance<Step.Work>().map { it.ex.group }.distinct())
        for (w in all.steps.filterIsInstance<Step.Work>()) assertTrue(w.kg in g.kgs(w.ex), "$w")
        // The two of a pair alternate, then the next pair: the weights change once.
        assertEquals(listOf(Group.LEGS, Group.PUSH, Group.LEGS, Group.PUSH), all.steps.filterIsInstance<Step.Work>().take(4).map { it.ex.group })
    }

    @Test fun nothingNeedsBalanceUnderStrain() {
        // Owner 2026-12-22: no one-leg squats, no foot on a chair behind.
        assertTrue(Exercise.entries.none { it.id == "one_leg" || it.id == "rear_up" })
    }

    @Test fun heavierAndLighterWalkTheLadder() {
        val g = Gear(hand = listOf(5f, 10f), vest = listOf(10f))
        var l: Level? = Level(Exercise.SQUAT); val seen = ArrayList<Level>()
        while (l != null) { seen += l; l = Programme.heavier(l, g) }
        assertEquals(listOf(Exercise.SQUAT, Exercise.GOBLET, Exercise.GOBLET, Exercise.SPLIT), seen.map { it.ex }.take(4))
        assertTrue(seen.zipWithNext().all { (a, b) -> b.moved(75f) > a.moved(75f) }, "$seen")
        var k: Level? = seen.last(); var n = 0
        while (k != null) { k = Programme.lighter(k, g); n++; assertTrue(n < 20) }
        assertEquals(Level(Exercise.PUSH, 10f), Programme.heavier(Level(Exercise.PUSH), g))
    }
}

/** Someone made up who can do so many, slows down as people do, and stops when asked. */
private class Athlete(val rnd: Random, val end: Float, val curve: Double = 1.4, val best: Float = 100f) {
    /** Speeds, cm/s, of the first [done] of [can] repetitions. */
    fun speeds(can: Float, done: Int): List<Int> = (1..done).map { i ->
        val loss = end * (1 - Math.pow(1.0 - ((i - 0.5) / can).coerceIn(0.0, 1.0), 1 / curve))
        (best * (1 - loss) * (1 + rnd.nextGaussian() * 0.035)).roundToInt()
    }
}

class SpeedModelTest {
    @Test fun itStaysQuietBeforeThereIsAnythingToGoBy() {
        val m = SpeedModel()
        assertNull(m.estimate(Exercise.SQUAT, listOf(100, 101, 99), 3, null, 0f))
        assertNotNull(m.estimate(Exercise.SQUAT, listOf(100), 1, 12f, 1.5f)).let { assertEquals(12f, it.total, 0.2f) }
    }

    /** The studies' own numbers: bench press at 60 %: 20 % slower = 38 % done, 40 % = 64 %, 60 % = 84 %; squat 20 % = 49 %. */
    @Test fun theCurveIsTheStudies() {
        val m = SpeedModel()
        // What the speed alone says, with ten repetitions done at that loss.
        fun share(end: Float, loss: Float) = 1 - Math.pow(1.0 - loss / end, 1.4)
        for ((l, s) in listOf(0.2f to 0.38, 0.4f to 0.64, 0.6f to 0.84)) assertEquals(s, share(0.8f, l), 0.07)
        assertEquals(0.49, share(Exercise.SQUAT.endLoss, 0.2f), 0.07)
        assertEquals(Exercise.SQUAT.endLoss, m.endLoss(Exercise.SQUAT))
    }

    /**
     * Forty made-up people unlike the average (each slows down in their own way) and sets of 8 to 22: how far off the
     * total is at two thirds of the set and at its end, first knowing nothing of them, then after a few of their sets.
     */
    @Test fun itFindsHowManyAreLeft() {
        val off = Array(2) { ArrayList<Float>() }; val at = Array(2) { ArrayList<Float>() }; var held = 0; var all = 0
        for (seed in 1..40) {
            val rnd = Random(seed.toLong())
            val a = Athlete(rnd, end = (0.46f + rnd.nextGaussian().toFloat() * 0.09f).coerceIn(0.26f, 0.67f), curve = 1.4 + rnd.nextGaussian() * 0.15)
            val m = SpeedModel()
            for (k in 0..11) {
                val can = 8f + rnd.nextInt(15)
                val mid = (can * 0.67f).roundToInt()
                val phase = if (k == 0) 0 else if (k >= 6) 1 else -1
                val expected = if (k == 0) null else can + rnd.nextGaussian().toFloat() * 2f
                if (phase >= 0) {
                    m.estimate(Exercise.SQUAT, a.speeds(can, mid), mid, expected, 2f)!!.let { off[phase] += abs(it.total - can); if (phase == 1) { all++; if (abs(it.total - can) <= it.sd + 0.5f) held++ } }
                    m.estimate(Exercise.SQUAT, a.speeds(can, can.toInt()), can.toInt(), expected, 2f)!!.let { at[phase] += it.left }
                }
                val did = can.toInt()
                m.saw(DoneSet(Exercise.SQUAT, 0f, 2, 0, 0, true, did, detail = a.speeds(can, did).map { RepSum(100, 700, it) }))
            }
        }
        println("sport: at two thirds of a set off by %.1f repetitions for a stranger, %.1f after six sets; at its end it still sees %.1f, then %.1f; range held %.2f".format(
            off[0].average(), off[1].average(), at[0].average(), at[1].average(), held / all.toDouble()))
        assertTrue(off[1].average() < 1.8 && off[1].average() < off[0].average(), "${off[0].average()} ${off[1].average()}")
        assertTrue(at[1].average() < 1.6)
        assertTrue(held / all.toDouble() > 0.6)
    }

    /** With weights in his hands the wall says "enough" about one before the end: seldom far too early. */
    @Test fun itStopsHimAboutOneBeforeTheEnd() {
        val left = ArrayList<Float>(); var never = 0
        for (seed in 1..200) {
            val rnd = Random(seed.toLong()); val m = SpeedModel()
            val a = Athlete(rnd, end = (0.46f + rnd.nextGaussian().toFloat() * 0.09f).coerceIn(0.26f, 0.67f))
            val can = 7f + rnd.nextInt(10); val v = a.speeds(can, can.toInt()); val hope = can + rnd.nextGaussian().toFloat() * 1.3f
            val n = (1..can.toInt()).firstOrNull { m.nearEnd(Exercise.GOBLET, v.take(it), it, hope, 1.3f) }
            if (n == null) never++ else left += can - n
        }
        println("sport: 'enough' came with %.1f left on average, %d of 200 with more than three, never for %d".format(left.average(), left.count { it > 3f }, never))
        assertTrue(left.average() in 0.2..1.8 && left.count { it > 3f } < 10)
    }

    @Test fun itLearnsWhereHisLastRepetitionComes() {
        val m = SpeedModel(); val a = Athlete(Random(3), end = 0.30f)
        repeat(6) { m.saw(DoneSet(Exercise.SQUAT, 0f, 2, 0, 0, true, 14, detail = a.speeds(14f, 14).map { RepSum(100, 700, it) })) }
        assertTrue(m.endLoss(Exercise.SQUAT) in 0.28f..0.38f, "${m.endLoss(Exercise.SQUAT)}")
        // Stopped by the wall, it says nothing about the end.
        val b = SpeedModel(); repeat(6) { b.saw(DoneSet(Exercise.GOBLET, 8f, 2, 0, 0, true, 14, cut = true, detail = a.speeds(20f, 14).map { RepSum(100, 700, it) })) }
        assertEquals(Exercise.GOBLET.endLoss, b.endLoss(Exercise.GOBLET))
    }
}

class ProgrammeTest {
    private var seq = 0L
    private val gear = Gear(hand = Gear.parse("2-20/2"), bar = Gear.parse("10-60/5"), vest = listOf(10f))
    private fun set(ex: Exercise, i: Int, goal: Int, max: Boolean, reps: Int, kg: Float = 0f) = DoneSet(ex, kg, i, 0, goal, max, reps)

    /** One session that gave [max] on the last squat set and [push] on the last push-up set. */
    private fun session(who: String, at: Long, max: Int, push: Int = 12, mode: Mode = Mode.BEAT, effort: Int = 7, jump: Int = 300): List<SportRec> {
        val t = at
        val out = arrayListOf<SportRec>(SportRec.Begin(++seq, t, who, at, mode), SportRec.Jumps(++seq, t + 1000, who, at, listOf(jump, jump + 4, jump - 4)))
        for (i in 0..1) out += SportRec.Did(++seq, t + 60_000 * (i + 1), who, at, set(Exercise.SQUAT, i + if (mode == Mode.TEST) 1 else 0, max - 2, false, max - 2))
        out += SportRec.Did(++seq, t + 300_000, who, at, set(Exercise.SQUAT, if (mode == Mode.TEST) 0 else 2, max, true, max))
        out += SportRec.Did(++seq, t + 360_000, who, at, set(Exercise.PUSH, if (mode == Mode.TEST) 0 else 2, push, true, push))
        out += SportRec.End(++seq, t + 900_000, who, at, effort, 800_000)
        return out
    }

    private fun state(recs: List<SportRec>, who: String = "me") = SportState.rebuild(recs)[who] ?: SportState(emptyList())
    private fun Plan.works() = steps.filterIsInstance<Step.Work>()
    private fun Plan.last(ex: Exercise) = works().last { it.ex == ex }
    private fun SportState.reps(ex: Exercise, kg: Float = 0f) = caps[ex]!!.reps(Level(ex, kg).moved(SportState.MASS))

    /** A session of easy sets done as asked, one set to the max giving [can] where there is one. */
    private fun follow(s: SportState, t: Long, g: Gear, can: (Step.Work) -> Int): List<SportRec> {
        val p = Programme.plan(s, t, g)
        return listOf(SportRec.Begin(++seq, t, "me", t, p.mode)) +
            p.works().filter { it.index >= 0 }.map { w -> SportRec.Did(++seq, t + 1000 + seq, "me", t, DoneSet(w.ex, w.kg, w.index, w.side, w.goal, w.max, if (w.max) can(w) else w.goal)) } +
            SportRec.End(++seq, t + 900_000, "me", t, 7, 800_000)
    }

    /** Owner 2026-12-23: he left after 2 of 8 squats, came back and did 8 of 8: the two say nothing of what he can do. */
    @Test fun aSetBrokenOffIsNotHisMax() {
        fun did(i: Int, reps: Int, goal: Int = 8) = SportRec.Did(++seq, T0 + 60_000L * i, "me", T0, set(Exercise.SQUAT, i, goal, false, reps))
        val begin = SportRec.Begin(++seq, T0, "me", T0, Mode.START); val end = SportRec.End(++seq, T0 + 900_000, "me", T0, 4, 800_000)
        fun says(vararg d: SportRec) = state(listOf(begin) + d + end).expected(Level(Exercise.SQUAT, 0f), false)
        assertNull(says(did(0, 2), did(1, 8)))
        // Left for good with Back: kept without a goal.
        assertNull(says(did(0, 2, goal = 0)))
        // Short at the end, it was all he had.
        assertTrue(says(did(0, 8), did(1, 5))!!.first in 4f..7f)
    }

    /** Dev: what the wall makes of a real log (SPORT_LOG = its file), sessions ahead. */
    @Test fun aRealLog() {
        val recs = java.io.File(System.getenv("SPORT_LOG") ?: return).readLines().mapNotNull { SportRec.decode(it) }
        val s = SportState.rebuild(recs).values.first()
        for (ex in Exercise.entries) s.expected(Level(ex, s.sessions.last().of(ex).lastOrNull()?.kg ?: continue), false).let { println("log: ${ex.id} expects $it") }
        for (d in listOf(1, 2, 3)) Programme.plan(s, recs.last().tMs + d * DAY, gear).let { p -> println("log: +$d days ${p.mode} ${p.why} max ${p.toMax}: " + p.works().joinToString { "${it.ex.id} ${it.kg} x${it.goal}" }) }
    }

    /** Owner 2026-12-23: "if I do every exercise as many as I can, I don't leave my bed for a week. One at a time." */
    @Test fun oneExerciseAtATimeGoesToTheMax() {
        val recs = ArrayList<SportRec>(); var t = T0; val turns = ArrayList<Exercise?>(); val seenBefore = HashMap<Group, Int>()
        for (k in 0..17) {
            val p = Programme.plan(state(recs), t, gear)
            assertTrue(p.works().filter { it.max && it.side == 0 }.size <= 1, "session $k: ${p.works()}")
            if (k < 2) { assertEquals(Mode.START to Plan.Why.FIRST, p.mode to p.why); assertNull(p.toMax); assertEquals(8, p.works().size) }
            // Nothing goes to the max before two easy sessions with it.
            p.toMax?.let { assertTrue(seenBefore.getValue(it.group) >= Programme.EASY, "$k $it") }
            for (g in p.works().map { it.ex.group }.distinct()) seenBefore.merge(g, 1, Int::plus)
            turns += p.toMax
            recs += follow(state(recs), t, gear) { 14 }; t += 7 * DAY / 3
        }
        println("sport: to the max, session by session: ${turns.map { it?.id }}")
        assertTrue(turns.drop(3).none { it == null })
        assertEquals(6, turns.drop(3).take(8).map { it!!.group }.distinct().size, "$turns")
    }

    @Test fun theFirstSessionIsEasy() {
        val p = Programme.plan(state(emptyList()), T0)
        assertTrue(p.steps.first() is Step.Jumps)
        assertTrue(p.works().all { !it.max && it.goal in 5..8 }, "${p.works()}")
        // The day after it is still felt.
        assertEquals(Plan.Why.TOO_SOON, Programme.plan(state(follow(state(emptyList()), T0, gear) { 0 }), T0 + DAY, gear).why)
    }

    /** Between two times to the max he stops two or three short of it, and it still goes up. */
    @Test fun theOthersStopShortAndStillGoUp() {
        val s = state((0..2).flatMap { session("me", T0 + 3 * it * DAY, 14) })
        val w = Programme.plan(s, T0 + 9 * DAY).works().filter { !it.max }
        assertTrue(w.isNotEmpty() && w.all { it.goal in 8..13 }, "$w")
        val more = state((0..2).flatMap { session("me", T0 + 3 * it * DAY, 14) } + (3..6).flatMap { k -> val t = T0 + 3 * k * DAY
            listOf(SportRec.Begin(++seq, t, "me", t, Mode.BEAT)) + (0..2).map { i -> SportRec.Did(++seq, t + i, "me", t, set(Exercise.PUSH, i, 10, false, 10)) } })
        assertEquals(4, more.sinceMax(Exercise.PUSH)); assertEquals(0, s.sinceMax(Exercise.PUSH))
    }

    @Test fun recoveredHeTriesOneMoreThanLastTime() {
        val s = state((0..3).flatMap { session("me", T0 + 3 * it * DAY, 12, push = 12) })
        // The push-ups were last to the max a day later: the squats' turn.
        val p = Programme.plan(s, T0 + 12 * DAY - 3_600_000)
        assertEquals(Mode.BEAT, p.mode)
        val l = p.works().last { it.max }
        assertTrue(l.goal == 13 && l.goal in l.range!!, "$l")
        assertTrue(p.works().filter { it.ex == l.ex && !it.max }.all { it.goal in 8..11 })
    }

    @Test fun withoutAPauseItIsLighterAndNothingGoesToTheMax() {
        val s = state(session("me", T0, 12, mode = Mode.TEST) + session("me", T0 + 3 * DAY, 12))
        val p = Programme.plan(s, T0 + 4 * DAY)
        assertEquals(Mode.LIGHT to Plan.Why.TOO_SOON, p.mode to p.why)
        assertTrue(p.works().none { it.max })
    }

    @Test fun lowJumpsMeanTiredEvenAfterTwoDays() {
        val s = state((0..3).flatMap { session("me", T0 + 3 * it * DAY, 12, mode = if (it == 0) Mode.TEST else Mode.BEAT) })
        assertEquals(Mode.BEAT, Programme.plan(s, T0 + 12 * DAY, jumpMm = 296).mode)
        assertEquals(Plan.Why.TIRED, Programme.plan(s, T0 + 12 * DAY, jumpMm = 265).why)
    }

    @Test fun breaksAskForLess() {
        val s = state((0..3).flatMap { session("me", T0 + 3 * it * DAY, 16) })
        fun at(d: Int) = Programme.plan(s, T0 + (9 + d) * DAY)
        assertEquals(Mode.SAME, at(9).mode)
        assertEquals(1, at(9).works().filter { it.max && it.side == 0 }.size)
        // After two weeks: less, and nothing to the max on the first day back.
        val back = at(16)
        assertEquals(Mode.BACK, back.mode)
        assertNull(back.toMax)
        assertTrue(back.last(Exercise.SQUAT).goal in 11..13, "${back.last(Exercise.SQUAT)}")
        // After a month: as if new, from what is known.
        val long = at(40)
        assertEquals(Mode.START to Plan.Why.LONG_AWAY, long.mode to long.why)
        assertTrue(long.toMax == null && long.works().all { it.goal in 3..9 }, "${long.works()}")
        val next = state((0..3).flatMap { session("me", T0 + 3 * it * DAY, 16) } + follow(s, T0 + 49 * DAY, Gear()) { 0 })
        assertEquals(Mode.START, Programme.plan(next, T0 + 52 * DAY).mode)
    }

    @Test fun tooEasyGetsAWeight() {
        val recs = ArrayList<SportRec>()
        for (i in 0..6) recs += session("me", T0 + i * 7 * DAY / 3, 21 + i / 2)
        val s = state(recs)
        val l = Programme.level(s, Group.LEGS, gear)
        assertTrue(l.ex == Exercise.GOBLET && l.kg in 8f..16f, "$l")
        // Without weights: the next kind of squat is the split one, on both feet.
        assertEquals(Exercise.SPLIT, Programme.level(s, Group.LEGS, Gear()).ex)
        assertEquals(Level(Exercise.PUSH), Programme.level(s, Group.PUSH, gear))
    }

    /** Someone who gets stronger lifts more kilograms, step by step, and stays between about 6 and 20 repetitions. */
    @Test fun theWeightFollowsTheStrength() {
        val rnd = Random(5)
        var can = 26f // the most he moves once in a row, both hands together
        val recs = ArrayList<SportRec>(); var t = T0; val kgs = ArrayList<Float>(); val reps = ArrayList<Int>()
        for (k in 0..29) {
            val s = state(recs)
            val p = Programme.plan(s, t, Gear(hand = Gear.parse("2-20/2")))
            val w = p.works().filter { it.ex == Exercise.ROW }.let { l -> l.firstOrNull { it.max } ?: l.last() }
            var did = if (!w.max) w.goal else (30 * (can / w.kg - 1) * (if (w.index == 0) 1f else 0.85f) + rnd.nextGaussian().toFloat() * 0.8f).roundToInt().coerceIn(1, Programme.STOP_AT)
            recs += SportRec.Begin(++seq, t, "me", t, p.mode)
            recs += SportRec.Did(++seq, t + 1000, "me", t, set(Exercise.ROW, w.index, w.goal, w.max, did, w.kg))
            recs += SportRec.End(++seq, t + 2000, "me", t, 7, 600_000)
            kgs += w.kg; reps += did
            can += 0.25f; t += 7 * DAY / 3
        }
        println("sport: rows over ten weeks, kg $kgs, repetitions $reps")
        assertTrue(kgs.last() > kgs[3] && kgs.zipWithNext().all { (a, b) -> b <= a * Programme.RAISE + 0.01f }, "$kgs")
        assertTrue(reps.drop(4).all { it in 5..22 }, "$reps")
    }

    /** Owner 2026-12-23: the exercise he picks on the wall comes first, the others after it in their order, nothing lost. */
    @Test fun theExerciseHePicksComesFirst() {
        val p = Programme.plan(state(emptyList()), T0, gear)
        val q = p.from(Group.PULL)
        val works = q.steps.filterIsInstance<Step.Work>()
        assertTrue(q.steps.first() is Step.Jumps && works.first().ex.group == Group.PULL)
        assertEquals(works.indexOfLast { it.ex.group == Group.PULL } + 1, works.count { it.ex.group == Group.PULL })
        assertEquals(p.steps.filter { it !is Step.Work || it.ex.group != Group.PULL }, q.steps.filter { it !is Step.Work || it.ex.group != Group.PULL })
        assertEquals(p.steps.size, q.steps.size)
        assertEquals(p.steps, p.from(null).steps)
        val kid = Programme.play(1)
        assertEquals(kid.steps, kid.playFrom(Exercise.JUMP).steps)
        val squats = kid.playFrom(Exercise.SQUAT).steps
        assertTrue((squats.first() as Step.Work).ex == Exercise.SQUAT && squats.count { it is Step.Work } == 2 && squats.any { it is Step.Jumps })
    }

    /** The owner's barbell has one weight, 25 kg: once it is too light the dumbbells go on from there, and it never comes back. */
    @Test fun aBarbellOfOneWeightHandsOverToTheDumbbells() {
        val own = Gear(hand = Gear.parse("2.5-22.5/1, 24"), bar = listOf(25f), vest = listOf(10f), band = true, adjust = true)
        val rnd = Random(7); var can = 36f; var t = T0
        val recs = ArrayList<SportRec>(); val did = ArrayList<Pair<Level, Int>>()
        for (k in 0..29) {
            val p = Programme.plan(state(recs), t, own)
            val w = p.works().filter { it.ex.group == Group.PULL }.let { l -> l.firstOrNull { it.max } ?: l.last() }
            val n = if (!w.max) w.goal else (30 * (can / w.kg - 1) * (if (w.index == 0) 1f else 0.85f) + rnd.nextGaussian().toFloat() * 0.8f).roundToInt().coerceIn(1, Programme.STOP_AT)
            recs += SportRec.Begin(++seq, t, "me", t, p.mode); recs += SportRec.Did(++seq, t + 1000, "me", t, set(w.ex, w.index, w.goal, w.max, n, w.kg)); recs += SportRec.End(++seq, t + 2000, "me", t, 7, 600_000)
            did += w.level to n; can += 0.6f; t += 7 * DAY / 3
        }
        println("sport: his rows over ten weeks ${did.map { (l, n) -> "${l.text()} x$n" }}")
        assertEquals(Level(Exercise.ROW_BAR, 25f), did.first().first)
        val from = did.indexOfFirst { it.first.ex == Exercise.ROW }
        assertTrue(from in 1..15 && did.drop(from).all { it.first.ex == Exercise.ROW && it.first.kg > 25f }, "$did")
        assertTrue(did.drop(3).all { it.second in 5..22 }, "$did")
        // By hand on the wall too, and at the end of the dumbbells there is nothing more.
        assertEquals(Level(Exercise.ROW, 27f), Programme.heavier(Level(Exercise.ROW_BAR, 25f), own))
        assertEquals(Level(Exercise.ROW, 23f), Programme.lighter(Level(Exercise.ROW_BAR, 25f), own))
        assertEquals(null, Programme.heavier(Level(Exercise.ROW, 48f), own))
    }

    /** The owner's dumbbells are one adjustable pair: they are set once for each exercise, not before every set. */
    @Test fun oneAdjustablePairIsNotSetBeforeEverySet() {
        fun changes(g: Gear): Int {
            val w = Programme.plan(state(emptyList()), T0, g).works().filter { it.ex.hands }
            assertTrue(w.map { it.ex }.distinct().size >= 2, "$w")
            return w.zipWithNext().count { (a, b) -> a.level.each != b.level.each }
        }
        val own = Gear(hand = Gear.parse("2-24/2"), vest = listOf(10f), band = true)
        assertTrue(changes(own) > 2)
        assertEquals(1, changes(own.copy(adjust = true)))
        // A vest goes on once and comes off once; two exercises with nothing to change still take turns.
        assertTrue(own.clash(Level(Exercise.GOBLET, 10f), Level(Exercise.PUSH, 10f)))
        assertTrue(!own.copy(adjust = true).clash(Level(Exercise.GOBLET, 10f), Level(Exercise.PUSH)))
    }

    /** Push-ups with his feet up and the vest, twenty of them: there is nothing heavier, so it is said. */
    @Test fun aVestThatIsTooLightIsSaid() {
        val own = Gear(hand = Gear.parse("2-24/2"), vest = listOf(10f), adjust = true)
        fun after(reps: Int) = state((0..3).flatMap { k -> val t = T0 + k * 3 * DAY
            listOf(SportRec.Begin(++seq, t, "me", t, Mode.BEAT), SportRec.Did(++seq, t + 1, "me", t, set(Exercise.PUSH_FEET_UP, 2, reps, true, reps, 10f)), SportRec.End(++seq, t + 2, "me", t, 7, 1)) })
        val at = Level(Exercise.PUSH_FEET_UP, 10f)
        assertTrue(Programme.outgrown(after(20), at, own)); assertTrue(!Programme.outgrown(after(10), at, own))
        assertTrue(!Programme.outgrown(after(20), at, own.copy(vest = listOf(10f, 14f))))
    }

    /** Every third time to the max it comes first, and a known weight is not lifted so cold; the warm-up teaches nothing. */
    @Test fun aWarmUpComesBeforeAFreshMaxWithWeights() {
        val recs = (0..4).flatMap { k -> val t = T0 + k * 7 * DAY / 3
            listOf(SportRec.Begin(++seq, t, "me", t, if (k == 0) Mode.TEST else Mode.BEAT), SportRec.Did(++seq, t + 1, "me", t, set(Exercise.ROW, 2, 10, true, 10, 20f)), SportRec.End(++seq, t + 2, "me", t, 7, 1)) }
        val p = Programme.plan(state(recs), T0 + 12 * DAY, gear.copy(bar = emptyList()))
        assertEquals(Exercise.ROW, p.toMax)
        val w = p.works().filter { it.ex == Exercise.ROW }
        assertTrue(w[0].index == -1 && w[0].kg == 12f && !w[0].max && w[1].max && w[1].kg == 20f, "$w")
        val s = state(recs + SportRec.Did(++seq, T0 + 12 * DAY, "me", T0 + 12 * DAY, set(Exercise.ROW, -1, 6, false, 5, 12f)))
        assertEquals(20f, s.rung[Group.PULL]!!.kg)
    }

    @Test fun aFirstWeightThatIsFarOffIsChangedForTheNextSet() {
        val was = Level(Exercise.ROW, 12f)
        val up = assertNotNull(Programme.refit(was, 28f, gear))
        assertTrue(up.kg in 14f..18f, "$up")
        assertNull(Programme.refit(was, 13f, gear))
        assertTrue(assertNotNull(Programme.refit(Level(Exercise.ROW, 20f), 3f, gear)).kg < 20f)
        val steps = Programme.plan(state(emptyList()), T0, Gear(hand = gear.hand)).steps
        val at = steps.indexOfFirst { it is Step.Work && it.ex == Exercise.ROW }
        val new = Programme.refitted(steps, at, was, up, 28f).filterIsInstance<Step.Work>().filter { it.ex == Exercise.ROW }
        assertTrue(new.first().kg == 12f && new.drop(1).all { it.kg == up.kg && it.goal in 6..14 }, "$new")
    }

    @Test fun twoVeryHardSessionsTakeASetAway() {
        fun s(e: Int) = state(session("me", T0, 12, mode = Mode.TEST, effort = 7) + (1..4).flatMap { session("me", T0 + 3 * it * DAY, 12, effort = e) })
        assertEquals(Programme.sets(s(7)) - 1, Programme.sets(s(10)))
        assertEquals(Programme.sets(s(7)) + 1, Programme.sets(s(3)))
    }

    /** The wall stopped the set early and saw how much was left: that counts, nobody has to say it. */
    @Test fun whatTheSpeedSawLeftRaisesTheEstimate() {
        fun one(cut: Boolean, can: Float): Float {
            val a = Athlete(Random(9), 0.46f)
            val recs = (0..3).flatMap { k ->
                val t = T0 + 3 * k * DAY
                listOf(SportRec.Begin(++seq, t, "me", t, Mode.BEAT), SportRec.Did(++seq, t, "me", t, DoneSet(Exercise.GOBLET, 10f, 2, 0, 0, true, 10, cut = cut, detail = a.speeds(can, 10).map { RepSum(100, 700, it) })))
            }
            return state(recs).reps(Exercise.GOBLET, 10f)
        }
        val spent = one(true, 10.5f); val fresh = one(true, 16f)
        assertTrue(spent in 9.5f..12.5f && fresh in 13f..19f, "$spent $fresh")
        // He was asked for all he could and stopped himself: mostly believed.
        assertTrue(one(false, 16f) <= 12.1f)
    }

    @Test fun aRecordIsMoreRepetitionsOrMoreKilograms() {
        val s = state(session("me", T0, 12) + SportRec.Did(++seq, T0 + 1, "me", T0, set(Exercise.ROW, 0, 0, true, 12, 20f)))
        assertTrue(s.record(set(Exercise.SQUAT, 2, 0, true, 13)) && !s.record(set(Exercise.SQUAT, 2, 0, true, 12)))
        assertTrue(s.record(set(Exercise.ROW, 2, 0, true, 6, 24f)))
        assertFalse(s.record(set(Exercise.ROW, 2, 0, true, 12, 16f)))
        // The first time ever is no record.
        assertFalse(s.record(set(Exercise.CURL, 2, 0, true, 12, 16f)))
    }

    @Test fun nobodysTrainingMixesAndAWrongOneCanBeMovedOrDeleted() {
        val mine = session("me", T0, 12, mode = Mode.TEST)
        val kids = session("kid1", T0 + DAY, 30, mode = Mode.PLAY)
        val both = state(mine + kids)
        assertEquals(1, both.sessions.size)
        assertEquals(12, both.best(Level(Exercise.SQUAT)))
        // The child's was really mine: moved; then deleted.
        val moved = mine + kids + SportRec.Move(++seq, T0 + 2 * DAY, "kid1", T0 + DAY, "me")
        assertEquals(2, state(moved).sessions.size)
        assertNull(SportState.rebuild(moved)["kid1"])
        val gone = moved + SportRec.Move(++seq, T0 + 3 * DAY, "kid1", T0 + DAY, Who.GUEST)
        assertEquals(1, state(gone).sessions.size)
    }

    @Test fun theLogReadsBackTheSame() {
        val d = DoneSet(Exercise.SPLIT, 15f, 2, 1, 11, true, 12, false, true, listOf(RepSum(97, 710, 88), RepSum(104, 900, 61)))
        val all = session("me", T0, 12) + SportRec.Did(99, T0, "me", T0, d) + SportRec.Did(100, T0, "me", T0, d.copy(detail = emptyList(), byHand = true, kg = 7.5f)) +
            SportRec.Pick(101, T0, "me", T0, Level(Exercise.ROW, 25f)) + SportRec.Move(102, T0, "me", T0, "-")
        for (r in all) assertEquals(r, SportRec.decode(SportRec.encode(r)), SportRec.encode(r))
        assertNull(SportRec.decode("Z\t1\t2\tme\t3\tnew"))
        assertNull(SportRec.decode("S\t1\t2\tme"))
    }

    /**
     * A made-up person who grows, tires, has good and bad days: the day's range must hold what he does about as often
     * as it promises (two days of three), and the estimate must follow him.
     */
    @Test fun theRangeKeepsItsPromiseForAMadeUpPerson() {
        var inside = 0; var all = 0; var off = 0.0
        for (seed in 1..40) {
            val rnd = Random(seed.toLong())
            var can = 8.0 + rnd.nextInt(7) // the last set to the max
            val grow = 0.05 + 0.15 * rnd.nextDouble()
            val recs = ArrayList<SportRec>()
            var t = T0
            recs += session("me", t, (can / 0.85).roundToInt(), mode = Mode.TEST)
            for (k in 1..16) {
                t += (2 + rnd.nextInt(3)) * DAY
                can += grow
                val s = state(recs)
                val p = Programme.plan(s, t)
                val w = p.works().firstOrNull { it.ex == Exercise.SQUAT && it.max }
                val test = w?.index == 0
                val did = ((can + rnd.nextGaussian() * 0.8) / if (test) 0.85 else 1.0).roundToInt()
                if (w == null) { recs += follow(s, t, Gear()) { 12 }; continue }
                if (k >= 3) { all++; if (did in w.range!!) inside++; off += abs(s.reps(Exercise.SQUAT) - can) }
                recs += session("me", t, did, mode = if (test) Mode.TEST else p.mode)
            }
        }
        val share = inside / all.toDouble()
        assertTrue(share in 0.62..0.93, "in the range $share of $all")
        assertTrue(off / all < 1.2, "off by ${off / all}")
        println("sport: range held $share of $all, off by %.2f repetitions".format(off / all))
    }

    @Test fun theOutlookNeedsDataAndStaysARange() {
        val lv = Level(Exercise.SQUAT)
        val few = state(session("me", T0, 12) + session("me", T0 + 3 * DAY, 13))
        assertNull(few.outlook(lv, 2f, T0 + 4 * DAY))
        val s = state((0..7).flatMap { session("me", T0 + it * 7 * DAY / 3, 12 + it / 2) })
        val o = assertNotNull(s.outlook(lv, 2f, T0 + 18 * DAY))
        assertTrue(o.first in 13..15 && o.last in 16..19, "$o")
    }

    // ---- whom it follows ---------------------------------------------------------------------------

    private class Room(val f: Follower) {
        var t = 1000L
        /** [secs] of these bodies standing still; the last one followed. */
        fun see(secs: Double, vararg b: Follower.Body): Int? { var id: Int? = null; repeat((secs * 30).toInt()) { t += 33; id = f.move(b.toList(), t)?.id }; return id }
    }
    private fun man(id: Int, x: Float = 0f, z: Float = 3f) = Follower.Body(id, x, 1.65f, z, true)
    private fun child(id: Int, x: Float = 0f, z: Float = 3f) = Follower.Body(id, x, 1.03f, z, true)

    /** The owner's first test, 2026-12-23: chosen from under the camera, where half of him is seen; then he comes to the wall. */
    @Test fun chosenFromUnderTheCameraThenAtTheWall() {
        val r = Room(Follower())
        assertEquals(1, r.see(3.0, Follower.Body(1, -0.85f, 1.37f, 1.4f, false)))
        assertTrue(r.f.statureCm.isNaN())
        r.f.choose()
        r.f.strict = true
        r.see(2.0)
        assertEquals(2, r.see(0.1, man(2)))
        assertEquals(2, r.see(5.0, man(2)))
        assertEquals(173f, r.f.chosenCm, 2f)
        // And when nobody had ever been seen.
        val q = Room(Follower().also { it.choose() })
        q.see(1.0)
        assertEquals(7, q.see(0.2, man(7, x = -1.5f)))
    }

    /** First seen bent over something: standing up he is still himself, also after he has gone out and come back. */
    @Test fun firstSeenBentThenStanding() {
        val r = Room(Follower().also { it.choose() })
        r.see(1.0, Follower.Body(1, -0.8f, 1.2f, 2f, true))
        assertEquals(128f, r.f.chosenCm, 2f)
        r.f.strict = true
        assertEquals(1, r.see(2.0, man(1)))
        assertEquals(173f, r.f.chosenCm, 2f)
        val q = Room(Follower().also { it.choose() })
        q.see(1.0, Follower.Body(1, -0.8f, 1.2f, 2f, true))
        q.see(5.0)
        assertEquals(2, q.see(2.0, man(2)))
        assertTrue(!q.f.stranger)
    }

    /** From the owner's recording, 2026-12-23: crouching and jumping the tracker calls him 1, 2, 1, 2..., and 2 looks 1.47 m tall. */
    @Test fun aNewNumberWhereHeWasIsStillHim() {
        val r = Room(Follower())
        r.see(2.0, man(1)); r.f.choose(); r.f.strict = true
        for (k in 0..5) {
            assertEquals(2, r.see(1.6, Follower.Body(2, -0.06f, 1.39f, 3.1f, true)))
            assertEquals(1, r.see(0.5, man(1)))
        }
        assertTrue(!r.f.stranger && r.f.chosenCm > 170f)
        // A child who was beside him and steps where he was is still the child.
        r.see(1.0, man(1), child(5, x = 1.2f)); r.see(0.2, man(1), child(5, x = 0.8f))
        assertEquals(null, r.see(1.0, child(5, x = 0.1f)))
    }

    /** Twice he was told somebody else was there, 2026-12-23: a grown-up alone who looks small is him; a smaller brother is not his brother. */
    @Test fun aManWhoLooksSmallIsStillHim() {
        val r = Room(Follower().also { it.choose(174f); it.strict = true })
        assertEquals(1, r.see(3.0, Follower.Body(1, 0f, 1.39f, 3f, true)))
        assertTrue(!r.f.stranger)
        val p = Room(Follower().also { it.choose(158f); it.strict = true })
        assertEquals(1, p.see(3.0, man(1)))
        val q = Room(Follower().also { it.choose(125f); it.strict = true })
        assertEquals(null, q.see(3.0, Follower.Body(1, 0f, 1.02f, 3f, true)))
        assertTrue(q.f.stranger)
    }

    @Test fun aChildIsNeverTakenForHim() {
        val r = Room(Follower())
        r.see(2.0, man(1)); r.f.choose(); r.f.strict = true
        assertEquals(1, r.see(2.0, man(1), child(2, z = 3.5f)))
        // He goes out; the child alone is a stranger, and is said to be.
        assertEquals(null, r.see(4.0, child(2, z = 3.5f)))
        assertTrue(r.f.stranger)
        assertEquals(3, r.see(1.0, child(2, z = 3.5f), man(3, x = 1f)))
        assertTrue(!r.f.stranger)
    }

    /** The father picks the son's name: it says so, and OK takes him. */
    @Test fun someoneElseIsSaidAndMayBeTaken() {
        val r = Room(Follower())
        r.see(2.0, man(1)); r.f.choose(110f)
        assertEquals(null, r.see(3.0, man(1)))
        assertTrue(r.f.stranger)
        r.f.accept()
        assertEquals(1, r.see(2.0, man(1)))
        assertTrue(!r.f.stranger)
    }
}
