package io.github.bogdanr.polyorama.core.gamepad

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Ds4ReportTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    /** The first report of the S0 capture (p3, DS4 v2 over Bluetooth, a finger on the touchpad). */
    private val bt = hex(
        "11c000857e7f7b080038000058230283ff1700b3ff230bde1520ec0000000000080000042900efb2198000000031" +
            "00eeb219800000003800eeb219800000003f00edb219800000000000bd080f59"
    )

    @Test
    fun readsTheBluetoothReport() {
        val r = Ds4Report()
        assertTrue(r.parse(bt))
        assertTrue(r.bluetooth)
        assertEquals(0, r.buttons)
        assertEquals(0, r.hatX); assertEquals(0, r.hatY)
        assertEquals((0x85 - 128) / 127f, r.lx, 1e-4f)
        assertEquals((0x7e - 128) / 127f, r.ly, 1e-4f)
        assertEquals(0f, r.l2); assertEquals(0f, r.r2)
        // at rest in a hand: about 1 g
        val g = sqrt(r.accel.sumOf { (it * it).toDouble() })
        assertEquals(0.98, g, 0.03)
        assertEquals(90, r.battery)          // what the kernel's sysfs said at the same time
        assertFalse(r.cable)
        assertTrue(r.touchDown[0]); assertFalse(r.touchDown[1])
        assertEquals(0x2ef, r.touchX[0]); assertEquals(0x19b, r.touchY[0])
    }

    @Test
    fun aBadCrcIsDropped() {
        val b = bt.copyOf(); b[20] = (b[20] + 1).toByte()
        assertFalse(Ds4Report().parse(b))
    }

    @Test
    fun buttonsAndHat() {
        val b = bt.copyOf()
        b[7] = (0x20 or 2).toByte()          // cross + hat east
        b[8] = 0x81.toByte()                 // L1 + R3
        b[9] = (0x38 or 3).toByte()          // PS + touchpad click
        val r = Ds4Report()
        fixCrc(b)
        assertTrue(r.parse(b))
        assertTrue(r.held(Ds4Report.Button.CROSS)); assertTrue(r.held(Ds4Report.Button.RIGHT))
        assertTrue(r.held(Ds4Report.Button.L1)); assertTrue(r.held(Ds4Report.Button.R3))
        assertTrue(r.held(Ds4Report.Button.PS)); assertTrue(r.held(Ds4Report.Button.PAD))
        assertFalse(r.held(Ds4Report.Button.CIRCLE)); assertFalse(r.held(Ds4Report.Button.UP))
        assertEquals(1, r.hatX); assertEquals(0, r.hatY)
    }

    @Test
    fun usbReportHasTheSamePayload() {
        val u = ByteArray(64); System.arraycopy(bt, 2, u, 0, 64); u[0] = 0x01
        val r = Ds4Report()
        assertTrue(r.parse(u))
        assertFalse(r.bluetooth)
        assertEquals(0x2ef, r.touchX[0])
    }

    @Test
    fun outputReportCarriesColourMotorsAndCrc() {
        val o = Ds4Report.output(true, 0x00E5FF, 0.5f, 1f)
        assertEquals(0x11, o[0].toInt())
        assertEquals(0x07, o[3].toInt())
        assertEquals(127, o[6].toInt() and 0xFF); assertEquals(255, o[7].toInt() and 0xFF)
        assertEquals(0x00, o[8].toInt()); assertEquals(0xE5, o[9].toInt() and 0xFF); assertEquals(0xFF, o[10].toInt() and 0xFF)
        val c = java.util.zip.CRC32(); c.update(0xA2); c.update(o, 0, 74)
        val got = (0..3).fold(0L) { a, k -> a or ((o[74 + k].toLong() and 0xFF) shl (8 * k)) }
        assertEquals(c.value, got)
    }

    private fun fixCrc(b: ByteArray) {
        val c = java.util.zip.CRC32(); c.update(0xA1); c.update(b, 0, 74)
        for (k in 0..3) b[74 + k] = (c.value shr (8 * k)).toByte()
    }
}
