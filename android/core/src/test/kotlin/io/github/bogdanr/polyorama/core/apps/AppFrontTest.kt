package io.github.bogdanr.polyorama.core.apps

import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.remote.Bar
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.Press
import io.github.bogdanr.polyorama.core.remote.RoomVolume
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When an app on a wall gives way to the room, on the room's real state changes ([Nav]). */
class AppFrontTest {
    private val layout = Layout.of(Bar.BOTTOM, apps = listOf("youtube", "system"))
    private val home = UiState().sanitized(layout)
    private val moon = Scenes.byId("moon")!!
    private val sun = Scenes.byId("sun")!!
    private var t = 100L
    private fun press(s: UiState, key: Key) = Nav.reduce(s, Press(0, 0, key, 0, ++t), layout, 0, listOf(0)).state
    private fun start(s: UiState, def: io.github.bogdanr.polyorama.core.scene.SceneDef = moon) =
        Nav.quietStart(s, 1, layout, def, def.defaults(), seed = 7, t0Ms = ++t)

    @Test fun anAppThatCameBackOnlyBecauseTheAgentRestartedGivesWay() {
        // Our launcher was in front, an update restarted the agent, an old app surfaced.
        assertTrue(AppFront.resurfaced(AppFront.OURS, "com.htc.htcsettings", 2_000))
        // The app was in front before the restart (named or not): it stays.
        assertFalse(AppFront.resurfaced("com.google.android.youtube.tv", "com.google.android.youtube.tv", 2_000))
        assertFalse(AppFront.resurfaced(AppFront.OTHER, "com.htc.htcsettings", 2_000))
        // Nothing saved (first start of this version of the agent), ours in front, or long after the start.
        assertFalse(AppFront.resurfaced(null, "com.htc.htcsettings", 2_000))
        assertFalse(AppFront.resurfaced(AppFront.OURS, "", 2_000))
        assertFalse(AppFront.resurfaced(AppFront.OURS, "com.htc.htcsettings", AppFront.WINDOW_MS + 1))
    }

    @Test fun whatTheRoomStartsTakesTheWall() {
        val running = start(home)
        assertEquals("scene", AppFront.takes(home, running))              // from the empty room
        assertEquals("scene", AppFront.takes(running, start(running, sun))) // another scene
        assertEquals("scene", AppFront.takes(running, start(running)))    // the same one, started again
        // ...also when the app is on the active wall, which wrote EXTERNAL when it opened.
        val ext = Nav.overlay(running, 0, Overlay.EXTERNAL)
        assertEquals("scene", AppFront.takes(ext, start(ext)))
        assertEquals("light", AppFront.takes(running, Nav.light(running, 1, LightState(on = true), ++t)))
        assertEquals("status", AppFront.takes(running, Nav.overlay(running, 0, Overlay.STATUS)))
    }

    @Test fun stopAndHomeTakeTheWall() {
        val running = start(home)
        assertEquals("stop", AppFront.takes(running, Nav.quietAmbient(running, 1, layout)))
        val ext = Nav.overlay(running, 0, Overlay.EXTERNAL)
        assertEquals("stop", AppFront.takes(ext, Nav.quietAmbient(ext, 1, layout)))
        // Home, from a scene, from the ambient field and from an app on the active wall.
        assertEquals("home", AppFront.takes(running, press(running, Key.HOME)))
        val amb = Nav.quietAmbient(running, 1, layout)
        assertEquals("home", AppFront.takes(amb, press(amb, Key.HOME)))
        assertEquals("home", AppFront.takes(ext, press(ext, Key.HOME)))
    }

    @Test fun whatLeavesAnAppAlone() {
        val running = start(home)
        // An app opens on the active wall, and closes there.
        val ext = Nav.overlay(running, 0, Overlay.EXTERNAL)
        assertNull(AppFront.takes(running, ext))
        assertNull(AppFront.takes(ext, Nav.overlay(ext, 0, Overlay.MENU)))
        // The menu opens over the scene, moves, and closes again.
        val menu = press(running, Key.BACK)
        assertTrue(menu.menu)
        assertNull(AppFront.takes(running, menu))
        assertNull(AppFront.takes(menu, press(menu, Key.RIGHT)))
        // The menu dims to the ambient field after a while without input.
        assertNull(AppFront.takes(home, Nav.idle(home, 0)))
        assertNull(AppFront.takes(menu, Nav.idle(menu, 0)))
        // Volume, the remote moving to another wall, the running scene's settings, and no change at all.
        assertNull(AppFront.takes(running, Nav.volume(running, 1, RoomVolume(level = 30))))
        assertNull(AppFront.takes(running, Nav.quietTarget(running, 1, 3)))
        assertNull(AppFront.takes(running, Nav.sceneParams(running, 1, moon, moon.defaults(), ++t)))
        assertNull(AppFront.takes(running, running))
        // A key in the ambient field wakes the menu: not Home, nothing started.
        val amb = Nav.quietAmbient(running, 1, layout)
        assertNull(AppFront.takes(amb, press(amb, Key.OK)))
    }

    @Test fun theMenuOnThisWallTakesItOnlyByAKey() {
        val running = start(home)
        val menu = press(running, Key.BACK)
        assertTrue(AppFront.menuCame(running, menu, active = true))
        assertFalse(AppFront.menuCame(running, menu, active = false)) // the menu is on another wall
        assertTrue(AppFront.menuCame(menu, press(menu, Key.RIGHT), active = true))
        // The remote moved here while the menu was open (the phone's rail): only looking.
        assertFalse(AppFront.menuCame(menu, Nav.quietTarget(menu, 1, 0), active = true))
        // The key closed the menu: nothing to show.
        val closed = press(menu, Key.BACK)
        if (!closed.menu) assertFalse(AppFront.menuCame(menu, closed, active = true))
        // An app on the active wall: keys other than Home do nothing there.
        val ext = Nav.overlay(running, 0, Overlay.EXTERNAL)
        assertFalse(AppFront.menuCame(ext, press(ext, Key.OK), active = true))
    }
}
