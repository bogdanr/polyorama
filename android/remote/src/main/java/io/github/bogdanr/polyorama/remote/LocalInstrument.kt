package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import android.util.AtomicFile
import io.github.bogdanr.polyorama.core.instrument.*
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.synth.Synth
import java.io.File
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Phone-owned music and audio. No room client, pairing, network or projector power dependency. */
class LocalInstrument(private val context:Context,private val preview:Boolean=true) : PortableInstrument.Output {
    private val directory=File(context.filesDir,if(preview)"instrument-preview" else "instrument").apply { mkdirs() }
    private val recovery=AtomicFile(File(directory,"current.json"))
    private val library=if(preview)PreviewLibrary(directory).also { it.importLegacy(File(context.filesDir,"instrument")) } else null
    private var songId:String?=null
    private var savedSong:Session?=null
    private val pending=java.util.PriorityQueue<MusicalEvent>(compareBy<MusicalEvent> { it.atMs }.thenBy { if(it.pitch==-2)0 else if(it.velocity==0.0)1 else 2 })
    private var lastMeterAt=0L
    private val audio=context.getSystemService(AudioManager::class.java)
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { if(it!=AudioManager.AUDIOFOCUS_GAIN)pause(false) }.build()
    private var voices:InstrumentVoices?=null
    private var configured=Session()
    private var error=""
    private var closed=false
    private var active=true
    private var lastSavedAt=0L
    private var savedRevision=0L
    private var audition:Session?=null
    private val auditionTimeline=Timeline()
    private var auditionCursor=0L
    private var auditionEnd=0L
    private val lightTap=io.github.bogdanr.polyorama.synth.LightTap()
    private val samples=FloatArray(2048)
    private var peakRms=0.0
    private var recoveredOrigin:Session?=null
    private val restored=readRecovery()
    private val model=PortableInstrument(restored,this,recoveredOrigin ?: restored)
    private val controllerFile=AtomicFile(File(directory,"controllers.json"))
    private var bleDevices=emptyList<Map<String,String>>()
    private var midiError=""
    private val controllers=InstrumentControllers({ model.selected },{ part,p -> model.session.parts[part].value(p) },{ action,args ->
        val now=SystemClock.elapsedRealtime()
        if(action=="note" && (args["velocity"]?.toDoubleOrNull() ?: 0.0)>0)startAudio()
        if(action=="next_pattern")model.command("pattern",args+("pattern" to ((model.timeline.pattern+1)%8).toString()),now)
        else model.command(action,args,now)
    },{ SystemClock.elapsedRealtime() }).also { c ->
        runCatching { c.restore(MiniJson.obj(controllerFile.openRead().bufferedReader().use { it.readText() })) }
    }
    private val midi=if(preview)PhoneMidi(context,::midiConnect,::midiDisconnect,::midiMessage,::midiScanResult) else null
    @Synchronized private fun midiConnect(id:String,label:String) { if(!closed)controllers.connect(id,label) }
    @Synchronized private fun midiDisconnect(id:String) { controllers.disconnect(id) }
    @Synchronized private fun midiMessage(id:String,status:Int,a:Int,b:Int) {
        if(!active || closed)return
        try { controllers.midi(id,status,a,b);if(controllers.takeProfileChange())saveControllers() }catch(e:Exception) { error=e.message.orEmpty();stopAudio() }
    }
    @Synchronized private fun midiScanResult(devices:List<Map<String,String>>,problem:String) { bleDevices=devices;midiError=problem }
    private var controllerProfile=""
    private fun saveControllers() {
        val text=MiniJson.write(controllers.profiles());if(text==controllerProfile)return
        val stream=controllerFile.startWrite()
        try { stream.write(text.toByteArray());controllerFile.finishWrite(stream);controllerProfile=text }
        catch(e:Exception) { controllerFile.failWrite(stream);throw e }
    }
    fun scanMidi() { midi?.scan() }
    private val worker=Executors.newSingleThreadScheduledExecutor { task -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);task.run() },"PhoneInstrument").apply { isDaemon=true } }
    init { midi?.start();worker.scheduleAtFixedRate({ synchronized(this) {
        if(!closed)try {
            val now=SystemClock.elapsedRealtime()
            controllers.pump()
            val test=audition
            if(test!=null) {
                if(now>=auditionEnd)endAudition() else {
                    val end=minOf(now+100,auditionEnd)
                    for(e in auditionTimeline.events(test,maxOf(auditionCursor,now-30),end))event(e,false)
                    auditionCursor=maxOf(auditionCursor,end)
                }
            } else model.pump(now)
            if(preview)while((pending.peek()?.atMs ?: Long.MAX_VALUE)<=now)sendEvent(pending.remove(),false)
            if(voices!=null && now-lastMeterAt>=50) {
                lastMeterAt=now;val n=Synth.tap(samples);var sum=0.0
                for(i in 0 until n)sum+=samples[i].toDouble()*samples[i]
                if(n>0)peakRms=maxOf(peakRms,sqrt(sum/n))
            }
            if(savedRevision!=model.revision && now-lastSavedAt>=500)saveRecovery()
        }catch(e:Exception) { error=e.message ?: "Audio unavailable"; stopAudio(); model.stop(SystemClock.elapsedRealtime()) }
    } },0,if(preview)2 else 12,TimeUnit.MILLISECONDS) }
    private fun readRecovery():Session = try {
        if(preview) {
            val restored=library!!.recover()
            songId=restored?.id
            savedSong=try { songId?.let { library.load(it) } }catch(_:Exception) { null }
            val legacy=File(context.filesDir,"instrument/current.json")
            val migrated=if(restored==null && legacy.exists())runCatching { Session.decode(legacy.readText()) }.getOrNull() else null
            val current=restored?.session ?: migrated ?: Session().also { savedSong=it }
            recoveredOrigin=SoundReset.recover(current,savedSong,restored?.origin)
            current
        } else if(recovery.baseFile.exists() || File(directory,"current.json.bak").exists())recovery.openRead().use { Session.decode(it.bufferedReader().readText()) } else Session()
    }catch(e:Exception) { error="Saved session could not be opened"; Session() }
    private fun write(file:AtomicFile,s:Session) {
        val stream=file.startWrite()
        try { stream.write(s.encode().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch(e:Exception) { file.failWrite(stream);throw e }
    }
    private fun saveRecovery() { if(preview)library!!.recover(model.session,songId,model.soundOrigin) else write(recovery,model.session);savedRevision=model.revision;lastSavedAt=SystemClock.elapsedRealtime() }
    override fun configure(session:Session) { configured=session;if(audition==null)voices?.configure(session) }
    private fun startAudio() {
        check(active) { "Instrument paused" }
        if(voices!=null)return
        check(audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio is in use by another app" }
        try {
            Synth.acquire(Synth.Config(defaultSynths=false))
            Synth.observeLight(true)
            voices=InstrumentVoices { wire,at -> if(at<0)Synth.send(wire) else Synth.sendAt(at,wire) }
            voices!!.configure(audition ?: configured)
            peakRms=0.0
        }catch(e:Exception) { audio.abandonAudioFocusRequest(focus);throw e }
    }
    private fun engineAt(at:Long):Long {
        val heard=Synth.msAtNanoTime(System.nanoTime())
        return maxOf(Synth.nowMs(),(if(heard>=0)heard else Synth.nowMs())+at-SystemClock.elapsedRealtime())
    }
    override fun event(event:MusicalEvent,live:Boolean) {
        if(preview && !live) { pending.add(event);return }
        sendEvent(event,live)
    }
    private fun sendEvent(event:MusicalEvent,live:Boolean) {
        val v=voices ?: return
        val at=if(live || preview)-1 else engineAt(event.atMs)
        val s=audition ?: model.session
        when {
            event.pitch == -2 -> v.release(event.part,at,live=false)
            event.parameter!=null -> v.apply(event.part,event.parameter!!,event.value,s.parts[event.part],s.bpm,at,live)
            event.pitch>=0 -> v.note(event.part,event.pitch,event.velocity,at,live)
        }
    }
    override fun invalidate(parts:Set<Int>) {
        if(!preview)return
        pending.clear()
        for(part in parts)voices?.release(part)
    }
    override fun release(atMs:Long) { voices?.release(atMs=engineAt(atMs)) }
    private fun stopAudio() {
        pending.clear()
        if(voices!=null) { voices?.release();Synth.observeLight(false);Synth.release();voices=null }
        audio.abandonAudioFocusRequest(focus)
    }
    private fun endAudition() { audition=null;auditionTimeline.stop();stopAudio() }
    @Synchronized fun resume() { if(!closed) { active=true;midi?.start() } }
    @Synchronized fun pause(background:Boolean=true) {
        if(closed)return
        if(background) { active=false;midi?.stop();controllers.releaseAll() }
        endAudition();model.stop(SystemClock.elapsedRealtime());stopAudio()
        try { saveRecovery() }catch(e:Exception) { error=e.message ?: "Could not save session" }
    }
    @Synchronized fun close() { pause();closed=true;worker.shutdownNow() }
    private fun takes()=directory.listFiles()?.filter { it.name.matches(Regex("take-[a-f0-9-]+\\.json")) }?.sortedByDescending { it.lastModified() }.orEmpty()
    private fun previewCommand(action:String,args:Map<String,String>,now:Long) {
        error=""
        when(action) {
            "focus" -> model.command(action,args,now)
            "controller_trigger" -> { controllers.trigger(args["id"].orEmpty(),args["stage"] ?: "learn");saveControllers() }
            "controller_action" -> { controllers.learnAction(args["id"].orEmpty(),args["control"]?.takeIf { it.isNotEmpty() });saveControllers() }
            "controller_assign" -> { controllers.assign(args["id"].orEmpty(),args["target"]?.toIntOrNull()?.takeIf { it>=0 });saveControllers() }
            "controller_learn" -> { controllers.learn(args["id"].orEmpty(),args["parameter"]?.takeIf { it.isNotEmpty() }?.let { Parameter.valueOf(it.uppercase()) });saveControllers() }
            "controller_ble" -> midi?.connectBle(args["id"].orEmpty())
            "new","starter" -> {
                val next=if(action=="starter")library!!.starter(args["demo"] ?: "french_house") else Session()
                controllers.silence();model.stop(now);stopAudio();songId=null
                model.replace(next,now);savedSong=if(action=="new")next else null;saveRecovery()
            }
            "save","save_as" -> {
                val name=args["name"].orEmpty().trim()
                require(name.isNotEmpty()) { "name_required" }
                model.rename(name)
                songId=library!!.save(model.session,if(action=="save_as")null else songId)
                savedSong=model.session;saveRecovery()
            }
            "load" -> {
                val id=args["id"].orEmpty();val next=library!!.load(id)
                controllers.silence();model.stop(now);stopAudio();model.replace(next,now)
                songId=id;savedSong=next;saveRecovery()
            }
            "audition" -> {
                model.stop(now);endAudition()
                audition=ListeningTests.session(args["id"].orEmpty(),model.session,model.timeline.pattern)
                startAudio();auditionTimeline.start(now+180);auditionCursor=now+180
                auditionEnd=now+180+(audition!!.patterns[0].ticks*60000L/(audition!!.bpm*PPQ))
            }
            else -> {
                if(action=="bars") {
                    val bars=args["bars"]?.toIntOrNull() ?: error("bars required")
                    val pat=model.session.patterns[model.timeline.pattern]
                    require(pat.clips.all { c -> c.notes.all { it.tick+it.length<=bars*BAR } && c.motions.all { it.tick<bars*BAR } }) { "shorten_bars" }
                }
                if(action in listOf("play","record") || (action=="note" && (args["velocity"]?.toDoubleOrNull() ?: .8)>0))startAudio()
                if(action in listOf("stop","close"))controllers.silence()
                model.command(action,args,now)
                if(action=="select")controllers.focusChanged()
                if(action=="reset_sound")Parameter.values().filter { it!=Parameter.AZIMUTH }.forEach(controllers::parameterChanged)
                if(action=="parameter")controllers.parameterChanged(Parameter.valueOf(args["parameter"].orEmpty().uppercase()))
                if(action in listOf("stop","close") || (action in listOf("play","undo","redo") && !model.timeline.running))stopAudio()
            }
        }
    }
    fun request(method:String,path:String,body:String):String {
        // Visual observation and JSON encoding do not hold the MIDI/sequencer monitor.
        if(method=="GET" && path.endsWith("?light=1"))lightTap.snapshot(SystemClock.elapsedRealtime())
        val reply=synchronized(this) { requestData(method,path,body) }
        return MiniJson.write(reply)
    }
    private fun requestData(method:String,path:String,body:String):Map<String,Any?> {
        return try {
            check(!closed)
            require(path.substringBefore('?')=="/api/instrument")
            if(method=="GET" && path.endsWith("?light=1")) {
                val now=SystemClock.elapsedRealtime()
                return mapOf("status" to 200,"data" to (model.snapshot(now)+mapOf(
                    "voice_settings" to PreviewSong.settings(model.session),"visual_audio" to if(voices!=null)lightTap.cached() else emptyMap<String,Any?>())))
            }
            if(method=="POST") {
                val args=body.split('&').filter { it.isNotEmpty() }.associate { field ->
                    val pair=field.split('=',limit=2)
                    URLDecoder.decode(pair[0],"UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" },"UTF-8")
                }
                val action=args["action"] ?: error("action required")
                val now=SystemClock.elapsedRealtime()
                if(action !in listOf("heartbeat","open","audition") && audition!=null)endAudition()
                if(preview)previewCommand(action,args,now) else {
                when(action) {
                    "save" -> {
                        model.rename(args["name"].orEmpty().trim())
                        check(takes().size<64) { "Saved session limit reached" }
                        write(AtomicFile(File(directory,"take-${UUID.randomUUID()}.json")),model.session);saveRecovery()
                    }
                    "load" -> {
                        val id=args["id"].orEmpty();require(id.matches(Regex("take-[a-f0-9-]+")))
                        stopAudio();model.replace(Session.decode(File(directory,"$id.json").readText()),now);saveRecovery()
                    }
                    "audition" -> {
                        model.stop(now);endAudition()
                        audition=ListeningTests.session(args["id"].orEmpty(),model.session,model.timeline.pattern)
                        startAudio();auditionTimeline.start(now+180);auditionCursor=now+180
                        auditionEnd=now+180+(audition!!.patterns[0].ticks*60000L/(audition!!.bpm*PPQ))
                    }
                    else -> {
                        error=""
                        if(action in listOf("play","record") || (action=="note" && (args["velocity"]?.toDoubleOrNull() ?: .8)>0))startAudio()
                        model.command(action,args,now)
                        if(action in listOf("stop","close") || (action in listOf("play","undo","redo") && !model.timeline.running))stopAudio()
                    }
                }
                }
            } else require(method=="GET")
            val snapshot=model.snapshot(SystemClock.elapsedRealtime()).toMutableMap()
            snapshot["visual_audio"]=if(voices!=null)lightTap.cached() else emptyMap<String,Any?>()
            if(preview) {
                snapshot["preview"]=true
                snapshot["demos"]=library!!.demos()+PreviewJams.catalogue()
                snapshot["output"]="phone"
                snapshot["controllers"]=controllers.snapshot()
                snapshot["ble_devices"]=bleDevices
                snapshot["midi_error"]=midiError
                snapshot["songs"]=library!!.list().map { mapOf("id" to it.id,"name" to it.name,"modified" to it.modified) }
                snapshot["voice_settings"]=PreviewSong.settings(model.session)
                snapshot["song_id"]=songId
                snapshot["dirty"]=model.session!=savedSong
                snapshot["capabilities"]=mapOf("light_flow" to 1,"reset_sound" to true,"room" to true,"midi" to true,"song_files" to true,"clear" to true,
                    "glide_parts" to model.session.parts.mapIndexedNotNull { i,p -> if(i>0 && p.patch<128)i else null })
            }
            snapshot["takes"]=if(preview)emptyList<Any>() else takes().mapNotNull { f -> try { mapOf("id" to f.nameWithoutExtension,"name" to Session.decode(f.readText()).name.ifEmpty { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(f.lastModified())) }) }catch(_:Exception) { null } }
            snapshot["error"]=error;snapshot["audition"]=audition!=null
            snapshot["audio_running"]=voices!=null;snapshot["audio_peak_rms"]=peakRms
            if(voices!=null) { val s=Synth.stats();snapshot["audio_blocks"]=s.blocks;snapshot["audio_xruns"]=s.xruns;snapshot["audio_oom"]=s.amyOom }
            mapOf("status" to 200,"data" to snapshot)
        }catch(e:Exception) { mapOf("status" to 400,"data" to mapOf("ok" to false,"error" to (e.message ?: "Instrument unavailable"))) }
    }
}
