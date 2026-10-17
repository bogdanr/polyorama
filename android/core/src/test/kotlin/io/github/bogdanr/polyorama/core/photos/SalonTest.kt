package io.github.bogdanr.polyorama.core.photos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Photo gallery plan v1 1.3: salon hang and face-aware crops. */
class SalonTest {
    private val eps = 1e-3f

    @Test
    fun everyHangFitsTheWallWithoutOverlaps() {
        for (n in Salon.MIN_FRAMES..Salon.MAX_FRAMES) for (mirror in listOf(false, true)) {
            val slots = Salon.layout(n, mirror)
            assertEquals(n, slots.size)
            for (s in slots) {
                val r = s.rect
                assertTrue(r.x >= Salon.MARGIN - eps && r.right <= Salon.WALL_W - Salon.MARGIN + eps, "n=$n x $r")
                assertTrue(r.y >= Salon.MARGIN - eps && r.top <= Salon.WALL_H - Salon.MARGIN + eps, "n=$n y $r")
                assertEquals(s.shape.aspect, r.aspect, 0.01f)
            }
            for (i in slots.indices) for (j in i + 1 until slots.size) {
                val a = slots[i].rect; val b = slots[j].rect
                val apart = a.right + Salon.GAP <= b.x + eps || b.right + Salon.GAP <= a.x + eps ||
                    a.top + Salon.GAP <= b.y + eps || b.top + Salon.GAP <= a.y + eps
                assertTrue(apart, "n=$n slots $i/$j too close: $a $b")
            }
            // Centred on the wall, frames centred on the shared eye line as a group.
            val minX = slots.minOf { it.rect.x }; val maxX = slots.maxOf { it.rect.right }
            assertEquals(Salon.WALL_W / 2, (minX + maxX) / 2, 0.5f)
            val minY = slots.minOf { it.rect.y }; val maxY = slots.maxOf { it.rect.top }
            assertEquals(Salon.WALL_H * 0.52f, (minY + maxY) / 2, 0.5f)
        }
    }

    @Test
    fun mirrorFlipsLeftAndRight() {
        val a = Salon.layout(5, false).map { it.rect.x + it.rect.w / 2 }
        val b = Salon.layout(5, true).map { it.rect.x + it.rect.w / 2 }
        for (i in a.indices) assertEquals(Salon.WALL_W - a[i], b[i], 0.01f)
    }

    @Test
    fun cropHasTheFrameAspectAndKeepsTheFaces() {
        // Landscape photo into a portrait frame, face on the right.
        val face = Salon.Box(0.75f, 0.2f, 0.85f, 0.4f)
        val c = Salon.crop(1.5f, 2f / 3f, listOf(face))
        assertEquals(2f / 3f, (c.u1 - c.u0) * 1.5f / (c.v1 - c.v0), 0.001f)
        assertTrue(c.u0 <= face.x1 && c.u1 >= face.x2, "$c")
        assertTrue(c.v0 >= 0f && c.v1 <= 1f && c.u0 >= 0f && c.u1 <= 1f)
        // No faces: centred.
        val n = Salon.crop(1.5f, 1f)
        assertEquals(0.5f, (n.u0 + n.u1) / 2, 0.001f)
        assertEquals(0f, n.v0, 0.001f); assertEquals(1f, n.v1, 0.001f)
        // Same aspect: the whole photo.
        assertEquals(Salon.Crop(0f, 0f, 1f, 1f), Salon.crop(1.5f, 1.5f, listOf(face)))
    }

    @Test
    fun facesTooFarApartFollowTheLargest() {
        val small = Salon.Box(0.02f, 0.3f, 0.06f, 0.36f)
        val big = Salon.Box(0.8f, 0.2f, 0.95f, 0.5f)
        val c = Salon.crop(2f, 0.5f, listOf(small, big))
        assertTrue(c.u0 <= big.x1 && c.u1 >= big.x2, "$c")
    }

    @Test
    fun immichFaceBoxesNormalise() {
        val b = Salon.Box.of(100, 50, 300, 250, 1000, 500)!!
        assertEquals(0.1f, b.x1, eps); assertEquals(0.5f, b.y2, eps)
        assertEquals(null, Salon.Box.of(10, 10, 5, 20, 100, 100))
    }
}
