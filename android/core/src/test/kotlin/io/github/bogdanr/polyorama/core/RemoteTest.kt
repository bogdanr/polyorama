package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.catalog.Need
import io.github.bogdanr.polyorama.core.remote.Bar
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
import io.github.bogdanr.polyorama.core.scene.Scenes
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

/**
 * Menu plan v6-v8 on the real catalogue: Calm = ambient, ghosts, cemetery, gallery; Discover = sun,
 * moon; Learn = maths; Create = instrument; Play = time machine, pong, fight, paint, duck, hoops, sport; Party = music (Kinect); Apps = youtube, system.
 */
class NavTest {
    private fun layout(bar: Bar = Bar.BOTTOM, off: Set<String> = emptySet()) =
        Layout.of(bar, apps = listOf("youtube", "system")).copy(off = off)
    private val layout = layout()
    private var t = 0L
    private fun press(s: UiState, key: Key, repeat: Int = 0, writer: Int = 0, live: List<Int> = listOf(0), l: Layout = layout) =
        Nav.reduce(s, Press(0, 0, key, repeat, ++t), l, writer, live)
    private val home = UiState().sanitized(layout)
    private val calm = Mood.CALM.ordinal
    private val discover = Mood.DISCOVER.ordinal
    private val learn = Mood.LEARN.ordinal
    private val create = Mood.CREATE.ordinal
    private val play = Mood.PLAY.ordinal
    private val party = Mood.PARTY.ordinal
    private val apps = Mood.APPS.ordinal

    @Test
    fun theBarShowsOnlyMoodsWithItemsThenApps() {
        assertEquals(listOf(calm, discover, learn, create, play, party, apps), layout.shown)
        assertEquals(listOf("travellers", "snowglobe", "ghosts", "cemetery", "gallery", "jungle", "varmints", "windows", "relax"), layout.rows[calm])
        assertEquals("system", layout.rows[apps].last())
        assertEquals(calm to 0, home.page to home.focusOn(calm))
        assertTrue(home.menu); assertFalse(home.bar)
    }

    @Test
    fun bottomBarDownToTheMoodsLeftRightThereUpBackToTheItems() {
        var s = press(home, Key.RIGHT).state
        assertEquals(1, s.focusOn(calm))
        s = press(s, Key.DOWN).state
        assertTrue(s.bar)
        assertFalse(press(s, Key.DOWN).changed) // nothing below the bar
        s = press(s, Key.RIGHT).state
        assertEquals(discover to true, s.page to s.bar) // the items follow at once
        assertEquals(learn, press(s, Key.RIGHT).state.page) // Learn (the children's school) comes after Discover
        assertNull(press(s, Key.OK).effect) // OK on the bar goes to the items, never starts
        s = press(s, Key.UP).state
        assertFalse(s.bar)
        s = press(s, Key.RIGHT).state
        assertEquals(Effect.Activate(discover, 1, false), press(s, Key.OK).effect)
        // Each mood remembers its item.
        s = press(press(press(s, Key.DOWN).state, Key.LEFT).state, Key.UP).state
        assertEquals(calm to 1, s.page to s.focusOn(calm))
    }

    @Test
    fun leftRightPastTheEndOfARowGoOnToTheNextMood() {
        val lastCalm = (1..8).fold(home) { st, _ -> press(st, Key.RIGHT).state }
        assertEquals(8, lastCalm.focusOn(calm)) // Unwind, after Ferestre
        val s = press(lastCalm, Key.RIGHT).state
        assertEquals(Triple(discover, 0, false), Triple(s.page, s.focusOn(discover), s.bar))
        val back = press(s, Key.LEFT).state
        assertEquals(calm to 8, back.page to back.focusOn(calm))
        assertFalse(press(home, Key.LEFT).changed) // the very first item: nothing before it
        // Discover's last item (Muse, after Sun, Moon, Archaeology, Anaglyph, Prism, the entity; the Muse lab is a page of it) goes on into Learn (maths, Tastez), then Create, Play (Pong, Stick Fight, Light painting), Play's into Party, Party's into Apps; Apps' last item (System) stops.
        val lastDiscover = UiState(page = discover, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[discover] = 6 }, menu = true).sanitized(layout)
        val maths = press(lastDiscover, Key.RIGHT).state
        assertEquals(learn to 0, maths.let { it.page to it.focusOn(learn) })
        // Tastez (plan typing-v1) after the maths, once released (this layout hides nothing)
        val typing = press(maths, Key.RIGHT).state
        assertEquals(learn to 1, typing.let { it.page to it.focusOn(learn) })
        val instrument = press(typing, Key.RIGHT).state
        assertEquals(create to 0, instrument.let { it.page to it.focusOn(create) })
        // Create holds three: the Instrument, VMS-1 (plan VMS-1 v1), then the Sampler (plan sampler v1), which goes on into Play
        val vms = press(instrument, Key.RIGHT).state
        assertEquals(create to 1, vms.let { it.page to it.focusOn(create) })
        val sampler = press(vms, Key.RIGHT).state
        assertEquals(create to 2, sampler.let { it.page to it.focusOn(create) })
        assertEquals(play to 0, press(sampler, Key.RIGHT).state.let { it.page to it.focusOn(play) })
        // Play: the time machine (no camera needed) first, then Pong, Stick Fight, Light painting, the duck, Sport
        val machine = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList(), menu = true).sanitized(layout)
        assertEquals(play to 1, press(machine, Key.RIGHT).state.let { it.page to it.focusOn(play) }) // Pong
        val pong = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[play] = 1 }, menu = true).sanitized(layout)
        assertEquals(play to 2, press(pong, Key.RIGHT).state.let { it.page to it.focusOn(play) })
        val fight = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[play] = 2 }, menu = true).sanitized(layout)
        assertEquals(play to 3, press(fight, Key.RIGHT).state.let { it.page to it.focusOn(play) }) // Light painting
        val paint = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[play] = 3 }, menu = true).sanitized(layout)
        assertEquals(play to 4, press(paint, Key.RIGHT).state.let { it.page to it.focusOn(play) }) // The sly duck
        val duck = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[play] = 4 }, menu = true).sanitized(layout)
        assertEquals(play to 5, press(duck, Key.RIGHT).state.let { it.page to it.focusOn(play) }) // To the moon
        val hoops = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[play] = 5 }, menu = true).sanitized(layout)
        assertEquals(play to 6, press(hoops, Key.RIGHT).state.let { it.page to it.focusOn(play) }) // Sport
        val sport = UiState(page = play, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[play] = 6 }, menu = true).sanitized(layout)
        assertEquals(party to 0, press(sport, Key.RIGHT).state.let { it.page to it.focusOn(party) })
        val music = UiState(page = party, focus = List(Mood.values().size) { 0 }.toMutableList(), menu = true).sanitized(layout)
        assertEquals(party to 1, press(music, Key.RIGHT).state.let { it.page to it.focusOn(party) }) // Constellation
        val lastParty = UiState(page = party, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[party] = 1 }, menu = true).sanitized(layout)
        assertEquals(apps to 0, press(lastParty, Key.RIGHT).state.let { it.page to it.focusOn(apps) })
        val system = UiState(page = apps, focus = List(Mood.values().size) { 0 }.toMutableList().also { it[apps] = layout.cards[apps] - 1 }, menu = true).sanitized(layout)
        assertFalse(press(system, Key.RIGHT).changed)
        // A side bar: the same, and the bar follows.
        val l = layout(Bar.LEFT)
        var side = UiState().sanitized(l)
        repeat(layout.rows[calm].size) { side = press(side, Key.RIGHT, l = l).state }
        assertEquals(discover, side.page)
    }

    @Test
    fun aSideBarChangesTheMoodInOnePressAndNeverTakesTheFocus() {
        val l = layout(Bar.LEFT)
        var s = press(home, Key.DOWN, l = l).state
        assertEquals(discover to false, s.page to s.bar)
        s = press(s, Key.RIGHT, l = l).state
        assertEquals(1, s.focusOn(discover))
        assertEquals(learn, press(s, Key.DOWN, l = l).state.page)
        assertEquals(calm, press(s, Key.UP, l = l).state.page)
        assertFalse(press(home, Key.UP, l = l).changed) // top of the bar, one wall: nothing
        assertEquals(true, press(home, Key.UP, l = l, live = listOf(0, 1)).state.picker)
    }

    @Test
    fun aTopBarIsTheBottomBarUpsideDown() {
        val l = layout(Bar.TOP)
        var s = press(home, Key.UP, l = l).state
        assertTrue(s.bar)
        assertTrue(press(s, Key.UP, l = l, live = listOf(0, 1)).state.picker) // past the top: the picker
        s = press(s, Key.DOWN, l = l).state
        assertFalse(s.bar)
        assertFalse(press(s, Key.DOWN, l = l).changed)
    }

    @Test
    fun backClosesTheMenuAtOnceAndWhatRunsKeepsRunning() {
        val onBar = press(home, Key.DOWN).state
        val closed = press(onBar, Key.BACK).state
        assertEquals(Overlay.AMBIENT to false, closed.overlay to closed.menu) // empty room: it comes alive
        val scene = UiState(overlay = Overlay.SCENE, scene = "moon", menu = true).sanitized(layout)
        val back = press(scene, Key.BACK).state
        assertEquals(Overlay.SCENE to "moon", back.overlay to back.scene)
        assertFalse(back.menu)
        assertFalse(press(back.copy(menu = true), Key.BACK, repeat = 1).changed)
    }

    @Test
    fun okOpensTheWindowsInFerestre() {
        // Owner 2026-12-12: "să deschidem fereastra cu telecomanda": OK, Up and Down go to the scene, Back is still the menu.
        val win = UiState(overlay = Overlay.SCENE, scene = "windows", menu = false).sanitized(layout)
        for (k in listOf(Key.OK, Key.UP, Key.DOWN)) {
            val r = press(win, k)
            assertEquals(Effect.SceneKey(k, 0, "windows"), r.effect, "$k")
            assertFalse(r.changed)
        }
        assertEquals(Overlay.SCENE to true, press(win, Key.BACK).state.let { it.overlay to it.menu })
        // elsewhere OK still opens the scene's settings
        val moon = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout)
        assertTrue(press(moon, Key.OK).changed)
    }

    @Test
    fun homeIsTheMainMenuFromAnythingAndNothingRunsBehindIt() {
        val moon = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout)
        // from a running scene, from its settings strip, from the menu opened over it, from the wall picker
        for (from in listOf(moon, moon.copy(strip = 0), press(moon, Key.BACK).state, press(moon, Key.BACK).state.copy(picker = true, pick = 0))) {
            val h = press(from, Key.HOME).state
            assertEquals(Overlay.MENU to true, h.overlay to h.menu)
            assertEquals(discover to 1, h.page to h.focusOn(discover))      // on the item that ran
            assertEquals(Triple(false, -1, -1), Triple(h.picker, h.pick, h.strip))
            assertFalse(press(h, Key.HOME).changed)                         // once there, Home changes nothing
        }
        // Back still opens the menu over what runs, and closes it again
        val over = press(moon, Key.BACK).state
        assertEquals(Overlay.SCENE to true, over.overlay to over.menu)
        assertEquals(Overlay.SCENE to false, press(over, Key.BACK).state.let { it.overlay to it.menu })
        // the empty room's field, and the lamp
        assertEquals(Overlay.MENU to true, press(Nav.idle(home, 0), Key.HOME).state.let { it.overlay to it.menu })
    }

    @Test
    fun theMenuOpensOnWhatRuns() {
        val moon = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout)
        val open = press(moon, Key.HOME).state
        assertEquals(Triple(true, discover, 1), Triple(open.menu, open.page, open.focusOn(discover)))
        assertEquals(open.page, press(moon, Key.BACK).state.page)
    }

    @Test
    fun whileRunningNoArrowChangesTheScene() {
        val amb = Nav.idle(home, 0)
        assertEquals(Overlay.AMBIENT to false, amb.overlay to amb.menu)
        // Owner 2026-11-11: the scene changes only from the menu; alone, Left/Right do nothing.
        assertFalse(press(amb, Key.RIGHT).changed)
        assertNull(press(amb, Key.LEFT).effect)
        val moonAlone = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout)
        assertFalse(press(moonAlone, Key.RIGHT).changed)
        // The phone's / web UI's next and previous: the carousel, round the whole catalogue, never Apps.
        fun next(id: String, d: Int = 1) = Nav.quietStep(
            UiState(overlay = Overlay.SCENE, scene = id, menu = false).sanitized(layout), layout, d)
        assertEquals("snowglobe", Nav.quietStep(amb, layout, 1))
        assertEquals("constellation", Nav.quietStep(amb, layout, -1))
        // Past the end of a mood: the next mood's first item.
        assertEquals("gallery", next("cemetery"))
        assertEquals("jungle", next("gallery"))
        assertEquals("varmints", next("jungle"))
        // Ferestre (plan camera-windows v1), then Unwind (an app with the headband, not a scene) ends the Calm row
        assertEquals("windows", next("varmints"))
        assertEquals("relax", next("windows"))
        assertEquals("relax", next("sun", -1))
        // Owner 2026-12-04: Up/Down are the scene's; they never start another mood's item (art, ghosts and the
        // cemetery jumped to Discover). Alone or with several walls, held or not, nothing changes.
        val all = listOf(0, 1, 2)
        for (id in listOf("gallery", "ghosts", "cemetery", "moon", "sun", "jungle")) {
            val running = UiState(overlay = Overlay.SCENE, scene = id, menu = false, target = 1).sanitized(layout)
            for (k in listOf(Key.UP, Key.DOWN)) for (r in listOf(0, 1)) {
                val alone = press(running, k, repeat = r)
                assertFalse(alone.changed, "$id $k alone")
                assertNull(alone.effect, "$id $k alone")
                val room = press(running, k, repeat = r, writer = 1, live = all)
                assertFalse(room.changed, "$id $k with three walls")
                assertNull(room.effect, "$id $k with three walls")
            }
        }
        for (k in listOf(Key.UP, Key.DOWN)) assertNull(press(amb, k).effect) // the empty room (Travellers)
    }

    @Test
    fun upDownStepTheShapeInAnaglyphAndChromaDepth() {
        // Owner 2026-12-04: "up/down should change the shape in Anaglyph and CromaDepth scenes".
        for (def in listOf(io.github.bogdanr.polyorama.core.scene.Scenes.PRISM, io.github.bogdanr.polyorama.core.scene.Scenes.SOLIDS)) {
            val i = def.index("shape")
            val order = def.settings[i].order
            fun at(k: Int) = UiState(overlay = Overlay.SCENE, scene = def.id, menu = false,
                params = def.normalize(emptyList()).toMutableList().also { it[i] = order[k] }).sanitized(layout)
            fun shapeOf(st: UiState) = def.normalize(st.params)[i]
            assertEquals(order[1], shapeOf(press(at(0), Key.UP).state), "${def.id} up")
            assertEquals(order[0], shapeOf(press(at(1), Key.DOWN).state), "${def.id} down")
            // round: past the last shape, the first; before the first, the last
            assertEquals(order[0], shapeOf(press(at(order.size - 1), Key.UP).state), "${def.id} wraps up")
            assertEquals(order[order.size - 1], shapeOf(press(at(0), Key.DOWN).state), "${def.id} wraps down")
            // held: nothing
            assertFalse(press(at(0), Key.UP, repeat = 1).changed, "${def.id} held")
        }
    }

    @Test
    fun whileRunningOnSeveralWallsLeftRightMoveTheRemoteToTheNeighbour() {
        val all = listOf(0, 1, 2)
        val moon = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false, target = 1).sanitized(layout)
        val left = press(moon, Key.LEFT, writer = 1, live = all)
        assertNull(left.effect) // the scene keeps running
        assertEquals(Triple(0, "moon", false), Triple(left.state.target, left.state.scene, left.state.menu))
        assertEquals(2, press(moon, Key.RIGHT, writer = 1, live = all).state.target)
        // The ends stop, a held key never moves it.
        assertFalse(press(moon.copy(target = 0), Key.LEFT, writer = 0, live = all).changed)
        assertFalse(press(moon.copy(target = 2), Key.RIGHT, writer = 2, live = all).changed)
        assertFalse(press(moon, Key.RIGHT, repeat = 1, writer = 1, live = all).changed)
        // Wall order is the room's reading order, not the projector number.
        val placed = Nav.reduce(moon, Press(0, 0, Key.RIGHT, 0, ++t), layout, 1, all, order = listOf(2, 1, 0))
        assertEquals(0, placed.state.target)
        // The empty room (Travellers) too; the menu keeps Left/Right for its items.
        assertEquals(0, press(Nav.idle(home.copy(target = 1), 1), Key.LEFT, writer = 1, live = all).state.target)
        assertEquals(1, press(home.copy(target = 1), Key.LEFT, writer = 1, live = all).state.target)
        // A scene's settings strip keeps its arrows.
        val strip = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false, target = 1, strip = 1).sanitized(layout)
        assertEquals(1, press(strip, Key.LEFT, writer = 1, live = all).state.target)
    }

    @Test
    fun itemsThatCantRunAreSkippedWhileRunning() {
        val l = layout(off = setOf("snowglobe", "ghosts"))
        val amb = Nav.idle(UiState().sanitized(l), 0)
        assertEquals("cemetery", Nav.quietStep(amb, l, 1))
    }

    @Test
    fun thePickerMovesTheMenuToTheChosenWall() {
        val all = listOf(0, 1, 2)
        var s = home.copy(target = 1)
        s = press(s, Key.RIGHT, writer = 1, live = all).state
        assertEquals(1 to 1, s.focusOn(calm) to s.target)
        // Up past the top of the menu opens the picker; Left twice stops at the left wall.
        s = press(s, Key.UP, writer = 1, live = all).state
        assertTrue(s.picker); assertEquals(1, s.pick)
        s = press(s, Key.LEFT, writer = 1, live = all).state
        assertFalse(press(s, Key.LEFT, writer = 1, live = all).changed)
        assertFalse(press(s, Key.RIGHT, repeat = 1, writer = 1, live = all).changed) // held
        val ok = press(s, Key.OK, writer = 1, live = all)
        assertNull(ok.effect) // OK in the picker never starts an item
        assertEquals(0 to false, ok.state.target to ok.state.picker)
        assertEquals(1, press(press(s, Key.BACK, writer = 1, live = all).state, Key.OK, writer = 1, live = all).state.target)
        assertFalse(press(home, Key.UP).changed)
        assertEquals(0, press(home.copy(target = 2), Key.NEXT_WALL, writer = 2, live = all).state.target)
        assertEquals(2, press(home.copy(target = 0), Key.NEXT_WALL, writer = 0, live = listOf(0, 2)).state.target)
    }

    @Test
    fun thePickerOverAnAppMovesOnlyTheRemote() {
        val all = listOf(0, 1, 2)
        val app = Nav.overlay(home.copy(target = 1), 1, Overlay.EXTERNAL)
        assertFalse(press(app, Key.UP, writer = 1, live = all).changed) // a short Up is the app's
        assertNull(Nav.pickOver(app, 1, listOf(1))) // alone: no picker
        var s = Nav.pickOver(app, 1, all)!!.sanitized(layout)
        assertEquals(Triple(true, 1, false), Triple(s.picker, s.pick, s.menu))
        assertNull(Nav.pickOver(s, 1, all)) // already open
        s = press(s, Key.RIGHT, writer = 1, live = all).state
        assertEquals(2, s.pick)
        assertFalse(press(s, Key.RIGHT, writer = 1, live = all).changed) // the right end stops
        assertFalse(press(s, Key.LEFT, repeat = 1, writer = 1, live = all).changed) // held
        val ok = press(s, Key.OK, writer = 1, live = all)
        assertNull(ok.effect)
        // The remote moves; the app on the old wall runs on, no menu opens anywhere.
        assertEquals(listOf<Any>(2, false, false, Overlay.EXTERNAL),
            listOf(ok.state.target, ok.state.picker, ok.state.menu, ok.state.overlay))
        val back = press(s, Key.BACK, writer = 1, live = all).state
        assertEquals(1 to false, back.target to back.picker)
        assertFalse(press(s, Key.UP, writer = 1, live = all).state.picker)
        // Home from the picker: the main menu, as from anything.
        val h = press(s, Key.HOME, writer = 1, live = all).state
        assertEquals(Triple(false, true, Overlay.MENU), Triple(h.picker, h.menu, h.overlay))
        // Over a running scene (menu closed) it is the same picker, the scene goes on.
        val moon = Nav.pickOver(UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout), 0, all)!!
        val moved = press(press(moon, Key.RIGHT, live = all).state, Key.OK, live = all).state
        assertEquals(Triple(1, Overlay.SCENE, false), Triple(moved.target, moved.overlay, moved.menu))
    }

    @Test
    fun statusShowsOnEveryWallAndBackClosesIt() {
        val st = Nav.overlay(home, 0, Overlay.STATUS)
        assertFalse(press(st, Key.RIGHT).changed)
        assertFalse(press(st, Key.UP).changed)
        val back = press(st, Key.BACK)
        assertEquals(Overlay.MENU to true, back.state.overlay to back.state.menu)
        assertNull(press(st, Key.OK).effect)
        assertEquals(Overlay.MENU, press(st, Key.HOME).state.overlay)
    }

    @Test
    fun anExternalAppOnlyListensToHome() {
        val ext = Nav.overlay(home, 0, Overlay.EXTERNAL)
        assertFalse(press(ext, Key.OK).changed)
        val h = press(ext, Key.HOME).state
        assertEquals(Overlay.MENU to true, h.overlay to h.menu)
    }

    @Test
    fun activeWallIsTheTargetOrTheNearestLiveStandIn() {
        assertEquals(1, Walls.active(-1, listOf(0, 1, 2))) // default: the centre
        assertEquals(0, Walls.active(-1, listOf(0, 1)))
        assertEquals(0, Walls.active(0, listOf(0, 1, 2)))
        assertEquals(1, Walls.active(2, listOf(0, 1)))
        assertEquals(0, Walls.active(1, listOf(0, 2)))     // tie: the lower wall
        assertEquals(-1, Walls.active(1, emptyList()))
    }

    @Test
    fun barSettingParses() {
        assertEquals(Bar.LEFT, Bar.parse("left"))
        assertEquals(Bar.BOTTOM, Bar.parse("nonsense"))
        assertEquals(Bar.BOTTOM, Bar.parse(null))
    }

    @Test
    fun codecRoundTrips() {
        val s = UiState(rev = 9, writer = 2, page = 0, focus = listOf(2, 1, 0), overlay = Overlay.AMBIENT, appliedMs = 1_760_000_000_123,
            target = 2, picker = true, pick = 0, menu = true, bar = true)
        val msgs = listOf(
            Msg.Hello(1, true, s),
            Msg.StateMsg(2, UiState()),
            Msg.KeyMsg(0, Press(0, 42, Key.NEXT_WALL, 3, 1_760_000_000_456, long = true)),
        )
        for (m in msgs) assertEquals(m, MsgCodec.decode(MsgCodec.encode(m)))
        assertNull(MsgCodec.decode("HY3 K 1 nope"))
        assertNull(MsgCodec.decode("GET / HTTP/1.1"))
    }

    @Test
    fun aStateFromAnOlderBuildHasAMenuOnlyOverAnEmptyRoom() {
        fun old(o: Overlay): UiState {
            val line = MsgCodec.encode(Msg.StateMsg(1, UiState(overlay = o, menu = false)))
            return (MsgCodec.decode(line.substringBeforeLast(' ').substringBeforeLast(' ')) as Msg.StateMsg).state
        }
        assertTrue(old(Overlay.MENU).menu)
        assertFalse(old(Overlay.SCENE).menu)
    }
}

class CatalogTest {
    @Test
    fun everyFaceIsAKnownSceneOrTheAmbientField() {
        for (f in Catalog.faces) assertTrue(f.id == Catalog.INSTRUMENT || f.id == Catalog.AMBIENT || f.id == Catalog.MUSIC || f.id == Catalog.PONG || f.id == Catalog.FIGHT || f.id == Catalog.MUSE || f.id == Catalog.RELAX || f.id == Catalog.MUSE_LAB || f.id == Catalog.PAINT || f.id == Catalog.ENTITY || f.id == Catalog.LEARN || f.id == Catalog.TYPING || f.id == Catalog.SPORT || f.id == Catalog.DUCK || f.id == Catalog.HOOPS || Scenes.byId(f.id) != null, f.id)
        assertEquals(Catalog.faces.size, Catalog.faces.map { it.id }.distinct().size)
    }

    @Test
    fun musicVisualsArePartyOnEveryWall() {
        assertEquals(listOf(Catalog.MUSIC, Catalog.CONSTELLATION), Catalog.rows(floor = false, apps = emptyList())[Mood.PARTY.ordinal])
        // M1.2: a neighbour's Kinect will do, so the tile isn't greyed out on a unit without one
        assertTrue(Catalog.MUSIC !in Catalog.off(kinect = false))
        // and it runs as a shared scene, like the gallery
        assertEquals(Catalog.MUSIC, io.github.bogdanr.polyorama.core.scene.Scenes.byId(Catalog.MUSIC)?.id)
        // Pong, Stick Fight and Light painting play only where the camera is: greyed out when no member has one
        assertEquals(setOf(Catalog.PONG, Catalog.FIGHT, Catalog.PAINT, Catalog.DUCK, Catalog.HOOPS, Catalog.SPORT), Catalog.off(kinect = false))
        // a Party item never starts by itself at power-on
        assertTrue(Catalog.bootItem(Catalog.MUSIC, 20, 20, floor = false, kinect = true) != Catalog.MUSIC)
    }

    @Test
    fun pongIsTheFirstGameAndNeverStartsByItself() {
        // The time machine (plan time-machine v1) needs no camera, so it leads the row; the camera games follow.
        assertEquals(listOf("timemachine", Catalog.PONG, Catalog.FIGHT, Catalog.PAINT, Catalog.DUCK, Catalog.HOOPS, Catalog.SPORT), Catalog.rows(floor = false, apps = emptyList())[Mood.PLAY.ordinal])
        assertTrue("timemachine" !in Catalog.off(kinect = false))
        assertTrue(Catalog.bootItem("timemachine", 20, 20, floor = false, kinect = true) != "timemachine")
        assertEquals(Need.REQUIRED, Catalog.face(Catalog.PONG)!!.kinect)
        assertTrue(Catalog.bootItem(Catalog.PONG, 20, 20, floor = false, kinect = true) != Catalog.PONG)
        // Stick Fight (plan kinect-stick-fight v4, 4.1): second in Play, camera required, never at power-on
        assertEquals(Need.REQUIRED, Catalog.face(Catalog.FIGHT)!!.kinect)
        assertTrue(Catalog.bootItem(Catalog.FIGHT, 20, 20, floor = false, kinect = true) != Catalog.FIGHT)
        // Light painting (plan light-painting v1): third in Play, camera required, never at power-on
        assertEquals(Need.REQUIRED, Catalog.face(Catalog.PAINT)!!.kinect)
        assertTrue(Catalog.bootItem(Catalog.PAINT, 20, 20, floor = false, kinect = true) != Catalog.PAINT)
        // The two games with a real ball (plan ball-games v1): camera required, never at power-on
        for (id in listOf(Catalog.DUCK, Catalog.HOOPS)) {
            assertEquals(Need.REQUIRED, Catalog.face(id)!!.kinect); assertTrue(id in Catalog.off(kinect = false)); assertTrue(id !in Catalog.off(kinect = true))
            assertTrue(Catalog.bootItem(id, 20, 20, floor = false, kinect = true) != id)
        }
        // Sport (plan sport-v1): last in Play, never at power-on
        assertTrue(Catalog.bootItem(Catalog.SPORT, 20, 20, floor = false, kinect = true) != Catalog.SPORT)
    }

    @Test
    fun learnIsItsOwnSectionAfterDiscover() {
        // Owner 2026-12-09: the children's lessons in the menu, a section of their own that will grow.
        assertEquals(Mood.DISCOVER.ordinal + 1, Mood.LEARN.ordinal)
        assertEquals(listOf(Catalog.LEARN, Catalog.TYPING), Catalog.rows(floor = false, apps = emptyList())[Mood.LEARN.ordinal])
        // Tastez (plan typing-v1) stays out of the menu until its pack is released
        assertEquals(listOf(Catalog.LEARN), Catalog.rows(floor = false, apps = emptyList(), hide = setOf(Catalog.TYPING))[Mood.LEARN.ordinal])
        assertTrue(Catalog.TYPING !in Catalog.off(kinect = false))
        assertTrue(Catalog.bootItem(Catalog.TYPING, 20, 20, floor = false, kinect = true) != Catalog.TYPING)
        // the remote answers too, so it is never greyed out without a camera
        assertTrue(Catalog.LEARN !in Catalog.off(kinect = false))
        // a lesson never starts by itself at power-on
        assertTrue(Catalog.bootItem(Catalog.LEARN, 20, 20, floor = false, kinect = true) != Catalog.LEARN)
    }

    @Test
    fun cameraItemsComeLastAndFloorItemsNeedAFloor() {
        val rows = Catalog.rows(floor = false, apps = listOf("system"))
        for (m in Mood.values()) if (m.isMood) {
            val k = rows[m.ordinal].map { Catalog.face(it)!!.kinect == Need.REQUIRED }
            assertEquals(k.sortedBy { if (it) 1 else 0 }, k, "camera items last in $m")
            assertTrue(rows[m.ordinal].none { Catalog.face(it)!!.floor == Need.REQUIRED }, "floor items in $m")
        }
        assertEquals(listOf("system"), rows[Mood.APPS.ordinal])
        assertTrue(Catalog.off(kinect = true).isEmpty())
    }
}

class RemoteNodeTest {
    private val layout = Layout.of(apps = listOf("youtube", "system"))

    /** Lossless instant bus between nodes. */
    private class Bus(val nodes: List<RemoteNode>) {
        var effects = 0
        /** Walls off the network (the Wi-Fi, a restart): nothing they send arrives, nothing reaches them. */
        val cut = mutableSetOf<Int>()
        fun run(from: Int, out: RemoteNode.Out, t: Long) {
            effects += out.effects.size
            if (from in cut) return
            for (m in out.send) for (n in nodes) if (n.wall != from && n.wall !in cut) run(n.wall, n.receive(m, t), t)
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
        nodes.forEach { assertEquals(2, it.state.focusOn(0)) }
        assertEquals(1, nodes[0].activeWall(2000))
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
        assertEquals(1, nodes[1].state.focusOn(0))
        nodes[2].awake = true
        bus.tick(3000)
        nodes.forEach { assertEquals(1, it.activeWall(3000)) } // the stand-in stays the target
    }

    /** Target wall 2 (right), the menu closed; then wall 2 drops off the network at [gapMs]. */
    private fun unheardTarget(menu: Boolean): Pair<List<RemoteNode>, Bus> {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        bus.hear(1000, Key.NEXT_WALL, 0, 1, 2) // centre -> right wall, menu open
        if (!menu) bus.hear(1500, Key.BACK, 0, 1, 2)
        nodes.forEach { assertEquals(2, it.activeWall(1500)); assertEquals(menu, it.state.menu) }
        bus.cut += 2
        bus.tick(5000) // wall 2 not heard for > 3 s: the centre stands in
        assertEquals(1, nodes[0].activeWall(5000))
        return nodes to bus
    }

    private fun rejoin(nodes: List<RemoteNode>, bus: Bus, t: Long) {
        bus.cut.clear()
        bus.tick(t); bus.tick(t + 1000)
    }

    /**
     * Owner 2026-12-17: the remote kept leaving p3 (a Plex film, the Wi-Fi dropping for 6-50 s): a
     * stand-in became the target for good with the first key it handled. Not heard is not asleep:
     * volume and other presses on the stand-in leave the target, and the remote goes back.
     */
    @Test
    fun anUnheardTargetGetsTheRemoteBack() {
        val (nodes, bus) = unheardTarget(menu = false)
        bus.hear(6000, Key.VOL_UP, 0, 1)
        bus.hear(9000, Key.VOL_UP, 0, 1)
        bus.hear(12000, Key.OK, 0, 1) // opens the menu on the stand-in: not yet using it
        assertTrue(nodes[1].state.menu)
        assertEquals(2, nodes[1].state.target)
        rejoin(nodes, bus, 14000)
        nodes.forEach { assertEquals(2, it.activeWall(15000)) }
    }

    /** "We don't hand it back if we already used the remote on the wall where it moved." */
    @Test
    fun theMenuUsedOnTheStandInKeepsTheRemoteThere() {
        val (nodes, bus) = unheardTarget(menu = true)
        bus.hear(7500, Key.RIGHT, 0, 1) // the menu, open here for 2.5 s: used on this wall
        assertEquals(1, nodes[1].state.target)
        rejoin(nodes, bus, 9000)
        nodes.forEach { assertEquals(1, it.activeWall(10000)) }
    }

    /** A press just after the stand-in took over was on its way to the old target: it doesn't count. */
    @Test
    fun aMenuPressRightAfterTheStandInTookOverDoesNotKeepTheRemote() {
        val (nodes, bus) = unheardTarget(menu = true)
        bus.hear(5500, Key.RIGHT, 0, 1)
        assertEquals(Key.RIGHT, nodes[1].state.appliedKey)            // applied on the stand-in…
        assertEquals(2, nodes[1].state.target)                       // …without taking the remote
        rejoin(nodes, bus, 9000)
        nodes.forEach { assertEquals(2, it.activeWall(10000)) }
    }

    /** Standing in over an app (Plex on the target): its keys reach that wall anyway, none of them count. */
    @Test
    fun keysForAnAppOnTheUnheardTargetNeverKeepTheRemote() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        bus.hear(1000, Key.NEXT_WALL, 0, 1, 2)
        bus.run(2, nodes[2].setOverlay(Overlay.EXTERNAL, 1500), 1500)
        nodes.forEach { assertEquals(Overlay.EXTERNAL, it.state.overlay) }
        bus.cut += 2
        bus.tick(5000)
        bus.hear(6000, Key.HOME, 0, 1)  // the menu opens on the stand-in
        bus.hear(9000, Key.RIGHT, 0, 1) // and is used there, but the keys were for Plex
        assertEquals(2, nodes[1].state.target)
        rejoin(nodes, bus, 12000)
        nodes.forEach { assertEquals(2, it.activeWall(13000)) }
    }

    /** A lesson in front on one wall (`Cluster.keysHere`): → OK, heard by the other walls, starts nothing in the menu under it. */
    @Test
    fun aScreenInFrontKeepsTheRemoteFromTheMenuUnderIt() {
        fun started(front: Boolean): Boolean {
            val nodes = List(3) { RemoteNode(it, layout) }
            val bus = Bus(nodes)
            bus.tick(0)
            bus.run(2, nodes[2].quietTarget(2), 1500)
            if (front) bus.run(2, nodes[2].setOverlay(Overlay.EXTERNAL, 1500), 1500)
            val before = bus.effects
            bus.hear(3000, Key.RIGHT, 0, 1)
            bus.hear(4000, Key.OK, 0, 1)
            return bus.effects > before
        }
        assertTrue(started(front = false))
        assertFalse(started(front = true))
    }

    /** 2026-12-25: the state said "menu" while the Muse lab was in front, and each OK opened the lab again under itself. */
    @Test
    fun aScreenThatTookTheRemoteKeepsItWhenTheStateSaysMenu() {
        fun effects(front: Boolean): Pair<Int, RemoteNode> {
            val nodes = List(3) { RemoteNode(it, layout) }
            val bus = Bus(nodes)
            bus.tick(0)
            bus.hear(1000, Key.NEXT_WALL, 0, 1)
            nodes[2].screenInFront = { front }
            val before = bus.effects
            bus.hear(3000, Key.RIGHT, 0, 1)
            bus.hear(4000, Key.OK, 0, 1)
            return bus.effects - before to nodes[2]
        }
        assertTrue(effects(front = false).first > 0)
        val (n, node) = effects(front = true)
        assertEquals(0, n)
        assertEquals(Overlay.EXTERNAL, node.state.overlay)
        node.local(Key.HOME, 0, false, 5000)
        assertEquals(Overlay.MENU to true, node.state.overlay to node.state.menu)
    }

    /**
     * Snappy plan v1, H1: one remote press, heard by every receiver at once, reached a busy wall's
     * main thread 230 ms late and counted twice. Stamped with the key's own time it is one press;
     * stamped with the late handling time (the old behaviour) it is two.
     */
    @Test
    fun aPressHandledLateOnABusyWallStillCountsOnce() {
        for ((stampLate, presses) in listOf(false to 1, true to 2)) {
            val nodes = List(3) { RemoteNode(it, layout) }
            val bus = Bus(nodes)
            bus.tick(0)
            val key = 1000L
            bus.run(1, nodes[1].local(Key.RIGHT, 0, false, key + 5, key), key + 5) // the active wall, on time
            bus.run(0, nodes[0].local(Key.RIGHT, 0, false, key + 20, key), key + 20)
            val late = key + 230 // wall 2's main thread was busy
            bus.run(2, nodes[2].local(Key.RIGHT, 0, false, late, if (stampLate) late else key), late)
            nodes.forEach { assertEquals(presses, it.state.focusOn(0), "stampLate=$stampLate") }
        }
    }

    /** p2, 2026-10-12: closing Settings rebuilt the node, which forgot its peers and grabbed the menu. */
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
    fun anIdleMenuClosesOverWhatRuns() {
        val n = RemoteNode(0, layout).apply { cluster = false; idleMs = 1_000 }
        n.local(Key.RIGHT, 0, false, 100)
        n.tick(2_000)
        assertEquals(Overlay.AMBIENT to false, n.state.overlay to n.state.menu)
    }

    @Test
    fun soloAppliesEverythingItself() {
        val n = RemoteNode(0, layout).apply { cluster = false }
        val out = n.local(Key.RIGHT, 0, false, 100)
        assertTrue(out.send.isEmpty())
        assertEquals(1, n.state.focusOn(0))
    }

    /** Phone-remote plan v2: an app on a non-active wall leaves the room content running. */
    @Test
    fun anAppOnANonActiveWallLeavesTheRoomAlone() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        bus.hear(1000, Key.NEXT_WALL, 1) // the menu moves to the right wall
        assertEquals(2, nodes[0].activeWall(1000))
        val moon = Scenes.byId("moon")!!
        nodes[0].startScene(moon, moon.defaults(), 5, 1500)
        bus.tick(1600)
        nodes.forEach { assertEquals(Overlay.SCENE to "moon", it.state.overlay to it.state.scene) }
        // An app opens on the left wall (not the active one): nothing in the room changes.
        assertFalse(nodes[0].setOverlay(Overlay.EXTERNAL, 2000).changed)
        bus.tick(2100)
        nodes.forEach { assertEquals(Overlay.SCENE to "moon", it.state.overlay to it.state.scene) }
        // On the active wall it takes the wall, as before.
        assertTrue(nodes[2].setOverlay(Overlay.EXTERNAL, 2200).changed)
        assertEquals(Overlay.EXTERNAL, nodes[2].state.overlay)
    }

    @Test
    fun aQuietStartFromAnyWallReachesEveryWallWithoutTheMenu() {
        val nodes = List(3) { RemoteNode(it, layout) }
        val bus = Bus(nodes)
        bus.tick(0)
        // The room runs with the menu closed (the usual state): Back on the active wall closes it.
        bus.run(1, nodes[1].local(Key.BACK, 0, false, 100), 100)
        bus.tick(200)
        nodes.forEach { assertFalse(it.state.menu) }
        val moon = Scenes.byId("moon")!!
        nodes[0].quietStart(moon, moon.defaults(), 5, 1000) // from the left wall, not the active one
        bus.tick(1100)
        nodes.forEach {
            assertEquals(Overlay.SCENE to "moon", it.state.overlay to it.state.scene)
            assertFalse(it.state.menu) // and it doesn't open it
        }
        assertEquals(1, nodes[0].activeWall(1100)) // the target wall didn't move
    }
}

/**
 * Phone-remote plan v2, S1.2: a quiet command changes what runs without opening the menu, and the
 * menu remembers it for the next IR press.
 */
class QuietStartTest {
    private val layout = Layout.of(apps = listOf("youtube", "system"))
    private val calm = Mood.CALM.ordinal
    private val discover = Mood.DISCOVER.ordinal
    private val moon = Scenes.byId("moon")!!

    @Test
    fun aQuietStartChangesTheRoomAndLeavesTheMenuClosed() {
        val s = UiState(rev = 4, writer = 1, target = 2, overlay = Overlay.SCENE, scene = "sun", menu = false)
            .sanitized(layout)
        val q = Nav.quietStart(s, writer = 1, layout, moon, moon.defaults(), seed = 7, t0Ms = 1000)
        assertEquals(Overlay.SCENE to "moon", q.overlay to q.scene)
        assertFalse(q.menu)
        assertEquals(2, q.target) // the target wall doesn't move
        assertEquals(discover to 1, q.page to q.focusOn(discover)) // the menu remembers it
        assertEquals(5, q.rev)
        assertFalse(q.picker)
    }

    @Test
    fun theIrRemoteAfterwardsOpensOnWhatRuns() {
        val s = Nav.quietStart(UiState().sanitized(layout), 0, layout, moon, moon.defaults(), 7, 1000)
        val open = Nav.reduce(s, Press(0, 1, Key.HOME, 0, 2000), layout, writer = 0)
        assertTrue(open.state.menu)
        assertEquals(discover to 1, open.state.page to open.state.focusOn(discover))
    }

    @Test
    fun aQuietStartClosesAnOpenMenuSoWhatStartedShows() {
        val s = UiState(page = calm, menu = true, bar = true, picker = true, pick = 1, target = 1).sanitized(layout)
        val q = Nav.quietStart(s, 0, layout, moon, moon.defaults(), 7, 1000)
        assertFalse(q.menu) // an open menu would hide the new scene on the active wall
        assertFalse(q.bar) // the focus moved off the bar
        // A new scene closes the picker (startScene): it is a choice already made.
        assertFalse(q.picker)
        assertEquals(1, q.target)
    }

    @Test
    fun stopGoesBackToTheAmbientFieldWithoutTheMenu() {
        val s = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout)
        val q = Nav.quietAmbient(s, 0, layout)
        assertEquals(Overlay.AMBIENT to false, q.overlay to q.menu)
        assertFalse(Nav.quietAmbient(s.copy(menu = true), 0, layout).menu)
        assertEquals(calm to 0, q.page to q.focusOn(calm))
    }

    @Test
    fun quietStepWalksTheSameCarouselAsTheIrRemote() {
        val s = UiState(overlay = Overlay.SCENE, scene = "moon", menu = false).sanitized(layout)
        assertEquals("archeology", Nav.quietStep(s, layout, +1))
        assertEquals("sun", Nav.quietStep(s, layout, -1))
        assertNull(Nav.quietStep(UiState(overlay = Overlay.MENU).sanitized(layout), layout, +1))
    }

    @Test
    fun quietTargetMovesTheRemoteWithoutTheMenu() {
        val s = UiState(target = 0, overlay = Overlay.SCENE, scene = "sun", menu = false).sanitized(layout)
        val q = Nav.quietTarget(s, 1, 2)
        assertEquals(2 to false, q.target to q.menu)
        assertEquals(1, q.rev)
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
        // price of no retransmission. What must never happen: walls disagreeing, or a press
        // applied twice. (After a lost press the menu state differs from the reference, so what
        // OK does differs too: activations are only compared in total, loosely.)
        val runs = (1L..20L).map {
            RemoteSim.run(RemoteSim.Config(seed = it, hearProb = 0.35, lossProb = 0.10, irSpreadMs = 60.0))
        }
        println("weak reception: ${runs.count { it.ok }}/${runs.size} runs exact, applied " +
            "${runs.sumOf { it.applied }}/${runs.sumOf { it.referenceApplied }}, activations " +
            "${runs.sumOf { it.activations }}/${runs.sumOf { it.referenceActivations }}")
        assertTrue(runs.all { it.agree }, "walls must always agree")
        assertTrue(runs.all { it.applied <= it.pressesHeard }, "a press applied twice")
        assertTrue(runs.sumOf { it.applied } >= 0.95 * runs.sumOf { it.referenceApplied })
        assertTrue(runs.sumOf { it.activations } >= 0.9 * runs.sumOf { it.referenceActivations })
    }
}

/** Plan light-fixtures v5, phase P: a bad datagram must never put an out-of-range index in the state. */
class UntrustedStateTest {
    private val layout = Layout.of(apps = listOf("youtube", "system"))

    private fun received(page: Int, focus: List<Int> = listOf(0, 0, 0), extra: (UiState) -> UiState = { it }): UiState {
        val node = RemoteNode(wall = 0, layout = layout)
        val bad = extra(UiState(rev = 5, writer = 1, page = page, focus = focus))
        // Through the real codec, as a peer's datagram would arrive.
        val msg = MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, bad)))!!
        node.receive(msg, 1_000)
        return node.state
    }

    @Test
    fun pageOutOfRangeOrOnAnEmptyMoodGoesToTheFirstShown() {
        // ADULT is empty while locked; APPS.ordinal + 1 is past the last page.
        for (p in listOf(-1, Mood.ADULT.ordinal, Mood.APPS.ordinal + 1, 99, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val s = received(p)
            assertEquals(layout.homePage, s.page, "page $p")
            assertEquals(5, s.rev) // still adopted: the state orders the same
        }
        assertEquals(Mood.APPS.ordinal, received(Mood.APPS.ordinal).page)
    }

    @Test
    fun focusIsResizedAndClamped() {
        val s = received(1, focus = listOf(-4, 99))
        assertEquals(layout.pages, s.focus.size)
        s.focus.forEachIndexed { i, f -> assertTrue(f in 0..maxOf(0, layout.cards[i] - 1)) }
    }

    @Test
    fun stateFromABuildWithMorePagesIsUsable() {
        val s = received(9, focus = List(10) { it })
        assertEquals(layout.pages, s.focus.size)
        val r = Nav.reduce(s, Press(0, 1, Key.LEFT, 0, 2_000), layout, writer = 0)
        assertTrue(r.state.page in layout.shown)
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
    fun aBarFocusWithoutAMenuIsDropped() {
        val s = received(0) { it.copy(overlay = Overlay.SCENE, scene = "moon", menu = false, bar = true) }
        assertFalse(s.bar)
    }

    @Test
    fun adoptedStateIsClampedToo() {
        val node = RemoteNode(wall = 0, layout = layout)
        node.adopt(UiState(rev = 9, writer = 1, page = 42))
        assertEquals(layout.homePage, node.state.page)
    }
}
