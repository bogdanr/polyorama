#!/usr/bin/env python3
"""Silent direct-control UI checks. Use TMPDIR on DATA on the live host. No device writes or audio."""
import importlib.util,os,subprocess,sys,json,time,urllib.request,tempfile,threading
from http.server import ThreadingHTTPServer
import fixture
from pathlib import Path
root=Path(__file__).resolve().parents[5];spec=importlib.util.spec_from_file_location('runner',root/'android/agent/src/test/planner/run.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
out=Path(tempfile.mkdtemp(prefix='instrument-direct-'))
port=m.free_port();server=ThreadingHTTPServer(('127.0.0.1',0),fixture.Handler);threading.Thread(target=server.serve_forever,daemon=True).start()
browser=subprocess.Popen(['/usr/bin/chromium','--headless=new','--no-sandbox','--no-first-run','--disable-dev-shm-usage','--disable-gpu','--disable-background-networking',f'--user-data-dir={out}/browser-{port}',f'--remote-debugging-port={port}','about:blank'],stdout=subprocess.DEVNULL,stderr=open(out/'chromium.log','w'),env={**os.environ,'XDG_CONFIG_HOME':str(out),'XDG_CACHE_HOME':str(out)})
try:
 for _ in range(200):
  try:
   if json.load(urllib.request.urlopen(f'http://127.0.0.1:{port}/json',timeout=1)):break
  except Exception:pass
  time.sleep(.2)
 c=m.Cdp(port)
 for d in ['Runtime.enable','Log.enable','Page.enable']:c.call(d)
 def js(x):return c.eval(x)
 def click(selector):js('document.querySelector('+json.dumps(selector)+').click()');c.pump(.3)
 def fixture_command(action):js("fetch('/api/instrument',{method:'POST',body:'action="+action+"'})");c.pump(.35)
 def point(selector):return js('(()=>{const r=document.querySelector('+json.dumps(selector)+').getBoundingClientRect();return {x:r.x+r.width/2,y:r.bottom-8}})()')
 for name,w,h in [('phone',384,750),('short-phone',360,640),('landscape',750,354),('desktop',1280,900)]:
  if os.environ.get('INSTRUMENT_UI_LAYOUTS') and name not in os.environ['INSTRUMENT_UI_LAYOUTS'].split(','):continue
  fixture.state['controllers']=[]
  for v in fixture.state['voice_settings']:v.update(hit_shape=False,hit_filter=False)
  c.open(f'http://127.0.0.1:{server.server_port}/instrument-preview/',w,h,w<1000);assert c.wait_for('window.previewReady',8),c.log
  assert js('document.querySelector("#views button").textContent')=='Sound'
  assert js('document.querySelectorAll("select").length')==0
  assert js('document.querySelectorAll(".module-buttons button").length')==6
  click('#parts button:nth-child(2)')
  if name=='phone':
   p=point('.white-key');c.call('Input.dispatchTouchEvent',dict(type='touchStart',touchPoints=[dict(id=1,x=p['x'],y=p['y'])]));c.pump(.1)
   assert js('document.querySelectorAll(".white-key.held").length')==1
   assert js('getComputedStyle(document.querySelector(".white-key")).webkitTapHighlightColor')=='rgba(0, 0, 0, 0)'
   assert js('getComputedStyle(document.querySelector(".white-key")).clipPath')!='none'
   assert js('(()=>{const n=document.querySelector(".black-key"),r=n.getBoundingClientRect();return document.elementFromPoint(r.x+r.width/2,r.y+r.height/2)===n})()')
   c.shot(str(out/'phone-held-white.png'))
   c.call('Input.dispatchTouchEvent',dict(type='touchEnd',touchPoints=[]));c.pump(.2)
   assert js('document.querySelectorAll(".key.held").length')==0
  before_notes=js("fetch('/api/instrument').then(r=>r.json()).then(s=>JSON.stringify(s.session.patterns))")
  def resets():return js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.commands.filter(q=>q.action==='reset_sound'))")
  count=len(resets());click('.reset-part');assert len(resets())==count+1
  assert resets()[-1]['scope']=='part' and resets()[-1]['part']=='1'
  click('#resetAll');assert len(resets())==count+1
  click('#modal .actions button:first-child');assert len(resets())==count+1
  click('#resetAll');click('#modal .actions button:last-child');assert len(resets())==count+2
  assert resets()[-1]['scope']=='all'
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>JSON.stringify(s.session.patterns))")==before_notes
  assert js('document.querySelector("#menuButton").getBoundingClientRect().right<=innerWidth')
  click('.module-buttons [data-value=effects]')
  assert js('document.querySelectorAll(".effect-tab").length')==4
  assert js('document.querySelectorAll(".fx-power").length')==1
  assert js('document.querySelectorAll("[data-fx]").length')==1
  assert js('document.querySelectorAll("#workspace .dial").length')==0
  click('[data-effect=chorus]')
  assert js('document.querySelector("[data-effect=chorus]").classList.contains("active")')
  assert js('document.querySelectorAll("[data-fx=chorus] path").length')>=4
  assert js('document.querySelector(".playable-graphic").getBoundingClientRect().bottom <= (document.querySelector(".playing").hidden ? document.querySelector(".transport").getBoundingClientRect().top : document.querySelector(".playing").getBoundingClientRect().top)'),name
  def param(key):return js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.session.parts[1].parameters["+json.dumps(key)+"]??({eq_low:.5,eq_mid:.5,eq_high:.5,pan:.5,level:.65,chorus:0,delay:0,feedback:.3}["+json.dumps(key)+"]))")
  def gesture(dx,dy,x=.5):
   rect=js('(()=>{const r=document.querySelector(".graphic-pad").getBoundingClientRect();return {x:r.x,y:r.y,w:r.width,h:r.height}})()')
   sx=rect['x']+rect['w']*x;sy=rect['y']+rect['h']*.5;ex=sx+rect['w']*dx;ey=sy+rect['h']*dy
   if name=='phone':
    c.call('Input.dispatchTouchEvent',dict(type='touchStart',touchPoints=[dict(id=9,x=sx,y=sy)]));c.call('Input.dispatchTouchEvent',dict(type='touchMove',touchPoints=[dict(id=9,x=ex,y=ey)]));c.call('Input.dispatchTouchEvent',dict(type='touchEnd',touchPoints=[]))
   else:
    c.call('Input.dispatchMouseEvent',dict(type='mousePressed',x=sx,y=sy,button='left',buttons=1,clickCount=1));c.call('Input.dispatchMouseEvent',dict(type='mouseMoved',x=ex,y=ey,button='left',buttons=1));c.call('Input.dispatchMouseEvent',dict(type='mouseReleased',x=ex,y=ey,button='left',buttons=0,clickCount=1))
   c.pump(.35)
  before=param('chorus');gesture(.08,0);assert param('chorus')>before
  c.shot(str(out/(name+'-chorus.png')))
  click('[data-effect=delay]');before=[param('delay'),param('feedback')];gesture(.06,-.06)
  assert param('delay')>before[0] and param('feedback')>before[1]
  amount=param('delay');click('.fx-power');assert js('document.querySelector(".playable-graphic").classList.contains("bypassed")');assert param('delay')==amount;click('.fx-power')
  click('.module-buttons [data-value=mix]');click('.subtabs button:nth-child(2)')
  for key in ['eq_low','eq_mid','eq_high']:js('document.querySelector("[data-parameter='+key+']").dispatchEvent(new MouseEvent("dblclick"))')
  c.pump(.35)
  assert js('[...document.querySelectorAll("#diagram .response-dot")].every(n=>+n.getAttribute("cy")===120)')
  assert js('document.querySelector("#diagram .response").getBBox().height')==0
  for key,event in [('eq_low','Home'),('eq_mid','End'),('eq_high','Home')]:js('document.querySelector("[data-parameter='+key+']").dispatchEvent(new KeyboardEvent("keydown",{key:"'+event+'"}))')
  c.pump(.35)
  assert js('(()=>{const b=document.querySelector("#diagram .response").getBBox();return b.y>=39.99&&b.y+b.height<=200.01})()')
  before=[param('eq_low'),param('eq_mid'),param('eq_high')];gesture(0,-.06,.17)
  assert param('eq_low')>before[0] and param('eq_mid')==before[1] and param('eq_high')==before[2]
  c.shot(str(out/(name+'-equalizer.png')))
  click('.subtabs button:first-child');before=[param('pan'),param('level')];gesture(.04,-.04)
  assert param('pan')>before[0] and param('level')>before[1]
  assert js('document.querySelectorAll("#workspace .dial").length')==0
  click('.module-buttons [data-value=voice]');assert js('document.querySelectorAll(".voice-modes button").length')==3
  click('.voice-modes [data-value=legato]');assert js('!!document.querySelector("[data-parameter=glide_ms]")')
  assert js('document.querySelectorAll(".voice-modes button.active").length')==1
  assert js('document.querySelectorAll(".voice-pitch").length')==1
  assert js('document.querySelectorAll(".dial[data-parameter=glide_ms]").length')==0
  g=point('.graphic-pad');c.call('Input.dispatchMouseEvent',dict(type='mousePressed',x=g['x'],y=g['y'],button='left',clickCount=1));c.call('Input.dispatchMouseEvent',dict(type='mouseMoved',x=g['x']+45,y=g['y'],button='left',buttons=1));c.call('Input.dispatchMouseEvent',dict(type='mouseReleased',x=g['x']+45,y=g['y'],button='left',clickCount=1));c.pump(.4)
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.voice_settings[1].glide_ms)")>0
  click('.glide-policy [data-value="0"]');assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.voice_settings[1].overlap_only)")==False
  c.shot(str(out/(name+'-voice-legato.png')))
  assert js('document.querySelector(".glide-policy").getBoundingClientRect().bottom <= (document.querySelector(".playing").hidden ? document.querySelector(".transport").getBoundingClientRect().top : document.querySelector(".playing").getBoundingClientRect().top)'),name
  click('.voice-modes [data-value=poly]');assert js('document.querySelectorAll(".voice-pitch").length')==3
  assert js('!document.querySelector("[data-parameter=glide_ms]")')
  click('#parts button:first-child');click('.module-buttons [data-value=envelope]')
  assert js('document.querySelectorAll(".graphic-pad .response").length')==1
  assert js('document.querySelectorAll(".graphic-value").length')==2
  a=point('.graphic-pad');c.call('Input.dispatchMouseEvent',dict(type='mousePressed',x=a['x'],y=a['y'],button='left',clickCount=1));c.call('Input.dispatchMouseEvent',dict(type='mouseMoved',x=a['x']+35,y=a['y']-20,button='left',buttons=1));c.call('Input.dispatchMouseEvent',dict(type='mouseReleased',x=a['x']+35,y=a['y']-20,button='left',clickCount=1));c.pump(.4)
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.voice_settings[0].hit_shape)")==True
  c.shot(str(out/(name+'-drum-envelope.png')))
  click('.hit-toggle');assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.voice_settings[0].hit_shape)")==False
  click('.module-buttons [data-value=filter]');assert js('document.querySelectorAll(".graphic-value").length')==2
  click('.hit-toggle');assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.voice_settings[0].hit_filter)")==True
  c.shot(str(out/(name+'-drum-filter.png')))
  click('#parts button:nth-child(2)')
  click('.module-buttons [data-value=envelope]');assert js('document.querySelectorAll("#diagram .target").length')==4
  c.shot(str(out/(name+'-envelope.png')))
  click('#views button:nth-child(2)');assert js('document.querySelectorAll(".bar-button").length')==2
  assert js('document.documentElement.scrollWidth<=innerWidth')
  click('#views button:first-child')
  fixture_command('fixture_dirty');click('#demoButton');assert js('document.querySelectorAll(".demo-card").length')==3
  count=js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.commands.filter(q=>q.action==='starter').length)")
  click('[data-demo=lucky_chords]>button')
  assert js('document.querySelectorAll("#modal .actions button").length')==3
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.commands.filter(q=>q.action==='starter').length)")==count
  click('#modal .actions button:nth-child(2)');c.pump(.5)
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.commands.filter(q=>q.action==='starter').slice(-1)[0].demo)")=='lucky_chords'
  assert not js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.running)")
  assert js('document.querySelectorAll("select").length')==0
  # Compose always loops its selection; no separate playback-mode controls.
  click('#views button:nth-child(2)');assert js('document.querySelectorAll("#views button").length')==3
  assert js('!document.querySelector("#playbackScope")')
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.loop.from===0&&s.loop.to===1)")
  click('.bar-button[data-bar="1"]')
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.loop.from===1&&s.loop.to===2)")
  assert js('document.querySelector(".loop-bracket i").style.gridColumn')=='2 / 3'
  js('[...document.querySelectorAll(".compose-tools button")].find(b=>b.textContent==="Select bars").click()');c.pump(.3)
  click('.bar-button[data-bar="0"]')
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.loop.from===0&&s.loop.to===2)")
  assert js('document.querySelector(".loop-bracket i").style.gridColumn')=='1 / 3'
  click('#parts button:nth-child(3)')
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.loop.from===0&&s.loop.to===2)")
  assert js('document.querySelectorAll(".bar-button.selected").length')==2
  c.shot(str(out/(name+'-selected-loop.png')))
  click('#views button:nth-child(3)');assert js('document.querySelectorAll(".variant-card").length')==8
  click('.jam-tools [data-settings]');assert js('document.querySelectorAll("#modal .menu-list .choice-set").length')==2
  click('#modal .sheet-head button')
  click('.jam-track:nth-child(2) button:last-child');click('.jam-track:nth-child(3) button:last-child')
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.session.parts.filter(p=>p.solo).length)")==1
  click('.jam-track:nth-child(3) button:last-child')
  click('.variant-card[data-pattern="1"]');assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.pattern)")==1
  click('.variant-card[data-pattern="0"]')
  assert js('document.querySelector(".jam-tracks").getBoundingClientRect().bottom<=document.querySelector(".transport").getBoundingClientRect().top'),name
  c.shot(str(out/(name+'-jam.png')))
  # Matrix cells mute the intended part without touching its notes.
  click('#views button:nth-child(3)');click('.jam-tools button:nth-child(2)');before=js("fetch('/api/instrument').then(r=>r.json()).then(s=>JSON.stringify(s.session.patterns))")
  click('.bar-switch[data-part="2"][data-bar="1"]')
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.commands.slice(-1)[0].part)")=='2'
  assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>JSON.stringify(s.session.patterns))")==before
  click('#views button:first-child')
  if name=='phone':
   fixture_command('fixture_keyboard');assert js('document.querySelector(".playing").hidden')
   fixture_command('fixture_unavailable');c.pump(.6)
   assert js('document.body.classList.contains("disconnected")')
   assert js('document.querySelector("#play").disabled')
   fixture_command('fixture_available');c.pump(.6)
   assert not js('document.body.classList.contains("disconnected")')
   click('#parts button:nth-child(3)')
   assert js("fetch('/api/instrument').then(r=>r.json()).then(s=>s.controllers[0].part)")==2
  # New song is immediately available from Menu and guarded against losing edits.
  click('#menuButton');assert js('document.querySelector("#modal .menu-list button").textContent')=='New empty song'
  click('#modal .menu-list button');assert js('document.querySelectorAll("#modal .actions button").length')==3
  click('#modal .actions button:first-child')
  assert not [x for x in c.log if x.startswith('EXCEPTION')],c.log
  print(name,'direct buttons, graphics, guarded demos passed',flush=True)
 print('direct interface checks passed',flush=True)
finally:
 browser.terminate();browser.wait();server.shutdown();server.server_close()
