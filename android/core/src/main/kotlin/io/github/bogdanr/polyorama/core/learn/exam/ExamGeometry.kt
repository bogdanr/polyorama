package io.github.bogdanr.polyorama.core.learn.exam

import io.github.bogdanr.polyorama.core.learn.exam.Geo.P
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Subiectul al II-lea: geometry ([ExamSkill.part] 2). Every template is described in [Template]; never change one, add. */
internal object ExamGeometry {
    private val list = ArrayList<Template>()
    private fun t(id: String, topic: ExamSkill, name: String, beta: Double, make: Gen.() -> Draft) { list += Template(id, topic, name, beta, make) }
    private fun rad(d: Int) = d * PI / 180
    private fun at(d: Int, r: Double = 1.0) = P(r * cos(rad(d)), r * sin(rad(d)))
    private const val CM = " cm"
    private const val CM2 = " cm²"
    private const val CM3 = " cm³"

    val all: List<Template> by lazy {
        segments(); angles(); triangles(); rightTriangles(); trig(); similar(); quads(); circles(); solids(); space()
        list
    }

    private fun segments() {
        t("mid", ExamSkill.SEG, "⟦Mijlocul unui segment¦The midpoint of a segment⟧", -0.4) {
            val l = 4 * int(2, 12)
            whole("⟦În figura alăturată, M este mijlocul segmentului AB, iar N este mijlocul segmentului AM. Dacă AB = $l cm, atunci lungimea segmentului NB este egală cu:¦In the figure, M is the midpoint of the segment AB and N is the midpoint of the segment AM. If AB = $l cm, then the length of NB is:⟧", 3 * l / 4,
                listOf(n(l / 4, CM, "⟦Aceasta este lungimea lui AN.¦That is the length of AN.⟧"), n(l / 2, CM, "⟦Aceasta este lungimea lui MB.¦That is the length of MB.⟧")),
                listOf("AM = $l : 2 = ${l / 2} cm, AN = ${l / 2} : 2 = ${l / 4} cm", "NB = AB − AN = $l − ${l / 4} = ${3 * l / 4} cm"),
                l - (0 + l / 2.0) / 2, CM, Geo().p("A", 0, 0).p("N", 1, 0).p("M", 2, 0).p("B", 4, 0).path("ANMB").apply { dots(this, "ANMB") }.marks())
        }
        t("symm", ExamSkill.SEG, "⟦Simetricul unui punct¦The reflection of a point⟧", -0.3) {
            val s = "MNPQR"; val c = int(1, 3); val o = pick((1..2).filter { c - it >= 0 && c + it <= 4 }); val side = if (coin()) 1 else -1
            val from = c - side * o; val to = c + side * o
            words("⟦În figura alăturată, punctele M, N, P, Q și R sunt coliniare, în această ordine, și MN = NP = PQ = QR. Simetricul punctului ${s[from]} față de punctul ${s[c]} este punctul:¦In the figure, the points M, N, P, Q and R are on one line, in this order, and MN = NP = PQ = QR. The reflection of the point ${s[from]} in the point ${s[c]} is the point:⟧", "${s[to]}",
                s.filterIndexed { i, _ -> i != to }.map { "$it" to if (it == s[c]) "⟦Acesta este centrul de simetrie.¦That is the centre of the reflection.⟧" else if (it == s[from]) "⟦Simetricul este de cealaltă parte a lui ${s[c]}.¦The reflection is on the other side of ${s[c]}.⟧" else "⟦Distanțele până la ${s[c]} trebuie să fie egale.¦The distances to ${s[c]} must be equal.⟧" }.let { w -> if (coin()) w else w.reversed() },
                listOf("⟦${s[c]} trebuie să fie mijlocul segmentului¦${s[c]} must be the midpoint of the segment⟧", "⟦${s[from]}${s[c]} = ${s[c]}${s[to]}, deci simetricul este ${s[to]}¦${s[from]}${s[c]} = ${s[c]}${s[to]}, so the reflection is ${s[to]}⟧"), from + to == 2 * c,
                Geo().p("M", 0, 0).p("N", 1, 0).p("P", 2, 0).p("Q", 3, 0).p("R", 4, 0).path("MNPQR").apply { dots(this, s) }.marks())
        }
        t("mids", ExamSkill.SEG, "⟦Distanța dintre două mijloace¦The distance between two midpoints⟧", 0.4) {
            val a = 2 * int(2, 9); val b = 2 * int(2, 9)
            whole("⟦În figura alăturată, punctele A, B și C sunt coliniare, în această ordine, AB = $a cm și BC = $b cm. Dacă M și N sunt mijloacele segmentelor AB, respectiv BC, atunci MN este egal cu:¦In the figure, the points A, B and C are on one line, in this order, AB = $a cm and BC = $b cm. If M is the midpoint of AB and N is the midpoint of BC, then MN is equal to:⟧", (a + b) / 2,
                listOf(n(a + b, CM, "⟦Aceasta este lungimea lui AC.¦That is the length of AC.⟧"), n(a / 2 + b, CM), n(a + b / 2, CM)),
                listOf("⟦MB = ${a / 2} cm și BN = ${b / 2} cm¦MB = ${a / 2} cm and BN = ${b / 2} cm⟧", "MN = MB + BN = ${(a + b) / 2} cm"), (a + b / 2.0) - a / 2.0, CM,
                Geo().p("A", 0, 0).p("M", a / 2, 0).p("B", a, 0).p("N", a + b / 2, 0).p("C", a + b, 0).path("AMBNC").apply { dots(this, "AMBNC") }.marks())
        }
    }
    /** Small marks where the points sit on their line. */
    private fun dots(g: Geo, names: String) { for (c in names) g.circle("$c", 0.012 * g.span()) }

    private fun angles() {
        t("suppl", ExamSkill.ANG, "⟦Unghiuri complementare și suplementare¦Complementary and supplementary angles⟧", -0.6) {
            val a = 5 * int(3, 17); val c = coin(); val s = if (c) 90 else 180
            whole("⟦Măsura ${if (c) "complementului" else "suplementului"} unghiului cu măsura de $a° este egală cu:¦The ${if (c) "complement" else "supplement"} of an angle of $a° measures:⟧", s - a,
                listOf(n(270 - s - a, "°", if (c) "⟦Complementul se ia până la 90°.¦The complement goes up to 90°.⟧" else "⟦Suplementul se ia până la 180°.¦The supplement goes up to 180°.⟧"), n(360 - a, "°"), n(a, "°"), n(s - a + 10, "°")),
                listOf("⟦Două unghiuri ${if (c) "complementare" else "suplementare"} au suma de $s°¦Two ${if (c) "complementary" else "supplementary"} angles add up to $s°⟧", "$s° − $a° = ${s - a}°"), s.toDouble() - a, "°")
        }
        t("parallel", ExamSkill.ANG, "⟦Drepte paralele tăiate de o secantă¦Parallel lines cut by a transversal⟧", 0.0) {
            val a = pick(listOf(40, 45, 50, 55, 65, 70, 75, 80)); val same = coin()
            // d1 through B, d2 through C, both level; the line BC makes the angle a with d2 at C.
            val h = 2.0; val b = P(h / tan(rad(a)), h); val c = P(0.0, 0.0)
            val v = if (same) 180 - a else a
            val g = Geo().p("A", b.x - 2.6, h).p("B", b.x, h).p("E", b.x + 2.6, h).p("D", 2.8, 0.0).p("C", 0.0, 0.0).p("F", -2.2, 0.0)
                .path("ABE").path("FCD").path("BC").angle("B", "C", "D", "$a°")
            val x = if (same) P(b.x + 1, h) else P(b.x - 1, h)
            whole("⟦În figura alăturată, dreptele AE și FD sunt paralele, iar măsura unghiului BCD este de $a°. Măsura unghiului ${if (same) "CBE" else "ABC"} este egală cu:¦In the figure, the lines AE and FD are parallel and the angle BCD measures $a°. The measure of the angle ${if (same) "CBE" else "ABC"} is:⟧", v,
                listOf(n(180 - v, "°", if (same) "⟦Unghiurile interne de aceeași parte au suma de 180°.¦Interior angles on the same side add up to 180°.⟧" else "⟦Unghiurile alterne interne sunt egale.¦Alternate interior angles are equal.⟧"), n(90 - a + 90 * (a / 90), "°"), n(90, "°"), n(v + 10, "°")),
                if (same) listOf("⟦Unghiurile BCD și CBE sunt interne de aceeași parte a secantei¦The angles BCD and CBE are interior, on the same side of the transversal⟧", "⟦Suma lor este 180°: 180° − $a° = $v°¦They add up to 180°: 180° − $a° = $v°⟧") else listOf("⟦Unghiurile BCD și ABC sunt alterne interne¦The angles BCD and ABC are alternate interior angles⟧", "⟦Dreptele sunt paralele, deci unghiurile sunt egale: $v°¦The lines are parallel, so the angles are equal: $v°⟧"),
                Geo.deg(x, b, c), "°", g.marks())
        }
        t("altperp", ExamSkill.ANG, "⟦Paralele și perpendiculare¦Parallel and perpendicular lines⟧", 0.7) {
            val a = 5 * int(5, 12); val dc = 10.0
            val ax = dc * cos(rad(a)) * cos(rad(a)); val ay = dc * cos(rad(a)) * sin(rad(a))
            val g = Geo().p("A", ax, ay).p("B", ax - 6, ay).p("C", dc, 0.0).p("D", 0.0, 0.0).path("AB").path("DC").path("DAC").angle("A", "D", "C", "$a°").angle("D", "A", "C")
            whole("⟦În figura alăturată, dreptele AB și CD sunt paralele, iar DA este perpendiculară pe AC. Dacă măsura unghiului ADC este de $a°, atunci măsura unghiului CAB este egală cu:¦In the figure, the lines AB and CD are parallel and DA is perpendicular to AC. If the angle ADC measures $a°, then the measure of the angle CAB is:⟧", 90 + a,
                listOf(n(90 - a, "°", "⟦Acesta este unghiul ACD.¦That is the angle ACD.⟧"), n(180 - a, "°"), n(90, "°", "⟦Acesta este unghiul DAC; se adună și unghiul DAB.¦That is the angle DAC. Add the angle DAB too.⟧")),
                listOf("⟦Unghiurile ADC și DAB sunt alterne interne: ∢DAB = $a°¦The angles ADC and DAB are alternate interior angles: ∢DAB = $a°⟧", "∢CAB = ∢DAB + ∢DAC = $a° + 90° = ${90 + a}°"), Geo.deg(P(ax - 6, ay), P(ax, ay), P(dc, 0.0)), "°", g.marks())
        }
        t("bisect", ExamSkill.ANG, "⟦Bisectoarea unui unghi¦The bisector of an angle⟧", 0.3) {
            val a = 4 * int(15, 38)
            val g = Geo().p("O", 0.0, 0.0).p("A", 1.0, 0.0).at("D", a / 4).at("C", a / 2).at("B", a).path("AOB").path("OC").path("OD")
            whole("⟦În figura alăturată, unghiul AOB are măsura de $a°, OC este bisectoarea unghiului AOB, iar OD este bisectoarea unghiului AOC. Măsura unghiului DOB este egală cu:¦In the figure, the angle AOB measures $a°, OC is the bisector of the angle AOB and OD is the bisector of the angle AOC. The measure of the angle DOB is:⟧", 3 * a / 4,
                listOf(n(a / 4, "°", "⟦Acesta este unghiul AOD.¦That is the angle AOD.⟧"), n(a / 2, "°", "⟦Acesta este unghiul COB.¦That is the angle COB.⟧")),
                listOf("∢AOC = $a° : 2 = ${a / 2}°, ∢AOD = ${a / 2}° : 2 = ${a / 4}°", "∢DOB = $a° − ${a / 4}° = ${3 * a / 4}°"), Geo.deg(at(a / 4), P(0.0, 0.0), at(a)), "°", g.marks())
        }
    }

    private fun triangles() {
        t("isoper", ExamSkill.TRI, "⟦Perimetrul triunghiului isoscel¦The perimeter of an isosceles triangle⟧", -0.3) {
            val b = 2 * int(2, 8); val l = b / 2 + int(2, 9); val p = b + 2 * l
            whole("⟦În figura alăturată este reprezentat triunghiul isoscel ABC, cu AB = AC și BC = $b cm. Perimetrul triunghiului ABC este egal cu $p cm. Lungimea segmentului AB este egală cu:¦The figure shows the isosceles triangle ABC, with AB = AC and BC = $b cm. The perimeter of the triangle ABC is $p cm. The length of AB is:⟧", l,
                listOf(n(p - b, CM, "⟦Atât fac AB și AC împreună.¦That is AB and AC together.⟧"), n(b, CM), n(p / 2, CM)),
                listOf("AB + AC = $p − $b = ${p - b} cm", "AB = AC = ${p - b} : 2 = $l cm"), (1..200).first { it + it + b == p }.toDouble(), CM,
                Geo.sides(l.toDouble(), b.toDouble(), l.toDouble()).size("B", "C", "$b cm").marks())
        }
        t("isoang", ExamSkill.TRI, "⟦Unghiurile triunghiului isoscel¦The angles of an isosceles triangle⟧", -0.1) {
            val a = 2 * int(18, 60); val top = coin(); val base = (180 - a) / 2
            val g = Geo.triangle(P(0.0, 1 / tan(rad(a) / 2)), P(-1.0, 0.0), P(1.0, 0.0))
            if (top) whole("⟦În triunghiul isoscel ABC, cu AB = AC, măsura unghiului BAC este de $a°. Măsura unghiului ABC este egală cu:¦In the isosceles triangle ABC, with AB = AC, the angle BAC measures $a°. The measure of the angle ABC is:⟧", base,
                listOf(n(180 - a, "°", "⟦Atât fac cele două unghiuri de la bază împreună.¦That is the two base angles together.⟧"), n(a / 2, "°"), n(a, "°", "⟦Egale sunt unghiurile de la bază.¦The equal angles are the ones at the base.⟧")),
                listOf("⟦Unghiurile de la bază sunt egale¦The base angles are equal⟧", "(180° − $a°) : 2 = $base°"), Geo.deg(P(0.0, 1 / tan(rad(a) / 2)), P(-1.0, 0.0), P(1.0, 0.0)), "°", g.angle("B", "A", "C", "$a°").marks())
            else whole("⟦În triunghiul isoscel ABC, cu AB = AC, măsura unghiului ABC este de $base°. Măsura unghiului BAC este egală cu:¦In the isosceles triangle ABC, with AB = AC, the angle ABC measures $base°. The measure of the angle BAC is:⟧", a,
                listOf(n(180 - base, "°", "⟦Se scad ambele unghiuri de la bază.¦Subtract both base angles.⟧"), n(base, "°", "⟦Egale sunt unghiurile de la bază.¦The equal angles are the ones at the base.⟧"), n(2 * base, "°")),
                listOf("⟦Unghiurile de la bază sunt egale: 2 · $base° = ${2 * base}°¦The base angles are equal: 2 · $base° = ${2 * base}°⟧", "180° − ${2 * base}° = $a°"), Geo.deg(P(-1.0, 0.0), P(0.0, 1 / tan(rad(a) / 2)), P(1.0, 0.0)), "°", g.angle("A", "B", "C", "$base°").marks())
        }
        t("exterior", ExamSkill.TRI, "⟦Unghiul exterior¦The exterior angle⟧", 0.3) {
            val a = 5 * int(7, 15); val b = 5 * int(7, minOf(15, 27 - a / 5))
            // B at the origin, C at 10 on the axis, A from the two angles.
            val c = 180 - a - b; val ab = 10 * sin(rad(c)) / sin(rad(a)); val pa = P(ab * cos(rad(b)), ab * sin(rad(b)))
            val g = Geo.triangle(pa, P(0.0, 0.0), P(10.0, 0.0)).p("D", 14.0, 0.0).path("CD").angle("B", "A", "C", "$a°").angle("A", "B", "C", "$b°")
            whole("⟦În figura alăturată, punctul D este pe prelungirea laturii BC. Dacă ∢BAC = $a° și ∢ABC = $b°, atunci măsura unghiului ACD este egală cu:¦In the figure, the point D is on the side BC extended. If ∢BAC = $a° and ∢ABC = $b°, then the measure of the angle ACD is:⟧", a + b,
                listOf(n(c, "°", "⟦Acesta este unghiul ACB, din interior.¦That is the angle ACB, inside the triangle.⟧"), n(180 - a, "°"), n(180 - b, "°")),
                listOf("∢ACB = 180° − $a° − $b° = $c°", "⟦∢ACD = 180° − $c° = ${a + b}°, adică $a° + $b°¦∢ACD = 180° − $c° = ${a + b}°, that is $a° + $b°⟧"), Geo.deg(pa, P(10.0, 0.0), P(14.0, 0.0)), "°", g.marks())
        }
        t("midline", ExamSkill.TRI, "⟦Linia mijlocie¦The midline⟧", 0.0) {
            val a = 2 * int(5, 9); val b = 2 * int(5, 8); val c = 2 * int(5, 8); val per = coin(); val s = a + b + c
            val g = Geo.sides(c.toDouble(), a.toDouble(), b.toDouble())
            val x = (c * c - b * b + a * a) / (2.0 * a); val y = sqrt(c * c - x * x)
            g.p("M", x / 2, y / 2).p("N", (x + a) / 2, y / 2).path("MN")
            val mn = Geo.dist(P(x / 2, y / 2), P((x + a) / 2, y / 2))
            if (per) whole("⟦În figura alăturată, M și N sunt mijloacele laturilor AB și AC. Dacă AB = $c cm, BC = $a cm și AC = $b cm, atunci perimetrul triunghiului AMN este egal cu:¦In the figure, M and N are the midpoints of the sides AB and AC. If AB = $c cm, BC = $a cm and AC = $b cm, then the perimeter of the triangle AMN is:⟧", s / 2,
                listOf(n(s, CM, "⟦Acesta este perimetrul triunghiului ABC.¦That is the perimeter of the triangle ABC.⟧"), n((b + c) / 2 + a, CM, "⟦MN este jumătate din BC.¦MN is half of BC.⟧"), n(s / 2 + a / 2, CM)),
                listOf("⟦MN este linie mijlocie: MN = $a : 2 = ${a / 2} cm¦MN is a midline: MN = $a : 2 = ${a / 2} cm⟧", "AM + AN + MN = ${c / 2} + ${b / 2} + ${a / 2} = ${s / 2} cm"), c / 2.0 + b / 2.0 + mn, CM, g.marks())
            else whole("⟦În figura alăturată, M și N sunt mijloacele laturilor AB și AC. Dacă BC = $a cm, atunci lungimea segmentului MN este egală cu:¦In the figure, M and N are the midpoints of the sides AB and AC. If BC = $a cm, then the length of MN is:⟧", a / 2,
                listOf(n(a, CM), n(2 * a, CM, "⟦Linia mijlocie este jumătate din latura a treia.¦The midline is half of the third side.⟧"), n(a / 2 + 2, CM)),
                listOf("⟦MN este linie mijlocie în triunghiul ABC¦MN is a midline of the triangle ABC⟧", "MN = BC : 2 = ${a / 2} cm"), mn, CM, g.size("B", "C", "$a cm").marks())
        }
        t("centroid", ExamSkill.TRI, "⟦Centrul de greutate¦The centroid⟧", 0.5) {
            val k = int(2, 9); val g = Geo.triangle(P(3.0, 6.0), P(0.0, 0.0), P(9.0, 0.0)).p("M", 4.5, 0.0).p("G", 4.0, 2.0).path("AM").path("BG").path("CG"); val toA = coin()
            val v = if (toA) 2 * k else k
            // G worked out as the mean of the corners, on the median from A.
            val r = Geo.dist(if (toA) P(3.0, 6.0) else P(4.5, 0.0), P((3.0 + 0 + 9) / 3, 6.0 / 3)) / Geo.dist(P(3.0, 6.0), P(4.5, 0.0))
            whole("⟦În figura alăturată, AM este mediană, iar G este centrul de greutate al triunghiului ABC. Dacă AM = ${3 * k} cm, atunci lungimea segmentului ${if (toA) "AG" else "GM"} este egală cu:¦In the figure, AM is a median and G is the centroid of the triangle ABC. If AM = ${3 * k} cm, then the length of ${if (toA) "AG" else "GM"} is:⟧", v,
                listOf(n(3 * k - v, CM, "⟦G este la două treimi de vârf și o treime de latură.¦G is two thirds of the way from the vertex and one third from the side.⟧"), n(3 * k, CM)) + (if (k % 2 == 0) listOf(n(3 * k / 2, CM, "⟦G nu este mijlocul medianei.¦G is not the midpoint of the median.⟧")) else emptyList()),
                listOf("⟦Centrul de greutate este la două treimi de vârf¦The centroid is two thirds of the way from the vertex⟧", if (toA) "AG = {2/3} · ${3 * k} = $v cm" else "GM = {1/3} · ${3 * k} = $v cm"), 3 * k * r, CM, g.marks())
        }
        t("equilat", ExamSkill.TRI, "⟦Triunghiul echilateral¦The equilateral triangle⟧", 0.4) {
            val l = 2 * int(1, 8); val area = coin(); val h = sqrt(l * l - l * l / 4.0)
            val g = Geo.sides(l.toDouble(), l.toDouble(), l.toDouble()).size("B", "C", "$l cm")
            if (area) num("⟦Triunghiul ABC din figura alăturată este echilateral, cu latura de $l cm. Aria triunghiului este egală cu:¦The triangle ABC in the figure is equilateral, with the side $l cm. The area of the triangle is:⟧", root(l * l / 4, 3, CM2),
                listOf(root(l * l / 2, 3, CM2, "⟦Se împarte la 4, nu la 2.¦Divide by 4, not by 2.⟧"), root(l * l, 3, CM2), n(l * l / 2, CM2), root(l / 2, 3, CM2, "⟦Aceasta este înălțimea.¦That is the height.⟧")),
                listOf("⟦Aria este {l^{2}√{3}/4}¦The area is {l^{2}√{3}/4}⟧", "{${l * l}√{3}/4} = ${root(l * l / 4, 3).text} cm²"), l * h / 2, g.marks())
            else num("⟦Triunghiul ABC din figura alăturată este echilateral, cu latura de $l cm. Înălțimea triunghiului este egală cu:¦The triangle ABC in the figure is equilateral, with the side $l cm. The height of the triangle is:⟧", root(l / 2, 3, CM),
                listOf(n(l / 2, CM), root(l, 3, CM, "⟦Se împarte la 2.¦Divide by 2.⟧"), root(l / 2, 2, CM), n(l, CM, "⟦Înălțimea este mai scurtă decât latura.¦The height is shorter than the side.⟧")),
                listOf("⟦Înălțimea este {l√{3}/2}¦The height is {l√{3}/2}⟧", "{$l√{3}/2} = ${root(l / 2, 3).text} cm"), h, g.marks())
        }
    }

    /** ABC with the right angle at A, BC level at the bottom; D the foot of the altitude. */
    private fun rightAt(ab: Double, ac: Double, foot: Boolean): Geo {
        val bc = sqrt(ab * ab + ac * ac); val x = ab * ab / bc
        return Geo.sides(ab, bc, ac).angle("B", "A", "C").apply { if (foot) p("D", x, 0.0).path("AD").angle("A", "D", "C") }
    }

    private fun rightTriangles() {
        t("pyth", ExamSkill.RIGHT, "⟦Teorema lui Pitagora¦Pythagoras' theorem⟧", -0.4) {
            val (a, b, c) = triple(); val hyp = coin(); val g = rightAt(a.toDouble(), b.toDouble(), false)
            if (hyp) whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu AB = $a cm și AC = $b cm. Lungimea segmentului BC este egală cu:¦In the figure, the triangle ABC has a right angle at A, with AB = $a cm and AC = $b cm. The length of BC is:⟧", c,
                listOf(n(a + b, CM, "⟦Se adună pătratele, nu lungimile.¦Add the squares, not the lengths.⟧"), n(c * c, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧"), n(kotlin.math.abs(a - b), CM)),
                listOf("BC^{2} = AB^{2} + AC^{2} = ${a * a} + ${b * b} = ${c * c}", "BC = √{${c * c}} = $c cm"), sqrt(a.toDouble() * a + b * b), CM, g.marks())
            else whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu BC = $c cm și AB = $a cm. Lungimea segmentului AC este egală cu:¦In the figure, the triangle ABC has a right angle at A, with BC = $c cm and AB = $a cm. The length of AC is:⟧", b,
                listOf(n(c - a, CM, "⟦Se scad pătratele, nu lungimile.¦Subtract the squares, not the lengths.⟧"), n(c + a, CM), n(b * b, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧")),
                listOf("AC^{2} = BC^{2} − AB^{2} = ${c * c} − ${a * a} = ${b * b}", "AC = √{${b * b}} = $b cm"), sqrt(c.toDouble() * c - a * a), CM, g.marks())
        }
        t("medhyp", ExamSkill.RIGHT, "⟦Mediana corespunzătoare ipotenuzei¦The median to the hypotenuse⟧", 0.3) {
            val (a, b, c) = triple().let { Triple(it.first * 2, it.second * 2, it.third * 2) }
            val g = rightAt(a.toDouble(), b.toDouble(), false).p("M", c / 2.0, 0.0).path("AM")
            whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu AB = $a cm și AC = $b cm. Dacă M este mijlocul ipotenuzei BC, atunci lungimea segmentului AM este egală cu:¦In the figure, the triangle ABC has a right angle at A, with AB = $a cm and AC = $b cm. If M is the midpoint of the hypotenuse BC, then the length of AM is:⟧", c / 2,
                listOf(n(c, CM, "⟦Aceasta este ipotenuza; mediana este jumătate.¦That is the hypotenuse. The median is half of it.⟧"), n((a + b) / 2, CM), n(a / 2, CM)),
                listOf("BC = √{${a * a} + ${b * b}} = $c cm", "⟦Mediana ipotenuzei este jumătate din ea: AM = ${c / 2} cm¦The median to the hypotenuse is half of it: AM = ${c / 2} cm⟧"), Geo.dist(P(a.toDouble(), 0.0), P(0.0, b.toDouble())).let { _ -> Geo.dist(P(0.0, 0.0), P(a / 2.0, b / 2.0)) }, CM, g.marks())
        }
        t("altit", ExamSkill.RIGHT, "⟦Teorema înălțimii¦The altitude theorem⟧", 0.4) {
            val u = int(1, 4); val v = pick((2..5).filter { it != u }); val k = int(1, 3); val bd = k * u * u; val dc = k * v * v; val h = k * u * v; val bc = (bd + dc).toDouble()
            whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, iar AD este înălțime. Dacă BD = $bd cm și DC = $dc cm, atunci lungimea segmentului AD este egală cu:¦In the figure, the triangle ABC has a right angle at A and AD is an altitude. If BD = $bd cm and DC = $dc cm, then the length of AD is:⟧", h,
                listOf(n(h * h, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧"), q(bd + dc, 2).let { io(it, CM, "⟦Se înmulțesc, nu se face media lor.¦Multiply them, do not take their mean.⟧") }, n(kotlin.math.abs(dc - bd), CM)),
                listOf("AD^{2} = BD · DC = $bd · $dc = ${h * h}", "AD = √{${h * h}} = $h cm"),
                // Twice the area by the legs, over the hypotenuse.
                sqrt(bd * bc) * sqrt(dc * bc) / bc, CM, rightAt(sqrt(bd * bc), sqrt(dc * bc), true).marks())
        }
        t("cathet", ExamSkill.RIGHT, "⟦Teorema catetei¦The leg theorem⟧", 0.6) {
            val u = int(1, 4); val v = pick((2..6).filter { it > u }); val k = int(1, 3); val bd = k * u * u; val bc = k * v * v; val ab = k * u * v
            whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, iar AD este înălțime. Dacă BD = $bd cm și BC = $bc cm, atunci lungimea segmentului AB este egală cu:¦In the figure, the triangle ABC has a right angle at A and AD is an altitude. If BD = $bd cm and BC = $bc cm, then the length of AB is:⟧", ab,
                listOf(n(ab * ab, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧"), n(bc - bd, CM, "⟦Aceasta este lungimea lui DC.¦That is the length of DC.⟧"), q(bd + bc, 2).let { io(it, CM, "") }),
                listOf("AB^{2} = BD · BC = $bd · $bc = ${ab * ab}", "AB = √{${ab * ab}} = $ab cm"),
                // AD² = BD·DC, then Pythagoras in ABD.
                sqrt(bd.toDouble() * bd + bd.toDouble() * (bc - bd)), CM, rightAt(ab.toDouble(), sqrt((bc * bc - ab * ab).toDouble()), true).marks())
        }
        t("deg30", ExamSkill.RIGHT, "⟦Unghiul de 30°¦The 30° angle⟧", 0.2) {
            val k = int(3, 12); val opp = coin(); val g = rightAt(k * sqrt(3.0), k.toDouble(), false).angle("A", "B", "C", "30°")
            if (opp) whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu ∢ABC = 30° și BC = ${2 * k} cm. Lungimea segmentului AC este egală cu:¦In the figure, the triangle ABC has a right angle at A, with ∢ABC = 30° and BC = ${2 * k} cm. The length of AC is:⟧", k,
                listOf(root(k, 3, CM, "⟦Aceasta este cealaltă catetă, AB.¦That is the other leg, AB.⟧"), n(2 * k, CM), root(k, 2, CM)),
                listOf("⟦AC se opune unghiului de 30°¦AC is opposite the 30° angle⟧", "⟦Cateta opusă este jumătate din ipotenuză: $k cm¦The opposite leg is half of the hypotenuse: $k cm⟧"), 2 * k * sin(PI / 6), CM, g.marks())
            else whole("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu ∢ABC = 30° și AC = $k cm. Lungimea segmentului BC este egală cu:¦In the figure, the triangle ABC has a right angle at A, with ∢ABC = 30° and AC = $k cm. The length of BC is:⟧", 2 * k,
                listOf(root(k, 3, CM, "⟦Aceasta este cateta AB.¦That is the leg AB.⟧"), n(k + 30, CM), n(3 * k, CM)),
                listOf("⟦AC se opune unghiului de 30°, deci este jumătate din BC¦AC is opposite the 30° angle, so it is half of BC⟧", "BC = 2 · $k = ${2 * k} cm"), k / sin(PI / 6), CM, g.marks())
        }
    }
    /** [o] with a unit. */
    private fun io(o: Opt, unit: String, why: String) = Opt(o.text + unit, o.value, why)

    private fun trig() {
        t("sinfr", ExamSkill.TRIG, "⟦Sinus, cosinus, tangentă¦Sine, cosine, tangent⟧", 0.0) {
            val (a, b, c) = triple(2); val f = int(0, 2); val name = listOf("sin", "cos", "tg")[f]
            val o = when (f) { 0 -> b to c; 1 -> a to c; else -> b to a }
            val others = listOf(b to c, a to c, b to a, a to b, c to b).filter { it != o }
            val say = listOf("⟦cateta opusă pe ipotenuză¦the opposite leg over the hypotenuse⟧", "⟦cateta alăturată pe ipotenuză¦the adjacent leg over the hypotenuse⟧", "⟦cateta opusă pe cateta alăturată¦the opposite leg over the adjacent leg⟧")[f]
            num("⟦În figura alăturată, triunghiul ABC este dreptunghic în A, cu AB = $a cm, AC = $b cm și BC = $c cm. Valoarea lui $name B este egală cu:¦In the figure, the triangle ABC has a right angle at A, with AB = $a cm, AC = $b cm and BC = $c cm. The value of $name B is:⟧", q(o.first, o.second),
                others.map { q(it.first, it.second, "⟦Definiția: $name este $say.¦The definition: $name is $say.⟧") },
                listOf("⟦$name B este $say¦$name B is $say⟧", "$name B = {${o.first}/${o.second}}" + q(o.first, o.second).text.let { if (it == "{${o.first}/${o.second}}") "" else " = $it" }),
                Geo.deg(P(0.0, 0.0), P(a.toDouble(), 0.0), P(0.0, b.toDouble())).let { Math.toRadians(it) }.let { when (f) { 0 -> sin(it); 1 -> cos(it); else -> tan(it) } },
                rightAt(a.toDouble(), b.toDouble(), false).marks())
        }
        t("trigval", ExamSkill.TRIG, "⟦Valori pentru 30°, 45° și 60°¦Values for 30°, 45° and 60°⟧", 0.4) {
            class V(val ask: String, val a: Opt, val steps: List<String>, val v: Double)
            val s3 = sin(rad(60)); val s2 = sin(rad(45))
            val x = pick(
                V("sin 30° + cos 60°", n(1), listOf("⟦sin 30° = {1/2} și cos 60° = {1/2}¦sin 30° = {1/2} and cos 60° = {1/2}⟧", "{1/2} + {1/2} = 1"), sin(rad(30)) + cos(rad(60))),
                V("sin 60° · cos 30°", q(3, 4), listOf("sin 60° = cos 30° = {√{3}/2}", "{√{3}/2} · {√{3}/2} = {3/4}"), s3 * cos(rad(30))),
                V("tg 45° − sin 30°", q(1, 2), listOf("⟦tg 45° = 1 și sin 30° = {1/2}¦tg 45° = 1 and sin 30° = {1/2}⟧", "1 − {1/2} = {1/2}"), tan(rad(45)) - sin(rad(30))),
                V("2 · cos 45°", root(1, 2), listOf("cos 45° = {√{2}/2}", "2 · {√{2}/2} = √{2}"), 2 * s2),
                V("sin 60° + cos 30°", root(1, 3), listOf("sin 60° = cos 30° = {√{3}/2}", "{√{3}/2} + {√{3}/2} = √{3}"), s3 + cos(rad(30))),
                V("tg 60° · tg 30°", n(1), listOf("⟦tg 60° = √{3} și tg 30° = {√{3}/3}¦tg 60° = √{3} and tg 30° = {√{3}/3}⟧", "√{3} · {√{3}/3} = 1"), tan(rad(60)) * tan(rad(30))),
                V("4 · sin 30° · cos 60°", n(1), listOf("sin 30° = cos 60° = {1/2}", "4 · {1/2} · {1/2} = 1"), 4 * sin(rad(30)) * cos(rad(60))),
            )
            val wrong = listOf(q(1, 4), root(1, 3), q(3, 2), n(2), rootOver(1, 2, 2), q(1, 2), n(1), root(1, 2)).drop(int(0, 3))
            num("⟦Valoarea expresiei ${x.ask} este egală cu:¦The value of ${x.ask} is:⟧", x.a, wrong, x.steps, x.v)
        }
        t("sinarea", ExamSkill.TRIG, "⟦Aria cu sinus¦Area with the sine⟧", 0.7) {
            val a = 2 * int(2, 8); val b = 2 * int(2, 8); val u = pick(30, 45, 60)
            val ans = when (u) { 30 -> n(a * b / 4, CM2); 45 -> root(a * b / 4, 2, CM2); else -> root(a * b / 4, 3, CM2) }
            val g = Geo.triangle(P(0.0, 0.0), P(b.toDouble(), 0.0), at(u, a.toDouble())).angle("B", "A", "C", "$u°").size("A", "B", "$b cm")
            num("⟦În figura alăturată, triunghiul ABC are AB = $b cm, AC = $a cm și ∢BAC = $u°. Aria triunghiului este egală cu:¦In the figure, the triangle ABC has AB = $b cm, AC = $a cm and ∢BAC = $u°. The area of the triangle is:⟧", ans,
                listOf(n(a * b / 2, CM2, "⟦Se înmulțește și cu sin $u°.¦Multiply by sin $u° too.⟧"), Opt(ans.text.let { _ -> when (u) { 30 -> n(a * b / 2, CM2); 45 -> root(a * b / 2, 2, CM2); else -> root(a * b / 2, 3, CM2) }.text }, ans.value * 2, "⟦Se împarte la 2.¦Divide by 2.⟧"),
                    n(a * b, CM2), root(a * b / 4, 5, CM2), n(a * b / 4, CM2, "⟦sin $u° nu este {1/2}.¦sin $u° is not {1/2}.⟧")),
                listOf("⟦Aria este {AB · AC · sin A/2}¦The area is {AB · AC · sin A/2}⟧", "⟦sin $u° = ${when (u) { 30 -> "{1/2}"; 45 -> "{√{2}/2}"; else -> "{√{3}/2}" }}, deci aria este ${ans.text}¦sin $u° = ${when (u) { 30 -> "{1/2}"; 45 -> "{√{2}/2}"; else -> "{√{3}/2}" }}, so the area is ${ans.text}⟧"), Geo.area(P(0.0, 0.0), P(b.toDouble(), 0.0), at(u, a.toDouble())), g.marks())
        }
    }

    private fun similar() {
        fun cut(r: Double) = Geo.triangle(P(3.0, 7.0), P(0.0, 0.0), P(9.0, 0.0)).p("D", 3 - 3 * r, 7 - 7 * r).p("E", 3 + 6 * r, 7 - 7 * r).path("DE")
        t("thales", ExamSkill.SIM, "⟦Teorema lui Thales¦Thales' theorem⟧", 0.1) {
            val p = int(2, 6); val s = pick((1..6).filter { it != p && gcd(it, p) == 1 }); val k = int(1, 3); val m = int(1, 4); val ad = p * k; val db = s * k; val ae = p * m; val ec = s * m
            whole("⟦În figura alăturată, DE este paralelă cu BC. Dacă AD = $ad cm, DB = $db cm și AE = $ae cm, atunci lungimea segmentului EC este egală cu:¦In the figure, DE is parallel to BC. If AD = $ad cm, DB = $db cm and AE = $ae cm, then the length of EC is:⟧", ec,
                listOf(n(ae, CM), q(ad * ae, db).let { io(it, CM, "⟦Verifică ordinea în proporție: {AD/DB} = {AE/EC}.¦Check the order in the proportion: {AD/DB} = {AE/EC}.⟧") }, n(kotlin.math.abs(db - ad) + ae, CM), n(ae + ec, CM, "⟦Aceasta este lungimea lui AC.¦That is the length of AC.⟧")),
                listOf("⟦{AD/DB} = {AE/EC}, adică ${fr(ad, db)} = {$ae/EC}¦{AD/DB} = {AE/EC}, that is ${fr(ad, db)} = {$ae/EC}⟧", "EC = $db · $ae : $ad = $ec cm"), ae.toDouble() * (ad + db) / ad - ae, CM, cut(p / (p + s).toDouble()).marks())
        }
        t("simside", ExamSkill.SIM, "⟦Triunghiuri asemenea¦Similar triangles⟧", 0.4) {
            val p = int(1, 4); val s = int(1, 4); val k = int(1, 3); val m = int(1, 4); val ad = p * k; val db = s * k; val bc = (p + s) * m
            whole("⟦În figura alăturată, DE este paralelă cu BC. Dacă AD = $ad cm, DB = $db cm și BC = $bc cm, atunci lungimea segmentului DE este egală cu:¦In the figure, DE is parallel to BC. If AD = $ad cm, DB = $db cm and BC = $bc cm, then the length of DE is:⟧", p * m,
                listOf(q(ad * bc, db).let { io(it, CM, "⟦Raportul este {AD/AB}, nu {AD/DB}.¦The ratio is {AD/AB}, not {AD/DB}.⟧") }, n(s * m, CM), n(bc, CM), n(bc + ad, CM)),
                listOf("⟦Triunghiurile ADE și ABC sunt asemenea: {AD/AB} = {DE/BC}¦The triangles ADE and ABC are similar: {AD/AB} = {DE/BC}⟧", "⟦{$ad/${ad + db}} = {DE/$bc}, deci DE = ${p * m} cm¦{$ad/${ad + db}} = {DE/$bc}, so DE = ${p * m} cm⟧"), bc.toDouble() * ad / (ad + db), CM, cut(p / (p + s).toDouble()).marks())
        }
        t("simarea", ExamSkill.SIM, "⟦Raportul ariilor¦The ratio of areas⟧", 0.9) {
            val a = int(1, 3); val b = a + int(1, 3); val k = int(1, 6); val s = a * a * k
            whole("⟦Două triunghiuri asemenea au raportul de asemănare {$a/$b}. Dacă aria triunghiului mic este egală cu $s cm², atunci aria triunghiului mare este egală cu:¦Two similar triangles have the ratio of similarity {$a/$b}. If the area of the small triangle is $s cm², then the area of the large triangle is:⟧".replace("{1/1}", "1"), b * b * k,
                listOf(io(q(s * b, a), CM2, "⟦Raportul ariilor este pătratul raportului de asemănare.¦The ratio of the areas is the square of the ratio of similarity.⟧"), n(s * b * b, CM2), n(s + b, CM2)),
                listOf("⟦Raportul ariilor este ({$a/$b})^{2} = {${a * a}/${b * b}}¦The ratio of the areas is ({$a/$b})^{2} = {${a * a}/${b * b}}⟧", "⟦Aria mare este $s · ${fr(b * b, a * a)} = ${b * b * k} cm²¦The large area is $s · ${fr(b * b, a * a)} = ${b * b * k} cm²⟧"), s / (a.toDouble() / b).let { it * it }, CM2)
        }
    }

    private fun quads() {
        t("parea", ExamSkill.QUAD, "⟦Aria paralelogramului¦The area of a parallelogram⟧", 0.3) {
            val a = 2 * int(3, 10); val b = 2 * int(2, 8); val u = pick(30, 45, 60)
            fun v(c: Int) = when (u) { 30 -> n(c, CM2); 45 -> root(c, 2, CM2); else -> root(c, 3, CM2) }
            val e = at(u, b.toDouble()); val g = Geo().p("A", 0.0, 0.0).p("B", a.toDouble(), 0.0).p("C", a + e.x, e.y).p("D", e.x, e.y).path("ABCDA").angle("B", "A", "D", "$u°")
            num("⟦În figura alăturată este reprezentat paralelogramul ABCD, cu AB = $a cm, AD = $b cm și ∢BAD = $u°. Aria paralelogramului este egală cu:¦The figure shows the parallelogram ABCD, with AB = $a cm, AD = $b cm and ∢BAD = $u°. The area of the parallelogram is:⟧", v(a * b / 2),
                listOf(n(a * b, CM2, "⟦Se înmulțește cu înălțimea, nu cu latura.¦Multiply by the height, not by the side.⟧"), v(a * b / 4).let { Opt(it.text, it.value, "⟦Aceasta este aria unui triunghi, jumătate din paralelogram.¦That is the area of one triangle, half of the parallelogram.⟧") }, v(a * b).let { Opt(it.text, it.value, "⟦sin $u° are numitorul 2.¦sin $u° has the denominator 2.⟧") }, n(2 * (a + b), CM2), n(a * b / 2, CM2), root(a * b / 2, 2, CM2), root(a * b / 2, 3, CM2)),
                listOf("⟦Aria este AB · AD · sin $u°¦The area is AB · AD · sin $u°⟧", "$a · $b · ${when (u) { 30 -> "{1/2}"; 45 -> "{√{2}/2}"; else -> "{√{3}/2}" }} = ${v(a * b / 2).text}"),
                Geo.area(P(0.0, 0.0), P(a.toDouble(), 0.0), P(a + e.x, e.y), e), g.marks())
        }
        t("rhomb", ExamSkill.QUAD, "⟦Rombul: aria și latura¦The rhombus: area and side⟧", 0.2) {
            val (x, y, l) = triple(3); val d1 = 2 * x; val d2 = 2 * y; val area = coin()
            val g = Geo().p("A", -x, 0).p("B", 0, -y).p("C", x, 0).p("D", 0, y).path("ABCDA").path("AC").path("BD").angle("A", "O", "D").also { it.p("O", 0, 0) }
            val c = arrayOf(P(-x.toDouble(), 0.0), P(0.0, -y.toDouble()), P(x.toDouble(), 0.0), P(0.0, y.toDouble()))
            if (area) whole("⟦În figura alăturată este reprezentat rombul ABCD, cu AC = $d1 cm și BD = $d2 cm. Aria rombului este egală cu:¦The figure shows the rhombus ABCD, with AC = $d1 cm and BD = $d2 cm. The area of the rhombus is:⟧", d1 * d2 / 2,
                listOf(n(d1 * d2, CM2, "⟦Produsul diagonalelor se împarte la 2.¦The product of the diagonals is divided by 2.⟧"), n(x * y, CM2), n(4 * l, CM2), n(d1 + d2, CM2)),
                listOf("⟦Aria rombului este {AC · BD/2}¦The area of the rhombus is {AC · BD/2}⟧", "{$d1 · $d2/2} = ${d1 * d2 / 2} cm²"), Geo.area(*c), CM2, g.marks())
            else whole("⟦În figura alăturată este reprezentat rombul ABCD, cu AC = $d1 cm și BD = $d2 cm. Perimetrul rombului este egal cu:¦The figure shows the rhombus ABCD, with AC = $d1 cm and BD = $d2 cm. The perimeter of the rhombus is:⟧", 4 * l,
                listOf(n(l, CM, "⟦Aceasta este latura.¦That is the side.⟧"), n(2 * (d1 + d2), CM, "⟦Diagonalele nu sunt laturi.¦The diagonals are not sides.⟧"), n(d1 + d2, CM)),
                listOf("⟦Diagonalele se înjumătățesc și sunt perpendiculare: latura este √{$x^{2} + $y^{2}} = $l cm¦The diagonals halve each other and are perpendicular: the side is √{$x^{2} + $y^{2}} = $l cm⟧", "⟦Perimetrul este 4 · $l = ${4 * l} cm¦The perimeter is 4 · $l = ${4 * l} cm⟧"), 4 * Geo.dist(c[0], c[1]), CM, g.marks())
        }
        t("trapmid", ExamSkill.QUAD, "⟦Trapezul: linia mijlocie și aria¦The trapezium: midline and area⟧", 0.2) {
            val b = int(3, 9); val a = b + 2 * int(1, 5); val h = 2 * int(2, 6); val area = coin(); val m = (a + b) / 2
            val s = (a - b) / 3.0; val g = Geo().p("A", 0.0, 0.0).p("B", a.toDouble(), 0.0).p("C", s + b, h * 0.7).p("D", s, h * 0.7).path("ABCDA").size("A", "B", "$a cm").size("C", "D", "$b cm")
            if (area) whole("⟦În figura alăturată este reprezentat trapezul ABCD, cu AB ∥ CD, AB = $a cm și CD = $b cm. Dacă înălțimea trapezului este de $h cm, atunci aria lui este egală cu:¦The figure shows the trapezium ABCD, with AB ∥ CD, AB = $a cm and CD = $b cm. If the height of the trapezium is $h cm, then its area is:⟧", m * h,
                listOf(n((a + b) * h, CM2, "⟦Suma bazelor ori înălțimea se împarte la 2.¦The sum of the bases times the height is divided by 2.⟧"), n(a * h, CM2), n(b * h, CM2)),
                listOf("⟦Aria este {(AB + CD) · h/2}¦The area is {(AB + CD) · h/2}⟧", "{${a + b} · $h/2} = ${m * h} cm²"), Geo.area(P(0.0, 0.0), P(a.toDouble(), 0.0), P(s + b, h.toDouble()), P(s, h.toDouble())), CM2, g.marks())
            else whole("⟦În figura alăturată este reprezentat trapezul ABCD, cu AB ∥ CD, AB = $a cm și CD = $b cm. Lungimea liniei mijlocii a trapezului este egală cu:¦The figure shows the trapezium ABCD, with AB ∥ CD, AB = $a cm and CD = $b cm. The length of the midline of the trapezium is:⟧", m,
                listOf(n(a + b, CM, "⟦Suma bazelor se împarte la 2.¦The sum of the bases is divided by 2.⟧"), n((a - b) / 2, CM, "⟦Aceasta unește mijloacele diagonalelor.¦That one joins the midpoints of the diagonals.⟧"), n(a - b, CM)),
                listOf("⟦Linia mijlocie este {AB + CD/2}¦The midline is {AB + CD/2}⟧", "{$a + $b/2} = $m cm"), Geo.dist(P(s / 2, h / 2.0), P((a + s + b) / 2, h / 2.0)), CM, g.marks())
        }
        t("sqdiag", ExamSkill.QUAD, "⟦Diagonala pătratului¦The diagonal of a square⟧", 0.3) {
            val l = int(2, 12); val back = coin(); val g = Geo().p("A", 0, 0).p("B", l, 0).p("C", l, l).p("D", 0, l).path("ABCDA").path("AC")
            if (back) whole("⟦În figura alăturată este reprezentat pătratul ABCD, cu AC = ${root(l, 2).text} cm. Aria pătratului este egală cu:¦The figure shows the square ABCD, with AC = ${root(l, 2).text} cm. The area of the square is:⟧", l * l,
                listOf(n(2 * l * l, CM2, "⟦Acesta este pătratul diagonalei.¦That is the square of the diagonal.⟧"), n(4 * l, CM2, "⟦Acesta este perimetrul.¦That is the perimeter.⟧"), n(l, CM2)),
                listOf("⟦Diagonala pătratului este l√{2}, deci l = $l cm¦The diagonal of a square is l√{2}, so l = $l cm⟧", "⟦Aria este $l^{2} = ${l * l} cm²¦The area is $l^{2} = ${l * l} cm²⟧"), (l * sqrt(2.0)).let { it * it / 2 }, CM2, g.marks())
            else num("⟦În figura alăturată este reprezentat pătratul ABCD, cu perimetrul de ${4 * l} cm. Lungimea diagonalei AC este egală cu:¦The figure shows the square ABCD, with the perimeter ${4 * l} cm. The length of the diagonal AC is:⟧", root(l, 2, CM),
                listOf(n(2 * l, CM, "⟦Diagonala este mai scurtă decât două laturi.¦The diagonal is shorter than two sides.⟧"), root(4 * l, 2, CM, "⟦Întâi se află latura: ${4 * l} : 4.¦First find the side: ${4 * l} : 4.⟧"), root(l, 3, CM), n(l, CM)),
                listOf("⟦Latura este ${4 * l} : 4 = $l cm¦The side is ${4 * l} : 4 = $l cm⟧", "⟦Diagonala este l√{2} = ${root(l, 2).text} cm¦The diagonal is l√{2} = ${root(l, 2).text} cm⟧"), Geo.dist(P(0.0, 0.0), P(l.toDouble(), l.toDouble())), g.marks())
        }
        t("rectdiag", ExamSkill.QUAD, "⟦Diagonala dreptunghiului¦The diagonal of a rectangle⟧", 0.3) {
            val (a, b, c) = triple(); val g = Geo().p("A", 0, 0).p("B", a, 0).p("C", a, b).p("D", 0, b).path("ABCDA").path("AC")
            whole("⟦În figura alăturată este reprezentat dreptunghiul ABCD, cu AB = $a cm și AC = $c cm. Perimetrul dreptunghiului este egal cu:¦The figure shows the rectangle ABCD, with AB = $a cm and AC = $c cm. The perimeter of the rectangle is:⟧", 2 * (a + b),
                listOf(n(a + b, CM, "⟦Acesta este semiperimetrul.¦That is half of the perimeter.⟧"), n(2 * (a + c), CM, "⟦AC este diagonală, nu latură.¦AC is a diagonal, not a side.⟧"), n(a * b, CM, "⟦Aceasta este aria.¦That is the area.⟧"), n(a + b + c, CM, "⟦Acesta este perimetrul triunghiului ABC.¦That is the perimeter of the triangle ABC.⟧")),
                listOf("BC = √{$c^{2} − $a^{2}} = $b cm", "⟦Perimetrul este 2 · ($a + $b) = ${2 * (a + b)} cm¦The perimeter is 2 · ($a + $b) = ${2 * (a + b)} cm⟧"), 2 * (a + sqrt(c.toDouble() * c - a * a)), CM, g.marks())
        }
        t("paang", ExamSkill.QUAD, "⟦Unghiurile paralelogramului¦The angles of a parallelogram⟧", 0.0) {
            val k = int(2, 5); val multi = coin(); val a = if (multi) 180 / (k + 1) else 0
            val x = if (multi) a else 5 * int(8, 16); val e = at(x, 3.0)
            val g = Geo().p("A", 0.0, 0.0).p("B", 5.0, 0.0).p("C", 5 + e.x, e.y).p("D", e.x, e.y).path("ABCDA")
            if (multi) whole("⟦În paralelogramul ABCD, măsura unghiului ABC este de $k ori mai mare decât măsura unghiului BAD. Măsura unghiului BAD este egală cu:¦In the parallelogram ABCD, the angle ABC is $k times as large as the angle BAD. The measure of the angle BAD is:⟧", a,
                listOf(n(180 - a, "°", "⟦Acesta este unghiul ABC.¦That is the angle ABC.⟧"), n(180 / k, "°", "⟦Suma are $k + 1 părți.¦The sum has $k + 1 parts.⟧"), n(90, "°")),
                listOf("⟦Două unghiuri alăturate au suma de 180°¦Two neighbouring angles add up to 180°⟧", "∢BAD = 180° : ${k + 1} = $a°"), (1..179).first { it + k * it == 180 }.toDouble(), "°", g.marks())
            else whole("⟦În paralelogramul ABCD, măsura unghiului BAD este de $x°. Măsura unghiului ABC este egală cu:¦In the parallelogram ABCD, the angle BAD measures $x°. The measure of the angle ABC is:⟧", 180 - x,
                listOf(n(x, "°", "⟦Egale sunt unghiurile opuse, BAD și BCD.¦The equal angles are the opposite ones, BAD and BCD.⟧"), n(360 - 2 * x, "°"), n(90, "°")),
                listOf("⟦Două unghiuri alăturate ale paralelogramului au suma de 180°¦Two neighbouring angles of a parallelogram add up to 180°⟧", "180° − $x° = ${180 - x}°"), Geo.deg(P(0.0, 0.0), P(5.0, 0.0), P(5 + e.x, e.y)), "°", g.angle("B", "A", "D", "$x°").marks())
        }
    }

    private fun circles() {
        t("circarea", ExamSkill.CIRC, "⟦Lungimea cercului și aria discului¦Circumference and area of a circle⟧", -0.1) {
            val r = int(2, 12); val g = Geo().p("O", 0, 0).p("A", r, 0).path("OA").circle("O", r.toDouble()).marks()
            if (coin()) num("⟦Un cerc are lungimea egală cu ${2 * r}π cm. Aria discului corespunzător este egală cu:¦A circle has the circumference ${2 * r}π cm. The area of the circle is:⟧", pi(r * r, CM2),
                listOf(pi(4 * r * r, CM2, "⟦Raza este ${2 * r} : 2 = $r cm.¦The radius is ${2 * r} : 2 = $r cm.⟧"), pi(2 * r, CM2), pi(r, CM2)).plus(pi(r * r + r, CM2)),
                listOf("⟦2πr = ${2 * r}π, deci r = $r cm¦2πr = ${2 * r}π, so r = $r cm⟧", "⟦Aria este πr^{2} = ${r * r}π cm²¦The area is πr^{2} = ${r * r}π cm²⟧"), PI * (2 * r * PI / (2 * PI)).let { it * it }, g)
            else num("⟦Un disc are aria egală cu ${r * r}π cm². Lungimea cercului corespunzător este egală cu:¦A circle has the area ${r * r}π cm². The circumference of the circle is:⟧", pi(2 * r, CM),
                listOf(pi(r, CM, "⟦Lungimea este 2πr.¦The circumference is 2πr.⟧"), pi(r * r, CM), pi(4 * r, CM), pi(r + 2, CM), pi(2 * r + 1, CM)),
                listOf("⟦πr^{2} = ${r * r}π, deci r = $r cm¦πr^{2} = ${r * r}π, so r = $r cm⟧", "⟦Lungimea este 2πr = ${2 * r}π cm¦The circumference is 2πr = ${2 * r}π cm⟧"), 2 * sqrt(PI * r * r * PI), g)
        }
        t("inscr", ExamSkill.CIRC, "⟦Unghiul înscris în cerc¦The inscribed angle⟧", 0.1) {
            val a = 2 * int(20, 80); val inner = coin()
            val b = at(270 - a / 2, 5.0); val c = at(270 + a / 2, 5.0); val v = at(80, 5.0)
            val g = Geo().p("O", 0, 0).p("A", v.x, v.y).p("B", b.x, b.y).p("C", c.x, c.y).circle("O", 5.0).path("BAC").path("BOC")
            if (inner) whole("⟦În figura alăturată, punctele A, B și C sunt pe cercul cu centrul în O. Dacă măsura unghiului BOC este de $a°, atunci măsura unghiului BAC este egală cu:¦In the figure, the points A, B and C are on the circle with the centre O. If the angle BOC measures $a°, then the measure of the angle BAC is:⟧", a / 2,
                listOf(n(a, "°", "⟦Unghiul înscris este jumătate din unghiul la centru.¦The inscribed angle is half of the central angle.⟧"), n(2 * a, "°"), n(180 - a, "°")),
                listOf("⟦BOC este unghi la centru, BAC este unghi înscris, pe același arc¦BOC is a central angle and BAC an inscribed angle, on the same arc⟧", "∢BAC = $a° : 2 = ${a / 2}°"), Geo.deg(b, v, c), "°", g.angle("B", "O", "C", "$a°").marks())
            else whole("⟦În figura alăturată, punctele A, B și C sunt pe cercul cu centrul în O. Dacă măsura unghiului BAC este de ${a / 2}°, atunci măsura unghiului BOC este egală cu:¦In the figure, the points A, B and C are on the circle with the centre O. If the angle BAC measures ${a / 2}°, then the measure of the angle BOC is:⟧", a,
                listOf(n(a / 2, "°", "⟦Unghiul la centru este dublul unghiului înscris.¦The central angle is twice the inscribed angle.⟧"), n(180 - a / 2, "°"), n(90 + a / 2, "°")),
                listOf("⟦BOC este unghi la centru, BAC este unghi înscris, pe același arc¦BOC is a central angle and BAC an inscribed angle, on the same arc⟧", "∢BOC = 2 · ${a / 2}° = $a°"), Geo.deg(b, P(0.0, 0.0), c), "°", g.marks())
        }
        t("arcs", ExamSkill.CIRC, "⟦Arce și unghiuri¦Arcs and angles⟧", 0.5) {
            val (x, y, z) = pick(Triple(1, 1, 1), Triple(1, 2, 3), Triple(2, 3, 4), Triple(1, 1, 2), Triple(3, 4, 5), Triple(2, 3, 5), Triple(2, 2, 5), Triple(1, 3, 5), Triple(1, 4, 4)); val u = 360 / (x + y + z)
            val a = at(100, 5.0); val b = at(100 + x * u, 5.0); val c = at(100 + (x + y) * u, 5.0)
            val g = Geo().p("O", 0, 0).p("A", a.x, a.y).p("B", b.x, b.y).p("C", c.x, c.y).circle("O", 5.0).path("ABCA")
            val eq = x == y && y == z
            whole((if (eq) "⟦În figura alăturată, punctele A, B și C sunt pe cercul cu centrul în O, astfel încât arcele mici AB, BC și AC au măsuri egale.¦In the figure, the points A, B and C are on the circle with the centre O, so that the minor arcs AB, BC and AC have equal measures.⟧" else "⟦În figura alăturată, punctele A, B și C împart cercul în arcele AB, BC și CA, cu măsurile direct proporționale cu $x, $y și $z.¦In the figure, the points A, B and C divide the circle into the arcs AB, BC and CA, with measures in the ratio $x to $y to $z.⟧") + "⟦ Măsura unghiului ABC este egală cu:¦ The measure of the angle ABC is:⟧", z * u / 2,
                listOf(n(z * u, "°", "⟦Unghiul înscris este jumătate din arcul cuprins între laturi.¦The inscribed angle is half of the arc between its sides.⟧"), n(x * u / 2, "°", "⟦Unghiul ABC cuprinde arcul CA.¦The arc between the sides of the angle ABC is CA.⟧"), n(y * u / 2, "°"), n(90, "°"), n(u, "°")),
                listOf(if (eq) "⟦Fiecare arc are 360° : 3 = 120°¦Each arc measures 360° : 3 = 120°⟧" else "⟦360° : ${x + y + z} = $u°, deci arcul CA are $z · $u° = ${z * u}°¦360° : ${x + y + z} = $u°, so the arc CA measures $z · $u° = ${z * u}°⟧", "⟦∢ABC este înscris: ${z * u}° : 2 = ${z * u / 2}°¦∢ABC is inscribed: ${z * u}° : 2 = ${z * u / 2}°⟧"), Geo.deg(a, b, c), "°", g.marks())
        }
        t("chord", ExamSkill.CIRC, "⟦Distanța de la centru la o coardă¦The distance from the centre to a chord⟧", 0.6) {
            val (x, y, r) = triple(3)
            val g = Geo().p("O", 0, 0).p("A", -x, -y).p("B", x, -y).p("M", 0, -y).circle("O", r.toDouble()).path("AB").path("AO").path("OM").angle("O", "M", "B")
            whole("⟦În figura alăturată, AB este o coardă a cercului cu centrul în O. Dacă raza este de $r cm și AB = ${2 * x} cm, atunci distanța de la O la AB este egală cu:¦In the figure, AB is a chord of the circle with the centre O. If the radius is $r cm and AB = ${2 * x} cm, then the distance from O to AB is:⟧", y,
                listOf(n(r - x, CM, "⟦Se scad pătratele, nu lungimile.¦Subtract the squares, not the lengths.⟧"), n(r, CM), n(x, CM, "⟦Aceasta este jumătate din coardă.¦That is half of the chord.⟧"), n(2 * y, CM)),
                listOf("⟦Perpendiculara din O cade în mijlocul coardei: AM = $x cm¦The perpendicular from O meets the chord at its midpoint: AM = $x cm⟧", "OM = √{$r^{2} − $x^{2}} = $y cm"), sqrt(r.toDouble() * r - x * x), CM, g.marks())
        }
        t("semic", ExamSkill.CIRC, "⟦Unghiul înscris în semicerc¦The angle in a semicircle⟧", 0.2) {
            val a = 5 * int(4, 14).let { if (it == 9) 10 else it }; val c = at(2 * a, 5.0)
            val g = Geo().p("O", 0, 0).p("A", -5, 0).p("B", 5, 0).p("C", c.x, c.y).circle("O", 5.0).path("ABCA").angle("B", "A", "C", "$a°")
            whole("⟦În figura alăturată, AB este diametru, iar punctul C este pe cerc. Dacă măsura unghiului BAC este de $a°, atunci măsura unghiului ABC este egală cu:¦In the figure, AB is a diameter and the point C is on the circle. If the angle BAC measures $a°, then the measure of the angle ABC is:⟧", 90 - a,
                listOf(n(180 - a, "°", "⟦Unghiul ACB are 90°, căci AB este diametru.¦The angle ACB is 90°, because AB is a diameter.⟧"), n(a, "°"), n(2 * a, "°"), n(90, "°", "⟦Acesta este unghiul ACB.¦That is the angle ACB.⟧")),
                listOf("⟦AB este diametru, deci ∢ACB = 90°¦AB is a diameter, so ∢ACB = 90°⟧", "∢ABC = 90° − $a° = ${90 - a}°"), Geo.deg(P(-5.0, 0.0), P(5.0, 0.0), c), "°", g.marks())
        }
    }

    private fun solids() {
        t("cubevol", ExamSkill.SOLID, "⟦Cubul: arie și volum¦The cube: area and volume⟧", -0.2) {
            val l = int(2, 9); val vol = coin(); val g = Geo.box(1.0, 1.0, 1.0).marks()
            if (vol) whole("⟦Suma lungimilor tuturor muchiilor unui cub este egală cu ${12 * l} cm. Volumul cubului este egal cu:¦The lengths of all the edges of a cube add up to ${12 * l} cm. The volume of the cube is:⟧", l * l * l,
                listOf(n(6 * l * l, CM3, "⟦Aceasta este aria totală.¦That is the total surface area.⟧"), n(3 * l, CM3), n(l * l, CM3)), listOf("⟦Cubul are 12 muchii: l = ${12 * l} : 12 = $l cm¦A cube has 12 edges: l = ${12 * l} : 12 = $l cm⟧", "⟦Volumul este l^{3} = ${l * l * l} cm³¦The volume is l^{3} = ${l * l * l} cm³⟧"), (12.0 * l / 12).let { it * it * it }, CM3, g)
            else whole("⟦Un cub are volumul egal cu ${l * l * l} cm³. Aria totală a cubului este egală cu:¦A cube has the volume ${l * l * l} cm³. The total surface area of the cube is:⟧", 6 * l * l,
                listOf(n(4 * l * l, CM2, "⟦Aceasta este aria laterală.¦That is the lateral area.⟧"), n(l * l, CM2, "⟦Aceasta este aria unei fețe.¦That is the area of one face.⟧"), n(12 * l, CM2)), listOf("⟦l^{3} = ${l * l * l}, deci l = $l cm¦l^{3} = ${l * l * l}, so l = $l cm⟧", "⟦Aria totală este 6l^{2} = ${6 * l * l} cm²¦The total surface area is 6l^{2} = ${6 * l * l} cm²⟧"), 6 * Math.cbrt(l.toDouble() * l * l).let { it * it }, CM2, g)
        }
        t("boxdiag", ExamSkill.SOLID, "⟦Diagonala paralelipipedului¦The diagonal of a cuboid⟧", 0.4) {
            val v = pick(listOf(1, 2, 2, 3), listOf(2, 3, 6, 7), listOf(1, 4, 8, 9), listOf(4, 4, 7, 9), listOf(2, 6, 9, 11), listOf(3, 4, 12, 13), listOf(6, 6, 7, 11)); val k = if (v[3] < 8) int(1, 3) else 1
            val (a, b, c) = v.take(3).map { it * k }; val e = v[3] * k; val g = Geo.box(1.6, 1.0, 1.1).dash("AC′")
            whole("⟦Un paralelipiped dreptunghic ABCDA′B′C′D′ are dimensiunile de $a cm, $b cm și $c cm. Lungimea diagonalei AC′ este egală cu:¦A cuboid ABCDA′B′C′D′ measures $a cm by $b cm by $c cm. The length of the diagonal AC′ is:⟧", e,
                listOf(n(a + b + c, CM, "⟦Se adună pătratele, nu lungimile.¦Add the squares, not the lengths.⟧"), n(e * e, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧"), n(a * b * c, CM, "⟦Acesta este volumul.¦That is the volume.⟧")),
                listOf("d^{2} = $a^{2} + $b^{2} + $c^{2} = ${e * e}", "d = √{${e * e}} = $e cm"), sqrt(sqrt((a * a + b * b).toDouble()).let { it * it } + c * c), CM, g.marks())
        }
        t("pyrvol", ExamSkill.SOLID, "⟦Volumul piramidei¦The volume of a pyramid⟧", 0.3) {
            val l = int(2, 9); val h = 3 * int(1, 5)
            whole("⟦O piramidă patrulateră regulată VABCD are latura bazei AB = $l cm și înălțimea VO = $h cm. Volumul piramidei este egal cu:¦A regular square pyramid VABCD has the base edge AB = $l cm and the height VO = $h cm. The volume of the pyramid is:⟧", l * l * h / 3,
                listOf(n(l * l * h, CM3, "⟦Acesta este volumul prismei; piramida este o treime.¦That is the volume of the prism. The pyramid is one third of it.⟧"), n(4 * l * h / 3, CM3, "⟦Aria bazei este l^{2}, nu 4l.¦The area of the base is l^{2}, not 4l.⟧"), n(l * l * h / 3 * 2, CM3)),
                listOf("⟦Aria bazei este $l^{2} = ${l * l} cm²¦The area of the base is $l^{2} = ${l * l} cm²⟧", "⟦Volumul este {${l * l} · $h/3} = ${l * l * h / 3} cm³¦The volume is {${l * l} · $h/3} = ${l * l * h / 3} cm³⟧"),
                // Thin slices of the pyramid, added up.
                (l * l * h.toDouble()).let { p -> val m = 2000; p * (0 until m).sumOf { i -> ((i + 0.5) / m).let { it * it } } / m }.let { Math.round(it).toDouble() }, CM3, Geo.pyramid(4.0, 4.4).marks())
        }
        t("apothem", ExamSkill.SOLID, "⟦Apotema piramidei¦The slant height of a pyramid⟧", 0.8) {
            val (x, h, e) = triple(3); val l = 2 * x; val g = Geo.pyramid(4.0, 4.4)
            whole("⟦O piramidă patrulateră regulată VABCD are latura bazei de $l cm și înălțimea de $h cm. Apotema piramidei este egală cu:¦A regular square pyramid VABCD has the base edge $l cm and the height $h cm. The slant height of the pyramid (from V to the middle of a base edge) is:⟧", e,
                listOf(io(root(1, l * l + h * h), CM, "⟦Se ia jumătate din latura bazei.¦Take half of the base edge.⟧"), n(x + h, CM), n(e * e, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧")),
                listOf("⟦Apotema bazei este $l : 2 = $x cm¦From the centre of the base to an edge: $l : 2 = $x cm⟧", "⟦Apotema piramidei este √{$h^{2} + $x^{2}} = $e cm¦The slant height is √{$h^{2} + $x^{2}} = $e cm⟧"), sqrt((l / 2.0) * (l / 2.0) + h * h), CM, g.marks())
        }
        t("cylinder", ExamSkill.SOLID, "⟦Cilindrul¦The cylinder⟧", 0.2) {
            val r = int(2, 7); val h = pick((2..10).filter { it != r }); val vol = coin()
            if (vol) num("⟦Un cilindru circular drept are raza bazei de $r cm și generatoarea de $h cm. Volumul cilindrului este egal cu:¦A right circular cylinder has the base radius $r cm and the height $h cm. The volume of the cylinder is:⟧", pi(r * r * h, CM3),
                listOf(pi(2 * r * h, CM3, "⟦Aceasta este aria laterală.¦That is the lateral area.⟧"), pi(r * h * h, CM3), pi(r * r * h + r * r, CM3), pi(r * h, CM3)), listOf("⟦Volumul este πr^{2}h¦The volume is πr^{2}h⟧", "⟦$r^{2} · $h = ${r * r * h}, deci ${r * r * h}π cm³¦$r^{2} · $h = ${r * r * h}, so ${r * r * h}π cm³⟧"), PI * r * r * h)
            else num("⟦Un cilindru circular drept are raza bazei de $r cm și generatoarea de $h cm. Aria laterală a cilindrului este egală cu:¦A right circular cylinder has the base radius $r cm and the height $h cm. The lateral area of the cylinder is:⟧", pi(2 * r * h, CM2),
                listOf(pi(r * h, CM2, "⟦Aria laterală este 2πrg.¦The lateral area is 2πrh.⟧"), pi(r * r * h, CM2, "⟦Acesta este volumul.¦That is the volume.⟧"), pi(2 * r * (r + h), CM2, "⟦Aceasta este aria totală.¦That is the total surface area.⟧"), pi(2 * (r + h), CM2), pi(2 * r * h + r, CM2)), listOf("⟦Aria laterală este 2πrg¦The lateral area is 2πrh⟧", "⟦2 · $r · $h = ${2 * r * h}, deci ${2 * r * h}π cm²¦2 · $r · $h = ${2 * r * h}, so ${2 * r * h}π cm²⟧"), 2 * PI * r * h)
        }
        t("cone", ExamSkill.SOLID, "⟦Conul¦The cone⟧", 0.7) {
            val (r, h, g) = triple(2); val lat = coin()
            if (lat) num("⟦Un con circular drept are raza bazei de $r cm și înălțimea de $h cm. Aria laterală a conului este egală cu:¦A right circular cone has the base radius $r cm and the height $h cm. The lateral area of the cone is:⟧", pi(r * g, CM2),
                listOf(pi(r * h, CM2, "⟦Se înmulțește cu generatoarea, nu cu înălțimea.¦Multiply by the slant height, not by the height.⟧"), pi(2 * r * g, CM2), pi(r * (r + g), CM2, "⟦Aceasta este aria totală.¦That is the total surface area.⟧")), listOf("⟦Generatoarea: √{$r^{2} + $h^{2}} = $g cm¦The slant height: √{$r^{2} + $h^{2}} = $g cm⟧", "⟦Aria laterală este πrg = ${r * g}π cm²¦The lateral area is π · $r · $g = ${r * g}π cm²⟧"), PI * r * sqrt(r.toDouble() * r + h * h))
            else whole("⟦Un con circular drept are raza bazei de $r cm și generatoarea de $g cm. Înălțimea conului este egală cu:¦A right circular cone has the base radius $r cm and the slant height $g cm. The height of the cone is:⟧", h,
                listOf(n(g - r, CM, "⟦Se scad pătratele, nu lungimile.¦Subtract the squares, not the lengths.⟧"), n(g + r, CM), n(h * h, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧")), listOf("h^{2} = g^{2} − r^{2} = ${g * g} − ${r * r} = ${h * h}", "h = $h cm"), sqrt(g.toDouble() * g - r * r), CM)
        }
    }

    private val cube: Map<String, IntArray> = mapOf("A" to intArrayOf(0, 0, 0), "B" to intArrayOf(1, 0, 0), "C" to intArrayOf(1, 1, 0), "D" to intArrayOf(0, 1, 0),
        "A′" to intArrayOf(0, 0, 1), "B′" to intArrayOf(1, 0, 1), "C′" to intArrayOf(1, 1, 1), "D′" to intArrayOf(0, 1, 1))
    private fun way(a: String, b: String) = IntArray(3) { cube.getValue(b)[it] - cube.getValue(a)[it] }

    private fun space() {
        t("cubeang", ExamSkill.SPACE, "⟦Unghiul a două drepte în cub¦The angle of two lines in a cube⟧", 0.5) {
            // Edges and face diagonals; pairs that are not parallel.
            val segs = cube.keys.toList().let { k -> k.flatMapIndexed { i, a -> k.drop(i + 1).map { a to it } } }.filter { (a, b) -> way(a, b).sumOf { it * it } <= 2 }
            val diag = segs.filter { (a, b) -> way(a, b).sumOf { it * it } == 2 }
            val x = pick(diag); val u = way(x.first, x.second)
            val y = pick(segs.filter { s -> way(s.first, s.second).let { v -> val c = u.indices.sumOf { u[it] * v[it] }; c * c != 2 * v.sumOf { it * it } } })
            val v = way(y.first, y.second); val c = u.indices.sumOf { u[it] * v[it] }; val edge = v.sumOf { it * it } == 1
            // cos² = c² / (2·|v|²)
            val deg = if (c == 0) 90 else if (edge) 45 else 60
            val say = when {
                c != 0 && edge -> "⟦Diagonala unei fețe face 45° cu muchiile feței¦The diagonal of a face makes 45° with the edges of that face⟧"
                c != 0 -> "⟦Mutate în același vârf, sunt laturile unui triunghi echilateral din trei diagonale de fețe¦Moved to the same vertex, they are sides of an equilateral triangle made of three face diagonals⟧"
                edge -> "⟦Muchia este perpendiculară pe fața în care se află diagonala sau pe o față paralelă cu ea¦The edge is perpendicular to the face that holds the diagonal, or to a face parallel to it⟧"
                else -> "⟦Mutate în aceeași față, sunt cele două diagonale ale unui pătrat¦Moved to the same face, they are the two diagonals of a square⟧"
            }
            whole("⟦În figura alăturată este reprezentat cubul ABCDA′B′C′D′. Măsura unghiului dreptelor ${x.first}${x.second} și ${y.first}${y.second} este egală cu:¦The figure shows the cube ABCDA′B′C′D′. The angle between the lines ${x.first}${x.second} and ${y.first}${y.second} measures:⟧", deg,
                listOf(30, 45, 60, 90).map { n(it, "°") }, listOf("⟦Mutăm o dreaptă paralel cu ea însăși, până se întâlnesc¦Move one line parallel to itself until the two meet⟧", "$say: $deg°"),
                Math.toDegrees(acos(kotlin.math.abs(c) / (sqrt(u.sumOf { it * it }.toDouble()) * sqrt(v.sumOf { it * it }.toDouble())))), "°",
                Geo.box(1.0, 1.0, 1.0).path(x.first + x.second, io.github.bogdanr.polyorama.core.learn.Figure.Ink.ACCENT).path(y.first + y.second, io.github.bogdanr.polyorama.core.learn.Figure.Ink.ACCENT).marks())
        }
        t("cubedist", ExamSkill.SPACE, "⟦Distanțe în cub¦Distances in a cube⟧", 0.8) {
            val l = 2 * int(1, 6); val g = Geo.box(1.0, 1.0, 1.0)
            when (int(0, 2)) {
                0 -> num("⟦Cubul ABCDA′B′C′D′ din figura alăturată are muchia de $l cm. Distanța de la punctul A la planul (BDD′) este egală cu:¦The cube ABCDA′B′C′D′ in the figure has the edge $l cm. The distance from the point A to the plane (BDD′) is:⟧", root(l / 2, 2, CM),
                    listOf(root(l, 2, CM, "⟦Aceasta este diagonala AC; distanța este jumătate.¦That is the diagonal AC. The distance is half of it.⟧"), n(l, CM, "⟦AB nu este perpendiculară pe plan.¦AB is not perpendicular to the plane.⟧"), n(l / 2, CM), root(l / 2, 3, CM)),
                    listOf("⟦AC ⊥ BD și AC ⊥ DD′, deci AC este perpendiculară pe plan¦AC ⊥ BD and AC ⊥ DD′, so AC is perpendicular to the plane⟧", "⟦Distanța este jumătate din AC: ${root(l / 2, 2).text} cm¦The distance is half of AC: ${root(l / 2, 2).text} cm⟧"),
                    // The plane x + y = l.
                    l / sqrt(2.0), g.dash("BD").dash("AC").path("BB′D′").marks())
                1 -> num("⟦Cubul ABCDA′B′C′D′ din figura alăturată are muchia de $l cm. Distanța dintre punctele A și C′ este egală cu:¦The cube ABCDA′B′C′D′ in the figure has the edge $l cm. The distance between the points A and C′ is:⟧", root(l, 3, CM),
                    listOf(root(l, 2, CM, "⟦Aceasta este diagonala unei fețe.¦That is the diagonal of a face.⟧"), n(2 * l, CM), n(3 * l, CM), root(l / 2, 3, CM)),
                    listOf("⟦AC = ${root(l, 2).text} cm (diagonala bazei)¦AC = ${root(l, 2).text} cm (the diagonal of the base)⟧", "AC′ = √{AC^{2} + CC′^{2}} = ${root(l, 3).text} cm"), sqrt(3.0 * l * l), g.dash("AC′").marks())
                else -> num("⟦Cubul ABCDA′B′C′D′ din figura alăturată are muchia de $l cm. Distanța de la punctul A′ la dreapta BD este egală cu:¦The cube ABCDA′B′C′D′ in the figure has the edge $l cm. The distance from the point A′ to the line BD is:⟧", rootOver(l, 6, 2, CM),
                    listOf(n(l, CM, "⟦AA′ nu este perpendiculară pe BD în acel punct.¦AA′ is not perpendicular to BD at that point.⟧"), root(l, 2, CM, "⟦Triunghiul A′BD este echilateral; distanța este înălțimea lui.¦The triangle A′BD is equilateral, and the distance is its height.⟧"), root(l, 3, CM), root(l / 2, 2, CM)),
                    listOf("⟦Triunghiul A′BD este echilateral, cu latura ${root(l, 2).text} cm¦The triangle A′BD is equilateral, with the side ${root(l, 2).text} cm⟧", "⟦Distanța este înălțimea lui: {${root(l, 2).text} · √{3}/2} = ${rootOver(l, 6, 2).text} cm¦The distance is its height: {${root(l, 2).text} · √{3}/2} = ${rootOver(l, 6, 2).text} cm⟧"),
                    // To the middle of BD.
                    sqrt(l * l / 4.0 + l * l / 4.0 + l * l), g.dash("BD").path("A′B").dash("A′D").marks())
            }
        }
        t("perpplane", ExamSkill.SPACE, "⟦Dreaptă perpendiculară pe plan¦A line perpendicular to a plane⟧", 0.6) {
            val (x, h, e) = triple(3); val g = Geo().p("A", 0.0, 0.0).p("B", 5.0, 0.0).p("V", 0.0, 4.0).path("VAB").path("VB").angle("V", "A", "B").apply { p("C", -1.6, -1.2, false); p("D", 6.4, -1.2, false); p("E", 7.8, 1.2, false); p("F", 0.6, 1.2, false); p("α", 6.3, -0.95); path("CDEF", io.github.bogdanr.polyorama.core.learn.Figure.Ink.DIM); path("FC", io.github.bogdanr.polyorama.core.learn.Figure.Ink.DIM) }
            whole("⟦În figura alăturată, dreapta VA este perpendiculară pe planul α, iar punctele A și B sunt în plan. Dacă VA = $h cm și AB = $x cm, atunci lungimea segmentului VB este egală cu:¦In the figure, the line VA is perpendicular to the plane α, and the points A and B are in the plane. If VA = $h cm and AB = $x cm, then the length of VB is:⟧", e,
                listOf(n(x + h, CM, "⟦Se adună pătratele, nu lungimile.¦Add the squares, not the lengths.⟧"), n(e * e, CM, "⟦Lipsește radicalul.¦The square root is missing.⟧"), n(kotlin.math.abs(h - x), CM)),
                listOf("⟦VA este perpendiculară pe orice dreaptă din plan, deci și pe AB¦VA is perpendicular to every line in the plane, so to AB too⟧", "VB = √{$h^{2} + $x^{2}} = $e cm"), sqrt(x.toDouble() * x + h * h), CM, g.marks())
        }
    }

    private fun Geo.at(name: String, deg: Int) = at(deg).let { p(name, it.x, it.y) }
}
