package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.net.Cause
import io.github.bogdanr.polyorama.core.net.Link
import io.github.bogdanr.polyorama.core.net.NetHealth
import io.github.bogdanr.polyorama.core.net.PeerState
import io.github.bogdanr.polyorama.core.net.SelfState
import io.github.bogdanr.polyorama.core.remote.HelloNet
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.UiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetHealthTest {
    /** Wall 0 (this unit) with walls 1 and 2; every peer says hello each second until [silent] says otherwise. */
    private class Rig(walls: Int = 3) {
        var now = 100_000L
        val h = NetHealth(0, startMs = now)
        val up = LongArray(walls) { 5_000L }
        val age = LongArray(walls) { 4_000L }
        val silent = HashSet<Int>()
        val closed = mutableListOf<io.github.bogdanr.polyorama.core.net.Incident>()
        val opened = mutableListOf<io.github.bogdanr.polyorama.core.net.Incident>()

        init {
            h.setMembers((0 until walls).map { NetHealth.Member(it, "W${it + 1}") }, now)
            h.setLink(Link(connected = true, hasIp = true, rssi = -60, freqMhz = 5180))
        }

        fun run(seconds: Int) = repeat(seconds) {
            now += 1000
            for (w in up.indices) {
                up[w]++; age[w]++
                if (w != 0 && w !in silent) h.onHello(w, true, HelloNet(now, up[w], age[w]), now)
            }
            h.onGateway(4)
            for (c in h.tick(now, now)) when (c) {
                is NetHealth.Change.Opened -> opened += c.incident
                is NetHealth.Change.Closed -> closed += c.incident
            }
        }

        fun peer(w: Int) = h.snapshot(now).peers.first { it.wall == w }
    }

    @Test
    fun helloNetRoundTripsAndOldPeersStillDecode() {
        val net = HelloNet(123, 45, 6, "no_router", listOf(HelloNet.Echo(2, 99, 7), HelloNet.Echo(0, 5, 0)))
        val m = Msg.Hello(1, true, UiState(rev = 3), net)
        assertEquals(m, MsgCodec.decode(MsgCodec.encode(m)))
        // An older peer: no extension; ours decodes without it, theirs ignores the extra token.
        val old = MsgCodec.encode(Msg.Hello(1, true, UiState(rev = 3)))
        assertNull((MsgCodec.decode(old) as Msg.Hello).net)
        assertEquals(UiState(rev = 3), (MsgCodec.decode(MsgCodec.encode(m)) as Msg.Hello).state)
        // A garbled extension never loses the Hello.
        assertNull((MsgCodec.decode("$old n:x:y") as Msg.Hello).net)
    }

    @Test
    fun shortBlipIsCountedNotShown() {
        val r = Rig()
        r.run(20)
        r.silent += 1
        r.run(3)
        assertEquals(PeerState.OK, r.peer(1).state)
        r.silent.clear()
        r.run(2)
        assertTrue(r.opened.isEmpty())
        assertEquals(1, r.h.counters.blips)
        assertNull(r.h.snapshot(r.now).problem)
    }

    @Test
    fun silentThenLostThenBackAfterNetworkGap() {
        val r = Rig()
        r.run(20)
        r.silent += 2
        r.run(7)
        assertEquals(PeerState.SILENT, r.peer(2).state)
        val p = r.h.snapshot(r.now).problem
        assertNotNull(p)
        assertEquals(NetHealth.Kind.PEER_SILENT, p.kind)
        assertEquals(2, p.wall)
        r.run(10)
        assertEquals(PeerState.LOST, r.peer(2).state)
        assertEquals(1, r.opened.size)
        r.silent.clear()
        r.run(1)
        assertEquals(1, r.closed.size)
        assertEquals(Cause.NETWORK, r.closed[0].cause)
        assertEquals("lost", r.closed[0].kind)
        val back = r.h.snapshot(r.now).problem
        assertEquals(NetHealth.Kind.PEER_BACK, back?.kind)
        assertEquals(1, r.h.counters.peerDrops)
        r.run(31)
        assertNull(r.h.snapshot(r.now).problem)
        assertEquals(1, r.h.incidents().size)
    }

    @Test
    fun comebackWithSmallerUptimeIsAReboot() {
        val r = Rig()
        r.run(20)
        r.silent += 1
        r.run(20)
        r.up[1] = 30; r.age[1] = 1
        r.silent.clear()
        r.run(1)
        assertEquals(Cause.REBOOT, r.closed.single().cause)
    }

    @Test
    fun comebackWithYoungerAgentIsAnAppRestart() {
        val r = Rig()
        r.run(20)
        r.silent += 1
        r.run(8)
        r.age[1] = 2
        r.silent.clear()
        r.run(1)
        assertEquals(Cause.APP_RESTART, r.closed.single().cause)
    }

    @Test
    fun asleepPeerIsNeverAProblem() {
        val r = Rig()
        r.run(5)
        r.now += 1000
        r.h.onHello(1, false, HelloNet(r.now, 1, 1), r.now)
        r.silent += 1
        r.run(60)
        assertEquals(PeerState.ASLEEP, r.peer(1).state)
        assertTrue(r.opened.isEmpty())
    }

    @Test
    fun ownWifiLossBeatsThePeersSilence() {
        val r = Rig()
        r.run(20)
        r.h.setLink(Link(connected = false, hasIp = false))
        r.silent += setOf(1, 2)
        r.run(20)
        val s = r.h.snapshot(r.now)
        assertEquals(SelfState.NO_WIFI, s.self)
        assertEquals(NetHealth.Kind.NO_WIFI, s.problem?.kind)
        assertEquals(1, s.problems.size) // the other walls' silence is ours, not theirs
        assertEquals(1, r.opened.size)
        assertTrue(r.opened.single().self)
        assertEquals(1, r.h.counters.linkDrops)
        r.h.setLink(Link(connected = true, hasIp = true))
        r.silent.clear()
        r.run(10)
        assertEquals(SelfState.OK, r.h.snapshot(r.now).self)
        assertEquals(1, r.opened.size) // no peer incidents after the comeback
    }

    @Test
    fun allPeersSilentWithRouterUpIsIsolation() {
        val r = Rig()
        r.run(20)
        r.silent += setOf(1, 2)
        r.run(25)
        assertEquals(SelfState.ISOLATED, r.h.snapshot(r.now).self)
    }

    @Test
    fun routerDownAfterThreeMissedProbes() {
        var now = 0L
        val h = NetHealth(0, startMs = 0)
        repeat(3) { h.onGateway(null) }
        now += 1000; h.tick(now, now)
        now += 6000; h.tick(now, now)
        assertEquals(SelfState.NO_ROUTER, h.snapshot(now).self)
        assertEquals(100, h.snapshot(now).gwLossPct)
    }

    @Test
    fun roundTripFromEchoes() {
        val r = Rig()
        r.run(3)
        val hn = r.h.helloNet(r.now, 10, 10)
        assertTrue(hn.echoes.any { it.wall == 1 })
        // Wall 1 echoes our t back 80 ms later, after holding it 30 ms.
        val sentAt = r.now
        val echo = r.h.helloNet(sentAt, 10, 10)
        r.now += 80
        r.h.onHello(1, true, HelloNet(r.now, 1, 1, echoes = listOf(HelloNet.Echo(0, echo.t, 30))), r.now)
        assertEquals(50, r.peer(1).rttMs)
    }

    @Test
    fun failingCommandsWithLiveHelloIsFrozen() {
        val r = Rig()
        r.run(5)
        r.h.onCommand(1, false, "POST /api/x", r.now)
        r.h.onCommand(1, false, "POST /api/x", r.now)
        r.run(1)
        assertEquals(PeerState.FROZEN, r.peer(1).state)
        assertEquals(NetHealth.Kind.PEER_FROZEN, r.h.snapshot(r.now).problem?.kind)
        r.h.onCommand(1, true, "GET /api/status", r.now)
        r.run(1)
        assertEquals(PeerState.OK, r.peer(1).state)
    }

    @Test
    fun simulationOnAUnitAloneShowsAndClears() {
        var now = 0L
        val h = NetHealth(0, startMs = 0)
        h.setMembers(listOf(NetHealth.Member(0, "me")), now)
        assertNull(h.simulate("reboot", null, 20, now))
        val kinds = mutableListOf<String>()
        repeat(60) {
            now += 1000
            h.setMembers(listOf(NetHealth.Member(0, "me")), now)
            for (c in h.tick(now, now)) if (c is NetHealth.Change.Closed) kinds += c.incident.cause!!.id
            if (it == 18) assertEquals(NetHealth.Kind.PEER_LOST, h.snapshot(now).problem?.kind)
        }
        assertEquals(listOf("reboot"), kinds)
        assertNull(h.snapshot(now).problem)
        assertTrue(h.snapshot(now).peers.isEmpty())
        assertTrue(h.incidents().isEmpty()) // simulated: never recorded
        assertEquals(0, h.counters.peerDrops)
    }
}
