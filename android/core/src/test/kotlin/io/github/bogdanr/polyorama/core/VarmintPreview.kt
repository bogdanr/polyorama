package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.varmints.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws a creature as a wall would, without a wall (`android/tools/varmints/preview.sh`): the same [Critter], [Puppet] and rig,
 * only the triangles are filled here. Writes real.png (a whole 1920x1080 wall, real pixels: the creature at several moments
 * of one walk), walk.png (eight moments of a step cycle, large), poses.png (standing, running, turning, in the air) and
 * frames/ for a film.
 */
object VarmintPreview {
    class Canvas(val w: Int, val h: Int) {
        val px = FloatArray(w * h * 3)
        fun save(f: File) {
            val im = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            fun c(i: Int): Int = (px[i] * 255 + 0.5f).toInt().coerceIn(0, 255)
            for (i in 0 until w * h) im.setRGB(i % w, i / w, (c(3 * i) shl 16) or (c(3 * i + 1) shl 8) or c(3 * i + 2))
            f.parentFile.mkdirs(); ImageIO.write(im, "png", f)
        }
    }

    /** An atlas with its smaller copies (premultiplied), like the wall's mipmaps. */
    class Atlas(im: BufferedImage) {
        class Level(val w: Int, val h: Int, val c: FloatArray)
        val levels = ArrayList<Level>()
        init {
            var l = Level(im.width, im.height, FloatArray(im.width * im.height * 4))
            for (y in 0 until im.height) for (x in 0 until im.width) {
                val p = im.getRGB(x, y); val a = (p ushr 24) / 255f; val o = (y * im.width + x) * 4
                l.c[o] = (p shr 16 and 255) / 255f * a; l.c[o + 1] = (p shr 8 and 255) / 255f * a; l.c[o + 2] = (p and 255) / 255f * a; l.c[o + 3] = a
            }
            levels += l
            while (l.w > 4 && l.h > 4) {
                val n = Level(l.w / 2, l.h / 2, FloatArray(l.w / 2 * (l.h / 2) * 4))
                for (y in 0 until n.h) for (x in 0 until n.w) for (k in 0..3)
                    n.c[(y * n.w + x) * 4 + k] = (l.c[(2 * y * l.w + 2 * x) * 4 + k] + l.c[(2 * y * l.w + 2 * x + 1) * 4 + k] + l.c[((2 * y + 1) * l.w + 2 * x) * 4 + k] + l.c[((2 * y + 1) * l.w + 2 * x + 1) * 4 + k]) / 4
                levels += n; l = n
            }
        }
        private fun at(l: Level, u: Float, v: Float, out: FloatArray, k0: Float) {
            val x = u * l.w - 0.5f; val y = v * l.h - 0.5f; val xi = floor(x).toInt(); val yi = floor(y).toInt(); val fx = x - xi; val fy = y - yi
            for (dy in 0..1) for (dx in 0..1) {
                val w = (if (dx == 0) 1 - fx else fx) * (if (dy == 0) 1 - fy else fy) * k0
                val o = ((yi + dy).coerceIn(0, l.h - 1) * l.w + (xi + dx).coerceIn(0, l.w - 1)) * 4
                for (k in 0..3) out[k] += l.c[o + k] * w
            }
        }
        fun sample(u: Float, v: Float, lod: Float, out: FloatArray) {
            out.fill(0f)
            val l = lod.coerceIn(0f, levels.size - 1.001f); val i = l.toInt(); val f = l - i
            at(levels[i], u, v, out, 1 - f); if (f > 0.01f && i + 1 < levels.size) at(levels[i + 1], u, v, out, f)
        }
    }

    /** Fills [m] (design px) into [cv] at [scale], ([ox],[oy]) design px at its corner; 3x3 samples a pixel. */
    fun fill(cv: Canvas, m: Mesh, at: Atlas, scale: Double, ox: Double, oy: Double) {
        val ss = 3
        val acc = FloatArray(4)
        // A strip is added up first and laid down once: pixels its triangles share are not blended twice (as on the wall).
        val sum = HashMap<Int, FloatArray>(); var top = -1
        fun lay() { for ((o, q) in sum) { val f = if (q[4] > 1f) 1f / q[4] else 1f; val inv = 1 - q[3] * f; for (c in 0..2) cv.px[o + c] = min(1f, q[c] * f + cv.px[o + c] * inv) }; sum.clear() }
        for (t in 0 until m.ni step 3) {
            if ((m.ix[t].toInt() and 0xffff) > top) lay()
            for (k in 0..2) top = max(top, m.ix[t + k].toInt() and 0xffff)
            val i = IntArray(3) { (m.ix[t + it].toInt() and 0xffff) * Mesh.FLOATS }
            val x = DoubleArray(3) { (m.v[i[it]] - ox) * scale }; val y = DoubleArray(3) { (m.v[i[it] + 1] - oy) * scale }
            val den = (y[1] - y[2]) * (x[0] - x[2]) + (x[2] - x[1]) * (y[0] - y[2])
            if (kotlin.math.abs(den) < 1e-9) continue
            fun a(k: Int, n: Int) = m.v[i[n] + k]
            // Texels per pixel, for the smaller copies.
            val l0 = at.levels[0]
            fun grad(k: Int, w: Int): Pair<Double, Double> {
                val gx = ((y[1] - y[2]) * a(k, 0) + (y[2] - y[0]) * a(k, 1) + (y[0] - y[1]) * a(k, 2)) / den * w
                val gy = ((x[2] - x[1]) * a(k, 0) + (x[0] - x[2]) * a(k, 1) + (x[1] - x[0]) * a(k, 2)) / den * w
                return gx to gy
            }
            val (ux, uy) = grad(2, l0.w); val (vx, vy) = grad(3, l0.h)
            val rho = max(kotlin.math.hypot(ux, vx), kotlin.math.hypot(uy, vy))
            val lod = max(0.0, kotlin.math.ln(rho) / kotlin.math.ln(2.0)).toFloat()
            for (py in max(0, y.min().toInt() - 1)..min(cv.h - 1, y.max().toInt() + 1)) for (pxx in max(0, x.min().toInt() - 1)..min(cv.w - 1, x.max().toInt() + 1)) {
                var cover = 0; var su = 0.0; var sv = 0.0; var sl = 0.0; var sa = 0.0
                for (q in 0 until ss * ss) {
                    val cx = pxx + (q % ss + 0.5) / ss; val cy = py + (q / ss + 0.5) / ss
                    val w0 = ((y[1] - y[2]) * (cx - x[2]) + (x[2] - x[1]) * (cy - y[2])) / den
                    val w1 = ((y[2] - y[0]) * (cx - x[2]) + (x[0] - x[2]) * (cy - y[2])) / den
                    val w2 = 1 - w0 - w1
                    if (w0 < 0 || w1 < 0 || w2 < 0) continue
                    cover++; su += w0 * a(2, 0) + w1 * a(2, 1) + w2 * a(2, 2); sv += w0 * a(3, 0) + w1 * a(3, 1) + w2 * a(3, 2)
                    sl += w0 * a(4, 0) + w1 * a(4, 1) + w2 * a(4, 2); sa += w0 * a(5, 0) + w1 * a(5, 1) + w2 * a(5, 2)
                }
                if (cover == 0) continue
                at.sample((su / cover).toFloat(), (sv / cover).toFloat(), lod, acc)
                val k = (sa / cover * cover / (ss * ss)).toFloat(); val li = (sl / cover).toFloat()
                val q = sum.getOrPut((py * cv.w + pxx) * 3) { FloatArray(5) }
                for (c in 0..2) q[c] += acc[c] * li * k
                q[3] += acc[3] * k; q[4] += cover / (ss * ss).toFloat()
            }
        }
        lay()
    }

    /** One creature led along a path; [at] gives how it is steered at a time. */
    private class Led(val rig: Rig, val sp: Species, x: Double, y: Double, h: Double) {
        val c = Critter(5, sp, rig, 7, 1280.0); val p = Puppet(rig, 5)
        init { c.place(x, y, h); if (c.flies) c.air = 1.0; p.step(c, c.x, c.y, c.h, 0.0, Varmints.PX_PER_M) }
        fun go(dx: Double, dy: Double) { c.steer(dx, dy, VarmintsWorld.DT); c.step(VarmintsWorld.DT); p.step(c, c.x, c.y, c.h, VarmintsWorld.DT, Varmints.PX_PER_M) }
        fun draw(cv: Canvas, at: Atlas, scale: Double, ox: Double, oy: Double) { val m = Mesh(); p.draw(m, 0.0, 1.0, 1.0); fill(cv, m, at, scale, ox, oy) }
    }

    /** One wall of a room as it would run by itself: `scene <out> <from s> <seconds> <density> <size>`. */
    private fun scene(dir: File, a: List<String>) {
        val rigs = dir.listFiles()!!.filter { it.name.endsWith(".rig") }.map { Rig.parse(it.readText()) }.associateBy { it.species }
        val atlases = rigs.mapValues { Atlas(ImageIO.read(File(dir, "${it.key}.png"))) }
        val out = File(a[0]); val from = a[1].toDouble(); val secs = a[2].toDouble()
        val size = a.getOrNull(4)?.toDouble() ?: 1.0
        val w = VarmintsWorld(rigs, 5, 1, 1280.0, a.getOrNull(3) ?: "normal", Varmints.allowed(Creep.NIGHTMARE, true, rigs.keys), size)
        for (i in 0 until (secs * 30).toInt()) {
            w.advance(from + i / 30.0)
            val cv = Canvas(1280, 720)
            for (l in w.ordered()) { val m = Mesh(); l.puppet.draw(m, 0.0, 0.92, 1.0); fill(cv, m, atlases.getValue(l.c.sp.id), 1.0, 0.0, 0.0) }
            cv.save(File(out, "%05d.png".format(i)))
        }
    }

    /**
     * How it moves when it is left alone: `moves <out>`: numbers for two minutes of its life, and moves.png: 24 pictures 1/15 s
     * apart of a walk of its own that starts from standing (the ground goes by under it);
     * stands.png: 24 pictures 1/6 s apart from when it stops.
     */
    private fun moves(dir: File, id: String, out: File) {
        val rig = Rig.parse(File(dir, "$id.rig").readText()); val at = Atlas(ImageIO.read(File(dir, "$id.png"))); val sp = Varmints.byId(id)!!
        val dt = VarmintsWorld.DT; val m = Varmints.PX_PER_M
        var moving = 0.0; var all = 0.0; var turnMax = 0.0; var stepsMax = 0.0; var steps = 0.0; var slide = 0.0; var way = 0.0; var stops = 0; var turnOnly = 0.0; var acc = 0.0
        for (key in 1L..6L) {
            val c = Critter(key, sp, rig, 3, 1280.0 * 3); c.enter(1); val p = Puppet(rig, key)
            var feet: List<Pair<Double, Double>>? = null; var v0 = 0.0; var h0 = c.h; var w0 = 0.0
            for (i in 0 until 3000) {
                c.step(dt); if (c.gone) break
                p.step(c, c.x, c.y, c.h, dt, m); all += dt
                val w = kotlin.math.abs(Critter.wrap(c.h - h0)) / dt; h0 = c.h
                if (c.v > 2) { moving += dt; way += c.v * dt; steps += p.stepsPerS * dt; stepsMax = max(stepsMax, p.stepsPerS) } else if (w > 0.3) turnOnly += dt
                if (v0 > 2 && c.v <= 2) stops++
                turnMax = max(turnMax, w); acc = max(acc, kotlin.math.abs(w - w0) / dt); w0 = w; v0 = c.v
                // A foot that moves a little is sliding; one that moves much is stepping.
                val f = p.feet()
                feet?.let { q -> for (k in f.indices) { val d = kotlin.math.hypot(f[k].first - q[k].first, f[k].second - q[k].second); if (d > 0.02 && d < 0.6 * c.v * dt) slide += d } }
                feet = f
            }
        }
        val legs = max(1, rig.limbs.count { it.steps })
        println("%-10s moves %3.0f%%  speed %.3f m/s  cycles/s %.1f (most %.1f)  turn most %.1f rad/s, jerk %.0f  turns standing %.1f s  stops %d in %.0f s  slide %.2f".format(id,
            100 * moving / all, way / moving / m, steps / moving / legs, stepsMax / legs, turnMax, acc, turnOnly, stops, all, slide / max(1.0, way) ))
        for (standing in listOf(false, true)) {
        val cell = 300; val cv = Canvas(cell * 8, cell * 3); val k = cell / ((if (sp.move == Move.HOP && !standing) 3.2 else 2.3) * rig.reach * m)
        var n = -1; var key = 4L
        while (n < 24 && key < 40) {
        n = -1; val c = Critter(key, sp, rig, 3, 1280.0 * 3); c.enter(1); val p = Puppet(rig, key++); var stood = 0; var i = 0
        while (n < 24 && i++ < 4000 && !c.gone) {
            c.step(dt); p.step(c, c.x, c.y, c.h, dt, m)
            if (standing) { if (n < 0) { if (c.v < 1 && c.air < 0.1 && c.whole()) n = 0 else continue } }
            else if (n < 0) { if (c.v < 1 && c.air < 0.1 && !(sp.move == Move.HOP && c.crouch > 0.8)) stood++ else if ((if (sp.move == Move.HOP) c.crouch > 0.8 else stood > 12 || c.flies && sp.move == Move.SWOOP) && c.whole()) n = 0; if (n < 0) continue }
            if (i % (if (standing) 5 else if (sp.move == Move.HOP) 1 else 2) == 0) {
                val mesh = Mesh(); p.draw(mesh, 0.0, 1.0, 1.0)
                val cy = if (rig.side) 720 - rig.reach * m * 0.9 else c.y
                val one = Canvas(cell, cell); fill(one, mesh, at, k, c.x - cell / 2 / k, cy - cell / 2 / k)
                for (y in 0 until cell) for (x in 0 until cell) for (q in 0..2) cv.px[((n / 8 * cell + y) * cv.w + n % 8 * cell + x) * 3 + q] = if (x == 0 || y == 0) 0.2f else one.px[(y * cell + x) * 3 + q]
                n++
            }
        }
        }
        cv.save(File(out, if (standing) "stands.png" else "moves.png"))
        }
    }

    /** What each one does when it is asked to (R2): `tricks <out> <species>..`: a row of eight moments each, two seconds. */
    private fun tricks(dir: File, out: File, ids: List<String>) {
        val cell = 240; val cv = Canvas(cell * 8, cell * ids.size)
        for ((row, id) in ids.withIndex()) {
            val rig = Rig.parse(File(dir, "$id.rig").readText()); val at = Atlas(ImageIO.read(File(dir, "$id.png"))); val sp = Varmints.byId(id)!!
            val l = Led(rig, sp, 640.0, if (rig.side) 720.0 else 400.0, if (rig.side) 0.0 else 0.6)
            val wide = when (sp.trick) { Trick.LOOP, Trick.LEAP, Trick.DASH -> 5.0; else -> 2.6 }
            val k = cell / (wide * rig.reach * Varmints.PX_PER_M)
            repeat(40) { l.go(0.3, 0.1) }; repeat(30) { l.go(0.0, 0.0) }
            val x0 = l.c.x; val y0 = if (rig.side) 720 - rig.reach * Varmints.PX_PER_M * 1.05 else l.c.y
            for (i in 0 until 8) {
                val one = Canvas(cell, cell); l.draw(one, at, k, x0 - cell / 2 / k, y0 - cell / 2 / k)
                for (y in 0 until cell) for (x in 0 until cell) for (q in 0..2) cv.px[((row * cell + y) * cv.w + i * cell + x) * 3 + q] = if (x == 0 || y == 0) 0.2f else one.px[(y * cell + x) * 3 + q]
                repeat(if (sp.trick == Trick.LEAP) 4 else 7) { l.c.asked = if (i < (if (sp.trick == Trick.LEAP) 2 else 6)) 1.0 else 0.0; l.c.hold(); l.go(0.0, 0.0) }
            }
        }
        cv.save(File(out, "tricks.png"))
    }

    /** One is led, calls the others and walks on: `party <out> <seed> [leader]`: party.png, 12 pictures 2/3 s apart, and how near they came to each other. */
    private fun party(dir: File, out: File, seed: Long, lead: String?) {
        val rigs = dir.listFiles()!!.filter { it.name.endsWith(".rig") }.map { Rig.parse(it.readText()) }.associateBy { it.species }
        val atlases = rigs.mapValues { Atlas(ImageIO.read(File(dir, "${it.key}.png"))) }
        val w = VarmintsWorld(rigs, seed, 3, 3840.0, "busy", Varmints.allowed(Creep.NIGHTMARE, true, rigs.keys), 1.0)
        var t = 40.0; w.advance(t)
        fun led() = w.live.firstOrNull { it.c.mode == Critter.Mode.PILOT }
        repeat(20) { if (led() == null || lead != null && led()!!.c.sp.id != lead) w.next(1, 1280.0, 2560.0) }
        val cw = 640; val ch = 360; val cv = Canvas(cw * 4, ch * 4)
        for (i in 0 until 480) {
            w.steer(if (i in 270..350) 0.5 else 0.0, 0.0, 1 / 30.0, 1280.0, 2560.0); w.call(i < 300, 1280.0, 2560.0); t += 1 / 30.0; w.advance(t)
            if (i % 30 == 0) { val n = i / 30; val one = Canvas(cw, ch)
                for (l in w.ordered()) { val m = Mesh(); l.puppet.draw(m, 1280.0, 1.0, 1.0); fill(one, m, atlases.getValue(l.c.sp.id), 0.5, 0.0, 0.0) }
                for (y in 0 until ch) for (x in 0 until cw) for (q in 0..2) cv.px[((n / 4 * ch + y) * cv.w + n % 4 * cw + x) * 3 + q] = if (x == 0 || y == 0) 0.25f else one.px[(y * cw + x) * 3 + q] }
            if (i % 60 == 0) println("%4.1f s led %s: %s".format(i / 30.0, led()?.c?.sp?.id, w.live.filter { it.c.mode == Critter.Mode.COME }.joinToString(" ") { it.c.sp.id + (if (it.c.arrived) "*" else "") }))
        }
        cv.save(File(out, "party.png"))
    }

    @JvmStatic fun main(a: Array<String>) {
        if (a[1] == "tricks") { tricks(File(a[0]), File(a[2]), a.drop(3).ifEmpty { Varmints.SPECIES.map { it.id } }); return }
        if (a[1] == "party") { party(File(a[0]), File(a[2]), a[3].toLong(), a.getOrNull(4)); return }
        if (a[1] == "moves") { a.drop(3).forEach { moves(File(a[0]), it, File(a[2], it)) }; return }
        if (a[1] == "scene") { scene(File(a[0]), a.drop(2)); return }
        val dir = File(a[0]); val id = a[1]; val out = File(a[2]); val film = a.getOrNull(3) == "film"
        val rig = Rig.parse(File(dir, "$id.rig").readText()); val at = Atlas(ImageIO.read(File(dir, "$id.png")))
        val sp = Varmints.byId(id) ?: error("not in the roster: $id")
        val reach = rig.reach * Varmints.PX_PER_M
        val slow = 0.55
        // The whole wall in real pixels: one walk, seen now and then.
        run {
            val cv = Canvas(1920, 1080)
            val floor = sp.move == Move.FLOOR
            val l = Led(rig, sp, if (floor) 60 + reach else 200.0, if (floor) 720.0 else 520.0, 0.3)
            var nextAt = 0.0; var gone = 0.0
            for (i in 0 until 3000) {
                val t = gone / 900
                val x0 = l.c.x; val y0 = l.c.y
                if (floor) l.go(slow, 0.0) else l.go(slow * cos(0.9 * sin(t * 5) + 0.15), slow * sin(0.9 * sin(t * 5) + 0.15))
                gone += kotlin.math.hypot(l.c.x - x0, l.c.y - y0)
                if (l.c.x > 1220 - reach) break
                if (gone >= nextAt && l.c.leap == 0.0) { l.draw(cv, at, 1.5, 0.0, 0.0); nextAt = gone + 2.3 * reach + 10 }
            }
            cv.save(File(out, "real.png"))
        }
        // Eight moments of a walk, large.
        fun cells(name: String, n: Int, prepare: (Int) -> Led) {
            val cell = 440; val k = cell / (2.5 * reach)
            val cv = Canvas(cell * 4, cell * ((n + 3) / 4))
            for (i in 0 until n) { val l = prepare(i)
                val cx = l.c.x; val cy = if (rig.side) 720 - reach * 1.05 else l.c.y
                l.draw(cv, at, k, cx - (i % 4 * cell + cell / 2) / k, cy - (i / 4 * cell + cell / 2) / k) }
            // A cell's own picture only: thin lines between them.
            for (y in 0 until cv.h) for (x in 0 until cv.w) if (x % cell == 0 || y % cell == 0) for (c in 0..2) cv.px[(y * cv.w + x) * 3 + c] = 0.25f
            cv.save(File(out, name))
        }
        val h0 = if (rig.side) 0.0 else PI / 2
        cells("walk.png", 8) { i -> val l = Led(rig, sp, 640.0, if (rig.side) 720.0 else 700.0, h0); repeat(40 + i * 2) { l.go(slow * cos(h0), slow * sin(h0)) }; l }
        cells("poses.png", 8) { i ->
            val l = Led(rig, sp, 640.0, if (rig.side) 720.0 else 600.0, h0)
            when (i) {
                0 -> repeat(90) { l.go(0.0, 0.0) }                                                      // standing
                1 -> { repeat(25) { l.go(slow * cos(h0), slow * sin(h0)) }; repeat(60) { l.go(0.0, 0.0) } }      // walked, stopped
                2 -> repeat(24) { l.go(cos(h0), sin(h0)) }                                                 // running
                3 -> repeat(27) { l.go(cos(h0), sin(h0)) }
                4 -> { repeat(20) { l.go(slow * cos(h0), slow * sin(h0)) }; repeat(9) { l.go(-slow, 0.0) } }     // turning left
                5 -> { repeat(20) { l.go(slow * cos(h0), slow * sin(h0)) }; repeat(16) { l.go(-slow, 0.0) } }
                6 -> { repeat(20) { l.go(slow * cos(h0), slow * sin(h0)) }; repeat(22) { l.go(slow, -0.4) } }
                else -> { repeat(20) { l.go(-slow, 0.0) }; repeat(150) { l.go(0.0, 0.0) } }                 // left alone, landed
            }
            l
        }
        if (film) {
            // Fourteen seconds of its own life and of being led, 1280x720.
            val l = Led(rig, sp, 640.0, if (rig.side) 720.0 else 400.0, 0.0)
            for (i in 0 until 420) {
                val t = i / 30.0
                when { t < 4 -> l.go(slow, 0.25 * sin(t * 3)); t < 5.5 -> l.go(0.0, 0.0); t < 8 -> l.go(-1.0, 0.5 * sin(t * 4)); t < 11 -> l.go(slow * cos(t * 2), slow * sin(t * 2)); else -> l.go(0.0, 0.0) }
                val cv = Canvas(1280, 720); l.draw(cv, at, 1.0, 0.0, 0.0); cv.save(File(out, "frames/%04d.png".format(i)))
            }
        }
        println("$id: ${rig.parts.size} parts, length ${"%.1f".format(rig.length * 100)} cm = ${(rig.length * 900).toInt()} px of a 1920 wall")
    }
}
