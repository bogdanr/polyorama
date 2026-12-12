package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.bluetooth.BtKind
import io.github.bogdanr.polyorama.core.bluetooth.BtKinds
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.KeyboardKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Keyboard plan KB1-KB5: a Bluetooth keyboard, classic or BLE, as the room's remote. */
class KeyboardKeysTest {
    @Test
    fun theOwnersKeysMeanWhatHeAskedFor() {
        assertEquals(Key.UP, KeyboardKeys.key(KeyboardKeys.DPAD_UP))
        assertEquals(Key.OK, KeyboardKeys.key(KeyboardKeys.ENTER))
        assertEquals(Key.OK, KeyboardKeys.key(KeyboardKeys.NUMPAD_ENTER))
        assertEquals(Key.BACK, KeyboardKeys.key(KeyboardKeys.ESCAPE))
        assertEquals(Key.BACK, KeyboardKeys.key(KeyboardKeys.DEL))
        assertEquals(Key.NEXT_WALL, KeyboardKeys.key(KeyboardKeys.TAB))
        // The Windows key is Home, and is not swallowed with the other Meta keys.
        assertEquals(Key.HOME, KeyboardKeys.key(KeyboardKeys.META_LEFT))
        assertTrue(KeyboardKeys.isHome(KeyboardKeys.META_RIGHT))
        assertFalse(KeyboardKeys.swallowed(KeyboardKeys.META_LEFT, KeyboardKeys.META_META_ON))
        // Letters and Space stay on the keyboard's own wall.
        assertNull(KeyboardKeys.key(29))   // A
        assertNull(KeyboardKeys.key(62))   // SPACE
        // Volume goes the volume way (PadKeys.VOLUME), never through this map.
        assertNull(KeyboardKeys.key(24))
    }

    @Test
    fun digitsPickTheWallNumberedOnScreen() {
        assertEquals(0, KeyboardKeys.wall(8, 0))       // 1 -> wall index 0 ("1" on the wall)
        assertEquals(8, KeyboardKeys.wall(16, 0))      // 9
        assertNull(KeyboardKeys.wall(7, 0))            // 0: no wall 0
        assertNull(KeyboardKeys.wall(8, KeyboardKeys.META_SHIFT_ON))   // '!'
        assertNull(KeyboardKeys.wall(8, KeyboardKeys.META_CTRL_ON))
        // Numpad: only with Num Lock (off, 8 is Up).
        assertEquals(2, KeyboardKeys.wall(147, KeyboardKeys.META_NUM_LOCK_ON))
        assertNull(KeyboardKeys.wall(147, 0))
    }

    @Test
    fun keysThatOpenAndroidThingsNeverReachIt() {
        assertTrue(KeyboardKeys.swallowed(210, 0))     // calculator
        assertTrue(KeyboardKeys.swallowed(221, 0))     // brightness up
        assertTrue(KeyboardKeys.swallowed(KeyboardKeys.TAB, KeyboardKeys.META_ALT_ON))
        assertTrue(KeyboardKeys.swallowed(29, KeyboardKeys.META_META_ON))   // Meta+A
        assertFalse(KeyboardKeys.swallowed(KeyboardKeys.TAB, 0))            // Tab alone: next wall
        assertFalse(KeyboardKeys.swallowed(84, 0))                          // Search: apps use it
        assertFalse(KeyboardKeys.swallowed(29, KeyboardKeys.META_SHIFT_ON)) // 'A'
    }

    @Test
    fun ourScreensGetTheRemotesKeys() {
        assertEquals(KeyboardKeys.BACK, KeyboardKeys.forScreens(KeyboardKeys.ESCAPE))
        assertEquals(KeyboardKeys.BACK, KeyboardKeys.forScreens(KeyboardKeys.DEL))
        assertEquals(KeyboardKeys.DPAD_CENTER, KeyboardKeys.forScreens(KeyboardKeys.ENTER))
        assertNull(KeyboardKeys.forScreens(KeyboardKeys.DPAD_UP))
    }

    @Test
    fun bleKeyboardsAreKeyboards() {
        // HID over GATT in the advertising, no class, a name that says nothing.
        assertEquals(BtKind.KEYBOARD, BtKinds.classify(null, listOf("1812"), "K-17"))
        // Appearance 0x03C1 (HID keyboard), 0x03C4 (gamepad), 0x0180 (remote).
        assertEquals(BtKind.KEYBOARD, BtKinds.classify(null, emptyList(), "BT5.0 KB", appearance = 0x03C1))
        assertEquals(BtKind.GAMEPAD, BtKinds.classify(null, listOf("1812"), "Pad", appearance = 0x03C4))
        assertEquals(BtKind.REMOTE, BtKinds.classify(null, listOf("1812"), "TV", appearance = 0x0180))
        // A name is enough without either.
        assertEquals(BtKind.KEYBOARD, BtKinds.classify(null, emptyList(), "Bluetooth Keyboard"))
        // A BLE MIDI keyboard stays MIDI.
        assertEquals(BtKind.MIDI, BtKinds.classify(null, listOf(BtKinds.MIDI_SERVICE), "MIDI Keyboard", appearance = 0x03C1))
        // Classic keyboard: peripheral, keyboard bit (Logitech K380: 0x002540).
        assertEquals(BtKind.KEYBOARD, BtKinds.classify(0x002540, name = "Keyboard K380"))
    }

    @Test
    fun appearanceIsReadFromTheRawAdvertising() {
        // flags (02 01 06), 16-bit service list 0x1812 (03 03 12 18), appearance 0x03C1 (03 19 C1 03), name "K" (02 09 4B)
        val adv = byteArrayOf(2, 1, 6, 3, 3, 0x12, 0x18, 3, 0x19, 0xC1.toByte(), 3, 2, 9, 0x4B, 0, 0)
        assertEquals(0x03C1, BtKinds.appearance(adv))
        assertNull(BtKinds.appearance(byteArrayOf(2, 1, 6)))
        assertNull(BtKinds.appearance(byteArrayOf(5, 0x19, 1)))   // cut short
        assertNull(BtKinds.appearance(null))
    }
}
