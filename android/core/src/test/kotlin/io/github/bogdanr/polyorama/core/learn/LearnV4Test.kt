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

    @Test fun eachChildHasTheStagesTheOwnerAskedFor() {
        // The younger: one table at a time, 2 then 3; the older: up to 4, then up to 10.
        assertEquals(listOf("tab2", "tab3"), TableSkill.path(1).take(2).map { it.id })
        assertEquals(listOf(TableSkill.UP4, TableSkill.UP10), TableSkill.path(3))
        assertEquals(10, TableSkill.T2.facts.size)
        assertEquals(45, TableSkill.UP10.facts.size)
        assertTrue(TableSkill.UP4.facts.all { (a, b) -> a in 2..4 || b in 2..4 })
        // The young child's way is skip counting; the older one's, derived facts.
        assertEquals("Numărăm din 3 în 3: 3, 6, 9, 12. 3 × 4 = 12", Tables.item(TableSkill.T3, 3, 4, Rng(1)).how)
        assertTrue(Tables.item(TableSkill.UP10, 9, 7, Rng(1)).how.contains("10"), "×9 from ×10")
        for (s in TableSkill.entries) for (it in Tables.candidates(s, Rng(2))) {
            assertEquals("${it.prompt.substringBefore(' ').toInt() * it.prompt.substringAfterLast(' ').toInt()}", it.answer)
            assertEquals(3, it.choices.toSet().size, it.key)
            assertEquals(it.key, assertNotNull(Skills.byKey(it.key, Rng(3))).key)
        }
    }

    @Test fun aFactIsAutomaticWhenRightAndFastOnTwoDays() {
        val p = Progress(zone)
        ans(p, "tabto4", "tabto4:7x3", true, 2500, t0)
        ans(p, "tabto4", "tabto4:3x7", true, 2500, t0 + 60_000)
        val f = p.kids["k"]!!.facts["3x7"]!!
        assertFalse(f.automatic, "one day is not enough")
        ans(p, "tabto4", "tabto4:3x7", true, 3000, t0 + day)
        assertTrue(f.automatic)
        // Right but slow (7 s, as a child's ×/÷ in November) is not automatic.
        ans(p, "tabto4", "tabto4:4x8", true, 7000, t0 + day + 1000)
        ans(p, "tabto4", "tabto4:4x8", true, 7000, t0 + 2 * day)
        assertFalse(p.kids["k"]!!.facts["4x8"]!!.automatic)
        // A miss starts it over.
        ans(p, "tabto4", "tabto4:7x3", false, 2000, t0 + 2 * day + 1000)
        assertFalse(f.automatic)
        // Shown first, then answered: not counted.
        ans(p, "tabto4", "tabto4:2x9", true, 1500, t0 + 2 * day + 2000, Attempt.AGAIN)
        ans(p, "tabto4", "tabto4:2x9", true, 1500, t0 + 3 * day, Attempt.AGAIN)
        assertFalse(p.kids["k"]!!.facts["2x9"]!!.automatic)
        // The old Alege answers count for the same facts (an older ×).
        ans(p, "mul", "mul:6x5", true, 2000, t0 + 3 * day + 1000)
        ans(p, "mul", "mul:5x6", true, 2000, t0 + 4 * day)
        assertTrue(p.kids["k"]!!.facts["5x6"]!!.automatic)
    }

    @Test fun aStageIsKnownWhenAllItsFactsAreAutomatic() {
        val p = Progress(zone)
        val facts = TableSkill.T2.facts
        fun key(f: Pair<Int, Int>) = "tab2:2x${if (f.first == 2) f.second else f.first}"
        for ((i, f) in facts.withIndex()) ans(p, "tab2", key(f), true, 2000, t0 + i * 1000)
        assertFalse(p.kids["k"]!!.skill("tab2")!!.mastered, "one day")
        for ((i, f) in facts.withIndex()) ans(p, "tab2", key(f), true, 2000, t0 + day + i * 1000)
        assertTrue(p.kids["k"]!!.skill("tab2")!!.mastered)
        assertEquals(TableSkill.T3, Composer.current(p.kids["k"], 1, Track.TABLE, p.dayOf(t0 + day)))
    }

    @Test fun aRoundShowsTwoNewFactsAndAsksThemAgainTheOtherWayLater() {
        val first = Tables.round(TableSkill.UP4, null, Rng(5), t0)
        assertEquals(2, first.count { it.intro })
        assertTrue(first[0].intro)
        val intro = first.filter { it.intro }.map { Tables.family(it.key) }
        val again = first.filterNot { it.intro }.map { Tables.family(it.key) }
        assertTrue(again.containsAll(intro), "each new fact asked again")
        // The repeat is the other way round (3 × 7 after 7 × 3).
        for (f in first.filter { it.intro }) {
            val square = f.prompt.substringBefore(' ') == f.prompt.substringAfterLast(' ')
            assertTrue(square || first.any { !it.intro && Tables.family(it.key) == Tables.family(f.key) && it.prompt != f.prompt }, f.prompt)
        }
        // The new facts come in teaching order: ×2 first.
        assertTrue(intro.all { it!!.first == 2 }, intro.toString())
        // Six facts being learnt: no new ones until some are automatic.
        val p = Progress(zone)
        TableSkill.UP4.facts.take(6).forEachIndexed { i, f -> ans(p, "tabto4", "tabto4:${f.first}x${f.second}", true, 6000, t0 + i * 1000) }
        assertEquals(0, Tables.round(TableSkill.UP4, p.kids["k"], Rng(6), t0 + day).count { it.intro })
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
            assertEquals(3, which.choices.toSet().size, it.key)
            assertEquals(WordProblems.METHOD.getValue(it.problem!!.kind), which.answer)
            assertEquals(2, which.mistakes.size, it.key)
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
}
