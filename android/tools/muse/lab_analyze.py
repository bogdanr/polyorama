#!/usr/bin/env python3
"""Muse lab analysis (plan 2026-12-11 muse-lab v1, ML5).

Reads lab recordings (`files/muse/lab/<person>-<part>-<time>.bin` + `.events.jsonl`, copied to DATA
with `GET /api/muse/lab/file`) and reports, per part, what the detectors should be tuned to:

  mind    flash timing, ERP counted vs not (per electrode), the wall's guesses, an offline replay of
          the wall's classifier (guided runs only) and a leave-one-run-out one (every run)
  eyes    the forehead pair's step at each jump (sign + size -> MuseGlance.SIGN / GLANCE_UV), glance
          hits / misses / false alarms, alpha eyes closed vs open
  face    what the wall detected per cued gesture, muscle above 30 Hz forehead vs ears per gesture
          (-> MuseBrows.BROWS_UV / RATIO), blink size
  breath  the pacer's rate against the rate in the optics level, the heart rate and the head; the free
          minute's OK presses against the same
  hold    heart rate, pulse size and the red / infrared ratio R through both holds (R must rise late in
          a hold if the band's PPG order is red, infrared, ambient)

Each `.bin` is first exported to flat arrays by the wall's own decoder (core test MuseLabExportTest,
run here through lab_export.py when `<file>.bin.export/` is missing). Recordings hold a person's
signals: they, their exports and this script's output stay on DATA, never in git.

  . /mnt/nvme0n1p6/hy300/env.sh; . /mnt/nvme0n1p6/hy300/brain/env.sh   # numpy + scipy
  python3 -I android/tools/muse/lab_analyze.py /mnt/nvme0n1p6/hy300/spike/muse-lab-<date>/*.bin [--json out.json]
"""
import argparse
import json
import os
import subprocess
import sys
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np
from scipy import signal

EEG_HZ, PPG_HZ, IMU_HZ = 256, 64, 52
CH = ['TP9', 'AF7', 'AF8', 'TP10']
RED, IR, AMB = 0, 1, 2          # MuseOptics: the band's PPG order as measured
SYMBOLS = ['circle', 'triangle', 'square', 'star', 'cross', 'wave']
# MindReader's constants
LO_HZ, HI_HZ, PRE_MS, POST_MS, WIN0_MS, BIN_MS, REJECT_UV = 0.5, 12.0, 100, 700, 100, 40, 100.0

ANDROID = Path(__file__).resolve().parents[2]


# ---- Loading -------------------------------------------------------------------------------------

def export(bin_path: Path) -> Path:
    out = Path(str(bin_path) + '.export')
    if (out / 'meta.json').is_file():
        return out
    # lab_export.py = the wall's decoder in Python (byte-identical to MuseLabExportTest), no Gradle
    subprocess.run([sys.executable, '-I', str(Path(__file__).with_name('lab_export.py')), str(bin_path)], check=True, stdout=subprocess.DEVNULL)
    if not (out / 'meta.json').is_file():
        raise SystemExit(f'export of {bin_path} produced nothing')
    return out


class Rec:
    def __init__(self, bin_path: Path):
        self.path = bin_path
        d = export(bin_path)
        self.meta = json.loads((d / 'meta.json').read_text())
        self.eeg = np.fromfile(d / 'eeg.f32', '<f4').reshape(-1, 4).astype(float)
        self.filled = np.fromfile(d / 'eeg_filled.u8', 'u1').astype(bool)
        self.ppg = np.fromfile(d / 'ppg.f32', '<f4').reshape(-1, 3).astype(float)
        self.imu = np.fromfile(d / 'imu.f32', '<f4').reshape(-1, 6).astype(float)
        for x in (self.eeg, self.ppg, self.imu):  # the first packet may miss some channels
            for c in range(x.shape[1]):
                g = np.flatnonzero(np.isfinite(x[:, c]))
                if len(g):
                    x[:g[0], c] = x[g[0], c]; x[g[-1] + 1:, c] = x[g[-1], c]
        self._local = {}
        for name in ('eeg', 'ppg', 'imu'):
            # the clock as the wall keeps it: the least delayed packet of the last 20 s. One straight line
            # over the file breaks when the band drops out (11 s on 2026-12-25).
            pk = np.fromfile(d / f'{name}_packets.f64', '<f8').reshape(-1, 2)
            b = 1000.0 / self.meta[name]['rate']; late = pk[:, 1] - pk[:, 0] * b
            lo = np.searchsorted(pk[:, 1], pk[:, 1] - 20_000); hi = np.searchsorted(pk[:, 1], pk[:, 1] + 1500, 'right')
            env = np.array([late[x:y].min() for x, y in zip(lo, hi)])
            self._local[name] = pk[:, 0], np.maximum.accumulate(pk[:, 0] * b + env)
        ev = Path(str(bin_path)[:-4] + '.events.jsonl')
        lines = [json.loads(l) for l in ev.read_text().splitlines() if l.strip()] if ev.is_file() else []
        self.header = lines[0] if lines and lines[0].get('e') == 'header' else {}
        self.events = [e for e in lines if e.get('e') != 'header']
        self.part = self.header.get('part') or bin_path.name.split('-')[1]

    def idx(self, t_ms, stream='eeg'):
        """Recording-clock ms -> fractional sample index of [stream]."""
        i, t = self._local[stream]
        return np.interp(np.asarray(t_ms, float), t, i)

    def t(self, i, stream='eeg'):
        k, t = self._local[stream]
        return np.interp(np.asarray(i, float), k, t)

    def ev(self, *names):
        return [e for e in self.events if e['e'] in names]


# ---- Shared signal helpers -----------------------------------------------------------------------

def bandpass(x, fs, lo, hi, order=2):
    sos = []
    if lo:
        sos.append(signal.butter(order, lo, 'highpass', fs=fs, output='sos'))
    if hi:
        sos.append(signal.butter(order, hi, 'lowpass', fs=fs, output='sos'))
    return signal.sosfiltfilt(np.vstack(sos), x, axis=0)


def notch(x, fs, f0=50.0):
    if f0 >= fs / 2:
        return x
    b, a = signal.iirnotch(f0, 30, fs)
    return signal.filtfilt(b, a, x, axis=0)


def rms_window(x, fs, ms):
    n = max(1, int(fs * ms / 1000))
    return np.sqrt(np.convolve(x ** 2, np.ones(n) / n, mode='same'))


def peak_rate(x, fs, lo=0.05, hi=0.6, seconds=None):
    """Dominant frequency between lo and hi Hz (per minute) and its share of 0.03-1 Hz power."""
    x = signal.detrend(np.asarray(x, float))
    if len(x) < fs * 20:
        return float('nan'), 0.0
    nper = min(len(x), int(fs * (seconds or 60)))
    f, p = signal.welch(x, fs, nperseg=nper, noverlap=nper // 2, nfft=max(nper, int(fs * 240)))
    band = (f >= lo) & (f <= hi)
    tot = p[(f >= 0.03) & (f <= 1.0)].sum()
    if not band.any() or tot <= 0:
        return float('nan'), 0.0
    k = np.argmax(np.where(band, p, 0))
    near = p[max(0, k - 2):k + 3].sum()
    return f[k] * 60, float(near / tot)


def beats(rec):
    """Heartbeats from infrared (the wall's MuseHeart: inverted, 0.7-3.5 Hz): sample indices."""
    x = -bandpass(rec.ppg[:, IR] - rec.ppg[0, IR], PPG_HZ, 0.7, 3.5)
    pk, _ = signal.find_peaks(x, distance=int(0.33 * PPG_HZ), prominence=np.percentile(np.abs(x), 75))
    return pk


def per_beat_optics(rec):
    """Per beat: time (ms), heart rate, pulse size (IR AC/DC), R = (AC/DC red) / (AC/DC IR)."""
    pk = beats(rec)
    amb = rec.ppg[:, AMB]
    ir_ac = bandpass(rec.ppg[:, IR] - rec.ppg[0, IR], PPG_HZ, 0.7, 3.5)
    rd_ac = bandpass(rec.ppg[:, RED] - rec.ppg[0, RED], PPG_HZ, 0.7, 3.5)
    out = []
    for a, b in zip(pk, pk[1:]):
        if not (0.33 * PPG_HZ <= b - a <= 1.6 * PPG_HZ):
            continue
        ir_dc = (rec.ppg[a:b, IR] - amb[a:b]).mean()
        rd_dc = (rec.ppg[a:b, RED] - amb[a:b]).mean()
        if ir_dc <= 0 or rd_dc <= 0:
            continue
        pi = np.ptp(ir_ac[a:b]) / ir_dc
        r = (np.ptp(rd_ac[a:b]) / rd_dc) / pi if pi > 0 else np.nan
        out.append((float(rec.t(b, 'ppg')), 60.0 * PPG_HZ / (b - a), pi, r))
    return np.array(out) if out else np.zeros((0, 4))


def stats(v):
    v = np.asarray([x for x in v if x is not None and np.isfinite(x)], float)
    if not len(v):
        return 'n=0'
    return f'n={len(v)} median {np.median(v):.2f} p5 {np.percentile(v, 5):.2f} p95 {np.percentile(v, 95):.2f} max {v.max():.2f}'


def common(rec, rep):
    h = rec.header
    e = rec.meta['eeg']
    marked = [x for x in rec.events if 'late' in x]
    late = sum(1 for x in marked if x['late'])
    t_ev = [x['t'] for x in rec.events]
    span = (rec.t(0), rec.t(len(rec.eeg) - 1))
    covered = all(span[0] - 50 <= t <= span[1] + 100 for t in t_ev) if t_ev else False
    rep['common'] = dict(person=h.get('person'), part=rec.part, app=h.get('app'), band=h.get('band'), demo=h.get('demo'),
                         wall=h.get('wall'), refresh_hz=h.get('refresh_hz'), eeg_s=round(len(rec.eeg) / EEG_HZ, 1),
                         lost_packets=e['lost_packets'], filled_samples=e['filled_samples'],
                         eeg_ms_per_sample=round(e['clock_b_ms_per_sample'], 5),
                         markers=len(marked), late=late, events_inside_recording=covered,
                         finished=any(x['e'] == 'end' for x in rec.events),
                         detected=dict(Counter(x['what'] for x in rec.ev('detected'))))


# ---- Mind reader ---------------------------------------------------------------------------------

def epochs(rec, bp, onsets_ms):
    """MindReader's features per onset (None = rejected), plus the full -100..700 ms waveforms."""
    pre, post = int(PRE_MS * EEG_HZ / 1000), int(POST_MS * EEG_HZ / 1000)
    w0, b = int(WIN0_MS * EEG_HZ / 1000), round(BIN_MS * EEG_HZ / 1000)
    nb = int((POST_MS - WIN0_MS) / BIN_MS)
    feats, waves = [], []
    for t in onsets_ms:
        at = int(round(float(rec.idx(t))))
        if at - pre < 0 or at + post > len(bp) or rec.filled[at - pre:at + post].any():
            feats.append(None); waves.append(None); continue
        seg = bp[at - pre:at + post]
        if (np.ptp(seg, axis=0) > REJECT_UV).any():
            feats.append(None); waves.append(None); continue
        seg = seg - seg[:pre].mean(axis=0)
        f = np.array([[seg[pre + w0 + k * b: pre + w0 + (k + 1) * b, c].mean() for k in range(nb)] for c in range(4)]).ravel()
        feats.append(f); waves.append(seg)
    return feats, waves


def lda(t_feats, o_feats):
    x1, x0 = np.array(t_feats), np.array(o_feats)
    m1, m0 = x1.mean(0), x0.mean(0)
    xs = np.vstack([x1 - m1, x0 - m0])
    n, p = xs.shape
    s = xs.T @ xs / n
    nu = np.trace(s) / p
    d2 = ((s - nu * np.eye(p)) ** 2).sum()
    b2 = sum(((np.outer(x, x) - s) ** 2).sum() for x in xs) / n / n
    lam = 1.0 if d2 == 0 else min(1.0, b2 / d2)
    s = (1 - lam) * s + lam * nu * np.eye(p)
    return np.linalg.solve(s, m1 - m0)


def mind(rec, rep):
    runs = {}
    for e in rec.ev('run_start'):
        runs[e['run']] = dict(guided=e.get('guided'), target=e.get('target'), demo=e.get('demo_pick'), flashes=[])
    for e in rec.ev('flash'):
        runs.setdefault(e['run'], dict(flashes=[]))['flashes'].append(e)
    for e in rec.ev('answer'):
        r = runs.get(e['run'])
        if r is not None:
            r['answer'] = e.get('value'); r['true_count'] = e.get('true_count')
    for e in rec.ev('guess'):
        r = runs.get(e['run'])
        if r is not None:
            r['wall_guess'] = e.get('sym'); r['wall_margin'] = e.get('margin')
    for r in runs.values():
        # what was counted: the given symbol, else the demo band's pick, else what the person told
        r['counted'] = r['target'] if r.get('guided') else (r['demo'] if r.get('demo') is not None else r.get('answer'))
    flashes = [f for r in runs.values() for f in r['flashes']]
    jit = [f['t'] - f['plan'] for f in flashes if f.get('plan') is not None]
    soa = [b['t'] - a['t'] for r in runs.values() for a, b in zip(r['flashes'], r['flashes'][1:])]
    bp = bandpass(rec.eeg - rec.eeg.mean(0), EEG_HZ, LO_HZ, HI_HZ)
    out = dict(runs=len(runs), flashes=len(flashes), late=sum(1 for f in flashes if f.get('late')),
               onset_minus_plan_ms=stats(jit), soa_ms=stats(soa))
    feats_by_run = {}
    tw, ow = [], []
    for k, r in runs.items():
        f, w = epochs(rec, bp, [x['t'] for x in r['flashes']])
        syms = [x['sym'] for x in r['flashes']]
        feats_by_run[k] = (f, syms)
        if r['counted'] is None:
            continue
        for fi, wi, s in zip(f, w, syms):
            if wi is not None:
                (tw if s == r['counted'] else ow).append(wi)
    kept = sum(1 for f, _ in feats_by_run.values() for x in f if x is not None)
    out['epochs_kept'] = f'{kept} of {len(flashes)}'
    if tw and ow:
        pre = int(PRE_MS * EEG_HZ / 1000)
        d = np.mean(tw, 0) - np.mean(ow, 0)
        win = slice(pre + int(0.25 * EEG_HZ), pre + int(0.5 * EEG_HZ))
        erp = {}
        for c, name in enumerate(CH):
            k = np.argmax(np.abs(d[pre:, c]))
            erp[name] = dict(diff_250_500_uv=round(float(d[win, c].mean()), 2),
                             peak_uv=round(float(d[pre + k, c]), 2), peak_ms=round(1000 * k / EEG_HZ))
        out['erp_counted_minus_not'] = erp
        out['epochs_counted_other'] = [len(tw), len(ow)]

    def guess(w, f, syms):
        sc = defaultdict(list)
        for x, s in zip(f, syms):
            if x is not None:
                sc[s].append(float(w @ x))
        return max(sc, key=lambda s: np.mean(sc[s])) if sc else None

    def train(keys):
        t, o = [], []
        for k in keys:
            f, syms = feats_by_run[k]
            c = runs[k]['counted']
            for x, s in zip(f, syms):
                if x is not None:
                    (t if s == c else o).append(x)
        return lda(t, o) if len(t) >= 5 and len(o) >= 20 else None

    known = [k for k in runs if runs[k]['counted'] is not None]
    guided = [k for k in known if runs[k].get('guided')]
    secret = [k for k in known if not runs[k].get('guided')]
    w = train(guided)
    if w is not None:
        rows = []
        for k in secret:
            g = guess(w, *feats_by_run[k])
            rows.append(dict(run=k, counted=runs[k]['counted'], offline=g, wall=runs[k].get('wall_guess')))
        out['as_on_wall'] = rows
        out['as_on_wall_right'] = f"{sum(r['offline'] == r['counted'] for r in rows)} of {len(rows)} (chance 1 in 6)"
        out['wall_right'] = f"{sum(r['wall'] == r['counted'] for r in rows)} of {len(rows)}"
        out['wall_matches_offline'] = f"{sum(r['wall'] == r['offline'] for r in rows)} of {len(rows)}"
    loo = []
    for k in known:
        wk = train([j for j in known if j != k])
        if wk is not None:
            loo.append(guess(wk, *feats_by_run[k]) == runs[k]['counted'])
    if loo:
        out['leave_one_run_out_right'] = f'{sum(loo)} of {len(loo)} (chance 1 in 6)'
    if rec.header.get('demo') and rec.meta['eeg'].get('first_seq') is not None:
        out['demo_bump_latency_ms'] = demo_timing(rec, runs)
    answers = [(r['answer'], r['true_count']) for r in runs.values() if r.get('guided') and r.get('true_count') is not None]
    if answers:
        out['guided_counts_told_vs_true'] = answers
    rep['mind'] = out


def demo_rhythms(rec):
    """The demo band's EEG without its noise and bumps (MuseDemo.eeg; keep the two in step)."""
    n = len(rec.eeg)
    t = (rec.meta['eeg']['first_seq'] * 12 + np.arange(n)) / EEG_HZ   # the demo's own clock
    l = t % 40.0
    closed = (l >= 15) & (l <= 30)
    out = np.zeros((n, 4))
    for c in range(4):
        v = np.where(closed, 18, 6) * np.sin(2 * np.pi * 10.2 * t + c) + np.where(closed, 3, 6) * np.sin(2 * np.pi * 19 * t + 2 * c) \
            + 5 * np.sin(2 * np.pi * 5.5 * t + 0.7 * c) + 9 * np.sin(2 * np.pi * 1.8 * t)
        b = l % 4.7
        out[:, c] = v + np.where(~closed & (b < 0.3), (-120 if c in (0, 3) else -25) * np.sin(2 * np.pi * b / 0.3), 0)
    return out


def demo_timing(rec, runs):
    """Demo band only: where each counted flash's bump (MuseDemo.ERP_DELAY_S = 300 ms) really landed
    in the recording, found in the forehead pair with the demo's rhythms taken off. The spread is the
    whole chain's timing error (frame -> marker -> band clock -> sample index)."""
    r = (rec.eeg - demo_rhythms(rec))[:, 1:3].mean(1)
    g = np.exp(-0.5 * (np.arange(-60, 61) / (0.06 * EEG_HZ)) ** 2)
    mf = np.convolve(r, g[::-1], 'same')
    lat = []
    for k, run in runs.items():
        for f in run['flashes']:
            if f['sym'] != run['counted']:
                continue
            i = float(rec.idx(f['t']))
            lo = int(i) - 64
            lat.append((lo + np.argmax(mf[lo:int(i) + 256]) - i) * 1000 / EEG_HZ)
    return stats(lat) + ' (300 planned)'


# ---- Eyes ----------------------------------------------------------------------------------------

def eyes(rec, rep):
    heog = bandpass(rec.eeg[:, 1] - rec.eeg[:, 2], EEG_HZ, 0.5, 8.0)
    dots = rec.ev('dot')
    steps = defaultdict(list)
    for a, b in zip(dots, dots[1:]):
        i = int(rec.idx(b['t']))
        pre = heog[max(0, i - int(0.2 * EEG_HZ)):i].mean()
        w = heog[i + int(0.2 * EEG_HZ):i + int(0.7 * EEG_HZ)]
        post = w[np.argmax(np.abs(w - pre))]  # a pulse, not a lasting step
        steps[f"{a['side']}->{b['side']}"].append(post - pre)
    out = {'af7_minus_af8_pulse_uv': {k: f'{np.mean(v):+.1f} ± {np.std(v):.1f} (n={len(v)})' for k, v in sorted(steps.items())}}
    right = steps.get('centre->right', []) + [-x for x in steps.get('right->centre', [])]
    left = steps.get('centre->left', []) + [-x for x in steps.get('left->centre', [])]
    gap = np.mean(right) - np.mean(left) if right and left else 0.0
    noise = np.sqrt(np.var(right) / len(right) + np.var(left) / len(left)) if right and left else 0.0
    if not right or not left or abs(gap) < max(3 * noise, 10.0):
        out['suggest'] = f'no clear step between looking left and right ({gap:+.1f} µV): nothing to tune from this file'
    else:
        sign = 1.0 if gap > 0 else -1.0
        size = np.median(np.abs(np.concatenate([right, left])))
        out['suggest'] = dict(MuseGlance_SIGN=sign, MuseGlance_GLANCE_UV=round(float(size * 0.5), 1),
                              note='SIGN: AF7-AF8 rises looking right (+1) or left (-1); threshold half the median pulse')
    # detections against the jumps away from the centre
    looks = [(x['t'], x['what']) for x in rec.ev('detected') if x['what'] in ('look_left', 'look_right')]
    away = [(b['t'], b['side']) for a, b in zip(dots, dots[1:]) if a['side'] == 'centre' and b['side'] != 'centre']
    used, hits, wrong = set(), 0, 0
    for t, side in away:
        m = [(i, w) for i, (tl, w) in enumerate(looks) if 0 <= tl - t <= 1000 and i not in used]
        if m:
            used.add(m[0][0])
            hits += m[0][1] == f'look_{side}'; wrong += m[0][1] != f'look_{side}'
    out['glances'] = dict(jumps_away=len(away), hit=hits, wrong_side=wrong, missed=len(away) - hits - wrong,
                          other_detections=len(looks) - len(used))
    # alpha eyes closed vs open
    c, o = rec.ev('close'), rec.ev('open')
    if c and o:
        a0, a1 = int(rec.idx(c[0]['t'] + 3000)), int(rec.idx(o[0]['t']))
        b0, b1 = int(rec.idx(o[0]['t'] + 2000)), len(rec.eeg)
        lo, hi = int(rec.idx(dots[0]['t'])), int(rec.idx(c[0]['t']))

        def alpha(s, e):
            if e - s < EEG_HZ * 4:
                return float('nan')
            x = rec.eeg[s:e][:, [0, 3]]
            f, p = signal.welch(x, EEG_HZ, nperseg=EEG_HZ * 2, axis=0)
            return float(p[(f >= 8) & (f <= 12)].mean())
        closed, looking, opened = alpha(a0, a1), alpha(lo, hi), alpha(b0, b1)
        out['alpha_tp9_tp10'] = dict(closed_vs_looking=round(closed / looking, 2) if looking else None,
                                     closed_vs_open_after=round(closed / opened, 2) if opened == opened and opened else None)
    rep['eyes'] = out


# ---- Face ----------------------------------------------------------------------------------------

def face(rec, rep):
    hp = notch(bandpass(rec.eeg - rec.eeg.mean(0), EEG_HZ, 30.0, None), EEG_HZ)
    emg = np.column_stack([rms_window(hp[:, c], EEG_HZ, 125) for c in range(4)])
    slow = bandpass(rec.eeg - rec.eeg.mean(0), EEG_HZ, 0.5, 10.0)
    det = [(x['t'], x['what']) for x in rec.ev('detected')]
    table = defaultdict(Counter)
    level = defaultdict(lambda: defaultdict(list))
    rest = {'forehead': [], 'ears': []}
    for e in rec.ev('now'):
        g = e['gesture']
        seen = {w for t, w in det if 0 <= t - e['t'] <= 2000 and w not in ('beat', 'clench_end', 'brows_end')}
        table[g].update(seen or {'(nothing)'})
        i = int(rec.idx(e['t'])); j = i + int(1.5 * EEG_HZ)
        level[g]['forehead'].append(np.percentile(emg[i:j, 1:3].mean(1), 90))
        level[g]['ears'].append(np.percentile(emg[i:j, [0, 3]].mean(1), 90))
        level[g]['blink_af_ptp'].append(np.ptp(slow[i:j, 1:3].mean(1)))
        level[g]['blink_tp_ptp'].append(np.ptp(slow[i:j, [0, 3]].mean(1)))
    for e in rec.ev('rest'):
        i = int(rec.idx(e['t'] + 500)); j = i + int(1.0 * EEG_HZ)
        rest['forehead'].append(np.median(emg[i:j, 1:3].mean(1)))
        rest['ears'].append(np.median(emg[i:j, [0, 3]].mean(1)))
    out = {'detected_per_gesture': {g: dict(c) for g, c in sorted(table.items())},
           'muscle_uv_p90_1.5s': {g: {k: round(float(np.median(v)), 1) for k, v in d.items()} for g, d in sorted(level.items())},
           'muscle_uv_rest': {k: round(float(np.median(v)), 1) for k, v in rest.items() if v}}
    b = level.get('brows'); c = level.get('clench')
    if b and c and rest['forehead'] and np.median(b['forehead']) < 2 * np.median(rest['forehead']):
        out['suggest'] = 'raised eyebrows not clearly above rest on the forehead: nothing to tune from this file'
    elif b and c and rest['forehead']:
        bf = np.median(b['forehead']); be = np.median(b['ears']); cf = np.median(c['forehead']); ce = np.median(c['ears'])
        out['suggest'] = dict(MuseBrows_BROWS_UV=round(float((bf + np.median(rest['forehead'])) / 2), 1),
                              MuseBrows_RATIO=round(float(max(1.2, np.sqrt(bf / be * cf / ce))) if be and ce else 1.6, 2),
                              note='RATIO: between the forehead / ears ratio of brows and of a clench (their geometric mean, at least 1.2); '
                                   'BROWS_UV: halfway from rest to brows')
    rep['face'] = out


# ---- Breath --------------------------------------------------------------------------------------

def breath(rec, rep):
    paced, free = rec.ev('paced'), rec.ev('free')
    ins = rec.ev('inhale')
    out = {}
    if len(ins) > 2:
        out['pacer_per_min'] = round(60_000 / np.median(np.diff([e['t'] for e in ins])), 2)
    level = bandpass(rec.ppg[:, IR] - rec.ppg[:, AMB], PPG_HZ, None, 0.8)
    bo = per_beat_optics(rec)
    pitch = bandpass(rec.imu[:, 0], IMU_HZ, None, 0.8)  # accel x: the nod's axis on the band

    def rates(t0, t1):
        r = {}
        i0, i1 = int(rec.idx(t0, 'ppg')), int(rec.idx(t1, 'ppg'))
        r['optics_level'] = peak_rate(level[i0:i1], PPG_HZ)
        sel = (bo[:, 0] >= t0) & (bo[:, 0] <= t1)
        if sel.sum() > 20:
            tt = np.arange(t0, t1, 250.0)
            r['heart_rate'] = peak_rate(np.interp(tt, bo[sel, 0], bo[sel, 1]), 4.0)
            r['pulse_size'] = peak_rate(np.interp(tt, bo[sel, 0], bo[sel, 2]), 4.0)
        j0, j1 = int(rec.idx(t0, 'imu')), int(rec.idx(t1, 'imu'))
        r['head'] = peak_rate(pitch[j0:j1], IMU_HZ)
        return {k: f'{v[0]:.1f}/min (share {v[1]:.2f})' for k, v in r.items()}
    if paced:
        t1 = free[0]['t'] if free else rec.events[-1]['t']
        out['paced'] = rates(paced[0]['t'] + 20_000, t1)  # the first 20 s settle
    if free:
        keys = [e['t'] for e in rec.ev('inhale_key')]
        out['free_presses_per_min'] = round(60_000 / np.median(np.diff(keys)), 2) if len(keys) > 2 else None
        out['free'] = rates(free[0]['t'], rec.events[-1]['t'])
    rep['breath'] = out


# ---- Hold ----------------------------------------------------------------------------------------

def hold(rec, rep):
    bo = per_beat_optics(rec)
    starts = rec.ev('hold_start')
    ends = {e['hold']: e['t'] for e in rec.ev('hold_end')}
    targets = {e['hold']: e['t'] for e in rec.ev('hold_target')}
    out = {'beats': len(bo)}
    if not len(bo) or not starts:
        rep['hold'] = out; return

    def window(t0, t1):
        s = (bo[:, 0] >= t0) & (bo[:, 0] < t1)
        if s.sum() < 3:
            return None
        return dict(bpm=round(float(np.median(bo[s, 1])), 1), pulse=round(float(np.median(bo[s, 2])), 5),
                    R=round(float(np.median(bo[s, 3])), 3), beats=int(s.sum()))
    quiet = rec.ev('quiet')
    if quiet:
        out['quiet_last_30s'] = window(starts[0]['t'] - 35_000, starts[0]['t'] - 5_000)
    for s in starts:
        h = s['hold']; t0 = s['t']; t1 = ends.get(h) or targets.get(h) or t0 + 1000 * s.get('target_s', 30)
        out[f'hold{h}'] = dict(held_s=round((t1 - t0) / 1000, 1),
                               first_10s=window(t0, t0 + 10_000), last_10s=window(t1 - 10_000, t1),
                               after_0_15s=window(t1, t1 + 15_000), after_15_40s=window(t1 + 15_000, t1 + 40_000),
                               after_60_90s=window(t1 + 60_000, t1 + 90_000))
    # the R trace around each hold in 5 s steps (for the order check: R up = oxygen down)
    for s in starts:
        h = s['hold']; t0 = s['t']
        tr = []
        for k in range(-4, 24):
            w = window(t0 + k * 5000, t0 + (k + 1) * 5000)
            tr.append(None if w is None else w['R'])
        out[f'hold{h}_R_5s_from_-20s'] = tr
    rep['hold'] = out


PARTS = dict(mind=mind, eyes=eyes, face=face, breath=breath, hold=hold)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('files', nargs='+', type=Path, help='lab recordings (.bin)')
    ap.add_argument('--json', type=Path, help='write all reports to this file')
    a = ap.parse_args()
    reports = {}
    for f in a.files:
        if f.suffix != '.bin':
            continue
        rec = Rec(f)
        rep = {}
        common(rec, rep)
        fn = PARTS.get(rec.part)
        if fn:
            try:
                fn(rec, rep)
            except Exception as e:  # one bad part never hides the others
                rep['error'] = f'{type(e).__name__}: {e}'
        reports[f.name] = rep
        print(f'== {f.name}')
        print(json.dumps(rep, indent=1, ensure_ascii=False, default=lambda o: o.item() if hasattr(o, 'item') else str(o)))
    if a.json:
        a.json.write_text(json.dumps(reports, indent=1, default=lambda o: o.item() if hasattr(o, 'item') else str(o)))


if __name__ == '__main__':
    main()
