package io.github.bogdanr.polyorama.agent.instrument

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import io.github.bogdanr.polyorama.agent.*
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.instrument.*
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.synth.LightTap
import io.github.bogdanr.polyorama.synth.Synth
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The music keeps running when a surface or renderer goes away. All edits serialize here. */
class InstrumentHub(private val svc: AgentService) {
    data class Reply(val code:Int,private val payload:Any) {
        // Immutable response maps are encoded by the HTTP caller, after the music lock is released.
        val body:String get()=if(payload is String)payload else MiniJson.write(payload)
    }
    data class Held(val part: Int, val pitch: Int, val velocity: Double, val at: Long,
        val pattern: Int, val tick: Int, var capture: Boolean,val take:Long=0)
    private var recordTake=0L
    private val dir = File(svc.filesDir, "instrument").apply { mkdirs() }
    private val recovery = AtomicFile(File(dir, "recovery.json"))
    private val profiles = File(dir, "surfaces.json")
    private var history = SessionHistory(runCatching { recovery.openRead().use { Session.decode(it.bufferedReader().readText()) } }.getOrDefault(Session()))
    private var stableHistory=history
    @Volatile private var previewContext=false
    private val previewLibrary=PreviewLibrary(File(svc.filesDir,"instrument-preview")).also { it.importLegacy(dir) }
    private val previewRecovery=runCatching { previewLibrary.recover() }.getOrNull()
    private var previewHistory=SessionHistory(previewRecovery?.session ?: history.session)
    private var previewInitialized=previewRecovery!=null
    private var previewId=previewRecovery?.id
    private var previewSaved=runCatching { previewId?.let { previewLibrary.load(it) } }.getOrNull()
    private var previewOrigin=SoundReset.recover(previewHistory.session,previewSaved,previewRecovery?.origin)
    private val previewProfiles=AtomicFile(File(svc.filesDir,"instrument-preview/controllers.json"))
    private var savedProfiles=""
    private var remoteControllerParts=emptyMap<String,Int>()
    private var remoteControllerRules=emptyMap<String,Map<*,*>>()
    private val previewEvents=java.util.PriorityQueue<MusicalEvent>(compareBy<MusicalEvent> { it.atMs }.thenBy { if(it.pitch==-2)0 else if(it.velocity==0.0)1 else 2 })
    private val controllers by lazy { InstrumentControllers({selected},{part,p ->session.parts[part].value(p)},{action,args ->
        val source=args.getValue("source");val base=source.substringBeforeLast("/c",source)
        heardOn[base]?.let { heardOn[source]=it } ?: heardOn.remove(source)
        val part=args.getValue("part").toInt();surface(source).part=part
        if(action=="note")note(source,args.getValue("pitch").toInt(),args.getValue("velocity").toDouble())
        else if(action=="parameter")setParameter(source,Parameter.valueOf(args.getValue("parameter").uppercase()),args.getValue("value").toDouble())
        else if(action=="next_pattern")timeline.request((timeline.pattern+1)%8,maxOf(svc.showMs(),cursor),session.bpm)
        else handle("POST",args+("action" to action)+("_preview" to "1"))
    },{svc.showMs()}).also { c -> runCatching { c.restore(MiniJson.obj(previewProfiles.openRead().bufferedReader().use { it.readText() })) } } }
    private fun persistControllers() {
        val text=MiniJson.write(controllers.profiles());if(text==savedProfiles)return
        val stream=previewProfiles.startWrite()
        try { stream.write(text.toByteArray());previewProfiles.finishWrite(stream);savedProfiles=text }
        catch(e:Exception) { previewProfiles.failWrite(stream);throw e }
    }
    private fun switchContext(preview:Boolean) {
        if(previewContext==preview)return
        if(preview && !previewInitialized) { previewHistory=SessionHistory(history.session);previewOrigin=SoundReset.capture(history.session);previewInitialized=true }
        if(previewContext)controllers.silence()
        transportStop();persist();previewEvents.clear()
        if(previewContext)previewHistory=history else stableHistory=history
        previewContext=preview;history=if(preview)previewHistory else stableHistory
        timeline.request(0,svc.showMs(),session.bpm);selected=0;revision++;savedRevision=-1
        surfaces.values.forEach { it.command=false;it.learnTrigger=false;it.down.clear();it.held.clear();it.sustained.clear() }
        controllers.focusChanged();sound.configure(session)
        kinect.stop()
        ticker?.cancel(false);timerStarted=false;if(active)startTimer()
    }
    fun handlePreview(method:String,q:Map<String,String>):Reply {
        if(method=="POST" && q["action"]=="open") {
            // File decoding never holds the music/UI lock. Warm the immutable catalogue first.
            previewLibrary.demos();previewLibrary.list()
            for(peer in members().filter { it.unitId!=svc.store.unitId }) {
                val addr=svc.store.addrOf(peer.unitId) ?: continue
                val check=Peers.request(addr,"GET","/api/instrument/preview/capabilities",750)
                val version=runCatching { (MiniJson.obj(check.text)["preview_version"] as? Number)?.toInt() }.getOrNull()
                if(check.code<0)continue
                if(check.code!=200 || version!=2)return Reply(409,MiniJson.write(mapOf("ok" to false,"error" to "room_upgrade")))
            }
        }
        if(method=="POST" && q["action"]=="starter" && coordinator in listOf("",svc.store.unitId))previewLibrary.starter(q["demo"] ?: "french_house")
        return handlePreviewLocal(method,q)
    }
    private fun handlePreviewLocal(method:String,q:Map<String,String>):Reply {
        // Observation belongs to this wall; forwarding would lose its layout and audio owner.
        if(method=="GET" && q["light"] in listOf("1","audio","perf"))return handle(method,q+("_preview" to "1"))
        if(active && coordinator!=svc.store.unitId) {
            val addr=svc.store.addrOf(coordinator) ?: return Reply(503,MiniJson.write(mapOf("ok" to false,"error" to "room_unavailable")))
            val query=if(method=="GET")"" else "?"+form(q)
            val r=Peers.request(addr,method,"/api/instrument/preview$query",2000)
            return Reply(if(r.code<0)503 else r.code,r.text)
        }
        if(method=="POST" && q["action"]=="open")synchronized(this) { switchContext(true) }
        if(!previewContext && method=="GET")return handle(method,q)
        if(!previewContext)return Reply(409,MiniJson.write(mapOf("ok" to false,"error" to "room_unavailable")))
        return handle(method,q+("_preview" to "1"))
    }
    val session: Session @Synchronized get() = history.session
    val timeline = Timeline()
    private val surfaces = LinkedHashMap<String, Surface>()
    private val held = LinkedHashMap<String, Held>()
    private val idleAudio=InstrumentIdleAudio()
    private val sound = InstrumentSound(afterResume={ idleAudio.reset();attachRoomOutput();retimeClock() },afterSuspend={ leaveRoomOutput();retimeClock() })
    private val clock = Executors.newSingleThreadScheduledExecutor { r -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);r.run() }, "instrument-clock").apply { isDaemon = true } }
    private val io = Executors.newFixedThreadPool(3)
    private val liveIo=Executors.newFixedThreadPool(2)
    private val inputIo = java.util.concurrent.ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(128),
        { r -> Thread(r,"instrument-input").apply { isDaemon=true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
    private val main = Handler(Looper.getMainLooper())
    private val liveBusy = java.util.concurrent.ConcurrentHashMap<String, AtomicBoolean>()
    private val busy = java.util.concurrent.ConcurrentHashMap<String, AtomicBoolean>()
    private val syncing = AtomicBoolean()
    private val kinect = InstrumentKinect(this, svc)
    /** This unit's Kinect is playing the instrument. */
    val kinectOn get() = kinect.on
    /** MIDI from the hub (SMC-PAD plan PD0): every device, Bluetooth and USB. */
    val input = InstrumentMidi(svc, this)
    private var timerStarted = false
    private var timerPeriod=0L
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
        val data=MiniJson.write(mapOf("run" to runId,"sequence" to ++liveSequence,"selected" to selected,"held" to liveData()))
        for(member in members().filter { it.unitId!=coordinator }) {
            val gate=liveBusy.getOrPut(member.unitId) { AtomicBoolean() }
            if(gate.compareAndSet(false,true))liveIo.execute {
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
    @Volatile private var coordinator = ""
    private var closed = false
    private var roomOutput = false
    @Volatile private var wallFrame:Pair<Session,Map<String,Any?>> = history.session to emptyMap()
    var light=LightState();private set
    private val lightTap=LightTap()
    private var lastWallAt=0L
    fun wallSession():Session=wallFrame.first
    fun wallSnapshot():Map<String,Any?> = wallFrame.second
    @Suppress("UNCHECKED_CAST") fun wallNotes():List<Map<String,Any?>> = wallFrame.second["held"] as? List<Map<String,Any?>> ?: emptyList()
    private fun publishWall(now:Long,force:Boolean=false) {
        if(!force && now-lastWallAt<33)return
        lastWallAt=now
        if(coordinator==svc.store.unitId) { canUndo=history.canUndo; canRedo=history.canRedo }
        wallFrame=session to mapOf("held" to (if(coordinator==svc.store.unitId)liveData() else remoteHeld),
            "controllers" to (if(coordinator==svc.store.unitId)controllers.snapshot() else remoteControllerRules.values.toList()),
            "kinect" to kinect.json(),"bar_states" to if(view=="compose")timeline.barState(session,now) else emptyList<Any>())
    }
    fun control(q:Map<String,String>) {
        try { wallIo.execute { handlePreview("POST",q+("source" to "wall")) } }
        catch(_:java.util.concurrent.RejectedExecutionException) { error="controls busy" }
    }
    private val wallIo=java.util.concurrent.ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,java.util.concurrent.ArrayBlockingQueue<Runnable>(32),{ r ->Thread(r,"instrument-wall-input").apply { isDaemon=true } },java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
    @Volatile private var roomSession = history.session
    @Volatile private var roomOrigin = 0L
    @Volatile private var roomPattern = 0
    private var placing: io.github.bogdanr.polyorama.core.audio.Placing? = null
    private var placingAt = 0L
    private var placingUnits: Map<String,Double> = emptyMap()
    private val placedAz = DoubleArray(4) { Double.NaN }
    private fun attachRoomOutput() {
        roomOutput = !svc.roomAudio.setup()?.feedsOf(svc.store.unitId).isNullOrEmpty()
        placingAt = 0L; placedAz.fill(Double.NaN)
    }
    private fun leaveRoomOutput() { svc.roomAudio.leaveStems(this); placedAz.fill(Double.NaN) }
    /** Each part between the room's speakers, where its Position (or its motion on the timeline) says now: from [pump]. */
    private fun placeParts(now:Long) {
        // Only while the room's output plays the synth: with its card gone the parts are heard from the projector.
        if(!active || !roomOutput || !Synth.redirectedToRoom) { leaveRoomOutput(); return }
        if(placing==null || now-placingAt>1000) {
            placingAt=now
            placingUnits=svc.roomAudio.setup()?.speakers.orEmpty().filter { it.on && !it.ch.isLfe }.mapNotNull { sp -> sp.feed?.unit?.let { it to sp.az } }.reversed().toMap()
            val p=svc.roomAudio.placing(); if(p.mains!=placing?.mains) { placing=p; placedAz.fill(Double.NaN) }
        }
        svc.roomAudio.takeStems(this)
        val s = roomSession; val pat = s.patterns[roomPattern]; val p0=placing ?: return
        val tick = Math.floorMod(((now-roomOrigin).toDouble()*s.bpm*PPQ/60000).toInt(), pat.ticks)
        for (part in 0..3) {
            val p=s.parts[part]
            var position=p.value(Parameter.AZIMUTH); var latest=-1
            for(m in pat.clips[part].motions) if(m.parameter==Parameter.AZIMUTH && m.tick<=tick && m.tick>latest && m.tick/BAR !in pat.clips[part].mutedBars) { position=m.value; latest=m.tick }
            val fixed=p.unit.takeIf { it.isNotEmpty() }?.let { placingUnits[it] }
            val az=fixed ?: (position*360-180)
            if(az==placedAz[part])continue
            placedAz[part]=az
            svc.roomAudio.placeStem(this,4+part,p0.gains(az,0.0,1.0,FloatArray(6)))
        }
    }
    @Volatile var active = false; private set
    @Volatile var recording = false; private set
    @Volatile var view = "jam"; private set
    @Volatile var controlWall = ""; private set
    @Volatile var error = ""; private set
    @Volatile var hint = ""; private set
    @Volatile var focusedBar=0; private set
    @Volatile var focusedModule="main"; private set
    @Volatile var focusedEffect="delay"; private set
    @Volatile var focusedMix="stereo"; private set
    @Volatile var focusedParameter = Parameter.ATTACK; private set
    @Volatile var selected = 0; private set
    val isControlWall get() = controlWall == svc.store.unitId

    private fun startTimer() {
        val period=if(sound.suspended)100L else if(previewContext)2L else 12L
        if(timerStarted && timerPeriod==period)return
        ticker?.cancel(false);timerStarted=true;timerPeriod=period
        ticker=clock.scheduleAtFixedRate({ try { pump() } catch (e: Exception) { error = e.message.orEmpty(); CrashLog.caught("instrument pump", e) } },0,period,TimeUnit.MILLISECONDS)
    }
    private fun retimeClock() { ticker?.cancel(false);timerStarted=false;if(active)startTimer() }
    private fun members() = svc.store.members().filter { it.room == svc.room.myRoom() }.sortedBy { it.wall }
    private fun profileId(id:String)=if(id.startsWith("midi:usb:"))id.substringBeforeLast(':') else id
    private fun surface(id: String): Surface {
        require(id.length in 1..96)
        return surfaces[id] ?: Surface(id).also { s ->
            if(surfaces.size>=64)surfaces.values.firstOrNull { svc.showMs()-it.seenMs>60000 && held.keys.none { key -> key.startsWith("${it.id}:") } }?.let { surfaces.remove(it.id) }
            require(surfaces.size < 64) { "too many surfaces" }
            s.learnTrigger=false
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
        active = true; idleAudio.reset();coordinator = svc.store.unitId; controlWall = coordinator
        sound.start(); sound.configure(session); attachRoomOutput(); input.start();svc.bluetooth.instrumentInputs().forEach { (id,label) ->labelSurface(id,label) }; startTimer();
    }
    @Synchronized fun open(preview:Boolean=true) {
        if(active && coordinator!=svc.store.unitId && previewContext!=preview) {
            forwardAsync(mapOf("action" to "open","_preview" to if(preview)"1" else "0"));return
        }
        if(!active || coordinator==svc.store.unitId)switchContext(preview)
        if(active && coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "control_wall","unit" to svc.store.unitId)); shownEpoch=-1; openScreen(); return }
        begin();publishWall(svc.showMs(),true); showScreens = true; screenEpoch = svc.showMs(); openScreen()
    }
    private fun openScreen() {
        if (!showScreens || shownEpoch == screenEpoch) return
        shownEpoch = screenEpoch
        main.post { svc.startActivity(Intent(svc, InstrumentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }
    fun pauseWall() { try { wallIo.execute { synchronized(this) { kinect.pause() } } }catch(_:java.util.concurrent.RejectedExecutionException) { } }
    /** This wall stops following: sound, inputs and the screen go; the next host snapshot can bring it back. */
    private fun leave() {
        timeline.stop(); active=false; stopAt=svc.showMs()+2000; recording=false; showScreens=false; shownEpoch=-1
        input.stop(); kinect.stop(); sound.stop(); leaveRoomOutput()
        main.post { InstrumentActivity.current?.finish() }
    }
    /**
     * Close the instrument on the whole room, from any wall (a catalogue start or stop). The host's
     * close reaches the others by its snapshot; anywhere else every member is told as well, so walls
     * still following a host that restarted without it close too (p1-p3 2026-11-02 kept the
     * instrument over Travellers after p4, their host, was reinstalled).
     */
    fun closeRoom() {
        if(synchronized(this) { active && coordinator==svc.store.unitId }) { handle("POST",mapOf("action" to "close")); return }
        // Off the caller's thread: closing here asks the host first, and the members are peers too.
        val body=form(mapOf("action" to "close")).toByteArray()
        try {
            io.execute { handle("POST",mapOf("action" to "close")) }
            for(m in members().filter { it.unitId!=svc.store.unitId }) {
                val addr=svc.store.addrOf(m.unitId) ?: continue
                io.execute { Peers.request(addr,"POST","/api/instrument",1500,body) }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {} // shut down with the agent
    }
    @Synchronized fun shutdown() {
        if (closed) return
        closed = true; input.stop(); active = false; timeline.stop(); kinect.stop(); leaveRoomOutput(); sound.stop(); clock.shutdownNow(); inputIo.shutdownNow();wallIo.shutdownNow(); liveIo.shutdownNow(); io.shutdownNow()
        persist()
    }
    private fun edit(group: String? = null, f: (Session) -> Session) {
        if (history.edit(group, f)) { revision++; sound.configure(session) }
    }
    private fun partEdit(p: Int, f: (Part) -> Part) = edit { s -> s.copy(parts = s.parts.toMutableList().also { it[p] = f(it[p]) }) }
    private fun clipEdit(pattern: Int, part: Int, group:String?=null, f: (Clip) -> Clip) = edit(group) { s ->
        s.copy(patterns = s.patterns.toMutableList().also { pats ->
            val p = pats[pattern]; pats[pattern] = p.copy(clips = p.clips.toMutableList().also { it[part] = f(it[part]) })
        })
    }
    private fun persist() {
        if (savedRevision == revision) return
        if(previewContext) { previewLibrary.recover(session,previewId,previewOrigin);savedRevision=revision;return }
        val stream = recovery.startWrite()
        try { stream.write(session.encode().toByteArray()); recovery.finishWrite(stream); savedRevision = revision }
        catch (e: Exception) { recovery.failWrite(stream); throw e }
    }
    private fun recordRelease(h: Held, now: Long) {
        if (!h.capture) return
        val length = ((now-h.at) * session.bpm * PPQ / 60000).toInt().coerceIn(1, session.patterns[h.pattern].ticks)
        clipEdit(h.pattern,h.part,"take:${h.take}") { c -> c.copy(notes = (c.notes + Note(h.tick, length, h.pitch, h.velocity)).takeLast(512)) }
        h.capture = false
    }
    private fun stopNotes(at: Long = -1) {
        for (h in held.values) { recordRelease(h, svc.showMs()); sound.note(h.part, h.pitch, 0.0, live = true) }
        held.clear(); surfaces.values.forEach { it.held.clear(); it.sustained.clear(); it.sustain = false }
        sound.release(atMs = at)
    }
    private fun transportStop() {
        previewEvents.clear();timeline.stop(); recording = false
        // Queue final releases after any attacks already handed to AMY, before clearing held state.
        sound.release(atMs = sound.engineAt(svc.showMs()+180, svc.showMs()))
        stopNotes()
    }
    @Synchronized fun disconnect(source: String) {
        if(previewContext && coordinator==svc.store.unitId)controllers.disconnect(source)
        if(active && coordinator!=svc.store.unitId)forwardAsync(mapOf("action" to "disconnect","source" to source))
        held.filterKeys { it.startsWith("$source:") }.keys.toList().forEach { releaseKey(it) }
        if(coordinator!=svc.store.unitId)surfaces.filterKeys { it==source || (previewContext && it.startsWith("$source/c")) }.values.forEach { surface ->
            surface.held.forEach { (p,v) -> sound.note(v.first,p,0.0,live=true) }
            surface.held.clear();surface.sustained.clear();surface.sustain=false
        }
        surfaces[source]?.let { it.down.clear(); it.held.clear(); it.sustain = false; it.sustained.clear() }
    }
    private fun releaseKey(key: String) {
        val h = held.remove(key) ?: return
        recordRelease(h, keyTime())
        if (audible(key) && held.filterKeys(::audible).values.none { it.part == h.part && it.pitch == h.pitch }) sound.note(h.part, h.pitch, 0.0, live = true)
        broadcastLive()
    }
    @Synchronized fun note(source: String, pitch: Int, velocity: Double) {
        if(source.startsWith("kinect:") && velocity>0)surface(source).part=selected
        if(active && coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "note","source" to source,"part" to surface(source).part.toString(),"pitch" to pitch.toString(),"velocity" to velocity.toString())); return }
        require(pitch in 0..127 && velocity.isFinite() && velocity in 0.0..1.0)
        if (!active) return
        val s = surface(source); s.seenMs = svc.showMs()
        val key = "$source:$pitch"
        if (velocity == 0.0) { releaseKey(key); return }
        releaseKey(key)
        val now = keyTime(); val pattern = timeline.pattern
        val tick = Math.floorMod(timeline.position(session,now).toInt(), session.patterns[pattern].ticks)
        held[key] = Held(s.part, pitch, velocity, now, pattern, tick, recording && now >= timeline.startMs,recordTake)
        if (audible(key)) sound.note(s.part, pitch, velocity, live = true)
        broadcastLive()
    }
    /**
     * A pad of a controller surface (SMC-PAD plan PD5, `ExpSynthSurfaceTarget`): the surface says the [part], not the
     * selection (Drums play part 1 whatever is selected). On a wall that follows the host the note sounds here at once
     * and the host only records it, as [echo] does for a keyboard: a pad hit must not wait for a peer call.
     */
    @Synchronized fun padNote(source: String, part: Int, pitch: Int, velocity: Double) {
        if (!active || part !in 0..3 || pitch !in 0..127 || !velocity.isFinite()) return
        val v = velocity.coerceIn(0.0, 1.0)
        val s = surface(source); s.seenMs = svc.showMs()
        if (coordinator != svc.store.unitId) {
            s.held.remove(pitch)?.let { sound.note(it.first, pitch, 0.0, live = true) }
            if (v > 0) { s.held[pitch] = part to pitch; sound.note(part, pitch, v, live = true) }
            forwardAsync(mapOf("action" to "note", "source" to source, "part" to "$part", "pitch" to "$pitch", "velocity" to "$v",
                "heard" to svc.store.unitId, "at" to "${svc.showMs()}"))
            return
        }
        s.part = part
        note(source, pitch, v)
    }

    /** A knob of a controller surface (PD5) on [part]; other controllers' knobs on that sound pick it up again. */
    @Synchronized fun padParameter(source: String, part: Int, p: Parameter, value: Double) {
        if (!active || part !in 0..3 || !value.isFinite()) return
        surface(source).part = part
        setParameter(source, p, value)
        if (previewContext && coordinator == svc.store.unitId) controllers.parameterChanged(p)
    }

    /**
     * True when a control [source] learned here owns this message (PD5: "learned profiles still win"), or it is
     * learning one now: the hub then plays it on the old path ([midi]). The host's rules, or the ones its snapshot brought.
     */
    @Synchronized fun padYields(source: String, status: Int, a: Int): Boolean {
        if (!active || !previewContext) return false
        val rules = if (coordinator == svc.store.unitId) controllers.rules(source) else remoteControllerRules[source]
        return InstrumentControllers.covers(rules, status, a)
    }

    /** Whether undo/redo would do something, without the hub's lock (the pad's Stop button, PD5). */
    @Volatile var canUndo = false; private set
    @Volatile var canRedo = false; private set

    private var parameterGroup = ""
    private var parameterAt = 0L
    private var gesture = 0L
    @Synchronized fun setParameter(source: String, p: Parameter, value: Double) {
        if(source.startsWith("kinect:"))surface(source).part=selected
        if(active && coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "parameter","source" to source,"part" to surface(source).part.toString(),"parameter" to p.name.lowercase(),"value" to value.toString())); return }
        val surface = surface(source); if(source.startsWith("kinect:"))surface.part=selected;surface.parameter=p; focusedParameter=p; val v=p.clamp(value); val part=surface.part
        if(kotlin.math.abs(session.parts[part].value(p)-v)<.003)return
        val now=svc.showMs(); val group=if(source.startsWith("kinect:"))source else "$source:$part:$p"
        if(group!=parameterGroup || now-parameterAt>400)gesture++
        parameterGroup=group; parameterAt=now
        edit("$group:$gesture") { s ->
            val parts=s.parts.toMutableList().also { it[part]=it[part].withParameter(p,v) }
            val patterns=s.patterns.toMutableList()
            if(recording && now>=timeline.startMs) {
                val index=timeline.pattern; val pat=patterns[index]
                val tick=Math.floorMod(timeline.position(s,now).toInt(),pat.ticks)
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
            val echoSource=if(previewContext)"$source/c${status and 15}" else source
            if(previewContext)surface(echoSource).part=remoteControllerParts[source] ?: selected
            val rules=remoteControllerRules[source]
            val triggers=(rules?.get("trigger") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }.orEmpty()
            val echoSurface=surface(echoSource)
            if(triggers.size==2) { echoSurface.triggerA=triggers[0];echoSurface.triggerB=triggers[1] }
            echoSurface.learnTrigger=rules?.get("trigger_stage").let { it is String && it.isNotEmpty() }
            val control="note:${status and 15}:$a"
            val mapped=(rules?.get("actions") as? Map<*,*>)?.containsKey(control)==true || (rules?.get("actions") as? Map<*,*>)?.containsKey("shift:$control")==true || rules?.get("modifier")==control
            val learningButton=rules?.get("learning") in listOf("play","record","undo","mute","solo","next_part","previous_part","next_pattern","modifier")
            if(!mapped && !learningButton)echo(echoSource, status, a, b, triggers.size==2)
            forwardAsync(mapOf("action" to "midi", "source" to source, "status" to status.toString(), "a" to a.toString(), "b" to b.toString(),
                "heard" to svc.store.unitId,"label" to surface(source).label,"at" to svc.showMs().toString())); return true
        }
        if(previewContext) {
            controllers.connect(source,surface(source).label.ifBlank { source.substringBeforeLast(':').substringAfterLast(':') })
            controllers.midi(source,status,a,b)
            if(controllers.takeProfileChange())persistControllers()
            return true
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
    /**
     * A keyboard on a projector that does not host the session sounds here at once; the host only
     * records it ([heardOn]). Through the host every key was a signed HTTP call, one at a time, then
     * the host's output: a chord's last note came far too late (p4 keys, p1 host, 2026-11-02).
     */
    private fun echo(source: String, status: Int, a: Int, b: Int,trigger:Boolean=false) {
        val s = surface(source)
        val note=status and 0xf0 in listOf(0x90,0x80);val on=status and 0xf0==0x90 && b>0
        if(note) { if(on)s.down+=a else s.down-=a;if(trigger)s.updateTrigger(svc.showMs()) }
        fun off(p: Int) { s.held.remove(p)?.let { sound.note(it.first, p, 0.0, live = true) } }
        if(s.command || s.learnTrigger || (trigger && note && (a==s.triggerA || a==s.triggerB))) { if(note && !on)off(a);return }
        when (status and 0xf0) {
            0x90, 0x80 -> if (status and 0xf0 == 0x90 && b > 0) {
                s.sustained -= a; s.held[a] = s.part to a; sound.note(s.part, a, b / 127.0, live = true)
            } else if (s.sustain) s.sustained += a else off(a)
            0xB0 -> if (a == 64) {
                s.sustain = b >= 64
                if (!s.sustain) { s.sustained.toList().forEach(::off); s.sustained.clear() }
            } else if (a == 120 || a == 123) s.held.keys.toList().forEach(::off)
        }
    }
    /** Surfaces whose keys another projector already plays (source to unit): recorded here, not sounded. */
    private val heardOn = HashMap<String, String>()
    private fun audible(key: String) = heardOn[key.substringBeforeLast(':')] == null
    /** When a forwarded key was played on its projector (show clock), so a take keeps its timing. */
    private var keyAt = -1L
    private fun keyTime(): Long { val now = svc.showMs(); return if (keyAt > 0 && kotlin.math.abs(now - keyAt) < 2000) keyAt else now }
    @Synchronized fun kinectEngaged(unit:String) {
        if(coordinator==svc.store.unitId)controlWall=unit
        else forwardAsync(mapOf("action" to "control_wall","unit" to unit))
    }
    @Synchronized fun needsSurfaceLabel(id:String)=active && surface(id).label.isBlank()
    @Synchronized fun labelSurface(id:String,label:String,legacyPrefix:String?=null) {
        if(!active)return
        surface(id).label=label.take(80)
        if(previewContext && id.startsWith("midi:")) {
            if(coordinator!=svc.store.unitId) { forwardAsync(mapOf("action" to "controller_connect","source" to id,"label" to label,"legacy_prefix" to legacyPrefix.orEmpty()));return }
            controllers.connect(id,label)
        }
        if(previewContext && legacyPrefix!=null) {
            val legacy=runCatching { MiniJson.obj(profiles.readText())[legacyPrefix] as? Map<*,*> }.getOrNull()
            controllers.migrate(id,legacyPrefix,legacy)
            if(controllers.takeProfileChange())persistControllers()
        }
    }
    @Synchronized fun surfacePage(id:String)=surface(id).page
    @Synchronized fun surfacePart(id: String) = surface(id).part
    @Synchronized fun kinectCommand(source:String, key: Int) {
        if(coordinator!=svc.store.unitId)forwardAsync(mapOf("action" to "kinect_command","source" to source,"key" to key.toString()))
        else command(surface(source).also { it.part=selected },key)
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
            0,1 -> {
                val part=((if(previewContext)selected else s.part)+if(key==0)1 else 3)%4
                if(previewContext)handle("POST",mapOf("action" to "select","part" to "$part","source" to s.id,"_preview" to "1")) else s.part=part
            }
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
        selected=s.part;broadcastLive()
    }
    private fun toggleRecord() {
        if (recording) { held.values.forEach { recordRelease(it,svc.showMs()) }; recording=false }
        else {
            if (!timeline.running) { timeline.start(svc.showMs()+(240000.0/session.bpm).toLong()); cursor=timeline.startMs }
            recordTake++;recording=true
        }
    }
    private fun saveCheckpoint(name: String): String {
        require(name.length<=80)
        if(previewContext) {
            held.values.forEach { recordRelease(it,svc.showMs()) }
            if(name.isNotBlank())edit { it.copy(name=name) }
            previewId=previewLibrary.save(session,previewId);previewSaved=session;savedRevision=-1;persist();return previewId!!
        }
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
        try { inputIo.execute { Peers.request(addr,"POST","/api/instrument",1000,form((if(previewContext && "_preview" !in q)q+("_preview" to "1") else q)+("_ack" to "1")).toByteArray()) } }
        catch (_:java.util.concurrent.RejectedExecutionException) {
            inputIo.queue.clear()
            inputIo.execute { Peers.request(addr,"POST","/api/instrument",1000,form(mapOf("action" to "disconnect","source" to q["source"].orEmpty(),"_preview" to if(previewContext)"1" else "0")).toByteArray()) }
            error="input connection is too slow"
        }
    }
    fun handle(method: String, q: Map<String,String>, peerUnit: String? = null): Reply {
        if(method=="POST" && q["action"]=="open" && q["_preview"]!="1" && (!active || coordinator==svc.store.unitId))switchContext(false)
        // A close is the room's stop (a catalogue start, All off): it ends the instrument in either
        // context. Refused here, a scene started from the phone stayed under the instrument (2026-11-07).
        if(previewContext && q["_preview"]!="1" && q["action"] !in listOf("sync","live","close"))return Reply(409,MiniJson.write(mapOf("ok" to false,"error" to "preview active")))
        if(method=="GET" && q["light"]=="perf")return Reply(200,mapOf("renderer" to (InstrumentActivity.current?.visualStatus() ?: emptyMap<String,Any>()),"selected" to selected,"running" to timeline.running,"audio_suspended" to sound.suspended))
        if(method=="GET" && q["light"]=="audio")return Reply(200,lightTap.snapshot(svc.showMs()))
        if(method=="GET" && q["light"]!="1" && active && coordinator!=svc.store.unitId) {
            val addr=svc.store.addrOf(coordinator) ?: return Reply(503,"{}")
            val source=q.filterKeys { it in listOf("source","light") }.entries.joinToString("&") { (key,value)->"$key="+URLEncoder.encode(value,"UTF-8") }.let { if(it.isEmpty())"" else "?$it" }
            val r=Peers.request(addr,"GET",(if(previewContext)"/api/instrument/preview" else "/api/instrument")+source,1500)
            return Reply(if(r.code<0)503 else r.code,r.text)
        }
        if (method == "GET" && q["light"]=="1")return Reply(200,lightFrame())
        if (method == "GET") return synchronized(this) { q["source"]?.takeIf { it.startsWith("touch:") }?.let { surface(it).seenMs=svc.showMs() }; Reply(200,snapshot()) }
        if (method != "POST") return Reply(405,"{}")
        val action=q["action"] ?: "open"
        if(action=="close" && !active)return Reply(200,"{\"ok\":true}")
        if (active && coordinator != svc.store.unitId && action=="close") {
            // A host that restarted has nothing to close and says ok: leave here anyway.
            svc.store.addrOf(coordinator)?.let { Peers.request(it,"POST",if(previewContext)"/api/instrument/preview" else "/api/instrument",2000,form(q).toByteArray()) }
            synchronized(this) { if(active && coordinator!=svc.store.unitId)leave() }
            return Reply(200,"{\"ok\":true}")
        }
        if (active && coordinator != svc.store.unitId && action !in listOf("sync", "live", "open")) {
            val addr=svc.store.addrOf(coordinator) ?: return Reply(503,"{\"error\":\"instrument host unavailable\"}")
            val r=Peers.request(addr,"POST",if(previewContext)"/api/instrument/preview" else "/api/instrument",2000,form(q).toByteArray()); return Reply(if(r.code<0)503 else r.code,r.text)
        }
        return synchronized(this) {
            try {
                if (action=="sync") { require(peerUnit!=null) { "cluster members only" }; receive(q["data"] ?: error("data required"),peerUnit); return@synchronized Reply(200,"{\"ok\":true}") }
                if(action=="live") {
                    require(peerUnit==coordinator && active) { "instrument host only" }
                    val live=MiniJson.obj(q["data"] ?: error("data required")); val seq=(live["sequence"] as Number).toLong()
                    if(live["run"]==order.run && seq>receivedLive) { receivedLive=seq; remoteHeld=readHeld(live["held"]);(live["selected"] as? Number)?.toInt()?.takeIf { it in 0..3 }?.let { selected=it } }
                    return@synchronized Reply(200,"{\"ok\":true}")
                }
                if (action=="open" && active && coordinator != svc.store.unitId) { openScreen(); return@synchronized Reply(200,snapshot()) }
                if (!active) begin()
                val source=q["source"] ?: "touch"
                val s=surface(source); s.seenMs=svc.showMs()
                fun number(k:String, default:Double?=null):Double = q[k]?.toDoubleOrNull()?.also { require(it.isFinite()) } ?: default ?: error("$k required")
                fun integer(k:String, default:Int?=null):Int = number(k,default?.toDouble()).let { require(it==it.toInt().toDouble()); it.toInt() }
                val p=integer("part",s.part).also { require(it in 0..3) }
                if(previewContext && previewCommand(action,q,p))return@synchronized Reply(200,snapshot()+mapOf("ok" to true))
                when(action) {
                    "open" -> open(previewContext)
                    "close" -> { transportStop(); showScreens=false; active=false; stopAt=svc.showMs()+2000; leaveRoomOutput(); sound.stop(); kinect.stop(); input.stop(); main.post { InstrumentActivity.current?.finish() } }
                    "start" -> if(!timeline.running) { timeline.start(svc.showMs()+180);cursor=timeline.startMs }
                    "play" -> if (timeline.running) transportStop() else { timeline.start(svc.showMs()+300); cursor=timeline.startMs }
                    "record" -> toggleRecord()
                    "note" -> {
                        // a pad on a wall that follows sounded there already (padNote): recorded here, not sounded twice
                        q["heard"]?.takeIf { it != svc.store.unitId && svc.store.isMember(it) }?.let { heardOn[source] = it } ?: heardOn.remove(source)
                        keyAt = q["at"]?.toLongOrNull() ?: -1L
                        try { s.part=p; note(source,integer("pitch"),number("velocity",.8)) } finally { keyAt = -1L } }
                    "disconnect" -> disconnect(source)
                    "midi" -> { q["heard"]?.takeIf { it != svc.store.unitId && svc.store.isMember(it) }?.let { heardOn[source] = it } ?: heardOn.remove(source)
                        q["label"]?.let { surface(source).label=it.take(80) }
                        keyAt = q["at"]?.toLongOrNull() ?: -1L
                        try { midi(source,integer("status"),integer("a"),integer("b")) } finally { keyAt = -1L } }
                    "select" -> { s.part=p; selected=p
                        surfaces.values.forEach { it.part=p;it.pots.clear() }
                        if(previewContext) { controllers.focusChanged();syncControllerParts();lastSync=0 };broadcastLive() }

                    "view" -> { val v=q["view"] ?: "jam"; require(v in listOf("jam","compose","shape")); view=v }
                    "visual_toggle" -> { light=light.copy(screen=!light.screen);lastSync=0 }
                    "visual_control" -> { light=light.command(q);lastSync=0 }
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
                    "parameter" -> { s.part=p; val parameter=Parameter.valueOf(q["parameter"].orEmpty().uppercase());setParameter(source,parameter,number("value"))
                        if(previewContext && !source.startsWith("midi:"))controllers.parameterChanged(parameter) }
                    "patch" -> { val patch=integer("patch"); require(if(p==0)patch==258 else patch in 0..256); partEdit(p) { it.copy(patch=patch) } }
                    "mute" -> partEdit(p) { it.copy(muted=!it.muted) }
                    "solo" -> edit { it.toggleSolo(p) }
                    "route" -> { val unit=q["unit"].orEmpty(); require(unit.isEmpty() || members().any { it.unitId==unit }); partEdit(p) { it.copy(unit=unit) } }
                    "bars" -> { val bars=integer("bars"); edit { it.copy(patterns=it.patterns.toMutableList().also { pats -> pats[timeline.pattern]=pats[timeline.pattern].copy(bars=bars) }) } }
                    "grid" -> edit { it.copy(grid=integer("grid")) }
                    "tempo" -> { require(!timeline.running) { "stop before changing tempo" }; edit { it.copy(bpm=integer("bpm")) } }
                    "undo" -> if(previewContext)previewUndo(false) else { stopNotes(); if(history.undo()) { revision++; sound.configure(session) } }
                    "redo" -> if(previewContext)previewUndo(true) else { stopNotes(); if(history.redo()) { revision++; sound.configure(session) } }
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
                if(q["_ack"]=="1" && action in listOf("midi","note","parameter","disconnect"))Reply(200,mapOf("ok" to true,"show_ms" to svc.showMs(),"revision" to revision)) else Reply(200,snapshot()+mapOf("ok" to true))
            } catch(e:Exception) { Reply(400,MiniJson.write(mapOf("ok" to false,"error" to (e.message ?: "invalid control")))) }
        }
    }
    private fun fixedVisualPositions():List<Double?> {
        val setup=svc.roomAudio.setup()
        return session.parts.map { p -> if(p.unit.isEmpty())null else setup?.speakers?.firstOrNull {
            it.on && !it.ch.isLfe && it.feed?.unit==p.unit
        }?.az?.let { (it+180.0)/360.0 } }
    }

    private val visualAudioBusy=AtomicBoolean()
    private var visualAudioRequested=Long.MIN_VALUE
    @Volatile private var remoteVisualAudio:Triple<String,Long,Map<String,Any?>>?=null
    /** Observe the synthesis owner without blocking the UI or creating another engine. */
    private fun visualAudio(now:Long):Map<String,Any?> {
        if(!active || roomOutput)return lightTap.cached()
        val owner=svc.roomAudio.setup()?.units()?.firstOrNull { svc.store.online(it) }
            ?: route(MusicalEvent(now,selected,pattern=timeline.pattern,originMs=timeline.startMs))
        if(owner==svc.store.unitId || owner.isEmpty())return lightTap.cached()
        val key="$runId:$owner"
        val cached=remoteVisualAudio
        if((visualAudioRequested==Long.MIN_VALUE || now-visualAudioRequested>=100) && visualAudioBusy.compareAndSet(false,true)) {
            visualAudioRequested=now
            val path=(if(previewContext)"/api/instrument/preview" else "/api/instrument")+"?light=audio"
            val addr=svc.store.addrOf(owner)
            try { io.execute {
                try {
                    if(addr!=null) {
                        val reply=Peers.request(addr,"GET",path,500)
                        if(reply.code==200) {
                            val audio=MiniJson.obj(reply.text)
                            if(audio["stages"] is List<*>)remoteVisualAudio=Triple(key,svc.showMs(),audio)
                        }
                    }
                }catch(_:Exception) { /* Expire the observation; do not invent sound. */ }
                finally { visualAudioBusy.set(false) }
            } }catch(_:java.util.concurrent.RejectedExecutionException) { visualAudioBusy.set(false) }
        }
        return cached?.takeIf { it.first==key && now-it.second in 0..600 }?.third ?: emptyMap()
    }

    private var visualSession:Session?=null
    private var visualSessionData:Map<String,Any?> = emptyMap()
    private var visualVoiceData:Any?=null
    fun lightFrame():Map<String,Any?> {
        // Sampling/boxing 780 values must never hold the sequencer/MIDI monitor.
        lightTap.snapshot(svc.showMs())
        return synchronized(this) { lightFrameState() }
    }
    private fun lightFrameState():Map<String,Any?> {
        // Session is immutable. Do not allocate every note of every bar on every visual frame
        // while holding the music lock: MIDI input and the sequencer need this same lock.
        val current=session
        if(current!==visualSession) {
            visualSessionData=current.json();visualVoiceData=PreviewSong.settings(current);visualSession=current
        }
        val now=svc.showMs()
        val geometry=svc.room.geometry()
        val visualMembers=members().filter { svc.store.online(it.unitId) && (it.unitId!=controlWall || light.screen) }
            .sortedBy { geometry.slice(it.unitId)?.index ?: it.wall }
        val ids=visualMembers.map { it.unitId }
        val index=ids.indexOf(svc.store.unitId).coerceAtLeast(0)
        val count=ids.size.coerceIn(1,10)
        return mapOf("visual_renderer" to (InstrumentActivity.current?.visualStatus() ?: emptyMap<String,Any>()),"run" to runId,"show_ms" to now,"session" to visualSessionData,"voice_settings" to visualVoiceData,
            "selected" to selected,"focused_module" to focusedModule,"visual_state" to light.json(),
            "visual_audio" to visualAudio(now),"visual_positions" to fixedVisualPositions(),"running" to timeline.running,"start_ms" to timeline.startMs,
            "pattern" to timeline.pattern,"pending" to timeline.pending,"switch_ms" to timeline.switchMs,"loop" to timeline.loopState(),"held" to wallNotes(),
            "bar_states" to timeline.barState(session,now),"members" to members().map { mapOf("id" to it.unitId) },
            "visual_layout" to mapOf("index" to index.coerceAtMost(count-1),"count" to count,
                "range" to LightLayout.segment(index.coerceAtMost(count-1),count)))
    }

    @Synchronized fun snapshot(): Map<String,Any?> = linkedMapOf(
        "run" to runId,"run_born" to runBorn,"live_sequence" to liveSequence,"sync_sequence" to syncSequence,"active" to active,"leader" to coordinator,"control_wall" to controlWall,"show_ms" to svc.showMs(),"revision" to revision,
        "sound_origin" to if(previewContext)PreviewSong.json(previewOrigin) else null,
        "preview" to previewContext,"preview_song" to if(previewContext)PreviewSong.json(session) else null,
        "demos" to if(previewContext)previewLibrary.demos()+PreviewJams.catalogue() else emptyList<Any>(),
        "focused_bar" to focusedBar,"focused_module" to focusedModule,"focused_effect" to focusedEffect,"focused_mix" to focusedMix,
        "visual_state" to light.json(),"visual_audio" to lightTap.cached(),"visual_positions" to fixedVisualPositions(),
        "output" to "room","bar_states" to timeline.barState(session,svc.showMs()),
        "voice_settings" to PreviewSong.settings(session),"can_undo" to history.canUndo,"can_redo" to history.canRedo,
        "controllers" to if(previewContext)controllers.snapshot() else emptyList<Any>(),
        "capabilities" to mapOf("light_flow" to 1,"reset_sound" to previewContext,"preview_version" to 2,"room" to true,"midi" to true,"glide_parts" to session.parts.mapIndexedNotNull { i,p ->if(i>0 && p.patch<128)i else null }),
        "songs" to if(previewContext)previewLibrary.list().map { mapOf("id" to it.id,"name" to it.name,"modified" to it.modified) } else emptyList<Any>(),
        "song_id" to previewId,"dirty" to (previewContext && session!=previewSaved),
        "session" to session.json(),"running" to timeline.running,"start_ms" to timeline.startMs,"pattern" to timeline.pattern,
        "loop" to timeline.loopState(),"pending" to timeline.pending,"switch_ms" to timeline.switchMs,"recording" to recording,"view" to view,"selected" to selected,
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
        val isPreview=o["preview"]==true
        if(isPreview!=previewContext)switchContext(isPreview)
        val new=if(isPreview)PreviewSong.decode(MiniJson.write(o["preview_song"])) else Session.decode(MiniJson.write(o["session"]))
        if(isPreview)previewOrigin=(o["sound_origin"] as? Map<*,*>)?.let { runCatching { SoundReset.capture(PreviewSong.decode(MiniJson.write(it))) }.getOrNull() } ?: SoundReset.recover(new,null,null)
        if(o["active"]!=true) {
            coordinator=leader; lastLeaderSeen=svc.showMs(); error=""; history.replace(new)
            leave()
            return
        }
        val joining=!active
        if(!active) { sound.start(); sound.configure(new); active=true; attachRoomOutput(); input.start(); startTimer();  }
        coordinator=leader; lastLeaderSeen=svc.showMs(); error=""
        if(joining)svc.bluetooth.instrumentInputs().forEach { (id,label) ->labelSurface(id,label) }
        controlWall=o["control_wall"] as? String ?: leader
        val wasRunning=timeline.running; val oldStart=timeline.startMs
        if(new!=session) { val old=session;history.replace(new);timeline.syncBars(old,new,svc.showMs());sound.configure(new);if(previewContext) { previewEvents.clear();cursor=maxOf(svc.showMs(),timeline.startMs) } }
        val run=o["running"]==true; val start=(o["start_ms"] as Number).toLong(); val pat=(o["pattern"] as Number).toInt()
        if(run && (!wasRunning || start!=oldStart)) { sound.release(live=false); timeline.start(start,pat)
            val barMs=240000.0/new.bpm
            cursor=if(svc.showMs()>start)start+(kotlin.math.ceil((svc.showMs()-start)/barMs)*barMs).toLong() else start }
        if(!run && wasRunning) { timeline.stop(); sound.release() }
        if(!run) timeline.request(pat,svc.showMs(),new.bpm)
        val pending=(o["pending"] as? Number)?.toInt()
        if(pending!=null && timeline.pending!=pending) timeline.request(pending,(o["switch_ms"] as Number).toLong()-1,new.bpm)
        val oldLoop=timeline.loopState()
        timeline.restoreLoop(o["loop"] as? Map<*,*>)
        if(oldLoop!=timeline.loopState() && previewContext){previewEvents.clear();cursor=maxOf(svc.showMs(),timeline.startMs)}
        if(previewContext)timeline.restoreBarState(o["bar_states"] as? List<*> ?: emptyList<Any>(),svc.showMs())
        focusedBar=(o["focused_bar"] as? Number)?.toInt()?.coerceIn(0,7) ?:0
        focusedModule=o["focused_module"] as? String ?: "main";focusedEffect=o["focused_effect"] as? String ?: "delay";focusedMix=o["focused_mix"] as? String ?: "stereo"
        light=LightState.read(o["visual_state"])
        view=o["view"] as? String ?: "jam"
        if((o["live_sequence"] as? Number)?.toLong()?.let { it>=receivedLive }!=false)selected=(o["selected"] as? Number)?.toInt()?.coerceIn(0,3) ?:0
        remoteControllerRules=(o["controllers"] as? List<*>)?.mapNotNull { raw ->val d=raw as? Map<*,*> ?: return@mapNotNull null;val id=d["id"] as? String ?: return@mapNotNull null;id to d }?.toMap().orEmpty()
        remoteControllerParts=(o["controllers"] as? List<*>)?.mapNotNull { raw -> val d=raw as? Map<*,*> ?: return@mapNotNull null
            val id=d["id"] as? String ?: return@mapNotNull null; val part=(d["part"] as? Number)?.toInt() ?: return@mapNotNull null;id to part
        }?.toMap().orEmpty()
        recording=o["recording"]==true
        canUndo=o["can_undo"]==true; canRedo=o["can_redo"]==true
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
            surface.learnTrigger=item["learning"]==true
        }
    }
    private fun playScheduled(e:MusicalEvent,now:Long) {
        val part=session.parts[e.part];val at=if(previewContext)-1 else scheduledAt(e.atMs,now)
        if(e.parameter!=null) { if(e.parameter!=Parameter.AZIMUTH)sound.apply(e.part,e.parameter!!,e.value,part,session.bpm,at) }
        else if(e.pitch==-2)sound.release(e.part,at,live=false)
        else if(roomOutput || route(e)==svc.store.unitId)sound.note(e.part,e.pitch,e.velocity,at)
    }
    private fun syncControllerParts() {
        controllers.snapshot().forEach { d -> val id=d["id"] as String;val part=d["part"] as Int
            surfaces[id]?.part=part
            surfaces.filterKeys { it.startsWith("$id/c") }.values.forEach { it.part=part }
        }
    }
    private fun previewUndo(redo:Boolean) {
        val old=session;val target=(if(redo)history.redoTarget else history.undoTarget) ?: return
        val barsOnly=old.copy(patterns=old.patterns.mapIndexed { pi,p ->p.copy(clips=p.clips.mapIndexed { ci,c ->c.copy(mutedBars=target.patterns[pi].clips[ci].mutedBars) }) })==target
        if(!barsOnly) { controllers.silence();stopNotes() }
        if(!(if(redo)history.redo() else history.undo()))return
        timeline.syncBars(old,session,svc.showMs());previewEvents.clear();cursor=maxOf(svc.showMs(),timeline.startMs);revision++;sound.configure(session)
    }
    private fun previewCommand(action:String,q:Map<String,String>,p:Int):Boolean {
        fun int(k:String,default:Int=0)=q[k]?.toInt() ?: default
        val now=svc.showMs()
        val old=session
        when(action) {
            "new","starter" -> { val next=if(action=="new")Session() else previewLibrary.starter(q["demo"] ?: "french_house");controllers.silence();transportStop();history.replace(next);previewOrigin=SoundReset.capture(next);timeline.request(0,now,next.bpm);previewId=null;previewSaved=if(action=="new")next else null;revision++;sound.configure(session);persist() }
            "save","save_as" -> { val name=q["name"].orEmpty().trim();require(name.isNotEmpty());edit { it.copy(name=name) };previewId=previewLibrary.save(session,if(action=="save_as")null else previewId);previewSaved=session;savedRevision=-1;persist() }
            "load" -> { val id=q["id"].orEmpty();val next=previewLibrary.load(id);controllers.silence();transportStop();history.replace(next);previewOrigin=SoundReset.capture(next);timeline.request(0,now,next.bpm);previewId=id;previewSaved=next;revision++;sound.configure(session);persist() }
            "controller_connect" -> labelSurface(q["source"].orEmpty(),q["label"].orEmpty(),q["legacy_prefix"]?.takeIf { it.isNotEmpty() })
            "controller_assign" -> { controllers.assign(q["id"].orEmpty(),int("target",-1).takeIf { it>=0 });syncControllerParts();persistControllers() }
            "controller_trigger" -> { controllers.trigger(q["id"].orEmpty(),q["stage"] ?: "learn");persistControllers() }
            "controller_action" -> { controllers.learnAction(q["id"].orEmpty(),q["control"]?.takeIf { it.isNotEmpty() });persistControllers() }
            "focus" -> {
                val m=q["module"] ?: "main";val fx=q["effect"] ?: focusedEffect;val mix=q["mix"] ?: focusedMix
                require(m in listOf("main","envelope","filter","voice","effects","mix"));require(fx in listOf("drive","chorus","delay","reverb"));require(mix in listOf("stereo","eq"))
                focusedBar=int("bar",focusedBar).coerceIn(0,session.patterns[timeline.pattern].bars-1);focusedModule=m;focusedEffect=fx;focusedMix=mix;view=q["view"]?.takeIf { it in listOf("jam","shape","compose") } ?: "shape";lastSync=0
            }
            "controller_learn" -> { controllers.learn(q["id"].orEmpty(),q["parameter"]?.takeIf { it.isNotEmpty() }?.let { Parameter.valueOf(it.uppercase()) });persistControllers() }
            "reset_sound" -> {
                val scope=q["scope"] ?: "part";require(scope in listOf("part","all"))
                val next=SoundReset.restore(session,previewOrigin,if(scope=="all")null else p)
                if(next!=session) { edit { next };previewEvents.clear();cursor=maxOf(now,timeline.startMs);sound.release(if(scope=="all")null else p);Parameter.values().filter { it!=Parameter.AZIMUTH }.forEach(controllers::parameterChanged) }
            }
            "loop_range" -> { val a=int("from");val b=int("to");require(b==0 || b<=session.patterns[timeline.pattern].bars);timeline.requestLoop(a,b,maxOf(now,cursor),session.bpm);if(q["view"]=="compose"){focusedBar=int("bar",a).coerceIn(0,session.patterns[timeline.pattern].bars-1);view="compose"};previewEvents.clear();cursor=maxOf(now,timeline.startMs);lastSync=0 }
            "bar_mute" -> { val b=int("bar");require(b in 0 until session.patterns[timeline.pattern].bars);clipEdit(timeline.pattern,p) { it.copy(mutedBars=if(b in it.mutedBars)it.mutedBars-b else it.mutedBars+b) } }
            "clear_solos" -> edit { it.copy(parts=it.parts.map { part ->part.copy(solo=false) }) }
            "bypass" -> { val fx=InstrumentEffect.valueOf(q["effect"].orEmpty().uppercase());partEdit(p) { it.copy(bypassedEffects=if(fx in it.bypassedEffects)it.bypassedEffects-fx else it.bypassedEffects+fx) } }
            "hit" -> { require(p==0 && session.parts[p].patch==258);partEdit(p) { it.copy(voice=it.voice.copy(hitShape=q["shape"]?.let { v -> v=="1" } ?: it.voice.hitShape,hitFilter=q["filter"]?.let { v -> v=="1" } ?: it.voice.hitFilter)) } }
            "voice" -> { require(p>0);require(int("glide_ms")==0 || session.parts[p].patch<128) { "glide requires a subtractive sound" };val v=session.parts[p].voice;partEdit(p) { it.copy(voice=v.copy(mode=q["mode"]?.let { VoiceMode.valueOf(it.uppercase()) } ?: v.mode,glideMs=int("glide_ms",v.glideMs),overlapOnly=q["overlap_only"]?.let { it=="1" } ?: v.overlapOnly)) } }
            "edit_note" -> { val index=int("index",-1);val n=session.patterns[timeline.pattern].clips[p].notes.getOrNull(index)
                edit { SongEdits.note(it,timeline.pattern,p,index,int("tick",n?.tick ?: 0),int("length",n?.length ?:24),int("pitch",n?.pitch ?:60),q["velocity"]?.toDouble() ?: n?.velocity ?: .8,q["remove"]=="1") } }
            "delete_notes" -> { val indices=q["indices"].orEmpty().split(',').map { it.toInt() }.toSet();val clip=session.patterns[timeline.pattern].clips[p];require(indices.isNotEmpty()&&indices.all { it in clip.notes.indices });clipEdit(timeline.pattern,p) { it.copy(notes=it.notes.filterIndexed { i,_ ->i !in indices }) } }
            "clear" -> { val scope=q["scope"] ?: "bars";val a=int("from_bar");val count=int("bars",1)
                val next=SongEdits.clear(session,timeline.pattern,p,scope,a,count)
                held.values.filter { (scope=="pattern" || it.part==p) && (scope!="bars" || it.tick in a*BAR until (a+count)*BAR) }.forEach { it.capture=false }
                edit { next }
            }
            "stop" -> { controllers.silence();transportStop() }
            else -> return false
        }
        if(action in listOf("bar_mute","clear","edit_note","delete_notes","voice","load","new","starter")) {
            timeline.syncBars(old,session,now);previewEvents.clear();cursor=maxOf(now,timeline.startMs)
            if(action in listOf("clear","edit_note","delete_notes","voice"))sound.release(if(action=="clear" && q["scope"]=="pattern")null else p,live=false)
        }
        return true
    }
    @Synchronized private fun pump() {
        if(closed)return
        val now=svc.showMs()
        if(active && sound.suspended && (svc.lamp.lit || timeline.running || held.isNotEmpty() || remoteHeld.isNotEmpty()))sound.resume()
        if(previewContext && coordinator==svc.store.unitId)controllers.pump()
        if(previewContext && coordinator!=svc.store.unitId)for((id,s) in surfaces) {
            val base=id.substringBeforeLast("/c",id)
            val rules=remoteControllerRules[base]
            if((rules?.get("trigger") as? List<*>)?.size==2 && s.updateTrigger(now) && s.command) {
                listOf(s.triggerA,s.triggerB).forEach { pitch ->s.held.remove(pitch)?.let { sound.note(it.first,pitch,0.0,live=true) } }
            }
        }
        if(!active && now>stopAt) { coordinator=""; ticker?.cancel(false); timerStarted=false; return }
        if(active)publishWall(now)
        roomSession=session; roomOrigin=timeline.startMs; roomPattern=timeline.pattern; placeParts(now)
        if(active && coordinator!=svc.store.unitId && now-lastLeaderSeen>3000) {
            if(now-lastLeaderSeen>HOST_GONE_MS) {
                AgentLog.add("instrument: host $coordinator silent for ${(now-lastLeaderSeen)/1000} s, closed here")
                leave(); error=""; return
            }
            if(timeline.running) { timeline.stop(); sound.release() }
            remoteHeld=emptyList(); recording=false; error="instrument host disconnected"; return
        }
        if(active) {
            val end=now+120
            if(timeline.running) {
                val from=maxOf(cursor,now-30)
                if(end>from) for(e in timeline.events(session,from,end)) {
                    if(previewContext)previewEvents.add(e) else playScheduled(e,now)
                }
                cursor=maxOf(cursor,end); timeline.settle(now)
            }
            if(previewContext)while((previewEvents.peek()?.atMs ?: Long.MAX_VALUE)<=now)playScheduled(previewEvents.remove(),now)
            if(coordinator==svc.store.unitId) {
                for(s in surfaces.values) if(!previewContext && s.updateTrigger(now)) {
                    held.filterKeys { it.startsWith("${s.id}:") }.values.filter { it.pitch==s.triggerA || it.pitch==s.triggerB }.forEach { it.capture=false }
                    disconnect(s.id)
                }
                // Touch surfaces send heartbeats; physical MIDI releases on transport disconnect.
                surfaces.values.filter { it.id.startsWith("touch") && now-it.seenMs>3000 }.map { it.id }.forEach(::disconnect)
            }
        }
        if(active)kinect.step(now)
        if(now-lastSave>1000) {
            if(active && !sound.suspended) {
                // The render thread records energy continuously; slow UI polling must not
                // mistake the gaps between delay echoes for a finished effect tail.
                val quiet=Synth.lightSilenceMs()>=1000
                if(idleAudio.shouldSuspend(now,svc.lamp.lit,timeline.running,held.isNotEmpty()||remoteHeld.isNotEmpty(),quiet))sound.suspend()
            }
            if(active && (timeline.running || held.isNotEmpty()))svc.lamp.touch("instrument"); persist(); lastSave=now }
        if(coordinator==svc.store.unitId && now-lastSync>250) {
            lastSync=now; syncSequence++
            // Encoded off the hub's lock: keys wait for that lock, and packing the session took long on a busy unit.
            val snap=snapshot(); val targets=members().filter { it.unitId!=svc.store.unitId }
            if(targets.isNotEmpty() && syncing.compareAndSet(false,true)) io.execute {
                try {
                    val payload=form(mapOf("action" to "sync","data" to PackedSnapshot.encode(MiniJson.write(snap)))).toByteArray()
                    for(member in targets) {
                        val gate=busy.getOrPut(member.unitId) { AtomicBoolean() }
                        if(gate.compareAndSet(false,true)) io.execute {
                            try { val addr=svc.store.addrOf(member.unitId); if(addr!=null) Peers.request(addr,"POST","/api/instrument/sync",1500,payload) }
                            finally { gate.set(false) }
                        }
                    }
                } finally { syncing.set(false) }
            }
        }
    }
    private fun scheduledAt(at:Long,now:Long)=sound.engineAt(at,now)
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
        /** A follower that hears nothing from its host this long stops following (snapshots come every 250 ms). */
        const val HOST_GONE_MS = 20_000L
        fun form(q:Map<String,String>)=q.entries.joinToString("&") { "${URLEncoder.encode(it.key,"UTF-8")}=${URLEncoder.encode(it.value,"UTF-8")}" }
    }
}
