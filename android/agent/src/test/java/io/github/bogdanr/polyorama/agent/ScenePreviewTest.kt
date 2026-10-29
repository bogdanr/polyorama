package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.scene.ScenePreview
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A trial on one wall lasts until it expires or the room starts something else (from any wall). */
class ScenePreviewTest {
    private val moon = Scenes.byId("moon")!!

    @AfterTest
    fun clear() = ScenePreview.stop()

    @Test
    fun theTrialSurvivesRedrawsOfTheSameRoom() {
        ScenePreview.start(moon, moon.defaults(), 1, 1000, 60_000)
        assertFalse(ScenePreview.follow("SCENE|sun|500"))
        assertFalse(ScenePreview.follow("SCENE|sun|500"))
        assertNotNull(ScenePreview.trial)
    }

    @Test
    fun aNewStartInTheRoomEndsTheTrial() {
        ScenePreview.start(moon, moon.defaults(), 1, 1000, 60_000)
        ScenePreview.follow("SCENE|sun|500")
        assertTrue(ScenePreview.follow("SCENE|music|2000"))
        assertNull(ScenePreview.trial)
        assertFalse(ScenePreview.follow("SCENE|music|2000"))
    }

    @Test
    fun aNewTrialTakesTheRoomAsItIsThen() {
        ScenePreview.start(moon, moon.defaults(), 1, 1000, 60_000)
        ScenePreview.follow("SCENE|sun|500")
        ScenePreview.start(moon, moon.defaults(), 2, 3000, 60_000)
        assertFalse(ScenePreview.follow("AMBIENT|sun|500"))
        assertNotNull(ScenePreview.trial)
    }
}
