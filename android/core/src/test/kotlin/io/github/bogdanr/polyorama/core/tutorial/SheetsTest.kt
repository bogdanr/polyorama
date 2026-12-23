package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The web's cheat sheets are the wall's own views, every mode in both of the pads' banks (SMC-PAD plan PD8, pad layout plan VP8), and every word on them is written. */
class SheetsTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())

    @Suppress("UNCHECKED_CAST")
    @Test fun everyModeOfEveryTarget() {
        val all = Sheets.of(profile)
        assertEquals(listOf("remote", "vms", "synth"), all.keys.toList())
        // VMS-1 (pad layout plan VP2): each mode played, then what PAD BANK makes of the pads
        assertEquals(listOf("pad_v_drums" to 0, "pad_v_drums" to 1, "pad_v_bass" to 0, "pad_v_bass" to 1, "pad_v_session" to 0, "pad_v_session" to 1,
            "pad_v_songs" to 0, "pad_v_songs" to 1, "pad_v_sampler" to 0, "pad_v_sampler" to 1), all["vms"]!!.map { it["mode"] to it["bank"] })
        assertEquals(listOf("pad_v_hint_drums", "pad_v_hint_drum_steps", "pad_v_hint_bass", "pad_v_hint_bass_steps", "pad_v_hint_session", "pad_v_hint_session_b",
            "pad_v_hint_songs", "pad_v_hint_songs_b", "pad_v_hint_sampler", "pad_v_hint_clip_steps"), all["vms"]!!.map { it["hint"] })
        assertEquals(listOf("", "pad_help_bank_2", "", "pad_help_bank_2", "", "pad_help_bank_2", "", "pad_help_bank_2", "", "pad_help_bank_2"), all["vms"]!!.map { it["bank_name"] })
        // the synth: Keys has a function layer and Session four more patterns after PAD BANK
        assertEquals(listOf("pad_s_drums" to 0, "pad_s_keys" to 0, "pad_s_keys" to 1, "pad_s_session" to 0, "pad_s_session" to 1, "pad_s_mix" to 0),
            all["synth"]!!.map { it["mode"] to it["bank"] })
        // the remote's pads are the same in both banks: one sheet, and no knob has another thing after KNOB BANK
        assertEquals(listOf("pad_r_title" to 0), all["remote"]!!.map { it["mode"] to it["bank"] })
        val remote = all["remote"]!!.first()
        val pads = remote["pads"] as List<Map<String, Any?>>
        assertEquals(16, pads.size)
        assertEquals("pad_r_up", pads[13]["label"], "pad 14 (top row) is Up, as the lesson says")
        assertEquals("pad_r_volume", (remote["knob_names"] as List<String>)[0])
        assertEquals(List(8) { "" }, remote["knob_names_2"])
        val xml = File("../agent/src/main/res/values/strings.xml").readText()
        val names = Regex("<string name=\"([a-z0-9_]+)\"").findAll(xml).map { it.groupValues[1] }.toSet()
        for ((_, modes) in all) for (m in modes) {
            val keys = listOf(m["mode"], m["hint"], m["bank_name"]) + (m["pads"] as List<Map<String, Any?>>).map { it["label"] } +
                (m["knobs"] as List<Map<String, Any?>>).map { it["label"] } + (m["knobs_other"] as List<Map<String, Any?>>).map { it["label"] } +
                (m["knob_names"] as List<String>) + (m["knob_names_2"] as List<String>)
            val missing = keys.filterIsInstance<String>().filter { it.isNotEmpty() && it.matches(Regex("[a-z0-9_]+")) && (it.startsWith("pad_") || it.startsWith("vms_")) && it !in names }
            assertTrue(missing.isEmpty(), "${m["mode"]}: no string for $missing")
        }
    }

    /** Both knob banks of every VMS-1 sheet, as the plan's table has them (K1 first): the first bank's and KNOB BANK's. */
    @Suppress("UNCHECKED_CAST")
    @Test fun bothKnobBanksOfVms() {
        val vms = Sheets.of(profile)["vms"]!!
        fun knobs(mode: String, bank: Int) = vms.first { it["mode"] == mode && it["bank"] == bank }.let { (it["knob_names"] as List<String>) to (it["knob_names_2"] as List<String>) }
        val (d1, d2) = knobs("pad_v_drums", 0)
        // (K1 is the volume in both banks: the second bank's name is left out where it is the first's)
        assertEquals(listOf("pad_v_volume", "vms_level", "vms_tune", "vms_decay", "vms_tone", "", "", ""), d1)
        assertEquals(listOf("", "vms_swing", "vms_tempo", "vms_voice", "vms_pump", "", "", ""), d2)
        assertEquals(d1 to d2, knobs("pad_v_drums", 1), "the knobs are the same whichever bank the pads are in")
        val (b1, b2) = knobs("pad_v_bass", 0)
        assertEquals(listOf("pad_v_volume", "vms_drive", "vms_attack", "vms_decay", "vms_sustain", "vms_release", "vms_cutoff", "vms_resonance"), b1)
        assertEquals(listOf("", "vms_swing", "vms_tempo", "vms_env_amount", "vms_wave", "vms_sub", "vms_octave", "vms_glide"), b2)
        // Session, the mixer: the sampler's channel on knob 3, the bass's on 5 and 6, the drums' on 7 (where a sound is placed needs a room with speakers)
        val (s1, s2) = knobs("pad_v_session", 0)
        assertEquals(listOf("", "", "pad_v_volume", "", "pad_v_volume", "vms_cutoff", "pad_v_volume", ""), s1)
        assertEquals(List(8) { "" }, s2)
        assertEquals(s1 to s2, knobs("pad_v_songs", 0))
        // the sampler: the beat's knobs, and after KNOB BANK the tape machine's
        val (p1, p2) = knobs("pad_v_sampler", 0)
        assertEquals(listOf("pad_v_volume", "vms_level", "vms_tune", "pad_v_kit", "", "vms_space", "vms_tempo", "vms_swing"), p1)
        assertEquals("", p2[0], "the volume stays where it is"); assertTrue(p2.drop(1).any { it.isNotEmpty() }, p2.toString())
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
