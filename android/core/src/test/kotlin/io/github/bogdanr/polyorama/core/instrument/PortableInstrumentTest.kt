package io.github.bogdanr.polyorama.core.instrument

import kotlin.test.*
import org.junit.Test

class PortableInstrumentTest {
    private class Sound:PortableInstrument.Output {
        val events=mutableListOf<Pair<MusicalEvent,Boolean>>()
        val releases=mutableListOf<Long>()
        override fun configure(session:Session) { }
        override fun event(event:MusicalEvent,live:Boolean) { events+=event to live }
        override fun release(atMs:Long) { releases+=atMs }
    }
    @Test fun localEditsSaveAndUndoWithoutAnyRoom() {
        val m=PortableInstrument(output=Sound())
        m.command("step",mapOf("tick" to "24","pitch" to "60","part" to "2"),1000)
        val saved=Session.decode(m.session.encode())
        assertEquals(Note(24,24,60),saved.patterns[0].clips[2].notes.single())
        m.command("undo",emptyMap(),1100)
        assertTrue(m.session.patterns[0].clips[2].notes.isEmpty())
        m.command("redo",emptyMap(),1200)
        assertEquals(saved,m.session)
        val restored=PortableInstrument(saved,Sound())
        assertFalse(restored.timeline.running)
        assertFalse(restored.recording)
        assertEquals(saved,restored.session)
    }
    @Test fun countInIsNotRecordedAndPerformanceKeepsRawTiming() {
        val m=PortableInstrument(Session(bpm=120),Sound())
        m.command("record",emptyMap(),1000)
        assertEquals(3000L,m.timeline.startMs)
        m.command("note",mapOf("pitch" to "60"),1200)
        m.command("note",mapOf("pitch" to "60","velocity" to "0"),1400)
        assertTrue(m.session.patterns[0].clips[0].notes.isEmpty())
        m.command("note",mapOf("pitch" to "62"),3090)
        m.command("note",mapOf("pitch" to "62","velocity" to "0"),3490)
        val note=m.session.patterns[0].clips[0].notes.single()
        assertEquals(17,note.tick);assertEquals(76,note.length)
        assertEquals(24,m.session.noteTick(note,0))
        assertEquals(17,m.session.copy(grid=0).noteTick(note,0))
    }
    @Test fun releasingOneSurfaceDoesNotCutOffAnother() {
        val out=Sound();val m=PortableInstrument(output=out)
        for(source in listOf("a","b"))m.command("note",mapOf("source" to source,"pitch" to "60"),1000)
        m.disconnect("a",1100)
        assertEquals(2,out.events.size)
        m.disconnect("b",1200)
        assertEquals(0.0,out.events.last().first.velocity)
    }
    @Test fun pumpSchedulesEveryAttackOnceAndStopReleasesLookahead() {
        val out=Sound();val m=PortableInstrument(output=out)
        m.command("step",mapOf("tick" to "0","pitch" to "60"),1000)
        m.command("play",emptyMap(),1000)
        for(t in 1000L..1500L step 12)m.pump(t)
        assertEquals(1,out.events.count { !it.second && it.first.velocity>0 })
        m.stop(1500)
        assertFalse(m.timeline.running)
        assertEquals(listOf(1660L,1500L),out.releases.takeLast(2))
    }
    @Test fun movingParameterIsOneUndoAndMotionRemainsEditable() {
        val m=PortableInstrument(Session(bpm=120),Sound())
        m.command("record",emptyMap(),1000)
        for((time,value) in listOf(3100L to ".2",3150L to ".4",3200L to ".6"))m.command("parameter",mapOf("parameter" to "cutoff","value" to value),time)
        assertEquals(.6,m.session.parts[0].value(Parameter.CUTOFF))
        assertTrue(m.session.patterns[0].clips[0].motions.isNotEmpty())
        m.command("undo",emptyMap(),3300)
        assertEquals(.8,m.session.parts[0].value(Parameter.CUTOFF))
        assertTrue(m.session.patterns[0].clips[0].motions.isEmpty())
    }
    @Test fun listeningExamplesDoNotMutateSongAndDryWetNotesMatch() {
        val original=Session(name="Keep me")
        val dry=ListeningTests.session("dry",original,0);val wet=ListeningTests.session("wet",original,0)
        assertEquals(dry.patterns,wet.patterns)
        assertEquals(0.0,dry.parts[3].value(Parameter.REVERB))
        assertTrue(wet.parts[3].value(Parameter.REVERB)>0)
        assertEquals("Keep me",original.name)
        assertEquals(original,ListeningTests.session("session",original,0))
        assertFails { ListeningTests.session("unknown",original,0) }
    }
    @Test fun voicesKeepLiveAndSequencedNotesOnSeparateInstrumentBuses() {
        val wires=mutableListOf<Pair<String,Long>>()
        val v=InstrumentVoices { w,at ->wires+=w to at }
        v.configure(Session())
        assertTrue(wires.any { it.first.startsWith("i20iv1K258y4") })
        assertTrue(wires.any { it.first.startsWith("i24iv1K258y8") })
        wires.clear();v.note(2,60,.8,1234);v.note(2,62,.7,live=true)
        assertEquals("i22n60l0.80000Z" to 1234L,wires[0])
        assertEquals("i26n62l0.70000Z" to -1L,wires[1])
        v.release()
        assertTrue(wires.any { it.first=="i22n60l0Z" })
        assertTrue(wires.none { it.first.startsWith("S") || it.first.startsWith("V") })
    }
}
