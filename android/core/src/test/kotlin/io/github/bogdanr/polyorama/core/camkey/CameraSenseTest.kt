package io.github.bogdanr.polyorama.core.camkey

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CameraSenseTest {
    @Test fun theTapedWallsAreUsed() { // yaw, camera pitch, sensor pitch
        for ((y, p, s) in listOf(Triple(1.5, -15.0, -9.8), Triple(-1.6, -4.7, -9.9), Triple(0.3, -26.9, -28.7))) assertNull(CameraSense.doubt(y, p, s))
    }
    @Test fun aReadingBesideTheSensorIsNot() {
        assertNotNull(CameraSense.doubt(54.459, -64.942, -31.9))
        assertNotNull(CameraSense.doubt(2.0, -45.0, -31.9))
        assertNotNull(CameraSense.doubt(40.0, -30.0, -31.9))
        assertNotNull(CameraSense.doubt(40.0, -30.0, null))
        assertNotNull(CameraSense.doubt(Double.NaN, 0.0, null))
    }
}
