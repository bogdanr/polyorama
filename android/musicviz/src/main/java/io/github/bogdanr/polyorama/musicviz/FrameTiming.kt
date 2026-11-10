package io.github.bogdanr.polyorama.musicviz

/** UI-thread rolling measurements, independent of wall-clock corrections and audio clocks. */
internal class FrameTiming(private val capacity:Int=120) {
    private val starts=LongArray(capacity)
    private val costs=LongArray(capacity)
    private var cursor=0
    private var count=0
    fun record(startNs:Long,endNs:Long) {
        starts[cursor]=startNs;costs[cursor]=(endNs-startNs).coerceAtLeast(0)
        cursor=(cursor+1)%capacity;count=(count+1).coerceAtMost(capacity)
    }
    fun snapshot():Map<String,Double> {
        if(count==0)return emptyMap()
        val sorted=(0 until count).map { costs[it]/1e6 }.sorted()
        val first=starts[if(count==capacity)cursor else 0]
        val last=starts[(cursor+capacity-1)%capacity]
        return mapOf("fps" to if(count>1 && last>first)(count-1)*1e9/(last-first) else 0.0,
            "draw_ms_avg" to sorted.average(),"draw_ms_p95" to sorted[((count*95+99)/100-1).coerceAtLeast(0)],"draw_ms_max" to sorted.last())
    }
}
