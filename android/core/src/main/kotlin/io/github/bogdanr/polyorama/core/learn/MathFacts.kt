package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The items of the L0 maths skills ([MathSkill]), each with its cards, its "Uite cum" line and a
 * starting difficulty (plan §4).
 *
 * - Wrong cards are the errors children really make: one off when counting on or back, the forgotten
 *   ten, the units taken the wrong way round (52 − 17 = 45), the neighbouring times-table fact
 *   (Campbell & Graham 1985). [CHOICES] cards (owner 2026-12-12: five, not three, so a guess rarely scores);
 *   the right one takes any rank among them, so no "never the smallest" cue (Haladyna, Downing & Rodriguez 2002).
 * - Strategies are the school's: complete to 10, doubles and near doubles, tens then units, a known
 *   fact for a harder one (Baroody 2006; Gersten et al. 2009).
 * - Written as at school: − × : signs, Romanian with comma-below ș/ț. Keys use ASCII (`-`, `x`, `/`).
 *
 * Deterministic for a given [Rng]: the Composer seeds it per round, the tests per case.
 */
object MathFacts {
    /** The cards of a maths answer (owner 2026-12-12: "5 în loc de 3, ca să diminuăm factorul de ghiceală"). */
    const val CHOICES = 5

    private const val M = "−"
    private const val X = "×"

    /** Every item of a fact skill (cards freshly shuffled), or [n] new ones of a skill too large to list. */
    fun candidates(skill: MathSkill, rng: Rng, n: Int = 40): List<Item> = when (skill) {
        MathSkill.BOND10 -> (1..9).map { bond(it, rng) }
        MathSkill.ADD10 -> grid(1..9, 1..9).filter { (a, b) -> a + b <= 10 }.map { (a, b) -> add(skill, a, b, rng) }
        MathSkill.SUB10 -> grid(2..10, 1..10).filter { (a, b) -> b <= a }.map { (a, b) -> sub(skill, a, b, rng) }
        MathSkill.ADD20 -> grid(2..9, 2..9).filter { (a, b) -> a + b > 10 }.map { (a, b) -> add(skill, a, b, rng) }
        MathSkill.SUB20 -> grid(11..18, 2..9).filter { (a, b) -> a - b in 1..9 && a % 10 < b }.map { (a, b) -> sub(skill, a, b, rng) }
        MathSkill.MUL -> grid(2..10, 2..10).map { (a, b) -> mul(a, b, rng) }
        MathSkill.DIV -> grid(2..10, 2..10).map { (q, b) -> div(q * b, b, rng) }
        MathSkill.LINE20 -> (1..19).map { line(skill, 20, it) }
        MathSkill.LINE100 -> (1..99).map { line(skill, 100, it) }
        MathSkill.LINE1000 -> (1..99).map { line(skill, 1000, it * 10) }
        MathSkill.LINE10000 -> (1..99).map { line(skill, 10_000, it * 100) }
        MathSkill.ADDSUB100, MathSkill.ADDSUB1000, MathSkill.DIVREM -> fresh(skill, rng, n)
    }

    /** The item with this [key] (a retest from an earlier day, a replayed answer); null if it doesn't parse. */
    fun byKey(key: String, rng: Rng): Item? {
        val skill = MathSkill.of(key.substringBefore(':')) ?: return null
        val e = key.substringAfter(':', "")
        fun two(sep: Char): Pair<Int, Int>? {
            val p = e.split(sep)
            if (p.size != 2) return null
            val a = p[0].toIntOrNull() ?: return null
            val b = p[1].toIntOrNull() ?: return null
            return if (a >= 0 && b > 0) a to b else null
        }
        return when (skill) {
            MathSkill.BOND10 -> e.toIntOrNull()?.takeIf { it in 1..9 }?.let { bond(it, rng) }
            MathSkill.ADD10, MathSkill.ADD20 -> two('+')?.let { (a, b) -> add(skill, a, b, rng) }
            MathSkill.SUB10, MathSkill.SUB20 -> two('-')?.takeIf { (a, b) -> b <= a }?.let { (a, b) -> sub(skill, a, b, rng) }
            MathSkill.ADDSUB100, MathSkill.ADDSUB1000 ->
                two('+')?.let { (a, b) -> addBig(skill, a, b, rng) }
                    ?: two('-')?.takeIf { (a, b) -> b < a }?.let { (a, b) -> subBig(skill, a, b, rng) }
            MathSkill.MUL -> two('x')?.takeIf { (a, _) -> a > 0 }?.let { (a, b) -> mul(a, b, rng) }
            MathSkill.DIV -> two('/')?.takeIf { (c, b) -> c > 0 && c % b == 0 }?.let { (c, b) -> div(c, b, rng) }
            MathSkill.DIVREM -> two('/')?.takeIf { (a, b) -> b > 1 && a % b != 0 && a > b }?.let { (a, b) -> divRem(a, b, rng) }
            MathSkill.LINE20 -> e.toIntOrNull()?.takeIf { it in 0..20 }?.let { line(skill, 20, it) }
            MathSkill.LINE100 -> e.toIntOrNull()?.takeIf { it in 0..100 }?.let { line(skill, 100, it) }
            MathSkill.LINE1000 -> e.toIntOrNull()?.takeIf { it in 0..1000 }?.let { line(skill, 1000, it) }
            MathSkill.LINE10000 -> e.toIntOrNull()?.takeIf { it in 0..10_000 }?.let { line(skill, 10_000, it) }
        }
    }

    // --- builders ---

    private fun bond(a: Int, rng: Rng): Item {
        val x = 10 - a
        return Item(
            key = "bond10:$a", skill = MathSkill.BOND10.id, prompt = "$a + ? = 10", answer = "$x",
            choices = cards(x, listOf(x - 1, x - 2), listOf(x + 1, x + 2), rng), how = "$a și $x fac 10",
            beta = -0.8 + 0.2 * (min(a, x) - 1) - (if (a == 5) 0.4 else 0.0), solved = "$a + $x = 10",
        )
    }

    private fun add(skill: MathSkill, a: Int, b: Int, rng: Rng): Item {
        val s = a + b
        val lo = min(a, b)
        val hi = max(a, b)
        // Complete the first term to 10, unless it is the small one (2 + 9: 9 + 1 = 10, then 10 + 1).
        val c = if (a >= b || a >= 5) a else b
        val how = when {
            a == b -> "Dublul lui $a: $s"
            s > 10 -> "$c + ${10 - c} = 10, apoi 10 + ${s - 10} = $s"
            abs(a - b) == 1 -> "$lo + $lo = ${2 * lo}, deci $a + $b = $s"
            s == 10 -> "$a și $b fac 10"
            lo == 1 -> "După $hi vine $s"
            else -> "Pornești de la $hi și mai numeri $lo: ${(hi + 1..s).joinToString(", ")}"
        }
        var beta = if (s > 10) -0.4 + 0.12 * (s - 11) + 0.1 * (lo - 2) else -1.0 + 0.1 * s + 0.1 * (lo - 1)
        if (a == b) beta -= 0.5 else if (abs(a - b) == 1) beta -= 0.25
        if (lo == 1) beta -= 0.4
        if (s > 10 && hi == 9) beta -= 0.2
        val below = if (s > 10) listOf(s - 1, s - 10, s - 2) else listOf(s - 1, s - 2)
        return Item("${skill.id}:$a+$b", skill.id, "$a + $b", "$s", cards(s, below, listOf(s + 1, s + 2), rng), how, beta)
    }

    private fun sub(skill: MathSkill, a: Int, b: Int, rng: Rng): Item {
        val d = a - b
        val u = a % 10
        val cross = a > 10 && u < b
        val how = when {
            cross -> "$a $M $u = 10, apoi 10 $M ${b - u} = $d"
            b == a -> "Dacă iei tot, rămâne 0"
            b == 1 -> "Înainte de $a vine $d"
            b <= 3 -> "Pornești de la $a și numeri înapoi $b: ${(a - 1 downTo d).joinToString(", ")}"
            a == 10 -> "$b și $d fac 10"
            else -> "Gândește adunarea: $b + $d = $a"
        }
        var beta = if (cross) 0.1 * (b - u - 1) - (if (b == 9) 0.2 else 0.0) else -0.9 + 0.08 * a + 0.06 * b
        if (b == 1) beta -= 0.4
        if (b == a) beta -= 0.6
        // 12 − 5 = 13: the units taken the wrong way round (5 − 2); 9 − 3 = 12: added instead.
        val above = if (cross) listOf(10 + (b - u), d + 1, d + 2) else listOf(d + 1, d + 2, a + b)
        return Item("${skill.id}:$a-$b", skill.id, "$a $M $b", "$d", cards(d, listOf(d - 1, d - 2), above, rng), how, beta)
    }

    private fun addBig(skill: MathSkill, a: Int, b: Int, rng: Rng): Item {
        val s = a + b
        val unit = if (skill == MathSkill.ADDSUB1000) 100 else 10
        val ha = a / unit * unit
        val hb = b / unit * unit
        val ra = a - ha
        val rb = b - hb
        val how = when {
            ra == 0 && rb == 0 -> "${a / unit} ${word(unit)} + ${b / unit} ${word(unit)} = ${s / unit} ${word(unit)} = $s"
            rb == 0 -> "$ha + $hb = ${ha + hb}, ${ha + hb} + $ra = $s"
            ra + rb < unit -> "$ha + $hb = ${ha + hb}, $ra + $rb = ${ra + rb}, deci $s"
            else -> "$ha + $hb = ${ha + hb}, $ra + $rb = ${ra + rb}, ${ha + hb} + ${ra + rb} = $s"
        }
        val cross = (a % 10) + (b % 10) >= 10 || (unit == 100 && ra + rb >= 100)
        val beta = when {
            ra == 0 && rb == 0 -> -0.8
            cross -> 0.4
            else -> -0.2
        }
        // The forgotten carry gives s − 10 (or s − 100); slips stay on the numbers' own grain (tens for 340 + 280).
        val g = unit / 10
        val carry = if ((a % 10) + (b % 10) >= 10) s - 10 else if (unit == 100 && ra + rb >= 100) s - 100 else null
        val below = listOfNotNull(carry, s - g, s - 10 * g)
        return Item("${skill.id}:$a+$b", skill.id, "$a + $b", "$s", cards(s, below, listOf(s + g, s + 10 * g), rng, g), how, beta)
    }

    private fun subBig(skill: MathSkill, a: Int, b: Int, rng: Rng): Item {
        val d = a - b
        val unit = if (skill == MathSkill.ADDSUB1000) 100 else 10
        val hb = b / unit * unit
        val rb = b - hb
        val how = when {
            a % unit == 0 && rb == 0 -> "${a / unit} ${word(unit)} $M ${hb / unit} ${word(unit)} = ${d / unit} ${word(unit)} = $d"
            rb == 0 -> "$a $M $hb = $d"
            hb == 0 -> "$a $M $rb = $d"
            else -> "$a $M $hb = ${a - hb}, ${a - hb} $M $rb = $d"
        }
        val cross = a % 10 < b % 10 || (unit == 100 && a % 100 < b % 100)
        val beta = when {
            a % unit == 0 && rb == 0 -> -0.8
            cross -> 0.5
            else -> -0.1
        }
        // 52 − 17 = 45: the smaller digit taken from the larger (530 − 170 = 440 one place up).
        val g = unit / 10
        val swapped = (a / (10 * g) - b / (10 * g)) * 10 * g + abs(a / g % 10 - b / g % 10) * g
        val above = listOfNotNull(if (a / g % 10 < b / g % 10) swapped else null, d + 10 * g, d + g)
        return Item("${skill.id}:$a-$b", skill.id, "$a $M $b", "$d", cards(d, listOf(d - g, d - 10 * g), above, rng, g), how, beta)
    }

    private val tableEase = mapOf(2 to -1.0, 10 to -1.0, 5 to -0.7, 3 to -0.3, 4 to -0.2, 9 to 0.0, 6 to 0.3, 7 to 0.5, 8 to 0.5)
    private val easiestFirst = listOf(2, 10, 5, 4, 9, 3, 6, 8, 7)

    private fun mulBeta(a: Int, b: Int) = ((tableEase[a] ?: 0.0) + (tableEase[b] ?: 0.0)) / 2 - (if (a == b) 0.2 else 0.0)

    /** The derived-fact strategy of [a] × [b] (from the easier table in it), for "Uite cum". */
    internal fun derived(a: Int, b: Int): String {
        val p = a * b
        if (a == 1 || b == 1) return "Orice număr înmulțit cu 1 rămâne la fel: $p"
        val f = easiestFirst.first { it == a || it == b }
        val m = if (f == b) a else b
        return when (f) {
            2 -> "Dublul lui $m: $p"
            10 -> "$m zeci = $p"
            5 -> "$m $X 10 = ${m * 10}, jumătate: $p"
            4 -> "$m $X 2 = ${m * 2}, iar dublul lui ${m * 2} e $p"
            9 -> "$m $X 10 $M $m = ${m * 10} $M $m = $p"
            3 -> "$m $X 2 + $m = ${m * 2} + $m = $p"
            6 -> "$m $X 5 + $m = ${m * 5} + $m = $p"
            8 -> "$m $X 4 = ${m * 4}, iar dublul lui ${m * 4} e $p"
            else -> "$m $X 5 + $m $X 2 = ${m * 5} + ${m * 2} = $p"
        }
    }

    private fun mul(a: Int, b: Int, rng: Rng): Item = mulItem(MathSkill.MUL.id, a, b, derived(a, b), rng)

    /** A × fact of skill [skillId] (key `<skillId>:<a>x<b>`), with [how] as its "Uite cum". */
    internal fun mulItem(skillId: String, a: Int, b: Int, how: String, rng: Rng, intro: Boolean = false): Item {
        val p = a * b
        // The neighbouring facts of the table, and the sum for "times" read as "plus"; then the facts one further.
        val below = shuffled(listOf(a * (b - 1), (a - 1) * b), rng) + (a + b) + shuffled(listOf(a * (b - 2), (a - 1) * (b - 1)), rng)
        val above = shuffled(listOf(a * (b + 1), (a + 1) * b), rng) + shuffled(listOf(a * (b + 2), (a + 1) * (b + 1)), rng)
        return Item("$skillId:${a}x$b", skillId, "$a $X $b", "$p", cards(p, below, above, rng), how, mulBeta(a, b), intro = intro)
    }

    private fun div(c: Int, b: Int, rng: Rng): Item {
        val q = c / b
        return Item(
            "div:$c/$b", MathSkill.DIV.id, "$c : $b", "$q", cards(q, listOf(q - 1, q - 2), listOf(q + 1, q + 2), rng),
            "$c : $b = $q, pentru că $q $X $b = $c", mulBeta(q, b) + 0.2,
        )
    }

    private fun divRem(a: Int, b: Int, rng: Rng): Item {
        val q = a / b
        val r = a % b
        val ans = "$q rest $r"
        // A remainder as large as the divisor (one group too few), and a slip in the remainder.
        val wrong = listOfNotNull(
            if (q >= 1) "${q - 1} rest ${r + b}" else null,
            "$q rest ${if (r + 1 < b) r + 1 else r - 1}",
            "${q + 1} rest $r",
            if (q >= 1) "${q - 1} rest $r" else null,
            "$q rest ${if (r + 1 < b && r >= 1) r - 1 else r + b}",
            "${q + 1} rest ${if (r + 1 < b) r + 1 else r - 1}",
        )
        return Item(
            "divrem:$a/$b", MathSkill.DIVREM.id, "$a : $b", ans, cardsOf(ans, wrong, rng),
            "$q $X $b = ${q * b}, $a $M ${q * b} = $r, deci $q rest $r",
            -0.2 + 0.1 * (b - 5) + (if (q > 9) 0.2 else 0.0), solved = "$a : $b = $ans",
        )
    }

    private fun line(skill: MathSkill, hi: Int, t: Int): Item {
        val mid = hi / 2
        val spec = LineSpec(0, hi, t)
        // Near 0, the middle or the end is easy; far from all three is hard.
        val dist = minOf(t, abs(t - mid), hi - t).toDouble() / (hi / 4.0)
        return Item("${skill.id}:$t", skill.id, "$t", "$t", how = lineWay(spec), beta = -0.6 + dist, line = spec)
    }

    /**
     * The way to a number on the line, by its place value (owner 2026-12-17: "how he should think about this"):
     * "84 înseamnă 8 zeci și 4 unități: 8 salturi de 10, apoi 4 pași." The wall draws the same jumps.
     */
    internal fun lineWay(l: LineSpec): String {
        val t = l.target
        val a = (t - l.lo) / l.jump
        val b = (t - l.lo - a * l.jump) / l.small
        fun many(n: Int, one: String, more: String) = if (n == 1) "1 $one" else "$n $more"
        fun part(unit: Int, n: Int) = when (unit) {
            1 -> many(n, "unitate", "unități")
            10 -> many(n, "zece", "zeci")
            100 -> many(n, "sută", "sute")
            else -> many(n, "mie", "mii")
        }
        fun moves(unit: Int, n: Int) = if (unit == 1) many(n, "pas", "pași") else many(n, "salt de $unit", "salturi de $unit")
        val name = listOfNotNull(part(l.jump, a).takeIf { a > 0 }, part(l.small, b).takeIf { b > 0 }).joinToString(" și ")
        val way = listOfNotNull(moves(l.jump, a).takeIf { a > 0 }, moves(l.small, b).takeIf { b > 0 }).joinToString(", apoi ")
        return if (t == l.lo) "$t e chiar la început." else "$t înseamnă $name: $way."
    }

    // --- large skills: fresh random items ---

    private fun fresh(skill: MathSkill, rng: Rng, n: Int): List<Item> {
        val out = LinkedHashMap<String, Item>()
        var tries = 0
        while (out.size < n && tries++ < n * 20) {
            val it = when (skill) {
                MathSkill.ADDSUB100 -> addSub(skill, rng, 10)
                MathSkill.ADDSUB1000 -> addSub(skill, rng, 100)
                else -> randomDivRem(rng)
            }
            out.putIfAbsent(it.key, it)
        }
        return out.values.toList()
    }

    /** Two-digit (unit 10) or three-digit (unit 100) sums and differences: round numbers, without and with crossing. */
    private fun addSub(skill: MathSkill, rng: Rng, unit: Int): Item {
        val top = unit * 10
        while (true) {
            val kind = rng.nextInt(5)
            if (kind == 0) {
                val a = unit * (1 + rng.nextInt(8))
                return if (rng.nextInt(2) == 0) addBig(skill, a, unit * (1 + rng.nextInt(9 - a / unit)), rng)
                else { val big = a + unit; subBig(skill, big, unit * (1 + rng.nextInt(big / unit - 1)), rng) }
            }
            // Three-digit numbers in tens (340 + 280), two-digit in units.
            val step = unit / 10
            val a = step * (unit / step + rng.nextInt((top - unit) / step))
            val b = step * (unit / step + rng.nextInt((top - unit) / step))
            val crossAdd = (a / step % 10) + (b / step % 10) >= 10
            val crossSub = a / step % 10 < b / step % 10
            when (kind) {
                1 -> if (!crossAdd && a + b < top) return addBig(skill, a, b, rng)
                2 -> if (crossAdd && a + b < top) return addBig(skill, a, b, rng)
                3 -> if (!crossSub && a - b >= unit) return subBig(skill, a, b, rng)
                else -> if (crossSub && a - b >= step) return subBig(skill, a, b, rng)
            }
        }
    }

    private fun randomDivRem(rng: Rng): Item {
        while (true) {
            val b = 2 + rng.nextInt(8)
            val q = 2 + rng.nextInt(9)
            val r = 1 + rng.nextInt(b - 1)
            val a = q * b + r
            if (a <= 99) return divRem(a, b, rng)
        }
    }

    // --- cards ---

    /**
     * The right card and two wrong ones, shuffled. The answer is the smallest, the middle or the largest
     * of the three with equal odds: two errors from [below], one from each side, or two from [above]
     * (each list most common error first; one of the first three is taken).
     */
    /**
     * [answer] and [CHOICES] − 1 wrong cards: the likely mistakes of [below] and [above] first, then neighbours on the
     * numbers' own [grain] (tens for 340 + 280). How many fall below is drawn, so the right card takes any rank.
     */
    private fun cards(answer: Int, below: List<Int>, above: List<Int>, rng: Rng, grain: Int = 1): List<String> {
        val wrong = CHOICES - 1
        val lo = (below + (1..wrong).map { answer - it * grain }).filter { it in 0 until answer }.distinct()
        val hi = (above.filter { it > answer } + (1..wrong).map { answer + it * grain }).distinct()
        val fromLo = minOf(rng.nextInt(CHOICES), lo.size)
        val picks = some(lo, fromLo, rng) + some(hi, wrong - fromLo, rng)
        return shuffled((picks + answer).map { "$it" }, rng)
    }

    private fun some(xs: List<Int>, n: Int, rng: Rng): List<Int> = shuffled(xs.take(maxOf(n, 3)), rng).take(n)

    private fun cardsOf(answer: String, wrong: List<String>, rng: Rng): List<String> {
        val pool = wrong.filter { it != answer }.distinct().toMutableList()
        while (pool.size > CHOICES - 1) pool.removeAt(rng.nextInt(pool.size))
        return shuffled(pool + answer, rng)
    }

    private fun <T> shuffled(xs: List<T>, rng: Rng): List<T> {
        val a = xs.toMutableList()
        for (i in a.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val t = a[i]; a[i] = a[j]; a[j] = t
        }
        return a
    }

    private fun grid(xs: IntRange, ys: IntRange) = xs.flatMap { x -> ys.map { y -> x to y } }

    private fun word(unit: Int) = if (unit == 100) "sute" else "zeci"
}
