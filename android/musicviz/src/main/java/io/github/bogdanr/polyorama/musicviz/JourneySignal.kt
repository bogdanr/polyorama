package io.github.bogdanr.polyorama.musicviz

import kotlin.math.*

/** Explanatory geometry only. The existing synth remains the sole source of audible PCM. */
data class JourneySource(val kind:String,val amp:Double,val ratio:Double=1.0,val duty:Double=.5,val name:String="")
data class JourneyNote(val pitch:Int,val at:Double,val off:Double?=null,val velocity:Double=.8)
data class JourneyParameters(val attack:Double=.01,val decay:Double=.2,val sustain:Double=.6,val release:Double=.3,val cutoff:Double=1400.0,val resonance:Double=.15,val level:Double=.65,val drive:Double=0.0,val chorus:Double=0.0,val delay:Double=0.0,val feedback:Double=.3,val reverb:Double=.12,val time:Double=.27,val filter:Boolean=true)
object JourneySignal {
    fun envelope(n:JourneyNote,p:JourneyParameters,now:Double):Double {
        fun held(t:Double)=when {t<0->0.0;t<p.attack->t/p.attack;t<p.attack+p.decay->1-(1-p.sustain)*(t-p.attack)/p.decay;else->p.sustain}
        return (n.off?.let { held(it-n.at)*(1-(now-it)/p.release).coerceIn(0.0,1.0) }?:held(now-n.at))*n.velocity
    }
    fun component(s:JourneySource,phase:Double):Double {val u=((phase%1)+1)%1;return when(s.kind){"saw"->2*u-1;"pulse"->if(u<s.duty)1.0 else -1.0;else->0.0}}
    fun source(sources:List<JourneySource>,phase:Double)=sources.sumOf{component(it,phase*it.ratio)*it.amp}/max(1.0,sources.sumOf{it.amp})
    fun gain(f:Double,p:JourneyParameters):Double {if(!p.filter)return 1.0;val r=f/p.cutoff;val q=.7+5*p.resonance;return (1/sqrt((1-r*r).pow(2)+(r/q).pow(2))).pow(2)}
    fun filtered(sources:List<JourneySource>,phase:Double,pitch:Int,p:JourneyParameters):Double {
        if(!p.filter)return source(sources,phase)
        var sum=0.0
        for(s in sources){if(s.kind=="pulse")sum+=s.amp*(2*s.duty-1);for(k in 1..18){val angle=2*PI*k*phase*s.ratio;val a=if(s.kind=="saw")-2*sin(angle)/(PI*k)else 4*sin(PI*k*s.duty)*cos(angle-PI*k*s.duty)/(PI*k);sum+=s.amp*a*gain(440*2.0.pow((pitch-69)/12.0)*s.ratio*k,p)}}
        return sum/max(1.0,sources.sumOf{it.amp})
    }
    fun drive(x:Double,amount:Double):Double {val v=(x*(1+12*amount)).coerceIn(-1.0,1.0);return x*(1-amount)+amount*(v-v*v*v/3)}
    fun transportX(now:Double,speed:Double=420.0)=((now*speed)%4800+4800)%4800
    fun ports(stage:Int)=Pair(if(stage<0)0.0 else stage*1600.0,if(stage<0)4800.0 else (stage+1)*1600.0)
}
