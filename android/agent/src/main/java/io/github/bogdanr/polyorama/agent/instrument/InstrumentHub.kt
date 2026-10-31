package io.github.bogdanr.polyorama.agent.instrument

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import io.github.bogdanr.polyorama.agent.*
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.instrument.*
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.synth.Synth
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The music keeps running when a surface or renderer goes away. All edits serialize here. */
class InstrumentHub(private val svc: AgentService) {
    data class Reply(val code: Int, val body: String)
    data class Held(val part: Int, val pitch: Int, val velocity: Double, val at: Long,
        val pattern: Int, val tick: Int, var capture: Boolean)
    private val dir = File(svc.filesDir, "instrument").apply { mkdirs() }
    private val recovery = AtomicFile(File(dir, "recovery.json"))
    private val profiles = File(dir, "surfaces.json")
    private val history = SessionHistory(runCatching { recovery.openRead().use { Session.decode(it.bufferedReader().readText()) } }.getOrDefault(Session()))
    val session: Session @Synchronized get() = history.session
    val timeline = Timeline()
    private val surfaces = LinkedHashMap<String, Surface>()
    private val held = LinkedHashMap<String, Held>()
    private val sound = InstrumentSound()
    private val clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "instrument-clock").apply { isDaemon = true } }
    private val io = Executors.newFixedThreadPool(3)
    private val inputIo = java.util.concurrent.ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(128),
        { r -> Thread(r,"instrument-input").apply { isDaemon=true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
    private val main = Handler(Looper.getMainLooper())
    private val liveBusy = java.util.concurrent.ConcurrentHashMap<String, AtomicBoolean>()
    private val busy = java.util.concurrent.ConcurrentHashMap<String, AtomicBoolean>()
    private val kinect = InstrumentKinect(this, svc)
    private val usb = InstrumentMidi(svc, this)
    private var timerStarted = false
    private var ticker:java.util.concurrent.ScheduledFuture<*>? = null
    private var stopAt=0L
    private var cursor = 0L
    private var revision = 0L
    private var syncSequence = 0L
    private val order=SnapshotOrder()
    private val runId=java.util.UUID.randomUUID().toString()
    private val runBorn=svc.showMs()
    private var receivedLive = -1L
    private var liveSequence = 0L
    private var remoteHeld: List<Map<String,Any?>> = emptyList()
    private var takeCache: List<Map<String,String>> = scanTakes()
    private fun scanTakes(): List<Map<String,String>> = dir.listFiles().orEmpty()
        .filter { Regex("take-[0-9]+\\.json").matches(it.name) }.sortedByDescending { it.name }.take(100)
        .map { mapOf("id" to it.nameWithoutExtension,"name" to runCatching { Session.decode(it.readText()).name }.getOrDefault("")) }
    private fun liveData(): List<Map<String,Any?>> = held.values.map { mapOf("part" to it.part,"pitch" to it.pitch,"velocity" to it.velocity,"at" to it.at) }
    @Synchronized fun liveNotes(): List<Map<String,Any?>> = if(coordinator==svc.store.unitId)liveData() else remoteHeld
    private fun broadcastLive() {
        if(coordinator!=svc.store.unitId)return
        val data=MiniJson.write(mapOf("run" to runId,"sequence" to ++liveSequence,"held" to liveData()))
        for(member in members().filter { it.unitId!=coordinator }) {
            val gate=liveBusy.getOrPut(member.unitId) { AtomicBoolean() }
            if(gate.compareAndSet(false,true))io.execute {
                try { val addr=svc.store.addrOf(member.unitId)
                    if(addr!=null)Peers.request(addr,"POST","/api/instrument/live",500,form(mapOf("action" to "live","data" to data)).toByteArray())
                } finally { gate.set(false) }
            }
        }
    }
    private var savedRevision = -1L
    private var lastSave = 0L
    private var lastSync = 0L
    private var lastLeaderSeen = 0L
    private var showScreens = false
    private var screenEpoch = 0L
    private var shownEpoch = -1L
    private var coordinator = ""
    private var closed = false
    private var roomOutput = false
    private var roomDelayMs=0L
    @Volatile private var roomSession = history.session
    @Volatile private var roomOrigin = 0L
    @Volatile private var roomPattern = 0
    private val stems = Array(4) { FloatArray(960) }
    private val stemCursor = Array(4) { longArrayOf(-1) }
    private fun attachRoomOutput() {
        roomOutput = !svc.roomAudio.setup()?.feedsOf(svc.store.unitId).isNullOrEmpty()
        Synth.captureInstrumentBuses(roomOutput)
        if (roomOutput) svc.roomAudio.instrumentFeed { mix, atSample, frames ->
            val s = roomSession; val pat = s.patterns[roomPattern]
            val tick = Math.floorMod(((atSample/48.0-roomOrigin)*s.bpm*PPQ/60000).toInt(), pat.ticks)
            for (part in 0..3) {
                val buf=stems[part]; val n=Synth.readInstrumentBus(4+part,buf,stemCursor[part])
                if(n<frames)java.util.Arrays.fill(buf,n,frames,0f)
                val p=s.parts[part]
                var position=p.value(Parameter.AZIMUTH); var latest=-1
                for(m in pat.clips[part].motions) if(m.parameter==Parameter.AZIMUTH && m.tick<=tick && m.tick>latest) { position=m.value; latest=m.tick }
                val fixed=p.unit.takeIf { it.isNotEmpty() }?.let { unit -> mix.setup.speakers.firstOrNull { it.on && !it.ch.isLfe && it.feed?.unit==unit }?.az }
                val az=fixed ?: (position*360-180)
                mix.addPanned(buf,frames,az,az,1.0)
            }
        }
    }
    @Volatile var active = false; private set
    @Volatile var recording = false; private set
    @Volatile var view = "jam"; private set
    @Volatile var controlWall = ""; private set
    @Volatile var error = ""; private set
    @Volatile var hint = ""; private set
    @Volatile var focusedParameter = Parameter.ATTACK; private set
    @Volatile var selected = 0; private set
    val isControlWall get() = controlWall == svc.store.unitId

    private fun startTimer() {
        if (timerStarted) return
        timerStarted = true
        ticker=clock.scheduleAtFixedRate({ try { pump() } catch (e: Exception) { error = e.message.orEmpty(); CrashLog.caught("instrument pump", e) } }, 0, 12, TimeUnit.MILLISECONDS)
    }
    private fun members() = svc.store.members().filter { it.room == svc.room.myRoom() }.sortedBy { it.wall }
    private fun profileId(id:String)=if(id.startsWith("midi:usb:"))id.substringBeforeLast(':') else id
    private fun surface(id: String): Surface {
        require(id.length in 1..96)
        return surfaces[id] ?: Surface(id).also { s ->
            if(surfaces.size>=64)surfaces.values.firstOrNull { svc.showMs()-it.seenMs>60000 && held.keys.none { key -> key.startsWith("${it.id}:") } }?.let { surfaces.remove(it.id) }
            require(surfaces.size < 64) { "too many surfaces" }
            s.learnTrigger=id.startsWith("midi:")
            runCatching {
                val all = MiniJson.obj(profiles.readText()); val p = all[profileId(id)] as? Map<*, *> ?: return@runCatching
                s.learnTrigger=false
                s.triggerA = (p["a"] as? Number)?.toInt()?.coerceIn(0,127) ?: 36
                s.triggerB = (p["b"] as? Number)?.toInt()?.coerceIn(0,127) ?: 84
                (p["cc"] as? Map<*, *>)?.forEach { (k,v) -> s.controls[k.toString().toInt()] = Parameter.valueOf(v.toString()) }
            }
            surfaces[id] = s
        }
    }
    private fun saveProfiles() {
        val data = surfaces.values.associate { s -> profileId(s.id) to mapOf("a" to s.triggerA, "b" to s.triggerB, "cc" to s.controls.mapKeys { it.key.toString() }.mapValues { it.value.name }) }
        val file = AtomicFile(profiles); val stream = file.startWrite()
        try { stream.write(MiniJson.write(data).toByteArray()); file.finishWrite(stream) } catch (e: Exception) { file.failWrite(stream); throw e }
    }
    @Synchronized private fun begin() {
        if (active) return
        require(!closed)
        active = true; coordinator = svc.store.unitId; controlWall = coordinator
        sound.start(); sound.configure(session); attachRoomOutput(); usb.start(); startTimer(); if(svc.cluster.kinectSource()) kinect.start()
    }
    @Synchronized fun open() {
        if(active && coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "control_wall","unit" to svc.store.unitId)); shownEpoch=-1; openScreen(); return }
        begin(); showScreens = true; screenEpoch = svc.showMs(); openScreen()
    }
    private fun openScreen() {
        if (!showScreens || shownEpoch == screenEpoch) return
        shownEpoch = screenEpoch
        main.post { svc.startActivity(Intent(svc, InstrumentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }
    @Synchronized fun pauseWall() { kinect.pause() }
    @Synchronized fun shutdown() {
        if (closed) return
        closed = true; usb.stop(); active = false; timeline.stop(); kinect.stop(); svc.roomAudio.instrumentFeed(null); Synth.captureInstrumentBuses(false); sound.stop(); clock.shutdownNow(); inputIo.shutdownNow(); io.shutdownNow()
        persist()
    }
    private fun edit(group: String? = null, f: (Session) -> Session) {
        if (history.edit(group, f)) { revision++; sound.configure(session) }
    }
    private fun partEdit(p: Int, f: (Part) -> Part) = edit { s -> s.copy(parts = s.parts.toMutableList().also { it[p] = f(it[p]) }) }
    private fun clipEdit(pattern: Int, part: Int, f: (Clip) -> Clip) = edit { s ->
        s.copy(patterns = s.patterns.toMutableList().also { pats ->
            val p = pats[pattern]; pats[pattern] = p.copy(clips = p.clips.toMutableList().also { it[part] = f(it[part]) })
        })
    }
    private fun persist() {
        if (savedRevision == revision) return
        val stream = recovery.startWrite()
        try { stream.write(session.encode().toByteArray()); recovery.finishWrite(stream); savedRevision = revision }
        catch (e: Exception) { recovery.failWrite(stream); throw e }
    }
    private fun recordRelease(h: Held, now: Long) {
        if (!h.capture) return
        val length = ((now-h.at) * session.bpm * PPQ / 60000).toInt().coerceIn(1, session.patterns[h.pattern].ticks)
        clipEdit(h.pattern, h.part) { c -> c.copy(notes = (c.notes + Note(h.tick, length, h.pitch, h.velocity)).takeLast(512)) }
        h.capture = false
    }
    private fun stopNotes(at: Long = -1) {
        for (h in held.values) { recordRelease(h, svc.showMs()); sound.note(h.part, h.pitch, 0.0, live = true) }
        held.clear(); surfaces.values.forEach { it.held.clear(); it.sustained.clear(); it.sustain = false }
        sound.release(atMs = at)
    }
    private fun transportStop() {
        timeline.stop(); recording = false
        // Queue final releases after any attacks already handed to AMY, before clearing held state.
        sound.release(atMs = sound.engineAt(svc.showMs()+180, svc.showMs()))
        stopNotes()
    }
    @Synchronized fun disconnect(source: String) {
        if(active && coordinator!=svc.store.unitId)forwardAsync(mapOf("action" to "disconnect","source" to source))
        held.filterKeys { it.startsWith("$source:") }.keys.toList().forEach { releaseKey(it) }
        surfaces[source]?.let { it.down.clear(); it.held.clear(); it.sustain = false; it.sustained.clear() }
    }
    private fun releaseKey(key: String) {
        val h = held.remove(key) ?: return
        recordRelease(h, svc.showMs())
        if (held.values.none { it.part == h.part && it.pitch == h.pitch }) sound.note(h.part, h.pitch, 0.0, live = true)
        broadcastLive()
    }
    @Synchronized fun note(source: String, pitch: Int, velocity: Double) {
        if(active && coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "note","source" to source,"part" to surface(source).part.toString(),"pitch" to pitch.toString(),"velocity" to velocity.toString())); return }
        require(pitch in 0..127 && velocity.isFinite() && velocity in 0.0..1.0)
        if (!active) return
        val s = surface(source); s.seenMs = svc.showMs()
        val key = "$source:$pitch"
        if (velocity == 0.0) { releaseKey(key); return }
        releaseKey(key)
        val now = svc.showMs(); val pattern = timeline.pattern
        val tick = Math.floorMod(timeline.tick(now, session.bpm).toInt(), session.patterns[pattern].ticks)
        held[key] = Held(s.part, pitch, velocity, now, pattern, tick, recording && now >= timeline.startMs)
        sound.note(s.part, pitch, velocity, live = true)
        broadcastLive()
    }
    private var parameterGroup = ""
    private var parameterAt = 0L
    private var gesture = 0L
    @Synchronized fun setParameter(source: String, p: Parameter, value: Double) {
        if(active && coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "parameter","source" to source,"part" to surface(source).part.toString(),"parameter" to p.name.lowercase(),"value" to value.toString())); return }
        val surface = surface(source); surface.parameter=p; focusedParameter=p; val v=p.clamp(value); val part=surface.part
        if(kotlin.math.abs(session.parts[part].value(p)-v)<.003)return
        val now=svc.showMs(); val group=if(source.startsWith("kinect:"))source else "$source:$part:$p"
        if(group!=parameterGroup || now-parameterAt>400)gesture++
        parameterGroup=group; parameterAt=now
        edit("$group:$gesture") { s ->
            val parts=s.parts.toMutableList().also { it[part]=it[part].copy(parameters=it[part].parameters+(p to v)) }
            val patterns=s.patterns.toMutableList()
            if(recording && now>=timeline.startMs) {
                val index=timeline.pattern; val pat=patterns[index]
                val tick=Math.floorMod(timeline.tick(now,s.bpm).toInt(),pat.ticks)
                val clips=pat.clips.toMutableList(); val c=clips[part]
                clips[part]=c.copy(motions=(c.motions.filterNot { it.parameter==p && it.tick/6==tick/6 }+Motion(tick,p,v)).takeLast(512))
                patterns[index]=pat.copy(clips=clips)
            }
            s.copy(parts=parts,patterns=patterns)
        }
    }
    @Synchronized fun midi(source: String, status: Int, a: Int, b: Int): Boolean {
        if (!active) return false
        if (coordinator != svc.store.unitId) {
            forwardAsync(mapOf("action" to "midi", "source" to source, "status" to status.toString(), "a" to a.toString(), "b" to b.toString())); return true
        }
        val s = surface(source); s.seenMs = svc.showMs()
        when (status and 0xf0) {
            0x90, 0x80 -> {
                val on = status and 0xf0 == 0x90 && b > 0
                if (on) s.down += a else s.down -= a
                if (s.learnTrigger) {
                    if (on && a !in s.learnedTrigger) s.learnedTrigger += a
                    if (s.learnedTrigger.size == 2) { s.triggerA=s.learnedTrigger[0]; s.triggerB=s.learnedTrigger[1]; s.learnTrigger=false; saveProfiles() }
                    return true
                }
                if (s.command) {
                    if (on && a != s.triggerA && a != s.triggerB) command(s, a % 12)
                    if (!on) { s.held.remove(a); releaseKey("$source:$a") }
                } else if (on) { s.held[a] = s.part to a; note(source,a,b/127.0) }
                else if (s.sustain) s.sustained += a else { s.held.remove(a); note(source,a,0.0) }
            }
            0xB0 -> {
                if (a == 64) {
                    s.sustain = b >= 64
                    if (!s.sustain) { s.sustained.toList().forEach { note(source,it,0.0) }; s.sustained.clear() }
                } else if (a in listOf(120,123)) disconnect(source)
                else {
                    val p = s.controls[a] ?: when(a) { 1,74 -> Parameter.CUTOFF; 71 -> Parameter.RESONANCE; 7 -> Parameter.LEVEL; 10 -> Parameter.PAN; 91 -> Parameter.REVERB; else -> null }
                    if (p != null) s.pots.getOrPut(a) { Pickup() }.accept(b/127.0, session.parts[s.part].value(p))?.let { setParameter(source,p,it) }
                }
            }
            0xE0 -> {
                // AMY currently applies pitch bend globally, even with a synth address.
                // Do not bend other players or apps through the shared engine.
            }
        }
        return true
    }
    @Synchronized fun kinectEngaged(unit:String) {
        if(coordinator==svc.store.unitId)controlWall=unit
        else forwardAsync(mapOf("action" to "control_wall","unit" to unit))
    }
    @Synchronized fun needsSurfaceLabel(id:String)=active && surface(id).label.isBlank()
    @Synchronized fun labelSurface(id:String,label:String) { if(active)surface(id).label=label.take(80) }
    @Synchronized fun surfacePage(id:String)=surface(id).page
    @Synchronized fun surfacePart(id: String) = surface(id).part
    @Synchronized fun kinectCommand(source:String, key: Int) {
        if(coordinator!=svc.store.unitId)forwardAsync(mapOf("action" to "kinect_command","source" to source,"key" to key.toString()))
        else command(surface(source),key)
    }
    private fun command(s: Surface, key: Int) {
        if(s.page==1) {
            when(key) {
                0 -> { saveCheckpoint(""); s.takeIndex=0 }
                1 -> s.takeIndex=(s.takeIndex-1).coerceAtLeast(0)
                2 -> s.takeIndex=(s.takeIndex+1).coerceAtMost(maxOf(0,takeCache.lastIndex))
                3 -> takeCache.getOrNull(s.takeIndex)?.get("id")?.let { id ->
                    val next=Session.decode(File(dir,"$id.json").readText()); transportStop(); history.replace(next); revision++; sound.configure(session); s.page=0
                }
                4,11 -> s.page=0
            }
            return
        }
        when(key) {
            0 -> s.part = (s.part+1)%4
            1 -> s.part = (s.part+3)%4
            2 -> if (timeline.running) transportStop() else { timeline.start(svc.showMs()+300); cursor=timeline.startMs }
            3 -> toggleRecord()
            4 -> { history.undo(); revision++; sound.configure(session) }
            5 -> { history.redo(); revision++; sound.configure(session) }
            6 -> { s.parameter = Parameter.values()[(s.parameter.ordinal+1)%Parameter.values().size] }
            7 -> setParameter(s.id,s.parameter,session.parts[s.part].value(s.parameter)-.05)
            8 -> setParameter(s.id,s.parameter,session.parts[s.part].value(s.parameter)+.05)
            9 -> view = listOf("jam","compose","shape")[(listOf("jam","compose","shape").indexOf(view)+1)%3]
            10 -> timeline.request((timeline.pattern+1)%8, maxOf(svc.showMs(),cursor),session.bpm)
            11 -> { s.page=1; s.takeIndex=0 }
        }
        selected=s.part
    }
    private fun toggleRecord() {
        if (recording) { held.values.forEach { recordRelease(it,svc.showMs()) }; recording=false }
        else {
            if (!timeline.running) { timeline.start(svc.showMs()+(240000.0/session.bpm).toLong()); cursor=timeline.startMs }
            recording=true
        }
    }
    private fun saveCheckpoint(name: String): String {
        require(name.length<=80)
        held.values.forEach { recordRelease(it,svc.showMs()) }
        if (name.isNotBlank()) edit { it.copy(name=name) }
        persist()
        val id = "take-${System.currentTimeMillis()}"
        val f = AtomicFile(File(dir,"$id.json")); val out=f.startWrite()
        try { out.write(session.encode().toByteArray()); f.finishWrite(out) } catch(e:Exception) { f.failWrite(out); throw e }
        takeCache=scanTakes()
        return id
    }
    private fun forwardAsync(q: Map<String,String>) {
        if(closed)return
        val addr=svc.store.addrOf(coordinator) ?: return
        try { inputIo.execute { Peers.request(addr,"POST","/api/instrument",1000,form(q).toByteArray()) } }
        catch (_:java.util.concurrent.RejectedExecutionException) {
            inputIo.queue.clear()
            inputIo.execute { Peers.request(addr,"POST","/api/instrument",1000,form(mapOf("action" to "disconnect","source" to q["source"].orEmpty())).toByteArray()) }
            error="input connection is too slow"
        }
    }
    fun handle(method: String, q: Map<String,String>, peerUnit: String? = null): Reply {
        if(method=="GET" && active && coordinator!=svc.store.unitId) {
            val addr=svc.store.addrOf(coordinator) ?: return Reply(503,"{}")
            val source=q["source"]?.let { "?source="+URLEncoder.encode(it,"UTF-8") }.orEmpty()
            val r=Peers.request(addr,"GET","/api/instrument$source",1500)
            return Reply(if(r.code<0)503 else r.code,r.text)
        }
        if (method == "GET") return synchronized(this) { q["source"]?.takeIf { it.startsWith("touch:") }?.let { surface(it).seenMs=svc.showMs() }; Reply(200, MiniJson.write(snapshot())) }
        if (method != "POST") return Reply(405,"{}")
        val action=q["action"] ?: "open"
        if(action=="close" && !active)return Reply(200,"{\"ok\":true}")
        if (active && coordinator != svc.store.unitId && action !in listOf("sync", "live", "open")) {
            val addr=svc.store.addrOf(coordinator) ?: return Reply(503,"{\"error\":\"instrument host unavailable\"}")
            val r=Peers.request(addr,"POST","/api/instrument",2000,form(q).toByteArray()); return Reply(if(r.code<0)503 else r.code,r.text)
        }
        return synchronized(this) {
            try {
                if (action=="sync") { require(peerUnit!=null) { "cluster members only" }; receive(q["data"] ?: error("data required"),peerUnit); return@synchronized Reply(200,"{\"ok\":true}") }
                if(action=="live") {
                    require(peerUnit==coordinator && active) { "instrument host only" }
                    val live=MiniJson.obj(q["data"] ?: error("data required")); val seq=(live["sequence"] as Number).toLong()
                    if(live["run"]==order.run && seq>receivedLive) { receivedLive=seq; remoteHeld=readHeld(live["held"]) }
                    return@synchronized Reply(200,"{\"ok\":true}")
                }
                if (action=="open" && active && coordinator != svc.store.unitId) { openScreen(); return@synchronized Reply(200,MiniJson.write(snapshot())) }
                if (!active) begin()
                val source=q["source"] ?: "touch"
                val s=surface(source); s.seenMs=svc.showMs()
                fun number(k:String, default:Double?=null):Double = q[k]?.toDoubleOrNull()?.also { require(it.isFinite()) } ?: default ?: error("$k required")
                fun integer(k:String, default:Int?=null):Int = number(k,default?.toDouble()).let { require(it==it.toInt().toDouble()); it.toInt() }
                val p=integer("part",s.part).also { require(it in 0..3) }
                when(action) {
                    "open" -> open()
                    "close" -> { transportStop(); showScreens=false; active=false; stopAt=svc.showMs()+2000; svc.roomAudio.instrumentFeed(null); Synth.captureInstrumentBuses(false); sound.stop(); kinect.stop(); usb.stop(); main.post { InstrumentActivity.current?.finish() } }
                    "play" -> if (timeline.running) transportStop() else { timeline.start(svc.showMs()+300); cursor=timeline.startMs }
                    "record" -> toggleRecord()
                    "note" -> { s.part=p; note(source,integer("pitch"),number("velocity",.8)) }
                    "disconnect" -> disconnect(source)
                    "midi" -> midi(source,integer("status"),integer("a"),integer("b"))
                    "select" -> { s.part=p; selected=p }
                    "view" -> { val v=q["view"] ?: "jam"; require(v in listOf("jam","compose","shape")); view=v }
                    "visual" -> edit { it.copy(visual=q["visual"] ?: "structure") }
                    "pattern" -> timeline.request(integer("pattern"),maxOf(svc.showMs(),cursor),session.bpm)
                    "duplicate" -> { val dst=integer("pattern"); require(dst in 0..7); edit { it.copy(patterns=it.patterns.toMutableList().also { pats -> pats[dst]=pats[timeline.pattern] }) } }
                    "step" -> {
                        val tick=integer("tick"); require(tick in 0 until session.patterns[timeline.pattern].ticks)
                        val pitch=integer("pitch",if(p==0)36 else 48); require(pitch in 0..127)
                        clipEdit(timeline.pattern,p) { c ->
                            val exists=c.notes.any { it.pitch==pitch && it.tick==tick }
                            c.copy(notes=if(exists)c.notes.filterNot { it.pitch==pitch && it.tick==tick } else (c.notes+Note(tick,integer("length",24),pitch)).takeLast(512))
                        }
                    }
                    "parameter" -> { s.part=p; setParameter(source,Parameter.valueOf(q["parameter"].orEmpty().uppercase()),number("value")) }
                    "patch" -> { val patch=integer("patch"); require(if(p==0)patch==258 else patch in 0..256); partEdit(p) { it.copy(patch=patch) } }
                    "mute" -> partEdit(p) { it.copy(muted=!it.muted) }
                    "solo" -> partEdit(p) { it.copy(solo=!it.solo) }
                    "route" -> { val unit=q["unit"].orEmpty(); require(unit.isEmpty() || members().any { it.unitId==unit }); partEdit(p) { it.copy(unit=unit) } }
                    "bars" -> { val bars=integer("bars"); edit { it.copy(patterns=it.patterns.toMutableList().also { pats -> pats[timeline.pattern]=pats[timeline.pattern].copy(bars=bars) }) } }
                    "grid" -> edit { it.copy(grid=integer("grid")) }
                    "tempo" -> { require(!timeline.running) { "stop before changing tempo" }; edit { it.copy(bpm=integer("bpm")) } }
                    "undo" -> { stopNotes(); if(history.undo()) { revision++; sound.configure(session) } }
                    "redo" -> { stopNotes(); if(history.redo()) { revision++; sound.configure(session) } }
                    "save" -> saveCheckpoint(q["name"].orEmpty())
                    "load" -> {
                        val id=q["id"].orEmpty(); require(Regex("take-[0-9]+").matches(id))
                        val next=Session.decode(File(dir,"$id.json").readText()); transportStop(); history.replace(next); revision++; sound.configure(session)
                    }
                    "learn" -> { disconnect(source); s.learnTrigger=true; s.learnedTrigger.clear() }
                    "map" -> { val cc=integer("cc"); require(cc in 0..119); s.controls[cc]=Parameter.valueOf(q["parameter"].orEmpty().uppercase()); saveProfiles() }
                    "command" -> { disconnect(source); s.command=!s.command }
                    "control_wall" -> { val unit=q["unit"].orEmpty(); require(members().any { it.unitId==unit }); controlWall=unit }
                    "kinect_command" -> { val key=integer("key"); require(key in 0..11); command(s,key) }
                    "kinect" -> if(q["on"]=="0")kinect.stop() else kinect.start()
                    else -> error("unknown instrument action")
                }
                Reply(200,MiniJson.write(snapshot()+mapOf("ok" to true)))
            } catch(e:Exception) { Reply(400,MiniJson.write(mapOf("ok" to false,"error" to (e.message ?: "invalid control")))) }
        }
    }
    @Synchronized fun snapshot(): Map<String,Any?> = linkedMapOf(
        "run" to runId,"run_born" to runBorn,"live_sequence" to liveSequence,"sync_sequence" to syncSequence,"active" to active,"leader" to coordinator,"control_wall" to controlWall,"show_ms" to svc.showMs(),"revision" to revision,
        "session" to session.json(),"running" to timeline.running,"start_ms" to timeline.startMs,"pattern" to timeline.pattern,
        "pending" to timeline.pending,"switch_ms" to timeline.switchMs,"recording" to recording,"view" to view,"selected" to selected,
        "screens" to showScreens,"epoch" to screenEpoch,"error" to error,"hint" to hint,
        "surfaces" to surfaces.values.map { mapOf("id" to it.id,"label" to it.label,"part" to it.part,"command" to it.command,"parameter" to it.parameter.name.lowercase(),"page" to it.page,"take" to takeCache.getOrNull(it.takeIndex),"trigger" to listOf(it.triggerA,it.triggerB),"learning" to it.learnTrigger) },
        "held" to liveNotes(),
        "members" to members().map { mapOf("id" to it.unitId,"name" to it.name,"wall" to it.wall) },
        "takes" to takeCache,
        "kinect" to kinect.json())
    @Suppress("UNCHECKED_CAST")
    private fun readHeld(raw:Any?):List<Map<String,Any?>> = (raw as? List<*>)?.take(256)?.mapNotNull { it as? Map<String,Any?> }.orEmpty()
    private fun receive(text:String, sender:String) {
        if(closed)return
        val o=MiniJson.obj(PackedSnapshot.decode(text)); val leader=o["leader"] as? String ?: error("leader required")
        require(sender==leader) { "snapshot sender is not its host" }
        require(members().any { it.unitId==leader }) { "unknown instrument host" }
        // A live coordinator cannot be replaced by a late follower snapshot.
        require(!active || coordinator.isEmpty() || coordinator==leader || (coordinator!=svc.store.unitId && svc.showMs()-lastLeaderSeen>5000)) { "another instrument is running" }
        val seq=(o["sync_sequence"] as? Number)?.toLong() ?: 0
        if(coordinator!=leader)order.reset()
        val previousRun=order.run
        if(!order.accept(o["run"] as? String ?: leader,(o["run_born"] as? Number)?.toLong() ?: 0L,seq))return
        if(previousRun!=order.run)receivedLive=-1
        val new=Session.decode(MiniJson.write(o["session"]))
        if(o["active"]!=true) {
            coordinator=leader; lastLeaderSeen=svc.showMs(); error=""; history.replace(new)
            timeline.stop(); active=false; stopAt=svc.showMs()+2000; recording=false; showScreens=false
            usb.stop(); kinect.stop(); sound.stop(); svc.roomAudio.instrumentFeed(null); Synth.captureInstrumentBuses(false)
            main.post { InstrumentActivity.current?.finish() }
            return
        }
        if(!active) { sound.start(); sound.configure(new); active=true; attachRoomOutput(); usb.start(); startTimer(); if(svc.cluster.kinectSource())kinect.start() }
        coordinator=leader; lastLeaderSeen=svc.showMs(); error=""
        controlWall=o["control_wall"] as? String ?: leader
        val wasRunning=timeline.running; val oldStart=timeline.startMs
        if(new!=session) { history.replace(new); sound.configure(new) }
        val run=o["running"]==true; val start=(o["start_ms"] as Number).toLong(); val pat=(o["pattern"] as Number).toInt()
        if(run && (!wasRunning || start!=oldStart)) { sound.release(); timeline.start(start,pat)
            val barMs=240000.0/new.bpm
            cursor=if(svc.showMs()>start)start+(kotlin.math.ceil((svc.showMs()-start)/barMs)*barMs).toLong() else start }
        if(!run && wasRunning) { timeline.stop(); sound.release() }
        if(!run) timeline.request(pat,svc.showMs(),new.bpm)
        val pending=(o["pending"] as? Number)?.toInt()
        if(pending!=null && timeline.pending!=pending) timeline.request(pending,(o["switch_ms"] as Number).toLong()-1,new.bpm)
        view=o["view"] as? String ?: "jam"; selected=(o["selected"] as? Number)?.toInt()?.coerceIn(0,3) ?:0
        recording=o["recording"]==true
        showScreens=o["screens"]==true; screenEpoch=(o["epoch"] as? Number)?.toLong() ?:0
        if(showScreens)openScreen() else main.post { InstrumentActivity.current?.finish() }
        revision=(o["revision"] as? Number)?.toLong() ?:0
        val liveSeq=(o["live_sequence"] as? Number)?.toLong() ?: -1L
        if(liveSeq>=receivedLive) { receivedLive=liveSeq; remoteHeld=readHeld(o["held"]) }
        (o["surfaces"] as? List<*>)?.take(64)?.forEach { raw ->
            val item=raw as? Map<*,*> ?: return@forEach
            val id=item["id"] as? String ?: return@forEach
            val surface=surface(id); surface.part=(item["part"] as? Number)?.toInt()?.coerceIn(0,3) ?:0
            surface.command=item["command"]==true
        }
    }
    @Synchronized private fun pump() {
        if(closed)return
        val now=svc.showMs()
        if(!active && now>stopAt) { coordinator=""; ticker?.cancel(false); timerStarted=false; return }
        roomSession=session; roomOrigin=timeline.startMs; roomPattern=timeline.pattern
        if(active && coordinator!=svc.store.unitId && now-lastLeaderSeen>3000) {
            if(timeline.running) { timeline.stop(); sound.release() }
            remoteHeld=emptyList(); recording=false; error="instrument host disconnected"; return
        }
        if(active) {
            val end=now+120
            if(timeline.running) {
                val from=maxOf(cursor,now-30)
                if(end>from) for(e in timeline.events(session,from,end)) {
                    val part=session.parts[e.part]
                    if(e.parameter!=null) {
                        val parameter = e.parameter!!
                        if(parameter!=Parameter.AZIMUTH) sound.apply(e.part,parameter,e.value,part,session.bpm,scheduledAt(e.atMs,now))
                    } else if(e.pitch==-2) sound.release(e.part,scheduledAt(e.atMs,now))
                    else if(roomOutput || route(e)==svc.store.unitId) sound.note(e.part,e.pitch,e.velocity,scheduledAt(e.atMs,now))
                }
                cursor=maxOf(cursor,end); timeline.settle(now)
            }
            if(coordinator==svc.store.unitId) {
                for(s in surfaces.values) if(s.updateTrigger(now)) {
                    held.filterKeys { it.startsWith("${s.id}:") }.values.filter { it.pitch==s.triggerA || it.pitch==s.triggerB }.forEach { it.capture=false }
                    disconnect(s.id)
                }
                // Touch surfaces send heartbeats; physical MIDI releases on transport disconnect.
                surfaces.values.filter { it.id.startsWith("touch") && now-it.seenMs>3000 }.map { it.id }.forEach(::disconnect)
            }
        }
        if(active)kinect.step(now)
        if(now-lastSave>1000) {
            if(active && roomOutput) { val stats=Synth.stats(); roomDelayMs=(svc.roomAudio.instrumentLatencyMs()-stats.latencyMs.coerceAtLeast(0.0)).toLong().coerceIn(-100,100) }
            if(active && (timeline.running || held.isNotEmpty()))svc.lamp.touch("instrument"); persist(); lastSave=now }
        if(coordinator==svc.store.unitId && now-lastSync>250) {
            lastSync=now; syncSequence++
            val payload=form(mapOf("action" to "sync","data" to PackedSnapshot.encode(MiniJson.write(snapshot()))))
            for(member in members().filter { it.unitId!=svc.store.unitId }) {
                val gate=busy.getOrPut(member.unitId) { AtomicBoolean() }
                if(gate.compareAndSet(false,true)) io.execute {
                    try { val addr=svc.store.addrOf(member.unitId); if(addr!=null) Peers.request(addr,"POST","/api/instrument/sync",1500,payload.toByteArray()) }
                    finally { gate.set(false) }
                }
            }
        }
    }
    private fun scheduledAt(at:Long,now:Long)=sound.engineAt(at-if(roomOutput)roomDelayMs else 0L,now)
    private fun route(e: MusicalEvent):String {
        val part=e.part
        val p=session.parts[part]
        if(p.unit.isNotEmpty())return p.unit
        val outputs=svc.roomAudio.setup()?.units().orEmpty()
        val candidates=members().filter { outputs.isEmpty() || it.unitId in outputs }
        if(candidates.isEmpty())return coordinator
        val pat=session.patterns[e.pattern]
        val tick=Math.floorMod(((e.onsetMs-e.originMs)*session.bpm*PPQ/60000.0).toInt(),pat.ticks)
        val az=pat.clips[part].motions.filter { it.parameter==Parameter.AZIMUTH && it.tick<=tick }.maxByOrNull { it.tick }?.value ?: p.value(Parameter.AZIMUTH)
        return candidates[(az*(candidates.size-1)).toInt().coerceIn(0,candidates.lastIndex)].unitId
    }
    companion object {
        fun form(q:Map<String,String>)=q.entries.joinToString("&") { "${URLEncoder.encode(it.key,"UTF-8")}=${URLEncoder.encode(it.value,"UTF-8")}" }
    }
}
