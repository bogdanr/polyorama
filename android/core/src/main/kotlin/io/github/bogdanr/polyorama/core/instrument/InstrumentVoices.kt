package io.github.bogdanr.polyorama.core.instrument

import java.util.Locale

/** One voice/FX mapping for projector and phone. The host supplies the existing AMY transport. */
class InstrumentVoices(private val transmit: (String,Long)->Unit) {
    private val configured = arrayOfNulls<Part>(8)
    private val patches = IntArray(8) { -1 }
    private val held = Array(8) { HashSet<Int>() }
    private val mono = Array(8) { LinkedHashMap<Int,Double>() }
    private val gate = BooleanArray(8)
    private val played = BooleanArray(8)
    private var tempo=-1
    private fun send(wire:String,at:Long=-1)=transmit(wire,at)
    private fun f(value:Double)=String.format(Locale.ROOT,"%.5f",value)
    fun release(part: Int? = null, atMs: Long = -1, live:Boolean?=null) {
        for (p in 0..7) if ((part == null || p % 4 == part) && (live==null || (p>=4)==live)) {
            if(configured[p]?.voice?.mode!=null && configured[p]?.voice?.mode!=VoiceMode.POLY) {
                if(gate[p])send("i${20+p}l0Z",atMs)
            } else for (n in held[p]) send("i${20+p}n${n}l0Z",atMs)
            if (atMs < 0) { held[p].clear();mono[p].clear();gate[p]=false }
        }
    }
    fun configure(s: Session) {
        for (p in 0..7) {
            val original = s.parts[p % 4]
            val audible = !original.muted && (!s.parts.any { it.solo } || original.solo)
            val effects=original.bypassedEffects.associate { it.parameter to 0.0 }
            val part = original.copy(parameters=original.parameters+effects+(if(audible)emptyMap() else mapOf(Parameter.LEVEL to 0.0)))
            val old = configured[p]
            val redefined=patches[p] != part.patch || (old!=null && old.voice.mode!=part.voice.mode)
            if (redefined) {
                release(p % 4)
                // Twelve sequenced voices preserve dense MIDI layers; all eight lanes use at most 47 of AMY's 64 voices.
                send("i${20+p}iv${if (p % 4 == 0 || part.voice.mode!=VoiceMode.POLY) 1 else if (part.patch == 256) (if(p>=4)2 else 3) else if (p >= 4) 3 else 12}K${part.patch}y${4+p}if${if(p%4==0)11 else 8}Z")
                patches[p] = part.patch;played[p]=false
            }
            val drum=part.patch==258
            val hitParams=listOf(Parameter.ATTACK,Parameter.DECAY,Parameter.CUTOFF,Parameter.RESONANCE)
            for (param in Parameter.values()) if ((!drum || param !in hitParams) && (redefined || old == null || old.patch != part.patch || old.value(param) != part.value(param) || (param==Parameter.DELAY && tempo!=s.bpm)))
                apply(p % 4, param, part.value(param), part, s.bpm, live = p >= 4)
            if(drum) {
                val shapeChanged=redefined || old?.voice?.hitShape!=part.voice.hitShape || old?.value(Parameter.ATTACK)!=part.value(Parameter.ATTACK) || old?.value(Parameter.DECAY)!=part.value(Parameter.DECAY)
                val filterChanged=redefined || old?.voice?.hitFilter!=part.voice.hitFilter || old?.value(Parameter.CUTOFF)!=part.value(Parameter.CUTOFF) || old?.value(Parameter.RESONANCE)!=part.value(Parameter.RESONANCE)
                if(shapeChanged) {
                    if(part.voice.hitShape)apply(p%4,Parameter.ATTACK,part.value(Parameter.ATTACK),part,s.bpm,live=p>=4)
                    else if(!redefined && old?.voice?.hitShape==true)for(osc in 0 until 32)send("i${20+p}v${osc}A0,1,0,1,0,0Z")
                }
                if(filterChanged) {
                    if(part.voice.hitFilter)apply(p%4,Parameter.CUTOFF,part.value(Parameter.CUTOFF),part,s.bpm,live=p>=4)
                    else if(!redefined && old?.voice?.hitFilter==true)for(osc in 0 until 32)send("i${20+p}v${osc}G0Z")
                }
            }
            configured[p] = part
        }
        tempo=s.bpm
    }
    fun note(partIndex: Int, pitch: Int, velocity: Double, at: Long = -1, live: Boolean = false) {
        val part = partIndex + if (live) 4 else 0
        if(configured[part]?.voice?.mode!=null && configured[part]?.voice?.mode!=VoiceMode.POLY) {
            monoNote(part,pitch,velocity,at);return
        }
        if (velocity > 0) { held[part] += pitch; send("i${20+part}n${pitch}l${f(velocity)}Z",at) }
        else { send("i${20+part}n${pitch}l0Z",at); if (at < 0) held[part] -= pitch }
    }
    private fun monoNote(bank:Int,pitch:Int,velocity:Double,at:Long) {
        val notes=mono[bank];val config=configured[bank] ?: return
        val before=notes.keys.lastOrNull()
        if(velocity>0) { notes.remove(pitch);notes[pitch]=velocity } else if(notes.remove(pitch)==null)return
        val next=notes.keys.lastOrNull()
        val id=20+bank
        if(next==null) {
            if(gate[bank])send("i${id}l0Z",at)
            gate[bank]=false;return
        }
        if(velocity==0.0 && before!=pitch)return
        val overlap=gate[bank]
        val glide=if(config.patch<128 && played[bank] && (!config.voice.overlapOnly || overlap))config.voice.glideMs else 0
        send("i${id}m${glide}Z",at)
        // A one-voice AMY instrument bypasses polyphonic note allocation. Omitting
        // velocity changes pitch while leaving its gate/envelope running.
        if(!overlap || config.voice.mode==VoiceMode.MONO) {
            if(overlap)send("i${id}l0Z",at)
            send("i${id}n${next}l${f(notes.getValue(next))}Z",at)
        } else send("i${id}n${next}Z",at)
        gate[bank]=true;played[bank]=true
    }
    fun apply(p: Int, param: Parameter, value: Double, part: Part, bpm: Int, at: Long = -1, live: Boolean = false) {
        val effect=InstrumentEffect.values().firstOrNull { it.parameter==param }
        val v = if(effect!=null && effect in part.bypassedEffects)0.0 else param.clamp(value); val i = 20+p + if (live) 4 else 0; val bus = 4+p + if (live) 4 else 0
        fun f(x: Double) = String.format(Locale.ROOT, "%.5f", x)
        // AMY patch258 in our pinned pcm_tiny build is one voice with 32 sample oscillators.
        // Keep sample pitch/velocity/MIDI routing intact; shape each hit before the shared bus FX.
        if(part.patch==258 && param in listOf(Parameter.ATTACK,Parameter.DECAY,Parameter.CUTOFF,Parameter.RESONANCE)) {
            fun pv(k:Parameter)=if(k==param)v else part.value(k)
            val envelope=param==Parameter.ATTACK || param==Parameter.DECAY
            if(if(envelope)!part.voice.hitShape else !part.voice.hitFilter)return
            val settings=if(envelope) "A${f(Parameter.ATTACK.seconds(pv(Parameter.ATTACK))*1000)},1,${f(Parameter.DECAY.seconds(pv(Parameter.DECAY))*1000)},0,0,0"
                else "G1F${f(40*Math.pow(450.0,pv(Parameter.CUTOFF)))}R${f(.7+pv(Parameter.RESONANCE)*5)}"
            for(osc in 0 until 32)send("i${i}v${osc}${settings}Z",at)
            return
        }
        val w = when (param) {
            Parameter.LEVEL -> "i${i}iV${f(v * .7)}Z"
            Parameter.PAN -> "i${i}Q${f(v)}Z"
            Parameter.CUTOFF, Parameter.LFO_DEPTH -> if (part.patch < 128) {
                val cutoff=if(param==Parameter.CUTOFF)v else part.value(Parameter.CUTOFF)
                val depth=if(param==Parameter.LFO_DEPTH)v else part.value(Parameter.LFO_DEPTH)
                "i${i}v0F${f(40*Math.pow(450.0,cutoff))},0,0,0,0,${f(depth*4)},0,0Z"
            } else ""
            Parameter.LFO_RATE -> if(part.patch<128)"i${i}v1f${f(.05*Math.pow(400.0,v))},0,0,0,0,0,0,0Z" else ""
            Parameter.EQ_LOW, Parameter.EQ_MID, Parameter.EQ_HIGH -> {
                fun eq(k:Parameter)=f(((if(k==param)v else part.value(k))-.5)*24)
                "y${bus}x${eq(Parameter.EQ_LOW)},${eq(Parameter.EQ_MID)},${eq(Parameter.EQ_HIGH)}Z"
            }
            Parameter.RESONANCE -> if (part.patch < 128) "i${i}v0R${f(.7+v*5)}Z" else ""
            Parameter.ATTACK, Parameter.DECAY, Parameter.SUSTAIN, Parameter.RELEASE -> if (part.patch < 128) {
                fun pv(k: Parameter) = if (k == param) v else part.value(k)
                "i${i}v0A${f(Parameter.ATTACK.seconds(pv(Parameter.ATTACK))*1000)},1,${f(Parameter.DECAY.seconds(pv(Parameter.DECAY))*1000)},${f(pv(Parameter.SUSTAIN))},${f(Parameter.RELEASE.seconds(pv(Parameter.RELEASE))*1000)},0Z"
            } else ""
            Parameter.DRIVE -> "y${bus}GC${if (v > 0) 1 else 0}GD${f(1+v*12)}GM${f(v)}Z"
            Parameter.CHORUS -> "y${bus}k${f(v*.5)},40,0.5,0.5Z"
            Parameter.DELAY, Parameter.FEEDBACK -> "y${bus}M${f(if(InstrumentEffect.DELAY in part.bypassedEffects)0.0 else if (param == Parameter.DELAY) v*.6 else part.value(Parameter.DELAY)*.6)},${f(30000.0/bpm)},1000,${f(if (param == Parameter.FEEDBACK) v*.85 else part.value(Parameter.FEEDBACK)*.85)},0.5Z"
            Parameter.REVERB -> "y${bus}h${f(v*.5)},0.75,0.5,3000Z"
            Parameter.AZIMUTH -> "" // Spatial routing is evaluated per scheduled event.
        }
        if (w.isNotEmpty()) send(w,at)
    }
}
