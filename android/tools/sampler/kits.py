#!/usr/bin/env python3
"""Candidate kits for the sampler, from kits.json (plan sampler v1): fetch, make fit, measure, and put on a wall.

    kits.py fetch [kit ...]          downloads the sources' files and makes 48 kHz mono WAVs, with their numbers
    kits.py push <wall address> [kit ...]   puts each kit on that wall's pads under its name (POST /api/sampler)

Audio lives on DATA ($HY300_SAMPLER_DIR, default /mnt/nvme0n1p6/hy300/sampler), never in git. Only the manifest is
in git: every file's source and licence. "Fit" = one channel, 48 kHz, leading silence off, at most 6 s (the tail's silence off too), peak at -1 dBFS; the sampler fades the end itself; a pad's level then evens out how loud the pads are (the loudest 300 ms of each).
Needs sox. Not judged by ear: that is the owner's.
"""
import json, math, os, struct, subprocess, sys, urllib.error, urllib.parse, urllib.request, wave

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.environ.get("HY300_SAMPLER_DIR", "/mnt/nvme0n1p6/hy300/sampler")
M = json.load(open(os.path.join(HERE, "kits.json")))


def tree(source):
    """The file paths of a source, cached."""
    cache = os.path.join(ROOT, "src", source + ".paths")
    if os.path.isfile(cache): return open(cache).read().split("\n")
    if source == "vcsl":
        t = json.load(urllib.request.urlopen(urllib.request.Request("https://api.github.com/repos/sgossner/VCSL/git/trees/master?recursive=1", headers={"User-Agent": "curl"}), timeout=60))
        paths = [x["path"] for x in t["tree"] if x["path"].lower().endswith(".wav")]
    else:
        t = json.load(urllib.request.urlopen(urllib.request.Request("https://api.github.com/repos/sonic-pi-net/sonic-pi/contents/etc/samples?ref=dev", headers={"User-Agent": "curl"}), timeout=60))
        paths = [x["name"] for x in t if x["name"].endswith(".flac")]
    os.makedirs(os.path.dirname(cache), exist_ok=True)
    open(cache, "w").write("\n".join(paths))
    return paths


def find(source, part):
    hits = [p for p in tree(source) if part in p] if source == "vcsl" else [p for p in tree(source) if p == part + ".flac"]
    if not hits: sys.exit("no file with %r in %s" % (part, source))
    return hits[0]


def freesound(sound):
    """The original file of a freesound.org sound, by its number (the manifest names its author and licence).

    Originals need OAuth2: ssh/freesound.oauth (access + refresh token), ssh/freesound.client (id) and
    ssh/freesound.token (secret) on DATA, never printed and never on a command line."""
    kind = M["sources"]["freesound"]["sounds"][sound][2]
    raw = os.path.join(ROOT, "src", "freesound", "%s.%s" % (sound, kind)); os.makedirs(os.path.dirname(raw), exist_ok=True)
    if os.path.isfile(raw) and os.path.getsize(raw) > 1000: return raw
    ssh = os.environ.get("HY300_SSH_DIR", "/mnt/nvme0n1p6/hy300/ssh")
    def curl(cfg, *args): return subprocess.run(["curl", "-s", "-m", "120", "-K", "-"] + list(args), input=cfg, capture_output=True, text=True).stdout
    for again in (False, True):
        tok = json.load(open(os.path.join(ssh, "freesound.oauth")))
        code = curl('header = "Authorization: Bearer %s"\n' % tok["access_token"], "-L", "-o", raw, "-w", "%{http_code}", "https://freesound.org/apiv2/sounds/%s/download/" % sound)
        if code == "200": return raw
        if again: sys.exit("freesound %s: HTTP %s" % (sound, code))
        new = json.loads(curl('data = "%s"\n' % urllib.parse.urlencode({"client_id": open(os.path.join(ssh, "freesound.client")).read().strip(), "client_secret": open(os.path.join(ssh, "freesound.token")).read().strip(), "grant_type": "refresh_token", "refresh_token": tok["refresh_token"]}), "https://freesound.org/apiv2/oauth2/access_token/"))
        if "access_token" not in new: sys.exit("freesound: the token cannot be renewed (%s): authorize again" % new.get("error"))
        fd = os.open(os.path.join(ssh, "freesound.oauth"), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600); os.write(fd, json.dumps(new).encode()); os.close(fd)


def numbers(path):
    w = wave.open(path); r = w.getframerate()
    raw = w.readframes(w.getnframes()); n = len(raw) // 2
    if n == 0: return 0.0, -120.0, -120.0
    x = struct.unpack("<%dh" % n, raw[:n * 2])
    win = int(r * 0.3)
    loud = max((sum(v * v for v in x[i:i + win]) / max(1, min(win, n - i))) ** 0.5 for i in range(0, max(1, n - win // 2), max(1, win // 4)))
    return n / r, 20 * math.log10(max(1, max(abs(v) for v in x)) / 32768), 20 * math.log10(max(1.0, loud) / 32768)


def fetch(kits):
    for kit in kits:
        out = os.path.join(ROOT, "candidates", kit); os.makedirs(out, exist_ok=True)
        rows = []
        for i, (source, part, label) in enumerate(M["kits"][kit]):
            if source == "freesound":
                raw = freesound(part)
                path = os.path.basename(raw)
            else:
                path = find(source, part)
                raw = os.path.join(ROOT, "src", source, path); os.makedirs(os.path.dirname(raw), exist_ok=True)
            if not os.path.isfile(raw):
                urllib.request.urlretrieve(M["sources"][source]["base"] + urllib.parse.quote(path), raw)
            wav = os.path.join(out, "%02d.wav" % (i + 1))
            head = ["sox", raw, "-r", "48000", "-c", "1", "-b", "16", wav, "silence", "1", "0.001", "0.1%"]
            subprocess.run(head + ["reverse", "silence", "1", "0.02", "0.05%", "reverse", "trim", "0", "6", "gain", "-n", "-1"], check=True, stderr=subprocess.DEVNULL)
            s, peak, loud = numbers(wav)
            if s < 0.02:                                   # so short that all of it passed for a tail: as it is
                subprocess.run(head + ["trim", "0", "6", "gain", "-n", "-1"], check=True, stderr=subprocess.DEVNULL)
                s, peak, loud = numbers(wav)
            rows.append({"pad": i + 1, "label": label, "source": source, "file": path, "licence": M["sources"][source]["licence"], "seconds": round(s, 2), "loud_dbfs": round(loud, 1)})
            print("%-10s %2d %-16s %5.2f s  loud %6.1f dBFS  %s" % (kit, i + 1, label, s, loud, path.split("/")[-1]))
        json.dump(rows, open(os.path.join(out, "kit.json"), "w"), indent=1)


def push(wall, kits):
    def post(q, body=None):
        r = urllib.request.Request("http://%s:8400/api/sampler?%s" % (wall, q), data=body if body is not None else b"", method="POST", headers={"Content-Type": "audio/wav"})
        return urllib.request.urlopen(r, timeout=40).read()
    for kit in kits:
        d = os.path.join(ROOT, "candidates", kit)
        rows = json.load(open(os.path.join(d, "kit.json")))
        quiet = min(r["loud_dbfs"] for r in rows)
        target = max(quiet, -16.0)                      # every pad as loud as this, or as loud as it can be
        post("do=kit&name=" + kit)
        try: post("do=lock&on=0&name=" + kit)        # (a locked one would be copied instead)
        except urllib.error.HTTPError as e:
            if e.code != 404: raise                     # (404: the wall has no such kit yet)
        for r in rows:
            k = r["pad"] - 1
            cell = (3 - k // 4) * 4 + k % 4              # a pad controller's pad 1 is bottom left
            post("do=put&pad=%d&name=%s" % (cell, urllib.parse.quote(r["label"])), open(os.path.join(d, "%02d.wav" % r["pad"]), "rb").read())
            level = r.get("level") or min(1.0, 10 ** ((target - r["loud_dbfs"]) / 20))      # (starters.py says itself how loud)
            post("do=set&pad=%d&normalise=0&level=%.3f" % (cell, level))
        post("do=lock&on=1&name=" + kit)             # it stays so: what is changed on a wall goes into a copy
        print("pushed", kit, "to", wall, "(pads evened to %.1f dBFS)" % target)


if __name__ == "__main__":
    a = sys.argv[1:]
    if not a: sys.exit(__doc__)
    if a[0] == "fetch": fetch(a[1:] or list(M["kits"]))
    elif a[0] == "push": push(a[1], a[2:] or list(M["kits"]))
    else: sys.exit(__doc__)
