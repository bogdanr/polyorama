#!/usr/bin/env python3
"""Bundle the accepted vector renderer for offline Android/WebView83. Output belongs on DATA."""
import argparse,json,re,sys
from pathlib import Path
sys.dont_write_bytecode=True
android=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(android/'web-preview'))
from study_catalog import catalog
p=argparse.ArgumentParser();p.add_argument('--out',type=Path,required=True);a=p.parse_args()
base=catalog(android)
all_juno=catalog(android,[(f'AMY {i}',i,[60]) for i in range(128)])
raw=(android/'third_party/amy/src/patches.h').read_text()
presets={str(t['patch']):t for t in all_juno['tracks']}
for patch in range(128,257):
 m=re.search(r'/\* '+str(patch)+r': (.*?) \*/',raw)
 presets[str(patch)]={'name':'Voice','patch':patch,'title':m.group(1) if m else f'AMY {patch}','kind':'observed','family':'FM voice' if patch<256 else 'Sampled piano','notes':[60],'sources':[],'supportsEnvelope':False}
# The FM topology comes from AMY's own algorithm flags, not a decorative six-wave layout.
alg_text=(android/'third_party/amy/src/algorithms.c').read_text()
algorithms=[[int(v,16) for v in re.findall(r'0x[0-9a-f]+',line)] for line in alg_text.splitlines() if re.search(r'\{ \{ 0x',line)]
for patch in range(128,256):
 wire=re.search(r'/\* '+str(patch)+r': .*? \*/ "([^\"]+)"',raw).group(1)
 algorithm=int(re.search(r'o(\d+)Z',wire).group(1));nodes=[]
 for osc in range(2,8):
  command=re.search(r'v'+str(osc)+r'(?=[^0-9])([^Z]+)',wire).group(1)
  ratio=re.search(r'I([\d.]+)',command);env=re.search(r'A([\d.,-]+)',command)
  nodes.append({'label':str(8-osc),'ratio':float(ratio.group(1)) if ratio else 1,'envelope':[float(v) for v in env.group(1).split(',')] if env else []})
 buses={1:[],2:[]};edges=[];carriers=[];flags=algorithms[algorithm]
 for i,flag in enumerate(flags):
  incoming=buses[1] if flag&16 else buses[2] if flag&32 else []
  edges.extend([[other,i] for other in incoming])
  target=1 if flag&1 else 2 if flag&2 else 0
  if target:buses[target]=(buses[target] if flag&4 else [])+[i]
  else:carriers.append(i)
 presets[str(patch)]['fm']={'algorithm':algorithm,'nodes':nodes,'edges':edges,'carriers':carriers,'feedback':[[a,b] for a,af in enumerate(flags) if af&128 for b,bf in enumerate(flags) if bf&64]}
for descriptor in presets.values():
 if descriptor['patch']<128:
  descriptor['supportsEnvelope']=True
  if any(s['kind'] in ('noise','unknown') for s in descriptor['sources']):descriptor['kind']='observed'
presets['258']=base['tracks'][0]
# Read every built-in drum map entry, preserving sample identity and playback transposition.
pcm_text=(android/'third_party/amy/src/pcm_samples_tiny.h').read_text().split('= {',1)[1].split('};',1)[0].split('#',1)[0]
pcm=[int(x) for x in re.findall(r'-?\d+',pcm_text)]
maps=(android/'third_party/amy/src/pcm_tiny.h').read_text();samples={}
for m in re.finditer(r'/\* \[(\d+)\].*?\*/\s*\{([^}]+)\},\s*/\* (.*?) \*/',maps):
 index=int(m.group(1))
 if index>10:continue
 offset,length,_,_,base_note=[int(x) for x in m.group(2).split(',')];data=pcm[offset:offset+length]
 bins=[data[i*length//256:(i+1)*length//256] for i in range(256)]
 samples[index]={'id':index,'label':m.group(3),'base':base_note,'seconds':length/22050,'low':[round(min(v)/32768,5) for v in bins],'high':[round(max(v)/32768,5) for v in bins],'points':[round(data[i*length//512]/32768,5) for i in range(512)]}
wire=re.search(r'/\* 258: MIDI drums \(pcm_tiny ROM\) \*/ "([^"]+)"',raw).group(1)
drum_map={}
for m in re.finditer(r'v(\d+)w7p(\d+)Zio(\d+),[^Z]+?v\d+n(\d+)',wire):
 _,sample_id,note,play_note=map(int,m.groups());sample=dict(samples[sample_id]);sample['seconds']/=2**((play_note-sample['base'])/12)
 name={0:'Maraca',1:'Kick',2:'Snare',4:'Rim',5:'Snare',6:'Closed hat',7:'Open hat',8:'Tom',9:'Clap',10:'Cowbell'}.get(sample_id,sample['label'])
 drum_map[note]={'name':name,'pitch':note,'sample':sample}
source=android/'musicviz/src/main/assets/light-study'
polyfill="if(!Array.prototype.at)Object.defineProperty(Array.prototype,'at',{value:function(i){i=Math.trunc(i)||0;return this[i<0?this.length+i:i];}});\n"
parts=["/* Generated from the shared vector atlas by tools/build_signal_atlas.py. No audio engine. */\n(function(){'use strict';\n",polyfill]
for name in ['signal.js','causality.js','sculpture.js','journey.js']:
 text=(source/name).read_text();text=re.sub(r'^import .*?;\n','',text,flags=re.M);text=re.sub(r'\bexport (?=(?:const|function|class))','',text);parts.append(text)
parts.append('const JOURNEY='+ (source/'journey.json').read_text()+';\n')
parts.extend(['\nconst ATLAS_CATALOG='+json.dumps(base,separators=(',',':'))+';\n','const ATLAS_PRESETS='+json.dumps(presets,separators=(',',':'))+';\n','const ATLAS_DRUMS='+json.dumps(drum_map,separators=(',',':'))+';\n',(source/'wall.js').read_text(),'\n})();\n'])
a.out.mkdir(parents=True,exist_ok=True);(a.out/'catalog.json').write_text(json.dumps({'tracks':base['tracks'],'presets':presets,'drums':drum_map},separators=(',',':')));(a.out/'flow.js').write_text('\n'.join(parts));(a.out/'journey.json').write_text((source/'journey.json').read_text())
print('Signal atlas:',len(presets),'presets,',len(drum_map),'drum mappings,', (a.out/'flow.js').stat().st_size,'bytes')
