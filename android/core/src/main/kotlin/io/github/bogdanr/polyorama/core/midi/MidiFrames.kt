package io.github.bogdanr.polyorama.core.midi

/**
 * Splits a MIDI byte stream into whole channel messages (Bluetooth devices plan v1; SMC-PAD plan PD0).
 *
 * Android's BLE MIDI decoder hands over the bytes of a packet as they came: several messages in
 * one call, running status (a pad sends `99 24 7F 26 7F` for two hits), real-time bytes in the
 * middle. One framer per device keeps the running status between calls. System common is skipped;
 * clock and active sensing too. With [transport], Start, Continue and Stop (FA-FC) are handed on as
 * one-byte messages. With [sysex], a whole System Exclusive message (F0 … F7, both included) is
 * handed on once its F7 arrives, even across calls (the SMC-PAD's LED replies on USB, PD7); one
 * longer than [SYSEX_MAX] bytes is dropped. Not thread-safe: feed it from one thread.
 */
class MidiFrames(private val transport: Boolean = false, private val sysex: ((ByteArray) -> Unit)? = null) {
    private var status = 0          // running status (0x80..0xEF), 0 = none
    private val data = IntArray(2)
    private var have = 0
    private var inSysex = false
    private var sx: java.io.ByteArrayOutputStream? = null

    /** Calls [out] with (status, data1, data2) for each complete channel message; data2 is 0 for 2-byte ones. */
    fun feed(msg: ByteArray, off: Int, count: Int, out: (Int, Int, Int) -> Unit) {
        for (i in off until off + count) {
            val b = msg[i].toInt() and 0xFF
            when {
                b >= 0xF8 -> { if (transport && b in 0xFA..0xFC) out(b, 0, 0) }    // real-time: clock, start, sensing
                b == 0xF0 -> { inSysex = true; status = 0; sx = if (sysex != null) java.io.ByteArrayOutputStream().also { it.write(b) } else null }
                b == 0xF7 -> { if (inSysex) endSysex(); inSysex = false }
                b >= 0xF1 -> { status = 0; inSysex = false; sx = null }          // system common cancels running status
                b >= 0x80 -> { status = b; have = 0; inSysex = false; sx = null }
                inSysex -> sx?.let { s -> if (s.size() >= SYSEX_MAX) sx = null else s.write(b) }
                status == 0 -> {}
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

    private fun endSysex() {
        val s = sx ?: return
        sx = null
        s.write(0xF7)
        sysex?.invoke(s.toByteArray())
    }

    private fun size(st: Int) = when (st and 0xF0) { 0xC0, 0xD0 -> 1; else -> 2 }

    companion object {
        /** The longest SysEx kept (the SMC-PAD's whole config read is about 1.5 KB). */
        const val SYSEX_MAX = 8192
        private val NOTES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        fun noteName(n: Int) = NOTES[n % 12] + (n / 12 - 1)
    }
}
