// Live room adapter. It observes the existing engine; it never plays a demo or owns audio.
class WallFlow {
 constructor(canvas,options={}){
  this.canvas=canvas;this.options=options;this.textCache=new Map();this.textBytes=0;this.ctx=canvas.getContext('2d',{alpha:false});
  this.model=new Atlas(ATLAS_CATALOG);this.model.running=false;this.audio={ready:true,readings:[]};
  this.surface=document.createElement('canvas');this.diagram=new Diagram(this.surface,0,()=>{},{wall:true});
  this.diagram.drawLabel=(...args)=>this.label(this.diagram.ctx,...args);this.diagram.layoutWidth=1280;this.diagram.pixelRatio=1;this.diagram.wallMode=true;
  this.journey=new BassJourney(this.surface,JOURNEY,(key,value)=>this.options.onChange?.(key,value));this.journey.drawLabel=(...args)=>this.label(this.journey.ctx,...args);
  const locate=e=>{const r=canvas.getBoundingClientRect(),v=this.viewport;return v?[(e.clientX-r.left-v.left)/v.width*this.journey.w,(e.clientY-r.top-v.top)/v.height*this.journey.h]:[0,0];};
  canvas.addEventListener('pointerdown',e=>{if(this.journeyActive)this.journey.down(locate(e),e);});canvas.addEventListener('pointermove',e=>{if(this.journeyActive)this.journey.move(locate(e),e);});for(const k of ['pointerup','pointercancel','lostpointercapture'])canvas.addEventListener(k,()=>this.journey.drag=null);

  this.live=new Map();this.received=0;this.last=0;this.manual=null;this.contextKey='';this.destroyed=false;this.visible=true;
  this.stats={frames:0,backend:'signal-atlas',error:'',stage:0,part:0};canvas._polyoramaFlow=this;
  this.tick=this.tick.bind(this);this.raf=requestAnimationFrame(this.tick);
 }
 // Bake each label once, then copy pixels. WebView83's GPU glyph cache corrupts
 // repeatedly drawn text; keeping the WebView hardware-backed avoids its software crash.
 label(ctx,text,x,y,size,color,align='left'){
  const key=size+'|'+color+'|'+text;let item=this.textCache.get(key);
  if(!item){const canvas=document.createElement('canvas'),c=canvas.getContext('2d',{willReadFrequently:true});c.font=size+'px monospace';canvas.width=Math.ceil(c.measureText(text).width)+8;canvas.height=Math.ceil(size*1.6)+8;c.font=size+'px monospace';c.fillStyle=color;c.fillText(text,4,size+2);
   const pixels=c.getImageData(0,0,canvas.width,canvas.height);c.clearRect(0,0,canvas.width,canvas.height);c.putImageData(pixels,0,0);
   item={canvas,bytes:canvas.width*canvas.height*4};this.textCache.set(key,item);this.textBytes+=item.bytes;
   while(this.textBytes>4194304&&this.textCache.size>1){const oldest=this.textCache.keys().next().value;this.textBytes-=this.textCache.get(oldest).bytes;this.textCache.delete(oldest);}
  }
  const image=item.canvas,offset=align==='right'?image.width-4:align==='center'?image.width/2:4;ctx.drawImage(image,x-offset,y-size-2);
 }
 update(frame){if(!frame?.session)return;if(this.frame&&frame.run===this.frame.run&&frame.show_ms<this.frame.show_ms)return;if(this.modeOverride===frame.visual_state?.mode)this.modeOverride=null;
  if(this.frame?.run!==frame.run)this.live.clear();
  const key=frame.selected+':'+frame.focused_module;
  if(key!==this.contextKey){this.manual=null;this.autoStage=null;this.model.parts[frame.selected].change=null;this.contextKey=key;}
  this.frame=frame;this.received=performance.now();
 }
 next(){this.setStage(((this.manual??this.chooseStage())+1)%3);}
 setStage(stage){this.manual=stage<0?-1:clamp(stage,0,2);}
 setMode(mode){this.modeOverride=mode;}
 setVisible(visible){if(this.visible===visible)return;this.visible=visible;cancelAnimationFrame(this.raf);if(visible){this.last=0;this.raf=requestAnimationFrame(this.tick);}}


 chooseStage(){const f=this.frame||{},layout=f.visual_layout||{count:1,index:0};
  if(layout.count>=3)return Math.min(2,layout.index);
  if(layout.count===2&&layout.index===0)return 0;
  const focus=['filter','envelope'].includes(f.focused_module)?1:['effects','mix'].includes(f.focused_module)?2:layout.count===2?1:0;return layout.count===2?Math.max(1,this.autoStage??focus):(this.autoStage??focus);
 }
 adapt(now){const f=this.frame,m=this.model,parts=f.session.parts,selected=clamp(f.atlas_follow?f.selected:f.visual_state?.pinned>=0?f.visual_state.pinned:f.selected,0,3);m.selected=selected;m.now=now/1000;
  const voices=f.voice_settings||[],pattern=f.session.patterns[f.pattern||0];
  let startMs=f.start_ms||now,loop=f.loop||{},activePattern=pattern;
  if(f.pending!=null&&now>=f.switch_ms){activePattern=f.session.patterns[f.pending];startMs=f.switch_ms;loop={};}
  if(loop.pending_from!=null&&now>=loop.at_ms){startMs=loop.at_ms;loop={from:loop.pending_from,to:loop.pending_to};}
  const start=(loop.from||0)*384,end=(loop.to||activePattern.bars)*384,length=Math.max(384,end-start),ticks=(now-startMs)*f.session.bpm*96/60000;
  const tick=start+((ticks%length)+length)%length;
  parts.forEach((part,i)=>{
   const lane=m.parts[i],base=Object.assign({attack:.015,decay:.22,sustain:.65,release:.35,cutoff:.8,resonance:.15,level:.65,drive:0,chorus:0,delay:0,feedback:.3,reverb:.12},part.parameters),voice=voices[i]||{};
   if(f.running)for(const motion of activePattern.clips[i].motions||[])if(motion[0]<=tick)base[motion[1]]=motion[2];
   const p={attack:.005*1000**base.attack,decay:.005*1000**base.decay,sustain:base.sustain,release:.005*1000**base.release,cutoff:40*450**base.cutoff,resonance:base.resonance,level:base.level,drive:base.drive,chorus:base.chorus,delay:base.delay,feedback:base.feedback,reverb:base.reverb,time:30/f.session.bpm,shape:part.patch===258&&voice.hit_shape===true,filter:part.patch<128||part.patch===258&&voice.hit_filter===true};
   for(const bypass of voice.bypassed||[])p[bypass]=0;
   const previous=lane.p,presetChanged=lane.lastPatch!==part.patch;lane.lastPatch=part.patch;if(this.initialized&&i===selected&&!presetChanged)for(const key of Object.keys(CONTROL))if(!(part.patch>=128&&part.patch!==258&&['shape','attack','decay','sustain','release','filter','cutoff','resonance'].includes(key))&&p[key]!==previous[key]){const before=lane.change?.key===key&&m.now-lane.change.at<.5?lane.change.before:{...previous};lane.change={key,before,from:before[key],to:p[key],at:m.now};if(f.visual_layout?.count<3){this.manual=null;this.autoStage=CONTROL[key].screen;}}
   lane.p=p;lane.muted=parts.some(p=>p.solo)?!part.solo:!!part.muted;
   const preset=ATLAS_PRESETS[part.patch]||{title:'AMY '+part.patch,kind:'observed',family:'Native voice',notes:[60],sources:[]};
   lane.descriptor={...preset,name:ATLAS_CATALOG.tracks[i].name};
   const notes=[];
   if(i===selected&&f.running&&now>=startMs)for(const n of activePattern.clips[i].notes){const onset=f.session.grid?Math.round(n[0]/f.session.grid)*f.session.grid%(activePattern.bars*384):n[0];
    if(onset<start||onset>=end||(activePattern.clips[i].muted_bars||[]).includes(Math.floor(onset/384))||f.bar_states?.[f.pattern||0]?.[i]?.[Math.floor(onset/384)]?.effective)continue;
    const age=((tick-onset+length)%length)*60/(f.session.bpm*96),at=now/1000-age,duration=n[1]*60/(f.session.bpm*96);
    if(age<3+p.release&&at>=startMs/1000)notes.push({pitch:n[2],velocity:n[3],at,off:age>=duration?at+duration:null});
   }
   const held=new Set();for(const n of f.held||[])if(n.part===i){const key=i+':'+n.pitch+':'+n.at;held.add(key);if(!this.live.has(key))this.live.set(key,{...n,off:null});}
   for(const [key,n]of this.live){if(n.part!==i)continue;if(!held.has(key)&&n.off==null)n.off=now/1000;
    if(n.off!=null&&now/1000-n.off>Math.max(3,p.release)){this.live.delete(key);continue;}
    notes.push({pitch:n.pitch,at:n.at/1000,off:n.off,velocity:n.velocity||.8});
   }
   lane.notes=notes;lane.hits=notes.map(n=>({pitch:n.pitch,at:n.at,velocity:n.velocity}));
   lane.energy=notes.reduce((v,n)=>Math.max(v,envelope(n,p,m.now)*n.velocity),0);
   const stages=f.visual_audio?.stages?.[i],source=stages?.[0],filtered=stages?.[1],out=stages?.[2],wave=out?.wave||Array(64).fill(0);
   const peak=Math.max(0,...wave.map(Math.abs));this.audio.readings[i]={native:true,available:!!out?.wave?.length,wave,sourceWave:source?.wave||[],filterWave:filtered?.wave||[],rms:out?.rms||0,peak,source:source?.rms||0,filtered:filtered?.rms||0,output:out?.rms||0};
   lane.descriptor.wave=source?.wave||[];
   if(part.patch===258){const recent=[...new Set(notes.slice().sort((a,b)=>b.at-a.at).map(n=>n.pitch))].filter(n=>ATLAS_DRUMS[n]).slice(0,3);if(recent.length)lane.descriptor.sources=recent.map(n=>ATLAS_DRUMS[n]);}
  });this.initialized=true;
 }
 tick(at){if(this.destroyed||!this.visible)return;this.raf=requestAnimationFrame(this.tick);if(document.hidden||!this.frame||at-this.last<1000/(this.frame.visual_fps||20))return;this.last=at;
  try{const f=this.frame,age=Math.min(500,Math.max(0,at-this.received)),now=f.show_ms+age;this.adapt(now);
   const r=this.canvas.getBoundingClientRect(),w=Math.max(1,Math.round(r.width));let h=Math.max(1,Math.round(r.height));const mobile=w<700,embedded=this.canvas.id==='lightCanvas',dpr=Math.min(devicePixelRatio||1,2);
   const margin=mobile?16:40,toolbar=embedded&&document.querySelector('.light-toolbar'),toolbarEnd=toolbar?Math.max(60,toolbar.getBoundingClientRect().bottom-r.top):60;
   const titleY=embedded?toolbarEnd+25:40,top=embedded?titleY+25:65,titleSize=mobile?18:28;
   this.diagram.layoutWidth=mobile?w:1280;this.diagram.pixelRatio=mobile?dpr:1;
   const mode=this.modeOverride??f.visual_state?.mode??'spectacle',dict=f.labels?.atlas||{};
   this.journeyActive=this.model.selected===1&&this.model.parts[1].descriptor.kind!=='observed';
   const renderer=this.journeyActive?this.journey:this.diagram;renderer.layoutWidth=mobile?w:1280;renderer.pixelRatio=mobile?dpr:1;renderer.presentation=mode;renderer.translate=s=>dict[s]||s.replace(/^([^·]+)( · )/,(all,key,separator)=>(dict[key]||key)+separator);renderer.reducedMotion=window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
   this.journey.rangeOverride=this.journeyActive&&this.manual==null&&f.visual_layout?.count===2?[f.visual_layout.index*2400,(f.visual_layout.index+1)*2400]:null;
   renderer.screen=this.journeyActive?(this.manual??(f.visual_layout?.count>=3?Math.min(2,f.visual_layout.index):mobile?this.chooseStage():-1)):Math.max(0,this.manual??this.chooseStage());renderer.render(this.model,this.audio);
   this.canvas.style.touchAction=this.journeyActive&&mode==='explore'?'none':'pan-y';

   if(embedded){const tall=mobile&&renderer.presentation==='explore';this.canvas.style.height=tall?Math.max(window.innerHeight,Math.ceil((w-2*margin)*this.surface.height/this.surface.width+top+70))+'px':'100%';h=Math.max(1,Math.round(this.canvas.getBoundingClientRect().height));}

   const cw=Math.round(w*dpr),ch=Math.round(h*dpr);if(this.canvas.width!==cw||this.canvas.height!==ch){this.canvas.width=cw;this.canvas.height=ch;}
   this.ctx.setTransform(dpr,0,0,dpr,0,0);this.ctx.fillStyle='#000';this.ctx.fillRect(0,0,w,h);
   const scale=Math.max(.001,Math.min((w-2*margin)/this.surface.width,(h-top-(embedded?70:24))/this.surface.height)),dw=this.surface.width*scale,dh=this.surface.height*scale;
   this.ctx.drawImage(this.surface,(w-dw)/2,top,dw,dh);this.viewport={left:(w-dw)/2,top,width:dw,height:dh};
   this.ctx.font=titleSize+'px monospace';const selected=this.model.selected;
   let title=(f.labels?.parts||ATLAS_CATALOG.tracks.map(t=>t.name))[selected]+' · '+this.model.parts[selected].descriptor.title;
   if(mobile&&this.ctx.measureText(title).width>w-2*margin-65){while(title.length>1&&this.ctx.measureText(title+'…').width>w-2*margin-65)title=title.slice(0,-1);title+='…';}
   this.label(this.ctx,title,margin,titleY,titleSize,'#d9d9d9');
   this.label(this.ctx,(f.visual_layout?.index+1||1)+' / '+(f.visual_layout?.count||1),w-margin,titleY,mobile?14:28,'#929a9e','right');
   const extra=(f.visual_layout?.index||0)>=3&&this.manual==null;if(extra){this.ctx.fillStyle='#000';this.ctx.fillRect(0,65,w,h-65);const wave=this.audio.readings[selected].wave,energy=this.audio.readings[selected].rms;this.ctx.beginPath();wave.forEach((v,i)=>{const x=48+i/(wave.length-1)*(w-96),y=h*.5+v/Math.max(.05,energy*3)*h*.22;i?this.ctx.lineTo(x,y):this.ctx.moveTo(x,y);});this.ctx.strokeStyle=C[selected];this.ctx.lineWidth=4;this.ctx.stroke();this.ctx.textAlign='left';this.ctx.fillStyle='#d9d9d9';this.label(this.ctx,dict['Room signal']||'Room signal',48,h-48,28,'#d9d9d9');}
   this.failures=0;this.stats={mode:renderer.presentation,frames:this.stats.frames+1,backend:'signal-atlas',error:'',stage:renderer.screen,contentHeight:h,part:selected,patch:this.frame.session.parts[selected].patch,extra,mobile,width:w,height:h,pixelRatio:dpr,flow:this.journeyActive?this.journey.state:this.diagram.flowState,scene:this.journeyActive?'bass-journey':'signal-atlas'};
  }catch(e){this.stats.error=String(e);if((this.failures=(this.failures||0)+1)>=3&&!this.reported){this.reported=true;this.options.onError?.(e);}}
 }
 destroy(){this.textCache.clear();this.destroyed=true;cancelAnimationFrame(this.raf);this.surface.width=1;this.surface.height=1;}
}
window.PolyoramaFlow={Flow:WallFlow,segment:(i,n)=>n<3?[i/n,(i+1)/n]:i<3?[i/3,(i+1)/3]:[1+(i-3)*.25,1+(i-2)*.25]};
