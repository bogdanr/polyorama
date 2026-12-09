#!/usr/bin/env python3
"""Snow Globe: fire as a flipbook of real flames (owner 2026-12-09, of two shaders in turn: "the fire is still bad").

    sgvenv/bin/python -I fire.py SHEET.jpg [SHEET.jpg ...] [--grid 4] [--cell 176] [--id fire]

Each SHEET is a grid x grid sheet of photographed flames on black (imagegen.py, prompts/fire-sheet.txt), the fire's
base at the bottom centre of every cell. The cells are cut (a border and any grid line left out), set on their base,
put in an order where each is as like the one before as can be (they are not a film: the wall cross-fades from one to the
next), and written as one sheet: alpha from the flame's own brightness (fire is light: where it is dim it is thin).
Writes build/sprites/<ID>/<ID>.webp and build/sprites/<ID>.json (frames, cols, fps; anchored at the base).
"""
import argparse
import json
import os

import cv2
import numpy as np
from PIL import Image

OUT = "/mnt/nvme0n1p6/hy300/snowglobe/build/sprites"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("sheets", nargs="+")
    ap.add_argument("--grid", type=int, default=4)
    ap.add_argument("--cell", type=int, default=176)
    ap.add_argument("--id", default="fire")
    a = ap.parse_args()
    C = a.cell
    frames = []
    for path in a.sheets:
        im = np.asarray(Image.open(path).convert("RGB")).astype(np.float32) / 255
        H, W = im.shape[:2]
        for r in range(a.grid):
            for c in range(a.grid):
                y0, y1, x0, x1 = r * H // a.grid, (r + 1) * H // a.grid, c * W // a.grid, (c + 1) * W // a.grid
                m = int(0.06 * (x1 - x0))   # the border: a grid line, the next cell's glow
                cell = im[y0 + m:y1 - m, x0 + m:x1 - m]
                lum = cell.max(axis=2)
                ys, xs = np.nonzero(lum > 0.25)
                if len(xs) < 200:
                    continue
                # Its base: the bottom of the bright mass, the middle of its lowest tenth.
                bot = int(np.percentile(ys, 99.5))
                low = xs[ys > bot - 0.1 * (bot - ys.min())]
                cx = int(np.median(low))
                # A square of the cell's size with the base at its bottom middle.
                S = cell.shape[0]
                canvas = np.zeros((S, S, 3), np.float32)
                dx = S // 2 - cx; dy = int(S * 0.97) - bot
                M = np.float32([[1, 0, dx], [0, 1, dy]])
                canvas = cv2.warpAffine(cell, M, (S, S), borderValue=0)
                frames.append(cv2.resize(canvas, (C, C), interpolation=cv2.INTER_AREA))
    n = len(frames)
    # An order where neighbours are alike (greedy, on small grey copies), so a cross-fade from one to the next reads as
    # one fire moving and not as two.
    small = np.stack([cv2.resize(f.max(axis=2), (24, 24), interpolation=cv2.INTER_AREA).ravel() for f in frames])
    d = ((small[:, None, :] - small[None, :, :]) ** 2).sum(axis=2)
    order = [0]
    left = set(range(1, n))
    while left:
        k = min(left, key=lambda j: d[order[-1], j])
        order.append(k); left.remove(k)
    frames = [frames[i] for i in order]
    cols = 8
    rows = (n + cols - 1) // cols
    sheet = np.zeros((rows * C, cols * C, 4), np.float32)
    for i, f in enumerate(frames):
        lum = f.max(axis=2)
        # Thin where dim, solid where bright; the black of the photograph gone; soft to the cell's edges.
        al = np.clip((lum - 0.04) / 0.5, 0, 1) ** 0.8
        yy, xx = np.mgrid[0:C, 0:C].astype(np.float32) / (C - 1)
        al *= np.clip(np.minimum(np.minimum(xx, 1 - xx), yy) / 0.06, 0, 1)
        al *= np.clip((1 - yy) / 0.16, 0, 1) ** 1.3   # its foot fades into the logs it stands in
        rgb = np.clip(f / np.maximum(lum, 1e-3)[..., None] * np.maximum(lum, al * 0.9)[..., None], 0, 1)
        r, c = divmod(i, cols)
        sheet[r * C:(r + 1) * C, c * C:(c + 1) * C, :3] = rgb
        sheet[r * C:(r + 1) * C, c * C:(c + 1) * C, 3] = al
    d_ = os.path.join(OUT, a.id)
    os.makedirs(d_, exist_ok=True)
    Image.fromarray((sheet * 255 + 0.5).astype(np.uint8), "RGBA").save(os.path.join(d_, a.id + ".webp"), quality=90, method=6)
    meta = {"id": a.id, "pack": a.id, "file": a.id + ".webp", "frames": n, "cols": cols, "fps": 9, "w": C, "h": C, "ax": 0.5, "ay": 0.97}
    json.dump(meta, open(os.path.join(OUT, a.id + ".json"), "w"), indent=1)
    print(f"{a.id}: {n} frames, sheet {cols * C}x{rows * C}, {os.path.getsize(os.path.join(d_, a.id + '.webp')) // 1024} kB")


if __name__ == "__main__":
    main()
