package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.midi.MidiFrames
import kotlin.test.Test
import kotlin.test.assertEquals

class MidiFramesTest {
    private fun frames(vararg chunks: IntArray): List<List<Int>> {
        val f = MidiFrames()
        val out = mutableListOf<List<Int>>()
        for (c in chunks) {
            val b = ByteArray(c.size) { c[it].toByte() }
            f.feed(b, 0, b.size) { s, d1, d2 -> out += listOf(s, d1, d2) }
        }
        return out
    }

    @Test
    fun severalMessagesAndRunningStatus() {
        // Two pad hits on channel 10 in one packet, the second with running status.
        assertEquals(listOf(listOf(0x99, 36, 127), listOf(0x99, 38, 100)),
            frames(intArrayOf(0x99, 36, 127, 38, 100)))
    }

    @Test
    fun runningStatusCarriesAcrossPacketsAndSkipsRealtime() {
        assertEquals(listOf(listOf(0xB0, 21, 64), listOf(0xB0, 21, 65), listOf(0xC0, 5, 0)),
            frames(intArrayOf(0xB0, 21, 64), intArrayOf(21, 0xF8, 65), intArrayOf(0xC0, 5)))
    }

    @Test
    fun sysexAndSystemCommonAreSkipped() {
        assertEquals(listOf(listOf(0x90, 60, 90)),
            frames(intArrayOf(0xF0, 0x42, 0x10, 0xF7, 0xF2, 1, 2, 0x90, 60, 90)))
    }

    @Test
    fun sysexIsHandedOnWholeAcrossPacketsWithRealtimeInside() {
        val got = mutableListOf<String>()
        val out = mutableListOf<List<Int>>()
        val f = MidiFrames(transport = true) { sx -> got += sx.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) } }
        fun feed(vararg b: Int) { val a = ByteArray(b.size) { b[it].toByte() }; f.feed(a, 0, a.size) { s, d1, d2 -> out += listOf(s, d1, d2) } }
        feed(0x99, 36, 100, 0xF0, 0x00, 0x32)        // a hit, then the start of an LED reply
        feed(0x59, 0xF8, 0x05)                        // clock inside the SysEx is not part of it
        feed(0x01, 0xF7, 38, 90)                      // its end; running status was cancelled by F0
        feed(0x99, 40, 80, 42, 70)                    // running status again after a new status byte
        assertEquals(listOf("F0 00 32 59 05 01 F7"), got)
        assertEquals(listOf(listOf(0x99, 36, 100), listOf(0x99, 40, 80), listOf(0x99, 42, 70)), out)
    }

    @Test
    fun aSysexCutByAStatusByteIsDroppedAndTooLongOnesToo() {
        val got = mutableListOf<Int>()
        val f = MidiFrames { got += it.size }
        val a = byteArrayOf(0xF0.toByte(), 1, 2, 0x90.toByte(), 60, 1, 0xF7.toByte())
        f.feed(a, 0, a.size) { _, _, _ -> }
        val long = ByteArray(MidiFrames.SYSEX_MAX + 10) { 1 }.also { it[0] = 0xF0.toByte(); it[it.size - 1] = 0xF7.toByte() }
        f.feed(long, 0, long.size) { _, _, _ -> }
        val ok = byteArrayOf(0xF0.toByte(), 9, 0xF7.toByte())
        f.feed(ok, 0, ok.size) { _, _, _ -> }
        assertEquals(listOf(3), got)
    }

    @Test
    fun messagesDescribeThemselvesAndHexRoundTrips() {
        val m = MidiMsg(0x99, 36, 100)
        assertEquals("note_on", m.kind); assertEquals(10, m.ch); assertEquals(36, m.num); assertEquals(100, m.value)
        assertEquals("note_off", MidiMsg(0x89, 36, 0).kind); assertEquals("note_off", MidiMsg(0x99, 36, 0).kind)
        assertEquals("cc", MidiMsg(0xB0, 30, 64).kind); assertEquals("stop", MidiMsg(0xFC).kind)
        assertEquals(8192, MidiMsg(0xE0, 0, 64).value)
        assertEquals("99 24 64", m.hex()); assertEquals("C0 05", MidiMsg(0xC0, 5).hex())
        assertEquals(listOf(0x99, 0x24, 0x7F), MidiMsg.parseHex("99 24 7f")!!.map { it.toInt() and 0xFF })
        assertEquals(listOf(0x99, 0x24), MidiMsg.parseHex("99:24")!!.map { it.toInt() and 0xFF })
        assertEquals(null, MidiMsg.parseHex("9")); assertEquals(null, MidiMsg.parseHex("zz")); assertEquals(null, MidiMsg.parseHex(""))
    }

    @Test
    fun noteNames() {
        assertEquals("C4", MidiFrames.noteName(60))
        assertEquals("C1", MidiFrames.noteName(24))
        assertEquals("F♯2", MidiFrames.noteName(42))
    }
}
