package io.github.bogdanr.polyorama.core.colour

import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.actions.Scope
import io.github.bogdanr.polyorama.core.actions.UnitState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ColourTestTest {
    @Test fun fieldsAreFullCodeValuesInTheOrderTheRemoteSteps() {
        assertEquals(listOf("white", "red", "green", "blue", "black"), TestColour.values().map { it.id })
        assertEquals(listOf(0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0x000000), TestColour.values().map { it.rgb })
        assertEquals(TestColour.RED, TestColour.WHITE.step(1))
        assertEquals(TestColour.BLACK, TestColour.WHITE.step(-1))
        assertEquals(TestColour.WHITE, TestColour.BLACK.step(1))
        assertNull(TestColour.byId("off"))
    }

    @Test fun theActionTakesEveryFieldAndOff() {
        val def = assertNotNull(Actions.byId(Actions.COLOUR_TEST))
        // Each wall shows it on itself, over any app.
        assertEquals(Scope.WALL, def.scope)
        assertTrue(def.needsAwake)
        assertFalse(def.needsLauncher)
        assertEquals(listOf("white", "red", "green", "blue", "black", "off"), def.params.single().options)
        assertEquals("colour_white", def.params.single().labels[0])
        assertEquals("blue", Actions.resolve(Actions.COLOUR_TEST, mapOf("colour" to "blue")).first!!.values["colour"])
        assertNotNull(Actions.resolve(Actions.COLOUR_TEST, emptyMap()).second) // which colour is required
        assertNotNull(Actions.resolve(Actions.COLOUR_TEST, mapOf("colour" to "pink")).second)
        val busy = UnitState(standbyProblem = null, interactive = true, launcherInFront = false)
        assertTrue(Actions.availability(def, busy).ok)
    }

    @Test fun gainParsesPercentAndRefusesWhatWouldDarkenAWall() {
        assertEquals(ColourGain(100, 92, 85), ColourGain.parse("100,92,85"))
        assertEquals(ColourGain(100, 92, 85), ColourGain.parse(" 100, 92 ,85 "))
        assertEquals("100,92,85", ColourGain(100, 92, 85).wire())
        assertTrue(ColourGain.parse(ColourGain.DEFAULT)!!.identity)
        assertFalse(ColourGain(100, 99, 100).identity)
        for (bad in listOf("", "100,100", "100,100,100,100", "101,100,100", "100,39,100", "0,0,0", "a,b,c", "100;100;100")) {
            assertNull(ColourGain.parse(bad), bad)
        }
    }

    @Test fun gainMatrixIsADiagonal() {
        val m = ColourGain(100, 90, 50).matrix()
        assertEquals(16, m.size)
        assertEquals(listOf(1f, 0.9f, 0.5f, 1f), listOf(m[0], m[5], m[10], m[15]))
        assertEquals(4, m.count { it != 0f })
    }
}
