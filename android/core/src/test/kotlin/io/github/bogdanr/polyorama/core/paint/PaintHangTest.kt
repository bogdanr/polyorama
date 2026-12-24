package io.github.bogdanr.polyorama.core.paint

import kotlin.test.Test
import kotlin.test.assertEquals

class PaintHangTest {
    private fun work(unit: String, day: Int) = mapOf("url" to PaintHang.url(unit, "paint-202612%02d-120000.png".format(day)), "title" to "$unit $day")
    private fun file(vararg w: Map<String, String>) = w.joinToString(",", "{\"items\":[", "]}") { """{"url":"${it["url"]}","title":"${it["title"]}"}""" }
    private fun titles(l: List<Map<*, *>>) = l.map { it["title"] }

    @Test fun aSaveOnOneWallKeepsThePaintingsOfTheOthers() {
        val hung = file(work("a", 5), work("a", 1))
        assertEquals(listOf<Any?>("a 5", "b 3", "a 1"), titles(PaintHang.works(hung, "b", listOf(work("b", 3)), 200) { true }))
    }

    @Test fun aWallsOwnListReplacesItsOldOne() {
        val hung = file(work("a", 5), work("b", 3), work("a", 1))
        assertEquals(listOf<Any?>("b 3", "a 1"), titles(PaintHang.works(hung, "a", listOf(work("a", 1)), 200) { true }))
        assertEquals(listOf<Any?>("b 3"), titles(PaintHang.works(hung, "a", emptyList(), 200) { true }))
    }

    @Test fun aWallThatLeftTheHomeTakesItsPaintings() {
        val hung = file(work("gone", 5), work("b", 3))
        assertEquals(listOf<Any?>("b 3", "a 1"), titles(PaintHang.works(hung, "a", listOf(work("a", 1)), 200) { it != "gone" }))
    }

    @Test fun theNewestStayAndABrokenFileIsNoCollection() {
        assertEquals(listOf<Any?>("a 4", "a 3"), titles(PaintHang.works(null, "a", (1..4).map { work("a", it) }, 2) { true }))
        assertEquals(listOf<Any?>("a 1"), titles(PaintHang.works("{oops", "a", listOf(work("a", 1)), 9) { true }))
    }
}
