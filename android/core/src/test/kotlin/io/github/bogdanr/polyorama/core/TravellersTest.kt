package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.remote.HelloNet
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.PaceAnchor
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.Travellers
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plan travellers v1, T1: the default scene's travellers. */
class TravellersTest {
    private val calm = Travellers.PACES[1]
    private fun field(walls: Int = 3, meet: Boolean = true, seed: Long = 42L, racers: Double = 0.0) =
        Travellers.Field(seed, walls.toDouble(), walls, 7, meet, racers) { it * calm }

    /** Wall index whose picture holds [u] (equal slices), or -1 inside a gap. */
    private fun wallOf(f: Travellers.Field, u: Double): Int {
        val m = ((u % f.len) + f.len) % f.len
        val k = (m / (1 + Travellers.GAP)).toInt()
        val x = m - k * (1 + Travellers.GAP)
        return if (k < f.walls && x <= 1.0) k else -1
    }

    @Test
    fun deterministicAcrossWalls() {
        val a = field(); val b = field()
        for (t in listOf(0.0, 13.7, 600.0, 7200.5)) for (i in 0 until 7) {
            assertEquals(a.at(i, t).u, b.at(i, t).u, 0.0)
            assertEquals(a.at(i, t).y, b.at(i, t).y, 0.0)
        }
    }

    @Test
    fun continuousInTimeAndInsideTheSafeBand() {
        val f = field()
        val dt = 1.0 / 30
        for (i in 0 until 7) {
            var prev = f.at(i, 0.0)
            var t = dt
            while (t < 1800) {
                val p = f.at(i, t)
                assertTrue(abs(p.u - prev.u) < 0.01, "jump in u for $i at $t")
                assertTrue(abs(p.y - prev.y) < 8.0, "jump in y for $i at $t")
                assertTrue(p.y >= Travellers.SAFE && p.y <= Travellers.WALL_H - Travellers.SAFE)
                prev = p; t += dt
            }
        }
    }

    /** No gaps for now: a traveller leaving one picture is straight away on the next one. */
    @Test
    fun noGapsSoATravellerIsAlwaysOnAWall() {
        assertEquals(0.0, Travellers.GAP)
        val f = field(meet = false)
        assertEquals(3.0, f.len, 0.0)
        var t = 0.0
        while (t < 3600) {
            for (i in 0 until 7) assertTrue(wallOf(f, f.at(i, t).u) >= 0, "traveller $i hidden at $t")
            t += 0.05
        }
    }

    @Test
    fun meetingsHappenAndCircleInsideAPicture() {
        val f = field()
        var found = 0
        for (k in 0L until 200L) {
            val m = f.meeting(k) ?: continue
            found++
            val mid = m.start + Travellers.APPROACH_S + Travellers.HOLD_S / 2
            val pa = f.at(m.a, mid)
            val pb = f.at(m.b, mid)
            assertTrue(wallOf(f, pa.u) >= 0 && wallOf(f, pb.u) >= 0, "meeting $k in a gap")
            val dx = (Travellers.wrap(pb.u, pa.u, f.len) - pa.u) * Travellers.WALL_W
            val d = Math.hypot(dx, pb.y - pa.y)
            assertTrue(abs(d - 2 * Travellers.ORBIT_R) < 20, "partners $d px apart")
        }
        assertTrue(found > 50, "only $found meetings in 200 slots")
        assertTrue((0L until 200L).count { field(meet = false).meeting(it) != null } == 0)
    }

    @Test
    fun oneWallWrapsAround() {
        val f = field(walls = 1, meet = false)
        val seen = (0 until 3600).count { t -> (0 until 7).any { wallOf(f, f.at(it, t.toDouble()).u) == 0 } }
        assertTrue(seen > 3000, "the single wall was empty too long ($seen/3600 s lit)")
    }

    @Test
    fun speedsAreClearlyApart() {
        val (slow, calm, lively) = listOf("slow", "calm", "lively").map(Travellers::speedOf)
        assertTrue(calm > slow * 2 && lively > calm * 2, "$slow $calm $lively")
    }

    /** A new speed carries on from where everyone is: no jump, and it eases in. */
    @Test
    fun aSpeedChangeNeverJumps() {
        val def = Scenes.TRAVELLERS
        val t0 = 1_000_000L
        var s = UiState(scene = def.id, sceneT0 = t0, params = def.defaults(), overlay = Overlay.SCENE)
        val changeAt = t0 + 600_000L
        val before = s
        s = Nav.sceneParams(s, 0, def, def.defaults().toMutableList().also { it[1] = 2 }, changeAt)
        assertTrue(!s.pace.none)
        fun f(st: UiState) = Travellers.Field(7L, 3.0, 3, 7, false) { tS ->
            st.pace.travelMs(st.sceneT0, st.sceneT0 + tS * 1000, def.pace!!.rate(def, st.params)) / 1000
        }
        val a = f(before); val b = f(s)
        val tc = (changeAt - t0) / 1000.0
        for (i in 0 until 7) {
            assertEquals(a.at(i, tc).u, b.at(i, tc).u, 1e-6)
            // One frame later: still a frame's worth of motion, not a jump.
            assertTrue(abs(b.at(i, tc + 1.0 / 30).u - b.at(i, tc).u) < 0.01)
        }
        // After the ease it runs at the lively rate.
        val r = s.pace.rateAt(changeAt + 5_000.0, Travellers.PACES[2])
        assertEquals(Travellers.PACES[2], r, 1e-9)
        // A second change chains from the first.
        val s2 = Nav.sceneParams(s, 0, def, def.defaults().toMutableList().also { it[1] = 0 }, changeAt + 700)
        val g = f(s2)
        for (i in 0 until 7) assertEquals(b.at(i, tc + 0.7).u, g.at(i, tc + 0.7).u, 1e-4)
        // Starting the scene again forgets the anchor.
        assertTrue(Nav.startScene(s2, 0, def, def.defaults(), 1L, changeAt + 9_000).pace.none)
    }

    @Test
    fun theTravelClockRidesOnTheWireAndOldPeersStillParse() {
        val st = UiState(scene = "travellers", sceneT0 = 5L, params = listOf(1, 2), pace = PaceAnchor(9_000L, 4_321L, 2_200))
        val net = HelloNet(t = 1L, upS = 2L, ageS = 3L)
        for (m in listOf(Msg.StateMsg(1, st), Msg.Hello(2, true, st, net), Msg.Hello(2, true, st, null))) {
            val back = MsgCodec.decode(MsgCodec.encode(m))
            val s = when (back) { is Msg.StateMsg -> back.state; is Msg.Hello -> back.state; else -> null }
            assertEquals(st.pace, s?.pace)
            if (back is Msg.Hello && m is Msg.Hello) assertEquals(m.net, back.net)
        }
        // A message from an older build has no anchor.
        val old = MsgCodec.encode(Msg.Hello(2, true, st.copy(pace = PaceAnchor()), net))
        assertTrue((MsgCodec.decode(old) as Msg.Hello).state.pace.none)
    }

    /**
     * Racers come in packs of 1-3; each starts and ends at a picture edge, laps every wall once and spends
     * about a second on each one.
     */
    @Test
    fun racersLapTheWholeRoomAboutASecondPerWall() {
        val f = field(walls = 4, meet = false, racers = Travellers.racerSlotOf("often"))
        val packs = IntArray(Travellers.RACER_PACK + 1)
        for (k in 0 until 200) {
            val pack = f.racers(k * 15.0 + 7.5)
            packs[pack.size]++
            for (r in pack) {
                // Out of a picture edge and back into it after one lap.
                val edge = f.racerAt(r, r.start).u
                assertEquals(0.0, abs(edge - Math.round(edge)), 1e-9)
                assertEquals(f.len, abs(f.racerAt(r, r.end).u - edge), 1e-9)
                val onWall = DoubleArray(4)
                var t = r.start
                val dt = 0.005
                while (t <= r.end) { wallOf(f, f.racerAt(r, t).u).takeIf { it >= 0 }?.let { onWall[it] += dt }; t += dt }
                for (w in 0 until 4) assertTrue(onWall[w] in 0.85..1.15, "racer ${r.id} spent ${onWall[w]} s on wall $w")
                assertTrue(r.end + Travellers.RACER_TRAIL_S < (k + 1) * 15.0, "pack $k runs into the next slot")
            }
            // One pack shares its gap and direction.
            if (pack.isNotEmpty()) assertEquals(1, pack.map { it.u0 to it.dir }.distinct().size)
        }
        assertTrue(packs[0] in 20..80, "quiet slots ${packs[0]}")
        for (n in 1..Travellers.RACER_PACK) assertTrue(packs[n] > 25, "packs of $n: ${packs[n]}")
        assertTrue(field(racers = 0.0).racers(100.0).isEmpty())
    }
}
