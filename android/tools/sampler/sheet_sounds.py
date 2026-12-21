#!/usr/bin/env python3
"""Sounds for the sampler's creature sheet (plan sampler v1, SA1): 16-bit mono WAVs in a directory.

    sheet_sounds.py <out dir> [speech.wav ...] [--music file.wav]

 - the eleven 808 samples built into AMY (third_party/amy/src/pcm_samples_tiny.h), as they are;
 - the words of any speech recordings given (cut where the voice pauses);
 - two pieces of a music file, if one is given;
 - a few made here (bass note, whistle, laugh, knock, siren, drone...), so every kind of shape is on the sheet.
The sheet itself: SAMPLER_SOUNDS_DIR=<out dir> SAMPLER_FRAMES_DIR=<dir> hy300-build :core:test --tests '*CreatureSheet*'
Needs sox for the files that are given (any format it reads).
"""
import math, os, random, re, struct, subprocess, sys, wave

HERE = os.path.dirname(os.path.abspath(__file__))
AMY = os.path.join(HERE, "..", "..", "third_party", "amy", "src")
RATE = 48000


def write(path, samples, rate=RATE):
    peak = max(1e-9, max(abs(s) for s in samples))
    k = 0.9 * 32767 / peak if peak > 1.0 else 32767
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate)
        w.writeframes(b"".join(struct.pack("<h", int(max(-32767, min(32767, s * k)))) for s in samples))


def rom(out):
    names = re.findall(r"\{(\d+), (\d+), \d+, \d+, \d+\}, /\* ([^*]+?) \*/", open(os.path.join(AMY, "pcm_tiny.h")).read())
    body = open(os.path.join(AMY, "pcm_samples_tiny.h")).read()
    data = [int(v) for v in re.findall(r"-?\d+", body[body.index("{") + 1:body.index("}")])]
    for i, (off, length, name) in enumerate(names[:11]):
        short = re.sub(r"[^a-z0-9]+", "-", name.lower().replace("808-", "")).strip("-")
        write(os.path.join(out, "%02d-808-%s.wav" % (i, short)), [v / 32768 for v in data[int(off):int(off) + int(length)]], 22050)


def read(path):
    raw = subprocess.run(["sox", path, "-t", "raw", "-r", str(RATE), "-c", "1", "-e", "signed", "-b", "16", "-"], check=True, capture_output=True).stdout
    return [v[0] / 32768 for v in struct.iter_unpack("<h", raw)]


def words(x):
    """Pieces between pauses: 20 ms windows under 4 % of the peak for 120 ms end a word."""
    win = RATE // 50
    peak = max(abs(v) for v in x) or 1
    loud = [max(abs(v) for v in x[i:i + win]) > 0.04 * peak for i in range(0, len(x) - win, win)]
    out, start, quiet = [], None, 0
    for i, l in enumerate(loud + [False] * 8):
        if l:
            if start is None: start = i
            quiet = 0
        elif start is not None:
            quiet += 1
            if quiet >= 6:
                if (i - quiet - start) >= 6: out.append(x[max(0, start - 1) * win:(i - quiet + 2) * win])
                start = None
    return out


def env(i, n, a=0.005, r=0.05):
    t = i / RATE; left = (n - i) / RATE
    return min(1, t / a, left / r)


def made(out):
    rnd = random.Random(7)
    def tone(sec, f): return [f(i / RATE, i, int(sec * RATE)) for i in range(int(sec * RATE))]
    s = {}
    s["bass-note"] = tone(0.9, lambda t, i, n: math.exp(-3 * t) * sum(math.sin(2 * math.pi * 55 * k * t) / k for k in range(1, 9)) * 0.5 * env(i, n))
    s["whistle"] = tone(1.4, lambda t, i, n: 0.8 * math.sin(2 * math.pi * (1500 * t + 6 * math.sin(2 * math.pi * 5.5 * t))) * env(i, n, 0.08, 0.3))
    s["boing"] = tone(0.7, lambda t, i, n: math.exp(-4 * t) * math.sin(2 * math.pi * (90 * t + 260 * (1 - math.exp(-9 * t)) / 9 * (1 + 0.5 * math.sin(40 * t)))) )
    def laugh(t, i, n):
        k = t / 0.19; ph = k - int(k)
        if int(k) >= 6: return 0
        f0 = 260 - 14 * int(k)
        v = sum(math.sin(2 * math.pi * f0 * h * t) * math.exp(-((f0 * h - 850) / 380) ** 2) for h in range(1, 14))
        return 0.5 * v * (math.sin(math.pi * min(1, ph / 0.6)) ** 2) * (1 - 0.1 * int(k))
    s["laugh-ha-ha"] = tone(1.2, laugh)
    s["knock-knock"] = tone(0.6, lambda t, i, n: sum(math.exp(-45 * (t - d)) * math.sin(2 * math.pi * 140 * (t - d)) for d in (0.02, 0.27) if t >= d))
    s["siren"] = tone(2.5, lambda t, i, n: 0.7 * math.sin(2 * math.pi * (600 * t - 250 / (2 * math.pi * 0.8) * math.cos(2 * math.pi * 0.8 * t))) * env(i, n, 0.05, 0.2))
    s["drone-low"] = tone(6.0, lambda t, i, n: 0.5 * (math.sin(2 * math.pi * 65 * t) + 0.6 * math.sin(2 * math.pi * 97.6 * t) + 0.4 * math.sin(2 * math.pi * 130.4 * t)) * env(i, n, 1.5, 2.0) * (0.8 + 0.2 * math.sin(2 * math.pi * 0.4 * t)))
    s["shimmer"] = tone(3.0, lambda t, i, n: 0.4 * sum(math.sin(2 * math.pi * f * t + f) for f in (2093, 2637, 3136, 4186)) * env(i, n, 0.6, 1.2) * (0.6 + 0.4 * math.sin(2 * math.pi * 3 * t)))
    s["three-claps"] = tone(0.9, lambda t, i, n: sum(math.exp(-60 * (t - d)) * rnd.uniform(-1, 1) for d in (0.02, 0.3, 0.58) if t >= d))
    s["shaker-roll"] = tone(1.0, lambda t, i, n: rnd.uniform(-1, 1) * (0.25 + 0.75 * abs(math.sin(2 * math.pi * 6 * t)) ** 4) * env(i, n, 0.01, 0.1))
    s["zap"] = tone(0.25, lambda t, i, n: math.sin(2 * math.pi * 4000 * math.exp(-14 * t) * t) * math.exp(-9 * t))
    s["tiny-tick"] = tone(0.04, lambda t, i, n: rnd.uniform(-1, 1) * math.exp(-120 * t))
    s["aaaah"] = tone(1.6, lambda t, i, n: 0.5 * sum(math.sin(2 * math.pi * 180 * h * t * (1 + 0.004 * math.sin(2 * math.pi * 5 * t))) * (math.exp(-((180 * h - 800) / 250) ** 2) + 0.7 * math.exp(-((180 * h - 1200) / 300) ** 2)) for h in range(1, 20)) * env(i, n, 0.12, 0.5))
    for k, (name, v) in enumerate(sorted(s.items())):
        write(os.path.join(out, "60-made-%s.wav" % name), v)


def main():
    args = sys.argv[1:]
    if not args: sys.exit(__doc__)
    out = args.pop(0)
    os.makedirs(out, exist_ok=True)
    music = None
    if "--music" in args:
        i = args.index("--music"); music = args[i + 1]; del args[i:i + 2]
    rom(out)
    n = 0
    for path in args:
        for w in words(read(path)):
            if n >= 14: break
            write(os.path.join(out, "30-voice-%02d.wav" % n), w); n += 1
    if music:
        x = read(music)
        write(os.path.join(out, "50-music-half-second.wav"), x[30 * RATE:int(30.5 * RATE)])
        write(os.path.join(out, "51-music-four-seconds.wav"), x[40 * RATE:44 * RATE])
    made(out)
    print(len(os.listdir(out)), "sounds in", out)


if __name__ == "__main__":
    main()
