package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class CityTest {
    @Test fun `Prism has the city, not the canyon`() {
        val shapes = Scenes.PRISM.settings[Scenes.PRISM.index("shape")].options
        assertTrue("city" in shapes)
        assertTrue("canyon" !in shapes)
    }

    @Test fun `the avenue's bands go outwards in order`() {
        assertTrue(City.laneU(0) - 1.7 >= City.MEDIAN && City.laneU(City.LANES - 1) + 1.7 <= City.ROAD)
        assertTrue(City.TREE_U > City.ROAD && City.TREE_U < City.walkU(0) && City.LAMP_U > City.ROAD)
        assertTrue(City.walkU(City.WALKS - 1) + 0.3 < City.FRONT)
    }

    @Test fun `every band stands in the side walls' view, at eye level`() {
        // the owner's side walls show about 11 degrees up and down: the middle lane's car roofs
        // and every pavement's people must be in it
        val tan = kotlin.math.tan(Math.toRadians(10.6))
        assertTrue(City.EYE - City.laneU(1) * tan < 1.0, "the cars in the middle lane are below the picture")
        assertTrue(City.EYE - City.walkU(0) * tan < 0.0, "people's feet are below the picture")
        assertTrue(City.EYE + City.FRONT * tan > 4.5, "the shops' signs are above the picture")
    }

    @Test fun `buildings stand behind the pavement, their tiers inside the lot, tops first`() {
        val b = City.Building()
        var towers = 0; var spires = 0
        for (side in intArrayOf(1, -1)) for (row in 0 until City.ROWS) for (blk in -6..6) for (k in 0 until City.LOTS_ALONG) {
            City.building(side, row, blk, k, b)
            if (b.tiers == 0) continue
            val base = b.tiers - 1
            for (t in 0 until b.tiers) {
                assertTrue(minOf(abs(b.x0[t]), abs(b.x1[t])) >= City.FRONT - 1e-9, "a building on the pavement")
                assertTrue(b.x0[t] >= b.x0[base] - 1e-9 && b.x1[t] <= b.x1[base] + 1e-9 && b.z0[t] >= b.z0[base] - 1e-9 && b.z1[t] <= b.z1[base] + 1e-9)
                assertTrue(b.y1[t] > b.y0[t])
                if (t > 0) assertTrue(b.y0[t - 1] >= b.y1[t] - 1e-9 || b.y0[t - 1] >= b.y0[t], "tier $t above tier ${t - 1}")
            }
            assertTrue(b.z0[base] > City.blockStart(blk) - 1e-9 && b.z1[base] < City.blockEnd(blk) + 1e-9, "a building in the cross street")
            if (b.height > 80) towers++
            if (b.spire > 0) spires++
        }
        assertTrue(towers >= 20 && spires >= 20, "$towers towers, $spires spires")
    }

    @Test fun `windows light up flat by flat, not all at once`() {
        var lit = 0; var total = 0; var changed = 0
        for (col in 0 until 10) for (row in 0 until 12) {
            val a = City.window(1234, 0, col, row, 100.0)
            val c = City.window(1234, 0, col, row, 700.0)
            total++
            if (a > 0) lit++
            if ((a > 0) != (c > 0)) changed++
        }
        assertTrue(lit in 15..70, "$lit of $total lit")
        assertTrue(changed in 5..80, "$changed of $total changed in ten minutes")
        // in one second hardly any changes
        var sudden = 0
        for (col in 0 until 10) for (row in 0 until 12) if ((City.window(1234, 0, col, row, 100.0) > 0) != (City.window(1234, 0, col, row, 101.0) > 0)) sudden++
        assertTrue(sudden <= 2, "$sudden windows changed in a second")
    }

    @Test fun `cars of a lane keep their distance and move smoothly`() {
        val a = DoubleArray(3); val c = DoubleArray(3)
        for (side in intArrayOf(1, -1)) for (l in 0 until City.LANES) for (n in -20..20) {
            City.car(side, l, n, 37.0, a); City.car(side, l, n + 1, 37.0, c)
            assertTrue(c[0] - (a[0] + a[1]) > 2.0, "cars $n and ${n + 1} of lane $l touch")
            City.car(side, l, n, 37.0 + 1 / 30.0, c)
            assertTrue(abs(c[0] - a[0]) < 1.0 && (c[0] - a[0]) * side > 0)
        }
    }

    @Test fun `near is red and far is blue`() {
        assertTrue(City.depth2(1.0) == 1.0 && City.depth2(City.FAR * City.FAR * 4) == 0.0)
        var last = 2.0
        for (d in 1..500) { val v = City.depth2(d * d.toDouble()); assertTrue(v <= last); last = v }
    }
}
