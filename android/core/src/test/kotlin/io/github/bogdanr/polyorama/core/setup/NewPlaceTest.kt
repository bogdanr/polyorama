package io.github.bogdanr.polyorama.core.setup

import io.github.bogdanr.polyorama.core.setup.NewPlace.Answer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NewPlaceTest {
    private val home = setOf("Home", "Neighbour", "Cafe")
    private fun a(seen: Set<String>, scans: Int = 2, skipped: Set<String> = emptySet(), ms: Long = 30_000) = NewPlace.answer(setOf("Home"), seen, scans, skipped, ms)

    @Test fun movedHomeAsksOnceItIsSure() {
        assertEquals(Answer.WAIT, a(setOf("Other"), ms = 10_000))
        assertEquals(Answer.WAIT, a(setOf("Other"), scans = 1))
        assertEquals(Answer.SHOW, a(setOf("Other")))
        assertEquals(Answer.WAIT, a(emptySet())) // no Wi-Fi anywhere: nothing to offer
    }

    @Test fun itsOwnNetworkAroundIsNeverAQuestion() = assertEquals(Answer.NO, a(home, ms = 3_600_000))

    @Test fun putAwayItStaysAwayUntilTheNextPlace() {
        assertEquals(Answer.NO, a(setOf("A", "B", "X"), skipped = setOf("A", "B", "C")))
        assertEquals(Answer.NO, a(setOf("A", "Y"), skipped = setOf("A", "B", "C")))
        assertEquals(Answer.SHOW, a(setOf("Y", "Z"), skipped = setOf("A", "B", "C")))
    }

    @Test fun theCodeAPhoneJoinsWith() {
        assertEquals("WIFI:S:Polyorama-a1b2;T:WPA;P:abc;;", PhoneSetup.qr("Polyorama-a1b2", "abc"))
        assertEquals("WIFI:S:a\\;b;T:WPA;P:c\\\\d\\:;;", PhoneSetup.qr("a;b", "c\\d:"))
        assertNotNull(Qr.encode(PhoneSetup.qr("AndroidShare_1234", "a".repeat(15))))
    }

    @Test fun everyNameIsTheProjector() {
        fun q(type: Int) = byteArrayOf(7, 9, 1, 0, 0, 1, 0, 0, 0, 0, 0, 1, 2, 'a'.code.toByte(), 'b'.code.toByte(), 0, 0, type.toByte(), 0, 1, 0, 0, 41) // with an EDNS tail
        val ip = byteArrayOf(192.toByte(), 168.toByte(), 3, 1)
        val r = PhoneSetup.dns(q(1), 23, ip)!!
        assertEquals(20 + 16, r.size)
        assertContentEquals(byteArrayOf(7, 9, 0x85.toByte(), 0x80.toByte(), 0, 1, 0, 1, 0, 0, 0, 0), r.copyOf(12))
        assertContentEquals(ip, r.copyOfRange(r.size - 4, r.size))
        val v6 = PhoneSetup.dns(q(28), 23, ip)!!
        assertEquals(20, v6.size); assertEquals(0, v6[7].toInt())
        for (n in 0..19) assertNull(PhoneSetup.dns(q(1), n, ip))
        assertNull(PhoneSetup.dns(q(1).also { it[2] = 0x81.toByte() }, 23, ip)) // an answer, not a question
        assertNull(PhoneSetup.dns(ByteArray(40) { 63 }, 40, ip))
    }
}
