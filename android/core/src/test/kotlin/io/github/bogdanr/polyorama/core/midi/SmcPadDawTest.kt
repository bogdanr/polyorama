package io.github.bogdanr.polyorama.core.midi

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The SMC-PAD's DAW preset, from the frames the owner's pad sent on 2026-12-20 (p1's log). */
class SmcPadDawTest {
    private val text = File("../agent/src/main/assets/midi/smc-pad.json").readText()
    private val profile = ControllerProfile.parse(text)

    private fun frame(hex: String) = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
    private fun said(hex: String) = SmcPadDaw.translate(frame(hex), profile)

    @Test
    fun theProfileAsksForIt() {
        assertEquals(SmcPadDaw.ID, profile.sysex)
        assertEquals(SmcPadDaw.ID, ControllerProfile.from(profile.toJson()).sysex, "it goes to JSON and back")
        assertFailsWith<Exception> { ControllerProfile.parse(text.replace("\"smc-daw\"", "\"other\"")) }
        assertEquals("", ControllerProfile.parse(text.replace("\"sysex\": \"smc-daw\",", "")).sysex)
    }

    /** `<` `>` Play Stop Rec: Mackie's keys, down and up, as the factory map's CC 25-29. */
    @Test
    fun theButtonsAreTheFactoryMapsControllers() {
        val keys = listOf("2E" to 25, "2F" to 26, "5E" to 27, "5D" to 28, "5F" to 29)
        for ((key, cc) in keys) {
            assertEquals(MidiMsg(0xB0, cc, 127), said("F0 35 59 10 $key 7F F7")!!.msg)
            assertEquals(MidiMsg(0xB0, cc, 0), said("F0 35 59 10 $key 00 F7")!!.msg)
        }
        assertEquals(listOf("prev", "next", "play", "stop", "record"), keys.map { (_, cc) -> profile.find(MidiMsg(0xB0, cc, 127))!!.element.role })
    }

    /** A knob says where it stands, one unit a step: its CC of the first knob bank. A knob touched plays nothing. */
    @Test
    fun theKnobsAreTheirControllers() {
        assertEquals(MidiMsg(0xB0, 30, 0x2B), said("F0 35 59 60 00 2B F7")!!.msg)
        assertEquals(MidiMsg(0xB0, 31, 0x10), said("F0 35 59 61 00 10 F7")!!.msg)
        assertEquals(MidiMsg(0xB0, 36, 0x2F), said("F0 35 59 66 00 2F F7")!!.msg)
        assertEquals(MidiMsg(0xB0, 37, 0x7F), said("F0 35 59 67 00 7F F7")!!.msg)
        for (k in 0..7) assertEquals("k${k + 1}", profile.find(said("F0 35 59 6$k 00 40 F7")!!.msg!!)!!.element.id)
        for (touch in listOf("68", "69", "6E", "6F")) {
            val s = assertNotNull(said("F0 35 59 10 $touch 7F F7"), "known")
            assertNull(s.msg, "and nothing is played")
        }
    }

    @Test
    fun anythingElseIsLeftAlone() {
        assertNull(said("F0 35 59 10 30 7F F7"), "a key nobody has seen")
        assertNull(said("F0 35 59 70 00 10 F7"))
        assertNull(said("F0 35 59 60 01 10 F7"), "the middle byte was always 00")
        assertNull(said("F0 00 32 09 59 00 F7"), "the lights' own protocol")
        assertNull(said("F0 35 59 60 00 F7"), "too short")
        assertNull(SmcPadDaw.translate(frame("F0 35 59 10 5E 7F F7"), profile.copy(elements = profile.elements.filter { it.role != "play" })), "a profile without the button")
    }

    /** Through the surface: on the DAW preset `>` steps the mode, Play reaches the target and a knob turns its parameter. */
    @Test
    fun thePadPlaysTheSameOnItsDawPreset() {
        var now = 1000L
        val calls = ArrayList<String>()
        var p0 = 0.5
        val t = object : SurfaceTarget {
            override val id = "fake"; override val label = "fake"
            override fun modes() = listOf("a", "b", "c")
            override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) {}
            override fun knob(mode: Int, page: Int, i: Int, delta: Double) { if (i == 0) p0 = (p0 + delta).coerceIn(0.0, 1.0) }
            override fun button(id: String, down: Boolean, long: Boolean) { calls += "$id ${if (down) "down" else "up"}" }
            override fun view(mode: Int, bank: Int, page: Int) = SurfaceView(knobs = List(8) { SurfaceView.Knob("k$it", if (it == 0) p0 else 0.5) })
        }
        val s = Surface(profile) { now }.also { it.target = t }
        fun send(hex: String) = said(hex)!!.msg?.let { s.input(it) }
        send("F0 35 59 10 2F 7F F7"); now += 100; send("F0 35 59 10 2F 00 F7")
        assertEquals(1, s.mode, "> steps to the next mode")
        send("F0 35 59 10 5E 7F F7"); now += 100; send("F0 35 59 10 5E 00 F7")
        assertEquals(listOf("play down", "play up"), calls)
        send("F0 35 59 10 68 7F F7")
        send("F0 35 59 60 00 40 F7"); send("F0 35 59 60 00 41 F7"); send("F0 35 59 60 00 42 F7")
        send("F0 35 59 10 68 00 F7")
        assertTrue(p0 > 0.5, "knob 1 turned up")
        assertEquals(0, s.knobBank)
    }
}
