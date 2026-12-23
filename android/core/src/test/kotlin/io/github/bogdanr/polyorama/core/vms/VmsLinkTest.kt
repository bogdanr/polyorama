package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.remote.Key
import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Several devices as one VMS-1 (plan VMS-1 v1, sections 4 and 6.6): who is heard, and that all of them stay alike. */
class VmsLinkTest {
    private class Fake(var clock: Long) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        var watched = -1
        /** How far what is heard is behind what the engine makes. */
        var latency = 0L
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun heardMs() = clock - latency
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) { watched = bus }
        override val sampleRate = 48000
    }

    /** A room's network in one place: devices by address, every packet delivered at once unless [drop] says no. */
    private class Net {
        var time = 100_000L
        val devices = LinkedHashMap<SocketAddress, Dev>()
        var drop: (from: Dev, to: Dev, n: Int) -> Boolean = { _, _, _ -> false }
        private var count = 0
        fun deliver(from: Dev, to: SocketAddress, data: ByteArray) {
            val d = devices[to] ?: return
            if (!d.on || drop(from, d, count++)) return
            d.link.receive(from.addr, data, data.size)
        }
        /** Time goes by on every device: engines, pumps, links. */
        fun run(ms: Long) {
            val until = time + ms
            while (time < until) {
                time += 10
                for (d in devices.values) if (d.on) { d.port.clock += 10; d.vms.pump(); d.link.tick() }
            }
        }
    }

    /** A wall (rank 0 or more) or a phone (rank below 0) with its engine, its instrument and its place on the link. */
    private class Dev(val net: Net, val n: Int, @Volatile var rank: Int, engineStart: Long, key: ByteArray = KEY) {
        @Volatile var plays = false
        val addr: SocketAddress = InetSocketAddress("10.0.0.$n", VmsLink.PORT)
        val port = Fake(engineStart)
        val vms = VmsInstrument(port).also { it.init() }
        var on = true
        var told: SocketAddress? = null
        val roles = ArrayList<VmsLink.Role>()
        val link: VmsLink = VmsLink(n, key, { rank }, port, { to, data -> net.deliver(this, to, data) },
            { if (rank < 0) listOfNotNull(told) else net.devices.values.filter { it !== this && it.walls }.map { it.addr } }, { net.time }, { plays })
        val walls = rank >= 0
        init { link.vms = vms; link.onRole = { roles.add(it) }; net.devices[addr] = this }
    }

    private companion object { val KEY = VmsLink.key("a secret the walls share".toByteArray()) }

    private fun room(vararg ranks: Int): Pair<Net, List<Dev>> {
        val net = Net()
        return net to ranks.mapIndexed { i, r -> Dev(net, i + 1, r, 5_000L + i * 77_000L) }
    }

    @Test fun oneWallOfTheRoomIsHeardAndItIsTheOneWithTheBestOutput() {
        val (net, d) = room(0, 2, 0)
        net.run(1500)
        assertEquals(listOf(VmsLink.Role.MIRROR, VmsLink.Role.HOST, VmsLink.Role.MIRROR), d.map { it.link.role })
        assertEquals(2, d[1].link.members); assertTrue(d.all { it.link.hostId == 2 })
        // a wall that comes later with an output no better joins: the music stays where it is
        val late = Dev(net, 9, 2, 1_000L)
        net.run(3000)
        assertEquals(VmsLink.Role.MIRROR, late.link.role); assertEquals(VmsLink.Role.HOST, d[1].link.role)
        // the host goes: another wall takes over, with everything as it was
        d[1].vms.set(VmsFocus.Tempo, 0.5); d[1].vms.gridTouch(DrumVoice.PERC.ordinal, 9)
        net.run(300)
        d[1].on = false
        net.run(4000)
        val hosts = (d + late).filter { it.on && it.link.role == VmsLink.Role.HOST }
        assertEquals(listOf(late), hosts, "the better output of those left")
        assertTrue((d + late).filter { it.on }.all { it.link.hostId == 9 && it.vms.clock.bpm == 130.0 && it.vms.drums.pattern[DrumVoice.PERC, 9] == DrumPattern.HIT })
    }

    @Test fun theWallWithTheBetterOutputTakesTheSoundOver() {
        val (net, d) = room(0, 0, 0)
        net.run(3000)
        val first = d.single { it.link.role == VmsLink.Role.HOST }
        first.vms.set(VmsFocus.Tempo, 0.5); first.vms.gridTouch(DrumVoice.PERC.ordinal, 9); first.vms.play(true)
        net.run(600)
        // a sound card is plugged into another wall: after a moment that wall is the one heard, the rest follow it
        val card = d.first { it !== first }
        card.rank = VmsLink.BEST
        net.run(800)
        assertEquals(first, d.single { it.link.role == VmsLink.Role.HOST }, "not at once: a card being plugged in comes and goes")
        net.run(2200)
        assertEquals(listOf(card), d.filter { it.link.role == VmsLink.Role.HOST })
        assertTrue(d.all { it.link.hostId == card.n })
        assertEquals(2, card.link.members)
        for (x in d) {
            assertEquals(130.0, x.vms.clock.bpm, "device ${x.n}"); assertTrue(x.vms.clock.playing, "device ${x.n}")
            assertEquals(DrumPattern.HIT, x.vms.drums.pattern[DrumVoice.PERC, 9], "device ${x.n}")
        }
        // and what is done afterwards goes through the new one
        d.first { it !== card && it !== first }.vms.gridTouch(DrumVoice.KICK.ordinal, 3)
        net.run(300)
        val kick = d.map { it.vms.drums.pattern[DrumVoice.KICK, 3] }
        assertEquals(1, kick.distinct().size, "$kick")
        // a wall that joins a room already playing with the best output of all takes it over as well
        card.rank = 0
        net.run(3000)
        val late = Dev(net, 9, 2, 1_000L)
        net.run(4000)
        assertEquals(listOf(late), (d + late).filter { it.link.role == VmsLink.Role.HOST })
        assertTrue((d + late).all { it.link.hostId == 9 && it.vms.clock.bpm == 130.0 && it.vms.clock.playing })
    }

    @Test fun theSoundFollowsThePlayerButNeverToAWorseOutput() {
        // three HY450s alike: the pad is switched on at the second; a moment later the second is heard, all follow it
        val (net, d) = room(1, 1, 1)
        net.run(3000)
        val first = d.single { it.link.role == VmsLink.Role.HOST }
        first.vms.set(VmsFocus.Tempo, 0.5); first.vms.play(true)
        net.run(600)
        val pad = d.first { it !== first }
        pad.plays = true
        net.run(3000)
        assertEquals(listOf(pad), d.filter { it.link.role == VmsLink.Role.HOST })
        assertTrue(d.all { it.link.hostId == pad.n && it.vms.clock.bpm == 130.0 && it.vms.clock.playing })
        // the pad goes: nothing moves (alike again, the host stays)
        pad.plays = false
        net.run(3000)
        assertEquals(listOf(pad), d.filter { it.link.role == VmsLink.Role.HOST })
        // a pad on a wall whose loudspeaker is worse (a HY300, half a second late) does not take the sound there
        val (net2, e) = room(1, 0)
        e[1].plays = true
        net2.run(4000)
        assertEquals(listOf(e[0]), e.filter { it.link.role == VmsLink.Role.HOST })
        // with the pad played on a wall from the start, that wall is heard first
        val (net3, f) = room(1, 1, 1)
        f[2].plays = true
        net3.run(3000)
        assertEquals(listOf(f[2]), f.filter { it.link.role == VmsLink.Role.HOST })
        assertEquals(listOf(VmsLink.Role.HOST), f[2].roles, "no other wall was heard on the way")
    }

    @Test fun aWallAloneIsItsOwnHostAtOnce() {
        val (net, d) = room(0)
        net.run(30)
        assertEquals(VmsLink.Role.HOST, d[0].link.role); assertEquals(listOf(VmsLink.Role.HOST), d[0].roles)
    }

    @Test fun whatIsDoneOnAnyDeviceIsDoneOnAll() {
        val (net, d) = room(1, 0, 0)
        net.run(1500)
        assertEquals(VmsLink.Role.HOST, d[0].link.role)
        // a phone is told where the host is, and joins as a control surface
        val phone = Dev(net, 50, -1, 9_000L).also { it.told = d[0].addr }
        net.run(600)
        assertEquals(VmsLink.Role.MIRROR, phone.link.role); assertEquals(3, d[0].link.members)
        val all = d + phone
        // a handle dragged on the phone, a step set with a wall's remote, a voice switched off on the host
        phone.vms.focus(VmsFocus.bass(BassParam.CUTOFF)); phone.vms.set(VmsFocus.bass(BassParam.CUTOFF), 0.9)
        d[2].vms.focus(VmsFocus.Grid); d[2].vms.set(VmsFocus.Grid, 5 / 15.0); d[2].vms.key(Key.OK, 0)
        d[0].vms.mute(DrumVoice.HAT)
        net.run(300)
        for (x in all) {
            assertEquals(0.9, x.vms.bass.settings.norm(BassParam.CUTOFF), 1e-6, "device ${x.n}")
            assertEquals(DrumPattern.HIT, x.vms.drums.pattern[DrumVoice.KICK, 5], "device ${x.n}")
            assertTrue(x.vms.drums.muted(DrumVoice.HAT), "device ${x.n}")
            assertEquals(VmsFocus.Grid, x.vms.focus)
        }
        assertEquals(1, d[0].port.sent.count { it.second.contains("F") && it.second.startsWith("i48") && it.first < 0 }.coerceAtMost(1), "the setting reached the host's engine")
        // a pad played on the phone is struck in every device's engine, once
        all.forEach { it.port.sent.clear() }
        phone.vms.voice(DrumVoice.CLAP, strike = true)
        net.run(100)
        for (x in all) assertEquals(1, x.port.sent.count { it.second == "i46l0.60Z" }, "device ${x.n}")
        // a note held on the phone sounds on all, and ends on all
        phone.vms.note(40); net.run(100)
        assertTrue(all.all { it.vms.bass.live && it.vms.bass.note == 40 })
        phone.vms.noteOff(); net.run(100)
        assertTrue(all.none { it.vms.bass.live })
    }

    /** One press per step (pad layout plan VP5): what a pad writes on any wall is as hard on all of them, and stays so. */
    @Test fun aStepWrittenOnAnyDeviceIsAsHardOnAll() {
        val (net, d) = room(1, 0, 0)
        net.run(1500)
        assertEquals(VmsLink.Role.HOST, d[0].link.role)
        d[2].vms.step(DrumVoice.PERC, 9, 64); d[1].vms.lineTap(4, 45, 120)
        net.run(300)
        for (x in d) {
            assertEquals(50, x.vms.drums.pattern.level(DrumVoice.PERC, 9), "device ${x.n}")
            assertEquals(BassPattern.ACCENT, x.vms.bass.pattern.kind(4), "device ${x.n}"); assertEquals(45, x.vms.bass.pattern.note(4), "device ${x.n}")
        }
        d[0].vms.stepLevel(DrumVoice.PERC, 9, 90); d[2].vms.lineJoin(4, 5); d[1].vms.lineAccent(4, false)
        net.run(300)
        for (x in d) {
            assertEquals(100, x.vms.drums.pattern.level(DrumVoice.PERC, 9), "device ${x.n}")
            assertEquals(listOf(BassPattern.NOTE, BassPattern.JOIN), (4..5).map { x.vms.bass.pattern.kind(it) }, "device ${x.n}"); assertEquals(45, x.vms.bass.pattern.note(5), "device ${x.n}")
        }
        // a second press takes the step away everywhere, and the host's state keeps saying so
        d[1].vms.step(DrumVoice.PERC, 9, 127)
        net.run(1500)
        for (x in d) assertEquals(0, x.vms.drums.pattern.level(DrumVoice.PERC, 9), "device ${x.n}")
    }

    /** The pad's mode and its banks (pad layout plan VP4): a wall that does not hold the pad knows them too, to draw the knobs' hints and whether the pads play or write. */
    @Test fun everyWallKnowsThePadsModeAndItsBanks() {
        val (net, d) = room(1, 0, 0)
        net.run(1500)
        assertTrue(d.all { it.vms.padMode == -1 && it.vms.padPage == 0 && it.vms.padBank == 0 }, "no pad plays the instrument yet")
        val before = d[0].vms.snapshot()
        d[2].vms.pad(1, 1)                                          // the pad is held by a mirror
        assertEquals(1, d[2].vms.padMode); assertEquals(1, d[2].vms.padPage); assertEquals(0, d[2].vms.padBank, "said without a bank: the pads play")
        net.run(300)
        val late = Dev(net, 9, 0, 1_000L)
        net.run(1500)
        for (x in d + late) { assertEquals(1, x.vms.padMode, "device ${x.n}"); assertEquals(1, x.vms.padPage, "device ${x.n}"); assertEquals(0, x.vms.padBank, "device ${x.n}") }
        // said again unchanged it is nothing done; changed, it is
        var told = 0
        val link = d[2].vms.sink
        d[2].vms.sink = { op, a, b, x -> told++; link?.invoke(op, a, b, x) }
        repeat(20) { d[2].vms.pad(1, 1) }
        assertEquals(0, told)
        d[2].vms.pad(2, 0)
        assertEquals(1, told)
        net.run(300)
        for (x in d + late) { assertEquals(2, x.vms.padMode, "device ${x.n}"); assertEquals(0, x.vms.padPage, "device ${x.n}") }
        // PAD BANK: the pads write; the knobs' bank is another thing and stays
        d[2].vms.pad(2, 0, 1)
        assertEquals(2, told, "the pads' bank alone is something to say"); assertEquals(1, d[2].vms.padBank)
        repeat(5) { d[2].vms.pad(2, 0, 1) }
        assertEquals(2, told)
        net.run(300)
        val later = Dev(net, 10, 0, 2_000L)
        net.run(1500)
        for (x in d + late + later) { assertEquals(1, x.vms.padBank, "device ${x.n}"); assertEquals(0, x.vms.padPage, "device ${x.n}"); assertEquals(2, x.vms.padMode, "device ${x.n}") }
        d[2].vms.pad(2, 1, 1); d[2].vms.pad(2, 1, 0)
        net.run(300)
        for (x in d + late + later) { assertEquals(0, x.vms.padBank, "device ${x.n}"); assertEquals(1, x.vms.padPage, "device ${x.n}") }
        d[2].vms.pad(2, 0)
        net.run(300)
        // it is no part of the song, and no edit
        assertTrue(before.contentEquals(d[0].vms.snapshot())); assertFalse(d[2].vms.history.canUndo)
        // the pad goes: nobody draws its hints any more
        d[2].vms.pad(-1, 0)
        net.run(300)
        assertTrue((d + late).all { it.vms.padMode == -1 })
        // an instrument that takes this one's place knows it too
        d[0].vms.pad(3, 1, 1)
        val next = VmsInstrument(Fake(5000)).also { it.adopt(d[0].vms) }
        assertEquals(3, next.padMode); assertEquals(1, next.padPage); assertEquals(1, next.padBank)
    }

    /** Aftertouch (pad layout plan VP7): a note pressed on one device is pressed as hard on all, a late one too, and let off on all. */
    @Test fun aPressedNoteIsPressedOnEveryDevice() {
        val (net, d) = room(1, 0)
        net.run(1500)
        fun cutoff(x: Dev) = x.port.sent.last { it.second.matches(Regex("i48v0F[0-9.]+Z")) }.second
        d[1].vms.note(40); d[1].vms.pressure(0.5)
        net.run(200)
        val late = Dev(net, 9, 0, 1_000L)
        net.run(1500)
        for (x in d + late) {
            assertTrue(x.vms.bass.live, "device ${x.n}"); assertEquals(0.5, x.vms.bass.settings.pressure, 1e-6, "device ${x.n}")
            assertEquals(840.0, x.vms.cutoffNow(), 1e-3, "device ${x.n}: an octave above the Cutoff"); assertEquals("i48v0F840.0Z", cutoff(x), "device ${x.n}")
            assertEquals(420.0, x.vms.bass.settings[BassParam.CUTOFF], 1e-3, "device ${x.n}: the setting stays")
        }
        d[1].vms.pressure(0.0); d[1].vms.noteOff()
        net.run(300)
        for (x in d + late) { assertFalse(x.vms.bass.live, "device ${x.n}"); assertEquals(0.0, x.vms.bass.settings.pressure, "device ${x.n}"); assertEquals("i48v0F420.0Z", cutoff(x), "device ${x.n}") }
    }

    @Test fun lostPacketsLoseNothingAndNothingIsDoneTwice() {
        val (net, d) = room(1, 0)
        net.run(1500)
        d[1].vms.drums.pattern.load(*Array(9) { "................" }); d[0].vms.drums.pattern.load(*Array(9) { "................" })
        net.drop = { _, _, n -> n % 3 != 0 }                        // two packets of three are lost, both ways
        for (s in 0 until 16 step 2) { d[1].vms.gridTouch(DrumVoice.SNARE.ordinal, s); net.run(40) }
        net.drop = { _, _, _ -> false }
        net.run(600)
        for (x in d) assertEquals((0 until 16).map { if (it % 2 == 0) DrumPattern.HIT else DrumPattern.OFF }, (0 until 16).map { x.vms.drums.pattern[DrumVoice.SNARE, it] }, "device ${x.n}")
    }

    /** What a finger on a phone does when its packets get through late, or not for a while: all of it arrives, in order, once. */
    @Test fun aStrokeArrivesWholeHoweverLateItsPacketsGetThrough() {
        val (net, d) = room(1, 0)
        net.run(1500)
        val phone = Dev(net, 50, -1, 9_000L).also { it.told = d[0].addr }
        net.run(600)
        val all = d + phone
        for (x in all) x.vms.drums.pattern.load(*Array(9) { "................" })
        // nothing of the phone's gets through while a kick is drawn along the whole row, sixteen snares are tapped in
        // one by one and a handle is dragged a long way: far more than one packet carries
        net.drop = { from, _, _ -> from === phone }
        phone.vms.gridTouch(DrumVoice.KICK.ordinal, 0)
        for (s in 1 until 16) { phone.vms.gridDrag(DrumVoice.KICK.ordinal, s); net.run(10) }
        for (s in 0 until 16) { phone.vms.gridTouch(DrumVoice.SNARE.ordinal, s); net.run(10) }
        for (k in 1..60) { phone.vms.set(VmsFocus.bass(BassParam.CUTOFF), k / 100.0); if (k % 4 == 0) net.run(10) }
        assertEquals(DrumPattern.OFF, d[0].vms.drums.pattern[DrumVoice.KICK, 0], "nothing got through yet")
        net.drop = { _, _, _ -> false }
        net.run(900)
        for (x in all) {
            assertEquals(List(16) { DrumPattern.HIT }, (0 until 16).map { x.vms.drums.pattern[DrumVoice.KICK, it] }, "device ${x.n}: the stroke, from its first step")
            assertEquals(List(16) { DrumPattern.HIT }, (0 until 16).map { x.vms.drums.pattern[DrumVoice.SNARE, it] }, "device ${x.n}: every tap once")
            assertEquals(0.6, x.vms.bass.settings.norm(BassParam.CUTOFF), 1e-6, "device ${x.n}")
        }
        // and it stays: the phone is not put back to what the walls had before
        net.run(2500)
        assertEquals(DrumPattern.HIT, phone.vms.drums.pattern[DrumVoice.KICK, 0]); assertEquals(DrumPattern.HIT, phone.vms.drums.pattern[DrumVoice.SNARE, 15])
        // one packet in four arriving, both ways, while taps go on: still every one, once
        net.drop = { _, _, n -> n % 4 != 0 }
        for (s in 0 until 16) { phone.vms.gridTouch(DrumVoice.HAT.ordinal, s); net.run(30) }
        net.drop = { _, _, _ -> false }
        net.run(900)
        for (x in all) assertEquals(List(16) { DrumPattern.HIT }, (0 until 16).map { x.vms.drums.pattern[DrumVoice.HAT, it] }, "device ${x.n}")
    }

    @Test fun aFingerRestingOnAStepIsNotSomethingDoneOverAndOver() {
        val v = VmsInstrument(Fake(5000)).also { it.init() }
        var told = 0
        v.sink = { _, _, _, _ -> told++ }
        v.gridTouch(DrumVoice.KICK.ordinal, 3); repeat(20) { v.gridDrag(DrumVoice.KICK.ordinal, 3) }
        assertEquals(1, told)
        v.gridDrag(DrumVoice.KICK.ordinal, 4); v.gridDrag(DrumVoice.SNARE.ordinal, 4); repeat(5) { v.gridDrag(DrumVoice.SNARE.ordinal, 4) }
        assertEquals(3, told)
        told = 0
        v.lineTouch(2, BassPattern.SCALE[1]); repeat(20) { v.lineDrag(2, BassPattern.SCALE[1]) }
        assertEquals(1, told)
        v.lineDrag(3, BassPattern.SCALE[1]); v.lineDrag(3, BassPattern.SCALE[2])
        assertEquals(3, told)
    }

    /** A phone that left VMS-1 and came straight back, a wall whose instrument was started again: each counts from the start, and is believed. */
    @Test fun aDeviceThatBeginsAnewIsOneOfTheRoomAtOnce() {
        val (net, d) = room(1, 0)
        net.run(1500)
        val phone = Dev(net, 50, -1, 9_000L).also { it.told = d[0].addr }
        net.run(600)
        for (s in 0 until 12) { phone.vms.gridTouch(DrumVoice.PERC.ordinal, s); net.run(20) }
        net.run(200)
        assertEquals(DrumPattern.HIT, d[0].vms.drums.pattern[DrumVoice.PERC, 11])
        // the phone again, a moment later: the same device, counting from one
        phone.on = false
        val again = Dev(net, 50, -1, 400_000L).also { it.told = d[0].addr }
        net.run(600)
        assertEquals(VmsLink.Role.MIRROR, again.link.role)
        assertEquals(DrumPattern.HIT, again.vms.drums.pattern[DrumVoice.PERC, 11], "it has what the room has")
        again.vms.gridTouch(DrumVoice.CLAP.ordinal, 2); again.vms.set(VmsFocus.Tempo, 0.5)
        net.run(300)
        for (x in d + again) { assertEquals(DrumPattern.HIT, x.vms.drums.pattern[DrumVoice.CLAP, 2], "device ${x.n}"); assertEquals(130.0, x.vms.clock.bpm, "device ${x.n}") }
        net.run(2500)
        assertEquals(DrumPattern.HIT, again.vms.drums.pattern[DrumVoice.CLAP, 2], "and it is not put back")
        // the host's instrument is started again (its engine's clock too) before anyone missed it: the others follow the new one
        d[0].on = false
        val host = Dev(net, 1, 1, 100L)
        net.run(1800)
        assertEquals(VmsLink.Role.HOST, host.link.role)
        assertTrue(listOf(d[1], again).all { it.link.role == VmsLink.Role.MIRROR && it.link.hostId == 1 })
        host.vms.set(VmsFocus.Tempo, 1.0); again.vms.gridTouch(DrumVoice.KICK.ordinal, 7)
        val was = host.vms.drums.pattern[DrumVoice.KICK, 7]
        net.run(400)
        for (x in listOf(host, d[1], again)) {
            assertEquals(host.vms.clock.bpm, x.vms.clock.bpm, "device ${x.n}")
            assertEquals(was, x.vms.drums.pattern[DrumVoice.KICK, 7], "device ${x.n}")
        }
        assertTrue(host.vms.clock.bpm > 150)
    }

    @Test fun theSocketSendsFromAThreadOfItsOwnInOrder() {
        val got = java.util.concurrent.LinkedBlockingQueue<Int>()
        val a = VmsSocket(0) { _, _, _ -> }
        val b = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
        try {
            val reader = Thread { val p = java.net.DatagramPacket(ByteArray(16), 16); try { while (true) { b.receive(p); got.add(p.data[0].toInt()) } } catch (e: Exception) { } }.apply { isDaemon = true; start() }
            val t0 = System.nanoTime()
            for (k in 0 until 100) a.send(b.localSocketAddress, byteArrayOf(k.toByte()))
            assertTrue(System.nanoTime() - t0 < 200_000_000L, "sending does not wait for the network")
            val seen = ArrayList<Int>()
            while (seen.size < 100) seen.add(got.poll(2, java.util.concurrent.TimeUnit.SECONDS) ?: break)
            assertEquals((0 until 100).toList(), seen)
            reader.interrupt()
        } finally { a.close(); b.close() }
    }

    /** Steps are sent ahead of their sound: in a quick pattern a new one is always on its way, and every picture must see the ones before it all the same. */
    @Test fun noWallMissesAHitOfAQuickPattern() {
        val (net, d) = room(1, 0)
        d[0].port.latency = 40; d[1].port.latency = 90
        for (s in 0 until DrumPattern.STEPS) d[0].vms.drums.lay(DrumVoice.HAT, s, true)
        d[0].vms.set(VmsFocus.Tempo, 1.0); net.run(1500); d[0].vms.play(true); net.run(1000)
        val seen = d.map { HashSet<Long>() }
        repeat(200) { net.run(10); for ((i, x) in d.withIndex()) { val at = x.vms.hitAt(DrumVoice.HAT); assertTrue(x.vms.hitAgo(DrumVoice.HAT) in 0..200, "device ${x.n}: ${x.vms.hitAgo(DrumVoice.HAT)} ms ago"); seen[i].add(at) } }
        val due = (2000 / d[0].vms.clock.stepMs).toInt()
        assertTrue(seen.all { it.size in due - 1..due + 2 }, "$due hits in two seconds, seen: ${seen.map { it.size }}")
    }

    /** A device of the build before Space sends a state one byte shorter: it is followed all the same. */
    @Test fun aStateWithoutSpaceIsFollowed() {
        val a = VmsInstrument(Fake(1000)).also { it.init() }; val b = VmsInstrument(Fake(1000)).also { it.init() }
        a.set(VmsFocus.Space, 0.5); a.set(VmsFocus.Tempo, 0.5)
        val o = java.io.ByteArrayOutputStream(); a.save(java.io.DataOutputStream(o)); val whole = o.toByteArray()
        assertTrue(b.restore(java.io.DataInputStream(whole.inputStream(0, whole.size - 1)), 0)); assertEquals(0.0, b.space); assertEquals(130.0, b.clock.bpm)
        assertTrue(b.restore(java.io.DataInputStream(whole.inputStream()), 0)); assertEquals(0.5, b.space)
    }

    @Test fun theBeatOfEveryDeviceGoesWithTheSoundOfTheHost() {
        val (net, d) = room(1, 0)
        d[0].port.latency = 70                                      // the host's sound is heard 70 ms after its engine makes it
        net.run(1500)
        d[1].vms.play(true)                                         // Play pressed on the mirror
        net.run(2000)
        assertTrue(d.all { it.vms.clock.playing })
        // where the host's sound is right now (its engine's beat, 70 ms ago) is where the mirror's picture is
        val heard = d[0].vms.clock.position(d[0].port.heardMs())
        val shown = d[1].vms.clock.position(d[1].port.nowMs())
        assertEquals(heard, shown, 0.1, "steps")
        // the mirror's engine plays the pattern's steps for its own times: the kick of step 16
        val step16 = d[0].port.sent.first { it.second == "i40l1.00Z" && it.first > d[0].port.clock - 1900 }.first
        val mirror16 = d[1].port.sent.filter { it.second == "i40l1.00Z" }.map { it.first - (d[1].port.clock - d[0].port.clock) - 70 }
        assertTrue(mirror16.any { Math.abs(it - step16) <= 12 }, "the mirror plays the same kick $step16 at its own engine's time: $mirror16")
        d[0].vms.play(false); net.run(200)
        assertTrue(d.none { it.vms.clock.playing })
    }

    @Test fun aDeviceWithoutTheKeyTakesNoPart() {
        val (net, d) = room(1, 0)
        val stranger = Dev(net, 66, 2, 0L, VmsLink.key("another secret".toByteArray()))
        net.run(3000)
        assertEquals(VmsLink.Role.HOST, d[0].link.role); assertEquals(1, d[0].link.members)
        assertEquals(VmsLink.Role.HOST, stranger.link.role); assertEquals(0, stranger.link.members)
        stranger.vms.set(VmsFocus.Tempo, 1.0); net.run(300)
        assertEquals(120.0, d[0].vms.clock.bpm, 0.0)
    }

    @Test fun eachWallShowsItsOwnPictureAndTheCursorIsOnOne() {
        val v = VmsInstrument(Fake(5000)).also { it.init() }
        fun pictures(n: Int) = (0 until n).map { v.place(it, n); v.shown }
        v.show(VmsView.PATTERN)
        assertEquals(listOf(VmsView.PATTERN), pictures(1))
        assertEquals(listOf(VmsView.PATTERN, VmsView.LINE), pictures(2), "two walls: a machine each, its pattern first")
        assertEquals(listOf(VmsView.PATTERN, VmsView.FILTER, VmsView.LINE), pictures(3))
        assertEquals(listOf(VmsView.VOICE, VmsView.PATTERN, VmsView.FILTER, VmsView.LINE), pictures(4))
        assertEquals(VmsView.values().take(6), pictures(6), "six walls: each one of the machines' pictures")
        // the cursor walks into another picture: the wall that has it shows it, the others stay
        v.focus(VmsFocus.bass(BassParam.ATTACK))
        assertEquals(listOf(VmsView.PATTERN, VmsView.ENVELOPE, VmsView.LINE), pictures(3))
        v.place(0, 3); assertNull(v.cursor, "the drums' wall has no cursor now")
        v.place(1, 3); assertEquals(VmsFocus.bass(BassParam.ATTACK), v.cursor)
        // each wall's taps watch the machine of its own picture
        val port = Fake(5000)
        val w = VmsInstrument(port).also { it.init() }
        w.place(1, 2); assertEquals(BassVoice.BUS, port.watched)
        w.place(0, 2); assertEquals(DrumVoice.FOCUS_BUS, port.watched)
        // the transport is on every wall's rail
        v.focus(VmsFocus.Transport); v.place(0, 3); assertEquals(VmsFocus.Transport, v.cursor); assertFalse(v.shown == VmsView.ENVELOPE)
        // the Mix is no machine's and has no wall of its own: while it is looked at, the wall of the bass's sound shows it
        v.focus(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL))
        assertEquals(listOf(VmsView.MIX), pictures(1))
        assertEquals(listOf(VmsView.PATTERN, VmsView.MIX), pictures(2))
        assertEquals(listOf(VmsView.PATTERN, VmsView.MIX, VmsView.LINE), pictures(3), "three walls: both patterns stay on show")
        assertEquals(listOf(VmsView.VOICE, VmsView.PATTERN, VmsView.MIX, VmsView.LINE), pictures(4))
        assertEquals(listOf(VmsView.VOICE, VmsView.PATTERN, VmsView.MIX, VmsView.ENVELOPE, VmsView.FILTER, VmsView.LINE), pictures(6))
        // a seventh wall is the Mix's own: the Source's wall keeps its picture
        assertEquals(VmsView.values().take(6) + VmsView.MIX, pictures(7))
        v.place(6, 7); assertEquals(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), v.cursor); v.place(2, 7); assertNull(v.cursor)
        v.place(1, 3); assertEquals(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), v.cursor)
        v.place(2, 3); assertNull(v.cursor, "the cursor is on the wall that shows the Mix")
        v.show(VmsView.SONGS); assertEquals(listOf(VmsView.PATTERN, VmsView.SONGS, VmsView.LINE), pictures(3))
        v.show(VmsView.FILTER); assertEquals(listOf(VmsView.PATTERN, VmsView.FILTER, VmsView.LINE), pictures(3), "looked away from, the wall has its own picture again")
        // seven walls: the seventh shows the Mix, and the Songs while the cursor's picture is the Songs
        assertEquals(VmsView.values().take(6) + VmsView.MIX, pictures(7), "whatever the cursor's picture")
        v.show(VmsView.SONGS); assertEquals(VmsView.values().take(6) + VmsView.SONGS, pictures(7))
        v.show(VmsView.MIX); assertEquals(VmsView.values().take(6) + VmsView.MIX, pictures(7))
        v.show(VmsView.PATTERN); assertEquals(VmsView.MIX, pictures(7)[6], "looked away from, it is the Mix again")
        // a wall that shows the Mix leaves its taps on the machine they watched
        w.place(1, 2); assertEquals(BassVoice.BUS, port.watched)
        w.show(VmsView.MIX); assertEquals(VmsView.MIX, w.shown); assertEquals(BassVoice.BUS, port.watched)
        w.place(0, 2); assertEquals(VmsView.PATTERN, w.shown); assertEquals(DrumVoice.FOCUS_BUS, port.watched)
    }

    /** Enough walls (pad layout plan VP4): with eight every picture has a wall of its own, whatever is looked at; further walls show the machines' pictures again. */
    @Test fun withEightWallsAndMoreEveryPictureHasAWall() {
        val port = Fake(5000)
        val v = VmsInstrument(port).also { it.init() }
        fun pictures(n: Int) = (0 until n).map { v.place(it, n); v.shown }
        val all = VmsView.values().filter { it.own != VmsMachine.SAMPLER }      // (the sampler's pads are dealt no wall: SamplerEngineTest)
        assertEquals(all, pictures(8), "the eight pictures in their order")
        assertEquals(all + VmsView.VOICE, pictures(9), "a ninth wall starts the machines' pictures again")
        assertEquals(all + listOf(VmsView.VOICE, VmsView.PATTERN, VmsView.SOURCE, VmsView.ENVELOPE, VmsView.FILTER, VmsView.LINE, VmsView.VOICE), pictures(15), "and so on in turn, the Mix and the Songs once")
        // what the cursor looks at moves no wall's picture
        for (look in all) { v.show(look); assertEquals(all + VmsView.VOICE, pictures(9), "looking at $look") }
        v.focus(VmsFocus.mix(VmsMachine.BASS, MixParam.WHERE))
        assertEquals(all + VmsView.VOICE, pictures(9))
        // the cursor is seen on the wall whose picture it is in (and on a wall that shows that picture again)
        v.place(6, 9); assertEquals(VmsFocus.mix(VmsMachine.BASS, MixParam.WHERE), v.cursor)
        v.place(2, 9); assertNull(v.cursor, "the Source's wall keeps the Source: the Mix has its own")
        v.focus(VmsFocus.drum(DrumParam.TONE))
        v.place(0, 9); assertEquals(VmsFocus.drum(DrumParam.TONE), v.cursor); v.place(8, 9); assertEquals(VmsFocus.drum(DrumParam.TONE), v.cursor); v.place(6, 9); assertNull(v.cursor)
        // each wall's taps watch its own picture's machine; the Mix's and the Songs' walls leave them where they were
        v.place(5, 9); assertEquals(BassVoice.BUS, port.watched)
        v.place(7, 9); assertEquals(VmsView.SONGS, v.shown); assertEquals(BassVoice.BUS, port.watched)
        v.place(8, 9); assertEquals(DrumVoice.FOCUS_BUS, port.watched)
    }

    /** The mix (pad layout plan VP6): a volume, a push and a switched-off machine are the same on every device, and a device that joins late takes them from the host. */
    @Test fun theMixIsTheSameOnEveryDevice() {
        val (net, d) = room(1, 0)
        net.run(1500)
        assertEquals(VmsLink.Role.HOST, d[0].link.role)
        d[1].vms.set(VmsFocus.mix(VmsMachine.BASS, MixParam.LEVEL), 0.27)              // the bass at 60 %, on the mirror
        d[0].vms.set(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), 0.775)            // the drums pushed half, on the host
        d[1].vms.set(VmsFocus.mix(VmsMachine.BASS, MixParam.WHERE), 0.25); d[1].vms.set(VmsFocus.mix(VmsMachine.DRUMS, MixParam.WIDTH), 0.1)
        net.run(300)
        val late = Dev(net, 9, 0, 1_000L)
        net.run(1500)
        assertEquals(VmsLink.Role.MIRROR, late.link.role)
        for (x in d + late) {
            assertEquals(0.6, x.vms.volume(VmsMachine.BASS), 1e-6, "device ${x.n}"); assertEquals(0.5, x.vms.push(VmsMachine.DRUMS), 1e-6, "device ${x.n}")
            assertEquals(0.25, x.vms.where(VmsMachine.BASS), 1e-6, "device ${x.n}"); assertEquals(0.1, x.vms.width(VmsMachine.DRUMS), 1e-6, "device ${x.n}")
            assertEquals(0.3, x.vms.gain(VmsMachine.BASS), 1e-6, "device ${x.n}"); assertEquals(1.0, x.vms.gain(VmsMachine.DRUMS), 1e-6, "device ${x.n}")
            assertEquals("y4V4Zy5V0.360Zy7V4Zy6V1Z", x.port.sent.last { it.second.startsWith("y4V") }.second, "device ${x.n}: its engine's buses follow, with a fader's taper")
        }
        // a machine switched off on a mirror is off on all; the picture of the mix is every device's cursor's picture
        late.vms.muteMachine(VmsMachine.DRUMS); d[1].vms.show(VmsView.MIX)
        net.run(600)
        for (x in d + late) {
            assertTrue(x.vms.machineMuted(VmsMachine.DRUMS), "device ${x.n}"); assertEquals(0.0, x.vms.gain(VmsMachine.DRUMS), "device ${x.n}")
            assertEquals(VmsView.MIX, x.vms.view, "device ${x.n}")
            assertEquals("y4V0Zy5V0.360Zy7V0Zy6V1Z", x.port.sent.last { it.second.startsWith("y4V") }.second, "device ${x.n}")
        }
    }

    @Test fun theWholeStateCrossesInOneDatagram() {
        val a = VmsInstrument(Fake(5000)).also { it.init() }
        for (p in listOf(BassParam.CUTOFF, BassParam.RESONANCE, BassParam.DECAY, BassParam.DRIVE)) { a.bass.pattern.begin(p, 0.3); a.bass.pattern.write(p, 0.0, 16.0, 0.7) }
        a.bass.pattern.setMotionOn(BassParam.DRIVE, false)
        a.record(true); a.focus(VmsFocus.Lane); a.drums.toggleAccents(); a.voice(DrumVoice.CLAP)
        val bytes = java.io.ByteArrayOutputStream().also { a.save(java.io.DataOutputStream(it)) }.toByteArray()
        assertTrue(bytes.size < 1150, "${bytes.size} bytes")
        val port = Fake(900_000)
        val b = VmsInstrument(port).also { it.init() }
        port.sent.clear()
        assertTrue(b.restore(java.io.DataInputStream(bytes.inputStream()), 0))
        assertTrue(b.bass.pattern.motionOn(BassParam.CUTOFF)); assertFalse(b.bass.pattern.motionOn(BassParam.DRIVE)); assertTrue(b.bass.pattern.hasMotion(BassParam.DRIVE))
        assertEquals(0.7, b.bass.pattern.motionAt(BassParam.DECAY, 3.3), 1e-4)
        assertTrue(b.clock.recording); assertEquals(VmsFocus.Lane, b.focus); assertFalse(b.drums.accents); assertEquals(DrumVoice.CLAP, b.drums.voice)
        assertEquals(0, port.sent.count { it.second.contains("l0.60") || it.second.contains("l1.00") }, "taking a state over strikes nothing")
    }
}
