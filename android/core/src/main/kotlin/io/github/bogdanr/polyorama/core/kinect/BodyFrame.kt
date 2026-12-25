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
 *
 * Body tracking v2 (plan 2026-10-18-polyorama-kinect-body-tracking-v2): `kb_record2()` appends a
 * "KBX2" extension right after the record: header 28 B (magic, version u16, person size u16, roll,
 * wait ms, step ms, fine ms, count u8, dropped u8, 2 B pad), then per person id u16, xflags u16,
 * axis deg, axis q, [Staples.POINTS] x (x, y, z, u, v, conf) f32, outline n u16 + n x (u8 u, u8 v,
 * u16 mm). Those points are raw (never smoothed) and use pitch + roll. Old records simply have no
 * extension ([ext] null, [Person.staples] null).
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
    /** The KBX2 header, null for a plain KBF1 record. */
    val ext: Ext? = null,
    /** Ball-sized things in this frame (kball.c), only while a ball game asks for them; [BallTracker] tells a throw. */
    val balls: List<Ball> = emptyList(),
) {
    /** Centre in the image (0..1), distance along the optical axis (m), pixels. */
    class Ball(val u: Float, val v: Float, val d: Float, val pixels: Int)

    /** Pipeline timing of this step (stage timestamps, plan 2.1). */
    class Ext(
        val rollDeg: Float,
        /** Depth frame arrival -> step start, ms. */
        val waitMs: Float,
        /** This step alone (the header's [stepMs] is an average), ms. */
        val thisStepMs: Float,
        /** Full-resolution windows in this step, ms. */
        val fineMs: Float,
        /** Budget drops: 1 = feet windows skipped, 2 = head too. */
        val dropped: Int,
    )

    /** A raw point of the staples (gravity-aligned camera frame, m; image u, v 0..1). */
    class XPoint(val x: Float, val y: Float, val z: Float, val u: Float, val v: Float, val conf: Float) {
        val ok get() = conf > 0f
    }

    /** The v2 staples of one person: six raw points, shoulder axis, outline. */
    class Staples(
        val xflags: Int,
        /** Shoulder line yaw in the horizontal plane, deg from +x towards +z, -90..90. */
        val axisDeg: Float,
        /** 0..1: how clearly the torso is elongated (0 = no axis). */
        val axisQ: Float,
        /** [HEAD], [HAND0], [HAND1], [PELVIS], [FOOT0], [FOOT1], [SHOULDER0], [SHOULDER1], [KNEE0],
         *  [KNEE1] (always [POINTS] long; a point missing from an older record has conf 0). */
        val points: List<XPoint>,
        /** Outline cells on the 160x120 grid, in order, and their depth in mm. */
        val outlineU: IntArray,
        val outlineV: IntArray,
        val outlineMm: IntArray,
    ) {
        fun has(flag: Int) = xflags and flag != 0
        val cutTop get() = has(X_CUT_TOP)
        val cutBottom get() = has(X_CUT_BOTTOM)
        /** One leg lifted: its knee and foot are in the KNEE/FOOT slots and none of its cells is a hand. */
        val legUp get() = has(X_LEG_UP)
        /** The head's top has a shoulder line under it (never a raised hand): the KBF1 height is a stature sample. */
        val headSure get() = has(X_HEAD_SURE)

        companion object {
            const val HEAD = 0; const val HAND0 = 1; const val HAND1 = 2
            const val PELVIS = 3; const val FOOT0 = 4; const val FOOT1 = 5
            const val SHOULDER0 = 6; const val SHOULDER1 = 7; const val KNEE0 = 8; const val KNEE1 = 9
            const val POINTS = 10
            /** Points in the first KBX2 version (before shoulders and knees, 2026-10-28). */
            const val POINTS_V1 = 6
            /** conf of a joint mirrored from the other side of the body ("inferred"). */
            const val CONF_MIRRORED = 0.25f
        }
    }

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
        /** v2 staples, null when the record has no KBX2 extension. */
        var staples: Staples? = null
            internal set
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
        const val EXT_MAGIC = 0x3258424b
        const val EXT_HEAD = 28
        const val BALL_MAGIC = 0x314c424b
        const val X_HEAD = 0x0001
        const val X_HAND0 = 0x0002
        const val X_HAND1 = 0x0004
        const val X_PELVIS = 0x0008
        const val X_FOOT0 = 0x0010
        const val X_FOOT1 = 0x0020
        const val X_CUT_TOP = 0x0040
        const val X_CUT_BOTTOM = 0x0080
        const val X_CUT_SIDE = 0x0100
        const val X_FINE_HANDS = 0x0200
        const val X_FINE_HEAD = 0x0400
        const val X_FINE_FEET = 0x0800
        const val X_ONE_FOOT = 0x1000
        const val X_LEG_UP = 0x2000
        const val X_HEAD_SURE = 0x4000
        val POSTURES = listOf("unknown", "standing", "sitting", "lying")
        private val NONE = XPoint(0f, 0f, 0f, 0f, 0f, 0f)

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
            val ext = decodeExt(bb, people)
            return BodyFrame(seq, (tHi shl 32) or tLo, pitch, mount, flags and 4 != 0, flags and 2 != 0, step,
                people, mw, mh, mask, ext, decodeBalls(bb))
        }

        /** "KBL1" after the other parts, if any (kball.h). */
        private fun decodeBalls(bb: ByteBuffer): List<Ball> {
            if (bb.remaining() < 8 || bb.getInt(bb.position()) != BALL_MAGIC) return emptyList()
            bb.int
            val n = bb.short.toInt() and 0xffff
            bb.short
            if (bb.remaining() < n * 8) return emptyList()
            return List(n) {
                val u = bb.short.toInt() and 0xffff; val v = bb.short.toInt() and 0xffff
                val mm = bb.short.toInt() and 0xffff; val px = bb.short.toInt() and 0xffff
                Ball((u / 16f + 0.5f) / 640f, (v / 16f + 0.5f) / 480f, mm / 1000f, px)
            }
        }

        /** KBX2 after the record, if any; a malformed one is ignored (the KBF1 part still counts). */
        private fun decodeExt(bb: ByteBuffer, people: List<Person>): Ext? {
            if (bb.remaining() < EXT_HEAD) return null
            val start = bb.position()
            if (bb.int != EXT_MAGIC) return null
            bb.short // version
            val personSize = bb.short.toInt() and 0xffff
            val roll = bb.float; val wait = bb.float; val stepMs = bb.float; val fine = bb.float
            val count = bb.get().toInt() and 0xff
            val dropped = bb.get().toInt() and 0xff
            bb.short
            if (count != people.size || personSize < 2 + 2 + 8 + Staples.POINTS_V1 * 24 + 2) { bb.position(start); return null }
            val inRecord = minOf(Staples.POINTS, (personSize - 14) / 24)
            val out = ArrayList<Staples>(count)
            for (k in 0 until count) {
                if (bb.remaining() < personSize) { bb.position(start); return null }
                val p0 = bb.position()
                bb.short // id (same order as KBF1)
                val xf = bb.short.toInt() and 0xffff
                val axis = bb.float; val q = bb.float
                val pts = List(Staples.POINTS) {
                    if (it < inRecord) XPoint(bb.float, bb.float, bb.float, bb.float, bb.float, bb.float) else NONE
                }
                bb.position(p0 + personSize - 2)
                val n = bb.short.toInt() and 0xffff
                if (bb.remaining() < n * 6) { bb.position(start); return null }
                val ou = IntArray(n); val ov = IntArray(n); val od = IntArray(n)
                for (j in 0 until n) {
                    ou[j] = bb.short.toInt() and 0xffff; ov[j] = bb.short.toInt() and 0xffff
                    od[j] = bb.short.toInt() and 0xffff
                }
                out.add(Staples(xf, axis, q, pts, ou, ov, od))
            }
            for (k in 0 until count) people[k].staples = out[k]
            return Ext(roll, wait, stepMs, fine, dropped)
        }
    }
}
