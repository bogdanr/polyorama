package io.github.bogdanr.polyorama.musicviz

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

class RoomGainTest {
    private val rate = 16000
    private val rnd = java.util.Random(7)

    private fun db2a(db: Float) = 10f.pow(db / 20f)

    /** [s] seconds of room noise at [noiseDb] RMS plus, if [musicDb] given, 120 BPM bass kicks + a pad. */
    private fun room(s: Float, noiseDb: Float, musicDb: Float?): FloatArray {
        val n = (s * rate).toInt()
        val out = FloatArray(n)
        val na = db2a(noiseDb)
        for (i in 0 until n) {
            var v = (rnd.nextGaussian() * na).toFloat()
            if (musicDb != null) {
                val t = i.toFloat() / rate
                val beat = t % 0.5f
                val kick = if (beat < 0.12f) sin(2 * PI * 60 * beat).toFloat() * (1 - beat / 0.12f) * 2.5f else 0f
                val pad = 0.4f * sin(2 * PI * 220 * t).toFloat()
                v += (kick + pad) * db2a(musicDb)
            }
            out[i] = v + 0.01f // a mic DC offset
        }
        return out
    }

    @Test
    fun quietRoomMusicIsBroughtUpToLineLevel() {
        val g = RoomGain(rate)
        val x = room(12f, -72f, -60f)
        g.process(x)
        val last = RoomGain.rmsDb(x, x.size - 4 * rate, x.size)
        assertTrue(last > -26f && last < -14f, "music after the boost: $last dBFS (gain ${g.gainDb} dB)")
        assertTrue(x.all { abs(it) <= 1f })
    }

    @Test
    fun beatsStayBeats() {
        val g = RoomGain(rate, initialGainDb = 40f)
        val x = room(10f, -72f, -60f)
        g.process(x)
        // Last 2 s: the 50 ms after each kick start must be clearly louder than the 50 ms before the next.
        var on = 0.0; var off = 0.0
        val from = x.size - 2 * rate
        for (b in 0 until 4) {
            val s = from + b * rate / 2
            on += RoomGain.rmsDb(x, s, s + 800); off += RoomGain.rmsDb(x, s + 6400, s + 7200)
        }
        assertTrue((on - off) / 4 > 6, "kick vs gap: ${(on - off) / 4} dB")
    }

    @Test
    fun aSilentRoomStaysDim() {
        val g = RoomGain(rate)
        val x = room(15f, -72f, null)
        g.process(x)
        val last = RoomGain.rmsDb(x, x.size - 4 * rate, x.size)
        assertTrue(last < -40f, "silent room after the boost: $last dBFS (gain ${g.gainDb} dB, floor ${g.floorDb})")
    }

    @Test
    fun loudMusicIsNotBoostedAndDoesNotClip() {
        val g = RoomGain(rate)
        val x = room(6f, -60f, -12f)
        g.process(x)
        assertTrue(g.gainDb < 3f, "gain ${g.gainDb}")
        assertTrue(x.all { abs(it) <= 1f })
    }
}
