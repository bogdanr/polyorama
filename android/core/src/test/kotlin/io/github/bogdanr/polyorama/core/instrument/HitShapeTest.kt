package io.github.bogdanr.polyorama.core.instrument
import kotlin.test.*
import org.junit.Test
class HitShapeTest {
 @Test fun originalSongsStayOriginalAndOnlyDrumEditsOptIntoShaping() {
  val original=Session();val loaded=PreviewSong.decode(PreviewSong.encode(original))
  assertFalse(loaded.parts[0].voice.hitShape);assertFalse(loaded.parts[0].voice.hitFilter)
  assertFalse(original.parts[0].withParameter(Parameter.LEVEL,.2).voice.hitShape)
  val shape=original.parts[0].withParameter(Parameter.ATTACK,.3).withParameter(Parameter.CUTOFF,.4)
  assertTrue(shape.voice.hitShape);assertTrue(shape.voice.hitFilter)
  val changed=original.copy(parts=original.parts.toMutableList().also { it[0]=shape })
  assertEquals(changed,PreviewSong.decode(PreviewSong.encode(changed)))
 }
 @Test fun drumSoundEditsUndoAndRestoreOriginalWithoutChangingNotes() {
  val m=PortableInstrument(Session(),object:PortableInstrument.Output { override fun configure(session:Session){};override fun event(event:MusicalEvent,live:Boolean){};override fun release(atMs:Long){} });m.command("parameter",mapOf("part" to "0","parameter" to "decay","value" to ".6"),0)
  assertTrue(m.session.parts[0].voice.hitShape)
  m.command("hit",mapOf("part" to "0","shape" to "0"),1);assertFalse(m.session.parts[0].voice.hitShape)
  m.command("undo",emptyMap(),2);assertTrue(m.session.parts[0].voice.hitShape)
  assertEquals(Session().patterns,m.session.patterns)
 }
 @Test fun kitShapingReachesEverySampleAndBothBusesAndOriginalRestoresGate() {
  val wires=mutableListOf<String>();val v=InstrumentVoices { w,_->wires+=w };val s=Session();v.configure(s)
  assertFalse(wires.any { it.matches(Regex("i(20|24)v.*[AG].*")) })
  wires.clear();val shaped=s.copy(parts=s.parts.toMutableList().also { it[0]=it[0].withParameter(Parameter.DECAY,.7).withParameter(Parameter.CUTOFF,.4) });v.configure(shaped)
  for(i in listOf(20,24))for(o in 0 until 32){assertTrue(wires.any { it.startsWith("i${i}v${o}A") });assertTrue(wires.any { it.startsWith("i${i}v${o}G1F") })}
  wires.clear();v.configure(s)
  assertTrue(wires.contains("i20v31A0,1,0,1,0,0Z"));assertTrue(wires.contains("i24v31G0Z"))
 }
}
