package io.github.bogdanr.polyorama.core.learn.exam

import io.github.bogdanr.polyorama.core.learn.Figure
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** Subiectul I: numbers and algebra ([ExamSkill.part] 1). Every template is described in [Template]; never change one, add. */
internal object ExamAlgebra {
    private val list = ArrayList<Template>()
    private fun t(id: String, topic: ExamSkill, name: String, beta: Double, make: Gen.() -> Draft) { list += Template(id, topic, name, beta, make) }
    /** The whole numbers x for which [f] holds. */
    private fun solve(f: (Int) -> Boolean) = (-400..400).filter(f)
    private fun <T> List<T>.only(v: (T) -> Double) = if (size == 1) v(first()) else Double.NaN

    val all: List<Template> by lazy {
        ops(); fractions(); powers(); roots(); compare(); divide(); ratios(); data(); equations(); inequalities(); algebra(); functions()
        list
    }

    private fun ops() {
        t("addmul", ExamSkill.OPS, "⟦Înmulțirea înaintea adunării¦Multiplication before addition⟧", -1.0) {
            val a = int(4, 40); val b = int(3, 9); val c = int(2, 9)
            whole("⟦Rezultatul calculului $a + $b · $c este egal cu:¦The result of $a + $b · $c is:⟧", a + b * c,
                listOf(n((a + b) * c, why = "⟦Ai adunat înainte să înmulțești.¦You added before multiplying.⟧"), n(a * b + c), n(a + b + c)),
                listOf("⟦Întâi înmulțirea: $b · $c = ${b * c}¦First the multiplication: $b · $c = ${b * c}⟧", "⟦Apoi adunarea: $a + ${b * c} = ${a + b * c}¦Then the addition: $a + ${b * c} = ${a + b * c}⟧"),
                (1..c).fold(a.toDouble()) { s, _ -> s + b })
        }
        t("minuspar", ExamSkill.OPS, "⟦Paranteze și semne¦Brackets and signs⟧", 0.0) {
            val a = int(5, 30); val b = int(2, 6); val c = int(1, 6); val e = c + int(2, 7)
            whole("⟦Rezultatul calculului $a − $b · ($c − $e) este egal cu:¦The result of $a − $b · ($c − $e) is:⟧", a - b * (c - e),
                listOf(n(a + b * (c - e), why = "⟦Minus ori minus dă plus.¦Minus times minus gives plus.⟧"), n((a - b) * (c - e), why = "⟦Înmulțirea se face înaintea scăderii.¦Multiplication comes before subtraction.⟧"), n(a - b * c - e)),
                listOf("⟦Paranteza: $c − $e = ${num(c - e)}¦The bracket: $c − $e = ${num(c - e)}⟧", "⟦Înmulțirea: $b · ${par(c - e)} = ${num(b * (c - e))}¦The multiplication: $b · ${par(c - e)} = ${num(b * (c - e))}⟧", "$a − ${par(b * (c - e))} = ${a - b * (c - e)}"),
                a.toDouble() - b * c + b * e)
        }
        t("muldiv", ExamSkill.OPS, "⟦Înmulțire, împărțire, scădere¦Multiplication, division, subtraction⟧", -0.5) {
            val a = int(3, 9); val b = int(4, 9); val e = int(2, 6); val k = int(2, 9); val c = e * k
            whole("⟦Rezultatul calculului $a · $b − $c : $e este egal cu:¦The result of $a · $b − $c : $e is:⟧", a * b - k,
                listOf(n(a * (b - k)), n(a * b + k), n(a * b - c + e), n(a * b - c)),
                listOf("⟦Întâi înmulțirea și împărțirea: $a · $b = ${a * b}, $c : $e = $k¦First the multiplication and the division: $a · $b = ${a * b}, $c : $e = $k⟧", "⟦Apoi scăderea: ${a * b} − $k = ${a * b - k}¦Then the subtraction: ${a * b} − $k = ${a * b - k}⟧"),
                a * b - c / e.toDouble())
        }
        t("negsq", ExamSkill.OPS, "⟦Pătratul unui număr negativ¦The square of a negative number⟧", 0.3) {
            val a = int(3, 9); val b = int(2, 6); val c = int(2, 6)
            whole("⟦Rezultatul calculului (−$a)^{2} − $b · (−$c) este egal cu:¦The result of (−$a)^{2} − $b · (−$c) is:⟧", a * a + b * c,
                listOf(n(-a * a + b * c, why = "⟦Pătratul unui număr negativ este pozitiv.¦The square of a negative number is positive.⟧"), n(a * a - b * c, why = "⟦Minus ori minus dă plus.¦Minus times minus gives plus.⟧"), n(-a * a - b * c), n(2 * a + b * c)),
                listOf("(−$a)^{2} = ${a * a}", "$b · (−$c) = −${b * c}", "${a * a} − (−${b * c}) = ${a * a + b * c}"),
                (-a.toDouble()).pow(2) - b * -c.toDouble())
        }
    }

    private fun fractions() {
        t("fradd", ExamSkill.FRAC, "⟦Adunarea fracțiilor¦Adding fractions⟧", -0.3) {
            val b = pick(2, 3, 4, 5, 6); val e = pick(listOf(2, 3, 4, 5, 6, 8).filter { it != b }); val a = coprime(b); val c = coprime(e)
            val m = lcm(b, e)
            num("⟦Rezultatul calculului {$a/$b} + {$c/$e} este egal cu:¦The result of {$a/$b} + {$c/$e} is:⟧", q(a * e + c * b, b * e),
                listOf(q(a + c, b + e, "⟦Nu se adună numitorii: se aduc la același numitor.¦Denominators are not added: write both fractions with the same denominator.⟧"), q(a + c, m, "⟦Ai uitat să amplifici numărătorii.¦You forgot to scale the numerators.⟧"), q(a * c, b * e), q(a + c, b * e), q(a * e + c * b + 1, b * e)),
                listOf("⟦Numitorul comun este $m¦The common denominator is $m⟧", "{${a * (m / b)}/$m} + {${c * (m / e)}/$m} = {${a * (m / b) + c * (m / e)}/$m}"),
                a / b.toDouble() + c / e.toDouble())
        }
        t("frdiv", ExamSkill.FRAC, "⟦Împărțirea fracțiilor¦Dividing fractions⟧", 0.0) {
            val b = pick(3, 4, 5, 7); val e = pick(listOf(2, 3, 5, 8).filter { it != b }); val a = coprime(b); val c = coprime(e)
            num("⟦Rezultatul calculului {$a/$b} : {$c/$e} este egal cu:¦The result of {$a/$b} : {$c/$e} is:⟧", q(a * e, b * c),
                listOf(q(a * c, b * e, "⟦La împărțire, a doua fracție se răstoarnă.¦In a division, the second fraction is turned upside down.⟧"), q(b * c, a * e, "⟦Se răstoarnă a doua fracție, nu prima.¦The second fraction is turned upside down, not the first.⟧"), q(a + e, b + c), q(a * e + 1, b * c), q(a * e, b * c + 1)),
                listOf("⟦Înmulțim cu fracția răsturnată: {$a/$b} · ${fr(e, c)}¦Multiply by the reciprocal: {$a/$b} · ${fr(e, c)}⟧", fr(a * e, b * c) + if (gcd(a * e, b * c) > 1) " = ${q(a * e, b * c).text}" else ""),
                (a / b.toDouble()) / (c / e.toDouble()))
        }
        t("frof", ExamSkill.FRAC, "⟦Fracție dintr-un număr¦A fraction of a number⟧", -0.8) {
            val b = pick(3, 4, 5, 6, 7, 8); val a = pick((2 until b).filter { gcd(it, b) == 1 }.ifEmpty { listOf(1) }); val k = int(3, 15); val m = b * k
            whole("⟦{$a/$b} din $m reprezintă:¦{$a/$b} of $m is:⟧", a * k,
                listOf(n(k, why = "⟦Atât este {1/$b} din $m.¦That is {1/$b} of $m.⟧"), n(m - a * k, why = "⟦Atât rămâne, nu atât se ia.¦That is what is left, not what is taken.⟧"), n(m - a), n(a * b)),
                listOf("⟦{1/$b} din $m este $m : $b = $k¦{1/$b} of $m is $m : $b = $k⟧", "⟦{$a/$b} din $m este $a · $k = ${a * k}¦{$a/$b} of $m is $a · $k = ${a * k}⟧"), m * (a / b.toDouble()))
        }
        t("frper", ExamSkill.FRAC, "⟦Fracții periodice¦Recurring decimals⟧", 0.8) {
            val a = int(1, 8); val b = int(1, 8).let { if (it == a) it + 1 else it }
            when (int(0, 2)) {
                0 -> num("⟦Fracția zecimală 0,($a) este egală cu:¦In 0,($a) the digit in brackets repeats for ever. As a fraction it is:⟧", q(a, 9),
                    listOf(q(a, 10, "⟦Aceasta este 0,$a, fără perioadă.¦That is 0,$a, with nothing repeating.⟧"), q(a, 99), q(a, 90), q(a, 100)),
                    listOf("⟦O cifră în perioadă: numitorul este 9¦One repeating digit: the denominator is 9⟧", "0,($a) = {$a/9}"), repeating("", "$a"))
                1 -> num("⟦Fracția zecimală 0,($a$b) este egală cu:¦In 0,($a$b) the digits in brackets repeat for ever. As a fraction it is:⟧", q(a * 10 + b, 99),
                    listOf(q(a * 10 + b, 100, "⟦Aceasta este 0,$a$b, fără perioadă.¦That is 0,$a$b, with nothing repeating.⟧"), q(a * 10 + b, 90), q(a * 9 + b, 90, "⟦Aceasta este 0,$a($b).¦That is 0,$a($b).⟧")),
                    listOf("⟦Două cifre în perioadă: numitorul este 99¦Two repeating digits: the denominator is 99⟧", "0,($a$b) = {$a$b/99}"), repeating("", "$a$b"))
                else -> num("⟦Fracția zecimală 0,$a($b) este egală cu:¦In 0,$a($b) the digit in brackets repeats for ever. As a fraction it is:⟧", q(a * 9 + b, 90),
                    listOf(q(a * 10 + b, 99, "⟦Aceasta este 0,($a$b).¦That is 0,($a$b).⟧"), q(a * 10 + b, 90, "⟦Din $a$b se scade partea neperiodică, $a.¦From $a$b take away the part that does not repeat, $a.⟧"), q(a * 10 + b, 100)),
                    listOf("⟦Un 9 pentru perioadă, un 0 pentru cifra din fața ei: 90¦A 9 for the repeating digit, a 0 for the digit before it: 90⟧", "0,$a($b) = {$a$b − $a/90} = {${a * 9 + b}/90}"), repeating("$a", "$b"))
            }
        }
    }
    private fun Gen.coprime(b: Int) = pick((1 until b).filter { gcd(it, b) == 1 })
    private fun repeating(head: String, period: String) = ("0." + head + period.repeat(16)).take(18).toDouble()

    private fun powers() {
        fun p(a: Int, e: Int, why: String = "") = Opt("$a^{${num(e)}}", a.toDouble().pow(e), why)
        t("powmul", ExamSkill.POW, "⟦Înmulțirea puterilor¦Multiplying powers⟧", -0.5) {
            val a = pick(2, 3, 5, 7); val m = int(3, 9); val k = int(2, 8)
            num("⟦Rezultatul calculului $a^{$m} · $a^{$k} este egal cu:¦The result of $a^{$m} · $a^{$k} is:⟧", p(a, m + k),
                listOf(p(a, m * k, "⟦La înmulțire exponenții se adună.¦When powers are multiplied, the exponents are added.⟧"), Opt("${a * a}^{${m + k}}", (a * a.toDouble()).pow(m + k), "⟦Baza rămâne aceeași.¦The base stays the same.⟧"), p(a, abs(m - k)), p(a, m + k + 1), p(a, m + k - 1)),
                listOf("⟦Aceeași bază: exponenții se adună¦Same base: add the exponents⟧", "$a^{$m + $k} = $a^{${m + k}}"), a.toDouble().pow(m) * a.toDouble().pow(k))
        }
        t("powpow", ExamSkill.POW, "⟦Puterea unei puteri¦A power of a power⟧", 0.3) {
            val a = pick(2, 3, 5); val m = int(2, 5); val k = int(2, 4); val e = int(2, m * k - 1)
            num("⟦Rezultatul calculului ($a^{$m})^{$k} : $a^{$e} este egal cu:¦The result of ($a^{$m})^{$k} : $a^{$e} is:⟧", p(a, m * k - e),
                listOf(p(a, m + k - e, "⟦La puterea unei puteri exponenții se înmulțesc.¦For a power of a power, the exponents are multiplied.⟧"), p(a, m * k + e, "⟦La împărțire exponenții se scad.¦In a division, the exponents are subtracted.⟧"), p(a, m * k), p(a, m * k - e + 1), p(a, m * k - e + 2)),
                listOf("($a^{$m})^{$k} = $a^{${m * k}}", "$a^{${m * k}} : $a^{$e} = $a^{${m * k - e}}"), a.toDouble().pow(m).pow(k) / a.toDouble().pow(e))
        }
        t("powval", ExamSkill.POW, "⟦Exponent zero și bază negativă¦Zero exponent and negative base⟧", 0.2) {
            val a = int(2, 5); val e = pick(2, 3); val b = int(2, 9); val v = (if (e == 2) a * a else -a * a * a)
            whole("⟦Rezultatul calculului (−$a)^{$e} + $b^{0} este egal cu:¦The result of (−$a)^{$e} + $b^{0} is:⟧", v + 1,
                listOf(n(-v + 1, why = if (e == 2) "⟦Exponent par: rezultatul este pozitiv.¦Even exponent: the result is positive.⟧" else "⟦Exponent impar: semnul minus rămâne.¦Odd exponent: the minus sign stays.⟧"), n(v, why = "⟦Orice număr nenul la puterea 0 este 1.¦Any number except 0, to the power 0, is 1.⟧"), n(v + b, why = "⟦Orice număr nenul la puterea 0 este 1.¦Any number except 0, to the power 0, is 1.⟧"), n(-a * e + 1)),
                listOf("(−$a)^{$e} = ${num(v)}", "$b^{0} = 1", "${num(v)} + 1 = ${num(v + 1)}"), (1..e).fold(1.0) { s, _ -> s * -a } + 1)
        }
    }

    private fun roots() {
        t("rootout", ExamSkill.RAD, "⟦Scoaterea de sub radical¦Simplifying a square root⟧", -0.2) {
            val s = pick(2, 3, 5, 6, 7); val c = int(2, 6); val r = c * c * s
            num("⟦Numărul √{$r} este egal cu:¦The number √{$r} is equal to:⟧", root(c, s),
                listOf(root(c * c, s, why = "⟦De sub radical iese $c, nu ${c * c}.¦$c comes out of the root, not ${c * c}.⟧"), Opt("$s√{$c}", s * sqrt(c.toDouble())), Opt("${c * s}", c * s.toDouble(), "⟦√{$s} rămâne sub radical.¦√{$s} stays under the root.⟧"), root(c + 1, s), root(c + 2, s)),
                listOf("$r = ${c * c} · $s", "√{${c * c} · $s} = $c√{$s}"), sqrt(r.toDouble()))
        }
        t("rootsum", ExamSkill.RAD, "⟦Suma radicalilor¦Adding square roots⟧", 0.4) {
            val s = pick(2, 3, 5); val a = int(2, 5); val b = pick((2..6).filter { it != a })
            num("⟦Rezultatul calculului √{${a * a * s}} + √{${b * b * s}} este egal cu:¦The result of √{${a * a * s}} + √{${b * b * s}} is:⟧", root(a + b, s),
                listOf(Opt("√{${(a * a + b * b) * s}}", sqrt((a * a + b * b) * s.toDouble()), "⟦Radicalii nu se adună sub un singur radical.¦Square roots are not added under one root.⟧"), Opt("${a + b}√{${2 * s}}", (a + b) * sqrt(2.0 * s), "⟦Se adună numerele din față, radicalul rămâne.¦Add the numbers in front, the root stays.⟧"), root(a * b, s), root(a + b + 1, s)),
                listOf("√{${a * a * s}} = $a√{$s}, √{${b * b * s}} = $b√{$s}", "$a√{$s} + $b√{$s} = ${a + b}√{$s}"), sqrt(a * a * s.toDouble()) + sqrt(b * b * s.toDouble()))
        }
        t("rational", ExamSkill.RAD, "⟦Raționalizarea numitorului¦Rationalising the denominator⟧", 0.3) {
            val b = pick(2, 3, 5, 6, 7); val a = pick(b, 2 * b, 3 * b, 1, 4)
            num("⟦Prin raționalizarea numitorului, {$a/√{$b}} este egal cu:¦With a rational denominator, {$a/√{$b}} is equal to:⟧", rootOver(a, b, b),
                listOf(root(a, b, why = "⟦Se împarte și la $b.¦Divide by $b too.⟧"), q(a, b, "⟦Numitorul √{$b} nu este $b.¦The denominator √{$b} is not $b.⟧"), rootOver(1, b, a + 1), root(a + b, b), rootOver(a + 1, b, b)),
                listOf("⟦Amplificăm cu √{$b}¦Multiply the top and the bottom by √{$b}⟧", "{$a√{$b}/$b}" + rootOver(a, b, b).text.let { if (it == "{$a√{$b}/$b}") "" else " = $it" }), a / sqrt(b.toDouble()))
        }
        t("geomean", ExamSkill.RAD, "⟦Media geometrică¦Geometric mean⟧", 0.2) {
            val u = int(1, 5); val v = pick((2..7).filter { it != u }); val k = int(1, 5); val x = k * u * u; val y = k * v * v
            whole("⟦Media geometrică a numerelor $x și $y este egală cu:¦The geometric mean of $x and $y is:⟧", k * u * v,
                listOf(q(x + y, 2, "⟦Aceasta este media aritmetică.¦That is the arithmetic mean.⟧"), n(x * y, why = "⟦Lipsește radicalul: √{${x * y}}.¦The square root is missing: √{${x * y}}.⟧"), n(2 * k * u * v), n(abs(y - x))),
                listOf("⟦Media geometrică este √{$x · $y} = √{${x * y}}¦The geometric mean is √{$x · $y} = √{${x * y}}⟧", "√{${x * y}} = ${k * u * v}"), sqrt(x.toDouble() * y))
        }
    }

    private fun compare() {
        t("cmpper", ExamSkill.CMP, "⟦Compararea fracțiilor zecimale¦Comparing decimals⟧", 0.3) {
            val w = int(1, 9); val a = int(1, 9); val b = pick((1..9).filter { it != a })
            fun long(s: String) = "$w.$s".toDouble()
            val opts = listOf(Opt("$w,$a$b", long("$a$b")), Opt("$w,$a($b)", long("$a" + "$b".repeat(11))), Opt("$w,($a$b)", long("$a$b".repeat(6))), Opt("$w,$a$b$b", long("$a$b$b")))
            // Digit by digit: after a, b the period goes on with a (0,(ab)) or with b (0,a(b)).
            val best = if (a > b) opts[2] else opts[1]
            num("⟦Cel mai mare dintre numerele de mai jos este:¦The digits in brackets repeat for ever. The largest of the numbers below is:⟧", best, opts.filter { it !== best },
                listOf("⟦Scriem mai multe zecimale: $w,$a($b) = $w,$a$b$b$b…, $w,($a$b) = $w,$a$b$a$b…¦Write more decimals: $w,$a($b) = $w,$a$b$b$b…, $w,($a$b) = $w,$a$b$a$b…⟧", "⟦Comparăm cifră cu cifră; cel mai mare este ${best.text}¦Compare digit by digit: the largest is ${best.text}⟧"), opts.maxOf { it.value })
        }
        t("intcount", ExamSkill.CMP, "⟦Numere întregi într-un interval¦Whole numbers in an interval⟧", 0.4) {
            val a = int(1, 6); val b = int(2, 8); val lo = coin(); val hi = coin()
            val cnt = a + b - 1 + (if (lo) 1 else 0) + (if (hi) 1 else 0)
            whole("⟦Numărul de numere întregi din intervalul ${if (lo) "[" else "("}−$a; $b${if (hi) "]" else ")"} este:¦The number of integers in the interval ${if (lo) "[" else "("}−$a; $b${if (hi) "]" else ")"} is:⟧", cnt,
                listOf(n(cnt - 1, why = "⟦Numără și 0, și capetele cu paranteză dreaptă.¦Count 0 as well, and the ends with a square bracket.⟧"), n(cnt + 1, why = "⟦Capătul cu paranteză rotundă nu se ia.¦The end with a round bracket is not included.⟧"), n(b - a), n(a * b)),
                listOf("⟦De la ${num(if (lo) -a else -a + 1)} la ${if (hi) b else b - 1}, cu tot cu 0¦From ${num(if (lo) -a else -a + 1)} to ${if (hi) b else b - 1}, with 0⟧", "⟦Sunt $cnt numere întregi¦There are $cnt integers⟧"),
                (-50..50).count { (it > -a || lo && it == -a) && (it < b || hi && it == b) }.toDouble())
        }
        t("rootint", ExamSkill.CMP, "⟦Radicali și numere întregi¦Square roots and whole numbers⟧", 0.1) {
            val f = int(4, 14); val r = f * f + int(1, 2 * f)
            whole("⟦Cel mai mare număr natural mai mic decât √{$r} este:¦The largest natural number smaller than √{$r} is:⟧", f,
                listOf(n(f + 1, why = "⟦${f + 1}^{2} = ${(f + 1) * (f + 1)}, mai mare decât $r.¦${f + 1}^{2} = ${(f + 1) * (f + 1)}, which is more than $r.⟧"), n(f - 1), n(r / 2, why = "⟦√{$r} nu este jumătatea lui $r.¦√{$r} is not half of $r.⟧"), n(r - 1)),
                listOf("⟦$f^{2} = ${f * f} și ${f + 1}^{2} = ${(f + 1) * (f + 1)}¦$f^{2} = ${f * f} and ${f + 1}^{2} = ${(f + 1) * (f + 1)}⟧", "⟦${f * f} < $r < ${(f + 1) * (f + 1)}, deci $f < √{$r} < ${f + 1}¦${f * f} < $r < ${(f + 1) * (f + 1)}, so $f < √{$r} < ${f + 1}⟧"), (0..400).last { it * it < r }.toDouble())
        }
        t("absorder", ExamSkill.CMP, "⟦Numere negative¦Negative numbers⟧", -0.3) {
            val a = int(2, 9); val b = a + int(1, 5); val c = int(1, 6); val e = b + int(1, 4)
            whole("⟦Cel mai mic dintre numerele −$a, −$b, $c și −$e este:¦The smallest of the numbers −$a, −$b, $c and −$e is:⟧", -e,
                listOf(n(-a, why = "⟦Dintre numerele negative, cel mai mic este cel mai departe de 0.¦Of the negative numbers, the smallest is the one farthest from 0.⟧"), n(-b), n(c)),
                listOf("⟦Cel mai mic este cel mai din stânga pe axă¦The smallest is the one farthest left on the number line⟧", "−$e < −$b < −$a < $c"), listOf(-a, -b, c, -e).minOrNull()!!.toDouble())
        }
    }

    private fun divide() {
        t("gcd", ExamSkill.DIV, "⟦Cel mai mare divizor comun¦Highest common factor⟧", -0.2) {
            val g = pick(4, 6, 8, 9, 10, 12, 14, 15); val u = int(2, 5); val v = pick((2..7).filter { it != u && gcd(it, u) == 1 }); val a = g * u; val b = g * v
            val p = (2..g).first { g % it == 0 }
            whole("⟦Cel mai mare divizor comun al numerelor $a și $b este:¦The highest common factor of $a and $b is:⟧", g,
                listOf(n(g / p, why = "⟦Este divizor comun, dar nu cel mai mare.¦It is a common factor, but not the highest.⟧"), n(g * u * v, why = "⟦Acesta este cel mai mic multiplu comun.¦That is the lowest common multiple.⟧"), n(g * 2), n(p)),
                listOf("⟦$a = $g · $u și $b = $g · $v¦$a = $g · $u and $b = $g · $v⟧", "⟦$u și $v nu au divizori comuni, deci rămâne $g¦$u and $v have no common factor, so $g is left⟧"), (1..minOf(a, b)).last { a % it == 0 && b % it == 0 }.toDouble())
        }
        t("lcm", ExamSkill.DIV, "⟦Cel mai mic multiplu comun¦Lowest common multiple⟧", 0.0) {
            val g = int(2, 6); val u = int(2, 4); val v = pick((3..7).filter { it != u && gcd(it, u) == 1 }); val a = g * u; val b = g * v
            whole("⟦Cel mai mic multiplu comun al numerelor $a și $b este:¦The lowest common multiple of $a and $b is:⟧", g * u * v,
                listOf(n(g, why = "⟦Acesta este cel mai mare divizor comun.¦That is the highest common factor.⟧"), n(a * b, why = "⟦Este multiplu comun, dar nu cel mai mic.¦It is a common multiple, but not the lowest.⟧"), n(a + b), n(g * u * v * 3)),
                listOf("⟦$a = $g · $u și $b = $g · $v¦$a = $g · $u and $b = $g · $v⟧", "⟦Multiplul comun: $g · $u · $v = ${g * u * v}¦The common multiple: $g · $u · $v = ${g * u * v}⟧"), generateSequence(1) { it + 1 }.first { it % a == 0 && it % b == 0 }.toDouble())
        }
        t("remain", ExamSkill.DIV, "⟦Împărțiri cu rest¦Division with remainder⟧", 1.0) {
            val p = int(3, 9); val s = pick((4..12).filter { it > p && it % p != 0 }); val m = lcm(p, s)
            whole("⟦Cel mai mic număr natural care, împărțit la $p, dă restul ${p - 1} și, împărțit la $s, dă restul ${s - 1} este:¦The smallest natural number that leaves the remainder ${p - 1} when divided by $p and the remainder ${s - 1} when divided by $s is:⟧", m - 1,
                listOf(n(m, why = "⟦Acesta se împarte exact; ne trebuie cu 1 mai puțin.¦That one divides exactly. We need 1 less.⟧"), n(m + 1), n(p * s - 1, why = "⟦Se ia cel mai mic multiplu comun, nu produsul.¦Take the lowest common multiple, not the product.⟧"), n(p + s - 1)),
                listOf("⟦Cu 1 mai mult, numărul se împarte exact și la $p, și la $s¦With 1 more, the number divides exactly by both $p and $s⟧", "⟦Cel mai mic multiplu comun este $m, deci numărul este $m − 1 = ${m - 1}¦The lowest common multiple is $m, so the number is $m − 1 = ${m - 1}⟧"), (0..999).first { it % p == p - 1 && it % s == s - 1 }.toDouble())
        }
    }

    private fun ratios() {
        t("direct", ExamSkill.RATIO, "⟦Regula de trei simplă¦Direct proportion⟧", -0.8) {
            val m = int(3, 9); val k = pick((2..12).filter { it != m }); val u = int(2, 9); val what = pick("⟦mere¦apples⟧", "⟦pere¦pears⟧", "⟦portocale¦oranges⟧", "⟦cartofi¦potatoes⟧")
            whole("⟦Știind că $m kg de $what costă ${m * u} lei, $k kg de $what de același fel costă:¦If $m kg of $what cost ${m * u} lei, then $k kg of the same $what cost:⟧", k * u,
                listOf(n(m * u + (k - m).coerceAtLeast(1), " lei"), n(m * k, " lei"), n(u, " lei", "⟦Atât costă un kilogram.¦That is the price of one kilogram.⟧"), n(abs(m * u - k), " lei")),
                listOf("⟦Un kilogram costă ${m * u} : $m = $u lei¦One kilogram costs ${m * u} : $m = $u lei⟧", "⟦$k kg costă $k · $u = ${k * u} lei¦$k kg cost $k · $u = ${k * u} lei⟧"), m * u.toDouble() * k / m, " lei")
        }
        t("percent", ExamSkill.RATIO, "⟦Procent dintr-un număr¦Percentage of a number⟧", -0.6) {
            val p = pick(5, 10, 15, 20, 25, 30, 40, 60, 75); val m = 20 * int(2, 20)
            whole("⟦$p% din $m reprezintă:¦$p% of $m is:⟧", p * m / 100,
                listOf(n(m - p * m / 100, why = "⟦Atât rămâne după ce luăm $p%.¦That is what is left after taking $p%.⟧"), n(m - p), n(m / p.coerceAtMost(m)), n(p * m / 10)),
                listOf("⟦$p% din $m = {$p/100} · $m¦$p% of $m = {$p/100} · $m⟧", "${p * m} : 100 = ${p * m / 100}"), m * (p / 100.0))
        }
        t("discount", ExamSkill.RATIO, "⟦Reducere sau scumpire cu un procent¦Percentage decrease or increase⟧", 0.1) {
            val p = pick(10, 20, 25, 30, 40); val m = 20 * int(2, 20); val up = coin(); val x = p * m / 100; val v = if (up) m + x else m - x
            whole("⟦Un produs costă $m lei. După o ${if (up) "scumpire" else "reducere"} cu $p%, produsul costă:¦A product costs $m lei. After ${if (up) "an increase" else "a reduction"} of $p%, the product costs:⟧", v,
                listOf(n(x, " lei", "⟦Atât este ${if (up) "scumpirea" else "reducerea"}, nu prețul nou.¦That is ${if (up) "the increase" else "the reduction"}, not the new price.⟧"), n(if (up) m - x else m + x, " lei"), n(if (up) m + p else m - p, " lei", "⟦$p% nu înseamnă $p lei.¦$p% does not mean $p lei.⟧")),
                listOf("⟦$p% din $m = $x lei¦$p% of $m = $x lei⟧", "$m ${if (up) "+" else "−"} $x = $v lei"), m * (if (up) 100.0 + p else 100.0 - p) / 100, " lei")
        }
        t("wholeof", ExamSkill.RATIO, "⟦Aflarea întregului din procent¦Finding the whole from a percentage⟧", 0.7) {
            val p = pick(10, 20, 25, 30, 40, 50); val m = 20 * int(2, 15); val v = p * m / 100
            whole("⟦Dacă $p% dintr-un număr este egal cu $v, atunci numărul este:¦If $p% of a number is $v, then the number is:⟧", m,
                listOf(q(p * v, 100, "⟦Ai calculat $p% din $v.¦You worked out $p% of $v.⟧"), n(v + p), n(v * p, why = "⟦Se împarte la $p%, nu se înmulțește.¦Divide by $p%, do not multiply.⟧"), n(m - v)),
                listOf("{$p/100} · x = $v", "x = $v · 100 : $p = $m"), solve { it >= 0 && it * p == v * 100 }.only { it.toDouble() })
        }
        t("inverse", ExamSkill.RATIO, "⟦Mărimi invers proporționale¦Inverse proportion⟧", 0.6) {
            val a = int(3, 8); val c = pick((2..12).filter { it != a }); val k = int(1, 3); val b = c * k; val v = a * k
            whole("⟦$a muncitori termină o lucrare în $b zile. În același ritm, $c muncitori termină lucrarea în:¦$a workers finish a job in $b days. At the same pace, $c workers finish it in:⟧", v,
                listOf(q(b * c, a, "⟦Mai mulți muncitori înseamnă mai puține zile.¦More workers means fewer days.⟧").let { Opt(it.text + "⟦ zile¦ days⟧", it.value, it.why) }, n(abs(b + a - c), "⟦ zile¦ days⟧"), n(a * b, "⟦ zile¦ days⟧"), n(b, "⟦ zile¦ days⟧")),
                listOf("⟦Lucrarea cere $a · $b = ${a * b} zile de muncă ale unui om¦The job needs $a · $b = ${a * b} days of one person's work⟧", "⟦${a * b} : $c = $v zile¦${a * b} : $c = $v days⟧"), a * b / c.toDouble(), "⟦ zile¦ days⟧")
        }
        t("propor", ExamSkill.RATIO, "⟦Termenul necunoscut al proporției¦The unknown term of a proportion⟧", -0.4) {
            val b = int(2, 9); val c = int(2, 9); val k = int(2, 6); val e = pick((2..9).filter { it != c }); val a = b * k
            // x / b' = c / e, with x whole: b' = e·k.
            whole("⟦Dacă {x/${e * k}} = {$c/$e}, atunci x este egal cu:¦If {x/${e * k}} = {$c/$e}, then x is equal to:⟧", c * k,
                listOf(q(e * e * k, c, "⟦Produsul mezilor este egal cu produsul extremilor.¦The cross products are equal.⟧"), n(c * e * k), n(c + k), n(a + c)),
                listOf("x · $e = ${e * k} · $c", "x = ${e * k * c} : $e = ${c * k}"), solve { it * e == e * k * c }.only { it.toDouble() })
        }
    }

    private fun data() {
        t("mean", ExamSkill.DATA, "⟦Media aritmetică¦Arithmetic mean⟧", -0.8) {
            val m = int(5, 20); val x = int(1, 4); val y = int(1, 4); val v = listOf(m - x, m + y, m + x + 1, m - y - 1)
            whole("⟦Media aritmetică a numerelor ${v.dropLast(1).joinToString(", ")} și ${v.last()} este egală cu:¦The arithmetic mean of ${v.dropLast(1).joinToString(", ")} and ${v.last()} is:⟧", m,
                listOf(n(4 * m, why = "⟦Aceasta este suma; se împarte la 4.¦That is the sum. Divide it by 4.⟧"), n(2 * m, why = "⟦Sunt 4 numere: suma se împarte la 4.¦There are 4 numbers: divide the sum by 4.⟧"), n(m + 1), n(m - 1)),
                listOf("⟦Suma: ${v.joinToString(" + ")} = ${4 * m}¦The sum: ${v.joinToString(" + ")} = ${4 * m}⟧", "${4 * m} : 4 = $m"), v.average())
        }
        t("wmean", ExamSkill.DATA, "⟦Media aritmetică ponderată¦Weighted mean⟧", 0.7) {
            val w1 = int(1, 4); val w2 = pick((1..5).filter { it != w1 }); val s = w1 + w2; val x = int(3, 10); val dx = pick(-1, 1) * s; val y = (x + dx).let { if (it < 1) x + s else it }
            val v = (x * w1 + y * w2) / s
            whole("⟦Media aritmetică ponderată a numerelor $x și $y, cu ponderile $w1, respectiv $w2, este egală cu:¦The weighted mean of the numbers $x and $y, with the weights $w1 and $w2, is:⟧", v,
                listOf(q(x + y, 2, "⟦Aceasta este media fără ponderi.¦That is the mean without weights.⟧"), n(x * w1 + y * w2, why = "⟦Se împarte la suma ponderilor, $s.¦Divide by the sum of the weights, $s.⟧"), q(x * w1 + y * w2, 2, "⟦Se împarte la suma ponderilor, $s.¦Divide by the sum of the weights, $s.⟧"), n(v + 2)),
                listOf("$x · $w1 + $y · $w2 = ${x * w1 + y * w2}", "⟦Împărțim la suma ponderilor: ${x * w1 + y * w2} : $s = $v¦Divide by the sum of the weights: ${x * w1 + y * w2} : $s = $v⟧"), (List(w1) { x } + List(w2) { y }).average())
        }
        t("prob", ExamSkill.DATA, "⟦Probabilitate¦Probability⟧", -0.1) {
            val a = int(2, 9); val b = int(2, 9); val c = int(2, 9); val s = a + b + c
            num("⟦Într-o urnă sunt $a bile roșii, $b bile albe și $c bile verzi. Se extrage o bilă la întâmplare. Probabilitatea ca bila să fie roșie este:¦A bag holds $a red balls, $b white balls and $c green balls. One ball is taken out at random. The probability that it is red is:⟧", q(a, s),
                listOf(q(a, b + c, "⟦Se împarte la toate bilele, și la cele roșii.¦Divide by all the balls, the red ones too.⟧"), q(b + c, s, "⟦Aceasta este probabilitatea ca bila să nu fie roșie.¦That is the probability that the ball is not red.⟧"), q(1, s), q(1, 3, "⟦Culorile nu au tot atâtea bile.¦The colours do not have the same number of balls.⟧"), q(a + 1, s)),
                listOf("⟦Cazuri favorabile: $a. Cazuri posibile: $a + $b + $c = $s¦Favourable cases: $a. Possible cases: $a + $b + $c = $s⟧", "⟦Probabilitatea este {$a/$s}¦The probability is {$a/$s}⟧" + q(a, s).text.let { if (it == "{$a/$s}") "" else " = $it" }), 1 - (b + c) / s.toDouble())
        }
        t("chart", ExamSkill.DATA, "⟦Citirea unei diagrame¦Reading a chart⟧", -0.4) {
            val v = List(5) { 100 * int(1, 6) }; val i = int(0, 4); val j = pick((0..4).filter { v[it] != v[i] }.ifEmpty { listOf((i + 1) % 5) })
            val names = listOf("⟦ian.¦Jan⟧", "⟦feb.¦Feb⟧", "⟦mar.¦Mar⟧", "⟦apr.¦Apr⟧", "⟦mai¦May⟧"); val full = listOf("⟦ianuarie¦January⟧", "⟦februarie¦February⟧", "⟦martie¦March⟧", "⟦aprilie¦April⟧", "⟦mai¦May⟧")
            val (x, y) = minOf(i, j) to maxOf(i, j); val s = v[x] + v[y]
            whole("⟦Diagrama arată câte cărți s-au vândut într-o librărie. În lunile ${full[x]} și ${full[y]} s-au vândut în total:¦The chart shows how many books a bookshop sold. In ${full[x]} and ${full[y]} together it sold:⟧", s,
                listOf(n(abs(v[x] - v[y]), "⟦ de cărți¦ books⟧", "⟦Aceasta este diferența.¦That is the difference.⟧"), n(v[y], "⟦ de cărți¦ books⟧"), n(s + 100, "⟦ de cărți¦ books⟧"), n(s - 100, "⟦ de cărți¦ books⟧"), n(v.sum(), "⟦ de cărți¦ books⟧", "⟦Acesta este totalul celor cinci luni.¦That is the total of all five months.⟧")),
                listOf("${full[x]}: ${v[x]}, ${full[y]}: ${v[y]}", "${v[x]} + ${v[y]} = $s"), v[x] + v[y].toDouble(), "⟦ de cărți¦ books⟧", bars(v, names))
        }
    }

    /** A bar chart in the figure's box, its scale at the left. */
    private fun bars(v: List<Int>, names: List<String>): List<Figure.Mark> {
        val out = ArrayList<Figure.Mark>()
        val l = 850f; val r = 1220f; val b = 440f; val h = 46f
        for (k in 0..6) {
            out += Figure.Mark.Rule(l, b - k * h, r, b - k * h, if (k == 0) Figure.Ink.TEXT else Figure.Ink.FAINT)
            out += Figure.Mark.Label(l - 42f, b - k * h + 10f, "${k * 100}", Geo.TEXT, Figure.Ink.DIM)
        }
        val w = (r - l) / v.size
        for ((k, x) in v.withIndex()) {
            out += Figure.Mark.Bar(l + k * w + 14f, b - x / 100 * h, l + (k + 1) * w - 14f, b, Figure.Ink.TEXT)
            out += Figure.Mark.Label(l + (k + 0.5f) * w, b + 36f, names[k], Geo.TEXT, Figure.Ink.TEXT)
        }
        return out
    }

    private fun equations() {
        t("eqsub", ExamSkill.EQ, "⟦Ecuații cu semnul minus¦Equations with a minus sign⟧", -0.4) {
            val a = int(1, 9); val b = pick((2..15).filter { it != a })
            whole("⟦Soluția ecuației $a − x = $b este numărul întreg:¦The solution of the equation $a − x = $b is the integer:⟧", a - b,
                listOf(n(b - a, why = "⟦Atât este −x; mai schimbă semnul.¦That is −x. Change the sign too.⟧"), n(a + b), n(-(a + b))),
                listOf("−x = $b − $a = ${num(b - a)}", "x = ${num(a - b)}"), solve { a - it == b }.only { it.toDouble() })
        }
        t("eqboth", ExamSkill.EQ, "⟦Ecuații de gradul I¦Linear equations⟧", 0.1) {
            val x = pick((-8..9).filter { it != 0 }); val a = int(4, 9); val c = int(1, a - 2); val b = pick((-9..9).filter { it != 0 }); val e = (a - c) * x + b
            whole("⟦Soluția ecuației ${a}x${plus(b)} = ${if (c == 1) "" else "$c"}x${plus(e)} este:¦The solution of the equation ${a}x${plus(b)} = ${if (c == 1) "" else "$c"}x${plus(e)} is:⟧".replace(" + 0", ""), x,
                listOf(n(-x, why = "⟦Când trece dincolo de egal, termenul își schimbă semnul.¦When a term moves across the equals sign, its sign changes.⟧"), q(e + b, a - c, "⟦Când trece dincolo de egal, termenul își schimbă semnul.¦When a term moves across the equals sign, its sign changes.⟧"), q(e - b, a + c, "⟦Când trece dincolo de egal, termenul își schimbă semnul.¦When a term moves across the equals sign, its sign changes.⟧"), n(x + 1)),
                listOf("⟦Trecem x într-o parte, numerele în cealaltă: ${if (a - c == 1) "" else "${a - c}"}x = ${num(e - b)}¦Move x to one side and the numbers to the other: ${if (a - c == 1) "" else "${a - c}"}x = ${num(e - b)}⟧", "x = ${num(x)}"), solve { a * it + b == c * it + e }.only { it.toDouble() })
        }
        t("system", ExamSkill.EQ, "⟦Sisteme de ecuații¦Systems of equations⟧", 0.5) {
            val x = int(1, 9); val y = pick((1..9).filter { it != x }); val k = int(2, 3); val s = x + y; val e = k * x - y
            whole("⟦Dacă x + y = $s și ${k}x − y = ${num(e)}, atunci x este egal cu:¦If x + y = $s and ${k}x − y = ${num(e)}, then x is equal to:⟧", x,
                listOf(n(y, why = "⟦Acesta este y.¦That is y.⟧"), n(s), n(x + y + e), n(x + 1)),
                listOf("⟦Adunăm ecuațiile, y dispare: ${k + 1}x = ${s + e}¦Add the equations, y goes away: ${k + 1}x = ${s + e}⟧", "x = ${s + e} : ${k + 1} = $x"), solve { k * it - (s - it) == e }.only { it.toDouble() })
        }
        t("quadratic", ExamSkill.EQ, "⟦Ecuații de gradul al II-lea¦Quadratic equations⟧", 0.8) {
            val p = int(2, 8); val o = -int(1, 7).let { if (it == p) it + 1 else it }; val b = -(p + o); val c = p * o
            val bx = when (b) { 1 -> " + x"; -1 -> " − x"; else -> "${plus(b)}x" }
            whole("⟦Cea mai mare soluție a ecuației x^{2}$bx${plus(c)} = 0 este:¦The larger solution of the equation x^{2}$bx${plus(c)} = 0 is:⟧", p,
                listOf(n(o, why = "⟦Aceasta este cealaltă soluție.¦That is the other solution.⟧"), n(-o, why = "⟦Verifică semnele înlocuind în ecuație.¦Check the signs by putting it back into the equation.⟧"), n(-p), n(-c)),
                listOf("⟦Căutăm două numere cu produsul ${num(c)} și suma ${num(p + o)}: $p și ${num(o)}¦Look for two numbers with the product ${num(c)} and the sum ${num(p + o)}: $p and ${num(o)}⟧", "⟦(x − $p)(x + ${-o}) = 0, deci soluțiile sunt $p și ${num(o)}¦(x − $p)(x + ${-o}) = 0, so the solutions are $p and ${num(o)}⟧"), solve { it * it + b * it + c == 0 }.maxOrNull()?.toDouble() ?: Double.NaN)
        }
    }

    private fun inequalities() {
        t("ineq", ExamSkill.INEQ, "⟦Inecuații¦Inequalities⟧", 0.1) {
            val k = pick((-6..8).filter { it != 0 }); val a = int(2, 6); val b = int(1, 9); val c = a * k + b
            words("⟦Mulțimea soluțiilor reale ale inecuației ${a}x + $b ≤ ${num(c)} este:¦The set of real solutions of the inequality ${a}x + $b ≤ ${num(c)} is:⟧", "(−∞; ${num(k)}]",
                listOf("(−∞; ${num(k)})" to "⟦Semnul ≤ ia și capătul.¦The sign ≤ includes the end.⟧", "[${num(k)}; +∞)" to "⟦Soluțiile sunt mai mici decât ${num(k)}.¦The solutions are smaller than ${num(k)}.⟧", "(−∞; ${num(-k)}]" to "⟦Verifică semnul.¦Check the sign.⟧"),
                listOf("${a}x ≤ ${num(c)} − $b = ${num(c - b)}", "⟦x ≤ ${num(k)}, adică (−∞; ${num(k)}]¦x ≤ ${num(k)}, that is (−∞; ${num(k)}]⟧"), a * k + b <= c && a * (k - 1) + b <= c && a * (k + 0.01) + b > c)
        }
        t("ineqneg", ExamSkill.INEQ, "⟦Inecuații împărțite la un număr negativ¦Inequalities divided by a negative number⟧", 0.8) {
            val k = pick((-6..8).filter { it != 0 }); val a = int(2, 6); val b = int(1, 9); val c = b - a * k
            words("⟦Mulțimea soluțiilor reale ale inecuației $b − ${a}x < ${num(c)} este:¦The set of real solutions of the inequality $b − ${a}x < ${num(c)} is:⟧", "(${num(k)}; +∞)",
                listOf("(−∞; ${num(k)})" to "⟦La împărțirea cu un număr negativ semnul se întoarce.¦Dividing by a negative number turns the sign around.⟧", "[${num(k)}; +∞)" to "⟦Semnul < nu ia capătul.¦The sign < does not include the end.⟧", "(${num(-k)}; +∞)" to "⟦Verifică semnul.¦Check the sign.⟧"),
                listOf("−${a}x < ${num(c)} − $b = ${num(c - b)}", "⟦Împărțim la −$a și întoarcem semnul: x > ${num(k)}¦Divide by −$a and turn the sign around: x > ${num(k)}⟧"), b - a * k >= c && b - a * (k + 0.01) < c && b - a * (k - 1) >= c)
        }
        t("modulus", ExamSkill.INEQ, "⟦Inegalități cu modul¦Inequalities with absolute value⟧", 0.6) {
            val a = int(2, 9); val b = int(1, 6); val strict = coin(); val v = if (strict) 2 * a - 1 else 2 * a + 1
            whole("⟦Numărul de numere întregi x pentru care |x − $b| ${if (strict) "<" else "≤"} $a este:¦The number of integers x for which |x − $b| ${if (strict) "<" else "≤"} $a is:⟧", v,
                listOf(n(2 * a, why = "⟦Numără și mijlocul, x = $b.¦Count the middle too, x = $b.⟧"), n(a), n(if (strict) 2 * a + 1 else 2 * a - 1, why = if (strict) "⟦Semnul < nu ia capetele.¦The sign < does not include the ends.⟧" else "⟦Semnul ≤ ia și capetele.¦The sign ≤ includes the ends.⟧"), n(a + b)),
                listOf("⟦−$a ${if (strict) "<" else "≤"} x − $b ${if (strict) "<" else "≤"} $a, deci x este între ${num(b - a)} și ${a + b}${if (strict) ", fără capete" else ", cu capete"}¦−$a ${if (strict) "<" else "≤"} x − $b ${if (strict) "<" else "≤"} $a, so x is between ${num(b - a)} and ${a + b}${if (strict) ", without the ends" else ", with the ends"}⟧", "⟦Sunt $v numere întregi¦There are $v integers⟧"),
                solve { if (strict) abs(it - b) < a else abs(it - b) <= a }.size.toDouble())
        }
        t("intersect", ExamSkill.INEQ, "⟦Intersecția intervalelor¦Intersection of intervals⟧", 0.4) {
            val a = -int(3, 9); val c = int(-2, 1); val b = c + int(2, 4); val e = b + int(1, 5)
            val ok = listOf(a, a + 1, c, b, e).associateWith { x -> x > a && x <= b && x >= c && x < e } + mapOf(-99 to false)
            words("⟦Dacă A = (${num(a)}; $b] și B = [${num(c)}; $e), atunci A ∩ B este:¦If A = (${num(a)}; $b] and B = [${num(c)}; $e), then A ∩ B is:⟧", "[${num(c)}; $b]",
                listOf("(${num(a)}; $e)" to "⟦Aceasta este reuniunea.¦That is the union.⟧", "(${num(c)}; $b)" to "⟦Capetele ${num(c)} și $b sunt în ambele intervale.¦The ends ${num(c)} and $b are in both intervals.⟧", "[${num(c)}; $e)" to "⟦Numerele mai mari decât $b nu sunt în A.¦Numbers greater than $b are not in A.⟧"),
                listOf("⟦Intersecția: numerele aflate în ambele intervale¦The intersection: the numbers that are in both intervals⟧", "⟦De la ${num(c)} (din B) până la $b (din A)¦From ${num(c)} (from B) to $b (from A)⟧"), ok[c] == true && ok[b] == true && ok[a] == false && ok[e] == false && !((c - 1) >= c) && !((b + 1) <= b))
        }
    }

    private fun algebra() {
        /** Do the two sides agree for several x? */
        fun same(f: (Double) -> Double, g: (Double) -> Double) = listOf(-3.0, -0.5, 1.0, 2.0, 5.0).all { abs(f(it) - g(it)) < 1e-6 }
        t("binom", ExamSkill.ALG, "⟦Pătratul unei sume sau diferențe¦The square of a sum or difference⟧", -0.1) {
            val a = int(2, 9); val m = coin(); val s = if (m) "−" else "+"; val k = if (m) -a else a
            words("⟦Forma dezvoltată a expresiei (x $s $a)^{2} este:¦The expanded form of (x $s $a)^{2} is:⟧", "x^{2} $s ${2 * a}x + ${a * a}",
                listOf("x^{2} + ${a * a}" to "⟦Lipsește dublul produsului.¦Twice the product is missing.⟧", "x^{2} $s ${a}x + ${a * a}" to "⟦Termenul din mijloc este dublul produsului.¦The middle term is twice the product.⟧", "x^{2} ${if (m) "+" else "−"} ${2 * a}x + ${a * a}" to "⟦Verifică semnul din mijloc.¦Check the sign in the middle.⟧", "x^{2} $s ${2 * a}x − ${a * a}" to "⟦$a^{2} este cu plus.¦$a^{2} has a plus.⟧"),
                listOf("(a $s b)^{2} = a^{2} $s 2ab + b^{2}", "2 · x · $a = ${2 * a}x, $a^{2} = ${a * a}"), same({ (it + k) * (it + k) }, { it * it + 2 * k * it + a * a }))
        }
        t("diffsq", ExamSkill.ALG, "⟦Diferența de pătrate¦Difference of squares⟧", 0.2) {
            val a = int(2, 5); val b = int(1, 7)
            words("⟦Rezultatul calculului (${a}x − $b)(${a}x + $b) este:¦The result of (${a}x − $b)(${a}x + $b) is:⟧", "${a * a}x^{2} − ${b * b}",
                listOf("${a * a}x^{2} + ${b * b}" to "⟦Este o diferență de pătrate.¦It is a difference of squares.⟧", "${a}x^{2} − ${b * b}" to "⟦Și $a se ridică la pătrat.¦$a is squared too.⟧", "${a * a}x^{2} − ${2 * a * b}x + ${b * b}" to "⟦Acesta este pătratul diferenței.¦That is the square of the difference.⟧"),
                listOf("(a − b)(a + b) = a^{2} − b^{2}", "(${a}x)^{2} − $b^{2} = ${a * a}x^{2} − ${b * b}"), same({ (a * it - b) * (a * it + b) }, { a * a * it * it - b * b }))
        }
        t("sumsq", ExamSkill.ALG, "⟦Suma pătratelor din sumă și produs¦Sum of squares from sum and product⟧", 0.9) {
            val a = int(1, 7); val b = pick((2..8).filter { it != a }); val s = a + b; val p = a * b
            whole("⟦Dacă a + b = $s și ab = $p, atunci a^{2} + b^{2} este egal cu:¦If a + b = $s and ab = $p, then a^{2} + b^{2} is equal to:⟧", s * s - 2 * p,
                listOf(n(s * s, why = "⟦(a + b)^{2} are în plus 2ab.¦(a + b)^{2} has an extra 2ab.⟧"), n(s * s - p, why = "⟦Se scade de două ori produsul.¦Subtract the product twice.⟧"), n(s * s + 2 * p), n(s * p)),
                listOf("a^{2} + b^{2} = (a + b)^{2} − 2ab", "${s * s} − ${2 * p} = ${s * s - 2 * p}"), (a * a + b * b).toDouble())
        }
        t("factor", ExamSkill.ALG, "⟦Descompunerea în factori¦Factorising⟧", 0.5) {
            val p = int(1, 6); val o = pick((2..8).filter { it != p }); val s = p + o
            words("⟦Forma descompusă în factori a expresiei x^{2} − ${s}x + ${p * o} este:¦The factorised form of x^{2} − ${s}x + ${p * o} is:⟧", "(x − $p)(x − $o)",
                listOf("(x + $p)(x + $o)" to "⟦Suma este −$s, deci ambele cu minus.¦The sum is −$s, so both have a minus.⟧", "(x − $p)(x + $o)" to "⟦Produsul ar fi negativ.¦The product would be negative.⟧", "(x + $p)(x − $o)" to "⟦Produsul ar fi negativ.¦The product would be negative.⟧"),
                listOf("⟦Căutăm două numere cu suma $s și produsul ${p * o}: $p și $o¦Look for two numbers with the sum $s and the product ${p * o}: $p and $o⟧", "x^{2} − ${s}x + ${p * o} = (x − $p)(x − $o)"), same({ it * it - s * it + p * o }, { (it - p) * (it - o) }))
        }
        t("cancel", ExamSkill.ALG, "⟦Aducerea la forma cea mai simplă¦Simplifying an expression⟧", 0.7) {
            val a = int(2, 9)
            words("⟦Forma cea mai simplă a expresiei (x + $a)^{2} − (x − $a)^{2} este:¦The simplest form of (x + $a)^{2} − (x − $a)^{2} is:⟧", "${4 * a}x",
                listOf("0" to "⟦Cele două pătrate nu sunt egale.¦The two squares are not equal.⟧", "${2 * a * a}" to "⟦Termenii $a^{2} se reduc.¦The terms $a^{2} cancel.⟧", "${2 * a}x" to "⟦Dublul produsului apare de două ori.¦Twice the product appears two times.⟧", "2x^{2} + ${2 * a * a}" to "⟦Se scade tot pătratul al doilea.¦The whole second square is subtracted.⟧"),
                listOf("(x^{2} + ${2 * a}x + ${a * a}) − (x^{2} − ${2 * a}x + ${a * a})", "⟦x^{2} și ${a * a} se reduc: rămâne ${2 * a}x + ${2 * a}x = ${4 * a}x¦x^{2} and ${a * a} cancel, which leaves ${2 * a}x + ${2 * a}x = ${4 * a}x⟧"), same({ (it + a) * (it + a) - (it - a) * (it - a) }, { 4 * a * it }))
        }
    }

    private fun functions() {
        fun f(a: Int, b: Int) = "f(x) = ${if (a == 1) "" else if (a == -1) "−" else num(a)}x${plus(b)}"
        t("fval", ExamSkill.FUN, "⟦Valoarea unei funcții¦The value of a function⟧", -0.3) {
            val a = pick(-4, -3, -2, 2, 3, 4, 5); val b = pick((-9..9).filter { it != 0 }); val k = -int(1, 5)
            whole("⟦Se consideră funcția f : ℝ → ℝ, ${f(a, b)}. Valoarea f(${num(k)}) este egală cu:¦Consider the function f : ℝ → ℝ, ${f(a, b)}. The value f(${num(k)}) is:⟧", a * k + b,
                listOf(n(-a * k + b, why = "⟦Atenție la semn: ${num(a)} · (${num(k)}) = ${num(a * k)}.¦Watch the sign: ${num(a)} · (${num(k)}) = ${num(a * k)}.⟧"), n(a * k - b), n(a + k + b), n(a * k)),
                listOf("⟦Înlocuim x cu ${num(k)}: ${num(a)} · (${num(k)})${plus(b)}¦Replace x with ${num(k)}: ${num(a)} · (${num(k)})${plus(b)}⟧", "${num(a * k)}${plus(b)} = ${num(a * k + b)}"), a.toDouble() * k + b)
        }
        t("fox", ExamSkill.FUN, "⟦Intersecția graficului cu axele¦Where a graph crosses the axes⟧", 0.5) {
            val a = pick(-3, -2, 2, 3, 4); val r = pick((-5..5).filter { it != 0 }); val b = -a * r
            words("⟦Graficul funcției f : ℝ → ℝ, ${f(a, b)}, intersectează axa Ox în punctul:¦The graph of the function f : ℝ → ℝ, ${f(a, b)}, crosses the axis Ox at the point:⟧", "A(${num(r)}; 0)",
                listOf("A(0; ${num(b)})" to "⟦Aici intersectează axa Oy.¦That is where it crosses the axis Oy.⟧", "A(${num(-r)}; 0)" to "⟦Verifică semnul: f(${num(-r)}) nu este 0.¦Check the sign: f(${num(-r)}) is not 0.⟧", "A(${num(b)}; 0)" to "⟦Se rezolvă ecuația f(x) = 0.¦Solve the equation f(x) = 0.⟧", "A(0; ${num(r)})" to "⟦Pe Ox a doua coordonată este 0.¦On Ox the second coordinate is 0.⟧"),
                listOf("⟦Pe axa Ox, f(x) = 0¦On the axis Ox, f(x) = 0⟧", "⟦${if (a < 0) "−" else ""}${abs(a)}x = ${num(-b)}, deci x = ${num(r)}¦${if (a < 0) "−" else ""}${abs(a)}x = ${num(-b)}, so x = ${num(r)}⟧"), a * r + b == 0)
        }
        t("fpoint", ExamSkill.FUN, "⟦Punct pe graficul funcției¦A point on the graph of a function⟧", 0.3) {
            val a = pick(-3, -2, 2, 3, 4); val x = pick((-5..6).filter { it != 0 }); val b = pick((-9..9).filter { it != 0 }); val y = a * x + b
            whole("⟦Punctul M(m; ${num(y)}) aparține graficului funcției f : ℝ → ℝ, ${f(a, b)}. Atunci m este egal cu:¦The point M(m; ${num(y)}) lies on the graph of the function f : ℝ → ℝ, ${f(a, b)}. Then m is equal to:⟧", x,
                listOf(n(a * y + b, why = "⟦Ai pus ${num(y)} în locul lui x; el este valoarea funcției.¦You put ${num(y)} in place of x, but it is the value of the function.⟧"), n(-x), q(y + b, a), n(y - b)),
                listOf("f(m) = ${num(y)}: ${num(a)}m${plus(b)} = ${num(y)}", "⟦${num(a)}m = ${num(y - b)}, deci m = ${num(x)}¦${num(a)}m = ${num(y - b)}, so m = ${num(x)}⟧"), solve { a * it + b == y }.only { it.toDouble() })
        }
        t("farea", ExamSkill.FUN, "⟦Triunghiul format cu axele¦The triangle formed with the axes⟧", 1.0) {
            val a = pick(-2, -1, 1, 2); val r = pick((2..6).filter { a % 2 == 0 || it % 2 == 0 }); val b = -a * r; val v = r * abs(b) / 2
            whole("⟦Aria triunghiului format de graficul funcției f : ℝ → ℝ, ${f(a, b)}, cu axele Ox și Oy este egală cu:¦The area of the triangle formed by the graph of the function f : ℝ → ℝ, ${f(a, b)}, with the axes Ox and Oy is:⟧", v,
                listOf(n(2 * v, why = "⟦Aria triunghiului este jumătate din produsul catetelor.¦The area of the triangle is half the product of the legs.⟧"), n(r + abs(b)), n(abs(b)), n(r)),
                listOf("⟦Tăieturile cu axele: A($r; 0) și B(0; ${num(b)})¦It crosses the axes at A($r; 0) and B(0; ${num(b)})⟧", "⟦Catetele $r și ${abs(b)}: aria {$r · ${abs(b)}/2} = $v¦The legs are $r and ${abs(b)}: the area is {$r · ${abs(b)}/2} = $v⟧"), abs(b.toDouble() * b / a) / 2)
        }
    }
}
