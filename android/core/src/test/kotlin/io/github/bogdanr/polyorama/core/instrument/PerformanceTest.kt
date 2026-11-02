package io.github.bogdanr.polyorama.core.instrument

import kotlin.test.*
import org.junit.Test

class PerformanceTest {
    private class Output:PortableInstrument.Output {
        val events=ArrayList<MusicalEvent>()
        override fun configure(session:Session) {}
        override fun event(event:MusicalEvent,live:Boolean) { events+=event }
        override fun invalidate(parts:Set<Int>) {}
        override fun release(atMs:Long) {}
    }
    private fun song()=Session(bpm=120,patterns=List(8) { Pattern(2,List(4) { Clip(listOf(Note(0,600,60),Note(384,24,64)),listOf(Motion(384,Parameter.CUTOFF,.8))) }) })
    @Test fun barMaskIsPreviewOnlyAndOldDocumentsRemainReadable() {
        val s=song();val next=s.copy(patterns=s.patterns.map { p -> p.copy(clips=p.clips.map { it.copy(mutedBars=setOf(1)) }) })
        assertEquals(s.encode(),next.encode());assertEquals(next,PreviewSong.decode(PreviewSong.encode(next)))
        val old=PreviewSong.json(s).minus("muted_bars")+("version" to 1)
        assertEquals(s,PreviewSong.decode(io.github.bogdanr.polyorama.core.mood.MiniJson.write(old)))
    }
    @Test fun switchingWaitsForNextBarAndSecondPressCancelsWithoutStopping() {
        val m=PortableInstrument(song(),Output());m.command("play",emptyMap(),0)
        m.command("bar_mute",mapOf("bar" to "1"),1900)
        assertFalse(m.timeline.barMuted(m.session,0,0,1,2179));assertTrue(m.timeline.barMuted(m.session,0,0,1,2180))
        m.command("bar_mute",mapOf("bar" to "1"),2000)
        assertFalse(m.timeline.barMuted(m.session,0,0,1,2180));assertTrue(m.timeline.running)
    }
    @Test fun mutedBarReleasesOnlySequencerAndSuppressesItsNotesAndAutomation() {
        val s=song().copy(patterns=song().patterns.map { p -> p.copy(clips=p.clips.map { it.copy(mutedBars=setOf(1)) }) })
        val t=Timeline();t.start(0);val events=t.events(s,0,3999)
        assertTrue(events.any { it.atMs==2000L && it.pitch==-2 })
        assertFalse(events.any { it.pitch==64 && it.velocity>0 || it.parameter!=null })
        val wires=ArrayList<String>();val v=InstrumentVoices { w,_ -> wires+=w };v.configure(s);v.note(0,60,.8);v.note(0,64,.8,live=true);wires.clear();v.release(0,live=false)
        assertTrue(wires.any { it.startsWith("i20") });assertFalse(wires.any { it.startsWith("i24") })
    }
    @Test fun barUndoDoesNotStopPlaybackOrDiscardLiveKeys() {
        val out=Output();val m=PortableInstrument(song(),out);m.command("play",emptyMap(),0)
        m.command("note",mapOf("pitch" to "72"),500);m.command("bar_mute",mapOf("bar" to "1"),600);out.events.clear()
        m.command("undo",emptyMap(),700);assertTrue(m.timeline.running);assertFalse(out.events.any { it.pitch==72 && it.velocity==0.0 })
        assertTrue(m.session.patterns[0].clips[0].mutedBars.isEmpty())
    }
    @Test fun followerUsesHostsBoundaryInsteadOfDelayingAnotherBar() {
        val s=song();val host=PortableInstrument(s,Output());host.command("play",emptyMap(),0);host.command("bar_mute",mapOf("bar" to "1"),2100)
        val follower=Timeline();follower.start(180);follower.restoreBarState(host.timeline.barState(host.session,2100),2150)
        assertFalse(follower.barMuted(host.session,0,0,1,2179));assertTrue(follower.barMuted(host.session,0,0,1,2180))
    }
    @Test fun unrelatedDisconnectedControllerProfilesSurviveSavingAnotherDevice() {
        val stored=mapOf("pads" to mapOf("part" to 0,"cc" to mapOf("20" to "drive")))
        val c=InstrumentControllers({1},{_,p->p.initial},{_,_->},{1L});c.restore(stored);c.connect("keys","Keys");c.assign("keys",2)
        assertEquals(stored["pads"],c.profiles()["pads"])
    }
    @Test fun pairedPhoneCanUsePreviewButNotAdministration() {
        val p=io.github.bogdanr.polyorama.core.api.PhonePolicy
        assertTrue(p.may("GET","/api/instrument/preview/capabilities"))
        assertTrue(p.may("GET","/api/instrument/preview"));assertTrue(p.may("POST","/api/instrument/preview"))
        assertFalse(p.may("POST","/api/admin/remove"))
    }
    @Test fun undoFinalizesHeldRecordingBeforeRestoringHistory() {
        val m=PortableInstrument(Session(bpm=120),Output())
        m.command("parameter",mapOf("parameter" to "drive","value" to ".7"),0)
        m.command("record",emptyMap(),100);m.command("note",mapOf("pitch" to "60"),2200)
        m.command("undo",emptyMap(),2500)
        assertTrue(m.session.patterns[0].clips[0].notes.isEmpty())
        assertEquals(.7,m.session.parts[0].value(Parameter.DRIVE))
    }
    @Test fun stopAppliesDesiredMaskAndClearRetainsIt() {
        val m=PortableInstrument(song(),Output());m.command("play",emptyMap(),0);m.command("bar_mute",mapOf("bar" to "1"),500);m.command("stop",emptyMap(),600)
        assertTrue(m.timeline.barMuted(m.session,0,0,1,600));m.command("clear",mapOf("scope" to "part"),700)
        assertEquals(setOf(1),m.session.patterns[0].clips[0].mutedBars)
    }
    @Test fun keyboardNotesAreImmediateSustainAndPartChangesKeepOriginalOwner() {
        var selected=1;val actions=ArrayList<Pair<String,Map<String,String>>>()
        val c=InstrumentControllers({selected},{_,p -> p.initial},{a,q -> actions+=a to q},{1L})
        c.connect("keyboard","Keyboard");c.midi("keyboard",0x90,60,100);assertEquals("1",actions.last().second["part"])
        c.midi("keyboard",0xb0,64,127);selected=2;c.focusChanged();c.midi("keyboard",0x80,60,0)
        assertEquals(1,actions.size);c.midi("keyboard",0xb0,64,0)
        assertEquals("1",actions.last().second["part"]);assertEquals("0.0",actions.last().second["velocity"])
        c.assign("keyboard",0);c.midi("keyboard",0x91,64,100);assertEquals("0",actions.last().second["part"])
        c.disconnect("keyboard");assertEquals("keyboard/c1",actions.last().second["source"])
    }
    @Test fun channelOwnershipIsIndependentAndAllNotesOffWorks() {
        val actions=ArrayList<Map<String,String>>();val c=InstrumentControllers({1},{_,p->p.initial},{_,q->actions+=q},{1L});c.connect("keys","Keys")
        c.midi("keys",0x90,60,100);c.midi("keys",0x91,60,100);c.midi("keys",0xb0,123,0)
        assertEquals("keys/c0",actions.last()["source"]);assertEquals("0.0",actions.last()["velocity"])
        c.disconnect("keys");assertEquals("keys/c1",actions.last()["source"])
    }
    @Test fun ccLearnRetainsMusicalKeysAndPickupPreventsJumps() {
        val actions=ArrayList<Pair<String,Map<String,String>>>();val c=InstrumentControllers({1},{_,_->.5},{a,q->actions+=a to q},{1L});c.connect("keys","Keys")
        c.learn("keys",Parameter.REVERB);c.midi("keys",0x90,60,100);assertEquals("note",actions.last().first)
        c.midi("keys",0xb0,20,0);assertEquals(1,actions.size);c.midi("keys",0xb0,20,70)
        assertEquals("parameter",actions.last().first);assertEquals("reverb",actions.last().second["parameter"])
        val restored=InstrumentControllers({0},{_,_->.5},{_,_->},{1L});restored.restore(c.profiles());restored.connect("keys","Keys")
        assertEquals(c.profiles(),restored.profiles())
    }
}
