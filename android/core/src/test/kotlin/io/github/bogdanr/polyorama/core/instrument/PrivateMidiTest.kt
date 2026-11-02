package io.github.bogdanr.polyorama.core.instrument

import java.io.File
import kotlin.test.*
import org.junit.Test
import org.junit.Assume.assumeTrue

/** Optional private-data bench. Only generic code and synthetic fixtures belong in the repo. */
class PrivateMidiTest {
    @Test fun exportEverySuppliedSectionThroughTheRealVoiceMapper() {
        val path=System.getenv("HY300_PRIVATE_MIDI_DIR")
        assumeTrue(path!=null)
        val files=File(path!!).listFiles().orEmpty().filter { it.name.startsWith("midi-") && it.extension=="json" }
        assertTrue(files.isNotEmpty())
        for(file in files) {
            val song=PreviewSong.decode(file.readText())
            assertEquals(0,song.grid)
            for((index,p) in song.patterns.withIndex()) {
                if(p.clips.all { it.notes.isEmpty() })continue
                val selected=song.copy(patterns=listOf(p)+song.patterns.drop(1))
                val wires=ArrayList<Pair<Long,String>>()
                val voices=InstrumentVoices { wire,at ->wires+=maxOf(0,at) to wire }
                voices.configure(selected)
                assertTrue(wires.any { "iv12K" in it.second })
                val timeline=Timeline();timeline.start(250)
                val end=250+p.ticks*60000L/(song.bpm*PPQ)
                for(e in timeline.events(selected,250,end)) {
                    if(e.parameter!=null)voices.apply(e.part,e.parameter!!,e.value,selected.parts[e.part],song.bpm,e.atMs)
                    else if(e.pitch==-2)voices.release(e.part,e.atMs,live=false)
                    else voices.note(e.part,e.pitch,e.velocity,e.atMs)
                }
                voices.release(atMs=end+20)
                val out=File(System.getenv("TMPDIR") ?: System.getProperty("java.io.tmpdir"))
                File(out,"${file.nameWithoutExtension}-$index.score").writeText(wires.sortedBy { it.first }.joinToString("\n") { "${it.first} ${it.second}" }+"\n")
            }
        }
    }
}
