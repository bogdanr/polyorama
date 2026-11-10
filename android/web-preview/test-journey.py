#!/usr/bin/env python3
"""Silent end-to-end bass journey checks. Profiles, captures and audio stay on DATA."""
import importlib.util,os,subprocess,time,json,tempfile,urllib.request,base64,hashlib
from pathlib import Path
from PIL import Image,ImageChops
root=Path(__file__).resolve().parents[2];out=Path(tempfile.mkdtemp(prefix='bass-journey-'));print(out,flush=True)
spec=importlib.util.spec_from_file_location('cdp',root/'android/agent/src/test/planner/run.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
port=m.free_port();browser_port=m.free_port()
server=subprocess.Popen(['python3','-B',str(root/'android/web-preview/study.py'),'--port',str(port)],stdout=open(out/'server.log','w'),stderr=subprocess.STDOUT)
browser=subprocess.Popen(['/usr/bin/chromium','--headless=new','--no-sandbox','--disable-dev-shm-usage','--mute-audio','--no-first-run','--autoplay-policy=no-user-gesture-required',f'--user-data-dir={out}/browser',f'--remote-debugging-port={browser_port}','about:blank'],stdout=subprocess.DEVNULL,stderr=open(out/'chromium.log','w'),env={**os.environ,'XDG_CONFIG_HOME':str(out),'XDG_CACHE_HOME':str(out)})
try:
 for _ in range(100):
  try:
   urllib.request.urlopen(f'http://127.0.0.1:{port}/light-study/journey.html',timeout=1);json.load(urllib.request.urlopen(f'http://127.0.0.1:{browser_port}/json',timeout=1));break
  except Exception:time.sleep(.1)
 c=m.Cdp(browser_port);c.call('Runtime.enable');c.call('Page.enable');c.open(f'http://127.0.0.1:{port}/light-study/journey.html?silent=1',1440,1080)
 js=c.eval
 assert c.wait_for('window.journeyStudy?.stats.frames>1',15),js('document.body.textContent')
 assert not js('journeyStudy.error'),js('journeyStudy.error')
 def click(selector):js('document.querySelector('+json.dumps(selector)+').click()');c.pump(.3)
 def snapshot(name):
  data=js('document.querySelector("canvas").toDataURL().split(",")[1]');path=out/(name+'.png');path.write_bytes(base64.b64decode(data));return path
 before=snapshot('idle');c.pump(.3);assert before.read_bytes()==snapshot('idle-again').read_bytes(),'Idle geometry moves without a sound'
 # Remove resonance for this attenuation check: the preset sub is below the played note.
 js('journeyStudy.model.parts[1].p.resonance=0')
 # Keyboard starts the actual AMY engine; monitoring remains muted throughout.
 c.call('Input.dispatchKeyEvent',{'type':'keyDown','key':' ','code':'Space','windowsVirtualKeyCode':32})
 assert c.wait_for('journeyStudy.audio.ready&&journeyStudy.audio.readings[1]?.source>0.00001',20),js('journeyStudy.error')
 assert js('journeyStudy.audio.audible') is False
 js("journeyStudy.model.set('cutoff',12000)");c.pump(.7)
 high=js('journeyStudy.audio.readings[1].filtered/journeyStudy.audio.readings[1].source')
 js("journeyStudy.model.set('cutoff',40)");c.pump(.7)
 low=js('journeyStudy.audio.readings[1].filtered/journeyStudy.audio.readings[1].source')
 assert low<high*.7,(high,low)
 print('Real AMY LP24 high/low',high,low,flush=True)
 js("Object.assign(journeyStudy.model.parts[1].p,{cutoff:2600,release:1.2,delay:.55,feedback:.5,reverb:.6})");c.pump(.5)
 snapshot('hero-journey-live')
 click('#explore')
 for stage in range(3):
  click(f'[data-stage="{stage}"]');snapshot(f'hero-stage{stage}-live')
 click('#spectacle');click('[data-stage="-1"]')
 js("window.heldObservations=journeyStudy.audio.readings.map(r=>({...r,wave:Array.from(r.wave)}))")
 c.call('Input.dispatchKeyEvent',{'type':'keyUp','key':' ','code':'Space','windowsVirtualKeyCode':32});c.pump(.6)
 assert js('journeyStudy.model.parts[1].notes.every(n=>n.off!==null)')
 # Freeze a genuine audio observation for deterministic graphic comparisons; no fake PCM.
 js("journeyStudy.audio.sync=()=>{};journeyStudy.audio.readings=heldObservations;journeyStudy.model.fixed=20;journeyStudy.model.parts[1].notes=[{pitch:48,at:19.6,off:null,velocity:.8}];journeyStudy.model.parts[1].p={...journeyStudy.model.parts[1].p,cutoff:4000,release:1.2,delay:.5,feedback:.55,reverb:.55,drive:.2,chorus:.2};journeyStudy.model.parts[1].change=null")
 click('#explore')
 checks=[(0,'level',.2,.9),(1,'attack',.01,.8),(1,'decay',.04,1.2),(1,'sustain',.2,.8),(1,'release',.04,2),(1,'cutoff',150,10000),(1,'resonance',0,.85),(2,'drive',0,.8),(2,'chorus',0,.8),(2,'delay',0,.8),(2,'time',.1,.65),(2,'feedback',.1,.85),(2,'reverb',.05,.9)]
 for stage,key,lo,hi in checks:
  click(f'[data-stage="{stage}"]')
  js(f"journeyStudy.model.parts[1].p[{json.dumps(key)}]={lo};journeyStudy.model.parts[1].change=null");c.pump(.15);a=snapshot(key+'-low')
  js(f"journeyStudy.model.parts[1].p[{json.dumps(key)}]={hi}");c.pump(.15);b=snapshot(key+'-high')
  diff=ImageChops.difference(Image.open(a).convert('RGB'),Image.open(b).convert('RGB'))
  assert diff.getbbox(),key+' has no visible consequence'
  assert not js('journeyStudy.error'),(key,js('journeyStudy.error'))
 # Camera borders refer to the same world line and visual clock, no separate footer transport.
 click('#walls');c.pump(.2);states=js('journeyStudy.stats.scenes')
 assert len(states)==3
 assert states[0]['exit']==states[1]['entry'] and states[1]['exit']==states[2]['entry'],states
 assert states[0]['exitWave']==states[1]['entryWave'] and states[1]['exitWave']==states[2]['entryWave'],states
 assert len(set(x['phase'] for x in states))==1
 c.shot(str(out/'three-walls.png'))
 click('#walls');click('[data-stage="1"]')
 # Direct graphic gesture changes the same parameter as the accessible slider.
 h=js('journeyStudy.diagrams[0].handles.find(h=>h.key==="cutoff")');box=js('document.querySelector("canvas").getBoundingClientRect().toJSON()');dims=js('({w:journeyStudy.diagrams[0].w,h:journeyStudy.diagrams[0].h})');x=box['x']+h['x']/dims['w']*box['width'];y=box['y']+h['y']/dims['h']*box['height'];old=js('journeyStudy.model.parts[1].p.cutoff')
 c.call('Input.dispatchMouseEvent',{'type':'mousePressed','x':x,'y':y,'button':'left','clickCount':1});c.call('Input.dispatchMouseEvent',{'type':'mouseMoved','x':x+45,'y':y-25,'button':'left'});c.call('Input.dispatchMouseEvent',{'type':'mouseReleased','x':x+45,'y':y-25,'button':'left','clickCount':1});c.pump(.15)
 assert js('journeyStudy.model.parts[1].p.cutoff')!=old,'Graphic drag did not change cutoff'
 # Short envelopes retain separated control labels. Both modes retain their camera.
 js('journeyStudy.model.parts[1].p.attack=.005;journeyStudy.model.parts[1].p.decay=.005');c.pump(.1);snapshot('short-envelope')
 click('#spectacle');spectacle=snapshot('shaping-spectacle');click('#explore');explore=snapshot('shaping-explore');assert spectacle.read_bytes()!=explore.read_bytes()
 # Portrait uses the selected complete stage without horizontal clipping.
 for width,height in [(360,740),(393,852),(852,393)]:
  c.call('Emulation.setDeviceMetricsOverride',{'width':width,'height':height,'deviceScaleFactor':2,'mobile':True})
  for stage in range(3):
   click(f'[data-stage="{stage}"]');assert js('document.documentElement.scrollWidth<=innerWidth+1');snapshot(f'phone-{width}-stage{stage}')
 # Safe reset keeps the held note but restores the sound.
 click('#reset');assert abs(js('journeyStudy.model.parts[1].p.cutoff')-1400)<.1
 assert js('journeyStudy.audio.audible') is False
 print('PASS',out,flush=True)
finally:
 browser.terminate();browser.wait(timeout=15);server.terminate();server.wait(timeout=10)
