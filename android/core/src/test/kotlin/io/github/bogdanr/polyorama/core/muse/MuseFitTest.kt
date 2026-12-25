package io.github.bogdanr.polyorama.core.muse

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals

/** The contact reading under mains hum: what the notch takes out is not a bad contact (owner, 2026-12-25). */
class MuseFitTest {
    /** 10 s of a 12 uV RMS 10 Hz wave with [humRms] uV of 50 Hz on top. */
    private fun fit(humRms: Double): Fit {
        val c = EegChannel()
        for (i in 0 until 10 * c.rate) {
            val t = i.toDouble() / c.rate
            c.add(sqrt(2.0) * (12 * sin(2 * PI * 10 * t) + humRms * sin(2 * PI * 50 * t)))
        }
        return c.fit
    }

    @Test
    fun humTheNotchRemovesIsUsable() {
        assertEquals(Fit.GOOD, fit(5.0))
        assertEquals(Fit.OK, fit(72.0))
        assertEquals(Fit.POOR, fit(200.0))
    }

    /** A laptop on its charger on the lap: 747 uV at one ear, 3 without it (owner, 2026-12-25). */
    @Test
    fun humThatDrownsAnElectrodeIsNamed() {
        val s = MuseSnap()
        s.fit.fill(Fit.GOOD); s.hum.fill(5.0)
        assertEquals(false, s.humming)
        s.fit[0] = Fit.POOR // poor for another reason: hair, movement
        assertEquals(false, s.humming)
        s.hum[0] = 700.0
        assertEquals(true, s.humming)
    }
}
