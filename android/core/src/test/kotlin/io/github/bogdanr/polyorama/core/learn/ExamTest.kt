package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.exam.*
import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.*

/** Evaluarea Națională's maths: every question there is, worked out twice; what is known, and what comes next. */
class ExamTest {
    private val zone = ZoneId.of("Europe/Bucharest")
    private val t0 = 1_798_452_000_000L
    private val day = 86_400_000L
    private var seq = 0L
    private val every by lazy {
        val broken = ArrayList<String>()
        val all = Exam.templates.flatMap { t -> (0 until Exam.SEEDS).mapNotNull { i -> try { Exam.item(t, i) } catch (e: Exception) { broken += "${t.id}.$i ${e.message}"; null } } }
        assertEquals(emptyList(), broken.distinctBy { it.substringBefore('.') })
        all
    }

    private fun ans(p: Progress, item: Item, ok: Boolean, t: Long, attempt: Attempt = Attempt.FIRST) =
        p.add("w", Rec.Ans(++seq, Answer(t, "k", item.skill, item.key, if (ok) item.answer else Exam.DONT_KNOW, ok, 30_000, 180_000, attempt, Input.REMOTE)))

    /** What an option is worth, read from its own text. */
    private fun value(s: String): Double? {
        fun eval(ns: List<MathText.Node>): Double? {
            var v: Double? = null; var sign = 1.0
            for (n in ns) when (n) {
                is MathText.Node.Txt -> {
                    val m = Regex("""^(−?)(\d+(?:,\d+)?)?(π?)(?:°| .*)?$""").find(n.s) ?: return null
                    if (m.groupValues[1] == "−") sign = -1.0
                    m.groupValues[2].takeIf { it.isNotEmpty() }?.let { v = (v ?: 1.0) * it.replace(',', '.').toDouble() }
                    if (m.groupValues[3].isNotEmpty()) v = (v ?: 1.0) * Math.PI
                }
                is MathText.Node.Frac -> v = (v ?: 1.0) * (eval(n.top) ?: return null) / (eval(n.bottom) ?: return null)
                is MathText.Node.Root -> v = (v ?: 1.0) * Math.sqrt(eval(n.body) ?: return null)
                is MathText.Node.Sup -> v = Math.pow(v ?: return null, eval(n.body) ?: return null)
            }
            return v?.let { it * sign }
        }
        return eval(MathText.parse(s))
    }

    @Test fun everyAnswerIsRightWhenWorkedOutASecondWay() {
        var read = 0; val bad = ArrayList<String>()
        for (it in every) {
            val q = it.exam!!; val o = q.options.single { o -> o.text == it.answer }
            if (!(abs(o.value - q.check) < 1e-6 * maxOf(1.0, abs(q.check)))) bad += "${it.key}: ${MathText.plain(it.prompt)} → ${o.text}, but ${q.check}"
            q.whole?.let { w -> assertEquals(w.toDouble(), o.value, it.key) }
            // The text says the same as the number behind it.
            if (q.options.any { x -> x.text.contains("^") || x.text.contains("(") || x.text.contains("x") || x.text.contains(";") || x.text.contains(" − ") } || it.key.startsWith("ex_seg:symm")) continue
            for (x in q.options) { val v = value(x.text); if (v == null || abs(v - x.value) > 1e-6) bad += "${it.key} ${x.text}: $v is not ${x.value}"; read++ }
        }
        assertEquals(emptyList(), bad.distinctBy { it.substringBefore('.') })
        assertTrue(read > every.size * 2, "$read")
    }

    @Test fun everyQuestionHasFourDifferentAnswersAndAWayThatCanBeDrawn() {
        val bad = ArrayList<String>()
        fun must(ok: Boolean, what: String) { if (!ok) bad += what }
        for (it in every) {
            val q = it.exam!!
            must(q.options.map { o -> o.text }.toSet().size == 4, "${it.key} not four")
            must(q.options.indices.all { a -> (0 until a).all { b -> abs(q.options[a].value - q.options[b].value) > 1e-9 } }, "${it.key} the same twice")
            must(q.steps.size in 2..3 && q.steps.all { s -> s.isNotBlank() }, "${it.key} steps")
            for (s in q.steps + it.prompt + it.choices + q.options.map { o -> o.why }) { MathText.parse(s); must(!Regex("""\+ −|− −|\{\d+/1\}|null|NaN""").containsMatchIn(s), "${it.key}: $s") }
            assertEquals("", Exam.why(it, it.answer))
            for (m in q.figure) if (m is Figure.Mark.Label) must(m.x in 780f..1250f && m.y in 130f..500f, "${it.key}: ${m.text} at ${m.x}, ${m.y}")
            // Two letters in one place = a figure that cannot be (sides 8, 8 and 16).
            val l = q.figure.filterIsInstance<Figure.Mark.Label>()
            must(l.indices.all { a -> (0 until a).all { b -> Math.hypot((l[a].x - l[b].x).toDouble(), (l[a].y - l[b].y).toDouble()) > 20 } }, "${it.key}: letters on top of each other")
            assertEquals(it.choices, Exam.byKey(it.key)!!.choices)
        }
        assertEquals(emptyList(), bad.distinctBy { it.substringBefore('.') })
        assertEquals(every.size, every.map { it.key }.toSet().size)
        assertEquals(Exam.templates.size, Exam.templates.map { it.id }.toSet().size)
        for (s in ExamSkill.entries) assertTrue(Exam.byTopic.getValue(s).size >= 3, s.id)
        // A template asks many different questions, not one.
        assertEquals(emptyList(), Exam.templates.map { t -> t.id to (0 until Exam.SEEDS).map { Exam.item(t, it).let { q -> q.prompt + q.answer } }.toSet().size }.filter { it.second < 7 })
    }

    /** Past answers name questions by key: a template that changes would change them. A new template adds a line, it never edits one. */
    @Test fun anExistingQuestionNeverChanges() {
        val now = Exam.templates.associate { t -> t.id to (0 until Exam.SEEDS).fold(7) { h, i -> Exam.item(t, i).let { 31 * h + (it.prompt + it.choices + it.answer).hashCode() } } }
        val file = java.io.File("src/test/resources/exam-questions.txt")
        if (!file.exists() || System.getenv("EXAM_ADD") == "1") {
            val old = if (file.exists()) file.readLines().associate { it.substringBefore(' ') to it } else emptyMap()
            file.parentFile.mkdirs(); file.writeText(now.map { (k, v) -> old[k] ?: "$k $v" }.joinToString("\n", postfix = "\n"))
        }
        assertEquals(file.readLines().filter { it.isNotBlank() }.associate { it.substringBefore(' ') to it.substringAfter(' ').toInt() }, now)
    }

    @Test fun theEnglishIsTheSameQuestionAndWhollyEnglish() {
        val ro = Regex("""[ăâîșțĂÂÎȘȚ⟦⟧¦;∢]|\b(și|este|sunt|cu|din|la|deci|unghi\w*|aria|numar\w*|cel|zile|tg|dintre|egal\w*|suma|ori)\b|\d,\d""")
        val bad = ArrayList<String>()
        for (t in Exam.templates) for (seed in 0 until Exam.SEEDS) {
            val a = Exam.item(t, seed); val b = Exam.inEnglish(a); val x = a.exam!!; val y = b.exam!!
            assertEquals(a.key, b.key); assertEquals(x.whole, y.whole); assertEquals(x.steps.size, y.steps.size)
            assertEquals(x.options.map { it.value }, y.options.map { it.value }, a.key)
            assertEquals(x.options.indexOfFirst { it.text == a.answer }, y.options.indexOfFirst { it.text == b.answer }, a.key)
            assertEquals(x.options.map { it.why.isEmpty() }, y.options.map { it.why.isEmpty() }, a.key)
            val all = listOf(t.name(true), b.prompt, b.answer) + y.steps + y.options.flatMap { listOf(it.text, it.why) } + y.figure.filterIsInstance<Figure.Mark.Label>().map { it.text }
            all.forEach { MathText.parse(it); if (ro.containsMatchIn(it)) bad += "${a.key} $it" }
            (listOf(t.name(), a.prompt) + x.steps + x.options.flatMap { listOf(it.text, it.why) }).forEach { if (Regex("""[⟦⟧¦]|\bthe\b""").containsMatchIn(it)) bad += "${a.key} $it" }
        }
        assertEquals(emptyList(), bad.take(20))
        for (s in ExamSkill.entries) assertTrue(!ro.containsMatchIn(Bilingual.title(s, true)))
    }

    @Test fun dump() { System.getenv("EXAM_DUMP")?.let { f -> java.io.File(f).writeText(Exam.templates.joinToString("\n") { t -> listOf(2, 31).joinToString("\n") { i -> Exam.item(t, i).let { q ->
        "${q.key} ${Exam.inEnglish(q).let { e -> MathText.plain(e.prompt) + "\n     EN ${e.exam!!.options.joinToString(" | ") { o -> MathText.plain(o.text) + (if (o.why.isEmpty()) "" else " <${MathText.plain(o.why)}>") }}\n     EN ${e.exam!!.steps.joinToString(" // ") { s -> MathText.plain(s) }}\n     " }}${MathText.plain(q.prompt)}\n     = ${MathText.plain(q.answer)}  | ${q.exam!!.options.joinToString(" | ") { o -> MathText.plain(o.text) + (if (o.why.isEmpty()) "" else " <${MathText.plain(o.why)}>") }}\n     ${q.exam!!.steps.joinToString(" // ") { s -> MathText.plain(s) }}" } } })
        java.io.File("$f.html").writeText("<body style='margin:0;background:#000;color:#fff;font:15px sans-serif'>" + Exam.templates.filter { t -> Exam.item(t, 4).exam!!.figure.isNotEmpty() }.flatMap { t -> listOf(4, 9, 23).map { Exam.item(t, it) } }.joinToString("") { q ->
            "<div style='float:left;width:300px;height:255px;border:1px solid #333'>${q.key}<svg width=300 height=232 viewBox='770 125 490 380' fill=none stroke=#fff stroke-width=3>" + q.exam!!.figure.joinToString("") { m -> when (m) {
                is Figure.Mark.Rule -> "<line x1=${m.x0} y1=${m.y0} x2=${m.x1} y2=${m.y1} />"; is Figure.Mark.Dash -> "<line stroke-dasharray='11 10' stroke=#888 x1=${m.x0} y1=${m.y0} x2=${m.x1} y2=${m.y1} />"
                is Figure.Mark.Bar -> "<rect x=${m.l} y=${m.t} width=${m.r - m.l} height=${m.b - m.t} rx=10 />"
                is Figure.Mark.Arc -> if (m.sweep >= 360f) "<circle cx=${m.cx} cy=${m.cy} r=${m.r} />" else { val a = Math.toRadians(m.from.toDouble()); val b = Math.toRadians((m.from + m.sweep).toDouble())
                    "<path stroke=#f5a d='M${m.cx + m.r * Math.cos(a)} ${m.cy + m.r * Math.sin(a)}A${m.r} ${m.r} 0 0 ${if (m.sweep > 0) 1 else 0} ${m.cx + m.r * Math.cos(b)} ${m.cy + m.r * Math.sin(b)}' />" }
                is Figure.Mark.Label -> "<text stroke=none fill=${if (m.ink == Figure.Ink.ACCENT) "#f5a" else "#fff"} text-anchor=middle font-size=30 x=${m.x} y=${m.y}>${m.text}</text>" } } + "</svg></div>" }) } }

    @Test fun theProgrammeDecidesWhatAChildSees() {
        val kid = Child("kid1abcd", "Ana", 8, 0)
        val exam = kid.copy(program = Program.RO_EN8_2027)
        assertEquals(exam, Child.decode("kid1abcd", exam.encode()))
        assertFalse("program" in kid.encode() || "share" in kid.encode())
        val out = Releases(); val test = out.with(Pack.EXAM, Release.PREVIEW)
        fun tracks(r: Releases, c: Child) = Skills.tracks(c.grade) { r.sees(c, it) }
        assertEquals(listOf(Track.EXAM), tracks(out, exam))
        assertFalse(Track.EXAM in tracks(out, kid))
        assertFalse(Track.EXAM in tracks(test, exam), "still in test")
        assertTrue(Track.FACTS in tracks(test, exam), "never an empty sky")
        assertEquals(listOf(Track.EXAM), tracks(test, exam.copy(preview = true)))
        assertEquals(listOf(ExamMath), Composer.suggest(null, 8, 0, { out.sees(exam, it) }, 6))
        assertEquals(ExamSkill.entries.toList(), Skills.stars(8) { out.sees(exam, it) })
    }

    @Test fun theStartingTestAsksEveryTopicTwiceThenPractisesWhatIsMissed() {
        val p = Progress(zone); var t = t0; var rounds = 0; val rng = Rng(5)
        assertNull(ExamReport.points(emptyMap()))
        while (ExamComposer.probing(p.kids["k"])) {
            assertEquals(rounds + 1, ExamComposer.step(p.kids["k"]).first)
            val r = Composer.round(ExamMath, p.kids["k"], 8, p, rng, t)
            assertEquals(r.size, r.map { it.skill }.toSet().size, "one of each")
            for (it in r) ans(p, it, it.skill !in listOf("ex_sim", "ex_eq"), t.also { t += 60_000 })
            if (++rounds > 10) break
        }
        assertEquals(6, rounds); assertEquals(6, ExamComposer.step(null).second)
        val kid = p.kids["k"]!!
        assertTrue(kid.exam.values.all { it.recent.size == 2 })
        val pts = assertNotNull(ExamReport.points(kid.exam))
        assertTrue(pts.value in 40..56 && pts.lo < pts.value && pts.hi in pts.value..60, "${pts.lo} ${pts.value} ${pts.hi}")
        val next = Composer.round(ExamMath, kid, 8, p, Rng(9), t)
        assertEquals(8, next.size); assertEquals(8, next.map { it.key }.toSet().size)
        // Always half and half, in turn, as in the exam; what was missed is in it.
        for (seed in 1L..200L) {
            val r = Composer.round(ExamMath, kid, 8, p, Rng(seed), t)
            assertEquals(listOf(1, 2, 1, 2, 1, 2, 1, 2), r.map { ExamSkill.of(it.skill)!!.part }, "$seed")
            assertTrue(r.any { it.skill == "ex_eq" } && r.any { it.skill == "ex_sim" }, "$seed ${r.map { it.key }}")
            assertTrue(r.groupBy { it.skill }.all { it.value.size <= 2 })
        }
    }

    @Test fun whoKnowsTheEasyOnesLeavesThemQuickly() {
        fun play(right: (Item) -> Boolean): Pair<List<Double>, ExamReport.Points> {
            val p = Progress(zone); var t = t0; val rng = Rng(3); val betas = ArrayList<Double>()
            repeat(18) { k -> for (it in Composer.round(ExamMath, p.kids["k"], 8, p, rng, t)) { betas += it.beta; ans(p, it, right(it), t); t += 60_000 }; if (k % 3 == 2) t += day }
            return betas to ExamReport.points(p.kids["k"]!!.exam)!!
        }
        val (strong, top) = play { true }
        assertTrue(strong.drop(44).average() > 0.6, "the last rounds are hard: ${strong.drop(44).average()}")
        assertTrue(strong.take(22).average() < 0.4)
        assertTrue(top.value >= 56, "${top.value}")
        val (weak, low) = play { it.beta < -0.2 }
        assertTrue(weak.drop(60).average() < 0.3 && low.value in 10..35, "${weak.drop(60).average()} ${low.value}")
        // A guesser gets a guesser's points.
        val dice = Rng(8); val (_, guess) = play { dice.nextInt(4) == 0 }
        assertTrue(guess.value in 10..24, "${guess.value}")
        for (s in ExamSkill.entries) assertTrue(Exam.byTopic.getValue(s).any { it.beta > 1 }, "${s.id} has nothing hard")
    }

    @Test fun knownMeansRightOnDifferentDaysAndIsLostWhenForgotten() {
        val p = Progress(zone); val qs = Exam.byTopic.getValue(ExamSkill.POW).flatMap { t -> (0..9).map { Exam.item(t, it) } }.iterator()
        fun go(ok: Boolean, d: Int, a: Attempt = Attempt.FIRST) = ans(p, qs.next(), ok, t0 + d * day + seq * 1000, a)
        repeat(6) { go(true, 0) }
        val topic = p.kids["k"]!!.exam.getValue(ExamSkill.POW)
        assertFalse(topic.known, "one day is not enough")
        repeat(2) { go(true, 1) }
        assertTrue(topic.known && p.kids["k"]!!.skill("ex_pow")!!.mastered)
        assertFalse(topic.dueOn(p.dayOf(t0 + 2 * day))); assertTrue(topic.dueOn(p.dayOf(t0 + 4 * day)))
        go(false, 5, Attempt.RETEST); assertTrue(topic.known, "a retest moves nothing")
        go(false, 6)
        assertFalse(topic.known || p.kids["k"]!!.skill("ex_pow")!!.mastered, "forgotten")
        val (w, right, all) = ExamReport.weeks(listOf(topic), p.dayOf(t0 + 6 * day)).last()
        assertEquals(java.time.DayOfWeek.MONDAY, java.time.LocalDate.ofEpochDay(w).dayOfWeek)
        assertTrue(right <= all)
        assertEquals(9, ExamReport.weeks(listOf(topic), p.dayOf(t0 + 6 * day)).sumOf { it.third })
    }

    @Test fun aKindMissedTwiceIsNamedForTheParentAndComesBackWithOtherNumbers() {
        val p = Progress(zone); val t = Exam.templates.first { it.id == "inverse" }
        for (s in ExamSkill.entries) for (k in 0..1) ans(p, Exam.item(Exam.byTopic.getValue(s)[k], 1), true, t0 + seq * 1000)
        ans(p, Exam.item(t, 3), false, t0 + day); ans(p, Exam.item(t, 4), false, t0 + day + 1000)
        val kid = p.kids["k"]!!
        assertEquals("Mărimi invers proporționale", ExamReport.mistakes(kid.exam).single().kind.name())
        val r = ExamComposer.round(kid, p.dayOf(t0 + 2 * day), Rng(1))
        assertTrue(r.any { it.exam!!.template === t && it.key != Exam.key(t, 4) }, r.map { it.key }.toString())
    }

    @Test fun whatIsSharedHasNoNameAndEachAnswerGoesOnce() {
        val c = Child("kid1abcd", "Ana", 8, 0, program = Program.RO_EN8_2027, share = "0123456789abcdef0123456789abcdef", stature = listOf(Child.Sample(t0, 161)))
        assertEquals(c.share, Child.decode(c.id, c.encode())!!.share)
        assertEquals("", Child.decode(c.id, c.encode().replace("share=0123", "share=zz23"))!!.share)
        val recs = (1L..250L).map { Rec.Ans(it, Answer(t0 + it * 1000, if (it % 2 == 0L) c.id else "other123", "ex_eq", "ex_eq:eqsub.3", "−4", false, 9000, 180_000, Attempt.FIRST, Input.REMOTE)) } +
            Rec.Height(251, t0, c.id, 161)
        val b = Share.batch(c.id, 0, recs.asSequence())
        assertEquals(125, b.answers.size); assertEquals(250, b.upTo)
        assertEquals(0, Share.batch(c.id, b.upTo, recs.asSequence()).answers.size)
        val s = Share.body(c, "a1b2.c3d4e5", "2026.12.28-g72b6ad47", b)
        for (never in listOf("Ana", c.id, "a1b2", "161")) assertFalse("\"$never" in s || never in s.substringBefore("answers"), never)
        assertTrue("[2,${(t0 + 2000) / 1000},\"ex_eq\",\"ex_eq:eqsub.3\",\"−4\",0,9000,\"fr\"]" in s)
        java.io.File("../tools/stats/test/lessons.json").let { f -> if (f.exists()) assertEquals(f.readText().trim(), Share.body(c, "a1b2.c3d4e5", "2026.12.28-g72b6ad47", Share.Batch(b.answers.take(2), 4))) }
    }

    @Test fun mathTextReadsWhatTheTemplatesWrite() {
        assertEquals("3√2/2 + (x + 1)^2", MathText.plain("{3√{2}/2} + (x + 1)^{2}"))
        assertFailsWith<IllegalArgumentException> { MathText.parse("{3/4") }
        assertEquals("{−", "{−"); assertEquals("−{3/4}", q(-6, 8).text); assertEquals("6√{2}", root(1, 72).text); assertEquals("{√{6}/3}", rootOver(1, 6, 3).text)
    }
}
