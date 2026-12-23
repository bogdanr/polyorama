package io.github.bogdanr.polyorama.core.vms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A song's four chords under one bass line ([BassPattern.root]), and how the rest breathes with the kick ([VmsClock.pump]). */
class VmsChordTest {
    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = clock * 48; return 0 }
        override fun tapsSelect(bus: Int) {}
        override val sampleRate = 48000
        fun notes() = sent.mapNotNull { Regex("i48n(\\d+)l[1-9.0]").find(it.second)?.groupValues?.get(1)?.toInt() }
        fun desk() = sent.map { it.second }.filter { it.startsWith("#desk") }
    }
    private fun run(v: VmsInstrument, port: Fake, bars: Int) { val end = port.clock + (bars * 16 * v.clock.stepMs).toLong(); while (port.clock < end) { v.pump(); port.clock += 5 } }

    @Test fun theLineGoesAlongWithTheChords() {
        val port = Fake(); val v = VmsInstrument(port).also { it.init() }
        val p = v.bass.pattern; p.clearNotes(); p.set(0, BassPattern.NOTE, 33); p.set(8, BassPattern.NOTE, 40)
        assertFalse(p.follows)
        intArrayOf(0, 2, -1, -2).forEachIndexed { bar, r -> p.setRoot(bar, r) }
        assertTrue(p.follows); assertTrue(!p.empty)
        port.sent.clear(); v.play(true); run(v, port, 5)
        assertEquals(listOf(33, 40, 36, 43, 31, 38, 29, 36, 33, 40), port.notes().take(10), "A E, C G, G D, F C, and round again: always white keys")
        v.play(false)
        // the chords outlive the notes: whatever is written next goes along too
        p.clearNotes(); assertTrue(p.follows)
    }

    @Test fun aSongKeepsItsChordsAndItsPump() {
        val port = Fake(); val v = VmsInstrument(port).also { it.init() }
        assertEquals(0.0, v.clock.pump); assertFalse(VmsSession.write(v).contains("roots"), "nothing is said of what is not there")
        v.bass.pattern.setRoot(1, -3); v.clock.pump(0.55); v.pump()
        assertTrue(port.desk().last().startsWith("#desk 0.55 "), port.desk().last())
        val text = VmsSession.write(v); val w = VmsInstrument(Fake()).also { it.init() }
        assertTrue(VmsSession.load(w, text)); assertEquals(0.55, w.clock.pump, 0.001)
        assertEquals(listOf(0, -3, 0, 0), List(BassPattern.BARS) { w.bass.pattern.root(it.toLong()) })
        assertEquals(text, VmsSession.write(w))
        port.sent.clear(); v.leave(); assertEquals("#desk 0 300 0", port.desk().last(), "leaving, the engine is as it was")
    }
}
