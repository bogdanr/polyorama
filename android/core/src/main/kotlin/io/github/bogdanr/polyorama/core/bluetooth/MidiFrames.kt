package io.github.bogdanr.polyorama.core.bluetooth

/**
 * Splits a MIDI byte stream into whole channel messages (Bluetooth devices plan v1).
 *
 * Android's BLE MIDI decoder hands over the bytes of a packet as they came: several messages in
 * one call, running status (a pad sends `99 24 7F 26 7F` for two hits), real-time bytes in the
 * middle. One framer per device keeps the running status between calls. System common and SysEx
 * are skipped; clock and active sensing too. Not thread-safe: feed it from one thread.
 */
class MidiFrames(private val transport:Boolean=false) {
    private var status = 0          // running status (0x80..0xEF), 0 = none
    private val data = IntArray(2)
    private var have = 0
    private var inSysex = false

    /** Calls [out] with (status, data1, data2) for each complete channel message; data2 is 0 for 2-byte ones. */
    fun feed(msg: ByteArray, off: Int, count: Int, out: (Int, Int, Int) -> Unit) {
        for (i in off until off + count) {
            val b = msg[i].toInt() and 0xFF
            when {
                b >= 0xF8 -> { if(transport && b in 0xfa..0xfc)out(b,0,0) }                                       // real-time: clock, start, sensing
                b == 0xF0 -> { inSysex = true; status = 0 }
                b == 0xF7 -> inSysex = false
                b >= 0xF1 -> { status = 0; inSysex = false }          // system common cancels running status
                b >= 0x80 -> { status = b; have = 0; inSysex = false }
                inSysex || status == 0 -> {}
                else -> {
                    data[have++] = b
                    if (have == size(status)) {
                        out(status, data[0], if (have == 2) data[1] else 0)
                        have = 0
                    }
                }
            }
        }
    }

    private fun size(st: Int) = when (st and 0xF0) { 0xC0, 0xD0 -> 1; else -> 2 }

    companion object {
        private val NOTES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        fun noteName(n: Int) = NOTES[n % 12] + (n / 12 - 1)
    }
}
