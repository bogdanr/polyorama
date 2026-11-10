package io.github.bogdanr.polyorama.core.instrument

/** Platform-free music state. Phone playback never depends on discovery, pairing or an HTTP API. */
class PortableInstrument(initial:Session=Session(),private val output:Output,origin:Session=initial) {
    interface Output {
        fun configure(session:Session)
        fun event(event:MusicalEvent,live:Boolean)
        fun invalidate(parts:Set<Int>) {}
        fun release(atMs:Long)
    }
    private val history=SessionHistory(initial)
    val session get()=history.session
    var soundOrigin=SoundReset.capture(origin);private set
    val timeline=Timeline()
    var light=LightState();private set
    var focusedModule="main";private set
    var recording=false; private set
    var selected=0; private set
    var view="jam"; private set
    var revision=0L; private set
    private var commandNow=0L
    private var cursor=0L
    private var gesture=0L
    private var parameterGroup=""
    private var parameterAt=0L
    private data class Held(val part:Int,val pitch:Int,val velocity:Double,val at:Long,val pattern:Int,val tick:Int,var capture:Boolean,val take:Long=0)
    private var recordTake=0L
    private val held=LinkedHashMap<String,Held>()
    private val parts=LinkedHashMap<String,Int>()
    init { output.configure(initial) }
    private fun edit(group:String?=null,change:(Session)->Session) {
        val before=session
        if(history.edit(group,change)) { timeline.syncBars(before,session,commandNow);revision++; output.configure(session) }
    }
    private fun partEdit(part:Int,change:(Part)->Part)=edit { s -> s.copy(parts=s.parts.toMutableList().also { it[part]=change(it[part]) }) }
    private fun clipEdit(pattern:Int,part:Int,group:String?=null,change:(Clip)->Clip)=edit(group) { s ->
        s.copy(patterns=s.patterns.toMutableList().also { pats ->
            val p=pats[pattern]; pats[pattern]=p.copy(clips=p.clips.toMutableList().also { it[part]=change(it[part]) })
        })
    }
    private fun finish(h:Held,now:Long) {
        if(!h.capture)return
        val len=((now-h.at)*session.bpm*PPQ/60000).toInt().coerceIn(1,session.patterns[h.pattern].ticks)
        clipEdit(h.pattern,h.part,"take:${h.take}") { it.copy(notes=(it.notes+Note(h.tick,len,h.pitch,h.velocity)).takeLast(512)) }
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
        output.invalidate(setOf(0,1,2,3))
        output.release(now+160); output.release(now)
    }
    fun replace(next:Session,now:Long) { stop(now); history.replace(next);soundOrigin=SoundReset.capture(next);timeline.request(0,now,next.bpm); revision++; output.configure(next) }
    fun rename(name:String)=edit { it.copy(name=name) }
    fun resetSchedule(now:Long,affected:Set<Int>) {
        output.invalidate(affected);cursor=maxOf(now,timeline.startMs)
    }
    fun pump(now:Long) {
        if(!timeline.running)return
        val end=now+100
        val from=maxOf(cursor,now-30)
        if(end>from) for(e in timeline.events(session,from,end))output.event(e,false)
        cursor=maxOf(cursor,end); timeline.settle(now)
    }
    fun command(action:String,args:Map<String,String>,now:Long) {
        commandNow=now
        val source=args["source"] ?: "touch"
        require(source.length in 1..96)
        fun num(key:String,default:Double?=null):Double=args[key]?.toDoubleOrNull()?.also { require(it.isFinite()) } ?: default ?: error("$key required")
        fun int(key:String,default:Int?=null)=num(key,default?.toDouble()).let { require(it==it.toInt().toDouble());it.toInt() }
        val part=int("part",selected).also { require(it in 0..3) }
        if(source !in parts) { require(parts.size<64); parts[source]=part }
        when(action) {
            "open","heartbeat" -> Unit
            "close","stop" -> stop(now)
            "start" -> if(!timeline.running) { timeline.start(now+180);cursor=timeline.startMs }
            "play" -> if(timeline.running)stop(now) else { timeline.start(now+180);cursor=timeline.startMs }
            "record" -> if(recording) { held.values.forEach { finish(it,now) };recording=false } else {
                if(!timeline.running) { timeline.start(now+(240000.0/session.bpm).toLong());cursor=timeline.startMs }
                recordTake++;recording=true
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
                    val tick=Math.floorMod(timeline.position(session,now).toInt(),session.patterns[pattern].ticks)
                    held[key]=Held(part,pitch,velocity,now,pattern,tick,recording && now>=timeline.startMs,recordTake)
                    output.event(MusicalEvent(now,part,pitch,velocity),true)
                }
            }
            "view" -> { val value=args["view"] ?: "jam";require(value in listOf("jam","compose","shape"));view=value }
            "visual_toggle" -> { light=light.copy(screen=!light.screen) }
            "visual_control" -> { light=light.command(args) }
            "focus" -> { focusedModule=args["module"] ?: "main" }
            "visual" -> edit { it.copy(visual=args["visual"] ?: "structure") }
            "loop_range" -> { val a=int("from",0);val b=int("to",0);require(b==0 || b<=session.patterns[timeline.pattern].bars);timeline.requestLoop(a,b,maxOf(now,cursor),session.bpm);output.invalidate(emptySet());cursor=maxOf(now,timeline.startMs) }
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
                    val ps=s.parts.toMutableList().also { it[part]=it[part].withParameter(p,value) }
                    val patterns=s.patterns.toMutableList()
                    if(recording && now>=timeline.startMs) {
                        val index=timeline.pattern;val pat=patterns[index]
                        val tick=Math.floorMod(timeline.position(s,now).toInt(),pat.ticks)
                        val clips=pat.clips.toMutableList();val c=clips[part]
                        clips[part]=c.copy(motions=(c.motions.filterNot { it.parameter==p && it.tick/6==tick/6 }+Motion(tick,p,value)).takeLast(512))
                        patterns[index]=pat.copy(clips=clips)
                    }
                    s.copy(parts=ps,patterns=patterns)
                }
            }
            "bar_mute" -> {
                val bar=int("bar");require(bar in 0 until session.patterns[timeline.pattern].bars)
                clipEdit(timeline.pattern,part) { it.copy(mutedBars=if(bar in it.mutedBars)it.mutedBars-bar else it.mutedBars+bar) }
                // Cancel only queued events. Live keys and current notes remain untouched.
                output.invalidate(emptySet());cursor=maxOf(now,timeline.startMs)
            }
            "reset_sound" -> {
                val scope=args["scope"] ?: "part";require(scope in listOf("part","all"))
                val next=SoundReset.restore(session,soundOrigin,if(scope=="all")null else part)
                if(next!=session) { resetSchedule(now,if(scope=="all")setOf(0,1,2,3) else setOf(part));edit { next } }
            }
            "clear" -> {
                val scope=args["scope"] ?: "bars"
                val pattern=timeline.pattern
                // Validate before releasing or editing anything.
                val next=SongEdits.clear(session,pattern,part,scope,int("from_bar",0),int("bars",1))
                val captured=held.values.filter { h -> (scope=="pattern" || h.part==part) && (scope!="bars" || h.tick in int("from_bar",0)*BAR until (int("from_bar",0)+int("bars",1))*BAR) }
                if(next!=session || captured.any { it.capture }) {
                    captured.forEach { it.capture=false }
                    resetSchedule(now,if(scope=="pattern")setOf(0,1,2,3) else setOf(part))
                    edit { next }
                }
            }
            "edit_note" -> {
                val index=int("index",-1)
                val old=if(index>=0)session.patterns[timeline.pattern].clips[part].notes.getOrNull(index) else null
                val next=SongEdits.note(session,timeline.pattern,part,index,int("tick",old?.tick ?: 0),int("length",old?.length ?: 24),int("pitch",old?.pitch ?: 60),num("velocity",old?.velocity ?: .8),args["remove"]=="1")
                resetSchedule(now,setOf(part));edit { next }
            }
            "delete_notes" -> {
                val indices=args["indices"].orEmpty().split(',').filter { it.isNotEmpty() }.map { it.toInt() }.toSet()
                val clip=session.patterns[timeline.pattern].clips[part]
                require(indices.isNotEmpty() && indices.all { it in clip.notes.indices })
                resetSchedule(now,setOf(part))
                clipEdit(timeline.pattern,part) { it.copy(notes=it.notes.filterIndexed { i,_ -> i !in indices }) }
            }
            "hit" -> {
                require(part==0 && session.parts[part].patch==258)
                partEdit(part) { it.copy(voice=it.voice.copy(hitShape=args["shape"]?.let { v -> v=="1" } ?: it.voice.hitShape,
                    hitFilter=args["filter"]?.let { v -> v=="1" } ?: it.voice.hitFilter)) }
            }
            "voice" -> {
                require(part>0)
                val old=session.parts[part].voice
                val next=old.copy(mode=args["mode"]?.let { VoiceMode.valueOf(it.uppercase()) } ?: old.mode,glideMs=int("glide_ms",old.glideMs),overlapOnly=args["overlap_only"]?.let { it=="1" } ?: old.overlapOnly)
                require(!args.containsKey("glide_ms") || next.glideMs==0 || session.parts[part].patch<128) { "glide requires a subtractive sound" }
                resetSchedule(now,setOf(part));partEdit(part) { it.copy(voice=next) }
            }
            "bypass" -> {
                val fx=InstrumentEffect.valueOf(args["effect"].orEmpty().uppercase())
                partEdit(part) { it.copy(bypassedEffects=if(fx in it.bypassedEffects)it.bypassedEffects-fx else it.bypassedEffects+fx) }
            }
            "clear_solos" -> edit { it.copy(parts=it.parts.map { p ->p.copy(solo=false) }) }
            "patch" -> {
                val patch=int("patch");require(if(part==0)patch==258 else patch in 0..256)
                partEdit(part) { it.copy(patch=patch) }
            }
            "mute" -> partEdit(part) { it.copy(muted=!it.muted) }
            "solo" -> edit { it.toggleSolo(part) }
            "grid" -> edit { it.copy(grid=int("grid")) }
            "tempo" -> { require(!timeline.running) { "stop before changing tempo" }; edit { it.copy(bpm=int("bpm")) } }
            "bars" -> { val bars=int("bars"); edit { it.copy(patterns=it.patterns.toMutableList().also { ps ->ps[timeline.pattern]=ps[timeline.pattern].copy(bars=bars) }) } }
            "undo" -> undoRedo(false,now)
            "redo" -> undoRedo(true,now)
            else -> error("unsupported control: $action")
        }
    }
    private fun undoRedo(redo:Boolean,now:Long) {
        val before=session;val target=(if(redo)history.redoTarget else history.undoTarget) ?: return
        val barsOnly=before.copy(patterns=before.patterns.mapIndexed { pi,p -> p.copy(clips=p.clips.mapIndexed { ci,c -> c.copy(mutedBars=target.patterns[pi].clips[ci].mutedBars) }) })==target
        // Finalize captured keys before changing the history they belong to.
        if(!barsOnly) {
            val keepPlaying=timeline.running && before.bpm==target.bpm && before.patterns.map { it.bars }==target.patterns.map { it.bars }
            if(keepPlaying){held.keys.toList().forEach { release(it,now) };recording=false;resetSchedule(now,setOf(0,1,2,3));output.release(now)}
            else { resetSchedule(now,setOf(0,1,2,3));stop(now) }
        }
        if(!(if(redo)history.redo() else history.undo()))return
        if(barsOnly) { timeline.syncBars(before,session,now);output.invalidate(emptySet());cursor=maxOf(now,timeline.startMs) }
        revision++;output.configure(session)
    }
    fun snapshot(now:Long):Map<String,Any?> = mapOf("local" to true,"active" to true,"show_ms" to now,
        "bar_states" to timeline.barState(session,now),
        "visual_state" to light.json(),"focused_module" to focusedModule,
        "can_undo" to history.canUndo,"can_redo" to history.canRedo,
        "loop" to timeline.loopState(),"revision" to revision,"session" to session.json(),"running" to timeline.running,"start_ms" to timeline.startMs,
        "pattern" to timeline.pattern,"pending" to timeline.pending,"recording" to recording,"selected" to selected,"view" to view,
        "held" to held.values.map { mapOf("part" to it.part,"pitch" to it.pitch,"velocity" to it.velocity,"at" to it.at) },
        "surfaces" to parts.map { (id,p)->mapOf("id" to id,"part" to p,"command" to false,"label" to "") },
        "members" to emptyList<Any>(),"takes" to emptyList<Any>(),"kinect" to mapOf("enabled" to false),"error" to "")
}
