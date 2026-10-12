package io.github.bogdanr.polyorama.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NtpTest {
    private val utc = 1_760_000_123_456_789_012L

    @Test
    fun timestampRoundTripIsExact() {
        val d = ByteArray(48)
        for (ns in listOf(utc, utc + 1, utc + 999_999_999, 0L, 2_085_978_495_999_999_999L)) {
            NtpCodec.writeTimestamp(d, 32, ns)
            assertEquals(ns, NtpCodec.readTimestamp(d, 32))
        }
    }

    @Test
    fun offsetAndRttFromAKnownExchange() {
        // Local clock is 5 s behind UTC; 3 ms up, 7 ms down, 1 ms in the server.
        val t1 = 1_000_000_000_000L
        val up = 3_000_000L; val srv = 1_000_000L; val down = 7_000_000L
        val trueOffset = utc - t1
        val s = NtpCodec.parse(NtpCodec.reply(utc + up, utc + up + srv), t1, t1 + up + srv + down)!!
        assertEquals(10_000_000L, s.rttNs)
        // Asymmetry (3 vs 7 ms) biases the offset by (up - down) / 2 = -2 ms.
        assertEquals(trueOffset + (up - down) / 2, s.offsetNs)
    }

    @Test
    fun rejectsNonServerAndKissOfDeath() {
        val good = NtpCodec.reply(utc, utc)
        assertTrue(NtpCodec.parse(good, 0, 1) != null)
        assertNull(NtpCodec.parse(good.copyOf().also { it[0] = 0x23 }, 0, 1)) // client mode
        assertNull(NtpCodec.parse(good.copyOf().also { it[1] = 0 }, 0, 1)) // stratum 0 (KoD)
        assertNull(NtpCodec.parse(good.copyOf().also { it[0] = (0xc0 or 4).toByte() }, 0, 1)) // unsynced
        assertNull(NtpCodec.parse(ByteArray(10), 0, 1))
    }

    @Test
    fun burstSkipsTimeouts() {
        var k = 0
        val src = NtpSource { if (k++ % 2 == 0) null else NtpSample(0, 10, 10, 2) }
        assertEquals(4, src.burst(8, sleep = {}).size)
    }
}
