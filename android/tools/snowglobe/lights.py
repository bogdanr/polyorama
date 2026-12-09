#!/usr/bin/env python3
"""Snow Globe: a plate's string lights and tree lights as light sources the wall draws itself (owner 2026-12-08:
"very bad artefacts from the colors ... the lights decorating the tree when they are multicolor look very bad, when
they are a single color they don't animate at all"). Replaces bulbs.py, which changed the painted pixels under a
half-size mask (blobs over needles and baubles, bulbs already white that could not get brighter).

    sgvenv/bin/python -I lights.py PLATE_ID [--sheet OUT.jpg]

Reads the plate's lights-on photograph (kept as SRC/<plate>-lights.webp the first time; the pack's lights.webp is
replaced) and its lights-off one, and writes into the full pack:

  lights.webp   the lights-on photograph WITHOUT the bulbs and without the light they throw (windows, lamps stay)
  glow.webp     the light the bulbs throw on needles, walls and snow (half size, added by the wall x the bulbs' own
                colour and brightness now, so red bulbs light the needles red and a dark string lights nothing)
  bulbs.bin     every bulb: "SGB3", count (u32), then 12 float32 each (the last four: its colour r, g, b and its
                brightness among its string's): u, v (0..1 of the plate), r (plate widths),
                kind (0 a string's, 1 a tree's), a, b, c, seed (0..1)
                  string: a = its place along its string (0, 1, 2 ...), b = the string's number, c = how far
                          along it (0 one end .. 1 the other)
                  tree:   a = how far down the tree (0 the top .. 1 the bottom), b = its angle round the trunk as
                          seen (-1 the left edge .. 1 the right edge), c = 0

and "bulbs": N and "glow": [the boxes glow.webp has anything in] in the plate's JSON. A bulb is a small point of light the lit photograph adds, warm, not in a window
(the plate's `windows` boxes), and where a vision model sees a lit Christmas tree or a string of bulbs ("lightzones"
in the plate's JSON, asked once, --ask asks again; the call is imagegen.py's, as windows.py): thresholds and shapes
alone also took floodlit walls, lamplit snow and far windows. Any other bright dot is left as painted.
"""
import argparse
import json
import os
import base64
import io
import shutil
import struct
import sys

import cv2
import numpy as np
from PIL import Image

Image.MAX_IMAGE_PIXELS = None
BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"
SRC = "/mnt/nvme0n1p6/hy300/snowglobe/src/lights"
MIN_CHAIN = 4
TREE_MIN = 40  # bulbs in a tree's box that make it a lit tree
PROMPT = """This is a photograph of a snowy Transylvanian village at night, decorated for Christmas. Find the
decorative electric lights made of many small bulbs:
1. "trees": every Christmas tree (or fir, bush, wreath or garland of greenery) that is covered in small lit bulbs.
   One box each, tight round the lit part.
2. "strings": every string of light bulbs: festoon lights hung across a street or between posts, fairy lights along
   a roof edge, a gable, an eave, a fence, a porch or round a door or window frame. For each one, a polyline that
   follows the string from one end to the other through its bulbs: 2 to 12 points, more where it sags or bends.
Do NOT include: street lamps and lanterns, lit windows, shop displays, floodlit walls or towers, the star on top of a
tree, reflections on ice or snow, the Moon and stars.
Answer only JSON: {"trees": [{"box_2d": [ymin, xmin, ymax, xmax]}], "strings": [{"points": [[y, x], ...]}]} with
coordinates 0..1000 of this image."""


def lum(a):
    return a[..., 0] * 0.3 + a[..., 1] * 0.5 + a[..., 2] * 0.2


def ell(k):
    return cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (k, k))


def zones(full, model):
    """The lit trees' boxes and the strings' polylines, in plate uv: the photograph in three overlapping tiles."""
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import imagegen
    W, H = full.size
    trees, strings = [], []
    tw = int(W / 2.2)
    for i in range(3):
        x0 = int(i * (W - tw) / 2)
        tile = full.crop((x0, 0, x0 + tw, H))
        small = tile.resize((min(2400, tw), int(H * min(2400, tw) / tw)), Image.LANCZOS)
        buf = io.BytesIO()
        small.save(buf, "JPEG", quality=90)
        body = {"contents": [{"parts": [{"text": PROMPT}, {"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(buf.getvalue()).decode()}}]}],
                "generationConfig": {"responseMimeType": "application/json", "temperature": 0.1}}
        ans = None
        for attempt in range(4):  # now and then the answer is cut short or not JSON
            dd = imagegen.call(f"/models/{model}:generateContent", body, timeout=300)
            try:
                ans = json.loads("".join(p.get("text", "") for p in dd["candidates"][0]["content"]["parts"]))
                if isinstance(ans, dict):
                    break
            except (ValueError, KeyError, IndexError) as e:
                print(f"  tile {i}: answer not read ({e}), asking again")
        if not isinstance(ans, dict):
            raise SystemExit(f"tile {i}: no usable answer")
        fx = lambda x: round((x0 + x / 1000 * tw) / W, 5)
        for e in ans.get("trees", []):
            b = e.get("box_2d", [])
            if len(b) == 4:
                trees.append([fx(b[1]), round(b[0] / 1000, 5), fx(b[3]), round(b[2] / 1000, 5)])
        for e in ans.get("strings", []):
            pts = [[fx(q[1]), round(q[0] / 1000, 5)] for q in e.get("points", []) if len(q) == 2]
            if len(pts) >= 2:
                strings.append(pts)
        print(f"  tile {i}: {len(trees)} trees, {len(strings)} strings so far")
    return {"trees": trees, "strings": strings}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--sheet", default="")
    ap.add_argument("--ask", action="store_true")
    ap.add_argument("--model", default="gemini-3.1-pro-preview")
    a = ap.parse_args()
    d = os.path.join(BUILD, a.plate)
    os.makedirs(SRC, exist_ok=True)
    src = os.path.join(SRC, a.plate + "-lights.webp")
    if not os.path.exists(src):
        shutil.copy2(os.path.join(d, "lights.webp"), src)
    meta = json.load(open(os.path.join(BUILD, a.plate + ".json")))
    litI = Image.open(src)
    alpha = np.asarray(litI.split()[3]) if litI.mode == "RGBA" else None
    if a.ask or "lightzones" not in meta:
        meta["lightzones"] = zones(litI.convert("RGB"), a.model)
        json.dump(meta, open(os.path.join(BUILD, a.plate + ".json"), "w"))
    Z = meta["lightzones"]
    lit = np.asarray(litI.convert("RGB")).astype(np.float32) / 255
    col = np.asarray(Image.open(os.path.join(d, "color.webp")).convert("RGB")).astype(np.float32) / 255
    H, W = lit.shape[:2]
    ll = lum(lit)
    add = np.maximum(ll - lum(col), 0)
    warm = lit[..., 0] > lit[..., 2] + 0.04

    # Not in a window: the vision model's boxes (windows.py), a little wider.
    nowin = np.ones((H, W), bool)
    for wd in meta.get("windows", []):
        u0, v0, u1, v1 = wd["b"]
        mx, my = 0.15 * (u1 - u0) * W + 4, 0.08 * (v1 - v0) * H + 4
        nowin[max(0, int(v0 * H - my)):int(v1 * H + my), max(0, int(u0 * W - mx)):int(u1 * W + mx)] = False

    # Not in a paper lantern either (a lit ball far bigger than a bulb: the creases of its paper sparkle, and a bulb cut
    # out of it leaves a hole; New Year's plates, 2026-12-08): big round patches the lit photograph adds.
    lm = cv2.morphologyEx((add > 0.22).astype(np.uint8), cv2.MORPH_OPEN, ell(15))
    n, lab, st, _ = cv2.connectedComponentsWithStats(lm, connectivity=8)
    lantern = np.zeros((H, W), np.uint8)
    for k in range(1, n):
        x, y, bw, bh, area = st[k]
        if 2800 <= area <= 500000 and max(bw, bh) <= 1.6 * min(bw, bh) and area > 0.6 * bw * bh:
            cv2.ellipse(lantern, (int(x + bw / 2), int(y + bh / 2)), (int(bw * 0.62) + 6, int(bh * 0.62) + 6), 0, 0, 360, 1, -1)
    # And one that touches a lit gable or another lantern (no round patch of its own): its core, the part of the added
    # light more than 20 px from the patch's edge, is still a compact round blob (a lit wall's is wide and ragged).
    thick = (cv2.distanceTransform(lm, cv2.DIST_L2, 3) > 20).astype(np.uint8)
    n, lab, st, _ = cv2.connectedComponentsWithStats(thick, connectivity=8)
    for k in range(1, n):
        x, y, bw, bh, area = st[k]
        if 60 <= area and max(bw, bh) <= 420 and max(bw, bh) <= 1.7 * min(bw, bh) + 6 and area > 0.6 * bw * bh:
            cv2.ellipse(lantern, (int(x + bw / 2), int(y + bh / 2)), (int(bw / 2) + 34, int(bh / 2) + 34), 0, 0, 360, 1, -1)
    nowin &= lantern == 0
    print(f"  {int(cv2.connectedComponents(lantern)[0] - 1)} lantern(s)")

    # --- Candidates ------------------------------------------------------------------------------------------------
    # Big bulbs (a near string's): a blown-out round core.
    core = ((ll > 0.80) & (add > 0.45) & warm).astype(np.uint8)
    n, lab, st, cen = cv2.connectedComponentsWithStats(core, connectivity=8)
    around = cv2.blur(ll, (61, 61))
    cand = []  # x, y, r
    big = np.zeros((H, W), np.uint8)
    for k in range(1, n):
        x, y, bw, bh, area = st[k]
        if 30 <= area <= 2600 and max(bw, bh) <= 1.7 * min(bw, bh) + 2 and area > 0.55 * bw * bh:
            cx, cy = float(cen[k][0]), float(cen[k][1])
            if ll[int(cy), int(cx)] - around[int(cy), int(cx)] > 0.30 and nowin[int(cy), int(cx)]:
                r = float(np.sqrt(area / np.pi))
                cand.append((cx, cy, r))
                cv2.circle(big, (int(cx), int(cy)), int(r * 2.5 + 4), 1, -1)
    nbig = len(cand)
    # Small bulbs (a tree's, a far string's, a gable's outline): points the lit photograph adds, a few pixels across.
    # In linear light (a bulb is many times brighter than lamplit snow's sparkle, which sRGB hides), and not on
    # lying snow (snowmask.py's green) unless it is far brighter than snow gets.
    addL = np.maximum(lum(lit ** 2.2) - lum(col ** 2.2), 0)
    th = addL - cv2.morphologyEx(addL, cv2.MORPH_OPEN, ell(9))
    ths = cv2.GaussianBlur(th, (0, 0), 1.5)
    del addL, th
    snow = np.asarray(Image.open(os.path.join(d, "ids.png")).convert("RGB"))[..., 1]
    snow = cv2.resize(snow, (W, H), interpolation=cv2.INTER_NEAREST) > 100
    peak = (ths > np.where(snow, 0.22, 0.06)) & (ths == cv2.dilate(ths, np.ones((13, 13), np.uint8))) & warm & nowin & (big == 0) & (ll > 0.6)
    ys, xs = np.nonzero(peak)
    cand += [(float(x), float(y), 2.6) for x, y in zip(xs, ys)]
    P = np.array(cand, np.float32).reshape(-1, 3)
    N = len(P)
    print(f"  {nbig} big + {N - nbig} small candidates")

    # --- Trees: the bulbs in a lit tree's box ----------------------------------------------------------------------------
    kind = np.full(N, -1, np.int32)
    pa = np.zeros(N, np.float32)
    pb = np.zeros(N, np.float32)
    pc = np.zeros(N, np.float32)
    treeMask = np.zeros((H, W), np.float32)
    trees = 0
    for u0, v0, u1, v1 in Z["trees"]:
        bw, bh = (u1 - u0) * W, (v1 - v0) * H
        inb = (P[:, 0] > u0 * W - 0.06 * bw) & (P[:, 0] < u1 * W + 0.06 * bw) & (P[:, 1] > v0 * H - 0.03 * bh) & (P[:, 1] < v1 * H + 0.03 * bh) & (kind < 0)
        idx = np.nonzero(inb)[0]
        if len(idx) < TREE_MIN:
            continue
        x, y = P[idx, 0], P[idx, 1]
        top, bot = np.percentile(y, 0.5), np.percentile(y, 99.5)
        # The trunk: the cloud's middle; its half width at each height from the bulbs' spread there.
        t = np.clip((y - top) / max(bot - top, 1), 0, 1)
        cx = float(np.median(x))
        hw = np.zeros(11, np.float32)
        for i in range(11):
            sel = np.abs(t - i / 10) < 0.08
            hw[i] = np.percentile(np.abs(x[sel] - cx), 97) if sel.sum() > 5 else 0
        hw = np.maximum.accumulate(np.maximum(hw, 6))  # a fir: wider further down
        half = np.interp(t, np.linspace(0, 1, 11), hw)
        kind[idx] = 1
        pa[idx] = t
        pb[idx] = np.clip((x - cx) / np.maximum(half, 1), -1, 1)
        # The tree itself: where its bulbs are thick, inside the box.
        S = 8
        dens = np.zeros((H // S + 1, W // S + 1), np.float32)
        np.add.at(dens, ((y / S).astype(int), (x / S).astype(int)), 1)
        sg = max(4.0, 0.035 * bw / S)
        dens = cv2.GaussianBlur(dens, (0, 0), sg) * (2 * np.pi * sg * sg)
        m = cv2.resize((dens > 2.5).astype(np.float32), (W, H), interpolation=cv2.INTER_LINEAR)
        treeMask = np.maximum(treeMask, m)
        trees += 1
        print(f"  tree: {len(idx)} bulbs, x {cx:.0f}, y {top:.0f}..{bot:.0f}")
    treeMask = np.clip(cv2.GaussianBlur(treeMask, (0, 0), 12) * 1.6 - 0.2, 0, 1)

    # --- Strings: the bulbs along a string's line ------------------------------------------------------------------------
    chains = 0
    best = np.full(N, 1e9, np.float32)
    bestC = np.full(N, -1, np.int32)
    bestS = np.zeros(N, np.float32)
    for c, pts in enumerate(Z["strings"]):
        L = np.array(pts, np.float32) * [W, H]
        s0 = 0.0
        for q0, q1 in zip(L[:-1], L[1:]):
            v = q1 - q0
            ln = float(np.hypot(*v)) + 1e-6
            t = np.clip(((P[:, 0] - q0[0]) * v[0] + (P[:, 1] - q0[1]) * v[1]) / (ln * ln), 0, 1)
            dd = np.hypot(P[:, 0] - (q0[0] + t * v[0]), P[:, 1] - (q0[1] + t * v[1]))
            better = dd < best
            best[better] = dd[better]; bestC[better] = c; bestS[better] = s0 + t[better] * ln
            s0 += ln
    # The model's line is a sketch: a bulb within a little of it (more for a big near bulb), not a tree's.
    onl = (kind < 0) & (best < np.maximum(0.006 * W, 5 * P[:, 2]) + 0.004 * H)
    for c in range(len(Z["strings"])):
        idx = np.nonzero(onl & (bestC == c))[0]
        if len(idx) < MIN_CHAIN:
            continue
        kind[idx] = 0
        pa[idx] = np.argsort(np.argsort(bestS[idx])).astype(np.float32)
        pb[idx] = chains
        pc[idx] = pa[idx] / max(len(idx) - 1, 1)
        chains += 1
    keep = np.nonzero(kind >= 0)[0]
    print(f"{a.plate}: {len(keep)} bulbs ({int((kind == 1).sum())} on {trees} tree(s), {int((kind == 0).sum())} on {chains} string(s)); "
          f"{N - len(keep)} lone points left as painted")

    # --- The photograph without them -----------------------------------------------------------------------------------
    # Where a bulb was: the photograph opened wide enough to lose it (its core and its flare), blended in softly.
    out = lit.copy()
    sizes = [(0, 3.2, 11), (3.2, 7, 25), (7, 14, 49), (14, 99, 97)]
    for lo, hi, k in sizes:
        sel = keep[(P[keep, 2] >= lo) & (P[keep, 2] < hi)]
        m = np.zeros((H, W), np.float32)
        if lo == 0:
            m = np.maximum(m, (treeMask > 0.3).astype(np.float32))  # every point of light on a tree, found or not
        for i in sel:
            cv2.circle(m, (int(P[i, 0]), int(P[i, 1])), int(max(6, P[i, 2] * 2.6)), 1.0, -1)
        if m.max() == 0:
            continue
        m = cv2.GaussianBlur(m, (0, 0), 1.5 if lo == 0 else 2.5)[..., None]
        opened = cv2.morphologyEx(out, cv2.MORPH_OPEN, ell(k))
        if k > 11:
            opened = cv2.GaussianBlur(opened, (0, 0), k / 8)
        out = out * (1 - m) + np.minimum(opened, out) * m
    # The light they throw: what the lit photograph adds near them (all of it on a tree and the snow under it).
    near = np.zeros((H // 2, W // 2), np.float32)
    for i in keep[kind[keep] == 0]:
        cv2.circle(near, (int(P[i, 0] / 2), int(P[i, 1] / 2)), int(max(4, P[i, 2] * 1.6)), 1.0, -1)
    rs = float(np.median(P[keep[kind[keep] == 0], 2])) if (kind == 0).any() else 3.0
    near = np.clip(cv2.GaussianBlur(near, (0, 0), max(5.0, rs * 2.2)) * 1.5, 0, 1)
    M = np.maximum(cv2.resize(near, (W, H), interpolation=cv2.INTER_LINEAR), np.clip(cv2.GaussianBlur(treeMask, (0, 0), 45) * 1.5, 0, 1))
    M = np.where(treeMask > 0.5, 1.0, M).astype(np.float32)
    if trees:
        # The pool of light a tree lays on the snow round its foot: the warm light on the ground near it, less
        # and less of it further away (no edge anywhere: what is left far off stays with the lamps).
        S = 4
        sm = lambda x: cv2.resize(x, (W // S, H // S), interpolation=cv2.INTER_AREA)
        addS = sm(np.maximum(out - col, 0))
        tm = (sm(treeMask) > 0.5).astype(np.uint8)
        warmS = np.clip((lum(addS) - 0.04) / 0.08, 0, 1) * (addS[..., 0] > addS[..., 2] * 1.5 + 0.02)
        ys_, xs_ = np.nonzero(tm)
        reach = 0.7 * (xs_.max() - xs_.min() + 1)
        dist = cv2.distanceTransform(1 - tm, cv2.DIST_L2, 5)
        fall = np.clip(1 - dist / reach, 0, 1)
        fall = fall * fall * (3 - 2 * fall)
        # The ground: from a little above the tree's foot down (the houses behind stand higher on the picture).
        foot = ys_.max() - 0.07 * (ys_.max() - ys_.min())
        ground = np.clip((np.arange(H // S, dtype=np.float32)[:, None] - foot) / (0.02 * H / S) + 0.5, 0, 1)
        pool = cv2.GaussianBlur((warmS * fall * ground).astype(np.float32), (0, 0), 4)
        M = np.maximum(M, cv2.resize(pool, (W, H), interpolation=cv2.INTER_LINEAR))
    M = cv2.GaussianBlur(M, (0, 0), 3)[..., None]
    glow = np.maximum(out - col, 0) * M
    base = out - glow
    del out

    # --- Write ---------------------------------------------------------------------------------------------------------
    b8 = (np.clip(base, 0, 1) * 255 + 0.5).astype(np.uint8)
    im = Image.fromarray(np.dstack([b8, alpha]) if alpha is not None else b8, "RGBA" if alpha is not None else "RGB")
    im.save(os.path.join(d, "lights.webp"), quality=90, method=6)
    g8 = (np.clip(cv2.resize(glow, (W // 2, H // 2), interpolation=cv2.INTER_AREA), 0, 1) * 255 + 0.5).astype(np.uint8)
    Image.fromarray(g8, "RGB").save(os.path.join(d, "glow.webp"), quality=88, method=6)
    rng = np.random.default_rng(2512)
    # Each bulb's own colour and brightness, as photographed (owner 2026-12-08: "the light decorations don't look
    # realistic": every bulb the same made-up colour and strength was a field of confetti). Its colour from the ring
    # round its blown-out core; its brightness among its own string's or tree's.
    linadd = np.maximum(lit ** 2.2 - col ** 2.2, 0)
    cols = np.zeros((len(keep), 3), np.float32)
    peak = np.zeros(len(keep), np.float32)
    for j, i in enumerate(keep):
        x, y, r = int(P[i, 0]), int(P[i, 1]), max(2.0, float(P[i, 2]))
        R = int(r * 2.6 + 2)
        x0, x1, y0, y1 = max(0, x - R), min(W, x + R + 1), max(0, y - R), min(H, y + R + 1)
        patch = linadd[y0:y1, x0:x1]
        yy, xx = np.mgrid[y0:y1, x0:x1]
        d2 = (xx - x) ** 2 + (yy - y) ** 2
        ring = (d2 <= R * R) & (patch.max(axis=2) < 0.85)   # not the core, where every colour is white
        c = patch[ring].mean(axis=0) if ring.sum() >= 4 else patch.reshape(-1, 3).mean(axis=0)
        cols[j] = c
        peak[j] = float(np.percentile(lum(patch[d2 <= max(4, (r * 1.3) ** 2)]), 90)) if (d2 <= max(4, (r * 1.3) ** 2)).any() else 0.0
    del linadd
    cols = cols / np.maximum(cols.max(axis=1, keepdims=True), 1e-4)
    # A point of light's colour reads paler in a photograph than the lamp is (its core is blown out): a little more of it.
    cols = cols ** 1.5
    cols = cols / np.maximum(cols.max(axis=1, keepdims=True), 1e-4)
    grey = cols.max(axis=1) - cols.min(axis=1) < 0.05
    cols[grey] = [1.0, 0.86, 0.66]   # no colour found (a lone blown-out point): a warm white
    gid = np.where(kind[keep] == 1, -1, bestC[keep])
    rel = np.ones(len(keep), np.float32)
    for g in np.unique(gid):
        sel = gid == g
        med = float(np.median(peak[sel])) if sel.any() else 0.0
        if med > 1e-4:
            rel[sel] = np.clip((peak[sel] / med) ** 0.6, 0.45, 1.35)
    rec = np.zeros((len(keep), 12), np.float32)
    rec[:, 8:11] = cols
    rec[:, 11] = rel
    rec[:, 0] = P[keep, 0] / W
    rec[:, 1] = P[keep, 1] / H
    rec[:, 2] = P[keep, 2] / W
    rec[:, 3] = kind[keep]
    rec[:, 4] = pa[keep]
    rec[:, 5] = pb[keep]
    rec[:, 6] = pc[keep]
    rec[:, 7] = rng.random(len(keep))
    with open(os.path.join(d, "bulbs.bin"), "wb") as f:
        f.write(b"SGB3" + struct.pack("<I", len(keep)) + rec.astype("<f4").tobytes())
    meta["bulbs"] = int(len(keep))
    # Where the glow has anything: a few boxes (the wall adds the glow only inside them, not over the whole picture).
    S = 8
    gm = (lum(cv2.resize(glow, (W // S, H // S), interpolation=cv2.INTER_AREA)) > 0.004).astype(np.uint8)
    grow = 3
    while True:
        gn, glab, gst, _ = cv2.connectedComponentsWithStats(cv2.dilate(gm, ell(2 * grow + 1)), connectivity=8)
        if gn - 1 <= 20:
            break
        grow += 3
    meta["glow"] = [[round(max(0, x * S) / W, 5), round(max(0, y * S) / H, 5), round(min(W, (x + bw) * S) / W, 5), round(min(H, (y + bh) * S) / H, 5)]
                    for x, y, bw, bh, _ in gst[1:]]
    print(f"  glow in {len(meta['glow'])} boxes, {sum((b[2] - b[0]) * (b[3] - b[1]) for b in meta['glow']) * 100:.1f} % of the plate")
    json.dump(meta, open(os.path.join(BUILD, a.plate + ".json"), "w"))
    if a.sheet:
        # What was found over the photograph (trees cyan, strings by string, lone points red), and the two layers.
        s = (lit * 255).astype(np.uint8).copy()
        for i in range(N):
            c = (255, 0, 0) if kind[i] < 0 else (0, 255, 255) if kind[i] == 1 else [(0, 255, 0), (255, 0, 255), (255, 255, 0), (80, 160, 255)][int(pb[i]) % 4]
            cv2.circle(s, (int(P[i, 0]), int(P[i, 1])), int(P[i, 2] * 1.6 + 4), c, 2)
        for u0, v0, u1, v1 in Z["trees"]:
            cv2.rectangle(s, (int(u0 * W), int(v0 * H)), (int(u1 * W), int(v1 * H)), (0, 255, 255), 5)
        for pts in Z["strings"]:
            cv2.polylines(s, [(np.array(pts) * [W, H]).astype(np.int32)], False, (255, 255, 255), 3)
        sc = 3000 / W
        rz = lambda x: cv2.resize(x, (3000, int(H * sc)), interpolation=cv2.INTER_AREA)
        sheet = np.vstack([rz(s), rz(b8), rz((np.clip(glow, 0, 1) * 255).astype(np.uint8))])
        Image.fromarray(sheet).save(a.sheet, quality=88)


if __name__ == "__main__":
    main()
