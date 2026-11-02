package io.github.bogdanr.polyorama.core.instrument

import kotlin.test.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PreviewTest {
    @Test fun privateMidiDemosAreValidatedAndNeverMixedWithSavedSongs() {
        val dir=java.nio.file.Files.createTempDirectory("private-demos").toFile()
        try {
            val demos=java.io.File(dir,"demos").also { it.mkdirs() }
            val song=Session(name="Imported MIDI")
            java.io.File(demos,"midi-test.json").writeText(PreviewSong.encode(song))
            java.io.File(demos,"midi-broken.json").writeText("invalid")
            java.io.File(demos,"other.json").writeText(PreviewSong.encode(song))
            val lib=PreviewLibrary(dir)
            assertEquals(listOf("midi-test"),lib.demos().map { it["id"] })
            assertEquals(song,lib.starter("midi-test"));assertTrue(lib.list().isEmpty())
            assertFails { lib.starter("midi-../../outside") }
            assertEquals(PreviewSong.starter(),lib.starter("french_house"))
        }finally { dir.deleteRecursively() }
    }

    private class Output:PortableInstrument.Output {
        val events=mutableListOf<MusicalEvent>();val invalidated=mutableListOf<Set<Int>>()
        override fun configure(session:Session) { }
        override fun event(event:MusicalEvent,live:Boolean) { events+=event }
        override fun release(atMs:Long) { }
        override fun invalidate(parts:Set<Int>) { invalidated+=parts }
    }
    private fun song():Session {
        val s=Session()
        val clip=Clip(listOf(Note(0,48,48),Note(400,48,72)),listOf(Motion(12,Parameter.CUTOFF,.3),Motion(420,Parameter.CUTOFF,.7)))
        return s.copy(patterns=List(8) { Pattern(clips=List(4) { clip }) })
    }
    @Test fun clearBarsPreservesOtherPartsPatternsSoundsAndRawTiming() {
        val s=song();val result=SongEdits.clear(s,0,1,"bars",1,1)
        assertEquals(listOf(Note(0,48,48)),result.patterns[0].clips[1].notes)
        assertEquals(listOf(Motion(12,Parameter.CUTOFF,.3)),result.patterns[0].clips[1].motions)
        assertEquals(s.parts,result.parts)
        assertEquals(s.patterns[0].clips[2],result.patterns[0].clips[2])
        assertEquals(s.patterns[1],result.patterns[1])
    }
    @Test fun clearingMiddleBarSplitsSustainedNoteAndRetainsOutsideMotion() {
        val s=Session(patterns=List(8) { Pattern(bars=3,clips=listOf(Clip(listOf(Note(100,900,60)),listOf(Motion(100,Parameter.CUTOFF,.2),Motion(500,Parameter.CUTOFF,.5),Motion(900,Parameter.CUTOFF,.8))),Clip(),Clip(),Clip())) })
        val c=SongEdits.clear(s,0,0,"bars",1,1).patterns[0].clips[0]
        assertEquals(listOf(Note(100,284,60),Note(768,232,60)),c.notes)
        assertEquals(listOf(100,900),c.motions.map { it.tick })
    }
    @Test fun changingVoiceModeRestoresToneAfterRedefiningInstrument() {
        val wires=mutableListOf<String>();val v=InstrumentVoices { w,_ -> wires+=w }
        val s=Session();v.configure(s);wires.clear()
        v.configure(s.copy(parts=s.parts.mapIndexed { i,p -> if(i==1)p.copy(voice=VoiceSettings(VoiceMode.MONO)) else p }))
        assertTrue(wires.any { it.startsWith("i21iv1K") })
        assertTrue(wires.any { it.startsWith("i21v0A") })
        assertTrue(wires.any { it.startsWith("i21v0F") })
    }
    @Test fun eachClearScopeIsExplicitAndInvalidRangesAreRejected() {
        val s=song()
        assertTrue(SongEdits.clear(s,0,2,"part").patterns[0].clips[2].notes.isEmpty())
        assertTrue(SongEdits.clear(s,0,2,"part_all").patterns.all { it.clips[2]==Clip() })
        assertTrue(SongEdits.clear(s,0,2,"pattern").patterns[0].clips.all { it==Clip() })
        assertFails { SongEdits.clear(s,0,2,"bars",1,2) }
        assertFails { SongEdits.clear(s,0,2,"anything") }
    }
    @Test fun clearIsOneUndoIncludingAutomationAndInvalidatesStaleAudio() {
        val out=Output();val m=PortableInstrument(song(),out)
        m.command("clear",mapOf("scope" to "bars","from_bar" to "1","bars" to "1","part" to "2"),1000)
        assertEquals(setOf(2),out.invalidated.single())
        m.command("undo",emptyMap(),1001)
        assertEquals(song(),m.session)
        m.command("redo",emptyMap(),1002)
        assertEquals(1,m.session.patterns[0].clips[2].notes.size)
    }
    @Test fun erasingDuringCaptureCannotPutDeletedNotesBackOnRelease() {
        val m=PortableInstrument(Session(bpm=120),Output())
        m.command("record",emptyMap(),1000)
        m.command("note",mapOf("pitch" to "60"),3100)
        m.command("clear",mapOf("scope" to "part"),3200)
        m.command("note",mapOf("pitch" to "60","velocity" to "0"),3300)
        assertTrue(m.session.patterns[0].clips[0].notes.isEmpty())
    }
    @Test fun movingAndResizingNotesRetainsVelocityAndIsUndoable() {
        val m=PortableInstrument(song(),Output())
        m.command("edit_note",mapOf("part" to "1","index" to "0","tick" to "37","pitch" to "62","length" to "90"),1000)
        assertEquals(Note(37,90,62),m.session.patterns[0].clips[1].notes[0])
        m.command("undo",emptyMap(),1001);assertEquals(song(),m.session)
    }
    @Test fun groupDeletionIsOneUndo() {
        val m=PortableInstrument(song(),Output())
        m.command("delete_notes",mapOf("part" to "1","indices" to "0,1"),1000)
        assertTrue(m.session.patterns[0].clips[1].notes.isEmpty())
        m.command("undo",emptyMap(),1001);assertEquals(song(),m.session)
    }
    @Test fun legacySongCodecIsUnchangedAndPreviewSettingsRoundTripSeparately() {
        val s=song();val extended=s.copy(parts=s.parts.toMutableList().also { it[1]=it[1].copy(voice=VoiceSettings(VoiceMode.LEGATO,180),bypassedEffects=setOf(InstrumentEffect.DELAY)) })
        assertEquals(s.encode(),extended.encode())
        assertEquals(extended,PreviewSong.decode(PreviewSong.encode(extended)))
        assertEquals(s,PreviewSong.decode(s.encode()))
        assertFails { PreviewSong.decode(PreviewSong.encode(extended).replace("\"glide_ms\":180","\"glide_ms\":-1")) }
    }
    @Test fun voiceAndBypassEditsParticipateInMusicalUndoWithoutDestroyingWetValues() {
        val m=PortableInstrument(output=Output())
        m.command("parameter",mapOf("part" to "1","parameter" to "delay","value" to ".8"),1000)
        m.command("bypass",mapOf("part" to "1","effect" to "delay"),1001)
        assertEquals(.8,m.session.parts[1].value(Parameter.DELAY))
        m.command("voice",mapOf("part" to "1","mode" to "legato","glide_ms" to "180"),1002)
        m.command("undo",emptyMap(),1003);assertEquals(VoiceMode.POLY,m.session.parts[1].voice.mode)
        assertTrue(InstrumentEffect.DELAY in m.session.parts[1].bypassedEffects)
        m.command("undo",emptyMap(),1004);assertTrue(m.session.parts[1].bypassedEffects.isEmpty())
    }
    @Test fun monoLegatoUsesLastNoteAndReturnsToHeldNoteWithoutRetrigger() {
        val wires=mutableListOf<String>();val v=InstrumentVoices { wire,_ -> wires+=wire }
        v.configure(Session().let { it.copy(parts=it.parts.toMutableList().also { ps ->ps[1]=ps[1].copy(voice=VoiceSettings(VoiceMode.LEGATO,150)) }) })
        wires.clear();v.note(1,48,.8,live=true);v.note(1,55,.7,live=true);v.note(1,55,0.0,live=true);v.note(1,48,0.0,live=true)
        assertEquals(listOf("i25n55Z","i25n48Z"),wires.filter { it.matches(Regex("i25n[0-9]+Z")) })
        assertEquals(1,wires.count { it=="i25n48l0.80000Z" })
        assertEquals(1,wires.count { it=="i25l0Z" })
        assertTrue("i25m150Z" in wires)
    }
    @Test fun monoRetriggersWhileLegatoAndNonLastReleaseDoNot() {
        val wires=mutableListOf<String>();val v=InstrumentVoices { w,_ ->wires+=w }
        v.configure(Session().let { it.copy(parts=it.parts.toMutableList().also { ps ->ps[1]=ps[1].copy(voice=VoiceSettings(VoiceMode.MONO)) }) })
        wires.clear();v.note(1,48,.8,live=true);v.note(1,55,.7,live=true)
        assertEquals(2,wires.count { it.matches(Regex("i25n[0-9]+l.*")) && !it.endsWith("l0Z") })
        val count=wires.size;v.note(1,48,0.0,live=true);assertEquals(count,wires.size)
        v.release();assertTrue(wires.last().endsWith("l0Z"))
    }
    @Test fun previewFilesReopenAndRecoveryNeverTouchesStableDirectory() {
        val root=File(System.getenv("TMPDIR") ?: error("TMPDIR must point to DATA"))
        val dir=Files.createTempDirectory(root.toPath(),"instrument-files-").toFile()
        try {
            val stable=File(dir,"instrument").apply { mkdirs() };val original=File(stable,"current.json").apply { writeText("keep me") }
            val library=PreviewLibrary(File(dir,"instrument-preview"));val s=song().copy(name="First light")
            val id=library.save(s);library.recover(s,id)
            assertEquals(s,library.load(id));assertEquals(s,library.recover()!!.session)
            assertEquals(id,library.list().single().id)
            val changed=s.copy(name="After rain");library.save(changed,id)
            assertEquals(1,library.list().size);assertEquals(changed,library.load(id))
            library.save(changed);assertEquals(2,library.list().size)
            assertEquals("keep me",original.readText())
            assertFails { library.load("../instrument/current") }
            val recovery=File(dir,"instrument-preview/recovery.json");recovery.writeText("broken")
            assertFails { library.recover() }
            assertTrue(recovery.parentFile.listFiles()!!.any { it.name.startsWith("recovery-unreadable-") && it.readText()=="broken" })
        } finally { dir.deleteRecursively() }
    }
}
