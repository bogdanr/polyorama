package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.room.SurfaceScenes
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SwarmTest {
    private val b = DoubleArray(3)

    @Test fun `a bead's depth stays within the glasses' range`() {
        for (t in listOf(0.0, 17.3, 31.0, 44.0, 59.9, 83.5, 90.0, 125.0, 150.0, 4000.7)) for (i in 0 until Swarm.N step 7) {
            Swarm.bead(i, t, b)
            assertTrue(b[Swarm.RHO] >= ln(Swarm.NEAREST) - 1e-9 && b[Swarm.RHO] <= ln(Swarm.RANGE) + 0.2 + 1e-9, "depth ${b[Swarm.RHO]}")
        }
    }

    @Test fun `no bead of the walls jumps, in a form or on the flight between two`() {
        val a = DoubleArray(3)
        // every form and every flight, the one back to the first form too
        var t = Swarm.HOLD_S - 2
        while (t < Swarm.HOLD_S * (Swarm.FORMS.size + 1.5)) {
            for (i in 0 until Swarm.N step 13) {
                Swarm.bead(i, t, a); Swarm.bead(i, t + 1 / 60.0, b)
                if (abs(a[Swarm.V]) > 0.4) continue
                assertTrue(abs(a[0] - b[0]) < 0.02, "bead $i turned ${abs(a[0] - b[0])} rad in a frame at $t s")
                assertTrue(abs(a[1] - b[1]) < 0.02, "bead $i rose ${abs(a[1] - b[1])} in a frame at $t s")
                assertTrue(abs(a[2] - b[2]) < 0.03, "bead $i changed depth by ${abs(a[2] - b[2])} in a frame at $t s")
            }
            t += 0.37
        }
    }

    @Test fun `every form is a red layer and a blue one, on the picture`() {
        for (k in Swarm.FORMS.indices) for (dt in listOf(3.0, 14.0, 27.0)) {
            val t = k * Swarm.HOLD_S + Swarm.MORPH_S + dt
            var near = 0; var far = 0; var walls = 0
            for (i in 0 until Swarm.N) {
                Swarm.bead(i, t, b)
                if (abs(b[Swarm.V]) > 0.3) continue
                walls++
                assertTrue(abs(b[Swarm.V]) <= 0.27, "${Swarm.FORMS[k]}: bead $i is ${b[Swarm.V]} high, off a 16:9 picture")
                if (Swarm.depth(b[Swarm.RHO]) > 0.75) near++
                if (Swarm.depth(b[Swarm.RHO]) < 0.25) far++
            }
            assertTrue(walls > 1000, "${Swarm.FORMS[k]}: $walls beads on the walls")
            assertTrue(near > walls / 5 && far > walls / 5, "${Swarm.FORMS[k]} at $t s: $near near and $far far of $walls")
            assertTrue(near + far > walls * 0.55, "${Swarm.FORMS[k]} at $t s: ${walls - near - far} of $walls beads between the layers")
        }
        // overhead and underfoot too
        var between = 0; var caps = 0
        for (i in 0 until Swarm.N) {
            Swarm.bead(i, 20.0, b)
            if (abs(b[Swarm.V]) < 0.35) continue
            caps++
            if (Swarm.depth(b[Swarm.RHO]) in 0.25..0.75) between++
        }
        assertTrue(caps > 1000 && between == 0, "$between of $caps beads over the ceiling and under the floor between the layers")
    }

    @Test fun `the forms come in turn and the first one is there at once`() {
        assertEquals(1.0, Swarm.phase(0.0).m)
        assertEquals(0, Swarm.phase(10.0).to)
        val p = Swarm.phase(Swarm.HOLD_S + Swarm.MORPH_S / 2)
        assertEquals(0, p.from); assertEquals(1, p.to); assertEquals(0.5, p.m, 1e-9)
        assertEquals(1.0, Swarm.phase(Swarm.HOLD_S + Swarm.MORPH_S).m)
        assertEquals(0, Swarm.phase(Swarm.HOLD_S * Swarm.FORMS.size + 20).to)
    }

    @Test fun `in the room is red, on the wall the middle, behind it blue`() {
        assertEquals(1.0, Swarm.depth(ln(1 / Swarm.RANGE)), 1e-9)
        assertEquals(0.5, Swarm.depth(0.0), 1e-9)
        assertEquals(0.0, Swarm.depth(ln(Swarm.RANGE)), 1e-9)
        assertTrue(Swarm.depth(-0.3) > Swarm.depth(0.3))
        assertTrue(Swarm.size(-0.3) > 1 && Swarm.size(0.3) < 1)
    }

    @Test fun `two walls agree where they meet, whatever the room's shape`() {
        // a room two pictures wide and one deep: the front wall half a picture away, the right wall a whole one
        val front = Swarm.Window(Cabin.View(0.0, 0.5, 0.0, 0.0))
        val right = Swarm.Window(Cabin.View(PI / 2, 1.0, 0.0, 0.0))
        val o = DoubleArray(2); val q = DoubleArray(2)
        // the ray into the corner between them: the front wall's right end, the right wall's left end, the same height
        val corner = kotlin.math.atan2(1.0, 0.5)
        assertTrue(front.meets(corner, 0.2, o) && right.meets(corner, 0.2, q))
        assertEquals(1.0, o[0], 1e-9); assertEquals(-0.5, q[0], 1e-9)
        assertEquals(0.2, o[1], 1e-9); assertEquals(0.2, q[1], 1e-9)
        // straight ahead is the front picture's middle; the wall behind does not see it
        assertTrue(front.meets(0.0, 0.0, o)); assertEquals(0.0, o[0], 1e-9); assertEquals(0.0, o[1], 1e-9)
        assertFalse(Swarm.Window(Cabin.View(PI, 0.5, 0.0, 0.0)).meets(0.0, 0.0, o))
        // a picture hung to the right of the wall's middle and above the eye
        assertTrue(Swarm.Window(Cabin.View(0.0, 0.5, 0.3, 0.1)).meets(0.0, 0.0, o))
        assertEquals(-0.3, o[0], 1e-9); assertEquals(-0.1, o[1], 1e-9)
        // the ceiling: a bead high over the way ahead is towards its bottom edge (the front wall), never on the floor
        val up = Swarm.Window(Cabin.View(0.0, Cabin.CEILING, 0.0, 0.0, Cabin.UP))
        assertTrue(up.meets(0.0, 5.0, o)); assertEquals(0.0, o[0], 1e-9); assertTrue(o[1] < 0 && o[1] > -0.2)
        assertFalse(Swarm.Window(Cabin.View(0.0, Cabin.FLOOR, 0.0, 0.0, Cabin.DOWN)).meets(0.0, 5.0, o))
    }

    @Test fun `every form shows on a wall near or far, and the swarm reaches the ceiling and the floor`() {
        val o = DoubleArray(2)
        fun seen(w: Swarm.Window, t: Double) = (0 until Swarm.N).count { i ->
            Swarm.bead(i, t, b); w.meets(b[0], b[1], o) && abs(o[0]) < 0.5 && abs(o[1]) < 0.28
        }
        for (dist in listOf(0.5, 1.0)) for (yaw in listOf(0.0, PI / 2, PI, -PI / 2)) {
            val wall = Swarm.Window(Cabin.View(yaw, dist, 0.0, 0.0))
            for (k in Swarm.FORMS.indices) for (j in 1..5) {
                val n = seen(wall, k * Swarm.HOLD_S + Swarm.MORPH_S + 4.0 * j)
                assertTrue(n >= 40, "${Swarm.FORMS[k]} at ${Swarm.MORPH_S + 4 * j} s, wall $dist away turned $yaw: $n beads")
            }
        }
        for (t in listOf(20.0, 60.0, 100.0)) {
            assertTrue(seen(Swarm.Window(Cabin.View(0.0, Cabin.CEILING, 0.0, 0.0, Cabin.UP)), t) >= 40, "overhead at $t s")
            assertTrue(seen(Swarm.Window(Cabin.View(0.0, Cabin.FLOOR, 0.0, 0.0, Cabin.DOWN)), t) >= 40, "underfoot at $t s")
        }
    }

    @Test fun `Prism's swarm has a picture for the ceiling and the floor, its wall shapes have none`() {
        val def = Scenes.PRISM
        val shapes = def.settings[def.index("shape")].options
        // Prism opens on the kelp forest (owner 2026-12-04), a wall scene
        val first = def.normalize(emptyList())
        assertEquals("kelp", def.option(first, "shape"))
        assertFalse(SurfaceScenes.shows("prism", Kind.CEILING, first))
        val swarm = first.toMutableList().also { it[def.index("shape")] = shapes.indexOf("swarm") }
        assertTrue(SurfaceScenes.shows("prism", Kind.CEILING, swarm))
        assertTrue(SurfaceScenes.shows("prism", Kind.FLOOR, swarm))
        val globe = swarm.toMutableList().also { it[def.index("shape")] = shapes.indexOf("globe") }
        assertFalse(SurfaceScenes.shows("prism", Kind.CEILING, globe))
        assertTrue(SurfaceScenes.shows("prism", Kind.WALL, globe))
    }
}
