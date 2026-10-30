package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.bluetooth.BtKind
import io.github.bogdanr.polyorama.core.bluetooth.BtKinds
import io.github.bogdanr.polyorama.core.bluetooth.BtLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Bluetooth devices plan v1, BT1: what a device is, and which projector it belongs to. */
class BluetoothKindsTest {
    @Test
    fun ownersDevicesAreRecognised() {
        // Soundcore speakers: audio/video, loudspeaker (service bits: rendering + audio).
        assertEquals(BtKind.SPEAKER, BtKinds.classify(0x240414, name = "Soundcore Motion X600"))
        // DualShock 4: peripheral, gamepad.
        assertEquals(BtKind.GAMEPAD, BtKinds.classify(0x002508, name = "Wireless Controller"))
        // microKEY Air: BLE, no class, the MIDI service in its advertising.
        assertEquals(BtKind.MIDI, BtKinds.classify(null, listOf(BtKinds.MIDI_SERVICE), "microKEY2-49 Air"))
        // Muse S: BLE, 16-bit 0xFE8D, or only its name when the scan record was cut short.
        assertEquals(BtKind.HEADBAND, BtKinds.classify(null, listOf("fe8d"), "MuseS-1A2B"))
        assertEquals(BtKind.HEADBAND, BtKinds.classify(null, emptyList(), "MuseS-1A2B"))
    }

    @Test
    fun projectorsAreNeverSpeakers() {
        // HY300s advertise an A2DP sink (seen on p3's scan, 2026-10-30).
        for (n in listOf("Projector2", "HY300Pro", "HY450MAX", "Proiector 1"))
            assertEquals(BtKind.OTHER, BtKinds.classify(0x240414, listOf("110b"), n), n)
    }

    @Test
    fun classOfDeviceCoversTheCommonCases() {
        assertEquals(BtKind.HEADPHONES, BtKinds.classify(0x240418))
        assertEquals(BtKind.HEADPHONES, BtKinds.classify(0x200404))
        assertEquals(BtKind.SPEAKER, BtKinds.classify(0x24041C))
        assertEquals(BtKind.KEYBOARD, BtKinds.classify(0x002540))
        assertEquals(BtKind.REMOTE, BtKinds.classify(0x00250C))
        assertEquals(BtKind.OTHER, BtKinds.classify(0x5A020C, name = "Pixel 8"))
    }

    @Test
    fun servicesAndNamesFillInWhenTheClassSaysNothing() {
        assertEquals(BtKind.SPEAKER, BtKinds.classify(0, listOf("110B")))
        assertEquals(BtKind.MIDI, BtKinds.classify(0x240404, listOf(BtKinds.MIDI_SERVICE)))
        assertEquals(BtKind.GAMEPAD, BtKinds.classify(null, emptyList(), "DualSense Wireless Controller"))
        assertEquals(BtKind.OTHER, BtKinds.classify(null))
    }

    @Test
    fun linkAndHint() {
        assertEquals(BtLink.BOND, BtKind.SPEAKER.link)
        assertEquals(BtLink.MIDI, BtKind.MIDI.link)
        assertEquals(BtLink.GATT, BtKind.HEADBAND.link)
        assertEquals("bt_hint_gamepad", BtKind.GAMEPAD.hintKey)
        assertEquals(BtKind.HEADBAND, BtKind.of("headband"))
        assertNull(BtKind.of("toaster"))
    }

    @Test
    fun closestProjectorIsStableAcrossScans() {
        assertNull(BtKinds.closestUnit(emptyMap()))
        assertEquals("p2", BtKinds.closestUnit(mapOf("p1" to -80, "p2" to -55, "p3" to -70)))
        // p1 suggested, p3 now 4 dB better: stays p1.
        assertEquals("p1", BtKinds.closestUnit(mapOf("p1" to -62, "p3" to -58), current = "p1"))
        // 6 dB or more: moves.
        assertEquals("p3", BtKinds.closestUnit(mapOf("p1" to -66, "p3" to -58), current = "p1"))
        // The suggested unit no longer hears it: the best one.
        assertEquals("p3", BtKinds.closestUnit(mapOf("p3" to -58), current = "p1"))
    }
}
