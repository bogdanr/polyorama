package io.github.bogdanr.polyorama.core.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Room sound v2, RS5: the numbers handed to the receiver effect (`synth/src/main/cpp/roomfx`). */
class ReceiverPlanTest {
    /** A 5.1 set on one card, wired as it came: centre on the first output, the fronts swapped, the rears on the last pair. */
    private val wired = SoundSetup.parse(
        """{"speakers":[
          {"ch":"FL","feed":{"unit":"wall","out":"usb","index":2}},{"ch":"FR","feed":{"unit":"wall","out":"usb","index":1}},
          {"ch":"C","feed":{"unit":"wall","out":"usb","index":0}},{"ch":"LFE","feed":{"unit":"wall","out":"usb","index":3}},
          {"ch":"RL","feed":{"unit":"wall","out":"usb","index":6},"dist":1.5,"trim":-2},{"ch":"RR","feed":{"unit":"wall","out":"usb","index":7}}],
          "crossover":100,"master":-4,"music":"wide","sub_low":30,"sub_cuts":[{"hz":48,"db":-6,"q":5}]}""")

    private class Plan(bytes: ByteArray) {
        val b: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val flags = b.getInt(12)
        val mains = b.getInt(16)
        val eq = b.getInt(20)
        fun out(c: Ch) = b.getInt(28 + 4 * c.ordinal)
        fun delay(c: Ch) = b.getInt(52 + 4 * c.ordinal)
        fun gain(c: Ch) = b.getFloat(76 + 4 * c.ordinal).toDouble()
        fun a(c: Ch, input: Int) = b.getFloat(108 + 4 * (c.ordinal * 8 + input)).toDouble()
        fun now(c: Ch, k: Int) = b.getFloat(300 + 4 * (c.ordinal * 2 + k)).toDouble()
        fun late(c: Ch, k: Int) = b.getFloat(348 + 4 * (c.ordinal * 2 + k)).toDouble()
    }

    @Test fun `the constants are the library's`() {
        val h = File("../synth/src/main/cpp/roomfx/roomfx.h").readText()
        fun def(name: String) = Regex("#define $name (0x[0-9a-fA-F]+|\\d+)").find(h)!!.groupValues[1].let {
            if (it.startsWith("0x")) it.substring(2).toLong(16) else it.toLong()
        }
        assertEquals(ReceiverPlan.LIB_VERSION.toLong(), def("ROOMFX_VERSION"))
        assertEquals(ReceiverPlan.MAGIC.toLong(), def("ROOMFX_PLAN_MAGIC"))
        assertEquals(ReceiverPlan.PARAM_VERSION.toLong(), def("ROOMFX_PARAM_VERSION"))
        assertEquals(ReceiverPlan.PARAM_STATS.toLong(), def("ROOMFX_PARAM_STATS"))
        assertEquals(ReceiverPlan.PARAM_PLAN.toLong(), def("ROOMFX_PARAM_PLAN"))
        assertEquals(ReceiverPlan.PARAM_BYPASS.toLong(), def("ROOMFX_PARAM_BYPASS"))
        assertEquals(ReceiverPlan.STATS_SIZE.toLong(), def("ROOMFX_STATS_SIZE"))
        val c = File("../synth/src/main/cpp/roomfx/roomfx.c").readText()
        val hex = ReceiverPlan.IMPL_UUID.replace("-", "")
        assertTrue("0x${hex.substring(0, 8)}, 0x${hex.substring(8, 12)}, 0x${hex.substring(12, 16)}, 0x${hex.substring(16, 20)}" in c, "the effect's id")
    }

    @Test fun `a session's channels go to the outputs the speakers are wired to`() {
        val p = Plan(assertNotNull(ReceiverPlan.of(wired, "wall")))
        assertEquals(listOf(2, 1, 0, 3, 6, 7), Ch.entries.map { p.out(it) })
        assertEquals(8, ReceiverPlan.channels(wired, "wall"))
        // Android's order in: front left, front right, centre, LFE, surround left and right, 7.1's two more.
        assertEquals(1.0, p.a(Ch.FL, 0)); assertEquals(1.0, p.a(Ch.FR, 1)); assertEquals(1.0, p.a(Ch.C, 2)); assertEquals(1.0, p.a(Ch.LFE, 3))
        assertEquals(1.0, p.a(Ch.RL, 4)); assertEquals(1.0, p.a(Ch.RR, 5))
        assertEquals(0.7071, p.a(Ch.RL, 6), 1e-4); assertEquals(0.7071, p.a(Ch.RR, 7), 1e-4)
        assertEquals(0.0, p.a(Ch.FL, 1)); assertEquals(0.0, p.a(Ch.C, 0))
        assertEquals(3, p.flags, "a sub, and stereo spread to the rears")
        assertEquals(0b110111, p.mains)
        assertEquals(3, p.eq, "one cut and the two sections of the lowest note")
        // Stereo's share for the rears (wide): later, softer, each side its own.
        assertEquals(0.6, p.late(Ch.RL, 0), 1e-6); assertEquals(0.0, p.late(Ch.RL, 1)); assertEquals(0.6, p.late(Ch.RR, 1), 1e-6)
        // The nearer rear plays later and softer, as in the room mix.
        assertEquals((1.0 / 343 * 48000).toInt().toDouble(), p.delay(Ch.RL).toDouble(), 1.0)
        assertEquals(0, p.delay(Ch.FL))
        val g = wired.gains()
        for (c in Ch.entries) assertEquals(g[c.ordinal], p.gain(c), 1e-6)
    }

    @Test fun `a pair without a sub gets everything, and no late copy of itself`() {
        val pair = wired.copy(speakers = wired.speakers.map { if (it.ch == Ch.FL || it.ch == Ch.FR) it else it.copy(on = false) })
        val p = Plan(assertNotNull(ReceiverPlan.of(pair, "wall")))
        assertEquals(listOf(2, 1, -1, -1, -1, -1), Ch.entries.map { p.out(it) })
        assertEquals(0, p.flags, "no crossover, nothing to spread to")
        assertEquals(0, p.eq)
        assertEquals(0.7071, p.a(Ch.FL, 2), 1e-4); assertEquals(0.7071, p.a(Ch.FR, 2), 1e-4) // the centre, shared
        assertEquals(0.7071, p.a(Ch.FL, 3), 1e-4); assertEquals(0.7071, p.a(Ch.FR, 3), 1e-4) // the LFE
        assertEquals(1.0, p.a(Ch.FL, 4)); assertEquals(1.0, p.a(Ch.FR, 5))                   // the surrounds
        for (c in Ch.entries) for (k in 0..1) { assertEquals(0.0, p.late(c, k)); assertEquals(0.0, p.now(c, k)) }
        assertEquals(3, ReceiverPlan.channels(pair, "wall"))
    }

    @Test fun `matrix mode makes a centre and rears from stereo`() {
        val p = Plan(assertNotNull(ReceiverPlan.of(wired.copy(music = MusicMode.MATRIX), "wall")))
        assertEquals(0.35355, p.now(Ch.C, 0), 1e-4); assertEquals(0.35355, p.now(Ch.C, 1), 1e-4)
        assertEquals(-0.15, p.now(Ch.FL, 0), 1e-6); assertEquals(-0.15, p.now(Ch.FL, 1), 1e-6)
        assertEquals(0.3, p.late(Ch.RL, 0), 1e-6); assertEquals(-0.3, p.late(Ch.RL, 1), 1e-6)
        assertEquals(-0.3, p.late(Ch.RR, 0), 1e-6); assertEquals(0.3, p.late(Ch.RR, 1), 1e-6)
        assertEquals(1, Plan(ReceiverPlan.of(wired.copy(music = MusicMode.STEREO), "wall")!!).flags)
    }

    @Test fun `only the projector with the card has a plan`() {
        assertNull(ReceiverPlan.of(wired, "another"))
        val jacks = wired.copy(speakers = wired.speakers.map { it.copy(feed = Feed("wall", Out.JACK, it.ch.ordinal % 2)) })
        assertNull(ReceiverPlan.of(jacks.copy(speakers = jacks.speakers.take(2) + jacks.speakers.drop(2).map { it.copy(on = false) }), "wall"))
        assertNull(ReceiverPlan.of(SoundSetup(), "wall"), "speakers nobody wired")
    }

    @Test fun `the plan is the one the library is tested with`() {
        val hex = ReceiverPlan.of(wired, "wall")!!.joinToString("") { "%02x".format(it) }
        val golden = File("src/test/resources/roomfx_plan.hex")
        if (!golden.exists() || golden.readText().trim() != hex) {
            val new = File(System.getProperty("java.io.tmpdir"), "roomfx_plan.hex").apply { writeText(hex + "\n") }
            throw AssertionError("the plan's bytes changed: copy ${new.path} to core/${golden.path}, then run synth/src/test/native/run.sh roomfx")
        }
    }

    @Test fun `what the effect reports is read back`() {
        val b = ByteBuffer.allocate(ReceiverPlan.STATS_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 1).putInt(4, 7).putInt(8, 2).putInt(12, 1000).putInt(16, 5).putInt(20, 90).putInt(24, 4000).putInt(28, 100)
        b.putInt(32, 8).putInt(36, 48000).putInt(40, 0x4000).putInt(44, 5).putFloat(52, 0.5f).putFloat(56, 0.25f).putFloat(88 + 8, 0.2f).putInt(120, 240)
        val s = ReceiverPlan.Stats(b.array())
        assertEquals(7, s.plan); assertEquals(2, s.sessions); assertEquals(1000, s.blocks); assertEquals(90, s.maxUs)
        assertEquals(40.0, s.meanUs, 1e-9); assertTrue(s.surround)
        assertEquals(-6.02, s.limiterDb, 0.01); assertEquals(0.25, s.inPeak[0], 1e-6); assertEquals(0.2, s.outPeak[2], 1e-6)
        assertEquals(0.4, s.cpuPct, 1e-6) // 4 ms of the second
    }

    @Test fun `the effect is added to the projector's list and taken out again`() {
        val vendor = """<?xml version="1.0" encoding="UTF-8"?>
<audio_effects_conf version="2.0" xmlns="http://schemas.android.com/audio/audio_effects_conf/v2_0">
    <!-- <library name="proxy" path="libeffectproxy.so"/> </libraries> -->
    <libraries>
        <library name="bundle" path="libbundlewrapper.so"/>
    </libraries>
    <effects>
        <effect name="bassboost" library="bundle" uuid="8631f300-72e2-11df-b57e-0002a5d5c51b"/>
    </effects>
    <!-- Audio post processor configurations.
        <postprocess>
            <stream type="music"><apply effect="music_post_proc"/></stream>
        </postprocess>
    -->

</audio_effects_conf>
"""
        val p = assertNotNull(ReceiverPlan.patch(vendor))
        val lines = p.split('\n')
        fun at(s: String) = lines.indexOfFirst { s in it }
        assertEquals(at("<library name=\"bundle\"") + 1, at("<library name=\"polyroomfx\" path=\"libpolyroomfx.so\"/>"))
        assertEquals(at("<effect name=\"bassboost\"") + 1, at("<effect name=\"polyroomfx\" library=\"polyroomfx\" uuid=\"${ReceiverPlan.IMPL_UUID}\"/>"))
        assertEquals(at("</audio_effects_conf>") - 1, at("<postprocess><stream type=\"music\"><apply effect=\"polyroomfx\"/></stream></postprocess>"))
        assertEquals(3, lines.size - vendor.split('\n').size)
        assertEquals(vendor, ReceiverPlan.strip(p))
        assertTrue(ReceiverPlan.patched(p)); assertFalse(ReceiverPlan.patched(vendor))
        assertNull(ReceiverPlan.patch(p), "already in")
        // A projector with post-processing of its own is left alone.
        assertNull(ReceiverPlan.patch(vendor.replace("    -->\n\n</audio", "    -->\n<postprocess></postprocess>\n</audio")))
        assertNull(ReceiverPlan.patch("<nothing/>"))
        assertTrue(abs(p.length - vendor.length) < 400)
    }
}
