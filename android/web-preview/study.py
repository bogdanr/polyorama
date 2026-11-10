#!/usr/bin/env python3
"""Live-source, read-only light-study server. No APK builds to iterate the scene.
Build audio: SYNTH_ONLY=1 HY300_BUILD_TAG=light-study android/web-preview/build.sh
Run: python3 android/web-preview/study.py [--bind 0.0.0.0] [--port 8481]
The visual preview works over LAN; browser audio needs localhost / a secure context.
"""
from pathlib import Path
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import unquote,urlsplit
import argparse,json,sys
sys.dont_write_bytecode=True
from study_catalog import catalog
root=Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--port',type=int,default=8481);p.add_argument('--bind',default='127.0.0.1');p.add_argument('--engine',type=Path,default=Path('/mnt/nvme0n1p6/hy300/build/web-preview-light-study/site'));args=p.parse_args()
scene=root/'musicviz/src/main/assets/light-study';three=root/'agent/src/main/assets/web/planner/vendor/three'
class Handler(BaseHTTPRequestHandler):
 def log_message(self,*args):pass
 def do_GET(self):
  path=unquote(urlsplit(self.path).path)
  if path=='/light-study/catalog.json':
   body=json.dumps(catalog(root),separators=(',',':')).encode();self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(body)));self.send_header('Cache-Control','no-store');self.end_headers();self.wfile.write(body);return
  if path=='/':
   self.send_response(302);self.send_header('Location','/light-study/');self.end_headers();return
  if path=='/light-study/':path+='index.html'
  mounts=[('/light-study/',scene),('/vendor/three/',three),('/engine/',args.engine)]
  for prefix,base in mounts:
   if not path.startswith(prefix):continue
   relative=path[len(prefix):]
   if relative not in (['index.html','style.css','studio.js','sculpture.js','signal.js','audio.js','causality.js','journey.js','journey.json','journey.html','journey-studio.js','journey.css'] if prefix=='/light-study/' else ['three.module.min.js','three.core.min.js','LICENSE'] if prefix=='/vendor/three/' else ['synth-worklet.js','polysynth.wasm']):self.send_error(404);return
   file=base/relative
   if not file.is_file():self.send_error(404);return
   body=file.read_bytes();self.send_response(200)
   self.send_header('Content-Type',{'.html':'text/html; charset=utf-8','.css':'text/css; charset=utf-8','.js':'text/javascript; charset=utf-8','.wasm':'application/wasm'}.get(file.suffix,'text/plain'))
   self.send_header('Content-Length',str(len(body)));self.send_header('Cache-Control','no-store');self.send_header('X-Content-Type-Options','nosniff');self.end_headers();self.wfile.write(body);return
  self.send_error(404)
print(f'Light study: http://localhost:{args.port}/light-study/\nLive sources: {scene}\nAMY: {args.engine}',flush=True)
ThreadingHTTPServer((args.bind,args.port),Handler).serve_forever()
