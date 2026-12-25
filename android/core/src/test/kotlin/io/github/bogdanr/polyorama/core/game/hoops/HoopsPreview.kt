package io.github.bogdanr.polyorama.core.game.hoops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory

/** The words are all there in both languages; with HOOPS_OUT=<dir> HOOPS_AT=<drill>:<phase>:<s>[,..] also pictures of a made-up training. */
class HoopsPreview {
    private fun arrays(lang: String): Map<String, List<String>> {
        val f = File("../agent/src/main/res/$lang/strings.xml"); val d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f); val l = d.getElementsByTagName("string-array")
        return (0 until l.length).associate { i -> val e = l.item(i) as org.w3c.dom.Element; val t = e.getElementsByTagName("item"); e.getAttribute("name") to (0 until t.length).map { t.item(it).textContent.replace("\\'", "'") } }
    }

    @Test fun `every line has its words`() {
        for (l in listOf("values", "values-ro")) { val a = arrays(l)
            assertEquals(HoopsWorld.Line.entries.size, a["hoops_lines"]!!.size); assertEquals(HoopsWorld.Drill.entries.size, a["hoops_drills"]!!.size)
            assertEquals(HoopsDiary.Stat.entries.size, a["hoops_stats"]!!.size); assertEquals(HoopsDiary.Stat.entries.size, a["hoops_units"]!!.size)
            for (q in a["hoops_lines"]!!) { val w = HoopsWords.ways(q); assertTrue(q, w.none { it.isEmpty() } && w.toSet().size == w.size)
                // as he says it at the longest, in the strip under the court
                for (x in w) { val s = x.replace("{drill}", a["hoops_drills"]!!.maxByOrNull { it.length }!!).replace(Regex("\\{\\w+\\}"), "100"); val r = HoopsArt.rows(s, 1184f, HoopsArt.SIZES, ::about); assertTrue("$s ${r.size}", r.rows.size <= 2 && r.size >= 34f && r.rows.all { about(it, r.size) <= 1184f }) } } }
        // what he may say many times in a training has more than one way
        val ro = arrays("values-ro")["hoops_lines"]!!
        for (l in HoopsWorld.Line.entries) if (l.name.startsWith("W_") || l.name.startsWith("D_") || l.name in listOf("AIM", "MORE", "GOAL", "NEARLY", "RECORD", "STOLEN", "BASKET", "TRAVEL", "FROM_LEFT", "FROM_RIGHT")) assertTrue(l.name, HoopsWords.ways(ro[l.ordinal]).size >= 2)
    }

    /** About as wide as the wall's Roboto Light, a little over. */
    private fun about(s: String, size: Float) = size * s.map { c -> if (c in "iljI|.,:!' ") 0.27f else if (c in "mwMW") 0.86f else if (c.isUpperCase()) 0.65f else 0.54f }.sum()

    private fun words(): HoopsArt.Words {
        val a = arrays("values-ro")
        fun s(n: String) = a[n]!!.map { it.trim('"') }.toTypedArray()
        return HoopsArt.Words(s("hoops_lines"), s("hoops_drills"), s("hoops_stats"), s("hoops_units"), "record", "țintă", "nota ta", "Kinectul nu vede podeaua.", "")
    }

    @Test fun `no text is touched by the picture`() {
        class Box(val s: String, val x0: Float, val y0: Float, val x1: Float, val y1: Float)
        val texts = ArrayList<Box>(); val segs = ArrayList<FloatArray>(); val areas = ArrayList<Pair<FloatArray, Int>>()
        val pen = object : HoopsArt.Pen {
            override fun line(p: FloatArray, n: Int, closed: Boolean, w: Float, c: Int) { for (i in 0 until if (closed) n else n - 1) { val j = (i + 1) % n; segs += floatArrayOf(p[2 * i], p[2 * i + 1], p[2 * j], p[2 * j + 1], w / 2) } }
            override fun fill(p: FloatArray, n: Int, c: Int) { line(p, n, true, 0f, c); areas += p.copyOf(2 * n) to n }
            override fun dot(x: Float, y: Float, r: Float, c: Int) { segs += floatArrayOf(x, y, x, y, r) }
            override fun wide(s: String, size: Float, thin: Boolean) = about(s, size)
            override fun text(s: String, x: Float, y: Float, size: Float, side: Int, c: Int, thin: Boolean): Float { val l = wide(s, size, thin); val a = x - l * (side + 1) / 2; if (s.isNotBlank()) texts += Box(s, a, y - 0.74f * size, a + l, y + (if (s.any { it in "gjpqyșțȘȚ,ç" }) 0.2f else 0f) * size); return l }
        }
        fun hits(b: Box, s: FloatArray): Boolean {
            // the stroke's middle line against the box made larger by half its width
            var a = 0f; var z = 1f; val dx = s[2] - s[0]; val dy = s[3] - s[1]
            for ((p, q) in listOf(-dx to s[0] - (b.x0 - s[4]), dx to b.x1 + s[4] - s[0], -dy to s[1] - (b.y0 - s[4]), dy to b.y1 + s[4] - s[1])) { if (p == 0f) { if (q < 0) return false } else { val r = q / p; if (p < 0) a = maxOf(a, r) else z = minOf(z, r) } }
            return a <= z
        }
        fun inside(x: Float, y: Float, p: FloatArray, n: Int): Boolean { var o = false; for (i in 0 until n) { val j = (i + n - 1) % n; if ((p[2 * i + 1] > y) != (p[2 * j + 1] > y) && x < (p[2 * j] - p[2 * i]) * (y - p[2 * i + 1]) / (p[2 * j + 1] - p[2 * i + 1]) + p[2 * i]) o = !o }; return o }
        val bad = LinkedHashMap<String, Int>(); val w0 = words(); val again = ArrayList<String>()
        for (run in 0..3) {
            val d = HoopsDiary(); for (k in 0..1) d.add(HoopsDiary.Entry(k, 1, 100, 100, IntArray(HoopsDiary.Stat.entries.size) { if (run % 2 == 1 && it in listOf(3, 11, 12)) -1 else 24 }.also { it[5] = 1100; if (run == 2) it[HoopsDiary.Stat.LEGS.ordinal] = 2 }))
            HoopsDiary.read("a 0 ${1 + run}\na 1 ${1 + run}\n").let(d::adopt)
            val w = HoopsWorld(d, 7 + run); w.ways = { l -> w0.said[l.ordinal].size }; val b = HoopsBot(w, mate = if (run == 3) 1.2f else 0f); val art = HoopsArt(w0); var t = 0f; var f = 0; var cards = 0f; val heard = HashMap<String, Float>(); val count = java.util.TreeMap<String, Int>(); var total = 0
            while (t < 800f && cards < 15f) {
                b.step(1 / 60f); t += 1 / 60f; if (w.phase == HoopsWorld.Phase.CARD) cards += 1 / 60f
                texts.clear(); segs.clear(); areas.clear(); art.frame(pen, w, false)
                for (l in w.spoken()) { val k = "$l ${w.way(l)}"; total++; count.merge(l.name, 1, Int::plus); val n = w0.said[l.ordinal].size; if (n > 1 && t - (heard[k] ?: -99f) < 14f) again += "$k after ${(t - heard[k]!!).toInt()} s in ${w.drill}"; heard[k] = t }
                if (f++ % 5 != 0) continue
                // over the time's line there is the court, under it what he says
                if (w.phase != HoopsWorld.Phase.CARD && w.phase != HoopsWorld.Phase.PICK) segs.firstOrNull { !(it[1] == 590f && it[3] == 590f) && maxOf(it[1], it[3]) + it[4] > 584f }?.let { bad.merge("${w.phase}/${w.drill}: the picture is under the line at ${it[0].toInt()},${it[1].toInt()}", 1, Int::plus) }
                for (x in texts) {
                    val at = "${w.phase}/${w.drill}: \"${x.s.take(24)}\""
                    if (x.x0 < 40f || x.x1 > 1240f || x.y1 > 690f || x.y0 < 30f) bad.merge("$at off the edge ${x.x0.toInt()}..${x.x1.toInt()}, ${x.y0.toInt()}..${x.y1.toInt()}", 1, Int::plus)
                    segs.firstOrNull { hits(x, it) }?.let { s -> bad.merge("$at at ${x.x0.toInt()}..${x.x1.toInt()}, ${x.y0.toInt()}..${x.y1.toInt()} by a line about ${s[0].toInt() / 40 * 40},${s[1].toInt() / 40 * 40}", 1, Int::plus) }
                    if (areas.any { (p, n) -> inside((x.x0 + x.x1) / 2, (x.y0 + x.y1) / 2, p, n) }) bad.merge("$at on a filled shape", 1, Int::plus)
                    for (y in texts) if (y !== x && x.x0 < y.x1 && y.x0 < x.x1 && x.y0 < y.y1 && y.y0 < x.y1) bad.merge("$at over \"${y.s.take(20)}\"", 1, Int::plus)
                }
            }
            println("shapes= voice run $run: $total lines in ${t.toInt()} s $count")
        }
        println("shapes= again $again")
        for ((k, v) in bad.entries.take(40)) println("shapes= touched $v x $k")
        assertTrue("${bad.size}: ${bad.keys.take(6)}", bad.isEmpty())
    }

    @Test fun pictures() {
        val dir = System.getenv("HOOPS_OUT"); assumeTrue(dir != null)
        val words = words()
        val want = System.getenv("HOOPS_AT")!!.split(',').map { it.split(':') }.toMutableList()
        val d = HoopsDiary().also { if ((System.getenv("HOOPS_PLACE")?.toIntOrNull() ?: 2) >= 2) it.add(HoopsDiary.Entry(0, 1, 100, 100, intArrayOf(19, 12, 30, 17, 9, 1100, 24, 70, 6, 7, 9).let { v -> if (System.getenv("HOOPS_PLAN") == "2") v + intArrayOf(-1, -1) else v.also { q -> q[2] = -1; q[9] = -1 } + intArrayOf(20, 7) })); System.getenv("HOOPS_PLACE")?.toIntOrNull()?.let { p -> val r = HoopsDiary.read(it.write() + "a 0 $p\n"); it.adopt(r) } }
        val w = HoopsWorld(d, 5); val b = HoopsBot(w, mate = System.getenv("HOOPS_MATE")?.toFloatOrNull() ?: 0f); val art = HoopsArt(words); w.ways = { l -> words.said[l.ordinal].size }
        val im = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB); val g = im.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        var shapes = 0
        val pen = object : HoopsArt.Pen {
            fun path(p: FloatArray, n: Int, closed: Boolean) = Path2D.Float().apply { moveTo(p[0], p[1]); for (i in 1 until n) lineTo(p[2 * i], p[2 * i + 1]); if (closed) closePath() }
            override fun line(p: FloatArray, n: Int, closed: Boolean, w: Float, c: Int) { shapes++; g.color = Color(c); g.stroke = BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(path(p, n, closed)) }
            override fun fill(p: FloatArray, n: Int, c: Int) { shapes++; g.color = Color(c); g.fill(path(p, n, true)) }
            override fun dot(x: Float, y: Float, r: Float, c: Int) { shapes++; g.color = Color(c); g.fill(java.awt.geom.Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r)) }
            val roboto = System.getenv("HOOPS_FONT")?.takeIf { it.isNotEmpty() }?.let { Font.createFont(Font.TRUETYPE_FONT, File(it)) }
            fun font(size: Float, thin: Boolean) = (roboto ?: Font(if (thin) "Roboto Thin" else "Roboto Light", Font.PLAIN, 1)).deriveFont(size)
            override fun wide(s: String, size: Float, thin: Boolean): Float { g.font = font(size, thin); return g.fontMetrics.stringWidth(s).toFloat() }
            override fun text(s: String, x: Float, y: Float, size: Float, side: Int, c: Int, thin: Boolean): Float { val l = wide(s, size, thin); g.color = Color(c); g.drawString(s, x - l * (side + 1) / 2, y); return l }
        }
        var t = 0f
        while (t < 700f && want.isNotEmpty()) {
            b.step(1 / 60f); t += 1 / 60f
            shapes = 0; g.color = Color.BLACK; g.fillRect(0, 0, 1280, 720); art.frame(pen, w, false)
            val k = want.firstOrNull { it[0] == w.drill.id && it[1] == w.phase.name.lowercase() && w.age >= it[2].toFloat() } ?: continue
            want.remove(k); ImageIO.write(im, "png", File(dir!!, k.joinToString("-") + ".png")); println("${k.joinToString("-")} t=${t.toInt()} score=${w.score} goal=${w.goal} shapes=$shapes")
        }
    }
}
