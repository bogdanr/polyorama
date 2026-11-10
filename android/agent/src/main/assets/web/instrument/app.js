'use strict';
(() => {
  if(!Element.prototype.replaceChildren)Element.prototype.replaceChildren=function(...nodes){while(this.firstChild)this.removeChild(this.firstChild);nodes.forEach(n=>this.appendChild(n));};
  const $ = id => document.getElementById(id), NS = 'http://www.w3.org/2000/svg';
  const svg = (tag, attrs = {}) => { const n = document.createElementNS(NS, tag); Object.entries(attrs).forEach(([k,v]) => n.setAttribute(k,v)); return n; };
  const node = (tag, value = '', cls = '') => { const n = document.createElement(tag); n.textContent = value; if (cls) n.className = cls; return n; };
  const colors = ['#3fd8e8','#ffb54a','#ff5ca8','#a6e86b'], partNames = ['drums','bass','chords','lead'];
  const drumPitches = [36,38,42,46,39,45,49,51], drumNames = ['kick','snare','hat','open_hat','clap','tom','crash','ride'];
  const defaults = {glide_ms:0,attack:.015,decay:.22,sustain:.65,release:.35,cutoff:.8,resonance:.15,lfo_rate:.35,lfo_depth:0,level:.65,pan:.5,drive:0,chorus:0,delay:0,feedback:.3,reverb:.12,eq_low:.5,eq_mid:.5,eq_high:.5};
  let dictionary = {}, state, part = 0, view = 'play', bar = 0, selectedBars = [0], low = 48, span = 12, selected = new Set(), selecting = false, rangeMode = false;
  let endGraphicGesture=null,arrange=false;
  let touchOpen=null, connected=false, pendingPart=null, connectionEpoch=0, mustRelease=false;
  const pendingCommands=[];let flushing=false;
  let token=localStorage.getItem('polyorama.session')||'';
  const targetUnit=new URLSearchParams(location.search).get('unit');
  const endpoint=path=>targetUnit?'/api/u/'+encodeURIComponent(targetUnit)+path:path;
  let module = 'main', tone = 'envelope', effect = 'delay', mix = 'stereo', playingOctave = 3, scalePads = false, root = 0, scale = 'major', scaleOpen = false;
  let editing = 0, workspaceSig = '', partSig = '', mixSig = '', patternsSig = '', keySig = '', ready = false, busy = false, received = performance.now(), dirtyGuard = false;
  const gates=Array.from({length:4},()=>({at:0,off:0,key:''}));
  const source = 'touch:preview:' + Math.random().toString(36).slice(2), pressed = new Map(), viewport = new Map();
  const t = (key, ...values) => { let text = dictionary['instrument_perf_' + key] || dictionary['instrument_preview_' + key] || dictionary['instrument_' + key] || key; values.forEach((v,i) => { text = text.replace('%' + (i+1) + '$s',v).replace('%s',v); }); return text; };
  const pitchName = p => ['C','C♯','D','D♯','E','F','F♯','G','G♯','A','A♯','B'][((p%12)+12)%12] + (Math.floor(p/12)-1);
  const value = key => key==='glide_ms'?voice().glide_ms/2000:(state.session.parts[part].parameters[key] === undefined ? defaults[key] : state.session.parts[part].parameters[key]);
  const voice = () => (state.voice_settings||[])[part] || {mode:'poly',glide_ms:0,overlap_only:true,bypassed:[]}, pattern = () => state.session.patterns[state.pattern], clip = () => pattern().clips[part];
  const noteTick = n => state.session.grid ? Math.round(n[0]/state.session.grid)*state.session.grid % (pattern().bars*384) : n[0] % (pattern().bars*384);
  function button(label, action, active = false, cls = '') { const b = node('button', label, cls); b.type='button'; b.classList.toggle('active',active); b.setAttribute('aria-pressed',String(active)); b.onclick=action; return b; }
  function options(items, selected, action, label) {
    const group=node('div','','choice-set');group.setAttribute('role','radiogroup');group.setAttribute('aria-label',label);
    let current=Math.max(0,items.findIndex(([v])=>String(v)===String(selected)));
    const paint=index=>{current=index;[...group.children].forEach((b,i)=>{b.classList.toggle('active',i===index);b.setAttribute('aria-pressed',String(i===index));b.setAttribute('aria-checked',String(i===index));b.tabIndex=i===index?0:-1;});};
    const choose=index=>{const old=current;paint(index);const result=action(String(items[index][0]));if(result?.then)result.then(s=>{if(s===null&&group.isConnected)paint(old);});};
    items.forEach(([v,name],i)=>{const b=button(name,()=>choose(i));b.dataset.value=v;b.setAttribute('role','radio');b.onkeydown=e=>{if(!['ArrowLeft','ArrowRight','ArrowUp','ArrowDown'].includes(e.key))return;e.preventDefault();const next=(i+(['ArrowLeft','ArrowUp'].includes(e.key)?-1:1)+items.length)%items.length;choose(next);requestAnimationFrame(()=>{const g=[...document.querySelectorAll('[role=radiogroup]')].find(n=>n.getAttribute('aria-label')===label);g?.children[next]?.focus();});};group.append(b);});paint(current);return group;
  }
  function message(text) { $('notice').textContent=text; }
  // While the room is still opening the instrument (the first seconds after a start from the
  // phone), a failed poll means "not ready yet", not "lost": say Connecting, keep the notice quiet.
  const bornMs=Date.now();let everConnected=false;
  function connection(ok,detail='') {
    if(ok)everConnected=true;
    const starting=!ok&&!everConnected&&Date.now()-bornMs<8000;
    connected=ok;document.body.classList.toggle('disconnected',!ok);
    $('connectionState').textContent=t(ok?'connected':starting?'connecting':'connection_lost');
    $('reconnect').hidden=ok||starting;
    if(!ok){mustRelease=true;pressed.clear();document.querySelectorAll('.key.held').forEach(n=>n.classList.remove('held'));message(starting?'':detail);}
    document.querySelectorAll('#workspace button,#workspace [role=slider],#parts button,.transport button,.playing button').forEach(n=>{if(n.tagName==='BUTTON')n.disabled=!ok;else n.setAttribute('aria-disabled',String(!ok));});$('undo').disabled=!ok||!state?.can_undo;$('redo').disabled=!ok||!state?.can_redo;
  }
  function focus() { return command('focus',{module:module==='tone'?tone:module,effect,mix,bar,view:view==='edit'?'compose':view==='loops'?'jam':'shape'}); }

  const roomReplies=new Map();let requestId=0;
  window.polyoramaReply=(id,result)=>{const pending=roomReplies.get(id);if(pending){roomReplies.delete(id);clearTimeout(pending.timer);pending.resolve(result);}};
  async function transport(method, path, data = '') {
    if(method==='GET')data='source='+encodeURIComponent(source);
    if(window.PolyoramaInstrument) {
      const r=PolyoramaInstrument.asyncRoom?.()?await new Promise((resolve,reject)=>{const id=String(++requestId),timer=setTimeout(()=>{roomReplies.delete(id);reject(new Error(t('room_unavailable')));},3500);roomReplies.set(id,{resolve,timer});PolyoramaInstrument.requestAsync(id,method,path,data);}):JSON.parse(PolyoramaInstrument.request(method,path,data));if(r.status!==200 || r.data.ok===false)throw new Error(t(r.data.error || 'error'));return r.data;
    }
    const headers=Object.assign(token?{Authorization:'Bearer '+token}:{},method==='POST'?{'Content-Type':'application/x-www-form-urlencoded'}:{});
    const r=await fetch(endpoint(path),{method,headers,body:method==='POST'?data:undefined,cache:'no-store'});
    if(r.status===401){$('loginLink').hidden=false;throw new Error(t('login_required'));}
    const result=await r.json();if(!r.ok || result.ok===false)throw new Error(t(result.error || 'error'));return result;
  }
  function accept(s) { if(state && s.run===state.run && (s.revision<state.revision || s.show_ms<state.show_ms))return; if(Number.isInteger(s.selected) && pendingPart===null && part!==s.selected){part=s.selected;workspaceSig='';partSig='';keySig='';selected.clear();} const prior=JSON.stringify([state?.ble_devices,state?.controllers?.map(c=>[c.id,c.connected,c.learning,c.trigger_stage,c.candidate,c.command])]);const now=s.show_ms;for(let p=0;p<4;p++){const held=(s.held||[]).filter(n=>n.part===p),key=held.map(n=>n.pitch+':'+(n.at||'')).join(',');const gate=gates[p];if(key&&key!==gate.key){gate.at=held[0].at||now;gate.off=0;}else if(!key&&gate.key)gate.off=now;gate.key=key;}state=s;if($('modal').querySelector('[data-controller-sheet]')&&prior!==JSON.stringify([s.ble_devices,s.controllers?.map(c=>[c.id,c.connected,c.learning,c.trigger_stage,c.candidate,c.command])]))controllersMenu();received=performance.now();render();if((state.output==='phone'||state.local)&&state.visual_state&&state.visual_state.screen!==lightOpen)showLight(state.visual_state.screen,false);updateLight(); }
  function command(action,args={}) {
    if(!connected && !['open','disconnect'].includes(action))return Promise.resolve(null);
    if(['load','starter'].includes(action))message(t('loading_song'));
    const payload=Object.assign({action,part:String(part),source},args),epoch=connectionEpoch;
    if(action==='parameter')payload._ack='1';
    return new Promise(resolve=>{
      if(action==='parameter') {
        for(let i=pendingCommands.length-1;i>=0;i--){const item=pendingCommands[i];if(item.payload.action!=='parameter')break;if(item.payload.part===payload.part&&item.payload.parameter===payload.parameter){item.payload=payload;item.resolves.push(resolve);return;}}
      }
      if(pendingCommands.length>=64){connectionEpoch++;connection(false,t('room_unavailable'));while(pendingCommands.length)pendingCommands.shift().resolves.forEach(r=>r(null));resolve(null);return;}
      pendingCommands.push({payload,epoch,resolves:[resolve]});flushCommands();
    });
  }
  async function flushCommands() {
    if(flushing)return;flushing=true;
    try{while(pendingCommands.length){const item=pendingCommands.shift();let result=null;
      if(item.epoch===connectionEpoch)try{
        result=await transport('POST','/api/instrument',new URLSearchParams(item.payload).toString());
        if(item.epoch!==connectionEpoch)result=null;
        else if(result?.session){accept(result);message(result.error?t(result.error):'');}
        else if(result?.show_ms && state && result.show_ms>=state.show_ms){state.show_ms=result.show_ms;state.revision=Math.max(state.revision,result.revision||0);received=performance.now();}
      }catch(e){connectionEpoch++;connection(false,e.message);}
      item.resolves.forEach(resolve=>resolve(result));
    }}finally{flushing=false;}
  }
  let lightScene=null,lightOpen=false,lightPolling=false,lightGestureUsed=false;
  function lightLabels(){return {parts:partNames.map(t),atlas:Object.fromEntries([
    ['Sources','light_source'],['Shaping','light_shaping'],['Space','light_space'],['Envelope','envelope'],['Filter','filter'],['Level','level'],['Held','journey_held'],['Release','release'],['Muted','muted'],['Preset harmonics','journey_harmonics'],['Native output ×8','journey_native'],['No observation','journey_unavailable'],['Preset model · live note gate · observed output','journey_model'],
    ...['attack','decay','sustain','release','cutoff','resonance','level','drive','chorus','delay','feedback','reverb'].map(k=>[k,k])
  ].map(([k,v])=>[k,t(v)+(k.endsWith('×8')?' ×8':'')]))};}
  function updateLight(){
    if(!lightOpen||!state)return;
    const cfg=state.visual_state||{mode:'spectacle',pinned:-1},explore=cfg.mode==='explore',p=cfg.pinned>=0?cfg.pinned:part;
    for(const [id,on]of[['lightSpectacle',!explore],['lightExplore',explore],['lightPin',cfg.pinned>=0]])$(id).setAttribute('aria-pressed',String(on));
    $('lightPin').hidden=!explore;$('lightPart').textContent=explore?t(partNames[p]):'';$('lightPart').style.color=colors[p];
    const patch=state.session.parts[p].patch;
    $('lightKind').textContent=explore?t(patch===258?'light_percussion':patch===256?'light_sample':patch>=128?'light_fm':'light_synthesis'):'';
    $('lightTruth').textContent=t('journey_drag');$('lightTruth').style.display=explore&&p===1&&patch<128&&!lightGestureUsed?'block':'none';
    const atlas=lightScene?.stats?.backend==='signal-atlas';document.querySelector('.light-heading').hidden=atlas;$('lightStages').hidden=atlas||!explore;$('lightStages').replaceChildren(...['light_source','filter','envelope','light_effects','light_space'].map(k=>node('span',t(k))));
    document.querySelectorAll('[data-light-stage]').forEach(b=>b.setAttribute('aria-pressed',String(Number(b.dataset.lightStage)===(lightScene?.manual??lightScene?.stats?.stage??0))));
    document.querySelector('[data-light-stage="-1"]').hidden=!(p===1&&patch<128);
    const f={...state,labels:lightLabels(),show_ms:state.show_ms+Math.min(1000,performance.now()-received),visual_layout:{index:0,count:1,range:[0,1]}};
    lightScene?.update(f);pollLight();
  }
  async function pollLight(){
    if(lightPolling)return;lightPolling=true;
    try{while(lightOpen && !document.hidden){
      try{const f=await transport('GET','/api/instrument?light=1');if(lightOpen&&f.session)lightScene?.update({...f,labels:lightLabels(),visual_layout:{index:0,count:1,range:[0,1]}});}catch(e){break;}
      await new Promise(resolve=>setTimeout(resolve,50));
    }}finally{lightPolling=false;}
  }
  document.addEventListener('visibilitychange',()=>{if(!document.hidden&&lightOpen)pollLight();});
  function showLight(show,notify=true){
    if(show && typeof window.PolyoramaFlow?.Flow!=='function'){message(t('light_unavailable'));return;}
    releaseAll();if(show)lightGestureUsed=false;lightOpen=show;$('lightPanel').hidden=!show;$('instrument').hidden=show;
    if(show&&!lightScene)lightScene=new PolyoramaFlow.Flow($('lightCanvas'),{onError:()=>{showLight(false);message(t('light_unavailable'));},onChange:(key,value)=>{
      lightGestureUsed=true;$('lightTruth').style.display='none';
      const normalized=['attack','decay','release'].includes(key)?Math.log(value/.005)/Math.log(1000):key==='cutoff'?Math.log(value/40)/Math.log(450):value;
      const target=state.visual_state?.pinned>=0?state.visual_state.pinned:part;state.session.parts[target].parameters[key]=Math.max(0,Math.min(1,normalized));command('parameter',{part:target,parameter:key,value:state.session.parts[target].parameters[key]});updateLight();
    }});
    lightScene?.setVisible(show);
    if(show){$('lightPanel').scrollTop=0;pollLight();$('lightCanvas').setAttribute('aria-label',t('light_show'));updateLight();$('lightBack').focus();}else {render();$('lightButton').focus();}
    if(notify)command('visual_control',{screen:show?'1':'0'});
  }
  $('lightButton').onclick=()=>showLight(true);$('lightBack').onclick=()=>showLight(false);
  function lightMode(mode){lightScene?.setMode(mode);command('visual_control',{mode});}
  $('lightSpectacle').onclick=()=>lightMode('spectacle');$('lightExplore').onclick=()=>lightMode('explore');
  document.querySelectorAll('[data-light-stage]').forEach(button=>button.onclick=()=>{
    lightScene?.setStage(Number(button.dataset.lightStage));
    document.querySelectorAll('[data-light-stage]').forEach(b=>b.setAttribute('aria-pressed',String(b===button)));
  });
  $('lightPin').onclick=()=>command('visual_control',{pinned:String((state.visual_state?.pinned??-1)>=0?-1:part)});
  document.addEventListener('keydown',e=>{if(e.key==='Escape'&&lightOpen){e.preventDefault();showLight(false);}});
  window.addEventListener('pagehide',()=>lightScene?.destroy());
  function releaseAll() { endGraphicGesture?.(); for(const [id,n] of pressed) { command('note',{part:n.part,pitch:n.pitch,velocity:0});pressed.delete(id); } document.querySelectorAll('.key.held').forEach(n=>n.classList.remove('held')); }
  function setPart(p) { releaseAll();viewport.set(part,{low,span,bar});part=p;const stored=viewport.get(p);low=stored?.low ?? 48;span=stored?.span ?? 12;bar=Math.min(bar,pattern().bars-1);selectedBars=selectedBars.filter(b=>b<pattern().bars);if(!selectedBars.length)selectedBars=[bar];selected.clear();workspaceSig='';keySig='';pendingPart=p;render();command('select').then(()=>{pendingPart=null;focus();}); }
  function setView(v) { releaseAll();view=v;workspaceSig='';selected.clear();render();if(v==='edit')selectionChanged();else focus(); }
  function format(key,v) { return ['attack','decay','release'].includes(key) ? (.005*Math.pow(1000,v)).toFixed(2)+' s' : key==='glide_ms' ? Math.round(v*2000)+' ms' : key==='cutoff' ? ((40*Math.pow(450,v))>=1000?(40*Math.pow(450,v)/1000).toFixed(1)+' kHz':Math.round(40*Math.pow(450,v))+' Hz') : key==='lfo_rate' ? (.05*Math.pow(400,v)).toFixed(1)+' Hz' : key.startsWith('eq_') ? ((v-.5)*24).toFixed(1)+' dB' : Math.round(v*100)+'%'; }
  function dial(key,parent,initial=value(key),send=null) {
    const n=node('div','','dial');n.tabIndex=0;n.setAttribute('role','slider');n.setAttribute('aria-label',t(key));n.setAttribute('aria-valuemin','0');n.setAttribute('aria-valuemax',key==='glide_ms'?'2000':'100');n.dataset.parameter=key;
    const face=svg('svg',{viewBox:'0 0 80 80','aria-hidden':'true'});face.innerHTML='<path class="track" d="M17.373 62.627A32 32 0 1 1 62.627 62.627"/><path class="value"/><circle class="hub" cx="40" cy="40" r="24"/><line class="pointer" x1="40" y1="20" x2="40" y2="30"/>';
    const copy=node('div'),out=node('output');copy.append(node('span',t(key)),out);n.append(face,copy);parent.append(n);
    let v=initial,start,last=0;
    const draw=x=>{v=Math.min(1,Math.max(0,x));const a=(135+v*270)*Math.PI/180;face.querySelector('.value').setAttribute('d','M17.373 62.627A32 32 0 '+(v>2/3?1:0)+' 1 '+(40+Math.cos(a)*32)+' '+(40+Math.sin(a)*32));face.querySelector('.pointer').setAttribute('transform','rotate('+(-135+v*270)+' 40 40)');out.textContent=format(key,v);n.setAttribute('aria-valuenow',Math.round(v*(key==='glide_ms'?2000:100)));n.setAttribute('aria-valuetext',out.textContent);};
    const commit=()=>send?send(v):command('parameter',{parameter:key,value:v});
    const preview=()=>{if(!send){state.session.parts[part].parameters[key]=v;updateDiagram();}};
    n.onpointerdown=e=>{if(!connected)return;e.preventDefault();n.setPointerCapture(e.pointerId);start={x:e.clientX,y:e.clientY,v};editing++;};
    n.onpointermove=e=>{if(!start||!connected)return;draw(start.v+((start.y-e.clientY)+(e.clientX-start.x)*.25)/(e.shiftKey?1000:180));preview();if(!send && performance.now()-last>60){last=performance.now();commit();}};
    const finish=()=>{if(!start)return;start=null;editing--;commit();};n.onpointerup=finish;n.onpointercancel=finish;n.onlostpointercapture=finish;
    n.onkeydown=e=>{if(!['ArrowUp','ArrowDown','ArrowLeft','ArrowRight','Home','End'].includes(e.key))return;e.preventDefault();draw(e.key==='Home'?0:e.key==='End'?1:v+(['ArrowUp','ArrowRight'].includes(e.key)?1:-1)*(e.shiftKey ? .001 : .01));preview();commit();};
    n.ondblclick=()=>{draw(defaults[key]??0);preview();commit();};draw(v);
  }
  function bindKey(b,pitch) {
    b.classList.add('key');b.dataset.pitch=pitch;b.setAttribute('aria-label',part===0?t(drumNames[drumPitches.indexOf(pitch)]):pitchName(pitch));
    b.onpointerdown=e=>{if(!connected)return;e.preventDefault();b.setPointerCapture(e.pointerId);pressed.set(e.pointerId,{pitch,part});b.classList.add('held');command('note',{pitch,velocity:$('velocity').value});};
    const up=e=>{const n=pressed.get(e.pointerId);if(!n)return;pressed.delete(e.pointerId);if(![...pressed.values()].some(p=>p.part===n.part&&p.pitch===n.pitch)){b.classList.remove('held');command('note',{part:n.part,pitch:n.pitch,velocity:0});}};b.onpointerup=up;b.onpointercancel=up;b.onlostpointercapture=up;
  }
  function renderKeys() {
    if(!state)return;
    const sig=JSON.stringify([part,playingOctave,scalePads,root,scale,scaleOpen,innerWidth>650]);if(sig===keySig)return;keySig=sig;
    $('playingLabel').textContent=t(partNames[part]);$('octaveDown').hidden=part===0;$('octaveUp').hidden=part===0;$('surfaceMode').hidden=part===0;$('playRange').hidden=part===0;
    $('surfaceMode').textContent=t(scalePads?'keyboard':'scale_pads');$('playRange').textContent=pitchName((playingOctave+1)*12+(scalePads?root:0))+'–'+pitchName(Math.min(127,(playingOctave+1)*12+(scalePads?root+12:(innerWidth>650?24:12))));
    const keys=$('keys');keys.replaceChildren();document.querySelector('.scale-options')?.remove();
    if(part===0) {
      const grid=node('div','','drum-keys');drumPitches.forEach((p,i)=>{const b=button('',()=>{},false,'drum-pad');b.append(node('small',String(i+1).padStart(2,'0')),node('strong',t(drumNames[i])));bindKey(b,p);grid.append(b);});keys.append(grid);return;
    }
    const start=(playingOctave+1)*12;
    if(scalePads) {
      const line=node('div','','scale-options');line.append(options(Array.from({length:12},(_,i)=>[i,pitchName(60+i).replace(/\d/g,'')]),root,x=>{root=+x;keySig='';renderKeys();},t('key')),options([['major',t('major')],['minor',t('minor')]],scale,x=>{scale=x;keySig='';renderKeys();},t('scale')));document.querySelector('.playing').append(line);
      const intervals=scale==='major'?[0,2,4,5,7,9,11,12]:[0,2,3,5,7,8,10,12],grid=node('div','','scale-keys');
      intervals.forEach((interval,i)=>{const p=Math.min(127,start+root+interval),b=button('',()=>{},false,'scale-pad');b.append(node('small',String(i+1)),node('strong',pitchName(p)));bindKey(b,p);grid.append(b);});keys.append(grid);return;
    }
    const end=Math.min(127,start+(innerWidth>650?24:12));const pitches=Array.from({length:end-start+1},(_,i)=>start+i),white=pitches.filter(p=>![1,3,6,8,10].includes(p%12));const piano=node('div','','piano');keys.append(piano);
    white.forEach((p,i)=>{const b=button(pitchName(p),()=>{},false,'white-key'+(p%12===0?' root':''));b.style.left=(i/white.length*100)+'%';b.style.width=(100/white.length)+'%';const left=pitches.includes(p-1)&&[1,3,6,8,10].includes((p-1)%12)?29:0,right=pitches.includes(p+1)&&[1,3,6,8,10].includes((p+1)%12)?71:100;b.style.clipPath=`polygon(${left}% 0,${right}% 0,${right}% 62%,100% 62%,100% 100%,0 100%,0 62%,${left}% 62%)`;bindKey(b,p);piano.append(b);});
    pitches.filter(p=>[1,3,6,8,10].includes(p%12)).forEach(p=>{const index=white.findIndex(w=>w>p);const b=button('',()=>{},false,'black-key');b.style.left=((index-.29)/white.length*100)+'%';b.style.width=(.58/white.length*100)+'%';bindKey(b,p);piano.append(b);});
  }
  function play(rootNode) {
    const modes=options([['main',t('sound')],['envelope',t('envelope')],['filter',t('filter')],['voice',t('voice')],['effects',t('effects')],['mix',t('mix')]],module==='tone'?tone:module,key=>{endGraphicGesture?.();module=['envelope','filter'].includes(key)?'tone':key;if(module==='tone')tone=key;workspaceSig='';render();focus();},t('sound_editor'));modes.classList.add('module-buttons');rootNode.append(modes);
    if(module==='main') {
      const subtractive=state.session.parts[part].patch<128;
      portrait(rootNode);const readout=node('div','','note-readout');const notes=[...new Set((state.held||[]).filter(n=>n.part===part).map(n=>pitchName(n.pitch)))];readout.textContent=notes.length?notes.join(' · '):t('ready_to_play');readout.classList.toggle('sounding',!!notes.length);rootNode.append(readout);
      const row=node('div','','dials main-dials');(subtractive?['cutoff','resonance','delay','reverb']:part===0?['level','drive','delay','reverb']:['level','pan','delay','reverb']).forEach(k=>dial(k,row));rootNode.append(row);return;
    }
    sound(rootNode);
  }
  function variantName(i){return String.fromCharCode(65+i);}
  function selectionChanged(){focus();command('loop_range',{from:Math.min(...selectedBars),to:Math.max(...selectedBars)+1});}
  function duplicateMenu(){
    const body=sheet(t('copy_variant')),list=node('div','','variant-targets');
    state.session.patterns.forEach((p,i)=>{if(i===state.pattern)return;const occupied=p.clips.some(c=>c.notes.length);
      list.append(button(variantName(i)+(occupied?' · '+t('has_notes'):' · '+t('empty_variant')),()=>{const copy=()=>{command('duplicate',{pattern:i});closeSheet();};if(!occupied){copy();return;}const confirm=sheet(t('replace_variant',variantName(i))),row=node('div','','actions');row.append(button(t('cancel'),closeSheet),button(t('replace'),copy,false,'danger'));confirm.append(node('p',t('undo_clear')),row);}));
    });body.append(list);
  }
  function loops(rootNode) {
    const loop=state.loop||{},pending=loop.pending_from!=null,from=pending?loop.pending_from:loop.from,to=pending?loop.pending_to:loop.to;
    if(to)rootNode.append(node('p',t(to-from>1?'bars':'bar')+' '+(from+1)+(to>from+1?'–'+to:'')+(pending?' · '+t('next_bar'):''),'loop-caption'));

    const variants=node('div','','variant-grid');state.session.patterns.forEach((p,i)=>{
      const b=button('',()=>command('pattern',{pattern:i}),i===state.pattern,'variant-card'),empty=!p.clips.some(c=>c.notes.length);b.dataset.pattern=i;b.classList.toggle('queued',state.pending===i);b.classList.toggle('empty',empty);
      b.append(node('strong',variantName(i)),node('span',state.pending===i?t('next_bar'):i===state.pattern?t('playing_variant'):empty?t('empty_variant'):t('variant_bars',p.bars)));
      const notes=node('div','','variant-notes');p.clips.forEach((c,index)=>{const mark=node('i');mark.style.background=colors[index];mark.style.opacity=c.notes.length?'1':'.15';notes.append(mark);});b.append(notes);variants.append(b);
    });rootNode.append(variants);
    const tracks=node('div','','jam-tracks');partNames.forEach((name,i)=>{const p=state.session.parts[i],row=node('div','','jam-track');row.style.setProperty('--part',colors[i]);row.classList.toggle('excluded',state.session.parts.some(x=>x.solo)?!p.solo:p.muted);row.append(button(t(name),()=>setPart(i),part===i),button(t(p.muted?'mute_on':'mute'),()=>command('mute',{part:i}),p.muted),button(t('solo'),()=>command('solo',{part:i}),p.solo));tracks.append(row);});rootNode.append(tracks);
    const tools=node('div','','jam-tools');tools.append(button(t('copy_variant'),duplicateMenu),button(t('measure_gates'),()=>{arrange=!arrange;workspaceSig='';render();},arrange));const settings=button(t('loop_settings'),loopSettings);settings.dataset.settings='1';tools.append(settings);rootNode.append(tools);
    if(arrange)measureMatrix(rootNode);
  }
  function measureMatrix(rootNode){
    const matrix=node('div','','loop-matrix');matrix.style.setProperty('--bars',pattern().bars);
    partNames.forEach((name,p)=>{
      const row=node('div','','loop-row');row.style.setProperty('--part',colors[p]);
      const label=button(t(name),()=>setPart(p),p===part,'loop-part');row.append(label);
      const cells=node('div','','loop-cells');
      for(let i=0;i<pattern().bars;i++) {
        const c=pattern().clips[p],status=state.bar_states?.[state.pattern]?.[p]?.[i]||{muted:(c.muted_bars||[]).includes(i),queued:false};
        const b=button('',()=>command('bar_mute',{part:p,bar:i}),!status.muted,'bar-switch');b.dataset.bar=i;b.dataset.part=p;b.classList.toggle('queued',status.queued);
        b.setAttribute('aria-label',t(name)+' · '+t('bar')+' '+(i+1)+' · '+t(status.muted?'bar_off':'bar_on'));
        b.append(node('span',String(i+1)),node('small',t(status.queued?(status.muted?'queued_off':'queued_on'):(status.muted?'bar_off':'bar_on'))));
        const mini=svg('svg',{viewBox:'0 0 160 24','aria-hidden':'true'});
        c.notes.filter(n=>n[0]<(i+1)*384&&n[0]+n[1]>i*384).forEach(n=>mini.append(svg('rect',{x:4+(Math.max(n[0],i*384)-i*384)/384*152,y:3+(p===0?Math.max(0,drumPitches.indexOf(n[2])):127-n[2])%5*4,width:Math.max(2,(Math.min(n[0]+n[1],(i+1)*384)-Math.max(n[0],i*384))/384*152),height:2})));b.append(mini);cells.append(b);
      }
      row.append(cells,button(t('edit_notes'),()=>{setPart(p);selectedBars=[bar];setView('edit');},false,'loop-edit'));matrix.append(row);
    });rootNode.append(matrix,node('p',t('bar_switch_help'),'help'));
  }
  function loopSettings() {
    const body=sheet(t('loop_settings')),row=node('div','','menu-list');
    const tempo=node('input');tempo.type='number';tempo.min='40';tempo.max='240';tempo.value=state.session.bpm;tempo.disabled=state.running;tempo.setAttribute('aria-label',t('tempo'));tempo.onchange=()=>{const bpm=Number(tempo.value);if(Number.isInteger(bpm)&&bpm>=40&&bpm<=240)command('tempo',{bpm});};const timing=node('label',t('tempo'));timing.append(tempo);row.append(timing);
    row.append(options([1,2,4,8].map(i=>[i,i+' '+t('bars')]),pattern().bars,n=>command('bars',{bars:n}),t('bars')),
      options([[0,t('free')],[12,'1/32'],[24,'1/16'],[48,'1/8'],[96,'1/4']],state.session.grid,n=>command('grid',{grid:n}),t('quantize')),
      button(t('clear'),()=>{selectedBars=Array.from({length:pattern().bars},(_,i)=>i);clearMenu();}));
      body.append(row);
  }
  function fitNotes() {
    const notes=clip().notes;if(!notes.length){low=48;span=12;}else{low=Math.floor(Math.min(...notes.map(n=>n[2]))/12)*12;span=Math.min(128-low,Math.max(12,Math.ceil((Math.max(...notes.map(n=>n[2]))-low+1)/12)*12));}
    workspaceSig='';render();
  }
  function compose(rootNode) {
    const pat=pattern();bar=Math.max(0,Math.min(bar,pat.bars-1));selectedBars=selectedBars.filter(b=>b<pat.bars);if(!selectedBars.length)selectedBars=[bar];
    const toolbar=node('div','','compose-tools');toolbar.append(node('span',variantName(state.pattern)+' · '+t('bar')+' '+(bar+1),'range-label'),button(t('loop_settings'),loopSettings));
    if(part!==0)toolbar.append(button(t('fit_notes'),fitNotes),button(span>12?'−':'＋',()=>{span=span>12?12:24;low=Math.min(low,128-span);workspaceSig='';render();}));
    if(part!==0)toolbar.append(button(t('select'),()=>{selecting=!selecting;selected.clear();workspaceSig='';render();},selecting));
    toolbar.append(button(t('select_bars'),()=>{rangeMode=!rangeMode;workspaceSig='';render();},rangeMode),button(t('clear'),clearMenu));
    rootNode.append(toolbar);
    const bars=node('div','','bars');for(let i=0;i<pat.bars;i++) {
      const b=button('',e=>{if(rangeMode || e?.shiftKey)selectedBars=Array.from({length:Math.abs(i-selectedBars[0])+1},(_,j)=>Math.min(i,selectedBars[0])+j);else selectedBars=[i];bar=i;selected.clear();workspaceSig='';render();selectionChanged();},false,'bar-button');
      b.classList.toggle('selected',selectedBars.includes(i));b.dataset.bar=i;b.append(node('span',t('bar')+' '+(i+1)));
      let timer;b.onpointerdown=()=>{timer=setTimeout(()=>{selectedBars=Array.from({length:Math.abs(i-selectedBars[0])+1},(_,j)=>Math.min(i,selectedBars[0])+j);bar=i;workspaceSig='';render();selectionChanged();},500);};b.onpointerup=b.onpointercancel=()=>clearTimeout(timer);
      const mini=svg('svg',{viewBox:'0 0 160 16','aria-hidden':'true'});clip().notes.filter(n=>n[0]>=i*384&&n[0]<(i+1)*384).forEach(n=>mini.append(svg('rect',{x:(n[0]%384)/384*155,y:3,width:Math.max(2,n[1]/384*155),height:7,fill:colors[part]})));b.append(mini);bars.append(b);
    }rootNode.append(bars);
    const loop=state.loop||{to:0},pending=loop.pending_from!=null,from=pending?loop.pending_from:loop.from,to=pending?loop.pending_to:loop.to;
    if(to){const a=Math.min(pat.bars-1,from),b=Math.min(pat.bars,Math.max(a+1,to)),bracket=node('div','','loop-bracket'),region=node('i');bracket.style.gridTemplateColumns=`repeat(${pat.bars},1fr)`;region.style.gridColumn=`${a+1} / ${b+1}`;region.setAttribute('aria-label',t('repeat_selection',(a+1)+(b>a+1?'–'+b:'')));bracket.classList.toggle('queued',pending);bracket.append(region);rootNode.append(bracket);}
    if(part===0){drumGrid(rootNode);return;}
    const oct=node('div','','octaves');for(let o=0;o<=10;o++){const count=clip().notes.filter(n=>Math.floor(n[2]/12)===o).length;const b=button(pitchName(o*12)+(count?' · '+count:''),()=>{low=Math.min(116,o*12);span=Math.min(span,128-low);selected.clear();workspaceSig='';render();},o*12>=low&&o*12<low+span);b.classList.toggle('occupied',count>0);b.setAttribute('aria-label',t('octave_notes',o-1,count));oct.append(b);}rootNode.append(oct);
    pianoRoll(rootNode);
    const counts=[clip().notes.filter(n=>n[2]>=low+span).length,clip().notes.filter(n=>n[2]<low).length];
    const caption=node('div','','scope-caption');caption.append(node('span',pitchName(low)+' – '+pitchName(Math.min(127,low+span-1))));
    if(counts[0]||counts[1])caption.append(button(t('outside_notes',counts[0],counts[1]),fitNotes));else caption.append(node('span',t('edit_hint')));rootNode.append(caption);
    noteInspector(rootNode);
  }
  function drumGrid(rootNode) {
    const rows=node('div','','drum-grid');drumPitches.forEach((pitch,index)=>{
      const row=node('div','','drum-row'),steps=node('div','','steps');row.append(node('span',t(drumNames[index])),steps);
      for(let step=0;step<16;step++){const tick=bar*384+step*24,note=clip().notes.findIndex(n=>n[2]===pitch&&Math.round(noteTick(n)/24)===tick/24),b=button('',()=>note>=0?command('edit_note',{index:note,remove:1}):command('step',{pitch,tick,length:24}));b.setAttribute('aria-label',t(drumNames[index])+', '+t('step')+' '+(step+1));b.setAttribute('aria-pressed',String(note>=0));b.classList.toggle('on',note>=0);b.classList.toggle('beat',step%4===0);b.dataset.step=step;steps.append(b);}
      rows.append(row);
    });rootNode.append(rows);rootNode.append(node('p',t('drum_hint'),'help'));
  }
  function pianoRoll(rootNode) {
    const height=span*24,roll=svg('svg',{viewBox:`0 0 960 ${height+24}`,preserveAspectRatio:'none',class:'piano-roll',role:'img','aria-label':t('piano_roll')});rootNode.append(roll);
    for(let row=0;row<span;row++){const pitch=low+span-1-row;roll.append(svg('rect',{x:0,y:row*24,width:960,height:24,class:'row'+([1,3,6,8,10].includes(pitch%12)?' sharp':'')}),svg('line',{x1:42,x2:960,y1:(row+1)*24,y2:(row+1)*24,class:'row-line'}));const label=svg('text',{x:4,y:row*24+17});label.textContent=pitchName(pitch);roll.append(label);}
    for(let step=0;step<=16;step++){const x=44+step/16*908;roll.append(svg('line',{x1:x,x2:x,y1:0,y2:height,class:step%4===0?'bar-line':'beat-line'}));}
    const boxes=[];clip().notes.forEach((n,index)=>{const tick=noteTick(n);if(tick<bar*384||tick>=(bar+1)*384||n[2]<low||n[2]>=low+span)return;const x=44+(tick%384)/384*908,y=(low+span-1-n[2])*24,w=Math.max(9,Math.min(n[1]/384*908,952-x));const rect=svg('rect',{x,y:y+3,width:w,height:18,rx:2,class:'note'+(selected.has(index)?' selected':''),'data-index':index});roll.append(rect,svg('rect',{x:x+w-5,y:y+5,width:3,height:14,class:'handle'}));boxes.push({index,x,y,w,h:24,rect,n});});
    const cursor=svg('line',{x1:44,x2:44,y1:0,y2:height,class:'cursor','data-cursor':'roll'});roll.append(cursor);
    let drag;
    const coords=e=>{const r=roll.getBoundingClientRect();return{x:(e.clientX-r.left)/r.width*960,y:(e.clientY-r.top)/r.height*(height+24)};};
    roll.onpointerdown=e=>{
      e.preventDefault();roll.setPointerCapture(e.pointerId);const pt=coords(e);if(pt.x<44||pt.y>=height)return;
      const hit=boxes.slice().reverse().find(b=>pt.x>=b.x-3&&pt.x<=b.x+b.w+3&&pt.y>=b.y&&pt.y<b.y+24);
      editing++;drag={start:pt,client:{x:e.clientX,y:e.clientY},hit,moved:false,resize:hit&&pt.x>hit.x+hit.w-10,long:false};
      if(hit && !selecting){selected=new Set([hit.index]);drag.timer=setTimeout(()=>{if(drag&&!drag.moved){selecting=true;drag.long=true;selected.add(hit.index);}},500);}
      if(selecting&&!hit){drag.marquee=svg('rect',{x:pt.x,y:pt.y,width:0,height:0,class:'marquee'});roll.append(drag.marquee);}
    };
    roll.onpointermove=e=>{
      if(!drag)return;const pt=coords(e);drag.point=pt;if(Math.hypot(e.clientX-drag.client.x,e.clientY-drag.client.y)>4){drag.moved=true;clearTimeout(drag.timer);}
      if(drag.marquee){drag.marquee.setAttribute('x',Math.min(pt.x,drag.start.x));drag.marquee.setAttribute('y',Math.min(pt.y,drag.start.y));drag.marquee.setAttribute('width',Math.abs(pt.x-drag.start.x));drag.marquee.setAttribute('height',Math.abs(pt.y-drag.start.y));return;}
      if(!drag.hit||selecting||!drag.moved)return;
      const n=drag.hit.n,grid=state.session.grid||6,dt=Math.round((pt.x-drag.start.x)/908*384/grid)*grid,dp=Math.round((drag.start.y-pt.y)/24);
      const tick=drag.resize?n[0]:Math.max(0,Math.min(pattern().bars*384-1,n[0]+dt)),length=drag.resize?Math.max(grid,Math.min(pattern().bars*384,n[1]+dt)):n[1],pitch=Math.max(0,Math.min(127,n[2]+dp));
      drag.next={tick,length,pitch};drag.hit.rect.setAttribute('x',44+(tick%384)/384*908);drag.hit.rect.setAttribute('y',(low+span-1-pitch)*24+3);drag.hit.rect.setAttribute('width',Math.max(9,Math.min(length/384*908,952-(44+(tick%384)/384*908))));
    };
    const finish=e=>{
      if(!drag)return;const d=drag;drag=null;clearTimeout(d.timer);editing--;const pt=d.point||d.start;
      if(e.type==='pointercancel'){workspaceSig='';render();return;}
      if(d.marquee){const x=Math.min(pt.x,d.start.x),y=Math.min(pt.y,d.start.y),w=Math.abs(pt.x-d.start.x),h=Math.abs(pt.y-d.start.y);boxes.filter(b=>b.x+b.w>=x&&b.x<=x+w&&b.y+b.h>=y&&b.y<=y+h).forEach(b=>selected.add(b.index));}
      else if(d.hit){if(selecting&&!d.long){selected.has(d.hit.index)?selected.delete(d.hit.index):selected.add(d.hit.index);}else if(d.next)command('edit_note',Object.assign({index:d.hit.index},d.next));}
      else if(!selecting&&!d.moved){const grid=state.session.grid||6,tick=bar*384+Math.max(0,Math.min(383,Math.floor((pt.x-44)/908*384/grid)*grid)),pitch=Math.max(0,Math.min(127,low+span-1-Math.floor(pt.y/24)));command('edit_note',{index:-1,tick,pitch,length:Math.min(grid||24,pattern().bars*384),velocity:.8});}
      workspaceSig='';render();
    };roll.onpointerup=finish;roll.onpointercancel=finish;roll.onlostpointercapture=()=>{if(drag)finish({type:'pointercancel'});};
  }
  function noteInspector(rootNode) {
    selected=new Set([...selected].filter(i=>i>=0&&i<clip().notes.length));const row=node('div','','note-inspector');rootNode.append(row);
    if(!selected.size){row.append(node('span',t('tap_note'),'muted'));return;}
    row.append(node('span',t('selected_count',selected.size),'muted'));
    if(selected.size===1){const index=[...selected][0],n=clip().notes[index];[['pitch',n[2],0,127],['tick',n[0],0,pattern().bars*384-1],['length',n[1],1,pattern().bars*384]].forEach(([key,v,min,max])=>{const label=node('label',t(key)),input=document.createElement('input');input.type='number';input.min=min;input.max=max;input.value=v;input.setAttribute('aria-label',t(key));input.onchange=()=>command('edit_note',{index,[key]:input.value});label.append(input);row.append(label);});}
    row.append(button(t('delete_notes'),()=>{const indices=[...selected].join(',');selected.clear();command('delete_notes',{indices});}));
  }
  function clearMenu() {
    const start=Math.min(...selectedBars),count=Math.max(...selectedBars)-start+1,name=t(partNames[part]);const body=sheet(t('clear'));body.append(node('p',t('clear_preserves_sound')));
    const list=node('div','','menu-list');body.append(list);
    const clear=(scope)=>{closeSheet();selected.clear();command('clear',{scope,from_bar:start,bars:count}).then(s=>{if(s)message(t('cleared_undo'));});};
    list.append(button(t('clear_bars',start+1,start+count,name),()=>clear('bars')),button(t('clear_part',name,state.pattern+1),()=>clear('part')),button(t('clear_part_all',name),()=>confirmSheet(t('clear_part_all',name),()=>clear('part_all'))),button(t('clear_pattern',state.pattern+1),()=>confirmSheet(t('clear_pattern',state.pattern+1),()=>clear('pattern'))));
  }
  function portrait(rootNode) {
    const g=svg('svg',{viewBox:'0 0 960 240',class:'voice-portrait',role:'img','aria-label':t('voice_portrait')});
    g.append(svg('path',{d:'M45 120H160M800 120H915',class:'portrait-wire'}));
    for(let layer=0;layer<3;layer++)g.append(svg('path',{'data-signal':layer,class:'portrait-signal'}));
    const dial=svg('circle',{cx:480,cy:120,r:94,class:'portrait-ring'});g.append(dial);
    for(let i=0;i<12;i++){const a=i*Math.PI/6;g.append(svg('line',{x1:480+Math.cos(a)*101,y1:120+Math.sin(a)*101,x2:480+Math.cos(a)*107,y2:120+Math.sin(a)*107,class:'portrait-tick'}));}
    g.append(svg('circle',{cx:45,cy:120,r:5,class:'portrait-terminal'}),svg('circle',{cx:915,cy:120,r:5,class:'portrait-terminal'}));
    const title=svg('text',{x:480,y:127,'text-anchor':'middle',class:'portrait-note'});title.textContent='—';g.append(title);
    const caption=node('div','','portrait-caption');caption.append(node('span',t('voice_portrait')),node('span',t('hold_to_hear')));rootNode.append(g,caption);
  }
  // The picture is the control; readouts also expose each axis to keyboard/accessibility input.
  function playableGraphic(parent,keys,kind) {
    const group=node('div','','playable-graphic'),pad=node('div','','graphic-pad');pad.dataset.kind=kind;
    const g=svg('svg',{viewBox:kind==='effect'?'0 0 320 80':'0 0 960 240',preserveAspectRatio:'none',role:'img','aria-label':t(kind==='eq'?'eq':kind==='stereo'?'stereo':kind==='voice'?'voice_mode':kind==='hit'?'hit_envelope':kind==='filter'?'kit_filter':effect)});
    if(kind==='effect')g.dataset.fx=effect;else g.id='diagram';pad.append(g);group.append(pad);
    const row=node('div','','graphic-values');const outputs=[];
    keys.forEach(key=>{const n=node('div','','graphic-value');n.tabIndex=0;n.setAttribute('role','slider');n.dataset.parameter=key;n.setAttribute('aria-label',t(key));n.setAttribute('aria-valuemin',key.startsWith('eq_')?'-12':'0');n.setAttribute('aria-valuemax',key.startsWith('eq_')?'12':key==='glide_ms'?'2000':'100');
      n.append(node('span',(kind==='effect'&&key===effect?t('amount'):t(key))+(kind==='eq'||key==='level'||key==='feedback'||(kind==='hit'&&key==='decay')||(kind==='filter'&&key==='resonance')?' ↑':' →')),node('output'));row.append(n);outputs.push(n);
      n.onkeydown=e=>{if(!connected||!['ArrowUp','ArrowDown','ArrowLeft','ArrowRight','Home','End'].includes(e.key))return;e.preventDefault();const v=e.key==='Home'?0:e.key==='End'?1:value(key)+(['ArrowUp','ArrowRight'].includes(e.key)?1:-1)*(e.shiftKey ? .001 : .01);change(key,v,part);sendValue(key,part);};
      n.ondblclick=()=>{if(!connected)return;change(key,defaults[key],part);sendValue(key,part);};
    });group.append(row);parent.append(group);
    function refresh(){outputs.forEach((n,i)=>{const key=keys[i],v=value(key);n.querySelector('output').textContent=format(key,v);n.setAttribute('aria-valuenow',key.startsWith('eq_')?((v-.5)*24).toFixed(2):Math.round(v*(key==='glide_ms'?2000:100)));n.setAttribute('aria-valuetext',format(key,v));});updateDiagram();}
    function change(key,v,p){v=Math.max(0,Math.min(1,v));if(key==='glide_ms')state.voice_settings[p].glide_ms=Math.round(v*2000);else {state.session.parts[p].parameters[key]=v;if(p===0){if(['attack','decay'].includes(key))state.voice_settings[p].hit_shape=true;if(['cutoff','resonance'].includes(key))state.voice_settings[p].hit_filter=true;}}refresh();}
    function sendValue(key,p){if(key==='glide_ms')command('voice',{part:p,glide_ms:state.voice_settings[p].glide_ms});else command('parameter',{part:p,parameter:key,value:state.session.parts[p].parameters[key]});}
    let start=null,last=0,changed=new Set();
    function send(){if(!start)return;for(const key of changed)sendValue(key,start.part);changed.clear();}
    function finish(){if(!start)return;send();start=null;editing--;endGraphicGesture=null;workspaceSig='';render();}
    pad.onpointerdown=e=>{if(!keys.length||!connected||start||e.button>0)return;e.preventDefault();endGraphicGesture?.();const rect=pad.getBoundingClientRect();start={id:e.pointerId,x:e.clientX,y:e.clientY,w:rect.width,h:rect.height,part,values:keys.map(value),band:Math.max(0,Math.min(2,Math.round(((e.clientX-rect.left)/rect.width*960-160)/320)))};changed.clear();editing++;endGraphicGesture=finish;pad.setPointerCapture(e.pointerId);pad.classList.add('dragging');};
    pad.onpointermove=e=>{if(!start||e.pointerId!==start.id)return;if(start.part!==part){finish();return;}const dx=(e.clientX-start.x)/(start.w*.9),dy=(start.y-e.clientY)/(start.h*.8);
      const apply=(i,delta)=>{const key=keys[i],v=Math.max(0,Math.min(1,start.values[i]+delta));change(key,v,start.part);changed.add(key);};
      if(kind==='eq')apply(start.band,dy);else {apply(0,dx);if(keys.length>1)apply(1,dy);}
      refresh();if(performance.now()-last>=40){last=performance.now();send();}
    };
    const up=e=>{if(start&&e.pointerId===start.id){pad.classList.remove('dragging');finish();}};pad.onpointerup=up;pad.onpointercancel=up;pad.onlostpointercapture=up;
    pad.ondblclick=e=>{if(!keys.length||!connected)return;const rect=pad.getBoundingClientRect(),index=kind==='eq'?Math.max(0,Math.min(2,Math.round(((e.clientX-rect.left)/rect.width*960-160)/320))):0;const key=keys[index];change(key,defaults[key],part);sendValue(key,part);};
    refresh();return group;
  }
  function sound(rootNode) {
    if(module==='voice') {
      if(part===0){
        playableGraphic(rootNode,[],'hit');rootNode.append(node('p',t('drums_voice'),'help'));return;
      }
      const modes=options([['poly',t('poly')],['mono',t('mono')],['legato',t('legato')]],voice().mode,x=>{endGraphicGesture?.();command('voice',{mode:x});},t('voice_mode'));modes.classList.add('voice-modes');rootNode.append(modes);
      const can=state.capabilities.glide_parts.includes(part),poly=voice().mode==='poly';
      const graphic=playableGraphic(rootNode,can&&!poly?['glide_ms']:[],'voice');
      if(!poly&&can){const policy=options([['1',t('glide_held')],['0',t('glide_every')]],voice().overlap_only?'1':'0',v=>command('voice',{overlap_only:v}),t('overlap_only'));policy.classList.add('glide-policy');graphic.querySelector('.graphic-values').append(policy);}
      rootNode.append(node('p',t(poly?'poly_help':!can?'glide_engine':voice().mode==='legato'?'legato_help':'mono_help'),'help'));return;
    }
    if(module==='effects') {
      const tabs=node('div','','effect-tabs');['drive','chorus','delay','reverb'].forEach(fx=>{
        const b=button('',()=>{endGraphicGesture?.();effect=fx;workspaceSig='';render();focus();},effect===fx,'effect-tab');b.dataset.effect=fx;b.append(node('span',t(fx)),node('i','','effect-status'));b.classList.toggle('bypassed',voice().bypassed.includes(fx));tabs.append(b);
      });
      const bypassed=voice().bypassed.includes(effect),power=button('',()=>command('bypass',{effect}),!bypassed,'fx-power');power.setAttribute('aria-label',t(bypassed?'enable_effect':'bypass_effect',t(effect)));power.title=power.getAttribute('aria-label');const glyph=svg('svg',{viewBox:'0 0 24 24','aria-hidden':'true'});glyph.innerHTML='<path d="M12 2v10M6 5a9 9 0 1 0 12 0"/>';power.append(glyph);tabs.append(power);rootNode.append(tabs);
      const graphic=playableGraphic(rootNode,effect==='delay'?['delay','feedback']:[effect],'effect');graphic.classList.toggle('bypassed',bypassed);return;
    }
    if(module==='mix') {
      const tabs=node('div','','subtabs');[['stereo','stereo'],['eq','eq']].forEach(([key,label])=>tabs.append(button(t(label),()=>{endGraphicGesture?.();mix=key;workspaceSig='';render();focus();},mix===key)));rootNode.append(tabs);
      playableGraphic(rootNode,mix==='eq'?['eq_low','eq_mid','eq_high']:['pan','level'],mix);return;
    }
    if(part===0){
      const isFilter=tone==='filter',active=isFilter?voice().hit_filter:voice().hit_shape;
      const header=node('div','','hit-header');header.append(node('span',t(isFilter?'kit_filter':'hit_envelope')),button(t(active?'shaped_hit':'original_hit'),()=>command('hit',isFilter?{filter:active?'0':'1'}:{shape:active?'0':'1'}),active,'hit-toggle'));rootNode.append(header);
      playableGraphic(rootNode,isFilter?['cutoff','resonance']:['attack','decay'],isFilter?'filter':'hit');
      rootNode.append(node('p',t(isFilter?'kit_filter_help':'hit_envelope_help'),'help'));return;
    }
    if(state.session.parts[part].patch>=128){rootNode.append(node('p',t('engine_envelope'),'help'));const dials=node('div','','dials');['level','pan','delay','reverb'].forEach(k=>dial(k,dials));rootNode.append(dials);return;}
    const diagram=svg('svg',{viewBox:'0 0 960 220',class:'diagram',preserveAspectRatio:'none',id:'diagram',role:'img','aria-label':t(tone)});rootNode.append(diagram);
    const dials=node('div','','dials');(tone==='envelope'?['attack','decay','sustain','release']:['cutoff','resonance','lfo_rate','lfo_depth']).forEach(k=>dial(k,dials));dials.classList.add('tone-controls');rootNode.append(dials);rootNode.append(node('p',t(tone==='envelope'?'envelope_hint':'filter_hint'),'help'));updateDiagram();
  }
  function effectGraphic(g,fx) {
    g.replaceChildren();g.append(svg('path',{d:'M4 67H316',class:'graphic-axis'}));
    const curve=(fn,cls='wet')=>{let d='';for(let i=0;i<=100;i++){const x=i/100;d+=(i?'L':'M')+(8+x*304)+' '+fn(x);}g.append(svg('path',{d,class:cls}));};
    if(fx==='drive'){curve(x=>40-Math.sin(x*Math.PI*6)*24,'dry');curve(x=>{const dry=Math.sin(x*Math.PI*6),amount=value('drive');return 40-((1-amount)*dry+amount*Math.tanh(dry*(1+amount*12)))*24;});}
    else if(fx==='chorus'){for(let layer=-1;layer<=1;layer++)curve(x=>40-Math.sin(x*Math.PI*5+layer*value('chorus')*1.7)*18,layer===0?'dry':'wet');g.append(svg('circle',{cx:160,cy:40,r:3,class:'modulation'}));}
    else if(fx==='delay'){for(let i=0;i<7;i++){const h=i===0?52:48*value('delay')*Math.pow(value('feedback')*.85,i-1),x=12+i*46;g.append(svg('path',{d:`M${x} 67V${67-h}H${x+9}V67`,class:i?'wet':'dry'}));}}
    else {for(let i=0;i<46;i++){const x=9+i*6.6,h=(10+Math.abs(Math.sin(i*17.3))*45)*Math.exp(-i/(6+value('reverb')*34))*(i===0?1:value('reverb'));g.append(svg('path',{d:`M${x} ${40-h*.55}V${40+h*.55}`,class:i?'wet':'dry'}));}}
  }
  function envelopePoints() {
    const a=100+value('attack')*240,d=100+value('decay')*240,r=100+value('release')*240,total=a+d+r+240;
    const x1=35+a/total*890,x2=x1+d/total*890,x3=x2+240/total*890,y=175-value('sustain')*145;
    return {path:`M35 175L${x1} 30L${x2} ${y}L${x3} ${y}L925 175`,points:[[x1,30,'attack'],[x2,y,'decay'],[x3,y,'sustain'],[925,175,'release']]};
  }
  function updateDiagram(preserve=false) {
    if(module==='effects'){document.querySelectorAll('[data-fx]').forEach(g=>effectGraphic(g,g.dataset.fx));return;}
    const g=$('diagram');if(!g||!state)return;
    if(module==='voice'&&part!==0){
      g.replaceChildren();const v=voice(),poly=v.mode==='poly',legato=v.mode==='legato',glide=state.capabilities.glide_parts.includes(part)?v.glide_ms/2000*185:0;
      for(let i=0;i<3;i++){const x=65+i*285,y=160-i*53;g.append(svg('path',{d:`M${x} 205V${y}`,class:'voice-note'}));
        if(poly)g.append(svg('path',{d:`M${x} ${y}H${Math.min(915,x+430)}`,class:'voice-pitch'}));
      }
      if(!poly){g.append(svg('path',{d:`M65 160H350C${350+glide*.5} 160 ${350+glide*.5} 107 ${350+glide} 107H635C${635+glide*.5} 107 ${635+glide*.5} 54 ${635+glide} 54H915`,class:'voice-pitch'}));}
      const gate=poly?'M65 222H495M350 216H780M635 210H915':legato?'M65 222V210H915V222':'M65 222V210H330V222M350 222V210H615V222M635 222V210H915V222';
      g.append(svg('path',{d:gate,class:'voice-gate'}));return;
    }
    if(part===0 && (module==='voice'||module==='tone')){
      g.replaceChildren();g.append(svg('path',{d:'M40 195H920',class:'axis'}));
      if(module==='tone'&&tone==='filter'){
        const x=55+value('cutoff')*660,peak=value('resonance')*60;
        g.append(svg('path',{d:voice().hit_filter?`M40 65H${Math.max(40,x-55)}Q${x} ${65-peak} ${x+35} 80Q${x+95} 185 ${Math.min(920,x+210)} 195`:'M40 65H920',class:'response'}));
      }else{
        const shaped=module==='tone'&&voice().hit_shape,a=shaped?60+value('attack')*320:60,end=shaped?a+80+value('decay')*(800-a):880;
        g.append(svg('path',{d:`M40 195L${a} 45C${a+35} 150 ${a+(end-a)*.35} 185 ${end} 195`,class:'response'}));
        for(let i=0;i<65;i++){const x=45+i*13,amplitude=x<a?150*(x-40)/(a-40):150*Math.exp(-5*(x-a)/(end-a));g.append(svg('path',{d:`M${x} ${195-amplitude*.5*(1+Math.sin(i*2.7))}V195`,class:'hit-wave'}));}
      }return;
    }
    if(preserve){const e=envelopePoints();g.querySelector('.envelope').setAttribute('d',e.path);e.points.forEach(([x,y,key])=>g.querySelectorAll('[data-handle="'+key+'"]').forEach(n=>{n.setAttribute('cx',x);n.setAttribute('cy',y);}));return;}
    g.replaceChildren();g.append(svg('line',{x1:35,x2:925,y1:175,y2:175,class:'axis'}));
    if(module==='mix') {
      g.replaceChildren();g.append(svg('path',{d:'M40 120H920',class:'axis'}));
      if(mix==='eq'){
        const y=p=>120-(value(p)-.5)*160,l=y('eq_low'),m=y('eq_mid'),h=y('eq_high');
        g.append(svg('path',{d:`M40 ${l}H160C320 ${l} 320 ${m} 480 ${m}C640 ${m} 640 ${h} 800 ${h}H920`,class:'response'}));
        ['eq_low','eq_mid','eq_high'].forEach((p,i)=>{const x=160+i*320;g.append(svg('line',{x1:x,x2:x,y1:120,y2:y(p),class:'eq-stem'}),svg('circle',{cx:x,cy:y(p),r:10,class:'response-dot'}));});
      } else {
        const x=80+value('pan')*800,y=200-value('level')*160;
        g.append(svg('path',{d:`M80 210H880M480 30V210M${x} 210V${y}`,class:'axis'}),svg('path',{d:`M80 210L${x} ${y}L880 210`,class:'response'}),svg('circle',{cx:x,cy:y,r:11,class:'response-dot'}));
      }return;
    }
    if(tone==='filter') {const x=55+value('cutoff')*660,peak=value('resonance')*75;g.append(svg('path',{d:`M35 65H${Math.max(35,x-55)}Q${x} ${65-peak} ${x+35} 80Q${x+95} 170 ${Math.min(925,x+210)} 175`}));return;}
    const e=envelopePoints();g.append(svg('path',{d:e.path,class:'envelope'}));
    e.points.forEach(([x,y,key])=>{
      const dot=svg('circle',{cx:x,cy:y,r:6,class:'handle','data-handle':key}),target=svg('circle',{cx:x,cy:y,r:27,class:'target','data-handle':key});g.append(dot,target);
      const label=svg('text',{x:Math.max(60,Math.min(895,x)),y:205,'text-anchor':'middle'});label.textContent=t(key);g.append(label);
      let start,last=0,final;
      target.onpointerdown=ev=>{ev.preventDefault();target.setPointerCapture(ev.pointerId);start={x:ev.clientX,y:ev.clientY,v:value(key)};editing++;};
      target.onpointermove=ev=>{if(!start)return;final=Math.min(1,Math.max(0,start.v+(key==='sustain'?start.y-ev.clientY:ev.clientX-start.x)/160));state.session.parts[part].parameters[key]=final;updateDiagram(true);if(performance.now()-last>60){last=performance.now();command('parameter',{parameter:key,value:final});}};
      const finish=()=>{if(!start)return;start=null;editing--;if(final!==undefined)command('parameter',{parameter:key,value:final});workspaceSig='';render();};target.onpointerup=finish;target.onpointercancel=finish;target.onlostpointercapture=finish;
    });
  }
  function sheet(title) {
    const overlay=$('modal');overlay.hidden=false;overlay.replaceChildren();const body=node('section','','sheet');body.setAttribute('role','dialog');body.setAttribute('aria-modal','true');body.setAttribute('aria-label',title);const head=node('div','','sheet-head');head.append(node('h2',title),button(t('close'),closeSheet));body.append(head);overlay.append(body);return body;
  }
  function closeSheet(){ if(state?.audition)command('stop'); $('modal').hidden=true;$('modal').replaceChildren(); }
  function confirmSheet(label,action) {const body=sheet(t('confirm'));body.append(node('p',label),node('p',t('undo_clear')));const row=node('div','','actions');row.append(button(t('cancel'),closeSheet),button(t('clear'),action,false,'danger'));body.append(row);}
  async function saveSong(as=false,after=null) {
    const body=sheet(t(as?'save_as':'save')),input=document.createElement('input');input.type='text';input.maxLength=80;input.value=state.session.name;input.setAttribute('aria-label',t('song_name'));body.append(input);const row=node('div','','actions');row.append(button(t('cancel'),closeSheet),button(t('save'),async()=>{if(!input.value.trim()){input.focus();message(t('name_required'));return;}const result=await command(as?'save_as':'save',{name:input.value.trim()});if(result){closeSheet();message(t('saved'));if(after)after();}},false,'primary'));body.append(row);setTimeout(()=>input.focus(),50);
  }
  function guard(action) {
    if(!state.dirty){action();return;}
    const body=sheet(t('unsaved'));body.append(node('p',t('unsaved_help')));const row=node('div','','actions');row.append(button(t('cancel'),closeSheet),button(t('discard'),()=>{closeSheet();action();}),button(t('save'),()=>saveSong(false,action),false,'primary'));body.append(row);
  }
  function demoMenu() {
    const body=sheet(t('demo_jams'));body.append(button(t('new_song'),newSong),node('p',t('demo_help')));
    const demos=state.demos||[];
    if(!demos.length){body.append(node('p',t('room_upgrade')));return;}
    demos.forEach(demo=>{
      const card=node('article','','demo-card');card.dataset.demo=demo.id;
      const load=button(t(demo.title),()=>guard(()=>{
        closeSheet();selected.clear();
        command('starter',{demo:demo.id}).then(result=>{if(result){module='main';setPart(3);setView('play');message(t('demo_loaded'));}});
      }));
      load.append(node('small',demo.bpm+' bpm · '+demo.bars+' '+t('bars')));card.append(load,node('p',t(demo.description)));body.append(card);
    });
  }
  function newSong(){guard(()=>{closeSheet();selected.clear();command('new');});}
  function songMenu() {
    const body=sheet(t('song')),list=node('div','','menu-list');body.append(node('p',t('preview_storage')),list);
    list.append(button(t('new_song'),newSong),button(t('demo_jams'),demoMenu),button(t('save'),()=>state.song_id&&state.session.name?command('save',{name:state.session.name}).then(s=>{if(s){closeSheet();message(t('saved'));}}):saveSong(false)),button(t('save_as'),()=>saveSong(true)),button(t('open'),openSongs));
  }
  function openSongs() {
    const body=sheet(t('open'));
    if(!state.songs.length){body.append(node('p',t('no_songs')));return;}
    state.songs.forEach(song=>{
      const row=node('div','','song-row'),copy=node('span',song.name||t('untitled'));copy.append(node('small',new Date(song.modified).toLocaleString()));row.append(copy,button(t('open'),()=>guard(()=>{closeSheet();selected.clear();command('load',{id:song.id});})));body.append(row);
    });
  }
  function resetSound(all) {
    const restore=()=>{closeSheet();command('reset_sound',{scope:all?'all':'part'}).then(result=>{if(result)message(t(all?'reset_all_done':'reset_part_done'));});};
    if(!all){restore();return;}
    const body=sheet(t('reset_all_title'));body.append(node('p',t('reset_sound_help')));
    const row=node('div','','actions');row.append(button(t('cancel'),closeSheet),button(t('reset_all'),restore,false,'primary'));body.append(row);
  }
  function mainMenu() {
    const body=sheet(t('menu')),list=node('div','','menu-list');list.append(button(t('new_song'),newSong),button(t('song'),songMenu),button(t('reset_all'),()=>resetSound(true)),button(t('controllers'),controllersMenu),button(t('setup'),setup),button(t('back'),()=>{releaseAll();command(state.output==='room'?'disconnect':'stop').then(()=>window.PolyoramaInstrument?.close());}));body.append(list);
  }
  function soundMenu() {
    const body=sheet(t('choose_sound'));body.append(options(part===0?[[258,t('drums')]]:[[0,t('subtractive')],[4,t('strings_sound')],[7,t('pluck')],[128,t('fm')],[256,t('piano')]],state.session.parts[part].patch,n=>{command('patch',{patch:n});closeSheet();},t('sound')));
  }
  function outputMenu() {
    const body=sheet(t('output')),list=node('div','','menu-list');body.append(node('p',t('output_help')),list);
    (window.PolyoramaInstrument?['room','phone']:['room']).forEach(output=>list.append(button(t('output_'+output),()=>{if(output===(state.output||'phone')){closeSheet();return;}if(window.PolyoramaInstrument?.output){releaseAll();command('disconnect').then(()=>PolyoramaInstrument.output(output));}else message(t('native_output_only'));},output===(state.output||'phone'))));
  }
  function controllersMenu() {
    const body=sheet(t('controllers'));body.dataset.controllerSheet='true';body.append(node('p',t('controllers_help')));
    const devices=state.controllers||[];
    if(!devices.some(c=>c.connected))body.append(node('p',t(state.output==='room'?'room_keyboard_hint':'connect_keyboard'),'help'));
    devices.forEach(device=>{
      const row=node('div','','controller-card');row.append(node('h3',device.label),node('small',t(device.connected?'connected':'disconnected')),
        options([[-1,t('follow_part')],...partNames.map((p,i)=>[i,t('lock_part',t(p))])],device.follow?-1:device.part,target=>command('controller_assign',{id:device.id,target}),t('controller_part')),
        button(t(device.learning?'cancel_learn':'learn_cc'),()=>{if(device.learning){command('controller_learn',{id:device.id,parameter:''}).then(controllersMenu);return;}const learn=sheet(t('learn_cc'));learn.append(node('p',t('learn_help')),options([['',t('choose_control')],...Object.keys(defaults).filter(p=>p!=='glide_ms').map(p=>[p,t(p)])],'',parameter=>{if(parameter)command('controller_learn',{id:device.id,parameter}).then(()=>{closeSheet();message(t('move_control'));});},t('choose_control')));}));
      const controls=node('div','','controller-tools');
      controls.append(button(t('learn_button'),()=>{const b=sheet(t('learn_button'));const items=node('div','','choice-set');['play','record','undo','mute','solo','next_part','previous_part','next_pattern','visual_toggle','modifier'].forEach(control=>items.append(button(t(control),()=>command('controller_action',{id:device.id,control}).then(()=>{controllersMenu();message(t('press_control'));}))));b.append(items);}),button(t('command_chord'),()=>command('controller_trigger',{id:device.id,stage:'learn'}).then(controllersMenu)));
      if(device.learning)controls.append(button(t('cancel_learn'),()=>command('controller_action',{id:device.id,control:''}).then(controllersMenu)));
      if(device.trigger_stage){controls.append(node('p',t(device.trigger_stage==='confirm'?'confirm_chord':'play_two_keys')+' '+(device.candidate||[]).map(pitchName).join(' + ')));if(device.trigger_stage==='confirm')controls.append(button(t('confirm'),()=>command('controller_trigger',{id:device.id,stage:'confirm'}).then(controllersMenu)));controls.append(button(t('cancel'),()=>command('controller_trigger',{id:device.id,stage:'cancel'}).then(controllersMenu)));}
      if((device.trigger||[]).length===2)controls.append(node('p',t('chord_help')+' '+device.trigger.map(pitchName).join(' + ')),button(t('remove_chord'),()=>command('controller_trigger',{id:device.id,stage:'remove'}).then(controllersMenu)));
      row.append(controls);body.append(row);
    });
    if(state.output!=='room') {
      body.append(button(t('scan_midi'),()=>{window.PolyoramaInstrument?.scanMidi?.();message(t('midi_scanning'));}));
      (state.ble_devices||[]).forEach(device=>body.append(button(device.label,()=>command('controller_ble',{id:device.id}).then(closeSheet))));
      if(state.midi_error)body.append(node('p',t(state.midi_error),'help'));
    }
    body.append(node('p',t('pitch_bend_limit'),'help'));
  }
  function setup() {
    const body=sheet(t('setup'));body.append(node('p',t(state.output==='room'?'room_output_help':'phone_help')));if(state.output!=='room')body.append(button(t('listening_tests'),listeningTests));else body.append(button(t('kinect_expression'),()=>command('kinect',{on:state.kinect?.enabled?'0':'1'}).then(setup),!!state.kinect?.enabled));

  }
  function listeningTests() {
    const body=sheet(t('listening_tests'));body.append(node('p',t('tests_help')));const buttons=node('div','','test-buttons');
    ['sounds','envelope','dry','wet','session'].forEach(id=>buttons.append(button(t('test_'+id),async()=>{const result=await command('audition',{id});if(result){message(t('test_playing'));}})));buttons.append(button(t('stop'),()=>command('stop')));body.append(buttons);
  }
  function render() {
    if(!state?.session||lightOpen)return;
    document.documentElement.style.setProperty('--part',colors[part]);$('workspace').dataset.view=view;
    document.body.dataset.view=view;document.body.dataset.editor=module==='tone'?tone:module;
    $('partHeading').textContent=t(partNames[part]);
    $('soundName').textContent=t(state.session.parts[part].patch===258?'drums':state.session.parts[part].patch===256?'piano':state.session.parts[part].patch>=128?'fm':'subtractive');
    $('setupButton').textContent=t(state.output==='room'?'room_instrument':'phone_instrument');
    const connected=(state.controllers||[]).filter(c=>c.connected),keysVisible=view==='play'&&(touchOpen===null?!connected.length:touchOpen);
    document.querySelector('.playing').hidden=!keysVisible;document.body.classList.toggle('keys-open',keysVisible);
    $('touchToggle').hidden=view!=='play';$('demoButton').hidden=view!=='play';$('touchToggle').classList.toggle('active',keysVisible);
    $('controllerStatus').hidden=view==='loops'&&!connected.length;document.querySelector('.mix-strip').hidden=view==='loops'&&!connected.length&&!state.session.parts.some(p=>p.solo);
    $('controllerStatus').textContent=connected.length?connected.map(c=>c.label+' · '+t(partNames[c.part])).join(' / '):t(state.output==='room'?'room_keyboard_hint':'touch_hint');
    const readout=document.querySelector('.note-readout');if(readout){const notes=[...new Set((state.held||[]).filter(n=>n.part===part).map(n=>pitchName(n.pitch)))];readout.textContent=notes.length?notes.join(' · '):t('ready_to_play');readout.classList.toggle('sounding',!!notes.length);}
    if(view==='loops'){$('loopOptions').replaceChildren(options([1,2,4,8].map(n=>[n,n]),pattern().bars,n=>command('bars',{bars:n}),t('bars')));$('loopOptions').className='loop-lengths';}
    $('loopSettings').hidden=true;document.querySelector('.pattern-strip').hidden=true;$('mixControls').hidden=view==='loops';
    $('play').textContent=t(state.running?'stop':'play');$('play').classList.toggle('active',state.running);$('record').classList.toggle('active',state.recording);$('record').textContent=t(state.recording?'recording':'record');
    $('undo').disabled=!state.can_undo;$('redo').disabled=!state.can_redo;$('tempo').disabled=state.running;if(document.activeElement!==$('tempo'))$('tempo').value=state.session.bpm;
    $('resetAll').disabled=!state.capabilities?.reset_sound;
    const solos=state.session.parts.map((p,i)=>p.solo?i:-1).filter(i=>i>=0);const sig=JSON.stringify([part,state.session.parts.map(p=>[p.muted,p.solo]),!!state.capabilities?.reset_sound]);
    if(sig!==partSig){partSig=sig;$('parts').replaceChildren(...partNames.map((name,i)=>{const p=state.session.parts[i],b=button('',()=>setPart(i),part===i,'part');b.style.setProperty('--part',colors[i]);b.append(node('strong',t(name)));const line=node('small');if(p.solo)line.append(node('span',t('solo_on'),'tag'));if(p.muted)line.append(node('span',t('muted'),'tag'));if(!p.solo&&solos.length)b.classList.add('excluded');line.append(node('span',!p.solo&&solos.length?t('excluded'):String(i+1).padStart(2,'0')));b.append(line);return b;}));}
    if(mixSig!==sig){mixSig=sig;
    $('soloSummary').replaceChildren();if(solos.length)$('soloSummary').append(node('span',t('solo_summary',solos.map(i=>t(partNames[i])).join(' + '))),button(t('clear_solos'),()=>command('clear_solos')));
    const current=state.session.parts[part],reset=button(t('reset_part'),()=>resetSound(false),false,'reset-part');reset.disabled=!state.capabilities?.reset_sound;$('mixControls').replaceChildren(reset,button(t(current.muted?'mute_on':'mute'),()=>command('mute'),current.muted),button(t(current.solo?'solo_on':'solo'),()=>command('solo'),current.solo));
    }
    if(!$('views').children.length)$('views').replaceChildren(...['play','edit','loops'].map(v=>button(t(v==='play'?'sound_surface':v==='edit'?'compose':'jam'),()=>setView(v))));[...$('views').children].forEach((b,i)=>{const active=['play','edit','loops'][i]===view;b.classList.toggle('active',active);b.setAttribute('aria-pressed',String(active));});
    const next=JSON.stringify([part,view,bar,selectedBars,low,span,[...selected],selecting,module,tone,effect,mix,state.revision,state.pattern,state.pending,state.session,state.voice_settings,state.bar_states,state.loop]);
    if(next!==workspaceSig && !editing && !document.querySelector('#workspace input:focus')){workspaceSig=next;$('workspace').replaceChildren();({play,loops,edit:compose}[view])($('workspace'));}
    const patternSignature=JSON.stringify([state.pattern,state.pending,state.session.patterns.map(p=>p.clips.some(c=>c.notes.length))]);
    if(patternSignature!==patternsSig){patternsSig=patternSignature;
    $('patterns').replaceChildren(...state.session.patterns.map((p,i)=>{const b=button(String(i+1)+(state.pending===i?' ·':''),()=>{selected.clear();bar=0;selectedBars=[0];command('pattern',{pattern:i});},i===state.pattern);b.classList.toggle('has-notes',p.clips.some(c=>c.notes.length));b.setAttribute('aria-label',t('pattern')+' '+(i+1));return b;}));
    }
    const commands=(state.controllers||[]).filter(c=>c.command);$('commandLegend').hidden=!commands.length;$('commandLegend').textContent=t('command_legend');
    renderKeys();if(state.error)message(t(state.error));window.previewReady=true;
  }
  function animate() {
    if(state&&!lightOpen){const now=state.show_ms+performance.now()-received,tick=(now-state.start_ms)*state.session.bpm*96/60000,total=pattern().bars*384,phase=state.running?Math.max(0,tick%total)/total:0;
      const loop=state.loop||{from:0,to:0},future=loop.pending_from!=null&&now>=loop.at_ms,from=future?loop.pending_from:loop.from,to=future?loop.pending_to:loop.to,origin=future?loop.at_ms:state.start_ms;
      const a=to?Math.min(from*384,total-384):0,length=to?Math.min(to*384,total)-a:total,elapsed=(now-origin)*state.session.bpm*96/60000,pos=a+((elapsed%length)+length)%length,visualPhase=state.running?pos/total:0;
      if(state.recording)$('record').textContent=t(tick<0?'record_armed':'recording');
      $('position').textContent=state.running&&tick<0?String(Math.ceil(-tick/96)):(Math.floor(visualPhase*total/384)+1)+':'+(Math.floor(visualPhase*total/96)%4+1);
      document.querySelectorAll('[data-cursor]').forEach(n=>{const x=n.dataset.cursor==='roll'?44+((pos%384+384)%384)/384*908:25+visualPhase*900;n.setAttribute('x1',x);n.setAttribute('x2',x);n.style.opacity=state.running&&tick>=0?'1':'.15';});
      document.querySelectorAll('[data-step]').forEach(b=>b.classList.toggle('current',state.running&&+b.dataset.step===Math.floor(((pos%384+384)%384)/24)));
      document.querySelectorAll('[data-bar]').forEach(b=>b.classList.toggle('current',state.running&&+b.dataset.bar===Math.floor(visualPhase*total/384)));
      document.querySelectorAll('.modulation').forEach(n=>n.setAttribute('cx',160+Math.sin(performance.now()*.00314159)*value('chorus')*50));
      const notes=(state.held||[]).filter(n=>n.part===part),time=performance.now()*.001;
      document.querySelectorAll('[data-signal]').forEach(path=>{const layer=+path.dataset.signal,amount=notes.length?1:.18;let d='';for(let i=0;i<=140;i++){const x=160+i/140*640,envelope=Math.sin(i/140*Math.PI),wave=Math.sin(i*.15*(1+layer*.13)+(notes.length?time*2:0));const y=120+wave*envelope*(30+value('cutoff')*38)*amount;d+=(i?'L':'M')+x.toFixed(1)+' '+y.toFixed(1);}path.setAttribute('d',d);});
      const n=document.querySelector('.portrait-note');if(n)n.textContent=notes.length?[...new Set(notes.map(n=>pitchName(n.pitch)))].slice(0,3).join(' · '):'—';
      const envelope=document.querySelector('#diagram .envelope');if(envelope){
        envelope.classList.toggle('sounding',notes.length>0);const gate=gates[part],points=envelopePoints().points;
        const seconds=k=>.005*Math.pow(1000,value(k)),elapsed=Math.max(0,(now-gate.at)/1000),a=seconds('attack'),d=seconds('decay'),r=seconds('release'),sustain=value('sustain');
        const level=t=>t<a?t/a:t<a+d?1-(1-sustain)*(t-a)/d:sustain;
        let amplitude=level(elapsed),x=elapsed<a?35+(points[0][0]-35)*elapsed/a:elapsed<a+d?points[0][0]+(points[1][0]-points[0][0])*(elapsed-a)/d:points[1][0]+(points[2][0]-points[1][0])*.5;
        if(gate.off){const phase=Math.min(1,(now-gate.off)/1000/r);amplitude=level((gate.off-gate.at)/1000)*(1-phase);x=points[2][0]+(925-points[2][0])*phase;}
        let dot=document.querySelector('.envelope-live');if(!dot){dot=svg('circle',{r:7,class:'envelope-live'});envelope.parentNode.append(dot);}dot.setAttribute('cx',x);dot.setAttribute('cy',175-amplitude*145);dot.style.opacity=gate.at && (!gate.off || now-gate.off<r*1000)?'1':'0';
      }
    }requestAnimationFrame(animate);
  }
  async function poll(){if(busy||document.hidden)return;busy=true;try{let s=await transport('GET','/api/instrument');if(mustRelease){const released=await transport('POST','/api/instrument',new URLSearchParams({action:'disconnect',source}).toString());if(released.session)s=released;mustRelease=false;}accept(s);connection(true);}catch(e){if(connected)connectionEpoch++;connection(false,e.message);}finally{busy=false;}}
  $('reconnect').onclick=()=>poll();$('loginLink').href='/';
  $('play').onclick=()=>command('play');$('record').onclick=()=>command('record');$('undo').onclick=()=>{selected.clear();command('undo');};$('redo').onclick=()=>{selected.clear();command('redo');};$('tempo').onchange=()=>command('tempo',{bpm:$('tempo').value});
  $('resetAll').onclick=()=>resetSound(true);$('demoButton').onclick=demoMenu;$('menuButton').onclick=mainMenu;$('setupButton').onclick=outputMenu;$('soundButton').onclick=soundMenu;$('touchToggle').onclick=()=>{releaseAll();touchOpen=document.querySelector('.playing').hidden;render();};
  $('octaveDown').onclick=()=>{releaseAll();playingOctave=Math.max(-1,playingOctave-1);keySig='';renderKeys();};$('octaveUp').onclick=()=>{releaseAll();playingOctave=Math.min(8,playingOctave+1);keySig='';renderKeys();};
  $('surfaceMode').onclick=()=>{releaseAll();scalePads=!scalePads;keySig='';renderKeys();};$('copyPattern').onclick=duplicateMenu;
  window.addEventListener('blur',releaseAll);document.addEventListener('visibilitychange',()=>{if(document.hidden)releaseAll();else poll();});window.addEventListener('resize',()=>{keySig='';renderKeys();});
  window.addEventListener('keydown',e=>{if(e.key==='Escape')closeSheet();});
  window.polyoramaReady=async auth=>{if(auth)token=auth;if(ready)return;ready=true;try{const all=await(await fetch('/i18n.json')).json();dictionary=all[(navigator.language||'en').split('-')[0]]||all.en||{};}catch(_){}
    document.querySelectorAll('[data-t]').forEach(n=>n.textContent=t(n.dataset.t));$('tempo').setAttribute('aria-label',t('tempo'));$('octaveDown').setAttribute('aria-label',t('octave_down'));$('octaveUp').setAttribute('aria-label',t('octave_up'));$('parts').setAttribute('aria-label',t('parts'));
    await poll();if(!window.PolyoramaInstrument && state && (!state.active || !state.preview))await command('open');if(state)focus();setInterval(poll,250);requestAnimationFrame(animate);
  };setTimeout(window.polyoramaReady,200);
})();
