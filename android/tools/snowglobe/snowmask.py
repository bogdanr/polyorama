#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1): where a plate's snow lies, for the glints (owner 2026-12-08: "these white pixels
that glitter randomly everywhere are weird... maybe on snow but not everywhere on the buildings"; "glitter on snowy
roofs too").

    sgvenv/bin/python -I snowmask.py PLATE_ID [--sheet OUT.jpg]

Snow in the moonlit plate (color.webp) is blue-white; so is a white wall in moonlight, so colour alone won't do:
- the ground: snow whose depth grows towards the bottom of the picture (a surface facing up: the street, the square,
  the banks round the pond), and not the dark ice;
- the roofs: the brightest blue-white of the plate (snow on a roof faces the moon).
Written into ids.png's green channel (ids.png: red = the light group, nearest-sampled, lossless; a lossy image would
mix the channels), at its half size.
"""
import argparse
import os

import cv2
import numpy as np
from PIL import Image

BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--sheet", default="")
    a = ap.parse_args()
    d = os.path.join(BUILD, a.plate)
    ids = np.asarray(Image.open(os.path.join(d, "ids.png")).convert("RGB"))[..., 0]
    h, w = ids.shape
    dep = np.asarray(Image.open(os.path.join(d, "depth.webp")).convert("RGB").resize((w, h), Image.BILINEAR))[..., 0].astype(np.float32) / 255
    c = np.asarray(Image.open(os.path.join(d, "color.webp")).convert("RGBA").resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    rgb, alpha = c[..., :3], c[..., 3]
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    lum = rgb @ np.array([0.3, 0.5, 0.2], np.float32)
    snowy = np.clip((b - r - 0.04) / 0.06, 0, 1) * np.clip((b - 0.14) / 0.06, 0, 1) * np.clip((g - r + 0.02) / 0.05, 0, 1)
    # Facing up: the (relative, inverse) depth grows downwards. Smoothed well: the 8-bit depth steps in bands.
    ds = cv2.GaussianBlur(dep, (0, 0), 6)
    gy = cv2.Sobel(ds, cv2.CV_32F, 0, 1, ksize=5) / 32.0 * h
    ground = snowy * np.clip((gy - 3) / 4, 0, 1) * np.clip((lum - 0.13) / 0.05, 0, 1)
    roof = snowy * np.clip((lum - 0.33) / 0.08, 0, 1)
    m = np.maximum(ground, roof) * (alpha > 0.5)
    m = cv2.morphologyEx(m, cv2.MORPH_OPEN, np.ones((3, 3), np.uint8))
    m = cv2.GaussianBlur(m, (0, 0), 1.2)
    out = np.dstack([ids, (np.clip(m, 0, 1) * 255 + 0.5).astype(np.uint8), np.zeros_like(ids)])
    Image.fromarray(out, "RGB").save(os.path.join(d, "ids.png"), optimize=True)
    print(a.plate, f"{w}x{h}", f"snow {(m > 0.5).mean():.3f}")
    if a.sheet:
        vis = np.dstack([r * 0.6, np.maximum(g * 0.6, m * 0.9), b * 0.6])
        Image.fromarray((np.clip(vis, 0, 1) * 255).astype(np.uint8)).save(a.sheet, quality=85)


if __name__ == "__main__":
    main()
