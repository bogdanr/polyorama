package io.github.bogdanr.polyorama.core.instrument

import java.util.Locale

/** One voice/FX mapping for projector and phone. The host supplies the existing AMY transport. */
class InstrumentVoices(private val transmit: (String,Long)->Unit) {
    private val configured = arrayOfNulls<Part>(8)
    private val patches = IntArray(8) { -1 }
    private val held = Array(8) { HashSet<Int>() }
    private fun send(wire:String,at:Long=-1)=transmit(wire,at)
    private fun f(value:Double)=String.format(Locale.ROOT,"%.5f",value)
    fun release(part: Int? = null, atMs: Long = -1) {
        for (p in 0..7) if (part == null || p % 4 == part) {
            for (n in held[p]) send("i${20+p}n${n}l0Z",atMs)
            if (atMs < 0) held[p].clear()
        }
    }
    fun configure(s: Session) {
        for (p in 0..7) {
            val original = s.parts[p % 4]
            val audible = !original.muted && (!s.parts.any { it.solo } || original.solo)
            val part = if(audible)original else original.copy(parameters=original.parameters+(Parameter.LEVEL to 0.0))
            val old = configured[p]
            if (patches[p] != part.patch) {
                release(p % 4)
                send("i${20+p}iv${if (p % 4 == 0) 1 else if (part.patch == 256) (if(p>=4)2 else 3) else if (p >= 4) 3 else 6}K${part.patch}y${4+p}if${if(p%4==0)11 else 8}Z")
                patches[p] = part.patch
            }
            for (param in Parameter.values()) if (old == null || old.patch != part.patch || old.value(param) != part.value(param))
                apply(p % 4, param, part.value(param), part, s.bpm, live = p >= 4)
            configured[p] = part
        }
    }
    fun note(partIndex: Int, pitch: Int, velocity: Double, at: Long = -1, live: Boolean = false) {
        val part = partIndex + if (live) 4 else 0
        if (velocity > 0) { held[part] += pitch; send("i${20+part}n${pitch}l${f(velocity)}Z",at) }
        else { send("i${20+part}n${pitch}l0Z",at); if (at < 0) held[part] -= pitch }
    }
    fun apply(p: Int, param: Parameter, value: Double, part: Part, bpm: Int, at: Long = -1, live: Boolean = false) {
        val v = param.clamp(value); val i = 20+p + if (live) 4 else 0; val bus = 4+p + if (live) 4 else 0
        fun f(x: Double) = String.format(Locale.ROOT, "%.5f", x)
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
            Parameter.DELAY, Parameter.FEEDBACK -> "y${bus}M${f(if (param == Parameter.DELAY) v*.6 else part.value(Parameter.DELAY)*.6)},${f(30000.0/bpm)},1000,${f(if (param == Parameter.FEEDBACK) v*.85 else part.value(Parameter.FEEDBACK)*.85)},0.5Z"
            Parameter.REVERB -> "y${bus}h${f(v*.5)},0.75,0.5,3000Z"
            Parameter.AZIMUTH -> "" // Spatial routing is evaluated per scheduled event.
        }
        if (w.isNotEmpty()) send(w,at)
    }
}
