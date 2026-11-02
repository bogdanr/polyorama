package io.github.bogdanr.polyorama.core.instrument

import java.nio.file.Files
import java.io.File
import kotlin.test.*
import org.junit.Test

class SoundResetTest {
    private val origin=PreviewSong.starter("french_house")
    private fun changed():Session=origin.copy(name="My edit",bpm=99,grid=0,
        parts=origin.parts.map { it.copy(patch=7,muted=true,solo=true,unit="wall",parameters=mapOf(Parameter.CUTOFF to .1,Parameter.AZIMUTH to .9),voice=VoiceSettings(VoiceMode.MONO,600),bypassedEffects=setOf(InstrumentEffect.REVERB)) },
        patterns=origin.patterns.map { p ->p.copy(bars=1,clips=p.clips.map { it.copy(notes=listOf(Note(12,24,80)),mutedBars=setOf(0),motions=listOf(Motion(0,Parameter.CUTOFF,.1),Motion(24,Parameter.AZIMUTH,.9))) }) })
    @Test fun partResetKeepsMusicPerformanceAndSpatialRouting() {
        val current=changed();val reset=SoundReset.restore(current,SoundReset.capture(origin),1)
        assertEquals(current.copy(parts=reset.parts,patterns=reset.patterns),reset)
        current.parts.indices.forEach { i ->
            val p=reset.parts[i]
            if(i!=1)assertEquals(current.parts[i],p)
            else {
                assertEquals(origin.parts[i].patch,p.patch);assertEquals(origin.parts[i].voice,p.voice)
                assertEquals(origin.parts[i].bypassedEffects,p.bypassedEffects)
                assertEquals(origin.parts[i].parameters.filterKeys { it!=Parameter.AZIMUTH },p.parameters.filterKeys { it!=Parameter.AZIMUTH })
                assertTrue(p.muted && p.solo);assertEquals("wall",p.unit);assertEquals(.9,p.value(Parameter.AZIMUTH))
            }
        }
        reset.patterns.forEachIndexed { pi,p ->p.clips.forEachIndexed { ci,c ->
            val old=current.patterns[pi].clips[ci]
            assertEquals(old.notes,c.notes);assertEquals(old.mutedBars,c.mutedBars)
            assertEquals(old.motions.filter { it.parameter==Parameter.AZIMUTH },c.motions.filter { it.parameter==Parameter.AZIMUTH })
            if(ci==1)assertEquals(origin.patterns[pi].clips[ci].motions.filter { it.parameter!=Parameter.AZIMUTH && it.tick<p.ticks },c.motions.filter { it.parameter!=Parameter.AZIMUTH })
            else assertEquals(old,c)
        } }
    }
    @Test fun masterIsOneUndoTransactionAndDoesNotStopPlayback() {
        val invalidations=mutableListOf<Set<Int>>()
        val out=object:PortableInstrument.Output {
            override fun configure(session:Session) {}
            override fun event(event:MusicalEvent,live:Boolean) {}
            override fun release(atMs:Long) {}
            override fun invalidate(parts:Set<Int>) { invalidations+=parts }
        }
        val current=changed();val model=PortableInstrument(current,out,origin)
        model.command("play",emptyMap(),1000)
        model.command("reset_sound",mapOf("scope" to "all"),1200)
        val reset=model.session
        assertEquals(SoundReset.restore(current,SoundReset.capture(origin),null),reset)
        assertEquals(setOf(0,1,2,3),invalidations.last());assertTrue(model.timeline.running)
        model.command("undo",emptyMap(),1250);assertEquals(current,model.session)
        model.command("redo",emptyMap(),1300);assertEquals(reset,model.session)
        val revision=model.revision
        model.command("reset_sound",mapOf("scope" to "all"),1400);assertEquals(revision,model.revision)
        assertFailsWith<IllegalArgumentException> { model.command("reset_sound",mapOf("scope" to "notes"),1500) }
        model.replace(Session(),1600);assertEquals(SoundReset.capture(Session()),model.soundOrigin)
    }
    @Test fun recoveryKeepsLoadedOriginEvenAfterSavingEdits() {
        val dir=Files.createTempDirectory("sound-reset").toFile()
        try {
            val lib=PreviewLibrary(dir);val current=changed();val id=lib.save(current)
            lib.recover(current,id,origin)
            val recovered=PreviewLibrary(dir).recover()!!
            assertEquals(current,recovered.session);assertEquals(id,recovered.id)
            assertEquals(SoundReset.capture(origin),recovered.origin)
            assertEquals(SoundReset.capture(origin),SoundReset.recover(current,lib.load(id),recovered.origin))
            assertEquals(current,lib.load(id))
            assertTrue(recovered.origin!!.patterns.all { it.clips.all { c ->c.notes.isEmpty() && c.mutedBars.isEmpty() } })
        } finally { dir.deleteRecursively() }
    }
    @Test fun olderOrMalformedOriginNeverDiscardsMusic() {
        val dir=Files.createTempDirectory("sound-reset").toFile()
        try {
            val lib=PreviewLibrary(dir);val current=changed();lib.recover(current,null)
            val file=File(dir,"recovery.json")
            file.writeText(file.readText().replace("\"reset_origin\":null","\"reset_origin\":{\"invalid\":true}"))
            val recovered=lib.recover()!!
            assertEquals(current,recovered.session);assertNull(recovered.origin)
            assertEquals(SoundReset.capture(Session()),SoundReset.recover(current,null,null))
            assertEquals(SoundReset.capture(origin),SoundReset.recover(origin,null,null))
            assertEquals(SoundReset.capture(current),SoundReset.recover(current,current,null))
        } finally { dir.deleteRecursively() }
    }
}
