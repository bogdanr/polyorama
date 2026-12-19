package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Tabla înmulțirii and "Care metodă?" (owner 2026-12-12). */
class LearnV4Test {
    private val zone = ZoneId.of("Europe/Bucharest")
    private val t0 = 1_793_600_000_000L
    private val day = 86_400_000L
    private var seq = 0L

    private fun ans(p: Progress, skill: String, key: String, ok: Boolean, rt: Long, t: Long, attempt: Attempt = Attempt.FIRST) =
        p.add("w", Rec.Ans(++seq, Answer(t, "k", skill, key, "", ok, rt, 15_000, attempt, Input.REMOTE)))

    // --- Tabla înmulțirii ---

    @Test fun oneLessonForEveryChildAlongTheSamePath() {
        // The same path whatever the grade: tables one at a time, a mixed stage after a few of them.
        assertEquals(TableSkill.path(1), TableSkill.path(4))
        assertEquals(listOf("tab2", "tab3", "tab4", "tabto4", "tab5", "tab10", "tabto5", "tab9", "tab6", "tab8", "tab7", "tabto10"),
            TableSkill.path(1).map { it.id })
        assertEquals(10, TableSkill.T2.facts.size)
        assertEquals(45, TableSkill.UP10.facts.size)
        // The way follows the fact: counting for ×3, derived for ×7 and in the mixed stages.
        assertEquals("Numărăm din 3 în 3: 3, 6, 9, 12. 3 × 4 = 12", Tables.item(TableSkill.T3, 3, 4, Rng(1), intro = true).how)
        assertFalse(Tables.item(TableSkill.T7, 7, 6, Rng(1), intro = true).how.startsWith("Numărăm"))
        assertFalse(Tables.item(TableSkill.UP4, 3, 4, Rng(1), intro = true).how.startsWith("Numărăm"))
        // Quick follows age.
        assertEquals(4700L, Tables.goalFor(0)); assertEquals(4300L, Tables.goalFor(1)); assertEquals(TABLE_FLUENT_MS, Tables.goalFor(5))
        for (s in TableSkill.entries) for (it in Tables.candidates(s, Rng(2))) {
            assertEquals("${it.prompt.substringBefore(' ').toInt() * it.prompt.substringAfterLast(' ').toInt()}", it.answer)
            assertEquals(MathFacts.CHOICES, it.choices.toSet().size, it.key)
            assertEquals(it.key, assertNotNull(Skills.byKey(it.key, Rng(3))).key)
        }
    }

    @Test fun theTableIsItsOwnPartReleasedFromTheStartAndEveryCardIsOnTheSky() {
        val kid = Child("kid1abcd", "Ana", 1, 0)
        val r = Releases.decode(null)
        assertEquals(Release.RELEASED, r.state(Pack.TABLE))
        assertTrue(Pack.TABLE.changeable, "the parent can take it back")
        val sees: (Pack) -> Boolean = { r.sees(kid, it) }
        assertTrue(Track.TABLE in Skills.tracks(1, sees))
        // Every subject a child has, one card each (the sky shows them all).
        val all: (Pack) -> Boolean = { true }
        assertEquals(Skills.tracks(1, all).size, Composer.suggest(null, 1, Long.MIN_VALUE, all, n = 6).size)
        assertEquals(Skills.tracks(3, all).size, Composer.suggest(null, 3, Long.MIN_VALUE, all, n = 6).size)
        assertTrue(Skills.tracks(1, all).size <= 6 && Skills.tracks(3, all).size <= 6)
    }

    @Test fun quickAndAutomaticAreMeasuredAgainstTheChildsGoal() {
        val p = Progress(zone)
        ans(p, "tabto4", "tabto4:7x3", true, 4000, t0)
        val f = p.kids["k"]!!.facts["3x7"]!!
        assertTrue(f.quick(Tables.goalFor(1)), "4 s is quick at 7")
        assertFalse(f.quick(Tables.goalFor(4)), "not at 10")
        assertFalse(f.automatic(Tables.goalFor(1)), "one day is not enough")
        ans(p, "tabto4", "tabto4:3x7", true, 3000, t0 + day)
        assertTrue(f.automatic(Tables.goalFor(1)), "quick on two days for a 7-year-old")
        assertFalse(f.automatic(Tables.goalFor(4)), "only one of them quick for a 10-year-old")
        // Right but slow (7 s, as a child's ×/÷ in November) is neither.
        ans(p, "tabto4", "tabto4:4x8", true, 7000, t0 + day + 1000)
        ans(p, "tabto4", "tabto4:4x8", true, 7000, t0 + 2 * day)
        assertFalse(p.kids["k"]!!.facts["4x8"]!!.automatic(Tables.goalFor(1)))
        // A miss starts it over.
        ans(p, "tabto4", "tabto4:7x3", false, 2000, t0 + 2 * day + 1000)
        assertFalse(f.automatic(Tables.goalFor(4)) || f.quick(Tables.goalFor(4)))
        // Shown first, then answered: not counted.
        ans(p, "tabto4", "tabto4:2x9", true, 1500, t0 + 2 * day + 2000, Attempt.AGAIN)
        assertFalse(p.kids["k"]!!.facts["2x9"]!!.quick(Tables.goalFor(4)))
        // The old Alege answers count for the same facts (an older ×).
        ans(p, "mul", "mul:6x5", true, 2000, t0 + 3 * day + 1000)
        ans(p, "mul", "mul:5x6", true, 2000, t0 + 4 * day)
        assertTrue(p.kids["k"]!!.facts["5x6"]!!.automatic(Tables.goalFor(4)))
    }

    private fun t2(f: Pair<Int, Int>) = "tab2:2x${if (f.first == 2) f.second else f.first}"

    @Test fun aTablePassesOnceEachFactIsQuickAMixedStageOnlyWhenAutomatic() {
        val p = Progress(zone)
        TableSkill.T2.facts.forEachIndexed { i, f -> ans(p, "tab2", t2(f), true, 2000, t0 + i * 1000) }
        assertTrue(p.kids["k"]!!.skill("tab2")!!.mastered, "one table: right and quick, once each")
        TableSkill.UP4.facts.forEachIndexed { i, f -> ans(p, "tabto4", "tabto4:${f.first}x${f.second}", true, 2000, t0 + 100_000 + i * 1000) }
        assertFalse(p.kids["k"]!!.skill("tabto4")!!.mastered, "a mixed stage needs a second day")
        TableSkill.UP4.facts.forEachIndexed { i, f -> ans(p, "tabto4", "tabto4:${f.second}x${f.first}", true, 2000, t0 + day + i * 1000) }
        assertTrue(p.kids["k"]!!.skill("tabto4")!!.mastered)
    }

    @Test fun aChildWhoKnowsItIsAskedStraightAwayOneWhoDoesntIsTaught() {
        // No answers yet: the younger is taught (two new facts shown, then asked the other way), the older asked.
        val young = Tables.round(TableSkill.T3, null, 1, Rng(5))
        assertEquals(2, young.count { it.intro })
        assertTrue(young[0].intro)
        assertTrue(young.filterNot { it.intro }.map { Tables.family(it.key) }.containsAll(young.filter { it.intro }.map { Tables.family(it.key) }), young.map { it.key }.toString())
        val old = Tables.round(TableSkill.T3, null, 4, Rng(5))
        assertEquals(0, old.count { it.intro })
        assertEquals(Composer.PICK_SIZE, old.size)
        // After that, what the child shows decides: all right and quick → asked; a slip → taught again.
        val p = Progress(zone)
        TableSkill.T2.facts.take(6).forEachIndexed { i, f -> ans(p, "tab2", t2(f), true, 2500, t0 + i * 1000) }
        assertEquals(0, Tables.round(TableSkill.T3, p.kids["k"], 1, Rng(6)).count { it.intro }, "a young child who knows it")
        ans(p, "tab2", "tab2:2x7", false, 2500, t0 + 10_000)
        Tables.round(TableSkill.T3, p.kids["k"], 4, Rng(6)).let { r -> assertTrue(r.any { it.intro }, "an older child who slipped: ${r.map { it.key }} ${p.kids["k"]!!.tableRecent}") }
        // A one-table stage asks the missed and the new facts first; what is already quick only fills the round, as review.
        Tables.round(TableSkill.T2, p.kids["k"], 1, Rng(7)).map { it.key }.let { r ->
            assertEquals(listOf("tab2:2x8", "tab2:2x7", "tab2:2x9"), r.take(3), r.toString())
        }
    }

    @Test fun theTableComesFirstEachDayUntilItsStageIsKnown() {
        val all: (Pack) -> Boolean = { true }
        val p = Progress(zone)
        p.add("w", Rec.RoundEnd(++seq, t0, "k", "readwords", 8, 8, true))
        assertEquals(Track.TABLE, Composer.suggest(p.kids["k"], 1, p.dayOf(t0), all).first().track)
        p.add("w", Rec.RoundEnd(++seq, t0 + 1000, "k", "tab2", 4, 4, true))
        assertTrue(Composer.suggest(p.kids["k"], 1, p.dayOf(t0), all).first().track != Track.TABLE, "once a day")
        assertEquals(Track.TABLE, Composer.suggest(p.kids["k"], 1, p.dayOf(t0 + day), all).first().track)
    }

    @Test fun divisionAsksTheFamiliesKnownByMultiplication() {
        val p = Progress(zone)
        for ((i, f) in listOf(2 to 3, 2 to 4, 2 to 5, 3 to 4, 3 to 5, 4 to 5, 2 to 7, 3 to 7).withIndex())
            ans(p, "tabto4", "tabto4:${f.first}x${f.second}", true, 2000, t0 + i * 1000)
        val r = Composer.round(MathSkill.DIV, p.kids["k"], 3, p, Rng(7), t0 + day)
        for (it in r) {
            val c = it.prompt.substringBefore(' ').toInt(); val b = it.prompt.substringAfterLast(' ').toInt()
            val f = minOf(c / b, b) to maxOf(c / b, b)
            assertTrue(p.kids["k"]!!.facts[Tables.factKey(f)] != null, "${it.prompt}: not known by ×")
        }
        assertFalse(p.kids["k"]?.skill("div")?.mastered == true)
    }

    // --- Care metodă? ---

    @Test fun methodItemsAskTheMethodThenItsFirstStep() {
        val all = WordProblems.methods()
        assertEquals(ProblemSkill.entries.size * WordProblems.BANK, all.size)
        for (it in all) {
            val (which, first) = it.steps
            assertTrue(which.wide && !first.wide, it.key)
            assertEquals(ProblemSkill.entries.size, which.choices.toSet().size, it.key)
            assertEquals(WordProblems.METHOD.getValue(it.problem!!.kind), which.answer)
            assertEquals(ProblemSkill.entries.size - 1, which.mistakes.size, it.key)
            assertTrue(which.mistakes.keys.all { k -> k in which.choices && k != which.answer }, it.key)
            assertEquals(it.key, assertNotNull(Skills.byKey(it.key, Rng(1))).key)
        }
        assertEquals(listOf(2, 2, 2, 2), Fading.plan(MethodSkill, null))
    }

    @Test fun aMethodRoundMixesTheFourTypes() {
        val r = Composer.round(MethodSkill, null, 3, Progress(zone), Rng(8), t0)
        assertEquals(4, r.size)
        assertEquals(ProblemSkill.entries.toSet(), r.map { it.problem!!.kind }.toSet())
        assertTrue(Track.METHODS in Skills.tracks(3) { true } && Track.METHODS !in Skills.tracks(1) { true })
    }

    // --- Drumul (owner 2026-12-17: a child guessed on 0..100 and was moved to 0..1000) ---

    private fun jump(p: Progress, skill: String, target: Int, given: Int, t: Long) {
        val l = assertNotNull(Progress.mathLine("$skill:$target"))
        p.add("w", Rec.Ans(++seq, Answer(t, "k", skill, "$skill:$target", "$given", l.ok(given), 6000, 20_000, Attempt.FIRST, Input.REMOTE)))
    }

    @Test fun theLineNeverSkipsARangeThatIsNotKnown() {
        val p = Progress(zone)
        val today = p.dayOf(t0)
        // 0..20 known (a day of precise jumps on the bare line), then a day of 40 jumps on 0..100, many far off.
        repeat(14) { i -> jump(p, "line20", 2 + i, 2 + i, t0 - 2 * day + i * 1000L) }
        repeat(14) { i -> jump(p, "line20", 3 + i, 3 + i, t0 - day + i * 1000L) }
        val kid = p.kids["k"]!!
        assertTrue(kid.skill("line20")!!.mastered)
        repeat(40) { i -> jump(p, "line100", 10 + i * 2, if (i % 3 == 0) 10 + i * 2 + 25 else 10 + i * 2 + 3, t0 + i * 10_000L) }
        assertFalse(kid.skill("line100")!!.mastered)
        assertEquals(MathSkill.LINE100, Composer.current(kid, 1, Format.WALK, today))
        // The day's share is done: Drumul waits behind the other subjects.
        val sky = Composer.suggest(kid, 1, today, n = 6)
        assertTrue(sky.indexOf(MathSkill.LINE100) == sky.size - 1, "$sky")
    }

    @Test fun theLineStartsNumberedAndFadesWithPreciseJumps() {
        val p = Progress(zone)
        jump(p, "line100", 84, 84, t0)
        val s = p.kids["k"]!!.skill("line100")!!
        assertEquals(LineSpec.Support.NUMBERED, s.support)
        jump(p, "line100", 37, 38, t0 + 1000); jump(p, "line100", 62, 60, t0 + 2000)
        assertEquals(LineSpec.Support.MARKED, s.support)
        repeat(3) { jump(p, "line100", 20 + it, 20 + it, t0 + 3000 + it * 1000L) }
        assertEquals(LineSpec.Support.MIDDLE, s.support)
        // Right but not precise: stays; far off: one support back.
        jump(p, "line100", 70, 78, t0 + 7000)
        assertEquals(LineSpec.Support.MIDDLE, s.support)
        jump(p, "line100", 70, 40, t0 + 8000)
        assertEquals(LineSpec.Support.MARKED, s.support)
    }

    @Test fun aLineIsKnownOnlyBare() {
        val p = Progress(zone)
        // A test-out on the numbered line: 12 precise jumps, but the last three are what made it bare.
        repeat(8) { jump(p, "line100", 10 + it * 9, 10 + it * 9, t0 + it * 1000L) }
        val s = p.kids["k"]!!.skill("line100")!!
        assertEquals(LineSpec.Support.MIDDLE, s.support)
        assertFalse(s.mastered)
        repeat(4) { jump(p, "line100", 15 + it * 9, 15 + it * 9, t0 + 10_000 + it * 1000L) }
        assertEquals(LineSpec.Support.BARE, s.support)
        assertTrue(s.mastered)
    }

    @Test fun theWayToANumberIsItsPlaceValue() {
        assertEquals("84 înseamnă 8 zeci și 4 unități: 8 salturi de 10, apoi 4 pași.", MathFacts.lineWay(LineSpec(0, 100, 84)))
        assertEquals("14 înseamnă 1 zece și 4 unități: 1 salt de 10, apoi 4 pași.", MathFacts.lineWay(LineSpec(0, 100, 14)))
        assertEquals("7 înseamnă 7 unități: 7 pași.", MathFacts.lineWay(LineSpec(0, 20, 7)))
        assertEquals("80 înseamnă 8 zeci: 8 salturi de 10.", MathFacts.lineWay(LineSpec(0, 100, 80)))
        assertEquals("370 înseamnă 3 sute și 7 zeci: 3 salturi de 100, apoi 7 salturi de 10.", MathFacts.lineWay(LineSpec(0, 1000, 370)))
        assertEquals("1200 înseamnă 1 mie și 2 sute: 1 salt de 1000, apoi 2 salturi de 100.", MathFacts.lineWay(LineSpec(0, 10_000, 1200)))
        for (s in MathSkill.entries.filter { it.format == Format.WALK }) for (it in MathFacts.candidates(s, Rng(1), 200)) {
            val l = it.line!!
            assertEquals(0, (l.target - l.lo) % l.small, it.key)
            assertTrue(it.how.startsWith("${l.target} înseamnă"), it.how)
        }
    }

    // --- Tabla: retrieval, not counting (owner 2026-12-18: "ca pe o poezie pe care să știi să o zici pe sărite") ---

    @Test fun theCountIsShownOnlyWhenAFactIsMet() {
        assertEquals("Numărăm din 3 în 3: 3, 6, 9, 12. 3 × 4 = 12", Tables.item(TableSkill.T3, 3, 4, Rng(1), intro = true).how)
        val again = Tables.item(TableSkill.T3, 3, 4, Rng(1))
        assertEquals("3 ori 4 fac 12", again.how)
        assertTrue(Tables.recited(again))
        assertFalse(Tables.recited(Tables.item(TableSkill.T3, 3, 4, Rng(1), intro = true)))
        assertEquals("7 ori 8 fac 56", Tables.item(TableSkill.UP10, 7, 8, Rng(1)).how)
    }

    @Test fun theVoiceAnswersAMissedFactSoonAndOthersAfterTheGoal() {
        val p = Progress(zone)
        val goal = Tables.goalFor(3)
        assertEquals(goal + Tables.PROMPT_AFTER_MS, Tables.promptMs(p.kids["k"], "tab3:3x4", goal))
        assertEquals(null, Tables.promptMs(p.kids["k"], "add20:3+4", goal))
        ans(p, "tab3", "tab3:3x4", false, 6000, t0)
        val kid = p.kids["k"]!!
        assertEquals(Tables.PROMPT_SOON_MS, Tables.promptMs(kid, "tab3:4x3", goal))
        ans(p, "tab3", "tab3:3x4", true, 2000, t0 + 1000, Attempt.RETEST)
        assertEquals(goal + Tables.PROMPT_AFTER_MS, Tables.promptMs(kid, "tab3:3x4", goal))
    }

    @Test fun theVoiceWaitsForTheKinectWalk() {
        val p = Progress(zone)
        val goal = Tables.goalFor(3)
        // Known by heart (3.4 s by the remote's measure) and answered on the Kinect: the voice comes after the walk too.
        assertEquals(goal + Tables.PROMPT_AFTER_MS + Progress.KINECT_MOVE_MS, Tables.promptMs(p.kids["k"], "tab2:2x7", goal, kinect = true))
        ans(p, "tab2", "tab2:2x7", false, 6000, t0)
        assertEquals(Tables.PROMPT_SOON_MS + Progress.KINECT_MOVE_MS, Tables.promptMs(p.kids["k"], "tab2:2x7", goal, kinect = true))
        assertEquals(Tables.PROMPT_SOON_MS, Tables.promptMs(p.kids["k"], "tab2:2x7", goal))
    }

    @Test fun anAnswerAfterTheVoiceIsNotKnown() {
        val p = Progress(zone)
        ans(p, "tab3", "tab3:3x4", true, 1500, t0)
        val kid = p.kids["k"]!!
        val f = kid.facts["3x4"]!!
        assertTrue(f.quick(3500))
        ans(p, "tab3", "tab3:3x5", true, 5200, t0 + 1000, Attempt.PROMPTED)
        assertEquals(0, kid.facts["3x5"]!!.streak)
        assertFalse(kid.facts["3x5"]!!.quick(3500))
        assertTrue("tab3:3x5" in kid.skill("tab3")!!.owed)
        assertEquals(-1L, kid.tableRecent.last())
        // In the round: no point, back a few questions later.
        val r = Round(8, redo = true)
        assertEquals(Round.Outcome.PROMPTED, r.answer(true, prompted = true))
        assertEquals(Round.Mark.MISS, r.mark(0))
        assertTrue(r.advance())
        assertEquals(Round.Stage.FIRST, r.stage)
        assertEquals(9, r.steps)
    }

    @Test fun aCountedTableIsSeenInItsTimesAndNotPassed() {
        // A child (×2): ×1 in 7 s, ×3 in 9 s, ×4 in 15 s, ×5 in 31 s. Here: right, under a lax goal, but each step slower.
        val counted = Progress(zone)
        (2..10).forEachIndexed { i, o -> ans(counted, "tab3", "tab3:3x$o", true, 1200L + 400L * o, t0 + i * 1000L) }
        (2..10).forEachIndexed { i, o -> ans(counted, "tab3", "tab3:3x$o", true, 1200L + 400L * o, t0 + day + i * 1000L) }
        val k = counted.kids["k"]!!
        assertTrue(Tables.counting(k, 3))
        assertFalse(Tables.passed(k, TableSkill.T3, 10_000))
        // The voice comes as soon as a retrieved fact would: the third quickest (2.8 s) and a second.
        assertEquals(3800L, Tables.promptMs(k, "tab3:3x9", 10_000))
        // The same answers about as fast whatever the step: retrieved.
        val known = Progress(zone)
        val noise = listOf(300L, -200L, 100L, 0L, -300L, 200L, -100L, 250L, -250L)
        (2..10).forEachIndexed { i, o -> ans(known, "tab3", "tab3:3x$o", true, 2000L + noise[i], t0 + i * 1000L) }
        assertFalse(Tables.counting(known.kids["k"]!!, 3))
    }
}
