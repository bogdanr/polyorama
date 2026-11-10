package io.github.bogdanr.polyorama.musicviz

import android.content.Context
import android.graphics.*
import org.json.JSONObject
import kotlin.math.*

/** Native painter for journey.json. Ports and visual clock match the browser scene. */
class BassJourneyPainter(context:Context,private val translate:(String)->String={it},private val label:(String,Double,Double,Int,Float,Paint.Align)->Unit) {
    private val spec=JSONObject(context.assets.open("light/journey.json").bufferedReader().use{it.readText()})
    private val nodes=spec.getJSONObject("nodes")
    private val mixX=nodes.getDouble("mix");private val envStart=nodes.getDouble("envelopeStart");private val envEnd=nodes.getDouble("envelopeEnd");private val filterX=nodes.getDouble("filter");private val driveX=nodes.getDouble("drive");private val chorusX=nodes.getDouble("chorus");private val delayX=nodes.getDouble("delay");private val reverbX=nodes.getDouble("reverb");private val outX=nodes.getDouble("out")
    private val observationGain=spec.getDouble("observationGain")
    private val colors=spec.getJSONObject("palette")
    private fun color(key:String)=Color.parseColor(colors.getString(key))
    private val signal=color("signal");private val second=color("second");private val text=color("text");private val dim=color("dim");private val shape=color("shape")
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG);private val path=Path()
    private lateinit var canvas:Canvas
    private var start=0.0;private var end=4800.0;private var sx=1.0
    private var now=0.0;private var level=0.0;private var active=false;private var explore=false;private var pitch=48
    private var note:JourneyNote?=null;private var lastNote:JourneyNote?=null
    private var previous:JourneyParameters?=null;private var before=JourneyParameters();private var changeKey="";private var changeAt=-10.0
    private val beforeTable=DoubleArray(512);private var beforeKey=""
    private fun changing()=now-changeAt in 0.0..2.4
    private fun lookup(table:DoubleArray,phase:Double):Double {val u=(((phase/period)%1+1)%1)*512;val i=u.toInt();val t=u-i;return table[i]*(1-t)+table[(i+1)%512]*t}
    private var tableKey="";private val filterTable=DoubleArray(512);private var period=2.0
    private var reducedMotion=false
    private var envOff=1.0;private var envTotal=2.0
    private var p=JourneyParameters();private var sources=emptyList<JourneySource>();private var output=emptyList<Double>();private var rms=0.0
    private fun x(v:Double)=((v-start)*sx).toFloat()
    private fun label(s:String,x:Double,y:Double,c:Int=text,size:Float=36f,align:Paint.Align=Paint.Align.LEFT){if(x>=start-20&&x<=end+20)label.invoke(s,(x-start)*sx,y,c,max(36f,size),align)}
    private fun trace(a:Double,b:Double,c:Int=signal,width:Float=5f,alpha:Double=1.0,fn:(Double)->Double){if(b<start||a>end)return;path.rewind();val count=ceil((b-a)*sx/3).toInt().coerceIn(32,240);for(i in 0..count){val u=a+(b-a)*i/count;val y=fn(u).toFloat();if(i==0)path.moveTo(x(u),y)else path.lineTo(x(u),y)};stroke(c,width,alpha)}
    private fun stroke(c:Int,width:Float=5f,alpha:Double=1.0,dashed:Boolean=false){paint.color=c;paint.alpha=(alpha.coerceIn(0.0,1.0)*255).toInt();paint.style=Paint.Style.STROKE;paint.strokeWidth=max(4f,width);paint.strokeJoin=Paint.Join.ROUND;paint.strokeCap=Paint.Cap.ROUND;paint.pathEffect=if(dashed)DashPathEffect(floatArrayOf(10f,12f),0f)else null;canvas.drawPath(path,paint);paint.pathEffect=null}
    private fun line(points:DoubleArray,c:Int=signal,width:Float=5f,alpha:Double=1.0,dashed:Boolean=false){path.rewind();var i=0;while(i<points.size){if(i==0)path.moveTo(x(points[i]),points[i+1].toFloat())else path.lineTo(x(points[i]),points[i+1].toFloat());i+=2};stroke(c,width,alpha,dashed)}
    private fun ring(x:Double,y:Double,rx:Double,ry:Double,c:Int,width:Float=5f,alpha:Double=1.0){paint.color=c;paint.alpha=(alpha.coerceIn(0.0,1.0)*255).toInt();paint.style=Paint.Style.STROKE;paint.strokeWidth=max(4f,width);canvas.drawOval(this.x(x)-max(3.0,rx*sx).toFloat(),(y-ry).toFloat(),this.x(x)+max(3.0,rx*sx).toFloat(),(y+ry).toFloat(),paint)}
    private fun dot(x:Double,y:Double,r:Float,c:Int,alpha:Double=1.0){paint.color=c;paint.alpha=(alpha.coerceIn(0.0,1.0)*255).toInt();paint.style=Paint.Style.FILL;canvas.drawCircle(this.x(x),y.toFloat(),r,paint)}
    fun reset(){note=null;lastNote=null;previous=null;changeKey="";changeAt=-10.0}
    private fun phase(x:Double)=x/(180/2.0.pow((pitch-48)/12.0).coerceIn(.5,3.0))-(if(active&&!reducedMotion)now else 0.0)*.28
    private fun source(x:Double)=JourneySignal.source(sources,phase(x))
    private fun filtered(x:Double)=lookup(filterTable,phase(x))
    private fun observed(x:Double)=if(output.isEmpty())0.0 else output[(((x-4100)/700).coerceIn(0.0,.99999)*output.size).toInt()]
    private fun body(x:Double):Double {
        var v=source(x)
        if(x in envStart..envEnd) {
            val t=(x-envStart)/600*envTotal
            v*=when {t<p.attack->t/p.attack;t<p.attack+p.decay->1-(1-p.sustain)*(t-p.attack)/p.decay;t<envOff->p.sustain;else->p.sustain*(1-(t-envOff)/p.release).coerceIn(0.0,1.0)}
        } else if(x>envEnd)v=(if(x<filterX)v else filtered(x))*level
        if(x>=3200)v+=(JourneySignal.drive(v,p.drive)-v)*((x-3200)/180).coerceIn(0.0,1.0)
        return v
    }
    private fun packet(x:Double):Double {var y=450-body(x)*150*p.level;if(x>=4100)y+=(450-observed(x)*210*observationGain-y)*((x-4100)/100).coerceIn(0.0,1.0);return y}
    private fun changedKey(a:JourneyParameters,b:JourneyParameters)=when {
        a.cutoff!=b.cutoff->"Cutoff";a.resonance!=b.resonance->"Resonance";a.attack!=b.attack->"Attack"
        a.decay!=b.decay->"Decay";a.sustain!=b.sustain->"Sustain";a.release!=b.release->"Release"
        a.level!=b.level->"Level";a.drive!=b.drive->"Drive";a.chorus!=b.chorus->"Chorus"
        a.delay!=b.delay->"Delay";a.feedback!=b.feedback->"Feedback";else->"Reverb"
    }
    private fun changeValue()=when(changeKey) {
        "Cutoff"->"%.2f kHz".format(p.cutoff/1000);"Attack"->"%.2f s".format(p.attack)
        "Decay"->"%.2f s".format(p.decay);"Release"->"%.2f s".format(p.release)
        else->{val v=when(changeKey){"Resonance"->p.resonance;"Sustain"->p.sustain;"Level"->p.level;"Drive"->p.drive;"Chorus"->p.chorus;"Delay"->p.delay;"Feedback"->p.feedback;else->p.reverb};"${(100*v).roundToInt()}%"}
    }
    fun draw(c:Canvas,at:Double,parameters:JourneyParameters,components:List<JourneySource>,current:JourneyNote?,wave:List<Double>,sourceRms:Double,outputRms:Double,stage:Int,explore:Boolean,muted:Boolean,reducedMotion:Boolean=false,range:Pair<Double,Double>?=null) {
        canvas=c;now=at
        previous?.let { old->
            if(old!=parameters) {
                val key=changedKey(old,parameters)
                if(key!=changeKey||now-changeAt>.6)before=old
                changeKey=key;changeAt=now
            }
        }
        previous=parameters;p=parameters;sources=components;output=wave;rms=outputRms
        this.reducedMotion=reducedMotion;this.explore=explore&&stage>=0
        if(current!=null) {lastNote=current;note=current}
        else {if(lastNote?.off==null)lastNote=lastNote?.copy(off=now);note=lastNote?.takeIf{now-(it.off?:now)<max(3.0,p.release)}}
        pitch=note?.pitch?:48
        val key="${sources.hashCode()}:${p.cutoff}:${p.resonance}:${p.filter}:$pitch"
        if(key!=tableKey) {
            tableKey=key;period=1/(sources.minOfOrNull{it.ratio}?:1.0)
            for(i in filterTable.indices)filterTable[i]=JourneySignal.filtered(sources,i/512.0*period,pitch,p)
        }
        if(changing()&&changeKey in listOf("Cutoff","Resonance")) {
            val oldKey="${sources.hashCode()}:${before.cutoff}:${before.resonance}:$pitch"
            if(oldKey!=beforeKey){beforeKey=oldKey;for(i in beforeTable.indices)beforeTable[i]=JourneySignal.filtered(sources,i/512.0*period,pitch,before)}
        }
        level=note?.let{JourneySignal.envelope(it,p,now)}?:0.0
        envOff=note?.off?.minus(note!!.at)?:max(p.attack+p.decay+.4,note?.let{max(0.0,now-it.at)}?:0.0)
        envTotal=max(1.2,envOff+p.release)
        active=sourceRms>.00001||outputRms>.00001
        val ports=range?:JourneySignal.ports(stage);start=ports.first;end=ports.second;sx=1600/(end-start)
        canvas.save();canvas.scale(.8f,.8f)
        try {
            if(stage<=0)drawSources()
            if(stage==1||stage<0)drawShaping()
            if(stage==2||stage<0)drawEffects(muted)
            if(active&&!reducedMotion)for(i in 0..5) {
                val x=(JourneySignal.transportX(now)+i*800)%4800
                if(x>=start&&x<end&&(!muted||x<outX))dot(x,packet(x),4.5f,text,.9)
            }
            val titles=spec.getJSONArray("stages")
            for(i in 0..2)if(stage<0||stage==i)label(titles.getJSONObject(i).getString("name"),i*1600+95.0,110.0)
            if(changing())label("${translate(changeKey)} · ${changeValue()}",end-80,70.0,text,32f,Paint.Align.RIGHT)
            if(explore)label("Preset model · live note gate · observed output",start+80,835.0,dim,32f)
        } finally {canvas.restore()}
    }
    private fun drawSources(){val opacity=if(active)1.0 else .3
        sources.forEachIndexed { i,s ->val y=450+(i-(sources.size-1)/2.0)*210;val c=when(i){0->signal;1->second;else->text};trace(0.0,970.0,c,alpha=opacity){x->y-JourneySignal.component(s,phase(x)*s.ratio)*80*s.amp*p.level};line(doubleArrayOf(970.0,y,1050.0,y,1140.0,450.0,mixX,450.0),c,alpha=opacity);if(explore)label(s.name,95.0,y-90,c,36f)}
        ring(mixX,450.0,26.0,26.0,text);label("+",mixX,462.0,text,36f,Paint.Align.CENTER);trace(1228.0,1600.0,alpha=opacity){450-source(it)*150*p.level}
        if(explore){label("Preset harmonics",1240.0,165.0,dim,32f);for(k in 1..18){val a=sources.sumOf{it.amp*(if(it.kind=="saw")1.0/k else abs(sin(PI*k*it.duty))/k)};line(doubleArrayOf(1240+k*16.0,280.0,1240+k*16.0,280-a*80),second,4f,.65)};label("Level",mixX,785.0,text,32f,Paint.Align.CENTER)}
    }
    private fun drawShaping(){val opacity=if(active)1.0 else .3;val n=note;val held=n?.off==null;val age=n?.let{max(0.0,now-it.at)}?:0.0;val off=n?.off?.minus(n.at)?:max(p.attack+p.decay+.4,age);val total=max(1.2,off+p.release);fun ex(t:Double)=1710+(t/total).coerceIn(0.0,1.0)*600
        val sy=450-p.sustain*200
        trace(1600.0,envStart,alpha=opacity){450-source(it)*150*p.level}
        for(sign in listOf(-1,1)){line(doubleArrayOf(envStart,450.0,ex(p.attack),450+sign*200.0,ex(p.attack+p.decay),450+sign*p.sustain*200,ex(off),450+sign*p.sustain*200),shape,alpha=.8);line(doubleArrayOf(ex(off),450+sign*p.sustain*200,envEnd,450.0),shape,alpha=if(held).3 else .8,dashed=held)}
        trace(envStart,envEnd,alpha=opacity){packet(it)}
        trace(envEnd,filterX,alpha=opacity){450-source(it)*150*level*p.level}
        val opening=35+ln(p.cutoff/40)/ln(450.0)*150;val q=p.resonance.coerceIn(0.0,1.0);ring(filterX,450.0,28+q*25,opening,shape,5+q.toFloat()*4);ring(filterX,450.0,42+q*25,opening+14,shape,3f,.25+q*.5)
        trace(filterX,3200.0,alpha=opacity){450-filtered(it)*150*level*p.level}
        if(changing()&&changeKey in listOf("Cutoff","Resonance"))trace(filterX,3200.0,text,3f,.38){450-lookup(beforeTable,phase(it))*150*level*p.level}
        if(changing()&&changeKey in listOf("Attack","Decay","Sustain","Release")) {
            val oldOff=n?.off?.minus(n.at)?:max(before.attack+before.decay+.4,age)
            val oldTotal=max(1.2,oldOff+before.release)
            fun oldX(t:Double):Double {return envStart+(t/oldTotal).coerceIn(0.0,1.0)*600}
            line(doubleArrayOf(envStart,450.0,oldX(before.attack),250.0,oldX(before.attack+before.decay),450-before.sustain*200,oldX(oldOff),450-before.sustain*200,envEnd,450.0),text,3f,.38,true)
        }
        if(explore){label("Envelope",envStart,180.0,shape);label("Filter",2570.0,180.0,shape);for((i,s)in listOf("A","D","S","R").withIndex())label(s,1760+i*160.0,775.0,shape,36f,Paint.Align.CENTER);label("%.2f kHz".format(p.cutoff/1000),filterX,750.0,text,36f,Paint.Align.CENTER);label(if(held)"Held" else "Release",2010.0,205.0,dim,32f,Paint.Align.CENTER)}
    }
    private fun drawEffects(muted:Boolean){val opacity=if(active)1.0 else .3
        trace(3200.0,4100.0,alpha=opacity){packet(it)}
        if(p.chorus>.001)for(side in listOf(-1,1))trace(3490.0,3710.0,text,4f,p.chorus*.45*opacity){450+side*22*p.chorus-lookup(filterTable,phase(it)+side*.07*sin(if(reducedMotion)0.0 else now))*140*level*p.level}
        for(i in 1..5){val amp=p.delay*.6*(p.feedback*.85).pow(i-1);val offset=i*(95+min(1.0,p.time)*160);if(amp<.008)continue;val echo=note?.let{JourneySignal.envelope(it.copy(at=it.at+i*p.time,off=it.off?.plus(i*p.time)),p,now)}?:0.0;trace(3740+offset*.35,min(4700.0,4100+offset),if(i%2==1)signal else text,4f,opacity*.75){450+i*45-filtered(it-offset)*140*amp*(if(active)max(.12,echo)else .2)}}
        val energy=((20*log10(max(.000001,rms))+72)/48).coerceIn(0.0,1.0);val count=spec.getJSONObject("motion").getInt("reverbPoints");for(i in 0 until count){val u=(i+.5)/count;val angle=i*2.3999632297;val radius=sqrt(u);val x=4400+cos(angle)*radius*250;val y=450+sin(angle)*radius*225;dot(x,y,if(i%7==0)3.2f else 2.5f,if(i%5==0)text else signal,p.reverb*(.2+.75*energy)*(1-u*.4));if(i%13==0)line(doubleArrayOf(4110.0,450.0,x,y),signal,3f,p.reverb*.12*energy)}
        trace(4100.0,outX,alpha=if(rms>0)1.0 else .3){packet(it)};trace(outX,4800.0,if(muted)dim else signal){if(muted)450.0 else packet(it)}
        if(muted){line(doubleArrayOf(outX,380.0,outX,520.0),second,8f);label("Muted",4700.0,720.0,second,32f,Paint.Align.RIGHT)}
        if(explore){for((i,s)in listOf("Drive","Chorus","Delay","Feedback","Reverb").withIndex())label(s,listOf(driveX,chorusX,3820.0,4100.0,4430.0)[i],180.0,text,32f,Paint.Align.CENTER);label("Native output ×8",4350.0,790.0,dim,32f);label(if(output.isEmpty())"No observation" else "RMS %.1f dBFS".format(20*log10(max(.000001,rms))),4350.0,835.0,dim,30f)}
    }
}
