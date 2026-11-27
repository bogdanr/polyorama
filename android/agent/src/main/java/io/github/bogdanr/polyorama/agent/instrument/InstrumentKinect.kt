package io.github.bogdanr.polyorama.agent.instrument

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.instrument.Dwell
import io.github.bogdanr.polyorama.core.instrument.Parameter
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap

/** Large targets and explicit dwell commands; no ordinary playing movement saves or erases. */
class InstrumentKinect(private val hub: InstrumentHub, private val svc: AgentService) {
    private val source="kinect:"+svc.store.unitId
    private val snap=BodySnap()
    private val xy=FloatArray(3)
    private val dwell=Dwell(1400)
    private var enabled=false
    private var engaged=false
    private var lastPitch=-1
    private var person=-1
    private var mode=1 // 0 play, 1 expression, 2 commands
    private var x=.5f; private var y=.5f
    /** This unit's Kinect plays the instrument (the gesture menu stays off meanwhile). */
    val on get()=enabled
    fun start() { enabled=true }
    fun pause() { hub.disconnect(source); engaged=false; lastPitch=-1 }
    fun stop() { if(!enabled)return; hub.disconnect(source); enabled=false; engaged=false; lastPitch=-1; person=-1 }
    fun json():Map<String,Any?> = mapOf("enabled" to enabled,"engaged" to engaged,"mode" to mode,"page" to hub.surfacePage(source),"x" to x,"y" to y,"target" to dwell.target,"progress" to dwell.progress)
    private var lastStep=0L
    fun step(now:Long) {
        if(!enabled || now-lastStep<33)return
        lastStep=now
        svc.kinect.body.lease(2000)
        if(!svc.kinect.body.snapshot(snap) || snap.n==0) { lost(now); return }
        val index=(0 until snap.n).firstOrNull { snap.people[it].id==person } ?: 0
        val p=snap.people[index]
        if(person!=p.id) { hub.disconnect(source); lastPitch=-1; engaged=false; person=p.id }
        val hand=if(p.leftHand==Staples.HAND0)Staples.HAND1 else Staples.HAND0
        if(!p.seen(hand)) { lost(now); return }
        val k=hand*3
        if(!snap.room.toWallPx(p.smooth[k],p.smooth[k+1],p.smooth[k+2],snap.pitchDeg,1280,720,xy)) { lost(now); return }
        x=(xy[0]/1280).coerceIn(0f,1f); y=(xy[1]/720).coerceIn(0f,1f)
        // Top-right target is exclusively engage/disengage, with deliberate visible dwell.
        if(x>.84f && y<.18f) {
            if(dwell.update(100,now)!=null) { engaged=!engaged; if(engaged)hub.kinectEngaged(svc.store.unitId); hub.disconnect(source); lastPitch=-1 }
            return
        }
        if(!engaged) { dwell.update(-1,now); return }
        // Three tabs are a separate command zone, away from the note-playing area.
        if(y in .2f.. .32f) {
            val target=(x*3).toInt().coerceIn(0,2)
            if(dwell.update(110+target,now)!=null) { mode=target; hub.disconnect(source); lastPitch=-1 }
            return
        }
        if(mode==2) {
            if(lastPitch>=0)hub.disconnect(source)
            lastPitch=-1
            val hit=if(y in .37f.. .72f) ((y-.37f)/(.35f/3)).toInt().coerceIn(0,2)*4+(x*4).toInt().coerceIn(0,3) else -1
            if(dwell.update(hit,now)!=null && hit>=0) hub.kinectCommand(source,hit)
        } else if(mode==1) {
            dwell.update(-1,now)
            hub.setParameter(source,Parameter.CUTOFF,(1-y).toDouble())
            val both=p.seen(Staples.HAND0) && p.seen(Staples.HAND1)
            if(both) { val a=Staples.HAND0*3;val b=Staples.HAND1*3;val separation=kotlin.math.abs(p.smooth[a]-p.smooth[b]).toDouble();hub.setParameter(source,Parameter.REVERB,(separation/1.2).coerceIn(0.0,1.0)) }
        } else {
            dwell.update(-1,now)
            val pitches=if(hub.surfacePart(source)==0)intArrayOf(36,38,42,46,39,45,49,51) else intArrayOf(48,50,52,55,57,60,62,64)
            val pitch=if(y>.5f)pitches[(x*8).toInt().coerceIn(0,7)] else -1
            if(pitch!=lastPitch) {
                if(lastPitch>=0)hub.note(source,lastPitch,0.0)
                if(pitch>=0)hub.note(source,pitch,.75)
                lastPitch=pitch
            }
        }
    }
    private fun lost(now:Long) { if(lastPitch>=0)hub.note(source,lastPitch,0.0); lastPitch=-1; dwell.update(-1,now); engaged=false }
}
