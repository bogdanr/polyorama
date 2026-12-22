package io.github.bogdanr.polyorama.core.storage

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * A downloaded file kept gzipped next to where it would be (`albedo.ktx` as `albedo.ktx.gz`): owner 2026-12-22, for
 * what is big, read whole and seldom (an artefact's textures: 40% of their size, 0.2 s of one core to read 14 MB).
 * Not for what is compressed already (webp, ogg, mp4). A file is there as itself or packed, never needed as both.
 */
object Packed {
    fun of(f: File) = File(f.path + ".gz")

    /** [f]'s own size, whichever way it is kept; -1 when it is not here. */
    fun size(f: File): Long {
        if (f.isFile) return f.length()
        val z = of(f)
        if (z.length() < 20) return -1
        // a gzip file ends with the size of what is in it
        return try { RandomAccessFile(z, "r").use { r -> r.seek(r.length() - 4); Integer.reverseBytes(r.readInt()).toLong() and 0xFFFF_FFFFL } } catch (_: IOException) { -1 }
    }

    /** Packs [f] and removes it, once the packed copy has been read back whole. False when it stays as it is (it would save under a fifth). */
    fun pack(f: File): Boolean {
        val size = f.length()
        if (size < 4096) return false
        val tmp = File(f.path + ".gz.tmp")
        try {
            f.inputStream().use { i -> GZIPOutputStream(tmp.outputStream(), 1 shl 16).use { o -> i.copyTo(o, 1 shl 16) } }
            if (tmp.length() > size * 4 / 5) return false
            // (the stream checks its own checksum at the end)
            val back = GZIPInputStream(tmp.inputStream(), 1 shl 16).use { i -> val b = ByteArray(1 shl 16); var n = 0L; while (true) { val k = i.read(b); if (k < 0) break; n += k }; n }
            if (back != size || !tmp.renameTo(of(f))) return false
            f.delete()
            return true
        } finally { tmp.delete() }
    }

    /** The packed copy of [f] into the buffer [room] makes for its size; position 0. Throws when it is not here or damaged. */
    fun read(f: File, room: (Int) -> ByteBuffer): ByteBuffer {
        val size = size(f)
        if (size !in 1..Int.MAX_VALUE.toLong()) throw IOException("${f.name}: not here")
        val out = room(size.toInt())
        GZIPInputStream(of(f).inputStream(), 1 shl 16).use { i ->
            val b = ByteArray(1 shl 16)
            while (true) { val k = i.read(b); if (k < 0) break; if (k > out.remaining()) throw IOException("${f.name}: too long"); out.put(b, 0, k) }
        }
        if (out.position().toLong() != size) throw IOException("${f.name}: cut short")
        out.position(0)
        return out
    }
}
