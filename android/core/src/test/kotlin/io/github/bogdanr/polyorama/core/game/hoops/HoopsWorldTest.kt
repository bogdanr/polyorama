package io.github.bogdanr.polyorama.core.game.hoops

import io.github.bogdanr.polyorama.core.game.hoops.HoopsDiary.Stat
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Drill
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Line
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoopsWorldTest {
    private fun HoopsWorld.run(s: Float, each: () -> Unit = {}) { var t = 0f; while (t < s) { each(); step(1 / 60f); t += 1 / 60f } }
    /** To the first moment of [d]'s play. */
    private fun at(d: Drill, diary: HoopsDiary = HoopsDiary(), h: Float = 1.4f): HoopsWorld {
        val w = HoopsWorld(diary); w.body(true, stature = h); w.run(1.2f); var k = 0
        // some are only in every other training: then one of those was done last
        while (w.drill != d) { w.skip(1); if (++k == 12) { val v = IntArray(Stat.entries.size) { -1 }; v[Stat.DRIVE.ordinal] = 1; diary.add(HoopsDiary.Entry(w.who, 0, 1, 1, v)); w.start() } }
        while (w.phase != Phase.PLAY) w.step(1 / 60f)
        w.sounds(); w.spoken(); return w
    }

    @Test fun `only the hand asked for counts, and he says so`() {
        val w = at(Drill.LEFT)
        repeat(5) { w.run(0.7f); w.bounce(1, 0.7f, 0.7f) }
        assertEquals(0, w.score); assertFalse(w.good); assertTrue(Line.W_LEFT in w.spoken())
        repeat(5) { w.run(0.7f); w.bounce(-1, 0.7f, 0.7f) }
        assertEquals(5, w.score); assertEquals(5, w.run); assertTrue(w.good)
    }

    @Test fun `a ball straight before them is from the hand asked for, unless it surely was the other`() {
        val w = at(Drill.LEFT)
        repeat(4) { w.run(0.7f); w.bounce(1, 0.7f, 0.7f, sure = false) }; assertEquals(4, w.score); assertEquals(-1, w.hand)
        w.run(0.7f); w.bounce(1, 0.7f, 0.7f); assertEquals(4, w.score); assertFalse(w.good)
    }

    @Test fun `who has to leave keeps what they did`() {
        val w = at(Drill.LEFT); repeat(9) { w.run(0.7f); w.bounce(-1, 0.7f, 0.7f) }
        while (w.drill == Drill.LEFT) w.step(1 / 60f)
        assertNull(w.left()); w.body(false); w.run(60f); assertEquals(Phase.WAIT, w.phase)
        val e = w.left()!!.single().first; assertTrue("${e.v[Stat.LEFT.ordinal]}", e.v[Stat.LEFT.ordinal] >= 9); assertEquals(0, e.who); assertNull(w.left())
    }

    @Test fun `low and high are told apart as the owner's were`() {
        val w = at(Drill.HEIGHT, h = 1.74f)
        for (x in listOf(0.31f to 0.37f, 0.36f to 0.43f, 0.34f to 0.40f, 0.49f to 0.40f)) { w.bounce(1, x.first, x.second); assertTrue("$x", w.lastLow) }
        for (x in listOf(0.54f to 0.70f, 0.82f to 0.71f, 0.57f to 0.80f, 0.63f to 0.64f)) { w.bounce(1, x.first, x.second); assertFalse("$x", w.lastLow) }
    }

    @Test fun `a change of hand counts, the same hand does not`() {
        val w = at(Drill.CHANGE)
        var h = 1; repeat(6) { w.run(0.6f); h = -h; w.bounce(h, 0.5f, 0.6f) }
        assertEquals(6, w.score)
        repeat(6) { w.run(0.6f); w.bounce(h, 0.5f, 0.6f) }
        assertEquals(6, w.score); assertTrue(Line.W_CHANGE in w.spoken())
    }

    @Test fun `a whole training ends in a card, and the next one races it`() {
        val d = HoopsDiary(); val w = HoopsWorld(d, 3); val b = HoopsBot(w)
        var t = 0f; while (w.phase != Phase.CARD && t < 700f) { b.step(1 / 60f); t += 1 / 60f }
        assertEquals("after $t s", Phase.CARD, w.phase); assertTrue("$t s", t < 600f)
        assertTrue(w.now.joinToString(), w.now.count { it < 0 } <= 3); assertTrue("${w.total}", w.total in 35..99)
        assertTrue("react ${w.now[Stat.REACT.ordinal]}", w.now[Stat.REACT.ordinal] in 300..2500)
        val e = w.entry()!!; assertEquals(0, e.who); d.add(e); d.met(0, w.stature)
        w.start(); assertEquals("the weak hand first", Drill.LEFT, w.drill); assertTrue(w.hasRecord); assertEquals(e.v[Stat.LEFT.ordinal], w.bestYet); assertEquals(e.v[Stat.LEFT.ordinal], w.lastTime); assertTrue("${w.goal}", w.goal > w.bestYet)
        val r = HoopsDiary.read(d.write()); assertEquals(e.v.toList(), r.entries[0].v.toList()); assertEquals(1.42f, r.height[0], 0.01f)
    }

    @Test fun `nobody there stops the clock`() {
        val w = at(Drill.RIGHT); w.run(2f); w.body(false); w.run(3f); val l = w.left; w.run(4f); assertEquals(l, w.left, 0.01f)
        w.run(30f); assertEquals(Phase.WAIT, w.phase)
    }

    /** Somebody at [turn] who dribbles with the hand [side], seen for [s] seconds. */
    private fun dribbler(turn: Float, side: Int, flips: Boolean = false, f: Double = 0.25): HoopsSense {
        val w = HoopsWorld(HoopsDiary()); val s = HoopsSense(w); val a = Math.toRadians(turn.toDouble()); var t = 0L; var now = 0f
        while (t < 12_000) {
            // turns there in the first two seconds
            val q = (t / 2000.0).coerceAtMost(1.0) * a; val u = (t % 700) / 700.0; val y = 0.11 + 0.7 * 4 * (u - 0.5) * (u - 0.5)
            val r = 0.32 * side
            val dx = f * Math.sin(q) + r * Math.cos(q); val dw = f * Math.cos(q) - r * Math.sin(q)
            val yaw = Math.toDegrees(q).toFloat() + if (flips && t / 900 % 2 == 1L) 180f else 0f
            s.step(t, listOf(HoopsSense.Body(1, 0.1f, 1.6f, 1.74f, 1.7f, yaw)), if (t > 1200) listOf(HoopsSense.Ball((0.1 + dx).toFloat(), y.toFloat(), (1.6 - dw).toFloat())) else emptyList())
            w.step(0.033f); now += 0.033f; t += 33
        }
        return s
    }

    @Test fun `the hand is the player's own, however they stand`() {
        for (turn in listOf(0f, 40f, 75f, 100f, -40f, -75f)) for (side in listOf(1, -1)) for (flips in listOf(false, true)) {
            val s = dribbler(turn, side, flips); val share = s.lefts / s.bounces.toFloat()
            assertTrue("$turn $side $flips: ${s.bounces} bounces, ${s.lefts} left, turn ${s.turn}", s.bounces > 11 && if (side < 0) share > 0.85f else share < 0.15f)
        }
    }

    @Test fun `nobody is turned with their back to the coach by a ball a little behind them`() {
        for (side in listOf(-1, 1)) dribbler(20f, side, f = -0.2).let { assertTrue("${it.turn}", Math.abs(it.turn - 20f) < 12f) }
    }

    @Test fun `a crossover is seen by its way over the floor, though the body hides the hands`() {
        for (turn in listOf(0f, 40f, -40f)) {
            val w = at(Drill.CHANGE); val s = HoopsSense(w); val a = Math.toRadians(turn.toDouble()); var t = 0L; var made = 0
            while (t < 14_000) {
                val n = (t / 700).toInt(); val u = (t % 700) / 700.0; val y = 0.11 + 0.7 * 4 * (u - 0.5) * (u - 0.5)
                val from = if (n % 2 == 0) 0.32 else -0.32; val r = from * (1 - 2 * u); val f = 0.4
                val yaw = turn + 25f * Math.sin(Math.PI * t / 700).toFloat()
                val dx = f * Math.sin(a) + r * Math.cos(a); val dw = f * Math.cos(a) - r * Math.sin(a)
                // the arms hide it over the knee
                s.step(t, listOf(HoopsSense.Body(1, 0.1f, 1.6f, 1.74f, 1.6f, yaw)), if (t > 2100 && y < 0.45) listOf(HoopsSense.Ball((0.1 + dx).toFloat(), y.toFloat(), (1.6 - dw).toFloat())) else emptyList())
                if (t > 2100 && (t + 33) / 700 > t / 700) made++
                w.step(0.033f); t += 33
            }
            assertTrue("$turn: ${w.score} of $made, ${s.passes} seen", w.score in made - 3..made + 1)
        }
        assertTrue(dribbler(20f, 1).passes == 0)
    }

    @Test fun `it gets harder with what the player does, and lets go when it is too hard`() {
        val d = HoopsDiary(); val v = IntArray(Stat.entries.size) { -1 }; v[Stat.RIGHT.ordinal] = 30
        assertEquals(1, d.level(0, Stat.RIGHT)); repeat(3) { d.add(HoopsDiary.Entry(0, 1, 100, 100, v)) }; d.met(0, 1.4f)
        assertEquals(3, d.level(0, Stat.RIGHT)); assertEquals(33, d.aim(0, Stat.RIGHT))
        val w = at(Drill.RIGHT, d); assertEquals(3, w.level); assertEquals(30, w.lastTime)
        repeat(15) { w.run(0.7f); w.bounce(1, 0.7f, 0.7f) }
        assertTrue(w.lowToo); val n = w.score; assertTrue(Line.LOW_TOO in w.spoken())
        repeat(3) { w.run(0.7f); w.bounce(1, 0.7f, 0.7f) }
        assertTrue("$n ${w.score}", w.score <= n + 2)
        repeat(6) { w.run(0.4f); w.bounce(1, 0.7f, 0.7f) }
        assertFalse(w.lowToo); assertTrue(w.score > n)
    }

    @Test fun `every grown-up has a place, and numbers are said in words`() {
        val d = HoopsDiary(); assertEquals(2, d.who(1.74f)); d.met(2, 1.74f); assertEquals(2, d.who(1.72f)); assertEquals(3, d.who(1.66f)); d.met(3, 1.66f); assertEquals(3, d.who(1.67f)); assertEquals(2, d.who(1.76f))
        assertEquals("treizeci și unu", HoopsWords.number(31)); assertEquals("o sută doisprezece", HoopsWords.number(112))
    }

    @Test fun `who has no ball is left alone, and a ball starts it`() {
        val sits = HoopsWorld(HoopsDiary()); sits.body(true, low = 1f, stature = 1.6f); sits.run(8f); assertEquals(Phase.WAIT, sits.phase)
        val w = at(Drill.RIGHT); w.run(17f); assertEquals(Phase.WAIT, w.phase); w.spoken()
        w.run(60f); assertEquals(Phase.WAIT, w.phase); assertTrue(w.spoken().isEmpty())
        w.bounce(1, 0.7f, 0f); w.bounce(1, 0.7f, 0.7f); assertEquals(Phase.SHOW, w.phase)
    }

    @Test fun `he says what to follow at first, then only shows it, and every jump is told`() {
        val w = at(Drill.EYES); val aloud = ArrayList<Line>(); val seen = HashSet<Line>()
        repeat(60) { w.run(0.6f) { if (w.want != null) w.line?.let { seen += it } }; w.bounce(1, 0.7f, 0.6f); aloud += w.spoken() }
        val told = setOf(Line.W_CHANGE, Line.D_LOW, Line.D_HIGH)
        assertEquals("$aloud", 2, aloud.count { it in told }); assertTrue("$seen", Line.W_CHANGE in seen)
        val j = at(Drill.JUMP); j.jump(0.30f); j.run(2f); j.jump(0.18f); assertEquals(listOf(Line.JUMPED, Line.JUMPED), j.spoken())
        assertEquals("optsprezece centimetri!", HoopsWords.text("{cm} cm!", j, emptyArray(), true)); assertEquals("18 cm!", HoopsWords.text("{cm} cm!", j, emptyArray(), false))
        assertEquals("treizeci și patru de centimetri", HoopsWords.centimetres(34)); assertEquals(30, j.score)
    }

    @Test fun `a match - past two defenders and a jump at the hoop, and who waits loses the ball`() {
        val w = at(Drill.MATCH); val m = w.match
        w.run(1f); assertEquals(HoopsWorld.Want.CHANGE, w.want); w.bounce(w.hand, 0.7f, 0.7f); assertEquals(0, m.foe); w.bounce(-w.hand, 0.7f, 0.7f)
        w.run(1.6f); assertEquals(HoopsWorld.Want.LOW, w.want); w.bounce(w.hand, 0.25f, 0.4f); w.run(0.4f); w.bounce(w.hand, 0.25f, 0.4f)
        w.run(1.6f); assertEquals(HoopsWorld.Want.JUMP, w.want); w.takeoff(0.25f); w.run(0.5f); assertEquals(0, m.us); w.run(0.8f); assertEquals(2, m.us); assertEquals(2, w.score); assertEquals(0, m.them)
        repeat(14) { w.run(0.6f); w.bounce(w.hand, 0.9f, 0.6f) }
        assertEquals(2, m.them); w.spoken().let { l -> assertTrue("$l", Line.STOLEN in l && Line.M_LOW in l && Line.M_CHANGE in l) }
        val a = m.allow; repeat(200) { if (w.phase == Phase.PLAY) { w.run(0.6f); w.bounce(w.hand, 0.9f, 0.6f) } }
        assertEquals(Phase.DONE, w.phase); assertTrue(m.allow > a); assertEquals(2, w.now[Stat.MATCH.ordinal])
    }

    @Test fun `the first time at each defender takes as long as it takes`() {
        val w = at(Drill.MATCH); w.run(12f); assertEquals(0, w.match.them); assertEquals(HoopsWorld.Want.CHANGE, w.want); assertTrue(Line.W_STILL in w.spoken())
    }

    @Test fun `between the legs is taught in four parts to who cannot, and the clock waits for a lost ball`() {
        val w = HoopsWorld(HoopsDiary()); w.body(true, stature = 1.4f); w.run(1.2f); while (w.drill != Drill.LEGS) w.skip(1)
        assertTrue(w.lesson); w.spoken(); val said = ArrayList<Line>(); var s = 0f; val a = w.live; while (w.phase == Phase.SHOW && s < 60f) { if (s > 5f) { a.at = w.t; a.footF[0] = -0.1f; a.footF[1] = 0.1f }; w.step(1 / 60f); s += 1 / 60f; said += w.spoken() }
        assertEquals(listOf(Line.L1, Line.L2, Line.L3, Line.L4), said.filter { it in Line.L1..Line.L4 } .let { listOf(Line.L1) + it.filter { x -> x != Line.L1 } }); assertTrue("$s", s in 15f..26f)
        while (w.phase != Phase.PLAY) w.step(1 / 60f); w.run(2f); val l = w.left
        w.body(true, stature = 1.4f, ax = 1.2f); w.run(5f); assertEquals(l, w.left, 0.05f); w.body(true, stature = 1.4f, ax = 0f); w.run(2f); assertTrue(w.left < l - 1.5f)
        val d = HoopsDiary(); val v = IntArray(Stat.entries.size) { -1 }; v[Stat.LEGS.ordinal] = 16; d.add(HoopsDiary.Entry(0, 1, 100, 100, v)); d.met(0, 1.4f); assertFalse(at(Drill.LEGS, d).lesson)
    }

    /** Walks between two places, [period] s there and back, bouncing the ball or [holds] it. */
    private fun walker(w: HoopsWorld, s: HoopsSense, secs: Float, holds: Boolean) {
        val t0 = 100_000L; var t = t0
        while (t < t0 + secs * 1000) {
            val x = 0.66f * Math.sin((t - t0) / 1000.0 * 1.4).toFloat(); val u = (t % 600) / 600.0; val y = 0.11 + 0.65 * 4 * (u - 0.5) * (u - 0.5)
            s.step(t, listOf(HoopsSense.Body(1, x, 1.6f, 1.4f, 1.36f, 0f)), if (holds && t > t0 + 1500) emptyList() else listOf(HoopsSense.Ball(x + 0.3f, y.toFloat(), 1.35f)))
            w.step(0.033f); t += 33
        }
    }

    @Test fun `driving the ball counts at every cone, walking with it in the hands is whistled`() {
        val w = at(Drill.DRIVE); val s = HoopsSense(w); walker(w, s, 14f, false); assertTrue("${w.score}", w.score in 4..7); assertEquals(0, s.travels)
        val h = at(Drill.DRIVE); val z = HoopsSense(h); walker(h, z, 14f, true); assertTrue("${h.score}", h.score <= 1); assertTrue(z.travels >= 1); assertTrue(Line.TRAVEL in h.spoken())
    }

    /** Steps round the left foot, or walks; the camera sees the two feet, now one first and now the other. */
    private fun turner(walks: Boolean): Pair<HoopsWorld, HoopsSense> {
        val w = at(Drill.PIVOT); val s = HoopsSense(w); var t = 100_000L; val t0 = t
        while (t < t0 + 11_000) {
            val c = (t - t0) / 1000.0 - 2; val k = Math.floor(c).toInt(); val e = ((c - k) / 0.4).coerceIn(0.0, 1.0)
            val seq = doubleArrayOf(0.0, 75.0, 0.0, -75.0); val a = if (k < 0) 0.0 else seq[k % 4] + (seq[(k + 1) % 4] - seq[k % 4]) * e
            val wx = if (walks && k > 2) (c - 3) * 0.5 else 0.0
            val l = floatArrayOf((-0.1 + wx).toFloat(), 0.16f, 1.6f); val r = floatArrayOf((-0.1 + wx + 0.34 * Math.cos(Math.toRadians(a))).toFloat(), 0.16f, (1.6 - 0.34 * Math.sin(Math.toRadians(a))).toFloat())
            val f = if (t / 700 % 2 == 0L) l + r else r + l
            s.step(t, listOf(HoopsSense.Body(1, (0.05 + wx).toFloat(), 1.6f, 1.4f, 1.3f, 0f, floatArrayOf(0.05f, 1.3f, 1.6f, 0.05f, 0.8f, 1.6f) + f)), emptyList()); w.step(0.033f); t += 33
        }
        return w to s
    }

    @Test fun `a pivot is a step round the foot that stays`() {
        turner(false).let { (w, s) -> assertTrue("${s.pivots}", s.pivots in 7..9); assertEquals(s.pivots, w.score); assertFalse(Line.FOOT in w.spoken()) }
        turner(true).let { (w, s) -> assertTrue("${s.pivots}", s.pivots <= 5); assertTrue(Line.FOOT in w.spoken()) }
    }

    @Test fun `the two sets take turns, for each player on their own`() {
        val d = HoopsDiary(); d.met(0, 1.42f); d.met(1, 1.2f)
        for (n in 0..3) for (h in listOf(1.42f, 1.2f)) {
            val w = HoopsWorld(d, 3 + n); val b = HoopsBot(w, height = h); var t = 0f; val did = LinkedHashSet<Drill>()
            while (w.phase != Phase.CARD && t < 700f) { b.step(1 / 60f); t += 1 / 60f; if (w.phase == Phase.PLAY && did.size < 8) did += w.drill }
            assertEquals("$n $h", HoopsWorld.PLANS[n % 2], did.toList()); assertEquals(Phase.CARD, w.phase); assertTrue("$t", t < 600f); d.add(w.entry()!!)
        }
    }

    @Test fun `the ball is kept from who wants it by the far hand`() {
        val w = at(Drill.SHIELD); assertEquals(-1, w.foeSide)
        repeat(8) { w.run(0.6f); w.bounce(1, 0.6f, 0.6f) }; assertEquals(8, w.score); assertEquals(1, w.foeSide); assertTrue(Line.FROM_RIGHT in w.spoken())
        // time to change hands, then it is told
        w.run(0.6f); w.bounce(1, 0.6f, 0.6f); assertTrue(w.good); repeat(4) { w.run(0.6f); w.bounce(1, 0.6f, 0.6f) }
        assertFalse(w.good); assertEquals(8, w.score); w.run(0.6f); w.bounce(-1, 0.6f, 0.6f); assertEquals(9, w.score)
    }

    @Test fun `a stop is no bounce and no step, then once round the foot`() {
        /** Drives, and at the call [stops] or goes on. */
        fun drive(stops: Boolean, turns: Boolean): Pair<HoopsWorld, List<Line>> {
            val w = at(Drill.STOP); var a = 0f; var c = 0f; val said = ArrayList<Line>(); var t = 0f
            while (t < 16f) {
                val hold = stops && w.halt != HoopsWorld.Halt.RUN; if (!hold) { a += 1 / 60f; c += 1 / 60f }
                w.body(true, stature = 1.4f, ax = 0.6f * Math.sin(a * 1.5).toFloat()); if (c > 0.6f) { c = 0f; w.bounce(1, 0.6f, 0.6f) }
                if (turns && w.halt == HoopsWorld.Halt.TURN && w.haltAge > 1f) w.pivoted()
                w.step(1 / 60f); t += 1 / 60f; said += w.spoken()
            }
            return w to said
        }
        drive(true, true).let { (w, l) -> assertTrue("${w.score} $l", w.score in 4..8 && Line.STOP in l && Line.TURN in l && Line.W_STOP !in l) }
        drive(true, false).let { (w, _) -> assertTrue("${w.score}", w.score in 1..3) }
        drive(false, true).let { (w, l) -> assertEquals(0, w.score); assertTrue("$l", Line.W_STOP in l) }
        // who stands still with the ball is not stopped, only told to go
        val w = at(Drill.STOP); repeat(16) { w.run(0.6f); w.bounce(1, 0.6f, 0.6f) }; w.spoken().let { l -> assertTrue("$l", Line.STOP !in l && Line.W_DRIVE in l) }
    }

    @Test fun `the player picks one more by a step to the side`() {
        for ((step, k) in listOf(0f to 1, -0.4f to 0, 0.4f to 2)) {
            val w = at(Drill.JUMP); w.skip(1); assertEquals(Phase.PICK, w.phase); assertEquals(3, w.options.toSet().size); val o = w.options[k]
            w.run(1f); w.body(true, stature = 1.4f, ax = step); w.run(9f) ; assertEquals("$step", o, w.drill); assertTrue(w.phase != Phase.PICK)
        }
    }

    @Test fun `two who pass are a team - turns, one count, a line each in the diary`() {
        val d = HoopsDiary(); val w = HoopsWorld(d, 3); val b = HoopsBot(w, height = 1.42f, mate = 1.2f); var t = 0f; var passes = 0; var was = 0; var sum = false
        while (w.phase != Phase.CARD && t < 900f) { b.step(1 / 60f); t += 1 / 60f; if (w.at != was) { was = w.at; passes++ }; if (w.team && w.drill == Drill.RIGHT && w.phase == Phase.DONE) sum = w.score == w.mates[0].got + w.mates[1].got && w.mates.all { it.got > 0 } }
        assertTrue("$t", w.phase == Phase.CARD && w.team && sum); assertTrue("$passes", passes >= 9)
        assertEquals(listOf(0, 1), w.entries().map { it.first.who }.sorted()); assertTrue(w.entries().all { it.first.v.count { v -> v >= 0 } >= 7 })
        assertEquals(1.42f, w.entries().first { it.first.who == 0 }.second, 0.01f)
    }

    /** Two before the camera, 1.1 m apart; the ball bounces at the one [has] says. */
    private fun two(w: HoopsWorld, s: HoopsSense, from: Long, to: Long, has: (Long) -> Int) {
        var t = from
        while (t < to) {
            val u = (t % 700) / 700.0; val y = 0.11 + 0.7 * 4 * (u - 0.5) * (u - 0.5); val x = if (has(t) == 0) -0.55f else 0.55f
            s.step(t, listOf(HoopsSense.Body(1, -0.55f, 1.6f, 1.42f, 1.36f, 0f), HoopsSense.Body(2, 0.55f, 1.6f, 1.2f, 1.14f, 0f)), listOf(HoopsSense.Ball(x + 0.3f, y.toFloat(), 1.35f)))
            w.step(0.033f); t += 33
        }
    }

    @Test fun `whoever dribbles is the player, and a mate only looking on is not`() {
        val w = HoopsWorld(HoopsDiary()); val s = HoopsSense(w)
        two(w, s, 0, 15_000) { 0 }; assertFalse(w.team); assertEquals(0, s.swaps); assertEquals(1.42f, w.stature, 0.01f); assertTrue(w.mateHere)
        two(w, s, 15_015, 21_000) { 1 }; assertTrue(w.team); assertEquals(1, s.swaps); assertEquals(1.2f, w.stature, 0.01f); assertEquals(1, w.who)
        two(w, s, 21_000, 26_000) { 0 }; assertEquals(0, w.who); assertEquals(2, s.swaps)
    }

    @Test fun `the bell climbs, and the place grows and never shrinks`() {
        val j = at(Drill.JUMP); val h = j.bell; j.jump((h - 1) / 100f); assertEquals(h, j.bell); j.jump(h / 100f); assertEquals(h + 2, j.bell)
        val d = HoopsDiary(); assertEquals(0, d.place(0)); val v = IntArray(Stat.entries.size) { -1 }; v[Stat.RIGHT.ordinal] = 40; v[Stat.JUMP.ordinal] = 40
        repeat(4) { d.add(HoopsDiary.Entry(0, 1, 100, 100, v)) }; val p = d.place(0); assertTrue("$p", p in 1..3)
        repeat(3) { d.add(HoopsDiary.Entry(0, 1, 100, 100, IntArray(Stat.entries.size) { 1 })) }; assertTrue(d.place(0) >= p); assertEquals(d.place(0), HoopsDiary.read(d.write()).place(0))
    }

    @Test fun `players are known by height`() {
        val d = HoopsDiary(); assertEquals(0, d.who(1.3f)); d.met(0, 1.3f)
        assertEquals(0, d.who(1.33f)); assertEquals(1, d.who(1.1f)); assertEquals(2, d.who(1.73f))
        // the smaller came first and alone: the taller takes the first place
        assertEquals(0, d.who(1.52f)); assertEquals(1.3f, d.height[1], 0.001f); assertNull(d.best(0, Stat.JUMP))
        assertEquals(700, HoopsDiary().apply { for (v in listOf(900, 700, 800)) add(HoopsDiary.Entry(0, 1, 1, 1, IntArray(Stat.entries.size) { -1 }.also { it[Stat.REACT.ordinal] = v })) }.best(0, Stat.REACT))
    }
}
