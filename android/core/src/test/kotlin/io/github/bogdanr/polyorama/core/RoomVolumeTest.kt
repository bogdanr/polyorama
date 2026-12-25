package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.RoomVolume
import io.github.bogdanr.polyorama.core.remote.UiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Volume plan v2: one room volume, one step per IR press however many projectors hear it. */
class RoomVolumeTest {
    private val layout = Layout.of(apps = listOf("youtube", "system"))

    /** Three walls that know each other; every datagram goes through the real codec. */
    private class Room(layout: Layout) {
        val nodes = List(3) { RemoteNode(wall = it, layout = layout) }

        fun deliver(from: Int, out: RemoteNode.Out, now: Long) {
            for (m in out.send) {
                val wire = MsgCodec.decode(MsgCodec.encode(m))!!
                for (n in nodes) if (n.wall != from) deliver(n.wall, n.receive(wire, now), now)
            }
        }

        fun hello(now: Long) = nodes.forEach { deliver(it.wall, it.tick(now), now) }

        /** One IR press: every projector hears it within a few ms. */
        fun press(key: Key, now: Long, repeat: Int = 0) =
            nodes.forEach { deliver(it.wall, it.local(key, repeat, false, now + it.wall * 7L, now + it.wall * 7L), now + it.wall * 7L) }
    }

    @Test
    fun onePressHeardByThreeWallsIsOneStepEverywhere() {
        val r = Room(layout)
        r.hello(1_000)
        r.deliver(0, r.nodes[0].setVolume(RoomVolume(40, tMs = 0), 1_100), 1_100)
        r.press(Key.VOL_UP, 2_000)
        r.nodes.forEach { assertEquals(45, it.state.vol.level, "wall ${it.wall}") }
        r.press(Key.VOL_UP, 2_400)
        r.press(Key.VOL_DOWN, 2_800)
        r.press(Key.VOL_DOWN, 3_200)
        r.nodes.forEach { assertEquals(40, it.state.vol.level) }
        assertEquals(3_200L, r.nodes[2].state.vol.tMs)
    }

    @Test
    fun heldKeyStepsEveryRepeatAndMuteOnlyOnTheFirstFrame() {
        val r = Room(layout)
        r.hello(1_000)
        r.deliver(1, r.nodes[1].setVolume(RoomVolume(50), 1_100), 1_100)
        for (i in 0..3) r.press(Key.VOL_UP, 2_000L + i * 100, repeat = i)
        r.nodes.forEach { assertEquals(70, it.state.vol.level) }
        for (i in 0..2) r.press(Key.MUTE, 3_000L + i * 100, repeat = i)
        r.nodes.forEach { assertTrue(it.state.vol.muted) }
        r.press(Key.VOL_DOWN, 4_000)
        r.nodes.forEach { assertFalse(it.state.vol.muted); assertEquals(65, it.state.vol.level) }
    }

    /** Holds Up for [n] frames from [t0]. */
    private fun hold(r: Room, t0: Long, n: Int) { for (i in 0 until n) r.press(Key.VOL_UP, t0 + i * 100, repeat = i) }

    @Test
    fun withACardOnAnyWallAHeldUpStopsAt80UntilPressedAgain() {
        val r = Room(layout)
        r.nodes[2].card = true                     // not the wall that applies the keys
        r.hello(1_000)
        assertFalse(r.nodes[2].isActive(1_000))
        r.deliver(0, r.nodes[0].setVolume(RoomVolume(62), 1_100), 1_100)
        hold(r, 1_500, 12)
        r.nodes.forEach { assertEquals(80, it.state.vol.level) }
        r.hello(3_000)
        hold(r, 3_500, 1)
        assertEquals(85, r.nodes[0].state.vol.level)
        r.hello(4_000)
        hold(r, 4_500, 8)
        assertEquals(100, r.nodes[0].state.vol.level)
    }

    @Test
    fun withoutACardAHeldUpGoesOn() {
        val r = Room(layout)
        r.hello(1_000)
        r.deliver(0, r.nodes[0].setVolume(RoomVolume(60), 1_100), 1_100)
        hold(r, 1_500, 10)
        assertEquals(100, r.nodes[0].state.vol.level)
    }

    @Test
    fun theCardRidesOnTheHelloWithAndWithoutLinkFacts() {
        val s = UiState(rev = 3, writer = 1, vol = RoomVolume(55))
        val net = io.github.bogdanr.polyorama.core.remote.HelloNet(5, 6, 7)
        for (n in listOf(null, net)) for (c in listOf(true, false)) {
            val m = Msg.Hello(1, true, s, n, c)
            assertEquals(m, MsgCodec.decode(MsgCodec.encode(m)))
        }
    }

    @Test
    fun volumeWorksOverAnAppAndLeavesTheOverlayAlone() {
        val n = RemoteNode(wall = 0, layout = layout)
        n.setVolume(RoomVolume(30), 100)
        n.setOverlay(Overlay.EXTERNAL, 200)
        n.local(Key.VOL_UP, 0, false, 1_000)
        assertEquals(35, n.state.vol.level)
        assertEquals(Overlay.EXTERNAL, n.state.overlay)
    }

    @Test
    fun anUnknownLevelIsNotSteppedAndClampsAtTheEnds() {
        assertNull(RoomVolume().press(Key.VOL_UP, 0, 1))
        assertEquals(100, RoomVolume(98).press(Key.VOL_UP, 0, 1)!!.level)
        assertEquals(0, RoomVolume(3).press(Key.VOL_DOWN, 0, 1)!!.level)
        assertEquals(0, RoomVolume.heard(RoomVolume(60, muted = true), 0))
        assertEquals(50, RoomVolume.heard(RoomVolume(60), -10))
        assertEquals(100, RoomVolume.heard(RoomVolume(95), 20))
    }

    @Test
    fun wireCarriesItAndAnOlderStateWithoutItStaysUnknown() {
        val s = UiState(rev = 3, writer = 1, vol = RoomVolume(55, muted = true, tMs = 1234))
        val back = MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, s))) as Msg.StateMsg
        assertEquals(s.vol, back.state.vol)
        val hello = MsgCodec.decode(MsgCodec.encode(Msg.Hello(1, true, s))) as Msg.Hello
        assertEquals(s.vol, hello.state.vol)
        val old = MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, s.copy(vol = RoomVolume())))) as Msg.StateMsg
        assertFalse(old.state.vol.known)
        assertNull(RoomVolume.parse("v:x:1:2"))
    }

    @Test
    fun sameValueFromTheWebSendsNothing() {
        val n = RemoteNode(wall = 0, layout = layout)
        n.setVolume(RoomVolume(40), 100)
        assertTrue(n.setVolume(RoomVolume(40, tMs = 500), 500).send.isEmpty())
    }
}

/** Volume plan v2 with a peer still on the build before it. */
class RoomVolumeMixedTest {
    private val layout = Layout.of(apps = listOf("youtube", "system"))

    @Test
    fun aVolumePressNeverPutsAnUnreadableKeyOnTheWire() {
        val n = RemoteNode(wall = 0, layout = layout)
        n.setVolume(RoomVolume(30), 100)
        n.local(Key.VOL_UP, 0, false, 1_000)
        val line = MsgCodec.encode(Msg.StateMsg(0, n.state))
        assertFalse("VOL_UP" in line)
        // What an older build reads: the state fields only, every key one it knows.
        val f = line.split(' ')
        assertTrue(f[3 + 6] == "-" || Key.values().take(10).any { it.name == f[3 + 6] })
    }

    @Test
    fun anOlderPeersStateKeepsTheRoomsVolume() {
        val n = RemoteNode(wall = 0, layout = layout)
        n.setVolume(RoomVolume(45), 100)
        val old = UiState(rev = n.state.rev + 5, writer = 1)
        n.receive(Msg.StateMsg(1, old), 200)
        assertEquals(old.rev, n.state.rev)
        assertEquals(45, n.state.vol.level)
        n.local(Key.VOL_DOWN, 0, false, 1_000)
        assertEquals(40, n.state.vol.level)
    }
}
