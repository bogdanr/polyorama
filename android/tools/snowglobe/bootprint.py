#!/usr/bin/env python3
"""Snow Globe: the boot print pressed into the floor's snow (owner 2026-12-08: content for the floor projectors).

    sgvenv/bin/python bootprint.py SRC.jpg

SRC is a photograph looking straight down at one right-boot print in smooth snow, toe up (prompts/bootprint.txt).
What the floor needs is not the photo but what the print does to the snow round it: per channel, the photo divided by
the flat snow's own level there (a smooth fit to the snow away from the print), so 1 = untouched snow, less = the
print's shadowed walls and bluish bottom, more = its lit wall and the crumbs on its rim. Away from the print it is
eased to exactly 1, so the sprite's rectangle never shows.

Written as build/sprites/bootprint/bootprint.webp (lossless, value / 2: the shader blends it as dst * src * 2) with its
sprite JSON, the toe pointing right (+x: the way the walker goes) and the print's middle at the middle.
"""
import json
import os
import sys

import numpy as np
from PIL import Image, ImageFilter

BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build/sprites"
LONG = 320  # pixels toe to heel in the sprite (a print is ~150 px on a 720p floor picture)


def main():
    src = sys.argv[1]
    img = Image.open(src).convert("RGB")
    a = np.asarray(img).astype(np.float64) / 255.0
    h, w, _ = a.shape
    lum = a.mean(axis=2)
    # Where the print is: what differs from a heavy blur of the picture (its walls, tread, rim).
    big = np.asarray(Image.fromarray((lum * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(w / 60))) / 255.0
    dev = np.abs(lum - big)
    devb = np.asarray(Image.fromarray(np.clip(dev * 255 * 6, 0, 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(w / 40))) / 255.0
    near = devb > 0.08
    ys, xs = np.nonzero(near)
    y0, y1, x0, x1 = ys.min(), ys.max(), xs.min(), xs.max()
    print("print box", x0, y0, x1, y1, "of", w, h)
    # The snow's own level: a smooth (quadratic) fit to the untouched snow, per channel.
    yy, xx = np.mgrid[0:h, 0:w]
    u = (xx / w - 0.5).ravel(); v = (yy / h - 0.5).ravel()
    basis = np.stack([np.ones_like(u), u, v, u * u, u * v, v * v], axis=1)
    free = (~near).ravel()
    flat = np.empty_like(a)
    for c in range(3):
        coef, *_ = np.linalg.lstsq(basis[free][::7], a[..., c].ravel()[free][::7], rcond=None)
        flat[..., c] = (basis @ coef).reshape(h, w)
    m = a / np.maximum(flat, 1e-3)
    # Eased to 1 away from the print: a soft mask round it, and an ellipse inside the crop as a guarantee.
    mask = np.asarray(Image.fromarray((near * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(w / 70))) / 255.0
    mask = np.clip(mask * 1.6, 0, 1)
    m = 1 + (m - 1) * mask[..., None]
    # Crop round the print with a margin, square to its middle.
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    hl = (y1 - y0) / 2 * 1.12; hw = (x1 - x0) / 2 * 1.25
    box = (int(cx - hw), int(cy - hl), int(cx + hw), int(cy + hl))
    crop = m[max(0, box[1]):box[3], max(0, box[0]):box[2]]
    ch, cw, _ = crop.shape
    ey, ex = np.mgrid[0:ch, 0:cw]
    r = np.sqrt(((ex + 0.5) / cw * 2 - 1) ** 2 + ((ey + 0.5) / ch * 2 - 1) ** 2)
    win = np.clip((1.0 - r) / 0.12, 0, 1)
    win = win * win * (3 - 2 * win)
    crop = 1 + (crop - 1) * win[..., None]
    out = Image.fromarray(np.clip(crop / 2 * 255 + 0.5, 0, 255).astype(np.uint8), "RGB")
    # Toe right.
    out = out.rotate(-90, expand=True)
    out = out.resize((LONG, round(LONG * out.height / out.width)), Image.LANCZOS)
    d = os.path.join(BUILD, "bootprint")
    os.makedirs(d, exist_ok=True)
    out.save(os.path.join(d, "bootprint.webp"), lossless=True, quality=100, method=6)
    meta = {"id": "bootprint", "pack": "bootprint", "file": "bootprint.webp", "frames": 1, "cols": 1, "fps": 0,
            "w": out.width, "h": out.height, "ax": 0.5, "ay": 0.5}
    with open(os.path.join(BUILD, "bootprint.json"), "w") as f:
        json.dump(meta, f, indent=1)
    v = np.asarray(out).astype(np.float64) / 127.5
    print("sprite", out.size, "min %.2f max %.2f edge %.3f" % (v.min(), v.max(), np.abs(np.concatenate([v[0], v[-1], v[:, 0], v[:, -1]]) - 1).max()))


if __name__ == "__main__":
    main()
