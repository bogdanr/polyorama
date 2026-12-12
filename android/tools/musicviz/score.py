#!/usr/bin/env python3
"""MV3 music-visual curation (plan music-curation-v3): gates, metric scores, contact sheets, ranking.

The rules are in eval/RUBRIC.md and eval/RUBRIC-ADDENDUM.md (written before the results were looked at). Pure Python (no numpy);
contact sheets need ImageMagick (`convert`, `montage`).

  score.py onsets  <audio dir>                      -> <audio dir>/onset.tsv (100 Hz spectral flux)
  score.py lit     <run dir> <windows.tsv> <lit.tsv>  share of each run under a lit lamp (night guard windows)
  score.py metrics <run dir> <audio dir> <out.tsv>   gates + metric parts for every preset in run/out
                   (MV3_LIT=<lit.tsv>: slow-gate medians from the runs dark throughout, addendum 3)
  score.py sheets  <run dir> <metrics.tsv> <sheet dir> [per page]   (top 200 by metric, 4 stills each)
                                                    contact sheets of the presets that pass the gates
  score.py rank    <metrics.tsv> <ratings.tsv> <ranking.tsv>

run dir: what tools/musicviz/eval_run.sh pulled (out/<id>.csv, .rgb, @<frame>.ppm; speed-*.txt;
log-*.txt). ratings.tsv: id<TAB>rating 1-5 (my visual rating, RUBRIC.md).
"""
import cmath, csv, glob, math, os, re, struct, subprocess, sys

FPS = 30.0
WARMUP_S = 2.0
MUSIC_END_S = 105.0
SEGMENTS = None  # [(style, a, b)] from segments.tsv


def clip(x, lo=0.0, hi=1.0):
    return max(lo, min(hi, x))


def mean(v):
    return sum(v) / len(v) if v else 0.0


def median(v):
    s = sorted(v)
    return s[len(s) // 2] if s else 0.0


def pearson(a, b):
    n = min(len(a), len(b))
    if n < 10:
        return 0.0
    a, b = a[:n], b[:n]
    ma, mb = mean(a), mean(b)
    sa = math.sqrt(sum((x - ma) ** 2 for x in a))
    sb = math.sqrt(sum((y - mb) ** 2 for y in b))
    if sa == 0 or sb == 0:
        return 0.0
    return sum((x - ma) * (y - mb) for x, y in zip(a, b)) / (sa * sb)


# ---- audio --------------------------------------------------------------------------------------

def fft(x):
    n = len(x)
    if n == 1:
        return x
    ev, od = fft(x[0::2]), fft(x[1::2])
    t = [cmath.exp(-2j * math.pi * k / n) * od[k] for k in range(n // 2)]
    return [ev[k] + t[k] for k in range(n // 2)] + [ev[k] - t[k] for k in range(n // 2)]


def cmd_onsets(adir):
    sr, hop, win = 11025, 110, 512  # ~100 Hz
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", os.path.join(adir, "test.wav"), "-ac", "1", "-ar", str(sr),
                          "-f", "f32le", "-"], check=True, capture_output=True).stdout
    x = struct.unpack("<%df" % (len(raw) // 4), raw)
    hann = [0.5 - 0.5 * math.cos(2 * math.pi * i / win) for i in range(win)]
    prev, rows = None, []
    for i in range(0, len(x) - win, hop):
        spec = fft([x[i + k] * hann[k] for k in range(win)])[: win // 2]
        mag = [math.log1p(100 * abs(c)) for c in spec]
        flux = 0.0 if prev is None else sum(max(0.0, m - p) for m, p in zip(mag, prev))
        rms = math.sqrt(sum(v * v for v in x[i:i + win]) / win)
        rows.append(((i + win / 2) / sr, flux, rms))
        prev = mag
    with open(os.path.join(adir, "onset.tsv"), "w") as o:
        o.write("t_s\tflux\trms\n")
        for t, f, r in rows:
            o.write(f"{t:.4f}\t{f:.4f}\t{r:.5f}\n")
    print(len(rows), "onset frames")


def load_audio(adir):
    global SEGMENTS
    SEGMENTS = []
    for line in open(os.path.join(adir, "segments.tsv")):
        if line.startswith("#") or not line.strip():
            continue
        s, a, b = line.split("\t")
        SEGMENTS.append((s, float(a), float(b)))
    t, flux = [], []
    for i, line in enumerate(open(os.path.join(adir, "onset.tsv"))):
        if i == 0:
            continue
        a, b, _ = line.split("\t")
        t.append(float(a))
        flux.append(float(b))
    return t, flux


def onset_at(times, at, flux, t_s):
    """max flux within +-1/30 s of t_s (the preset has heard audio up to t + 1/30 s)"""
    import bisect
    lo = bisect.bisect_left(times, t_s - 1 / 30)
    hi = bisect.bisect_right(times, t_s + 1 / 30)
    return max(flux[lo:hi]) if hi > lo else 0.0


# ---- per-preset metrics --------------------------------------------------------------------------

def read_csv(path):
    with open(path) as f:
        r = csv.reader(f)
        head = next(r)
        cols = {h: [] for h in head}
        for row in r:
            # the first MV3 run's bench wrote one stray field at the end of each line (fixed since)
            if len(row) < len(head):
                continue
            for h, v in zip(head, row):
                cols[h].append(float(v))
    return cols


def read_speed(run):
    sp = {}
    for path in glob.glob(os.path.join(run, "speed-*.txt")):
        for line in open(path, errors="replace"):
            m = re.match(r"^(v[0-9a-f]{8}(?:_\d+)?)\.milk\s+([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+([\d.]+)", line)
            if m:
                sp[m.group(1)] = (float(m.group(3)), float(m.group(4)))  # mean, p95
    return sp


def read_rc(run):
    rc = {}
    for path in glob.glob(os.path.join(run, "log-*.txt")):
        for line in open(path, errors="replace"):
            m = re.match(r"^rc=(\d+) (\S+)", line)
            if m:
                rc[m.group(2)] = int(m.group(1))
    return rc


def thumbs(path):
    b = open(path, "rb").read()
    n = 32 * 18 * 3
    return [b[i:i + n] for i in range(0, len(b) - n + 1, n)]


def variety(path):
    th = thumbs(path)
    pick = th[30::30]  # every 5 s (thumb every 5th frame, 30 fps)
    if len(pick) < 3:
        return 0.0
    ds = []
    for i in range(len(pick)):
        for j in range(i + 1, len(pick)):
            a, b = pick[i], pick[j]
            ds.append(sum(abs(x - y) for x, y in zip(a[::3], b[::3])) / (len(a) / 3) / 255)
    return mean(ds)


def metrics_one(pid, run, audio, speed, rc):
    times, flux = audio
    out = {"id": pid}
    path = os.path.join(run, "out", pid + ".csv")
    if not os.path.exists(path):
        out["gate"] = "load"
        return out
    c = read_csv(path)
    n = len(c.get("f", []))
    out["frames"] = n
    t = [v / 1000 for v in c["t_ms"]]
    # addendum 1: the whole 115 s by the wall clock, at least 1500 frames (capped CPU, ~18-20 fps)
    if n < 1500 or t[-1] < 114 or rc.get(pid, 0) != 0:
        out["gate"] = "load"
        return out
    music = [i for i in range(n) if WARMUP_S <= t[i] < MUSIC_END_S]
    allf = [i for i in range(n) if t[i] >= WARMUP_S]
    g = lambda k, idx: [c[k][i] for i in idx]
    period = [c["ms"][i] for i in allf if c["ms"][i] > 0]
    out["fps"] = n / max(1e-6, t[-1])
    out["period_med"] = median(period)
    sp = speed.get(pid)
    out["speed_mean"], out["speed_p95"] = sp if sp else (-1, -1)
    gates = []  # "slow" is added in cmd_metrics, relative to all presets (addendum 1)
    # strobe
    L = c["luma"]
    flash = [i for i in music if c["flick"][i] > 0.25 or (i > 0 and abs(L[i] - L[i - 1]) > 0.2)]
    secs = MUSIC_END_S - WARMUP_S
    out["flash_rate"] = len(flash) / secs
    ft = [t[i] for i in flash]
    win, hot = 0, 0
    s = WARMUP_S
    import bisect
    while s + 1 <= MUSIC_END_S:
        k = bisect.bisect_left(ft, s + 1) - bisect.bisect_left(ft, s)
        win += 1
        hot += k >= 6
        s += 0.5
    out["flash_hot"] = hot / max(1, win)
    out["flick_med"] = median(g("flick", music))
    if out["flash_rate"] >= 3 or out["flash_hot"] > 0.05 or out["flick_med"] > 0.15:
        gates.append("strobe")
    # dead
    lit = g("lit", music)
    out["dark_share"] = mean([1.0 if v < 0.03 else 0.0 for v in lit])
    # addendum 1: change per 1/30 s (frames are ~50 ms apart on the capped CPU)
    per = [max(1.0, v) for v in c["ms"]]
    diff = [v * 33.33 / per[i] if v >= 0 else v for i, v in enumerate(c["diff"])]
    cdn = [v * 33.33 / per[i] if v >= 0 else v for i, v in enumerate(c["cdiff"])]
    frozen = False
    k = 0
    while k < len(music):
        j = k
        while j < len(music) and t[music[j]] - t[music[k]] < 5.0:
            j += 1
        if j >= len(music):
            break
        w = [diff[i] for i in music[k:j] if diff[i] >= 0]
        if w and mean(w) < 0.002:
            frozen = True
            break
        k += max(1, (j - k) // 10)
    dnb = [i for i in range(n) if 90 <= t[i] < 105]
    out["frozen"] = int(frozen)
    out["end_lit"] = mean(g("lit", dnb))
    if out["dark_share"] > 0.4 or frozen or out["end_lit"] < 0.03:
        gates.append("dead")
    out["white_share"] = mean([1.0 if v > 0.6 else 0.0 for v in g("white", allf)])
    if out["white_share"] > 0.3:
        gates.append("blown")
    flat = [1.0 if c["lit"][i] > 0.6 and c["edge"][i] < 0.03 else 0.0 for i in allf]
    out["flat_share"] = mean(flat)
    if out["flat_share"] > 0.5:
        gates.append("wall")
    out["gate"] = ",".join(gates)
    # metric parts
    out["contrast"] = clip(mean([c["p95"][i] - c["p05"][i] for i in allf]) / 0.8)
    litm = mean(g("lit", allf))
    out["lit_mean"] = litm
    out["muddy"] = 1 - clip(mean(g("muddy", allf)) / max(litm, 0.05) / 0.5)
    out["colorful"] = clip(mean(g("colorful", allf)) / 0.6)
    if 0.15 <= litm <= 0.60:
        ls = 1.0
    elif litm < 0.15:
        ls = clip((litm - 0.03) / 0.12)
    else:
        ls = clip((0.90 - litm) / 0.30)
    out["litscore"] = ls
    hf = [c["hf"][i] for i in allf if c["hf"][i] >= 0]
    out["hf"] = mean(hf)
    out["edge"] = mean(g("edge", allf))
    out["detail"] = clip(out["edge"] / 0.15) * (1 - clip((out["hf"] - 0.04) / 0.06))
    look = 0.25 * out["contrast"] + 0.20 * out["muddy"] + 0.20 * out["colorful"] + 0.15 * ls + 0.20 * out["detail"]
    out["look"] = look
    d = [diff[i] for i in allf if diff[i] >= 0]
    md = mean(d)
    out["diff_mean"] = md
    lg = math.log10(max(md, 1e-6))
    lo0, lo1, hi1, hi0 = math.log10(0.003), math.log10(0.015), math.log10(0.08), math.log10(0.2)
    if lo1 <= lg <= hi1:
        lvl = 1.0
    elif lg < lo1:
        lvl = clip((lg - lo0) / (lo1 - lo0))
    else:
        lvl = clip((hi0 - lg) / (hi0 - hi1))
    jit = mean([abs(d[i] - d[i - 1]) for i in range(1, len(d))]) / max(md, 1e-6)
    out["jitter"] = jit
    smooth = 1 - clip((jit - 0.3) / 0.7)
    out["motion"] = 0.6 * lvl + 0.4 * smooth
    # music sync per style part
    cd = cdn
    parts = []
    for style, a, b in SEGMENTS:
        if style == "quiet":
            continue
        idx = [i for i in range(n) if a + 0.5 <= t[i] < b - 0.25 and i > 0]
        if len(idx) < 100:
            out["sync_" + style] = 0.0
            parts.append(0.0)
            continue
        on = [onset_at(times, None, flux, t[i]) for i in idx]
        best = 0.0
        for lag in range(0, 4):
            vis = [cd[i + lag] if i + lag < n else cd[i] for i in idx]
            best = max(best, pearson(on, vis))
        thr = sorted(on)[int(0.9 * len(on))]
        resp = []
        for k, i in enumerate(idx):
            if on[k] >= thr:
                j = i
                while j < n and t[j] - t[i] < 0.3:
                    resp.append(cd[j])
                    j += 1
        base = mean([cd[i] for i in idx])
        ratio = mean(resp) / base if base > 0 else 1.0
        ps = 0.6 * clip(max(0.0, best) / 0.4) + 0.4 * clip((ratio - 1) / 0.5)
        out["sync_" + style] = ps
        out["corr_" + style] = best
        out["resp_" + style] = ratio
        parts.append(ps)
    out["sync"] = mean(parts)
    rgb = os.path.join(run, "out", pid + ".rgb")
    out["variety_d"] = variety(rgb) if os.path.exists(rgb) else 0.0
    out["variety"] = clip(out["variety_d"] / 0.15)
    quiet = [i for i in range(n) if t[i] >= MUSIC_END_S]
    out["quiet_lit"] = mean(g("lit", quiet))
    out["quiet"] = 1.0 if out["quiet_lit"] >= 0.03 else 0.0
    out["metric"] = 0.40 * look + 0.15 * out["motion"] + 0.30 * out["sync"] + 0.10 * out["variety"] + 0.05 * out["quiet"]
    return out


def cmd_lit(run, windows, dst):
    """Share of each preset's run (look + speed, start to the next start) spent under a lit lamp.
    windows: "unit from to" (epoch s) from the night guard; the unit logs give "== <id> HH:MM:SS" per start."""
    import datetime, time
    win = {}
    for line in open(windows):
        a = line.split()
        if len(a) == 3:
            win.setdefault(a[0], []).append((int(a[1]), int(a[2])))
    t0 = min(a for w in win.values() for a, _ in w)
    d0 = datetime.date.fromtimestamp(t0)
    def epoch(hms):
        h, m, sec = map(int, hms.split(":"))
        d = d0 if h >= 12 else d0 + datetime.timedelta(days=1)
        return int(time.mktime(datetime.datetime(d.year, d.month, d.day, h, m, sec).timetuple()))
    with open(dst, "w") as o:
        o.write("id\tlit\n")
        for logf in sorted(glob.glob(os.path.join(run, "log-*.txt"))):
            unit = os.path.basename(logf)[4:-4]
            starts = [(m.group(1), epoch(m.group(2))) for m in
                      re.finditer(r"^== (v[0-9a-f]+) (\d\d:\d\d:\d\d)", open(logf).read(), re.M)]
            for i, (pid, s0) in enumerate(starts):
                s1 = starts[i + 1][1] if i + 1 < len(starts) else s0 + 130
                over = sum(max(0, min(s1, b) - max(s0, a)) for a, b in win.get(unit, []))
                o.write("%s\t%.3f\n" % (pid, min(1.0, over / max(1, s1 - s0))))


def cmd_metrics(run, adir, dst):
    audio = load_audio(adir)
    speed, rc = read_speed(run), read_rc(run)
    ids = sorted({os.path.basename(p)[:-7] for p in glob.glob(os.path.join(run, "out", "*.pulled"))})
    rows = []
    for k, pid in enumerate(ids):
        rows.append(metrics_one(pid, run, audio, speed, rc))
        if k % 25 == 0:
            print(k, pid, rows[-1].get("gate"), "%.3f" % rows[-1].get("metric", 0), flush=True)
    # addendum 3: a lamp lit during a run lifts the dark CPU cap; "lit" = the share of the run under a lit lamp
    # (score.py lit), and the medians come from the runs that were dark throughout
    lit = {}
    if os.environ.get("MV3_LIT"):
        for line in open(os.environ["MV3_LIT"]):
            a = line.split()
            if len(a) == 2 and a[0] != "id":
                lit[a[0]] = float(a[1])
    for r in rows:
        r["lit"] = lit.get(r["id"], 0.0)
    dark = [r for r in rows if r["lit"] < 0.1]
    base = dark if len(dark) >= 50 else rows
    # addendum 1: slow = more than 1.6x the median of all presets (same capped CPU)
    sp95 = [r["speed_p95"] for r in base if r.get("speed_p95", -1) > 0]
    per = [r["period_med"] for r in base if r.get("period_med")]
    m95, mper = median(sp95), median(per)
    for r in rows:
        if "gate" not in r or r["gate"] == "load":
            continue
        if r["lit"] >= 0.1:  # addendum 4: a lit lamp slowed the bench (the app shares the GPU); E5 decides
            r["speed"] = "lit"
            continue
        r["speed"] = "dark"
        if (r.get("speed_p95", -1) > 1.6 * m95) or (r.get("period_med", 0) > 1.6 * mper):
            r["gate"] = ",".join([g for g in ["slow"] + r["gate"].split(",") if g])
    print("medians: speed p95 %.1f ms, look period %.1f ms" % (m95, mper))
    keys = []
    for r in rows:
        for k in r:
            if k not in keys:
                keys.append(k)
    with open(dst, "w") as o:
        o.write("\t".join(keys) + "\n")
        for r in rows:
            o.write("\t".join(("%.4f" % r[k]) if isinstance(r.get(k), float) else str(r.get(k, "")) for k in keys) + "\n")
    gated = [r for r in rows if not r.get("gate")]
    print(len(rows), "presets,", len(gated), "pass the gates")


def read_tsv(path):
    with open(path) as f:
        r = csv.DictReader(f, delimiter="\t")
        return list(r)


# ---- contact sheets ------------------------------------------------------------------------------

def cmd_sheets(run, mpath, sdir, per=6, top=200):
    """Addendum 2: only the `top` visuals by metric among those passing every gate; 4 stills each
    (piano, hiphop, techno, quiet: 8, 53, 83, 114 s), `per` visuals a page, in id order."""
    os.makedirs(sdir, exist_ok=True)
    rows = sorted([r for r in read_tsv(mpath) if not r["gate"]], key=lambda r: -float(r["metric"]))[:top]
    rows.sort(key=lambda r: r["id"])  # pages in id order (ids are hashes): the rating is not anchored on the metric
    tmp = os.path.join(sdir, "tmp")
    os.makedirs(tmp, exist_ok=True)
    rowimgs = []
    for r in rows:
        pid = r["id"]
        stills = [p for p in (os.path.join(run, "out", "%s@%d.ppm" % (pid, t)) for t in (80, 530, 830, 1140))
                  if os.path.exists(p)]
        row = os.path.join(tmp, pid + ".png")
        if not os.path.exists(row) and stills:
            subprocess.run(["montage"] + stills + ["-geometry", "256x144+2+2", "-tile", "4x1", "-background", "black",
                            os.path.join(tmp, pid + "_s.png")], check=True)
            subprocess.run(["convert", os.path.join(tmp, pid + "_s.png"), "-gravity", "West", "-background", "#202020",
                            "-splice", "120x0", "-fill", "white", "-pointsize", "18", "-annotate", "+6+0", pid, row],
                           check=True)
        if os.path.exists(row):
            rowimgs.append(row)
    pages = 0
    for k in range(0, len(rowimgs), per):
        page = os.path.join(sdir, "page%03d.jpg" % (k // per + 1))
        subprocess.run(["convert"] + rowimgs[k:k + per] + ["-append", "-quality", "82", page], check=True)
        pages += 1
    print(len(rowimgs), "presets on", pages, "pages in", sdir)


# ---- ranking ---------------------------------------------------------------------------------------

def cmd_rank(mpath, rpath, dst):
    rows = [r for r in read_tsv(mpath)]
    ratings = {}
    for line in open(rpath):
        if line.startswith("#") or not line.strip():
            continue
        f = line.rstrip("\n").split("\t")
        ratings[f[0]] = int(f[1])
    gated = [r for r in rows if not r["gate"]]
    order = sorted(gated, key=lambda r: float(r["metric"]))
    pct = {r["id"]: (k / max(1, len(order) - 1)) for k, r in enumerate(order)}
    out = []
    for r in rows:
        if r["gate"]:
            out.append((r["id"], r["gate"], float(r.get("metric") or 0), "", "", -1.0))
            continue
        rt = ratings.get(r["id"])
        # addendum 2: only the rated (top 200 by metric) can be finalists
        rank = 0.6 * pct[r["id"]] + 0.4 * (rt - 1) / 4 if rt else -0.5 + 0.6 * pct[r["id"]]
        out.append((r["id"], "", float(r["metric"]), pct[r["id"]], rt or "", rank))
    out.sort(key=lambda x: -x[5])
    with open(dst, "w") as o:
        o.write("rank\tid\tgate\tmetric\tmetric_pct\trating\trank_score\n")
        for k, (pid, gate, m, p, rt, rank) in enumerate(out):
            o.write(f"{k + 1}\t{pid}\t{gate}\t{m:.4f}\t{p if p == '' else '%.4f' % p}\t{rt}\t{rank:.4f}\n")
    missing = [r["id"] for r in gated if r["id"] not in ratings]
    print(len(out), "ranked;", len(gated), "passed the gates;", len(missing), "without a rating")


if __name__ == "__main__":
    a = sys.argv[1:]
    if not a:
        print(__doc__)
        sys.exit(2)
    if a[0] == "onsets":
        cmd_onsets(a[1])
    elif a[0] == "lit":
        cmd_lit(a[1], a[2], a[3])
    elif a[0] == "metrics":
        cmd_metrics(a[1], a[2], a[3])
    elif a[0] == "sheets":
        cmd_sheets(a[1], a[2], a[3], int(a[4]) if len(a) > 4 else 6)
    elif a[0] == "rank":
        cmd_rank(a[1], a[2], a[3])
    else:
        print(__doc__)
        sys.exit(2)
