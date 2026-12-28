package io.github.bogdanr.polyorama.core.learn.exam

import io.github.bogdanr.polyorama.core.learn.Figure
import io.github.bogdanr.polyorama.core.learn.Format
import io.github.bogdanr.polyorama.core.learn.Item
import io.github.bogdanr.polyorama.core.learn.LearnEnglish
import io.github.bogdanr.polyorama.core.learn.Pack
import io.github.bogdanr.polyorama.core.learn.Skill
import io.github.bogdanr.polyorama.core.learn.Track
import io.github.bogdanr.polyorama.core.photos.Rng
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What a child learns for: the general lessons, or one exam. Chosen by the parent, never guessed from the grade alone; the
 * year is part of it, because an exam changes.
 */
enum class Program(val id: String) {
    GENERAL(""),
    /** Romania's national exam at the end of clasa a VIII-a, June 2027 (programme: order 5.757/2026). */
    RO_EN8_2027("ro-en8-2027");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: GENERAL }
}

/**
 * The exam's maths topics, by the part that asks them as multiple choice: [part] 1 = numbers and algebra (Subiectul I),
 * 2 = geometry (Subiectul al II-lea). [weight]: how often a topic is one of the six questions of its part, our own count
 * from the official model for 2027 and the papers before it; only ratios matter.
 */
enum class ExamSkill(override val id: String, override val title: String, val titleEn: String, val part: Int, val weight: Double) : Skill {
    OPS("ex_ops", "Ordinea operațiilor", "Order of operations", 1, 1.0),
    FRAC("ex_frac", "Fracții", "Fractions", 1, 0.8),
    POW("ex_pow", "Puteri", "Powers", 1, 0.6),
    RAD("ex_rad", "Radicali", "Square roots", 1, 1.0),
    CMP("ex_cmp", "Compararea numerelor", "Comparing numbers", 1, 1.0),
    DIV("ex_div", "Divizibilitate", "Divisibility", 1, 0.5),
    RATIO("ex_ratio", "Rapoarte și procente", "Ratios and percentages", 1, 1.0),
    DATA("ex_data", "Medii, date și probabilități", "Means, data and probability", 1, 1.0),
    EQ("ex_eq", "Ecuații și sisteme", "Equations and systems", 1, 1.0),
    INEQ("ex_ineq", "Intervale și inecuații", "Intervals and inequalities", 1, 0.8),
    ALG("ex_alg", "Calcul algebric", "Algebraic expressions", 1, 0.6),
    FUN("ex_fun", "Funcții", "Functions", 1, 0.5),
    SEG("ex_seg", "Puncte și segmente", "Points and segments", 2, 0.8),
    ANG("ex_ang", "Unghiuri", "Angles", 2, 1.0),
    TRI("ex_tri", "Triunghiuri", "Triangles", 2, 1.0),
    RIGHT("ex_right", "Triunghiul dreptunghic", "The right triangle", 2, 0.8),
    TRIG("ex_trig", "Trigonometrie", "Trigonometry", 2, 0.4),
    SIM("ex_sim", "Thales și asemănare", "Thales and similarity", 2, 0.5),
    QUAD("ex_quad", "Patrulatere", "Quadrilaterals", 2, 1.0),
    CIRC("ex_circ", "Cercul", "The circle", 2, 1.0),
    SOLID("ex_solid", "Corpuri: arii și volume", "Solids: areas and volumes", 2, 0.6),
    SPACE("ex_space", "Unghiuri și distanțe în spațiu", "Angles and distances in space", 2, 1.0);

    override val format get() = Format.PICK
    override val track get() = Track.EXAM
    override val deadlineMs get() = 180_000L
    override val fluentMs get() = 0L
    override val pack get() = Pack.EXAM
    override val timed get() = false

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
        /** The grades that can be given the programme. */
        val GRADES = 7..8
    }
}

/** The card on the sky: a round that mixes the topics the child needs next ([ExamComposer]); each answer counts for its own topic. */
object ExamMath : Skill {
    override val id = "exam_math"
    override val title = "Matematică pentru examen"
    override val format = Format.PICK
    override val track = Track.EXAM
    override val deadlineMs = 180_000L
    override val fluentMs = 0L
    override val pack = Pack.EXAM
    override val timed = false
}

/**
 * The two languages of the exam lessons (owner 2026-12-28: both, whatever the home's language). A text holds both, as
 * ⟦română¦English⟧, so the numbers, the options and the key are one question; [say] takes one of them.
 */
object Bilingual {
    private val PAIR = Regex("⟦([^⟦⟧¦]*)¦([^⟦⟧¦]*)⟧")
    private val POINT = Regex("""(?<=\d),(?=[\d(])""")
    private val DIVIDE = Regex(""" : (?!ℝ)""")
    private val TAN = Regex("""\btg\b""")

    fun say(s: String, en: Boolean): String {
        var t = s
        while ('⟦' in t) { val u = PAIR.replace(t) { it.groupValues[if (en) 2 else 1] }; check(u != t) { "half a pair: $s" }; t = u }
        // English writes 3.5, (2, 5), 12 ÷ 4, tan and ∠.
        return if (!en) t else t.replace(POINT, ".").replace(';', ',').replace(DIVIDE, " ÷ ").replace(TAN, "tan").replace('∢', '∠')
    }

    fun title(s: Skill, en: Boolean): String = if (!en) s.title else when (s) { is ExamSkill -> s.titleEn; ExamMath -> "Maths for the exam"; else -> LearnEnglish.title(s) }

    private fun say(o: Opt, en: Boolean) = Opt(say(o.text, en), o.value, say(o.why, en))
    fun say(d: Draft, en: Boolean) = Draft(say(d.ask, en), say(d.answer, en), d.wrong.map { say(it, en) }, d.steps.map { say(it, en) }, d.check,
        d.fig.map { if (it is Figure.Mark.Label) it.copy(text = say(it.text, en)) else it }, d.whole, d.sorted)
}

/** An answer shown (markup, [MathText]) and what it is worth; [why] = the slip that leads to it. */
class Opt(val text: String, val value: Double, val why: String = "")

/** An exam question as the wall shows it. [whole] = the answer as a whole number, for a child with a keyboard to write. */
class ExamQ(
    val template: Template,
    val options: List<Opt>,
    /** The way, a line at a time. */
    val steps: List<String>,
    val figure: List<Figure.Mark>,
    val whole: Int?,
    /** The answer's value worked out a second way; the tests compare the two for every question there is. */
    val check: Double,
)

/**
 * A kind of question; its numbers come from a seed, so a key names one question for good. NEVER change what an existing
 * template makes: past answers and shared progress would then speak of another question. Add a new one instead
 * (ExamTest holds a fingerprint of them all).
 */
class Template(val id: String, val topic: ExamSkill, private val names: String, val beta: Double, val make: Gen.() -> Draft) {
    fun name(en: Boolean = false) = Bilingual.say(names, en)
}

class Draft(val ask: String, val answer: Opt, val wrong: List<Opt>, val steps: List<String>, val check: Double, val fig: List<Figure.Mark>, val whole: Int?, val sorted: Boolean)

/** What a template draws its numbers from, and the ways it writes them. */
class Gen(seed: Long) {
    private val rng = Rng(seed)
    init { repeat(3) { rng.nextInt(97) } }
    fun int(lo: Int, hi: Int) = lo + rng.nextInt(hi - lo + 1)
    fun <T> pick(xs: List<T>): T = xs[rng.nextInt(xs.size)]
    fun <T> pick(vararg xs: T): T = xs[rng.nextInt(xs.size)]
    fun coin() = rng.nextInt(2) == 0
    /** A Pythagorean triple (legs, hypotenuse). */
    fun triple(maxK: Int = 4): Triple<Int, Int, Int> {
        val (a, b, c) = pick(Triple(3, 4, 5), Triple(3, 4, 5), Triple(5, 12, 13), Triple(8, 15, 17))
        val k = int(1, if (a == 3) maxK else 2)
        return if (coin()) Triple(a * k, b * k, c * k) else Triple(b * k, a * k, c * k)
    }

    /** A question with number answers, shown in order of size. */
    fun num(ask: String, answer: Opt, wrong: List<Opt>, steps: List<String>, check: Double, fig: List<Figure.Mark> = emptyList(), whole: Int? = null) =
        Draft(ask, answer, wrong, steps, check, fig, whole, true)

    /** A whole-number answer: written on a keyboard when there is one. */
    fun whole(ask: String, v: Int, wrong: List<Opt>, steps: List<String>, check: Double, unit: String = "", fig: List<Figure.Mark> = emptyList()) =
        Draft(ask, n(v, unit), wrong, steps, check, fig, v, true)

    /** An answer that is not a number; [ok] = it holds, worked out a second way. */
    fun words(ask: String, answer: String, wrong: List<Pair<String, String>>, steps: List<String>, ok: Boolean, fig: List<Figure.Mark> = emptyList()) =
        Draft(ask, Opt(answer, 0.0), wrong.mapIndexed { i, (t, w) -> Opt(t, i + 1.0, w) }, steps, if (ok) 0.0 else -1.0, fig, null, false)
}

/** −5, 12 cm, 35°. */
fun n(v: Int, unit: String = "", why: String = "") = Opt("${num(v)}$unit", v.toDouble(), why)
fun num(v: Int) = if (v < 0) "−${-v}" else "$v"
/** After an operation sign: a negative number in brackets. */
fun par(v: Int) = if (v < 0) "(${num(v)})" else "$v"
/** " + 3" or " − 3". */
fun plus(v: Int) = if (v < 0) " − ${-v}" else " + $v"

fun gcd(a: Int, b: Int): Int = if (b == 0) abs(a) else gcd(b, a % b)
fun lcm(a: Int, b: Int) = a / gcd(a, b) * b

/** a/b in lowest terms. */
fun q(a: Int, b: Int, why: String = ""): Opt {
    val g = gcd(a, b).coerceAtLeast(1) * (if (b < 0) -1 else 1)
    val (x, y) = a / g to b / g
    return Opt(if (y == 1) num(x) else (if (x < 0) "−" else "") + "{${abs(x)}/$y}", a.toDouble() / b, why)
}

/** a/b as it stands, not reduced; a whole number without its line. */
fun fr(a: Int, b: Int) = if (b == 1) "$a" else "{$a/$b}"

/** c√r, the root as small as it goes. */
fun root(c: Int, r: Int, unit: String = "", why: String = ""): Opt {
    val (o, i) = square(r)
    val k = c * o
    val t = when { i == 1 -> num(k); k == 1 -> "√{$i}"; else -> "${num(k)}√{$i}" }
    return Opt(t + unit, c * sqrt(r.toDouble()), why)
}

/** (c√r)/d in lowest terms. */
fun rootOver(c: Int, r: Int, d: Int, unit: String = "", why: String = ""): Opt {
    val (o, i) = square(r)
    val g = gcd(c * o, d)
    val (k, b) = c * o / g to d / g
    if (b == 1) return root(k, i, unit, why)
    val top = when { i == 1 -> "$k"; k == 1 -> "√{$i}"; else -> "$k√{$i}" }
    return Opt("{$top/$b}$unit", c * sqrt(r.toDouble()) / d, why)
}

/** r = o²·i with i as small as it goes. */
fun square(r: Int): Pair<Int, Int> {
    var o = 1; var i = r; var d = 2
    while (d * d <= i) if (i % (d * d) == 0) { i /= d * d; o *= d } else d++
    return o to i
}

fun pi(v: Int, unit: String = "", why: String = "") = Opt((if (v == 1) "π" else "${v}π") + unit, v * Math.PI, why)
/** [hundredths]/100 with a comma: 3,5. */
fun dec(hundredths: Int): String {
    val s = String.format(Locale.US, "%.2f", hundredths / 100.0).trimEnd('0').trimEnd('.')
    return s.replace('.', ',').replace('-', '−')
}
fun d(hundredths: Int, unit: String = "", why: String = "") = Opt(dec(hundredths) + unit, hundredths / 100.0, why)

object Exam {
    /** Questions a template has. */
    const val SEEDS = 60
    const val OPTIONS = 4
    /** The answer logged for "Nu știu". */
    const val DONT_KNOW = "?"

    val templates: List<Template> by lazy { ExamAlgebra.all + ExamGeometry.all + ExamHard.all }
    private val byId by lazy { templates.associateBy { it.id } }
    val byTopic: Map<ExamSkill, List<Template>> by lazy { templates.groupBy { it.topic } }

    fun template(key: String): Template? = byId[key.substringAfter(':').substringBefore('.')]

    fun key(t: Template, seed: Int) = "${t.topic.id}:${t.id}.$seed"

    /** The question [key] names ("ex_eq:line.12"); null for anything else. */
    fun byKey(key: String): Item? {
        val t = template(key)?.takeIf { it.topic.id == key.substringBefore(':') } ?: return null
        val seed = key.substringAfterLast('.').toIntOrNull()?.takeIf { it in 0 until SEEDS } ?: return null
        return item(t, seed)
    }

    /** Another question of the same kind: a missed one comes back with other numbers, so its letter can't be remembered. */
    fun sibling(key: String, step: Int = 1): String {
        val seed = key.substringAfterLast('.').toInt()
        return "${key.substringBeforeLast('.')}.${(seed + step) % SEEDS}"
    }

    /** The same question in English: same key, numbers and order of the answers. */
    fun inEnglish(item: Item): Item = item.exam?.let { item(it.template, item.key.substringAfterLast('.').toInt(), en = true) } ?: item

    fun item(t: Template, seed: Int, en: Boolean = false): Item {
        val g = Gen(t.id.hashCode() * 1_000_003L + seed * 7919L + 17)
        val d = Bilingual.say(t.make(g), en)
        fun counted(s: String) = if (en) s else ofThings(s)
        val opts = options(t, seed, d, g).map { Opt(counted(it.text), it.value, counted(it.why)) }
        val steps = d.steps.map(::counted)
        return Item(
            key = key(t, seed), skill = t.topic.id, prompt = counted(d.ask), answer = counted(d.answer.text), choices = opts.map { it.text },
            how = steps.joinToString("; "), beta = t.beta, solved = counted(d.answer.text),
            exam = ExamQ(t, opts, steps, d.fig, d.whole, d.check),
        )
    }

    private val THINGS = Regex("""(\d+) (lei|zile|bile|muncitori)\b""")
    /** "18 lei" but "36 de lei". */
    private fun ofThings(s: String) = THINGS.replace(s) { m -> val v = m.groupValues[1].toInt() % 100; if (v in 1..19) m.value else "${m.groupValues[1]} de ${m.groupValues[2]}" }

    /** The right answer and three different wrong ones: the slips first, then near numbers. */
    private fun options(t: Template, seed: Int, d: Draft, g: Gen): List<Opt> {
        val out = arrayListOf(d.answer)
        fun add(o: Opt) {
            if (out.size >= OPTIONS || out.any { it.text == o.text || abs(it.value - o.value) < 1e-9 }) return
            // A length, an area or a count is never negative or nothing: such a card gives itself away.
            if (d.sorted && d.answer.value > 0 && o.value <= 0 && (d.fig.isNotEmpty() || d.answer.text.last().let { it.isLetter() || it == '²' || it == '³' || it == '°' })) return
            out += o
        }
        d.wrong.forEach(::add)
        if (d.whole != null) {
            val unit = d.answer.text.removePrefix(num(d.whole))
            // As round as the answer: 106° beside 105° fools nobody.
            val r = when { d.whole % 10 == 0 && abs(d.whole) >= 30 -> 10; d.whole % 5 == 0 && abs(d.whole) >= 15 -> 5; d.whole % 2 == 0 && abs(d.whole) >= 12 -> 2; else -> 1 }
            for (k in listOf(1, -1, 2, -2, 3, 4, 5)) add(n(d.whole + k * r, unit))
        }
        check(out.size == OPTIONS) { "${t.id}.$seed has only ${out.map { it.text }}" }
        if (d.sorted) return if (g.coin()) out.sortedBy { it.value } else out.sortedByDescending { it.value }
        for (i in out.size - 1 downTo 1) { val j = g.int(0, i); val x = out[i]; out[i] = out[j]; out[j] = x }
        return out
    }

    /** The slip behind a wrong answer; "" = none we know. */
    fun why(item: Item, given: String): String = item.exam?.options?.firstOrNull { it.text == given }?.why.orEmpty()
}
