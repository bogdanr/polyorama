package io.github.bogdanr.polyorama.core.storage

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackedTest {
    private val dir: File = Files.createTempDirectory("packed").toFile().also { it.deleteOnExit() }

    @Test fun packsAndReadsBackTheSameBytes() {
        val f = File(dir, "a.ktx"); val data = ByteArray(300_000) { (it / 97 % 50).toByte() }
        assertEquals(-1, Packed.size(f))
        f.writeBytes(data)
        assertEquals(300_000, Packed.size(f))
        assertTrue(Packed.pack(f))
        assertFalse(f.exists()); assertTrue(Packed.of(f).length() < 100_000)
        assertEquals(300_000, Packed.size(f))
        val b = Packed.read(f, ByteBuffer::allocateDirect)
        assertContentEquals(data, ByteArray(b.remaining()).also { b.get(it) })
        assertEquals(listOf("a.ktx.gz"), dir.list()!!.filter { it.startsWith("a.") })
    }

    @Test fun leavesWhatDoesNotPack() {
        val f = File(dir, "b.webp"); f.writeBytes(Random(1).nextBytes(50_000))
        assertFalse(Packed.pack(f)); assertTrue(f.isFile); assertFalse(Packed.of(f).exists())
    }

    @Test fun refusesADamagedCopy() {
        val f = File(dir, "c.ktx"); f.writeBytes(ByteArray(100_000) { (it % 251).toByte() }); assertTrue(Packed.pack(f))
        val z = Packed.of(f); val b = z.readBytes(); b[b.size / 2] = (b[b.size / 2] + 1).toByte(); z.writeBytes(b)
        assertFails { Packed.read(f, ByteBuffer::allocate) }
    }
}
