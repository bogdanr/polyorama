package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.varmints.*
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VarmintsTest {
    private val dir = File("../agent/src/main/assets/varmints")
    private val rigs = dir.listFiles()!!.filter { it.name.endsWith(".rig") }.map { Rig.parse(it.readText()) }.associateBy { it.species }
    private val all = Varmints.allowed(Creep.NIGHTMARE, true, rigs.keys)
    private fun world(walls: Int = 3, density: String = "busy", sp: List<Species> = all, seed: Long = 11) = VarmintsWorld(rigs, seed, walls, walls * 1280.0, density, sp, 1.0)

    @Test fun `every species is drawn, credited and small`() {
        assertEquals(Varmints.SPECIES.map { it.id }.toSet(), rigs.keys)
        val credits = File(dir, "LICENCES.json").readText()
        var bytes = 0L
        for (r in rigs.values) {
            assertTrue(File(dir, r.atlas).isFile, r.atlas)
            assertTrue("\"${r.species}\"" in credits, "${r.species} has no credit")
            bytes += File(dir, r.atlas).length() + File(dir, "${r.species}.rig").length()
            assertEquals(Varmints.byId(r.species)!!.move == Move.FLOOR, r.side, "${r.species}: seen from the side only along the floor")
        }
        assertTrue(bytes < 330_000, "the creatures take $bytes bytes")
    }

    @Test fun `every species comes, stays on the wall and goes`() {
        for (sp in all) {
            var here = 0; var ends = 0
            for (seed in 1L..12L) {
                val c = Critter(seed, sp, rigs.getValue(sp.id), 5, 3840.0).also { it.enter(1) }
                var t = 0.0
                while (!c.gone && t < 300) {
                    c.step(VarmintsWorld.DT); t += VarmintsWorld.DT
                    assertTrue(c.x.isFinite() && c.y.isFinite() && c.v.isFinite(), sp.id)
                    if (c.x in 0.0..3840.0 && c.y in 0.0..720.0) here++
                }
                if (c.gone) ends++
                assertTrue(t < Critter.LIFE_S, "${sp.id} still here after $t s")
            }
            assertEquals(12, ends, sp.id)
            assertTrue(here / 12 * VarmintsWorld.DT > 3, "${sp.id} is hardly seen: ${here / 12 * VarmintsWorld.DT} s")
        }
    }

    @Test fun `walls see the same creatures whenever they start`() {
        val a = world(); val b = world()
        var t = 0.0
        while (t < 200) { a.advance(t); t += 1 / 30.0 }
        b.advance(t); a.advance(t)
        val pa = a.live.filter { !it.c.gone }.associateBy { it.c.key }; val pb = b.live.filter { !it.c.gone }.associateBy { it.c.key }
        assertTrue(pa.isNotEmpty())
        assertEquals(pa.keys, pb.keys)
        for ((k, l) in pa) assertEquals(l.c.x, pb.getValue(k).c.x, 0.5, "$k")
    }

    @Test fun `two on the wall do not stand on each other`() {
        var over = 0; var n = 0
        for (seed in 1L..4L) {
            val w = world(1, seed = seed); var t = 0.0
            while (t < 120) {
                w.advance(t); t += 1 / 30.0
                val g = w.live.filter { !it.c.gone && !it.c.floor && it.c.air < 0.3 && it.c.leap == 0.0 }
                for (i in g.indices) for (j in i + 1 until g.size) { n++; if (hypot(g[i].x - g[j].x, g[i].y - g[j].y) < 0.4 * (g[i].puppet.rig.reach + g[j].puppet.rig.reach) * w.metre) over++ }
            }
        }
        assertTrue(n > 1000); assertTrue(over < n / 50, "$over of $n")
    }

    @Test fun `a planted foot does not slide`() {
        val rig = rigs.getValue("cockroach"); val c = Critter(1, Varmints.byId("cockroach")!!, rig, 1, 1280.0); val p = Puppet(rig)
        c.place(300.0, 400.0, 0.0)
        var moved = 0; var stood = 0
        var last: List<Pair<Double, Double>>? = null
        for (i in 0 until 90) {
            c.steer(0.5, 0.0, VarmintsWorld.DT); c.step(VarmintsWorld.DT); p.step(c, c.x, c.y, c.h, VarmintsWorld.DT, 600.0)
            val feet = p.feet()
            last?.let { l -> for (k in feet.indices) if (hypot(feet[k].first - l[k].first, feet[k].second - l[k].second) < 0.01) stood++ else moved++ }
            last = feet
        }
        assertTrue(stood > moved, "$stood stood, $moved moved")
    }

    @Test fun `a stick takes the nearest one, leads it, and lets it go`() {
        val w = world(1)
        var t = 0.0
        while (w.live.none { it.c.x in 200.0..1000.0 && it.c.y in 100.0..620.0 }) { w.advance(t); t += 1 / 30.0; assertTrue(t < 60) }
        w.steer(1.0, 0.0, 1 / 30.0, 0.0, 1280.0)
        val l = w.live.single { it.c.owned }
        assertEquals(1, w.taken)
        repeat(60) { w.steer(1.0, 0.0, 1 / 30.0, 0.0, 1280.0); t += 1 / 30.0; w.advance(t) }
        assertTrue(l.c.x > 700, "${l.c.sp.id} at ${l.c.x}")
        assertTrue(l.c.x <= 1280)
        repeat(200) { w.steer(0.0, 0.0, 1 / 30.0, 0.0, 1280.0); t += 1 / 30.0; w.advance(t) }
        assertTrue(l.c.mode != Critter.Mode.PILOT)
    }

    @Test fun `with nothing on the wall a stick brings one in`() {
        val w = world(1, "rare"); w.advance(0.0)
        repeat(90) { w.steer(0.0, 1.0, 1 / 30.0, 0.0, 1280.0); w.advance(it / 30.0) }
        assertNotNull(w.live.firstOrNull { it.c.owned && it.c.x in 0.0..1280.0 })
    }

    @Test fun `other walls follow one that is led here`() {
        val a = world(2, "rare", seed = 4); val b = world(2, "rare", seed = 4)
        var t = 0.0
        a.advance(t); b.advance(t)
        repeat(240) {
            a.steer(1.0, 0.0, 1 / 30.0, 0.0, 1280.0); t += 1 / 30.0
            a.advance(t); b.advance(t)
            if (it % 2 == 0) a.say(1)?.let { d -> b.hear(d, d.size, 2) }
            b.say(2)?.let { d -> a.hear(d, d.size, 1) }
        }
        val led = a.live.first { it.c.owned }
        val there = b.live.first { it.c.key == led.c.key }
        assertTrue(there.c.foreign)
        assertTrue(abs(there.c.x - led.c.x) < 60, "${there.c.x} and ${led.c.x}")
        // Rubbish is not listened to.
        b.hear(ByteArray(40) { 7 }, 40, 2)
        // The leading wall falls silent: it goes on by itself, and away.
        repeat(1500) { t += 1 / 30.0; b.advance(t) }
        assertTrue(b.live.none { it.c.key == led.c.key })
    }

    @Test fun `a hand makes them flee, a walk past makes them freeze, a still one nothing`() {
        fun one(): Critter = Critter(3, Varmints.byId("cockroach")!!, rigs.getValue("cockroach"), 2, 1280.0).also { it.place(640.0, 360.0, 0.0) }
        val still = one(); still.sense(Stimuli().apply { add(650.0, 360.0, 0.02) }); assertEquals(Critter.Mode.GO, still.mode)
        val far = one(); far.sense(Stimuli().apply { add(640.0 + 230, 360.0, 0.5) }); assertEquals(Critter.Mode.FREEZE, far.mode)
        val hand = one(); hand.sense(Stimuli().apply { add(670.0, 360.0, 0.8) }); assertEquals(Critter.Mode.FLEE, hand.mode)
        val x = hand.x; repeat(20) { hand.step(VarmintsWorld.DT) }; assertTrue(hand.x < x - 20)
    }

    /** Leads one of [lead] (null = any), lets it call for [secs] and gives every tick to [f]. */
    private fun party(seed: Long, lead: String?, secs: Int, f: (VarmintsWorld, VarmintsWorld.Live, Int) -> Unit) {
        val w = world(3, seed = seed); var t = 40.0; w.advance(t)
        fun led() = w.live.firstOrNull { it.c.mode == Critter.Mode.PILOT }
        repeat(20) { if (led() == null || lead != null && led()!!.c.sp.id != lead) w.next(1, 1280.0, 2560.0) }
        val host = led()!!
        for (i in 0 until secs * 30) { w.call(true, 1280.0, 2560.0); t += 1 / 30.0; w.advance(t); f(w, host, i) }
    }

    @Test fun `those who are called come and do not run into each other`() {
        var n = 0; var hit = 0; var guests = 0; var there = 0; val who = HashMap<String, Int>()
        for (seed in 1L..16L) party(seed, null, 12) { w, host, i ->
            val g = w.live.filter { (it === host || it.c.mode == Critter.Mode.COME) && it.c.air < 0.3 && it.c.leap == 0.0 }
            for (a in g.indices) for (b in a + 1 until g.size) {
                val p = g[a]; val q = g[b]; val ra = p.puppet.rig.reach * w.metre; val rb = q.puppet.rig.reach * w.metre
                if (p.c.floor != q.c.floor && maxOf(p.c.y, q.c.y) - minOf(p.c.y, q.c.y) > 0.6 * (ra + rb)) continue
                n++; if (hypot(p.c.x - q.c.x, p.c.y - q.c.y) < 0.62 * (ra + rb)) { hit++; if (i > 120) who.merge("${p.c.sp.id}-${q.c.sp.id}", 1, Int::plus) }
            }
            if (i == 30 * 9) for (l in w.live) if (l.c.mode == Critter.Mode.COME && l.c.sp.move != Move.SWOOP) { guests++; if (l.c.arrived) there++ else println("  seed $seed host ${host.c.sp.id}: ${l.c.sp.id} not there") }
        }
        println("varmints called: $guests guests, $there there after 9 s; too near $hit of $n; later ones $who")
        assertTrue(guests > 50); assertTrue(there > 0.85 * guests, "$there of $guests"); assertTrue(hit < n / 100, "$hit of $n")
    }

    @Test fun `when nobody calls any more they go their own way`() {
        val w = world(1, seed = 3); var t = 30.0; w.advance(t)
        fun go(s: Int, on: Boolean) = repeat(s * 30) { w.steer(0.0, 0.0, 1 / 30.0, 0.0, 1280.0); w.call(on, 0.0, 1280.0); t += 1 / 30.0; w.advance(t) }
        go(4, true); assertTrue(w.live.count { it.c.mode == Critter.Mode.COME } >= 3)
        go(8, false); assertEquals(0, w.live.count { it.c.mode == Critter.Mode.COME })
        go(200, false); assertTrue(w.live.none { it.c.key < 0 }, "never left: " + w.live.filter { it.c.key < 0 }.map { "${it.c.sp.id} ${it.c.mode} age ${it.c.age} at ${it.c.x.toInt()},${it.c.y.toInt()} v ${it.c.v.toInt()} air ${it.c.air}" })
    }

    @Test fun `another one is taken to the right and to the left`() {
        val w = world(1); var t = 0.0
        while (w.live.count { it.c.x in 100.0..1180.0 && it.c.y in 50.0..720.0 } < 3) { w.advance(t); t += 1 / 30.0; assertTrue(t < 90) }
        fun led() = w.live.single { it.c.mode == Critter.Mode.PILOT }
        w.next(1, 0.0, 1280.0); val a = led(); w.next(1, 0.0, 1280.0); val b = led(); assertTrue(a !== b); assertEquals(1.0, b.glow)
        w.next(-1, 0.0, 1280.0); assertTrue(led() === a); assertEquals(3, w.taken)
        // A click takes the one it hits, and says no when that one is led already.
        assertTrue(w.pick(b.x, if (b.c.floor) 700.0 else b.y)); assertTrue(led() === b); assertTrue(!w.pick(b.x, if (b.c.floor) 700.0 else b.y))
    }

    @Test fun `every species shows its trick and comes back from it`() {
        for (sp in all) {
            val rig = rigs.getValue(sp.id); val c = Critter(2, sp, rig, 1, 1280.0); val p = Puppet(rig, 2)
            c.place(640.0, 360.0, 0.0); c.lead()
            var most = 0.0; val said = c.shouts
            repeat(150) { c.asked = if (it < 45) 1.0 else 0.0; c.hold(); c.step(VarmintsWorld.DT); p.step(c, c.x, c.y, c.h, VarmintsWorld.DT, 600.0)
                val m = Mesh(); p.draw(m, 0.0, 1.0, 1.0); for (k in 0 until m.nv * Mesh.FLOATS) assertTrue(m.v[k].isFinite(), sp.id)
                most = maxOf(most, c.act); assertTrue(c.x in 0.0..1280.0 && c.y in 0.0..721.0, "${sp.id} at ${c.x}, ${c.y}") }
            assertTrue(most > 0.9 && c.act == 0.0 && c.shouts > said, sp.id)
        }
    }

    @Test fun `the sound is silent when off or nobody is there, and quiet otherwise`() {
        val s = VarmintsSynth(48000); val b = FloatArray(960)
        fun loud(level: Int, v: List<VarmintsSynth.Voice>): Double { var m = 0.0; repeat(80) { s.render(b, 960, v, level, true); m = maxOf(m, s.rms(b, 960)) }; return m }
        assertEquals(0.0, loud(1, emptyList()), 1e-9)
        for (sp in Varmints.SPECIES) {
            val m = loud(1, listOf(VarmintsSynth.Voice(sp.ordinalKey(), sp.id, 0.5f, 0.3f, if (sp.move == Move.HOVER || sp.move == Move.SWOOP || sp.move == Move.FLUTTER) 1f else 0f, 0, 10f)))
            println("varmints sound ${sp.id}: ${"%.4f".format(m)}")
            assertTrue(m < 0.06, "${sp.id}: $m")
        }
    }
    private fun Species.ordinalKey() = Varmints.SPECIES.indexOf(this).toLong()
}
