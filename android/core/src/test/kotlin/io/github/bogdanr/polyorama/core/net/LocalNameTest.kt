package io.github.bogdanr.polyorama.core.net

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalNameTest {
    private val me = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 11))
    private val other = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 12))
    private val mdns = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 50)), 5353)

    /** A query as a browser's resolver sends it; [second] reuses ".local" of the first name by pointer. */
    private fun query(name: String, type: Int, second: Pair<String, Int>? = null, id: Int = 0): ByteArray {
        val o = ByteArrayOutputStream()
        fun w16(v: Int) { o.write(v shr 8); o.write(v) }
        w16(id); w16(0); w16(if (second != null) 2 else 1); w16(0); w16(0); w16(0)
        var localAt = 0
        name.split('.').forEach { l -> if (l.lowercase() == "local") localAt = o.size(); o.write(l.length); o.write(l.toByteArray()) }
        o.write(0); w16(type); w16(0x8001) // "unicast answer welcome" bit set, as Apple devices do
        if (second != null) {
            val host = second.first.removeSuffix(".local")
            o.write(host.length); o.write(host.toByteArray()); w16(0xC000 or localAt)
            w16(second.second); w16(1)
        }
        return o.toByteArray()
    }

    private fun responder(preferred: Boolean = true, own: String? = "polyorama-2.local") =
        LocalNameResponder("polyorama.local", { own }, { me }, { preferred }, {})

    @Test
    fun readsQueriesWithUpperCaseAndCompressedNames() {
        val q = query("Polyorama.LOCAL", MdnsCodec.A, "polyorama-2.local" to MdnsCodec.AAAA)
        val m = assertNotNull(MdnsCodec.parse(q, q.size))
        assertEquals(false, m.response)
        assertEquals(listOf("polyorama.local" to MdnsCodec.A, "polyorama-2.local" to MdnsCodec.AAAA), m.questions.map { it.name to it.type })
    }

    @Test
    fun brokenPacketsAreIgnored() {
        val q = query("polyorama.local", MdnsCodec.A)
        for (n in 0 until q.size) assertNull(MdnsCodec.parse(q, n), "cut at $n")
        val loop = q.copyOf().also { it[12] = 0xC0.toByte(); it[13] = 12 } // a name that points at itself
        assertNull(MdnsCodec.parse(loop, loop.size))
        assertTrue(responder().onPacket(ByteArray(40) { 0xff.toByte() }, 40, mdns, me, 0).isEmpty())
    }

    @Test
    fun answerCarriesTheAddressAndSaysThereIsNoIpv6() {
        val a = MdnsCodec.answer("polyorama.local", MdnsCodec.A, me.address, 60)
        val m = assertNotNull(MdnsCodec.parse(a, a.size))
        assertTrue(m.response)
        assertEquals(listOf("polyorama.local"), m.answers)
        // header: authoritative response, one answer + one additional, no question
        assertContentEquals(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 1), a.copyOf(12))
        // A record right after the name (12 + 17 bytes): type 1, class IN without the flush bit, ttl 60, 4 bytes
        assertContentEquals(byteArrayOf(0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 10, 0, 0, 11), a.copyOfRange(29, 43))
        // NSEC: pointer to the name, type 47, ttl 60, rdata = pointer + window 0, 1 byte, bit for A
        assertContentEquals(byteArrayOf(0xC0.toByte(), 12, 0, 47, 0, 1, 0, 0, 0, 60, 0, 5, 0xC0.toByte(), 12, 0, 1, 0x40), a.copyOfRange(43, a.size))

        // Asked for IPv6: "none" is the answer, the IPv4 address rides along.
        val v6 = MdnsCodec.answer("polyorama.local", MdnsCodec.AAAA, me.address, 60)
        assertEquals(47, v6[30].toInt())
        assertEquals(listOf<String>(), MdnsCodec.parse(v6, v6.size)!!.answers)
        assertContentEquals(me.address, v6.copyOfRange(v6.size - 4, v6.size))
    }

    @Test
    fun everyPreferredWallAnswersTheSharedNameAndItsOwn() {
        val r = responder()
        val q = query("polyorama.local", MdnsCodec.A)
        val out = r.onPacket(q, q.size, mdns, me, 1000, jitterMs = 50)
        assertEquals(1, out.size)
        assertEquals(InetSocketAddress(LocalNameResponder.GROUP, 5353), out[0].to)
        assertEquals(50, out[0].delayMs); assertNull(out[0].unlessAnsweredSince)

        val q2 = query("polyorama-2.local", MdnsCodec.A)
        assertEquals(listOf(0L), r.onPacket(q2, q2.size, mdns, me, 1000).map { it.delayMs })
        val q3 = query("polyorama-3.local", MdnsCodec.A) // another wall's name
        assertTrue(r.onPacket(q3, q3.size, mdns, me, 1000).isEmpty())
        val txt = query("polyorama.local", 16) // not an address question
        assertTrue(r.onPacket(txt, txt.size, mdns, me, 1000).isEmpty())
        val both = query("polyorama.local", MdnsCodec.A, "polyorama-2.local" to MdnsCodec.AAAA)
        assertEquals(2, r.onPacket(both, both.size, mdns, me, 1000).size)
    }

    @Test
    fun wallWithoutPort80AnswersOnlyWhenNoOtherWallDid() {
        val r = responder(preferred = false)
        val q = query("polyorama.local", MdnsCodec.A)
        val out = r.onPacket(q, q.size, mdns, me, 1000).single()
        assertEquals(LocalNameResponder.DEFER_MS, out.delayMs)
        assertEquals(1000L, out.unlessAnsweredSince)
        // Its own answer coming back from the group does not count, another wall's does.
        val mine = MdnsCodec.answer("polyorama.local", MdnsCodec.A, me.address, 60)
        r.onPacket(mine, mine.size, InetSocketAddress(me, 5353), me, 1100)
        assertTrue(r.otherAnsweredMs < out.unlessAnsweredSince!!)
        val theirs = MdnsCodec.answer("polyorama.local", MdnsCodec.A, other.address, 60)
        r.onPacket(theirs, theirs.size, InetSocketAddress(other, 5353), me, 1100)
        assertTrue(r.otherAnsweredMs >= out.unlessAnsweredSince!!)
        // Its own name is never held back.
        val q2 = query("polyorama-2.local", MdnsCodec.A)
        assertEquals(0L, r.onPacket(q2, q2.size, mdns, me, 2000).single().delayMs)
    }

    @Test
    fun plainDnsClientGetsItsQuestionBackDirectly() {
        val from = InetSocketAddress(other, 40123)
        val q = query("polyorama.local", MdnsCodec.A, id = 0x1234)
        val out = responder().onPacket(q, q.size, from, me, 0).single()
        assertEquals(from, out.to)
        val m = assertNotNull(MdnsCodec.parse(out.data, out.data.size))
        assertEquals(0x1234, m.id)
        assertEquals(listOf("polyorama.local"), m.questions.map { it.name })
        assertEquals(listOf("polyorama.local"), m.answers)
    }
}
