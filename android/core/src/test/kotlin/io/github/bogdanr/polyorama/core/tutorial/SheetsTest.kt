package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The web's cheat sheets are the wall's own views, every mode (SMC-PAD plan PD8), and every word on them is written. */
class SheetsTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())

    @Suppress("UNCHECKED_CAST")
    @Test fun everyModeOfEveryTarget() {
        val all = Sheets.of(profile)
        assertEquals(listOf("remote", "vms", "synth"), all.keys.toList())
        assertEquals(listOf("pad_v_drums", "pad_v_drum_steps", "pad_v_bass_keys", "pad_v_bass_steps", "pad_v_session"), all["vms"]!!.map { it["mode"] })
        assertEquals(listOf("pad_s_drums", "pad_s_keys", "pad_s_session", "pad_s_mix"), all["synth"]!!.map { it["mode"] })
        val remote = all["remote"]!!.first()
        val pads = remote["pads"] as List<Map<String, Any?>>
        assertEquals(16, pads.size)
        assertEquals("pad_r_up", pads[13]["label"], "pad 14 (top row) is Up, as the lesson says")
        val xml = File("../agent/src/main/res/values/strings.xml").readText()
        val names = Regex("<string name=\"([a-z0-9_]+)\"").findAll(xml).map { it.groupValues[1] }.toSet()
        for ((_, modes) in all) for (m in modes) {
            val keys = listOf(m["mode"], m["hint"]) + (m["pads"] as List<Map<String, Any?>>).map { it["label"] } + (m["knobs"] as List<Map<String, Any?>>).map { it["label"] }
            val missing = keys.filterIsInstance<String>().filter { it.isNotEmpty() && it.matches(Regex("[a-z0-9_]+")) && it.startsWith("pad_") && it !in names }
            assertTrue(missing.isEmpty(), "${m["mode"]}: no string for $missing")
        }
    }

    /**
     * The web tests' mock unit serves what the wall would: the sheets and the lessons, from this one file. Written here
     * (it follows the code), and a test run that changes it says so, so the change is seen and committed.
     */
    @Test fun theWebTestsFixtureFollowsTheCode() {
        val text = io.github.bogdanr.polyorama.core.mood.MiniJson.write(linkedMapOf("profile" to profile.id, "sheets" to Sheets.of(profile),
            "lessons" to TutorialState().list())) + "\n"
        val f = File("../agent/src/test/web/tutorial.json")
        val before = if (f.exists()) f.readText() else ""
        if (before != text) f.writeText(text)
        assertTrue(before == text, "agent/src/test/web/tutorial.json was out of date: written now, run again and commit it")
    }
}
