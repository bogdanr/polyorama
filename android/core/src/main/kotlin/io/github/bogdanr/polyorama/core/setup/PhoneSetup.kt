package io.github.bogdanr.polyorama.core.setup

/** What the projector's own setup hotspot needs besides Android: the code a phone's camera joins with, and names that all lead to its page. */
object PhoneSetup {
    /** The text of a QR code that joins a WPA2 network (iPhone and Android cameras). */
    fun qr(ssid: String, password: String): String = "WIFI:S:${esc(ssid)};T:WPA;P:${esc(password)};;"

    private fun esc(s: String) = s.replace(Regex("[\\\\;,:\"]")) { "\\" + it.value }

    /** Letters and digits nobody confuses, for a password somebody may have to read out. */
    const val LETTERS = "abcdefghjkmnpqrstuvwxyz23456789"

    /**
     * The answer to one DNS question ([q], [n] bytes): every name is [ip] (4 bytes), so a phone's check for internet
     * lands on the setup page and opens it. Anything but an address question gets an empty answer; null = not a question.
     */
    fun dns(q: ByteArray, n: Int, ip: ByteArray): ByteArray? {
        if (n < 17 || n > q.size || ip.size != 4) return null
        if (q[2].toInt() and 0xF8 != 0 || q[4].toInt() != 0 || q[5].toInt() != 1) return null // a standard query with one question
        var i = 12
        while (true) {
            if (i >= n) return null
            val len = q[i].toInt() and 0xFF
            if (len == 0) break
            if (len > 63) return null
            i += len + 1
        }
        val end = i + 5
        if (end > n) return null
        val a = q[i + 1].toInt() == 0 && q[i + 2].toInt() == 1
        val out = q.copyOf(end + if (a) 16 else 0)
        out[2] = (0x84 or (q[2].toInt() and 1)).toByte(); out[3] = 0x80.toByte()
        out[6] = 0; out[7] = if (a) 1 else 0
        for (k in 8..11) out[k] = 0
        if (a) {
            byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 5, 0, 4).copyInto(out, end)
            ip.copyInto(out, end + 12)
        }
        return out
    }
}
