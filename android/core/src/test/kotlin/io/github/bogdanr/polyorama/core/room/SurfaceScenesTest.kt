package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SurfaceScenesTest {
    @Test
    fun wallsShowEverything() {
        for (id in listOf("sun", "gallery", "archeology", "cemetery", "some-mood")) assertTrue(SurfaceScenes.shows(id, Kind.WALL))
    }

    @Test
    fun skyOnTheCeilingForestBelow() {
        assertTrue(SurfaceScenes.shows("sun", Kind.CEILING))
        assertTrue(SurfaceScenes.shows("moon", Kind.CEILING))
        assertTrue(SurfaceScenes.shows("jungle", Kind.CEILING))
        assertTrue(SurfaceScenes.shows("jungle", Kind.FLOOR))
        // The time machine (plan time-machine v1): the tunnel all round, each age's sky above and ground below.
        assertTrue(SurfaceScenes.shows("timemachine", Kind.CEILING))
        assertTrue(SurfaceScenes.shows("timemachine", Kind.FLOOR))
        // The Snow Globe (owner 2026-12-08: ceiling and floor projectors for the holidays): the sky and the snow.
        assertTrue(SurfaceScenes.shows("snowglobe", Kind.CEILING))
        assertTrue(SurfaceScenes.shows("snowglobe", Kind.FLOOR))
        // No sun or moon underfoot.
        assertFalse(SurfaceScenes.shows("sun", Kind.FLOOR))
        assertFalse(SurfaceScenes.shows("moon", Kind.FLOOR))
    }

    @Test
    fun forestByDayHasNothingOverheadOrUnderfoot() {
        val day = io.github.bogdanr.polyorama.core.flora.FloraMix.OPTIONS.indexOf("forest_day")
        assertFalse(SurfaceScenes.shows("jungle", Kind.CEILING, listOf(day)))
        assertFalse(SurfaceScenes.shows("jungle", Kind.FLOOR, listOf(day)))
        assertTrue(SurfaceScenes.shows("jungle", Kind.WALL, listOf(day)))
        assertTrue(SurfaceScenes.shows("jungle", Kind.CEILING, listOf(0)))
    }

    @Test
    fun galleriesAndTheRestStayDark() {
        // Owner 2026-11-11: the art gallery and archaeology stay on the walls.
        for (id in listOf("gallery", "archeology", "cemetery", "ghosts", "travellers", "varmints", "constellation", "video", "embers", "some-mood")) {
            assertFalse(SurfaceScenes.shows(id, Kind.CEILING), id)
            assertFalse(SurfaceScenes.shows(id, Kind.FLOOR), id)
        }
    }
}
