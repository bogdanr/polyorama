package io.github.bogdanr.polyorama.core.instrument

import kotlin.math.ceil
import kotlin.math.floor

/** Half-open scheduling windows ensure adjacent pumps never duplicate an event. */
data class MusicalEvent(val atMs: Long, val part: Int, val pitch: Int = -1, val velocity: Double = 0.0,
    val parameter: Parameter? = null, val value: Double = 0.0,
    val pattern: Int = 0, val originMs: Long = 0L, val onsetMs: Long = atMs)

class Timeline {
    var startMs = 0L; private set
    var running = false; private set
    var pattern = 0; private set
    var pending: Int? = null; private set
    var switchMs = Long.MAX_VALUE; private set
    var loopFrom=0;private set
    var loopTo=0;private set // exclusive; zero means whole pattern
    private var nextFrom:Int?=null
    private var nextTo=0
    private var loopAt=Long.MAX_VALUE
    fun loopState():Map<String,Any?> = mapOf("from" to loopFrom,"to" to loopTo,"pending_from" to nextFrom,"pending_to" to nextTo,"at_ms" to loopAt)
    fun restoreLoop(raw:Map<*,*>?) {
        loopFrom=(raw?.get("from") as? Number)?.toInt()?.coerceIn(0,7) ?:0
        loopTo=(raw?.get("to") as? Number)?.toInt()?.coerceIn(0,8) ?:0
        nextFrom=(raw?.get("pending_from") as? Number)?.toInt()?.coerceIn(0,7)
        nextTo=(raw?.get("pending_to") as? Number)?.toInt()?.coerceIn(0,8) ?:0
        loopAt=(raw?.get("at_ms") as? Number)?.toLong() ?:Long.MAX_VALUE
    }
    fun requestLoop(from:Int,to:Int,now:Long,bpm:Int) {
        require((from==0 && to==0) || (from in 0..7 && to in from+1..8))
        pending=null;switchMs=Long.MAX_VALUE
        if(!running){loopFrom=from;loopTo=to;nextFrom=null;loopAt=Long.MAX_VALUE;return}
        if(from==loopFrom && to==loopTo){nextFrom=null;loopAt=Long.MAX_VALUE;return}
        nextFrom=from;nextTo=to;loopAt=if(now<startMs)startMs else startMs+ceil((floor(tick(now,bpm)/BAR)+1)*BAR*60000.0/(bpm*PPQ)).toLong()
    }
    fun position(s:Session,at:Long):Double {
        val future=nextFrom!=null && at>=loopAt
        val p=if(pending!=null && at>=switchMs)pending!! else pattern
        val origin=if(future)loopAt else if(p!=pattern)switchMs else startMs
        val from=if(future)nextFrom!! else if(p!=pattern)0 else loopFrom
        val to=if(future)nextTo else if(p!=pattern)0 else loopTo
        val total=s.patterns[p].ticks;val a=if(to==0)0 else minOf(from*BAR,total-BAR);val length=if(to==0)total else minOf(to*BAR,total)-a
        val elapsed=(at-origin)*s.bpm*PPQ/60000.0
        return a+((elapsed%length)+length)%length
    }
    private data class BarKey(val pattern:Int,val part:Int,val bar:Int)
    private data class Switch(val before:Boolean,val at:Long)
    private val barSwitches=HashMap<BarKey,Switch>()
    fun barMuted(s:Session,p:Int,part:Int,bar:Int,at:Long):Boolean {
        val change=barSwitches[BarKey(p,part,bar)]
        return if(change!=null && at<change.at)change.before else bar in s.patterns[p].clips[part].mutedBars
    }
    fun syncBars(before:Session,after:Session,now:Long) {
        if(!running) { barSwitches.clear();return }
        val boundary=if(now<startMs)startMs else startMs+((floor(tick(now,after.bpm)/BAR)+1)*BAR*60000.0/(after.bpm*PPQ)).toLong()
        for(p in 0..7)for(part in 0..3)for(bar in 0..7) {
            if((bar in before.patterns[p].clips[part].mutedBars)==(bar in after.patterns[p].clips[part].mutedBars))continue
            val key=BarKey(p,part,bar);val effective=barMuted(before,p,part,bar,now)
            if(effective==(bar in after.patterns[p].clips[part].mutedBars))barSwitches.remove(key)
            else barSwitches[key]=Switch(effective,boundary)
        }
    }
    fun barState(s:Session,now:Long)=s.patterns.mapIndexed { p,pat -> pat.clips.mapIndexed { part,c ->
        (0 until pat.bars).map { bar -> val effective=barMuted(s,p,part,bar,now);val desired=bar in c.mutedBars
            mapOf("muted" to desired,"effective" to effective,"queued" to (effective!=desired),"at_ms" to barSwitches[BarKey(p,part,bar)]?.at) }
    } }
    /** Signed room snapshots carry the host's boundary; followers must not choose a later one. */
    fun restoreBarState(raw:List<*>,now:Long) {
        barSwitches.clear()
        raw.take(8).forEachIndexed { p,row -> (row as? List<*>)?.take(4)?.forEachIndexed { part,bars ->
            (bars as? List<*>)?.take(8)?.forEachIndexed { bar,item ->
                val state=item as? Map<*,*> ?: return@forEachIndexed
                val at=(state["at_ms"] as? Number)?.toLong() ?: return@forEachIndexed
                if(state["queued"]==true && at>now)barSwitches[BarKey(p,part,bar)]=Switch(state["effective"]==true,at)
            }
        } }
    }
    fun start(at: Long, p: Int = pattern) { require(p in 0..7); barSwitches.clear(); startMs = at; pattern = p; running = true; pending = null; switchMs = Long.MAX_VALUE;nextFrom=null;loopAt=Long.MAX_VALUE }
    fun stop() { barSwitches.clear(); running = false; pending = null; switchMs = Long.MAX_VALUE;nextFrom=null;loopAt=Long.MAX_VALUE }
    fun tick(at: Long, bpm: Int): Double = (at - startMs) * bpm * PPQ / 60000.0
    fun request(p: Int, now: Long, bpm: Int) {
        require(p in 0..7)
        nextFrom=null;loopAt=Long.MAX_VALUE
        if(running && p==pattern){pending=null;switchMs=Long.MAX_VALUE;return}
        if (!running) { pattern = p; pending = null;loopFrom=0;loopTo=0; return }
        pending = p
        switchMs = startMs + ceil((floor(tick(now, bpm) / BAR) + 1) * BAR * 60000.0 / (bpm * PPQ)).toLong()
    }
    fun settle(now: Long) {
        if(pending!=null && now>=switchMs){pattern=pending!!;startMs=switchMs;pending=null;switchMs=Long.MAX_VALUE;loopFrom=0;loopTo=0}
        if(nextFrom!=null && now>=loopAt){loopFrom=nextFrom!!;loopTo=nextTo;startMs=loopAt;nextFrom=null;loopAt=Long.MAX_VALUE}
    }
    fun events(s: Session, from: Long, until: Long): List<MusicalEvent> {
        if (!running || until <= startMs || until <= from) return emptyList()
        val out = ArrayList<MusicalEvent>()
        fun segment(p: Int, origin: Long, a: Long, b: Long, rangeFrom:Int=loopFrom,rangeTo:Int=loopTo) {
            if (b <= a) return
            val pat = s.patterns[p]; val msTick = 60000.0 / (s.bpm * PPQ)
            val lo=if(rangeTo==0)0 else minOf(rangeFrom*BAR,pat.ticks-BAR)
            val hi=if(rangeTo==0)pat.ticks else minOf(rangeTo*BAR,pat.ticks)
            val length=hi-lo
            val first = maxOf(0, floor((a - origin) / (length * msTick)).toInt() - 1)
            val last = maxOf(first, floor((b - origin) / (length * msTick)).toInt())
            for (cycle in first..last) for (part in 0..3) {
                val audible = s.audible(part)
                val cycleOrigin=origin+((cycle*length-lo)*msTick).toLong()
                val end=origin+((cycle+1)*length*msTick).toLong()
                val eventOrigin=if(rangeTo==0)origin else cycleOrigin
                val wrap=origin+(cycle*length*msTick).toLong()
                if(rangeTo!=0 && cycle>0 && wrap in a until b)out+=MusicalEvent(wrap,part,-2,pattern=p,originMs=eventOrigin)
                val clip = pat.clips[part]
                for(bar in lo/BAR until hi/BAR) {
                    val at=origin+((cycle*length-lo+bar*BAR)*msTick).toLong()
                    if(at in a until b && barMuted(s,p,part,bar,at))out+=MusicalEvent(at,part,-2,pattern=p,originMs=eventOrigin)
                }
                for (n in clip.notes) {
                    val noteTick=s.noteTick(n,p);if(noteTick !in lo until hi)continue
                    val on = origin + ((cycle*length-lo+noteTick) * msTick).toLong()
                    val naturalOff=on+(minOf(n.length,pat.ticks)*msTick).toLong().coerceAtLeast(1)
                    val off=if(rangeTo==0)naturalOff else minOf(naturalOff,end)
                    if (audible && !barMuted(s,p,part,s.noteTick(n,p)/BAR,on) && on in a until b) out += MusicalEvent(on, part, n.pitch, n.velocity, pattern = p, originMs = eventOrigin)
                    if (off in a until b) out += MusicalEvent(off, part, n.pitch, pattern = p, originMs = eventOrigin, onsetMs = on)
                }
                for (m in clip.motions) {
                    if(m.tick%pat.ticks !in lo until hi)continue
                    val at = origin + ((cycle*length-lo+m.tick % pat.ticks) * msTick).toLong()
                    if (audible && !barMuted(s,p,part,(m.tick%pat.ticks)/BAR,at) && at in a until b) out += MusicalEvent(at, part, parameter = m.parameter, value = m.value)
                }
            }
        }
        val next = pending
        if(nextFrom!=null) {
            segment(pattern,startMs,maxOf(from,startMs),minOf(until,loopAt))
            segment(pattern,loopAt,maxOf(from,loopAt),until,nextFrom!!,nextTo)
            if(loopAt in from until until)for(part in 0..3)out+=MusicalEvent(loopAt,part,-2)
        }
        else if (next == null) segment(pattern, startMs, maxOf(from, startMs), until)
        else {
            segment(pattern, startMs, maxOf(from, startMs), minOf(until, switchMs))
            segment(next, switchMs, maxOf(from, switchMs), until,0,0)
            // Release the old pattern before attacks in the new one, even for long notes.
            if (switchMs in from until until) for (part in 0..3) out += MusicalEvent(switchMs, part, -2)
        }
        return out.sortedWith(compareBy<MusicalEvent> { it.atMs }.thenBy { if (it.pitch == -2) 0 else if (it.velocity == 0.0) 1 else 2 })
    }
}

/** A pot only takes control after crossing the software value; endless encoders act relatively. */
class Pickup {
    private var previous: Double? = null
    private var picked = false
    fun reset() { previous = null; picked = false }
    fun accept(hardware: Double, software: Double, relative: Boolean = false): Double? {
        if (relative) return (software + hardware).coerceIn(0.0, 1.0)
        val v = hardware.coerceIn(0.0, 1.0); val old = previous; previous = v
        if (!picked) picked = kotlin.math.abs(v - software) <= .025 || (old != null && (old - software) * (v - software) <= 0)
        return if (picked) v else null
    }
}
