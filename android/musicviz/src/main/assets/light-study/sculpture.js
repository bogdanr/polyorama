import {C,clamp,hz,noteName,component,timbre,envelope} from './signal.js';
import {ROUTE,CONTROL,clipCurve,filterGain,echoTrain,envelopeGeometry,filteredSketch} from './causality.js';
// Canvas paths are resolution-independent vector constructions. Palette mirrors launcher/Design.
// Spectrum/meters use native AMY stems through browser analysers; other diagrams name their models.
const INK='#d9d9d9',DIM='#7d8589',FAINT='#242c30',LIME='#a6e86b',YELLOW='#d5ec45',TAU=Math.PI*2;
const mix=(a,b,t)=>a+(b-a)*t;
export class Diagram {
 constructor(canvas,screen,change,options={}){this.canvas=canvas;this.screen=screen;this.change=change;this.ctx=canvas.getContext('2d',{alpha:false});this.handles=[];this.drag=null;this.frames=0;
  const locate=e=>{const r=canvas.getBoundingClientRect();return [(e.clientX-r.left)/r.width*this.w,(e.clientY-r.top)/r.height*this.h];};
  canvas.addEventListener('pointerdown',e=>{const [x,y]=locate(e);const h=this.handles.find(h=>x>=h.x-25&&x<=h.x+h.w+25&&y>=h.y-25&&y<=h.y+h.h+25);if(!h)return;this.drag={...h,origin:{x,y}};canvas.setPointerCapture(e.pointerId);e.preventDefault();});
  canvas.addEventListener('pointermove',e=>{if(!this.drag)return;const [x,y]=locate(e);this.drag.move(x,y,this.drag.origin);e.preventDefault();});
  canvas.addEventListener('touchstart',e=>{const touch=e.touches[0];if(!touch)return;const [x,y]=locate(touch);if(this.handles.some(h=>x>=h.x-25&&x<=h.x+h.w+25&&y>=h.y-25&&y<=h.y+h.h+25))e.preventDefault();},{passive:false});
  canvas.addEventListener('touchmove',e=>{if(this.drag)e.preventDefault();},{passive:false});
  for(const event of ['pointerup','pointercancel','lostpointercapture'])canvas.addEventListener(event,()=>this.drag=null);
 }
 text(s,x,y,size=18,color=DIM,align='left'){if(this.presentation==='spectacle'&&(size<20||color===DIM))return;if(this.wallMode){if(size<18)return;size=Math.max(46,size);s=({'Source harmonic structure':'Harmonics','Oscillator components':'Oscillators','Volume envelope':'Envelope','Track output':'Output'})[s]||s;s=this.translate?this.translate(s):s;if(this.drawLabel){this.drawLabel(s,x,y,size,color,align);return;}}const c=this.ctx;c.fillStyle=color;c.font=`${size*(this.mobile?1.18:1)}px ui-monospace, SFMono-Regular, Consolas, monospace`;c.textAlign=align;c.fillText(s,x,y);}
 line(points,color=INK,width=3,alpha=1,dash=[]){const c=this.ctx;if(this.wallMode)width=Math.max(6,width);c.save();c.globalAlpha=alpha;c.strokeStyle=color;c.lineWidth=width;c.lineJoin='round';c.lineCap='round';c.setLineDash(dash);c.beginPath();for(let i=0;i<points.length;i++){const p=points[i];if(i)c.lineTo(...p);else c.moveTo(...p);}c.stroke();c.restore();}
 circle(x,y,r,color=INK,fill=false,width=2){if(this.wallMode)width=Math.max(6,width);const c=this.ctx;c.beginPath();c.arc(x,y,r,0,TAU);c.lineWidth=width;c.strokeStyle=color;c.fillStyle=color;fill?c.fill():c.stroke();}
 grid(x,y,w,h,step=30){if(this.presentation==='spectacle')return;const c=this.ctx;c.fillStyle=FAINT;for(let a=x;a<=x+w;a+=step)for(let b=y;b<=y+h;b+=step)c.fillRect(a,b,1.6,1.6);}
 section(label,x,y,w,detail=''){this.text(label,x,y,20,INK);if(this.presentation!=='spectacle')this.line([[x,y+18],[x+w,y+18]],FAINT,1);if(detail&&this.presentation!=='spectacle')this.text(detail,x,y+48,14,DIM);}
 trace(fn,x,y,w,amp,color,alpha=1,width=3){const pts=[];for(let i=0;i<=500;i++)pts.push([x+i/500*w,y-fn(i/500)*amp]);this.line(pts,color,width,alpha);}
 handle(x,y,key,move,color=INK){this.circle(x,y,12,color);this.circle(x,y,4,color,true);this.handles.push({x:x-8,y:y-8,w:16,h:16,key,move:(xx,yy,origin)=>move(x+xx-origin.x,y+yy-origin.y)});}
 render(model,audio){const r=this.layoutWidth?{width:this.layoutWidth}:this.canvas.getBoundingClientRect();this.mobile=r.width<700&&!document.body.classList.contains('panoramic');this.w=this.mobile?900:1600;this.h=this.mobile?(this.screen===2?2240:this.screen===1?1780:model.selected===3?1310:1480):1000;this.canvas.style.aspectRatio=`${this.w}/${this.h}`;
  const dpr=this.pixelRatio||Math.min(devicePixelRatio||1,2),cw=Math.round(r.width*dpr),ch=Math.round(r.width*this.h/this.w*dpr);if(this.canvas.width!==cw||this.canvas.height!==ch){this.canvas.width=cw;this.canvas.height=ch;}
  this.ctx.setTransform(cw/this.w,0,0,ch/this.h,0,0);this.ctx.fillStyle='#000';this.ctx.fillRect(0,0,this.w,this.h);this.handles=[];
  this.model=model;this.part=model.parts[model.selected];this.p=this.part.p;this.reading=audio.ready?audio.readings[model.selected]:null;this.audio=audio;
  this.active=this.part.change&&model.now-this.part.change.at<5?this.part.change:null;
  if(this.screen===0)this.sources();if(this.screen===1)this.shaping();if(this.screen===2)this.effects();this.flow();this.frames++;
 }
 sources(){if(this.part.descriptor.kind==='observed'){this.observedSources();return;}const d=this.part.descriptor,m=this.model,live=this.part.notes.filter(n=>!n.stolen&&envelope(n,this.p,m.now)>.001).slice(0,this.wallMode?3:32),notes=live.length?live.map(n=>n.pitch):d.notes,rows=d.kind==='sample'?d.sources:m.selected===2?notes.map(n=>({name:noteName(n),pitch:n,kind:'voice'})):d.sources;
  const x=50,w=this.mobile?690:790,end=x+w,ys=rows.map((_,i)=>200+i*185);
  this.section(d.kind==='sample'?'Recorded hits':m.selected===2?'Voices in the chord':'Oscillator components',x,48,w,d.kind==='sample'?'AMY PCM ROM · original sample profiles':m.selected===2?`${d.sources.length} active oscillator component per voice`:'Pinned preset structure · cycles expanded for reading');
  rows.forEach((s,i)=>{const y=ys[i],color=d.kind==='sample'||s.kind==='voice'?C[i%3]:s.osc===4?C[2]:s.kind==='saw'?C[1]:C[0],hit=this.part.hits.filter(h=>h.pitch===s.pitch).at(-1),active=d.kind==='sample'?hit&&m.now-hit.at<s.sample.seconds:live.length>0;
   this.text(s.name,x,y-45,22,color);this.line([[x,y+25],[end,y+25]],FAINT,1);
   if(d.kind==='sample'){
    const sample=s.sample,c=this.ctx;c.save();c.fillStyle=color;c.globalAlpha=.24;c.beginPath();sample.high.forEach((v,j)=>{const px=x+j/255*w,py=y+25-v*60;j?c.lineTo(px,py):c.moveTo(px,py);});for(let j=255;j>=0;j--)c.lineTo(x+j/255*w,y+25-sample.low[j]*60);c.closePath();c.fill();c.restore();
    this.line(sample.high.map((v,j)=>[x+j/255*w,y+25-v*60]),color,2,active?1:.55);
    if(active){const at=clamp((m.now-hit.at)/sample.seconds);this.line([[x+at*w,y-40],[x+at*w,y+85]],INK,2);}
    this.text(`${Math.round(sample.seconds*1000)} ms  ·  sample ${sample.id??[1,2,6][i]}`,end,y+112,14,DIM,'right');
   }else{
    const pitch=s.kind==='voice'?s.pitch:(live.at(-1)?.pitch??d.notes[0]),ratio=s.ratio??1,cycles=3.2*hz(pitch)/hz(d.notes[0])*ratio,phase=m.now*.35;
    const fn=u=>s.kind==='voice'?timbre(d,u*cycles-phase):component(s,u*cycles-phase);
    if(this.active?.key==='level')this.trace(fn,x,y+25,w,68*(s.amp??1)*this.active.before.level*.7,DIM,.7,2);
    this.trace(fn,x,y+25,w,68*(s.amp??1)*this.p.level*.7,color,active?1:.85,3.6);
    this.text(s.kind==='voice'?`${(hz(pitch)*Math.min(...d.sources.map(s=>s.ratio??1))).toFixed(1)} Hz · ${d.sources.map(s=>s.name).join(' + ')}`:`${Math.round(s.amp*100)}% · ${ratio===.5?'−1 octave':noteName(pitch)}`,end,y+112,14,DIM,'right');
   }
  });
  const nodeX=this.mobile?805:970,nodeY=this.mobile?360:420;
  rows.forEach((s,i)=>{const y=ys[i]+25;const pts=[];for(let j=0;j<=60;j++){const t=j/60,k=t*t*(3-2*t);pts.push([mix(end+14,nodeX-28,t),mix(y,nodeY,k)]);}const color=d.kind==='sample'||s.kind==='voice'?C[i%3]:s.osc===4?C[2]:s.kind==='saw'?C[1]:C[0];this.line(pts,color,2.5,.8);
   const energy=this.reading?this.reading.source:this.part.energy*this.p.level;if(energy>.001)for(let n=0;n<3;n++){const t=(m.now*.7+i*.13+n/3)%1,p=pts[Math.min(60,Math.floor(t*60))];this.circle(p[0],p[1],4,color,true);}});
  this.circle(nodeX,nodeY,26,INK);this.text('+',nodeX,nodeY+8,28,INK,'center');this.text('Mix',nodeX,nodeY+53,16,DIM,'center');
  const sx=this.mobile?50:1070,sy=this.mobile?(m.selected===3?610:790):48,sw=this.mobile?800:480,sh=this.mobile?370:590;
  this.section(d.kind==='sample'?'Mixed hits':'Source harmonic structure',sx,sy,sw,d.kind==='sample'?'ROM sample mix model · last 500 ms':'Preset model · before envelope / filter / effects');this.grid(sx,sy+85,sw,sh,30);
  const baseline=sy+85+sh/2;if(!this.mobile)this.line([[nodeX+28,nodeY],[sx,nodeY]],C[0],3);this.line([[sx,baseline],[sx+sw,baseline]],FAINT,1);
  if(d.kind!=='sample'){
   const visualNotes=m.selected===2?notes:[d.notes[0]];
   visualNotes.forEach((pitch,j)=>{for(const source of d.sources)for(let k=1;k<=24;k++){
    const value=source.amp*(source.kind==='saw'?1/k:Math.abs(Math.sin(Math.PI*k*(source.duty??.5)))/k),f=hz(pitch)*(source.ratio??1)*k;
    if(f<20||f>20000)continue;
    const xx=sx+clamp(Math.log(f/20)/Math.log(1000))*sw,color=m.selected===2?C[j%3]:source.osc===4?C[2]:source.kind==='saw'?C[1]:C[0];
    this.line([[xx,baseline+Math.min(1,value)*sh*.36*this.p.level*.7],[xx,baseline-Math.min(1,value)*sh*.36*this.p.level*.7]],color,3);
   }});
  }else {
   this.trace(u=>{const at=m.now-.5+u*.5;let value=0;for(const hit of this.part.hits){const sample=d.sources.find(s=>s.pitch===hit.pitch)?.sample;if(!sample)continue;const age=at-hit.at,index=Math.floor(age/sample.seconds*sample.points.length);if(index>=0&&index<sample.points.length)value+=sample.points[index]*hit.velocity*this.p.level*.7;}return value;},sx,baseline,sw,sh*.44,C[0],1,3);
  }
  this.text(d.kind==='sample'?'−500 ms':'20 Hz',sx,baseline+sh/2+34,14);this.text(d.kind==='sample'?'Now':'20 kHz',sx+sw,baseline+sh/2+34,14,DIM,'right');
  this.text(`Level ${Math.round(this.p.level*100)}% · source height`,nodeX,nodeY+92,14,this.active?.key==='level'?INK:DIM,'center');


 }
 fmSources(){
  const fm=this.part.descriptor.fm,depth=fm.nodes.map(()=>0);for(const [a,b]of fm.edges)depth[b]=Math.max(depth[b],depth[a]+1);
  const max=Math.max(...depth,1),groups={};depth.forEach((d,i)=>(groups[d]||(groups[d]=[])).push(i));const points=fm.nodes.map((n,i)=>[90+depth[i]/max*(this.mobile?700:800),200+(groups[depth[i]].indexOf(i)+.5)/groups[depth[i]].length*460]);
  this.section('FM operators',50,60,this.w-100,'AMY algorithm '+fm.algorithm);
  for(const [a,b]of fm.edges)this.line([points[a],points[b]],C[0],4,.8);
  for(const [a,b]of fm.feedback){const [x,y]=points[a],[xx,yy]=points[b];this.line([[x,y-48],[x,y-85],[xx+65,y-85],[xx+65,yy],[xx+45,yy]],C[1],3,.8);}
  for(const i of fm.carriers)this.line([points[i],[this.mobile?800:1050,this.mobile?800:440]],INK,3,.75);
  fm.nodes.forEach((n,i)=>{const [x,y]=points[i];const count=groups[depth[i]].length,r=Math.min(48,460/count/2-6);this.circle(x,y,r,fm.carriers.includes(i)?INK:C[0]);this.text(n.label,x,y+14,28,INK,'center');if(count<=3)this.text('×'+n.ratio.toFixed(2),x,y+100,20,DIM,'center');});
  const wave=this.reading?.sourceWave||[],peak=Math.max(.02,...wave.map(Math.abs));
  if(wave.length)this.trace(u=>wave[Math.min(wave.length-1,Math.floor(u*wave.length))]/peak,this.mobile?50:1100,this.mobile?960:440,this.mobile?800:450,120,INK,1,4);
 }
 fmEnvelopes(){
  const fm=this.part.descriptor.fm;this.section('Preset dynamics',50,60,this.w-100,'Patch-authored breakpoints');
  fm.nodes.forEach((node,i)=>{const x=this.mobile?80:i%2?880:80,y=180+(this.mobile?i:Math.floor(i/2))*210,w=this.mobile?740:600,h=110,env=node.envelope;let total=0;for(let j=0;j<env.length;j+=2)total+=env[j];let t=0;const points=[[x,y+h]];
   for(let j=0;j<env.length;j+=2){t+=env[j];points.push([x+t/Math.max(1,total)*w,y+h-clamp(env[j+1])*h]);}
   this.text('Op '+node.label,x,y-25,22,i%2?C[1]:C[0]);this.line(points,i%2?C[1]:C[0],4);
  });
 }
 observedSources(){if(this.part.descriptor.fm){this.fmSources();return;}
  const d=this.part.descriptor;this.section(d.title,50,70,this.w-100,d.family||'Native voice');
  this.text('Combined voice',50,180,28,INK);
  const wave=this.reading?.sourceWave||d.wave||[],peak=Math.max(.02,...wave.map(Math.abs));
  if(wave.length)this.trace(u=>wave[Math.min(wave.length-1,Math.floor(u*wave.length))]/peak,50,440,this.w-100,160,C[0],1,4);
  else this.line([[50,440],[this.w-50,440]],C[0],3,.4);
  this.text('Native signal',50,750,22,INK);
 }
 observedShaping(){if(this.part.descriptor.fm){this.fmEnvelopes();return;}
  this.section('Preset dynamics',50,70,this.w-100,this.part.descriptor.family||'Patch-authored envelopes');
  this.text('Native signal',50,180,28,INK);
  const wave=this.reading?.sourceWave||[],peak=Math.max(.02,...wave.map(Math.abs));
  if(wave.length)this.trace(u=>wave[Math.min(wave.length-1,Math.floor(u*wave.length))]/peak,50,430,this.w-100,160,LIME,1,4);
  this.text('Patch-authored envelopes',50,740,24,INK);
 }
 shaping(){if(this.part.descriptor.kind==='observed'&&!this.part.descriptor.supportsEnvelope){this.observedShaping();return;}const p=this.p,x=this.mobile?50:900,w=this.mobile?800:650,y=this.mobile?850:50,h=535;
  this.section('Filter',x,y,w,p.filter?`${this.model.selected===0?'12':'24'} dB/oct · response model`:'Bypassed · original sample passes through');this.grid(x,y+100,w,h);
  const fx=v=>x+clamp(Math.log(v/40)/Math.log(500))*w,fy=g=>y+170-clamp(Math.log10(Math.max(.0001,g))*20,-60,12)/60*h*.72;
  const response=f=>filterGain(f,p,this.model.selected===0);
  const points=Array.from({length:360},(_,i)=>{const f=40*500**(i/359);return [fx(f),fy(response(f))];});this.line(points,YELLOW,4);
  if(this.active&&['cutoff','resonance','filter'].includes(this.active.key))this.line(Array.from({length:360},(_,i)=>{const f=40*500**(i/359);return [fx(f),fy(filterGain(f,this.active.before,this.model.selected===0))];}),DIM,2,.7,[6,8]);
  if(!p.filter)this.line(Array.from({length:360},(_,i)=>{const f=40*500**(i/359);return [fx(f),fy(filterGain(f,{...p,filter:true},this.model.selected===0))];}),YELLOW,2,.3,[4,8]);
  const cx=fx(p.cutoff),cy=fy(response(p.cutoff));if(p.filter){this.line([[cx,cy+20],[cx,y+h+90]],YELLOW,1,.35,[5,8]);this.circle(cx,cy,20+p.resonance*12,YELLOW);}
  const initialResonance=p.resonance;this.handle(cx,cy,'cutoff',(xx,yy)=>{this.change('cutoff',40*500**clamp((xx-x)/w));this.change('resonance',clamp(initialResonance+(cy-yy)/210));},YELLOW);
  this.text(`${p.cutoff>=1000?(p.cutoff/1000).toFixed(2)+' kHz':Math.round(p.cutoff)+' Hz'}`,cx,Math.max(y+90,cy-40),21,YELLOW,'center');
  this.text('40 Hz',x,y+h+130,16);this.text('20 kHz',x+w,y+h+130,16,DIM,'right');
  if(this.part.descriptor.kind!=='sample'){
   const pitch=this.part.notes.filter(n=>!n.stolen).at(-1)?.pitch??this.part.descriptor.notes[0];
   this.trace(u=>timbre(this.part.descriptor,u*3),x,y+565,w,32,DIM,.7,2);
   this.trace(u=>this.part.descriptor.kind==='observed'&&this.reading?.filterWave?.length?this.reading.filterWave[Math.min(63,Math.floor(u*64))]/Math.max(.02,...this.reading.filterWave.map(Math.abs)):filteredSketch(this.part.descriptor,u*3,hz(pitch),p),x,y+565,w,32,YELLOW,1,3);
  }
  if(this.reading){const a=this.reading.source,b=this.reading.filtered;this.text(`Before ${a.toFixed(4)} RMS  →  after ${b.toFixed(4)} RMS`,x,y+h+174,16,INK);}
  const ex=50,ey=50,ew=this.mobile?800:740,eh=this.mobile?300:420,base=ey+eh+155,top=ey+140;
  const drum=this.model.selected===0;
  this.section(drum?'Hit dynamics':'Volume envelope',ex,ey,ew,drum?(p.shape?'Attack / decay applied to each recorded hit':'Kick profile · recorded dynamics · shape disabled'):'Live gate · sustain lasts until the note is released');
  this.grid(ex,ey+95,ew,eh+70);
  if(drum&&!p.shape){const sample=this.part.descriptor.sources[0].sample;this.trace(u=>sample.high[Math.min(255,Math.floor(u*255))],ex,base-eh*.4,ew,eh*.42,C[0],.8);this.text('Edit Attack or Decay to shape each hit',ex,base+62,18,INK);return;}
  const geometry=envelopeGeometry(p,drum),{hold,total,scale}=geometry,span=t=>ex+t/scale*ew;
  const ax=span(p.attack),dx=span(p.attack+p.decay),sx=span(p.attack+p.decay+hold),sustain=drum?0:p.sustain,sy=base-(base-top)*sustain;
  const polygon=[[ex,base],[ax,top],[dx,sy],[sx,sy],[span(total),base]],c=this.ctx;
  c.save();c.beginPath();polygon.forEach((v,i)=>i?c.lineTo(...v):c.moveTo(...v));c.closePath();c.clip();c.fillStyle=LIME;c.globalAlpha=.07;c.fillRect(ex,top,ew,base-top);c.globalAlpha=1;
  c.restore();
  const d=this.part.descriptor;
  this.trace(u=>{const t=u*scale,level=t<p.attack?t/p.attack:t<p.attack+p.decay?mix(1,sustain,(t-p.attack)/p.decay):t<p.attack+p.decay+hold?sustain:sustain*clamp(1-(t-p.attack-p.decay-hold)/p.release);
   if(d.kind==='sample'){const sample=d.sources[0].sample,at=Math.floor(t/sample.seconds*sample.points.length);return at<sample.points.length?sample.points[at]*level:0;}
   return timbre(d,u*12)*level;
  },ex,base+80,ew,48,INK,.8,2.5);
  if(this.active&&['attack','decay','sustain','release'].includes(this.active.key)){
   const b=this.active.before,bg=envelopeGeometry(b,drum),bs=drum?0:b.sustain;
   this.line([[ex,base],[span(b.attack),top],[span(b.attack+b.decay),base-(base-top)*bs],[span(bg.sustain),base-(base-top)*bs],[span(bg.total),base]],DIM,2,.7,[6,8]);
  }
  this.line(polygon,LIME,4);[[ax,'A',p.attack],[dx,'D',p.decay],...(!drum?[[sx,'S',p.sustain],[span(total),'R',p.release]]:[])].forEach(([xx,label,v])=>{this.line([[xx,ey+105],[xx,base]],FAINT,1,1,[5,8]);this.text(label,xx,ey+90,24,label==='S'?C[1]:LIME,'center');});
  this.handle(ax,top,'attack',xx=>this.change('attack',clamp((xx-ex)/ew*scale,.005,2)),LIME);
  this.handle(dx,sy,'decay',xx=>this.change('decay',clamp((xx-ex)/ew*scale-p.attack,.01,2)),LIME);
  if(!drum)this.handle(sx,sy,'sustain',(xx,yy)=>this.change('sustain',clamp((base-yy)/(base-top))),C[1]);
  if(!drum)this.handle(span(total),base,'release',xx=>this.change('release',clamp((xx-sx)/ew*scale,.01,3)),C[1]);
  const note=this.part.notes.filter(n=>!n.stolen).at(-1);
  if(note){const age=this.model.now-note.at,level=drum?envelope({...note,off:null},{...p,sustain:0},this.model.now):envelope(note,p,this.model.now);const phase=level<.001?'Idle':!drum&&note.off!=null?'Release':age<p.attack?'Attack':age<p.attack+p.decay?'Decay':'Sustain';this.text(`Gate: ${phase} · ${Math.round(level*100)}%`,ex+ew,base+30,12,INK,'right');}
  this.text('Applied to the source',ex,base+30,12);this.text(`Time → ${scale}s window · held segment illustrated at 1s`,ex,base+155,14);this.text(drum?`${Math.round(p.attack*1000)} ms / ${Math.round(p.decay*1000)} ms`:`A ${p.attack.toFixed(2)}s  D ${p.decay.toFixed(2)}s  S ${Math.round(p.sustain*100)}%  R ${p.release.toFixed(2)}s`,ex,base+190,16,INK);
 }
 effects(){
  const p=this.p,d=this.part.descriptor,pitch=this.part.notes.filter(n=>!n.stolen).at(-1)?.pitch??d.notes[0];
  const input=u=>d.kind==='observed'?timbre(d,u)*p.level*.7:d.kind==='sample'?(d.sources[0].sample.points[Math.min(511,Math.floor(clamp(u)*511))]||0)*p.level*.7:filteredSketch(d,u*3,hz(pitch),p)*p.level*.7*p.sustain;
  const dx=50,dy=50,dw=this.mobile?370:215,base=dy+180;
  this.section('Drive',dx,dy,dw,p.drive?`Pre-gain ×${(1+12*p.drive).toFixed(1)}`:'Bypassed');
  this.trace(input,dx,base,dw,95,DIM,.7,2);
  if(this.active?.key==='drive')this.trace(u=>clipCurve(input(u),this.active.before.drive),dx,base,dw,95,DIM,.65,2);
  this.trace(u=>clipCurve(input(u),p.drive),dx,base,dw,95,C[1],1,3);
  this.text('Input grey → output amber',dx,dy+282,12);
  const cx=this.mobile?480:305,cw=this.mobile?370:215,wet=p.chorus*.5;
  this.section('Chorus',cx,dy,cw,p.chorus?`Copy level ${Math.round(wet*100)}%`:'Bypassed');
  this.trace(input,cx,base,cw,95,INK,.7,2);
  const shift=(20+10*Math.sin(this.model.now*Math.PI))/48000*hz(pitch)*24;
  if(p.chorus>0){
   this.trace(u=>input(clamp(u+shift/3)),cx,base-22*p.chorus,cw,95*wet,C[0],1,2.5);
   this.trace(u=>input(clamp(u-shift/3)),cx,base+22*p.chorus,cw,95*wet,C[0],.65,2.5);
  }
  this.text('Moving offsets expanded ×24',cx,dy+282,12);
  const x=50,y=this.mobile?440:390,w=this.mobile?800:470,h=this.mobile?310:240,windowSeconds=2;
  const preview=p.delay===0,train=echoTrain({...p,delay:preview?.65:p.delay},windowSeconds),yb=y+h*.55;
  this.section('Delay',x,y,w,preview?'Bypassed · grey repetitions are a timing preview':`${Math.round(p.time*1000)} ms · feedback ${Math.round(p.feedback*100)}%`);
  let inputPeak=0;for(let i=0;i<256;i++)inputPeak=Math.max(inputPeak,Math.abs(input(i/255)));const normalized=u=>inputPeak>.00001?input(u)/inputPeak:0;
  const drawTrain=(echoes,ghost=false)=>{for(const e of echoes){if(e.amp<.012)continue;const xx=x+e.time/windowSeconds*w,ww=.17/windowSeconds*w;if(xx+ww>x+w)continue;
   this.trace(u=>normalized(u)*Math.sin(Math.PI*u),xx,yb,ww,100*e.amp,e.dry?INK:ghost||preview?DIM:C[0],ghost?.35:e.dry?.9:preview?.4:1,ghost?1.5:2.5);
   if(!e.dry)this.circle(xx+ww/2,yb+60,3,ghost||preview?DIM:C[0],true);
  }};
  if(this.active&&['delay','time','feedback'].includes(this.active.key))drawTrain(echoTrain({...this.active.before,delay:this.active.before.delay},windowSeconds),true);
  drawTrain(train);
  this.line([[x,yb+72],[x+w,yb+72]],FAINT,1);
  for(let i=0;i<=4;i++){const xx=x+i/4*w;this.line([[xx,yb+69],[xx,yb+80]],DIM,1);this.text(`${i/4*windowSeconds}s`,xx,yb+105,13,DIM,i===4?'right':'left');}
  for(const note of this.part.notes.slice(-4)){const age=this.model.now-note.at;if(age>=0&&age<windowSeconds){const xx=x+age/windowSeconds*w;this.line([[xx,yb+66],[xx,yb+78]],INK,3);}}
  this.text('Timing model · input normalized · ticks follow notes',x,y+h+78,12);
  const initialTime=p.time;this.handles.push({x,y:y+85,w,h:h-40,key:'time',move:(xx,yy,origin)=>this.change('time',clamp(initialTime+(xx-origin.x)/w*windowSeconds,.05,.8))});
  const rx=this.mobile?50:590,ry=this.mobile?1000:50,rw=this.mobile?800:470,rh=this.mobile?350:550;
  this.section('Reverb',rx,ry,rw,p.reverb?`Wet ${Math.round(p.reverb*.5*100)}% · room unchanged`:'Bypassed');
  this.grid(rx,ry+100,rw,rh,30);
  const measured=this.reading?clamp(this.reading.output*25):clamp(this.part.energy),cy=ry+rh*.66;
  if(p.reverb>0){const c=this.ctx;for(let i=0;i<1400;i++){const u=(i%50)/49,v=Math.floor(i/50)/27,depth=((i*.56984)%1)-.5,edge=Math.sin(u*Math.PI),angle=v*TAU+u*4+this.model.now*.18;
   const xx=rx+u*rw*.94+depth*rw*.06,yy=cy+Math.sin(angle)*rh*.34*(.25+.75*edge)+depth*rh*.12;
   c.globalAlpha=(.1+Math.sqrt(measured))*p.reverb*(.5+.5*Math.abs(Math.cos(angle)));c.fillStyle=i%5?C[0]:INK;c.fillRect(xx,yy,i%9?2:3,i%9?2:3);}c.globalAlpha=1;
  }
  this.line([[rx,ry+rh+70],[rx+rw,ry+rh+70]],FAINT,2);
  this.line([[rx,ry+rh+70],[rx+rw*p.reverb*.5,ry+rh+70]],C[0],5);
  this.text('Reflections become stronger; the room stays fixed',rx,ry+rh+110,12);
  this.text('Diffusion model · actual output energy when running',rx,ry+rh+145,12);
  const ox=this.mobile?50:1130,oy=this.mobile?1590:50,ow=this.mobile?800:420,oh=this.mobile?330:450;
  this.section('Track output',ox,oy,ow,this.reading?'Measured AMY output · display zoom ±0.08':'Play to measure the real output');
  const reading=this.reading,wave=reading?.wave,centre=oy+oh*.65;
  if(wave)this.trace(u=>clamp(wave[Math.min(wave.length-1,Math.floor(u*wave.length))]/.08,-1,1),ox,centre,ow-100,oh*.30,C[0],1,3);
  else this.line([[ox,centre],[ox+ow-100,centre]],C[0],3,.4);
  const db=reading?20*Math.log10(Math.max(1e-8,reading.native?reading.rms:reading.peak)):-100,mixDb=this.audio.ready?20*Math.log10(Math.max(1e-8,this.audio.masterPeak||0)):-100,mx=ox+ow-65,by=oy+100,mh=oh;
  this.text('Track',mx+5,by-18,11,DIM,'center');if(!reading?.native)this.text('Mix',mx+47,by-18,11,DIM,'center');
  for(let i=0;i<24;i++){const color=i>=22?C[1]:i>=19?YELLOW:C[0],yy=by+mh-i*mh/24;this.ctx.fillStyle=db>=-60+i*60/24?color:FAINT;this.ctx.fillRect(mx-8,yy,24,mh/24-4);this.ctx.fillStyle=mixDb>=-60+i*60/24?color:FAINT;if(!reading?.native)this.ctx.fillRect(mx+34,yy,24,mh/24-4);}
  const fft=reading?.fft,fy=oy+oh+155,fh=100;
  this.text(reading?.native?'Native output · 64-point trace':'Measured spectrum · after effects',ox,fy-125,12);
  if(fft)for(let k=0;k<45;k++){const low=20*1000**(k/45),high=20*1000**((k+1)/45),a=Math.max(1,Math.floor(low/48000*wave.length)),b=Math.min(fft.length-1,Math.ceil(high/48000*wave.length));let v=-100;for(let j=a;j<=b;j++)v=Math.max(v,fft[j]);const xx=ox+k/45*(ow-100);this.line([[xx,fy],[xx,fy-clamp((v+85)/79)*fh]],C[0],3);}
  this.text(reading?`${db<-90?'−∞':db.toFixed(1)} dBFS`:'— dBFS',ox,fy+50,18,INK);
  this.text(reading&&(!reading.native&&(reading.peak>=1||(this.audio.masterPeak||0)>=1))?'Clip':reading?.native?'Native RMS · no peak or FFT inferred':'Track pre-mute · Mix post-mute',ox,fy+84,12,DIM);
 }
 flow(){
  const [start,end]=[[0,2],[2,4],[4,8]][this.screen],x=50,w=this.w-100,y=this.h-92;
  const stageX=i=>x+(i-start)/(end-start)*w,focus=this.active&&CONTROL[this.active.key]?.stage;
  const available=this.reading?clamp((this.screen===2?this.reading.output*20:this.reading.source)*2):clamp(this.part.energy);
  this.text(this.screen===0?'Source signal':this.screen===1?'Signal A →':'Signal B →',x,y-58,14,C[0]);
  this.text(this.screen===0?'Signal A →':this.screen===1?'Signal B →':this.part.muted?'Track muted':'Track → mix',x+w,y-58,14,C[0],'right');
  const bypass=i=>i===2?this.model.selected===0&&!this.p.shape:i===3?!this.p.filter:i===4?this.p.drive===0:i===5?this.p.chorus===0:i===6?this.p.delay===0:i===7?this.p.reverb===0:false;
  if(this.screen>0)this.line([[0,y],[x,y]],C[0],2,.45);if(this.screen<2)this.line([[x+w,y],[this.w,y]],C[0],2,.45);
  for(let i=start;i<end;i++)this.line([[stageX(i),y],[stageX(i+1),y]],ROUTE[i].color,available>.001?3:1.5,available>.001?.25+.6*Math.sqrt(available):.3,bypass(i)?[5,7]:[]);
  if(available>.001){this.ctx.save();this.ctx.globalAlpha=.3+.7*Math.sqrt(available);for(let j=0;j<20;j++){const q=(this.model.now*.7+j*8/20)%8;if(q>=start&&q<end&&!(this.screen===2&&this.part.muted&&q>7.85))this.circle(stageX(q),y,4.5,ROUTE[Math.floor(q)].color,true);}this.ctx.restore();}
  for(let i=start;i<=end;i++){const color=focus===i?INK:ROUTE[i].color;this.circle(stageX(i),y,focus===i?9:5,color,true);if(!this.mobile||!this.wallMode)this.text(i===8&&this.part.muted?'Out · muted':i===2&&this.model.selected===0?'Hit shape':ROUTE[i].name,stageX(i),y+34,this.wallMode?20:15,color,i===start?'left':i===end?'right':'center');if(bypass(i))this.text('bypass',stageX(i),y-20,11,DIM,i===start?'left':i===end?'right':'center');}
  if(this.screen===2&&this.part.muted){this.line([[x+w-14,y-12],[x+w+10,y+12]],C[1],3);this.line([[x+w-14,y+12],[x+w+10,y-12]],C[1],3);}
  this.text('Signal path · motion slowed for clarity',x,this.h-13,12,DIM);
  this.flowState={start,end,muted:this.part.muted,phase:(this.model.now*.7)%8,energy:available,focus,bypassed:ROUTE.map((_,i)=>bypass(i)),order:ROUTE.map(s=>s.name)};
 }

}
