package io.github.bogdanr.polyorama.core.audio

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The two tracks of a sound on its way to the room's mix (plan anaglyph v1, AN2). */
class LineRingTest {
    private val dst = FloatArray(BLOCK)
    private val sub = FloatArray(BLOCK)

    /** Every sample says where in the sound it is; its bass says the same, below zero. */
    private fun ramp(from: Int) = FloatArray(BLOCK) { (from + it + 1).toFloat() }
    private fun deep(from: Int) = FloatArray(BLOCK) { -(from + it + 1).toFloat() }

    @Test fun `the bass stays beside its sound through the ring's end, a gap and a flush`() {
        val ring = LineRing(SIZE, BLOCK)
        var w = 0; var heard = 0
        fun write(k: Int) = repeat(k) { ring.write(ramp(w), BLOCK, deep(w)); w += BLOCK }
        /** Reads until there is nothing; true when it got something. */
        fun drain(): Boolean {
            var any = false
            while (true) {
                when (ring.read(dst, sub)) { LineRing.NOTHING -> return any; LineRing.MONO -> error("it has a second track") }
                any = true; heard++
                for (i in 0 until BLOCK) { assertEquals(-dst[i], sub[i], "apart at frame $i of block $heard"); if (i > 0) assertEquals(dst[i - 1] + 1, dst[i]) }
            }
        }
        write(1); assertTrue(!drain(), "one block is not enough to begin")
        write(1); assertTrue(drain()); assertEquals(1, ring.late, "two blocks, then a gap")
        write(1); assertTrue(!drain(), "after a gap two must wait again")
        // many times round the ring, and it is no multiple of a block: every seam is crossed
        for (k in 0 until 100) { write(1 + k % 3); drain() }
        write(3); ring.flush(); assertTrue(!drain()); assertEquals(0L, ring.ahead)
        write(2); assertTrue(drain()); assertEquals(w.toFloat(), dst[BLOCK - 1], "what was flushed is not heard, on neither track")
    }

    @Test fun `a writer that sometimes has no bass leaves none of the old`() {
        val ring = LineRing(SIZE, BLOCK)
        var w = 0
        val given = ArrayList<Boolean>()
        var read = 0
        for (k in 0 until 200) {
            val with = k in 20..60 && k % 3 != 0 || k > 150
            ring.write(ramp(w), BLOCK, if (with) deep(w) else null); w += BLOCK; given += with
            if (k == 0) continue
            val got = ring.read(dst, sub)
            assertEquals(ramp(read * BLOCK)[7], dst[7])
            if (got == LineRing.MONO) assertTrue(given.none { it }) else assertEquals(LineRing.BOTH, got)
            if (got == LineRing.BOTH) assertContentEquals(if (given[read]) deep(read * BLOCK) else FloatArray(BLOCK), sub, "block $read")
            read++
        }
        assertEquals(0, ring.late)
    }

    @Test fun `a sound without bass is mixed as it was, bit for bit, and its bass goes to the subwoofer alone`() {
        val setup = SoundSetup.usbOn("u")
        val a = RoomMix(48_000, BLOCK).also { it.setup = setup }; val b = RoomMix(48_000, BLOCK).also { it.setup = setup }
        val mono = LineRing(SIZE, BLOCK)
        val src = { k: Int -> FloatArray(BLOCK) { (0.3 * kotlin.math.sin((k * BLOCK + it) * 0.013) + 0.2 * kotlin.math.sin((k * BLOCK + it) * 0.21)).toFloat() } }
        mono.write(src(0), BLOCK)
        for (k in 1 until 60) {
            mono.write(src(k), BLOCK)
            assertEquals(LineRing.MONO, mono.read(dst, sub))
            a.clear(BLOCK); a.addPanned(src(k - 1), BLOCK, 20.0, 20.0, 1.0); val x = a.finish(BLOCK)
            b.clear(BLOCK); b.addPanned(dst, BLOCK, 20.0, 20.0, 1.0, null, 1.0); val y = b.finish(BLOCK)
            for (c in x.indices) for (i in 0 until BLOCK) assertEquals(x[c][i].toRawBits(), y[c][i].toRawBits())
        }
        // a 45 Hz tone as the second track: only the subwoofer moves
        val c = RoomMix(48_000, BLOCK).also { it.setup = setup }; val zero = FloatArray(BLOCK)
        val e = DoubleArray(Ch.entries.size)
        for (k in 0 until 50) {
            c.clear(BLOCK); c.addPanned(zero, BLOCK, 0.0, 0.0, 1.0, FloatArray(BLOCK) { (0.5 * kotlin.math.sin(2 * Math.PI * 45 * (k * BLOCK + it) / 48_000)).toFloat() }, 1.0)
            val o = c.finish(BLOCK); for (ch in e.indices) e[ch] += RoomMix.rms(o[ch], 0, BLOCK)
        }
        for (ch in Ch.entries) assertTrue(if (ch.isLfe) e[ch.ordinal] > 1 else e[ch.ordinal] == 0.0, "$ch ${e[ch.ordinal]}")
    }

    private companion object { const val BLOCK = 960; const val SIZE = 8192 }
}
