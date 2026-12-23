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

    @Test fun `the scene is in the catalogue with at most seven settings, a home and a laboratory to start from`() {
        assertEquals(def, Scenes.byId("timemachine"))
        assertTrue(def.settings.size <= 7)
        assertEquals(tm.KEYS, def.settings[0].options)
        assertEquals("home", tm.ERAS[tm.HOME].key)
        // the times in the order of the years; the laboratory after them all, so no kept destination moved
        val times = tm.ERAS - TimeMachine.Era.LAB
        assertEquals(times.sortedBy { if (it == TimeMachine.Era.HOME) 2026 else it.year }, times)
        assertEquals(TimeMachine.Era.LAB, tm.ERAS.last())
        assertEquals(listOf("dinosaurs", "ice", "stone", "egypt", "castle", "interwar", "home", "future"), tm.KEYS.take(8))
        // the laboratory always tours and the subwoofer is the room's own business: a state that still has both loses only them
        assertEquals(listOf("destination", "journey", "lang"), def.settings.map { it.key })
        assertEquals(listOf(3, 1, 2), def.normalize(listOf(3, 1, 2, 4, 1)))
        assertTrue(def.dropped("mechanism") && def.dropped("subwoofer"))
    }

    @Test fun `starting the scene is a trip from the laboratory, and starting it in the laboratory is no trip`() {
        val t = started(TimeMachine.Era.DINOSAURS).trip()
        assertEquals(tm.LAB, t.from)
        assertEquals(TimeMachine.Era.DINOSAURS.ordinal, t.to)
        assertEquals(10_000L, t.startMs)
        assertEquals(-1, t.dir)
        assertTrue(started(TimeMachine.Era.LAB).trip().still)
        // the laboratory is today: the future is ahead of it, every other time behind
        assertEquals(1, started(TimeMachine.Era.FUTURE).trip().dir)
        assertEquals(-1, started(TimeMachine.Era.INTERWAR).trip().dir)
        // the machine winds up before it leaves (the laboratory's wheels spin up with it), smoothly
        assertEquals(0.0, tm.at(t, 0.0, 2026).charge, 1e-9)
        assertTrue(tm.at(t, tm.LAUNCH_S - 0.05, 2026).charge > 0.95)
        assertEquals(0.0, tm.at(t, tm.LAUNCH_S + 3, 2026).charge, 1e-9)
        var prev = 0.0
        var s = 0.0
        while (s < tm.LAUNCH_S + 3) { val c = tm.at(t, s, 2026).charge; assertTrue(abs(c - prev) < 0.05, "charge jumps at $s"); prev = c; s += 1.0 / 30 }
    }

    @Test fun `home and the laboratory are the same day, a few steps apart, no flight`() {
        val t = started(TimeMachine.Era.HOME).trip()
        assertTrue(t.walk && !t.still && !t.flying)
        assertEquals(tm.WALK_S, t.arriveS, 1e-9)
        // from a time far away the laboratory is a flight like home: the years run back to today
        val back = Nav.sceneParams(started(TimeMachine.Era.DINOSAURS), 0, def, params(TimeMachine.Era.LAB), 200_000L).trip()
        assertTrue(!back.walk && back.dir == 1)
        assertEquals(0.0, tm.at(back, back.arriveS, 2026).ago, 1e-6)
        // and from home it is a walk too, whenever it is asked for
        val s = Nav.sceneParams(started(TimeMachine.Era.HOME), 0, def, params(TimeMachine.Era.LAB), 300_000L)
        assertTrue(s.trip().walk)
        assertEquals(tm.HOME, s.trip().from)
        // no countdown, no tunnel, no counter; the one world goes dark and the other comes up, nothing jumps
        var prev = tm.at(t, 0.0, 2026)
        assertTrue(prev.fromWorld > 0.99)
        var x = 1.0 / 30
        while (x < 20) {
            val f = tm.at(t, x, 2026)
            assertTrue(f.tunnel == 0.0 && f.count == 0 && f.counter == 0.0 && f.charge == 0.0 && f.shake == 0.0)
            assertTrue(abs(f.fromWorld - prev.fromWorld) < 0.12 && abs(f.toWorld - prev.toWorld) < 0.12 && abs(f.title - prev.title) < 0.12, "jump at $x")
            assertTrue(f.fromWorld < 0.01 || f.toWorld < 0.01)
            prev = f
            x += 1.0 / 30
        }
        assertEquals(1.0, prev.toWorld, 1e-9)
        // nobody announces it: what the narrator says there comes with what happens there
        assertEquals(0, TimeMachineScript.lines(t, "ro").size)
    }

    @Test fun `the laboratory's tour goes round its mechanisms, three steps each`() {
        assertEquals(LabTour.STATIONS.size * LabTour.STEPS, LabTour.LESSONS.size)
        // every bench has its own place round the room, and none stands where the machine does
        val places = LabTour.STATIONS.map { it.at } + LabTour.MACHINE_AT
        for (a in places) for (b in places) if (a != b) assertTrue(minOf(abs(a - b), 1 - abs(a - b)) > 0.15)
        val trip = Nav.sceneParams(started(TimeMachine.Era.DINOSAURS), 0, def, params(TimeMachine.Era.LAB), 200_000L).trip()
        val shown = TimeMachineFacts.between(trip, 7L, "ro", 0.0, trip.arriveS + 26 + 2 * 5 * LabTour.STATION_S)
        // not before the world is there and named; then every lesson in order, a step at a time, never two at once
        assertTrue(shown.first().atS >= trip.arriveS + 20)
        assertEquals((0 until 15).toList() + (0 until 15).toList(), shown.map { it.index })
        assertEquals((0 until 15).map { it / 3 }, shown.take(15).map { it.station })
        for ((a, b) in shown.zipWithNext()) assertTrue(a.atS + a.lenS < b.atS)
        // a step's sentence can be said in the time it is up
        for (f in LabTour.LESSONS) for (lang in listOf("ro", "en")) assertTrue(TimeMachineScript.duration(f.text(lang)) + 1.2 < LabTour.SHOWN_S, f.text(lang))
        // the mechanisms' cue: before the tour none is lit; in a station's turn its lamp is up and the steps follow each other
        assertEquals(0.0, LabTour.lit(-5.0, 0), 1e-9)
        val mid = LabTour.STATION_S + LabTour.INTRO_S + LabTour.STEP_S + 4.0
        assertEquals(1, LabTour.at(mid)!!.station)
        assertEquals(1, LabTour.at(mid)!!.step)
        assertEquals(4.0, LabTour.step(mid, 1, 1), 1e-9)
        assertEquals(-1.0, LabTour.step(mid, 0, 1), 1e-9)
        assertEquals(1.0, LabTour.lit(mid, 1), 1e-9)
        assertEquals(0.0, LabTour.lit(mid, 2), 1e-9)
        // a lamp never comes on or goes off at once
        var prev = 0.0
        var c = 0.0
        while (c < 2 * LabTour.STATION_S) { val l = LabTour.lit(c, 0); assertTrue(abs(l - prev) < 0.05); prev = l; c += 1.0 / 30 }
        // the wall a bench stands at has its lesson: one picture of the room, whatever the room
        for (walls in 1..12) {
            val at = (0..LabTour.MACHINE).map { LabTour.place(it, walls.toDouble()) }
            for (p in at) assertEquals(1, (0 until walls).count { tm.holds(it.toDouble(), 1.0, walls.toDouble(), p) }, "$walls walls")
            // in a small room the benches share places: at every moment of the tour what is there stands clear of the rest,
            // the bench whose lesson it is is there in full while its steps are told, and none comes or goes at once
            if (walls < 4) {
                var c = -5.0
                val prev = DoubleArray(LabTour.STATIONS.size) { LabTour.shown(it, walls.toDouble(), c) }
                while (c < 2 * LabTour.STATIONS.size * LabTour.STATION_S) {
                    val k = (0..LabTour.MACHINE).map { LabTour.shown(it, walls.toDouble(), c) }
                    for (i in LabTour.STATIONS.indices) { assertTrue(abs(k[i] - prev[i]) < 0.06, "$walls walls: bench $i pops at $c"); prev[i] = k[i] }
                    for (i in 0..LabTour.MACHINE) for (j in 0 until i) if (k[i] > 0.02 && k[j] > 0.02)
                        assertTrue(minOf(abs(at[i] - at[j]), 1 - abs(at[i] - at[j])) * walls > 0.44, "$walls walls: $i on $j at $c")
                    LabTour.at(c)?.let { if (it.step >= 0) assertEquals(1.0, k[it.station], 1e-9) }
                    for (i in 0..LabTour.MACHINE) if (k[i] > 0.02) { val inWall = at[i] * walls - Math.floor(at[i] * walls + 1e-9); assertTrue(inWall in 0.2..0.8, "$walls walls: item $i at $inWall") }
                    c += 1.0 / 30
                }
            }
            // from four walls on nothing stands across a corner (a bench is 0.39 of a wall wide, the machine half of one), nor on another
            if (walls >= 4) {
                for ((i, p) in at.withIndex()) {
                    val inWall = p * walls - Math.floor(p * walls + 1e-9)
                    assertTrue(inWall in 0.25..0.75, "$walls walls: item $i at $inWall of its wall")
                    for ((j, q) in at.withIndex()) if (i != j) assertTrue(minOf(abs(p - q), 1 - abs(p - q)) * walls > 0.45, "$walls walls: $i and $j")
                }
                // the machine is ahead: in the picture the strip's middle is in (or begins)
                assertTrue(tm.holds(Math.floor(walls / 2.0), 1.0, walls.toDouble(), at[LabTour.MACHINE]))
            }
        }
    }

    @Test fun `every world's puppets fit one texture on a wall of any size`() {
        // 2026-12-01, the laboratory on the walls: its sheet was taller than a texture, and every part came from the wrong place
        for (era in tm.ERAS) for (h in listOf(720, 1080)) {
            val world = io.github.bogdanr.polyorama.core.timemachine.art.World.of(era)
            val sizes = LinkedHashMap<io.github.bogdanr.polyorama.core.timemachine.art.Puppet, Double>()
            for (r in world.cast) sizes[r.puppet] = maxOf(sizes[r.puppet] ?: 0.0, r.size * h / r.puppet.height)
            if (sizes.isEmpty()) continue
            val sheet = io.github.bogdanr.polyorama.core.timemachine.art.Sheet.fit(sizes.map { it.key to it.value.coerceAtMost(260.0) })
            assertTrue(sheet.height <= io.github.bogdanr.polyorama.core.timemachine.art.Sheet.MAX && sheet.fits, "${era.key} at $h: ${sheet.width} x ${sheet.height}")
            println("sheet ${era.key} at $h px: ${sheet.width} x ${sheet.height}")
        }
    }

    @Test fun `the laboratory's mechanisms move by their real laws and never jump`() {
        // a metre of pendulum: two seconds there and back; a quarter of it: one
        assertEquals(2.0, 2 * Math.PI * Math.sqrt(1.0 / 9.81), 0.01)
        assertEquals(1.0, 2 * Math.PI * Math.sqrt(0.25 / 9.81), 0.01)
        // every bench's parts stay where they were a thirtieth of a second ago, to within a small step, all through the tour and a launch
        val benches = listOf(io.github.bogdanr.polyorama.core.timemachine.art.ClockBench, io.github.bogdanr.polyorama.core.timemachine.art.PowerBench,
            io.github.bogdanr.polyorama.core.timemachine.art.AtomicBench, io.github.bogdanr.polyorama.core.timemachine.art.DatingBench,
            io.github.bogdanr.polyorama.core.timemachine.art.GyroBench, io.github.bogdanr.polyorama.core.timemachine.art.LabMachine)
        for (b in benches) {
            val a = io.github.bogdanr.polyorama.core.timemachine.art.Puppet.Pose(); val z = io.github.bogdanr.polyorama.core.timemachine.art.Puppet.Pose()
            var t = 100.0
            b.pose(0.0, t, t - 110.0, a)
            while (t < 100.0 + 10 + 5 * LabTour.STATION_S + 5) {
                t += 1.0 / 30
                // the tour begins at 110 s; a launch winds up over the last seconds
                val charge = ((t - (100.0 + 5 * LabTour.STATION_S + 8)) / 7.0).coerceIn(0.0, 1.0)
                b.pose(charge, t, t - 110.0, z)
                // (a light that is counted or a ring lit comes and goes as a part: compare the parts both moments have)
                if (a.n == z.n && (0 until a.n).all { a.part[it] == z.part[it] }) for (i in 0 until a.n) {
                    val o = i * 6
                    // (what is not there may be put back at its start: a light on its way from the star)
                    if (a.k[i] > 0.06f || z.k[i] > 0.06f) assertTrue(abs(a.m[o + 4] - z.m[o + 4]) < 0.16 && abs(a.m[o + 5] - z.m[o + 5]) < 0.16, "${b.name} part $i jumps at $t")
                    assertTrue(abs(a.k[i] - z.k[i]) < 0.2, "${b.name} part $i fades at once at $t: ${a.k[i]} -> ${z.k[i]}")
                }
                a.n = z.n
                System.arraycopy(z.part, 0, a.part, 0, z.n); System.arraycopy(z.m, 0, a.m, 0, z.n * 6); System.arraycopy(z.k, 0, a.k, 0, z.n)
            }
        }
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
        assertTrue(Nav.startScene(other, 0, def, params(TimeMachine.Era.LAB), 6L, later + 1000).trip().still)
    }

    @Test fun `the dial can be turned while the machine counts down, the trip stays`() {
        val s = started(TimeMachine.Era.DINOSAURS)
        val a = Nav.sceneParams(s, 0, def, params(TimeMachine.Era.ICE), s.sceneT0 + 1_500)
        val b = Nav.sceneParams(a, 0, def, params(TimeMachine.Era.EGYPT), s.sceneT0 + 5_000)
        assertEquals(TimeMachine.Trip(tm.LAB, TimeMachine.Era.EGYPT.ordinal, s.sceneT0, tm.FLIGHTS[0], false), b.trip())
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
        assertEquals(-124.0, tm.at(f, f.arriveS + 1, 2026).ago, 1e-9)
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
        for (era in TimeMachine.ERAS) if (!era.now) {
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

    @Test fun `a long journey between two far times runs fast far from today and slow near it`() {
        // owner 2026-12-19: "from ancient Egypt to the interwar period the timer goes by very slowly"
        val year = 2026
        val a0 = TimeMachine.Era.EGYPT.ago(year).toDouble(); val a1 = TimeMachine.Era.INTERWAR.ago(year).toDouble()
        val flight = tm.longFlight(a0, a1)
        assertTrue(flight in 120.0..180.0, "$flight s")
        val trip = TimeMachine.Trip(TimeMachine.Era.EGYPT.ordinal, TimeMachine.Era.INTERWAR.ordinal, 0L, flight, flying = false, long = true)
        // ten seconds in it has left Egypt's millennium behind (it used to have covered ten years)
        assertTrue(tm.at(trip, trip.launchS + 10.0, year).ago < a0 - 2000, "${tm.at(trip, trip.launchS + 10.0, year).ago}")
        // it never runs back, never slower than a year a second, and slows down all the way to 1930
        var last = a0; var lastRate = Double.MAX_VALUE
        var u = 0.5
        while (u < flight) {
            val v = tm.at(trip, trip.launchS + u, year).ago
            val rate = (last - v) / 0.5
            assertTrue(rate >= 1.0 - 1e-6 && rate <= lastRate + 1e-6, "at $u s: $rate years a second")
            last = v; lastRate = rate; u += 0.5
        }
        assertEquals(a1, tm.at(trip, trip.arriveS + 0.01, year).ago, 1e-6)
        // a waypoint is said when the counter shows it
        val w = tm.longWhen(year - 1492.0, a0, a1, flight)
        assertEquals(year - 1492.0, tm.at(trip, trip.launchS + w, year).ago, 0.5)
        // from today nothing changed, and a trip across today is flown within the longest flight
        assertEquals(tm.longFlight(200.0), tm.longFlight(0.0, 200.0), 1e-9)
        assertEquals(tm.longYears(60.0, 1e6), tm.longAgo(60.0, 0.0, 1e6, tm.longFlight(0.0, 1e6)), 1e-6)
        assertTrue(tm.longFlight(66_000_000.0, -124.0) <= 300.0)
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

    @Test fun `every world teaches at least ten things, one at a time, and none again before all the others`() {
        for ((era, facts) in TimeMachineFacts.BY_ERA) {
            assertTrue(facts.size >= 10, era.key)
            for (f in facts) for (lang in listOf("ro", "en")) assertTrue(f.text(lang).length in 20..125, "${era.key}: ${f.text(lang)}")
            assertEquals(facts.size, facts.map { it.ro }.toSet().size)
        }
        val trip = tm.trip(def, params(TimeMachine.Era.EGYPT), 0L, PaceAnchor())
        Told.load("")
        val shown = TimeMachineFacts.between(trip, 7L, "ro", 0.0, 3600.0)
        // relaxed: at least half a minute apart, never two at once, and none while the world's own mystery goes on
        assertTrue(shown.first().atS >= trip.arriveS + 20)
        for ((a, b) in shown.zipWithNext()) { val gap = b.atS - a.atS; assertTrue(gap in 30.0..200.0 && a.atS + a.lenS < b.atS, "gap $gap") }
        for (x in shown) { val a = x.atS - trip.arriveS - 5.0; assertTrue(a % 230.0 > 62 && a % 230.0 + x.saidS < 230, "in a mystery at $a") }
        // every one of them before any comes back, the questions too
        val pool = TimeMachineFacts.POOL.getValue(TimeMachine.Era.EGYPT)
        assertEquals(pool.indices.toSet(), shown.take(pool.size).map { it.index }.toSet())
        assertTrue(pool.any { !it.second.card })
        // what is up at a moment is what the list says
        val third = shown[2]
        assertEquals(third.index, TimeMachineFacts.at(trip, 7L, "ro", third.atS + 1)!!.index)
        // the next visits begin with what was not told yet, and remember it over a restart
        for (x in shown.take(9)) Told.said(x.id, 1_000_000L + (x.atS * 1000).toLong())
        assertEquals(shown.take(5).map { it.id }, TimeMachineFacts.between(trip, 7L, "ro", 0.0, 3600.0).take(5).map { it.id })
        Told.load(Told.text())
        val again = TimeMachineFacts.between(tm.trip(def, params(TimeMachine.Era.EGYPT), 0L, PaceAnchor(5_000L, 4L, 0)), 7L, "ro", 0.0, 900.0)
        assertTrue(again.size >= 8 && again.map { it.id }.none { id -> id in shown.take(9).map { it.id } })
        Told.load("")
    }

    @Test fun `a line of a mystery is said another way each time`() {
        Told.load("")
        val said = (0 until 3).map { k -> Told.variant("v$k", "iceb").also { assertEquals(it, Told.variant("v$k", "iceb")); Told.said(it, 100_000L * (k + 1)) } }
        assertEquals(3, said.toSet().size)
        assertEquals(said[0], Told.variant(null, "iceb"))
        Told.load("")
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
                assertTrue((lines.isNotEmpty() || trip.walk) && lines.all { it.clip.isNotEmpty() || it.text in TimeMachineScript.all(lang) })
                // about 15 characters a second: a line is over before the next begins
                for ((a, b) in lines.zipWithNext()) assertTrue(a.atS + (if (a.clip.isEmpty()) a.text.length / 17.0 else a.lenS) <= b.atS + 0.6, "$lang ${era.key}: \"${a.text}\" runs into \"${b.text}\"")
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
