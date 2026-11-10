package io.github.bogdanr.polyorama.synth

import kotlin.math.round

/** Compact non-consuming snapshots; each visual/network reader has independent storage. */
class LightTap {
    private val samples=FloatArray(4*3*65)
    private var at=Long.MIN_VALUE
    @Volatile private var frame:Map<String,Any?> = emptyMap()
    /** Never samples, allocates or waits for a visual reader. Safe under a music-state lock. */
    fun cached():Map<String,Any?> = frame
    @Synchronized fun snapshot(now:Long):Map<String,Any?> {
        if(at!=Long.MIN_VALUE && now-at<33)return frame
        at=now
        if(Synth.readLight(samples)!=samples.size){frame=emptyMap();return frame}
        fun finite(v:Float)=if(v.isFinite())round(v.toDouble().coerceIn(-8.0,8.0)*10000)/10000 else 0.0
        frame=mapOf("at" to now,"silence_ms" to SynthNative.lightSilenceMs(),"stages" to List(4) { p -> List(3) { stage ->
            val offset=(p*3+stage)*65
            mapOf("rms" to finite(samples[offset]),"wave" to List(64) { finite(samples[offset+it+1]) })
        } },"source" to "native_enveloped")
        return frame
    }
}
