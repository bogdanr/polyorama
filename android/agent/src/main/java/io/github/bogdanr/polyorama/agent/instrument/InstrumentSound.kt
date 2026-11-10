package io.github.bogdanr.polyorama.agent.instrument

import io.github.bogdanr.polyorama.core.instrument.*
import io.github.bogdanr.polyorama.synth.Synth

/** AMY's process-wide engine, using the same voice/FX mapping as the offline phone instrument. */
class InstrumentSound(private val afterResume:()->Unit={},private val afterSuspend:()->Unit={}) {
    private var voices: InstrumentVoices?=null
    private var configuration:Session?=null
    private var outputConfig=Synth.Config()
    @Volatile var suspended=false; private set
    fun start(config:Synth.Config=Synth.Config()) {
        if(voices!=null)return
        outputConfig=config;suspended=false
        Synth.acquire(config)
        Synth.observeLight(true)
        voices=InstrumentVoices { wire,at -> if(at<0)Synth.send(wire) else Synth.sendAt(at,wire) }
    }
    fun stop() { voices?.release(); if(voices!=null) { Synth.observeLight(false);Synth.release() }; voices=null;suspended=false }
    fun suspend() { if(voices==null)return;stop();suspended=true;afterSuspend() }
    fun resume() { if(!suspended)return;start(outputConfig);configuration?.let { voices?.configure(it) };afterResume() }
    fun configure(session:Session) { configuration=session;voices?.configure(session) }
    fun release(part:Int?=null,atMs:Long=-1,live:Boolean?=null) { voices?.release(part,atMs,live) }
    fun note(partIndex:Int,pitch:Int,velocity:Double,at:Long=-1,live:Boolean=false) { if(velocity>0)resume();voices?.note(partIndex,pitch,velocity,at,live) }
    fun apply(p:Int,param:Parameter,value:Double,part:Part,bpm:Int,at:Long=-1,live:Boolean=false) { voices?.apply(p,param,value,part,bpm,at,live) }
    fun engineAt(showAt:Long,showNow:Long):Long {
        val heard=Synth.msAtNanoTime(System.nanoTime())
        return maxOf(Synth.nowMs(),(if(heard>=0)heard else Synth.nowMs())+showAt-showNow)
    }
}
