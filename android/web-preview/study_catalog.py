"""Read visual source descriptions from the same pinned AMY ROM used by the instrument.
No hand-maintained list of invented oscillators or substitute drum recordings.
"""
import json,re
from pathlib import Path

def catalog(root:Path, entries=None):
 rom=root/'third_party/amy/src'
 patches=(rom/'patches.h').read_text()
 pcm_text=(rom/'pcm_samples_tiny.h').read_text().split('= {',1)[1].split('};',1)[0].split('#',1)[0]
 pcm=[int(x) for x in re.findall(r'-?\d+',pcm_text)]
 maps=(rom/'pcm_tiny.h').read_text()
 samples={}
 for index,label in [(1,'Kick'),(2,'Snare'),(6,'Closed hat')]:
  m=re.search(r'/\* \['+str(index)+r'\].*?\*/\s*\{([^}]+)\}',maps)
  offset,length,_,_,base=[int(x) for x in m.group(1).split(',')]
  data=pcm[offset:offset+length];bins=256
  # Min/max preserves transient peaks; both arrays are the actual ROM waveform.
  ranges=[data[i*length//bins:(i+1)*length//bins] for i in range(bins)]
  samples[index]={'label':label,'base':base,'seconds':length/22050,'low':[round(min(a)/32768,5) for a in ranges],'high':[round(max(a)/32768,5) for a in ranges],'points':[round(data[min(length-1,i*length//512)]/32768,5) for i in range(512)]}
 tracks=[]
 for name,patch,pitches in (entries or [('Drums',258,[36,38,42]),('Bass',4,[36]),('Chords',0,[48,51,55]),('Lead',7,[72])]):
  if patch==258:
   # These notes resolve to v1/p1/n39, v3/p2/n45 and v7/p6/n53 in patch258.
   tracks.append({'name':name,'patch':patch,'title':'PCM drum kit','kind':'sample','notes':pitches,'sources':[{'name':samples[s]['label'],'sample':samples[s],'pitch':n} for s,n in zip([1,2,6],pitches)]});continue
  m=re.search(r'/\* '+str(patch)+r': (.*?) \*/ "([^"]+)"',patches);wire=m.group(2)
  oscs={}
  for command in wire.split('Z'):
   v=re.match(r'v(\d+)',command)
   if not v:continue
   d=oscs.setdefault(int(v.group(1)),{})
   for key,pattern in [('wave',r'w(\d+)'),('amp',r'a(-?[\d.]+)'),('freq',r'f([\d.]+)'),('duty',r'd([\d.]+)')]:
    value=re.search(pattern,command)
    if value:d[key]=float(value.group(1))
  sources=[]
  for i,d in oscs.items():
   if i<2 or d.get('amp',0)<=0:continue
   kind={1:'pulse',3:'saw',5:'noise'}.get(d.get('wave'),'unknown')
   sources.append({'name':('Sub' if i==4 else kind.title()),'kind':kind,'amp':d['amp'],'ratio':d.get('freq',440)/440,'duty':d.get('duty',.5),'osc':i})
  tracks.append({'name':name,'patch':patch,'title':m.group(1),'kind':'subtractive','notes':pitches,'sources':sources})
 return {'tracks':tracks,'provenance':'AMY patches.h + pcm_tiny.h + pcm_samples_tiny.h','sampleRate':48000}
