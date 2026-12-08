#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG7): pack rendered frames into one sprite sheet for the bucket.

    sgvenv/bin/python -I sprite_sheet.py FRAMES_DIR ID [--cols 2] [--fps 24] [--ax 0.5] [--ay 0.5] [--credit TEXT]

Reads FRAMES_DIR/frame_*.png (RGBA, straight alpha) and writes /mnt/nvme0n1p6/hy300/snowglobe/build/sprites/<ID>/<ID>.webp
(the frames in rows of --cols) and sprites/<ID>.json (its catalog entry, core GlobeCatalog.SpriteSheet).
Fully transparent pixels get the colour of their neighbours (no dark fringe when the GPU filters the edges).
"""
import argparse
import glob
import json
import os

import cv2
import numpy as np
from PIL import Image

OUT = "/mnt/nvme0n1p6/hy300/snowglobe/build/sprites"


def bleed(rgba):
    """Colour the transparent pixels from the nearest opaque ones, keeping alpha."""
    a = rgba[..., 3]
    rgb = rgba[..., :3].copy()
    mask = (a == 0).astype(np.uint8)
    if mask.any() and not mask.all():
        rgb = cv2.inpaint(rgb, mask, 3, cv2.INPAINT_TELEA)
    return np.dstack([rgb, a])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("frames")
    ap.add_argument("id")
    ap.add_argument("--cols", type=int, default=2)
    ap.add_argument("--fps", type=float, default=24)
    ap.add_argument("--ax", type=float, default=0.5)
    ap.add_argument("--ay", type=float, default=0.5)
    ap.add_argument("--q", type=int, default=90)
    a = ap.parse_args()
    files = sorted(glob.glob(os.path.join(a.frames, "frame_*.png")))
    ims = [np.asarray(Image.open(f).convert("RGBA")) for f in files]
    h, w = ims[0].shape[:2]
    rows = (len(ims) + a.cols - 1) // a.cols
    sheet = np.zeros((rows * h, a.cols * w, 4), np.uint8)
    for i, im in enumerate(ims):
        r, c = divmod(i, a.cols)
        sheet[r * h:(r + 1) * h, c * w:(c + 1) * w] = bleed(im)
    d = os.path.join(OUT, a.id)
    os.makedirs(d, exist_ok=True)
    path = os.path.join(d, a.id + ".webp")
    Image.fromarray(sheet, "RGBA").save(path, quality=a.q, method=6)
    entry = {"id": a.id, "pack": a.id, "file": a.id + ".webp", "frames": len(ims), "cols": a.cols, "fps": a.fps,
             "w": w, "h": h, "ax": a.ax, "ay": a.ay}
    # Lights in the figure (a lantern), when the frames' meta.json names them.
    mp = os.path.join(a.frames, "meta.json")
    if os.path.exists(mp):
        g = json.load(open(mp)).get("glow")
        if g:
            entry["glow"] = g
    with open(os.path.join(OUT, a.id + ".json"), "w") as f:
        json.dump(entry, f, indent=1)
    print(path, f"{os.path.getsize(path) / 1e6:.2f} MB", entry)


if __name__ == "__main__":
    main()
