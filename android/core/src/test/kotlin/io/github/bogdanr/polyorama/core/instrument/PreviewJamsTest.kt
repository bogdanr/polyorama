package io.github.bogdanr.polyorama.core.instrument

import java.io.File
import org.junit.Test
import kotlin.test.*

class PreviewJamsTest {
    @Test fun demosAreEditableBalancedArrangementsAndExportRealEngineScores() {
        for(entry in PreviewJams.catalogue()) {
            val id=entry.getValue("id") as String;val s=PreviewJams.create(id);val p=s.patterns[0]
            assertEquals(entry["bars"],p.bars);assertEquals(entry["bpm"],s.bpm)
            assertTrue(p.bars>=4);assertTrue(p.clips.take(3).all { it.notes.size>=12 })
            assertTrue(p.clips.all { c -> c.notes.all { it.tick+it.length<=p.ticks && it.velocity<=.8 } })
            assertEquals(s,PreviewSong.decode(PreviewSong.encode(s)))
            assertEquals(VoiceMode.MONO,s.parts[1].voice.mode)
            assertTrue(s.patterns.drop(1).all { it.clips.all { c -> c.notes.isEmpty() } })
            val wires=ArrayList<Pair<Long,String>>();val voices=InstrumentVoices { wire,at -> wires+=maxOf(0,at) to wire };voices.configure(s)
            val t=Timeline();t.start(250);val end=250+p.ticks*60000L/(s.bpm*PPQ)
            for(e in t.events(s,250,end)) {
                if(e.parameter!=null)voices.apply(e.part,e.parameter!!,e.value,s.parts[e.part],s.bpm,e.atMs)
                else if(e.pitch==-2)voices.release(e.part,e.atMs,live=false)
                else voices.note(e.part,e.pitch,e.velocity,e.atMs)
            }
            voices.release(atMs=end+20)
            val dir=File(System.getenv("TMPDIR") ?: System.getProperty("java.io.tmpdir"))
            File(dir,"instrument-demo-$id.score").writeText(wires.sortedBy { it.first }.joinToString("\n") { "${it.first} ${it.second}" }+"\n")
        }
    }
    @Test fun chordStudyLeavesLeadFreeAndRecognisablePublicDomainThemeIsPresent() {
        assertTrue(PreviewJams.create("lucky_chords").patterns[0].clips[3].notes.isEmpty())
        assertEquals(listOf(76,76,77,79,79,77,76,74),PreviewJams.create("joy_house").patterns[0].clips[3].notes.take(8).map { it.pitch })
        assertFails { PreviewJams.create("unknown") }
    }
    @Test fun replacingSongReturnsToItsFirstPattern() {
        val model=PortableInstrument(output=object:PortableInstrument.Output {
            override fun configure(session:Session){}
            override fun event(event:MusicalEvent,live:Boolean){}
            override fun release(atMs:Long){}
        })
        model.command("pattern",mapOf("pattern" to "7"),0)
        model.replace(PreviewSong.starter(),100)
        assertEquals(0,model.timeline.pattern);assertFalse(model.timeline.running)
    }
}
