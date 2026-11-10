package io.github.bogdanr.polyorama.core.instrument
import org.junit.Test
import org.junit.Assert.*
class SessionWireTest {
    @Test fun cachedSongWireRetainsNotesAcrossSoundEditsAndRefreshesEditedPatterns() {
        val song=Session(patterns=List(8) { Pattern(clips=listOf(Clip(notes=listOf(Note(0,24,60,.8))))+List(3){Clip()}) })
        val original=song.encode()
        val soundEdit=song.copy(bpm=120,parts=song.parts.mapIndexed { i,p -> if(i==1)p.withParameter(Parameter.CUTOFF,.2) else p })
        assertEquals(song.patterns,Session.decode(soundEdit.encode()).patterns)
        assertEquals(120,Session.decode(soundEdit.encode()).bpm)
        val pattern=soundEdit.patterns[0]
        val edited=soundEdit.copy(patterns=listOf(pattern.copy(clips=listOf(Clip(notes=listOf(Note(48,24,67,.5))))+pattern.clips.drop(1)))+soundEdit.patterns.drop(1))
        assertEquals(67,Session.decode(edited.encode()).patterns[0].clips[0].notes[0].pitch)
        assertEquals(original,song.encode())
    }
}
