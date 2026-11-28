package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.PaceAnchor
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimeMachineTest {
    private val def = Scenes.TIMEMACHINE
    private val tm = TimeMachine
    private fun params(era: TimeMachine.Era, journey: Int = 0) = def.defaults().toMutableList().also {
        it[def.index(tm.DESTINATION)] = era.ordinal; it[def.index(tm.JOURNEY)] = journey
    }
    private fun started(era: TimeMachine.Era, t0: Long = 10_000L) =
        Nav.startScene(UiState(), 0, def, params(era), 7L, t0)
    private fun UiState.trip() = tm.trip(def, params, sceneT0, pace)

    @Test fun `the scene is in the catalogue with at most seven settings and a home to start from`() {
        assertEquals(def, Scenes.byId("timemachine"))
        assertTrue(def.settings.size <= 7)
        assertEquals(tm.KEYS, def.settings[0].options)
        assertEquals("home", tm.ERAS[tm.HOME].key)
        assertEquals(tm.ERAS.sortedBy { if (it == TimeMachine.Era.HOME) 2026 else it.year }, tm.ERAS)
    }

    @Test fun `starting the scene is a trip from home, and starting it at home is no trip`() {
        val t = started(TimeMachine.Era.DINOSAURS).trip()
        assertEquals(tm.HOME, t.from)
        assertEquals(TimeMachine.Era.DINOSAURS.ordinal, t.to)
        assertEquals(10_000L, t.startMs)
        assertEquals(-1, t.dir)
        assertTrue(started(TimeMachine.Era.HOME).trip().still)
        assertEquals(1, started(TimeMachine.Era.FUTURE).trip().dir)
    }

    @Test fun `a new destination after the arrival starts a trip from where the machine is`() {
        val s = started(TimeMachine.Era.DINOSAURS)
        val later = s.sceneT0 + 120_000
        val t = Nav.sceneParams(s, 0, def, params(TimeMachine.Era.CASTLE), later).trip()
        assertEquals(TimeMachine.Era.DINOSAURS.ordinal, t.from)
        assertEquals(TimeMachine.Era.CASTLE.ordinal, t.to)
        assertEquals(later, t.startMs)
        assertTrue(!t.flying)
        assertEquals(1, t.dir)
    }

    @Test fun `starting the time machine again while it runs is a trip, home included`() {
        // owner 2026-11-27: "Întoarcerea acasă nu face călătoria prin timp" (Home was picked as a new start)
        val s = started(TimeMachine.Era.CASTLE)
        val later = s.sceneT0 + 300_000
        val again = Nav.startScene(s, 0, def, params(TimeMachine.Era.HOME), 99L, later)
        val t = again.trip()
        assertEquals(TimeMachine.Era.CASTLE.ordinal, t.from)
        assertEquals(tm.HOME, t.to)
        assertTrue(!t.still)
        assertEquals(s.sceneT0, again.sceneT0)
        assertEquals(s.seed, again.seed)
        assertTrue(tm.at(t, tm.LAUNCH_S + 3.0, 2026).tunnel > 0.9)
        // a different scene before it: a fresh start, from home
        val other = Nav.startScene(s, 0, Scenes.SOLIDS, Scenes.SOLIDS.defaults(), 5L, later)
        assertTrue(Nav.startScene(other, 0, def, params(TimeMachine.Era.HOME), 6L, later + 1000).trip().still)
    }

    @Test fun `the dial can be turned while the machine counts down, the trip stays`() {
        val s = started(TimeMachine.Era.DINOSAURS)
        val a = Nav.sceneParams(s, 0, def, params(TimeMachine.Era.ICE), s.sceneT0 + 1_500)
        val b = Nav.sceneParams(a, 0, def, params(TimeMachine.Era.EGYPT), s.sceneT0 + 5_000)
        assertEquals(TimeMachine.Trip(tm.HOME, TimeMachine.Era.EGYPT.ordinal, s.sceneT0, tm.FLIGHTS[0], false), b.trip())
        // and the same during a later trip's countdown: it still leaves from where it stood
        val there = Nav.sceneParams(s, 0, def, params(TimeMachine.Era.CASTLE), s.sceneT0 + 200_000)
        val redial = Nav.sceneParams(there, 0, def, params(TimeMachine.Era.FUTURE), s.sceneT0 + 202_000)
        assertEquals(TimeMachine.Era.DINOSAURS.ordinal, redial.trip().from)
        assertEquals(s.sceneT0 + 200_000, redial.trip().startMs)
        assertEquals(TimeMachine.Era.FUTURE.ordinal, redial.trip().to)
    }

    @Test fun `a new destination in mid flight turns the machine without a second countdown`() {
        val s = started(TimeMachine.Era.DINOSAURS)
        val mid = s.sceneT0 + 12_000
        val t = Nav.sceneParams(s, 0, def, params(TimeMachine.Era.FUTURE), mid).trip()
        assertTrue(t.flying)
        assertEquals(mid, t.startMs)
        assertEquals(0.0, t.launchS)
        assertEquals(tm.REROUTE_S, t.arriveS)
        val f = tm.at(t, 0.0, 2026)
        assertEquals(0, f.count)
        assertEquals(1.0, f.tunnel, 1e-9)
        assertEquals(0.0, f.fromWorld, 1e-9)
    }

    @Test fun `the anchor survives the wire and a scene start clears it`() {
        val s = Nav.sceneParams(started(TimeMachine.Era.ICE), 0, def, params(TimeMachine.Era.EGYPT), 500_000)
        val back = io.github.bogdanr.polyorama.core.remote.MsgCodec.decode(
            io.github.bogdanr.polyorama.core.remote.MsgCodec.encode(io.github.bogdanr.polyorama.core.remote.Msg.StateMsg(1, s)))
        assertEquals(s.pace, (back as io.github.bogdanr.polyorama.core.remote.Msg.StateMsg).state.pace)
        // a start after another scene clears it (a start while the machine runs is a trip: see below)
        val other = Nav.startScene(s, 0, Scenes.SOLIDS, Scenes.SOLIDS.defaults(), 5L, 550_000)
        assertEquals(PaceAnchor(), Nav.startScene(other, 0, def, params(TimeMachine.Era.ICE), 1L, 600_000).pace)
    }

    @Test fun `the trip goes countdown, launch, flight, arrival, and nothing jumps`() {
        val t = started(TimeMachine.Era.DINOSAURS).trip()
        val arrive = t.arriveS
        assertEquals(tm.LAUNCH_S + tm.FLIGHTS[0], arrive, 1e-9)
        // the numerals: 3, 2, 1, each for its second, then none
        assertEquals(0, tm.at(t, 0.5, 2026).count)
        assertEquals(listOf(3, 2, 1), listOf(0.2, 1.2, 2.2).map { tm.at(t, tm.ARM_S + it, 2026).count })
        assertEquals(0, tm.at(t, tm.LAUNCH_S + 0.01, 2026).count)
        // home is on the walls before, the tunnel in between, the new world after
        assertTrue(tm.at(t, 0.0, 2026).fromWorld > 0.99 && tm.at(t, 0.0, 2026).tunnel == 0.0)
        val mid = tm.at(t, tm.LAUNCH_S + 4.0, 2026)
        assertTrue(mid.tunnel > 0.99 && mid.fromWorld == 0.0 && mid.toWorld == 0.0 && mid.speed > 0.99)
        val end = tm.at(t, arrive + 30, 2026)
        assertTrue(end.toWorld == 1.0 && end.tunnel == 0.0 && end.settle == 1.0 && end.title == 0.0 && end.core == 0.0)
        assertTrue(tm.at(t, arrive + 4, 2026).title > 0.99)
        // every value moves in small steps from frame to frame (30 fps): no pops, no flashes
        var prev = tm.at(t, 0.0, 2026)
        var s = 1.0 / 30
        while (s < arrive + 20) {
            val f = tm.at(t, s, 2026)
            for ((name, a, b) in listOf(
                Triple("fromWorld", prev.fromWorld, f.fromWorld), Triple("toWorld", prev.toWorld, f.toWorld),
                Triple("tunnel", prev.tunnel, f.tunnel), Triple("core", prev.core, f.core), Triple("speed", prev.speed, f.speed),
                Triple("settle", prev.settle, f.settle), Triple("title", prev.title, f.title), Triple("card", prev.card, f.card),
                Triple("counter", prev.counter, f.counter), Triple("shake", prev.shake, f.shake),
            )) assertTrue(abs(a - b) < 0.12, "$name jumps at $s: $a -> $b")
            // the tunnel never runs backwards
            val d = (f.travel - prev.travel + tm.TRAVEL_WRAP) % tm.TRAVEL_WRAP
            assertTrue(d >= 0 && d < tm.CRUISE / 30 * 1.05, "travel at $s: $d")
            prev = f
            s += 1.0 / 30
        }
        // the light of the arrival takes its time: at least a second to come and one to go (no flash)
        val rise = generateSequence(arrive - 3) { it + 0.01 }.takeWhile { it < arrive + 5 }.filter { tm.at(t, it, 2026).core in 0.05..0.95 }.toList()
        assertTrue(rise.size * 0.01 > 2.0)
    }

    @Test fun `the counter runs from today to the destination, always the same way, faster and faster`() {
        val t = started(TimeMachine.Era.DINOSAURS).trip()
        assertEquals(0.0, tm.at(t, tm.LAUNCH_S, 2026).ago, 1e-9)
        assertEquals(66_000_000.0, tm.at(t, t.arriveS, 2026).ago, 1e-6)
        var prev = -1.0
        var s = tm.LAUNCH_S
        while (s < t.arriveS) { val a = tm.at(t, s, 2026).ago; assertTrue(a >= prev); prev = a; s += 0.05 }
        // into the future the number is negative, and a trip across today passes zero
        val f = Nav.sceneParams(started(TimeMachine.Era.CASTLE), 0, def, params(TimeMachine.Era.FUTURE), 900_000).trip()
        assertEquals(676.0, tm.at(f, 0.0, 2026).ago, 1e-9)
        assertEquals(-324.0, tm.at(f, f.arriveS + 1, 2026).ago, 1e-9)
    }

    @Test fun `the long journey starts at a year a second, speeds up, takes 2 to 5 minutes`() {
        // owner 2026-11-27: one year per second at first, ever faster; 200 years >= 2 min, the dinosaurs <= 5 min
        assertTrue(tm.longFlight(200.0) >= 120.0)
        assertTrue(tm.longFlight(66_000_000.0) <= 300.0)
        assertEquals(1.0, tm.longYears(1.0, 1e6), 0.01)
        var last = 0.0; var lastRate = 0.0
        for (k in 1..2600) {
            val u = k * 0.1
            val y = tm.longYears(u, 66_000_000.0)
            val rate = (y - last) / 0.1
            assertTrue(y >= last && rate >= lastRate - 1e-6, "at $u s: $y years")
            last = y; lastRate = rate
        }
        val year = 2026
        for (era in TimeMachine.ERAS) if (era != TimeMachine.Era.HOME) {
            val trip = tm.trip(def, params(era, tm.LONG), 0L, PaceAnchor(), year)
            // (a trip of under 200 years, to 1930, is shorter: a year a second at first, then faster)
            val least = if (abs(era.ago(year)) < 200) 60.0 else 120.0
            assertTrue(trip.long && trip.flightS in least..300.0, "${era.key}: ${trip.flightS} s")
            // the counter goes from today to the destination and never back; the tunnel never runs back
            var ago = 0.0; var tr = 0.0
            var u = -1.0
            while (u < trip.flightS + 3) {
                val f = tm.at(trip, trip.launchS + u, year)
                assertTrue(abs(f.ago) >= abs(ago) - 1e-6, "${era.key} at $u: ${f.ago}")
                val t = tm.travel(u, trip.flightS, false, true)
                assertTrue(t >= tr - 1e-9, "${era.key} travel at $u")
                assertTrue(tm.speed(u, trip.flightS, false, true) in 0.0..1.0)
                ago = f.ago; tr = t; u += 0.25
            }
            assertEquals(era.ago(year).toDouble(), tm.at(trip, trip.arriveS + 0.01, year).ago, 1.0)
            // the closed form agrees with the speed it integrates
            val a = 40.0; val h = 0.001
            assertEquals(tm.speed(a, trip.flightS, false, true) * tm.CRUISE, (tm.travel(a + h, trip.flightS, false, true) - tm.travel(a - h, trip.flightS, false, true)) / (2 * h), 1e-3)
        }
    }

    @Test fun `the long journey's narrator names what it passes, one line at a time`() {
        val year = 2026
        val castle = tm.trip(def, params(TimeMachine.Era.CASTLE, tm.LONG), 0L, PaceAnchor(), year)
        val lines = TimeMachineScript.lines(castle, "ro", year)
        for (y in listOf("Lună", "avion", "Columb")) assertTrue(lines.any { y in it.text }, y)
        assertTrue(lines.none { "Vikingii" in it.text })   // the year 1000 is beyond 1350
        for ((a, b) in lines.zipWithNext()) assertTrue(a.atS + TimeMachineScript.duration(a.text) <= b.atS + 0.01, "\"${a.text}\" runs into \"${b.text}\"")
        // the Moon landing is said as the counter passes 1969
        val moon = lines.first { "Lună" in it.text }
        assertEquals((year - 1969).toDouble(), tm.at(castle, moon.atS, year).ago, 1.0)
        val future = TimeMachineScript.lines(tm.trip(def, params(TimeMachine.Era.FUTURE, tm.LONG), 0L, PaceAnchor(), year), "en", year)
        assertTrue(future.any { "grown up" in it.text } && future.none { "Moon" in it.text && "walk" in it.text })
        for (l in lines + future) assertTrue(l.text in TimeMachineScript.all("ro") + TimeMachineScript.all("en"))
    }

    @Test fun `every world teaches at least ten things, one at a time, in a different order each round`() {
        for ((era, facts) in TimeMachineFacts.BY_ERA) {
            assertTrue(facts.size >= 10, era.key)
            for (f in facts) for (lang in listOf("ro", "en")) assertTrue(f.text(lang).length in 20..125, "${era.key}: ${f.text(lang)}")
            assertEquals(facts.size, facts.map { it.ro }.toSet().size)
        }
        val trip = tm.trip(def, params(TimeMachine.Era.EGYPT), 0L, PaceAnchor())
        val shown = TimeMachineFacts.between(trip, 7L, "ro", 0.0, 3600.0)
        // none before the world has arrived and been named; then relaxed: 30 s to 80 s apart, never two at once
        assertTrue(shown.first().atS >= trip.arriveS + 20)
        for ((a, b) in shown.zipWithNext()) {
            val gap = b.atS - a.atS
            assertTrue(gap in 30.0..81.0 && a.atS + a.lenS < b.atS, "gap $gap")
        }
        // every fact once in a round; the next round in another order
        val n = TimeMachineFacts.BY_ERA.getValue(TimeMachine.Era.EGYPT).size
        assertEquals((0 until n).toSet(), shown.take(n).map { it.index }.toSet())
        assertTrue(shown.take(n).map { it.index } != shown.drop(n).take(n).map { it.index })
        assertTrue(shown.zipWithNext().none { (a, b) -> a.index == b.index })
        // another visit, another order; the same on every wall
        val again = TimeMachineFacts.between(tm.trip(def, params(TimeMachine.Era.EGYPT), 0L, PaceAnchor(5_000L, 4L, 0)), 7L, "ro", 0.0, 900.0)
        assertTrue(again.map { it.index } != shown.take(again.size).map { it.index })
        assertEquals(shown.take(5).map { it.atS }, TimeMachineFacts.between(trip, 7L, "ro", 0.0, 3600.0).take(5).map { it.atS })
        // what is up at a moment is what the list says
        val third = shown[2]
        assertEquals(third.index, TimeMachineFacts.at(trip, 7L, "ro", third.atS + 1)!!.index)
    }

    @Test fun `the words say how far a time is, in Romanian and in English`() {
        assertEquals("acum 66 de milioane de ani", TimeWords.fromNow(66_000_000, "ro"))
        assertEquals("acum 20 000 de ani", TimeWords.fromNow(20_000, "ro"))
        assertEquals("acum 4 586 de ani", TimeWords.fromNow(4586, "ro"))
        assertEquals("acum 676 de ani", TimeWords.fromNow(676, "ro"))
        assertEquals("acum 115 ani", TimeWords.fromNow(115, "ro"))
        assertEquals("acum 1 an", TimeWords.fromNow(1, "ro"))
        assertEquals("astăzi", TimeWords.fromNow(0, "ro"))
        assertEquals("peste 324 de ani", TimeWords.fromNow(-324, "ro"))
        assertEquals("66 million years ago", TimeWords.fromNow(66_000_000, "en"))
        assertEquals("20,000 years ago", TimeWords.fromNow(20_000, "en"))
        assertEquals("today", TimeWords.fromNow(0, "en"))
        assertEquals("324 years from now", TimeWords.fromNow(-324, "en"))
        assertEquals("un milion de ani", TimeWords.years(1_000_000, "ro"))
        assertEquals("2 milioane de ani", TimeWords.years(2_000_000, "ro"))
    }

    @Test fun `the counter shows three leading figures, so its last digits never blur`() {
        assertEquals(87L, TimeWords.counterValue(87.3))
        assertEquals(3150L, TimeWords.counterValue(3154.0))
        assertEquals(12_400_000L, TimeWords.counterValue(12_449_000.0))
        assertEquals(324L, TimeWords.counterValue(-324.0))
    }
}

class TimeMachineSynthTest {
    private val def = Scenes.TIMEMACHINE

    @Test fun `the narrator has a line for every part of every trip, in both languages, and they do not run into each other`() {
        for (lang in listOf("ro", "en")) {
            assertEquals(TimeMachineScript.all(lang).size, TimeMachineScript.all(lang).toSet().size)
            for (era in TimeMachine.ERAS) {
                val p = def.defaults().toMutableList().also { it[0] = era.ordinal }
                val trip = TimeMachine.trip(def, p, 0L, PaceAnchor())
                val lines = TimeMachineScript.lines(trip, lang)
                assertTrue(lines.isNotEmpty() && lines.all { it.text in TimeMachineScript.all(lang) })
                // about 15 characters a second: a line is over before the next begins
                for ((a, b) in lines.zipWithNext()) assertTrue(a.atS + a.text.length / 17.0 <= b.atS + 0.6, "$lang ${era.key}: \"${a.text}\" runs into \"${b.text}\"")
            }
        }
    }

    @Test fun `a recording given to the synth is heard at its moment, once, and the rest steps back`() {
        val trip = TimeMachine.trip(def, def.defaults().toMutableList().also { it[0] = TimeMachine.HOME }, 0L, PaceAnchor())
        val synth = TimeMachineSynth()
        val buf = FloatArray(960)
        val tone = FloatArray(12_000) { (0.5 * kotlin.math.sin(it * 0.2)).toFloat() }   // half a second at 24 kHz
        synth.say("a", tone, 48_000L * 3)
        synth.say("a", tone, 48_000L * 5)                                                  // the same line again: ignored
        val loud = DoubleArray(8)
        for (b in 0 until 8 * 50) {
            synth.render(buf, 960, b * 960L, trip, 0L, 2026, 7L, 4.5, 9.0, 1.0, true)
            for (x in buf) loud[b / 50] += x * x.toDouble()
        }
        assertTrue(loud[3] > 20 * loud[2] && loud[3] > 20 * loud[5], loud.joinToString())
        assertTrue(!synth.saying("a"))
    }

    /** A whole ride and a minute of the world: it sounds, never clips, never clicks, and ends in silence when told to. */
    @Test fun `the ride sounds from the countdown to the world and never clips`() {
        val trip = TimeMachine.trip(def, def.defaults(), 0L, PaceAnchor())
        val synth = TimeMachineSynth()
        val block = 960
        val buf = FloatArray(block)
        val all = ArrayList<Float>()
        var peak = 0f
        var maxStep = 0f
        var prev = 0f
        var stepAt = 0L
        var n = 0L
        val seconds = 100
        val loud = DoubleArray(seconds)
        for (b in 0 until seconds * 50) {
            synth.render(buf, block, b.toLong() * block, trip, 0L, 2026, 7L, 4.5, 9.0, 1.0, true)
            var e = 0.0
            for (x in buf) {
                assertTrue(x.isFinite())
                peak = maxOf(peak, kotlin.math.abs(x))
                if (kotlin.math.abs(x - prev) > maxStep) { maxStep = kotlin.math.abs(x - prev); stepAt = n }
                prev = x; e += x * x; n++
                if (System.getProperty("tm.dump") != null) all += x
            }
            loud[b / 50] += e / block / 50
        }
        fun db(s: Int) = 10 * kotlin.math.log10(loud[s] + 1e-12)
        System.getProperty("tm.dump")?.let { dir ->
            // 16-bit mono WAV, to listen to on the host
            val f = java.io.File(dir, "ride.wav")
            val data = java.nio.ByteBuffer.allocate(44 + all.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            data.put("RIFF".toByteArray()).putInt(36 + all.size * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(48000).putInt(96000).putShort(2).putShort(16).put("data".toByteArray()).putInt(all.size * 2)
            for (x in all) data.putShort((x * 32767).toInt().toShort())
            f.writeBytes(data.array())
            println("TimeMachineSynth: ${f.path}; loudness by second (dB): " + (0 until seconds step 2).joinToString(" ") { "%.0f".format(db(it)) })
        }
        assertTrue(peak < 0.72f, "peak $peak")                 // the soft limiter's ceiling is 1 / 1.4
        assertTrue(maxStep < 0.5f, "a click: $maxStep at ${stepAt / 48000.0} s; loudness by second: " + loud.joinToString(" ") { "%.0f".format(10 * kotlin.math.log10(it + 1e-12)) })
        // the flight is the loudest part; the world after it is quiet but there (its usual second: now and then something calls or roars)
        val world = (40 until 95).map { db(it) }.sorted()[27]
        assertTrue(db(12) > world + 6, "flight ${db(12)} dB, world $world dB")
        assertTrue(world > -60 && world < -22, "world $world dB")
        assertTrue(db(5) > -60, "countdown ${db(5)} dB")
        // told to stop, it fades and falls silent
        for (b in 0 until 100) synth.render(buf, block, (seconds * 50L + b) * block, trip, 0L, 2026, 7L, 4.5, 9.0, 1.0, false)
        assertTrue(synth.silent)
    }
}
