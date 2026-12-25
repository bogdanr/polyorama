"""Muse lab .bin -> flat arrays, same output as the wall decoder's MuseLabExportTest, no Gradle.
usage: lab_export.py [--out DIR] file.bin ..."""
import argparse, json, struct
from pathlib import Path
import numpy as np

class Stream:
    def __init__(s, rate, per, ch):
        s.rate, s.per, s.ch = rate, per, ch
        s.first = -1; s.last = [-1]*ch; s.un = [-1]*ch; s.v = {}; s.pk = []; s.lost = 0
    def add(s, c, seq, v, t):
        if s.un[c] < 0:
            if s.first < 0: s.first = seq
            u = seq
            while u < s.first - 32768: u += 65536
        else:
            d = (seq - s.last[c]) & 0xFFFF
            if d >= 32768: d -= 65536
            if d <= 0: return
            if d > 1: s.lost += d - 1
            u = s.un[c] + d
        s.un[c] = u; s.last[c] = seq
        i0 = (u - s.first)*s.per
        for k in range(s.per):
            s.v.setdefault(i0+k, np.full(s.ch, np.nan, 'f4'))[c] = v[k]
        if c == 0: s.pk.append((i0+s.per-1, t))
    def rows(s):
        n = max(s.v, default=-1)+1
        x = np.full((n, s.ch), np.nan, 'f4')
        for i, r in s.v.items():
            if i >= 0: x[i] = r
        filled = np.zeros(n, bool)
        for c in range(s.ch):
            good = np.flatnonzero(~np.isnan(x[:, c]))
            if not len(good): continue
            bad = np.flatnonzero(np.isnan(x[:, c])); bad = bad[(bad > good[0]) & (bad < good[-1])]
            x[bad, c] = np.interp(bad, good, x[good, c]); filled[bad] = True
        return x, filled
    def clock(s):
        if not s.pk: return None, None
        b0 = 1000/s.rate; bk = {}
        for i, t in s.pk:
            k = int(t/10000)
            if k not in bk or t - i*b0 < bk[k][1] - bk[k][0]*b0: bk[k] = (i, t)
        p = np.array(list(bk.values()), float)
        if len(p) < 2: return p[0, 1] - p[0, 0]*b0, b0
        x, y = p.T; x0 = x - x.mean(); sxx = (x0*x0).sum()
        b = (x0*(y-y.mean())).sum()/sxx if sxx else b0
        return y.mean() - b*x.mean(), b

def export(src, out):
    d = src.read_bytes()
    assert d[:4] == b'MUSE', 'not a Muse recording'
    # CHARS: control, EEG x5, PPG x3, accel, gyro, telemetry
    eeg, ppg, imu = Stream(256, 12, 4), Stream(64, 6, 3), Stream(52, 3, 6)
    o = 8; acc = None
    while o + 6 <= len(d):
        t, i, n = struct.unpack_from('>iBB', d, o); p = d[o+6:o+6+n]; o += 6+n
        if i == 0 or i > 10 or len(p) < 20: continue
        seq = p[0] << 8 | p[1]
        if 1 <= i <= 4:
            a = np.frombuffer(p, 'u1', 18, 2).reshape(6, 3).astype(int)
            v = np.column_stack([a[:, 0] << 4 | a[:, 1] >> 4, (a[:, 1] & 15) << 8 | a[:, 2]]).ravel()
            eeg.add(i-1, seq, (v-0x800)*0.48828125, float(t))
        elif 6 <= i <= 8:
            a = np.frombuffer(p, 'u1', 18, 2).reshape(6, 3).astype(int)
            ppg.add(i-6, seq, a[:, 0] << 16 | a[:, 1] << 8 | a[:, 2], float(t))
        elif i == 9: acc = (seq, float(t), np.frombuffer(p, '>i2', 9, 2).reshape(3, 3)*0.0000610352)
        elif i == 10 and acc:
            g = np.frombuffer(p, '>i2', 9, 2).reshape(3, 3)*0.0074768
            for c in range(3):
                imu.add(c, acc[0], acc[2][:, c], acc[1]); imu.add(3+c, acc[0], g[:, c], acc[1])
            acc = None
    out.mkdir(parents=True, exist_ok=True); meta = {'source': src.name}
    for name, s in (('eeg', eeg), ('ppg', ppg), ('imu', imu)):
        x, f = s.rows(); x.astype('<f4').tofile(out/f'{name}.f32')
        if name == 'eeg': f.astype('u1').tofile(out/'eeg_filled.u8')
        np.array(s.pk, '<f8').tofile(out/f'{name}_packets.f64')
        a, b = s.clock()
        meta[name] = dict(rate=s.rate, channels=s.ch, samples=len(x), packets=len(s.pk), first_seq=s.first, lost_packets=s.lost,
                          filled_samples=int(f.sum()), clock_a_ms=a, clock_b_ms_per_sample=b)
    ev = Path(str(src)[:-4]+'.events.jsonl')
    if ev.is_file(): meta['events'] = str(ev)
    (out/'meta.json').write_text(json.dumps(meta)+'\n'); return meta

ap = argparse.ArgumentParser(); ap.add_argument('--out', type=Path); ap.add_argument('files', nargs='+', type=Path); a = ap.parse_args()
for f in a.files: print(json.dumps(export(f, (a.out/(f.name+'.export')) if a.out else Path(str(f)+'.export'))))
