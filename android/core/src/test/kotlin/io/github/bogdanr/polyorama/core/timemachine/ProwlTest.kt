package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.audio.Ch
import io.github.bogdanr.polyorama.core.audio.RoomMix
import io.github.bogdanr.polyorama.core.audio.SoundSetup
import io.github.bogdanr.polyorama.core.scene.PaceAnchor
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProwlTest {
    private val def = Scenes.TIMEMACHINE
    private val trip = TimeMachine.trip(def, def.defaults().toMutableList().also { it[0] = TimeMachine.Era.DINOSAURS.ordinal }, 0L, PaceAnchor())

    @Test fun `it comes round one side to the back, stops, and goes away up the other`() {
        for (seed in 1L..20L) for (heard in listOf(null, Prowl.LISTEN_S + 3)) {
            val p = Prowl(seed, 0, heard)
            assertTrue(p.steps.zipWithNext().all { (a, b) -> b.atS - a.atS > 1.0 }, "steps in order, never a run")
            assertEquals(1.0, p.steps.maxOf { it.near }, 1e-9)
            assertEquals(180.0, abs(p.az(Prowl.SILENCE_S)), 1.0)                      // right behind the box
            assertTrue(p.steps.none { it.atS > Prowl.BREATH_S && it.atS < p.leaveS - 0.1 }, "it stands still while they hold their breath")
            assertTrue(p.near(p.endS) < 0.15)
            // nothing jumps
            var t = 0.0
            while (t < p.endS) { assertTrue(abs(p.az(t + 0.02) - p.az(t)) < 3.0, "at $t"); assertTrue(p.eye(t) in 0.0..1.0 && p.tremor(t) in 0.0..1.0); t += 0.02 }
        }
    }

    @Test fun `silence sends it away, a voice opens the eye`() {
        val quiet = Prowl(7); val found = Prowl(7, 0, Prowl.LISTEN_S + 2)
        assertTrue(!quiet.found && quiet.says.none { it.id == "heard" } && quiet.eye(Prowl.LISTEN_S + 5) == 0.0)
        assertTrue(found.found && found.says.any { it.id == "heard" } && found.eye(Prowl.LISTEN_S + 2 + 3) > 0.99)
        assertTrue(!Prowl(7, 0, 3.0).found, "a word before they were asked for silence does not count")
        // the machine listens only when neither the narrator nor a step can be taken for the children
        assertTrue(quiet.steps.none { quiet.listening(it.atS) || quiet.listening(it.atS + 1.0) } && quiet.says.none { quiet.listening(it.atS) })
        for (p in listOf(quiet, found)) assertTrue(p.says.zipWithNext().all { (a, b) -> a.atS < b.atS })
    }

    @Test fun `the light sends it running, whenever it is turned on`() {
        for (at in listOf(0.3, 5.0, 14.0, Prowl.SILENCE_S, Prowl.LISTEN_S + 1)) {
            val p = Prowl(7, 0, null, at)
            assertTrue(p.leaveS < at + 1 && p.endS < at + 16)
            assertTrue(p.steps.zipWithNext().all { (a, b) -> b.atS > a.atS + 0.4 } && p.breaths.none { it.atS >= at } && p.says.last().id == "gone")
            assertTrue(p.says.dropLast(1).none { it.atS >= at })
            assertEquals(1.0, p.light(at + 1), 1e-6); assertEquals(0.0, p.light(at - 0.1), 1e-9)
            var t = 0.0
            while (t < p.endS) { assertTrue(abs(p.az(t + 0.02) - p.az(t)) < 3.0, "at $t"); t += 0.02 }
        }
        assertTrue(Prowl(7, 0, null, 60.0).chasedS == null, "it had already gone")
    }

    @Test fun `what the room did rides on the trip and is forgotten by the next one`() {
        val t0 = 1_800_000_000_000L
        val p = def.defaults().toMutableList().also { it[0] = TimeMachine.Era.DINOSAURS.ordinal }
        for (a in listOf(PaceAnchor(), PaceAnchor(t0 + 60_000, 4L, 0), PaceAnchor(t0 + 60_000, 2L, TimeMachine.FLYING))) {
            val before = TimeMachine.trip(def, p, t0, a)
            val now = before.startMs + ((before.arriveS + Prowl.AFTER_S + Prowl.LISTEN_S + 2) * 1000).toLong()
            val b = PaceAnchor.parse(TimeMachine.cued(a, t0, TimeMachine.Cue.HEARD, now).wire())!!
            assertEquals(before, TimeMachine.trip(def, p, t0, b))
            val (prowl, t) = Prowl.at(before, 7, TimeMachine.did(b), before.arriveS + Prowl.AFTER_S + Prowl.LISTEN_S + 3)!!
            assertTrue(prowl.found && abs(t - Prowl.LISTEN_S - 3) < 1e-6)
            // the next time it comes round it starts afresh
            assertTrue(!Prowl.at(before, 7, TimeMachine.did(b), before.arriveS + Prowl.AFTER_S + Prowl.EVERY_S + 50)!!.first.found)
            val c = TimeMachine.cued(b, t0, TimeMachine.Cue.LIGHT, now + 2000)
            assertTrue(Prowl.at(before, 7, TimeMachine.did(c), before.arriveS + Prowl.AFTER_S + Prowl.LISTEN_S + 5)!!.first.chasedS != null)
            assertEquals(null, TimeMachine.did(TimeMachine.changed(def, p, t0, c, now + 90_000, 0)))
        }
    }

    private class Room(val heardS: Double?, clips: Map<String, FloatArray>, val trip: TimeMachine.Trip, val sub: Boolean = true) {
        val synth = TimeMachineSynth()
        val beast = FloatArray(BLOCK)
        val out = FloatArray(BLOCK)
        private val did = heardS?.let { TimeMachine.Did(TimeMachine.Cue.HEARD, trip.arriveS + Prowl.AFTER_S + it) }
        init {
            val p = Prowl(SEED, 0, heardS)
            for (s in p.says) clips[s.id]?.let { synth.say(s.id, it, ((trip.arriveS + Prowl.AFTER_S + s.atS) * 48_000).toLong()) }
        }
        fun block(b: Int, own: Boolean) = synth.render(out, BLOCK, b * BLOCK.toLong(), trip, 0L, 2026, SEED, 4.5, 9.0, 1.0, true, 1.0, 0.0, if (own) beast else null, did, sub)
    }

    @Test fun `the step is the subwoofer's, as strong behind the room as ahead, and nothing clips`() {
        val p = Prowl(SEED)
        val room = Room(null, emptyMap(), trip)
        val mix = RoomMix(48_000, BLOCK).also { it.setup = ROOM }
        val from = trip.arriveS + Prowl.AFTER_S
        fun lfe(p0: Double, len: Double, all: FloatArray): Double { var e = 0.0; val a = (p0 * 48_000).toInt(); val n = (len * 48_000).toInt(); for (i in a until a + n) e += all[i] * all[i].toDouble(); return sqrt(e / n) }
        val seconds = (from + p.endS + 2).toInt()
        val sub = FloatArray(seconds * 48_000 + BLOCK); var peak = 0f
        for (b in 0 until seconds * 50) {
            room.block(b, true)
            mix.clear(BLOCK); mix.addPanned(room.out, BLOCK, 0.0, 0.0, 1.0); mix.addPanned(room.beast, BLOCK, room.synth.beastAz, room.synth.beastAz, 1.0)
            val o = mix.finish(BLOCK)
            for (i in 0 until BLOCK) { sub[b * BLOCK + i] = o[Ch.LFE.ordinal][i]; peak = maxOf(peak, abs(room.beast[i])) }
        }
        assertTrue(peak in 0.35f..0.95f, "peak $peak")
        val last = p.steps.last { it.atS < Prowl.BREATH_S }; val first = p.steps[2]
        val behind = lfe(from + last.atS, 0.4, sub); val ahead = lfe(from + first.atS, 0.4, sub)
        assertTrue(behind > 1.5 * ahead, "sub: behind $behind, ahead $ahead")
        assertTrue(20 * log10(behind) > -18, "a step under the box: ${20 * log10(behind)} dB on the sub")
        // between the breaths the sub is all but still
        val still = lfe(from + Prowl.LISTEN_S + 2, 0.4, sub)
        assertTrue(20 * log10(behind / still) > 12, "stillness $still")
    }

    @Test fun `with a subwoofer the bass stays and the rest steps down, so the room can be turned up`() {
        /** Loudness of the night's sounds, a spoken line and the last step's bass and edge, dB: [night, speech, bass, edge]. */
        fun levels(sub: Boolean): DoubleArray {
            val tone = FloatArray(48_000) { (0.2 * sin(it * 2 * PI * 600 / 24_000)).toFloat() }
            val room = Room(null, mapOf("notalone" to tone), trip, sub)
            val mix = RoomMix(48_000, BLOCK).also { it.setup = ROOM }
            val from = trip.arriveS + Prowl.AFTER_S; val last = Prowl(SEED).steps.last { it.atS < Prowl.BREATH_S }.atS
            val e = DoubleArray(4); val windows = listOf(from - 5 to from - 1, from + Prowl.NOT_ALONE_S + 0.2 to from + Prowl.NOT_ALONE_S + 1.8, from + last to from + last + 0.5)
            for (b in 0 until ((from + last + 1) * 50).toInt()) {
                room.block(b, true)
                mix.clear(BLOCK); mix.addPanned(room.out, BLOCK, 0.0, 0.0, 1.0); mix.addPanned(room.beast, BLOCK, room.synth.beastAz, room.synth.beastAz, 1.0)
                val o = mix.finish(BLOCK); val t = b / 50.0
                fun pow(c: Ch) = o[c.ordinal].take(BLOCK).sumOf { it * it.toDouble() }
                if (t >= windows[0].first && t < windows[0].second) e[0] += pow(Ch.C)
                if (t >= windows[1].first && t < windows[1].second) e[1] += pow(Ch.C)
                if (t >= windows[2].first && t < windows[2].second) { e[2] += pow(Ch.LFE); e[3] += pow(Ch.RL) + pow(Ch.RR) }
            }
            return DoubleArray(4) { 10 * log10(e[it]) }
        }
        val with = levels(true); val without = levels(false)
        println("night, speech, bass, edge with ${with.map { Math.round(it) }} without ${without.map { Math.round(it) }}")
        assertTrue(without[0] - with[0] in 7.0..11.0, "night ${without[0] - with[0]}")
        assertTrue(without[1] - with[1] in 6.0..9.0, "speech ${without[1] - with[1]}")
        assertTrue(with[2] > without[2] + 2, "the sub's own weight: ${with[2]} / ${without[2]}")
        assertTrue(with[3] < without[3] - 3, "the edge: ${with[3]} / ${without[3]}")
    }

    @Test fun `a wall's own speaker has it when it is by that wall`() {
        val wall = { az: Double ->
            val s = TimeMachineSynth(); val o = FloatArray(BLOCK); var e = 0.0
            val from = trip.arriveS + Prowl.AFTER_S; val step = Prowl(SEED).steps.last { it.atS < Prowl.BREATH_S }
            for (b in ((from - 2) * 50).toInt() until ((from + step.atS + 0.5) * 50).toInt()) {
                s.render(o, BLOCK, b * BLOCK.toLong(), trip, 0L, 2026, SEED, 4.5, 9.0, 1.0, true, 0.0, az)
                if (b >= ((from + step.atS) * 50).toInt()) for (x in o) e += x * x
            }
            e
        }
        assertTrue(wall(180.0) > 10 * wall(0.0))
    }

    /** `-Ptm.dump=<dir> [-Ptm.voices=<dir of voices>]`: the scene as the room hears it: 5.1, and two channels for headphones. */
    @Test fun dump() {
        val dir = System.getProperty("tm.dump")?.let { File(it) } ?: return
        val voices = System.getProperty("tm.voices")?.let { File(it).listFiles()!!.filter { d -> File(d, "notalone.wav").exists() }.sorted() } ?: listOf(null)
        for (v in voices) for (heard in listOf(null, Prowl.LISTEN_S + 3.4)) {
            val clips = HashMap<String, FloatArray>()
            v?.listFiles()?.filter { it.name.endsWith(".wav") }?.forEach { clips[it.nameWithoutExtension] = wav(it) }
            val room = Room(heard, clips, trip)
            val mix = RoomMix(48_000, BLOCK).also { it.setup = ROOM }
            val p = Prowl(SEED, 0, heard)
            val b0 = ((trip.arriveS + 6) * 50).toInt(); val b1 = ((trip.arriveS + Prowl.AFTER_S + p.endS) * 50).toInt()
            val six = ByteBuffer.allocate((b1 - b0) * BLOCK * 12).order(ByteOrder.LITTLE_ENDIAN)
            val two = ByteBuffer.allocate((b1 - b0) * BLOCK * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (b in b0 until b1) {
                room.block(b, true)
                mix.clear(BLOCK); mix.addPanned(room.out, BLOCK, 0.0, 0.0, 1.0); mix.addPanned(room.beast, BLOCK, room.synth.beastAz, room.synth.beastAz, 1.0)
                val o = mix.finish(BLOCK)
                fun pcm(x: Double) = (x * 32767).toInt().coerceIn(-32768, 32767).toShort()
                for (i in 0 until BLOCK) {
                    for (c in listOf(Ch.FL, Ch.FR, Ch.C, Ch.LFE, Ch.RL, Ch.RR)) six.putShort(pcm(o[c.ordinal][i].toDouble()))
                    val mid = 0.7 * o[Ch.C.ordinal][i] + 0.9 * o[Ch.LFE.ordinal][i]
                    two.putShort(pcm(0.8 * (mid + o[Ch.FL.ordinal][i] + 0.8 * o[Ch.RL.ordinal][i] - 0.25 * o[Ch.RR.ordinal][i])))
                    two.putShort(pcm(0.8 * (mid + o[Ch.FR.ordinal][i] + 0.8 * o[Ch.RR.ordinal][i] - 0.25 * o[Ch.RL.ordinal][i])))
                }
            }
            val name = (v?.name ?: "fara-voce") + if (heard == null) "-liniste" else "-auzit"
            save(File(dir, "$name-51.wav"), six, 6); save(File(dir, "$name.wav"), two, 2)
        }
    }

    private fun save(f: File, b: ByteBuffer, ch: Int) {
        val n = b.position(); val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(ch.toShort()).putInt(48000).putInt(96000 * ch)
            .putShort((2 * ch).toShort()).putShort(16).put("data".toByteArray()).putInt(n)
        f.outputStream().use { it.write(h.array()); it.write(b.array(), 0, n) }
    }

    /** A 24 kHz mono 16-bit WAV as the synth takes it (half its output rate). */
    private fun wav(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12
        while (b.getInt(at) != 0x61746164) at += 8 + b.getInt(at + 4)
        assertEquals(24_000, b.getInt(24))
        return FloatArray(b.getInt(at + 4) / 2) { b.getShort(at + 8 + 2 * it) / 32768f }
    }

    private companion object {
        const val BLOCK = 960
        const val SEED = 7L
        val ROOM = SoundSetup.decode("""{"format":"polyorama.sound","speakers":[""" + listOf("FL" to -30, "FR" to 30, "C" to 0, "LFE" to 0, "RL" to -110, "RR" to 110).withIndex()
            .joinToString(",") { (i, c) -> """{"ch":"${c.first}","on":true,"az":${c.second},"dist":2.5,"trim":0,"invert":false,"feed":{"unit":"u","out":"usb","index":$i}}""" } +
            """],"crossover":100,"lfe":0,"master":-4,"music":"wide","sub_cuts":[],"sub_low":30}""")!!
    }
}
