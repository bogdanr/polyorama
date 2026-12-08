#!/usr/bin/env python3
"""Snow Globe: find a plate's string-light bulbs, for the street's light installation (owner 2026-12-08: "street light
decorations: gentle but more interesting patterns, like a real light installation").

    sgvenv/bin/python -I bulbs.py PLATE_ID [--sheet OUT.jpg]

A bulb is a light source (very bright lit, far brighter lit than unlit: the same test as advent.py's panes) that is a
small round dot: not a window's pane, not a lamp's lantern. Each bulb and the glow round it (the pixels nearest to it,
within a few pixels) get a number 1..255 in ids.png's blue (red: the light groups, green: snowmask.py's snow), the
bulb's own random value: the wall's shader runs its patterns (waves along the street, a chase, twinkles, cascades,
and for the New Year, colours) on those pixels' light only. 0 = not a bulb.
"""
import argparse
import os

import cv2
import numpy as np
from PIL import Image

BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"
GLOW = 5  # half-size pixels round a bulb that are its own (its glow)
# Strings so dense their bulbs run together (the front's gable outlines): tried, but the tests that find them also
# take lit window edges and the snow by the lamps; off, those outlines glow steadily (as such outlines often do).
LINES = False


def srgb_lum(a):
    return a[..., 0] * 0.3 + a[..., 1] * 0.5 + a[..., 2] * 0.2


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--sheet", default="")
    a = ap.parse_args()
    d = os.path.join(BUILD, a.plate)
    idp = os.path.join(d, "ids.png")
    ids = np.asarray(Image.open(idp).convert("RGB")).copy()
    h, w = ids.shape[:2]
    lit = np.asarray(Image.open(os.path.join(d, "lights.webp")).convert("RGB").resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    col = np.asarray(Image.open(os.path.join(d, "color.webp")).convert("RGB").resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    ll = srgb_lum(lit)
    add = ll - srgb_lum(col)
    # A bulb is a point of light: a blown-out core, off in the unlit photo, warm (not the moon's snow), far brighter
    # than what is round it (a pane's or a lamp-lit wall's surroundings are bright too, a lit window frame is dim).
    warm = lit[..., 0] > lit[..., 2] + 0.05
    core = ((ll > 0.80) & (add > 0.45) & warm).astype(np.uint8)
    around = cv2.blur(ll, (25, 25))
    n, lab, st, cen = cv2.connectedComponentsWithStats(core, connectivity=8)
    keep = np.zeros(n, bool)
    line = np.zeros(n, bool)
    for k in range(1, n):
        x, y, bw, bh, area = st[k]
        if area <= 70 and bw <= 11 and bh <= 11 and max(bw, bh) <= 2.5 * min(bw, bh) + 1:
            cx, cy = int(cen[k][0]), int(cen[k][1])
            if ll[cy, cx] - around[cy, cx] > 0.35:
                keep[k] = True
        elif LINES and max(bw, bh) >= 12 and area <= 1500 and area <= 4.5 * max(bw, bh) and (area <= 0.4 * bw * bh or min(bw, bh) <= 6):
            # A string of small bulbs so close they run together (the gables' outlines): a thin bright line, standing
            # out from what is round it along its length. Cut in short pieces below, each a bulb.
            sel = lab[y:y + bh, x:x + bw] == k
            if float((ll[y:y + bh, x:x + bw] - around[y:y + bh, x:x + bw])[sel].mean()) > 0.3:
                keep[k] = True
                line[k] = True
    # Not in a window (the lace behind its panes has bright spots): a window's panes closed across their bars are a
    # filled, upright, window-sized block (advent.py's test, bigger: the shop window).
    # Two passes: bright panes, and the dimmer ones behind lace curtains.
    inwin = np.zeros(ll.shape, bool)
    for lo, lo_add in ((0.60, 0.30), (0.38, 0.18)):
        pane = ((ll > lo) & (add > lo_add)).astype(np.uint8)
        joined = cv2.morphologyEx(pane, cv2.MORPH_CLOSE, np.ones((15, 15), np.uint8))
        wn, wlab, wst, _ = cv2.connectedComponentsWithStats(joined, connectivity=8)
        win = np.zeros(wn, bool)
        for k in range(1, wn):
            x, y, bw, bh, area = wst[k]
            win[k] = 14 <= bw <= 420 and 20 <= bh <= 420 and bh >= 0.5 * bw and area > 1000 and area > 0.45 * bw * bh
        inwin |= cv2.dilate(win[wlab].astype(np.uint8), np.ones((7, 7), np.uint8)) > 0
    for k in range(1, n):
        if keep[k] and inwin[int(cen[k][1]), int(cen[k][0])]:
            keep[k] = False
    src = core
    # The lines cut in pieces of PIECE px (a grid), each piece its own bulb.
    PIECE = 6
    gy, gx = np.mgrid[0:ll.shape[0], 0:ll.shape[1]]
    piece = (gy // PIECE) * (ll.shape[1] // PIECE + 1) + gx // PIECE
    lines = line[lab] & (src > 0)
    lab2 = lab.astype(np.int64)
    lab2[lines] = n + piece[lines]
    _, lab2 = np.unique(lab2, return_inverse=True)
    lab2 = lab2.reshape(lab.shape)
    keep2 = np.zeros(lab2.max() + 1, bool)
    keep2[np.unique(lab2[(keep[lab] | lines) & (src > 0)])] = True
    keep2[lab2[lab == 0][:1]] = False  # the background's label
    lab, keep, n = lab2, keep2, lab2.max() + 1
    bulb = keep[lab] & (src > 0)
    nb = int(keep.sum())
    print(f"  {int(line.sum())} lines of bulbs")
    # Each bulb a random value 1..255; its glow: the pixels within GLOW of it, nearest bulb wins.
    rng = np.random.default_rng(2512)
    val = np.zeros(n, np.uint8)
    val[keep] = rng.integers(1, 256, nb, dtype=np.int32).astype(np.uint8)
    inv = (~bulb).astype(np.uint8)
    dist, labels = cv2.distanceTransformWithLabels(inv, cv2.DIST_L2, 5, labelType=cv2.DIST_LABEL_PIXEL)
    ys, xs = np.nonzero(bulb)
    lut = np.zeros(labels.max() + 1, np.int32)
    lut[labels[ys, xs]] = lab[ys, xs]
    near = lut[labels]
    blue = np.where(dist <= GLOW, val[near], 0).astype(np.uint8)
    ids[..., 2] = blue
    Image.fromarray(ids, "RGB").save(idp, optimize=True)
    print(f"{a.plate}: {nb} bulbs of {n - 1} sources; {int((blue > 0).sum())} px theirs")
    if a.sheet:
        im = (np.clip(lit, 0, 1) * 255).astype(np.uint8).copy()
        im[blue > 0] = (im[blue > 0] * 0.4 + np.array([0, 255, 255]) * 0.6).astype(np.uint8)
        Image.fromarray(im).save(a.sheet, quality=88)


if __name__ == "__main__":
    main()
