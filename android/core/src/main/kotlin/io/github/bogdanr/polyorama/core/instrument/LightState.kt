package io.github.bogdanr.polyorama.core.instrument

/** Presentation belongs to the live room, never to saved notes, Undo or audio routing. */
data class LightState(val mode:String="spectacle",val pinned:Int=-1,val screen:Boolean=false) {
    init { require(mode in listOf("spectacle","explore"));require(pinned in -1..3) }
    fun part(selected:Int)=if(pinned<0)selected else pinned
    fun json()=mapOf("mode" to mode,"pinned" to pinned,"screen" to screen)
    fun command(args:Map<String,String>)=copy(mode=args["mode"] ?: mode,
        pinned=args["pinned"]?.toInt() ?: pinned,screen=args["screen"]?.let { require(it in listOf("0","1"));it=="1" } ?: screen)
    companion object {
        fun read(raw:Any?):LightState {
            val m=raw as? Map<*,*> ?: return LightState()
            return runCatching { LightState(m["mode"] as? String ?: "spectacle",(m["pinned"] as? Number)?.toInt() ?: -1,m["screen"]==true) }.getOrDefault(LightState())
        }
    }
}

/** Stage allocation uses the visual walls only; the control wall has its own role. */
object LightLayout {
    fun segment(index:Int,count:Int):List<Double> {
        require(count in 1..10 && index in 0 until count)
        return when {
            count==1 -> listOf(0.0,1.0)
            count==2 -> if(index==0)listOf(0.0,1.0/3) else listOf(1.0/3,1.0)
            index<3 -> listOf(index/3.0,(index+1)/3.0)
            else -> listOf(1.0+(index-3)*.25,1.25+(index-3)*.25)
        }
    }
}
