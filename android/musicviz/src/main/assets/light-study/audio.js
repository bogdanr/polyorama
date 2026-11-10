// One existing AMY engine. Four native post-FX stems feed standard browser analysers.
export class StudyAudio {
 constructor(){this.context=null;this.ready=false;this.audible=false;this.signatures=[];this.readings=[];this.observation=null;this.chunks=0;this.lastError='';}
 async enable(model){
  if(!isSecureContext)throw Error('Audio needs localhost or HTTPS. The visual preview works on the LAN.');
  if(this.ready){await this.context.resume();return;}
  if(this.context)await this.context.close();
  this.context=new AudioContext({sampleRate:48000,latencyHint:'interactive'});await this.context.resume();
  await this.context.audioWorklet.addModule('/engine/synth-worklet.js');
  const r=await fetch('/engine/polysynth.wasm');if(!r.ok)throw Error('Build the AMY web engine first.');
  this.node=new AudioWorkletNode(this.context,'polysynth',{numberOfInputs:0,numberOfOutputs:4,outputChannelCount:[1,1,1,1],processorOptions:{wasm:await r.arrayBuffer(),voices:8,raw:true,stems:true}});
  this.master=this.context.createGain();this.master.gain.value=0;this.master.connect(this.context.destination);this.mix=this.context.createAnalyser();this.mix.fftSize=2048;this.mix.connect(this.master);this.mixWave=new Float32Array(2048);
  this.channels=model.parts.map((part,i)=>{const analyser=this.context.createAnalyser();analyser.fftSize=8192;analyser.smoothingTimeConstant=.55;analyser.minDecibels=-90;analyser.maxDecibels=-6;const gain=this.context.createGain();this.node.connect(analyser,i);analyser.connect(gain).connect(this.mix);return {analyser,gain,wave:new Float32Array(8192),fft:new Float32Array(4096)};});
  await new Promise((resolve,reject)=>{const timeout=setTimeout(()=>reject(Error('AMY startup timed out')),10000);this.node.port.onmessage=e=>{const m=e.data;if(m.ready){clearTimeout(timeout);resolve();}if(m.error){clearTimeout(timeout);reject(Error(m.error));}if(m.pcm)this.chunks++;if(m.light)this.observation={at:performance.now(),raw:m.light};};});
  for(let i=0;i<4;i++){const d=model.parts[i].descriptor;this.send(`i${20+i}iv${i===0||i===1||i===3?1:3}K${d.patch}y${4+i}if${i===0?11:8}Z`);}
  this.ready=true;this.signatures=[];this.model=model;model.events=[];
  this.sync(model); // Restore held visual notes if audio was enabled midway through a gesture.
  for(let i=0;i<4;i++)for(const n of model.parts[i].notes)if(n.off==null)this.note({part:i,pitch:n.pitch,on:true,velocity:n.velocity});
 }
 send(wire){this.node?.port.postMessage({wire});}
 note(e){this.send(`i${20+e.part}n${e.pitch}l${e.on?e.velocity:0}Z`);}
 setAudible(on){this.audible=on;if(this.master)this.master.gain.setTargetAtTime(on?.8:0,this.context.currentTime,.025);}
 silence(){for(let i=0;i<4;i++)for(const n of this.model?.parts[i].notes||[])this.note({part:i,pitch:n.pitch,on:false});if(this.master)this.master.gain.setTargetAtTime(0,this.context.currentTime,.01);}
 sync(model){
  if(!this.ready){model.events=[];return;}
  for(let i=0;i<4;i++){
   const lane=model.parts[i],p=lane.p,key=JSON.stringify(p);
   if(key!==this.signatures[i]){this.signatures[i]=key;const id=20+i,bus=4+i;
    const adsr=`A${(p.attack*1000).toFixed(2)},1,${(p.decay*1000).toFixed(2)},${i===0?0:p.sustain},${i===0?0:(p.release*1000).toFixed(2)},0`;
    const filter=`G${p.filter?(i===0?1:4):0}F${p.cutoff.toFixed(2)}R${(.7+p.resonance*5).toFixed(3)}`;
    if(i===0){for(let osc=0;osc<32;osc++)this.send(`i${id}v${osc}${p.shape?adsr:'A0,1,0,1,0,0'}${filter}Z`);}
    else this.send(`i${id}v0${adsr}${filter}Z`);
    this.send(`i${id}iV${(p.level*.7).toFixed(4)}Zy${bus}M${(p.delay*.6).toFixed(4)},${(p.time*1000).toFixed(2)},1000,${(p.feedback*.85).toFixed(4)},0.5Zy${bus}h${(p.reverb*.5).toFixed(4)},0.75,0.5,3000Zy${bus}k${(p.chorus*.5).toFixed(4)},40,0.5,0.5Zy${bus}GC${p.drive>0?1:0}GD${(1+p.drive*12).toFixed(3)}GM${p.drive.toFixed(3)}Z`);
   }
   this.channels[i].gain.gain.setTargetAtTime(lane.muted?0:1,this.context.currentTime,.015);
  }
  for(const e of model.events)this.note(e);model.events=[];
  this.mix.getFloatTimeDomainData(this.mixWave);let mixPeak=0;for(const value of this.mixWave)mixPeak=Math.max(mixPeak,Math.abs(value));this.masterPeak=mixPeak;
  this.readings=this.channels.map((c,i)=>{c.analyser.getFloatTimeDomainData(c.wave);c.analyser.getFloatFrequencyData(c.fft);let sum=0,peak=0;for(const v of c.wave){sum+=v*v;peak=Math.max(peak,Math.abs(v));}const raw=this.observation?.raw,base=i*195;return {wave:c.wave,fft:c.fft,rms:Math.sqrt(sum/c.wave.length),peak,source:raw?.[base]||0,filtered:raw?.[base+65]||0,output:raw?.[base+130]||0,at:model.now};});
 }
}
