package io.github.bogdanr.polyorama.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * One SNTP exchange (RFC 4330). [t1Mono] and [t4Mono] are read on the local monotonic clock
 * (ns, e.g. System.nanoTime(), which is also MediaCodec's release-time base); [t2] and [t3] are
 * the server's receive/transmit times as Unix-epoch ns.
 *
 * Show time (UTC ns) = mono + offset. The system clock is never read nor changed (plan v3 4.1).
 */
data class NtpSample(
    val t1Mono: Long,
    val t2: Long,
    val t3: Long,
    val t4Mono: Long,
    val stratum: Int = 2,
) {
    /** Clock offset assuming a symmetric path. Error is at most [rttNs] / 2. */
    val offsetNs: Long get() = ((t2 - t1Mono) + (t3 - t4Mono)) / 2

    /** Round trip minus the server's processing time. */
    val rttNs: Long get() = (t4Mono - t1Mono) - (t3 - t2)

    /** Local time the offset refers to (middle of the exchange). */
    val midMono: Long get() = t1Mono + (t4Mono - t1Mono) / 2
}

/** NTP packet encoding. Pure functions, so tests and the simulator use the exact same code. */
object NtpCodec {
    /** Seconds from 1900-01-01 (NTP era 0) to 1970-01-01. */
    const val NTP_UNIX_DELTA_S = 2_208_988_800L

    fun request(): ByteArray = ByteArray(48).also { it[0] = 0x23 } // LI 0, version 4, mode 3 (client)

    /** Parses a server reply. Null for anything that isn't a usable server answer. */
    fun parse(resp: ByteArray, t1Mono: Long, t4Mono: Long): NtpSample? {
        if (resp.size < 48) return null
        val mode = resp[0].toInt() and 7
        val stratum = resp[1].toInt() and 0xff
        // Mode 4 = server; stratum 0 = kiss-o'-death; leap 3 = server unsynchronized.
        if (mode != 4 || stratum == 0 || stratum > 15 || (resp[0].toInt() and 0xc0) == 0xc0) return null
        val t2 = readTimestamp(resp, 32)
        val t3 = readTimestamp(resp, 40)
        if (t2 <= 0 || t3 < t2) return null
        return NtpSample(t1Mono, t2, t3, t4Mono, stratum)
    }

    /** NTP 64-bit timestamp at [o] → Unix epoch ns (era 0, valid until 2036). */
    fun readTimestamp(d: ByteArray, o: Int): Long {
        val sec = u32(d, o) - NTP_UNIX_DELTA_S
        val frac = u32(d, o + 4)
        return sec * 1_000_000_000L + ((frac * 1_000_000_000L) ushr 32)
    }

    fun writeTimestamp(d: ByteArray, o: Int, unixNs: Long) {
        val sec = Math.floorDiv(unixNs, 1_000_000_000L) + NTP_UNIX_DELTA_S
        val ns = Math.floorMod(unixNs, 1_000_000_000L)
        // Round up so read(write(x)) == x despite the 2^-32 s (0.23 ns) resolution.
        val frac = ((ns shl 32) + 999_999_999L) / 1_000_000_000L
        putU32(d, o, sec)
        putU32(d, o + 4, frac)
    }

    /** A server reply, for tests and the simulator. */
    fun reply(t2: Long, t3: Long, stratum: Int = 2): ByteArray = ByteArray(48).also {
        it[0] = 0x24 // LI 0, version 4, mode 4 (server)
        it[1] = stratum.toByte()
        writeTimestamp(it, 32, t2)
        writeTimestamp(it, 40, t3)
    }

    private fun u32(d: ByteArray, o: Int): Long =
        ((d[o].toLong() and 0xff) shl 24) or ((d[o + 1].toLong() and 0xff) shl 16) or
            ((d[o + 2].toLong() and 0xff) shl 8) or (d[o + 3].toLong() and 0xff)

    private fun putU32(d: ByteArray, o: Int, v: Long) {
        d[o] = (v ushr 24).toByte(); d[o + 1] = (v ushr 16).toByte()
        d[o + 2] = (v ushr 8).toByte(); d[o + 3] = v.toByte()
    }
}

/** Something that answers SNTP queries: the network client, or a simulated server. */
fun interface NtpSource {
    /** One exchange; null on timeout or a bad reply. */
    fun query(): NtpSample?
}

/** Real UDP client. Blocking: call it from a background thread. */
class SntpClient(
    private val host: String,
    private val port: Int = 123,
    private val timeoutMs: Int = 1000,
    private val mono: () -> Long = System::nanoTime,
) : NtpSource {
    override fun query(): NtpSample? = try {
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val addr = InetAddress.getByName(host)
            val resp = DatagramPacket(ByteArray(48), 48)
            val t1 = mono()
            s.send(DatagramPacket(NtpCodec.request(), 48, addr, port))
            try {
                s.receive(resp)
            } catch (e: SocketTimeoutException) {
                return null
            }
            NtpCodec.parse(resp.data, t1, mono())
        }
    } catch (e: Exception) {
        null
    }
}

/** [n] queries [gapMs] apart (plan v3 4.1: 8 samples, the filter keeps the lowest RTT). */
fun NtpSource.burst(n: Int = 8, gapMs: Long = 40, sleep: (Long) -> Unit = Thread::sleep): List<NtpSample> =
    (0 until n).mapNotNull { i -> query().also { if (i < n - 1) sleep(gapMs) } }
