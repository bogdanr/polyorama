package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.remote.Key
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The SMC-PAD as the room's remote (PD2), through the real [Surface] and the pad's profile. */
class RemoteSurfaceTargetTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 10_000L

    private class Sink : RemoteSurfaceTarget.Sink {
        val calls = ArrayList<String>()
        var lit = true
        var vol = 40
        var favs = listOf<String>()
        override fun key(k: Key, repeat: Int) { calls += if (repeat == 0) "key ${k.name}" else "key ${k.name} r$repeat" }
        override fun wake(): Boolean { if (lit) return true; lit = true; calls += "wake"; return false }
        override fun volume() = vol
        override fun setVolume(level: Int) { vol = level; calls += "volume $level" }
        override fun mute() { calls += "mute" }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun record() { calls += "record" }
        override fun wall(d: Int) { calls += "wall $d" }
        override fun quickMenu() { calls += "quick" }
        override fun lampOff() { calls += "lamp off" }
        override fun identify() { calls += "identify" }
        override fun start(id: String) { calls += "start $id" }
        override fun favourites() = favs
        override fun chip(c: RemoteSurfaceTarget.Chip?) { calls += if (c == null) "chip -" else "chip ${c.text}${if (c.ringMs > 0) " ring ${c.ringMs}" else ""}" }
    }

    private val sink = Sink()
    private val target = RemoteSurfaceTarget(sink) { now }
    private val s = Surface(profile) { now }.also { it.target = target }

    /** Pad [row] (0 = top) [col] hit in [bank] and let go. */
    private fun tap(row: Int, col: Int, bank: Int = 0) { val n = note(row, col, bank); s.input(MidiMsg(0x99, n, 100)); s.input(MidiMsg(0x89, n, 0)) }
    private fun note(row: Int, col: Int, bank: Int = 0) = 36 + bank * 16 + (3 - row) * 4 + col
    private fun cc(n: Int, v: Int) = s.input(MidiMsg(0xB0, n, v))
    private fun take(): List<String> = ArrayList(sink.calls).also { sink.calls.clear() }

    @Test
    fun thePadsAreARemoteTopRowFirst() {
        val want = listOf(
            listOf("key HOME", "key UP", "key MENU", "quick"),
            listOf("key LEFT", "key OK", "key RIGHT", "mute"),
            listOf("key BACK", "key DOWN", "chip pad_r_lamp_hold ring 1000", "identify"),
            listOf("start vms", "start instrument", "chip pad_r_fav_none", "chip pad_r_fav_none"),
        )
        for (row in 0..3) for (col in 0..3) {
            if (row == 2 && col == 2) continue   // Lamp: below
            tap(row, col)
            assertEquals(listOf(want[row][col]), take(), "pad row $row col $col")
        }
        // pad 1 is bottom-left, pad 13 top-left: the profile's order
        assertEquals(RemoteSurfaceTarget.Act.VMS, RemoteSurfaceTarget.PADS[0])
        assertEquals(RemoteSurfaceTarget.Act.HOME, RemoteSurfaceTarget.PADS[12])
    }

    @Test
    fun bankBIsTheSameAsBankA() {
        for (row in 0..3) for (col in 0..3) {
            if (row == 2 && col == 2) continue
            tap(row, col, 0); val a = take()
            tap(row, col, 1); val b = take()
            assertEquals(a, b, "row $row col $col")
        }
    }

    @Test
    fun aHeldArrowRepeatsLikeARemoteKeyAndStopsOnRelease() {
        val n = note(1, 2)   // Right
        s.input(MidiMsg(0x99, n, 90))
        assertTrue(s.tick(), "a held arrow wants ticks")
        now += 399; s.tick()
        assertEquals(listOf("key RIGHT"), take(), "nothing repeats before 400 ms")
        now += 1; s.tick()
        now += 100; s.tick()
        now += 100; s.tick()
        assertEquals(listOf("key RIGHT r1", "key RIGHT r2", "key RIGHT r3"), take())
        s.input(MidiMsg(0x89, n, 0))
        now += 500
        assertFalse(s.tick(), "let go: no more ticks")
        assertEquals(emptyList(), take())
        // OK never repeats
        s.input(MidiMsg(0x99, note(1, 1), 90)); now += 2000; s.tick()
        assertEquals(listOf("key OK"), take())
    }

    @Test
    fun lampHeldASecondTurnsTheWallsOffWithARing() {
        val n = note(2, 2)
        s.input(MidiMsg(0x99, n, 100))
        assertEquals(listOf("chip pad_r_lamp_hold ring 1000"), take())
        now += 500; assertTrue(s.tick())
        assertEquals(0.5, s.view()!!.hold!!.progress, 0.01)
        now += 500; s.tick()
        assertEquals(listOf("chip -", "lamp off"), take())
        s.input(MidiMsg(0x89, n, 0))
        assertEquals(emptyList(), take(), "after the long press the release says nothing")
        // let go too soon: nothing goes dark, the line stays without its ring
        s.input(MidiMsg(0x99, n, 100)); now += 300; s.tick(); s.input(MidiMsg(0x89, n, 0))
        now += 2000; s.tick()
        assertEquals(listOf("chip pad_r_lamp_hold ring 1000", "chip pad_r_lamp_hold"), take())
    }

    @Test
    fun withTheWallsDarkTheFirstPressOnlyLightsThem() {
        sink.lit = false
        tap(1, 1)                       // OK: lights the room, nothing else (its release neither)
        assertEquals(listOf("wake"), take())
        tap(1, 1)
        assertEquals(listOf("key OK"), take())
        sink.lit = false
        cc(27, 127); cc(27, 0)          // Play
        assertEquals(listOf("wake"), take())
        sink.lit = false
        s.input(MidiMsg(0x99, note(2, 2), 100)); now += 1500; s.tick(); s.input(MidiMsg(0x89, note(2, 2), 0))
        assertEquals(listOf("wake"), take(), "a dark room's Lamp press lights it and never turns it off again")
    }

    @Test
    fun favouritesAreTheRoomsFirstTwoThatAreNotOnAPadAlready() {
        sink.favs = listOf("vms", "jungle", "instrument", "travellers", "gallery")
        tap(3, 2); tap(3, 3)
        assertEquals(listOf("start jungle", "start travellers"), take())
        sink.favs = listOf("jungle")
        tap(3, 3)
        assertEquals(listOf("chip pad_r_fav_none"), take())
        val v = target.view(0, 0, 0)
        assertEquals(SurfaceView.Level.LIT, v.pads[RemoteSurfaceTarget.PADS.indexOf(RemoteSurfaceTarget.Act.FAV1)].level)
        assertEquals(SurfaceView.Level.OFF, v.pads[RemoteSurfaceTarget.PADS.indexOf(RemoteSurfaceTarget.Act.FAV2)].level)
    }

    @Test
    fun theButtons() {
        for ((num, want) in listOf(25 to "wall -1", 26 to "wall 1", 27 to "play", 28 to "pause", 29 to "record")) {
            cc(num, 127); now += 900; s.tick(); cc(num, 0)
            assertEquals(listOf(want), take(), "CC $num acts once, held or not (`<` when let go: held 3 s, it is the menu)")
        }
    }

    @Test
    fun leftHeldThreeSecondsIsTheMenuNotTheLeftWall() {
        val events = ArrayList<MenuHold.Event>()
        s.onMenu = { e -> events += e }
        cc(25, 127)
        repeat(61) { now += 50; s.tick() }
        cc(25, 0)
        assertEquals(listOf(MenuHold.Event.SHOW, MenuHold.Event.GO), events)
        assertEquals(emptyList(), take(), "the remote stays on its wall; Home is the hub's (PD9)")
    }

    @Test
    fun k1IsTheRoomsVolumeAndNeverJumps() {
        sink.vol = 40
        cc(30, 100)                     // where the knob is: nothing yet
        assertEquals(emptyList(), take())
        for (v in 101..127) cc(30, v)   // all the way up: the room's volume reaches 100, never down on the way
        val ups = take().map { it.removePrefix("volume ").toInt() }
        assertTrue(ups.zipWithNext().all { (a, b) -> b > a }, "$ups")
        assertEquals(100, sink.vol)
        for (v in 126 downTo 0) cc(30, v)
        assertEquals(0, sink.vol)
        // the volume changed elsewhere (the phone): K1 goes on from there, not from where it left it
        now += 5000; sink.vol = 60; take()
        cc(30, 10); cc(30, 11)
        assertTrue(sink.vol in 61..70, "up from 60: ${sink.vol}")
        // no wall knows the volume yet: K1 does nothing
        sink.vol = -1; take(); cc(30, 40); cc(30, 50)
        assertEquals(emptyList(), take())
    }

    @Test
    fun k1MovesTheVolumeOnSmallTurnsToo() {
        sink.vol = 50
        cc(30, 64)
        for (v in 65..70) cc(30, v)
        assertTrue(sink.vol > 50, "six units up from the middle move it: ${sink.vol}")
    }

    @Test
    fun k2ToK8DoNothingInTheMenu() {
        // owner 2026-12-04: the pads are the arrows; K2 and K3 no longer scroll
        for (n in 31..37) { cc(n, 10); cc(n, 90) }
        assertEquals(emptyList(), take())
    }

    @Test
    fun theViewLabelsEveryPadKnobAndButton() {
        val v = s.view()!!
        assertEquals("pad_r_title", v.target)
        assertEquals(16, v.pads.size)
        assertTrue(v.pads.all { it.label.startsWith("pad_r_") })
        assertEquals("pad_r_home", v.pads[12].label)
        assertEquals("pad_r_vms", v.pads[0].label)
        assertEquals(SurfaceView.ACCENTS[0], v.pads[RemoteSurfaceTarget.PADS.indexOf(RemoteSurfaceTarget.Act.OK)].color)
        assertEquals(listOf("pad_r_volume") + List(7) { "pad_r_unused" }, v.knobs.map { it.label })
        assertEquals(0.4, v.knobs[0].value, 1e-9)
        assertEquals("40", v.knobs[0].text)
        assertEquals(setOf("prev", "next", "play", "stop", "record"), v.buttons.keys)
    }

    @Test
    fun aTargetChangeLetsGoOfAHeldArrow() {
        s.input(MidiMsg(0x99, note(0, 1), 100))   // Up held
        s.target = null
        now += 2000
        assertNull(s.view())
        assertFalse(target.tick())
        assertEquals(listOf("key UP"), take())
    }

    // ---- which target plays ------------------------------------------------------------------------------------

    private class Named(override val id: String) : SurfaceTarget {
        override val label = id
        override fun modes() = listOf("m")
        override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) {}
        override fun knob(mode: Int, page: Int, i: Int, delta: Double) {}
        override fun button(id: String, down: Boolean, long: Boolean) {}
        override fun view(mode: Int, bank: Int, page: Int) = SurfaceView()
    }

    @Test
    fun theFrontPicksTheTarget() {
        val made = ArrayList<String>()
        val ts = SurfaceTargets { d -> made += d; Named("remote:$d") }

        // the room: the remote, one per device, made once
        val r1 = ts.pick("pad1", SurfaceTargets.Front.ROOM, remoteOn = true)!!
        assertSame(r1, ts.pick("pad1", SurfaceTargets.Front.ROOM, true))
        assertEquals("remote:pad2", ts.pick("pad2", SurfaceTargets.Front.ROOM, true)!!.id)
        assertEquals(listOf("pad1", "pad2"), made)
        // midi_remote off: nothing (today's paths)
        assertNull(ts.pick("pad1", SurfaceTargets.Front.ROOM, remoteOn = false))
        // an instrument in front with no surface of its own yet: nothing, never the remote
        assertNull(ts.pick("pad1", SurfaceTargets.Front.VMS, true))
        assertNull(ts.pick("pad1", SurfaceTargets.Front.SYNTH, true))
        // PD4/PD5 register theirs
        val vms = Named("vms"); val synth = Named("synth")
        ts.put(SurfaceTargets.Front.VMS, vms); ts.put(SurfaceTargets.Front.SYNTH, synth)
        assertSame(vms, ts.pick("pad1", SurfaceTargets.Front.VMS, remoteOn = false), "an instrument's surface doesn't need midi_remote")
        assertSame(synth, ts.pick("pad1", SurfaceTargets.Front.SYNTH, true))
        ts.put(SurfaceTargets.Front.VMS, null)
        assertNull(ts.pick("pad1", SurfaceTargets.Front.VMS, true))
    }

    @Test
    fun whatIsInFront() {

        assertEquals(SurfaceTargets.Front.SYNTH, SurfaceTargets.front(synthScreen = true, vmsRunning = true, menuOpen = false))
        assertEquals(SurfaceTargets.Front.VMS, SurfaceTargets.front(synthScreen = false, vmsRunning = true, menuOpen = false))
        assertEquals(SurfaceTargets.Front.ROOM, SurfaceTargets.front(synthScreen = false, vmsRunning = true, menuOpen = true), "the menu over VMS-1 is the remote's")
        assertEquals(SurfaceTargets.Front.ROOM, SurfaceTargets.front(synthScreen = false, vmsRunning = false, menuOpen = false))
    }
}
