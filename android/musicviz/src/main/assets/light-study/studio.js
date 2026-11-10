import {Atlas,C,clamp,noteName,defaults} from './signal.js';
import {Diagram} from './sculpture.js';
import {StudyAudio} from './audio.js';
import {CONTROL} from './causality.js';
const $=id=>document.getElementById(id),audio=new StudyAudio(),params=new URLSearchParams(location.search);
let model,diagrams,starting=null,undo=null,frames=0,last=0,uiAt=0;
const study=window.study={audio,lastError:'',stats:{frames:0},model:null};
const error=e=>{study.lastError=e.message||String(e);$('failure').hidden=false;$('failure').textContent=study.lastError;};
function elem(tag,text){const n=document.createElement(tag);if(text)n.textContent=text;return n;}
async function ensure(){if(audio.ready)return;if(!starting)starting=audio.enable(model).catch(e=>{starting=null;throw e;});await starting;}
function changed(key,value){model.set(key,value);paintValues();}
const pct=v=>Math.round(v*100)+'%',seconds=v=>v<1?Math.round(v*1000)+' ms':v.toFixed(2)+' s',freq=v=>v>=1000?(v/1000).toFixed(2)+' kHz':Math.round(v)+' Hz';
function slider(key,label,min,max,format=pct,log=false){const div=elem('div');div.className='control';div.dataset.key=key;const lab=elem('label',label),out=elem('output'),input=elem('input');input.type='range';input.id='param-'+key;input.min=log?0:min;input.max=log?1:max;input.step=key==='pitch'?1:.001;lab.htmlFor=input.id;lab.append(out);div.append(lab,input);div.update=()=>{const p=model.parts[model.selected].p,v=p[key];input.value=log?Math.log(v/min)/Math.log(max/min):v;out.textContent=format(v);input.setAttribute('aria-valuetext',format(v));};input.oninput=()=>changed(key,log?min*(max/min)**Number(input.value):Number(input.value));return div;}
function toggle(key,label){const button=elem('button',label);button.className='toggle';button.dataset.key=key;button.update=()=>button.setAttribute('aria-pressed',String(model.parts[model.selected].p[key]));button.onclick=()=>changed(key,!model.parts[model.selected].p[key]);return button;}
function paintValues(){for(const id of ['sourceControls','shapeControls','fxControls'])for(const c of $(id).children)c.update?.();
 const change=model.parts[model.selected].change,active=change&&model.now-change.at<5?change:null;
 for(const el of document.querySelectorAll('[data-key]'))el.classList.toggle('adjusting',el.dataset.key===active?.key);
 for(const [screen,id] of ['sourceHint','shapeHint','fxHint'].entries()){
  const hint=$(id);if(!hint)continue;const info=active&&CONTROL[active.key];const text=info?.screen===screen?info.explain:screen===0?'One shared signal leaves the sources and enters the envelope.':screen===1?'Follow the actual order: envelope, then filter. Dotted lines show the previous setting.':'Drive → Chorus → Delay → Reverb. Bypassed stages pass the signal unchanged.';
  if(hint.textContent!==text)hint.textContent=text;
 }
}
function controls(){const drum=model.selected===0;
 $('sourceControls').replaceChildren(slider('level','Track level',0,1));
 $('shapeControls').replaceChildren(toggle('filter','Filter active'),slider('cutoff','Cutoff',40,20000,freq,true),slider('resonance','Resonance',0,1),...(drum?[toggle('shape','Shape hits')]:[]),slider('attack','Attack',.005,2,seconds,true),slider('decay','Decay',.01,2,seconds,true),...(!drum?[slider('sustain','Sustain',0,1),slider('release','Release',.01,3,seconds,true)]:[]));
 $('fxControls').replaceChildren(slider('delay','Delay',0,1),slider('time','Time',.05,.8,seconds),slider('feedback','Feedback',0,.95),slider('reverb','Reverb',0,1),slider('chorus','Chorus',0,1),slider('drive','Drive',0,1));paintValues();
}
function keys(){const i=model.selected,d=model.parts[i].descriptor,choices=i===0?d.sources.map(s=>({label:s.name,pitches:[s.pitch]})):i===2?[{label:'Cm',pitches:[48,51,55]},{label:'B♭',pitches:[46,50,53]},{label:'A♭',pitches:[44,48,51]}]:[0,3,5,7].map(n=>({label:noteName(d.notes[0]+n),pitches:[d.notes[0]+n]}));
 $('keys').replaceChildren(...choices.map(({label,pitches})=>{const b=elem('button',label);b.setAttribute('aria-label','Play '+label);let held=false;const on=()=>{if(held)return;held=true;model.trigger(i,pitches);ensure().catch(error);b.setAttribute('aria-pressed','true');};const off=()=>{if(!held)return;held=false;model.release(i,pitches);b.setAttribute('aria-pressed','false');};b.onpointerdown=e=>{e.preventDefault();b.setPointerCapture(e.pointerId);on();};for(const name of ['pointerup','pointercancel','lostpointercapture'])b.addEventListener(name,off);b.onkeydown=e=>{if(['Space','Enter'].includes(e.code)){e.preventDefault();on();}};b.onkeyup=e=>{if(['Space','Enter'].includes(e.code)){e.preventDefault();off();}};return b;}));
}
function select(i){model.select(i);document.documentElement.style.setProperty('--accent',C[i]);$('voiceTitle').textContent=model.parts[i].descriptor.name;$('preset').textContent=model.parts[i].descriptor.title;$('sourceInfo').textContent=i===0?'Samples, not oscillators':i===2?'Notes, then the sources inside each voice':'The actual components of this preset';for(const b of $('instruments').children)b.setAttribute('aria-pressed',String(Number(b.dataset.part)===i));controls();keys();}
function reset(all=false){undo=model.parts.map(p=>({...p.p}));for(let i=0;i<4;i++)if(all||i===model.selected){model.parts[i].p=defaults(i);model.parts[i].change=null;}$('undo').disabled=false;paintValues();}
function updateMix(){for(const b of $('mix').children){const p=model.parts[Number(b.dataset.part)];b.textContent=`${p.descriptor.name} · ${p.muted?'Muted':'Audible'}`;b.setAttribute('aria-pressed',String(p.muted));}}
function stop(){model.stop();audio.sync(model);$('play').textContent='▶ Play';}
try{
 const r=await fetch('./catalog.json');if(!r.ok)throw Error('Instrument source catalog unavailable');const catalog=await r.json();model=new Atlas(catalog);model.now=performance.now()/1000;study.model=model;
 diagrams=['sources','shaping','effects'].map((id,i)=>new Diagram($(id),i,changed));study.diagrams=diagrams;
 catalog.tracks.forEach((d,i)=>{const b=elem('button');b.dataset.part=i;b.style.setProperty('--track',C[i]);const light=elem('span');light.className='activity';b.append(light,document.createTextNode(d.name));b.onclick=()=>select(i);$('instruments').append(b);const mute=elem('button');mute.dataset.part=i;mute.onclick=()=>{model.parts[i].muted=!model.parts[i].muted;updateMix();};$('mix').append(mute);});
 select(clamp(Number(params.get('part')??1),0,3));updateMix();
 if(params.has('screen')){const screen=clamp(Number(params.get('screen'))-1,0,2);document.body.classList.add('single');document.querySelectorAll('.wall')[screen].classList.add('active');}
 if(params.get('presentation')==='1')document.body.classList.add('presentation');
 $('play').onclick=async()=>{if(model.running){stop();return;}$('play').disabled=true;try{await ensure();model.play(performance.now()/1000);$('play').textContent='Ⅱ Stop';}catch(e){error(e);}finally{$('play').disabled=false;}};
 $('sound').onclick=async()=>{$('sound').disabled=true;try{await ensure();audio.setAudible(!audio.audible);$('sound').textContent=audio.audible?'Sound on':'Sound off';$('sound').setAttribute('aria-pressed',String(audio.audible));}catch(e){error(e);}finally{$('sound').disabled=false;}};
 $('panorama').onclick=()=>{document.body.classList.toggle('panoramic');$('panorama').setAttribute('aria-pressed',String(document.body.classList.contains('panoramic')));};
 $('present').onclick=()=>document.body.classList.toggle('presentation');$('reset').onclick=()=>reset();$('resetAll').onclick=()=>reset(true);$('undo').onclick=()=>{if(!undo)return;model.parts.forEach((p,i)=>p.p=undo[i]);undo=null;$('undo').disabled=true;paintValues();};
 document.addEventListener('visibilitychange',()=>{if(document.hidden){stop();audio.silence();}else audio.setAudible(audio.audible);});window.addEventListener('pagehide',()=>{stop();audio.silence();});
 let spacePart=null,spacePitches=[];window.addEventListener('keydown',e=>{if(e.key==='Escape')document.body.classList.remove('presentation');if(e.code==='Space'&&!e.repeat&&!['INPUT','BUTTON'].includes(e.target.tagName)){e.preventDefault();spacePart=model.selected;spacePitches=model.parts[spacePart].descriptor.notes;model.trigger(spacePart,spacePitches);ensure().catch(error);}});
 const releaseSpace=()=>{if(spacePart!=null)model.release(spacePart,spacePitches);spacePart=null;};window.addEventListener('keyup',e=>{if(e.code==='Space')releaseSpace();});window.addEventListener('blur',()=>{releaseSpace();for(let i=0;i<4;i++)for(const n of model.parts[i].notes)if(n.off==null)model.emit(i,n.pitch,false);});
 let midiAccess=null;const midiHeld=new Map();$('midi').onclick=async()=>{try{if(!navigator.requestMIDIAccess)throw Error('Web MIDI needs a compatible browser and localhost or HTTPS.');await ensure();midiAccess=await navigator.requestMIDIAccess({sysex:false});const bind=()=>{for(const input of midiAccess.inputs.values())input.onmidimessage=e=>{const [status,note,velocity]=e.data,type=status&240,key=input.id+':'+(status&15)+':'+note;if(type===144&&velocity){const part=model.selected;midiHeld.set(key,part);model.emit(part,note,true,model.now,velocity/127);}else if(type===128||type===144){const part=midiHeld.get(key);if(part!=null){model.emit(part,note,false);midiHeld.delete(key);}}};$('midi').textContent=midiAccess.inputs.size?`MIDI connected · ${midiAccess.inputs.size} input(s)`:'MIDI ready · connect a controller';};bind();midiAccess.onstatechange=()=>{for(const [key,part] of midiHeld){const pitch=Number(key.split(':').at(-1));model.emit(part,pitch,false);}midiHeld.clear();bind();};}catch(e){error(e);}};
 let faults=0;
 function tick(now){requestAnimationFrame(tick);if(document.hidden||now-last<32)return;const at=performance.now();last=now;
  try{model.update(now/1000);audio.sync(model);
   if(now-uiAt>100){uiAt=now;paintValues();}
   for(const diagram of diagrams){const r=diagram.canvas.getBoundingClientRect();if(r.bottom>=0&&r.top<innerHeight||params.has('capture'))diagram.render(model,audio);}
   for(let i=0;i<4;i++)$('instruments').children[i].firstElementChild.style.opacity=String(.15+.85*clamp(model.parts[i].energy));
   $('status').textContent=audio.ready?`AMY connected · ${model.running?'four tracks playing':'ready'} · ${audio.audible?'monitor on':'silent monitor'}`:'Preset model · press Play to run AMY';
   study.stats={frames:++frames,frameMs:performance.now()-at,audioReady:audio.ready,audioChunks:audio.chunks};faults=0;
  }catch(e){if(++faults>=3)error(e);}
 }
 requestAnimationFrame(tick);
}catch(e){error(e);}
