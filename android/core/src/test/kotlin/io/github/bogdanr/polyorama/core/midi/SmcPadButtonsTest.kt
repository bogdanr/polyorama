package io.github.bogdanr.polyorama.core.midi

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmcPadButtonsTest {
    private fun synth(playing: Boolean = false, recording: Boolean = false, cue: List<String> = emptyList()) = SurfaceView(
        target = "pad_v_title",
        buttons = mapOf("play" to SurfaceView.Button("pad_s_play", playing), "stop" to SurfaceView.Button("pad_s_undo", true),
            "record" to SurfaceView.Button("pad_s_record", recording)),
        cue = cue,
    )

    private fun want(v: SurfaceView?, held: Set<String> = emptySet(), now: Long = 0) = SmcPadButtons.want(v, held, now).toList()

    @Test
    fun theRoomAndPadLiveLeaveTheButtonsToThePad() {
        assertEquals(List(5) { null }, want(null))
        assertEquals(List(5) { null }, want(SurfaceView(target = "pad_r_title")))
        assertEquals(List(5) { null }, want(SurfaceView(target = "pad_r_title"), held = setOf("play")), "the pad lights its own press")
    }

    @Test
    fun anInstrumentShowsPlayingAndRecording() {
        // prev, next, play, stop, record
        // as a hardware transport: standing still Pause (Stop) is lit, playing Play is, recording Rec too
        assertEquals(listOf<Boolean?>(true, true, false, true, false), want(synth()))
        assertEquals(listOf<Boolean?>(true, true, true, false, false), want(synth(playing = true)))
        assertEquals(listOf<Boolean?>(true, true, true, false, true), want(synth(playing = true, recording = true)))
        assertEquals(true, want(synth(playing = true, recording = true), now = SmcPadButtons.BLINK_MS)[4], "recording: steady")
        // Record armed while the beat stands still: Rec blinks until Play
        assertEquals(listOf<Boolean?>(true, true, false, true, true), want(synth(recording = true), now = 0))
        assertEquals(false, want(synth(recording = true), now = SmcPadButtons.BLINK_MS)[4])
    }

    /** The pad's DAW preset (SHIFT + pad 2) has other numbers for the same five buttons: they are ours there too. */
    @Test
    fun theDawPresetsButtonsAreOursToo() {
        // prev 25, next 26, play 27, stop 28, record 29 on the first preset; Mackie's on the DAW one
        for ((i, daw) in listOf(0x2E, 0x2F, 0x5E, 0x5D, 0x5F).withIndex()) {
            assertTrue(SmcPadButtons.ours(i, 25 + i, 25 + i)); assertTrue(SmcPadButtons.ours(i, daw, 25 + i))
            assertFalse(SmcPadButtons.ours(i, 0x40, 25 + i))
        }
        assertFalse(SmcPadButtons.ours(2, 0x5D, 27), "Stop's number is not Play's")
        // what the light byte was before us: the factory's, which on the DAW preset is the number itself for Play, Pause and Rec
        assertEquals(SmcPadButtons.FACTORY, SmcPadButtons.original(2, 27, 27), "first preset: ours from before")
        assertEquals(0x5E, SmcPadButtons.original(2, 0x5E, 0x5E)); assertEquals(0x5F, SmcPadButtons.original(4, 0x5F, 0x5F))
        assertEquals(SmcPadButtons.FACTORY, SmcPadButtons.original(0, 0x2E, 0x2E)); assertEquals(SmcPadButtons.FACTORY, SmcPadButtons.original(0, 0x2E, 0xFF))
    }

    @Test
    fun aHeldButtonIsLit() {
        assertEquals(true, want(synth(), held = setOf("stop"))[3])
        assertEquals(true, want(synth(), held = setOf("record"))[4])
    }

    @Test
    fun aCuedButtonBlinksAnywhere() {
        val room = SurfaceView(target = "pad_r_title", cue = listOf("prev,next"))
        val on = want(room, now = 0)
        val off = want(room, now = SmcPadButtons.BLINK_MS)
        assertEquals(listOf<Boolean?>(true, true, null, null, null), on)
        assertEquals(listOf<Boolean?>(false, false, null, null, null), off)
        assertEquals(false, want(synth(playing = true, cue = listOf("play")), now = SmcPadButtons.BLINK_MS)[2])
        assertEquals(true, want(room, held = setOf("prev"), now = SmcPadButtons.BLINK_MS)[0], "held wins over the blink")
    }

    @Test
    fun theFeedbackWriteIsTheRecordsLastByteOnly() {
        val p = SmcPadProtocol.buttonFeedback(0, 2, 27)
        // 00 59 22, length 9, region 5, address 2*23+22 = 68, length 1, the byte, checksum
        assertContentEquals(byteArrayOf(0x00, 0x59, 0x22, 0x09, 0x00, 0x00, 0x05, 0x44, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x1B, 0x9A.toByte()), p)
        assertTrue(SmcPadProtocol.isButtonFeedback(p))
        assertTrue(SmcPadProtocol.isButtonFeedback(SmcPadProtocol.buttonFeedback(3, 4, 0xFF)))
        assertFalse(SmcPadProtocol.isColourWrite(p))
        assertFalse(SmcPadProtocol.isButtonFeedback(SmcPadProtocol.colour(SmcPadProtocol.padAddress(36), 1, 2, 3)))
        val other = p.copyOf().also { it[7] = 0x43; it[15] = SmcPadProtocol.checksum(it, 6, 9).toByte() }   // byte 21: what it sends
        assertFalse(SmcPadProtocol.isButtonFeedback(other))
        val bad = p.copyOf().also { it[15] = 0 }
        assertFalse(SmcPadProtocol.isButtonFeedback(bad))
        assertFailsWith<IllegalArgumentException> { SmcPadProtocol.buttonFeedback(0, 5, 1) }
    }
}
