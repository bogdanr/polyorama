#!/usr/bin/env python3
"""Local UI fixture only. Never contacts a projector or produces audio."""
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from pathlib import Path
from urllib.parse import urlsplit, parse_qs
import copy, json, sys, time
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[5]/'android/agent/src/main'
WEB=ROOT/'assets/web'
REMOTE=ROOT.parents[2]/'remote/src/main'
notes=[[[0,24,36,.85],[192,24,36,.75],[96,24,38,.8],[288,24,38,.8]],[[0,72,48,.8],[144,48,55,.7],[288,72,46,.8]],[[0,288,60,.6],[0,288,64,.6],[0,288,67,.6]],[[96,48,72,.7],[240,24,76,.7]]]
patterns=[dict(bars=2,clips=[dict(notes=copy.deepcopy(n),motions=[]) for n in notes])]+[dict(bars=2,clips=[dict(notes=[],motions=[]) for _ in range(4)]) for _ in range(7)]
state=dict(active=True,leader='centre',control_wall='centre',revision=1,session=dict(format='polyorama.instrument',version=1,name='First light',bpm=110,grid=24,visual='structure',parts=[dict(patch=p,muted=False,solo=False,parameters={},unit='') for p in [258,4,0,7]],patterns=patterns),running=False,start_ms=0,pattern=0,pending=None,recording=False,view='jam',selected=0,surfaces=[],held=[],members=[dict(id=i,name=n,wall=x) for x,(i,n) in enumerate([('left','Left'),('centre','Centre'),('right','Right')])],takes=[],kinect=dict(enabled=False),error='')
state.update(output='phone',controllers=[],ble_devices=[],bar_states=[[[dict(muted=False,effective=False,queued=False) for _ in range(2)] for _ in range(4)] for _ in range(8)],preview=True,voice_settings=[dict(mode='poly',glide_ms=0,overlap_only=True,bypassed=[]) for _ in range(4)],commands=[],can_undo=True,can_redo=False,songs=[],song_id=None,dirty=False,capabilities=dict(reset_sound=True,room=False,midi=False,song_files=True,clear=True,glide_parts=[1,2,3]))
state['demos']=[dict(id=i,title='demo_'+k+'_title',description='demo_'+k+'_help',bpm=b,bars=n) for i,k,b,n in [('lucky_chords','lucky',116,4),('french_house','house',122,4),('joy_house','joy',122,8)]]
strings={}
for lang,path in [('en','values'),('ro','values-ro')]:
 strings[lang]={e.attrib['name']:e.text.replace("\\'", "'") if e.text else '' for e in ET.parse(REMOTE/'res'/path/'strings.xml').getroot().findall('string')}
class Handler(SimpleHTTPRequestHandler):
 def __init__(self,*a,**kw): super().__init__(*a,directory=str(WEB),**kw)
 def log_message(self,*a): pass
 def out(self,obj,code=200):
  data=json.dumps(obj).encode(); self.send_response(code); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(data))); self.end_headers(); self.wfile.write(data)
 def do_GET(self):
  if self.path.startswith('/instrument-preview/'):
   self.path=self.path.replace('/instrument-preview/','/instrument/',1)
  path=urlsplit(self.path).path
  if path in ['/instrument/flow.js','/light/flow.js','/light/flow.html']:
   data=(ROOT.parents[2]/'musicviz/src/main/assets/light'/path.rsplit('/',1)[1]).read_bytes();self.send_response(200);self.send_header('Content-Type','text/html' if path.endswith('.html') else 'text/javascript');self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data);return
  if path=='/i18n.json': return self.out(strings)
  if path=='/api/instrument' and state.get('unavailable'): return self.out(dict(ok=False,error='room_unavailable'),503)
  if path=='/api/instrument': state['show_ms']=int(time.time()*1000); return self.out(state)
  if path=='/api/instrument/tests': return self.out(dict(busy=False,clips=[dict(id=k,ready=False) for k in ['sounds','envelope','dry','wet','session']]))
  return super().do_GET()
 def do_POST(self):
  q={k:v[0] for k,v in parse_qs(self.rfile.read(int(self.headers.get('Content-Length',0))).decode()).items()}; action=q.get('action'); p=int(q.get('part',0)); s=state['session']; state['show_ms']=int(time.time()*1000)
  state['commands'].append(q)
  if action=='fixture_unavailable': state['unavailable']=True
  elif action=='fixture_available': state['unavailable']=False
  elif action=='fixture_dirty': state['dirty']=True
  elif action=='starter': state.update(running=False,pattern=0,dirty=True)
  elif action=='fixture_keyboard': state['controllers']=[dict(id='midi:test',label='Korg keyboard',connected=True,follow=True,part=state['selected'],learning=None)]
  elif action=='bar_mute':
   v=state['bar_states'][state['pattern']][p][int(q['bar'])]; v.update(muted=not v['muted'],effective=not v['muted'])
  elif action=='controller_trigger':
   d=state['controllers'][0];d.update(trigger_stage='learn' if q['stage']=='learn' else '',candidate=[])
  elif action=='controller_assign':
   d=state['controllers'][0];d.update(follow=int(q['target'])<0,part=state['selected'] if int(q['target'])<0 else int(q['target']))
  elif action=='play': state['running']=not state['running']; state['start_ms']=state['show_ms']+300
  elif action=='record': state['recording']=not state['recording']
  elif action=='select':
   state['selected']=p
   for d in state['controllers']:
    if d['follow']:d['part']=p
  elif action=='view': state['view']=q['view']
  elif action=='visual_control':
   cfg=state.setdefault('visual_state',dict(mode='spectacle',pinned=-1,screen=False))
   if 'mode' in q: cfg['mode']=q['mode']
   if 'pinned' in q: cfg['pinned']=int(q['pinned'])
   if 'screen' in q: cfg['screen']=q['screen']=='1'
  elif action=='visual': s['visual']=q['visual']
  elif action=='parameter':
   s['parts'][p]['parameters'][q['parameter']]=float(q['value'])
   if p==0:
    if q["parameter"] in ["attack","decay"]: state["voice_settings"][p]["hit_shape"]=True
    if q["parameter"] in ["cutoff","resonance"]: state["voice_settings"][p]["hit_filter"]=True
  elif action=='patch': s['parts'][p]['patch']=int(q['patch'])
  elif action=='loop_range': state['loop']=dict(from_=int(q['from']),to=int(q['to']),pending_from=None);state['loop']['from']=state['loop'].pop('from_')
  elif action=='pattern':
   if state['running']:state['pending']=int(q['pattern'])
   else:state['pattern']=int(q['pattern']);state['loop']=dict(to=0,pending_from=None);state['loop']['from']=0
  elif action=='duplicate': s['patterns'][int(q['pattern'])]=copy.deepcopy(s['patterns'][state['pattern']])
  elif action=='bars': s['patterns'][state['pattern']]['bars']=int(q['bars'])
  elif action=='tempo': s['bpm']=int(q['bpm'])
  elif action=='grid': s['grid']=int(q['grid'])
  elif action=='save': s['name']=q.get('name',''); state['takes']=[dict(id='take-1',name=s['name'])]
  elif action=='solo':
   enable=not s['parts'][p]['solo']
   for i,part in enumerate(s['parts']):part['solo']=enable and i==p
  elif action=='mute': s['parts'][p]['muted']=not s['parts'][p]['muted']
  elif action=='clear_solos':
   for part in s['parts']: part['solo']=False
  elif action=='bypass':
   b=state['voice_settings'][p]['bypassed']; effect=q['effect']; b.remove(effect) if effect in b else b.append(effect)
  elif action=='hit':
   for key in ['shape','filter']:
    if key in q: state['voice_settings'][p]['hit_'+key]=q[key]=='1'
  elif action=='voice':
   state['voice_settings'][p].update({k:(int(v) if k=='glide_ms' else v in ['true','1'] if k=='overlap_only' else v) for k,v in q.items() if k in ['mode','glide_ms','overlap_only']})
  elif action=='step':
   n=[int(q['tick']),int(q.get('length',24)),int(q['pitch']),.8]; ns=s['patterns'][state['pattern']]['clips'][p]['notes']; old=[v for v in ns if v[0]==n[0] and v[2]==n[2]]
   if old: ns.remove(old[0])
   else: ns.append(n)
  state['revision']+=1; state['ok']=True; return self.out(state)
if __name__=='__main__': ThreadingHTTPServer(('127.0.0.1',18483),Handler).serve_forever()
