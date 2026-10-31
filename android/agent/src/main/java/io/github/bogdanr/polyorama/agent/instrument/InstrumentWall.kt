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
        val r=RectF(x,y,x+w,y+52); paint.style=Paint.Style.STROKE; paint.color=if(selected)Design.accent(0) else Design.FAINT
        c.drawRoundRect(r,8f,8f,paint); label(c,text,x+12,y+35,color=if(selected)Design.TEXT else Design.DIM)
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
            val snap=hub.snapshot(); val s=hub.session; val now=svc.showMs()
            if(hub.isControlWall) {
                if(shownView!=hub.view) { previousView=shownView; shownView=hub.view; viewChanged=wallNow }
                val blend=((wallNow-viewChanged).toFloat()/Design.PAGE_MS).coerceIn(0f,1f)
                if(previousView.isNotEmpty() && blend<1) {
                    val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,((1-blend)*255).toInt())
                    controls(canvas,hub,s,snap,now,previousView); canvas.restoreToCount(layer); hits.clear()
                }
                val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,(blend*255).toInt())
                controls(canvas,hub,s,snap,now,shownView); canvas.restoreToCount(layer)
            } else {
                if(shownVisual!=s.visual) { previousVisual=shownVisual; shownVisual=s.visual; visualChanged=wallNow }
                val blend=((wallNow-visualChanged).toFloat()/Design.PAGE_MS).coerceIn(0f,1f)
                if(previousVisual.isNotEmpty() && blend<1) {
                    val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,((1-blend)*255).toInt())
                    world(canvas,hub,s.copy(visual=previousVisual),now); canvas.restoreToCount(layer)
                }
                val layer=canvas.saveLayerAlpha(0f,0f,1280f,720f,(blend*255).toInt())
                world(canvas,hub,s,now); canvas.restoreToCount(layer)
            }
            errors=0
        } catch(e:Throwable) {
            CrashLog.caught("instrument wall",e); errors++
            if(errors>=3)(context as? Activity)?.finish()
        } finally { canvas.restoreToCount(save); if(running)postInvalidateDelayed(if(hot)66 else 33) }
    }
    private fun controls(c:Canvas,hub:InstrumentHub,s:Session,snap:Map<String,Any?>,now:Long,viewName:String) {
        val pat=hub.timeline.pattern; val p=hub.selected
        label(c,context.getString(R.string.instrument_title),48f,88f,Design.TITLE)
        button(c,context.getString(if(hub.timeline.running)R.string.instrument_stop else R.string.instrument_play),535f,48f,140f,hub.timeline.running,mapOf("action" to "play"))
        button(c,context.getString(R.string.instrument_record),695f,48f,145f,hub.recording,mapOf("action" to "record"))
        label(c,"${s.bpm}  ·  ${pat+1}",890f,88f,Design.LABEL)
        val views=listOf("jam","compose","shape")
        val names=intArrayOf(R.string.instrument_jam,R.string.instrument_compose,R.string.instrument_shape)
        for(i in 0..2)button(c,context.getString(names[i]),48f+i*200,122f,180f,viewName==views[i],mapOf("action" to "view","view" to views[i]))
        for(i in 0..3)button(c,context.getString(parts[i]),48f+i*296,198f,274f,p==i,mapOf("action" to "select","part" to "$i","source" to "wall"))
        when(viewName) {
            "shape" -> if(!effectDiagram(c,s.parts[p],p,hub.focusedParameter,s.bpm,now))envelope(c,s.parts[p],p)
            "compose" -> sequence(c,hub,s,p,now)
            else -> jam(c,hub,s,now)
        }
        val visual=listOf("structure","strings","constellation")
        val vnames=intArrayOf(R.string.instrument_structure,R.string.instrument_strings,R.string.instrument_constellation)
        for(i in 0..2)button(c,context.getString(vnames[i]),48f+i*250,559f,230f,s.visual==visual[i],mapOf("action" to "visual","visual" to visual[i]))
        button(c,context.getString(R.string.instrument_undo),830f,559f,160f,false,mapOf("action" to "undo"))
        button(c,context.getString(R.string.instrument_save),1010f,559f,180f,false,mapOf("action" to "save"))
        val count=if(hub.recording && now<hub.timeline.startMs)ceil((hub.timeline.startMs-now)*s.bpm/60000.0).toInt() else 0
        if(count>0)label(c,"$count",1130f,165f,Design.TITLE,Design.accent(1))
        val ss=snap["surfaces"] as? List<*> ?: emptyList<Any>()
        val cmd=ss.mapNotNull { it as? Map<*,*> }.firstOrNull { it["command"]==true }
        if(cmd!=null) {
            val res=intArrayOf(R.string.instrument_next_part,R.string.instrument_prev_part,R.string.instrument_play,R.string.instrument_record,R.string.instrument_undo,R.string.instrument_redo,R.string.instrument_next_parameter,R.string.instrument_less,R.string.instrument_more,R.string.instrument_view,R.string.instrument_next_pattern,R.string.instrument_session)
            // Commands use large labelled keys while the music continues.
            if((cmd["page"] as? Number)?.toInt()==1) {
                label(c,context.getString(R.string.instrument_session_keys),48f,650f,color=Design.accent(1))
                val take=cmd["take"] as? Map<*,*>
                label(c,(take?.get("name") as? String)?.takeIf { it.isNotBlank() } ?: take?.get("id")?.toString().orEmpty(),48f,690f)
                return
            }
            paint.style=Paint.Style.FILL; paint.color=Design.BLACK; c.drawRect(0f,265f,1280f,550f,paint)
            val noteNames=arrayOf("C","C♯","D","D♯","E","F","F♯","G","G♯","A","A♯","B")
            for(i in res.indices) {
                val x=48f+(i%4)*296; val y=292f+(i/4)*83
                label(c,noteNames[i],x,y,color=Design.DIM)
                label(c,context.getString(res[i]),x,y+36,color=Design.accent(p))
            }
            val titles=cmd["parameter"].toString()
            label(c,context.getString(R.string.instrument_command)+" · "+titles,48f,650f,color=Design.accent(1))
            label(c,"C / C♯  ${context.getString(res[0])}   D  ${context.getString(res[2])}   D♯  ${context.getString(res[3])}",48f,690f)
        } else if(ss.mapNotNull { it as? Map<*,*> }.any { it["learning"]==true })
            label(c,context.getString(R.string.instrument_play_two_keys),48f,665f,color=Design.accent(1))
        else label(c,context.getString(R.string.instrument_wall_hint),48f,665f,color=Design.DIM)
        if(hub.error.isNotEmpty())label(c,hub.error.take(75),48f,705f,color=Design.ALERT)
        val k=snap["kinect"] as? Map<*,*>
        if(k?.get("enabled")==true) kinect(c,k)
    }
    private fun jam(c:Canvas,hub:InstrumentHub,s:Session,now:Long) {
        val pat=s.patterns[hub.timeline.pattern]
        val tick=if(hub.timeline.running)hub.timeline.tick(now,s.bpm) else 0.0
        for(i in 0..3) {
            val y=300f+i*57
            label(c,context.getString(parts[i]),48f,y+20,color=Design.accent(i))
            val x=260f; val w=920f
            line(c,x,y,x+w,y,Design.FAINT)
            for(n in pat.clips[i].notes) {
                val a=x+s.noteTick(n,hub.timeline.pattern).toFloat()/pat.ticks*w
                line(c,a,y,a+maxOf(5f,n.length.toFloat()/pat.ticks*w),y,Design.accent(i))
            }
            if(hub.timeline.running && tick>=0) {
                val a=x+(tick%pat.ticks).toFloat()/pat.ticks*w
                paint.style=Paint.Style.FILL; paint.color=Design.TEXT; c.drawCircle(a,y,6f,paint)
            }
        }
        label(c,context.getString(R.string.instrument_capture_hint),48f,535f,color=Design.DIM)
    }
    private fun sequence(c:Canvas,hub:InstrumentHub,s:Session,p:Int,now:Long) {
        val pat=s.patterns[hub.timeline.pattern]
        val rowPitches=if(p==0)intArrayOf(42,39,38,36) else intArrayOf(60,55,52,48)
        val bar=if(hub.timeline.running)floor(maxOf(0.0,hub.timeline.tick(now,s.bpm))/BAR).toInt()%pat.bars else 0
        for(row in 0..3)for(step in 0..15) {
            val tick=bar*BAR+step*24; val x=190f+step*62; val y=285f+row*58
            val lit=pat.clips[p].notes.any { it.pitch==rowPitches[row] && s.noteTick(it,hub.timeline.pattern)/24==tick/24 }
            paint.color=if(lit)Design.accent(p) else Design.FAINT; paint.style=if(lit)Paint.Style.FILL else Paint.Style.STROKE
            val rect=RectF(x,y,x+42,y+35); c.drawRoundRect(rect,4f,4f,paint)
            hits+=rect to mapOf("action" to "step","part" to "$p","pitch" to "${rowPitches[row]}","tick" to "$tick")
        }
        for(row in 0..3)label(c,"${rowPitches[row]}",75f,313f+row*58)
        label(c,context.getString(R.string.instrument_bar,bar+1,pat.bars),48f,535f,color=Design.DIM)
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
        if(p.patch>=128) { label(c,context.getString(R.string.instrument_engine_envelope),48f,350f,color=Design.DIM); return }
        val a=Parameter.ATTACK.seconds(p.value(Parameter.ATTACK)); val d=Parameter.DECAY.seconds(p.value(Parameter.DECAY)); val r=Parameter.RELEASE.seconds(p.value(Parameter.RELEASE)); val sustain=p.value(Parameter.SUSTAIN).toFloat()
        val total=a+d+r+1; val scale=1050/total
        val x0=75f; val x1=x0+(a*scale).toFloat(); val x2=x1+(d*scale).toFloat(); val x3=x2+scale.toFloat(); val x4=x3+(r*scale).toFloat()
        path.reset(); path.moveTo(x0,485f); path.lineTo(x1,300f); path.lineTo(x2,485-185*sustain); path.lineTo(x3,485-185*sustain); path.lineTo(x4,485f)
        paint.style=Paint.Style.STROKE; paint.color=accent; c.drawPath(path,paint)
        val ids=intArrayOf(R.string.instrument_attack,R.string.instrument_decay,R.string.instrument_sustain,R.string.instrument_release)
        val params=arrayOf(Parameter.ATTACK,Parameter.DECAY,Parameter.SUSTAIN,Parameter.RELEASE)
        for(i in 0..3) {
            label(c,context.getString(ids[i]),48f+i*296,535f,color=accent)
            hits+=RectF(48f+i*296,280f,320f+i*296,540f) to mapOf("action" to "parameter","part" to "$index","parameter" to params[i].name.lowercase(),"value" to "drag")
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
        val pat=s.patterns[hub.timeline.pattern]
        val pos=if(hub.timeline.running)hub.timeline.tick(now,s.bpm) else 0.0
        if(pos<0)return
        var drawn=0
        for(part in 0..3) {
            val p=s.parts[part]; if(p.muted || (s.parts.any { it.solo } && !p.solo))continue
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
        for(note in hub.liveNotes()) {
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
        val k=hub.snapshot()["kinect"] as? Map<*,*>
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
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if(e.actionMasked!=MotionEvent.ACTION_DOWN && e.actionMasked!=MotionEvent.ACTION_MOVE)return true
        val x=e.x/width*1280; val y=e.y/height*720
        val q=hits.lastOrNull { it.first.contains(x,y) }?.second ?: return true
        if(e.actionMasked==MotionEvent.ACTION_MOVE && q["value"]!="drag")return true
        val args=if(q["value"]=="drag")q+("value" to (1-(y-280)/260).coerceIn(0f,1f).toString()) else q
        AgentService.instance?.instrument?.handle("POST",args+("source" to "wall")); return true
    }
}
