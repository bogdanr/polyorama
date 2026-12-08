#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG7): a painted, cut-out figure (matte.py) as a one-frame sprite for the bucket.

    sgvenv/bin/python -I figure.py MATTE.png ID [--height 420] [--exposure 0.62] [--glow 0]

Crops to the figure, scales it to --height px, grades it into the plates' night (darker, a little colder, the warm
candle and lantern highlights kept) and finds up to --glow flames (bright spots as warm in red as in green) for the
wall's flickering halos. Anchored at the feet (the bottom middle). Writes build/sprites/<ID>/<ID>.webp and
build/sprites/<ID>.json (core GlobeCatalog.SpriteSheet).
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
    ap.add_argument("matte")
    ap.add_argument("id")
    ap.add_argument("--height", type=int, default=420)
    ap.add_argument("--exposure", type=float, default=0.62)
    ap.add_argument("--glow", type=int, default=0)
    ap.add_argument("--q", type=int, default=92)
    a = ap.parse_args()
    im = np.asarray(Image.open(a.matte).convert("RGBA")).astype(np.float32) / 255.0
    al = im[..., 3]
    ys, xs = np.where(al > 0.02)
    m = 6
    y0, y1 = max(0, ys.min() - m), min(im.shape[0], ys.max() + m + 1)
    x0, x1 = max(0, xs.min() - m), min(im.shape[1], xs.max() + m + 1)
    im = im[y0:y1, x0:x1]
    s = a.height / im.shape[0]
    w = max(8, int(round(im.shape[1] * s)))
    prem = im.copy(); prem[..., :3] *= prem[..., 3:4]
    prem = cv2.resize(prem, (w, a.height), interpolation=cv2.INTER_AREA)
    al = prem[..., 3:4]
    rgb = np.where(al > 1e-4, prem[..., :3] / np.maximum(al, 1e-4), 0)
    # Flames before the grade: as warm in green as in red, and bright.
    flames = []
    if a.glow:
        f = np.minimum(rgb[..., 0], rgb[..., 1]) - 0.4 * rgb[..., 2]
        f = cv2.GaussianBlur(f * (al[..., 0] > 0.8), (0, 0), max(1.5, a.height / 220))
        sep = a.height * 0.22
        for _ in range(a.glow):
            yy, xx = np.unravel_index(int(np.argmax(f)), f.shape)
            if f[yy, xx] < 0.30:
                break
            flames.append([round(xx / w, 4), round(yy / a.height, 4)])
            cv2.circle(f, (int(xx), int(yy)), int(sep), -1, -1)
    # Night: the exposure down, the shadows a touch cold; the hottest highlights (flames, lit faces) kept warm.
    lum = rgb @ np.array([0.3, 0.59, 0.11], np.float32)
    knee = np.clip((lum - 0.7) / 0.3, 0, 1)[..., None]
    night = rgb * a.exposure * np.array([0.92, 0.97, 1.08], np.float32)
    rgb = night * (1 - knee) + rgb * (0.85 * knee)
    out = np.dstack([np.clip(rgb, 0, 1), al[..., 0]])
    # Colour the transparent pixels from their neighbours (no dark fringe when the GPU filters the edge).
    o8 = (out * 255 + 0.5).astype(np.uint8)
    hole = (o8[..., 3] == 0).astype(np.uint8)
    o8[..., :3] = cv2.inpaint(np.ascontiguousarray(o8[..., :3]), hole, 3, cv2.INPAINT_TELEA)
    d = os.path.join(OUT, a.id)
    os.makedirs(d, exist_ok=True)
    path = os.path.join(d, a.id + ".webp")
    Image.fromarray(o8, "RGBA").save(path, quality=a.q, method=6)
    # The feet: the lowest opaque row, in the middle of what stands on it.
    rows = np.where((o8[..., 3] > 128).any(axis=1))[0]
    ay = (rows.max() + 1) / a.height
    entry = {"id": a.id, "pack": a.id, "file": a.id + ".webp", "frames": 1, "cols": 1, "fps": 0,
             "w": w, "h": a.height, "ax": 0.5, "ay": round(float(ay), 4)}
    if flames:
        entry["glow"] = flames
    with open(os.path.join(OUT, a.id + ".json"), "w") as f:
        json.dump(entry, f, indent=1)
    print(path, f"{os.path.getsize(path) / 1e3:.0f} kB", entry)


if __name__ == "__main__":
    main()
