package io.github.bogdanr.polyorama.core.instrument

import org.junit.Test
import kotlin.test.*

class LightStateTest {
    @Test fun pinFollowsSelectionUntilFixed() {
        val s=LightState();assertEquals(2,s.part(2))
        val pin=s.command(mapOf("pinned" to "1","mode" to "explore"));assertEquals(1,pin.part(3))
        assertEquals(pin,LightState.read(pin.json()))
        assertEquals(3,pin.command(mapOf("pinned" to "-1")).part(3))
    }
    @Test fun badControlsAreRejectedAndOldSnapshotsRemainReadable() {
        assertFailsWith<IllegalArgumentException> { LightState().command(mapOf("mode" to "wrong")) }
        assertFailsWith<IllegalArgumentException> { LightState().command(mapOf("pinned" to "4")) }
        assertFailsWith<IllegalArgumentException> { LightState().command(mapOf("screen" to "yes")) }
        assertEquals(LightState(),LightState.read(null))
    }
    @Test fun visualCommandsDoNotTouchMusicUndoOrTransport() {
        var calls=0
        val model=PortableInstrument(output=object:PortableInstrument.Output {
            override fun configure(session:Session) { calls++ }
            override fun event(event:MusicalEvent,live:Boolean) { calls++ }
            override fun release(atMs:Long) { calls++ }
        })
        val music=model.session.encode();val revision=model.revision;val initialCalls=calls
        model.command("visual_control",mapOf("mode" to "explore","screen" to "1","pinned" to "2"),1000)
        model.command("visual_toggle",emptyMap(),1001)
        assertEquals(music,model.session.encode());assertEquals(revision,model.revision)
        assertEquals(initialCalls,calls);assertFalse(model.timeline.running)
        assertFalse(model.snapshot(1002)["can_undo"] as Boolean)
        assertEquals(false,model.light.screen)
    }
    @Test fun allWallCountsHaveContiguousUniqueSegments() {
        for(n in 1..10) {
            val ranges=(0 until n).map { LightLayout.segment(it,n) }
            assertEquals(0.0,ranges.first().first())
            ranges.forEach { assertTrue(it[1]>it[0]) }
            ranges.zipWithNext().forEach { (a,b)->assertEquals(a[1],b[0],1e-9) }
            assertTrue(ranges.last()[1]>=1.0)
        }
    }
}
