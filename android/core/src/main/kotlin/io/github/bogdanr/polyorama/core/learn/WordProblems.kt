package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * A word problem (learn-v2 LW): [text] shown and read aloud, [answer] its closing line, and what its
 * figure needs ([Figure]): the two quantities' [names], the smaller first as a bar model is drawn, their
 * values [small] and [big], the [ratio], [diff] and [sum]; for mersul invers the [chain] of numbers, the
 * [ops] between them and their inverses ([undo]).
 */
data class Problem(
    val kind: ProblemSkill,
    val text: String,
    val answer: String,
    val names: List<String> = emptyList(),
    val small: Int = 0,
    val big: Int = 0,
    val ratio: Int = 1,
    val diff: Int = 0,
    val sum: Int = 0,
    val chain: List<Int> = emptyList(),
    val ops: List<String> = emptyList(),
    val undo: List<String> = emptyList(),
)

/**
 * Word problems as taught in clasa a III-a and a IV-a and asked at the colleges' tests (plan v1 §4: Vianu
 * "Micii Campioni", Lazăr, Moisil): metoda figurativă (sum and difference, sum and ratio, difference and
 * ratio: Ng & Lee 2009, Fuchs et al. 2004 on schemas) and mersul invers. Each is solved in steps, one
 * operation each, with the figure growing as it goes ([Figure]).
 *
 * - A fixed bank per type ([BANK] problems, made from a fixed seed): the keys are stable, a problem
 *   missed comes back as itself, and its voice recording is made once.
 * - Wrong cards are the mistakes children make: adding the difference instead of taking it out, dividing
 *   the sum by two, giving the other child's number, undoing a step the wrong way.
 * - Romanian as at school: "48 de nuci" but "12 nuci", "Câte nuci" but "Câți pești"; no child of the
 *   family is ever named (the names are the usual textbook ones).
 *
 * Keys: `sumdiff:<small>:<diff>:<ctx>`, `sumratio:<small>:<ratio>:<ctx>`, `diffratio:<small>:<ratio>:<ctx>`,
 * `backwards:<start>:<pattern>:<m>:<x>`.
 */
object WordProblems {
    const val BANK = 40
    /** Problems solved alone before the numbers may grow ([small] until then). */
    const val SMALL_UNTIL = 2
    /** The largest number a "small" problem has. */
    const val SMALL_MAX = 60

    /** Every number of the problem at most [SMALL_MAX]. */
    fun small(it: Item): Boolean = it.problem?.let { p -> maxOf(p.sum, p.big, p.chain.maxOrNull() ?: 0) <= SMALL_MAX } ?: true

    private class Noun(val pl: String, val masc: Boolean) {
        val howMany get() = if (masc) "Câți" else "Câte"
        val many get() = if (masc) "mulți" else "multe"
    }

    private val NOUNS = listOf(
        Noun("nuci", false), Noun("timbre", false), Noun("creioane", false), Noun("mere", false), Noun("cărți", false),
        Noun("bile", false), Noun("cartonașe", false), Noun("nasturi", true), Noun("pești", true), Noun("lei", true),
    )
    private val PAIRS = listOf(
        "Ana" to "Mihai", "Ioana" to "Andrei", "Maria" to "Victor", "Elena" to "Radu",
        "Sara" to "Matei", "Irina" to "Dan", "Bianca" to "Luca", "Daria" to "Tudor",
    )
    private val CONTEXTS = PAIRS.size * NOUNS.size

    /** "48 de nuci", "12 nuci", "100 de lei", "112 lei": from 20 up (and round hundreds) the number takes "de". */
    fun count(n: Int, noun: String): String = if (n % 100 == 0 || n % 100 >= 20) "$n de $noun" else "$n $noun"

    private val banks: Map<ProblemSkill, List<Item>> by lazy { ProblemSkill.entries.associateWith(::bank) }

    fun candidates(skill: ProblemSkill): List<Item> = banks.getValue(skill)

    fun byKey(key: String): Item? {
        val f = key.split(':')
        val n = f.drop(1).map { it.toIntOrNull() ?: return null }
        return try {
            when (ProblemSkill.of(f[0])) {
                ProblemSkill.SUM_DIFF -> if (n.size == 3) sumDiff(n[0], n[1], n[2]) else null
                ProblemSkill.SUM_RATIO -> if (n.size == 3) sumRatio(n[0], n[1], n[2]) else null
                ProblemSkill.DIFF_RATIO -> if (n.size == 3) diffRatio(n[0], n[1], n[2]) else null
                ProblemSkill.BACKWARDS -> if (n.size == 4) backwards(n[0], n[1], n[2], n[3]) else null
                null -> null
            }
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun bank(kind: ProblemSkill): List<Item> {
        val rng = Rng(7_000L + kind.ordinal)
        val out = LinkedHashMap<String, Item>()
        var guard = 0
        while (out.size < BANK && guard++ < 20_000) {
            val it = try { random(kind, rng) } catch (e: IllegalArgumentException) { null } ?: continue
            out.putIfAbsent(it.key, it)
        }
        return out.values.toList()
    }

    /** Small numbers more often than large ones: a skewed pick in [lo]..[hi]. */
    private fun some(rng: Rng, lo: Int, hi: Int): Int = lo + rng.nextInt(rng.nextInt(hi - lo + 1) + 1)

    private fun random(kind: ProblemSkill, rng: Rng): Item? = when (kind) {
        ProblemSkill.SUM_DIFF -> sumDiff(some(rng, 4, 120), some(rng, 2, 60), rng.nextInt(CONTEXTS)).takeIf { it.problem!!.sum <= 300 }
        ProblemSkill.SUM_RATIO -> sumRatio(some(rng, 3, 60), 2 + rng.nextInt(5), rng.nextInt(CONTEXTS)).takeIf { it.problem!!.sum <= 300 }
        ProblemSkill.DIFF_RATIO -> diffRatio(some(rng, 3, 60), 2 + rng.nextInt(5), rng.nextInt(CONTEXTS)).takeIf { it.problem!!.big <= 300 }
        ProblemSkill.BACKWARDS -> backwards(some(rng, 2, 30), rng.nextInt(PATTERNS), 2 + rng.nextInt(8), some(rng, 2, 30))
    }

    // --- metoda figurativă ---

    private class Ctx(ctx: Int) {
        private val pair = PAIRS[Math.floorMod(ctx, CONTEXTS) / NOUNS.size]
        val noun = NOUNS[Math.floorMod(ctx, CONTEXTS) % NOUNS.size]
        /** The one with fewer is named first in the text every other time (no "the second has more" cue). */
        val small: String = if (ctx % 2 == 0) pair.first else pair.second
        val big: String = if (ctx % 2 == 0) pair.second else pair.first
        val both = "${pair.first} și ${pair.second}"
    }

    private fun sumDiff(a: Int, d: Int, ctx: Int): Item {
        require(a >= 2 && d >= 2 && ctx in 0 until CONTEXTS)
        val c = Ctx(ctx)
        val b = a + d
        val s = a + b
        val r = s - d
        val n = c.noun
        val text = "${c.both} au împreună ${count(s, n.pl)}. ${c.big} are cu ${count(d, n.pl)} mai mult decât ${c.small}. " +
            "${n.howMany} ${n.pl} are fiecare?"
        val steps = listOf(
            step("Cât rămâne fără partea în plus?", r, listOf(
                s + d to "Partea în plus nu se adună: o scoatem din total.",
                s to "Întâi scoatem partea în plus din total.",
                r / 2 to "Încă nu împărțim: întâi scoatem partea în plus.",
            ), "$s − $d = $r", "sumdiff:$a:$d:1"),
            step("Cât este o parte?", a, listOf(
                r to "Au rămas două părți egale: împărțim la 2.",
                (if (s % 2 == 0) s / 2 else null) to "Nu împărțim totul: împărțim ce a rămas fără partea în plus.",
                a + d to "O parte e cât are cel cu mai puțin.",
            ), "$r : 2 = $a", "sumdiff:$a:$d:2"),
            step("${n.howMany} ${n.pl} are ${c.big}?", b, listOf(
                a to "Atât are cel cu mai puțin; ${c.big} are în plus diferența.",
                r to "${c.big} are o parte și partea în plus.",
                b + d to "Partea în plus se adaugă o singură dată.",
            ), "$a + $d = $b", "sumdiff:$a:$d:3"),
        )
        return item(
            "${ProblemSkill.SUM_DIFF.id}:$a:$d:$ctx", ProblemSkill.SUM_DIFF, text, answerLine(c, a, b),
            -0.6 + 1.2 * s / 300.0, steps,
            Problem(ProblemSkill.SUM_DIFF, text, answerLine(c, a, b), listOf(c.small, c.big), a, b, 1, d, s),
        )
    }

    private fun sumRatio(a: Int, k: Int, ctx: Int): Item {
        require(a >= 2 && k in 2..9 && ctx in 0 until CONTEXTS)
        val c = Ctx(ctx)
        val b = a * k
        val s = a + b
        val n = c.noun
        val text = "${c.both} au împreună ${count(s, n.pl)}. ${c.big} are de $k ori mai ${n.many} ${n.pl} decât ${c.small}. " +
            "${n.howMany} ${n.pl} are fiecare?"
        val steps = listOf(
            step("Câte părți egale sunt în total?", k + 1, listOf(
                k to "Nu uita partea celui cu mai puțin.",
                k + 2 to "Cel cu mai puțin are o parte, ${c.big} are $k părți.",
                2 * k to "Cel cu mai puțin are o parte, ${c.big} are $k părți.",
            ), "1 + $k = ${k + 1}", "sumratio:$a:$k:1"),
            step("Cât este o parte?", a, listOf(
                (if (s % k == 0) s / k else null) to "Împărțim la toate părțile, și la partea celui cu mai puțin.",
                s - (k + 1) to "O parte se află împărțind totul la numărul de părți.",
                2 * a to "O parte se află împărțind totul la numărul de părți.",
            ), "$s : ${k + 1} = $a", "sumratio:$a:$k:2"),
            step("${n.howMany} ${n.pl} are ${c.big}?", b, listOf(
                a to "Aceasta e o singură parte; ${c.big} are $k părți.",
                s to "Acesta e totul; ${c.big} are $k părți.",
                b - a to "Înmulțim o parte cu $k.",
            ), "$a × $k = $b", "sumratio:$a:$k:3"),
        )
        return item(
            "${ProblemSkill.SUM_RATIO.id}:$a:$k:$ctx", ProblemSkill.SUM_RATIO, text, answerLine(c, a, b),
            -0.5 + 0.12 * (k - 2) + s / 400.0, steps,
            Problem(ProblemSkill.SUM_RATIO, text, answerLine(c, a, b), listOf(c.small, c.big), a, b, k, b - a, s),
        )
    }

    private fun diffRatio(a: Int, k: Int, ctx: Int): Item {
        require(a >= 2 && k in 2..9 && ctx in 0 until CONTEXTS)
        val c = Ctx(ctx)
        val b = a * k
        val d = b - a
        val n = c.noun
        val text = "${c.big} are de $k ori mai ${n.many} ${n.pl} decât ${c.small}, adică cu ${count(d, n.pl)} mai mult. " +
            "${n.howMany} ${n.pl} are fiecare?"
        val steps = listOf(
            step("Câte părți are ${c.big} în plus?", k - 1, listOf(
                k to "O parte din cele $k e la fel cu a celui cu mai puțin.",
                k + 1 to "La diferență nu adunăm partea celui cu mai puțin.",
                (if (k > 2) k - 2 else null) to "În plus sunt toate părțile, fără una.",
            ), "$k − 1 = ${k - 1}", "diffratio:$a:$k:1"),
            step("Cât este o parte?", a, listOf(
                (if (d % k == 0) d / k else null) to "Diferența are ${k - 1} părți, nu $k.",
                d to "Diferența are mai multe părți: o împărțim.",
                d - (k - 1) to "O parte se află prin împărțire.",
            ), "$d : ${k - 1} = $a", "diffratio:$a:$k:2"),
            step("${n.howMany} ${n.pl} are ${c.big}?", b, listOf(
                d to "Aceasta e diferența; ${c.big} are $k părți.",
                a to "Aceasta e o singură parte; ${c.big} are $k părți.",
                b + a to "Înmulțim o parte cu $k.",
            ), "$a × $k = $b", "diffratio:$a:$k:3"),
        )
        return item(
            "${ProblemSkill.DIFF_RATIO.id}:$a:$k:$ctx", ProblemSkill.DIFF_RATIO, text, answerLine(c, a, b),
            -0.4 + 0.12 * (k - 2) + b / 400.0, steps,
            Problem(ProblemSkill.DIFF_RATIO, text, answerLine(c, a, b), listOf(c.small, c.big), a, b, k, d, a + b),
        )
    }

    private fun answerLine(c: Ctx, a: Int, b: Int) = "${c.small} are ${count(a, c.noun.pl)}, iar ${c.big} are ${count(b, c.noun.pl)}."

    // --- mersul invers ---

    /** The two operations, in the order done: × then +, × then −, + then ×, − then ×, : then +. */
    private const val PATTERNS = 5

    private class Op(val sign: Char, val v: Int) {
        fun apply(n: Int): Int = when (sign) { '×' -> n * v; ':' -> n / v; '+' -> n + v; else -> n - v }
        fun undo(n: Int): Int = when (sign) { '×' -> n / v; ':' -> n * v; '+' -> n - v; else -> n + v }
        /** The same operation again instead of its inverse: the usual slip. */
        fun slip(n: Int): Int = apply(n)
        val shown get() = "${if (sign == '-') '−' else sign} $v"
        val inverse get() = when (sign) { '×' -> ": $v"; ':' -> "× $v"; '+' -> "− $v"; else -> "+ $v" }
        /** "L-am înmulțit cu 3" (first) / "am înmulțit rezultatul cu 3" (after "apoi"). */
        fun told(first: Boolean): String = when (sign) {
            '×' -> if (first) "L-am înmulțit cu $v" else "am înmulțit rezultatul cu $v"
            ':' -> if (first) "L-am împărțit la $v" else "am împărțit rezultatul la $v"
            '+' -> if (first) "I-am adunat $v" else "am adunat $v"
            else -> if (first) "Am scăzut din el $v" else "am scăzut $v"
        }
        /** Why going back changes it: "adunarea devine scădere". */
        val turned get() = when (sign) { '×' -> "înmulțirea devine împărțire"; ':' -> "împărțirea devine înmulțire"; '+' -> "adunarea devine scădere"; else -> "scăderea devine adunare" }
        /** "înainte să adun 7". */
        val before get() = when (sign) { '×' -> "înmulțesc cu $v"; ':' -> "împart la $v"; '+' -> "adun $v"; else -> "scad $v" }
    }

    private fun backwards(start: Int, pattern: Int, m: Int, x: Int): Item {
        require(start >= 2 && pattern in 0 until PATTERNS && m in 2..9 && x >= 2)
        val (o1, o2) = when (pattern) {
            0 -> Op('×', m) to Op('+', x)
            1 -> Op('×', m) to Op('-', x)
            2 -> Op('+', x) to Op('×', m)
            3 -> Op('-', x) to Op('×', m)
            else -> Op(':', m) to Op('+', x)
        }
        require(o1.sign != ':' || start % m == 0)
        val mid = o1.apply(start)
        require(mid >= 2)
        val r = o2.apply(mid)
        require(r >= 2 && r <= 400)
        // Three different numbers: a result equal to the start would answer itself.
        require(r != start && mid != start && mid != r)
        val text = "M-am gândit la un număr. ${o1.told(true)}, apoi ${o2.told(false)} și am obținut $r. La ce număr m-am gândit?"
        val answer = "Numărul este $start."
        val steps = listOf(
            step("Ce număr aveam înainte să ${o2.before}?", mid, listOf(
                o2.slip(r) to "Mergem înapoi: ${o2.turned}.", mid + 1 to null, r to "Întâi desfacem ultima operație.",
            ), "Facem invers: $r ${o2.inverse} = $mid", "backwards:$start:1"),
            step("La ce număr m-am gândit?", start, listOf(
                o1.slip(mid) to "Mergem înapoi: ${o1.turned}.", mid to "Mai e o operație de desfăcut.", start + 1 to null,
            ), "Facem invers: $mid ${o1.inverse} = $start", "backwards:$start:2"),
        )
        val beta = -0.5 + listOf(0.0, 0.1, 0.3, 0.4, 0.5)[pattern] + r / 250.0
        return item(
            "${ProblemSkill.BACKWARDS.id}:$start:$pattern:$m:$x", ProblemSkill.BACKWARDS, text, answer, beta, steps,
            Problem(ProblemSkill.BACKWARDS, text, answer, chain = listOf(start, mid, r), ops = listOf(o1.shown, o2.shown), undo = listOf(o1.inverse, o2.inverse)),
        )
    }

    // --- Care metodă? ---

    /** What the child calls each method (the cards of the first step). */
    val METHOD = mapOf(
        ProblemSkill.SUM_DIFF to "Sumă și diferență", ProblemSkill.SUM_RATIO to "Sumă și cât",
        ProblemSkill.DIFF_RATIO to "Diferență și cât", ProblemSkill.BACKWARDS to "Mersul invers",
    )
    private val CUES = mapOf(
        ProblemSkill.SUM_DIFF to "„Împreună” e suma, „cu … mai mult” e diferența: sumă și diferență",
        ProblemSkill.SUM_RATIO to "„Împreună” e suma, „de … ori” e câtul: sumă și cât",
        ProblemSkill.DIFF_RATIO to "„De … ori” e câtul, „cu … mai mult” e diferența: diferență și cât",
        ProblemSkill.BACKWARDS to "Știm doar ce a ieșit la sfârșit: mergem înapoi",
    )
    private val OTHERS = mapOf(
        ProblemSkill.SUM_DIFF to listOf(ProblemSkill.SUM_RATIO, ProblemSkill.DIFF_RATIO),
        ProblemSkill.SUM_RATIO to listOf(ProblemSkill.SUM_DIFF, ProblemSkill.DIFF_RATIO),
        ProblemSkill.DIFF_RATIO to listOf(ProblemSkill.SUM_RATIO, ProblemSkill.SUM_DIFF),
        ProblemSkill.BACKWARDS to listOf(ProblemSkill.SUM_DIFF, ProblemSkill.DIFF_RATIO),
    )

    /** Why the method [chosen] is wrong for a problem of [kind]. */
    private fun whyNot(kind: ProblemSkill, chosen: ProblemSkill): String = when {
        kind == ProblemSkill.BACKWARDS -> "E un singur număr, cu operații făcute pe rând: mergem înapoi."
        chosen == ProblemSkill.BACKWARDS -> "Sunt doi copii și ce au ei, nu un număr la care ne-am gândit."
        kind == ProblemSkill.SUM_DIFF && chosen == ProblemSkill.SUM_RATIO -> "Scrie „cu … mai mult”: e o diferență, nu „de … ori”."
        kind == ProblemSkill.SUM_RATIO && chosen == ProblemSkill.SUM_DIFF -> "Scrie „de … ori”: e un cât, nu o diferență."
        kind == ProblemSkill.DIFF_RATIO && chosen == ProblemSkill.SUM_RATIO -> "Nu știm cât au împreună; știm cu cât are unul mai mult."
        kind == ProblemSkill.DIFF_RATIO && chosen == ProblemSkill.SUM_DIFF -> "Nu știm cât au împreună, iar „de … ori” e un cât."
        else -> "Știm cât au împreună: e o sumă."
    }

    private val methodItems: List<Item> by lazy { ProblemSkill.entries.flatMap { k -> candidates(k).map(::methodOf) } }

    /** Every "Care metodă?" item: each problem of the four banks. */
    fun methods(): List<Item> = methodItems

    /** The "Care metodă?" item of problem [inner] (a problem key). */
    fun method(inner: String): Item? = byKey(inner)?.let(::methodOf)

    /** Problem [it] as "Care metodă?": which method (wide cards), then the method's first step; the rest is shown. */
    private fun methodOf(it: Item): Item {
        val kind = it.problem!!.kind
        val rng = Rng(it.key.hashCode().toLong())
        val cards = (OTHERS.getValue(kind) + kind).map { k -> METHOD.getValue(k) }.toMutableList()
        for (i in cards.size - 1 downTo 1) { val j = rng.nextInt(i + 1); val t = cards[i]; cards[i] = cards[j]; cards[j] = t }
        val which = Step(
            ask = "Ce fel de problemă este?", answer = METHOD.getValue(kind), choices = cards, how = CUES.getValue(kind),
            said = "Ce fel de problemă este?", mistakes = OTHERS.getValue(kind).associate { o -> METHOD.getValue(o) to whyNot(kind, o) },
            wide = true,
        )
        return it.copy(key = "${MethodSkill.id}:${it.key}", skill = MethodSkill.id, steps = listOf(which, it.steps[0]), beta = 0.0)
    }

    // --- shared ---

    /**
     * A step: [right] among two of [wrong] (the likely mistakes, each with why it is wrong: a child
     * gave the remainder for "one part" three times, "Uite cum" alone did not reach him), else neighbours; cards in a
     * fixed order per [seed].
     */
    private fun step(ask: String, right: Int, wrong: List<Pair<Int?, String?>>, how: String, seed: String): Step {
        val picks = LinkedHashSet<Int>()
        val why = HashMap<String, String>()
        for ((w, reason) in wrong) if (w != null && w > 0 && w != right && picks.size < 2 && picks.add(w)) reason?.let { why["$w"] = it }
        for (d in listOf(1, 2, 10, 3, 5)) for (w in listOf(right + d, right - d)) if (w > 0 && w != right && picks.size < 2) picks += w
        val rng = Rng(seed.hashCode().toLong())
        val cards = (picks + right).map { "$it" }.toMutableList()
        for (i in cards.size - 1 downTo 1) { val j = rng.nextInt(i + 1); val t = cards[i]; cards[i] = cards[j]; cards[j] = t }
        return Step(ask = ask, answer = "$right", choices = cards, how = how, said = ask, mistakes = why)
    }

    private fun item(key: String, kind: ProblemSkill, text: String, answer: String, beta: Double, steps: List<Step>, p: Problem) = Item(
        key = key, skill = kind.id, prompt = text, answer = answer, how = steps.joinToString("; ") { it.how },
        beta = beta, solved = answer, steps = steps, said = text, problem = p,
    )
}

/**
 * Backward fading (Renkl & Atkinson 2003; Atkinson, Renkl & Merrill 2003): a worked example first, then
 * the child does the last step, the last two, all of them. [plan] gives, for each problem of a round, how
 * many of its last steps the child does; 0 = the wall works it through and the child watches (OK goes on).
 */
object Fading {
    /** First tries before a type is done alone every time, and the recent accuracy that allows it. */
    const val WARM = 4
    const val SURE = 0.67
    /** Partly-solved problems right in a row before whole ones come back after a miss. */
    const val COMPLETIONS = 2

    fun steps(skill: Skill): Int = if (skill == ProblemSkill.BACKWARDS) 2 else 3

    fun plan(skill: Skill, st: Progress.Skill?): List<Int> {
        // "Care metodă?": four problems of mixed types, the child does both steps (which method, its first step).
        if (skill == MethodSkill) return listOf(2, 2, 2, 2)
        val n = steps(skill)
        val tries = st?.firstTotal ?: 0
        val recent = st?.recentAccuracy() ?: Double.NaN
        return when {
            tries == 0 -> listOf(0, 1, 2, n).map { minOf(it, n) }
            // A whole problem missed alone: back to a worked example, then the last step, the last two; whole problems
            // alone again after [COMPLETIONS] partly-solved ones right in a row (2026-12-11: after one guided success
            // a child got whole problems alone and missed them all).
            st != null && st.missedWhole && st.guidedRun < COMPLETIONS -> listOf(0, 1, n - 1)
            tries < WARM || !(recent >= SURE) -> listOf(n - 1, n, n)
            else -> listOf(n, n, n)
        }
    }
}
