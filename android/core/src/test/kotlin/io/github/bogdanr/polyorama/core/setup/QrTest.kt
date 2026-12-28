package io.github.bogdanr.polyorama.core.setup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class QrTest {
    /** Checked with jsQR (2026-12-24): it reads back exactly the text, also with 24 modules wrong. */
    @Test
    fun theSizeFollowsTheText() {
        assertEquals(21, Qr.encode("http://a.ro").size)
        assertEquals(25, Qr.encode("http://192.168.0.50:8400").size)
        assertEquals(29, Qr.encode("http://192.168.100.200:8400").size)
        assertEquals(33, Qr.encode("WIFI:S:AndroidShare_1234;T:WPA;P:abcdefghijk2345;;").size)
        assertFailsWith<IllegalArgumentException> { Qr.encode("x".repeat(Qr.MAX + 1)) }
    }

    @Test
    fun writeForAReader() {
        val dir = System.getenv("QR_DUMP") ?: return
        for ((i, t) in listOf("http://a.ro", "http://10.0.0.2:8400", "http://192.168.0.50:8400", "http://192.168.100.200:8400", "x".repeat(42), "WIFI:S:AndroidShare_1234;T:WPA;P:abcdefghijk2345;;", "y".repeat(62)).withIndex())
            java.io.File(dir, "$i.txt").writeText(t + "\n" + Qr.encode(t).joinToString("\n") { r -> r.joinToString("") { if (it) "1" else "0" } })
    }
}
