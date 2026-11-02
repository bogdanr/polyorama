#!/usr/bin/env python3
"""Local UI fixture only. Never contacts a projector or produces audio."""
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from pathlib import Path
from urllib.parse import urlsplit, parse_qs
import copy, json, sys, time
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]/'main'
WEB=ROOT/'assets/web'
notes=[[[0,24,36,.85],[192,24,36,.75],[96,24,38,.8],[288,24,38,.8]],[[0,72,48,.8],[144,48,55,.7],[288,72,46,.8]],[[0,288,60,.6],[0,288,64,.6],[0,288,67,.6]],[[96,48,72,.7],[240,24,76,.7]]]
patterns=[dict(bars=2,clips=[dict(notes=copy.deepcopy(n),motions=[]) for n in notes])]+[dict(bars=2,clips=[dict(notes=[],motions=[]) for _ in range(4)]) for _ in range(7)]
state=dict(active=True,leader='centre',control_wall='centre',revision=1,session=dict(format='polyorama.instrument',version=1,name='First light',bpm=110,grid=24,visual='structure',parts=[dict(patch=p,muted=False,solo=False,parameters={},unit='') for p in [258,4,0,7]],patterns=patterns),running=False,start_ms=0,pattern=0,pending=None,recording=False,view='jam',selected=0,surfaces=[],held=[],members=[dict(id=i,name=n,wall=x) for x,(i,n) in enumerate([('left','Left'),('centre','Centre'),('right','Right')])],takes=[],kinect=dict(enabled=False),error='')
strings={}
for lang,path in [('en','values'),('ro','values-ro')]:
 strings[lang]={e.attrib['name']:e.text.replace("\\'", "'") if e.text else '' for e in ET.parse(ROOT/'res'/path/'strings.xml').getroot().findall('string')}
class Handler(SimpleHTTPRequestHandler):
 def __init__(self,*a,**kw): super().__init__(*a,directory=str(WEB),**kw)
 def log_message(self,*a): pass
 def out(self,obj,code=200):
  data=json.dumps(obj).encode(); self.send_response(code); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(data))); self.end_headers(); self.wfile.write(data)
 def do_GET(self):
  path=urlsplit(self.path).path
  if path=='/i18n.json': return self.out(strings)
  if path=='/api/instrument': state['show_ms']=int(time.time()*1000); return self.out(state)
  if path=='/api/instrument/tests': return self.out(dict(busy=False,clips=[dict(id=k,ready=False) for k in ['sounds','envelope','dry','wet','session']]))
  return super().do_GET()
 def do_POST(self):
  q={k:v[0] for k,v in parse_qs(self.rfile.read(int(self.headers.get('Content-Length',0))).decode()).items()}; action=q.get('action'); p=int(q.get('part',0)); s=state['session']; state['show_ms']=int(time.time()*1000)
  if action=='play': state['running']=not state['running']; state['start_ms']=state['show_ms']+300
  elif action=='record': state['recording']=not state['recording']
  elif action=='select': state['selected']=p
  elif action=='view': state['view']=q['view']
  elif action=='visual': s['visual']=q['visual']
  elif action=='parameter': s['parts'][p]['parameters'][q['parameter']]=float(q['value'])
  elif action=='patch': s['parts'][p]['patch']=int(q['patch'])
  elif action=='pattern': state['pattern']=int(q['pattern'])
  elif action=='duplicate': s['patterns'][int(q['pattern'])]=copy.deepcopy(s['patterns'][state['pattern']])
  elif action=='bars': s['patterns'][state['pattern']]['bars']=int(q['bars'])
  elif action=='tempo': s['bpm']=int(q['bpm'])
  elif action=='grid': s['grid']=int(q['grid'])
  elif action=='save': s['name']=q.get('name',''); state['takes']=[dict(id='take-1',name=s['name'])]
  elif action=='step':
   n=[int(q['tick']),int(q.get('length',24)),int(q['pitch']),.8]; ns=s['patterns'][state['pattern']]['clips'][p]['notes']; old=[v for v in ns if v[0]==n[0] and v[2]==n[2]]
   if old: ns.remove(old[0])
   else: ns.append(n)
  state['revision']+=1; state['ok']=True; return self.out(state)
if __name__=='__main__':
 ThreadingHTTPServer(('127.0.0.1',18482),Handler).serve_forever()
