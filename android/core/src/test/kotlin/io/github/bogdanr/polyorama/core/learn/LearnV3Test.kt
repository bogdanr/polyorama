package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Learn v3 (plan 2026-12-12-polyorama-learn-v3): more words, sentences, diacritics, reading speed, word problems. */
class LearnV3Test {
    private val zone = ZoneId.of("Europe/Bucharest")
    private val t0 = 1_793_600_000_000L
    private val day = 86_400_000L

    // --- Words and sentences ---

    @Test fun everyWordIsItsSyllablesWithItsOwnPicture() {
        assertTrue(RoWords.ALL.size >= 150, "words: ${RoWords.ALL.size}")
        assertEquals(RoWords.ALL.size, RoWords.ALL.map { it.word }.toSet().size, "a word twice")
        assertEquals(RoWords.ALL.size, RoWords.ALL.map { it.pic }.toSet().size, "a picture twice")
        for (w in RoWords.ALL) {
            assertEquals(w.word, w.syl.joinToString(""), w.word)
            assertTrue(w.syl.none { it.isEmpty() }, w.word)
            assertTrue(w.level in 1..3, w.word)
            if (w.group.isNotEmpty()) assertTrue(w.groupAt >= 0, w.word)
        }
        // Enough short words for a first reader (Citesc's first skill).
        assertTrue(RoReading.words(ReadSkill.WORDS).size >= 25)
    }

    @Test fun sentencesHaveOneGapAPictureThatFitsAndTwoThatDont() {
        assertTrue(RoWords.SENTENCES.size >= 30)
        assertEquals(RoWords.SENTENCES.size, RoWords.SENTENCES.map { it.word }.toSet().size, "a sentence word twice (keys)")
        for (s in RoWords.SENTENCES) {
            assertEquals(1, s.text.count { it == '…' }, s.text)
            assertNotNull(RoWords.byWord(s.word), s.word)
            assertEquals(2, s.not.toSet().size, s.text)
            for (n in s.not) { assertNotNull(RoWords.byWord(n), n); assertTrue(n != s.word, s.text) }
            assertTrue(s.whole.endsWith(".") && '…' !in s.whole, s.whole)
            assertTrue(s.whole[0].isUpperCase(), s.whole)
        }
        for (seed in 1L..5L) for (it in RoReading.candidates(ReadSkill.SENTENCES, Rng(seed))) {
            assertEquals(3, it.choices.map(it::face).toSet().size, it.key)
            assertEquals(1, it.choices.count { c -> it.right(c) }, it.key)
            // The child reads; the voice says the sentence only after the answer.
            assertEquals("", it.said)
            assertEquals(it.how, it.solved)
            assertEquals(listOf(it.prompt), it.parts)
            assertEquals(it.answer, assertNotNull(Skills.byKey(it.key, Rng(3))).answer)
        }
    }

    @Test fun citescOffersPicturesOfWordsStartingAlike() {
        // Where two other words start with the same letter, both pictures do: the first letter never gives it away.
        val pool = RoWords.ALL.filter { it.group.isEmpty() }
        for (skill in listOf(ReadSkill.WORDS, ReadSkill.LONG)) for (w in RoReading.words(skill)) {
            val alike = pool.count { it.word != w.word && it.word[0] == w.word[0] }
            if (alike < 2) continue
            for (seed in 1L..3L) {
                val it = RoReading.item(skill, w, Rng(seed))
                assertTrue(it.choices.all { c -> c[0] == w.word[0] }, "${w.word}: ${it.choices}")
            }
        }
    }

    /** The letter's diacritic family: a, ă, â, î and i are one (â and î are one sound), s/ș and t/ț the others. */
    private fun family(c: Char) = when (c) { 'a', 'ă', 'â', 'î', 'i' -> 'a'; 'ș' -> 's'; 'ț' -> 't'; else -> c }
    private fun plain(s: String) = s.map(::family).joinToString("")

    @Test fun diacriticCardsAreTheSyllableAndItsTwins() {
        val items = RoReading.candidates(ReadSkill.DIACRITICS, Rng(4))
        assertTrue(items.size >= 40, "diacritic words: ${items.size}")
        for (it in items) {
            val step = it.steps.single()
            assertEquals(3, step.choices.toSet().size, it.key)
            assertTrue(step.answer in step.choices, it.key)
            assertTrue(step.answer.any { c -> c in "ăâîșț" }, it.key)
            // Every card is the same syllable but for its diacritics.
            for (c in step.choices) assertEquals(plain(step.answer), plain(c), "${it.key}: $c")
            assertEquals(it.answer, it.parts.joinToString(""), it.key)
            assertEquals(step.answer, it.parts[it.gaps.single()], it.key)
            assertEquals(it.answer, assertNotNull(Skills.byKey(it.key, Rng(5))).answer)
        }
        // The 2026-12-11 slips: "ță" offers the plain t and a.
        val rata = RoReading.item(ReadSkill.DIACRITICS, RoWords.byWord("rață")!!, Rng(1)).steps.single()
        assertEquals(setOf("ță", "tă", "ța"), rata.choices.toSet())
    }

    // --- Reading speed counts for mastery ---

    private fun read(p: Progress, n: Int, rt: Long, from: Long, skill: String = "readwords") {
        val words = RoReading.words(ReadSkill.WORDS)
        for (i in 0 until n) p.add("w", Rec.Ans(from + i + 1, Answer(t0 + from * 1000 + i * 1000, "k", skill, "$skill:${words[i % words.size].word}", "", true, rt, 30_000, Attempt.FIRST, Input.REMOTE)))
    }

    @Test fun aWordReadRightButSlowlyIsNotMasteredYet() {
        val slow = Progress(zone)
        read(slow, 24, 13_000, 0)
        assertFalse(slow.kids["k"]!!.skill("readwords")!!.mastered, "13 s a word, as on 2026-12-11")
        val quick = Progress(zone)
        read(quick, 12, 4_000, 0)
        assertTrue(quick.kids["k"]!!.skill("readwords")!!.mastered, "a fluent test-out")
        // Facts are unchanged: known is mastered, speed comes as review.
        // Facts: only division waits for speed (owner 2026-12-12); the table's stages do too ([TableSkill]).
        assertEquals(listOf(MathSkill.DIV), MathSkill.entries.filter { it.fluentGates })
    }

    // --- Word problems ---

    @Test fun aMissedWholeProblemBringsTheWorkedExampleBack() {
        val p = Progress(zone)
        var seq = 0L
        val items = WordProblems.candidates(ProblemSkill.SUM_DIFF)
        fun answer(i: Int, ok: Boolean, attempt: Attempt) =
            p.add("w", Rec.Ans(++seq, Answer(t0 + seq * 1000, "k", "sumdiff", items[i].key, "", ok, 60_000, 300_000, attempt, Input.REMOTE)))
        fun plan() = Fading.plan(ProblemSkill.SUM_DIFF, p.kids["k"]?.skill("sumdiff"))
        // 2026-12-11: one guided success, then whole problems alone, all missed.
        answer(0, true, Attempt.GUIDED)
        answer(1, false, Attempt.FIRST)
        assertEquals(listOf(0, 1, 2), plan())
        answer(2, true, Attempt.GUIDED)
        assertEquals(listOf(0, 1, 2), plan())
        answer(3, false, Attempt.GUIDED)
        assertEquals(listOf(0, 1, 2), plan(), "a miss starts the count again")
        answer(4, true, Attempt.GUIDED)
        answer(5, true, Attempt.GUIDED)
        assertEquals(listOf(2, 3, 3), plan(), "two completions right: whole problems again")
        answer(6, true, Attempt.FIRST)
        assertEquals(listOf(2, 3, 3), plan())
        // Mersul invers has two steps: the worked example, then the last step, then the last step again.
        val b = WordProblems.candidates(ProblemSkill.BACKWARDS)[0]
        p.add("w", Rec.Ans(++seq, Answer(t0 + seq * 1000, "k", "backwards", b.key, "", false, 60_000, 300_000, Attempt.FIRST, Input.REMOTE)))
        assertEquals(listOf(0, 1, 1), Fading.plan(ProblemSkill.BACKWARDS, p.kids["k"]?.skill("backwards")))
    }

    @Test fun theTypicalWrongCardsSayWhyTheyAreWrong() {
        for (kind in ProblemSkill.entries) for (it in WordProblems.candidates(kind)) for (s in it.steps) {
            for ((card, why) in s.mistakes) {
                assertTrue(card in s.choices && card != s.answer, "${it.key}: $card")
                assertTrue(why.endsWith(".") && why.isNotBlank(), why)
            }
        }
        // A child's slip (sum 141, difference 21): "one part" answered with what remained.
        val p = assertNotNull(WordProblems.byKey("sumdiff:60:21:52"))
        assertEquals("Au rămas două părți egale: împărțim la 2.", p.steps[1].mistakes["120"])
        assertEquals("Întâi scoatem partea în plus din total.", p.steps[0].mistakes["141"])
        val back = WordProblems.candidates(ProblemSkill.BACKWARDS).first()
        assertTrue(back.steps.all { s -> s.mistakes.values.any { w -> w.startsWith("Mergem înapoi") } }, back.key)
    }

    @Test fun smallNumbersFirstThenTheExamsSizes() {
        for (kind in ProblemSkill.entries) {
            val small = WordProblems.candidates(kind).count(WordProblems::small)
            assertTrue(small >= 6, "$kind: $small small problems")
        }
        val p = Progress(zone)
        val round = Composer.round(ProblemSkill.SUM_DIFF, null, 3, p, Rng(1), t0)
        assertTrue(round.all(WordProblems::small), round.map { it.key }.toString())
    }

    @Test fun aRoundThatWentBadlyWaitsBehindTheOtherSubjectsThatDay() {
        val all: (Pack) -> Boolean = { true }
        val p = Progress(zone)
        p.add("w", Rec.RoundEnd(1, t0, "k", "addsub100", 8, 8, true))
        p.add("w", Rec.RoundEnd(2, t0 + 1000, "k", "line1000", 6, 6, true))
        p.add("w", Rec.RoundEnd(3, t0 + 1500, "k", "tabto4", 8, 8, true))
        p.add("w", Rec.RoundEnd(4, t0 + 1600, "k", "methods", 4, 4, true))
        // Word problems never played: they come first...
        val today = p.dayOf(t0)
        assertEquals(Track.PROBLEMS, Composer.suggest(p.kids["k"], 3, today, all).first().track)
        // ...until a round of them goes badly (0 of 3): the rest of the day they wait behind every other subject.
        p.add("w", Rec.RoundEnd(5, t0 + 2000, "k", "sumdiff", 0, 3, true))
        assertTrue(Composer.suggest(p.kids["k"], 3, today, all).none { it.track == Track.PROBLEMS })
        // The next day it is back in the turn (played least recently).
        var seq = 5L
        for (s in listOf("tabto4", "addsub100", "line1000", "methods")) p.add("w", Rec.RoundEnd(++seq, t0 + day + seq * 1000, "k", s, 8, 8, true))
        assertEquals(Track.PROBLEMS, Composer.suggest(p.kids["k"], 3, p.dayOf(t0 + day), all).first().track)
    }
}
