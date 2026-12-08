#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG7): Santa painted into the rendered sleigh team.

The 3D Santa models read as toys, so Santa and his sleigh are a painting (imagegen.py, from sleigh_render.py's
--pass sleigh guide, cut out by matte.py) laid over the rendered, galloping team (--pass team). Two steps:

    sgvenv/bin/python -I sleigh_compose.py register GUIDE_DIR PAINT_MATTE.png
        Fits the painting onto the guide (an affine fit of the sleigh's silhouette, Santa left out), writes
        GUIDE_DIR/painted.png in the guide's pixels and prints --rein-from for sleigh_render.py: where the painted
        reins leave the painting, in the frame's 0..1 (y down), so the rendered reins carry on from there.

    sgvenv/bin/python -I sleigh_compose.py compose GUIDE_DIR TEAM_DIR OUT_DIR
        OUT_DIR/frame_##.png = each team frame with the painted sleigh over it (at the frame's size).
"""
import glob
import json
import os
import sys

import cv2
import numpy as np
from PIL import Image


def load(path):
    return np.asarray(Image.open(path).convert("RGBA")).astype(np.float32) / 255.0


def register(gdir, paint):
    meta = json.load(open(os.path.join(gdir, "meta.json")))
    guide = load(os.path.join(gdir, "frame_00.png"))
    pm = load(paint)
    gh, gw = guide.shape[:2]
    # First guess: the painting fills the same canvas.
    pre = cv2.resize(pm, (gw, gh), interpolation=cv2.INTER_AREA)
    ga = cv2.GaussianBlur(guide[..., 3], (0, 0), 3)
    pa = cv2.GaussianBlur(pre[..., 3], (0, 0), 3)
    # Fit on the sleigh only: the lower 55% (Santa and his sack differ from the guide's figure by design).
    mask = np.zeros((gh, gw), np.uint8); mask[int(gh * 0.45):, :] = 1
    warp = np.eye(2, 3, dtype=np.float32)
    crit = (cv2.TERM_CRITERIA_EPS | cv2.TERM_CRITERIA_COUNT, 300, 1e-6)
    cc, warp = cv2.findTransformECC(ga, pa, warp, cv2.MOTION_AFFINE, crit, mask, 5)
    print("fit", round(cc, 4), warp.round(4).tolist())
    # Premultiplied while resampling: no dark fringes.
    prem = pre.copy(); prem[..., :3] *= prem[..., 3:4]
    out = cv2.warpAffine(prem, warp, (gw, gh), flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP, borderValue=(0, 0, 0, 0))
    a = out[..., 3]
    # Where the reins leave: the painting's rightmost columns hold only them.
    cols = np.where((a > 0.5).any(axis=0))[0]
    edge = int(cols.max()) - 3
    runs, y = [], 0
    col = a[:, edge] > 0.5
    while y < gh:
        if col[y]:
            y0 = y
            while y < gh and col[y]:
                y += 1
            runs.append((y0 + y - 1) / 2)
        y += 1
    # Cut there, clean (the rendered reins start exactly at this column).
    out[:, edge + 1:] = 0
    x0, y0b, x1, y1b = meta["crop"]
    W, H = meta["w"], meta["h"]
    # Guide px -> frame 0..1 (y down): the guide is the frame's crop at zoom x.
    zx = gw / ((x1 - x0) * W); zy = gh / ((y1b - y0b) * H)
    fx = x0 + edge / zx / W
    reins = [(fx, (1 - y1b) + r / zy / H) for r in runs]
    straight = out.copy()
    straight[..., :3] = np.where(a[..., None] > 1e-4, out[..., :3] / np.maximum(a[..., None], 1e-4), 0)
    Image.fromarray((np.clip(straight, 0, 1) * 255 + 0.5).astype(np.uint8), "RGBA").save(os.path.join(gdir, "painted.png"))
    meta["reins"] = reins
    meta["zoom_xy"] = [zx, zy]
    json.dump(meta, open(os.path.join(gdir, "meta.json"), "w"), indent=1)
    print("reins", reins)
    print("--rein-from", ";".join(f"{u:.5f},{v:.5f}" for u, v in reins))


def compose(gdir, tdir, odir):
    meta = json.load(open(os.path.join(gdir, "meta.json")))
    p = load(os.path.join(gdir, "painted.png"))
    x0, y0b, x1, y1b = meta["crop"]
    W, H = meta["w"], meta["h"]
    # The painting at the frame's scale, premultiplied, placed at the crop's corner.
    pw = int(round((x1 - x0) * W)); ph = int(round((y1b - y0b) * H))
    prem = p.copy(); prem[..., :3] *= prem[..., 3:4]
    small = cv2.resize(prem, (pw, ph), interpolation=cv2.INTER_AREA)
    ox = int(round(x0 * W)); oy = int(round((1 - y1b) * H))
    os.makedirs(odir, exist_ok=True)
    for f in sorted(glob.glob(os.path.join(tdir, "frame_*.png"))):
        t = load(f)
        assert t.shape[1] == W and t.shape[0] == H, (t.shape, W, H)
        tp = t.copy(); tp[..., :3] *= tp[..., 3:4]
        region = tp[oy:oy + ph, ox:ox + pw]
        s = small[:region.shape[0], :region.shape[1]]
        region[:] = s + region * (1 - s[..., 3:4])
        a = tp[..., 3:4]
        tp[..., :3] = np.where(a > 1e-4, tp[..., :3] / np.maximum(a, 1e-4), 0)
        Image.fromarray((np.clip(tp, 0, 1) * 255 + 0.5).astype(np.uint8), "RGBA").save(os.path.join(odir, os.path.basename(f)))
    m = json.load(open(os.path.join(tdir, "meta.json")))
    # The lantern: the brightest warm spot of the painting (its flame), as a fraction of the frame.
    # A flame is bright in red and green alike (a gilded highlight is orange: its green falls behind).
    lum = np.minimum(p[..., 0], p[..., 1]) - 0.35 * p[..., 2]
    lum = cv2.GaussianBlur(lum * (p[..., 3] > 0.9), (0, 0), 6)
    gy, gx = np.unravel_index(int(np.argmax(lum)), lum.shape)
    zx = p.shape[1] / pw; zy = p.shape[0] / ph
    m["glow"] = [[round((ox + gx / zx) / W, 4), round((oy + gy / zy) / H, 4)]]
    print("lantern", m["glow"])
    json.dump(m, open(os.path.join(odir, "meta.json"), "w"), indent=1)
    print("composed", len(glob.glob(os.path.join(odir, "frame_*.png"))), "frames into", odir)


if __name__ == "__main__":
    if sys.argv[1] == "register":
        register(sys.argv[2], sys.argv[3])
    elif sys.argv[1] == "compose":
        compose(sys.argv[2], sys.argv[3], sys.argv[4])
    else:
        raise SystemExit(__doc__)
