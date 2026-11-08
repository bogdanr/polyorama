package io.github.bogdanr.polyorama.core.instrument
import kotlin.test.*
import org.junit.Test
class WorkflowTest {
 private fun song()=Session(bpm=120,patterns=List(8){Pattern(4,List(4){part->Clip((0..3).map { Note(it*BAR,24,60+it+part*4) })})})
 @Test fun exclusiveSoloTransfersAndRestoresMutes(){
  val base=song().copy(parts=song().parts.mapIndexed { i,p->p.copy(muted=i==2) })
  val bass=base.toggleSolo(1);assertEquals(listOf(1),(0..3).filter { bass.audible(it) })
  val lead=bass.toggleSolo(2);assertEquals(listOf(2),(0..3).filter { lead.audible(it) });assertTrue(lead.parts[2].muted)
  assertEquals(base,lead.toggleSolo(2))
  val legacy=base.copy(parts=base.parts.map { it.copy(solo=true) });assertEquals(listOf(1),(0..3).filter { legacy.toggleSolo(1).audible(it) })
 }
 @Test fun selectedBarsReallyWrapWithNoNotesFromOutsideRange(){
  val s=song();val t=Timeline();t.requestLoop(1,3,0,s.bpm);t.start(1000)
  val events=t.events(s,1000,9100);assertEquals(listOf(61,62,61,62,61),events.filter { it.part==0&&it.velocity>0 }.map { it.pitch })
  assertEquals(listOf(1000L,3000L,5000L,7000L,9000L),events.filter { it.part==0&&it.velocity>0 }.map { it.atMs })
  assertEquals(t.events(s,1000,5000)+t.events(s,5000,9100),events)
  assertEquals(384.0,t.position(s,5000))
 }
 @Test fun rangeChangesAtNextBarAndReplicatesItsExactBoundary(){
  val s=song();val t=Timeline();t.start(1000);t.requestLoop(2,3,1500,s.bpm)
  assertEquals(3000L,t.loopState()["at_ms"])
  val events=t.events(s,1000,7100).filter { it.part==0&&it.velocity>0 };assertEquals(listOf(60,62,62,62),events.map { it.pitch })
  val follower=Timeline();follower.start(1000);follower.restoreLoop(t.loopState());assertEquals(t.events(s,1000,7100),follower.events(s,1000,7100))
  t.settle(3100);assertEquals(2,t.loopFrom);assertEquals(3,t.loopTo);assertEquals(3000L,t.startMs)
 }
 @Test fun cancellingPendingRangePreservesCurrentCycle(){
  val s=song();val t=Timeline();t.start(1000);t.requestLoop(2,3,1500,s.bpm);t.requestLoop(0,0,1600,s.bpm)
  assertNull(t.loopState()["pending_from"]);assertEquals(listOf(60,61),t.events(s,1000,3100).filter { it.part==0&&it.velocity>0 }.map { it.pitch })
 }
 @Test fun longNotesEndAtRangeWrapBeforeNewAttacks(){
  val s=song().copy(patterns=List(8){Pattern(4,listOf(Clip(listOf(Note(BAR,4*BAR,60))),Clip(),Clip(),Clip()))})
  val t=Timeline();t.requestLoop(1,2,0,120);t.start(0)
  val at=t.events(s,0,2100).filter { it.atMs==2000L&&it.part==0 }
  assertEquals(-2,at.first().pitch);assertTrue(at.any { it.pitch==60&&it.velocity==0.0 });assertTrue(at.last().velocity>0)
 }
 @Test fun liveKeysKeepTheirPartAndRecordAtLoopPosition(){
  val heard=mutableListOf<Pair<MusicalEvent,Boolean>>()
  val m=PortableInstrument(song(),object:PortableInstrument.Output { override fun configure(session:Session){};override fun release(atMs:Long){};override fun event(event:MusicalEvent,live:Boolean){heard+=event to live} })
  m.command("loop_range",mapOf("from" to "2","to" to "3"),0);m.command("play",emptyMap(),0)
  m.command("record",emptyMap(),200);m.command("note",mapOf("part" to "1","pitch" to "72"),300);m.pump(2200)
  assertTrue(heard.filter { it.first.pitch==-2 }.all { !it.second })
  m.command("select",mapOf("part" to "2"),2300);m.command("note",mapOf("pitch" to "72","velocity" to "0"),2400)
  assertEquals(1,heard.last { it.second }.first.part)
  assertTrue(m.session.patterns[0].clips[1].notes.any { it.pitch==72&&it.tick in 2*BAR until 3*BAR })
 }
 @Test fun oneUndoRemovesWholeRecordedTakeAndLeavesPlaybackRunning(){
  val s=song();val m=PortableInstrument(s,object:PortableInstrument.Output { override fun configure(session:Session){};override fun release(atMs:Long){};override fun event(event:MusicalEvent,live:Boolean){} })
  m.command("play",emptyMap(),0);m.command("record",emptyMap(),200)
  for((time,pitch) in listOf(300L to 72,600L to 74)){m.command("note",mapOf("part" to "1","pitch" to "$pitch"),time);m.command("note",mapOf("part" to "1","pitch" to "$pitch","velocity" to "0"),time+100)}
  m.command("record",emptyMap(),900);assertTrue(m.timeline.running);assertEquals(s.patterns[0].clips[1].notes.size+2,m.session.patterns[0].clips[1].notes.size)
  m.command("undo",emptyMap(),1000);assertEquals(s.patterns,m.session.patterns);assertTrue(m.timeline.running)
 }

}
