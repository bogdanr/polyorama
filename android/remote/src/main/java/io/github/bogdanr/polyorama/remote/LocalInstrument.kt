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
class LocalInstrument(private val context:Context) : PortableInstrument.Output {
    private val directory=File(context.filesDir,"instrument").apply { mkdirs() }
    private val recovery=AtomicFile(File(directory,"current.json"))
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
    private val samples=FloatArray(2048)
    private var peakRms=0.0
    private val model=PortableInstrument(readRecovery(),this)
    private val worker=Executors.newSingleThreadScheduledExecutor { task -> Thread(task,"PhoneInstrument").apply { isDaemon=true } }
    init { worker.scheduleAtFixedRate({ synchronized(this) {
        if(!closed)try {
            val now=SystemClock.elapsedRealtime()
            val test=audition
            if(test!=null) {
                if(now>=auditionEnd)endAudition() else {
                    val end=minOf(now+100,auditionEnd)
                    for(e in auditionTimeline.events(test,maxOf(auditionCursor,now-30),end))event(e,false)
                    auditionCursor=maxOf(auditionCursor,end)
                }
            } else model.pump(now)
            if(voices!=null) { val n=Synth.tap(samples); if(n>0)peakRms=maxOf(peakRms,sqrt(samples.take(n).sumOf { it.toDouble()*it }/n)) }
            if(savedRevision!=model.revision && now-lastSavedAt>=500)saveRecovery()
        }catch(e:Exception) { error=e.message ?: "Audio unavailable"; stopAudio(); model.stop(SystemClock.elapsedRealtime()) }
    } },0,12,TimeUnit.MILLISECONDS) }
    private fun readRecovery():Session = try {
        if(recovery.baseFile.exists() || File(directory,"current.json.bak").exists())recovery.openRead().use { Session.decode(it.bufferedReader().readText()) } else Session()
    }catch(e:Exception) { error="Saved session could not be opened"; Session() }
    private fun write(file:AtomicFile,s:Session) {
        val stream=file.startWrite()
        try { stream.write(s.encode().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch(e:Exception) { file.failWrite(stream);throw e }
    }
    private fun saveRecovery() { write(recovery,model.session);savedRevision=model.revision;lastSavedAt=SystemClock.elapsedRealtime() }
    override fun configure(session:Session) { configured=session;if(audition==null)voices?.configure(session) }
    private fun startAudio() {
        check(active) { "Instrument paused" }
        if(voices!=null)return
        check(audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio is in use by another app" }
        try {
            Synth.acquire(Synth.Config(defaultSynths=false))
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
        val v=voices ?: return
        val at=if(live)-1 else engineAt(event.atMs)
        val s=audition ?: model.session
        when {
            event.pitch == -2 -> v.release(event.part,at)
            event.parameter!=null -> v.apply(event.part,event.parameter!!,event.value,s.parts[event.part],s.bpm,at,live)
            event.pitch>=0 -> v.note(event.part,event.pitch,event.velocity,at,live)
        }
    }
    override fun release(atMs:Long) { voices?.release(atMs=engineAt(atMs)) }
    private fun stopAudio() {
        if(voices!=null) { voices?.release();Synth.release();voices=null }
        audio.abandonAudioFocusRequest(focus)
    }
    private fun endAudition() { audition=null;auditionTimeline.stop();stopAudio() }
    @Synchronized fun resume() { if(!closed)active=true }
    @Synchronized fun pause(background:Boolean=true) {
        if(closed)return
        if(background)active=false
        endAudition();model.stop(SystemClock.elapsedRealtime());stopAudio()
        try { saveRecovery() }catch(e:Exception) { error=e.message ?: "Could not save session" }
    }
    @Synchronized fun close() { pause();closed=true;worker.shutdownNow() }
    private fun takes()=directory.listFiles()?.filter { it.name.matches(Regex("take-[a-f0-9-]+\\.json")) }?.sortedByDescending { it.lastModified() }.orEmpty()
    @Synchronized fun request(method:String,path:String,body:String):String {
        return try {
            check(!closed)
            require(path.substringBefore('?')=="/api/instrument")
            if(method=="POST") {
                val args=body.split('&').filter { it.isNotEmpty() }.associate { field ->
                    val pair=field.split('=',limit=2)
                    URLDecoder.decode(pair[0],"UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" },"UTF-8")
                }
                val action=args["action"] ?: error("action required")
                val now=SystemClock.elapsedRealtime()
                if(action !in listOf("heartbeat","open","audition") && audition!=null)endAudition()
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
                        if(action in listOf("stop","close","undo","redo") || (action=="play" && !model.timeline.running))stopAudio()
                    }
                }
            } else require(method=="GET")
            val snapshot=model.snapshot(SystemClock.elapsedRealtime()).toMutableMap()
            snapshot["takes"]=takes().mapNotNull { f -> try { mapOf("id" to f.nameWithoutExtension,"name" to Session.decode(f.readText()).name.ifEmpty { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(f.lastModified())) }) }catch(_:Exception) { null } }
            snapshot["error"]=error;snapshot["audition"]=audition!=null
            snapshot["audio_running"]=voices!=null;snapshot["audio_peak_rms"]=peakRms
            if(voices!=null) { val s=Synth.stats();snapshot["audio_blocks"]=s.blocks;snapshot["audio_xruns"]=s.xruns;snapshot["audio_oom"]=s.amyOom }
            MiniJson.write(mapOf("status" to 200,"data" to snapshot))
        }catch(e:Exception) { MiniJson.write(mapOf("status" to 400,"data" to mapOf("ok" to false,"error" to (e.message ?: "Instrument unavailable")))) }
    }
}
