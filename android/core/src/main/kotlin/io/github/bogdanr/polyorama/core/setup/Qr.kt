package io.github.bogdanr.polyorama.core.setup

/**
 * A QR code for a short text, a projector's web address (home menu plan HM7) or its setup hotspot: bytes, error
 * correction M, versions 1 to 4, so up to [MAX] bytes. ISO/IEC 18004.
 */
object Qr {
    const val MAX = 62
    /** Data and error correction codewords of versions 1 to 4 at level M, and in how many blocks. */
    private val DATA = intArrayOf(16, 28, 44, 64)
    private val ECC = intArrayOf(10, 16, 26, 36)
    private val BLOCKS = intArrayOf(1, 1, 1, 2)

    /** The modules, `[row][column]`, true = dark, without the quiet zone (4 modules on every side). */
    fun encode(text: String): Array<BooleanArray> {
        val b = text.toByteArray(Charsets.UTF_8)
        require(b.size <= MAX) { "at most $MAX bytes" }
        val v = DATA.indexOfFirst { b.size <= it - 2 }
        val n = 21 + 4 * v
        // Each block has its own correction; the blocks go in codeword by codeword in turn.
        val blocks = codewords(b, DATA[v]).toList().chunked(DATA[v] / BLOCKS[v]) { it.toIntArray() }
        val words = (blocks.first().indices.flatMap { i -> blocks.map { it[i] } } +
            blocks.map { remainder(it, ECC[v] / BLOCKS[v]) }.let { e -> e.first().indices.flatMap { i -> e.map { it[i] } } }).toIntArray()
        val m = Array(n) { BooleanArray(n) }
        val fixed = Array(n) { BooleanArray(n) }
        fun set(x: Int, y: Int, on: Boolean) { m[y][x] = on; fixed[y][x] = true }

        for (i in 0 until n) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
        for ((cx, cy) in listOf(3 to 3, n - 4 to 3, 3 to n - 4)) for (dy in -4..4) for (dx in -4..4) {
            val x = cx + dx; val y = cy + dy
            if (x in 0 until n && y in 0 until n) maxOf(Math.abs(dx), Math.abs(dy)).let { set(x, y, it != 2 && it != 4) }
        }
        if (v > 0) for (dy in -2..2) for (dx in -2..2) set(n - 7 + dx, n - 7 + dy, maxOf(Math.abs(dx), Math.abs(dy)) != 1)
        fun format(mask: Int) {
            var rem = mask // level M is 00
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = ((mask shl 10) or rem) xor 0x5412
            fun bit(i: Int) = (bits ushr i) and 1 == 1
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
            for (i in 9..14) set(14 - i, 8, bit(i))
            for (i in 0..7) set(n - 1 - i, 8, bit(i))
            for (i in 8..14) set(8, n - 15 + i, bit(i))
            set(8, n - 8, true)
        }
        format(0) // keeps its place while the data goes in

        var i = 0
        var right = n - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (k in 0 until n) for (x in intArrayOf(right, right - 1)) {
                val y = if ((right + 1) and 2 == 0) n - 1 - k else k
                if (fixed[y][x] || i >= words.size * 8) continue
                m[y][x] = (words[i ushr 3] ushr (7 - (i and 7))) and 1 == 1
                i++
            }
            right -= 2
        }

        fun flip(mask: Int) { for (y in 0 until n) for (x in 0 until n) if (!fixed[y][x] && masked(mask, x, y)) m[y][x] = !m[y][x] }
        val best = (0..7).minByOrNull { k -> flip(k); format(k); penalty(m).also { flip(k) } }!!
        flip(best); format(best)
        return m
    }

    private fun codewords(b: ByteArray, size: Int): IntArray {
        val out = IntArray(size)
        var at = 0
        fun put(v: Int, bits: Int) { for (k in bits - 1 downTo 0) { if ((v ushr k) and 1 == 1) out[at ushr 3] = out[at ushr 3] or (0x80 ushr (at and 7)); at++ } }
        put(4, 4); put(b.size, 8)
        for (x in b) put(x.toInt() and 0xFF, 8)
        at += 4 // the end mark: always room for it, and it lands on a whole byte
        for ((k, w) in (at / 8 until size).withIndex()) out[w] = if (k % 2 == 0) 0xEC else 0x11
        return out
    }

    private fun mul(a: Int, b: Int): Int {
        var z = 0
        for (i in 7 downTo 0) { z = (z shl 1) xor ((z ushr 7) * 0x11D); if ((b ushr i) and 1 == 1) z = z xor a }
        return z
    }

    /** Reed-Solomon over GF(256), 0x11D. */
    private fun remainder(data: IntArray, ecc: Int): IntArray {
        val g = IntArray(ecc).also { it[ecc - 1] = 1 }
        var root = 1
        repeat(ecc) {
            for (j in g.indices) { g[j] = mul(g[j], root); if (j + 1 < g.size) g[j] = g[j] xor g[j + 1] }
            root = mul(root, 2)
        }
        val r = IntArray(ecc)
        for (d in data) {
            val f = d xor r[0]
            System.arraycopy(r, 1, r, 0, ecc - 1); r[ecc - 1] = 0
            for (j in r.indices) r[j] = r[j] xor mul(g[j], f)
        }
        return r
    }

    private fun masked(k: Int, x: Int, y: Int): Boolean = 0 == when (k) {
        0 -> (x + y) % 2
        1 -> y % 2
        2 -> x % 3
        3 -> (x + y) % 3
        4 -> (x / 3 + y / 2) % 2
        5 -> x * y % 2 + x * y % 3
        6 -> (x * y % 2 + x * y % 3) % 2
        else -> ((x + y) % 2 + x * y % 3) % 2
    }

    /** Long runs and 2x2 blocks, what makes a code hard to read. Any mask is valid; this picks a calm one. */
    private fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size
        var p = 0
        for (a in 0 until n) for (row in listOf(true, false)) {
            var run = 0
            for (b in 0 until n) {
                fun at(i: Int) = if (row) m[a][i] else m[i][a]
                run = if (b > 0 && at(b) == at(b - 1)) run + 1 else 1
                if (run == 5) p += 3 else if (run > 5) p++
            }
        }
        for (y in 1 until n) for (x in 1 until n) if (m[y][x] == m[y - 1][x] && m[y][x] == m[y][x - 1] && m[y][x] == m[y - 1][x - 1]) p += 3
        return p
    }
}
