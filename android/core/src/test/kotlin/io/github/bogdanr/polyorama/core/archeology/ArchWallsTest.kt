package io.github.bogdanr.polyorama.core.archeology

import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** One artefact per wall (owner 2026-11-06): [ArchWalls] through real remote nodes. */
class ArchWallsTest {
    private val d = Scenes.ARCHEOLOGY
    private val layout = Layout.of(apps = listOf("system"))

    private fun item(id: String, slot: Int, col: String) =
        """{"id": "$id$id", "slot": $slot, "collections": ["$col"], "size_cm": {"w": 10, "h": 10, "d": 10}, "title": {"en": "$id"}}"""

    @BeforeTest fun catalog() {
        Artefacts.catalog = ArchCatalog.parse("""
            {"format": "polyorama.artefacts", "version": 1,
             "collections": [{"id": "egypt", "slot": 1, "title": {"en": "Egypt"}}, {"id": "greece", "slot": 2, "title": {"en": "Greece"}}],
             "items": [${item("a", 1, "egypt")}, ${item("b", 2, "egypt")}, ${item("c", 3, "egypt")},
                       ${item("d", 4, "egypt")}, ${item("g", 5, "greece")}, ${item("h", 6, "greece")}]}
        """.trimIndent())
    }

    @AfterTest fun clear() { Artefacts.catalog = ArchCatalog.EMPTY }

    private class Bus(val nodes: List<RemoteNode>) {
        fun run(from: Int, out: RemoteNode.Out, t: Long) {
            for (m in out.send) for (n in nodes) if (n.wall != from) run(n.wall, n.receive(m, t), t)
        }
        fun tick(t: Long) = nodes.forEach { run(it.wall, it.tick(t), t) }
        fun key(t: Long, wall: Int, k: Key) { tick(t); run(wall, nodes[wall].local(k, 0, false, t), t) }
    }

    private fun params(collection: String, item: String) = d.normalize(emptyList()).toMutableList().also {
        it[d.index("collection")] = d.settings[d.index("collection")].options.indexOf(collection)
        it[d.index("item")] = d.settings[d.index("item")].options.indexOf(item)
    }

    /** What each wall shows, by artefact (ids are doubled letters: "bb" = b). */
    private fun shown(s: UiState, walls: Int = 3) = List(walls) { w ->
        Artefacts.itemOf(d.option(ArchWalls.paramsFor(s.params, s.picks, w), "item"))?.id?.take(1)
    }

    private fun stripItem(s: UiState) = Artefacts.itemOf(d.option(s.params, "item"))?.id?.take(1)

    @Test fun eachWallItsOwnSwapOnCollisionAndTheStripFollowsTheRemote() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        bus.run(1, nodes[1].quietTarget(1), 0)
        // Started on the centre wall at "b": the others take the next ones, in wall order after it.
        bus.run(1, nodes[1].startScene(d, params("k1", "i2"), 7, 1000), 1000)
        nodes.forEach { assertEquals(listOf("d", "b", "c"), shown(it.state)) }

        // The strip on the item (OK opens it at the collection, Right moves to the item), Up = next: "c",
        // which wall 2 shows: the two swap, wall 0 keeps its own.
        bus.key(2000, 1, Key.OK); bus.key(2200, 1, Key.RIGHT); bus.key(2400, 1, Key.UP)
        nodes.forEach { assertEquals(listOf("d", "c", "b"), shown(it.state)) }

        // The remote moves to wall 0: no wall changes, the strip now names wall 0's artefact.
        bus.key(3000, 1, Key.OK) // close the strip
        bus.run(1, nodes[1].quietTarget(0), 3100)
        nodes.forEach { assertEquals(listOf("d", "c", "b"), shown(it.state)) }
        assertEquals("d", stripItem(nodes[0].state))

        // Wall 0 steps back through "c" (wall 1's: swap) and "b" (wall 2's: swap) to "a", which no wall shows.
        bus.key(4000, 0, Key.OK); bus.key(4200, 0, Key.RIGHT); bus.key(4400, 0, Key.DOWN)
        nodes.forEach { assertEquals(listOf("c", "d", "b"), shown(it.state)) }
        bus.key(4600, 0, Key.DOWN)
        nodes.forEach { assertEquals(listOf("b", "d", "c"), shown(it.state)) }
        bus.key(4800, 0, Key.DOWN)
        nodes.forEach { assertEquals(listOf("a", "d", "c"), shown(it.state)) }

        // Another collection: refilled from the chosen one.
        bus.key(5000, 0, Key.LEFT); bus.key(5200, 0, Key.UP)
        nodes.forEach { assertEquals(listOf("g", "h", "g"), shown(it.state)) } // two artefacts, three walls: one repeats
    }

    @Test fun picksTravelOnTheWireAndOldPeersIgnoreThem() {
        val s = UiState(rev = 3, writer = 1, scene = d.id, params = params("k1", "i2"), picks = listOf(3, 1, -1))
        val back = MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, s))) as Msg.StateMsg
        assertEquals(listOf(3, 1, -1), back.state.picks)
        val hello = MsgCodec.decode(MsgCodec.encode(Msg.Hello(1, true, s))) as Msg.Hello
        assertEquals(listOf(3, 1, -1), hello.state.picks)
        assertEquals(emptyList(), (MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, s.copy(picks = emptyList())))) as Msg.StateMsg).state.picks)
    }

    @Test fun otherScenesCarryNoPicks() {
        val s = UiState(scene = d.id, params = params("k1", "i1"), picks = listOf(0, 1))
        assertEquals(emptyList(), ArchWalls.reconcile(s, s.copy(scene = "sun"), listOf(0, 1)).picks)
    }
}
