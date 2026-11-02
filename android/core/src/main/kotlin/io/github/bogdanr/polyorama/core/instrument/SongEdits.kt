package io.github.bogdanr.polyorama.core.instrument

/** Pure edits preserve original timing outside the explicitly chosen range. */
object SongEdits {
    fun clear(s:Session,pattern:Int,part:Int,scope:String,fromBar:Int=0,bars:Int=1):Session {
        require(pattern in 0..7 && part in 0..3)
        require(scope in listOf("bars","part","part_all","pattern"))
        if(scope=="bars")require(fromBar>=0 && bars>=1 && fromBar+bars<=s.patterns[pattern].bars)
        return s.copy(patterns=s.patterns.mapIndexed { i,p ->
            if(i!=pattern && scope!="part_all")p else p.copy(clips=p.clips.mapIndexed { j,c ->
                if(j!=part && scope!="pattern")c else if(scope!="bars")Clip(mutedBars=c.mutedBars) else {
                    val a=fromBar*BAR;val b=(fromBar+bars)*BAR
                    c.copy(notes=c.notes.flatMap { n ->
                        val end=n.tick+n.length
                        if(end<=a || n.tick>=b)listOf(n) else buildList {
                            if(n.tick<a)add(n.copy(length=a-n.tick))
                            if(end>b && b<p.ticks)add(n.copy(tick=b,length=end-b))
                        }
                    },motions=c.motions.filterNot { it.tick in a until b })
                }
            })
        })
    }
    fun note(s:Session,pattern:Int,part:Int,index:Int,tick:Int,length:Int,pitch:Int,velocity:Double,remove:Boolean=false):Session {
        require(pattern in 0..7 && part in 0..3)
        val p=s.patterns[pattern];val clip=p.clips[part]
        require(index in -1 until clip.notes.size)
        val notes=clip.notes.toMutableList()
        if(remove) { require(index>=0);notes.removeAt(index) }
        else {
            require(tick in 0 until p.ticks && length in 1..p.ticks)
            val n=Note(tick,length,pitch,velocity)
            if(index<0) { require(notes.size<512);notes+=n } else notes[index]=n
        }
        return s.copy(patterns=s.patterns.toMutableList().also { ps -> ps[pattern]=p.copy(clips=p.clips.toMutableList().also { it[part]=clip.copy(notes=notes) }) })
    }
}
