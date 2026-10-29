#!/usr/bin/env python3
"""Repaint small round spots of a shipped sprite (a slug's eye tips, say), keeping their shading.

    python3 paint_spots.py SPRITE.webp --spot X,Y,R [--spot X,Y,R ...] [--colour R,G,B]

X, Y, R are pixels in the sprite (the first frame of a strip). Inside each circle the colour
becomes --colour, lit by the pixel's own brightness, so a round bulb stays round; alpha is
untouched and the edge blends over 2 px. Rerun it after the species is rendered again.
"""
import argparse

import numpy as np
from PIL import Image

ap = argparse.ArgumentParser()
ap.add_argument("sprite")
ap.add_argument("--spot", action="append", required=True)
ap.add_argument("--colour", default="250,248,242")
ap.add_argument("--quality", type=int, default=82)
a = ap.parse_args()

im = Image.open(a.sprite).convert("RGBA")
px = np.asarray(im).astype(np.float32)
rgb, alpha = px[..., :3], px[..., 3:4]
colour = np.array([float(c) for c in a.colour.split(",")], np.float32)
ys, xs = np.mgrid[0:px.shape[0], 0:px.shape[1]].astype(np.float32)
for spot in a.spot:
    x, y, r = (float(v) for v in spot.split(","))
    w = np.clip((r - np.hypot(xs - x, ys - y)) / 2.0, 0.0, 1.0)[..., None]
    lum = (rgb @ np.array([0.2126, 0.7152, 0.0722], np.float32))[..., None]
    lit = lum / max(1.0, float(lum[w[..., 0] > 0].max(initial=1.0)))
    rgb = rgb * (1 - w) + colour * (0.72 + 0.28 * lit) * w
Image.fromarray(np.concatenate([np.clip(rgb, 0, 255), alpha], axis=2).astype(np.uint8), "RGBA").save(
    a.sprite, quality=a.quality, method=6)
print("painted", len(a.spot), "spot(s) in", a.sprite)
