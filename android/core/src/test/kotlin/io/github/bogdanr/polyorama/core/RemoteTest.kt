package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.remote.InputPool
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.Press
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.remote.Walls
import io.github.bogdanr.polyorama.core.sim.RemoteSim
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InputPoolTest {
    private fun p(origin: Int, seq: Long, t: Long, key: Key = Key.RIGHT, repeat: Int = 0) = Press(origin, seq, key, repeat, t)

    @Test
    fun samePressHeardByThreeUnitsCountsOnce() {
        val pool = InputPool(windowMs = 120)
        assertTrue(pool.offer(p(0, 1, 1000)))
        assertFalse(pool.offer(p(1, 1, 1030)))
        assertFalse(pool.offer(p(2, 7, 990)))
        assertEquals(2, pool.duplicates)
    }

    @Test
    fun fastDoublePressFromOneUnitStaysTwo() {
        val pool = InputPool(windowMs = 120)
        assertTrue(pool.offer(p(0, 1, 1000)))
        assertTrue(pool.offer(p(0, 2, 1080)))
        // Unit 1 heard both too: each of its copies matches one press.
        assertFalse(pool.offer(p(1, 1, 1010)))
        assertFalse(pool.offer(p(1, 2, 1090)))
        assertEquals(2, pool.since(0).size)
    }

    @Test
    fun transportCopiesAreDroppedAndOtherKeysOrRepeatsKept() {
        val pool = InputPool(windowMs = 120)
        assertTrue(pool.offer(p(0, 1, 1000)))
        assertFalse(pool.offer(p(0, 1, 1000)))
        assertEquals(1, pool.copies)
        assertTrue(pool.offer(p(1, 1, 1010, key = Key.LEFT)))
        assertTrue(pool.offer(p(1, 2, 1010, repeat = 1)))
        assertTrue(pool.offer(p(1, 3, 1200))) // outside the window: a new press
    }
}

class NavTest {
    private val layout = Layout(listOf(3, 2, 3), homePage = 1)
    private var t = 0L
    private fun press(s: UiState, key: Key, repeat: Int = 0, writer: Int = 0, live: List<Int> = listOf(0)) =
        Nav.reduce(s, Press(0, 0, key, repeat, ++t), layout, writer, live)
    private val home = UiState(page = 1, focus = listOf(0, 0, 0))

    @Test
    fun thePickerMovesTheMenuToTheChosenWallAndPagesNeverDo() {
        val all = listOf(0, 1, 2)
        var s = home.copy(target = 1)
        // Paging to the right never changes the wall any more.
        s = press(s, Key.RIGHT, writer = 1, live = all).state
        s = press(s, Key.RIGHT, writer = 1, live = all).state
        assertEquals(2 to 1, s.page to s.target)
        // Up opens the picker on the current wall; Left twice stops at the left wall.
        s = press(s, Key.UP, writer = 1, live = all).state
        assertTrue(s.picker); assertEquals(1, s.pick)
        s = press(s, Key.LEFT, writer = 1, live = all).state
        assertFalse(press(s, Key.LEFT, writer = 1, live = all).changed)
        assertFalse(press(s, Key.RIGHT, repeat = 1, writer = 1, live = all).changed) // held
        val ok = press(s, Key.OK, writer = 1, live = all)
        assertNull(ok.effect) // OK in the picker never activates a tile
        assertEquals(Triple(0, false, 2), Triple(ok.state.target, ok.state.picker, ok.state.page))
        // Back closes the picker where it was; alone, Up does nothing.
        assertEquals(1, press(press(s, Key.BACK, writer = 1, live = all).state, Key.OK, writer = 1, live = all).state.target)
        assertFalse(press(home, Key.UP).changed)
        // NEXT_WALL cycles the live walls.
        assertEquals(0, press(home.copy(target = 2), Key.NEXT_WALL, writer = 2, live = all).state.target)
        assertEquals(2, press(home.copy(target = 0), Key.NEXT_WALL, writer = 0, live = listOf(0, 2)).state.target)
    }

    @Test
    fun statusShowsOnEveryWallAndBackClosesIt() {
        val st = Nav.overlay(home, 0, Overlay.STATUS)
        assertFalse(press(st, Key.RIGHT).changed)
        assertFalse(press(st, Key.UP).changed) // no wall picker over the status
        val back = press(st, Key.BACK)
        assertEquals(Overlay.MENU to 1, back.state.overlay to back.state.page)
        assertNull(press(st, Key.OK).effect) // OK closes, never activates the tile behind
        assertEquals(Overlay.MENU, press(st, Key.HOME).state.overlay)
    }

    @Test
    fun activeWallIsTheTargetOrTheNearestLiveStandIn() {
        assertEquals(1, Walls.active(-1, layout, listOf(0, 1, 2))) // default: the centre
        assertEquals(0, Walls.active(0, layout, listOf(0, 1, 2)))
        assertEquals(1, Walls.active(2, layout, listOf(0, 1)))
        assertEquals(0, Walls.active(1, layout, listOf(0, 2)))     // tie: the lower wall
        assertEquals(-1, Walls.active(1, layout, emptyList()))
    }

    @Test
    fun edgesMoveToTheNeighbourPageButHeldKeysDoNot() {
        var s = press(home, Key.RIGHT).state
        assertEquals(1 to 1, s.page to s.focusOn(1))
        s = press(s, Key.RIGHT).state
        assertEquals(2 to 0, s.page to s.focusOn(2))
        s = press(s, Key.LEFT).state
        assertEquals(1 to 1, s.page to s.focusOn(1)) // enters from the right edge
        s = press(s, Key.LEFT).state
        assertFalse(press(s, Key.LEFT, repeat = 2).changed) // held: stops at the edge
        s = press(s, Key.LEFT).state
        assertEquals(0 to 2, s.page to s.focusOn(0))
        assertFalse(press(s, Key.RIGHT, repeat = 1).let { it.state.page != 0 })
    }

    @Test
    fun backAndHomeReturnToTheHomePageAndOkActivates() {
        var s = press(home, Key.LEFT).state // home focus 0 -> left page, last card
        assertEquals(0, s.page)
        val ok = press(s, Key.OK)
        assertEquals(Effect.Activate(0, 2, false), ok.effect)
        assertNull(press(s, Key.OK, repeat = 1).effect)
        s = press(s, Key.BACK).state
        assertEquals(1, s.page)
        assertFalse(press(s, Key.BACK).changed) // Back never leaves the launcher
    }

    @Test
    fun ambientWakesOnFirstPressAndExternalOnlyListensToHome() {
        val amb = Nav.idle(home, 0)
        val woke = press(amb, Key.RIGHT)
        assertEquals(Overlay.MENU, woke.state.overlay)
        assertEquals(0, woke.state.focusOn(1)) // the waking press did not move the focus
        val ext = Nav.overlay(home, 0, Overlay.EXTERNAL)
        assertFalse(press(ext, Key.OK).changed)
        assertEquals(Overlay.MENU, press(ext, Key.HOME).state.overlay)
    }

    @Test
    fun pagesSpreadOverTheLiveWalls() {
        assertEquals(listOf(0, 1, 2), (0..2).map { Walls.wallFor(it, 3, listOf(0, 1, 2)) })
        assertEquals(listOf(0, 0, 2), (0..2).map { Walls.wallFor(it, 3, listOf(2, 0)) })
        assertEquals(listOf(1, 1, 1), (0..2).map { Walls.wallFor(it, 3, listOf(1)) })
        assertEquals(listOf(0, 1, 2), Walls.pagesOf(1, 3, listOf(1)))
    }

    /** Panorama: the inactive walls show the neighbours of the active page and slide with it. */
    @Test
    fun panoramaPagesFollowTheActivePage() {
        val live = listOf(0, 1, 2)
        // Home: centre active on the centre page -> left 0, right 2 (the old fixed spread).
        assertEquals(listOf(0, 1, 2), live.map { Walls.panoramaPage(it, active = 1, page = 1, pages = 3, live = live) })
        // The menu moves right: every wall slides along; the right wall runs past the end.
        assertEquals(listOf(1, 2, null), live.map { Walls.panoramaPage(it, active = 1, page = 2, pages = 3, live = live) })
        assertEquals(listOf(null, 0, 1), live.map { Walls.panoramaPage(it, active = 1, page = 0, pages = 3, live = live) })
        // The left wall active on page 0: the others show 1 and 2.
        assertEquals(listOf(0, 1, 2), live.map { Walls.panoramaPage(it, active = 0, page = 0, pages = 3, live = live) })
        // Gaps in the wall numbers count by live order; a wall that isn't live shows nothing.
        assertEquals(1, Walls.panoramaPage(2, active = 0, page = 0, pages = 3, live = listOf(0, 2)))
        assertNull(Walls.panoramaPage(1, active = 0, page = 0, pages = 3, live = listOf(0, 2)))
    }

    @Test
    fun codecRoundTrips() {
        val s = UiState(rev = 9, writer = 2, page = 0, focus = listOf(2, 1, 0), overlay = Overlay.AMBIENT, appliedMs = 1_760_000_000_123,
            target = 2, picker = true, pick = 0)
        val msgs = listOf(
            Msg.Hello(1, true, s),
            Msg.StateMsg(2, UiState()),
            Msg.KeyMsg(0, Press(0, 42, Key.NEXT_WALL, 3, 1_760_000_000_456, long = true)),
        )
        for (m in msgs) assertEquals(m, MsgCodec.decode(MsgCodec.encode(m)))
        assertNull(MsgCodec.decode("HY3 K 1 nope"))
        assertNull(MsgCodec.decode("GET / HTTP/1.1"))
    }
}

class RemoteNodeTest {
    private val layout = Layout(listOf(3, 2, 3), homePage = 1)

    /** Lossless instant bus between nodes. */
    private class Bus(val nodes: List<RemoteNode>) {
        var effects = 0
        fun run(from: Int, out: RemoteNode.Out, t: Long) {
            effects += out.effects.size
            for (m in out.send) for (n in nodes) if (n.wall != from) run(n.wall, n.receive(m, t), t)
        }
        fun tick(t: Long) = nodes.forEach { run(it.wall, it.tick(t), t) }
        fun hear(t: Long, key: Key, vararg walls: Int) {
            tick(t) // the agents' 1 s hellos keep everyone live
            walls.forEach { run(it, nodes[it].local(key, 0, false, t + it), t + it) }
        }
    }

    @Test
    fun aPressHeardOnlyByAnIdleWallIsAppliedOnceByTheActiveWall() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        assertEquals(1, nodes[0].activeWall(0)) // nothing chosen yet: the centre wall
        bus.hear(1000, Key.RIGHT, 0)           // only the left unit saw it
        bus.hear(2000, Key.RIGHT, 0, 1, 2)     // everyone saw it: still one press
        nodes.forEach { assertEquals(2, it.state.page) }
        assertEquals(1, nodes[0].activeWall(2000)) // the page moved, the wall did not
        bus.hear(3000, Key.UP, 2); bus.hear(3500, Key.RIGHT, 0); bus.hear(4000, Key.OK, 2)
        nodes.forEach { assertEquals(2, it.activeWall(4000)) }
        bus.hear(5000, Key.OK, 1)              // the right wall applies it, heard by the centre
        assertEquals(1, bus.effects)
        assertEquals(1, nodes[2].applied)
    }

    @Test
    fun aSleepingActiveWallHandsTheMenuOverAndKeepsItWhenItWakes() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        bus.hear(1000, Key.NEXT_WALL, 1) // centre -> right wall
        assertEquals(2, nodes[0].activeWall(1000))
        nodes[2].awake = false
        bus.tick(2000)
        assertEquals(1, nodes[0].activeWall(2000)) // nearest live wall stands in
        bus.hear(2500, Key.RIGHT, 0)
        assertEquals(1, nodes[1].state.focusOn(1))
        nodes[2].awake = true
        bus.tick(3000)
        nodes.forEach { assertEquals(1, it.activeWall(3000)) } // the stand-in stays the target
    }

    /** p2, 2026-10-12: closing Settings rebuilt the node, which forgot its peers and grabbed every page. */
    @Test
    fun aRebuiltNodeKeepsItsPeersAndDoesNotTakeOver() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        bus.hear(1000, Key.NEXT_WALL, 0, 1, 2) // centre -> right wall
        assertEquals(2, nodes[1].activeWall(1000))
        val fresh = RemoteNode(1, layout).apply { adopt(nodes[1]) }
        assertEquals(2, fresh.activeWall(1200))
        assertEquals(listOf(0, 1, 2), fresh.live(1200))
        assertEquals(nodes[1].state, fresh.state)
    }

    @Test
    fun panoramaPageMovesWithTheRemote() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        assertEquals(listOf(0, 1, 2), nodes.map { it.panoramaPage(0) })
        bus.hear(1000, Key.RIGHT, 1) // to the next page on the centre wall
        bus.hear(1500, Key.RIGHT, 1)
        bus.hear(2000, Key.RIGHT, 1)
        bus.hear(2500, Key.RIGHT, 1)
        nodes.forEach { assertEquals(2, it.state.page) }
        assertEquals(listOf(1, 2, null), nodes.map { it.panoramaPage(2500) })
    }

    @Test
    fun soloAppliesEverythingItself() {
        val n = RemoteNode(0, layout).apply { cluster = false }
        val out = n.local(Key.RIGHT, 0, false, 100)
        assertTrue(out.send.isEmpty())
        assertEquals(1, n.state.focusOn(1))
        assertEquals(listOf(0, 1, 2), n.myPages(100))
    }
}

class RemoteSimTest {
    @Test
    fun threeWallsConvergeWithPartialReceptionAndLoss() {
        for (seed in 1L..5L) {
            val r = RemoteSim.run(RemoteSim.Config(seed = seed))
            print(r.summary())
            assertTrue(r.ok, "seed $seed")
        }
    }

    @Test
    fun aWallSleepingMidRunDoesNotBreakTheRemote() {
        for (wall in 0..2) {
            val r = RemoteSim.run(RemoteSim.Config(seed = 11L + wall, sleepWall = wall))
            print(r.summary())
            assertTrue(r.agree && r.matchesReference, "state, sleeping wall $wall")
        }
    }

    @Test
    fun weakReceptionAndHeavyLossStillConverge() {
        // Each unit hears only 35 % of the presses, 10 % of datagrams lost, 60 ms IR spread.
        // A press heard by one unit whose two copies are both lost (~1 %) is gone; that is the
        // price of no retransmission. What must never happen: walls disagreeing, or a tile
        // activated twice.
        val runs = (1L..20L).map {
            RemoteSim.run(RemoteSim.Config(seed = it, hearProb = 0.35, lossProb = 0.10, irSpreadMs = 60.0))
        }
        println("weak reception: ${runs.count { it.ok }}/${runs.size} runs exact, activations " +
            "${runs.sumOf { it.activations }}/${runs.sumOf { it.referenceActivations }}")
        assertTrue(runs.all { it.agree }, "walls must always agree")
        assertTrue(runs.all { it.activations <= it.referenceActivations }, "a press applied twice")
        assertTrue(runs.sumOf { it.activations } >= 0.97 * runs.sumOf { it.referenceActivations })
    }
}

/** Plan light-fixtures v5, phase P: a bad datagram must never put an out-of-range index in the state. */
class UntrustedStateTest {
    private val layout = Layout(listOf(3, 2, 3), homePage = 1)

    private fun received(page: Int, focus: List<Int> = listOf(0, 0, 0), extra: (UiState) -> UiState = { it }): UiState {
        val node = RemoteNode(wall = 0, layout = layout)
        val bad = extra(UiState(rev = 5, writer = 1, page = page, focus = focus))
        // Through the real codec, as a peer's datagram would arrive.
        val msg = MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, bad)))!!
        node.receive(msg, 1_000)
        return node.state
    }

    @Test
    fun pageOutOfRangeIsClamped() {
        for (p in listOf(-1, 3, 99, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val s = received(p)
            assertTrue(s.page in 0 until layout.pages, "page $p -> ${s.page}")
            assertEquals(5, s.rev) // still adopted: the state orders the same
        }
    }

    @Test
    fun focusIsResizedAndClamped() {
        val s = received(1, focus = listOf(-4, 99))
        assertEquals(layout.pages, s.focus.size)
        s.focus.forEachIndexed { i, f -> assertTrue(f in 0 until layout.cards[i]) }
    }

    @Test
    fun stateFromABuildWithMorePagesIsUsable() {
        val s = received(5, focus = listOf(0, 1, 2, 3, 4, 5))
        assertEquals(2, s.page)
        assertEquals(listOf(0, 1, 2), s.focus)
        // And the reducer keeps working on it.
        val r = Nav.reduce(s, Press(0, 1, Key.LEFT, 0, 2_000), layout, writer = 0)
        assertTrue(r.state.page in 0 until layout.pages)
    }

    @Test
    fun negativeTargetPickStripAreReset() {
        val s = received(1) { it.copy(target = -7, pick = -9, strip = -3) }
        assertEquals(-1, s.target)
        assertEquals(-1, s.pick)
        assertEquals(-1, s.strip)
        assertEquals(UiState.MAX_STRIP, received(1) { it.copy(strip = Int.MAX_VALUE) }.strip)
    }

    @Test
    fun adoptedStateIsClampedToo() {
        val node = RemoteNode(wall = 0, layout = layout)
        node.adopt(UiState(rev = 9, writer = 1, page = 42))
        assertEquals(2, node.state.page)
    }
}
