package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Favourites
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FavouritesTest {
    @Test
    fun newestFirstWithoutDuplicates() {
        var l = Favourites.toggle(emptyList(), "item:travellers", true)
        l = Favourites.toggle(l, "art:2", true)
        l = Favourites.toggle(l, "item:travellers", true)
        assertEquals(listOf("item:travellers", "art:2"), l)
        assertEquals(listOf("art:2"), Favourites.toggle(l, "item:travellers", false))
    }

    @Test
    fun roundTripsAndDropsJunk() {
        val v = Favourites.format(listOf("item:a", "art:1", "visual:x y.milk", "bogus", "item:", "item:a"))
        assertEquals("item:a|art:1|visual:x y.milk", v)
        assertEquals(listOf("item:a", "art:1", "visual:x y.milk"), Favourites.parse(v))
        assertEquals(emptyList(), Favourites.parse(null))
        assertFalse(Favourites.valid("item:a|b"))
        assertTrue(Favourites.valid("visual:Geiss - Cosmic.milk"))
    }

    @Test
    fun staysInsideTheSettingLimit() {
        val many = (1..200).map { "visual:" + "v".repeat(90) + it }
        val v = Favourites.format(many)
        assertTrue(v.length <= Favourites.MAX_CHARS)
        assertEquals(many.first(), Favourites.parse(v).first())
        assertTrue(Favourites.format((1..100).map { "item:$it" }).split('|').size == Favourites.MAX)
    }

    @Test
    fun visualsFollowMusicFavs() {
        val order = listOf("visual:b.milk", "item:x", "visual:gone.milk")
        assertEquals(listOf("visual:b.milk", "item:x", "visual:a.milk"), Favourites.merged(order, setOf("a.milk", "b.milk")))
    }
}
