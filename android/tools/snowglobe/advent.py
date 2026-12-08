#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG7): choose a plate's Advent windows from its published light groups.

    sgvenv/bin/python -I advent.py PLATE_ID [--count 24] [--sheet OUT.jpg]

plate.py's first pick took any mid-sized group, so bulbs of the string lights were among them (a closed one looks
like a dead bulb). A window is a group whose light source (the very bright pixels, far brighter lit than unlit) is a
filled, upright rectangle of a window's size: not a dot, not a line of bulbs, not a lamp's round glow. Picks
up to [count] of them spread along the street and writes them (each window its light groups, shuffled: the order
they open, Dec 1 -> 24) into build/<PLATE_ID>.json "advent", and with --sheet draws the picked ones on the lit plate to look at.
"""
import argparse
import json
import os

import cv2
import numpy as np
from PIL import Image

BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"


def srgb_lum(a):
    return a[..., 0] * 0.3 + a[..., 1] * 0.5 + a[..., 2] * 0.2


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--count", type=int, default=24)
    ap.add_argument("--sheet", default="")
    a = ap.parse_args()
    d = os.path.join(BUILD, a.plate)
    ids = np.asarray(Image.open(os.path.join(d, "ids.png")).convert("RGB"))[..., 0]  # red: the groups (green: snowmask.py)
    h, w = ids.shape
    lit = np.asarray(Image.open(os.path.join(d, "lights.webp")).convert("RGB").resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    col = np.asarray(Image.open(os.path.join(d, "color.webp")).convert("RGB").resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    ll = srgb_lum(lit)
    # The same test the wall's shader makes for a pane.
    src = (ll > 0.60) & (ll - srgb_lum(col) > 0.30)
    # A window: its panes joined across the glazing bars, a filled upright rectangle of a window's size.
    joined = cv2.morphologyEx(src.astype(np.uint8), cv2.MORPH_CLOSE, np.ones((15, 15), np.uint8))
    n, lab, st, cen = cv2.connectedComponentsWithStats(joined, connectivity=8)
    # Where each group's sources are (a group closed must be this window's only).
    gbox = {}
    ys, xs = np.nonzero(src)
    gs = ids[ys, xs]
    for g in np.unique(gs):
        if g == 0:
            continue
        sel = gs == g
        gbox[int(g)] = (xs[sel].min(), ys[sel].min(), xs[sel].max(), ys[sel].max())
    cand = []
    for k in range(1, n):
        x, y, bw, bh, area = st[k]
        fill = area / float(bw * bh)
        if not (14 <= bw <= 160 and 20 <= bh <= 200 and 0.6 <= bh / bw <= 5.0 and fill > 0.45 and area > 1000):
            continue
        inside = (lab == k) & src
        groups = sorted(int(g) for g in np.unique(ids[inside]) if g != 0)
        if not groups:
            continue
        ok = all(gbox[g][0] >= x - 4 and gbox[g][1] >= y - 4 and gbox[g][2] <= x + bw + 4 and gbox[g][3] <= y + bh + 4 for g in groups)
        if not ok:
            continue  # a group shared with a lamp or another window: closing it would close them too
        warm = lit[inside]
        if warm[:, 0].mean() < warm[:, 2].mean():
            continue
        cand.append({"groups": groups, "x": (x + bw / 2) / w, "y": (y + bh / 2) / h, "box": (int(x), int(y), int(bw), int(bh)), "area": int(area)})
    # The parts of one window (a sash above a sash, panes either side of a bar) are one window.
    merged = True
    while merged:
        merged = False
        for i in range(len(cand)):
            for j in range(i + 1, len(cand)):
                (x1, y1, w1, h1), (x2, y2, w2, h2) = cand[i]["box"], cand[j]["box"]
                ox = min(x1 + w1, x2 + w2) - max(x1, x2)
                gy = max(y1, y2) - min(y1 + h1, y2 + h2)
                gx = max(x1, x2) - min(x1 + w1, x2 + w2)
                if (ox > 0.4 * min(w1, w2) and gy < 40) or (gx < 22 and gy < 0 and abs(h1 - h2) < 0.5 * max(h1, h2)):
                    bx, by = min(x1, x2), min(y1, y2)
                    box = (bx, by, max(x1 + w1, x2 + w2) - bx, max(y1 + h1, y2 + h2) - by)
                    cand[i] = {"groups": sorted(set(cand[i]["groups"]) | set(cand[j]["groups"])), "x": (box[0] + box[2] / 2) / w,
                               "y": (box[1] + box[3] / 2) / h, "box": box, "area": cand[i]["area"] + cand[j]["area"]}
                    del cand[j]
                    merged = True
                    break
            if merged:
                break
    cand.sort(key=lambda c: c["x"])
    print(f"{a.plate}: {len(cand)} lit windows ({int(ids.max())} light groups)")
    if len(cand) > a.count:
        idx = np.round(np.linspace(0, len(cand) - 1, a.count)).astype(int)
        pick = [cand[i] for i in idx]
    else:
        pick = cand
    order = list(range(len(pick)))
    np.random.default_rng(1224).shuffle(order)
    meta_p = os.path.join(BUILD, a.plate + ".json")
    meta = json.load(open(meta_p))
    # One entry a window (its light groups), in the order they open; fewer windows than days: they open spread
    # over the 24 days.
    meta["advent"] = [pick[i]["groups"] for i in order]
    json.dump(meta, open(meta_p, "w"), indent=1)
    print("advent:", meta["advent"])
    if a.sheet:
        im = (np.clip(lit, 0, 1) * 255).astype(np.uint8).copy()
        for i, c in enumerate(pick):
            x, y, bw, bh = c["box"]
            cv2.rectangle(im, (x - 2, y - 2), (x + bw + 2, y + bh + 2), (0, 255, 255), 2)
            cv2.putText(im, str(order.index(i) + 1), (x, y - 4), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 255, 255), 2)
        Image.fromarray(im).save(a.sheet, quality=88)


if __name__ == "__main__":
    main()
