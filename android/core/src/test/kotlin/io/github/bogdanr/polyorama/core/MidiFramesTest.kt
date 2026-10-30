package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.bluetooth.MidiFrames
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
    fun noteNames() {
        assertEquals("C4", MidiFrames.noteName(60))
        assertEquals("C1", MidiFrames.noteName(24))
        assertEquals("F♯2", MidiFrames.noteName(42))
    }
}
