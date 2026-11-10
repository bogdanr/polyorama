#!/usr/bin/env python3
"""Muted real-AMY vector atlas checks. No phones/projectors contacted. Set DATA TMPDIR."""
import importlib.util,os,subprocess,json,time,urllib.request,tempfile,base64
from pathlib import Path
root=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('runner',root/'android/agent/src/test/planner/run.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
out=Path(tempfile.mkdtemp(prefix='vector-atlas-'));print(out,flush=True);port=m.free_port()
browser=subprocess.Popen(['/usr/bin/chromium','--headless=new','--no-sandbox','--no-first-run','--disable-dev-shm-usage','--disable-gpu-compositing','--mute-audio','--autoplay-policy=no-user-gesture-required','--disable-background-networking',f'--user-data-dir={out}/browser',f'--remote-debugging-port={port}','about:blank'],stdout=subprocess.DEVNULL,stderr=open(out/'chromium.log','w'),env={**os.environ,'XDG_CONFIG_HOME':str(out),'XDG_CACHE_HOME':str(out)})
try:
 for _ in range(100):
  try:
   if json.load(urllib.request.urlopen(f'http://127.0.0.1:{port}/json',timeout=1)):break
  except Exception:pass
  time.sleep(.1)
 c=m.Cdp(port)
 for domain in ['Runtime.enable','Log.enable','Page.enable']:c.call(domain)
 def js(code):return c.eval(code)
 def click(selector):js('document.querySelector('+json.dumps(selector)+').click()');c.pump(.15)
 def save(canvas,name):
  data=js(f'document.querySelector("#{canvas}").toDataURL("image/png").split(",")[1]')
  (out/(name+'.png')).write_bytes(base64.b64decode(data))
 c.open('http://localhost:8481/light-study/?capture=1',1600,1100,False)
 assert c.wait_for('window.study?.model && study.stats.frames>3',15),c.log
 assert not js('study.lastError'),js('study.lastError')
 assert js('study.model.parts.map(p=>p.descriptor.sources.length)')==[3,3,1,2]
 assert js('study.model.parts[0].descriptor.sources[0].sample.seconds')>.3
 click('#play');assert c.wait_for('study.audio.ready && study.audio.readings.length===4 && study.audio.chunks>5',15),js('study.lastError')
 c.pump(3)
 assert c.wait_for('study.audio.readings.every(r=>r.peak>0.00001)',5),js('study.audio.readings.map(r=>({peak:r.peak,source:r.source,output:r.output}))')
 assert not js('study.audio.audible'),'Browser test unexpectedly enabled monitoring'
 print('Native four stems:',json.dumps(js('study.audio.readings.map(r=>({peak:r.peak,rms:r.rms,source:r.source,filtered:r.filtered}))')),flush=True)
 for i,name in enumerate(['drums','bass','chords','lead']):
  click(f'#instruments [data-part="{i}"]');c.pump(.3);assert js('study.model.running'),'Selecting a visual track stopped playback'
  save('sources',name+'-sources')
 save('shaping','lead-shaping');js("study.model.set('delay',.65);study.model.set('reverb',.65)");c.pump(1);save('effects','lead-effects')
 click('#instruments [data-part="0"]');assert js('!study.model.parts[0].p.filter && !study.model.parts[0].p.shape')
 assert js('document.querySelector("#param-sustain")===null'),'Drum UI invented sustain'
 js("study.model.set('attack',.12)");c.pump(.3);assert js('study.model.parts[0].p.shape')
 save('shaping','drum-shaping')
 click('#instruments [data-part="1"]');click('#play');js("study.model.parts[1].p.resonance=0;study.model.set('cutoff',10000);study.model.trigger(1,[36])");c.pump(.8)
 high=js('study.audio.readings[1].filtered/study.audio.readings[1].source')
 js("study.model.set('cutoff',40)");c.pump(.8)
 low=js('study.audio.readings[1].filtered/study.audio.readings[1].source');assert low<high*.65,(low,high)
 print('Measured LP24 ratios high / low:',high,low,flush=True)
 # Track selection preserves a held note on the original instrument.
 click('#instruments [data-part="3"]');assert js('study.model.parts[1].notes.some(n=>n.pitch===36&&n.off===null)')
 js('study.model.release(1,[36])');c.pump(.8);assert c.wait_for('study.audio.readings[1].source<0.0001',3)
 # Monophonic voice replacement: releasing a stolen key must not stop its replacement.
 js('study.model.trigger(3,[72]);study.model.trigger(3,[75]);study.model.release(3,[72])');c.pump(.3)
 assert js('study.model.parts[3].notes.some(n=>n.pitch===75&&!n.stolen&&n.off===null)')
 assert c.wait_for('study.audio.readings[3].source>0.0001',3)
 js('study.model.release(3,[75])');c.pump(.3)
 # Reset restores sounds, keeps notes; Undo restores the edited sound.
 js("study.model.set('delay',.7);study.model.trigger(3,[72])");click('#reset');assert js('study.model.parts[3].p.delay')==0
 assert js('study.model.parts[3].notes.some(n=>n.off===null)');click('#undo');assert js('study.model.parts[3].p.delay')==.7
 # UI controls really hit the selected track; parameter edit does not change selection.
 js("(()=>{const n=document.querySelector('#param-reverb');n.value=.6;n.dispatchEvent(new Event('input',{bubbles:true}));})()")
 assert js('study.model.selected')==3;assert js('study.model.parts[3].p.reverb')==.6
 # Actual graph gesture modifies cutoff and Q.
 js("document.querySelector('#shape').scrollIntoView()");c.pump(.3)
 handle=js("(()=>{let d=study.diagrams[1],h=d.handles.find(h=>h.key==='cutoff'),r=d.canvas.getBoundingClientRect();return {x:r.left+(h.x+8)/d.w*r.width,y:r.top+(h.y+8)/d.h*r.height}})()")
 before=js('study.model.parts[3].p.cutoff');c.call('Input.dispatchMouseEvent',{'type':'mousePressed','x':handle['x'],'y':handle['y'],'button':'left','clickCount':1});c.call('Input.dispatchMouseEvent',{'type':'mouseMoved','x':handle['x']-100,'y':handle['y'],'button':'left','buttons':1});c.call('Input.dispatchMouseEvent',{'type':'mouseReleased','x':handle['x']-100,'y':handle['y'],'button':'left','clickCount':1});c.pump(.2)
 assert js('study.model.parts[3].p.cutoff')<before
 # Mute is distinct from inspection, with a real output gain.
 selected=js('study.model.selected');click('#mix [data-part="1"]');assert js('study.model.selected')==selected
 c.pump(.3);assert js('study.audio.channels[1].gain.gain.value')<.01
 click('#instruments [data-part="1"]');c.pump(.2);assert js('study.diagrams[2].flowState.muted');click('#instruments [data-part="3"]')
 # A background tab cannot leave notes running when RAF is suspended.
 js("Object.defineProperty(document,'hidden',{configurable:true,value:true});document.dispatchEvent(new Event('visibilitychange'))");c.pump(.5)
 assert not js('study.model.running');assert c.wait_for('[0,195,390,585].every(i=>study.audio.observation.raw[i]<0.0001)',4)
 js("delete document.hidden;document.dispatchEvent(new Event('visibilitychange'))")
 # Continuous route uses one phase with matching A/B boundaries, in the actual AMY order.
 assert js('study.diagrams[0].flowState.end===study.diagrams[1].flowState.start && study.diagrams[1].flowState.end===study.diagrams[2].flowState.start')
 assert js('study.diagrams.every(d=>d.flowState.phase===study.diagrams[0].flowState.phase)')
 assert js('study.diagrams[0].flowState.order')==['Sources','Level','Envelope','Filter','Drive','Chorus','Delay','Reverb','Out']
 # Inspect all knob mechanisms with time frozen. Hash plot pixels, excluding control labels,
 # so changing a number without changing the mechanism cannot satisfy this check.
 click('#instruments [data-part="1"]');js('study.model.fixed=12345;study.model.parts[1].p.delay=.65;study.model.parts[1].p.filter=true;window.visualBase={...study.model.parts[1].p}')
 js("window.plotHash=(screen,rect)=>{const d=study.diagrams[screen],c=d.canvas,sx=c.width/d.w,sy=c.height/d.h,pixels=d.ctx.getImageData(Math.round(rect[0]*sx),Math.round(rect[1]*sy),Math.round(rect[2]*sx),Math.round(rect[3]*sy)).data;let h=2166136261;for(let i=0;i<pixels.length;i+=4){h=Math.imul(h^pixels[i],16777619);h=Math.imul(h^pixels[i+1],16777619);h=Math.imul(h^pixels[i+2],16777619);}return h>>>0;}")
 for key,lo,hi,screen,rect in [
  ('level',.1,.9,0,[50,170,790,500]),
  ('attack',.01,.8,1,[50,160,740,490]),('decay',.05,1.2,1,[50,160,740,490]),
  ('sustain',.15,.85,1,[50,160,740,490]),('release',.05,1.6,1,[50,160,740,490]),
  ('cutoff',100,9000,1,[900,160,650,470]),('resonance',0,.85,1,[900,160,650,470]),
  ('drive',0,.8,2,[50,130,215,165]),('chorus',0,.8,2,[305,130,215,165]),
  ('delay',0,.8,2,[50,480,470,220]),('time',.08,.65,2,[50,480,470,220]),
  ('feedback',0,.85,2,[50,480,470,220]),('reverb',.1,.9,2,[590,160,470,460])]:
  js('study.model.parts[1].p={...visualBase}')
  for value in [lo,hi]:
   js("(()=>{const n=document.querySelector('#param-"+key+"');const v="+str(value)+";n.value="+("Math.log(v/Number(40))/Math.log(20000/40)" if key=='cutoff' else "Math.log(v/.005)/Math.log(2/.005)" if key=='attack' else "Math.log(v/.01)/Math.log("+('3' if key=='release' else '2')+"/.01)" if key in ['decay','release'] else 'v')+";n.dispatchEvent(new Event('input',{bubbles:true}));})()")
   c.pump(.15)
   assert not js('study.lastError'),js('study.lastError')
   assert js('document.querySelectorAll(".causal-hint")[%d].textContent.length>20'%screen)
   signature=js('plotHash('+str(screen)+','+json.dumps(rect)+')')
   if value==lo:before=signature
   else:assert signature!=before,'No graphic consequence for '+key
  print('Visible control mechanism:',key,flush=True)
 # Bypass changes the route and graph, without manufacturing processed audio.
 js("study.model.set('filter',false)");c.pump(.2);assert js('study.diagrams[1].flowState.bypassed[3]')
 click('#instruments [data-part="0"]');js('study.model.set("shape",false)');c.pump(.2)
 before=js('plotHash(1,[50,160,740,490])');js('study.model.set("shape",true)');c.pump(.2)
 assert js('plotHash(1,[50,160,740,490])')!=before
 # Overview preserves the same desktop compositions and aligns all three flow rails.
 click('#panorama');c.pump(.3);assert js('study.diagrams.every(d=>!d.mobile)')
 click('#instruments [data-part="1"]');js('study.model.fixed=null;study.model.parts[1].p={...visualBase,filter:true,cutoff:1400,drive:.3,chorus:.4,delay:.6,reverb:.4};study.model.trigger(1,[36])');c.pump(.5)
 phase=js('study.diagrams[0].flowState.phase');c.pump(.3)
 assert js('study.diagrams[0].flowState.phase')!=phase,'Flow animation did not advance'
 assert js('study.diagrams.every(d=>d.flowState.energy>0)')
 c.shot(str(out/'three-walls.png'))
 if js('study.model.parts[1].muted'):click('#mix [data-part="1"]');c.pump(.2)
 c.shot(str(out/'three-walls.png'))
 # Short silent motion artifact, with all three shared-clock compositions side by side.
 js("window.film=document.createElement('canvas');film.width=1920;film.height=400;window.filmOn=true;window.paintFilm=()=>{if(!filmOn)return;let ctx=film.getContext('2d');study.diagrams.forEach((d,i)=>ctx.drawImage(d.canvas,i*640,0,640,400));requestAnimationFrame(paintFilm);};paintFilm();window.parts=[];window.movie=new MediaRecorder(film.captureStream(25),{mimeType:'video/webm;codecs=vp8'});movie.ondataavailable=e=>parts.push(e.data);movie.start()")
 c.pump(3)
 encoded=js("new Promise(resolve=>{movie.onstop=()=>{filmOn=false;const r=new FileReader();r.onload=()=>resolve(r.result.split(',')[1]);r.readAsDataURL(new Blob(parts,{type:'video/webm'}));};movie.stop()})")
 (out/'signal-flow.webm').write_bytes(base64.b64decode(encoded))
 js('study.model.release(1,[36])');click('#panorama')
 # Portrait layout uses tall vector compositions, not squeezed desktop charts.
 c.call('Emulation.setDeviceMetricsOverride',{'width':412,'height':900,'deviceScaleFactor':1,'mobile':True});js('scrollTo(0,0)');c.pump(.6)
 assert js('document.documentElement.scrollWidth<=innerWidth'),'Horizontal overflow'
 assert js('study.diagrams.every(d=>d.mobile)')
 c.shot(str(out/'phone.png'));save('sources','phone-sources')
 assert not js('study.lastError'),js('study.lastError')
 print('PASS',out,flush=True)
finally:
 browser.terminate();browser.wait(timeout=15)
