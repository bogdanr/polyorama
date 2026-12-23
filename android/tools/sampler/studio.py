"""What the starting kits are made with (starters.py): sources, instruments, voices and a desk, on this computer.

Sounds are arrays at 48 kHz: one row of numbers (mono) or (n, 2). Instruments are played by the walls' own engine (its
synths' patches), by recordings of real ones (VCSL, CC0), by a little code; voices are recordings from freesound.org,
CC0 only, each with its author in kits.json, brought to the song's tempo and key. Needs numpy, scipy and pedalboard
(toolchain/pyaudio-venv) and tools/vms/render built (songs.py build).
"""
import hashlib, os, re, subprocess, sys
import numpy as np
import pedalboard as pb
from scipy.signal import sosfilt, lfilter
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import kits as K

SR = 48000
ROOT = K.ROOT
RENDER = os.environ.get("HY300_VMS_RENDER", "/mnt/nvme0n1p6/hy300/tmp/songs/render")
CACHE = os.path.join(ROOT, "cache"); os.makedirs(CACHE, exist_ok=True)
db = lambda x: 10 ** (x / 20)
N = lambda s: int(round(s * SR))
hz = lambda m: 440 * 2 ** ((m - 69) / 12)
T = lambda s: np.arange(N(s)) / SR

# ---- sources ---------------------------------------------------------------------------------------------------

def amy(patch, notes, hold, total, vel=0.8, strum=0.0):
    """[notes] on one of the engine's own patches (0-127 Juno, 128-255 DX7, 256 piano), held [hold] s."""
    key = hashlib.md5(repr((patch, notes, hold, total, vel, strum)).encode()).hexdigest()
    f = os.path.join(CACHE, key + ".npy")
    if os.path.isfile(f): return np.load(f)
    rows = ["100\ti10iv%dK%dZ" % (max(6, len(notes)), patch)]
    for i, n in enumerate(notes): rows.append("%d\ti10n%dl%.2fZ" % (300 + int(strum * 1000 * i), n, vel))
    for n in notes: rows.append("%d\ti10n%dl0Z" % (300 + int(hold * 1000), n))
    rows.append("%d\t#end" % (300 + int(max(0.1, total - 2) * 1000)))
    rows.sort(key=lambda r: int(r.split("\t")[0]))
    t = os.path.join(CACHE, key)
    open(t + ".tsv", "w").write("\n".join(rows) + "\n")
    subprocess.run([RENDER, t + ".tsv", t + ".s16"], check=True, stdout=subprocess.DEVNULL)
    x = np.fromfile(t + ".s16", "<i2").reshape(-1, 2).mean(1) / 32768
    x = x[N(0.299):][:N(total)]
    os.remove(t + ".tsv"); os.remove(t + ".s16"); np.save(f, x)
    return x

def load(source, part):
    path = K.find(source, part); raw = os.path.join(ROOT, "src", source, path)
    if not os.path.isfile(raw):
        os.makedirs(os.path.dirname(raw), exist_ok=True)
        K.urllib.request.urlretrieve(K.M["sources"][source]["base"] + K.urllib.parse.quote(path), raw)
    return decode(raw)

def decode(raw):
    p = subprocess.run(["sox", raw, "-t", "raw", "-r", "48000", "-c", "1", "-e", "float", "-b", "32", "-", "silence", "1", "0.001", "0.1%"], check=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout
    x = np.frombuffer(p, "<f4").astype(float)
    return x / max(1e-6, np.abs(x).max())

def pitch(x, near):
    """The fundamental of [x] in MIDI, looked for in any octave of the named note [near]."""
    y = x[N(0.08):N(0.08) + N(0.7)]; n = 1 << 18
    S = np.abs(np.fft.rfft(y * np.hanning(len(y)), n)); f = np.arange(len(S)) * SR / n
    best = None
    for o in range(-2, 4):
        c = near + 12 * o
        if not 20 < hz(c) < 5000: continue
        sel = (f > hz(c - 0.7)) & (f < hz(c + 0.7)); i = np.argmax(S * sel)
        score = S[i] / (1 + 0.0 * abs(o))
        if best is None or score > best[0] * (3 if o > best[2] else 1): best = (score, 69 + 12 * np.log2(f[i] / 440), o)
    return best[1]

NAMES = {"C": 0, "D": 2, "E": 4, "F": 5, "G": 7, "A": 9, "B": 11}
def real(folder, pattern, midi, shift=None):
    """The recording of the instrument in [folder] nearest to [midi], brought to that pitch. [pattern]: a regular expression with the note's name and octave."""
    have = []
    for p in K.tree("vcsl"):
        m = re.search(pattern, p.split("/")[-1]) if folder in p else None
        if m: have.append((NAMES[m[1][0]] + (1 if "#" in m[1] else 0) + 12 * (int(m[2]) + 1), p))
    off = 0
    for again in range(3):                                         # (a library may count its octaves from another C)
        n, p = min(have, key=lambda h: abs(h[0] + off - midi))
        x = load("vcsl", p); had = pitch(x, n + off)
        if abs(had - n - off) < 6: break
        off += 12 * round((had - n - off) / 12)
    return resample(x, 2 ** ((midi - had) / 12))

def resample(x, k):
    n = int(len(x) / k); t = np.arange(n) * k
    if k > 1.01: x = lowpass(x, 0.46 * SR / k)
    i = np.clip(t.astype(int), 1, len(x) - 3); f = t - i              # (four points: no hiss of its own)
    a, b, c, d = x[i - 1], x[i], x[i + 1], x[i + 2]
    return b + 0.5 * f * (c - a + f * (2 * a - 5 * b + 4 * c - d + f * (3 * (b - c) + d - a)))


# ---- working on a sound --------------------------------------------------------------------------------------------

def shape(x, gain):
    """[gain](f) laid over the spectrum with the least phase that has it: nothing sounds before it begins."""
    n = 1 << int(np.ceil(np.log2(len(x) + 8192)))
    f = np.fft.rfftfreq(8192, 1 / SR); g = np.maximum(gain(np.maximum(f, 1)), 1e-5)
    c = np.fft.irfft(np.log(g)); w = np.zeros(8192); w[0] = w[4096] = 1; w[1:4096] = 2
    ir = np.fft.irfft(np.exp(np.fft.rfft(c * w)))
    return np.fft.irfft(np.fft.rfft(x, n) * np.fft.rfft(ir, n), n)[:len(x)]

lowpass = lambda x, fc, o=4: shape(x, lambda f: 1 / np.sqrt(1 + (f / fc) ** (2 * o)))
highpass = lambda x, fc, o=2: shape(x, lambda f: 1 / np.sqrt(1 + (fc / f) ** (2 * o)))
def bell(x, fc, gain, w=1.0): return shape(x, lambda f: db(gain * np.exp(-(np.log2(f / fc) / w) ** 2)))

def drive(x, k): p = np.abs(x).max() + 1e-9; return np.tanh(x / p * k) / np.tanh(k) * p


# ---- one channel or two ----------------------------------------------------------------------------------------

def st(x): x = np.asarray(x, float); return x if x.ndim == 2 else np.stack([x, x], 1)
def both(f, x, *a, **k): return f(x, *a, **k) if x.ndim == 1 else np.stack([f(x[:, c], *a, **k) for c in (0, 1)], 1)
lo = lambda x, fc, o=4: both(lowpass, x, fc, o)
hi = lambda x, fc, o=2: both(highpass, x, fc, o)
eq = lambda x, fc, gain, w=1.0: both(bell, x, fc, gain, w)
def sat(x, k): return both(drive, x, k)
def pan(x, p): x = st(x); return x * np.array([np.cos((p + 1) * np.pi / 4), np.sin((p + 1) * np.pi / 4)]) * 1.414
def unit(x): return x / (np.abs(x).max() + 1e-9)
def mix(*xs):
    """(gain, sound) pairs, each brought to full first."""
    two = any(x.ndim == 2 for _, x in xs); n = max(len(x) for _, x in xs); y = np.zeros((n, 2) if two else n)
    for g, x in xs: x = st(x) if two else x; y[:len(x)] += g * unit(x)
    return y
def put(y, x, at):
    """[x] laid into [y] from [at] s on; what passes the end comes round at the beginning (a loop has no seam)."""
    i = N(at); n = len(y); x = x[:n] if len(x) > n else x
    for a in range(0, len(x), n):
        p = x[a:a + n]; e = min(len(p), n - i % n); y[i % n:i % n + e] += p[:e]
        if e < len(p): y[:len(p) - e] += p[e:]
def around(x, s):
    """[x] as a loop of [s] s: what rings on after its end is heard at its beginning."""
    n = N(s); y = np.zeros((n,) + x.shape[1:])
    for a in range(0, len(x), n): p = x[a:a + n]; y[:len(p)] += p
    return y
def fade(x, end=0.05, start=0.0):
    x = x.copy(); n = min(N(end), len(x)); w = np.cos(np.linspace(0, np.pi / 2, n)) ** 2; x[len(x) - n:] *= w[:, None] if x.ndim == 2 else w
    if start: m = N(start); w = np.linspace(0, 1, m) ** 0.7; x[:m] *= w[:, None] if x.ndim == 2 else w
    return x
def cut(x, s, end=0.05, start=0.0): n = N(s); return fade(x[:n] if len(x) >= n else np.pad(x, [(0, n - len(x))] + [(0, 0)] * (x.ndim - 1)), end, start)
def env(x, w): w = w[:len(x)]; return x[:len(w)] * (w[:, None] if x.ndim == 2 else w)
def adsr(s, a, d, sus, r=0.0):
    t = T(s); e = np.minimum(1, t / a) * (sus + (1 - sus) * np.exp(-np.maximum(0, t - a) / d))
    if r: e *= np.minimum(1, np.maximum(0, s - t) / r)
    return e

_ir = {}
def room(x, seconds, wet, bright=5000, pre=0.012, tail=None, low=220):
    """A room of its own, two ears wide: a dense tail that darkens as it dies."""
    k = (seconds, bright, pre, low)
    if k not in _ir:
        n = N(seconds * 1.3); t = np.arange(n) / SR; irs = []
        for ear in (0, 1):
            r = np.random.default_rng(int(seconds * 100) + 7919 * ear); ir = np.zeros(n)
            for fc, s in ((250, 1.0), (1000, 0.95), (3000, 0.7), (bright * 1.5, 0.42)):
                ir += lowpass(highpass(r.standard_normal(n), fc / 2.2), fc) * np.exp(-6.9 * t / (seconds * s)) * (1.0 if fc < bright else 0.6)
            ir *= np.minimum(1, t / 0.006 + 0.15); ir = np.concatenate([np.zeros(N(pre)), highpass(ir, low)]); irs.append(ir / np.sqrt((ir ** 2).sum()))
        _ir[k] = irs
    x = st(x); irs = _ir[k]; m = len(x) + (N(tail) if tail is not None else len(irs[0])); n = 1 << int(np.ceil(np.log2(len(x) + len(irs[0]))))
    y = np.stack([np.fft.irfft(np.fft.rfft(x[:, c], n) * np.fft.rfft(irs[c], n), n) for c in (0, 1)], 1)
    y = y[:m] if len(y) >= m else np.pad(y, ((0, m - len(y)), (0, 0)))
    out = np.zeros((m, 2)); out[:len(x)] = x[:m]; return out + wet * y

def echo(x, seconds, back, wet, times=5, dark=2500):
    """Repeats that fall left and right and lose their top."""
    x = st(x); d = N(seconds); y = np.concatenate([x, np.zeros((d * times, 2))]); e = hi(x, 300)
    for i in range(1, times + 1):
        e = lo(e, dark) * (back if i > 1 else 1); y[d * i:d * i + len(e)] += wet * pan(e.mean(1), 0.65 * (1 if i % 2 else -1))
    return y

def chorus(x, depth=0.0030, rate=0.6, wet=0.5):
    x = st(x); t = np.arange(len(x)); y = x * (1 - wet * 0.4)
    for c in (0, 1):
        for k, ph in enumerate((0, 2.1)):
            at = t - SR * (0.010 + depth * (1 + np.sin(2 * np.pi * rate * (1 + 0.13 * k) * t / SR + ph + c * 1.6)))
            y[:, c] += wet * np.interp(at, t, x[:, c], left=0)
    return y

def wow(x, cents=9, rate=0.7):
    t = np.arange(len(x)) / SR; d = (cents / 1731) / (2 * np.pi * rate) * (np.sin(2 * np.pi * rate * t) + 0.4 * np.sin(2 * np.pi * rate * 2.7 * t + 1))
    return both(lambda c: np.interp(t + d, t, c), x)

def desk(x, *plugs): return pb.Pedalboard(list(plugs))(st(x).T.astype(np.float32), SR).T.astype(float)
def squeeze(x, over=12, ratio=4, attack=5, release=90):
    """Evened out: whatever stands less than [over] dB under the loudest is brought together, then up again."""
    return unit(desk(unit(x), pb.Compressor(threshold_db=-over - 6, ratio=ratio, attack_ms=attack, release_ms=release)))

def sweep_filter(x, fc, q=0.8, kind="low", poles=4):
    """A synth's filter that moves: [fc] in Hz, a number for each sample (or a function of seconds)."""
    x = np.asarray(x, float); n = len(x); fc = fc(np.arange(n) / SR) if callable(fc) else np.broadcast_to(fc, n); y = x.copy(); B = 64
    for stage in range(poles // 2):
        zi = np.zeros((1, 2) + x.shape[1:]); qq = q if stage == 0 else 0.6; out = np.empty_like(y)
        for i in range(0, n, B):
            w = 2 * np.pi * min(max(fc[i], 25), 20000) / SR; cw, a = np.cos(w), np.sin(w) / (2 * qq)
            b = [(1 - cw) / 2, 1 - cw, (1 - cw) / 2] if kind == "low" else [(1 + cw) / 2, -1 - cw, (1 + cw) / 2] if kind == "high" else [a, 0, -a]
            sos = np.array([b + [1 + a, -2 * cw, 1 - a]]) / (1 + a)
            out[i:i + B], zi = sosfilt(sos, y[i:i + B], axis=0, zi=zi)
        y = out
    return y

# ---- instruments: a note or a chord, for so long -------------------------------------------------------------------

def saw(freq, n, phase=0.0, width=None):
    """A saw (or, with [width], a pulse) without fold-back. [freq] in Hz, a number or one for each sample."""
    dt = np.broadcast_to(np.asarray(freq, float) / SR, n); ph = (phase + np.cumsum(dt)) % 1.0
    def blep(p):
        y = np.zeros(n); a = p < dt; u = p[a] / dt[a]; y[a] = u + u - u * u - 1; b = p > 1 - dt; u = (p[b] - 1) / dt[b]; y[b] = u * u + u + u + 1; return y
    s = 2 * ph - 1 - blep(ph)
    if width is None: return s
    p2 = (ph + 1 - width) % 1.0; return s - (2 * p2 - 1 - blep(p2))
def saws(notes, s, voices=7, spread=0.12, seed=3, vib=0.0, width=None):
    """A chord of many detuned saws, two ears wide."""
    n = N(s); y = np.zeros((n, 2)); r = np.random.default_rng(seed); t = np.arange(n) / SR
    for m in notes if hasattr(notes, "__len__") else [notes]:
        for v in range(voices):
            p = 0 if voices == 1 else 2 * v / (voices - 1) - 1; f = hz(m + spread * p + (vib * np.sin(2 * np.pi * 5.3 * t + v) * np.minimum(1, t / 0.4) if vib else 0))
            y += pan(saw(f, n, r.uniform(), width), 0.8 * p * (-1 if v % 2 else 1)) / voices ** 0.5
    return y
def fm(m, s, ratio, index, decay, idecay):
    t = T(s); f = hz(m); return np.sin(2 * np.pi * f * t + index * np.exp(-t / idecay) * np.sin(2 * np.pi * f * ratio * t)) * np.exp(-t / decay)
def string(m, s, damp=0.5, bright=0.6, pick=0.13, seed=1):
    """A plucked string (Karplus and Strong): [damp] s until it has died, [bright] 0..1 how hard the plectrum is."""
    f = hz(m); P = SR / f - 0.5; d = int(P); fr = P - d; r = np.random.default_rng(seed + int(m * 10)); n = N(s)
    x = np.zeros(n); b = r.uniform(-1, 1, d + 1); b = lfilter([bright], [1, bright - 1], b); k = max(1, int(pick * d)); b = b - np.roll(b, k); x[:d + 1] = b
    g = 0.001 ** (1 / (f * damp)); a = np.zeros(d + 3); a[0] = 1; h = 0.5 * g
    # y[n] = x[n] + g * mean of two, read a fraction late
    a[d] -= h * (1 - fr); a[d + 1] -= h; a[d + 2] -= h * fr
    return lfilter([1.0], a, x)
def ep(notes, hold, total, vel=0.7): return chorus(mix((1, amy(138, notes, hold, total, vel, 0.004)), (0.6, amy(162, notes, hold, total, vel, 0.004))), 0.0022, 0.9, 0.35)

steinway = lambda m: real("Steinway B/Sus", r"_([A-G]#?)(\d)_vl3", m)
vibes = lambda m: real("Vibraphone/Soft", r"_([A-G]#?)(\d)_v\d", m)
marimba = lambda m: real("/Marimba/", r"_([A-G]#?)(\d)_loud", m)
kalimba = lambda m: real("Kalimba, Kenya", r"_([A-G]#?)(\d)", m)
glock = lambda m: real("/Glockenspiel/", r"loud_([A-G]#?)(\d)", m)
sax = lambda m: real("Tenor Saxophone/Vibrato", r"_([A-G]#?)(\d)_", m)
recorder = lambda m: real("Baroque Tenor Recorder/SusVib", r"_([A-G]#?)(\d)", m)
harp = lambda m: real("Concert Harp", r"_([A-G]#?)(\d)_mf", m)
sp = lambda n: load("sonicpi", n)
vc = lambda n: load("vcsl", n)

class Beat:
    """The song's grid: where a step falls (swing and all), and phrases played on it."""
    def __init__(self, bpm, swing=50): self.step = 15 / bpm; self.bar = 16 * self.step; self.sw = (2 * swing / 100 - 1) * self.step
    def at(self, bar, step): return bar * self.bar + step * self.step + (self.sw if step % 2 else 0)
    def loop(self, bars, hits, human=0.0, seed=5):
        """[hits]: (bar, step, sound, level), made into a loop of so many bars."""
        r = np.random.default_rng(seed); two = any(h[2].ndim == 2 for h in hits); n = N(bars * self.bar); y = np.zeros((n, 2) if two else n)
        for b, s, x, g in hits: put(y, (st(x) if two else x) * g * (1 + human * r.uniform(-1, 1)), max(0, self.at(b, s) + human * 0.004 * r.uniform(-1, 1)))
        return y
    def tune(self, bars, line, play):
        """[line]: a string a bar, of words: `.` rest, `-` the note before goes on, or a MIDI note (`!` after it: harder, `a+b`: together). [play](note, seconds, level)."""
        hits = []; words = " ".join(line).split(); assert len(words) == bars * 16, (len(words), bars)
        for i, w in enumerate(words):
            if w in ".-": continue
            k = 1
            while i + k < len(words) and words[i + k] == "-": k += 1
            for m in w.strip("!").split("+"): hits.append((i // 16, i % 16, play(int(m), k * self.step * 0.96, 1.0 if "!" in w else 0.78), 1.0))
        return self.loop(bars, hits)

def record(x, beat, wet=0.2, throw=0.25, size=1.5, dark=3800, dots=3):
    """A lead as it stands on a record: some tape, wide, the beat's echo, a room."""
    return room(echo(chorus(sat(x, 1.7), 0.0022, 0.55, 0.45), dots * beat.step, 0.42, throw, 4, dark), size, wet, 5500)

# ---- voices ------------------------------------------------------------------------------------------------------------

def voice(n):
    """The whole recording, one channel, as it is (its silences are part of its time)."""
    p = subprocess.run(["ffmpeg", "-v", "error", "-i", K.freesound(str(n)), "-ac", "1", "-ar", "48000", "-f", "f32le", "-"], check=True, stdout=subprocess.PIPE).stdout
    return unit(np.frombuffer(p, "<f4").astype(float))
def stretch(x, speed=1.0, tune=0.0, formants=True):
    """[speed] times as fast, [tune] semitones up; the throat stays the size it is."""
    if speed == 1 and not tune: return x
    two = x.ndim == 2; y = pb.time_stretch(st(x).T.astype(np.float32), SR, stretch_factor=speed, pitch_shift_in_semitones=tune, high_quality=True, preserve_formants=formants).T.astype(float)
    return y if two else y.mean(1)
def tuned(x, scale=(0, 2, 4, 5, 7, 9, 11), much=0.85, slow=0.05, notes=None):
    """A singer put right, as every record does it: each held note is drawn to the nearest one of [scale] (or, over time, of [notes]: (from s, pitch classes)); its way of moving stays."""
    import pyworld
    hop = 0.005; f, _ = pyworld.harvest(x.astype(float), SR, f0_floor=90, f0_ceil=900, frame_period=hop * 1000); on = f > 0; n = len(f)
    if on.sum() < 10: return x
    sign = 1 if x.max() > -x.min() else -1
    m = np.interp(np.arange(n), np.where(on)[0], 69 + 12 * np.log2(f[on] / 440)); w = int(0.08 / hop) | 1; k = np.hanning(w + 2)[1:-1]; k /= k.sum()
    mid = np.convolve(np.pad(m, w // 2, mode="edge"), k, "valid")                      # where the note stands, without its tremble
    grid = np.array([o * 12 + c for o in range(11) for c in range(12)]); goal = np.empty(n); last = None
    for i in range(n):
        ok = scale
        if notes:
            for t, pcs in notes:
                if i * hop >= t: ok = pcs
        near = [g for g in range(int(mid[i]) - 7, int(mid[i]) + 9) if g % 12 in ok]; best = min(near, key=lambda g: abs(g - mid[i]))
        if last is not None and last % 12 in ok and abs(last - mid[i]) < abs(best - mid[i]) + 0.35: best = last      # it does not jump to and fro between two
        goal[i] = last = best
    d = (goal - mid) * much; w = int(slow / hop) | 1; k = np.hanning(w + 2)[1:-1]; k /= k.sum(); d = np.convolve(np.pad(d, w // 2, mode="edge"), k, "valid")
    at = lambda i, v: v[min(n - 1, int(i / SR / hop))]                                  # moved period by period, so the throat and the time stay (PSOLA)
    marks, per = [], []; i = 0.0; voiced = False
    while i < len(x) - 1:
        o = on[min(n - 1, int(i / SR / hop))]; p = SR / at(i, f) if o else SR * hop
        if o:
            a, b = max(0, int(i - p * (0.25 if voiced else 0.5))), int(i + p * (0.25 if voiced else 0.5)) + 1; i = a + float(np.argmax(sign * x[a:b])) if b <= len(x) else i
            if marks and i <= marks[-1]: i = marks[-1] + p
        voiced = bool(o); marks.append(int(i)); per.append(p); i += p
    marks = np.array(marks); y = np.zeros(len(x) + SR); wsum = np.zeros(len(x) + SR); t = float(marks[0]); px = np.pad(x, SR // 10); z = SR // 10
    while t < len(x):
        j = int(np.argmin(np.abs(marks - t))); p = per[j]; h = int(p); w = np.hanning(2 * h + 1); c = marks[j] + z; g = px[c - h:c + h + 1]; q = int(t); lo_ = max(0, h - q)
        y[q - h + lo_:q + h + 1] += (g * w[:len(g)])[lo_:]; wsum[q - h + lo_:q + h + 1] += w[lo_:]
        t += p * (2 ** (-at(t, d) / 12) if on[min(n - 1, int(t / SR / hop))] else 1)
    return (y / np.maximum(wsum, 0.35))[:len(x)]
def part(n, a, b, speed=1.0, tune=0.0, formants=True, fix=0.0, **k):
    x = stretch(voice(n)[N(a):N(b)], speed, tune, formants); return fade(tuned(x, much=fix, **k) if fix else x, 0.03, 0.004)
def sing(x, wet=0.25, size=1.8, beat=None, throw=0.0, air=4.0, doubled=0.55, low=150):
    """A voice as a dance record has it: cleaned below, even, some tape, doubled left and right, in a wide plate that breathes behind it, with the beat's echo."""
    x = highpass(x, low, 3); x = bell(bell(bell(bell(x, 320, -3.5, 0.8), 550, -3, 1.2), 2900, -2, 1.0), 9500, air, 1.0); x = squeeze(x, 16, 4, 4, 80).mean(1); x = unit(sat(squeeze(x, 8, 3, 1, 60).mean(1), 1.6))
    t = np.arange(len(x)); y = 0.85 * st(x)
    for c, (ms, cents, rate) in enumerate(((13, 11, 0.31), (19, 12, 0.23))):
        late = SR * (ms / 1000 + cents / 1731 / (2 * np.pi * rate) * (1 + np.sin(2 * np.pi * rate * t / SR + c))); y[:, c] += doubled * np.interp(t - late, t, x, left=0)
    behind = room(echo(hi(y, 350), beat, 0.55, 1.0, 4, 3200) if throw else y, size, 1.0, 7000, 0.03, low=350)      # the echo and the plate, held down while she sings
    n = len(behind); e = np.zeros(n); e[:len(x)] = np.abs(x); e = lfilter([1 - np.exp(-1 / (0.12 * SR))], [1, -np.exp(-1 / (0.12 * SR))], e); duck = 1 / (1 + 4.5 * e / (e.max() + 1e-9))
    out = np.zeros((n, 2)); out[:len(y)] = y; k = np.sqrt((y ** 2).mean()) / (np.sqrt((behind ** 2).mean()) + 1e-9)
    return out + env(behind, duck) * k * (1.6 * wet + 0.9 * throw)
def robot(x, notes, s, seed=2):
    """What [x] says, sung by a chord that is no person: a vocoder of 28 bands, two ears wide, driven. [notes]: (from s, notes)."""
    n = N(s); x = np.pad(x, (0, max(0, n - len(x))))[:n]; car = np.zeros((n, 2)); r = np.random.default_rng(seed)
    for i, (a, ms) in enumerate(notes):
        b = notes[i + 1][0] if i + 1 < len(notes) else s; m = N(b) - N(a)
        for k in ms:
            for c, off in enumerate((-0.10, 0.10)):
                car[N(a):N(a) + m, c] += saw(hz(k), m, 0.1 * k % 1) + saw(hz(k + off), m, 0.37 * k % 1) + 0.7 * saw(hz(k + off * 0.5), m, 0.2, 0.22)
    car = car / np.sqrt((car ** 2).mean() + 1e-12) + 0.05 * r.standard_normal((n, 2))
    x = squeeze(highpass(x, 100), 18, 4, 3, 60).mean(1); edges = np.geomspace(120, 10000, 29); F = np.fft.rfftfreq(n, 1 / SR); X = np.fft.rfft(x); C = np.fft.rfft(car, axis=0); hiss = np.fft.rfft(r.standard_normal((n, 2)), axis=0); y = np.zeros((n, 2))
    for a, b in zip(edges, edges[1:]):
        c = (a * b) ** 0.5; w = np.exp(-(np.abs(np.log2(np.maximum(F, 1) / c)) / (0.55 * np.log2(b / a))) ** 4)
        e = np.fft.irfft(np.fft.rfft(np.abs(np.fft.irfft(X * w, n))) / np.sqrt(1 + (F / 32) ** 4), n); q = np.fft.irfft((hiss if c > 5200 else C) * w[:, None], n, axis=0)
        y += np.maximum(e, 0)[:, None] * q / (np.sqrt((q ** 2).mean()) + 1e-6) * (c / 1000) ** 0.25
    return unit(sat(unit(y), 2.6))
def noise(s, seed=11): return np.random.default_rng(seed).standard_normal((N(s), 2))
def rise(beat, bars, tail=0.5, a=300, b=9000, tone=None, seed=11):
    """What leads into a bar line: noise that opens and swells with the beat, a tone that climbs; it stops dead on the one."""
    s = bars * beat.bar; t = T(s); p = t / s; y = env(sweep_filter(noise(s, seed), a * (b / a) ** p, 1.6, "band", 2), (0.05 + p ** 1.8) * (1 - 0.55 * p * np.exp(-((t / beat.step) % 2) / 0.6))); y = unit(y)
    if tone is not None: y += 0.28 * unit(env(sweep_filter(saw(hz(tone + 12 * p ** 1.5), len(t))[:, None] * np.ones((1, 2)), 500 + 6000 * p ** 2, 1.2), p ** 1.3))
    return cut(room(y, 1.4, 0.25, tail=tail), s + tail, tail * 0.95)
def pump(x, beat, depth=0.7):
    """Breathes with four kicks a bar (for a loop that has to do so in a break, when no kick is there to do it)."""
    p = (np.arange(len(x)) / SR / beat.step / 4) % 1; u = np.minimum(1, p / 0.85); return env(x, 1 - depth * (1 - u * u * (3 - 2 * u)))
