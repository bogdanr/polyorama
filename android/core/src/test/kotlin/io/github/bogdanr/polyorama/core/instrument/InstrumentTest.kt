package io.github.bogdanr.polyorama.core.instrument

import kotlin.test.*
import org.junit.Test

class InstrumentTest {
    private fun music(note: Note = Note(0, 48, 60)) = Session().let { s ->
        s.copy(patterns = s.patterns.toMutableList().also { it[0] = Pattern(clips = listOf(Clip(listOf(note)), Clip(), Clip(), Clip())) })
    }
    @Test fun savedMusicRoundTripsWithoutChangingRawTiming() {
        val s = music(Note(17, 73, 64, .72))
        assertEquals(s, Session.decode(s.encode()))
        assertEquals(24, s.noteTick(s.patterns[0].clips[0].notes[0], 0))
        assertEquals(17, s.copy(grid = 0).noteTick(s.patterns[0].clips[0].notes[0], 0))
    }
    @Test fun malformedMusicIsRejectedBeforeItReachesTheEngine() {
        assertFails { Session.decode(music().encode().replace("\"bpm\":110", "\"bpm\":0")) }
        assertFails { Session.decode(music().encode().replace("\"version\":1", "\"version\":99")) }
        assertFails { Note(0, 1, 128) }
        assertFails { Part(0, parameters = mapOf(Parameter.CUTOFF to Double.NaN)) }
    }
    @Test fun adjacentWindowsPlayEveryAttackAndReleaseExactlyOnce() {
        val t = Timeline(); t.start(1000)
        val s = music().copy(bpm = 120)
        val one = t.events(s, 1000, 6000)
        val many = (1000L until 6000L step 25).flatMap { t.events(s, it, it + 25) }
        assertEquals(one, many)
        assertEquals(listOf(1000L, 1250L, 5000L, 5250L), one.map { it.atMs })
    }
    @Test fun patternChangesAtBarBoundaryAndReleasesOldVoicesFirst() {
        val t = Timeline(); t.start(1000); t.request(1, 1200, 120)
        assertEquals(3000L, t.switchMs)
        val ev = t.events(music().copy(bpm = 120), 2900, 3100)
        assertEquals(4, ev.count { it.pitch == -2 && it.atMs == 3000L })
        t.settle(3000); assertEquals(1, t.pattern); assertEquals(3000L, t.startMs)
    }
    @Test fun undoRedoRestoresWholeEditsAndNewEditsInvalidateRedo() {
        val h = SessionHistory(); h.edit { it.copy(bpm = 120) }; h.edit { it.copy(grid = 0) }
        assertTrue(h.undo()); assertEquals(24, h.session.grid)
        assertTrue(h.redo()); assertEquals(0, h.session.grid)
        h.undo(); h.edit { it.copy(name = "Take") }; assertFalse(h.redo())
    }
    @Test fun pickupPreventsSavedValuesJumpingAndCanBeRearmed() {
        val p = Pickup(); assertNull(p.accept(.1, .7)); assertNull(p.accept(.3, .7))
        assertEquals(.8, p.accept(.8, .7)); p.reset(); assertNull(p.accept(.1, .8))
        assertEquals(.85, p.accept(.05, .8, true)!!, .00001)
    }
    @Test fun dwellCancelsAndOnlyFiresOncePerVisit() {
        val d = Dwell(1000); assertNull(d.update(2, 0)); assertNull(d.update(-1, 800))
        assertNull(d.update(2, 1000)); assertEquals(2, d.update(2, 2000)); assertNull(d.update(2, 3000))
    }
    @Test fun mutingDoesNotLoseTheReleaseOfAnAlreadyPlayingNote() {
        val t=Timeline(); t.start(1000)
        val s=music().copy(bpm=120)
        val muted=s.copy(parts=s.parts.toMutableList().also { it[0]=it[0].copy(muted=true) })
        val events=t.events(muted,1000,1300)
        assertEquals(1,events.size); assertEquals(0.0,events[0].velocity); assertEquals(1250L,events[0].atMs)
    }
    @Test fun aRestartedHostCanResetCountersButLateOldPacketsAreRejected() {
        val order=SnapshotOrder()
        assertTrue(order.accept("first",1000,500))
        assertFalse(order.accept("first",1000,499))
        assertTrue(order.accept("restarted",2000,0))
        assertFalse(order.accept("first",1000,501))
    }
    @Test fun aContinuousControlGestureUndoesAsOneEdit() {
        val h=SessionHistory()
        h.edit("cutoff:gesture1") { it.copy(bpm=120) }
        h.edit("cutoff:gesture1") { it.copy(bpm=130) }
        h.undo(); assertEquals(110,h.session.bpm)
        h.redo(); assertEquals(130,h.session.bpm)
    }
    @Test fun packedSnapshotsRoundTripAndRejectOversizedExpansion() {
        val text=music().encode(); assertEquals(text,PackedSnapshot.decode(PackedSnapshot.encode(text)))
        assertFails { PackedSnapshot.decode(PackedSnapshot.encode("x".repeat(2_000_001))) }
    }
    @Test fun releaseRetainsItsOriginalRouteTimeWhenSpatialAutomationMoves() {
        val t=Timeline(); t.start(1000)
        val notes=t.events(music().copy(bpm=120),1000,1300).filter { it.pitch>=0 }
        assertEquals(notes[0].atMs,notes[1].onsetMs)
        assertEquals(0,notes[1].pattern)
    }
    @Test fun keyboardCommandIsHeldModifierWithImmediateExit() {
        val s = Surface("keys"); s.down += listOf(36, 84)
        assertFalse(s.updateTrigger(0)); assertTrue(s.updateTrigger(1000)); assertTrue(s.command)
        assertFalse(s.updateTrigger(2000)); s.down.clear(); assertTrue(s.updateTrigger(2100));assertFalse(s.command)
        s.down += listOf(36, 84); s.updateTrigger(2200); assertTrue(s.updateTrigger(2700)); assertTrue(s.command)
    }
}
