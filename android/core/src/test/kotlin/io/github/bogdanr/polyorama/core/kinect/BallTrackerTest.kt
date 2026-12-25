package io.github.bogdanr.polyorama.core.kinect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A real tennis ball in front of p3 (2026-12-24, one adult, a dark room): what kball.c found in each frame of three raw
 * depth recordings (`run.sh ball`), played back frame by frame.
 */
class BallTrackerTest {
    private class Said(val at: Long, val hit: BallTracker.Hit) { val ahead get() = hit.tMs - at }

    private fun play(name: String, pitch: Float): List<Said> {
        val bt = BallTracker()
        bt.wall = BallTracker.Wall.of(RoomSurfaces.Fingerprint.decode("2.40,-25.25,3.703")!!, pitch)
        bt.floorY = -2.19
        val out = ArrayList<Said>()
        javaClass.getResourceAsStream("/kinect/ball-$name.txt")!!.bufferedReader().forEachLine { l ->
            val c = l.split(';')
            val t = c[0].toLong()
            val f = BodyFrame(0, t, pitch, 2.19f, false, true, 0f, emptyList(), 0, 0, null, balls = c.drop(1).map {
                val n = it.split(',').map { s -> s.toFloat() }
                BodyFrame.Ball((n[0] + 0.5f) / 640, (n[1] + 0.5f) / 480, n[2] / 1000, n[3].toInt())
            })
            for (h in bt.step(f)) out += Said(t, h)
        }
        return out
    }

    /** 14 throws straight at the wall, 4 to 6 m/s: nearly all are seen, most of them before they land. */
    @Test fun directThrows() {
        val s = play("direct", -25.7f)
        assertEquals(12, s.size)
        assertTrue("${s.count { it.ahead >= 90 }} early enough for the picture", s.count { it.ahead >= 90 } >= 8)
        // where the ball was thrown: around the middle of the wall, 1.1 to 2 m up
        for (h in s) assertTrue("x ${h.hit.x} h ${h.hit.y + 2.19}", h.hit.x in 0.3f..0.8f && h.hit.y + 2.19 in 1.0..2.05)
    }

    /** Too fast to be seen on the way (9 to 11 m/s), or off the floor: the way back tells. */
    @Test fun hardThrows() {
        val s = play("soft", -25.6f)
        assertEquals(7, s.size)
        for (h in s) assertTrue("${h.ahead}", h.hit.late && h.ahead > -BallTracker.LATE_MS)
    }

    /** 90 s of walking about with the ball, throws that are not let go, bouncing it on the floor. */
    @Test fun carryingAndFakes() { assertEquals(0, play("false", -25.59f).size) }

    @Test fun ballsComeAfterThePeopleInTheRecord() {
        val bb = java.nio.ByteBuffer.allocate(BodyFrame.HEAD + 8 + 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.putInt(BodyFrame.MAGIC).putInt(1).putLong(5).putFloat(0f).putFloat(0f).put(0).put(2).put(0).put(0).putFloat(1f)
        bb.putInt(BodyFrame.BALL_MAGIC).putShort(1).putShort(0)
        bb.putShort((320 * 16).toShort()).putShort((240 * 16).toShort()).putShort(3500).putShort(77)
        val b = BodyFrame.decode(bb.array())!!.balls.single()
        assertEquals(0.5f, b.u, 0.002f); assertEquals(3.5f, b.d, 1e-4f); assertEquals(77, b.pixels)
    }
}
