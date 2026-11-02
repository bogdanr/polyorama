package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import kotlin.test.Test
import kotlin.test.assertEquals

/** Menu plan v6: what the room shows at power-on. */
class BootTest {
    @Test
    fun powerOnResumesCalmOrDiscoverFromTheSamePartOfTheDay() {
        assertEquals("ghosts", Catalog.bootItem("ghosts", 20, 21, floor = false, kinect = false))
        assertEquals("sun", Catalog.bootItem("sun", 13, 15, floor = false, kinect = false))
    }

    @Test
    fun powerOnPicksACalmItemForAnotherPartOfTheDay() {
        // Last ran in the afternoon, now it is night: the darkest calm scene.
        assertEquals("cemetery", Catalog.bootItem("sun", 14, 23, floor = false, kinect = false))
        // Morning, nothing remembered: a calm scene, never a game.
        val id = Catalog.bootItem(null, -1, 9, floor = false, kinect = false)
        assertEquals(Mood.CALM, Catalog.face(id)?.mood)
        // By day the default is Travellers (plan travellers v1), also for an old "ambient" memory.
        assertEquals(Catalog.TRAVELLERS, id)
        assertEquals(Catalog.TRAVELLERS, Catalog.bootItem("ambient", 9, 10, floor = false, kinect = false))
    }

    @Test
    fun partsOfTheDay() {
        assertEquals(0, Catalog.partOfDay(23))
        assertEquals(0, Catalog.partOfDay(3))
        assertEquals(1, Catalog.partOfDay(6))
        assertEquals(2, Catalog.partOfDay(12))
        assertEquals(3, Catalog.partOfDay(21))
    }
}
