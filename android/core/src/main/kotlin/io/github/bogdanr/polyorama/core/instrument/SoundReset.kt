package io.github.bogdanr.polyorama.core.instrument

/** The loaded sound is independent of later saves, performance mutes and musical edits. */
object SoundReset {
    fun capture(s:Session)=s.copy(name="",parts=s.parts.map { it.copy(muted=false,solo=false,unit="",parameters=it.parameters.filterKeys { key -> key!=Parameter.AZIMUTH }) },
        patterns=s.patterns.map { p -> p.copy(clips=p.clips.map { it.copy(notes=emptyList(),mutedBars=emptySet(),motions=it.motions.filter { m ->m.parameter!=Parameter.AZIMUTH }) }) })
    fun recover(current:Session,saved:Session?,stored:Session?):Session {
        val demo=if(stored==null && saved==null)PreviewJams.catalogue().asSequence().map { PreviewJams.create(it.getValue("id") as String) }.firstOrNull { it.name==current.name } else null
        return capture(stored ?: saved ?: demo ?: Session())
    }
    fun restore(s:Session,origin:Session,part:Int?):Session {
        require(part==null || part in 0..3)
        return s.copy(parts=s.parts.mapIndexed { i,p ->
            if(part!=null && i!=part)p else { val base=origin.parts[i]
                p.copy(patch=base.patch,parameters=base.parameters.filterKeys { it!=Parameter.AZIMUTH }+p.parameters.filterKeys { it==Parameter.AZIMUTH },voice=base.voice,bypassedEffects=base.bypassedEffects)
            }
        },patterns=s.patterns.mapIndexed { pi,p -> p.copy(clips=p.clips.mapIndexed { i,c ->
            if(part!=null && i!=part)c else {
                val spatial=c.motions.filter { it.parameter==Parameter.AZIMUTH }
                val sound=origin.patterns[pi].clips[i].motions.filter { it.parameter!=Parameter.AZIMUTH && it.tick<p.ticks }.take(512-spatial.size)
                c.copy(motions=(spatial+sound).sortedBy { it.tick })
            }
        }) })
    }
}
