package io.github.bogdanr.polyorama.core.instrument

/** Platform-free music state. Phone playback never depends on discovery, pairing or an HTTP API. */
class PortableInstrument(initial:Session=Session(),private val output:Output) {
    interface Output {
        fun configure(session:Session)
        fun event(event:MusicalEvent,live:Boolean)
        fun release(atMs:Long)
    }
    private val history=SessionHistory(initial)
    val session get()=history.session
    val timeline=Timeline()
    var recording=false; private set
    var selected=0; private set
    var view="jam"; private set
    var revision=0L; private set
    private var cursor=0L
    private var gesture=0L
    private var parameterGroup=""
    private var parameterAt=0L
    private data class Held(val part:Int,val pitch:Int,val velocity:Double,val at:Long,val pattern:Int,val tick:Int,var capture:Boolean)
    private val held=LinkedHashMap<String,Held>()
    private val parts=LinkedHashMap<String,Int>()
    init { output.configure(initial) }
    private fun edit(group:String?=null,change:(Session)->Session) {
        if(history.edit(group,change)) { revision++; output.configure(session) }
    }
    private fun partEdit(part:Int,change:(Part)->Part)=edit { s -> s.copy(parts=s.parts.toMutableList().also { it[part]=change(it[part]) }) }
    private fun clipEdit(pattern:Int,part:Int,change:(Clip)->Clip)=edit { s ->
        s.copy(patterns=s.patterns.toMutableList().also { pats ->
            val p=pats[pattern]; pats[pattern]=p.copy(clips=p.clips.toMutableList().also { it[part]=change(it[part]) })
        })
    }
    private fun finish(h:Held,now:Long) {
        if(!h.capture)return
        val len=((now-h.at)*session.bpm*PPQ/60000).toInt().coerceIn(1,session.patterns[h.pattern].ticks)
        clipEdit(h.pattern,h.part) { it.copy(notes=(it.notes+Note(h.tick,len,h.pitch,h.velocity)).takeLast(512)) }
        h.capture=false
    }
    fun disconnect(source:String,now:Long) {
        held.keys.filter { it.startsWith("$source:") }.toList().forEach { release(it,now) }
    }
    private fun release(key:String,now:Long) {
        val h=held.remove(key) ?: return
        finish(h,now)
        if(held.values.none { it.part==h.part && it.pitch==h.pitch })output.event(MusicalEvent(now,h.part,h.pitch),true)
    }
    fun stop(now:Long) {
        held.keys.toList().forEach { release(it,now) }
        timeline.stop(); recording=false
        output.release(now+160); output.release(now)
    }
    fun replace(next:Session,now:Long) { stop(now); history.replace(next); revision++; output.configure(next) }
    fun rename(name:String)=edit { it.copy(name=name) }
    fun pump(now:Long) {
        if(!timeline.running)return
        val end=now+100
        val from=maxOf(cursor,now-30)
        if(end>from) for(e in timeline.events(session,from,end))output.event(e,false)
        cursor=maxOf(cursor,end); timeline.settle(now)
    }
    fun command(action:String,args:Map<String,String>,now:Long) {
        val source=args["source"] ?: "touch"
        require(source.length in 1..96)
        fun num(key:String,default:Double?=null):Double=args[key]?.toDoubleOrNull()?.also { require(it.isFinite()) } ?: default ?: error("$key required")
        fun int(key:String,default:Int?=null)=num(key,default?.toDouble()).let { require(it==it.toInt().toDouble());it.toInt() }
        val part=int("part",parts[source] ?: selected).also { require(it in 0..3) }
        if(source !in parts) { require(parts.size<64); parts[source]=part }
        when(action) {
            "open","heartbeat" -> Unit
            "close","stop" -> stop(now)
            "play" -> if(timeline.running)stop(now) else { timeline.start(now+180);cursor=timeline.startMs }
            "record" -> if(recording) { held.values.forEach { finish(it,now) };recording=false } else {
                if(!timeline.running) { timeline.start(now+(240000.0/session.bpm).toLong());cursor=timeline.startMs }
                recording=true
            }
            "select" -> { parts[source]=part;selected=part }
            "disconnect" -> disconnect(source,now)
            "note" -> {
                val pitch=int("pitch").also { require(it in 0..127) }
                val velocity=num("velocity",.8).also { require(it in 0.0..1.0) }
                val key="$source:$pitch"
                release(key,now)
                if(velocity>0) {
                    parts[source]=part
                    val pattern=timeline.pattern
                    val tick=Math.floorMod(timeline.tick(now,session.bpm).toInt(),session.patterns[pattern].ticks)
                    held[key]=Held(part,pitch,velocity,now,pattern,tick,recording && now>=timeline.startMs)
                    output.event(MusicalEvent(now,part,pitch,velocity),true)
                }
            }
            "view" -> { val value=args["view"] ?: "jam";require(value in listOf("jam","compose","shape"));view=value }
            "visual" -> edit { it.copy(visual=args["visual"] ?: "structure") }
            "pattern" -> timeline.request(int("pattern"),maxOf(now,cursor),session.bpm)
            "duplicate" -> {
                val dst=int("pattern").also { require(it in 0..7) }
                edit { it.copy(patterns=it.patterns.toMutableList().also { pats -> pats[dst]=pats[timeline.pattern] }) }
            }
            "step" -> {
                val index=timeline.pattern; val tick=int("tick").also { require(it in 0 until session.patterns[index].ticks) }
                val pitch=int("pitch",if(part==0)36 else 48).also { require(it in 0..127) }
                val length=int("length",24)
                clipEdit(index,part) { c ->
                    val existing=c.notes.any { it.pitch==pitch && it.tick==tick }
                    c.copy(notes=if(existing)c.notes.filterNot { it.pitch==pitch && it.tick==tick } else (c.notes+Note(tick,length,pitch)).takeLast(512))
                }
            }
            "parameter" -> {
                val p=Parameter.valueOf(args["parameter"].orEmpty().uppercase());val value=p.clamp(num("value"))
                val group="$source:$part:$p"
                if(group!=parameterGroup || now-parameterAt>400)gesture++
                parameterGroup=group;parameterAt=now
                edit("$group:$gesture") { s ->
                    val ps=s.parts.toMutableList().also { it[part]=it[part].copy(parameters=it[part].parameters+(p to value)) }
                    val patterns=s.patterns.toMutableList()
                    if(recording && now>=timeline.startMs) {
                        val index=timeline.pattern;val pat=patterns[index]
                        val tick=Math.floorMod(timeline.tick(now,s.bpm).toInt(),pat.ticks)
                        val clips=pat.clips.toMutableList();val c=clips[part]
                        clips[part]=c.copy(motions=(c.motions.filterNot { it.parameter==p && it.tick/6==tick/6 }+Motion(tick,p,value)).takeLast(512))
                        patterns[index]=pat.copy(clips=clips)
                    }
                    s.copy(parts=ps,patterns=patterns)
                }
            }
            "patch" -> {
                val patch=int("patch");require(if(part==0)patch==258 else patch in 0..256)
                partEdit(part) { it.copy(patch=patch) }
            }
            "mute" -> partEdit(part) { it.copy(muted=!it.muted) }
            "solo" -> partEdit(part) { it.copy(solo=!it.solo) }
            "grid" -> edit { it.copy(grid=int("grid")) }
            "tempo" -> { require(!timeline.running) { "stop before changing tempo" }; edit { it.copy(bpm=int("bpm")) } }
            "bars" -> { val bars=int("bars"); edit { it.copy(patterns=it.patterns.toMutableList().also { ps ->ps[timeline.pattern]=ps[timeline.pattern].copy(bars=bars) }) } }
            "undo" -> { stop(now);if(history.undo()) { revision++;output.configure(session) } }
            "redo" -> { stop(now);if(history.redo()) { revision++;output.configure(session) } }
            else -> error("unsupported control: $action")
        }
    }
    fun snapshot(now:Long):Map<String,Any?> = mapOf("local" to true,"active" to true,"show_ms" to now,
        "revision" to revision,"session" to session.json(),"running" to timeline.running,"start_ms" to timeline.startMs,
        "pattern" to timeline.pattern,"pending" to timeline.pending,"recording" to recording,"selected" to selected,"view" to view,
        "surfaces" to parts.map { (id,p)->mapOf("id" to id,"part" to p,"command" to false,"label" to "") },
        "members" to emptyList<Any>(),"takes" to emptyList<Any>(),"kinect" to mapOf("enabled" to false),"error" to "")
}
