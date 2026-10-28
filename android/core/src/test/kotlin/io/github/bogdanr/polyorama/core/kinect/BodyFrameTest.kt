package io.github.bogdanr.polyorama.core.kinect

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BodyFrameTest {
    /** Builds a record exactly like kb_record() in kbody.c. */
    private fun record(people: Int, mask: Boolean): ByteArray {
        val maskBytes = if (mask) 80 * 60 / 8 else 0
        val bb = ByteBuffer.allocate(BodyFrame.HEAD + people * BodyFrame.PERSON + maskBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(BodyFrame.MAGIC).putInt(42)
        val t = 0x1_0000_0005L
        bb.putInt((t and 0xffffffffL).toInt()).putInt((t ushr 32).toInt())
        bb.putFloat(-12.5f).putFloat(2.1f)
        bb.put(people.toByte()).put(((if (mask) 1 else 0) or 2).toByte()).put(80).put(60)
        bb.putFloat(1.25f)
        repeat(people) { k ->
            bb.putShort((7 + k).toShort()).put(1).put((BodyFrame.F_HEAD or BodyFrame.F_HAND_R or BodyFrame.F_CHILD_KNOWN or BodyFrame.F_CHILD).toByte())
            for (v in floatArrayOf(0.3f, 2.0f, 2.1f, -0.9f, -2.0f, 0.5f, 0.4f, 1.2f, 0.25f)) bb.putFloat(v)
            for (v in floatArrayOf(0.5f, 0.2f, 2.0f, -0.9f)) bb.putFloat(v) // head
            for (v in floatArrayOf(0f, 0f, 0f, 0f, 0f)) bb.putFloat(v) // left hand
            for (v in floatArrayOf(0.7f, 0.4f, 1.8f, -0.5f, 0.8f)) bb.putFloat(v) // right hand
            bb.put(10).put(20).put(30).put(119.toByte())
        }
        if (mask) { val m = ByteArray(maskBytes); m[0] = 0x80.toByte(); m[maskBytes - 1] = 1; bb.put(m) }
        return bb.array()
    }

    @Test fun decodesHeaderPeopleAndMask() {
        val f = assertNotNull(BodyFrame.decode(record(2, true)))
        assertEquals(42, f.seq)
        assertEquals(0x1_0000_0005L, f.tMs)
        assertEquals(-12.5f, f.pitchDeg)
        assertEquals(2.1f, f.mountH)
        assertTrue(f.hasBackground)
        assertFalse(f.learning)
        assertEquals(2, f.people.size)
        val p = f.people[1]
        assertEquals(8, p.id)
        assertEquals("standing", p.postureName)
        assertTrue(p.hasHead)
        assertFalse(p.hasHand(0))
        assertTrue(p.hasHand(1))
        assertEquals(true, p.child)
        assertEquals(0.25f, p.energy)
        assertEquals(0.7f, p.hands[1].u)
        assertEquals(0.8f, p.hands[1].conf)
        assertEquals(119, p.v1)
        assertTrue(f.maskAt(0, 0))
        assertFalse(f.maskAt(1, 0))
        assertTrue(f.maskAt(79, 59))
    }

    @Test fun noMaskAndRejectsGarbage() {
        val f = assertNotNull(BodyFrame.decode(record(0, false)))
        assertNull(f.mask)
        assertEquals(0, f.people.size)
        assertNull(BodyFrame.decode(ByteArray(40)))
        val short = record(1, true)
        assertNull(BodyFrame.decode(short, short.size - 1))
    }

    /** KBX2 after the record, exactly like kb_record_ext() in kbody.c. */
    private fun ext(people: Int, outline: Int, points: Int = BodyFrame.Staples.POINTS): ByteArray {
        val person = 2 + 2 + 8 + points * 24 + 2
        val bb = ByteBuffer.allocate(BodyFrame.EXT_HEAD + people * (person + outline * 6)).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(BodyFrame.EXT_MAGIC).putShort(1).putShort(person.toShort())
        bb.putFloat(180f).putFloat(3.5f).putFloat(1.5f).putFloat(0.4f)
        bb.put(people.toByte()).put(1).put(0).put(0)
        repeat(people) { k ->
            bb.putShort((7 + k).toShort()).putShort((BodyFrame.X_HEAD or BodyFrame.X_PELVIS or BodyFrame.X_CUT_BOTTOM).toShort())
            bb.putFloat(30f).putFloat(0.8f)
            for (j in 0 until points) for (v in floatArrayOf(j.toFloat(), -0.5f, 3f, 0.5f, 0.4f, if (j == 0 || j == 3) 1f else 0f)) bb.putFloat(v)
            bb.putShort(outline.toShort())
            repeat(outline) { bb.putShort(10).putShort((20 + it).toShort()).putShort(3000) }
        }
        return bb.array()
    }

    @Test fun decodesStaplesExtension() {
        val rec = record(2, true) + ext(2, 3)
        val f = assertNotNull(BodyFrame.decode(rec))
        val e = assertNotNull(f.ext)
        assertEquals(180f, e.rollDeg)
        assertEquals(3.5f, e.waitMs)
        assertEquals(1, e.dropped)
        val s = assertNotNull(f.people[1].staples)
        assertTrue(s.has(BodyFrame.X_PELVIS))
        assertTrue(s.cutBottom)
        assertEquals(30f, s.axisDeg)
        assertEquals(3f, s.points[BodyFrame.Staples.PELVIS].x)
        assertTrue(s.points[BodyFrame.Staples.HEAD].ok)
        assertFalse(s.points[BodyFrame.Staples.HAND0].ok)
        assertEquals(3, s.outlineU.size)
        assertEquals(22, s.outlineV[2])
        assertEquals(3000, s.outlineMm[0])
        assertTrue(f.maskAt(79, 59)) // KBF1 part unchanged
    }

    @Test fun decodesShouldersAndKnees() {
        val f = assertNotNull(BodyFrame.decode(record(1, true) + ext(1, 2)))
        val s = assertNotNull(f.people[0].staples)
        assertEquals(BodyFrame.Staples.SHOULDER0.toFloat(), s.points[BodyFrame.Staples.SHOULDER0].x)
        assertEquals(BodyFrame.Staples.KNEE1.toFloat(), s.points[BodyFrame.Staples.KNEE1].x)
        assertEquals(2, s.outlineU.size)   // the outline follows the 10 points
    }

    @Test fun olderSixPointRecordStillDecodes() {
        val f = assertNotNull(BodyFrame.decode(record(2, true) + ext(2, 3, BodyFrame.Staples.POINTS_V1)))
        val s = assertNotNull(f.people[1].staples)
        assertEquals(BodyFrame.Staples.POINTS, s.points.size)
        assertEquals(3f, s.points[BodyFrame.Staples.PELVIS].x)
        assertFalse(s.points[BodyFrame.Staples.SHOULDER0].ok)
        assertFalse(s.points[BodyFrame.Staples.KNEE1].ok)
        assertEquals(22, s.outlineV[2])
    }

    @Test fun brokenExtensionKeepsTheRecord() {
        val good = ext(2, 3)
        val rec = record(2, true) + good.copyOf(good.size - 5)
        val f = assertNotNull(BodyFrame.decode(rec))
        assertNull(f.ext)
        assertNull(f.people[0].staples)
        assertEquals(2, f.people.size)
    }
}
