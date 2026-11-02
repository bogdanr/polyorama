package io.github.bogdanr.polyorama.agent.instrument

import io.github.bogdanr.polyorama.core.instrument.*
import io.github.bogdanr.polyorama.synth.Synth

/** AMY's process-wide engine, using the same voice/FX mapping as the offline phone instrument. */
class InstrumentSound {
    private var voices: InstrumentVoices?=null
    fun start(config:Synth.Config=Synth.Config()) {
        if(voices!=null)return
        Synth.acquire(config)
        voices=InstrumentVoices { wire,at -> if(at<0)Synth.send(wire) else Synth.sendAt(at,wire) }
    }
    fun stop() { voices?.release(); if(voices!=null)Synth.release(); voices=null }
    fun configure(session:Session) { voices?.configure(session) }
    fun release(part:Int?=null,atMs:Long=-1,live:Boolean?=null) { voices?.release(part,atMs,live) }
    fun note(partIndex:Int,pitch:Int,velocity:Double,at:Long=-1,live:Boolean=false) { voices?.note(partIndex,pitch,velocity,at,live) }
    fun apply(p:Int,param:Parameter,value:Double,part:Part,bpm:Int,at:Long=-1,live:Boolean=false) { voices?.apply(p,param,value,part,bpm,at,live) }
    fun engineAt(showAt:Long,showNow:Long):Long {
        val heard=Synth.msAtNanoTime(System.nanoTime())
        return maxOf(Synth.nowMs(),(if(heard>=0)heard else Synth.nowMs())+showAt-showNow)
    }
}
