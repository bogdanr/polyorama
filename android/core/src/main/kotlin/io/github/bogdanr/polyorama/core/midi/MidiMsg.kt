package io.github.bogdanr.polyorama.core.midi

/**
 * One MIDI message as [MidiFrames] hands it on: a channel message (status 0x80-0xEF with its one or
 * two data bytes) or a one-byte transport message (FA Start, FB Continue, FC Stop).
 */
data class MidiMsg(val status: Int, val d1: Int = 0, val d2: Int = 0) {
    /** The message type without the channel (0x90, 0xB0, …), or the whole status for system ones. */
    val type: Int get() = if (status >= 0xF0) status else status and 0xF0
    /** 1-16; 0 for a system message. */
    val ch: Int get() = if (status >= 0xF0) 0 else (status and 0x0F) + 1
    val noteOn: Boolean get() = type == 0x90 && d2 > 0
    val noteOff: Boolean get() = type == 0x80 || (type == 0x90 && d2 == 0)
    val isNote: Boolean get() = type == 0x90 || type == 0x80
    val isCc: Boolean get() = type == 0xB0
    val isTransport: Boolean get() = status in 0xFA..0xFC

    /** The words the API, the events and the log use. */
    val kind: String get() = when {
        noteOn -> "note_on"
        noteOff -> "note_off"
        type == 0xA0 -> "poly_pressure"
        type == 0xB0 -> "cc"
        type == 0xC0 -> "program"
        type == 0xD0 -> "pressure"
        type == 0xE0 -> "bend"
        status == 0xFA -> "start"
        status == 0xFB -> "continue"
        status == 0xFC -> "stop"
        else -> "other"
    }

    /** The number the message is about: the note, the controller, the program; -1 for bend, pressure and transport. */
    val num: Int get() = when (type) { 0x80, 0x90, 0xA0, 0xB0, 0xC0 -> d1; else -> -1 }

    /** Its value: velocity, controller value, pressure, or bend 0-16383 (8192 = centre). */
    val value: Int get() = when (type) {
        0x80 -> 0
        0x90, 0xA0, 0xB0 -> d2
        0xC0, 0xD0 -> d1
        0xE0 -> d1 or (d2 shl 7)
        else -> 0
    }

    val size: Int get() = when {
        status >= 0xF0 -> 1
        type == 0xC0 || type == 0xD0 -> 2
        else -> 3
    }

    fun bytes(): ByteArray = byteArrayOf(status.toByte(), d1.toByte(), d2.toByte()).copyOf(size)
    fun hex(): String = bytes().joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    /** One line for a person: "note on 36 vel 100 ch 10", "cc 30 = 64 ch 1". */
    fun describe(): String = when (kind) {
        "note_on" -> "note on $d1 (${MidiFrames.noteName(d1)}) vel $d2 ch $ch"
        "note_off" -> "note off $d1 (${MidiFrames.noteName(d1)}) ch $ch"
        "cc" -> "cc $d1 = $d2 ch $ch"
        "program" -> "program $d1 ch $ch"
        "pressure" -> "pressure $d1 ch $ch"
        "poly_pressure" -> "pressure $d1 = $d2 ch $ch"
        "bend" -> "bend ${value - 8192} ch $ch"
        else -> kind
    }

    companion object {
        /** "99 24 7f", "99247F" or "99:24:7f" to bytes; null if it is not whole hex bytes (max 4096). */
        fun parseHex(s: String): ByteArray? {
            val clean = s.filter { !it.isWhitespace() && it != ':' && it != ',' && it != '-' }
            if (clean.isEmpty() || clean.length % 2 != 0 || clean.length > 8192) return null
            return ByteArray(clean.length / 2) { i ->
                (clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null).toByte()
            }
        }
    }
}
