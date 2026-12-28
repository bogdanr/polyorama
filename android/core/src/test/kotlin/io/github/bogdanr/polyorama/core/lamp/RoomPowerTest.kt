package io.github.bogdanr.polyorama.core.lamp

import io.github.bogdanr.polyorama.core.lamp.LampPolicy.PowerPress
import io.github.bogdanr.polyorama.core.lamp.RoomPower.Key
import io.github.bogdanr.polyorama.core.lamp.RoomPower.Word
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoomPowerTest {
    @Test fun powerTurnsTheWholeRoomOffWhenAnyWallIsLit() {
        // 2026-12-11 22:30: p4/p5 dark for the video on wall 3, p3/p6/p7 lit. Every wall must say OFF.
        assertEquals(PowerPress.OFF, RoomPower.press(true, selfLit = true, othersLit = true, nowMs = 10_000, toldAtMs = -1, litByKeyAtMs = -1))
        assertEquals(PowerPress.OFF, RoomPower.press(true, selfLit = false, othersLit = true, nowMs = 10_000, toldAtMs = -1, litByKeyAtMs = -1))
        assertEquals(PowerPress.OFF, RoomPower.press(true, selfLit = true, othersLit = false, nowMs = 10_000, toldAtMs = -1, litByKeyAtMs = -1))
        // All dark: the room comes on.
        assertEquals(PowerPress.ON, RoomPower.press(true, selfLit = false, othersLit = false, nowMs = 10_000, toldAtMs = -1, litByKeyAtMs = -1))
        // Asleep: Android's own wake.
        assertEquals(PowerPress.NONE, RoomPower.press(false, selfLit = false, othersLit = true, nowMs = 10_000, toldAtMs = -1, litByKeyAtMs = -1))
    }

    @Test fun aWallToldAboutThisPressDoesNotDecideAgain() {
        // The first wall's word arrived before this wall's own reading of the frame: the room is already handled.
        assertEquals(PowerPress.NONE, RoomPower.press(true, false, false, nowMs = 10_000, toldAtMs = 9_900, litByKeyAtMs = -1))
        // A new press after the window decides again.
        assertEquals(PowerPress.ON, RoomPower.press(true, false, false, nowMs = 10_000 + RoomPower.SAME_PRESS_MS, toldAtMs = 10_000, litByKeyAtMs = -1))
        // The IR reader lit this wall with this very frame; a later press is a real off.
        assertEquals(PowerPress.NONE, RoomPower.press(true, true, false, nowMs = 10_250, toldAtMs = -1, litByKeyAtMs = 10_000))
        assertEquals(PowerPress.OFF, RoomPower.press(true, true, false, nowMs = 10_000 + LampPolicy.POWER_SAME_PRESS_MS, toldAtMs = -1, litByKeyAtMs = 10_000))
        // Still dark (the IR reader lost the race): the press turns it on.
        assertEquals(PowerPress.ON, RoomPower.press(true, false, false, nowMs = 10_250, toldAtMs = -1, litByKeyAtMs = 10_000))
    }

    @Test fun aWakeRightAfterThisWallsPowerOffIsIgnored() {
        assertFalse(RoomPower.follow(Word.ON, 10_500, mine = Word.OFF, mineAtMs = 10_000))
        assertFalse(RoomPower.follow(Word.WAKE, 10_500, mine = Word.OFF, mineAtMs = 10_000))
        assertTrue(RoomPower.follow(Word.OFF, 10_500, mine = Word.OFF, mineAtMs = 10_000))
        assertFalse(RoomPower.follow(Word.OFF, 10_500, mine = Word.ON, mineAtMs = 10_000))
        assertTrue(RoomPower.follow(Word.ON, 10_000 + RoomPower.SAME_PRESS_MS, mine = Word.OFF, mineAtMs = 10_000))
        assertTrue(RoomPower.follow(Word.WAKE, 10_500, mine = null, mineAtMs = -1))
    }

    @Test fun onlyHomeAndPowerLightADarkWallWhileAnotherIsLit() {
        // sunxi-ir (H726, Linux codes)
        assertEquals(Key.HOME, RoomPower.key(RoomPower.IR_DEVICE, 102))
        assertEquals(Key.POWER, RoomPower.key(RoomPower.IR_DEVICE, 116))
        for (c in listOf(103, 105, 106, 108, 113, 114, 115, 158, 352, -1)) assertEquals(Key.OTHER, RoomPower.key(RoomPower.IR_DEVICE, c), "linux $c")
        // sunxi-ir-uinput (H713, the vendor's table)
        assertEquals(Key.HOME, RoomPower.key(RoomPower.IR_UINPUT_DEVICE, 3))
        assertEquals(Key.POWER, RoomPower.key(RoomPower.IR_UINPUT_DEVICE, 116))
        for (c in listOf(4, 19, 20, 21, 22, 23, 24, 25, 164, -1)) assertEquals(Key.OTHER, RoomPower.key(RoomPower.IR_UINPUT_DEVICE, c), "uinput $c")
        // Android key codes at the black screen
        assertEquals(Key.HOME, RoomPower.androidKey(3))
        assertEquals(Key.OTHER, RoomPower.androidKey(24))
        assertEquals(Key.OTHER, RoomPower.androidKey(19))

        assertFalse(RoomPower.keyLights(Key.OTHER, othersLit = true)) // volume in YouTube on another wall
        assertTrue(RoomPower.keyLights(Key.HOME, othersLit = true))
        assertTrue(RoomPower.keyLights(Key.OTHER, othersLit = false)) // a dark room: any key
    }

    @Test fun theButtonOnADarkProjectorLightsItAlone() {
        for (d in listOf("gpio_keys", "sunxi-keyboard")) {
            assertTrue(RoomPower.lightsAlone(d, interactive = true, selfLit = false), d)
            assertFalse(RoomPower.lightsAlone(d, interactive = true, selfLit = true), d) // lit: the room goes off
            assertFalse(RoomPower.lightsAlone(d, interactive = false, selfLit = false), d) // asleep: Android's own wake
        }
        for (d in listOf(RoomPower.IR_DEVICE, RoomPower.IR_UINPUT_DEVICE, "mini keyboard")) assertFalse(RoomPower.lightsAlone(d, true, false), d)
    }

    @Test fun wordsRoundTrip() {
        for (w in Word.entries) assertEquals(w, Word.of(w.word))
        assertEquals(null, Word.of("standby"))
    }
}
