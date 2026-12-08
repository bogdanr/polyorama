#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG7): cut a painted figure out of its flat background, for a sprite.

    sgvenv/bin/python -I matte.py IN.jpg OUT.png [--key 00B140] [--grow 0.01]

The paintings (imagegen.py) are asked for on a flat chroma-key green. The alpha is a colour-difference key against
that green (soft hair, beard and fur edges keep their partial cover), and the green is taken out of the edge colours
(despill, then un-mixed from the background). BiRefNet (models/matte/birefnet.onnx, rembg's export) gives a garbage
matte: anything farther than --grow (of the image's size) from what it sees as the subject is cleared, so stray
specks of the background never reach the sprite. --key none: BiRefNet's alpha alone (a painting on any background).
Writes straight-alpha RGBA.
"""
import argparse

import cv2
import numpy as np
import onnxruntime as ort
from PIL import Image

MODEL = "/mnt/nvme0n1p6/hy300/snowglobe/models/matte/birefnet.onnx"


def birefnet(rgb):
    """The subject's mask, 0..1, at the image's size."""
    h, w = rgb.shape[:2]
    x = cv2.resize(rgb, (1024, 1024), interpolation=cv2.INTER_AREA).astype(np.float32) / 255.0
    x = (x - np.array([0.485, 0.456, 0.406], np.float32)) / np.array([0.229, 0.224, 0.225], np.float32)
    x = x.transpose(2, 0, 1)[None]
    s = ort.InferenceSession(MODEL, providers=["CPUExecutionProvider"])
    y = s.run(None, {s.get_inputs()[0].name: x})[0][0, 0]
    y = 1 / (1 + np.exp(-y))
    return cv2.resize(y, (w, h), interpolation=cv2.INTER_LINEAR)


def key(rgb, bg):
    """Colour-difference key: 0 where the pixel is the background green, 1 where it has none of it."""
    f = rgb.astype(np.float32)
    bgf = np.array(bg, np.float32)
    spill = f[..., 1] - np.maximum(f[..., 0], f[..., 2])
    full = bgf[1] - max(bgf[0], bgf[2])
    a = 1 - np.clip((spill - 0.12 * full) / (0.80 * full), 0, 1)
    # Un-mix the background from the edge pixels, then despill what is left.
    am = np.maximum(a, 1e-3)[..., None]
    c = (f - (1 - am) * bgf) / am
    c = np.clip(c, 0, 255)
    c[..., 1] = np.minimum(c[..., 1], np.maximum(c[..., 0], c[..., 2]) * 1.02 + 2)
    return a, c


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src")
    ap.add_argument("out")
    ap.add_argument("--key", default="00B140")
    ap.add_argument("--grow", type=float, default=0.01)
    a = ap.parse_args()
    rgb = np.asarray(Image.open(a.src).convert("RGB"))
    h, w = rgb.shape[:2]
    m = birefnet(rgb)
    if a.key == "none":
        alpha, col = m, rgb.astype(np.float32)
    else:
        bg = tuple(int(a.key[i:i + 2], 16) for i in (0, 2, 4))
        # The real background colour: the median of the frame's border (paintings drift from the asked green).
        border = np.concatenate([rgb[:8].reshape(-1, 3), rgb[-8:].reshape(-1, 3), rgb[:, :8].reshape(-1, 3), rgb[:, -8:].reshape(-1, 3)])
        g = border[border[:, 1] > np.maximum(border[:, 0], border[:, 2]) + 40]
        if len(g) > 100:
            bg = tuple(np.median(g, axis=0))
        print("background", tuple(int(v) for v in bg))
        alpha, col = key(rgb, bg)
        r = max(1, int(a.grow * max(w, h)))
        garbage = cv2.dilate((m > 0.5).astype(np.uint8), cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2 * r + 1, 2 * r + 1)))
        alpha = alpha * cv2.GaussianBlur(garbage.astype(np.float32), (0, 0), r / 3)
    alpha = np.clip(alpha, 0, 1)
    out = np.dstack([np.clip(col, 0, 255).astype(np.uint8), (alpha * 255 + 0.5).astype(np.uint8)])
    Image.fromarray(out, "RGBA").save(a.out)
    print(a.out, f"{w}x{h}", f"cover {alpha.mean():.3f}")


if __name__ == "__main__":
    main()
