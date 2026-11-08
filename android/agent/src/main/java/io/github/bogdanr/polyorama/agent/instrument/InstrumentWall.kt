package io.github.bogdanr.polyorama.agent.instrument

import android.app.Activity
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.instrument.*
import kotlin.math.*

/** Crisp musical geometry, driven by the same notes/parameters as the instrument. */
class InstrumentWall(ctx:Context):View(ctx) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth=Design.STROKE; typeface=Typeface.create("sans-serif-light",Typeface.NORMAL) }
    private val path=Path()
    private val hits=ArrayList<Pair<RectF,Map<String,String>>>()
    private var running=false
    private var errors=0
    private var thermalAt=0L
    private var hot=false
    private var shownView=""
    private var previousView=""
    private var viewChanged=0L
    private var shownVisual=""
    private var previousVisual=""
    private var visualChanged=0L
    private val parts=intArrayOf(R.string.instrument_drums,R.string.instrument_bass,R.string.instrument_chords,R.string.instrument_lead)
    fun resume() { running=true; invalidate() }
    fun pause() { running=false }
    private fun label(c:Canvas,text:String,x:Float,y:Float,size:Float=Design.BODY,color:Int=Design.TEXT) {
        paint.style=Paint.Style.FILL; paint.color=color; paint.textSize=size; c.drawText(text,x,y,paint)
    }
    private fun line(c:Canvas,x:Float,y:Float,x1:Float,y1:Float,color:Int=Design.DIM) {
        paint.style=Paint.Style.STROKE; paint.color=color; paint.strokeWidth=Design.STROKE; c.drawLine(x,y,x1,y1,paint)
    }
    private fun button(c:Canvas,text:String,x:Float,y:Float,w:Float,selected:Boolean=false,q:Map<String,String>) {
        val r=RectF(x,y,x+w,y+52)
        if(selected)line(c,x,y+50,x+w,y+50,Design.accent(0))
        label(c,text,x+4,y+35,color=if(selected)Design.TEXT else Design.DIM)
        hits+=r to q
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas); canvas.drawColor(Design.BLACK)
        val save=canvas.save(); canvas.scale(width/Design.W,height/Design.H)
        try {
            hits.clear()
            val svc=AgentService.instance ?: return
            val wallNow=android.os.SystemClock.elapsedRealtime()
            if(wallNow-thermalAt>2000) {
                thermalAt=wallNow
                val t=runCatching { java.io.File("/sys/class/thermal/thermal_zone0/temp").readText().trim().toDouble()/1000 }.getOrDefault(0.0)
                hot=if(hot)t>=75 else t>=80
            }
            val hub=svc.instrument
            if(!hub.active) { (context as? Activity)?.finish(); return }
            val snap=hub.wallSnapshot(); val s=hub.wallSession(); val now=svc.showMs()
            if(hub.isControlWall) {
                val nextView=hub.view+":"+hub.focusedModule+":"+hub.focusedEffect+":"+hub.focusedMix
                if(shownView!=nextView) { previousView=shownView; shownView=nextView; viewChanged=wallNow }
                val blend=((wallNow-viewChanged).toFloat()/Design.PAGE_MS).coerceIn(0f,1f)
                if(previousView.isNotEmpty() && blend<1) {
                    val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,((1-blend)*255).toInt())
                    controls(canvas,hub,s,snap,now,previousView); canvas.restoreToCount(layer); hits.clear()
                }
                if(blend<1) {
                    val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,(blend*255).toInt())
                    controls(canvas,hub,s,snap,now,shownView);canvas.restoreToCount(layer)
                } else controls(canvas,hub,s,snap,now,shownView)
            } else {
                if(shownVisual!=s.visual) { previousVisual=shownVisual; shownVisual=s.visual; visualChanged=wallNow }
                val blend=((wallNow-visualChanged).toFloat()/Design.PAGE_MS).coerceIn(0f,1f)
                if(previousVisual.isNotEmpty() && blend<1) {
                    val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,((1-blend)*255).toInt())
                    world(canvas,hub,s.copy(visual=previousVisual),now); canvas.restoreToCount(layer)
                }
                if(blend<1) {
                    val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,(blend*255).toInt())
                    world(canvas,hub,s,now);canvas.restoreToCount(layer)
                } else world(canvas,hub,s,now)
            }
            errors=0
        } catch(e:Throwable) {
            CrashLog.caught("instrument wall",e); errors++
            if(errors>=3)(context as? Activity)?.finish()
        } finally { canvas.restoreToCount(save); if(running)postInvalidateDelayed(if(hot)66 else 33) }
    }
    private fun controls(c:Canvas,hub:InstrumentHub,s:Session,snap:Map<String,Any?>,now:Long,viewName:String) {
        val p=hub.selected;val accent=Design.accent(p);val editBar=hub.focusedBar.coerceAtMost(s.patterns[hub.timeline.pattern].bars-1)
        val page=viewName.substringBefore(':');val module=viewName.split(':').getOrNull(1) ?: hub.focusedModule;val effect=viewName.split(':').getOrNull(2) ?: hub.focusedEffect
        label(c,context.getString(parts[p]),48f,91f,Design.CLOCK,accent)
        label(c,context.getString(if(page=="jam" && hub.timeline.pending!=null)R.string.instrument_perf_next_bar else R.string.instrument_title),48f,127f,Design.BODY,Design.DIM)
        button(c,context.getString(R.string.instrument_sound),560f,48f,180f,page=="shape",mapOf("action" to "view","view" to "shape"))
        button(c,context.getString(R.string.instrument_perf_compose),760f,48f,180f,page=="compose",mapOf("action" to "loop_range","from" to "$editBar","to" to "${editBar+1}","bar" to "$editBar","view" to "compose"))
        button(c,context.getString(R.string.instrument_perf_jam),960f,48f,140f,page=="jam",mapOf("action" to "view","view" to "jam"))
        label(c,s.bpm.toString(),1130f,90f,Design.TITLE)
        for(i in 0..3) {
            val x=48f+i*304;val voice=s.parts[i]
            line(c,x,158f,x+270,158f,if(p==i)Design.accent(i) else Design.FAINT)
            partGlyph(c,i,x+18,192f,14f,if(p==i)Design.accent(i) else Design.DIM)
            label(c,context.getString(parts[i]),x+47,202f,Design.BODY,if(p==i)Design.TEXT else Design.DIM)
            if(voice.solo)label(c,context.getString(R.string.instrument_solo),x+180,202f,Design.BODY,Design.accent(i))
            else if(voice.muted)line(c,x+178,189f,x+220,189f,Design.DIM)
            hits+=RectF(x,150f,x+275,214f) to mapOf("action" to "select","part" to "$i")
        }
        if(page=="jam")performance(c,hub,s,now)
        else if(page=="compose") {
            val count=s.patterns[hub.timeline.pattern].bars;val width=1180f/count;val selected=hub.focusedBar.coerceAtMost(count-1)
            for(i in 0 until count){val x=48+i*width;button(c,"${i+1}",x,230f,width-10,i==selected,mapOf("action" to "loop_range","from" to "$i","to" to "${i+1}","bar" to "$i","view" to "compose"));if(hub.timeline.loopTo>0 && i in hub.timeline.loopFrom until hub.timeline.loopTo)line(c,x,287f,x+width-10,287f,accent)}
            sequence(c,hub,s,p,now)
            if(hub.timeline.loopState()["pending_from"]!=null)label(c,context.getString(R.string.instrument_perf_next_bar),48f,555f,Design.BODY,accent)
        }
        else {
            val modules=arrayOf("main","envelope","filter","voice","effects","mix")
            val names=intArrayOf(R.string.instrument_sound,R.string.instrument_wall_envelope,R.string.instrument_filter,R.string.instrument_preview_voice,R.string.instrument_effects,R.string.instrument_preview_mix)
            for(i in modules.indices)button(c,context.getString(names[i]),48f+i*199,225f,180f,module==modules[i],mapOf("action" to "focus","module" to modules[i]))
            val save=c.save();c.translate(0f,30f);c.scale(1f,.94f)
            when(module) {
                "envelope" -> { envelope(c,s.parts[p],p);envelopeResponse(c,hub,s.parts[p],p,now) }
                "filter" -> filterPortrait(c,s.parts[p],p)
                "effects" -> playableEffects(c,s.parts[p],p,effect)
                "voice" -> voicePortrait(c,s.parts[p],p)
                "mix" -> playableMix(c,s.parts[p],p,viewName.split(':').getOrNull(3) ?: hub.focusedMix)
                else -> livingPortrait(c,hub,s,p,now)
            }
            c.restoreToCount(save)
        }
        line(c,48f,590f,1232f,590f,Design.FAINT)
        button(c,context.getString(if(hub.timeline.running)R.string.instrument_stop else R.string.instrument_play),48f,607f,160f,hub.timeline.running,mapOf("action" to "play"))
        button(c,context.getString(if(hub.recording && now<hub.timeline.startMs)R.string.instrument_perf_record_armed else if(hub.recording)R.string.instrument_preview_recording else R.string.instrument_record),238f,607f,220f,hub.recording,mapOf("action" to "record"))
        button(c,context.getString(R.string.instrument_undo),490f,607f,160f,false,mapOf("action" to "undo"))
        val tick=hub.timeline.position(s,now);val position=if(!hub.timeline.running)"1 : 1" else if(now<hub.timeline.startMs)"${kotlin.math.ceil((hub.timeline.startMs-now)*s.bpm/60000.0).toInt()}" else "${Math.floorMod(tick.toInt(),s.patterns[hub.timeline.pattern].ticks)/BAR+1} : ${Math.floorMod(tick.toInt(),BAR)/PPQ+1}"
        label(c,position,1080f,650f,Design.TITLE,accent)
        val devices=(snap["controllers"] as? List<*>)?.mapNotNull { it as? Map<*,*> }.orEmpty()
        val command=devices.any { it["command"]==true }
        val hint=if(command)context.getString(R.string.instrument_command) else devices.filter { it["connected"]==true }.joinToString(" · ") { it["label"].toString() }
        if(hint.isNotEmpty())label(c,hint.take(68),48f,699f,Design.BODY,Design.DIM)
        if(command) {
            paint.style=Paint.Style.FILL;paint.color=Design.BLACK;c.drawRect(0f,215f,1280f,720f,paint)
            val notes=arrayOf("C","C♯","D","D♯","E","F","F♯","G","G♯","A","A♯")
            val ids=intArrayOf(R.string.instrument_next_part,R.string.instrument_prev_part,R.string.instrument_play,R.string.instrument_record,R.string.instrument_undo,R.string.instrument_redo,R.string.instrument_next_part,R.string.instrument_prev_part,R.string.instrument_mute,R.string.instrument_solo,R.string.instrument_next_pattern)
            for(i in ids.indices) { val x=48f+i%4*304;val y=180f+i/4*160;label(c,notes[i],x,y,Design.TITLE,accent);label(c,context.getString(ids[i]),x,y+52,Design.BODY) }
            label(c,context.getString(R.string.instrument_command),48f,690f,Design.BODY,Design.DIM)
        }
        val k=snap["kinect"] as? Map<*,*>;if(k?.get("enabled")==true)kinect(c,k)
    }
    private fun performance(c:Canvas,hub:InstrumentHub,s:Session,now:Long) {
        for(i in 0..7){val x=48f+i%4*300;val y=240f+i/4*83;val name=('A'.code+i).toChar().toString();val empty=s.patterns[i].clips.all { it.notes.isEmpty() }
            val suffix=if(hub.timeline.pending==i)"…" else if(empty)context.getString(R.string.instrument_perf_empty_variant) else ""
            button(c,if(suffix.isEmpty())name else "$name · $suffix",x,y,275f,i==hub.timeline.pattern,mapOf("action" to "pattern","pattern" to "$i"))
            for(part in 0..3)line(c,x+part*65,y+62,x+part*65+48,y+62,if(s.patterns[i].clips[part].notes.isEmpty())Design.FAINT else Design.accent(part))
        }
        for(i in 0..3){val x=48f+i%2*600;val y=430f+i/2*70;val p=s.parts[i]
            button(c,context.getString(parts[i]),x,y,240f,hub.selected==i,mapOf("action" to "select","part" to "$i"))
            button(c,context.getString(R.string.instrument_mute),x+250,y,145f,p.muted,mapOf("action" to "mute","part" to "$i"))
            button(c,context.getString(R.string.instrument_solo),x+420,y,140f,p.solo,mapOf("action" to "solo","part" to "$i"))
        }
    }
    private fun loopMatrix(c:Canvas,hub:InstrumentHub,s:Session,snap:Map<String,Any?>,now:Long) {
        val pat=s.patterns[hub.timeline.pattern];val cell=870f/pat.bars
        val states=snap["bar_states"] as? List<*>
        val patternStates=states?.getOrNull(hub.timeline.pattern) as? List<*>
        for(p in 0..3) {
            val y=260f+p*76;label(c,context.getString(parts[p]),48f,y+35,Design.BODY,Design.accent(p))
            for(b in 0 until pat.bars) {
                val status=((patternStates?.getOrNull(p) as? List<*>)?.getOrNull(b) as? Map<*,*>)
                val off=status?.get("muted")==true;val x=310f+b*cell
                line(c,x,y+57,x+cell-14,y+57,if(off)Design.FAINT else Design.accent(p))
                label(c,"${b+1}",x,y+29,Design.BODY,if(off)Design.DIM else Design.TEXT)
                if(status?.get("queued")==true)label(c,"·",x+cell-35,y+29,Design.BODY,Design.accent(p))
                for(n in pat.clips[p].notes.filter { it.tick/BAR==b })line(c,x+(n.tick%BAR)/BAR.toFloat()*(cell-20),y+44,x+minOf(cell-20,(n.tick%BAR+n.length)/BAR.toFloat()*(cell-20)),y+44,if(off)Design.FAINT else Design.accent(p))
                hits+=RectF(x,y,x+cell-10,y+64) to mapOf("action" to "bar_mute","part" to "$p","bar" to "$b")
            }
        }
    }
    private fun livingPortrait(c:Canvas,hub:InstrumentHub,s:Session,p:Int,now:Long) {
        val held=hub.wallNotes().filter { (it["part"] as? Number)?.toInt()==p }
        val amount=if(held.isEmpty()).18 else 1.0
        paint.style=Paint.Style.STROKE;paint.strokeWidth=Design.STROKE
        paint.color=Design.FAINT;c.drawCircle(640f,385f,104f,paint)
        for(i in 0..11) { val a=i*PI/6;line(c,640+cos(a).toFloat()*114,385+sin(a).toFloat()*114,640+cos(a).toFloat()*122,385+sin(a).toFloat()*122,Design.DIM) }
        for(layer in 0..2) {
            path.reset()
            for(i in 0..180) { val x=120+i/180f*1040;val wave=sin(i*.13*(1+layer*.12)+if(held.isEmpty())0.0 else now*.002);val y=385-(wave*sin(i/180.0*PI)*(40+s.parts[p].value(Parameter.CUTOFF)*35)*amount).toFloat();if(i==0)path.moveTo(x,y) else path.lineTo(x,y) }
            paint.color=if(layer==1)Design.accent(p) else Design.DIM;paint.style=Paint.Style.STROKE;c.drawPath(path,paint)
        }
        val names=arrayOf("C","C♯","D","D♯","E","F","F♯","G","G♯","A","A♯","B")
        val note=held.mapNotNull { (it["pitch"] as? Number)?.toInt() }.distinct().take(3).joinToString(" · ") { names[it%12]+(it/12-1) }
        label(c,note,500f,550f,Design.TITLE,Design.accent(p))
    }
    private fun filterPortrait(c:Canvas,p:Part,index:Int) {
        if(p.patch==258){hitPortrait(c,p,index,true);return}
        val cutoff=p.value(Parameter.CUTOFF);val resonance=p.value(Parameter.RESONANCE)
        line(c,80f,450f,1200f,450f,Design.FAINT)
        path.reset()
        for(i in 0..200) { val x=i/200.0;val roll=1/(1+exp((x-cutoff)*18));val peak=resonance*exp(-((x-cutoff)*(x-cutoff))/.0018);val y=450-(roll*115+peak*90).toFloat();if(i==0)path.moveTo(80f,y) else path.lineTo(80+i/200f*1120,y) }
        paint.style=Paint.Style.STROKE;paint.color=Design.accent(index);c.drawPath(path,paint)
        label(c,context.getString(R.string.instrument_cutoff),80f,520f,Design.BODY,Design.DIM)
        label(c,"${(40*Math.pow(450.0,cutoff)).toInt()} Hz",80f,560f,Design.TITLE,Design.accent(index))
        label(c,context.getString(R.string.instrument_resonance),820f,520f,Design.BODY,Design.DIM)
        label(c,"${(resonance*100).toInt()}%",820f,560f,Design.TITLE,Design.accent(index))
    }
    private fun voicePortrait(c:Canvas,p:Part,index:Int) {
        if(index==0){hitPortrait(c,p,index,false);return}
        val v=p.voice;val color=Design.accent(index);val poly=v.mode==VoiceMode.POLY;val glide=if(p.patch<128)v.glideMs/2000f*185 else 0f
        val names=intArrayOf(R.string.instrument_preview_poly,R.string.instrument_preview_mono,R.string.instrument_preview_legato)
        for(i in 0..2)button(c,context.getString(names[i]),80f+i*380,275f,350f,v.mode==VoiceMode.values()[i],mapOf("action" to "voice","part" to "$index","mode" to VoiceMode.values()[i].name.lowercase()))
        for(i in 0..2){val x=80f+i*370;val y=440f-i*50;line(c,x,475f,x,y,Design.FAINT);if(poly)line(c,x,y,minOf(1200f,x+530),y,color)}
        if(!poly){path.reset();path.moveTo(80f,440f);path.lineTo(450f,440f);path.cubicTo(450+glide*.5f,440f,450+glide*.5f,390f,450+glide,390f);path.lineTo(820f,390f);path.cubicTo(820+glide*.5f,390f,820+glide*.5f,340f,820+glide,340f);path.lineTo(1200f,340f);paint.style=Paint.Style.STROKE;paint.color=color;c.drawPath(path,paint)
            if(v.mode==VoiceMode.LEGATO)line(c,80f,480f,1200f,480f,Design.DIM)else for(i in 0..2){val x=80f+i*370;line(c,x,480f,x+345,480f,Design.DIM);line(c,x,480f,x,490f,Design.DIM)}
            if(p.patch<128){label(c,context.getString(R.string.instrument_preview_glide_ms)+" →  ${v.glideMs} ms",80f,550f,Design.BODY,color)
                hits+=RectF(80f,335f,1200f,495f) to mapOf("action" to "voice","part" to "$index","parameter" to "glide_ms","value" to "gesture","axis" to "horizontal","width" to "1120","height" to "160")
                button(c,context.getString(R.string.instrument_perf_glide_held),620f,510f,260f,v.overlapOnly,mapOf("action" to "voice","part" to "$index","overlap_only" to "1"))
                button(c,context.getString(R.string.instrument_perf_glide_every),910f,510f,290f,!v.overlapOnly,mapOf("action" to "voice","part" to "$index","overlap_only" to "0"))
            }
        } else label(c,context.getString(R.string.instrument_perf_poly_help),80f,550f,Design.BODY,Design.DIM)
    }
    private fun hitPortrait(c:Canvas,p:Part,index:Int,filter:Boolean) {
        val color=Design.accent(index);val active=if(filter)p.voice.hitFilter else p.voice.hitShape
        label(c,context.getString(if(filter)R.string.instrument_perf_kit_filter else R.string.instrument_perf_hit_envelope),80f,307f,Design.BODY,Design.DIM)
        button(c,context.getString(if(active)R.string.instrument_perf_shaped_hit else R.string.instrument_perf_original_hit),940f,272f,260f,active,mapOf("action" to "hit","part" to "$index",(if(filter)"filter" else "shape") to if(active)"0" else "1"))
        line(c,80f,480f,1200f,480f,Design.FAINT)
        path.reset()
        if(filter){val x=100+(p.value(Parameter.CUTOFF)*780).toFloat();val peak=(p.value(Parameter.RESONANCE)*70).toFloat();path.moveTo(80f,370f)
            if(active){path.lineTo(x-40,370f);path.quadTo(x,370-peak,x+40,390f);path.quadTo(x+120,480f,minOf(1200f,x+240),480f)}else path.lineTo(1200f,370f)
        }else{val a=if(active)120+(p.value(Parameter.ATTACK)*350).toFloat() else 120f;val end=if(active)a+90+(p.value(Parameter.DECAY)*(1080-a)).toFloat() else 1150f
            path.moveTo(80f,480f);path.lineTo(a,350f);path.cubicTo(a+40,440f,a+(end-a)*.35f,475f,end,480f)
        }
        paint.style=Paint.Style.STROKE;paint.color=color;c.drawPath(path,paint)
        val keys=if(filter)arrayOf(Parameter.CUTOFF,Parameter.RESONANCE)else arrayOf(Parameter.ATTACK,Parameter.DECAY)
        val names=if(filter)intArrayOf(R.string.instrument_cutoff,R.string.instrument_resonance)else intArrayOf(R.string.instrument_attack,R.string.instrument_decay)
        for(i in 0..1){val value=p.value(keys[i]);val text=if(filter)if(i==0)"${(40*Math.pow(450.0,value)).toInt()} Hz" else "${(value*100).toInt()}%" else String.format(java.util.Locale.ROOT,"%.2f s",keys[i].seconds(value));label(c,context.getString(names[i])+(if(i==0)" →  " else " ↑  ")+text,80f+i*700,550f,Design.BODY,color)}
        graphicHit(RectF(80f,335f,1200f,495f),index,keys[0],keys[1])
    }
    private fun partGlyph(c:Canvas,index:Int,x:Float,y:Float,r:Float,color:Int) {
        paint.style=Paint.Style.STROKE;paint.strokeWidth=Design.STROKE;paint.color=color
        when(index) {
            0 -> { c.drawCircle(x,y,r,paint);c.drawCircle(x,y,r*.32f,paint) }
            1 -> { path.reset();path.moveTo(x-r,y);path.cubicTo(x-r*.3f,y-r*1.6f,x+r*.3f,y+r*1.6f,x+r,y);c.drawPath(path,paint) }
            2 -> for(i in 0..3)c.drawLine(x-r+i*r*.66f,y+r,x-r+i*r*.66f,y-r*(if(i%2==0).5f else 1f),paint)
            else -> { path.reset();path.moveTo(x-r,y+r*.6f);path.lineTo(x-r*.3f,y-r*.7f);path.lineTo(x+r*.3f,y+r*.6f);path.lineTo(x+r,y-r*.7f);c.drawPath(path,paint) }
        }
    }
    private fun transport(c:Canvas,hub:InstrumentHub,now:Long,s:Session) {
        val play=RectF(48f,590f,108f,650f)
        paint.style=Paint.Style.STROKE;paint.color=if(hub.timeline.running)Design.accent(hub.selected) else Design.DIM
        c.drawCircle(78f,620f,28f,paint)
        paint.style=Paint.Style.FILL
        if(hub.timeline.running)c.drawRect(70f,612f,86f,628f,paint) else {
            path.reset();path.moveTo(72f,608f);path.lineTo(90f,620f);path.lineTo(72f,632f);path.close();c.drawPath(path,paint)
        }
        hits+=play to mapOf("action" to "play")
        label(c,context.getString(if(hub.timeline.running)R.string.instrument_stop else R.string.instrument_play),126f,630f,Design.BODY)
        paint.color=Design.accent(2);paint.style=if(hub.recording)Paint.Style.FILL else Paint.Style.STROKE
        c.drawCircle(282f,620f,12f,paint)
        hits+=RectF(245f,590f,320f,650f) to mapOf("action" to "record")
        val tick=if(hub.timeline.running)maxOf(0.0,hub.timeline.position(s,now)) else 0.0
        label(c,"${(tick/384).toInt()%s.patterns[hub.timeline.pattern].bars+1}:${(tick/96).toInt()%4+1}",338f,630f,Design.BODY,Design.DIM)
    }
    private fun jam(c:Canvas,hub:InstrumentHub,s:Session,now:Long) {
        val pat=s.patterns[hub.timeline.pattern]
        val tick=if(hub.timeline.running)hub.timeline.position(s,now) else 0.0
        val held=hub.wallNotes()
        if(pat.clips.all { it.notes.isEmpty() }) {
            // A resting instrument still has a voice: portraits encode each part's tone and level.
            for(i in 0..3) {
                val voice=s.parts[i];val cx=190f+i*300
                val live=held.any { (it["part"] as? Number)?.toInt()==i }
                paint.style=Paint.Style.STROKE;paint.color=Design.accent(i);paint.strokeWidth=Design.STROKE
                val amplitude=48f+voice.value(Parameter.LEVEL).toFloat()*28+(if(live)16 else 0)
                for(layer in 0..4) {
                    path.reset()
                    for(step in 0..100) {
                        val theta=step/100.0*2*PI
                        val ratio=if(i==0)1 else if(i==1)2 else 3
                        val x=cx+cos(theta).toFloat()*(amplitude+layer*8)
                        val y=365+sin(theta*ratio+layer*.14).toFloat()*(amplitude*.7f+layer*5)
                        if(step==0)path.moveTo(x,y) else path.lineTo(x,y)
                    }
                    c.drawPath(path,paint)
                }
                label(c,"0${i+1}",cx-15,505f,color=Design.DIM)
            }
            label(c,context.getString(R.string.instrument_touch_hint),48f,558f,color=Design.DIM)
            return
        }
        for(i in 0..3) {
            val y=282f+i*72
            paint.style=Paint.Style.STROKE;paint.color=Design.accent(i);paint.strokeWidth=Design.STROKE
            c.drawCircle(70f,y,if(i==hub.selected)10f else 5f,paint)
            if(held.any { (it["part"] as? Number)?.toInt()==i })c.drawCircle(70f,y,22f,paint)
            val x=120f; val w=1100f
            line(c,x,y,x+w,y,Design.FAINT)
            for(beat in 0 until pat.bars*4)line(c,x+beat*w/(pat.bars*4),y+15,x+beat*w/(pat.bars*4),y+19,Design.FAINT)
            for(n in pat.clips[i].notes) {
                val a=x+s.noteTick(n,hub.timeline.pattern).toFloat()/pat.ticks*w
                val length=maxOf(12f,n.length.toFloat()/pat.ticks*w).coerceAtMost(x+w-a)
                val h=12f+n.velocity.toFloat()*20
                path.reset();path.moveTo(a,y)
                path.cubicTo(a+length*.08f,y-h,a+length*.2f,y-h,a+length*.3f,y-h*.6f)
                path.lineTo(a+length*.7f,y-h*.6f);path.quadTo(a+length,y-h*.6f,a+length,y)
                paint.style=Paint.Style.STROKE;paint.color=Design.accent(i);c.drawPath(path,paint)
            }
        }
        if(hub.timeline.running && tick>=0) {
            val x=120f+(tick%pat.ticks).toFloat()/pat.ticks*1100
            line(c,x,248f,x,525f,Design.DIM)
        }
        label(c,context.getString(R.string.instrument_capture_hint),48f,558f,color=Design.DIM)
    }
    private fun sequence(c:Canvas,hub:InstrumentHub,s:Session,p:Int,now:Long) {
        val pat=s.patterns[hub.timeline.pattern]
        val rowPitches=if(p==0)intArrayOf(42,39,38,36) else intArrayOf(60,55,52,48)
        val bar=hub.focusedBar.coerceAtMost(pat.bars-1)
        for(row in 0..3)for(step in 0..15) {
            val tick=bar*BAR+step*24; val x=190f+step*62; val y=305f+row*48
            val lit=pat.clips[p].notes.any { it.pitch==rowPitches[row] && s.noteTick(it,hub.timeline.pattern)/24==tick/24 }
            paint.color=if(lit)Design.accent(p) else Design.FAINT; paint.style=if(lit)Paint.Style.FILL else Paint.Style.STROKE
            val rect=RectF(x,y,x+42,y+35); c.drawRoundRect(rect,4f,4f,paint)
            hits+=rect to mapOf("action" to "step","part" to "$p","pitch" to "${rowPitches[row]}","tick" to "$tick")
        }
        for(row in 0..3)label(c,"${rowPitches[row]}",75f,333f+row*48)

    }
    private fun graphicHit(rect:RectF,index:Int,primary:Parameter,secondary:Parameter?=null,vertical:Boolean=false) {
        hits+=rect to mapOf("action" to "parameter","part" to "$index","parameter" to primary.name.lowercase(),"value" to "gesture","secondary" to (secondary?.name?.lowercase() ?: ""),"axis" to if(vertical)"vertical" else "horizontal","width" to "${rect.width()}","height" to "${rect.height()}")
    }
    private fun playableEffects(c:Canvas,p:Part,index:Int,fx:String) {
        val keys=arrayOf("drive","chorus","delay","reverb");val params=arrayOf(Parameter.DRIVE,Parameter.CHORUS,Parameter.DELAY,Parameter.REVERB)
        val names=intArrayOf(R.string.instrument_drive,R.string.instrument_chorus,R.string.instrument_delay,R.string.instrument_reverb)
        for(i in keys.indices) {
            val x=80f+i*257;button(c,context.getString(names[i]),x,280f,225f,fx==keys[i],mapOf("action" to "focus","module" to "effects","effect" to keys[i],"view" to "shape"))
            paint.color=if(p.bypassedEffects.any { it.parameter==params[i] })Design.DIM else Design.accent(index);paint.style=Paint.Style.FILL;c.drawCircle(x+205,300f,4f,paint)
        }
        val parameter=params[keys.indexOf(fx).coerceAtLeast(0)];val bypassed=p.bypassedEffects.any { it.parameter==parameter };val color=if(bypassed)Design.DIM else Design.accent(index)
        paint.style=Paint.Style.STROKE;paint.strokeWidth=Design.STROKE;paint.color=color;c.drawArc(RectF(1140f,283f,1180f,323f),-50f,280f,false,paint);line(c,1160f,278f,1160f,302f,color)
        hits+=RectF(1125f,272f,1200f,332f) to mapOf("action" to "bypass","part" to "$index","effect" to fx)
        line(c,80f,475f,1200f,475f,Design.FAINT)
        fun curve(layer:Int,dry:Boolean=false) {
            path.reset()
            for(i in 0..160) { val x=i/160.0;val amount=p.value(parameter)
                val wave=if(fx=="drive") { val v=sin(x*PI*6);if(dry)v else (1-amount)*v+amount*tanh(v*(1+amount*12)) } else sin(x*PI*5+layer*amount*1.7)
                val y=405-(wave*53).toFloat();if(i==0)path.moveTo(80f,y) else path.lineTo(80+i/160f*1120,y)
            }
            paint.style=Paint.Style.STROKE;paint.color=if(dry)Design.DIM else color;c.drawPath(path,paint)
        }
        when(fx) {
            "drive" -> { curve(0,true);curve(0) }
            "chorus" -> { curve(-1);curve(0,true);curve(1) }
            "delay" -> for(i in 0..6) { val h=if(i==0)120.0 else 110*p.value(Parameter.DELAY)*Math.pow(p.value(Parameter.FEEDBACK)*.85,(i-1).toDouble());val x=90f+i*175;line(c,x,475f,x,475-h.toFloat(),if(i==0)Design.DIM else color) }
            else -> for(i in 0..45) { val h=(20+abs(sin(i*17.3))*90)*exp(-i/(6+p.value(Parameter.REVERB)*34))*(if(i==0)1.0 else p.value(Parameter.REVERB));val x=90f+i*24;line(c,x,405-h.toFloat()*.5f,x,405+h.toFloat()*.5f,if(i==0)Design.DIM else color) }
        }
        label(c,context.getString(R.string.instrument_perf_amount)+" →  ${(p.value(parameter)*100).toInt()}%",80f,550f,Design.BODY,color)
        if(fx=="delay")label(c,context.getString(R.string.instrument_feedback)+" ↑  ${(p.value(Parameter.FEEDBACK)*100).toInt()}%",760f,550f,Design.BODY,color)
        graphicHit(RectF(80f,340f,1200f,495f),index,parameter,if(fx=="delay")Parameter.FEEDBACK else null)
    }
    private fun playableMix(c:Canvas,p:Part,index:Int,kind:String) {
        button(c,context.getString(R.string.instrument_preview_stereo),80f,280f,220f,kind=="stereo",mapOf("action" to "focus","module" to "mix","mix" to "stereo","view" to "shape"))
        button(c,context.getString(R.string.instrument_preview_eq),335f,280f,260f,kind=="eq",mapOf("action" to "focus","module" to "mix","mix" to "eq","view" to "shape"))
        val color=Design.accent(index);line(c,80f,415f,1200f,415f,Design.FAINT)
        if(kind=="eq") {
            val keys=arrayOf(Parameter.EQ_LOW,Parameter.EQ_MID,Parameter.EQ_HIGH);val names=intArrayOf(R.string.instrument_eq_low,R.string.instrument_eq_mid,R.string.instrument_eq_high)
            val ys=keys.map { 415-((p.value(it)-.5)*130).toFloat() };val xs=floatArrayOf(220f,640f,1060f)
            path.reset();path.moveTo(80f,ys[0]);path.lineTo(xs[0],ys[0]);path.cubicTo(430f,ys[0],430f,ys[1],640f,ys[1]);path.cubicTo(850f,ys[1],850f,ys[2],1060f,ys[2]);path.lineTo(1200f,ys[2]);paint.style=Paint.Style.STROKE;paint.color=color;c.drawPath(path,paint)
            for(i in keys.indices) {
                paint.style=Paint.Style.FILL;paint.color=color;c.drawCircle(xs[i],ys[i],8f,paint)
                label(c,context.getString(names[i])+" ↑",80f+i*420,515f,Design.BODY,Design.DIM)
                label(c,String.format(java.util.Locale.ROOT,"%+.1f dB",(p.value(keys[i])-.5)*24),80f+i*420,555f,Design.BODY,color)
                graphicHit(RectF(80+i*1120f/3,340f,80+(i+1)*1120f/3,490f),index,keys[i],vertical=true)
            }
        } else {
            val x=80+(p.value(Parameter.PAN)*1120).toFloat();val y=480-(p.value(Parameter.LEVEL)*140).toFloat()
            path.reset();path.moveTo(80f,480f);path.lineTo(x,y);path.lineTo(1200f,480f);paint.style=Paint.Style.STROKE;paint.color=color;c.drawPath(path,paint);paint.style=Paint.Style.FILL;c.drawCircle(x,y,9f,paint)
            label(c,context.getString(R.string.instrument_pan)+" →  ${(p.value(Parameter.PAN)*100).toInt()}%",80f,550f,Design.BODY,color)
            label(c,context.getString(R.string.instrument_level)+" ↑  ${(p.value(Parameter.LEVEL)*100).toInt()}%",800f,550f,Design.BODY,color)
            graphicHit(RectF(80f,340f,1200f,495f),index,Parameter.PAN,Parameter.LEVEL)
        }
    }
    private fun effectDiagram(c:Canvas,p:Part,index:Int,parameter:Parameter,bpm:Int,now:Long):Boolean {
        val color=Design.accent(index)
        when(parameter) {
            Parameter.CUTOFF,Parameter.RESONANCE,Parameter.LFO_RATE,Parameter.LFO_DEPTH -> {
                if(p.patch>=128)return false
                val speed=.05*Math.pow(400.0,p.value(Parameter.LFO_RATE))
                val movement=sin(now/1000.0*speed*2*PI)*p.value(Parameter.LFO_DEPTH)*.15
                val x=100f+((p.value(Parameter.CUTOFF)+movement).coerceIn(0.0,1.0)*900).toFloat()
                line(c,80f,480f,1180f,480f,Design.FAINT)
                path.reset(); path.moveTo(80f,375f); path.lineTo(maxOf(80f,x-40),375f)
                path.quadTo(x,375f-p.value(Parameter.RESONANCE).toFloat()*95,x+40,390f)
                path.lineTo(minOf(1180f,x+190),480f)
                paint.style=Paint.Style.STROKE; paint.color=color; c.drawPath(path,paint)
                label(c,context.getString(R.string.instrument_cutoff)+" · "+(40*Math.pow(450.0,p.value(Parameter.CUTOFF))).toInt()+" Hz",80f,530f,color=color)
            }
            Parameter.DELAY,Parameter.FEEDBACK -> {
                for(i in 0..5) {
                    val amount=if(i==0)1.0 else p.value(Parameter.DELAY)*.6*Math.pow(p.value(Parameter.FEEDBACK)*.85,(i-1).toDouble())
                    val x=100f+i*195; line(c,x,480f,x,480f-(amount*180).toFloat(),color)
                    if(i<5)line(c,x,490f,x+180,490f,Design.FAINT)
                }
                label(c,context.getString(R.string.instrument_delay)+" · "+(30000.0/bpm).toInt()+" ms",80f,535f,color=color)
            }
            Parameter.REVERB -> {
                val amount=p.value(Parameter.REVERB).toFloat()
                for(i in 0..13) {
                    val x=120f+i*76;val h=175f*exp(-i/(1.0+amount*6)).toFloat()
                    path.reset();path.moveTo(x,475f);path.quadTo(x+18,475-h,x+36,475f)
                    paint.style=Paint.Style.STROKE;paint.color=color;c.drawPath(path,paint)
                }
                label(c,context.getString(R.string.instrument_reverb)+" · ${(amount*100).toInt()}%",80f,535f,color=color)
            }
            Parameter.DRIVE,Parameter.CHORUS -> {
                val drive=1+p.value(Parameter.DRIVE)*12
                for(layer in 0 until if(parameter==Parameter.CHORUS)3 else 1) {
                    path.reset()
                    for(step in 0..180) {
                        val phase=step/180.0*PI*6+layer*p.value(Parameter.CHORUS)*.8
                        val signal=if(parameter==Parameter.DRIVE)tanh(sin(phase)*drive) else sin(phase)
                        val x=80f+step/180f*1100;val y=390f-(signal*85).toFloat()
                        if(step==0)path.moveTo(x,y) else path.lineTo(x,y)
                    }
                    paint.style=Paint.Style.STROKE;paint.color=color;c.drawPath(path,paint)
                }
                label(c,context.getString(if(parameter==Parameter.DRIVE)R.string.instrument_drive else R.string.instrument_chorus),80f,535f,color=color)
            }
            Parameter.EQ_LOW,Parameter.EQ_MID,Parameter.EQ_HIGH -> {
                val keys=arrayOf(Parameter.EQ_LOW,Parameter.EQ_MID,Parameter.EQ_HIGH)
                val names=intArrayOf(R.string.instrument_eq_low,R.string.instrument_eq_mid,R.string.instrument_eq_high)
                line(c,100f,400f,1160f,400f,Design.FAINT)
                for(i in keys.indices) {
                    val x=240f+i*360; val db=(p.value(keys[i])-.5)*24
                    line(c,x,400f,x,400f-db.toFloat()*9,color)
                    label(c,context.getString(names[i]),x-90,510f,color=color)
                    label(c,String.format(java.util.Locale.ROOT,"%+.1f dB",db),x-60,545f)
                }
            }
            else -> return false
        }
        return true
    }
    private fun envelope(c:Canvas,p:Part,index:Int) {
        val accent=Design.accent(index)
        if(p.patch==258){hitPortrait(c,p,index,false);return}
        if(p.patch>=128) { enginePortrait(c,p,index); return }
        // Minimum stage widths keep short attacks legible; numeric times remain exact.
        val a=100+p.value(Parameter.ATTACK)*240;val d=100+p.value(Parameter.DECAY)*240;val r=100+p.value(Parameter.RELEASE)*240
        val sustain=p.value(Parameter.SUSTAIN).toFloat();val scale=1080/(a+d+r+240)
        val x0=75f;val x1=x0+(a*scale).toFloat();val x2=x1+(d*scale).toFloat();val x3=x2+(240*scale).toFloat();val x4=x3+(r*scale).toFloat()
        line(c,75f,435f,1205f,435f,Design.FAINT)
        path.reset();path.moveTo(x0,435f);path.lineTo(x1,275f);path.lineTo(x2,435-160*sustain);path.lineTo(x3,435-160*sustain);path.lineTo(x4,435f)
        paint.style=Paint.Style.STROKE;paint.color=accent;paint.strokeWidth=Design.STROKE;c.drawPath(path,paint)
        for((x,y) in listOf(x1 to 275f,x2 to (435-160*sustain),x3 to (435-160*sustain),x4 to 435f)) {
            paint.style=Paint.Style.FILL;paint.color=Design.BLACK;c.drawCircle(x,y,8f,paint)
            paint.style=Paint.Style.STROKE;paint.color=accent;c.drawCircle(x,y,8f,paint)
        }
        val ids=intArrayOf(R.string.instrument_attack,R.string.instrument_decay,R.string.instrument_sustain,R.string.instrument_release)
        val params=arrayOf(Parameter.ATTACK,Parameter.DECAY,Parameter.SUSTAIN,Parameter.RELEASE)
        for(i in 0..3) {
            val x=86f+i*296;val value=p.value(params[i]).toFloat()
            paint.style=Paint.Style.STROKE;paint.color=Design.FAINT
            c.drawArc(RectF(x-30,480f,x+30,540f),135f,270f,false,paint)
            paint.color=accent;c.drawArc(RectF(x-30,480f,x+30,540f),135f,maxOf(1f,value*270),false,paint)
            val angle=(-135+value*270)*PI/180
            line(c,x+sin(angle).toFloat()*14,510-cos(angle).toFloat()*14,x+sin(angle).toFloat()*23,510-cos(angle).toFloat()*23,Design.TEXT)
            label(c,context.getString(ids[i]),x+55,505f,color=Design.DIM)
            val number=if(i==2)"${(value*100).toInt()}%" else String.format(java.util.Locale.ROOT,"%.2f s",params[i].seconds(value.toDouble()))
            label(c,number,x+55,545f,color=accent)
            hits+=RectF(x-38,465f,x+235,565f) to mapOf("action" to "parameter","part" to "$index","parameter" to params[i].name.lowercase(),"value" to "drag")
        }
    }
    private val envelopeAt=LongArray(4)
    private val envelopeOff=LongArray(4)
    private val envelopeHeld=BooleanArray(4)
    private fun envelopeResponse(c:Canvas,hub:InstrumentHub,p:Part,index:Int,now:Long) {
        if(p.patch>=128)return
        val held=hub.wallNotes().firstOrNull { (it["part"] as? Number)?.toInt()==index }
        if(held!=null) { if(!envelopeHeld[index])envelopeAt[index]=(held["at"] as? Number)?.toLong() ?: now;envelopeOff[index]=0 }
        else if(envelopeHeld[index])envelopeOff[index]=now
        envelopeHeld[index]=held!=null
        if(envelopeAt[index]==0L)return
        val attack=Parameter.ATTACK.seconds(p.value(Parameter.ATTACK));val decay=Parameter.DECAY.seconds(p.value(Parameter.DECAY));val release=Parameter.RELEASE.seconds(p.value(Parameter.RELEASE))
        val elapsed=(now-envelopeAt[index])/1000.0;val off=envelopeOff[index]
        if(off>0 && now-off>release*1000)return
        val a=100+p.value(Parameter.ATTACK)*240;val d=100+p.value(Parameter.DECAY)*240;val r=100+p.value(Parameter.RELEASE)*240;val scale=1080/(a+d+r+240)
        val x1=75+a*scale;val x2=x1+d*scale;val x3=x2+240*scale
        fun level(t:Double)=if(t<attack)t/attack else if(t<attack+decay)1-(1-p.value(Parameter.SUSTAIN))*(t-attack)/decay else p.value(Parameter.SUSTAIN)
        var amplitude=level(elapsed)
        var x=if(elapsed<attack)75+(x1-75)*elapsed/attack else if(elapsed<attack+decay)x1+(x2-x1)*(elapsed-attack)/decay else (x2+x3)/2
        if(off>0) { val phase=((now-off)/1000.0/release).coerceIn(0.0,1.0);amplitude=level((off-envelopeAt[index])/1000.0)*(1-phase);x=x3+r*scale*phase }
        paint.style=Paint.Style.FILL;paint.color=Design.TEXT;c.drawCircle(x.toFloat(),435-(amplitude*160).toFloat(),7f,paint)
    }
    private fun enginePortrait(c:Canvas,p:Part,index:Int) {
        label(c,context.getString(R.string.instrument_engine_envelope),48f,267f,color=Design.DIM)
        paint.style=Paint.Style.STROKE;paint.color=Design.accent(index);paint.strokeWidth=Design.STROKE
        if(p.patch==258) {
            c.drawCircle(640f,365f,62f,paint);c.drawCircle(640f,365f,22f,paint)
            for(i in 0..7) {
                val theta=i*PI/4;val x=640+cos(theta).toFloat()*105;val y=365+sin(theta).toFloat()*70
                c.drawCircle(x,y,5f,paint)
            }
        } else for(i in 0..12) {
            val x=480f+i*26;val h=25f+abs(sin(i*.4))*55
            c.drawLine(x,365-h.toFloat(),x,365+h.toFloat(),paint)
        }
        val keys=arrayOf(Parameter.LEVEL,Parameter.PAN,Parameter.DELAY,Parameter.REVERB)
        val ids=intArrayOf(R.string.instrument_level,R.string.instrument_pan,R.string.instrument_delay,R.string.instrument_reverb)
        for(i in 0..3) {
            val x=86f+i*296;val v=p.value(keys[i]).toFloat()
            paint.style=Paint.Style.STROKE;paint.color=Design.FAINT
            c.drawArc(RectF(x-30,480f,x+30,540f),135f,270f,false,paint)
            paint.color=Design.accent(index);c.drawArc(RectF(x-30,480f,x+30,540f),135f,maxOf(1f,v*270),false,paint)
            label(c,context.getString(ids[i]),x+55,505f,color=Design.DIM)
            label(c,"${(v*100).toInt()}%",x+55,545f,color=Design.accent(index))
            hits+=RectF(x-38,465f,x+235,565f) to mapOf("action" to "parameter","part" to "$index","parameter" to keys[i].name.lowercase(),"value" to "drag")
        }
    }
    private data class LiveDot(val part:Int,val pitch:Int,val at:Long,var released:Long=0)
    private val live=HashMap<String,LiveDot>()
    private fun amplitude(p:Part,age:Double,gate:Double):Double {
        val a=Parameter.ATTACK.seconds(p.value(Parameter.ATTACK))
        val d=Parameter.DECAY.seconds(p.value(Parameter.DECAY))
        val sustain=p.value(Parameter.SUSTAIN)
        fun held(t:Double):Double=when { t<a -> t/a; t<a+d -> 1-(1-sustain)*(t-a)/d; else -> sustain }
        return if(age<=gate)held(age).coerceIn(0.0,1.0)
        else (held(gate)*(1-(age-gate)/Parameter.RELEASE.seconds(p.value(Parameter.RELEASE)))).coerceIn(0.0,1.0)
    }
    private fun world(c:Canvas,hub:InstrumentHub,s:Session,now:Long) {
        val slice=AgentService.instance?.room?.slice()
        val total=(slice?.total ?: 1.0).toFloat()
        val span=(slice?.span ?: 1.0).toFloat().coerceAtLeast(.01f)
        val offset=(slice?.x0 ?: 0.0).toFloat()
        fun wx(normalized:Float)=((normalized*total-offset)/span)*Design.W
        val energy=hub.wallNotes().size.coerceAtMost(8)/8f
        val phase=if(hub.timeline.running)hub.timeline.position(s,now)/BAR else 0.0
        for(i in 0..3) {
            val voice=s.parts[i]
            if(voice.muted)continue
            val radius=90f+i*43
            val angle=voice.value(Parameter.AZIMUTH)*2*PI
            paint.style=Paint.Style.STROKE;paint.strokeWidth=Design.STROKE
            paint.color=Design.accent(i)
            paint.alpha=if(hub.timeline.running || energy>0)220 else 130
            when(s.visual) {
                "strings" -> for(j in 0..5) {
                    val a=.12f+(i*6+j)/24f*.76f
                    val bend=(voice.value(Parameter.CUTOFF)-.5).toFloat()*90
                    path.reset();path.moveTo(wx(a),100f)
                    path.cubicTo(wx(a)+bend,250f,wx(a)-bend,470f,wx(a),620f)
                    c.drawPath(path,paint)
                }
                "constellation" -> {
                    val center=wx(.5f)
                    c.drawArc(RectF(center-radius,360-radius*.72f,center+radius,360+radius*.72f),i*45f+15f,265f,false,paint)
                    val theta=angle+phase*.08
                    val xx=center+cos(theta).toFloat()*radius;val yy=360+sin(theta).toFloat()*radius*.72f
                    c.drawCircle(xx,yy,8f+energy*12,paint)
                    line(c,xx,yy,center,360f,Design.FAINT)
                }
                else -> for(j in 0..3) {
                    val x=wx(.16f+i*.225f);val r=45f+j*12
                    val spread=(voice.value(Parameter.ATTACK)*.7+.3).toFloat()
                    path.reset()
                    path.moveTo(x-r,390f)
                    path.cubicTo(x-r*spread,175f,x+r*spread,175f,x+r,390f)
                    path.cubicTo(x+r*spread,515f,x-r*spread,515f,x-r,390f)
                    c.drawPath(path,paint)
                }
            }
            paint.alpha=255
        }
        val pat=s.patterns[hub.timeline.pattern]
        val pos=if(hub.timeline.running)hub.timeline.position(s,now) else 0.0
        if(pos<0)return
        var drawn=0
        for(part in 0..3) {
            val p=s.parts[part]; if(!s.audible(part))continue
            for(n in pat.clips[part].notes) {
                if(drawn>=(if(hot)24 else 64))break
                val onset=s.noteTick(n,hub.timeline.pattern)
                val age=((pos-onset)%pat.ticks+pat.ticks)%pat.ticks
                val seconds=age*60/(s.bpm*PPQ); val length=n.length*60.0/(s.bpm*PPQ)
                val release=Parameter.RELEASE.seconds(p.value(Parameter.RELEASE))
                if(seconds>length+release || !hub.timeline.running)continue
                val amount=amplitude(p,seconds,length)
                if(amount<=0)continue
                drawn++
                val x=wx(.08f+onset.toFloat()/pat.ticks*.84f)
                val y=570f-(n.pitch%48)/48f*420
                paint.color=Design.accent(part); paint.alpha=(amount*220).toInt(); paint.style=Paint.Style.STROKE
                when(s.visual) {
                    "strings" -> {
                        path.reset(); path.moveTo(x,580f)
                        path.cubicTo(x-100,y+120,x+100,y-120,x,y)
                        c.drawPath(path,paint); c.drawCircle(x,y,8f+(n.velocity*18).toFloat(),paint)
                    }
                    "constellation" -> {
                        val angle=onset.toFloat()/pat.ticks*(2*PI).toFloat()
                        val radius=100f+(n.pitch%24)*9
                        val xx=wx(.5f+cos(angle)*radius/1280); val yy=360+sin(angle)*radius*.7f
                        c.drawCircle(xx,yy,6f+(n.velocity*14).toFloat(),paint)
                        c.drawLine(wx(.5f),360f,xx,yy,paint)
                    }
                    else -> {
                        val w=maxOf(12f,n.length.toFloat()/pat.ticks*Design.W*total/span)
                        c.drawRoundRect(RectF(x,y,x+w,y+24),5f,5f,paint)
                        if(p.value(Parameter.DELAY)>0) {
                            paint.alpha=(amount*p.value(Parameter.DELAY)*140).toInt()
                            c.drawRoundRect(RectF(x+48,y+42,x+w+48,y+66),5f,5f,paint)
                        }
                    }
                }
                paint.alpha=255
            }
        }
        val present=HashSet<String>()
        for(note in hub.wallNotes()) {
            val p=(note["part"] as? Number)?.toInt() ?: continue
            val pitch=(note["pitch"] as? Number)?.toInt() ?: continue
            val at=(note["at"] as? Number)?.toLong() ?: continue
            val key="$p:$pitch:$at"; present+=key
            if(key !in live)live[key]=LiveDot(p,pitch,at)
        }
        val iterator=live.iterator()
        while(iterator.hasNext()) {
            val (key,n)=iterator.next()
            if(key !in present && n.released==0L)n.released=now
            val p=s.parts[n.part]
            val gate=if(n.released==0L)1e9 else (n.released-n.at)/1000.0
            val level=amplitude(p,(now-n.at)/1000.0,gate)
            if(n.released!=0L && level<=0) { iterator.remove(); continue }
            paint.style=Paint.Style.STROKE; paint.color=Design.accent(n.part); paint.alpha=(level*230).toInt()
            val x=wx(.08f+(n.pitch%24)/24f*.84f); val y=500f-n.part*95
            c.drawCircle(x,y,15f+level.toFloat()*30,paint)
            c.drawLine(x,y,x+40,y-level.toFloat()*100,paint); paint.alpha=255
        }
        val k=hub.wallSnapshot()["kinect"] as? Map<*,*>
        if(k?.get("enabled")==true)kinect(c,k)
        // Idle is quiet; only a small musical position marker remains lit.
        if(hub.timeline.running)line(c,48f,660f,48f+((pos%pat.ticks)/pat.ticks*1184).toFloat(),660f,Design.DIM)
    }
    private fun kinect(c:Canvas,k:Map<*,*>) {
        val x=(k["x"] as? Number)?.toFloat() ?: .5f; val y=(k["y"] as? Number)?.toFloat() ?: .5f
        val engaged=k["engaged"]==true; val mode=(k["mode"] as? Number)?.toInt() ?:0
        paint.style=Paint.Style.STROKE; paint.color=Design.accent(3)
        c.drawCircle(x*1280,y*720,14f,paint)
        val progress=(k["progress"] as? Number)?.toFloat() ?:0f
        c.drawArc(RectF(x*1280-25,y*720-25,x*1280+25,y*720+25),-90f,progress*360,false,paint)
        label(c,context.getString(if(engaged)R.string.instrument_engaged else R.string.instrument_engage),1080f,125f,color=Design.accent(3))
        if(engaged && mode==0) {
            paint.style=Paint.Style.FILL; paint.color=Design.BLACK; c.drawRect(0f,265f,1280f,535f,paint)
            for(i in 0..7) { line(c,i*160f+16,365f,i*160f+144,365f,Design.accent(3)); label(c,(i+1).toString(),i*160f+60,430f,color=Design.accent(3)) }
        }
        if(engaged && mode==2) {
            paint.style=Paint.Style.FILL; paint.color=Design.BLACK; c.drawRect(0f,265f,1280f,535f,paint)
            val ids=intArrayOf(R.string.instrument_next_part,R.string.instrument_prev_part,R.string.instrument_play,R.string.instrument_record,R.string.instrument_undo,R.string.instrument_redo,R.string.instrument_next_parameter,R.string.instrument_less,R.string.instrument_more,R.string.instrument_view,R.string.instrument_next_pattern,R.string.instrument_session)
            for(i in ids.indices)label(c,context.getString(ids[i]),20f+(i%4)*320,310f+(i/4)*84)
        }
        if(engaged && mode==2 && (k["page"] as? Number)?.toInt()==1) {
            paint.style=Paint.Style.FILL; paint.color=Design.BLACK; c.drawRect(0f,265f,1280f,535f,paint)
            label(c,context.getString(R.string.instrument_save),20f,310f)
            label(c,"‹",340f,310f); label(c,"›",660f,310f)
            label(c,context.getString(R.string.instrument_load),980f,310f)
            label(c,context.getString(R.string.instrument_leave),20f,394f)
        }
        if(engaged) {
            val names=intArrayOf(R.string.instrument_play,R.string.instrument_expression,R.string.instrument_command)
            for(i in 0..2)label(c,context.getString(names[i]),50f+i*426,220f,color=Design.accent(3))
        }
        paint.style=Paint.Style.STROKE; paint.color=Design.accent(3)
        c.drawCircle(x*1280,y*720,14f,paint)
        c.drawArc(RectF(x*1280-25,y*720-25,x*1280+25,y*720+25),-90f,progress*360,false,paint)
    }
    private var drag:Map<String,String>?=null
    private var dragLastX=0f
    private var dragLastY=0f
    private var dragX=0f
    private var dragSecond=0.0
    private var lastDragAt=0L
    private var dragY=0f
    private var dragValue=0.0
    private fun sendGraphicDrag(hub:InstrumentHub,x:Float,y:Float) {
        val q=drag ?: return
        val dx=(x-dragX)/(q["width"]?.toFloatOrNull() ?: 1120f)/.9
        val dy=(dragY-y)/(q["height"]?.toFloatOrNull() ?: 155f)/.8
        val value=(dragValue+if(q["axis"]=="vertical")dy else dx).coerceIn(0.0,1.0)
        if(q["action"]=="voice"){hub.control(mapOf("action" to "voice","part" to q.getValue("part"),"glide_ms" to "${(value*2000).toInt()}"));return}
        hub.control(q+("value" to value.toString()))
        q["secondary"]?.takeIf { it.isNotEmpty() }?.let { key ->hub.control(q+("parameter" to key)+("value" to (dragSecond+dy).coerceIn(0.0,1.0).toString())) }
    }
    override fun onTouchEvent(e:MotionEvent):Boolean {
        val hub=AgentService.instance?.instrument ?: return true
        val x=e.x/width*1280;val y=e.y/height*720
        if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) { if(drag?.get("value")=="gesture")sendGraphicDrag(hub,if(e.actionMasked==MotionEvent.ACTION_CANCEL)dragLastX else x,if(e.actionMasked==MotionEvent.ACTION_CANCEL)dragLastY else y);drag=null;return true }
        if(e.actionMasked==MotionEvent.ACTION_DOWN) {
            val q=hits.lastOrNull { it.first.contains(x,y) }?.second ?: return true
            if(q["value"]=="drag" || q["value"]=="gesture") {
                drag=q;dragX=x;dragY=y;dragLastX=x;dragLastY=y;lastDragAt=0
                dragSecond=q["secondary"]?.takeIf { it.isNotEmpty() }?.let { hub.wallSession().parts[q["part"]?.toInt() ?: hub.selected].value(Parameter.valueOf(it.uppercase())) } ?: 0.0
                val part=q["part"]?.toIntOrNull() ?: hub.selected
                dragValue=if(q["action"]=="voice")hub.wallSession().parts[part].voice.glideMs/2000.0 else hub.wallSession().parts[part].value(Parameter.valueOf(q["parameter"].orEmpty().uppercase()))
            } else hub.control(q+("source" to "wall"))
        } else if(e.actionMasked==MotionEvent.ACTION_MOVE) {
            val q=drag ?: return true
            if(q["value"]=="gesture") { dragLastX=x;dragLastY=y;val now=android.os.SystemClock.elapsedRealtime();if(now-lastDragAt>=40) { lastDragAt=now;sendGraphicDrag(hub,x,y) };return true }
            val value=(dragValue+(dragY-y)/240).coerceIn(0.0,1.0)
            hub.control(q+("value" to "$value")+("source" to "wall"))
        }
        return true
    }
}
