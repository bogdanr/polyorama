package io.github.bogdanr.polyorama.core.photos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Art gallery plan: the museum hang (never cropped, label beside or under, real size). */
class HangTest {
    private val eps = 0.6f
    private val aspects = listOf(0.5f, 0.7f, 1f, 1.4f, 2.2f)

    @Test
    fun worksKeepTheirProportionsAndStayInTheirColumn() {
        for (n in 1..Hang.MAX) for (i in 0 until n) for (a in aspects) for (label in listOf(false, true)) {
            val s = Hang.place(n, i, a, 0.05f, 0.1f, label)
            val col = Hang.column(n, i)
            assertEquals(a, s.photo.w / s.photo.h, 0.02f, "n=$n a=$a")
            assertTrue(s.outer.x >= col.x - eps && s.outer.right <= col.right + eps, "n=$n i=$i a=$a outer ${s.outer} col $col")
            assertTrue(s.outer.h <= Salon.WALL_H * Hang.MAX_H + eps, "too tall: ${s.outer}")
            s.label?.let { l ->
                assertTrue(l.x >= col.x - eps && l.right <= col.right + eps, "n=$n i=$i a=$a label $l col $col")
                assertTrue(l.y >= -eps, "label under the wall: $l")
            }
            assertEquals(label, s.label != null)
        }
    }

    @Test
    fun aTallCollectionFillsTheWallsHeightAndStaysOnIt() {
        for (label in listOf(false, true)) for (a in aspects) {
            val s = Hang.place(1, 0, a, 0f, 0f, label, maxH = 0.96f)
            assertTrue(s.outer.y >= Hang.EDGE - eps && s.outer.top <= Salon.WALL_H - Hang.EDGE + eps, "a=$a ${s.outer}")
            s.label?.let { l -> assertTrue(l.y >= -eps, "label $l") }
        }
        // A portrait print (2:3) alone: as tall as the wall allows, not the default 74 %.
        val p = Hang.place(1, 0, 2f / 3f, 0f, 0f, true, maxH = 0.96f)
        assertEquals(Salon.WALL_H * 0.96f, p.outer.h, 1f)
        assertTrue(p.outer.h > Hang.place(1, 0, 2f / 3f, 0f, 0f, true).outer.h * 1.25f)
        // Under a narrow column the label still fits on the wall.
        val four = Hang.place(4, 0, 0.5f, 0f, 0f, true, maxH = 1f)
        assertTrue(four.label!!.y >= -eps && four.outer.top <= Salon.WALL_H - Hang.EDGE + eps, "$four")
    }

    @Test
    fun aSlipSitsInsideTheFrameAndKeepsTheWorksProportions() {
        val plain = Hang.place(1, 0, 0.75f, 0.06f, 0f, true)
        val slipped = Hang.place(1, 0, 0.75f, 0.06f, 0f, true, slip = 0.02f)
        assertEquals(0.75f, slipped.photo.w / slipped.photo.h, 0.01f)
        assertTrue(slipped.slip > 0f && slipped.photo.w < plain.photo.w)
        assertEquals(slipped.mould + slipped.slip, slipped.photo.x - slipped.outer.x, 0.5f)
    }

    @Test
    fun theMuseumCentreLineMovesTheWork() {
        val low = Hang.place(1, 0, 0.75f, 0.05f, 0f, false, eyeY = 300f)
        val high = Hang.place(1, 0, 0.75f, 0.05f, 0f, false, eyeY = 420f)
        assertEquals(300f, low.outer.y + low.outer.h / 2, 0.5f)
        assertEquals(120f, (high.outer.y + high.outer.h / 2) - (low.outer.y + low.outer.h / 2), 0.5f)
    }

    @Test
    fun columnsDoNotOverlap() {
        for (n in 1..Hang.MAX) for (i in 0 until n - 1) {
            assertTrue(Hang.column(n, i).right + Hang.GAP <= Hang.column(n, i + 1).x + eps)
        }
        assertEquals(Salon.WALL_W - Hang.MARGIN, Hang.column(3, 2).right, eps)
    }

    @Test
    fun oneWorkHasItsLabelBesideAndFourHaveThemUnder() {
        val one = Hang.place(1, 0, 0.75f, 0.05f, 0.1f, true)
        assertFalse(one.labelBelow)
        val l = assertNotNull(one.label)
        assertEquals(one.outer.right + Hang.LABEL_GAP, l.x, eps)
        assertEquals(one.outer.y, l.y, eps)
        val four = Hang.place(4, 1, 0.75f, 0.05f, 0.1f, true)
        assertTrue(four.labelBelow)
        assertTrue(four.label!!.top <= four.outer.y + eps)
    }

    @Test
    fun twoPerWallKeepFullLabelsBesideUnlessTheWorkIsWide() {
        // Prints two to a wall (owner, 2026-10-29): the label on the right, at its full width.
        for (i in 0..1) for (a in listOf(0.6f, 0.75f, 1f, 1.4f)) {
            val s = Hang.place(2, i, a, 0.05f, 0.1f, true, maxH = 0.4f)
            assertFalse(s.labelBelow, "a=$a")
            assertEquals(Hang.LABEL_W, s.label!!.w, eps)
            assertTrue(s.label!!.right <= Hang.column(2, i).right + eps)
        }
        // A panorama (3:1) takes the column's width: its label goes under it.
        val wide = Hang.place(2, 0, 3f, 0.05f, 0f, true, maxH = 0.4f)
        assertTrue(wide.labelBelow)
        // One per wall: even a wide landscape (2.2:1) keeps its label beside at the default height.
        assertFalse(Hang.place(1, 0, 2.2f, 0.05f, 0f, true).labelBelow)
    }

    @Test
    fun aPortraitAloneIsCentredOnTheWall() {
        val s = Hang.place(1, 0, 0.7f, 0.05f, 0.1f, true)
        assertEquals(Salon.WALL_W / 2, s.outer.x + s.outer.w / 2, 1f)
    }

    @Test
    fun realSizeIsUsedWhenItFitsAndClampedWhenNot() {
        val small = Hang.place(1, 0, 0.75f, 0.05f, 0.1f, true, realW = 200f)
        assertEquals(200f, small.photo.w, 1f)
        assertFalse(small.clamped)
        val huge = Hang.place(1, 0, 0.75f, 0.05f, 0.1f, true, realW = 5000f)
        assertTrue(huge.clamped)
        assertTrue(huge.outer.h <= Salon.WALL_H * Hang.MAX_H + eps)
    }

    @Test
    fun picturePixelsFollowTheWall() {
        val f = Gallery.artFrame(1, 0, 1.5f, 0.04f, 0.12f, true, 1f, 1920, 1080)
        assertEquals(1.5f, f.scale, 1e-4f)
        assertEquals(1.5f, f.frame.photoAspect, 0.02f)
        assertNotNull(f.label)
        // Real size: a 50 cm work on a picture 200 cm wide takes a quarter of its width.
        val r = Gallery.artFrame(1, 0, 1f, 0f, 0f, false, 1f, 1920, 1080, realWidthCm = 50.0, pictureWidthCm = 200.0)
        assertTrue(kotlin.math.abs(r.frame.photo.w - 480) <= 2, "${r.frame.photo.w}")
        assertTrue(Gallery.largestArtPx(1, 1280, 720) >= Gallery.largestArtPx(4, 1280, 720))
    }

    @Test
    fun artPaceFollowsTheCollection() {
        assertEquals(180_000L, Gallery.artIntervalMs("normal", 180))
        assertEquals(360_000L, Gallery.artIntervalMs("rare", 180))
        assertEquals(60_000L, Gallery.clusterStepMs(180_000L, 3))
        assertEquals(Gallery.MIN_STEP_MS, Gallery.clusterStepMs(5_000L, 6))
    }

    @Test
    fun sequenceKeepsTheCuratorsOrder() {
        val p = WallPlaylist(listOf("a", "b", "c"), 7L, sequence = true)
        assertEquals(listOf("a", "b", "c", "a", "b", "c"), (0L until 6L).map { p.at(it) })
    }
}
