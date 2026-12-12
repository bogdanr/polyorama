#!/usr/bin/env python3
"""MV3 test music for the music-visual curation bench (plan music-curation-v3, E2).

Downloads seven CC BY 4.0 tracks by Kevin MacLeod (incompetech.com), takes the loudest 15 s of each (after a 20 s intro),
levels every part to the RMS the agent's room boost aims for (-20 dBFS), joins them with short
fades, adds 10 s of quiet room at the end, mixes in a little room noise, and writes:
  <out>/test.f32      raw float32 stereo interleaved 48 kHz (pmv_bench PMV_PCM)
  <out>/test.wav      the same, to listen to
  <out>/segments.tsv  style, start s, end s (in test.f32 time)
  <out>/CREDITS.txt   title, author, licence, source, which 15 s were used
Needs ffmpeg in PATH. Nothing here is committed or shipped: the audio stays on DATA.
  python3 -I make_audio.py /mnt/nvme0n1p6/hy300/musicviz/eval/audio
"""
import math, os, random, struct, subprocess, sys, urllib.parse, urllib.request

SR = 48000
PART_S = 15
QUIET_S = 10
FADE_S = 0.25
TARGET_DBFS = -20.0
NOISE_DBFS = -50.0
# (style, title, author, licence url, mp3 url); order = order in the test (calm first, quiet last)
K = "https://creativecommons.org/licenses/by/4.0/"  # CC BY 4.0, incompetech.com (ccMixter refuses direct downloads)
B = "https://incompetech.com/music/royalty-free/mp3-royaltyfree/"
TRACKS = [
    ("piano", "Blue Paint", "Kevin MacLeod", K, B + "Blue%20Paint.mp3"),
    ("ambient", "Equatorial Complex", "Kevin MacLeod", K, B + "Equatorial%20Complex.mp3"),
    ("pop", "Ether Vox", "Kevin MacLeod", K, B + "Ether%20Vox.mp3"),
    ("hiphop", "Vicious", "Kevin MacLeod", K, B + "Vicious.mp3"),
    ("house", "EDM Detection Mode", "Kevin MacLeod", K, B + "EDM%20Detection%20Mode.mp3"),
    ("techno", "In a Heartbeat", "Kevin MacLeod", K, B + "In%20a%20Heartbeat.mp3"),
    ("dnb", "Furious Freak", "Kevin MacLeod", K, B + "Furious%20Freak.mp3"),
]


def decode(path):
    """mp3 -> list of (l, r) floats at SR"""
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-f", "f32le", "-ac", "2", "-ar", str(SR), "-"],
                         check=True, capture_output=True).stdout
    v = struct.unpack("<%df" % (len(raw) // 4), raw)
    return list(zip(v[0::2], v[1::2]))


def rms(frames):
    return math.sqrt(sum((l * l + r * r) / 2 for l, r in frames) / max(1, len(frames)))


def loudest_window(frames, skip_s=20, win_s=PART_S):
    sec = [rms(frames[i * SR:(i + 1) * SR]) for i in range(len(frames) // SR)]
    best, at = -1, 0
    first = min(skip_s, max(0, len(sec) - win_s))
    for s in range(first, max(first + 1, len(sec) - win_s + 1)):
        e = sum(x * x for x in sec[s:s + win_s])
        if e > best:
            best, at = e, s
    return at


def main(out):
    os.makedirs(os.path.join(out, "src"), exist_ok=True)
    rnd = random.Random(3)
    song, segs, credits = [], [], []
    for style, title, author, lic, url in TRACKS:
        dst = os.path.join(out, "src", urllib.parse.unquote(url.rsplit("/", 1)[1]))
        if not os.path.exists(dst):
            req = urllib.request.Request(url, headers={"User-Agent": "polyorama-curation/1.0"})
            with urllib.request.urlopen(req, timeout=60) as r, open(dst + ".part", "wb") as o:
                o.write(r.read())
            os.rename(dst + ".part", dst)
        fr = decode(dst)
        at = loudest_window(fr)
        part = fr[at * SR:(at + PART_S) * SR]
        g = 10 ** (TARGET_DBFS / 20) / max(1e-6, rms(part))
        n, nf = len(part), int(FADE_S * SR)
        part = [(l * g * min(1, i / nf, (n - 1 - i) / nf), r * g * min(1, i / nf, (n - 1 - i) / nf))
                for i, (l, r) in enumerate(part)]
        segs.append((style, len(song) / SR, (len(song) + n) / SR))
        song += part
        credits.append(f'{style}: "{title}" by {author} (incompetech.com), {lic}, {url}, used {at}-{at + PART_S} s')
        print(style, title, "window", at, "gain %.1f dB" % (20 * math.log10(g)), flush=True)
    segs.append(("quiet", len(song) / SR, len(song) / SR + QUIET_S))
    song += [(0.0, 0.0)] * (QUIET_S * SR)
    # room noise: low-passed white noise (a crude pink) at NOISE_DBFS
    a, y = 0.02, 0.0
    na = 10 ** (NOISE_DBFS / 20) * 7.0
    mixed = []
    for l, r in song:
        y += a * (rnd.uniform(-1, 1) - y)
        mixed.append((max(-1, min(1, l + na * y)), max(-1, min(1, r + na * y))))
    flat = [v for fr in mixed for v in fr]
    with open(os.path.join(out, "test.f32"), "wb") as o:
        o.write(struct.pack("<%df" % len(flat), *flat))
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", str(SR), "-ac", "2", "-i",
                    os.path.join(out, "test.f32"), os.path.join(out, "test.wav")], check=True)
    with open(os.path.join(out, "segments.tsv"), "w") as o:
        o.write("# style\tstart_s\tend_s\n")
        for s, a0, a1 in segs:
            o.write(f"{s}\t{a0:.3f}\t{a1:.3f}\n")
    with open(os.path.join(out, "CREDITS.txt"), "w") as o:
        o.write("MV3 test music (internal evaluation only, never shipped)\n" + "\n".join(credits) + "\n")
    print("total %.1f s" % (len(mixed) / SR))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "/mnt/nvme0n1p6/hy300/musicviz/eval/audio")
