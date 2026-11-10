package io.github.bogdanr.polyorama.musicviz

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Native projector presentation of the shared vector atlas. Passive data only: no audio owner. */
class LightFlowView(context:Context,private val onCommand:(String,String)->Unit):View(context) {
    // Keep paths on the GPU. Labels are pre-rasterized separately, so projector glyph-atlas
    // faults do not require uploading a full software-rendered screen on every frame.
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawPath=Path()
    private var explore=false
    private val journey=BassJourneyPainter(context,{tr(it)}) { text,x,y,color,size,align -> label(text,x,y,color,size,align) }
    private var journeyPatch=-1
    private var journeySources=emptyList<JourneySource>()
    private val mono=Typeface.create("monospace",Typeface.NORMAL)
    private val textCache=LinkedHashMap<String,Bitmap>()
    private var textBytes=0
    private val catalog=runCatching { JSONObject(context.assets.open("light/catalog.json").bufferedReader().use { it.readText() }) }.getOrElse { JSONObject() }
    private var data:Map<*,*> = emptyMap<Any,Any>()
    private var received=0L
    private var manual:Int?=null
    private var autoStage:Int?=null
    private var contextKey=""
    private var oldParams:Map<*,*> = emptyMap<Any,Any>()
    private var running=true
    private var errors=0
    private var frames=0L
    private val timing=FrameTiming()
    private var timingAt=0L
    private var timingData:Map<String,Double> = emptyMap()
    @Volatile var status:Map<String,Any> = emptyMap(); private set
    // Mirrors launcher Design accents: this library cannot depend on the agent.
    private val cyan=Color.rgb(63,216,232)
    private val amber=Color.rgb(255,181,74)
    private val white=Color.rgb(217,217,217)
    private val lime=Color.rgb(166,232,107)
    private val yellow=Color.rgb(213,236,69)
    private val dim=Color.rgb(110,110,110)
    private val faint=Color.rgb(30,37,40)
    private var c:Canvas?=null
    private var now=0.0
    private var selected=0
    private var index=0
    private var count=1
    private var stage=0
    private var p:Map<*,*> = emptyMap<Any,Any>()
    private var voice:Map<*,*> = emptyMap<Any,Any>()
    private var preset=JSONObject()
    private var sources=JSONArray()
    private var notes:List<Note> = emptyList()
    private var observed:List<*> = emptyList<Any>()
    private var patch=258
    private data class Note(val pitch:Int,val at:Double,val duration:Double,val velocity:Double)
    private fun Any?.map()=this as? Map<*,*> ?: emptyMap<Any,Any>()
    private fun Any?.list()=this as? List<*> ?: emptyList<Any>()
    private fun Any?.num(default:Double=0.0)=(this as? Number)?.toDouble() ?: default
    private fun value(key:String,default:Double)=p[key].num(default)
    private fun seconds(key:String,default:Double)=.005*1000.0.pow(value(key,default))
    private fun labels()=data["labels"].map()["atlas"].map()
    private fun tr(text:String)=labels()[text] as? String ?: text
    private fun label(text:String,x:Double,y:Double,color:Int=white,size:Float=28f,align:Paint.Align=Paint.Align.LEFT) {
        if(!explore && (size<28f || color==dim))return
        val translated=tr(text);val key="$translated:$color:$size"
        paint.style=Paint.Style.FILL;paint.color=color;paint.alpha=255;paint.typeface=mono;paint.textSize=size;paint.textAlign=Paint.Align.LEFT
        val fm=paint.fontMetrics
        val bitmap=textCache[key]?:run {
            val width=ceil(paint.measureText(translated).toDouble()).toInt().coerceAtLeast(1)+4
            val height=ceil((fm.bottom-fm.top).toDouble()).toInt().coerceAtLeast(1)+4
            val image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            Canvas(image).drawText(translated,2f,2f-fm.top,paint)
            while(textBytes+image.byteCount>2*1024*1024 && textCache.isNotEmpty()) {
                val first=textCache.entries.iterator();val old=first.next();textBytes-=old.value.byteCount;first.remove()
            }
            textCache[key]=image;textBytes+=image.byteCount;image
        }
        val advance=paint.measureText(translated)
        val left=x.toFloat()-when(align){Paint.Align.CENTER->advance/2;Paint.Align.RIGHT->advance;else->0f}
        c?.drawBitmap(bitmap,left-2,y.toFloat()+fm.top-2,null)

    }
    private fun line(points:List<Pair<Double,Double>>,color:Int=white,width:Float=4f,alpha:Double=1.0) {
        if(points.size<2)return
        paint.style=Paint.Style.STROKE;paint.color=color;paint.alpha=(alpha.coerceIn(0.0,1.0)*255).toInt();paint.strokeWidth=width;paint.strokeJoin=Paint.Join.ROUND;paint.strokeCap=Paint.Cap.ROUND
        val path=drawPath;path.rewind();points.forEachIndexed { i,q -> if(i==0)path.moveTo(q.first.toFloat(),q.second.toFloat()) else path.lineTo(q.first.toFloat(),q.second.toFloat()) };c?.drawPath(path,paint);paint.alpha=255
    }
    private fun dot(x:Double,y:Double,r:Double,color:Int,filled:Boolean=true) {paint.color=color;paint.alpha=255;paint.style=if(filled)Paint.Style.FILL else Paint.Style.STROKE;paint.strokeWidth=4f;c?.drawCircle(x.toFloat(),y.toFloat(),r.toFloat(),paint)}
    private fun curve(x:Double,y:Double,w:Double,h:Double,color:Int,fn:(Double)->Double) {
        val path=drawPath;path.rewind()
        for(i in 0..180){val u=i/180.0;val px=(x+u*w).toFloat();val py=(y-fn(u).coerceIn(-2.0,2.0)*h).toFloat();if(i==0)path.moveTo(px,py)else path.lineTo(px,py)}
        paint.style=Paint.Style.STROKE;paint.color=color;paint.alpha=255;paint.strokeWidth=4f;paint.strokeJoin=Paint.Join.ROUND;paint.strokeCap=Paint.Cap.ROUND;c?.drawPath(path,paint)
    }
    private fun grid(x:Double,y:Double,w:Double,h:Double) {if(!explore)return;paint.style=Paint.Style.FILL;paint.color=faint;paint.alpha=255;var a=x;while(a<x+w){var b=y;while(b<y+h){c?.drawCircle(a.toFloat(),b.toFloat(),1.2f,paint);b+=32};a+=32}}
    private fun sourceColor(i:Int)=when(i%3){0->cyan;1->amber;else->white}
    private fun rms(partStage:Int)=observed.getOrNull(partStage).map()["rms"].num()
    private fun wave(partStage:Int)=observed.getOrNull(partStage).map()["wave"].list().map { it.num() }
    private fun waveAt(w:List<Double>,u:Double)=if(w.isEmpty())0.0 else w[(u.coerceIn(0.0,.9999)*w.size).toInt()]
    private fun sample(a:JSONArray,u:Double)=if(a.length()==0)0.0 else a.optDouble((u.coerceIn(0.0,.9999)*a.length()).toInt())
    private fun component(s:JSONObject,u:Double):Double {val phase=((u%1)+1)%1;return when(s.optString("kind")){"pulse"->if(phase<s.optDouble("duty",.5))1.0 else -1.0;"saw"->phase*2-1;else->0.0}}
    private fun timbre(u:Double):Double {var sum=0.0;var total=0.0;for(i in 0 until sources.length()){val s=sources.getJSONObject(i);val amp=s.optDouble("amp",1.0);sum+=component(s,u*s.optDouble("ratio",1.0))*amp;total+=amp};return sum/max(1.0,total)}
    private fun cutoff()=40*450.0.pow(value("cutoff",.8))
    private fun filterOn()=patch<128 || patch==258&&voice["hit_filter"]==true
    private fun hitShape()=patch==258&&voice["hit_shape"]==true
    private fun fx(key:String)=if(voice["bypassed"].list().contains(key))0.0 else value(key,if(key=="reverb").12 else 0.0)
    private fun gain(f:Double):Double {if(!filterOn())return 1.0;val r=f/cutoff();val q=.7+value("resonance",.15)*5;return (1/sqrt((1-r*r).pow(2)+(r/q).pow(2))).pow(if(patch==258)1.0 else 2.0)}
    private fun clip(x:Double):Double {val v=(x*(1+fx("drive")*12)).coerceIn(-1.0,1.0);return x*(1-fx("drive"))+(v-v*v*v/3)*fx("drive")}
    fun frame(frame:Map<String,Any?>) {
        if(frame["run"]!=data["run"])journey.reset()
        val part=frame["selected"].num().toInt().coerceIn(0,3);val key="$part:${frame["focused_module"]}"
        if(key!=contextKey){manual=null;autoStage=null;oldParams=emptyMap<Any,Any>();contextKey=key}
        val params=frame["session"].map()["parts"].list().getOrNull(part).map()["parameters"].map()
        if(oldParams.isNotEmpty())for((k,v)in params)if(v!=oldParams[k])autoStage=when(k){"attack","decay","sustain","release","cutoff","resonance","lfo_rate","lfo_depth"->1;"drive","chorus","delay","feedback","reverb","eq_low","eq_mid","eq_high"->2;else->0}
        oldParams=params;if(frame["show_ms"]!=data["show_ms"])received=SystemClock.elapsedRealtime();data=frame;invalidate()
    }
    fun nextStage(){manual=((manual?:stage)+1)%3;invalidate()}
    fun onResume(){running=true;invalidate()}
    fun onPause(){running=false}
    fun dispose(){running=false;data=emptyMap<Any,Any>()}
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas);if(data.isEmpty())return
        val drawStarted=System.nanoTime()
        canvas.drawColor(Color.BLACK);canvas.save();val scale=min(width/1280f,height/720f);canvas.translate((width-1280*scale)/2,(height-720*scale)/2);canvas.scale(scale,scale);c=canvas
        try {
            explore=data["visual_state"].map()["mode"]=="explore"
            now=(data["show_ms"].num()+min(500L,SystemClock.elapsedRealtime()-received))/1000
            selected=data["selected"].num().toInt().coerceIn(0,3);val layout=data["visual_layout"].map();index=layout["index"].num().toInt();count=max(1,layout["count"].num(1.0).toInt())
            val part=data["session"].map()["parts"].list().getOrNull(selected).map();patch=part["patch"].num(258.0).toInt();p=part["parameters"].map();voice=data["voice_settings"].list().getOrNull(selected).map();preset=catalog.optJSONObject("presets")?.optJSONObject(patch.toString())?:JSONObject();sources=preset.optJSONArray("sources")?:JSONArray();observed=data["visual_audio"].map()["stages"].list().getOrNull(selected).list();notes=readNotes();if(patch==258){val hits=notes.map{it.pitch}.distinct().take(3);val mapped=JSONArray();for(n in hits)catalog.optJSONObject("drums")?.optJSONObject(n.toString())?.let{mapped.put(it)};if(mapped.length()>0)sources=mapped}
            stage=manual?:if(count>=3)min(2,index) else if(count==2&&index==0)0 else autoStage?:when(data["focused_module"]){"envelope","filter"->1;"effects","mix"->2;else->if(count==2)1 else 0}
            val isJourney=selected==1&&patch<128&&preset.optString("kind")!="observed"
            val extra=index>=3&&manual==null
            if(isJourney&&!extra) {
                stage=manual?:if(count>=3)min(2,index)else -1
                if(journeyPatch!=patch){journeyPatch=patch;journeySources=(0 until sources.length()).map { i->val s=sources.getJSONObject(i);JourneySource(s.optString("kind"),s.optDouble("amp",1.0),s.optDouble("ratio",1.0),s.optDouble("duty",.5),s.optString("name")) }}
                val n=notes.firstOrNull()?.let { JourneyNote(it.pitch,it.at,if(now>=it.at+it.duration)it.at+it.duration else null,it.velocity) }
                val parameters=JourneyParameters(seconds("attack",.015),seconds("decay",.22),value("sustain",.65),seconds("release",.35),cutoff(),value("resonance",.15),value("level",.65),fx("drive"),fx("chorus"),fx("delay"),value("feedback",.3),fx("reverb"),30/data["session"].map()["bpm"].num(110.0),filterOn())
                label((data["labels"].map()["parts"].list().getOrNull(selected)?.toString()?:"Bass")+" · "+noteName(n?.pitch?:48),48.0,44.0)
                journey.draw(canvas,now,parameters,journeySources,n,wave(2),rms(0),rms(2),stage,explore,part["muted"]==true || data["session"].map()["parts"].list().any{it.map()["solo"]==true}&&part["solo"]!=true,!android.animation.ValueAnimator.areAnimatorsEnabled(),if(count==2&&manual==null)Pair(index*2400.0,(index+1)*2400.0)else null)
            } else {
            val names=data["labels"].map()["parts"].list();label((names.getOrNull(selected)?.toString()?:listOf("Drums","Bass","Chords","Lead")[selected])+" · "+preset.optString("title","AMY $patch"),48.0,44.0)
            label("${index+1} / $count",1232.0,44.0,dim,28f,Paint.Align.RIGHT)
            if(extra)travel()else when(stage){0->drawSources();1->drawShaping();else->drawEffects()}
                flow(extra,part)
            }
            errors=0;frames++;timing.record(drawStarted,System.nanoTime())
            if(SystemClock.elapsedRealtime()-timingAt>=500){timingData=timing.snapshot();timingAt=SystemClock.elapsedRealtime()}
            status=mapOf("backend" to "native-vector-atlas","scene" to if(isJourney&&!extra)"bass-journey" else "signal-atlas","frames" to frames,"part" to selected,"patch" to patch,"stage" to stage,"extra" to extra,"error" to "","timing" to timingData,"text" to "cached-raster","hardware" to canvas.isHardwareAccelerated,"state_ms" to data["visual_state_ms"].num())
        } catch(e:Throwable){errors++;status=mapOf("backend" to "native-vector-atlas","error" to e.toString());if(errors==3)onCommand("error",e.toString().take(160))}
        finally {canvas.restore();c=null}
        // InstrumentActivity supplies fresh frames at a bounded cadence. A second timer here
        // doubled invalidations and spent CPU redrawing the same snapshot.
    }
    private fun readNotes():List<Note> {
        val out=mutableListOf<Note>();val session=data["session"].map();val patterns=session["patterns"].list();var pattern=data["pattern"].num().toInt();var origin=data["start_ms"].num();var loop=data["loop"].map()
        if(data["pending"]!=null&&now*1000>=data["switch_ms"].num(Double.MAX_VALUE)){pattern=data["pending"].num().toInt();origin=data["switch_ms"].num();loop=emptyMap<Any,Any>()}
        if(loop["pending_from"]!=null&&now*1000>=loop["at_ms"].num(Double.MAX_VALUE)){origin=loop["at_ms"].num();loop=mapOf("from" to loop["pending_from"],"to" to loop["pending_to"])}
        val pat=patterns.getOrNull(pattern).map();val bars=pat["bars"].num(2.0);val from=loop["from"].num()*384;val end=if(loop["to"].num()>0)loop["to"].num()*384 else bars*384;val length=max(384.0,end-from);val bpm=session["bpm"].num(110.0);val ticks=(now*1000-origin)*bpm*96/60000;val tick=from+((ticks%length)+length)%length;val clip=pat["clips"].list().getOrNull(selected).map();val grid=session["grid"].num()
        if(data["running"]==true&&now*1000>=origin)for(raw in clip["notes"].list()) {val n=raw.list();if(n.size<4)continue;val onset=if(grid>0)round(n[0].num()/grid)*grid%(bars*384) else n[0].num();if(onset<from||onset>=end||clip["muted_bars"].list().any{it.num().toInt()==(onset/384).toInt()})continue
            val age=((tick-onset+length)%length)*60/(bpm*96);if(age<3&&now-age>=origin/1000)out+=Note(n[2].num().toInt(),now-age,n[1].num()*60/(bpm*96),n[3].num(.8))
        }
        for(raw in data["held"].list()){val n=raw.map();if(n["part"].num().toInt()==selected)out+=Note(n["pitch"].num().toInt(),n["at"].num(now*1000)/1000,1000.0,n["velocity"].num(.8))}
        return out.sortedByDescending { it.at }
    }
    private fun drawSources() {
        val fm=preset.optJSONObject("fm");if(fm!=null){fmSources(fm);return}
        if(preset.optString("kind")=="observed") {label("Combined voice",48.0,120.0);val w=wave(0);val peak=max(.03,w.maxOfOrNull{abs(it)}?:.03);curve(48.0,350.0,1184.0,180.0,cyan){waveAt(w,it)/peak};return}
        val chord=selected==2&&notes.isNotEmpty()
        label(if(patch==258)"Recorded hits" else if(chord)"Combined voice" else "Oscillators",48.0,112.0);label(if(patch==258)"Mixed hits" else "Harmonics",780.0,112.0)
        val rows=if(chord)min(3,notes.size)else min(3,sources.length());val currentPitch=notes.firstOrNull()?.pitch?:if(selected==1)36 else if(selected==3)72 else 60
        for(i in 0 until rows){val s=sources.optJSONObject(if(chord)0 else i)?:JSONObject();val y=190.0+i*132;val color=if(!chord&&s.optString("name")=="Sub")white else if(!chord&&s.optString("kind")=="saw")amber else sourceColor(i);val pitch=if(chord)notes[i].pitch else currentPitch;label(if(chord)noteName(pitch)else s.optString("name","Voice"),48.0,y-28,color)
            if(patch==258){val a=s.optJSONObject("sample")?.optJSONArray("high")?:JSONArray();curve(48.0,y+15,500.0,50.0,color){sample(a,it)}}else curve(48.0,y+15,500.0,64.0*value("level",.65)*.7,color){if(chord)timbre(it*(6*2.0.pow((pitch-48)/12.0)).coerceIn(2.0,32.0))else component(s,it*(6*2.0.pow((pitch-48)/12.0)).coerceIn(2.0,32.0)*s.optDouble("ratio",1.0)-now*.35)*s.optDouble("amp",1.0)}
            val pts=(0..40).map { val t=it/40.0;Pair(560+t*110,(y+15)+(330-(y+15))*t*t*(3-2*t)) };line(pts,color)
            if(rms(0)>.001)for(j in 0..2){val t=(now*.7+j/3.0)%1;val pt=pts[(t*40).toInt()];dot(pt.first,pt.second,4.0,color)}
        }
        dot(695.0,330.0,23.0,white,false);label("+",695.0,339.0,white,28f,Paint.Align.CENTER);line(listOf(Pair(718.0,330.0),Pair(760.0,330.0)),cyan)
        grid(780.0,150.0,440.0,360.0)
        if(patch!=258)for(i in 0 until sources.length()){val s=sources.getJSONObject(i);for(k in 1..24){val f=440*2.0.pow((currentPitch-69)/12.0)*s.optDouble("ratio",1.0)*k;if(f<20||f>20000)continue;val amp=s.optDouble("amp",1.0)*(if(s.optString("kind")=="saw")1.0/k else abs(sin(PI*k*s.optDouble("duty",.5)))/k)*value("level",.65)*.7;val x=780+ln(f/20)/ln(1000.0)*440;line(listOf(Pair(x,330+amp*170),Pair(x,330-amp*170)),if(s.optString("name")=="Sub")white else if(s.optString("kind")=="saw")amber else sourceColor(i))}}
        else {val w=wave(0);curve(780.0,330.0,440.0,120.0,cyan){waveAt(w,it)/max(.1,rms(0)*3)}}
    }
    private fun noteName(n:Int)=listOf("C","C♯","D","D♯","E","F","F♯","G","G♯","A","A♯","B")[n.coerceIn(0,127)%12]+(n/12-1)
    private fun fmSources(fm:JSONObject) {
        label("FM operators",48.0,112.0);val nodes=fm.getJSONArray("nodes");val edges=fm.getJSONArray("edges");val depth=IntArray(nodes.length());for(i in 0 until edges.length()){val e=edges.getJSONArray(i);depth[e.getInt(1)]=max(depth[e.getInt(1)],depth[e.getInt(0)]+1)};val maxDepth=max(1,depth.maxOrNull()?:1)
        val points=nodes.let { (0 until it.length()).map { i ->val group=depth.indices.filter{j->depth[j]==depth[i]};Pair(90+depth[i]/maxDepth.toDouble()*700,180+(group.indexOf(i)+.5)/group.size*330) } }
        for(i in 0 until edges.length()){val e=edges.getJSONArray(i);line(listOf(points[e.getInt(0)],points[e.getInt(1)]),cyan)}
        val carriers=fm.getJSONArray("carriers");for(i in 0 until carriers.length())line(listOf(points[carriers.getInt(i)],Pair(900.0,330.0)),white)
        for(i in points.indices){val q=points[i];dot(q.first,q.second,26.0,sourceColor(i),false);label(nodes.getJSONObject(i).getString("label"),q.first,q.second+9,white,28f,Paint.Align.CENTER)}
        val w=wave(0);curve(950.0,330.0,280.0,120.0,white){waveAt(w,it)/max(.03,rms(0)*3)}
    }
    private fun drawShaping() {
        label(if(patch==258)"Hit dynamics" else "Envelope",48.0,112.0,lime);label("Filter",760.0,112.0,yellow)
        val fm=preset.optJSONObject("fm");if(fm!=null){val nodes=fm.getJSONArray("nodes");for(i in 0 until nodes.length()){val env=nodes.getJSONObject(i).getJSONArray("envelope");var total=0.0;for(j in 0 until env.length() step 2)total+=env.getDouble(j);var at=0.0;val x=48+(i%2)*330.0;val y=180+(i/2)*130.0;val pts=mutableListOf(Pair(x,y+70));for(j in 0 until env.length() step 2){at+=env.getDouble(j);pts+=Pair(x+at/max(1.0,total)*260,y+70-env.getDouble(j+1).coerceIn(0.0,1.0)*70)};line(pts,sourceColor(i))}}
        else if(patch>=128&&patch!=258){val w=wave(0);curve(48.0,330.0,600.0,150.0,lime){waveAt(w,it)/max(.03,rms(0)*3)};label("Patch-authored envelopes",48.0,540.0)}
        else if(patch==258&&!hitShape()){val a=sources.optJSONObject(0)?.optJSONObject("sample")?.optJSONArray("high")?:JSONArray();curve(48.0,350.0,600.0,150.0,cyan){sample(a,it)}}
        else {val a=seconds("attack",.015);val d=seconds("decay",.22);val s=if(patch==258)0.0 else value("sustain",.65);val r=if(patch==258)0.0 else seconds("release",.35);val hold=if(patch==258)0.0 else 1.0;val total=a+d+hold+r;val window=if(total<=2)2.0 else if(total<=4)4.0 else 8.0;val x:(Double)->Double={48+it/window*600};val pts=listOf(Pair(48.0,440.0),Pair(x(a),180.0),Pair(x(a+d),440-s*260),Pair(x(a+d+hold),440-s*260),Pair(x(total),440.0));line(pts,lime);label("A",x(a),155.0,lime);label("D",x(a+d)+20,155.0,lime);if(patch!=258){label("S",x(a+d+hold)-20,155.0,amber);label("R",x(total)+5,155.0,amber)};label("${(a*1000).roundToInt()} / ${(d*1000).roundToInt()} ms",48.0,535.0,dim)}
        grid(760.0,150.0,440.0,360.0);val points=(0..180).map {val f=40*500.0.pow(it/180.0);val db=20*log10(max(.0001,gain(f)));Pair(760+it/180.0*440,260-db.coerceIn(-55.0,12.0)*4)};line(points,yellow)
        val cutX=760+(ln(cutoff()/40)/ln(500.0)).coerceIn(0.0,1.0)*440;dot(cutX,260-20*log10(max(.0001,gain(cutoff()))).coerceIn(-55.0,12.0)*4,16+value("resonance",.15)*12,yellow,false)
        label(if(cutoff()>=1000)"%.2f kHz".format(cutoff()/1000)else "${cutoff().roundToInt()} Hz",1200.0,540.0,yellow,28f,Paint.Align.RIGHT)
    }
    private fun drawEffects() {
        label("Drive",48.0,112.0,amber);label("Chorus",270.0,112.0,cyan);val input:(Double)->Double={if(preset.optString("kind")=="observed")waveAt(wave(0),it)else if(patch==258)sample(sources.optJSONObject(0)?.optJSONObject("sample")?.optJSONArray("points")?:JSONArray(),it)else timbre(it*3)*.4}
        curve(48.0,210.0,175.0,75.0,dim,input);curve(48.0,210.0,175.0,75.0,amber){clip(input(it))};curve(270.0,210.0,175.0,75.0,white,input);if(fx("chorus")>0){val shift=sin(now*PI)*.08;curve(270.0,210-fx("chorus")*20,175.0,75.0*fx("chorus")*.5,cyan){input((it+shift).coerceIn(0.0,1.0))}}
        label("Delay",48.0,332.0,cyan);val time=30/data["session"].map()["bpm"].num(110.0);val feedback=value("feedback",.3)*.85
        for(i in 0..24){val t=i*time;if(t>2)break;val amp=if(i==0)1.0 else fx("delay")*.6*feedback.pow(i-1);if(amp<.01)continue;curve(48+t/2*390,445.0,25.0,75*amp,if(i==0)white else cyan){input(it)*sin(PI*it)}};line(listOf(Pair(48.0,530.0),Pair(438.0,530.0)),dim);label("0s",48.0,565.0,dim);label("2s",438.0,565.0,dim,28f,Paint.Align.RIGHT)
        label("Reverb",500.0,112.0,cyan);val wet=fx("reverb");for(i in 0 until 420){val u=i%30/29.0;val v=i/30/13.0;val angle=v*2*PI+u*4+now*.18;val x=500+u*300;val y=345+sin(angle)*130*(.25+.75*sin(PI*u));paint.color=if(i%5==0)white else cyan;paint.alpha=((.12+min(1.0,rms(2)*30))*.8*wet*255).toInt().coerceIn(0,255);paint.style=Paint.Style.FILL;c?.drawCircle(x.toFloat(),y.toFloat(),2f,paint)};paint.alpha=255
        label("Output",875.0,112.0);val w=wave(2);curve(875.0,335.0,260.0,160.0,cyan){waveAt(w,it)/max(.04,rms(2)*3)};val db=20*log10(max(.0000001,rms(2)));for(i in 0..19){paint.color=if(db>=-60+i*3)if(i>=18)amber else cyan else faint;paint.style=Paint.Style.FILL;c?.drawRect(1160f,(500-i*17).toFloat(),1195f,(512-i*17).toFloat(),paint)};label(if(db< -90)"−∞ dBFS" else "%.1f dBFS".format(db),875.0,565.0)
    }
    private fun travel(){label("Room signal",48.0,112.0);val w=wave(2);curve(48.0,340.0,1184.0,180.0,sourceColor(selected)){waveAt(w,it)/max(.04,rms(2)*3)}}
    private fun flow(extra:Boolean,part:Map<*,*>) {
        val names=listOf("Sources","Level",if(patch==258)"Hit shape" else "Envelope","Filter","Drive","Chorus","Delay","Reverb","Out");val colors=listOf(cyan,white,lime,yellow,amber,cyan,cyan,white,white)
        val a=if(extra)8+index-3 else listOf(0,2,4)[stage];val b=if(extra)a+1 else listOf(2,4,8)[stage];val length=8+max(0,count-3);val y=625.0;val x:(Double)->Double={48+(it-a)/(b-a)*1184};line(listOf(Pair(0.0,y),Pair(1280.0,y)),dim)
        val energy=if(extra||stage==2)rms(2)else rms(0);if(energy>.0001)for(i in 0..23){val q=(now*.7+i*length/24.0)%length;if(q>=a&&q<b)dot(x(q),y,4.5,sourceColor(selected))}
        if(!extra)for(i in a..b){dot(x(i.toDouble()),y,5.0,colors[i]);label(names[i],x(i.toDouble()),670.0,colors[i],28f,if(i==a)Paint.Align.LEFT else if(i==b)Paint.Align.RIGHT else Paint.Align.CENTER)}
        if(part["muted"]==true){label("Muted",1232.0,600.0,amber,28f,Paint.Align.RIGHT)}
    }
}
