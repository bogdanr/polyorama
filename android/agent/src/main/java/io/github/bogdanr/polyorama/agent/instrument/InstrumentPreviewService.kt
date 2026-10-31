package io.github.bogdanr.polyorama.agent.instrument

import android.app.IntentService
import android.content.Intent
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.core.instrument.*
import io.github.bogdanr.polyorama.synth.Synth
import io.github.bogdanr.polyorama.synth.SynthNative
import java.io.File
import java.io.RandomAccessFile

/** Offline AMY rendering in its own process: it never opens a speaker or touches live AMY. */
@Suppress("DEPRECATION")
class InstrumentPreviewService:IntentService("instrument-preview") {
    override fun onHandleIntent(intent:Intent?) {
        val dir=File(filesDir,"instrument/previews").apply { mkdirs() }
        val sound=InstrumentSound()
        try {
            val request=File(dir,"request.json").readText()
            val source=Session.decode(request)
            File(dir,"error.txt").delete()
            for(kind in listOf("sounds","envelope","dry","wet","session")) {
                val base=if(kind=="envelope")source.copy(parts=source.parts.mapIndexed { i,p ->
                    if(i==1)p.copy(patch=0,parameters=p.parameters+mapOf(Parameter.ATTACK to .6,Parameter.DECAY to .5,Parameter.SUSTAIN to .5,Parameter.RELEASE to .7)) else p
                }) else source
                val s=if(kind=="dry")base.copy(parts=base.parts.map { it.copy(parameters=it.parameters+mapOf(Parameter.DELAY to 0.0,Parameter.REVERB to 0.0,Parameter.CHORUS to 0.0,Parameter.DRIVE to 0.0)) })
                    else if(kind=="wet")base.copy(parts=base.parts.map { it.copy(parameters=it.parameters+mapOf(Parameter.DELAY to .55,Parameter.REVERB to .45,Parameter.CHORUS to .25)) }) else base
                sound.stop()
                sound.start(Synth.Config(output=SynthNative.OUT_NONE,defaultSynths=false))
                sound.configure(s)
                // Fresh engine state makes dry/wet comparisons independent of previous tails.
                val block=ShortArray(960*2)
                sound.release(); repeat(2) { SynthNative.render(block,960) }
                val start=Synth.nowMs()
                val path=File(dir,"$kind.wav.part")
                RandomAccessFile(path,"rw").use { file ->
                    file.setLength(0); file.write(ByteArray(44))
                    val frames=if(kind=="session")48000*8 else 48000*5
                    val timeline=Timeline().apply { start(start) }
                    for(frame in 0 until frames step 960) {
                        val at=start+frame/48; val until=at+20
                        if(kind=="session" && s.patterns.any { p -> p.clips.any { it.notes.isNotEmpty() } }) {
                            for(e in timeline.events(s,at,until)) {
                                val parameter=e.parameter
                                if(parameter!=null)sound.apply(e.part,parameter,e.value,s.parts[e.part],s.bpm,e.atMs)
                                else if(e.pitch>=0)sound.note(e.part,e.pitch,e.velocity,e.atMs)
                            }
                        } else if(kind=="sounds") {
                            val part=frame/(48000)
                            if(part in 0..3 && frame%48000==0)sound.note(part,if(part==0)36 else 60,.75,at)
                            if(part in 0..3 && frame%48000==28800)sound.note(part,if(part==0)36 else 60,0.0,at)
                        } else {
                            if(frame==0)sound.note(1,48,.75,at)
                            if(frame==48000)sound.note(1,48,0.0,at)
                            if(frame==96000)sound.note(1,55,.75,at)
                            if(frame==144000)sound.note(1,55,0.0,at)
                        }
                        SynthNative.render(block,960)
                        val bytes=ByteArray(block.size*2)
                        for(i in block.indices) { val v=block[i].toInt(); bytes[i*2]=v.toByte(); bytes[i*2+1]=(v shr 8).toByte() }
                        file.write(bytes)
                    }
                    val size=(file.length()-44).toInt()
                    file.seek(0)
                    fun le(v:Int,n:Int) { repeat(n) { file.write(v shr(it*8)) } }
                    file.writeBytes("RIFF"); le(size+36,4); file.writeBytes("WAVEfmt "); le(16,4); le(1,2); le(2,2); le(48000,4); le(192000,4); le(4,2); le(16,2); file.writeBytes("data"); le(size,4)
                }
                val dest=File(dir,"$kind.wav"); if(!path.renameTo(dest))error("could not finish preview")
                sound.release()
            }
        } catch(e:Exception) { File(dir,"error.txt").writeText(e.message ?: "preview failed"); CrashLog.caught("instrument preview",e) }
        finally { sound.stop(); File(dir,"busy").delete() }
    }
}
