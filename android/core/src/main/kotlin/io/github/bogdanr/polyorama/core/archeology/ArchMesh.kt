package io.github.bogdanr.polyorama.core.archeology

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One level of detail of an artefact pack (`lod<i>.bin`, written by `tools/archeology/pack.py`):
 *
 *     "ARCM" | u32 version 1 | u32 flags (1 = tangents, 2 = colours) | u32 verts | u32 indices
 *     | f32 bbox min xyz | f32 bbox max xyz | pad to 48
 *     | verts x 16 B (u16 xyz quantised to the bbox, u16 0, i16 x2 octahedral normal, u16 st)
 *     | [tangents: verts x 4 B, i8 xyz + handedness]
 *     | [colours: verts x 4 B, u8 sRGB + 255; scans coloured per vertex instead of a texture]
 *     | indices x u32
 *
 * Metres, Y up, +Z towards the viewer, centred on the bounding box. [vertices], [tangents] and
 * [indices] are views into the same buffer, ready for `glBufferData`.
 */
class ArchMesh private constructor(
    val vertexCount: Int,
    val indexCount: Int,
    val min: FloatArray,
    val max: FloatArray,
    val vertices: ByteBuffer,
    val tangents: ByteBuffer?,
    val colours: ByteBuffer?,
    val indices: ByteBuffer,
) {
    val hasTangents: Boolean get() = tangents != null
    val hasColours: Boolean get() = colours != null

    companion object {
        const val HEADER = 48
        const val STRIDE = 16
        const val TANGENT_STRIDE = 4
        const val COLOUR_STRIDE = 4

        /** Parses [buf] (little endian, position 0); throws on anything malformed. */
        fun parse(buf: ByteBuffer): ArchMesh {
            val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            require(b.remaining() >= HEADER) { "mesh too short" }
            val magic = ByteArray(4).also { b.get(it) }
            require(String(magic, Charsets.US_ASCII) == "ARCM") { "not an artefact mesh" }
            val version = b.int
            require(version == 1) { "mesh version $version" }
            val flags = b.int
            val verts = b.int
            val idx = b.int
            val min = FloatArray(3) { b.float }
            val max = FloatArray(3) { b.float }
            require(verts in 3..4_000_000 && idx in 3..30_000_000 && idx % 3 == 0) { "mesh counts $verts/$idx" }
            val tan = flags and 1 != 0
            val col = flags and 2 != 0
            val need = HEADER.toLong() + verts.toLong() * (STRIDE + (if (tan) TANGENT_STRIDE else 0) + (if (col) COLOUR_STRIDE else 0)) + idx.toLong() * 4
            require(b.capacity() >= need) { "mesh truncated (${b.capacity()} < $need)" }
            fun slice(at: Int, len: Int): ByteBuffer {
                val d = buf.duplicate()
                d.limit(at + len).position(at)
                return d.slice().order(ByteOrder.LITTLE_ENDIAN)
            }
            var at = HEADER
            val v = slice(at, verts * STRIDE); at += verts * STRIDE
            val t = if (tan) slice(at, verts * TANGENT_STRIDE).also { at += verts * TANGENT_STRIDE } else null
            val c = if (col) slice(at, verts * COLOUR_STRIDE).also { at += verts * COLOUR_STRIDE } else null
            val i = slice(at, idx * 4)
            return ArchMesh(verts, idx, min, max, v, t, c, i)
        }
    }
}
