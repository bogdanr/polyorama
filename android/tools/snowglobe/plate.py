#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG3): one wall plate from two photographs (lights on, lights off).

    sgvenv/bin/python -I plate.py --on ON.jpg --off OFF.jpg --id christmas_front --side front --occasion christmas \
        --band 0.08,0.92 --horizon 0.74 [--advent 24] [--out /mnt/nvme0n1p6/hy300/snowglobe/build]

Writes OUT/<id>/ (the full pack) and OUT/<id>_p/ (the preview pack) plus OUT/<id>.json (the plate's catalog entry):

  color.webp     the lights-off photograph, graded for our projectors, alpha = not sky (the sky is drawn live)
  lights.webp    the lights-on photograph, graded the same way (the wall mixes the two per light group)
  depth.webp     relative depth, near = white (Depth Anything V2 small, onnx, CPU)
  ids.png        light group of each pixel (half size): 0 = none, 1..N numbered left to right
  preview.webp, preview_lights.webp   1600 px wide copies of color and lights (the first seconds on a wall)

Projector grade: our walls have a grey black and little light, so the moonlit snow of the lights-off photo is pulled
down hard (it must not light the room) while what the lamps add keeps its full strength: light on black.
Needs: numpy, pillow, opencv-python-headless, onnxruntime (toolchain/sgvenv).
"""
import argparse
import json
import os

import cv2
import numpy as np
from PIL import Image

DEPTH_MODEL = "/mnt/nvme0n1p6/hy300/snowglobe/models/depth/model.onnx"


def load(p):
    return np.asarray(Image.open(p).convert("RGB")).astype(np.float32) / 255.0


def lum(a):
    return a[..., 0] * 0.2126 + a[..., 1] * 0.7152 + a[..., 2] * 0.0722


def srgb_to_lin(c):
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def lin_to_srgb(c):
    c = np.clip(c, 0, 1)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * np.power(c, 1 / 2.4) - 0.055)


def align(on, off):
    """Shift [off] onto [on] (the generator moves the picture a pixel or two between the two): phase correlation of
    the luminance gradients, then a sub-pixel translation."""
    def grad(a):
        g = cv2.GaussianBlur(lum(a), (0, 0), 1.2)
        gx = cv2.Sobel(g, cv2.CV_32F, 1, 0); gy = cv2.Sobel(g, cv2.CV_32F, 0, 1)
        return cv2.magnitude(gx, gy)
    (dx, dy), resp = cv2.phaseCorrelate(grad(on).astype(np.float64), grad(off).astype(np.float64))
    print(f"  align: off shifted by ({-dx:.2f}, {-dy:.2f}) px (response {resp:.3f})")
    m = np.float32([[1, 0, -dx], [0, 1, -dy]])
    return cv2.warpAffine(off, m, (off.shape[1], off.shape[0]), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)


def depth(img):
    """Relative inverse depth 0..1 (near = 1) at the image's size."""
    import onnxruntime as ort
    h, w = img.shape[:2]
    th = 518
    tw = int(round(w * th / h / 14)) * 14
    x = cv2.resize(img, (tw, th), interpolation=cv2.INTER_AREA)
    mean = np.array([0.485, 0.456, 0.406], np.float32); std = np.array([0.229, 0.224, 0.225], np.float32)
    x = ((x - mean) / std).transpose(2, 0, 1)[None].astype(np.float32)
    s = ort.InferenceSession(DEPTH_MODEL, providers=["CPUExecutionProvider"])
    d = s.run(None, {s.get_inputs()[0].name: x})[0]
    d = np.squeeze(d).astype(np.float32)
    d = cv2.resize(d, (w, h), interpolation=cv2.INTER_CUBIC)
    lo, hi = np.percentile(d, 1), np.percentile(d, 99.5)
    return np.clip((d - lo) / max(hi - lo, 1e-6), 0, 1)


def sky_mask(on, dep):
    """1 where the sky is: what the depth model puts at infinity, connected to the top of the picture (stars, the moon
    and its glow included: the wall draws its own sky). Soft by a pixel or two."""
    h, w = dep.shape
    cand = (cv2.GaussianBlur(dep, (0, 0), 1.0) < 0.035).astype(np.uint8)
    n, lab = cv2.connectedComponents(cand, connectivity=4)
    top = set(np.unique(lab[0][cand[0] > 0]).tolist()) - {0}
    sky = np.isin(lab, list(top)).astype(np.uint8)
    sky = cv2.morphologyEx(sky, cv2.MORPH_CLOSE, np.ones((3, 3), np.uint8))
    return cv2.GaussianBlur(sky.astype(np.float32), (0, 0), 1.0)


def grade(on, off):
    """Light on black: the moonlit base goes down to ~45 % and gets a little colder and deeper; what the lights add is
    kept at full strength (and a touch warmer). Works in linear light."""
    lon = srgb_to_lin(on); loff = srgb_to_lin(off)
    add = np.maximum(lon - loff, 0)
    sub = np.minimum(lon - loff, 0)
    base = loff * 0.42
    base = np.power(base, 1.08)
    base[..., 2] *= 1.06
    lit = base + add * 1.05 + sub * 0.42
    lit[..., 0] *= 1.02
    return lin_to_srgb(base), lin_to_srgb(lit), add


def light_groups(add, lit_src, max_groups=250):
    """Light groups at half size: the strong lights (windows, bulbs, lanterns, the tree) merged with their neighbours
    until there are at most [max_groups]; every lit pixel belongs to the nearest group; numbered left to right."""
    a = lum(add)
    a2 = cv2.resize(a, (a.shape[1] // 2, a.shape[0] // 2), interpolation=cv2.INTER_AREA)
    o2 = cv2.resize(lum(lit_src), (a2.shape[1], a2.shape[0]), interpolation=cv2.INTER_AREA)
    # The sources only (window panes, bulbs, lanterns, the tree's lights): very bright in the lit photo and much
    # brighter than without the lights. The facades and the snow they light are assigned to them afterwards.
    strong = ((o2 > 0.55) & (a2 > 0.22)).astype(np.uint8)
    strong = cv2.morphologyEx(strong, cv2.MORPH_OPEN, np.ones((2, 2), np.uint8))
    for r in (6, 10, 16, 24, 36, 52, 76, 110):
        m = cv2.dilate(strong, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2 * r + 1, 2 * r + 1)))
        n, lab, stats, cent = cv2.connectedComponentsWithStats(m, connectivity=8)
        if n - 1 <= max_groups:
            break
    print(f"  lights: {n - 1} groups (merged within {r} px at half size)")
    order = np.argsort(cent[1:, 0]) + 1
    remap = np.zeros(n, np.int32)
    for i, k in enumerate(order):
        remap[k] = i + 1
    grp = remap[lab] * (strong > 0)
    # Every pixel the lights touch -> the nearest strong light's group (Voronoi over the strong pixels).
    inv = (grp == 0).astype(np.uint8)
    _, labels = cv2.distanceTransformWithLabels(inv, cv2.DIST_L2, 5, labelType=cv2.DIST_LABEL_PIXEL)
    ys, xs = np.nonzero(grp)
    lut = np.zeros(labels.max() + 1, np.int32)
    lut[labels[ys, xs]] = grp[ys, xs]
    near = lut[labels]
    touched = a2 > 0.004
    ids = np.where(touched, near, 0).astype(np.uint8)
    # Group centres and sizes (for the Advent windows).
    info = []
    for g in range(1, n):
        ys, xs = np.nonzero(grp == g)
        if len(xs):
            info.append({"id": g, "x": float(xs.mean() / grp.shape[1]), "y": float(ys.mean() / grp.shape[0]), "px": int(len(xs))})
    return ids, n - 1, info


def skyline(alpha):
    """Where the village meets the sky, as a fraction of the height: the 35th percentile over the columns of the first
    row that is not sky (fireworks and the sleigh stay above it)."""
    solid = alpha > 0.5
    first = np.where(solid.any(0), solid.argmax(0), alpha.shape[0])
    return round(float(np.percentile(first, 35)) / alpha.shape[0], 4)


def save(a, path, q=90, alpha=None, mode="RGB"):
    img = Image.fromarray((np.clip(a, 0, 1) * 255 + 0.5).astype(np.uint8), mode if alpha is None else "RGB")
    if alpha is not None:
        img = img.convert("RGBA")
        img.putalpha(Image.fromarray((np.clip(alpha, 0, 1) * 255 + 0.5).astype(np.uint8), "L"))
    if path.endswith(".png"):
        img.save(path, optimize=True)
    else:
        img.save(path, quality=q, method=6)
    return os.path.getsize(path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--on", required=True)
    ap.add_argument("--off", required=True)
    ap.add_argument("--id", required=True)
    ap.add_argument("--side", required=True)
    ap.add_argument("--occasion", required=True)
    ap.add_argument("--band", default="0.1,0.9")
    ap.add_argument("--horizon", type=float, default=0.72)
    ap.add_argument("--advent", type=int, default=0)
    ap.add_argument("--out", default="/mnt/nvme0n1p6/hy300/snowglobe/build")
    a = ap.parse_args()
    on = load(a.on); off = load(a.off)
    assert on.shape == off.shape, (on.shape, off.shape)
    h, w = on.shape[:2]
    print(f"{a.id}: {w}x{h}")
    off = align(on, off)
    dep = depth(on)
    sky = sky_mask(on, dep)
    base, lit, add = grade(on, off)
    alpha = 1.0 - sky
    ids, groups, info = light_groups(add, on)
    full = os.path.join(a.out, a.id); prev = os.path.join(a.out, a.id + "_p")
    os.makedirs(full, exist_ok=True); os.makedirs(prev, exist_ok=True)
    sizes = {}
    sizes["color"] = save(base, os.path.join(full, "color.webp"), 90, alpha)
    sizes["lights"] = save(lit, os.path.join(full, "lights.webp"), 90, alpha)
    d8 = cv2.resize(dep, (w // 2, h // 2), interpolation=cv2.INTER_AREA)
    sizes["depth"] = save(np.repeat(d8[..., None], 3, 2), os.path.join(full, "depth.webp"), 85)
    Image.fromarray(ids, "L").save(os.path.join(full, "ids.png"), optimize=True)
    pw = int(round(1600 * max(1.0, w / 6336))); ph = int(round(h * pw / w))
    small = lambda x: cv2.resize(x, (pw, ph), interpolation=cv2.INTER_AREA)
    sizes["preview"] = save(small(base), os.path.join(prev, "preview.webp"), 86, small(alpha))
    sizes["preview_lights"] = save(small(lit), os.path.join(prev, "preview_lights.webp"), 86, small(alpha))
    b0, b1 = [float(x) for x in a.band.split(",")]
    advent = []
    if a.advent:
        # Windows: mid-sized groups below the rooflines, spread along the street; opened in a shuffled order.
        cand = [g for g in info if 0.30 < g["y"] < 0.85 and 40 < g["px"] < 4000]
        cand.sort(key=lambda g: g["x"])
        step = max(1, len(cand) // a.advent)
        pick = cand[::step][:a.advent]
        rng = np.random.default_rng(1224)
        advent = [g["id"] for g in pick]
        rng.shuffle(advent)
        advent = [int(x) for x in advent]
        print(f"  advent: {len(advent)} windows")
    entry = {"id": a.id, "side": a.side, "occasion": a.occasion, "w": w, "h": h, "horizon": a.horizon,
             "band": [b0, b1], "groups": groups, "advent": advent, "skyline": skyline(alpha), "preview": a.id + "_p", "full": a.id}
    with open(os.path.join(a.out, a.id + ".json"), "w") as f:
        json.dump(entry, f, indent=1)
    # A look at the result, for review: lights off | lights on (sky black).
    look = np.concatenate([base * alpha[..., None], lit * alpha[..., None]], 0)
    Image.fromarray((np.clip(cv2.resize(look, (2000, int(2000 * look.shape[0] / look.shape[1])), interpolation=cv2.INTER_AREA), 0, 1) * 255).astype(np.uint8)).save(
        os.path.join(a.out, a.id + "-look.jpg"), quality=88)
    print("  " + ", ".join(f"{k} {v / 1e6:.2f} MB" for k, v in sizes.items()))


if __name__ == "__main__":
    main()
