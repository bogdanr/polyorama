package io.github.bogdanr.polyorama.probe

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Minimal SNTP client (plan v3 4.1). Never touches the system clock: the result is an offset
 * from the monotonic clock, so show time (Unix epoch, ns) = System.nanoTime() + offsetNs.
 * System.nanoTime() is also the time base of MediaCodec frame release times.
 */
object Sntp {
    class Result(val offsetNs: Long, val rttNs: Long, val stratum: Int)

    /** Best (lowest round trip) of [n] queries to [host]. Null if none answered. */
    fun best(host: String, n: Int = 8): Result? {
        var best: Result? = null
        repeat(n) {
            val r = try { once(host) } catch (e: Exception) { null }
            if (r != null && (best == null || r.rttNs < best!!.rttNs)) best = r
            Thread.sleep(40)
        }
        return best
    }

    fun once(host: String, timeoutMs: Int = 1000): Result? {
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val req = ByteArray(48).also { it[0] = 0x23 } // LI 0, version 4, mode 3 (client)
            val addr = InetAddress.getByName(host)
            val resp = DatagramPacket(ByteArray(48), 48)
            val t1 = System.nanoTime()
            s.send(DatagramPacket(req, 48, addr, 123))
            try {
                s.receive(resp)
            } catch (e: SocketTimeoutException) {
                return null
            }
            val t4 = System.nanoTime()
            val d = resp.data
            val stratum = d[1].toInt() and 0xff
            if ((d[0].toInt() and 7) != 4 || stratum == 0) return null
            val t2 = ntpNs(d, 32) // server receive
            val t3 = ntpNs(d, 40) // server transmit
            return Result(((t2 - t1) + (t3 - t4)) / 2, (t4 - t1) - (t3 - t2), stratum)
        }
    }

    private fun u32(d: ByteArray, o: Int): Long =
        ((d[o].toLong() and 0xff) shl 24) or ((d[o + 1].toLong() and 0xff) shl 16) or
            ((d[o + 2].toLong() and 0xff) shl 8) or (d[o + 3].toLong() and 0xff)

    /** NTP timestamp (seconds since 1900 + 2^-32 fraction) to Unix epoch ns. */
    private fun ntpNs(d: ByteArray, o: Int): Long =
        (u32(d, o) - 2_208_988_800L) * 1_000_000_000L + ((u32(d, o + 4) * 1_000_000_000L) ushr 32)
}
