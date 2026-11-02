package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.bluetooth.BtKind
import io.github.bogdanr.polyorama.core.bluetooth.BtUse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BtUseTest {
    @Test
    fun roundTripKeepsOddNames() {
        val u = BtUse("u-3f2a", BtKind.SPEAKER, "soundcore Motion 300 & co=1")
        assertEquals(u, BtUse.decode(u.encode()))
    }

    @Test
    fun onlyRoomDevicesRoam() {
        assertNull(BtUse.decode(BtUse("u1", BtKind.GAMEPAD, "Wireless Controller").encode()))
        assertNull(BtUse.decode("kind=speaker&name=x"))
        assertNull(BtUse.decode(null))
        assertEquals(BtKind.HEADBAND, BtUse.decode("on=u1&kind=headband&name=MuseS")?.kind)
        assertEquals(BtKind.MIDI, BtUse.decode("on=u1&kind=midi&name=microKEY2-49%20Air")?.kind)
    }
}
