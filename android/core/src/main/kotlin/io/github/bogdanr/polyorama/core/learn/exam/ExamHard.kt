package io.github.bogdanr.polyorama.core.learn.exam

import io.github.bogdanr.polyorama.core.learn.exam.Geo.P
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The same topics with more steps, for a child who gets the exam's own multiple choice right ([ExamTopic.aim]): harder than
 * Subiectele I and II, so that those are safe. One or more a topic, difficulty over 1.
 */
internal object ExamHard {
    private val list = ArrayList<Template>()
    private fun t(id: String, topic: ExamSkill, name: String, beta: Double, make: Gen.() -> Draft) { list += Template(id, topic, name, beta, make) }
    private fun one(xs: List<Int>) = xs.singleOrNull()?.toDouble() ?: Double.NaN
    private const val CM = " cm"

    val all: List<Template> by lazy { numbers(); geometry(); list }

    private fun numbers() {
        t("nested", ExamSkill.OPS, "⟦Paranteze în paranteze¦Brackets in brackets⟧", 1.3) {
            val a = int(10, 40); val b = int(2, 5); val c = int(2, 9); val d = int(1, 6); val e = d + int(2, 4); val s = (d - e) * (d - e); val v = a - b * (c - s)
            whole("⟦Rezultatul calculului $a − $b · [$c − ($d − $e)^{2}] este egal cu:¦The result of $a − $b · [$c − ($d − $e)^{2}] is:⟧", v,
                listOf(n(a - b * (c + s), why = "⟦($d − $e)^{2} este pozitiv și se scade.¦($d − $e)^{2} is positive and is subtracted.⟧"), n((a - b) * (c - s), why = "⟦Înmulțirea se face înaintea scăderii.¦Multiplication comes before subtraction.⟧"), n(a + b * (c - s)), n(a - b * c - s)),
                listOf("($d − $e)^{2} = (${num(d - e)})^{2} = $s", "⟦[$c − $s] = ${num(c - s)}, iar $b · ${par(c - s)} = ${num(b * (c - s))}¦[$c − $s] = ${num(c - s)}, and $b · ${par(c - s)} = ${num(b * (c - s))}⟧", "$a − ${par(b * (c - s))} = ${num(v)}"), a - b * c + b * (d - e.toDouble()).pow(2))
        }
        t("frparen", ExamSkill.FRAC, "⟦Fracții cu paranteze¦Fractions with brackets⟧", 1.2) {
            val b = pick(2, 3, 4); val e = pick(listOf(3, 4, 5, 6).filter { it != b }); val a = b - 1; val f = int(2, 5); val g = pick(listOf(3, 5, 7).filter { it != f })
            // a/b − 1/e, then divided by f/g.
            val nn = a * e - b; val dd = b * e
            num("⟦Rezultatul calculului ({$a/$b} − {1/$e}) : {$f/$g} este egal cu:¦The result of ({$a/$b} − {1/$e}) : {$f/$g} is:⟧", q(nn * g, dd * f),
                listOf(q(nn * f, dd * g, "⟦La împărțire, a doua fracție se răstoarnă.¦In a division, the second fraction is turned upside down.⟧"), q(a * e * f - b * g, b * e * f, "⟦Paranteza se face prima.¦The bracket comes first.⟧"), q(nn * g + 1, dd * f), q(dd * f, nn * g), q(nn + g, dd + f)),
                listOf("⟦Paranteza: {${a * e}/$dd} − {$b/$dd} = {$nn/$dd}¦The bracket: {${a * e}/$dd} − {$b/$dd} = {$nn/$dd}⟧", "{$nn/$dd} · {$g/$f} = ${q(nn * g, dd * f).text}"), (a / b.toDouble() - 1.0 / e) / (f / g.toDouble()))
        }
        t("powbase", ExamSkill.POW, "⟦Puteri aduse la aceeași bază¦Powers written with the same base⟧", 1.2) {
            val m = int(3, 8); val k = int(3, 9); val c = pick(1, 2, 3); val p = pick(2, 3); val sq = p * p; val cu = p * p * p; val v = 2 * m + k - 3 * c
            fun w(e: Int, why: String = "") = Opt("$p^{${num(e)}}", p.toDouble().pow(e), why)
            num("⟦Rezultatul calculului $sq^{$m} · $p^{$k} : $cu^{$c} este egal cu:¦The result of $sq^{$m} · $p^{$k} : $cu^{$c} is:⟧", w(v),
                listOf(w(m + k - c, "⟦Întâi se aduc toate la baza $p: $sq = $p^{2}, $cu = $p^{3}.¦First write them all with the base $p: $sq = $p^{2}, $cu = $p^{3}.⟧"), w(2 * m + k + 3 * c, "⟦La împărțire exponenții se scad.¦In a division, the exponents are subtracted.⟧"), w(2 * m + k - c), w(v + 1), w(v - 1)),
                listOf("⟦$sq^{$m} = $p^{${2 * m}} și $cu^{$c} = $p^{${3 * c}}¦$sq^{$m} = $p^{${2 * m}} and $cu^{$c} = $p^{${3 * c}}⟧", "$p^{${2 * m} + $k − ${3 * c}} = $p^{${num(v)}}"), sq.toDouble().pow(m) * p.toDouble().pow(k) / cu.toDouble().pow(c))
        }
        t("rootabs", ExamSkill.RAD, "⟦Radicali și modul¦Square roots and absolute value⟧", 1.4) {
            val r = pick(3, 5, 6, 7, 10, 11, 13, 15); val f = sqrt(r.toDouble()).toInt(); val a = f - int(0, minOf(1, f - 1)); val b = f + 1 + int(0, 3); val v = b - a
            whole("⟦Rezultatul calculului |√{$r} − $a| + |√{$r} − $b| este egal cu:¦The result of |√{$r} − $a| + |√{$r} − $b| is:⟧", v,
                listOf(root(2, r).let { Opt("${it.text} − ${a + b}", it.value - a - b, "⟦√{$r} < $b, deci al doilea modul își schimbă semnul.¦√{$r} < $b, so the second absolute value changes its sign.⟧") }, n(a + b), n(-v), n(v + 2)),
                listOf("$a < √{$r} < $b", "√{$r} − $a + $b − √{$r} = $v"), abs(sqrt(r.toDouble()) - a) + abs(sqrt(r.toDouble()) - b))
        }
        t("between", ExamSkill.CMP, "⟦Numere naturale între radicali¦Natural numbers between square roots⟧", 1.1) {
            val a = int(5, 40); val b = a + int(30, 120); val xs = (0..99).filter { it * it > a && it * it < b }
            whole("⟦Numărul de numere naturale n pentru care √{$a} < n < √{$b} este:¦The number of natural numbers n for which √{$a} < n < √{$b} is:⟧", xs.size,
                listOf(n(xs.size + 1), n(xs.size - 1), n(b - a - 1, why = "⟦Se caută pătratele dintre $a și $b, nu toate numerele.¦Look for the squares between $a and $b, not for all the numbers.⟧"), n(xs.size + 2)),
                listOf("$a < n^{2} < $b", "⟦n este de la ${xs.first()} (${xs.first() * xs.first()}) la ${xs.last()} (${xs.last() * xs.last()}): ${xs.size} numere¦n goes from ${xs.first()} (${xs.first() * xs.first()}) to ${xs.last()} (${xs.last() * xs.last()}): the count is ${xs.size}⟧"), Math.ceil(sqrt(b.toDouble())) - Math.floor(sqrt(a.toDouble())) - 1)
        }
        t("multiples", ExamSkill.DIV, "⟦Câte numere sunt divizibile¦How many numbers are divisible⟧", 1.3) {
            val p = pick(2, 3, 4, 6); val s = pick(listOf(5, 9, 10, 8).filter { it % p != 0 }); val m = lcm(p, s); val c = 99 / m - 9 / m
            whole("⟦Numărul numerelor naturale de două cifre divizibile și cu $p, și cu $s este:¦The number of two-digit natural numbers divisible by both $p and $s is:⟧", c,
                listOf(n(99 / p - 9 / p, why = "⟦Trebuie să fie divizibile și cu $s.¦They must be divisible by $s too.⟧"), n(99 / m + 1), n(99 / s - 9 / s, why = "⟦Trebuie să fie divizibile și cu $p.¦They must be divisible by $p too.⟧"), n(c + 2)),
                listOf("⟦Sunt multiplii celui mai mic multiplu comun, $m¦They are the multiples of the lowest common multiple, $m⟧", "⟦De la ${(9 / m + 1) * m} la ${99 / m * m}: $c numere¦From ${(9 / m + 1) * m} to ${99 / m * m}: the count is $c⟧"), (10..99).count { it % p == 0 && it % s == 0 }.toDouble())
        }
        t("parts", ExamSkill.RATIO, "⟦Numere direct proporționale¦Numbers in a given ratio⟧", 1.1) {
            val x = int(2, 4); val y = x + int(1, 3); val z = y + int(1, 3); val k = int(3, 12); val s = (x + y + z) * k
            whole("⟦Trei numere sunt direct proporționale cu $x, $y și $z, iar suma lor este $s. Cel mai mare dintre numere este:¦Three numbers are directly proportional to $x, $y and $z, and their sum is $s. The largest of the numbers is:⟧", z * k,
                listOf(n(x * k, why = "⟦Acesta este cel mai mic.¦That is the smallest.⟧"), n(y * k), n(k, why = "⟦Atât este o parte.¦That is one part.⟧"), n(s / 3)),
                listOf("⟦Sunt $x + $y + $z = ${x + y + z} părți, o parte este $s : ${x + y + z} = $k¦There are $x + $y + $z = ${x + y + z} parts, and one part is $s : ${x + y + z} = $k⟧", "⟦Cel mai mare: $z · $k = ${z * k}¦The largest: $z · $k = ${z * k}⟧"), s * z / (x + y + z).toDouble())
        }
        t("meanadd", ExamSkill.DATA, "⟦Media când se adaugă un număr¦The mean when a number is added⟧", 1.2) {
            val c = int(3, 6); val m = int(6, 15); val u = pick(-1, 1, 2); val x = (c + 1) * (m + u) - c * m
            whole("⟦Media aritmetică a $c numere este $m. Dacă se adaugă încă un număr, media devine ${m + u}. Numărul adăugat este:¦The arithmetic mean of $c numbers is $m. When one more number is added, the mean becomes ${m + u}. The added number is:⟧", x,
                listOf(n(m + u, why = "⟦Aceasta este media nouă.¦That is the new mean.⟧"), n(m + 2 * u, why = "⟦Numărul nou nu are aceeași greutate cu media veche.¦The new number does not weigh as much as the old mean.⟧"), n(c * u), n((c + 1) * (m + u), why = "⟦Aceasta este suma nouă; scade suma veche.¦That is the new sum. Subtract the old sum.⟧")),
                listOf("⟦Suma era $c · $m = ${c * m}, acum este ${c + 1} · ${m + u} = ${(c + 1) * (m + u)}¦The sum was $c · $m = ${c * m}, now it is ${c + 1} · ${m + u} = ${(c + 1) * (m + u)}⟧", "⟦Numărul: ${(c + 1) * (m + u)} − ${c * m} = $x¦The number: ${(c + 1) * (m + u)} − ${c * m} = $x⟧"), one((-200..400).filter { (c * m + it) == (m + u) * (c + 1) }))
        }
        t("eqfrac", ExamSkill.EQ, "⟦Ecuații cu fracții¦Equations with fractions⟧", 1.3) {
            val b = pick(2, 3); val d = if (b == 2) pick(3, 5) else pick(2, 4, 5); val x = int(-6, 9); val a = b * int(1, 5) - x; val c = x - d * int(-2, 2); val e = (x + a) / b - (x - c) / d
            whole("⟦Soluția ecuației {x${plus(a)}/$b} − {x${plus(-c)}/$d} = ${num(e)} este:¦The solution of the equation {x${plus(a)}/$b} − {x${plus(-c)}/$d} = ${num(e)} is:⟧".replace("x + 0", "x"), x,
                listOf(n(-x), n(x + d - b, why = "⟦Minusul din fața fracției schimbă toate semnele.¦The minus in front of the fraction changes all its signs.⟧"), n(x + b), n(e * b * d)),
                listOf("⟦Înmulțim cu ${b * d}: $d(x${plus(a)}) − $b(x${plus(-c)}) = ${num(e * b * d)}¦Multiply by ${b * d}: $d(x${plus(a)}) − $b(x${plus(-c)}) = ${num(e * b * d)}⟧".replace("x + 0", "x"), "⟦${if (abs(d - b) == 1) (if (d < b) "−" else "") else num(d - b)}x = ${num((d - b) * x)}, deci x = ${num(x)}¦${if (abs(d - b) == 1) (if (d < b) "−" else "") else num(d - b)}x = ${num((d - b) * x)}, so x = ${num(x)}⟧"),
                one((-60..60).filter { d * (it + a) - b * (it - c) == e * b * d }))
        }
        t("ineqint", ExamSkill.INEQ, "⟦Suma soluțiilor întregi¦The sum of the integer solutions⟧", 1.3) {
            val a = int(2, 4); val lo = int(-4, 1); val hi = lo + int(3, 5); val b = int(1, 7); val s = (lo + 1..hi).sum()
            whole("⟦Suma numerelor întregi x pentru care ${num(a * lo + b)} < ${a}x + $b ≤ ${a * hi + b} este:¦The sum of the integers x for which ${num(a * lo + b)} < ${a}x + $b ≤ ${a * hi + b} is:⟧".replace("≤ -", "≤ −"), s,
                listOf(n(s + lo, why = "⟦Semnul < nu ia capătul din stânga.¦The sign < does not include the left end.⟧"), n(s - hi, why = "⟦Semnul ≤ ia și capătul din dreapta.¦The sign ≤ includes the right end too.⟧"), n(hi - lo, why = "⟦Atâtea sunt soluțiile; se cere suma lor.¦That is how many solutions there are. The question asks for their sum.⟧"), n(s + 1), n(s + 2)),
                listOf("⟦Scădem $b și împărțim la $a: ${num(lo)} < x ≤ ${num(hi)}¦Subtract $b and divide by $a: ${num(lo)} < x ≤ ${num(hi)}⟧", "⟦Suma de la ${num(lo + 1)} la ${num(hi)} este ${num(s)}¦The sum from ${num(lo + 1)} to ${num(hi)} is ${num(s)}⟧"), (-50..50).filter { a * it + b > a * lo + b && a * it + b <= a * hi + b }.sum().toDouble())
        }
        t("recip", ExamSkill.ALG, "⟦Suma cu inversul¦The sum with the reciprocal⟧", 1.3) {
            val s = int(3, 12); val x = (s + sqrt(s * s - 4.0)) / 2
            whole("⟦Dacă x + {1/x} = $s, atunci x^{2} + {1/x^{2}} este egal cu:¦If x + {1/x} = $s, then x^{2} + {1/x^{2}} is equal to:⟧", s * s - 2,
                listOf(n(s * s, why = "⟦La ridicarea la pătrat apare și 2 · x · {1/x} = 2.¦Squaring also gives 2 · x · {1/x} = 2.⟧"), n(s * s + 2, why = "⟦Acel 2 se scade.¦That 2 is subtracted.⟧"), n(2 * s), n(s * s - 1)),
                listOf("(x + {1/x})^{2} = x^{2} + 2 + {1/x^{2}} = ${s * s}", "${s * s} − 2 = ${s * s - 2}"), Math.rint((x * x + 1 / (x * x)) * 1e6) / 1e6)
        }
        t("ftwo", ExamSkill.FUN, "⟦Funcția prin două puncte¦The function through two points⟧", 1.2) {
            val a = pick(-3, -2, 2, 3); val k = int(1, 4); val b = -a * k; val m = k + int(1, 4)
            whole("⟦Graficul funcției f : ℝ → ℝ, f(x) = ax + b, trece prin punctele A($k; 0) și B(0; ${num(b)}). Valoarea f($m) este egală cu:¦The graph of the function f : ℝ → ℝ, f(x) = ax + b, passes through the points A($k; 0) and B(0; ${num(b)}). The value f($m) is:⟧", a * m + b,
                listOf(n(-(a * m + b)), n(a * m, why = "⟦Se adună și b = ${num(b)}.¦Add b = ${num(b)} too.⟧"), n(a + b), n(b)),
                listOf("⟦f(0) = b = ${num(b)}, iar f($k) = 0 dă a = ${num(a)}¦f(0) = b = ${num(b)}, and f($k) = 0 gives a = ${num(a)}⟧", "f($m) = ${num(a)} · $m${plus(b)} = ${num(a * m + b)}"), b * (1 - m / k.toDouble()))
        }
    }

    private fun geometry() {
        t("segratio", ExamSkill.SEG, "⟦Punct care împarte un segment într-un raport¦A point that divides a segment in a ratio⟧", 1.1) {
            val p = int(1, 3); val s = p + int(1, 3); val k = 2 * int(1, 4); val l = (p + s) * k; val v = l / 2 - p * k
            whole("⟦Punctul M aparține segmentului AB, astfel încât {AM/MB} = {$p/$s}. Dacă AB = $l cm și N este mijlocul lui AB, atunci MN este egal cu:¦The point M is on the segment AB, so that {AM/MB} = {$p/$s}. If AB = $l cm and N is the midpoint of AB, then MN is equal to:⟧", v,
                listOf(n(p * k, CM, "⟦Aceasta este lungimea lui AM.¦That is the length of AM.⟧"), n(l / 2, CM, "⟦Aceasta este lungimea lui AN.¦That is the length of AN.⟧"), n(s * k, CM, "⟦Aceasta este lungimea lui MB.¦That is the length of MB.⟧")),
                listOf("⟦AB are ${p + s} părți, deci AM = $p · $k = ${p * k} cm¦AB has ${p + s} parts, so AM = $p · $k = ${p * k} cm⟧", "MN = AN − AM = ${l / 2} − ${p * k} = $v cm"), l / 2.0 - l * p / (p + s.toDouble()), CM,
                Geo().p("A", 0, 0).p("M", p * k, 0).p("N", l / 2, 0).p("B", l, 0).path("AMNB").circle("A", l * 0.012).circle("M", l * 0.012).circle("N", l * 0.012).circle("B", l * 0.012).marks())
        }
        t("incentre", ExamSkill.ANG, "⟦Unghiul dintre două bisectoare¦The angle of two bisectors⟧", 1.3) {
            val a = 2 * int(20, 50); val h = 1 / kotlin.math.tan(a * PI / 360); val i = kotlin.math.tan((90 - a / 2) * PI / 360)
            whole("⟦În triunghiul ABC, măsura unghiului BAC este de $a°. Bisectoarele unghiurilor ABC și ACB se intersectează în I. Măsura unghiului BIC este egală cu:¦In the triangle ABC, the angle BAC measures $a°. The bisectors of the angles ABC and ACB meet at I. The measure of the angle BIC is:⟧", 90 + a / 2,
                listOf(n(180 - a, "°", "⟦Atât fac unghiurile ABC și ACB împreună.¦That is the angles ABC and ACB together.⟧"), n(90 - a / 2, "°", "⟦Atât fac jumătățile lor; unghiul BIC este restul până la 180°.¦That is their halves together. The angle BIC is the rest up to 180°.⟧"), n(2 * a, "°"), n(180 - a / 2, "°")),
                listOf("⟦∢ABC + ∢ACB = 180° − $a° = ${180 - a}°, iar jumătățile fac ${90 - a / 2}°¦∢ABC + ∢ACB = 180° − $a° = ${180 - a}°, and their halves make ${90 - a / 2}°⟧", "∢BIC = 180° − ${90 - a / 2}° = ${90 + a / 2}°"), Geo.deg(P(-1.0, 0.0), P(0.0, i), P(1.0, 0.0)), "°",
                Geo.triangle(P(0.0, h), P(-1.0, 0.0), P(1.0, 0.0)).p("I", 0.0, i).path("BIC").marks())
        }
        t("garea", ExamSkill.TRI, "⟦Arii și centrul de greutate¦Areas and the centroid⟧", 1.4) {
            val b = 2 * int(3, 9); val h = 3 * int(2, 6); val s = b * h / 2
            whole("⟦În figura alăturată, G este centrul de greutate al triunghiului ABC, AD este înălțime, BC = $b cm și AD = $h cm. Aria triunghiului GBC este egală cu:¦In the figure, G is the centroid of the triangle ABC, AD is an altitude, BC = $b cm and AD = $h cm. The area of the triangle GBC is:⟧", s / 3,
                listOf(n(s, " cm²", "⟦Aceasta este aria triunghiului ABC.¦That is the area of the triangle ABC.⟧"), n(s / 2, " cm²", "⟦G este la o treime de BC, nu la jumătate.¦G is one third of the height above BC, not half.⟧"), n(2 * s / 3, " cm²")),
                listOf("⟦Aria ABC este {$b · $h/2} = $s cm²¦The area of ABC is {$b · $h/2} = $s cm²⟧", "⟦Distanța de la G la BC este o treime din AD, deci aria GBC este $s : 3 = ${s / 3} cm²¦The distance from G to BC is one third of AD, so the area of GBC is $s : 3 = ${s / 3} cm²⟧"), Geo.area(P((3 + 0 + 9) * b / 27.0, h / 3.0), P(0.0, 0.0), P(b.toDouble(), 0.0)), " cm²",
                Geo.triangle(P(3.0, 7.0), P(0.0, 0.0), P(9.0, 0.0)).p("D", 3, 0).p("G", 4.0, 7 / 3.0).path("AD").path("BGC").angle("A", "D", "C").marks())
        }
        t("altlegs", ExamSkill.RIGHT, "⟦Înălțimea din catete¦The altitude from the legs⟧", 1.2) {
            val k = int(1, 4); val (x, y) = if (coin()) 15 * k to 20 * k else 20 * k to 15 * k; val g = Geo.sides(x.toDouble(), 25.0 * k, y.toDouble()).p("D", x * x / (25.0 * k), 0.0).path("AD").angle("B", "A", "C").angle("A", "D", "C")
            whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu AB = $x cm și AC = $y cm. Înălțimea AD este egală cu:¦In the figure, the triangle ABC has a right angle at A, with AB = $x cm and AC = $y cm. The altitude AD is equal to:⟧", 12 * k,
                listOf(n(25 * k, CM, "⟦Aceasta este ipotenuza.¦That is the hypotenuse.⟧"), rootOver(25 * k, 1, 2, CM, "⟦Aceasta este mediana, nu înălțimea.¦That is the median, not the altitude.⟧"), n(10 * k, CM), n(x * y / 2, CM, "⟦Aceasta este aria.¦That is the area.⟧")),
                listOf("BC = √{$x^{2} + $y^{2}} = ${25 * k} cm", "AD = {AB · AC/BC} = {$x · $y/${25 * k}} = ${12 * k} cm"), 2 * Geo.area(P(0.0, 0.0), P(x.toDouble(), 0.0), P(0.0, y.toDouble())) / Geo.dist(P(x.toDouble(), 0.0), P(0.0, y.toDouble())), CM, g.marks())
        }
        t("trigsum", ExamSkill.TRIG, "⟦O funcție trigonometrică din alta¦One trigonometric function from another⟧", 1.4) {
            val (a, b, c) = pick(Triple(3, 4, 5), Triple(4, 3, 5), Triple(5, 12, 13), Triple(12, 5, 13), Triple(8, 15, 17), Triple(15, 8, 17), Triple(7, 24, 25), Triple(24, 7, 25))
            num("⟦Dacă x este măsura unui unghi ascuțit și sin x = {$a/$c}, atunci cos x + tg x este egal cu:¦If x is the measure of an acute angle and sin x = {$a/$c}, then cos x + tg x is equal to:⟧", q(b * b + a * c, b * c),
                listOf(q(b, c, "⟦Aceasta este doar cos x.¦That is only cos x.⟧"), q(a, b, "⟦Aceasta este doar tg x.¦That is only tg x.⟧"), q(a * b + b * c, a * c, "⟦tg x este sin x supra cos x, nu invers.¦tg x is sin x over cos x, not the other way round.⟧"), q(a + b, c)),
                listOf("⟦Cateta alăturată este √{$c^{2} − $a^{2}} = $b, deci cos x = {$b/$c} și tg x = {$a/$b}¦The adjacent leg is √{$c^{2} − $a^{2}} = $b, so cos x = {$b/$c} and tg x = {$a/$b}⟧", "{$b/$c} + {$a/$b} = ${q(b * b + a * c, b * c).text}"), kotlin.math.asin(a / c.toDouble()).let { kotlin.math.cos(it) + kotlin.math.tan(it) })
        }
        t("trapdiag", ExamSkill.SIM, "⟦Diagonalele trapezului¦The diagonals of a trapezium⟧", 1.2) {
            val p = int(1, 3); val s = p + int(1, 3); val g0 = gcd(p, s); val (x, y) = p / g0 to s / g0; val m = int(1, 4); val k = int(1, 4)
            val g = Geo().p("A", 0.0, 0.0).p("B", 9.0, 0.0).p("C", 2.0 + 9.0 * x / y, 5.0).p("D", 2.0, 5.0).path("ABCDA").path("AC").path("BD").p("O", (2.0 + 9.0 * x / y) * y / (x + y), 5.0 * y / (x + y))
            whole("⟦În trapezul ABCD, cu AB ∥ CD, AB = ${y * m} cm și CD = ${x * m} cm, diagonalele se intersectează în O. Dacă AC = ${(x + y) * k} cm, atunci AO este egal cu:¦In the trapezium ABCD, with AB ∥ CD, AB = ${y * m} cm and CD = ${x * m} cm, the diagonals meet at O. If AC = ${(x + y) * k} cm, then AO is equal to:⟧", y * k,
                listOf(n(x * k, CM, "⟦Aceasta este lungimea lui OC.¦That is the length of OC.⟧"), rootOver((x + y) * k, 1, 2, CM, "⟦Diagonalele trapezului nu se înjumătățesc.¦The diagonals of a trapezium do not halve each other.⟧"), n(y * m, CM), n((x + y) * k, CM)),
                listOf("⟦Triunghiurile AOB și COD sunt asemenea: {AO/OC} = {AB/CD} = ${fr(y, x)}¦The triangles AOB and COD are similar: {AO/OC} = {AB/CD} = ${fr(y, x)}⟧", "AO = {$y/${x + y}} · ${(x + y) * k} = ${y * k} cm"), (x + y) * k * (y * m) / ((x + y) * m).toDouble(), CM, g.marks())
        }
        t("isotrap", ExamSkill.QUAD, "⟦Trapezul isoscel¦The isosceles trapezium⟧", 1.3) {
            val (x, h, l) = triple(2); val b = int(2, 9); val a = b + 2 * x; val g = Geo().p("A", 0, 0).p("B", a, 0).p("C", x + b, h).p("D", x, h).path("ABCDA")
            whole("⟦În figura alăturată, ABCD este trapez isoscel, cu AB ∥ CD, AB = $a cm, CD = $b cm și AD = BC = $l cm. Aria trapezului este egală cu:¦In the figure, ABCD is an isosceles trapezium, with AB ∥ CD, AB = $a cm, CD = $b cm and AD = BC = $l cm. The area of the trapezium is:⟧", (a + b) * h / 2,
                listOf(io((a + b) * l, " cm²", "⟦Se folosește înălțimea, nu latura AD.¦Use the height, not the side AD.⟧"), n((a + b) * h, " cm²", "⟦Se împarte la 2.¦Divide by 2.⟧"), n(b * h, " cm²"), n(a + b + 2 * l, " cm²", "⟦Acesta este perimetrul.¦That is the perimeter.⟧")),
                listOf("⟦Perpendiculara din D taie pe AB {$a − $b/2} = $x cm, deci înălțimea este √{$l^{2} − $x^{2}} = $h cm¦The perpendicular from D cuts off {$a − $b/2} = $x cm of AB, so the height is √{$l^{2} − $x^{2}} = $h cm⟧", "⟦Aria este {($a + $b) · $h/2} = ${(a + b) * h / 2} cm²¦The area is {($a + $b) · $h/2} = ${(a + b) * h / 2} cm²⟧"),
                Geo.area(P(0.0, 0.0), P(a.toDouble(), 0.0), P(x + b.toDouble(), h.toDouble()), P(x.toDouble(), h.toDouble())), " cm²", g.marks())
        }
        t("tangent", ExamSkill.CIRC, "⟦Tangenta la cerc¦The tangent to a circle⟧", 1.1) {
            val (r, y, c) = triple(3); val tx = r * r / c.toDouble(); val ty = r * y / c.toDouble()
            whole("⟦Din punctul P, exterior cercului cu centrul în O și raza de $r cm, se duce tangenta PT la cerc, cu T pe cerc. Dacă OP = $c cm, atunci PT este egal cu:¦From the point P, outside the circle with the centre O and the radius $r cm, the tangent PT is drawn, with T on the circle. If OP = $c cm, then PT is equal to:⟧", y,
                listOf(n(c - r, CM, "⟦Aceasta este distanța de la P la cerc.¦That is the distance from P to the circle.⟧"), io(2 * (c * c + r * r), CM, "").let { root(1, c * c + r * r, CM, "⟦OP este ipotenuza, nu catetă.¦OP is the hypotenuse, not a leg.⟧") }, n(r, CM), n(c, CM)),
                listOf("⟦Raza OT este perpendiculară pe tangenta PT¦The radius OT is perpendicular to the tangent PT⟧", "PT = √{$c^{2} − $r^{2}} = $y cm"), Geo.dist(P(tx, ty), P(c.toDouble(), 0.0)), CM,
                Geo().p("O", 0, 0).p("P", c, 0).p("T", tx, ty).circle("O", r.toDouble()).path("OPTO").angle("O", "T", "P").marks())
        }
        t("conevol", ExamSkill.SOLID, "⟦Volumul conului¦The volume of a cone⟧", 1.2) {
            val (r, h, g) = pick(Triple(3, 4, 5), Triple(4, 3, 5), Triple(6, 8, 10), Triple(8, 6, 10), Triple(5, 12, 13), Triple(9, 12, 15), Triple(12, 9, 15), Triple(8, 15, 17), Triple(12, 5, 13)); val v = r * r * h / 3
            num("⟦Un con circular drept are raza bazei de $r cm și generatoarea de $g cm. Volumul conului este egal cu:¦A right circular cone has the base radius $r cm and the slant height $g cm. The volume of the cone is:⟧", pi(v, " cm³"),
                listOf(pi(3 * v, " cm³", "⟦Acesta este volumul cilindrului; conul este o treime.¦That is the volume of the cylinder. The cone is one third of it.⟧"), Opt("{${r * r * g}π/3} cm³", r * r * g * PI / 3, "⟦Se folosește înălțimea, nu generatoarea.¦Use the height, not the slant height.⟧"), pi(r * g, " cm³", "⟦Aceasta este aria laterală.¦That is the lateral area.⟧"), pi(v + r, " cm³"), pi(2 * v, " cm³"), pi(v + 2 * r, " cm³")),
                listOf("⟦Înălțimea: √{$g^{2} − $r^{2}} = $h cm¦The height: √{$g^{2} − $r^{2}} = $h cm⟧", "⟦Volumul este {πr^{2}h/3} = ${v}π cm³¦The volume is {πr^{2}h/3} = ${v}π cm³⟧"), PI * r * r * sqrt(g.toDouble() * g - r * r) / 3)
        }
        t("edgeang", ExamSkill.SPACE, "⟦Unghiul dintre o dreaptă și un plan¦The angle between a line and a plane⟧", 1.4) {
            val e = 3 * int(1, 4); val u = pick(30, 45, 60)
            val vo = when (u) { 45 -> n(e, CM); 60 -> root(e, 3, CM); else -> root(e / 3, 3, CM) }
            whole("⟦O piramidă patrulateră regulată VABCD are AC = ${2 * e} cm și înălțimea VO = ${vo.text}. Măsura unghiului dintre dreapta VA și planul (ABC) este egală cu:¦A regular square pyramid VABCD has AC = ${2 * e} cm and the height VO = ${vo.text}. The angle between the line VA and the plane (ABC) measures:⟧", u,
                listOf(30, 45, 60, 90).map { n(it, "°") },
                listOf("⟦Proiecția lui VA pe plan este OA = $e cm, deci unghiul este VAO¦The projection of VA on the plane is OA = $e cm, so the angle is VAO⟧", "⟦tg VAO = {VO/OA} = ${when (u) { 45 -> "1"; 60 -> "√{3}"; else -> "{√{3}/3}" }}, adică $u°¦tg VAO = {VO/OA} = ${when (u) { 45 -> "1"; 60 -> "√{3}"; else -> "{√{3}/3}" }}, that is $u°⟧"), Math.toDegrees(atan(vo.value / e)), "°",
                Geo.pyramid(4.0, 3.6).dash("AC").marks())
        }
    }
    /** twice/2 with its unit: a half stays a fraction. */
    private fun io(twice: Int, unit: String, why: String) = rootOver(twice, 1, 2, unit, why)
}
