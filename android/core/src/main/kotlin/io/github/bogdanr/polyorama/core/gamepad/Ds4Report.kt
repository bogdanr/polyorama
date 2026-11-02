package io.github.bogdanr.polyorama.core.gamepad

import java.util.zip.CRC32

/**
 * The DualShock 4's own reports, as `/dev/hidrawN` hands them over (Controller Live plan, CL1; spike
 * `ds4-2026-11-02-p3`): Bluetooth input report 0x11 (78 bytes, CRC32 at the end) and USB input
 * report 0x01 (64 bytes). Both carry the same payload, Bluetooth's two bytes later. Android reads
 * buttons and sticks itself but drops the motion sensors on Android 11; the raw report has it all:
 * buttons, sticks, triggers, gyro, accelerometer, two touches, battery and the pad's own clock.
 *
 * [output] builds the report that sets the lightbar and the two rumble motors (works without the
 * kernel's force feedback, which the HY300 kernel lacks). Pure Kotlin, no Android.
 */
class Ds4Report {
    /** Sticks −1..1 (x right, y down, as Android's AXIS_X/Y), triggers 0..1. */
    var lx = 0f; var ly = 0f; var rx = 0f; var ry = 0f
    var l2 = 0f; var r2 = 0f
    /** D-pad: −1/0/1 each (y down). */
    var hatX = 0; var hatY = 0
    /** Held buttons, a bit per [Button]. */
    var buttons = 0
    /** Gyro °/s and acceleration g, pad axes (x right, y up out of the face, z toward the player), uncalibrated. */
    val gyro = FloatArray(3)
    val accel = FloatArray(3)
    /** The pad's clock in [TICK_US] ticks, 16 bits (wraps every ~0.35 s: take differences modulo 65536). */
    var stamp = 0
    /** Up to two touches on the touchpad: down, id, x 0..1919, y 0..941. */
    val touchDown = BooleanArray(2)
    val touchId = IntArray(2)
    val touchX = IntArray(2)
    val touchY = IntArray(2)
    /** Battery: 0..100 (−1 unknown), on the cable (charging or full). */
    var battery = -1
    var cable = false
    var bluetooth = false

    enum class Button(val label: String) {
        SQUARE("□"), CROSS("✕"), CIRCLE("○"), TRIANGLE("△"),
        L1("L1"), R1("R1"), L2("L2"), R2("R2"), SHARE("SHARE"), OPTIONS("OPTIONS"), L3("L3"), R3("R3"),
        PS("PS"), PAD("PAD"), UP("▲"), RIGHT("▶"), DOWN("▼"), LEFT("◀");
        val bit get() = 1 shl ordinal
    }

    fun held(b: Button) = buttons and b.bit != 0

    /**
     * Reads one report from hidraw. Returns false when it isn't a full input report (a short
     * report 0x01 over Bluetooth before the pad switched to 0x11, a bad CRC, anything else).
     */
    fun parse(r: ByteArray, n: Int = r.size): Boolean {
        val o: Int
        when {
            n >= BT_LEN && r[0] == 0x11.toByte() -> {
                if (!crcOk(r, n)) return false
                o = 2; bluetooth = true
            }
            n >= USB_LEN && r[0] == 0x01.toByte() -> { o = 0; bluetooth = false }
            else -> return false
        }
        fun u(i: Int) = r[o + i].toInt() and 0xFF
        fun s16(i: Int) = (u(i) or (u(i + 1) shl 8)).toShort().toInt()
        lx = stick(u(1)); ly = stick(u(2)); rx = stick(u(3)); ry = stick(u(4))
        val b5 = u(5); val b6 = u(6); val b7 = u(7)
        var bits = 0
        // face buttons: bits 4..7 of byte 5 = square, cross, circle, triangle
        for (k in 0..3) if (b5 and (0x10 shl k) != 0) bits = bits or (1 shl k)
        // byte 6: L1 R1 L2 R2 Share Options L3 R3
        for (k in 0..7) if (b6 and (1 shl k) != 0) bits = bits or (1 shl (4 + k))
        if (b7 and 1 != 0) bits = bits or Button.PS.bit
        if (b7 and 2 != 0) bits = bits or Button.PAD.bit
        // hat: 0 = N, clockwise to 7 = NW, 8 = none
        val hat = b5 and 0x0F
        hatX = if (hat in 1..3) 1 else if (hat in 5..7) -1 else 0
        hatY = if (hat == 0 || hat == 1 || hat == 7) -1 else if (hat in 3..5) 1 else 0
        if (hatY < 0) bits = bits or Button.UP.bit
        if (hatX > 0) bits = bits or Button.RIGHT.bit
        if (hatY > 0) bits = bits or Button.DOWN.bit
        if (hatX < 0) bits = bits or Button.LEFT.bit
        buttons = bits
        l2 = u(8) / 255f; r2 = u(9) / 255f
        stamp = u(10) or (u(11) shl 8)
        for (k in 0..2) {
            gyro[k] = s16(13 + 2 * k) / GYRO_PER_DPS * GYRO_SIGN[k]
            accel[k] = s16(19 + 2 * k) / ACCEL_PER_G
        }
        val bat = u(30)
        cable = bat and 0x10 != 0
        val level = bat and 0x0F
        // As the kernel's hid-sony counts it (sysfs said 90 for level 8 on battery): the cable's
        // level runs to 11 = full, the battery's to 9.
        battery = (if (cable) level else level + 1).coerceAtMost(10) * 10
        // The first touch packet (the newest): two fingers, 4 bytes each after the packet counter.
        for (f in 0..1) {
            val at = 35 + 4 * f
            val a = u(at)
            touchDown[f] = a and 0x80 == 0
            touchId[f] = a and 0x7F
            touchX[f] = u(at + 1) or ((u(at + 2) and 0x0F) shl 8)
            touchY[f] = (u(at + 2) shr 4) or (u(at + 3) shl 4)
        }
        return true
    }

    companion object {
        const val BT_LEN = 78
        const val TICK_US = 16.0 / 3
        const val USB_LEN = 64
        /** Nominal scales (±2000 °/s, ±4 g); the pad's own calibration differs by a few %. */
        const val GYRO_PER_DPS = 16.384f
        const val ACCEL_PER_G = 8192f
        /**
         * The gyro's turn direction about x, y, z against the accelerometer's axes (the one place to
         * flip them; checked by tilting the pad on p3: the gyro must turn the model the way gravity
         * then settles it, or the model swings the wrong way first and drifts back).
         */
        val GYRO_SIGN = floatArrayOf(1f, 1f, 1f)
        const val TOUCH_W = 1920
        const val TOUCH_H = 942
        /** Sony's ids: DS4 v1, DS4 v2, the USB wireless adapter. */
        val PRODUCTS = setOf(0x05C4, 0x09CC, 0x0BA0)
        const val SONY = 0x054C

        private fun stick(v: Int) = ((v - 128) / 127f).coerceIn(-1f, 1f)

        private fun crcOk(r: ByteArray, n: Int): Boolean {
            val c = CRC32()
            c.update(0xA1)
            c.update(r, 0, n - 4)
            val want = (r[n - 4].toLong() and 0xFF) or ((r[n - 3].toLong() and 0xFF) shl 8) or
                ((r[n - 2].toLong() and 0xFF) shl 16) or ((r[n - 1].toLong() and 0xFF) shl 24)
            return c.value == want
        }

        /**
         * The lightbar level for a colour as seen on the wall (0xRRGGBB): the LEDs are linear, the wall's
         * colours are gamma-encoded, so sent as they are the pale channels glow too bright and every
         * accent turns whitish; linearised (γ 2.2) the pad shows the same hue as the screen.
         */
        fun led(rgb: Int): Int {
            var out = 0
            for (sh in intArrayOf(16, 8, 0)) {
                val c = (rgb shr sh) and 0xFF
                out = out or ((Math.pow(c / 255.0, 2.2) * 255 + 0.5).toInt() shl sh)
            }
            return out
        }

        /**
         * The output report: lightbar [rgb] (0xRRGGBB), motors 0..1 ([weak] = right, small; [strong] =
         * left, big). [bluetooth] picks report 0x11 (78 bytes with CRC, [pollMs] asks for a report every
         * so many ms) or USB 0x05 (32 bytes).
         */
        fun output(bluetooth: Boolean, rgb: Int, weak: Float, strong: Float, pollMs: Int = 4): ByteArray {
            val b: ByteArray
            val o: Int
            if (bluetooth) {
                b = ByteArray(BT_LEN)
                b[0] = 0x11; b[1] = (0xC0 or pollMs.coerceIn(0, 0x3F)).toByte(); b[2] = 0x20
                o = 3
            } else {
                b = ByteArray(32)
                b[0] = 0x05
                o = 1
            }
            b[o] = 0x07   // rumble + lightbar + flash fields valid
            b[o + 3] = (weak.coerceIn(0f, 1f) * 255).toInt().toByte()
            b[o + 4] = (strong.coerceIn(0f, 1f) * 255).toInt().toByte()
            b[o + 5] = (rgb shr 16).toByte(); b[o + 6] = (rgb shr 8).toByte(); b[o + 7] = rgb.toByte()
            if (bluetooth) {
                val c = CRC32()
                c.update(0xA2)
                c.update(b, 0, BT_LEN - 4)
                val v = c.value
                for (k in 0..3) b[BT_LEN - 4 + k] = (v shr (8 * k)).toByte()
            }
            return b
        }
    }
}
