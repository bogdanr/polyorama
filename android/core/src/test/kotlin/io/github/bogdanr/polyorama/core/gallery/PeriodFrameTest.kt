package io.github.bogdanr.polyorama.core.gallery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Art gallery v2: the frame a museum would give a work. */
class PeriodFrameTest {
    @Test
    fun readsMuseumDates() {
        assertEquals(1503, PeriodFrame.year("c. 1503–1519"))
        assertEquals(1665, PeriodFrame.year("1665"))
        assertEquals(1830, PeriodFrame.year("1830–32"))
        assertNull(PeriodFrame.year(""))
        assertNull(PeriodFrame.year("undated"))
    }

    @Test
    fun picksByPeriodSchoolAndMedium() {
        assertEquals("cassetta", PeriodFrame.pick(1485, null, "painting"))
        assertEquals("ebony", PeriodFrame.pick(1665, "dutch", "painting"))
        assertEquals("ebony", PeriodFrame.pick(1633, "flemish", "painting"))
        assertEquals("baroque", PeriodFrame.pick(1656, "spanish", "painting"))
        assertEquals("baroque", PeriodFrame.pick(1784, null, "painting"))
        assertEquals("gold", PeriodFrame.pick(1830, "french", "painting"))
        assertEquals("whitegold", PeriodFrame.pick(1872, "impressionist", "painting"))
        assertEquals("black", PeriodFrame.pick(1932, null, "painting"))
        assertEquals("black", PeriodFrame.pick(1890, null, "photograph"))
        assertEquals("oak", PeriodFrame.pick(1831, "japanese", "print"))
        assertEquals("gold", PeriodFrame.pick(null, null, null))
        assertEquals(0.02, PeriodFrame.width("black", "photograph"))
    }

    @Test
    fun aPeriodCollectionResolvesEachWork() {
        val p = ArtPack.parse("""{"id": "ok-id", "look": {"frame": {"style": "period"}, "mat": {"width": 0}},
            "items": [{"url": "https://e.org/a.jpg", "year": "c. 1665", "school": "dutch"},
                      {"url": "https://e.org/b.jpg", "year": "1784"},
                      {"url": "https://e.org/c.jpg", "year": "1500", "frame": {"style": "silver"}}]}""").first!!
        assertEquals("ebony", p.items[0].frame.frameStyle)
        assertEquals(0.09, p.items[0].frame.frameWidth, 1e-9)
        assertEquals("baroque", p.items[1].frame.frameStyle)
        assertEquals("silver", p.items[2].frame.frameStyle) // a work's own frame always wins
        assertEquals(0.045, p.items[2].frame.frameWidth, 1e-9) // named without a width: that frame's width
        assertEquals(0.0, p.look.matWidth)
    }

    @Test
    fun eachFrameBringsItsOwnLinerAroundPaintingsOnly() {
        assertEquals("gilt" to 0.012, PeriodFrame.slip("baroque"))
        assertEquals("gilt" to 0.012, PeriodFrame.slip("ebony"))
        assertEquals("linen" to 0.02, PeriodFrame.slip("cassetta"))
        assertEquals("none" to 0.0, PeriodFrame.slip("silver"))
        val painting = ArtLook(frameStyle = "baroque", medium = "painting", matWidth = 0.2)
        assertEquals(0.0, painting.matShown) // a painting never hangs in a passepartout
        assertEquals(0.012, painting.slipShown, 1e-9)
        assertEquals(ArtLook.SLIPS.indexOf("gilt"), painting.slipIndex)
        val photo = painting.copy(frameStyle = "black", medium = "photograph")
        assertEquals(0.2, photo.matShown, 1e-9)
        assertEquals(0.0, photo.slipShown)
        assertEquals(0.0, painting.copy(frameStyle = "none").slipShown) // bare: nothing at all
    }

    @Test
    fun aPhotographInAPaintingCollectionKeepsItsPassepartout() {
        val p = ArtPack.parse("""{"id": "ok-id", "look": {"frame": {"style": "period"}, "mat": {"width": 0.15}},
            "items": [{"url": "https://e.org/a.jpg", "year": "1665"}, {"url": "https://e.org/b.jpg", "year": "1890", "medium": "photograph"}]}""").first!!
        assertEquals(0.0, p.items[0].frame.matShown)
        assertEquals(0.15, p.items[1].frame.matShown, 1e-9)
        assertEquals("black", p.items[1].frame.frameStyle)
    }
}
