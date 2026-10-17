package io.github.bogdanr.polyorama.core.kinect

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One step of the Kinect body pipeline (plan kinect-interactive D3): the binary record written by
 * `kb_record()` in `android/kinect/src/main/cpp/kbody.c`, little endian.
 *
 * Header (32 B): magic "KBF1", seq, t_ms (u64, CLOCK_BOOTTIME = SystemClock.elapsedRealtime), pitch
 * (deg), mount height (m, 0 = unknown), count, flags (1 mask, 2 background learned, 4 learning),
 * mask w, mask h, step ms. Then [count] people of 100 B and, with flag 1, an 80x60 silhouette bit mask
 * (row-major, MSB first).
 *
 * Coordinates: image u,v are 0..1 of the depth image as the Kinect sends it, which is already a
 * mirror image (see [Mirror.IMAGE_MIRRORED]); metres are gravity-aligned with the camera at the
 * origin: x along growing u, y up, z forward.
 */
class BodyFrame(
    val seq: Int,
    val tMs: Long,
    val pitchDeg: Float,
    val mountH: Float,
    val learning: Boolean,
    val hasBackground: Boolean,
    val stepMs: Float,
    val people: List<Person>,
    val maskW: Int,
    val maskH: Int,
    /** 1 bit per cell, null when the record has no mask. */
    val mask: ByteArray?,
) {
    class Point(val u: Float, val v: Float, val d: Float, val y: Float, val conf: Float) {
        val ok get() = conf > 0f
    }

    class Person(
        val id: Int,
        val posture: Int,
        val flags: Int,
        val x: Float, val z: Float, val dist: Float,
        val top: Float, val bottom: Float,
        val width: Float, val area: Float,
        /** Head above the floor, m; < 0 without a mount height. */
        val height: Float,
        /** Motion energy 0..1. */
        val energy: Float,
        val head: Point,
        /** [0] image-left, [1] image-right. */
        val hands: List<Point>,
        val u0: Int, val v0: Int, val u1: Int, val v1: Int,
    ) {
        val hasHead get() = flags and F_HEAD != 0
        fun hasHand(i: Int) = flags and (if (i == 0) F_HAND_L else F_HAND_R) != 0
        /** null = unknown (no mount height). */
        val child: Boolean? get() = if (flags and F_CHILD_KNOWN != 0) flags and F_CHILD != 0 else null
        val postureByHeight get() = flags and F_BY_HEIGHT != 0
        val postureName get() = POSTURES.getOrElse(posture) { "unknown" }
    }

    fun maskAt(x: Int, y: Int): Boolean {
        val m = mask ?: return false
        if (x !in 0 until maskW || y !in 0 until maskH) return false
        val i = y * maskW + x
        return (m[i shr 3].toInt() shr (7 - (i and 7))) and 1 != 0
    }

    companion object {
        const val MAGIC = 0x3146424b
        const val HEAD = 32
        const val PERSON = 100
        const val F_HEAD = 1
        const val F_HAND_L = 2
        const val F_HAND_R = 4
        const val F_CHILD_KNOWN = 8
        const val F_CHILD = 16
        const val F_BY_HEIGHT = 32
        val POSTURES = listOf("unknown", "standing", "sitting", "lying")

        /** Decodes [len] bytes; null when the record is malformed. */
        fun decode(b: ByteArray, len: Int = b.size): BodyFrame? {
            if (len < HEAD) return null
            val bb = ByteBuffer.wrap(b, 0, len).order(ByteOrder.LITTLE_ENDIAN)
            if (bb.int != MAGIC) return null
            val seq = bb.int
            val tLo = bb.int.toLong() and 0xffffffffL
            val tHi = bb.int.toLong() and 0xffffffffL
            val pitch = bb.float
            val mount = bb.float
            val count = bb.get().toInt() and 0xff
            val flags = bb.get().toInt() and 0xff
            val mw = bb.get().toInt() and 0xff
            val mh = bb.get().toInt() and 0xff
            val step = bb.float
            val maskBytes = if (flags and 1 != 0) (mw * mh + 7) / 8 else 0
            if (count > 16 || len < HEAD + count * PERSON + maskBytes) return null
            fun pt(conf: Boolean) = Point(bb.float, bb.float, bb.float, bb.float, if (conf) bb.float else 1f)
            val people = List(count) {
                val id = bb.short.toInt() and 0xffff
                val posture = bb.get().toInt() and 0xff
                val pf = bb.get().toInt() and 0xff
                val x = bb.float; val z = bb.float; val dist = bb.float
                val top = bb.float; val bottom = bb.float
                val width = bb.float; val area = bb.float
                val height = bb.float; val energy = bb.float
                val head = pt(false).let { if (pf and F_HEAD == 0) Point(it.u, it.v, it.d, it.y, 0f) else it }
                val hands = listOf(pt(true), pt(true))
                val u0 = bb.get().toInt() and 0xff; val v0 = bb.get().toInt() and 0xff
                val u1 = bb.get().toInt() and 0xff; val v1 = bb.get().toInt() and 0xff
                Person(id, posture, pf, x, z, dist, top, bottom, width, area, height, energy, head, hands, u0, v0, u1, v1)
            }
            val mask = if (maskBytes > 0) ByteArray(maskBytes).also { bb.get(it) } else null
            return BodyFrame(seq, (tHi shl 32) or tLo, pitch, mount, flags and 4 != 0, flags and 2 != 0, step,
                people, mw, mh, mask)
        }
    }
}
