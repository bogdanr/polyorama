package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControllerProfileTest {
    private val pad = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())

    /**
     * What the owner's pad sent on 2026-12-04 (Pad Live's unknowns): SHIFT + OCTAVE/TRANSPOSE move every pad by 16 notes
     * (pad 1: 52, 36, 20), those ranges play as bank A; KNOB BANK 2 = CC 38-45 for the same knobs; channel pressure.
     */
    @Test
    fun everyNoteThePadCanSendIsAPad() {
        for (base in listOf(20, 4, 68, 84, 100)) for (n in 1..16) {
            val h = assertNotNull(pad.find(MidiMsg(0x99, base + n - 1, 90)), "note ${base + n - 1}")
            assertEquals("pad$n", h.element.id); assertEquals(0, h.bank, "only PAD BANK's 52-67 is bank B")
        }
        assertEquals("pad12", pad.find(MidiMsg(0x99, 127, 90))!!.element.id)
        assertEquals(1, pad.find(MidiMsg(0x99, 52, 90))!!.bank)
        for (k in 1..8) pad.find(MidiMsg(0xB0, 37 + k, 5))!!.let { assertEquals("k$k", it.element.id); assertEquals(1, it.bank) }
        assertNull(pad.find(MidiMsg(0xD9, 79)), "pressure is no element...")
        assertTrue(pad.isAftertouch(MidiMsg(0xD9, 79)), "...but known")
        assertTrue(!pad.isAftertouch(MidiMsg(0xB0, 99, 1)))
    }

    /** The factory map (plan, confirmed by spectalive/smc-pad and QLC+ PR #2168). */
    @Test
    fun theSmcPadAssetHasTheFactoryMap() {
        assertEquals("smc-pad", pad.id)
        assertEquals(16, pad.pads.size); assertEquals(8, pad.knobs.size)
        assertEquals(listOf("A", "B"), pad.banks)
        assertEquals("chromatic", pad.vmsDrums); assertTrue(pad.surface)
        for (n in 1..16) {
            val a = pad.find(MidiMsg(0x99, 35 + n, 100))!!
            assertEquals("pad$n", a.element.id); assertEquals(0, a.bank); assertEquals(n - 1, a.element.slot)
            val b = pad.find(MidiMsg(0x99, 51 + n, 100))!!
            assertEquals("pad$n", b.element.id); assertEquals(1, b.bank)
        }
        assertEquals("pad1", pad.find(MidiMsg(0x89, 36, 0))!!.element.id, "a note-off finds its pad")
        for (k in 1..8) assertEquals("k$k", pad.find(MidiMsg(0xB0, 29 + k, 64))!!.element.id)
        val roles = mapOf(25 to "prev", 26 to "next", 27 to "play", 28 to "stop", 29 to "record")
        for ((cc, role) in roles) assertEquals(role, pad.find(MidiMsg(0xB0, cc, 127))!!.element.role)
        assertNotNull(pad.role("shift")); assertNotNull(pad.role("bank"))
        assertNull(pad.find(MidiMsg(0xB0, 64, 127)), "the sustain pedal is not on the pad")
        assertEquals("pad16", pad.find(MidiMsg(0x99, 35, 100))!!.element.id, "an octave down, pad 16 is 35")
        assertNull(pad.find(MidiMsg(0x99, 3, 100)), "below the lowest octave: nothing")
    }

    /** Pad 1 sits bottom-left and pad 13 top-left (the panel's print, spectalive/smc-pad README). */
    @Test
    fun padOneIsBottomLeftInMpcOrder() {
        val p = pad.pads.associateBy { it.id }
        assertTrue(p["pad1"]!!.y > p["pad13"]!!.y, "pad 1 below pad 13")
        assertEquals(p["pad1"]!!.x, p["pad13"]!!.x)
        assertTrue(p["pad4"]!!.x > p["pad1"]!!.x)
        assertEquals(p["pad1"]!!.y, p["pad4"]!!.y)
        for (e in pad.elements) assertTrue(e.x >= 0 && e.y >= 0 && e.x + e.w <= pad.width && e.y + e.h <= pad.height, "${e.id} inside the box")
    }

    /** PD1: laid out as the photos show it: knobs left (numbered from the bottom), pads middle, a column of 10 buttons right. */
    @Test
    fun theSmcPadIsDrawnAsThePhotosShowIt() {
        val k = pad.knobs.associateBy { it.id }
        assertEquals((1..8).map { "$it" }, pad.knobs.map { it.label }, "the printed numbers")
        assertTrue(k["k1"]!!.y > k["k7"]!!.y && k["k1"]!!.x == k["k7"]!!.x, "knob 1 (CC 30) bottom-left, 7 top-left")
        assertTrue(k["k8"]!!.x > k["k7"]!!.x && k["k8"]!!.y == k["k7"]!!.y, "knob 8 top-right")
        assertEquals(listOf("RATE", "SWING", "TEMPO", "LATCH", "", "", "", ""), pad.knobs.map { it.caption })
        val padsLeft = pad.pads.minOf { it.x }; val padsRight = pad.pads.maxOf { it.x + it.w }
        assertTrue(pad.knobs.all { it.x + it.w < padsLeft }, "knobs left of the pads")
        assertEquals(10, pad.buttons.size)
        assertTrue(pad.buttons.all { it.x > padsRight }, "buttons right of the pads")
        assertEquals(listOf("bluetooth", "bank", "knob_bank", "prev", "next", "play", "stop", "record", "shift", "repeat"),
            pad.buttons.sortedBy { it.y }.map { it.role })
        for (id in listOf("bt", "knob_bank", "repeat", "shift", "bank")) assertEquals(ControllerProfile.Msg.NONE, pad.element(id)!!.msg, id)
        assertEquals(listOf("PRESETS 1", "1/4"), pad.element("pad1")!!.print)
        assertEquals(listOf("OCTAVE+", "TAP TEMPO"), pad.element("pad16")!!.print)
        assertTrue(pad.pads.all { it.print.size == 2 })
        assertEquals(ControllerProfile.Body(5.0, "SMC-PAD"), pad.body)
        assertTrue(pad.width / pad.height in 1.4..1.6, "a landscape body about 1.5:1")
    }

    /** Body, caption and print are optional: a profile written before them reads as before, and writes none back. */
    @Test
    fun bodyCaptionAndPrintAreOptional() {
        val p = ControllerProfile.parse("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"pad","type":"note","num":1}]}""")
        assertNull(p.body); assertEquals("", p.elements[0].caption); assertEquals(emptyList(), p.elements[0].print)
        val j = p.toJson()
        assertTrue("body" !in j)
        @Suppress("UNCHECKED_CAST") val e = (j["elements"] as List<Map<String, Any?>>)[0]
        assertTrue("caption" !in e && "print" !in e)
        val q = ControllerProfile.parse("""{"id":"x","match":{"name":"x"},"body":{"label":"X-1"},"elements":[{"id":"a","kind":"knob","type":"cc","num":1,"caption":"RATE"},{"id":"b","kind":"pad","type":"note","num":2,"print":"ONE"}]}""")
        assertEquals(ControllerProfile.Body(0.0, "X-1"), q.body)
        assertEquals("RATE", q.elements[0].caption); assertEquals(listOf("ONE"), q.elements[1].print)
        assertEquals(q, ControllerProfile.parse(MiniJson.write(q.toJson())))
        assertTrue("print" in assertFailsWith<MiniJson.Error> { ControllerProfile.parse("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"pad","type":"note","num":1,"print":["1","2","3","4","5"]}]}""") }.message!!)
        assertTrue("role" in assertFailsWith<MiniJson.Error> { ControllerProfile.parse("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"button","role":"jump"}]}""") }.message!!)
    }

    @Test
    fun aChannelSetDifferentlyInTheEditorStillLandsOnItsElement() {
        assertEquals("pad1", pad.find(MidiMsg(0x90, 36, 100))!!.element.id)
        assertEquals("k1", pad.find(MidiMsg(0xB3, 30, 1))!!.element.id)
    }

    @Test
    fun namesMatchIgnoringCaseSpacesAndDashes() {
        assertTrue(pad.matches("SMC-PAD")); assertTrue(pad.matches("smc pad 2")); assertTrue(pad.matches("M-VAVE SMCPAD"))
        assertTrue(!pad.matches("microKEY-25")); assertTrue(!pad.matches(""))
        assertEquals(pad, ControllerProfile.pick(listOf(pad), "SMC-PAD"))
        assertNull(ControllerProfile.pick(listOf(pad), "Keystation"))
    }

    @Test
    fun itRoundTripsThroughJson() {
        val again = ControllerProfile.parse(MiniJson.write(pad.toJson()))
        assertEquals(pad, again)
    }

    @Test
    fun badOverridesSayWhatIsWrong() {
        fun err(json: String) = assertFailsWith<MiniJson.Error> { ControllerProfile.parse(json) }.message!!
        assertTrue("id" in err("""{"match":{"name":"x"},"elements":[]}"""))
        assertTrue("lower-case" in err("""{"id":"Bad Id","match":{"name":"x"},"elements":[]}"""))
        assertTrue("match" in err("""{"id":"x","elements":[]}"""))
        assertTrue("x/a: kind" in err("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"slider"}]}"""))
        assertTrue("0-127" in err("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"pad","type":"note","num":200}]}"""))
        assertTrue("two elements" in err("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"pad","type":"note","num":1},{"id":"a","kind":"pad","type":"note","num":2}]}"""))
        assertTrue("needs \"num\"" in err("""{"id":"x","match":{"name":"x"},"elements":[{"id":"a","kind":"knob","type":"cc"}]}"""))
        assertTrue("line" in err("""{"id":"x",""").lowercase())
    }

    @Test
    fun aBendElementIsFoundWithoutANumber() {
        val p = ControllerProfile.parse("""{"id":"k","match":{"name":"k"},"elements":[{"id":"bend","kind":"knob","type":"bend","ch":1}]}""")
        assertEquals("bend", p.find(MidiMsg(0xE0, 0, 64))!!.element.id)
    }

    @Test
    fun aGenericProfileIsDrawnFromWhatTheDeviceSent() {
        val g = ControllerProfile.generic("midi:x", "microKEY", listOf(64, 60, 62, 60), listOf(74, 1))
        assertTrue(g.generic)
        assertEquals(listOf("n60", "n62", "n64"), g.elements.filter { it.kind == ControllerProfile.Kind.KEY }.map { it.id })
        assertEquals(listOf("cc1", "cc74"), g.knobs.map { it.id })
        assertEquals("n62", g.find(MidiMsg(0x93, 62, 1))!!.element.id, "any channel")
        assertEquals("C4", g.element("n60")!!.label)
        val keys = g.elements.filter { it.kind == ControllerProfile.Kind.KEY }
        assertTrue(keys.zipWithNext().all { (a, b) -> a.x < b.x }, "lowest left")
        assertTrue(g.knobs.all { k -> keys.all { k.y + k.h <= it.y } }, "knobs above the keys")
    }
}
