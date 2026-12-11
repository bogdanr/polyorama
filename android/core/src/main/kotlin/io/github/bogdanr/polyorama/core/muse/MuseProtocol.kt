package io.github.bogdanr.polyorama.core.muse

/**
 * The Muse 2 / Muse S (classic firmware) BLE protocol, as muse-js and BrainFlow read it (Muse plan
 * v1, MU1). Service 0xFE8D, one characteristic per stream, every packet starts with a big-endian
 * 16-bit sequence number. MU0 checks it against the owner's Muse S on a unit; the newer "Athena"
 * firmware uses a different layout and is not decoded here.
 */
object MuseProtocol {
    const val SERVICE = "0000fe8d-0000-1000-8000-00805f9b34fb"
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"
    private fun ch(x: Int) = "273e%04x-4c4d-454d-96be-f03bac821358".format(x)

    val CONTROL = ch(0x0001)
    /** EEG TP9, AF7, AF8, TP10, AUX (right aux, the micro-USB electrode). */
    val EEG = listOf(ch(0x0003), ch(0x0004), ch(0x0005), ch(0x0006), ch(0x0007))
    val GYRO = ch(0x0009)
    val ACCEL = ch(0x000a)
    val TELEMETRY = ch(0x000b)
    /** PPG (only with preset p50 and up): red, infrared, ambient as measured ([MuseOptics.RED] for why). */
    val PPG = listOf(ch(0x000f), ch(0x0010), ch(0x0011))
    /** Everything the hub subscribes to, in order. */
    val NOTIFY get() = listOf(CONTROL, TELEMETRY, ACCEL, GYRO) + EEG + PPG

    const val EEG_HZ = 256
    const val EEG_PER_PACKET = 12
    const val PPG_HZ = 64
    const val PPG_PER_PACKET = 6
    const val IMU_HZ = 52
    const val IMU_PER_PACKET = 3

    val EEG_NAMES = listOf("TP9", "AF7", "AF8", "TP10", "AUX")
    const val EEG_UV_PER_LSB = 0.48828125
    const val ACCEL_G_PER_LSB = 0.0000610352
    const val GYRO_DPS_PER_LSB = 0.0074768

    /** Halt the stream. */
    const val CMD_HALT = "h"
    /** Firmware version (JSON reply on the control characteristic). */
    const val CMD_VERSION = "v1"
    /** Status: battery, serial, preset (JSON reply). */
    const val CMD_STATUS = "s"
    /** Start / resume the stream. */
    const val CMD_START = "d"
    /** EEG + PPG + IMU (the Muse S needs p50 for PPG); p21 = EEG + IMU only. */
    const val PRESET_ALL = "p50"
    const val PRESET_EEG = "p21"
    /** Keep-alive the apps send every few seconds while streaming. */
    const val CMD_KEEPALIVE = "k"

    /** Wire form of a command: length byte, ASCII, newline. */
    fun command(cmd: String): ByteArray {
        val b = ByteArray(cmd.length + 2)
        b[0] = (cmd.length + 1).toByte()
        for (i in cmd.indices) b[i + 1] = cmd[i].code.toByte()
        b[b.size - 1] = '\n'.code.toByte()
        return b
    }

    fun seq(p: ByteArray): Int = if (p.size < 2) -1 else ((p[0].toInt() and 0xFF) shl 8) or (p[1].toInt() and 0xFF)

    /** 12 EEG samples in µV into [out]; false when the packet is short. */
    fun eeg(p: ByteArray, out: DoubleArray): Boolean {
        if (p.size < 20) return false
        var o = 0
        var i = 2
        while (o < EEG_PER_PACKET) {
            val a = p[i].toInt() and 0xFF; val b = p[i + 1].toInt() and 0xFF; val c = p[i + 2].toInt() and 0xFF
            out[o++] = (((a shl 4) or (b shr 4)) - 0x800) * EEG_UV_PER_LSB
            out[o++] = ((((b and 0xF) shl 8) or c) - 0x800) * EEG_UV_PER_LSB
            i += 3
        }
        return true
    }

    /** 6 PPG samples (raw 24-bit counts) into [out]. */
    fun ppg(p: ByteArray, out: DoubleArray): Boolean {
        if (p.size < 20) return false
        for (k in 0 until PPG_PER_PACKET) {
            val i = 2 + 3 * k
            out[k] = (((p[i].toInt() and 0xFF) shl 16) or ((p[i + 1].toInt() and 0xFF) shl 8) or (p[i + 2].toInt() and 0xFF)).toDouble()
        }
        return true
    }

    /** 3 samples × xyz into [out] (9 values, x0 y0 z0 x1 …) scaled by [scale]. */
    fun imu(p: ByteArray, scale: Double, out: DoubleArray): Boolean {
        if (p.size < 20) return false
        for (k in 0 until 9) {
            val i = 2 + 2 * k
            out[k] = (((p[i].toInt() shl 8) or (p[i + 1].toInt() and 0xFF)).toShort()).toDouble() * scale
        }
        return true
    }

    class Telemetry(val batteryPct: Double, val fuelGaugeMv: Double, val temperature: Int)

    fun telemetry(p: ByteArray): Telemetry? {
        if (p.size < 10) return null
        fun u16(i: Int) = ((p[i].toInt() and 0xFF) shl 8) or (p[i + 1].toInt() and 0xFF)
        return Telemetry(u16(2) / 512.0, u16(4) * 2.2, u16(8))
    }

    /**
     * Control replies arrive as notifications of up to 19 characters each (first byte = count) that
     * together form one JSON object; [feed] returns the object's text once its closing brace arrives.
     */
    class ControlReader {
        private val sb = StringBuilder()
        fun feed(p: ByteArray): String? {
            if (p.isEmpty()) return null
            val n = minOf(p[0].toInt() and 0xFF, p.size - 1)
            for (i in 1..n) sb.append((p[i].toInt() and 0xFF).toChar())
            val start = sb.indexOf("{")
            val end = sb.indexOf("}", maxOf(start, 0))
            if (start < 0 || end < 0) { if (sb.length > 4096) sb.setLength(0); return null }
            val json = sb.substring(start, end + 1)
            sb.delete(0, end + 1)
            return json
        }
    }

    /** Counts packets lost in a stream from its 16-bit sequence numbers. */
    class SeqGaps {
        private var last = -1
        var packets = 0L; private set
        var lost = 0L; private set
        /** The same packet again (a second link to the band delivers each one twice). */
        fun repeat(seq: Int) = packets > 0 && seq == last

        /** Packets missing just before this one (0 normally). */
        fun add(seq: Int): Int {
            packets++
            val gap = if (last < 0) 0 else ((seq - last - 1) and 0xFFFF).let { if (it > 1000) 0 else it }
            last = seq
            lost += gap
            return gap
        }
        fun reset() { last = -1; packets = 0; lost = 0 }
        val lostPct get() = if (packets + lost == 0L) 0.0 else 100.0 * lost / (packets + lost)
    }
}
