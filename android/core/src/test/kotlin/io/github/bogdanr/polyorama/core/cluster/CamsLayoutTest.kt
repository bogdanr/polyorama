package io.github.bogdanr.polyorama.core.cluster

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Camera-aware settings (CH1): a projector shows only what its cameras, or the home's, can do. */
class CamsLayoutTest {
    private val both = setOf(Cams.KINECT, Cams.PROJECTOR)

    private fun ids(l: List<SettingsRegistry.LayoutCategory>, cat: String): List<String> =
        l.firstOrNull { it.id == cat }?.sections?.flatMap { s -> s.rows.map { r -> (r as? SettingDef)?.key ?: (r as ToolDef).id } } ?: emptyList()

    @Test fun everythingWithBothCamerasIsTheFullTree() {
        assertEquals(SettingsRegistry.layout().map { it.id to it.sections.map { s -> s.rows.size } },
            SettingsRegistry.layout(both, both).map { it.id to it.sections.map { s -> s.rows.size } })
        assertTrue(SettingsRegistry.layout(both, both).all { it.missing.isEmpty() })
    }

    @Test fun noKinectHereButOneInTheHomeHidesItsRowsAndSaysWhy() {
        val l = SettingsRegistry.layout(emptySet(), setOf(Cams.KINECT))
        val cams = l.first { it.id == SettingsRegistry.Category.CAMERAS }
        assertTrue(cams.sections.isEmpty(), "no camera here: no Cameras row on this projector")
        assertEquals(setOf(Cams.KINECT, Cams.ANY), cams.missing)
        // the home's Kinect still plays Pong: the shared game settings stay
        assertTrue("pong_points" in ids(l, SettingsRegistry.Category.ROOM))
        assertTrue("presence_on" in ids(l, SettingsRegistry.Category.ROOM))
    }

    @Test fun aBuiltInCameraKeepsItsNvrSwitchAndTheLiveCamera() {
        val l = SettingsRegistry.layout(setOf(Cams.PROJECTOR), setOf(Cams.PROJECTOR))
        assertEquals(listOf("camera_nvr", "kinect_view"), ids(l, SettingsRegistry.Category.CAMERAS))
        assertTrue(l.first { it.id == SettingsRegistry.Category.CAMERAS }.missing.isEmpty(), "nobody has a Kinect: nothing to point at")
        assertFalse("pong_points" in ids(l, SettingsRegistry.Category.ROOM))
        assertTrue("presence_max_light" in ids(l, SettingsRegistry.Category.ROOM))
        assertFalse("presence_on" in ids(l, SettingsRegistry.Category.ROOM))
    }

    @Test fun aHomeWithoutCamerasHasNoCamerasCategory() {
        val l = SettingsRegistry.layout(emptySet(), emptySet())
        assertNull(l.firstOrNull { it.id == SettingsRegistry.Category.CAMERAS })
        assertFalse(l.flatMap { it.sections }.any { it.id == SettingsRegistry.Section.GAMES && it.rows.any { r -> (r as? SettingDef)?.key?.startsWith("pong") == true } })
    }

    @Test fun kinectRowsWaitForTheSwitchButTheSwitchDoesNot() {
        val defs = SettingsRegistry.all.associateBy { it.key }
        assertFalse(SettingsRegistry.needsKinectOn("kinect_enabled", defs.getValue("kinect_enabled")))
        assertTrue(SettingsRegistry.needsKinectOn("kinect_tilt", defs.getValue("kinect_tilt")))
        assertFalse(SettingsRegistry.needsKinectOn("pong_points", defs.getValue("pong_points")), "shared: another wall's Kinect")
    }

    @Test fun membersCarryTheirCamerasAndOldEntriesReadAsNone() {
        val m = Member("u1", "Left", 0, "10.0.0.1", 5L, "v", Keys.DEFAULT_ROOM, setOf(Cams.PROJECTOR, Cams.KINECT))
        assertTrue(m.encode().contains("cams=kinect%2Cprojector"))
        assertEquals(m, Member.decode("u1", m.encode()))
        val old = Member("u1", "Left", 0, "10.0.0.1", 5L, "v")
        assertFalse(old.encode().contains("cams"), "unchanged for a projector without cameras")
        assertEquals(emptySet(), Member.decode("u1", old.encode())!!.cams)
        assertEquals(setOf(Cams.KINECT), Cams.decode("kinect,toaster"))
    }
}
