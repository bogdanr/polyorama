package io.github.bogdanr.polyorama.core.instrument

import io.github.bogdanr.polyorama.core.mood.MiniJson

enum class VoiceMode { POLY, MONO, LEGATO }
data class VoiceSettings(val mode:VoiceMode=VoiceMode.POLY,val glideMs:Int=0,val overlapOnly:Boolean=true,val hitShape:Boolean=false,val hitFilter:Boolean=false) {
    init { require(glideMs in 0..2000) }
}
enum class InstrumentEffect(val parameter:Parameter) {
    DRIVE(Parameter.DRIVE),CHORUS(Parameter.CHORUS),DELAY(Parameter.DELAY),REVERB(Parameter.REVERB)
}

/** Isolated preview format. Session.encode() still writes the exact legacy v1 document. */
object PreviewSong {
    fun settings(s:Session)=s.parts.map { p -> mapOf("mode" to p.voice.mode.name.lowercase(),
        "glide_ms" to p.voice.glideMs,"overlap_only" to p.voice.overlapOnly,"hit_shape" to p.voice.hitShape,"hit_filter" to p.voice.hitFilter,
        "bypassed" to p.bypassedEffects.map { it.name.lowercase() }.sorted()) }
    fun json(s:Session):Map<String,Any?> = mapOf("format" to "polyorama.instrument.preview","version" to 2,
        "session" to s.json(),"settings" to settings(s),"muted_bars" to s.patterns.map { p -> p.clips.map { it.mutedBars.sorted() } })
    fun encode(s:Session)=MiniJson.write(json(s))
    fun decode(text:String):Session {
        require(text.length<=4_200_000)
        val o=MiniJson.obj(text)
        if(o["format"]=="polyorama.instrument")return Session.fromJson(o)
        require(o["format"]=="polyorama.instrument.preview" && (o["version"] as? Number)?.toInt() in 1..2)
        val base=Session.fromJson(o["session"] as? Map<*,*> ?: error("session required"))
        val settings=o["settings"] as? List<*> ?: error("settings required")
        require(settings.size==4)
        val masks=o["muted_bars"] as? List<*>
        if(masks!=null)require(masks.size==8)
        val restored=base.copy(patterns=base.patterns.mapIndexed { pi,p ->
            val row=masks?.get(pi) as? List<*>
            if(masks!=null)require(row?.size==4)
            p.copy(clips=p.clips.mapIndexed { ci,c ->
                val bars=row?.get(ci) as? List<*> ?: emptyList<Any>()
                require(bars.size<=8)
                c.copy(mutedBars=bars.map { v -> val n=(v as? Number)?.toDouble() ?: error("bar required");require(n==n.toInt().toDouble() && n.toInt() in 0..7);n.toInt() }.toSet())
            })
        })
        return restored.copy(parts=base.parts.mapIndexed { i,p ->
            val v=settings[i] as? Map<*,*> ?: error("voice required")
            val glide=(v["glide_ms"] as? Number)?.toDouble() ?: 0.0
            require(glide.isFinite() && glide==glide.toInt().toDouble())
            val effects=v["bypassed"] as? List<*> ?: emptyList<Any>()
            require(effects.size<=4)
            p.copy(voice=VoiceSettings(VoiceMode.valueOf(v["mode"].toString().uppercase()),glide.toInt(),v["overlap_only"]!=false,v["hit_shape"]==true,v["hit_filter"]==true),
                bypassedEffects=effects.map { InstrumentEffect.valueOf(it.toString().uppercase()) }.toSet())
        })
    }
    fun starter(id:String="french_house"):Session = PreviewJams.create(id)
}
