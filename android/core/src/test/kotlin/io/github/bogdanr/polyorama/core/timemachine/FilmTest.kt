package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine.Era
import io.github.bogdanr.polyorama.core.timemachine.film.Mystery
import io.github.bogdanr.polyorama.core.timemachine.film.Spot
import io.github.bogdanr.polyorama.core.timemachine.film.Staging
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The filmed worlds (plan time-machine v3): which picture each wall shows, who comes by, and what happens there. */
class FilmTest {
    private fun spots(era: Era, n: Int): List<Spot> {
        val turn = min(PI / 2, 2 * PI / n)
        return (0 until n).map { k -> Spot.of(era, k.toDouble(), 1.0, n.toDouble(), n / 2.0, Cabin.View((k + 0.5 - n / 2.0) * turn, 0.5 / tan(turn / 2), 0.0, 0.0)) }
    }

    @Test fun `each wall has a view of its own, and only a ninth picture repeats one, mirrored`() {
        for (n in 1..8) assertEquals(n, spots(Era.ICE, n).map { it.view }.toSet().size, "$n walls")
        val nine = spots(Era.ICE, 9)
        assertEquals("0", nine[4].view)
        assertEquals((0..7).map { it.toString() }.toSet(), nine.map { it.view }.toSet())
        assertEquals(9, nine.map { it.view to it.mirrored }.toSet().size)
        // the laboratory's benches stand where its tour says
        val lab = spots(Era.LAB, 9)
        assertEquals((LabTour.STATIONS.map { it.key } + listOf("0", "6", "7")).toSet(), lab.map { it.view }.toSet())
    }

    @Test fun `every world but home and the laboratory has its mystery, told by the narrator, without two lines at once`() {
        for (era in TimeMachine.ERAS) if (era != Era.LAB && era != Era.DINOSAURS && era != Era.HOME) for (heard in listOf(null, 40.0, 25.0)) {
            val m = Mystery(era, heard)
            assertTrue(m.says.size >= 2 && m.noises.isNotEmpty(), era.key)
            for ((a, b) in m.says.zipWithNext()) assertTrue(b.atS - a.atS >= 5.0, "${era.key}: ${a.id} runs into ${b.id}")
            assertTrue(m.says.all { it.id in Mystery.LINES.getValue(era) } && m.noises.all { it.atS in 0.0..m.endS + 4 }, era.key)
            // nothing loud while the microphones listen
            if (m.listen.second > 0 && !m.answered) assertTrue(m.noises.none { it.atS > m.listen.first && it.atS < m.listen.second }, era.key)
        }
    }

    @Test fun `home is safe - nobody but cats, birds and cars, no noises, the lights stay as they are`() {
        val m = Mystery(Era.HOME)
        assertTrue(m.noises.isEmpty() && m.says.map { it.id } == listOf("homea"))
        val def = io.github.bogdanr.polyorama.core.scene.Scenes.TIMEMACHINE
        val trip = TimeMachine.trip(def, def.defaults().toMutableList().also { it[0] = Era.HOME.ordinal }, 0L, io.github.bogdanr.polyorama.core.scene.PaceAnchor())
        for (sp in spots(Era.HOME, 9)) {
            assertTrue(Staging.creatures(Era.HOME, sp.view).all { it in setOf("cat", "eagle", "car") }, "${sp.view}: ${Staging.creatures(Era.HOME, sp.view)}")
            for (t in 0..500) {
                val s = trip.arriveS + t
                val mood = Staging.shot(Staging.Now(Era.HOME, sp, 7L, t.toDouble(), s, null, Mystery.at(trip, null, s)?.let { it.first to it.second }, Double.NaN)).mood
                assertTrue(mood.dim >= 1.0 && mood.tremor == 0.0, "${sp.view} at $t")
            }
        }
        assertTrue((0..5).none { Told.variant("home$it", "homea") == "homea3" })
    }

    @Test fun `the views stay lit and whoever comes by stays in the picture's world`() {
        val def = io.github.bogdanr.polyorama.core.scene.Scenes.TIMEMACHINE
        for (era in TimeMachine.ERAS) for (sp in spots(era, 9)) {
            val p = def.defaults().toMutableList().also { it[0] = era.ordinal }
            val trip = TimeMachine.trip(def, p, 0L, io.github.bogdanr.polyorama.core.scene.PaceAnchor())
            val known = Staging.creatures(era, sp.view).toSet()
            var seen = 0
            var t = 0.0
            while (t < 520) {
                val s = trip.arriveS + t
                val shot = Staging.shot(Staging.Now(era, sp, 7L, t, s, Prowl.at(trip, 7L, null, s), Mystery.at(trip, null, s)?.let { it.first to it.second }, if (era == Era.LAB) t - LabTour.FIRST_S else Double.NaN))
                assertTrue(shot.mood.dim in 0.15..1.3 && shot.mood.glow in 0.0..4.0, "${era.key} ${sp.view} at $t: ${shot.mood.dim} ${shot.mood.glow}")
                for (w in shot.who) { assertTrue(w.creature in known && w.h in 0.005..1.1 && w.alpha in 0.0..1.0 && w.x in -2.5..3.5, "${era.key} ${sp.view} ${w.creature} at $t"); seen++ }
                t += 0.4
            }
            assertTrue(known.isEmpty() || seen > 0, "nobody ever came by in ${era.key} ${sp.view}")
        }
    }
}
