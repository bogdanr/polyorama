package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.body.Lanes
import io.github.bogdanr.polyorama.core.learn.body.Line
import io.github.bogdanr.polyorama.core.learn.body.Reach
import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.ZoneId
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LearnTest {
    private val zone = ZoneId.of("Europe/Bucharest")
    private val day = 86_400_000L
    private val t0 = 1_793_600_000_000L // 2026-11-02

    // --- Round: a point only for a right first try (owner, 2026-11-02) ---

    @Test fun allRightFillsEveryDot() {
        val r = Round(8, redo = true)
        repeat(8) {
            assertEquals(Attempt.FIRST, r.attempt)
            assertEquals(Round.Outcome.POINT, r.answer(true))
            r.advance()
        }
        assertTrue(r.done)
        assertEquals(8, r.points)
        assertEquals(8, r.steps)
        assertTrue(r.learned.isEmpty() && r.later.isEmpty())
    }

    @Test fun aWrongAnswerNeverGetsThePoint() {
        val r = Round(8, redo = true)
        assertEquals(Round.Outcome.MODEL, r.answer(false))
        assertEquals(Round.Mark.MISS, r.mark(0))
        assertTrue(r.advance())
        // "Acum tu!": the same item at once, the cards moved, never a point.
        assertEquals(0, r.step.item)
        assertEquals(Attempt.AGAIN, r.attempt)
        assertEquals(1, r.shift)
        assertEquals(Round.Outcome.RIGHT_AGAIN, r.answer(true))
        assertEquals(Round.Mark.MISS, r.mark(0))
        r.advance()
        // Three other items, then the retest.
        for (k in 1..3) {
            assertEquals(k, r.step.item)
            assertEquals(Round.Outcome.POINT, r.answer(true))
            r.advance()
        }
        assertEquals(0, r.step.item)
        assertTrue(r.step.retest)
        assertEquals(Attempt.RETEST, r.attempt)
        assertEquals(2, r.shift)
        assertEquals(Round.Outcome.LEARNED, r.answer(true))
        assertEquals(Round.Mark.MISS, r.mark(0))
        r.advance()
        while (!r.done) { r.answer(true); r.advance() }
        assertEquals(7, r.points)
        assertEquals(listOf(0), r.learned)
        assertTrue(r.later.isEmpty())
        assertEquals(9, r.steps)
    }

    @Test fun stillWrongAfterTheModelMovesOnWithoutALoop() {
        val r = Round(8, redo = true)
        r.answer(false); r.advance()
        assertEquals(Round.Outcome.SHOWN, r.answer(false))
        assertTrue(r.advance())
        assertEquals(1, r.step.item)
        assertEquals(Attempt.FIRST, r.attempt)
    }

    @Test fun aMissNearTheEndWaitsForNextTime() {
        val r = Round(4, redo = true)
        repeat(2) { r.answer(true); r.advance() }
        // Item 2: only one item left after it, too close for a retest.
        r.answer(false); r.advance(); r.answer(true); r.advance()
        r.answer(true); r.advance()
        assertTrue(r.done)
        assertEquals(listOf(2), r.later)
        assertEquals(3, r.points)
        assertEquals(4, r.steps)
    }

    @Test fun aMissedRetestComesBackNextTime() {
        val r = Round(8, redo = false)
        r.answer(false); r.advance() // Drumul: no redo, straight on
        assertEquals(1, r.step.item)
        repeat(3) { r.answer(true); r.advance() }
        assertTrue(r.step.retest)
        assertEquals(Round.Outcome.MODEL, r.answer(false))
        r.advance()
        assertFalse(r.step.retest)
        while (!r.done) { r.answer(true); r.advance() }
        assertEquals(listOf(0), r.later)
        assertEquals(7, r.points)
    }

    @Test fun theRightCardMovesOnEveryRetry() {
        val items = MathFacts.candidates(MathSkill.ADD20, Rng(1))
        for (it in items) {
            val at = (0..2).map { s -> it.shown(s).indexOf(it.answer) }
            assertEquals(3, at.toSet().size, it.key)
        }
    }

    // --- Elo ---

    @Test fun eloScoreAndExpectation() {
        assertEquals(0.0, Elo.score(true, 20_000, 20_000))
        assertEquals(0.5, Elo.score(true, 10_000, 20_000), 1e-9)
        assertEquals(-0.9, Elo.score(false, 2_000, 20_000), 1e-9)
        assertEquals(0.0, Elo.expected(0.0), 1e-12)
        var prev = -1.0
        for (k in -40..40) {
            val e = Elo.expected(k / 10.0)
            assertTrue(e > prev && abs(e) < 1)
            prev = e
        }
        // Continuous through the series/closed-form switch.
        assertEquals(Elo.expected(0.00099), Elo.expected(0.00101), 1e-5)
        assertEquals(0.8, Elo.pRight(Elo.TARGET_DELTA), 1e-12)
    }

    @Test fun eloFindsALearnersLevel() {
        // Unbiased, and within ~0.23 logits (±4-5 % of P around 0.8) after 150 answers: enough to pick items.
        val err = (1L..20L).map { seed ->
            val rnd = Random(seed)
            val trueTheta = 1.0
            val child = Elo.Rating(Elo.TARGET_DELTA)
            val est = ArrayList<Double>()
            repeat(150) { k ->
                val beta = rnd.nextGaussian() * 0.6 - 0.3
                val item = Elo.Rating(beta, n = 40)
                val (ok, rt) = simulate(trueTheta - beta, 15_000, rnd)
                Elo.update(child, item, ok, rt, 15_000)
                if (k >= 100) est += child.value
            }
            est.average() - trueTheta
        }
        val bias = err.average()
        val rmse = kotlin.math.sqrt(err.map { it * it }.average())
        assertTrue(abs(bias) < 0.1 && rmse < 0.3, "bias $bias, rmse $rmse")
    }

    // --- Composer + Progress: success stays near 80 % ---

    @Test fun roundsKeepSuccessNearTarget() {
        for (trueTheta in listOf(0.8, 1.6)) {
            val rnd = Random(7)
            val p = Progress(zone)
            var seq = 0L
            var right = 0
            var total = 0
            for (round in 0 until 40) {
                val now = t0 + round * 3 * 3_600_000L
                val kid = p.kids["k1"]
                val items = Composer.round(MathSkill.MUL, kid, 3, p, Rng(round.toLong()), now)
                assertEquals(Composer.PICK_SIZE, items.size)
                assertEquals(items.size, items.map { it.key }.toSet().size)
                for ((i, it) in items.withIndex()) {
                    val beta = p.beta(it.key, it.beta)
                    val (ok, rt) = simulate(trueTheta - beta, MathSkill.MUL.deadlineMs, rnd)
                    p.add("w", Rec.Ans(++seq, Answer(now + i * 10_000, "k1", "mul", it.key, if (ok) it.answer else "?", ok, rt, MathSkill.MUL.deadlineMs, Attempt.FIRST, Input.REMOTE)))
                    if (round >= 10) { total++; if (ok) right++ }
                }
            }
            val rate = right.toDouble() / total
            assertTrue(rate in 0.72..0.88, "θ $trueTheta: success $rate")
        }
    }

    @Test fun suggestAlternatesTracksAndStartsAtTheGrade() {
        val p = Progress(zone)
        assertEquals(listOf(MathSkill.BOND10, MathSkill.LINE20), Composer.suggest(null, 1))
        assertEquals(listOf(MathSkill.ADDSUB100, MathSkill.LINE1000), Composer.suggest(null, 3))
        p.add("w", Rec.RoundEnd(1, t0, "k", "bond10", 8, 8, true))
        assertEquals(listOf(MathSkill.LINE20, MathSkill.BOND10), Composer.suggest(p.kids["k"], 1))
        p.add("w", Rec.RoundEnd(2, t0 + 1, "k", "line20", 1, 2, false))
        assertEquals(1, p.kids["k"]!!.days.values.single().rounds)
        assertEquals(9, p.kids["k"]!!.days.values.single().points)
        // The third grader's path keeps the times tables.
        assertTrue(MathSkill.MUL in MathSkill.path(3) && MathSkill.DIV in MathSkill.path(4))
        assertFalse(MathSkill.BOND10 in MathSkill.path(3))
    }

    @Test fun owedItemsComeFirstAndReviewsJoinAlegeRounds() {
        val p = Progress(zone)
        var seq = 0L
        // Master bond10 by test-out: 12 right first tries.
        MathFacts.candidates(MathSkill.BOND10, Rng(3)).take(9).forEachIndexed { i, it ->
            p.add("w", Rec.Ans(++seq, Answer(t0 + i * 1000, "k", "bond10", it.key, it.answer, true, 2000, 12_000, Attempt.FIRST, Input.REMOTE)))
        }
        repeat(3) { i -> p.add("w", Rec.Ans(++seq, Answer(t0 + 20_000 + i * 1000, "k", "bond10", "bond10:${i + 1}", "x", true, 2000, 12_000, Attempt.FIRST, Input.REMOTE))) }
        assertTrue(p.kids["k"]!!.skill("bond10")!!.mastered)
        // add10: 7 + 2 missed on the first try and not got since.
        p.add("w", Rec.Ans(++seq, Answer(t0 + 40_000, "k", "add10", "add10:7+2", "8", false, 4000, 12_000, Attempt.FIRST, Input.REMOTE)))
        val now = t0 + 2 * 3_600_000L
        val items = Composer.round(MathSkill.ADD10, p.kids["k"], 1, p, Rng(9), now)
        assertEquals(8, items.size)
        assertTrue(items.any { it.key == "add10:7+2" })
        assertTrue(items.any { it.skill == "bond10" })
        assertEquals("add10", items.first().skill)
        assertEquals("add10", items.last().skill)
    }

    // --- MathFacts ---

    @Test fun everyItemIsRightAndWrittenAsAtSchool() {
        val rng = Rng(11)
        for (skill in MathSkill.entries) {
            val items = MathFacts.candidates(skill, rng, 200)
            assertTrue(items.size >= 9, skill.id)
            for (it in items) {
                assertEquals(skill.id, it.skill)
                assertFalse(Regex("[şţŞŢ]").containsMatchIn(it.how + it.prompt + skill.title), it.key)
                assertFalse(it.prompt.contains('-'), "minus sign in ${it.key}")
                assertTrue(it.how.contains(it.answer.substringBefore(' ')), "how of ${it.key}: ${it.how}")
                val back = assertNotNull(MathFacts.byKey(it.key, Rng(5)), it.key)
                assertEquals(it.answer, back.answer)
                assertEquals(it.prompt, back.prompt)
                if (skill.format == Format.WALK) {
                    val l = assertNotNull(it.line)
                    assertTrue(it.right("${l.target + l.near}") && !it.right("${l.target + l.near + 1}"))
                    continue
                }
                assertEquals(MathFacts.CHOICES, it.choices.size, it.key)
                assertEquals(MathFacts.CHOICES, it.choices.toSet().size, it.key)
                assertTrue(it.answer in it.choices, it.key)
                assertTrue(it.right(it.answer) && it.choices.count { c -> it.right(c) } == 1, it.key)
                assertEquals(value(it.prompt, it.answer), it.answer, it.key)
            }
        }
    }

    @Test fun skillsStayInTheirRanges() {
        val rng = Rng(12)
        fun nums(s: String) = Regex("\\d+").findAll(s).map { it.value.toInt() }.toList()
        for (it in MathFacts.candidates(MathSkill.ADD20, rng)) assertTrue(it.answer.toInt() in 11..18)
        for (it in MathFacts.candidates(MathSkill.SUB20, rng)) {
            val (a, b) = nums(it.prompt)
            assertTrue(a % 10 < b && it.answer.toInt() in 2..9, it.key)
        }
        for (it in MathFacts.candidates(MathSkill.ADDSUB100, rng, 300)) assertTrue(it.answer.toInt() in 1..99, it.key)
        for (it in MathFacts.candidates(MathSkill.ADDSUB1000, rng, 300)) assertTrue(it.answer.toInt() in 10..990, it.key)
        for (it in MathFacts.candidates(MathSkill.DIVREM, rng, 300)) {
            val (a, b) = nums(it.prompt)
            val (q, r) = nums(it.answer)
            assertTrue(r in 1 until b && q * b + r == a && a <= 99, it.key)
        }
        assertEquals("7 + 3 = 10, apoi 10 + 5 = 15", MathFacts.byKey("add20:7+8", rng)!!.how)
        assertEquals("15 − 5 = 10, apoi 10 − 4 = 6", MathFacts.byKey("sub20:15-9", rng)!!.how)
        assertTrue((0L..20L).any { MathFacts.byKey("addsub100:52-17", Rng(it))!!.choices.contains("45") })
        assertNull(MathFacts.byKey("div:55/8", rng))
        assertNull(MathFacts.byKey("nope:1", rng))
    }

    @Test fun theRightCardIsNotGivenAwayByItsSize() {
        for (skill in listOf(MathSkill.ADD20, MathSkill.SUB10, MathSkill.MUL, MathSkill.ADDSUB100)) {
            val ranks = IntArray(MathFacts.CHOICES)
            // A small answer can only be among the smallest cards (no negative cards): the rest must not tell.
            for (seed in 0L until 30L) for (it in MathFacts.candidates(skill, Rng(seed), 40).filter { it.answer.toInt() >= MathFacts.CHOICES - 1 }) {
                ranks[it.choices.map(String::toInt).sorted().indexOf(it.answer.toInt())]++
            }
            val n = ranks.sum().toDouble()
            assertTrue(ranks.all { it / n > 0.6 / MathFacts.CHOICES }, "${skill.id}: smallest to largest ${ranks.toList()}")
        }
    }

    // --- Log + replay ---

    @Test fun logLinesRoundTrip() {
        val recs = listOf(
            Rec.Ans(1, Answer(t0, "c1", "add20", "add20:7+8", "15", true, 2345, 15_000, Attempt.RETEST, Input.KINECT)),
            Rec.Start(2, t0, "c1", "wall"),
            Rec.End(3, t0, "c1", 600_000, 4),
            Rec.RoundEnd(4, t0, "c1", "add20", 7, 9, false),
            Rec.Height(5, t0, "c1", 131),
            Rec.Signal(6, t0, "c1", "first_move", 2100),
        )
        for (r in recs) assertEquals(r, LogCodec.decode(LogCodec.encode(r)))
        assertEquals("a b", (LogCodec.decode(LogCodec.encode(Rec.Start(1, t0, "c1", "a\tb"))) as Rec.Start).source)
        for (bad in listOf("", "# header", "Z\t1\t2\tc", "A\t1\t2\tc1\tadd20", "A\tx\t2\tc1\ta\tb\tc\t1\t1\t1\tf\tr")) assertNull(LogCodec.decode(bad), bad)
    }

    @Test fun replayIsOrderFreeIdempotentAndIncremental() {
        val rnd = Random(3)
        val lines = ArrayList<Pair<String, Rec>>()
        for (w in listOf("unitA.1", "unitB.1")) {
            var seq = 0L
            repeat(120) { k ->
                val t = t0 + k * 47_000L + (if (w == "unitB.1") 13_000 else 0)
                val item = "add20:${2 + rnd.nextInt(8)}+9"
                lines += w to Rec.Ans(++seq, Answer(t, if (k % 3 == 0) "c2" else "c1", "add20", item, "?", rnd.nextInt(10) < 8, 1000L + rnd.nextInt(9000), 15_000,
                    if (k % 7 == 0) Attempt.AGAIN else Attempt.FIRST, Input.REMOTE))
                if (k % 8 == 7) lines += w to Rec.RoundEnd(++seq, t + 1, "c1", "add20", 6, 8, true)
            }
        }
        val full = Progress.rebuild(lines, zone)
        val shuffled = lines.shuffled(Random(9))
        assertEquals(fingerprint(full), fingerprint(Progress.rebuild(shuffled, zone)))
        assertEquals(fingerprint(full), fingerprint(Progress.rebuild(lines + lines.take(50), zone)))
        // In order, one at a time, equals the full rebuild; a duplicate is a no-op; an older line asks for a rebuild.
        val inc = Progress(zone)
        for ((w, r) in lines.sortedWith(Progress.ORDER)) assertEquals(Progress.Added.OK, inc.add(w, r))
        assertEquals(fingerprint(full), fingerprint(inc))
        val (w0, r0) = lines.first()
        assertEquals(Progress.Added.DUP, inc.add(w0, r0))
        assertEquals(Progress.Added.OLDER, inc.add("unitC.1", Rec.Start(1, t0, "c1", "wall")))
    }

    @Test fun typingTakesNothingFromTheLessonsTime() {
        val min = 60_000L
        val a = "unitA.1"; val b = "unitB.1"
        val lines = listOf(
            // A Tastez session from before its sessions were marked: known by its round.
            a to Rec.Start(1, t0, "c1", "wall"),
            a to Rec.RoundEnd(2, t0 + 20 * min, "c1", "typing", 18, 20, true),
            a to Rec.End(3, t0 + 26 * min, "c1", 26 * min, 1),
            // A marked one, opened and left without a round, while a lesson runs on another wall.
            a to Rec.Start(4, t0 + 30 * min, "c1", "typing-wall"),
            b to Rec.Start(1, t0 + 31 * min, "c1", "wall"),
            b to Rec.RoundEnd(2, t0 + 36 * min, "c1", "tab3", 8, 8, true),
            a to Rec.End(5, t0 + 37 * min, "c1", 7 * min, 0),
            b to Rec.End(3, t0 + 40 * min, "c1", 9 * min, 1),
        )
        val p = Progress.rebuild(lines, zone)
        val d = p.kids["c1"]!!.days[p.dayOf(t0)]!!
        assertEquals(42 * min, d.activeMs)
        assertEquals(33 * min, d.typingMs)
        assertEquals(9 * min, d.lessonMs)
        // The next session on the same wall is a lesson again.
        p.add(a, Rec.Start(6, t0 + 50 * min, "c1", "wall"))
        p.add(a, Rec.End(7, t0 + 55 * min, "c1", 5 * min, 0))
        assertEquals(14 * min, d.lessonMs)
    }

    @Test fun aRedoNeverMovesTheRatingsAndMasteryNeedsTwoDays() {
        val p = Progress(zone)
        var seq = 0L
        p.add("w", Rec.Ans(++seq, Answer(t0, "c", "mul", "mul:7x8", "54", false, 3000, 15_000, Attempt.FIRST, Input.REMOTE)))
        val theta = p.kids["c"]!!.skill("mul")!!.theta.value
        val beta = p.items["mul:7x8"]!!.value
        p.add("w", Rec.Ans(++seq, Answer(t0 + 5000, "c", "mul", "mul:7x8", "56", true, 1500, 15_000, Attempt.AGAIN, Input.REMOTE)))
        assertEquals(theta, p.kids["c"]!!.skill("mul")!!.theta.value)
        assertEquals(beta, p.items["mul:7x8"]!!.value)
        assertTrue("mul:7x8" in p.kids["c"]!!.skill("mul")!!.owed)
        p.add("w", Rec.Ans(++seq, Answer(t0 + 60_000, "c", "mul", "mul:7x8", "56", true, 2500, 15_000, Attempt.RETEST, Input.REMOTE)))
        assertFalse("mul:7x8" in p.kids["c"]!!.skill("mul")!!.owed)
        // 25 more first tries, 24 right, all on one day: not mastered (no test-out after the miss, one day only).
        repeat(25) { k ->
            p.add("w", Rec.Ans(++seq, Answer(t0 + 120_000 + k * 1000, "c", "mul", "mul:${2 + k % 9}x3", "x", k != 4, 2000, 15_000, Attempt.FIRST, Input.REMOTE)))
        }
        assertFalse(p.kids["c"]!!.skill("mul")!!.mastered)
        repeat(5) { k ->
            p.add("w", Rec.Ans(++seq, Answer(t0 + day + k * 1000, "c", "mul", "mul:${2 + k}x4", "x", true, 2000, 15_000, Attempt.FIRST, Input.REMOTE)))
        }
        assertTrue(p.kids["c"]!!.skill("mul")!!.mastered)
    }

    // --- Child profile ---

    @Test fun childProfileRoundTrips() {
        val c = Child("abc123", "  Ana   Maria ", 1, 0).let { it.copy(name = Child.cleanName(it.name)!!) }
            .withStature(t0, 124).withStature(t0 + 40 * day, 125)
        assertEquals("Ana Maria", c.name)
        assertEquals(c, Child.decode("abc123", c.encode()))
        assertNull(Child.decode("abc123", "grade=1"))
        assertNull(Child.decode("UPPER", c.encode()))
        // One sample a day, at most twelve.
        var d = c
        repeat(20) { d = d.withStature(t0 + 100 * day + it * day, 126) }
        assertEquals(Child.MAX_STATURE, d.stature.size)
        assertEquals(1, d.withStature(t0 + 100 * day + 19 * day + 3600_000, 127).stature.count { it.tMs / day == (t0 + 119 * day) / day })
    }

    // --- Recogniser ---

    /** 2026-12-23: the walls had saved 150, 112 and 193 cm for a child in the first grade, and 149, 99 and 136 for the one in the third. */
    @Test fun aHeightThatCannotBeTheChildsIsLeftOut() {
        val a = Child("kida", "A", 1, 0); val b = Child("kidb", "B", 3, 1)
        assertEquals(listOf(112), listOf(150, 112, 193).filter { Recogniser.fits(a, it, t0) })
        assertTrue(!Recogniser.fits(b, 99, t0))
        val known = b.withStature(t0, 125)
        assertEquals(listOf(120, 131), listOf(99, 120, 131, 149, 193).filter { Recogniser.fits(known, it, t0) })
        // He grows: a year later he may be taller. A test profile is an adult.
        assertTrue(Recogniser.fits(known, 139, t0 + 365 * day) && !Recogniser.fits(known, 139, t0))
        assertTrue(Recogniser.fits(a.copy(preview = true), 174, t0))
    }

    @Test fun recogniserNeverPicksTheWrongChild() {
        val rnd = Random(4)
        var a = Child("kida", "A", 1, 0)
        var b = Child("kidb", "B", 3, 1)
        var auto = 0
        var wrong = 0
        var asked = 0
        for (dayN in 0 until 540) {
            val now = t0 + dayN * day
            val trueA = 124.0 + 6.5 * dayN / 365.25
            val trueB = 139.0 + 5.5 * dayN / 365.25
            for ((who, h) in listOf("kida" to trueA, "kidb" to trueB)) {
                val g = Recogniser.guess(h + rnd.nextGaussian() * 2.0, listOf(a, b), now)
                when (g.kind) {
                    Recogniser.Kind.AUTO -> { auto++; if (g.best != who) wrong++ }
                    else -> asked++
                }
                // The child confirms (auto or on the two-card screen) about once a month.
                if (dayN % 30 == 0) {
                    val cm = (h + rnd.nextGaussian() * 1.0).toInt()
                    if (who == "kida") a = a.withStature(now, cm) else b = b.withStature(now, cm)
                }
            }
        }
        assertEquals(0, wrong)
        assertTrue(auto >= 0.9 * (auto + asked), "auto $auto of ${auto + asked}")
        val g = Recogniser.guess(178.0, listOf(a, b), t0 + 540 * day)
        assertEquals(Recogniser.Kind.ADULT, g.kind)
        assertEquals(Recogniser.Kind.ASK, Recogniser.guess(131.0, listOf(a, b, Child("kidc", "C", 2, 2)), t0).kind)
    }

    // --- Body: lanes and the line ---

    @Test fun lanesFocusWithoutFlickerAndCommitOnlyOnAJump() {
        val lanes = Lanes(Lanes.even(-0.9f, 0.9f, 3))
        val edge = lanes.run { -0.3f }
        var t = 0L
        val rnd = Random(2)
        lanes.arm(0)
        // Standing on the left edge, 3 cm jitter: one focus, never a change.
        var changes = 0
        var last = -2
        repeat(90) {
            lanes.move(edge + (rnd.nextFloat() - 0.5f) * 0.06f, false, t)
            if (lanes.focus != last) { changes++; last = lanes.focus }
            t += 33
        }
        assertEquals(1, changes)
        // Standing still answers nothing: only a take-off does.
        val f = lanes.focus
        assertEquals(f, lanes.takeoff(t))
        // One commit per question.
        assertEquals(-1, lanes.takeoff(t + 500))
        // A new question needs its own dwell first.
        lanes.arm(t + 600)
        assertEquals(-1, lanes.takeoff(t + 700))
        // Running from the left card to the right one and jumping on arrival: no answer.
        t += 1000
        lanes.arm(t)
        var x = -0.8f
        while (x < 0.7f) { lanes.move(x, false, t); x += 0.08f; t += 33 }
        assertEquals(2, lanes.focus)
        assertEquals(-1, lanes.takeoff(t))
        // Settled there: the jump answers.
        repeat(12) { lanes.move(0.7f, it > 8, t); t += 33 }
        assertTrue(lanes.dip)
        assertEquals(2, lanes.takeoff(t))
    }

    @Test fun lineAnswersWhereTheChildStoodBeforeTheJump() {
        val line = Line(-1.5f, 1.5f, 0, 100)
        assertEquals(0, line.valueAt(-2f))
        assertEquals(50, line.valueAt(0f))
        assertEquals(100, line.valueAt(1.6f))
        assertNull(line.takeoff(1000))
        line.arm(0)
        var t = 0L
        // Walks to 73 (x = 0.69), waits, crouches (the pelvis dips forward a little), jumps.
        var x = -1.0f
        while (x < 0.69f) { line.move(x, t); x += 0.05f; t += 33 }
        repeat(20) { line.move(0.69f, t); t += 33 }
        repeat(3) { line.move(0.72f, t); t += 33 }
        assertEquals(73, line.takeoff(t))
        assertNull(line.takeoff(t + 100))
    }

    // --- helpers ---

    /** A right/wrong answer and a time drawn from the speed-accuracy model at Δ (P(right) = logistic Δ). */
    private fun simulate(delta: Double, deadlineMs: Long, rnd: Random): Pair<Boolean, Long> {
        val ok = rnd.nextDouble() < Elo.pRight(delta)
        // Under the model |S| has density ∝ e^(±|S|Δ); sample it by inversion.
        val sign = if (ok) delta else -delta
        val u = rnd.nextDouble()
        val s = if (abs(sign) < 1e-6) u else Math.log(1 + u * (Math.exp(sign) - 1)) / sign
        return ok to ((1 - s) * deadlineMs).toLong().coerceIn(0, deadlineMs - 1)
    }

    private fun value(prompt: String, answer: String): String {
        val p = prompt.replace('−', '-').replace('×', 'x')
        Regex("(\\d+) \\+ \\? = 10").matchEntire(p)?.let { return "${10 - it.groupValues[1].toInt()}" }
        val m = Regex("(\\d+) ([-+x:]) (\\d+)").matchEntire(p) ?: return answer
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[3].toInt()
        return when (m.groupValues[2]) {
            "+" -> "${a + b}"
            "-" -> "${a - b}"
            "x" -> "${a * b}"
            else -> if (a % b == 0) "${a / b}" else "${a / b} rest ${a % b}"
        }
    }

    private fun fingerprint(p: Progress): String = buildString {
        for (id in p.kids.keys.sorted()) {
            val k = p.kids.getValue(id)
            append(id).append(':')
            for ((s, st) in k.skills.toSortedMap()) append("$s/${"%.9f".format(st.theta.value)}/${st.firstTotal}/${st.firstRight}/${st.owed.sorted()}/${st.masteredMs};")
            for ((d, dd) in k.days) append("$d/${dd.rounds}/${dd.points}/${dd.firstTotal}/${dd.firstRight};")
        }
        for (key in p.items.keys.sorted()) append(key).append('=').append("%.9f".format(p.items.getValue(key).value)).append(';')
    }

    // ---- Reach: the head touching the card (p4 2026-11-03, a 1.30 m child) ----------------------------

    /** Feeds [y] at 30 fps from [t0] for [ms]; returns the touches' times. */
    private fun Reach.feed(t0: Long, ms: Long, y: (Long) -> Float): List<Long> {
        val out = ArrayList<Long>()
        var t = t0
        while (t < t0 + ms) { if (move(y(t - t0), t)) out += t; t += 33 }
        return out
    }

    @Test fun reachLearnsTheStandingHeadAndTouchesOnTheRecordedJump() {
        val r = Reach()
        val rng = Random(5)
        // Standing, head 1.23 m with 1 cm of noise.
        assertTrue(r.feed(0, 2000) { 1.23f + (rng.nextGaussian() * 0.007).toFloat() }.isEmpty())
        assertEquals(1.23f, r.base, 0.015f)
        // The recorded jump: crouch to 1.17, up to 1.40 in 200 ms, down again.
        val jump = r.feed(2000, 1200) { t -> when {
            t < 300 -> 1.23f - 0.06f * t / 300f
            t < 500 -> 1.17f + 0.23f * (t - 300) / 200f
            t < 700 -> 1.40f - 0.17f * (t - 500) / 200f
            else -> 1.23f
        } }
        assertEquals(1, jump.size, "one touch per jump")
        assertTrue(jump[0] in 2400L..2500L)
        assertEquals(1.23f, r.base, 0.02f)
    }

    @Test fun reachIgnoresCrouchingAndStandingUpTiptoesAndHandsUp() {
        val r = Reach()
        r.feed(0, 2000) { 1.23f }
        // Crouch for 3 s (steady, lower), then stand up again.
        assertTrue(r.feed(2000, 3000) { 0.95f }.isEmpty())
        assertTrue(r.feed(5000, 1500) { t -> if (t < 300) 0.95f + 0.28f * t / 300f else 1.23f }.isEmpty())
        // Tiptoes: 5 cm.
        assertTrue(r.feed(6500, 1500) { t -> if (t in 200..900) 1.28f else 1.23f }.isEmpty())
        // Fidgeting: ±3 cm all the time.
        assertTrue(r.feed(8000, 3000) { t -> 1.23f + 0.03f * kotlin.math.sin(t / 90.0).toFloat() }.isEmpty())
        assertTrue(r.frac < 0.5f)
    }

    @Test fun reachRearmsOnlyAfterComingDownAndStartsAgainForANewChild() {
        val r = Reach()
        r.feed(0, 2000) { 1.23f }
        // Two jumps in a row: two touches; hovering high (a held stretch) only one.
        val two = r.feed(2000, 2000) { t -> if (t % 1000 in 100L..300L) 1.36f else 1.23f }
        assertEquals(2, two.size)
        val held = r.feed(4000, 1000) { t -> if (t in 100..250) 1.36f else if (t < 800) 1.31f else 1.23f }
        assertEquals(1, held.size)
        r.lost()
        assertTrue(r.base.isNaN())
        assertEquals(0f, r.frac)
        // A taller child: a new base, no touch from the change.
        assertTrue(r.feed(6000, 1500) { 1.60f }.isEmpty())
        assertEquals(1.60f, r.base, 0.01f)
    }

    @Test fun lanesAnswerATouchOnlyAfterSettlingUnderTheCard() {
        val lanes = Lanes(Lanes.even(-0.9f, 0.9f, 3))
        lanes.arm(0)
        lanes.move(0.6f, false, 100)
        assertFalse(lanes.ready(300))
        assertEquals(-1, lanes.reach(300), "arriving and jumping at once doesn't answer")
        lanes.move(0.62f, false, 500)
        assertTrue(lanes.ready(500))
        assertEquals(2, lanes.reach(500))
        assertEquals(-1, lanes.reach(900), "one answer per question")
        assertFalse(lanes.ready(900))
    }

    @Test fun lineAnswersATouchWhereTheChildStood() {
        val line = Line(-1.5f, 1.5f, 0, 100)
        line.arm(0)
        assertNull(line.reach(200))
        var t = 0L
        while (t < 1000) { line.move(0.69f, t); t += 33 }
        assertTrue(line.ready(1000))
        assertEquals(73, line.reach(1000))
        assertNull(line.reach(1500))
    }


    // ---- Explain: how long a wrong answer's explanation stays alone on the wall ------------------------

    @Test fun explanationStaysAtLeastFiveSecondsLongerForHarderWaysAndPerGame() {
        val rng = Rng(3)
        val simple = MathFacts.byKey("bond10:7", rng)!!
        val makeTen = MathFacts.byKey("add20:7+8", rng)!!
        assertTrue(Explain.steps(makeTen.how) >= 1, makeTen.how)
        for (f in Format.entries) {
            assertTrue(Explain.ms(f, simple) >= Explain.MIN_MS)
            assertTrue(Explain.ms(f, makeTen) <= Explain.MAX_MS)
        }
        // A two-step way stays longer than a one-line fact, in the same game.
        assertTrue(Explain.ms(Format.PICK, makeTen) >= Explain.ms(Format.PICK, simple) + Explain.PER_STEP_MS)
        // The game matters: reading Alege's way takes longer than seeing Drumul's gap.
        assertTrue(Explain.ms(Format.PICK, simple) > Explain.ms(Format.WALK, simple) || Explain.ms(Format.WALK, simple) == Explain.MIN_MS)
        // A harder item (higher beta) stays longer; never past the cap.
        assertTrue(Explain.ms(Format.PICK, makeTen.copy(beta = 2.0)) > Explain.ms(Format.PICK, makeTen.copy(beta = 0.0)))
        assertEquals(Explain.MAX_MS, Explain.ms(Format.DESK, makeTen.copy(how = "x".repeat(400), beta = 3.0)))
    }


    // --- Pacing (owner 2026-11-04): no ceiling, Drumul near counts, known then fast, a day's fill ---

    private fun ans(t: Long, kid: String, skill: String, item: String, given: String, ok: Boolean, rt: Long = 3000, input: Input = Input.REMOTE) =
        Answer(t, kid, skill, item, given, ok, rt, MathSkill.of(skill)!!.deadlineMs, Attempt.FIRST, input)

    @Test fun drumulCountsANearJumpButMasteryNeedsPrecision() {
        val l = LineSpec(0, 20, 14)
        assertTrue(l.ok(16) && l.ok(12))
        assertFalse(l.ok(17))
        assertEquals(0.1, l.error(16), 1e-9)

        // 12 jumps all 2 off on 0..20 (10 %): right every time, never mastered.
        var seq = 0L
        val p = Progress(zone)
        repeat(24) { i ->
            val t = 2 + i % 16
            p.add("w", Rec.Ans(++seq, ans(t0 + (i / 12) * day + i * 1000L, "k", "line20", "line20:$t", "${t + 2}", true)))
        }
        val s = p.kids["k"]!!.skill("line20")!!
        assertEquals(24, s.firstRight)
        assertFalse(s.mastered)
        // Then precise jumps on a third day: mastered.
        repeat(12) { i ->
            val t = 2 + i
            p.add("w", Rec.Ans(++seq, ans(t0 + 2 * day + i * 1000L, "k", "line20", "line20:$t", "$t", true)))
        }
        assertTrue(s.medianError()!! <= LineSpec.PRECISE_SHARE)
        assertTrue(s.mastered)
    }

    @Test fun aSlowTestOutIsKnownButNotFluentAndDrillsWithoutHoldingTheTrack() {
        var seq = 0L
        val p = Progress(zone)
        MathFacts.candidates(MathSkill.MUL, Rng(1)).take(12).forEachIndexed { i, it ->
            p.add("w", Rec.Ans(++seq, ans(t0 + i * 10_000L, "k", "mul", it.key, it.answer, true, rt = 7000)))
        }
        val kid = p.kids["k"]!!
        val mul = kid.skill("mul")!!
        assertTrue(mul.mastered)
        assertFalse(mul.fluent)
        // The track moves on (multiplication is its own track since 2026-12-12: Tabla înmulțirii).
        assertEquals(MathSkill.ADDSUB100, Composer.current(kid, 3, Format.PICK))
        assertNotEquals(MathSkill.MUL, Composer.current(kid, 3, Format.PICK))
        MathFacts.candidates(MathSkill.DIV, Rng(2)).take(12).forEachIndexed { i, it ->
            p.add("w", Rec.Ans(++seq, ans(t0 + 200_000 + i * 10_000L, "k", "div", it.key, it.answer, true, rt = 2500)))
        }
        assertTrue(kid.skill("div")!!.fluent)
        val r = Composer.round(MathSkill.ADDSUB1000, kid, 3, p, Rng(3), t0 + 2 * day)
        assertEquals(Composer.PICK_SIZE, r.size)
        assertTrue(r.none { it.skill == "mul" }, "the table track teaches it now")
        // A Kinect answer loses its walk: 5.2 s at the wall is a 3.2 s fact.
        repeat(10) { i ->
            val it = MathFacts.candidates(MathSkill.MUL, Rng(4))[i]
            p.add("w", Rec.Ans(++seq, ans(t0 + day + i * 10_000L, "k", "mul", it.key, it.answer, true, rt = 5200, input = Input.KINECT)))
        }
        assertEquals(3200L, mul.medianMs())
        assertTrue(mul.fluent)
    }

    @Test fun aFullDayOfOneSkillMovesTheTrackOnAndThereIsNoCeiling() {
        var seq = 0L
        val p = Progress(zone)
        val today = p.dayOf(t0)
        repeat(Composer.DAY_MAX) { i ->
            val n = 1 + i % 9
            p.add("w", Rec.Ans(++seq, ans(t0 + i * 10_000L, "k", "bond10", "bond10:$n", "${10 - n}", i % 5 != 0)))
        }
        val kid = p.kids["k"]!!
        assertFalse(kid.skill("bond10")!!.mastered)
        assertEquals(MathSkill.ADD10, Composer.current(kid, 1, Format.PICK, today))
        assertEquals(MathSkill.BOND10, Composer.current(kid, 1, Format.PICK, today + 1))
        // A first-grader's path reaches the last skill: nothing above the grade is held back.
        assertEquals(MathSkill.entries.toSet(), MathSkill.path(1).toSet())
    }
}
