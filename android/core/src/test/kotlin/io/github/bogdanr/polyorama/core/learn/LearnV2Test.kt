package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Learn v2 (plan 2026-12-11-polyorama-learn-v2): release gate, voice text, reading, word problems. */
class LearnV2Test {
    private val zone = ZoneId.of("Europe/Bucharest")
    private val t0 = 1_793_600_000_000L
    private val day = 86_400_000L
    private val kid = Child("kid1abcd", "Ana", 1, 0)
    private val adult = Child("adult123", "Test", 1, 1, preview = true)

    // --- Release gate: children see released packs only ---

    @Test fun aNewHomeHasEveryPackAndOnlyTheTestProfileSeesOneInPreview() {
        for (p in Pack.entries) assertEquals(Release.RELEASED, Releases.decode(null).state(p), p.id)
        val r = Releases.decode("voice=preview&read=preview&problems=preview")
        assertEquals(Release.RELEASED, r.state(Pack.MATH))
        for (p in listOf(Pack.VOICE, Pack.READ, Pack.PROBLEMS)) {
            assertEquals(Release.PREVIEW, r.state(p))
            assertFalse(r.sees(kid, p), p.id)
            assertTrue(r.sees(adult, p), p.id)
            assertFalse(r.sees(null, p), p.id)
        }
        assertTrue(r.sees(kid, Pack.MATH))
    }

    @Test fun releasesRoundTripAndMathsCannotBeTakenBack() {
        val r = Releases.decode("voice=preview").with(Pack.READ, Release.RELEASED).with(Pack.MATH, Release.PREVIEW)
        val back = Releases.decode(r.encode())
        assertEquals(Release.RELEASED, back.state(Pack.READ))
        assertEquals(Release.PREVIEW, back.state(Pack.VOICE))
        assertEquals(Release.RELEASED, back.state(Pack.MATH))
        assertTrue(back.sees(kid, Pack.READ))
        // Junk in the doc never breaks the wall.
        assertEquals(Release.RELEASED, Releases.decode("read=maybe&&x=released&voice").state(Pack.READ))
    }

    @Test fun thePreviewFlagSurvivesTheProfileCodec() {
        val back = assertNotNull(Child.decode(adult.id, adult.encode()))
        assertTrue(back.preview)
        assertFalse(assertNotNull(Child.decode(kid.id, kid.encode())).preview)
    }

    // --- Speech: what fono reads ---

    @Test fun spokenLinesHaveWordsForSigns() {
        assertEquals("Uite cum: 7 plus 3 fac 10, apoi 10 plus 5 fac 15", Speech.ro("Uite cum: 7 + 3 = 10, apoi 10 + 5 = 15"))
        assertEquals("42 împărțit la 6 fac 7, pentru că 7 ori 6 fac 42", Speech.ro("42 : 6 = 7, pentru că 7 × 6 = 42"))
        assertEquals("52 minus 17 fac 35", Speech.ro("52 − 17 = 35"))
        assertEquals("Unde e 10000?", Speech.ro("Unde e 10 000?"))
        // A colon that is not a division stays: "Dublul lui 6: 12".
        assertEquals("Dublul lui 6: 12", Speech.ro("Dublul lui 6: 12"))
        // Every "Uite cum" line of maths reads without a sign the voice gets wrong.
        for (s in MathSkill.entries) for (it in MathFacts.candidates(s, Rng(2), 60)) {
            val said = Speech.ro(it.how)
            assertFalse(Regex("[=+×−]").containsMatchIn(said), "${it.key}: $said")
        }
        assertTrue(Speech.estimateMs("Ai 6 puncte din 8.") in 1000..3000)
    }

    // --- Reading content ---

    @Test fun wordsAreSplitAsAtSchoolAndHavePictures() {
        val seen = HashSet<String>()
        for (w in RoWords.ALL) {
            assertTrue(seen.add(w.word), "twice: ${w.word}")
            assertEquals(w.word, w.syl.joinToString(""))
            assertTrue(w.syl.all { s -> s.isNotEmpty() && s.any { it in "aăâeiîou" } }, "a syllable without a vowel: ${w.syl}")
            assertTrue(w.pic.isNotEmpty() && w.pic.none { it in 'a'..'z' }, w.word)
            assertTrue(w.level in 1..3, w.word)
            assertFalse(Regex("[şţŞŢ]").containsMatchIn(w.word), "cedilla in ${w.word}")
            if (w.group.isNotEmpty()) {
                assertTrue(w.groupAt >= 0, w.word)
                // The group is where it is heard: "ce" before e, "che" with the h.
                assertTrue(w.group in RoWords.GROUP_CONFUSERS, w.word)
            }
        }
        // No two words share a picture: a picture card must name one word.
        assertEquals(RoWords.ALL.size, RoWords.ALL.map { it.pic }.toSet().size)
        assertTrue(RoReading.words(ReadSkill.WORDS).size >= 16)
        assertTrue(RoReading.words(ReadSkill.LONG).size >= 16)
        assertEquals(setOf("ce", "ci", "che", "chi", "ge", "gi", "ghe", "ghi"), RoReading.words(ReadSkill.GROUPS).map { it.group }.toSet())
    }

    @Test fun citescShowsTheWordAndThreeDifferentPictures() {
        for (skill in listOf(ReadSkill.WORDS, ReadSkill.LONG)) for (seed in 1L..5L) {
            for (it in RoReading.candidates(skill, Rng(seed))) {
                assertEquals(3, it.choices.toSet().size, it.key)
                assertTrue(it.answer in it.choices && it.right(it.answer), it.key)
                assertEquals(1, it.choices.count { c -> it.right(c) }, it.key)
                assertEquals(3, it.choices.map(it::face).toSet().size, "pictures of ${it.key}")
                assertTrue(it.choices.none { c -> it.face(c) == c }, "a card without its picture: ${it.key}")
                assertEquals(it.answer, it.parts.joinToString(""), it.key)
                // The child reads: the voice says nothing before the answer.
                assertEquals("", it.said)
                val back = assertNotNull(Skills.byKey(it.key, Rng(9)), it.key)
                assertEquals(it.answer, back.answer)
            }
        }
    }

    @Test fun lookAlikePicturesStartLikeTheWordWhenTheyCan() {
        // lună has lup (lu-) and others with l: a picture of the same first letter at least once in the cards.
        var alike = 0
        var all = 0
        for (seed in 1L..20L) for (it in RoReading.candidates(ReadSkill.WORDS, Rng(seed))) {
            all++
            if (it.choices.any { c -> c != it.answer && c[0] == it.answer[0] }) alike++
        }
        assertTrue(alike * 2 > all, "only $alike of $all rounds had a look-alike")
    }

    @Test fun silabeMagnetAsksEachSyllableInOrderWithCardsOneLetterAway() {
        for (skill in listOf(ReadSkill.SYL, ReadSkill.SYL_LONG)) for (seed in 1L..5L) {
            for (it in RoReading.candidates(skill, Rng(seed))) {
                assertEquals(it.parts, it.steps.map { s -> s.answer }, it.key)
                assertEquals(it.parts.indices.toList(), it.gaps, it.key)
                assertEquals(it.answer, it.said, "the voice says the word")
                assertTrue(it.picture.isNotEmpty())
                for (s in it.steps) {
                    assertEquals(3, s.choices.toSet().size, "${it.key} ${s.answer}: ${s.choices}")
                    assertTrue(s.answer in s.choices)
                    assertTrue(s.choices.all { c -> c.isNotEmpty() })
                }
            }
        }
        // ma-și-nă: the second pick's cards hold "și" and a syllable one letter from it or another of the word.
        val w = assertNotNull(RoWords.byWord("mașină"))
        val cards = RoReading.syllableCards("și", w, Rng(4))
        assertEquals(2, cards.size)
        assertTrue(cards.all { it != "și" })
    }

    @Test fun groupsHideTheGroupAndOfferItsConfusers() {
        for (it in RoReading.candidates(ReadSkill.GROUPS, Rng(3))) {
            val w = assertNotNull(RoWords.byWord(it.answer))
            assertEquals(it.answer, it.parts.joinToString(""))
            assertEquals(w.group, it.parts[it.gaps.single()])
            val s = it.steps.single()
            assertEquals(w.group, s.answer)
            assertEquals((RoWords.GROUP_CONFUSERS.getValue(w.group) + w.group).toSet(), s.choices.toSet())
        }
    }

    // --- Word problems ---

    private val ro = Regex("""^[\p{L}\d ,.?:;!\-−×+=()„”]+$""")

    @Test fun everyProblemSolvesAndReadsAsAtSchool() {
        for (kind in ProblemSkill.entries) {
            val bank = WordProblems.candidates(kind)
            assertEquals(WordProblems.BANK, bank.size, kind.id)
            assertEquals(bank.size, bank.map { it.key }.toSet().size)
            for (it in bank) {
                val p = assertNotNull(it.problem, it.key)
                assertEquals(Fading.steps(kind), it.steps.size, it.key)
                assertTrue(ro.matches(p.text), "odd characters: ${p.text}")
                assertFalse(Regex("[şţ]").containsMatchIn(p.text + it.how), it.key)
                // Agreement: "de" from 20 up, never with 2..19.
                assertFalse(Regex("""\b([2-9]|1\d) de \p{L}""").containsMatchIn(p.text + p.answer), "de after a small number: ${p.text}")
                assertFalse(Regex("""\b([2-9]\d|\d+00) (nuci|timbre|creioane|mere|cărți|bile|cartonașe|nasturi|pești|lei)""").containsMatchIn(p.text + p.answer), "no de: ${p.text}")
                assertFalse(p.text.contains("Câte pești") || p.text.contains("Câți nuci") || p.text.contains("mai multe pești"), p.text)
                for (s in it.steps) {
                    assertEquals(MathFacts.CHOICES, s.choices.toSet().size, "${it.key}: ${s.choices}")
                    assertTrue(s.answer in s.choices)
                    assertTrue(s.choices.all { c -> (c.toIntOrNull() ?: 0) > 0 }, "${it.key}: ${s.choices}")
                    // The worked line ends on the step's answer and its sum is right.
                    assertTrue(s.how.endsWith("= ${s.answer}"), "${it.key}: ${s.how}")
                    assertEquals(s.answer.toInt(), evalHow(s.how), "${it.key}: ${s.how}")
                    assertTrue(s.ask.isNotEmpty() && s.said == s.ask)
                }
                val back = assertNotNull(Skills.byKey(it.key, Rng(1)), it.key)
                assertEquals(p.text, back.problem!!.text)
                assertEquals(it.steps.map { s -> s.choices }, back.steps.map { s -> s.choices })
                if (kind != ProblemSkill.BACKWARDS) {
                    assertTrue(p.small in 2 until p.big, it.key)
                    assertEquals(p.sum, p.small + p.big, it.key)
                    assertEquals(p.diff, p.big - p.small, it.key)
                    assertEquals(it.steps.last().answer, "${p.big}")
                    assertTrue(p.answer.contains("${p.small}") && p.answer.contains("${p.big}"))
                } else {
                    assertEquals(it.steps.last().answer, "${p.chain.first()}")
                    assertTrue(p.text.endsWith("La ce număr m-am gândit?"))
                }
            }
        }
        assertEquals("48 de nuci", WordProblems.count(48, "nuci"))
        assertEquals("12 nuci", WordProblems.count(12, "nuci"))
        assertEquals("112 lei", WordProblems.count(112, "lei"))
        assertEquals("200 de lei", WordProblems.count(200, "lei"))
        assertNull(Skills.byKey("sumdiff:1:x:3", Rng(1)))
        assertNull(Skills.byKey("backwards:5:4:3:2", Rng(1)), "5 : 3 is not exact")
    }

    /** "Facem invers: 40 − 7 = 33" → 33, checked: the left side computed. */
    private fun evalHow(how: String): Int {
        val m = assertNotNull(Regex("""(\d+) ([−+×:]) (\d+) = (\d+)$""").find(how), how)
        val (a, op, b, r) = m.destructured
        val v = when (op) { "−" -> a.toInt() - b.toInt(); "+" -> a.toInt() + b.toInt(); "×" -> a.toInt() * b.toInt(); else -> a.toInt() / b.toInt() }
        if (op == ":") assertEquals(0, a.toInt() % b.toInt(), how)
        assertEquals(r.toInt(), v, how)
        return v
    }

    @Test fun fadingStartsWorkedThenHandsTheStepsOver() {
        val p = Progress(zone)
        assertEquals(listOf(0, 1, 2, 3), Fading.plan(ProblemSkill.SUM_DIFF, null))
        assertEquals(listOf(0, 1, 2, 2), Fading.plan(ProblemSkill.BACKWARDS, null))
        var seq = 0L
        val items = WordProblems.candidates(ProblemSkill.SUM_DIFF)
        fun answer(i: Int, ok: Boolean, attempt: Attempt, t: Long) =
            p.add("w", Rec.Ans(++seq, Answer(t, "k", "sumdiff", items[i].key, "", ok, 60_000, 300_000, attempt, Input.REMOTE)))
        answer(0, true, Attempt.GUIDED, t0)
        answer(1, true, Attempt.GUIDED, t0 + 1000)
        // Guided problems never count: still the worked example first.
        assertEquals(listOf(0, 1, 2, 3), Fading.plan(ProblemSkill.SUM_DIFF, p.kids["k"]?.skill("sumdiff")))
        assertEquals(Elo.TARGET_DELTA, p.kids["k"]!!.skill("sumdiff")!!.theta.value, 1e-9)
        answer(2, true, Attempt.FIRST, t0 + 2000)
        assertEquals(listOf(2, 3, 3), Fading.plan(ProblemSkill.SUM_DIFF, p.kids["k"]?.skill("sumdiff")))
        for (i in 3..6) answer(i, true, Attempt.FIRST, t0 + i * 1000L)
        assertEquals(listOf(3, 3, 3), Fading.plan(ProblemSkill.SUM_DIFF, p.kids["k"]?.skill("sumdiff")))
        // A guided miss is owed: it comes back first next time.
        answer(7, false, Attempt.GUIDED, t0 + 9000)
        assertTrue(items[7].key in p.kids["k"]!!.skill("sumdiff")!!.owed)
    }

    @Test fun problemsMasterWithSevenOfTheLastEight() {
        val p = Progress(zone)
        var seq = 0L
        val items = WordProblems.candidates(ProblemSkill.SUM_RATIO)
        fun answer(i: Int) {
            val t = t0 + (if (i < 4) 0 else day) + i * 60_000L
            // Test-out needs 3 of the first 4: miss two of them.
            val ok = i != 1 && i != 2
            p.add("w", Rec.Ans(++seq, Answer(t, "k", "sumratio", items[i].key, "", ok, 90_000, 300_000, Attempt.FIRST, Input.REMOTE)))
        }
        for (i in 0 until 9) answer(i)
        assertFalse(p.kids["k"]!!.skill("sumratio")!!.mastered, "6 of the last 8")
        answer(9)
        assertTrue(p.kids["k"]!!.skill("sumratio")!!.mastered, "7 of the last 8 over two days")
    }

    // --- Figure ---

    @Test fun figuresStayInTheirBandAtEveryStep() {
        for (kind in ProblemSkill.entries) for (it in WordProblems.candidates(kind)) {
            val p = it.problem!!
            for (done in 0..it.steps.size) {
                val marks = Figure.of(p, done)
                for (m in marks) when (m) {
                    is Figure.Mark.Dash, is Figure.Mark.Arc -> error("a bar model has none")
                    is Figure.Mark.Bar -> {
                        assertTrue(m.l >= Figure.LEFT && m.r <= Figure.RIGHT && m.t >= Figure.TOP && m.b <= Figure.BOTTOM, "${it.key} $done $m")
                        assertTrue(m.r - m.l >= 40f, "a part too thin to see: ${it.key} $m")
                    }
                    is Figure.Mark.Rule -> assertTrue(minOf(m.x0, m.x1) >= Figure.LEFT && maxOf(m.x0, m.x1) <= Figure.RIGHT &&
                        minOf(m.y0, m.y1) >= Figure.TOP && maxOf(m.y0, m.y1) <= Figure.BOTTOM, "${it.key} $done $m")
                    is Figure.Mark.Label -> {
                        assertTrue(m.size >= 28f, "${it.key} $m")
                        // About 0.56 em a character in the light face.
                        val w = m.text.length * m.size * 0.56f
                        val l = if (m.align == Figure.Align.LEFT) m.x else m.x - w / 2
                        assertTrue(l >= Figure.LEFT - 1 && l + w <= Figure.RIGHT + 1, "${it.key} $done '${m.text}' $l..${l + w}")
                        assertTrue(m.y - m.size * 0.75f >= Figure.TOP && m.y <= Figure.BOTTOM, "${it.key} $done $m")
                    }
                }
                // What is known is written; what is not shows "?".
                val texts = marks.filterIsInstance<Figure.Mark.Label>().map { m -> m.text }
                if (kind == ProblemSkill.BACKWARDS) {
                    assertEquals(done >= 2, "${p.chain[0]}" in texts, "${it.key} $done")
                } else {
                    assertEquals(done >= 3, "= ${p.big}" in texts, "${it.key} $done")
                    assertTrue("${if (kind == ProblemSkill.DIFF_RATIO) p.diff else p.sum}" in texts.joinToString(" "), "${it.key}")
                }
            }
        }
    }

    // --- Skills, tracks, rounds ---

    @Test fun eachChildGetsTheTracksOfTheirGradeThatTheySee() {
        val all: (Pack) -> Boolean = { true }
        assertEquals(listOf(Track.READ, Track.BUILD, Track.FACTS, Track.LINE, Track.TABLE), Skills.tracks(1, all))
        assertEquals(listOf(Track.FACTS, Track.PROBLEMS, Track.LINE, Track.TABLE, Track.METHODS), Skills.tracks(3, all))
        assertEquals(listOf(Track.FACTS, Track.LINE), Skills.tracks(1, Composer.MATH_ONLY))
        // Skills' ids are unique across subjects and every one has a title.
        assertEquals(Skills.all.size, Skills.all.map { it.id }.toSet().size)
        assertTrue(Skills.all.all { it.title.isNotBlank() })
        // Multiplication's Alege star gave way to the table's stages; "Care metodă?" joins the problems.
        assertEquals(MathSkill.path(3).size - 1 + TableSkill.path(3).size + ProblemSkill.entries.size + 1, Skills.stars(3, all).size)
    }

    @Test fun continuamGoesToTheTrackPlayedLeastRecentlyNewOnesFirst() {
        val p = Progress(zone)
        val all: (Pack) -> Boolean = { true }
        // Maths played before; reading never: reading comes first.
        p.add("w", Rec.RoundEnd(1, t0, "k", "bond10", 8, 8, true))
        p.add("w", Rec.RoundEnd(2, t0 + 1, "k", "line20", 5, 6, true))
        assertEquals(listOf(ReadSkill.WORDS, ReadSkill.SYL), Composer.suggest(p.kids["k"], 1, sees = all))
        p.add("w", Rec.RoundEnd(3, t0 + 2, "k", "readwords", 7, 8, true))
        // Never played yet: Silabe magnet and the multiplication table (its own track since 2026-12-12).
        assertEquals(listOf(ReadSkill.SYL, TableSkill.T2), Composer.suggest(p.kids["k"], 1, sees = all))
        // A child who does not see reading keeps the maths behaviour.
        assertEquals(listOf(MathSkill.BOND10, MathSkill.LINE20), Composer.suggest(p.kids["k"], 1))
    }

    @Test fun readingAndProblemRoundsAreBuiltLikeTheOthers() {
        val p = Progress(zone)
        val read = Composer.round(ReadSkill.WORDS, null, 1, p, Rng(4), t0)
        assertEquals(Composer.PICK_SIZE, read.size)
        assertEquals(read.size, read.map { it.key }.toSet().size)
        val build = Composer.round(ReadSkill.SYL_LONG, null, 1, p, Rng(4), t0)
        assertEquals(Composer.BUILD_SIZE, build.size)
        val probs = Composer.round(ProblemSkill.SUM_DIFF, null, 3, p, Rng(4), t0)
        assertEquals(4, probs.size)
        // The worked example is the easiest one.
        assertTrue(probs.drop(1).all { p.beta(it.key, it.beta) >= p.beta(probs[0].key, probs[0].beta) })
        // Reading is rated on accuracy alone: a slow right answer counts as fully right.
        p.add("w", Rec.Ans(1, Answer(t0, "k", "readwords", read[0].key, read[0].answer, true, 29_000, 30_000, Attempt.FIRST, Input.REMOTE)))
        assertTrue(p.kids["k"]!!.skill("readwords")!!.theta.value > Elo.TARGET_DELTA + 0.05)
    }

    @Test fun aRoundWithoutRetestsKeepsMissesForNextTime() {
        val r = Round(3, redo = false, retest = false)
        assertEquals(Round.Outcome.MODEL, r.answer(false)); r.advance()
        r.answer(true); r.advance(); r.answer(true); r.advance()
        assertTrue(r.done)
        assertEquals(3, r.steps)
        assertEquals(listOf(0), r.later)
    }

    @Test fun aGuidedAnswerSurvivesTheLog() {
        val a = Answer(t0, "k", "sumdiff", "sumdiff:18:12:3", "36|18|30", true, 60_000, 300_000, Attempt.GUIDED, Input.REMOTE)
        val back = LogCodec.decode(LogCodec.encode(Rec.Ans(5, a)))
        assertEquals(Rec.Ans(5, a), back)
    }
}
