// Parameter/voice state for the four real AMY instrument roles. No audio synthesis here.
export const C=['#3fd8e8','#ffb54a','#d9d9d9','#a6e86b'];
export const clamp=(v,a=0,b=1)=>Math.max(a,Math.min(b,v));
export const noteName=n=>['C','C♯','D','D♯','E','F','F♯','G','G♯','A','A♯','B'][n%12]+(Math.floor(n/12)-1);
export const hz=n=>440*2**((n-69)/12);
export const defaults=i=>({cutoff:i===1?1400:4600,resonance:.15,attack:i===2?.03:.008,decay:.25,sustain:i===3?.45:.65,release:i===2?.7:.22,delay:0,feedback:.3,time:.272727,reverb:.12,chorus:0,drive:0,level:.65,shape:false,filter:i!==0});
export function envelope(n,p,now){
 const held=t=>t<p.attack?clamp(t/p.attack):t<p.attack+p.decay?1-(1-p.sustain)*(t-p.attack)/p.decay:p.sustain;
 const age=now-n.at;if(age<0)return 0;
 return n.off==null?held(age):held(n.off-n.at)*clamp(1-(now-n.off)/p.release);
}
export class Atlas {
 constructor(catalog){this.catalog=catalog;this.parts=catalog.tracks.map((d,i)=>({descriptor:d,p:defaults(i),notes:[],hits:[],muted:false}));this.selected=1;this.screen=0;this.running=false;this.bpm=110;this.step=-1;this.started=0;this.now=0;this.serial=0;this.pending=[];this.events=[];this.fixed=null;}
 emit(part,pitch,on,at=this.now,velocity=.75){
  const lane=this.parts[part];
  if(on){
   // Match this study's AMY allocation: one drum sample per key, one bass/lead voice,
   // and three independent chord voices. A stolen note cannot remain visibly held.
   const sounding=lane.notes.filter(n=>!n.stolen&&(n.off==null||envelope(n,lane.p,at)>.001));
   for(const n of sounding)if(n.pitch===pitch){n.stolen=true;n.off=at;}
   const remaining=sounding.filter(n=>!n.stolen);
   if(part!==0&&remaining.length>=(part===2?3:1)){remaining[0].stolen=true;remaining[0].off=at;}
   lane.notes.push({pitch,at,off:null,id:++this.serial,velocity});if(part===0)lane.hits.push({pitch,at,velocity});}
  else {const held=lane.notes.filter(n=>!n.stolen&&n.pitch===pitch&&n.off==null);if(!held.length)return;for(const n of held)n.off=at;}
  this.events.push({part,pitch,on,velocity,at});
 }
 play(now){this.stop();this.running=true;this.started=now;this.step=-1;}
 stop(){this.running=false;this.pending=[];for(let i=0;i<4;i++)for(const n of this.parts[i].notes)if(n.off==null)this.emit(i,n.pitch,false);}
 select(i){this.selected=i;}
 trigger(part,pitches,duration=null,at=this.now){for(const pitch of pitches){this.emit(part,pitch,true,at);if(duration!=null)this.pending.push({part,pitch,id:this.parts[part].notes.at(-1).id,at:at+duration});}}
 release(part,pitches){for(const p of pitches)this.emit(part,p,false);}
 set(key,v){const part=this.parts[this.selected],p=part.p,previous=part.change;
  const before=previous?.key===key&&this.now-previous.at<.5?previous.before:{...p};
  part.change={key,before,from:before[key],to:v,at:this.now};p[key]=v;if(this.selected===0&&['attack','decay'].includes(key))p.shape=true;if(this.selected===0&&['cutoff','resonance'].includes(key))p.filter=true;}
 update(now){this.now=this.fixed??now;
  if(this.running){const next=Math.floor((now-this.started)/(60/this.bpm/4));if(next-this.step>8)this.step=next-1;
   while(this.step<next){const s=++this.step,at=this.started+s*60/this.bpm/4,k=s%32;
    if(k%8===0||k===22)this.trigger(0,[36],.08,at);
    if(k%8===4)this.trigger(0,[38],.08,at);
    if(k%2===0)this.trigger(0,[42],.045,at);
    if(k%4===0)this.trigger(1,[[36,36,39,34,36,43,39,34][Math.floor(k/4)]],.32,at);
    if(k%16===0)this.trigger(2,k===0?[48,51,55]:[46,50,53],1.2,at);
    if([3,7,11,15,19,23,27,30].includes(k))this.trigger(3,[[72,75,79,77,75,72,70,67][[3,7,11,15,19,23,27,30].indexOf(k)]],.20,at);
   }
  }
  for(const e of this.pending.filter(e=>e.at<=now))if(this.parts[e.part].notes.some(n=>n.id===e.id&&!n.stolen&&n.off==null))this.emit(e.part,e.pitch,false,e.at);
  this.pending=this.pending.filter(e=>e.at>now);
  for(let i=0;i<4;i++){const part=this.parts[i];part.notes=part.notes.filter(n=>n.off==null||this.now-n.off<Math.max(3,part.p.release));part.hits=part.hits.filter(n=>this.now-n.at<3);part.energy=part.notes.reduce((s,n)=>s+(n.stolen?0:envelope(n,part.p,this.now)*n.velocity),0)/Math.max(1,part.descriptor.notes.length);}
  return this;
 }
}
// Source geometry is a labelled, spatially expanded model of the pinned preset.
// The measured waveform/spectrum uses browser analysers on the real AMY bus output.
export function component(s,phase){const u=((phase%1)+1)%1;if(s.kind==='saw')return 2*u-1;if(s.kind==='pulse')return u<(s.duty??.5)?1:-1;return 0;}
export function timbre(d,phase){if(d.kind==='observed'){const wave=d.wave||[],u=((phase%1)+1)%1;return wave.length?wave[Math.min(wave.length-1,Math.floor(u*wave.length))]/Math.max(.02,...wave.map(Math.abs)):0;}const sum=d.sources.reduce((v,s)=>v+component(s,phase*s.ratio)*s.amp,0);return sum/Math.max(1,d.sources.reduce((v,s)=>v+s.amp,0));}
