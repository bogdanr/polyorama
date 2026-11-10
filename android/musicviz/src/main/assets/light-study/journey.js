import {clamp,hz,noteName,envelope,component} from './signal.js';
import {filterGain,clipCurve} from './causality.js';
// One scene, three cameras. World coordinates/ports/palette live in journey.json,
// also consumed by the native projector painter. No audio is generated here.
export class BassJourney {
 constructor(canvas,spec,change=()=>{}){this.canvas=canvas;this.ctx=canvas.getContext('2d',{alpha:false});this.spec=spec;this.nodes=spec.nodes;this.change=change;this.handles=[];this.tables=new Map();this.screen=0;this.presentation='spectacle';this.drag=null;
  const locate=e=>{const r=canvas.getBoundingClientRect();return [(e.clientX-r.left)*this.w/r.width,(e.clientY-r.top)*this.h/r.height];};
  canvas.addEventListener('pointerdown',e=>this.down(locate(e),e));canvas.addEventListener('pointermove',e=>this.move(locate(e),e));for(const k of ['pointerup','pointercancel','lostpointercapture'])canvas.addEventListener(k,()=>this.drag=null);
 }
 down(point,e){if(this.presentation!=='explore')return;const hit=this.handles.filter(h=>Math.hypot(point[0]-h.x,point[1]-h.y)<55).sort((a,b)=>Math.hypot(point[0]-a.x,point[1]-a.y)-Math.hypot(point[0]-b.x,point[1]-b.y))[0];if(!hit)return;this.drag={...hit,point,value:this.p[hit.key]};e.currentTarget?.setPointerCapture?.(e.pointerId);e.preventDefault();}
 move(point,e){if(!this.drag)return;const h=this.drag,delta=(point[0]-h.point[0]-(point[1]-h.point[1]))/360,range=h.key==='cutoff'?[40,18000]:['attack','decay','release'].includes(h.key)?[.005,5]:[0,1];
  const value=range[0]>0?range[0]*(range[1]/range[0])**clamp(Math.log(Math.max(range[0],h.value)/range[0])/Math.log(range[1]/range[0])+delta):clamp(h.value+delta);this.change(h.key,value);e.preventDefault();}
 point(x,y){return [(x-this.start)*this.sx,y+this.offsetY];}
 path(points,color,width=5,alpha=1,dash=[]){const c=this.ctx;c.save();c.strokeStyle=color;c.lineWidth=width;c.globalAlpha=alpha;c.lineJoin='round';c.lineCap='round';c.setLineDash(dash);c.beginPath();points.forEach(([x,y],i)=>{const p=this.point(x,y);i?c.lineTo(...p):c.moveTo(...p);});c.stroke();c.restore();}
 trace(x0,x1,fn,color,width=5,alpha=1,dash=[]){const points=[],steps=Math.min(240,Math.max(32,Math.ceil((x1-x0)*this.sx/3)));for(let i=0;i<=steps;i++){const x=x0+(x1-x0)*i/steps;points.push([x,fn(x)]);}this.path(points,color,width,alpha,dash);}
 ring(x,y,rx,ry,color,width=5,alpha=1){const c=this.ctx,p=this.point(x,y);c.save();c.strokeStyle=color;c.lineWidth=width;c.globalAlpha=alpha;c.beginPath();c.ellipse(p[0],p[1],Math.max(3,rx*this.sx),ry,0,0,Math.PI*2);c.stroke();c.restore();}
 dot(x,y,r,color,alpha=1){const c=this.ctx,p=this.point(x,y);c.save();c.fillStyle=color;c.globalAlpha=alpha;c.beginPath();c.arc(...p,r,0,Math.PI*2);c.fill();c.restore();}
 text(s,x,y,color=this.colors.text,size=36,align='left'){const p=this.point(x,y);if(!this.mobile)size=Math.max(36,size);if(p[0]<-10||p[0]>this.w+10)return;if(this.translate)s=this.translate(s);if(this.drawLabel){this.drawLabel(s,p[0],p[1],size,color,align);return;}const c=this.ctx;c.fillStyle=color;c.font=size+'px monospace';c.textAlign=align;c.fillText(s,...p);}
 handle(key,x,y,color){if(this.presentation!=='explore')return;const p=this.point(x,y);this.handles.push({key,x:p[0],y:p[1]});this.ring(x,y,18/this.sx,18,color,3);this.dot(x,y,4,color);}
 source(phase){let sum=0,total=0;for(const s of this.part.descriptor.sources){sum+=component(s,phase*(s.ratio??1))*(s.amp??1);total+=s.amp??1;}return sum/Math.max(1,total);}
 filteredExact(phase){if(!this.p.filter)return this.source(phase);let sum=0,total=0;for(const s of this.part.descriptor.sources){const amp=s.amp??1;total+=amp;if(s.kind==='pulse')sum+=amp*(2*(s.duty??.5)-1);for(let k=1;k<=18;k++){const angle=2*Math.PI*k*phase*(s.ratio??1),a=s.kind==='saw'?-2*Math.sin(angle)/(Math.PI*k):4*Math.sin(Math.PI*k*(s.duty??.5))*Math.cos(angle-Math.PI*k*(s.duty??.5))/(Math.PI*k);sum+=amp*a*filterGain(hz(this.pitch)*(s.ratio??1)*k,this.p);}}return sum/Math.max(1,total);}
 table(p){const key=[this.part.descriptor.patch,p.cutoff,p.resonance,p.filter,this.pitch].join(':');let table=this.tables.get(key);if(!table){const current=this.p;this.p=p;const period=1/Math.min(...this.part.descriptor.sources.map(s=>s.ratio??1));table={period,values:new Float64Array(512)};for(let i=0;i<512;i++)table.values[i]=this.filteredExact(i/512*period);this.p=current;this.tables.set(key,table);while(this.tables.size>3)this.tables.delete(this.tables.keys().next().value);}return table;}
 filtered(phase){const table=this.filterTable,u=((phase/table.period)%1+1)%1*512,i=Math.floor(u),t=u-i;return table.values[i]*(1-t)+table.values[(i+1)%512]*t;}
 phase(x){return x/(180/Math.max(.5,Math.min(3,hz(this.pitch)/hz(48))))-(this.active&&!this.reducedMotion?this.clock:0)*.28;}
 body(x){let v=this.source(this.phase(x));if(x>=this.nodes.envelopeStart&&x<=this.nodes.envelopeEnd){const g=this.env,t=(x-this.nodes.envelopeStart)/600*g.total,p=this.p;v*=t<p.attack?t/p.attack:t<p.attack+p.decay?1-(1-p.sustain)*(t-p.attack)/p.decay:t<g.off?p.sustain:p.sustain*clamp(1-(t-g.off)/p.release);}else if(x>this.nodes.envelopeEnd)v=(x<this.nodes.filter?v:this.filtered(this.phase(x)))*this.level;
  if(x>=3200){const d=clipCurve(v,this.p.drive);v+=(d-v)*clamp((x-3200)/180);}
  return v;
 }
 packet(x){let y=450-this.body(x)*150*this.p.level;if(x>=4100){const wave=this.reading?.wave||[],u=clamp((x-4100)/700),observed=wave.length?wave[Math.min(wave.length-1,Math.floor(u*wave.length))]:0;y+=(450-observed*210*this.spec.observationGain-y)*clamp((x-4100)/100);}return y;}
 sources(){const p=this.p,sources=this.part.descriptor.sources,c=this.colors,dim=this.active?1:.3;
  sources.forEach((source,i)=>{const y=450+(i-(sources.length-1)/2)*210,color=i===0?c.signal:i===1?c.second:c.text,amp=(source.amp??1)*p.level;
   this.trace(0,970,x=>y-component(source,this.phase(x)*(source.ratio??1))*80*amp,color,5,dim);
   this.path([[970,y],[1050,y],[1140,450],[this.nodes.mix,450]],color,5,dim);
   if(this.details)this.text(source.name,95,y-90,color,36);
  });this.ring(this.nodes.mix,450,26,26,c.text);this.text('+',this.nodes.mix,462,c.text,36,'center');
  this.trace(1228,1600,x=>450-this.source(this.phase(x))*150*p.level,c.signal,5,dim);
  if(this.details){
   this.text('Preset harmonics',1240,165,c.dim,32);for(let k=1;k<=18;k++){let amp=0;for(const s of sources)amp+=(s.amp??1)*(s.kind==='saw'?1/k:Math.abs(Math.sin(Math.PI*k*(s.duty??.5)))/k);this.path([[1240+k*16,280],[1240+k*16,280-amp*80]],c.second,4,.65);}
   this.text(noteName(this.pitch),95,735,c.text);this.handle('level',this.nodes.mix,720,c.text);this.text('Level',this.nodes.mix,785,c.text,32,'center');
  }
 }
 envelopeGeometry(p=this.p){const n=this.note,held=n?.off==null,age=n?Math.max(0,this.clock-n.at):0,off=n?.off==null?Math.max(p.attack+p.decay+.4,age):n.off-n.at;
  const total=Math.max(1.2,off+p.release),x=t=>this.nodes.envelopeStart+clamp(t/total)*600,sy=450-p.sustain*200;
  return {held,age,off,total,x,top:[[this.nodes.envelopeStart,450],[x(p.attack),250],[x(p.attack+p.decay),sy],[x(off),sy]],release:[[x(off),sy],[this.nodes.envelopeEnd,450]]};
 }
 shaping(){const p=this.p,c=this.colors,g=this.envelopeGeometry(),dim=this.active?1:.3;
  this.trace(1600,this.nodes.envelopeStart,x=>450-this.source(this.phase(x))*150*p.level,c.signal,5,dim);
  this.path(g.top,c.shape,5,.8);this.path(g.top.map(([x,y])=>[x,900-y]),c.shape,5,.8);
  this.path(g.release,c.shape,5,g.held?.3:.8,g.held?[10,12]:[]);this.path(g.release.map(([x,y])=>[x,900-y]),c.shape,5,g.held?.3:.8,g.held?[10,12]:[]);
  this.trace(this.nodes.envelopeStart,this.nodes.envelopeEnd,x=>this.packet(x),c.signal,5,dim);
  this.trace(this.nodes.envelopeEnd,this.nodes.filter,x=>450-this.source(this.phase(x))*150*this.level*p.level,c.signal,5,dim);
  const opening=35+Math.log(p.cutoff/40)/Math.log(450)*150,q=clamp(p.resonance);this.ring(this.nodes.filter,450,28+q*25,opening,c.shape,5+q*4,1);this.ring(this.nodes.filter,450,42+q*25,opening+14,c.shape,3,.25+q*.5);
  this.trace(this.nodes.filter,3200,x=>450-this.filtered(this.phase(x))*150*this.level*p.level,c.signal,5,dim);
  if(this.changeState&&['cutoff','resonance','filter'].includes(this.changeState.key)){const current=this.p;this.p=this.changeState.before;const currentTable=this.filterTable;this.filterTable=this.table(this.p);this.trace(this.nodes.filter,3200,x=>450-this.filtered(this.phase(x))*150*this.level*p.level,c.text,3,.38,[8,10]);this.p=current;this.filterTable=currentTable;}
  if(this.changeState&&['attack','decay','sustain','release'].includes(this.changeState.key)){const old=this.envelopeGeometry(this.changeState.before);this.path(old.top.concat(old.release.slice(1)),c.text,3,.38,[8,10]);}

  if(this.details){
   this.text('Envelope',this.nodes.envelopeStart,145,c.shape);this.text('Filter',2570,145,c.shape);const items=[['attack','A',1760],['decay','D',1920],['sustain','S',2080],['release','R',2240]];for(const [key,name,x]of items){this.text(name,x,775,c.shape,36,'center');this.handle(key,x,710,c.shape);}
   this.handle('cutoff',this.nodes.filter,450-opening,c.shape);this.handle('resonance',this.nodes.filter+28+q*25,450,c.shape);
   this.text((p.cutoff/1000).toFixed(2)+' kHz',this.nodes.filter,750,c.text,36,'center');this.text(g.held?'Held':'Release',2010,205,c.dim,32,'center');
  }
 }
 effects(){const p=this.p,c=this.colors,dim=this.active?1:.3;
  this.trace(3200,3490,x=>this.packet(x),c.signal,5,dim);
  this.trace(3490,4100,x=>this.packet(x),c.signal,5,dim);
  if(p.chorus>.001)for(const side of [-1,1])this.trace(3490,3710,x=>450+side*22*p.chorus-this.filtered(this.phase(x)+side*.07*Math.sin(this.reducedMotion?0:this.clock))*140*this.level*p.level,c.text,4,p.chorus*.45*dim);
  for(let i=1;i<=5;i++){const amp=p.delay*.6*(p.feedback*.85)**(i-1),offset=i*(95+Math.min(1,p.time)*160);if(amp<.008)continue;const echo=this.note?envelope({...this.note,at:this.note.at+i*p.time,off:this.note.off==null?null:this.note.off+i*p.time},p,this.clock)*this.note.velocity:0;
   this.trace(this.nodes.delay+offset*.35,Math.min(4700,4100+offset),x=>450+i*45-this.filtered(this.phase(x-offset))*140*amp*(this.active?Math.max(.12,echo):.2),i%2?c.signal:c.text,4,dim*.75);}
  const wet=p.reverb,energy=clamp((20*Math.log10(Math.max(.000001,this.reading?.output??this.part.energy))+72)/48),n=this.spec.motion.reverbPoints;
  for(let i=0;i<n;i++){const u=(i+.5)/n,angle=i*2.3999632297,r=Math.sqrt(u),x=this.nodes.reverb+Math.cos(angle)*r*250,y=450+Math.sin(angle)*r*225;this.dot(x,y,i%7===0?3.2:2.5,i%5===0?c.text:c.signal,wet*(.2+.75*energy)*(1-u*.4));if(i%13===0)this.path([[4110,450],[x,y]],c.signal,3,wet*.12*energy);}
  const wave=this.reading?.wave||[],at=x=>wave.length?wave[Math.min(wave.length-1,Math.floor(clamp((x-4100)/700)*wave.length))]:0;
  this.trace(4100,this.nodes.out,x=>this.packet(x),c.signal,5,this.reading?.rms>0?1:.3);
  this.trace(this.nodes.out,4800,x=>this.part.muted?450:this.packet(x),this.part.muted?c.dim:c.signal,5);
  if(this.part.muted){this.path([[this.nodes.out,380],[this.nodes.out,520]],c.second,8);this.text('Muted',4700,720,c.second,32,'right');}
  if(this.details){
   for(const [key,label,x]of [['drive','Drive',this.nodes.drive],['chorus','Chorus',this.nodes.chorus],['delay','Delay',3820],['feedback','Feedback',4100],['reverb','Reverb',4430]]){this.text(label,x,180,c.text,32,'center');this.handle(key,x,240,c.text);}
   this.text('Native output ×8',4350,790,c.dim,32);this.text(this.reading&&(this.reading.available??true)?'RMS '+(20*Math.log10(Math.max(.000001,this.reading.rms))).toFixed(1)+' dBFS':'No observation',4350,835,c.dim,30);
  }
 }
 render(model,audio){const renderStart=performance.now();this.details=this.presentation==='explore'&&this.screen>=0;this.model=model;this.part=model.parts[model.selected];this.p=this.part.p;this.clock=model.now;this.changeState=this.part.change&&model.now-this.part.change.at<2.4?this.part.change:null;this.colors=this.spec.palette;this.note=this.part.notes.filter(n=>!n.stolen).slice().sort((a,b)=>b.at-a.at)[0];this.pitch=this.note?.pitch??this.part.descriptor.notes[0];this.filterTable=this.table(this.p);this.level=this.note?envelope(this.note,this.p,this.clock)*this.note.velocity:0;this.reading=audio.ready?audio.readings[model.selected]:null;this.active=(this.reading?.source??this.part.energy)>.00001||(this.reading?.output??0)>.00001;
  const width=this.layoutWidth||this.canvas.getBoundingClientRect().width;this.mobile=width<700;this.w=this.mobile?900:1600;this.h=this.mobile?1100:900;this.start=this.rangeOverride?.[0]??(this.screen<0?0:this.screen*1600);this.end=this.rangeOverride?.[1]??(this.screen<0?4800:this.start+1600);this.sx=this.w/(this.end-this.start);this.offsetY=this.mobile?70:0;this.env=this.envelopeGeometry();
  const dpr=this.pixelRatio||Math.min(devicePixelRatio||1,2),cw=Math.round(width*dpr),ch=Math.round(width*this.h/this.w*dpr);this.canvas.style.aspectRatio=this.w+'/'+this.h;if(this.canvas.width!==cw||this.canvas.height!==ch){this.canvas.width=cw;this.canvas.height=ch;}
  this.ctx.setTransform(cw/this.w,0,0,ch/this.h,0,0);this.ctx.fillStyle='#000';this.ctx.fillRect(0,0,this.w,this.h);this.handles=[];
  if(this.screen<=0)this.sources();if(this.screen===1||this.screen<0)this.shaping();if(this.screen===2||this.screen<0)this.effects();
  if(this.active&&!this.reducedMotion)for(let i=0;i<6;i++){const x=(this.clock*this.spec.motion.speed+i*this.spec.motion.spacing)%4800;if(x>=this.start&&x<this.end&&(!this.part.muted||x<this.nodes.out))this.dot(x,this.packet(x),4.5,this.colors.text,.9);}
  const labels=this.screen<0?[[0,'Sources'],[1600,'Shaping'],[3200,'Space']]:[[this.start,this.spec.stages[this.screen].name]];
  for(const [x,title]of labels)this.text(title,x+95,70,this.colors.text,36);
  if(this.changeState){const k=this.changeState.key,v=this.p[k],value=k==='cutoff'?(v/1000).toFixed(2)+' kHz':['attack','decay','release','time'].includes(k)?v.toFixed(2)+' s':Math.round(v*100)+'%';this.text(k+' · '+value,this.end-80,70,this.colors.text,32,'right');}
  if(this.details)this.text('Preset model · live note gate · observed output',this.start+80,this.h-65-this.offsetY,this.colors.dim,this.mobile?26:32);
  this.state={backend:'bass-journey',screen:this.screen,phase:this.clock*this.spec.motion.speed,entry:[this.start,450],exit:[this.end,450],entryWave:[this.start,this.packet(this.start)],exitWave:[this.end,this.packet(this.end)],note:this.pitch,gate:this.note?this.note.off==null?'held':'release':'idle',measured:!!this.reading&&(this.reading.available??true),handles:this.handles.length,points:nativeFinite(this.level),focus:this.changeState?.key||'',mode:this.presentation,renderMs:performance.now()-renderStart};
 }
}
function nativeFinite(v){return Number.isFinite(v)?v:0;}
