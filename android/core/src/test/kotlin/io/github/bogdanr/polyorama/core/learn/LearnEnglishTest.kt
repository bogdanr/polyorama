package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every sentence of the maths lessons has its English, about the same question. */
class LearnEnglishTest {
    private val skills = MathSkill.entries + ProblemSkill.entries + TableSkill.entries + MethodSkill

    private fun items(): List<Item> {
        val out = ArrayList<Item>()
        for (s in skills) for (seed in 1L..(if (s is ProblemSkill || s == MethodSkill) 1L else 12L)) out += Skills.candidates(s, Rng(seed))
        // A table's fact said for the first time has a way of its own.
        for (t in TableSkill.entries) for ((a, b) in t.facts) out += listOf(Tables.item(t, a, b, Rng(1), intro = true), Tables.item(t, b, a, Rng(1), intro = true))
        return out
    }

    private fun texts(i: Item) = listOf(i.prompt, i.answer, i.how, i.solved, i.said) + i.choices + i.steps.flatMap { listOf(it.ask, it.answer, it.how, it.said) + it.choices + it.mistakes.values } +
        (i.problem?.let { p -> listOf(p.text, p.answer) + p.ops + p.undo + (0..3).flatMap { d -> Figure.of(p, d).filterIsInstance<Figure.Mark.Label>().map { it.text } }.map(LearnEnglish::say) } ?: emptyList())

    @Test fun everySentenceIsWhollyEnglish() {
        val known = WORDS.split(Regex("\\s+")).toSet()
        val bad = LinkedHashMap<String, String>()
        for (i in items()) for (t in texts(LearnEnglish.of(i))) {
            for (w in Regex("[\\p{L}'-]*\\p{L}").findAll(t)) if (w.value.lowercase() !in known) bad.putIfAbsent(w.value, t)
            if (Regex(" :|^:|„|#").containsMatchIn(t)) bad.putIfAbsent(":", t)
        }
        assertEquals(emptyMap<String, String>(), bad.entries.take(40).associate { it.key to it.value })
    }

    @Test fun itIsTheSameQuestion() {
        val number = Regex("\\d+")
        for (i in items()) {
            val e = LearnEnglish.of(i)
            assertEquals(i.key, e.key); assertEquals(i.choices.indexOf(i.answer), e.choices.indexOf(e.answer), i.key)
            assertEquals(i.choices.size, e.choices.toSet().size, i.key)
            for ((a, b) in i.steps.zip(e.steps)) {
                assertEquals(a.choices.indexOf(a.answer), b.choices.indexOf(b.answer), i.key); assertEquals(a.choices.size, b.choices.toSet().size, i.key); assertEquals(a.mistakes.size, b.mistakes.size, i.key)
                assertEquals(a.mistakes.keys.map { a.choices.indexOf(it) }, b.mistakes.keys.map { b.choices.indexOf(it) }, i.key)
            }
            for ((a, b) in (listOf(i.prompt to e.prompt, i.answer to e.answer, i.how to e.how, i.solved to e.solved) + i.steps.zip(e.steps).map { (x, y) -> x.how to y.how }))
                if ("Numărăm" !in a) assertEquals(number.findAll(a).map { it.value }.toList(), number.findAll(b).map { it.value }.toList(), "$a | $b")
            assertEquals(i.choices, e.choices.map(LearnEnglish::given)); assertEquals(i.steps.map { it.choices }, e.steps.map { s -> s.choices.map(LearnEnglish::given) })
        }
    }

    @Test fun someAsTheyRead() {
        fun en(key: String) = LearnEnglish.of(Skills.byKey(key, Rng(1))!!)
        assertEquals("84 is 8 tens and 4 ones: 8 jumps of 10, then 4 steps.", en("line100:84").how)
        assertEquals("56 ÷ 7", en("div:56/7").prompt); assertEquals("56 ÷ 7 = 8, because 8 × 7 = 56", en("div:56/7").how)
        assertEquals("2 r 3", en("divrem:17/7").answer); assertEquals("17 ÷ 7 = 2 remainder 3", en("divrem:17/7").solved)
        val p = en(WordProblems.candidates(ProblemSkill.SUM_RATIO)[0].key)
        assertTrue(Regex("\\w+ and \\w+ have \\d+ \\w+ together\\. \\w+ has \\d times as many \\w+ as \\w+\\. How many \\w+ does each of them have\\?").matches(p.prompt), p.prompt)
        for (s in skills) assertTrue(!Regex("[ăâîșțĂÂÎȘȚ]|Tabla|Drumul").containsMatchIn(LearnEnglish.title(s)), LearnEnglish.title(s))
    }

    @Test fun dump() { System.getenv("LEARN_DUMP")?.let { f -> java.io.File(f).writeText(items().flatMap { texts(LearnEnglish.of(it)) }.filter { t -> t.any { it.isLetter() } }.distinctBy { it.replace(Regex("\\d+"), "N") }.joinToString("\n")) } }

    /** What the lessons' voice may be asked to say, for `LEARN_SAID=file`: `ro|en <tab> group <tab> line`, as [LearnVoice] asks for it. The large sums are endless: not here. */
    @Test fun said() { System.getenv("LEARN_SAID")?.let { f ->
        val out = LinkedHashSet<String>()
        fun add(en: Boolean, group: String, s: String) { val t = if (en) Speech.en(s) else Speech.ro(s); if (t.isNotBlank()) out += "${if (en) "en" else "ro"}\t$group\t$t" }
        for (en in listOf(false, true)) {
            val how = if (en) "Here's how: " else "Uite cum: "
            for (i0 in items()) {
                val s = Skills.of(i0.skill)!!; if (s == MathSkill.ADDSUB100 || s == MathSkill.ADDSUB1000 || s == MathSkill.DIVREM || s == MathSkill.MUL) continue
                val i = if (en) LearnEnglish.of(i0) else i0; val g = s.track.id
                if (i.steps.isEmpty()) {
                    if (s.track == Track.LINE) add(en, g, i.how) else if (Tables.recited(i)) { add(en, g, i.how); add(en, g, i.answer) } else { add(en, g, how + i.how); if (i.intro) add(en, g, "${i.solved}. $how${i.how}") }
                } else {
                    add(en, g, i.said); add(en, g, i.answer)
                    for (st in i.steps) { add(en, g, st.said); add(en, g, st.how); add(en, g, how + st.how); for (w in st.mistakes.values) add(en, g, "$w $how${st.how}") }
                }
            }
        }
        java.io.File(f).writeText(out.joinToString("\n"))
    } }

    private companion object {
        const val WORDS = """a about add added adding after all also and any as at away back because before books but buttons by came can cards children coins comes count
            did difference divide divided dividing do does don't double each end equal everything extra find first fish forget from go got had half has have how i in include into is it its
            jump jumps just kind know least left less making make many marbles method more much multiplied multiply multiplying not number of on once one ones only operation operations opposite other out
            part parts pencils problem ratio remainder result right s same says several somebody stamps start stays step steps subtracted subtracting sum take ten tens hundred hundreds thousand thousands
            that the their them then there they think thought time times to together top total turn turns two undo up walnuts apples we what which with without working backwards yet than are last so done r
            ana mihai ioana andrei maria victor elena radu sara matei irina dan bianca luca daria tudor"""
    }
}
