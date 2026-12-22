package io.github.bogdanr.polyorama.core.cast

/**
 * RTP packets back in order. A packet that is missing is waited for until [HOLD] later ones are in (about 10 ms
 * of a moving picture), then given up. [out] gets each payload, [lost] is called where packets are missing.
 */
class RtpOrder(private val out: (ByteArray, Int, Int) -> Unit, private val lost: (Int) -> Unit) {
    private val held = arrayOfNulls<ByteArray>(SLOTS)
    private var waiting = 0
    private var next = -1

    var packets = 0L; private set
    var missing = 0L; private set

    fun packet(d: ByteArray, len: Int) {
        if (len < 12 || (d[0].toInt() and 0xC0) != 0x80) return
        packets++
        val seq = u16(d, 2)
        if (next < 0) next = seq
        val ahead = (seq - next) and 0xFFFF
        when {
            ahead == 0 -> { deliver(d, len); next = (next + 1) and 0xFFFF; drain() }
            ahead >= 0x8000 -> {} // late or twice: its place has gone by
            ahead >= SLOTS -> { drop(); lost(ahead); missing += ahead; next = seq; deliver(d, len); next = (next + 1) and 0xFFFF }
            held[seq % SLOTS] == null -> {
                held[seq % SLOTS] = d.copyOf(len); waiting++
                if (waiting >= HOLD) skip()
            }
        }
    }

    /** Gives up on the missing packet: goes on from the next one that is here. */
    private fun skip() {
        var gap = 0
        while (held[next % SLOTS] == null) { next = (next + 1) and 0xFFFF; gap++ }
        missing += gap; lost(gap); drain()
    }

    private fun drain() {
        while (waiting > 0) {
            val p = held[next % SLOTS] ?: return
            held[next % SLOTS] = null; waiting--
            deliver(p, p.size); next = (next + 1) and 0xFFFF
        }
    }

    private fun drop() { held.fill(null); waiting = 0 }

    private fun deliver(d: ByteArray, len: Int) {
        var at = 12 + 4 * (d[0].toInt() and 0x0F)
        if (d[0].toInt() and 0x10 != 0) { if (at + 4 > len) return; at += 4 + 4 * u16(d, at + 2) }
        val end = if (d[0].toInt() and 0x20 != 0) len - (d[len - 1].toInt() and 0xFF) else len
        if (at < end) out(d, at, end - at)
    }

    companion object {
        /** A power of two, so a sequence number keeps its slot across 65535 -> 0. */
        private const val SLOTS = 64
        const val HOLD = 16
        internal fun u16(d: ByteArray, at: Int) = ((d[at].toInt() and 0xFF) shl 8) or (d[at + 1].toInt() and 0xFF)
    }
}

/**
 * The picture and the sound out of a Wi-Fi Display transport stream (H.264 and uncompressed sound).
 * The buffers given to [onVideo] and [onAudio] are used again: copy what must stay.
 */
class WfdStream(
    /** One whole picture, H.264 with start codes: data, length, its time in µs. */
    private val onVideo: (ByteArray, Int, Long) -> Unit,
    /** Samples as sent (16 bit, high byte first, left and right): data, first byte, length, their time in µs. */
    private val onAudio: (ByteArray, Int, Int, Long) -> Unit,
    /** A picture was damaged and left out: the ones after it need a whole one. */
    private val onDamage: () -> Unit,
) {
    private var pmt = -1
    private var videoPid = -1
    private var audioPid = -1
    private val video = Pes(256 * 1024) { d, n, t -> onVideo(d, n, t) }
    private val audio = Pes(16 * 1024) { d, n, t -> if (n > LPCM_HEAD) onAudio(d, LPCM_HEAD, n - LPCM_HEAD, t) }

    /** What the stream holds, for the log: stream types as the phone names them. */
    var kinds = ""; private set

    /** Whole transport packets, as an RTP packet carries them. */
    fun feed(d: ByteArray, off: Int, len: Int) {
        var p = off
        while (p + 188 <= off + len) { if (d[p] == 0x47.toByte()) { packet(d, p); p += 188 } else p++ }
    }

    /** Packets are missing here: whatever is half collected is damaged. */
    fun lost() { video.drop(); audio.drop(); onDamage() }

    private fun packet(d: ByteArray, p: Int) {
        if (d[p + 1].toInt() and 0x80 != 0) return
        val start = d[p + 1].toInt() and 0x40 != 0
        val pid = RtpOrder.u16(d, p + 1) and 0x1FFF
        val flags = d[p + 3].toInt()
        if (flags and 0x10 == 0) return // no payload
        var at = p + 4
        if (flags and 0x20 != 0) at += 1 + (d[at].toInt() and 0xFF)
        val end = p + 188
        if (at >= end) return
        when (pid) {
            0 -> if (start) section(d, at, end, 0) { s, e -> if (e - s >= 4) pmt = RtpOrder.u16(d, s + 2) and 0x1FFF }
            pmt -> if (start) section(d, at, end, 2) { s, e -> streams(d, s, e) }
            videoPid -> if (!video.packet(d, at, end, start, flags and 0x0F)) onDamage()
            audioPid -> audio.packet(d, at, end, start, flags and 0x0F)
        }
    }

    /** The entries of a table of kind [id] that fits in one packet, as these do. */
    private inline fun section(d: ByteArray, at: Int, end: Int, id: Int, entries: (Int, Int) -> Unit) {
        val s = at + 1 + (d[at].toInt() and 0xFF)
        if (s + 8 > end || (d[s].toInt() and 0xFF) != id) return
        val e = s + 3 + (RtpOrder.u16(d, s + 1) and 0x0FFF) - 4 // without the checksum
        if (e <= end) entries(s + 8, e)
    }

    private fun streams(d: ByteArray, s: Int, e: Int) {
        if (s + 4 > e) return
        var p = s + 4 + (RtpOrder.u16(d, s + 2) and 0x0FFF)
        var v = -1; var a = -1
        val seen = StringBuilder()
        while (p + 5 <= e) {
            val kind = d[p].toInt() and 0xFF
            val pid = RtpOrder.u16(d, p + 1) and 0x1FFF
            if (kind == H264 && v < 0) v = pid
            if (kind == LPCM && a < 0) a = pid
            seen.append(if (seen.isEmpty()) "" else " ").append("0x").append(kind.toString(16))
            p += 5 + (RtpOrder.u16(d, p + 3) and 0x0FFF)
        }
        kinds = seen.toString()
        if (v != videoPid) { videoPid = v; video.drop() }
        if (a != audioPid) { audioPid = a; audio.drop() }
    }

    /** Puts one stream's pieces together again. A picture's length isn't always said: then the next one's start ends it. */
    private class Pes(size: Int, private val whole: (ByteArray, Int, Long) -> Unit) {
        private var buf = ByteArray(size)
        private var n = 0
        private var need = 0
        private var time = 0L
        private var open = false
        private var count = -1

        /** False: a piece was missing and what was collected is gone. */
        fun packet(d: ByteArray, from: Int, end: Int, start: Boolean, cc: Int): Boolean {
            if (cc == count) return true // sent twice
            val good = count < 0 || cc == (count + 1) and 0x0F
            count = cc
            if (!good) { open = false; n = 0 }
            var at = from
            if (start) {
                flush()
                if (at + 9 > end || d[at].toInt() != 0 || d[at + 1].toInt() != 0 || d[at + 2].toInt() != 1) return good
                val said = RtpOrder.u16(d, at + 4)
                val head = d[at + 8].toInt() and 0xFF
                if (d[at + 7].toInt() and 0x80 != 0 && at + 14 <= end) time = time(d, at + 9)
                need = if (said > 0) said - 3 - head else 0
                open = true
                at += 9 + head
            }
            if (!open || at >= end) return good
            val len = end - at
            if (n + len > buf.size) {
                if (buf.size >= MAX) { drop(); return false }
                buf = buf.copyOf(buf.size * 2)
            }
            System.arraycopy(d, at, buf, n, len); n += len
            if (need in 1..n) { n = need; flush() }
            return good
        }

        private fun flush() { if (open && n > 0) whole(buf, n, time); open = false; n = 0 }

        fun drop() { open = false; n = 0; count = -1 }

        private fun time(d: ByteArray, p: Int): Long {
            fun b(i: Int) = d[p + i].toLong() and 0xFF
            val t = ((b(0) and 0x0E) shl 29) or (b(1) shl 22) or ((b(2) and 0xFE) shl 14) or (b(3) shl 7) or (b(4) shr 1)
            return t * 100 / 9
        }
    }

    companion object {
        private const val H264 = 0x1B
        private const val LPCM = 0x83
        private const val LPCM_HEAD = 4
        private const val MAX = 4 * 1024 * 1024
    }
}

/** What a wall must know about an H.264 picture before it can start a decoder. */
object H264 {
    /** Has [d] a whole picture (IDR), one a decoder can start with? */
    fun isKey(d: ByteArray, len: Int): Boolean { var k = false; units(d, len) { type, _, _ -> if (type == 5) k = true }; return k }

    /** The sequence and picture parameters with their start codes (a decoder's `csd-0`, `csd-1`), or null when it hasn't both. */
    fun parameters(d: ByteArray, len: Int): Pair<ByteArray, ByteArray>? {
        var sps: ByteArray? = null; var pps: ByteArray? = null
        units(d, len) { type, s, e ->
            if (type == 7 && sps == null) sps = START + d.copyOfRange(s, e)
            if (type == 8 && pps == null) pps = START + d.copyOfRange(s, e)
        }
        return Pair(sps ?: return null, pps ?: return null)
    }

    private val START = byteArrayOf(0, 0, 0, 1)

    /** Each unit up to the first slice: type, first byte, end. The slices themselves are long and need no search. */
    private inline fun units(d: ByteArray, len: Int, f: (Int, Int, Int) -> Unit) {
        var s = next(d, 0, len)
        while (s in 0 until len) {
            val type = d[s].toInt() and 0x1F
            if (type in 1..5) { f(type, s, len); return }
            val n = next(d, s, len)
            var e = if (n < 0) len else n - 3
            while (e > s && d[e - 1].toInt() == 0) e--
            f(type, s, e)
            s = n
        }
    }

    /** The byte after the next 00 00 01, or -1. */
    private fun next(d: ByteArray, from: Int, len: Int): Int {
        var i = from
        while (i + 3 < len) { if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) return i + 3; i++ }
        return -1
    }
}
