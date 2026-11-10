#!/usr/bin/env python3
"""Silent light-scene UI/renderer checks. All profiles and screenshots must use DATA TMPDIR."""
import importlib.util,os,subprocess,json,time,urllib.request,tempfile,threading,base64
from pathlib import Path
from http.server import ThreadingHTTPServer
import fixture
root=Path(__file__).resolve().parents[5]
spec=importlib.util.spec_from_file_location('runner',root/'android/agent/src/test/planner/run.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
out=Path(tempfile.mkdtemp(prefix='instrument-light-'));print(out,flush=True)
server=ThreadingHTTPServer(('127.0.0.1',0),fixture.Handler);threading.Thread(target=server.serve_forever,daemon=True).start();port=m.free_port()
browser=subprocess.Popen(['/usr/bin/chromium','--headless=new','--no-sandbox','--no-first-run','--disable-dev-shm-usage','--use-angle=swiftshader','--enable-unsafe-swiftshader','--disable-background-networking',f'--user-data-dir={out}/browser',f'--remote-debugging-port={port}','about:blank'],stdout=subprocess.DEVNULL,stderr=open(out/'chromium.log','w'),env={**os.environ,'XDG_CONFIG_HOME':str(out),'XDG_CACHE_HOME':str(out)})
try:
 for _ in range(100):
  try:
   if json.load(urllib.request.urlopen(f'http://127.0.0.1:{port}/json',timeout=1)):break
  except Exception:pass
  time.sleep(.2)
 c=m.Cdp(port)
 for d in ['Runtime.enable','Log.enable','Page.enable']:c.call(d)
 def js(s):return c.eval(s)
 def click(s):js('document.querySelector('+json.dumps(s)+').click()');c.pump(.35)
 for name,w,h in [('phone',384,750),('short',360,640),('landscape',750,354),('desktop',1280,900)]:
  fixture.state['visual_state']=dict(mode='spectacle',pinned=-1,screen=False)
  fixture.state['held']=[dict(part=1,pitch=48,velocity=.8,at=int(time.time()*1000)-50),dict(part=2,pitch=64,velocity=.6,at=int(time.time()*1000)-50)]
  c.open(f'http://127.0.0.1:{server.server_port}/instrument-preview/',w,h,w<1000);assert c.wait_for('window.previewReady',8),c.log
  if name=='phone':
   js('window.savedFlow=window.PolyoramaFlow;window.PolyoramaFlow=undefined')
   click('#lightButton');assert js('document.querySelector("#lightPanel").hidden')
   assert js('!document.querySelector("#instrument").hidden')
   assert js('document.querySelector("#notice").textContent')
   js('window.PolyoramaFlow=window.savedFlow')
  click('#lightButton');assert js('!document.querySelector("#lightPanel").hidden')
  assert js('document.querySelector("#instrument").hidden')
  stats=js('document.querySelector("#lightCanvas")._polyoramaFlow.stats');assert stats['frames']>0 and not stats['error'],stats
  assert stats['backend']=='webgl',stats
  click('#lightExplore');assert js('document.querySelector("#lightExplore").getAttribute("aria-pressed")')=='true'
  click('#lightPin');pinned=fixture.state['visual_state']['pinned'];assert pinned>=0
  fixture.state['selected']=(pinned+1)%4;c.pump(.5)
  assert js('document.querySelector("#lightPart").textContent')==fixture.strings['en']['instrument_'+['drums','bass','chords','lead'][pinned]]
  click('#lightPin');assert fixture.state['visual_state']['pinned']==-1
  assert js('document.querySelector("#lightPart").textContent')==fixture.strings['en']['instrument_'+['drums','bass','chords','lead'][fixture.state['selected']]]
  assert js('document.querySelector("#lightBack").getBoundingClientRect().right<=innerWidth')
  assert js('document.querySelector("#lightCanvas").getBoundingClientRect().height===innerHeight')
  c.shot(str(out/(name+'-explore.png')))
  click('#lightSpectacle');c.shot(str(out/(name+'-spectacle.png')))
  click('#lightBack');assert js('document.querySelector("#lightPanel").hidden')
  assert not fixture.state['visual_state']['screen']
  print(name,'modes/pin/back/WebGL passed',flush=True)
 # Deterministic renderer sequence, observed stages with an explicitly synthetic test waveform.
 base=fixture.state.copy()
 c.open(f'http://127.0.0.1:{server.server_port}/light/flow.html',1280,720,False);c.pump(.5)
 js('window.flowTest=scene;window.flowBase='+json.dumps(base))
 data_path=os.environ.get('LIGHT_AUDIO_FIXTURE')
 if data_path:
  measured=json.loads(Path(data_path).read_text());js('flowBase.visual_audio='+json.dumps(measured))
 js("flowBase.selected=1;flowBase.session.parts[1].parameters={level:.65,cutoff:.7,resonance:.7,chorus:.4,delay:.5,reverb:.3};flowBase.visual_state={mode:'explore',pinned:1,screen:true};flowBase.held=[{part:1,pitch:48,velocity:.8,at:flowBase.show_ms-100}]")
 for n in [1,2,3,4,10]:
  for i in range(n):
   js(f"flowTest.update({{...flowBase,visual_layout:{{index:{i},count:{n},range:PolyoramaFlow.segment({i},{n})}}}})");c.pump(.08)
   stats=js('flowTest.stats');assert not stats['error'] and stats['vertices']<100000,stats
  print(n,'walls passed',flush=True)
 js('flowTest.update({...flowBase,visual_layout:{index:0,count:1,range:[0,1]},labels:{spectacle:"Spectacle",explore:"Explore",pin:"Pin instrument",back:"Instrument",observed:"Live sound",conceptual:"Sound model",parts:["Drums","Bass","Chords","Lead"],stages:["Source","Filter","Envelope","Effects","Space"]}})');c.pump(.3)
 js('lightFrame(flowTest.frame)');c.pump(.05);c.shot(str(out/'observed-explore.png'))
 # Short silent review recording, using real engine observations when supplied.
 js("window.movieChunks=[];window.movie=new MediaRecorder(document.querySelector('#flow').captureStream(25),{mimeType:'video/webm;codecs=vp8'});movie.ondataavailable=e=>movieChunks.push(e.data);movie.start()")
 for i in range(48):
  js('lightFrame({...flowBase,show_ms:flowBase.show_ms+'+str(i*40)+',visual_layout:{index:0,count:1,range:[0,1]},labels:flowTest.frame.labels})');c.pump(.045)
 encoded=js("new Promise(resolve=>{movie.onstop=()=>{const reader=new FileReader();reader.onload=()=>resolve(reader.result.split(',')[1]);reader.readAsDataURL(new Blob(movieChunks,{type:'video/webm'}));};movie.stop();})")
 (out/'light-explore.webm').write_bytes(base64.b64decode(encoded))

 # Distinct drum geometries, automation, and suppression of future sequenced notes.
 js("window.drumFrame={...flowTest.frame,visual_state:{mode:'spectacle',pinned:-1,screen:true},visual_audio:{},held:[36,38,42,39].map(pitch=>({part:0,pitch,velocity:.9,at:flowTest.frame.show_ms-20}))};lightFrame(drumFrame)");c.pump(.35)
 assert js('flowTest.stats.vertices')>0
 assert not js('flowTest.stats.error')
 assert js("flowTest.effective({...drumFrame,running:true,start_ms:drumFrame.show_ms-200,session:{...drumFrame.session,patterns:[{bars:2,clips:[{motions:[[0,'cutoff',.2]]},{},{},{}]}]},pattern:0},drumFrame.show_ms).session.parts[0].parameters.cutoff") == .2
 js("window.futureFrame=JSON.parse(JSON.stringify(flowBase));futureFrame.running=true;futureFrame.start_ms=1000;futureFrame.pattern=0;futureFrame.held=[];futureFrame.loop={from:0,to:0};futureFrame.session.patterns[0]={bars:2,clips:Array.from({length:4},()=>({notes:[],motions:[]}))};futureFrame.session.patterns[0].clips[1].notes=[[384,96,60,.8]];flowTest.live.clear()")
 assert js('flowTest.notes(futureFrame,1000,1).length')==0
 # Reconnect with an empty frame cannot replay stale notes or crash the renderer.
 js('flowTest.update({...flowTest.frame,show_ms:flowTest.frame.show_ms+3000,held:[],running:false,visual_audio:{}})');c.pump(1.4)
 assert not js('flowTest.stats.error')
 # A named controller action is available in the same mapping sheet as transport actions.
 assert 'visual_toggle' in (root/'android/agent/src/main/assets/web/instrument/app.js').read_text()
 print('PASS light scene',json.dumps(js('flowTest.stats')),flush=True)
finally:
 browser.terminate();browser.wait(timeout=15);server.shutdown()
