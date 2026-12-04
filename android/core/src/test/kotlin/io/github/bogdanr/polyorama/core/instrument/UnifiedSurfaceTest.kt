package io.github.bogdanr.polyorama.core.instrument

import kotlin.test.*
import org.junit.Test

class UnifiedSurfaceTest {
    @Test fun commandLearningRequiresConfirmationAndModifierExitsOnRelease() {
        var now=0L;var selected=1
        val events=ArrayList<Pair<String,Map<String,String>>>()
        val c=InstrumentControllers({selected},{_,p->p.initial},{a,q->events+=a to q;if(a=="select")selected=q.getValue("part").toInt()},{now})
        c.connect("keyboard","Keyboard")
        c.trigger("keyboard","learn");c.midi("keyboard",0x90,24,100);c.midi("keyboard",0x90,108,100)
        assertTrue(events.isEmpty());assertEquals("confirm",c.snapshot().single()["trigger_stage"])
        c.trigger("keyboard","confirm");c.midi("keyboard",0x80,24,0);c.midi("keyboard",0x80,108,0)
        c.midi("keyboard",0x90,24,100);c.midi("keyboard",0x90,108,100);now=499;c.pump()
        assertEquals(false,c.snapshot().single()["command"])
        now=500;c.pump();assertEquals(true,c.snapshot().single()["command"]);assertFalse(events.any { it.first=="note" })
        c.midi("keyboard",0x90,60,100);assertEquals("select",events.last().first);assertEquals(2,selected)
        c.midi("keyboard",0x80,108,0);assertEquals(false,c.snapshot().single()["command"])
        c.midi("keyboard",0x90,62,100);assertEquals("note",events.last().first)
        val restored=InstrumentControllers({0},{_,p->p.initial},{_,_->},{now});restored.restore(c.profiles());restored.connect("keyboard","Keyboard")
        assertEquals(listOf(24,108),restored.snapshot().single()["trigger"])
    }
    @Test fun learnedButtonsAreConsumedAndFireOncePerPress() {
        val actions=ArrayList<String>()
        val c=InstrumentControllers({1},{_,p->p.initial},{a,_->actions+=a},{0L});c.connect("pads","Pads")
        c.learnAction("pads","record");c.midi("pads",0x99,50,127);assertTrue(actions.isEmpty())
        c.midi("pads",0x89,50,0);c.midi("pads",0x99,50,127);c.midi("pads",0x99,50,127)
        assertEquals(listOf("record"),actions)
        c.midi("pads",0x89,50,0);c.midi("pads",0x99,50,127);assertEquals(listOf("record","record"),actions)
    }
    @Test fun selectedPartIsSharedButHeldNoteRetainsItsOriginalPart() {
        val events=ArrayList<MusicalEvent>()
        val output=object:PortableInstrument.Output { override fun configure(session:Session){};override fun event(event:MusicalEvent,live:Boolean){events+=event};override fun release(atMs:Long){} }
        val model=PortableInstrument(Session(),output)
        model.command("select",mapOf("source" to "phone","part" to "1"),0)
        model.command("note",mapOf("source" to "keys","pitch" to "60","velocity" to ".8"),1)
        model.command("select",mapOf("source" to "wall","part" to "2"),2)
        model.command("note",mapOf("source" to "keys","pitch" to "60","velocity" to "0"),3)
        model.command("note",mapOf("source" to "keys","pitch" to "64"),4)
        assertEquals(listOf(1,1,2),events.map { it.part })
    }
    @Test fun modifierKnobBankAndTransportAreIndependentOfMusicalNotes() {
        val actions=ArrayList<Pair<String,Map<String,String>>>()
        val c=InstrumentControllers({1},{_,_->.5},{a,q->actions+=a to q},{0L});c.connect("pad","SMC PAD")
        assertEquals(1,c.snapshot().single()["part"],"an SMC-PAD follows the selected part (SMC-PAD plan PD0: no pin to drums)")
        c.learnAction("pad","modifier");c.midi("pad",0xb0,30,127);c.midi("pad",0xb0,30,0)
        c.midi("pad",0xb0,30,127);c.learn("pad",Parameter.REVERB);c.midi("pad",0xb0,20,64)
        assertEquals("reverb",actions.last().second["parameter"])
        c.midi("pad",0xb0,30,0);val count=actions.size;c.midi("pad",0xb0,20,80);assertEquals(count,actions.size)
        c.midi("pad",0xfa,0,0);assertEquals("start",actions.last().first)
        c.midi("pad",0xfc,0,0);assertEquals("stop",actions.last().first)
        val restored=InstrumentControllers({1},{_,_->.5},{_,_->},{0L});restored.restore(c.profiles());restored.connect("pad","SMC PAD");assertEquals(c.profiles(),restored.profiles())
    }
    @Test fun legacyImportKeepsOriginalsAndDoesNotOverwriteLaterEdits() {
        val root=java.nio.file.Files.createTempDirectory("unified-migration-").toFile()
        try {
            val old=java.io.File(root,"instrument").apply { mkdirs() };val file=java.io.File(old,"take-123.json")
            val original=Session(name="Saved music");file.writeText(original.encode())
            val library=PreviewLibrary(java.io.File(root,"new"));assertEquals(1,library.importLegacy(old))
            val entry=library.list().single();assertEquals(original,library.load(entry.id));assertEquals(original.encode(),file.readText())
            library.save(original.copy(name="Later edit"),entry.id);assertEquals(0,library.importLegacy(old));assertEquals("Later edit",library.load(entry.id).name)
            library.recover(original,null);PreviewLibrary(java.io.File(root,"new"));assertTrue(java.io.File(root,"new/pre-unified-recovery.json").exists())
        } finally { root.deleteRecursively() }
    }
    @Test fun transportFramingIsOptInAndDoesNotBreakRunningStatus() {
        val messages=ArrayList<Triple<Int,Int,Int>>();val bytes=byteArrayOf(0x90.toByte(),60,100,0xfa.toByte(),62,90,0xfc.toByte())
        io.github.bogdanr.polyorama.core.midi.MidiFrames(transport=true).feed(bytes,0,bytes.size) { a,b,c -> messages+=Triple(a,b,c) }
        assertEquals(listOf(0x90,0xfa,0x90,0xfc),messages.map { it.first });assertEquals(62,messages[2].second)
    }

    @Test fun migratedControllerProfilePreservesAssignmentsAndOriginalRecord() {
        val old=mapOf("part" to 2,"cc" to mapOf("20" to "reverb"),"trigger" to listOf(24,108))
        val c=InstrumentControllers({0},{_,_->.5},{_,_->},{0L});c.restore(mapOf("old-device:17" to old))
        c.migrate("stable-device","old-device");c.connect("stable-device","Keyboard")
        assertEquals(2,c.snapshot().single()["part"]);assertEquals(listOf(24,108),c.snapshot().single()["trigger"])
        assertEquals(old,c.profiles()["old-device:17"])
    }

    @Test fun denseFractionalNotesRoundTripWithoutReencodingTheSession() {
        val notes=(0 until 512).map { Note(it*3,2,36+it%60,(it%126+1)/127.0) }
        val song=Session(patterns=List(8) { Pattern(8,List(4) { Clip(notes) }) })
        val encoded=PreviewSong.encode(song);assertEquals(song,PreviewSong.decode(encoded))
        val values=List(1024) { listOf(.12345678912345678,.9,1.0/127) }
        val json=io.github.bogdanr.polyorama.core.mood.MiniJson.write(values)
        assertEquals(values,io.github.bogdanr.polyorama.core.mood.MiniJson.parse(json))
    }

    @Test fun catalogueMetadataDoesNotEagerlyLoadTheSongNotes() {
        val root=java.nio.file.Files.createTempDirectory("demo-index-").toFile()
        try {
            val folder=java.io.File(root,"demos").apply { mkdirs() };val file=java.io.File(folder,"midi-test.json")
            val first=Session(name="Indexed demo");file.writeText(PreviewSong.encode(first))
            java.io.File(folder,"midi-test.meta.json").writeText(io.github.bogdanr.polyorama.core.mood.MiniJson.write(mapOf("title" to first.name,"bpm" to first.bpm,"bars" to 2,"source_size" to file.length())))
            val library=PreviewLibrary(root);assertEquals("Indexed demo",library.demos().single()["title"])
            val changed=first.copy(bpm=125);file.writeText(PreviewSong.encode(changed))
            assertEquals(changed,library.starter("midi-test"))
        } finally { root.deleteRecursively() }
    }

}
