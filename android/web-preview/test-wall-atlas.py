#!/usr/bin/env python3
"""Silent standalone/WebView-compatibility tests for the live room adapter. DATA TMPDIR only."""
import importlib.util,subprocess,os,time,json,tempfile,threading,base64
from pathlib import Path
from http.server import ThreadingHTTPServer,SimpleHTTPRequestHandler
root=Path(__file__).resolve().parents[2];out=Path(tempfile.mkdtemp(prefix='wall-atlas-'));print(out,flush=True)
subprocess.run(['python3','-B',str(root/'android/tools/build_signal_atlas.py'),'--out',str(out)],check=True)
spec=importlib.util.spec_from_file_location('cdp',root/'android/agent/src/test/planner/run.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
(out/'index.html').write_text('<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>body{margin:0;background:black}canvas{width:100vw;height:100vh}</style><canvas id="flow"></canvas><script>delete Array.prototype.at;</script><script src="flow.js"></script><script>window.scene=new PolyoramaFlow.Flow(document.querySelector("canvas"));</script>')
# Exercise the actual phone DOM/CSS/handlers too; bridge is silent and deterministic.
import xml.etree.ElementTree as ET
assets=root/'android/agent/src/main/assets/web/instrument'
(out/'app.js').write_text((assets/'app.js').read_text())
(out/'style.css').write_text((assets/'style.css').read_text())
strings={n.attrib['name']:''.join(n.itertext()) for n in ET.parse(root/'android/remote/src/main/res/values/strings.xml').getroot() if n.tag=='string'}
(out/'i18n.json').write_text(json.dumps({'en':strings}))
fixture=json.loads(Path('/mnt/nvme0n1p6/hy300/snapshots/vector-atlas-rollout-20261109/p4/instrument-before.json').read_text())
fixture.update(output='phone',local=True,active=True,preview=True,visual_state={'mode':'spectacle','pinned':-1,'screen':False})
bridge="""<script>window.fixture=FIXTURE;window.commands=[];window.clockOrigin=fixture.show_ms-performance.now();window.PolyoramaInstrument={request(method,path,body){let f=window.fixture;f.show_ms=clockOrigin+performance.now();if(method==='POST'){let p=new URLSearchParams(body);commands.push(Object.fromEntries(p));if(p.get('action')==='parameter')f.session.parts[Number(p.get('part'))].parameters[p.get('parameter')]=Number(p.get('value'));if(p.get('action')==='visual_control'){if(p.has('mode'))f.visual_state.mode=p.get('mode');if(p.has('screen'))f.visual_state.screen=p.get('screen')==='1';}if(p.get('action')==='focus')f.focused_module=p.get('module');}return JSON.stringify({status:200,data:f});}};</script>""".replace('FIXTURE',json.dumps(fixture))
(out/'phone.html').write_text((assets/'index.html').read_text().replace('<script src="flow.js">',bridge+'<script src="flow.js">'))
class Handler(SimpleHTTPRequestHandler):
 def __init__(self,*args,**kwargs):super().__init__(*args,directory=out,**kwargs)
 def log_message(self,*args):pass
server=ThreadingHTTPServer(('127.0.0.1',0),Handler);threading.Thread(target=server.serve_forever,daemon=True).start();port=m.free_port()
browser=subprocess.Popen(['/usr/bin/chromium','--headless=new','--no-sandbox','--disable-dev-shm-usage','--mute-audio','--no-first-run',f'--user-data-dir={out}/browser',f'--remote-debugging-port={port}','about:blank'],stdout=subprocess.DEVNULL,stderr=open(out/'chromium.log','w'),env={**os.environ,'XDG_CONFIG_HOME':str(out),'XDG_CACHE_HOME':str(out)})
try:
 import urllib.request
 for _ in range(100):
  try:
   if json.load(urllib.request.urlopen(f'http://127.0.0.1:{port}/json',timeout=1)):break
  except Exception:pass
  time.sleep(.1)
 c=m.Cdp(port);c.call('Runtime.enable');c.call('Page.enable');c.open(f'http://127.0.0.1:{server.server_port}/',1280,720)
 assert c.wait_for('!!window.scene',15)
 frame=json.loads(Path('/mnt/nvme0n1p6/hy300/snapshots/vector-atlas-rollout-20261109/p4/instrument-before.json').read_text())
 frame['atlas_follow']=True;frame['visual_layout']={'index':0,'count':1};frame['visual_fps']=20
 def push():c.eval('scene.update('+json.dumps(frame)+')');c.pump(.22);assert not c.eval('scene.stats.error'),c.eval('scene.stats')
 for part,patch in [(0,258),(1,4),(2,0),(3,7),(1,128),(2,256),(3,12)]:
  frame['selected']=part;frame['session']['parts'][part]['patch']=patch
  for stage,focus in enumerate(['main','filter','effects']):
   frame['focused_module']=focus;push();assert c.eval('scene.stats.part')==part;assert c.eval('scene.stats.patch')==patch
   assert c.eval('scene.stats.stage')==(-1 if part==1 and patch==4 else stage),(part,patch,focus,c.eval('({stats:scene.stats,auto:scene.autoStage,change:scene.model.parts[scene.model.selected].change})'))
   c.shot(str(out/f'part{part}-patch{patch}-stage{stage}.png'))
 # Shared-clock frame selection follows current selection even if legacy pin state was left behind.
 frame['selected']=2;frame['visual_state']={'pinned':0};push();assert c.eval('scene.stats.part')==2
 for count in range(1,11):
  for index in range(count):
   frame['visual_layout']={'index':index,'count':count};push();assert c.eval('scene.stats.extra')==(index>=3)
 # Portrait phone layouts must use the responsive composition and native pixel density.
 for width,height in [(393,852),(360,740),(412,915)]:
  c.call('Emulation.setDeviceMetricsOverride',{'width':width,'height':height,'deviceScaleFactor':2,'mobile':True})
  c.eval("scene.canvas.id='lightCanvas'");frame['visual_layout']={'index':0,'count':1};push()
  assert c.eval('scene.stats.mobile') is True
  assert c.eval('scene.canvas.width')==width*2
  assert c.eval('scene.diagram.mobile') is True
  c.shot(str(out/f'phone-{width}.png'))
 # Passive rendering must never acquire or start Web Audio.
 assert c.eval('typeof scene.audio.context')=='undefined'
 assert c.eval('Array.prototype.at.call([1,2],-1)')==2
 # Real embedded phone: all presets/stages fit horizontally, modes differ, closed view stops.
 c.open(f'http://127.0.0.1:{server.server_port}/phone.html',393,852)
 assert c.wait_for('document.querySelector("#connectionState").textContent.length>0',10)
 c.eval('document.querySelector("#lightButton").click()')
 assert c.wait_for('document.querySelector("#lightCanvas")._polyoramaFlow?.stats.frames>0',10)
 for width,height in [(360,640),(393,852),(852,393)]:
  c.call('Emulation.setDeviceMetricsOverride',{'width':width,'height':height,'deviceScaleFactor':2,'mobile':True})
  for part,patch in [(0,258),(1,4),(2,128),(2,256),(3,7)]:
   c.eval(f'fixture.selected={part};fixture.session.parts[{part}].patch={patch}');assert c.wait_for(f'document.querySelector("#lightCanvas")._polyoramaFlow.stats.part==={part}',3)
   for stage in range(3):
    c.eval(f'Array.from(document.querySelectorAll("[data-light-stage]")).find(b=>b.dataset.lightStage==="{stage}").click()');c.pump(.3)
    info=c.eval('(()=>{const s=document.querySelector("#lightCanvas")._polyoramaFlow;return {stats:s.stats,w:s.diagram.w,h:s.diagram.h,rect:s.canvas.getBoundingClientRect().toJSON()};})()')
    assert not info['stats']['error'],info
    assert info['stats']['stage']==stage,info
    assert info['rect']['width']<=width+1,info
   c.eval('document.querySelector("#lightExplore").click()');c.pump(.35)
   assert c.wait_for('document.querySelector("#lightCanvas")._polyoramaFlow.stats.mode==="explore"',3),c.eval('(()=>{let s=document.querySelector("#lightCanvas")._polyoramaFlow;return {stats:s.stats,visible:s.visible,override:s.modeOverride,frame:s.frame.visual_state,fixture:fixture.visual_state}})()')
   assert c.eval('document.querySelector("#lightPanel").scrollWidth<=innerWidth+1')
   if width<700:assert c.eval('document.querySelector("#lightCanvas").height/2>=innerHeight')
   c.shot(str(out/f'embedded-{width}-patch{patch}-explore.png'))
   c.eval('document.querySelector("#lightSpectacle").click()');c.pump(.35)
   assert c.eval('document.querySelector("#lightCanvas")._polyoramaFlow.stats.mode')=='spectacle'
   assert c.eval('Math.abs(document.querySelector("#lightCanvas").height/2-innerHeight)<2')
 # The bundled phone canvas sends a real normalized parameter command, not a local-only animation.
 c.call('Emulation.setDeviceMetricsOverride',{'width':393,'height':852,'deviceScaleFactor':2,'mobile':True})
 c.eval('fixture.selected=1;fixture.session.parts[1].patch=4');assert c.wait_for('document.querySelector("#lightCanvas")._polyoramaFlow.stats.scene==="bass-journey"',3)
 c.eval('document.querySelector("#lightExplore").click();document.querySelectorAll("[data-light-stage]")[2].click()');c.pump(.4)
 h=c.eval('(()=>{let s=document.querySelector("#lightCanvas")._polyoramaFlow,h=s.journey.handles.find(h=>h.key==="cutoff"),r=s.canvas.getBoundingClientRect(),v=s.viewport;return {x:r.left+v.left+h.x/s.journey.w*v.width,y:r.top+v.top+h.y/s.journey.h*v.height};})()')
 c.eval('commands.length=0')
 for kind,x,y in [('mousePressed',h['x'],h['y']),('mouseMoved',h['x']+35,h['y']-15),('mouseReleased',h['x']+35,h['y']-15)]:c.call('Input.dispatchMouseEvent',{'type':kind,'x':x,'y':y,'button':'left','clickCount':1})
 assert c.wait_for('commands.some(c=>c.action==="parameter"&&c.parameter==="cutoff"&&Number(c.part)===1&&Number(c.value)>=0&&Number(c.value)<=1)',3),c.eval('commands')
 c.eval('document.querySelector("#lightBack").click()');c.pump(.3)
 frames=c.eval('document.querySelector("#lightCanvas")._polyoramaFlow.stats.frames');c.pump(.5)
 assert c.eval('document.querySelector("#lightCanvas")._polyoramaFlow.stats.frames')==frames,'hidden visualization kept rendering'
 c.eval('document.querySelector("#lightButton").click()');c.pump(.3)
 assert c.eval('document.querySelector("#lightCanvas")._polyoramaFlow.stats.frames')>frames
 print('PASS',out,flush=True)
finally:
 browser.terminate();browser.wait(timeout=15);server.shutdown()
