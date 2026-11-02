#!/usr/bin/env python3
"""Convert a private SMF arrangement to the four-part instrument preview format.

No downloads, dependencies or sound recordings. Output is local app data, not a bundled demo.
Specify every note-bearing track exactly once using --drums/--bass/--chords/--lead.
Sections A–H follow the source order and loop independently. Long notes are split at boundaries.
"""
import argparse
import collections
import json
import math
from pathlib import Path
import struct

PPQ = 96
BAR = 384

def read_midi(data):
    if len(data) > 5_000_000 or data[:4] != b'MThd':
        raise ValueError('Expected a Standard MIDI File under 5 MB')
    header = int.from_bytes(data[4:8], 'big')
    fmt, count, division = struct.unpack('>HHH', data[8:14])
    if header < 6 or fmt not in (0, 1) or not division or division & 0x8000:
        raise ValueError('Only synchronous PPQ MIDI formats 0 and 1 are supported')
    pos = 8 + header
    tracks, tempos, signatures, bends = [], [], [], 0
    for track in range(count):
        if data[pos:pos+4] != b'MTrk':
            raise ValueError('Missing MIDI track')
        size = int.from_bytes(data[pos+4:pos+8], 'big')
        d = data[pos+8:pos+8+size]
        if len(d) != size:
            raise ValueError('Truncated MIDI track')
        pos += size + 8
        i = tick = status = 0
        held = collections.defaultdict(collections.deque)
        sustained = collections.defaultdict(list)
        pedal = collections.defaultdict(bool)
        notes, name = [], ''
        def byte():
            nonlocal i
            if i >= len(d):
                raise ValueError('Truncated MIDI event')
            v = d[i]; i += 1
            return v
        def vlq():
            value = 0
            for _ in range(4):
                v = byte(); value = (value << 7) | (v & 127)
                if v < 128:
                    return value
            raise ValueError('Invalid MIDI variable-length number')
        def finish(pitch, onset, velocity, end):
            notes.append((onset, max(onset+1, end), pitch, velocity))
        def release(ch):
            for pitch, onset, velocity in sustained[ch]:
                finish(pitch, onset, velocity, tick)
            sustained[ch].clear()
        while i < len(d):
            tick += vlq()
            if i >= len(d):
                raise ValueError('Missing MIDI status')
            if d[i] >= 128:
                status = byte()
            if status == 255:
                kind, size = byte(), vlq()
                payload = bytes(byte() for _ in range(size))
                if kind == 3:
                    name = payload.decode('utf-8', errors='replace')
                if kind == 81:
                    if size != 3:
                        raise ValueError('Invalid MIDI tempo')
                    tempos.append((tick, int.from_bytes(payload, 'big')))
                if kind == 88:
                    signatures.append(payload[:2])
                status = 0
                continue
            if status in (240, 247):
                size = vlq()
                for _ in range(size): byte()
                status = 0
                continue
            if not 128 <= status <= 239:
                raise ValueError('Invalid MIDI running status')
            kind, ch = status & 240, status & 15
            a = byte(); b = byte() if kind not in (192, 208) else 0
            if a > 127 or b > 127:
                raise ValueError('Invalid MIDI data byte')
            if kind == 144 and b:
                held[ch, a].append((tick, b))
            elif kind == 128 or (kind == 144 and not b):
                if held[ch, a]:
                    onset, velocity = held[ch, a].popleft()
                    if pedal[ch]: sustained[ch].append((a, onset, velocity))
                    else: finish(a, onset, velocity, tick)
            elif kind == 176 and a == 64:
                pedal[ch] = b >= 64
                if not pedal[ch]: release(ch)
            elif kind == 224 and (a | b << 7) != 8192:
                bends += 1
        for (ch, pitch), pending in held.items():
            for onset, velocity in pending: finish(pitch, onset, velocity, tick)
        for ch in list(sustained): release(ch)
        tracks.append(dict(name=name, notes=sorted(notes)))
    if any(s != bytes([4, 2]) for s in signatures):
        raise ValueError('The current instrument uses 4/4 sections')
    values = {v for _, v in tempos}
    if len(values) > 1 or any(v <= 0 for v in values):
        raise ValueError('Tempo changes need a tempo-map capable player')
    bpm = round(60_000_000 / next(iter(values), 500_000))
    if not 40 <= bpm <= 240:
        raise ValueError('Tempo is outside the instrument range')
    if bends:
        raise ValueError('This arrangement uses pitch bends that the four-part importer cannot preserve')
    return division, bpm, tracks

def convert(data, title, groups):
    division, bpm, tracks = read_midi(data)
    assigned = [t for group in groups for t in group]
    if len(groups) != 4 or len(assigned) != len(set(assigned)) or any(t < 0 or t >= len(tracks) for t in assigned):
        raise ValueError('Assign valid tracks once to each of four parts')
    if any(t['notes'] and i not in assigned for i, t in enumerate(tracks)):
        raise ValueError('Every note-bearing track must be assigned')
    if not title.strip() or len(title) > 80:
        raise ValueError('A title of 1–80 characters is required')
    converted = []
    for group in groups:
        merged = {}
        for index in group:
            for start, end, pitch, velocity in tracks[index]['notes']:
                onset = round(start * PPQ / division)
                until = max(onset+1, round(end * PPQ / division))
                key = onset, until, pitch
                merged[key] = max(merged.get(key, 0), velocity)
        converted.append([(a, b, p, v/127) for (a, b, p), v in sorted(merged.items())])
    last = max((n[1] for part in converted for n in part), default=0)
    if not last:
        raise ValueError('No notes found')
    if last > 64*BAR:
        raise ValueError('Arrangement exceeds eight 8-bar sections; supply a shorter MIDI excerpt')
    patterns = []
    for section in range(8):
        at = section*8*BAR
        bars = min(8, max(1, math.ceil((last-at)/BAR))) if at < last else 8
        end = at + bars*BAR
        clips = []
        for part in converted:
            notes = [[max(a, at)-at, min(b, end)-max(a, at), pitch, round(v, 6)] for a,b,pitch,v in part if a < end and b > at]
            if len(notes) > 512:
                raise ValueError('More than 512 notes in one part/section; reduce track layering')
            clips.append(dict(notes=notes, motions=[]))
        patterns.append(dict(bars=bars, clips=clips))
    params = [dict(level=.48, reverb=.04),
              dict(level=.48, cutoff=.38, resonance=.1, attack=0, decay=.46, sustain=.55, release=.16, reverb=.025),
              dict(level=.36, cutoff=.58, attack=.22, decay=.55, sustain=.72, release=.38, chorus=.12, reverb=.17),
              dict(level=.48, cutoff=.74, resonance=.1, attack=0, decay=.42, sustain=.22, release=.19, reverb=.09)]
    parts = [dict(patch=p, muted=False, solo=False, unit='', parameters=values) for p,values in zip([258,0,4,7],params)]
    return dict(format='polyorama.instrument.preview',version=2,
                session=dict(format='polyorama.instrument',version=1,name=title.strip(),bpm=bpm,grid=0,visual='structure',parts=parts,patterns=patterns),
                settings=[dict(mode='poly',glide_ms=0,overlap_only=True,bypassed=[]) for _ in parts],
                muted_bars=[[[] for _ in parts] for _ in patterns])

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('input',type=Path);p.add_argument('output',type=Path)
    p.add_argument('--title',required=True)
    for name in ['drums','bass','chords','lead']:
        p.add_argument('--'+name,default='',help='Comma-separated zero-based MIDI track numbers')
    args = p.parse_args()
    groups = [[int(v) for v in getattr(args,k).split(',') if v] for k in ['drums','bass','chords','lead']]
    try: result = convert(args.input.read_bytes(),args.title,groups)
    except (ValueError, IndexError, struct.error) as e: p.error(str(e))
    args.output.parent.mkdir(parents=True,exist_ok=True)
    args.output.write_text(json.dumps(result,separators=(',',':'))+'\n')
    metadata=dict(title=result['session']['name'],bpm=result['session']['bpm'],bars=result['session']['patterns'][0]['bars'],source_size=args.output.stat().st_size)
    args.output.with_suffix('.meta.json').write_text(json.dumps(metadata,separators=(',',':'))+'\n')
    print(args.output.name, result['session']['bpm'],'bpm',sum(bool(c['notes']) for s in result['session']['patterns'] for c in s['clips']),'occupied clips')

if __name__ == '__main__': main()
