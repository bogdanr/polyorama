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
}
