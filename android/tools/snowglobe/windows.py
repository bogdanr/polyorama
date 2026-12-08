#!/usr/bin/env python3
"""Snow Globe: a plate's lit windows, for the life behind them (owner 2026-12-08: "more life at the windows").

    sgvenv/bin/python -I windows.py PLATE_ID [--sheet OUT.jpg] [--model gemini-3.1-pro-preview]

Thresholds could not tell a lit window from a lamp's reflection on the ice or the snow under a lamp, so a vision
model finds them: the lit plate in three overlapping tiles, each asked for the boxes of the windows with light inside
(the key and the call are imagegen.py's: the owner's Gemini key, sent only as a header). Writes build/<PLATE_ID>.json
"windows": [{"g": [its light groups, or [] when they also light something else], "b": [u0, v0, u1, v1]}], 0..1 of
the plate, left to right. The wall uses them for someone passing behind the curtain, a TV's flicker, a candle, and (a
window whose light is its own) the room's light going out and another coming on.
"""
import argparse
import base64
import io
import json
import os
import sys

import cv2
import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import imagegen  # noqa: E402

BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"
PROMPT = """This is a photograph of a snowy Transylvanian village at night. Find every WINDOW that has warm light
glowing inside it: lit house windows (also those behind lace curtains, small attic and gable windows, distant houses'
windows) and lit shop windows. Do NOT include: street lamps or lanterns, strings of bulbs, the Christmas tree, doors,
dark unlit windows, reflections on ice or snow, the church's floodlit walls. One box per window (a window with several
panes is one window). Answer only JSON: a list of {"box_2d": [ymin, xmin, ymax, xmax]} with coordinates 0..1000 of
this image."""


def srgb_lum(a):
    return a[..., 0] * 0.3 + a[..., 1] * 0.5 + a[..., 2] * 0.2


def ask(img, model):
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=90)
    body = {"contents": [{"parts": [{"text": PROMPT}, {"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(buf.getvalue()).decode()}}]}],
            "generationConfig": {"responseMimeType": "application/json", "temperature": 0.1}}
    d = imagegen.call(f"/models/{model}:generateContent", body, timeout=300)
    text = "".join(p.get("text", "") for p in d["candidates"][0]["content"]["parts"])
    return [e["box_2d"] for e in json.loads(text) if isinstance(e, dict) and len(e.get("box_2d", [])) == 4]


def iou(a, b):
    ix = max(0.0, min(a[2], b[2]) - max(a[0], b[0])); iy = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    return inter / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter + 1e-9)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--sheet", default="")
    ap.add_argument("--model", default="gemini-3.1-pro-preview")
    a = ap.parse_args()
    d = os.path.join(BUILD, a.plate)
    full = Image.open(os.path.join(d, "lights.webp")).convert("RGB")
    W, H = full.size
    boxes = []
    # Three tiles, each overlapping the next by a third of a tile.
    tw = int(W / 2.2)
    for i in range(3):
        x0 = int(i * (W - tw) / 2)
        tile = full.crop((x0, 0, x0 + tw, H))
        small = tile.resize((min(2400, tw), int(H * min(2400, tw) / tw)), Image.LANCZOS)
        for ymin, xmin, ymax, xmax in ask(small, a.model):
            u0 = (x0 + xmin / 1000 * tw) / W; u1 = (x0 + xmax / 1000 * tw) / W
            v0 = ymin / 1000; v1 = ymax / 1000
            if u1 - u0 > 0.0015 and v1 - v0 > 0.004 and u1 - u0 < 0.12 and v1 - v0 < 0.4:
                boxes.append([u0, v0, u1, v1])
        print(f"  tile {i}: {len(boxes)} so far")
    # One box per window: where tiles overlap, the same window twice.
    out = []
    for b in sorted(boxes, key=lambda b: -(b[2] - b[0]) * (b[3] - b[1])):
        if all(iou(b, o) < 0.3 for o in out):
            out.append(b)
    # A window's own light groups: all of each group's sources inside the box.
    ids = np.asarray(Image.open(os.path.join(d, "ids.png")).convert("RGB"))[..., 0]
    h, w = ids.shape
    lit = np.asarray(full.resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    col = np.asarray(Image.open(os.path.join(d, "color.webp")).convert("RGB").resize((w, h), Image.LANCZOS)).astype(np.float32) / 255
    ll = srgb_lum(lit)
    src = (ll > 0.60) & (ll - srgb_lum(col) > 0.30)
    gbox = {}
    ys, xs = np.nonzero(src)
    gs = ids[ys, xs]
    for g in np.unique(gs):
        if g:
            sel = gs == g
            gbox[int(g)] = (xs[sel].min(), ys[sel].min(), xs[sel].max(), ys[sel].max())
    res = []
    for u0, v0, u1, v1 in sorted(out, key=lambda b: b[0]):
        x0, y0, x1, y1 = int(u0 * w), int(v0 * h), int(u1 * w) + 1, int(v1 * h) + 1
        groups = sorted(int(g) for g in np.unique(ids[y0:y1, x0:x1][src[y0:y1, x0:x1]]) if g)
        own = bool(groups) and all(gbox[g][0] >= x0 - 4 and gbox[g][1] >= y0 - 4 and gbox[g][2] <= x1 + 4 and gbox[g][3] <= y1 + 4 for g in groups)
        res.append({"g": groups if own else [], "b": [round(u0, 5), round(v0, 5), round(u1, 5), round(v1, 5)]})
    res = res[:64]
    mp = os.path.join(BUILD, a.plate + ".json")
    meta = json.load(open(mp))
    meta["windows"] = res
    json.dump(meta, open(mp, "w"), indent=1)
    print(f"{a.plate}: {len(res)} lit windows, {sum(1 for e in res if e['g'])} with their own light")
    if a.sheet:
        im = np.asarray(full.resize((W // 2, H // 2))).copy()
        for e in res:
            u0, v0, u1, v1 = e["b"]
            cv2.rectangle(im, (int(u0 * W / 2), int(v0 * H / 2)), (int(u1 * W / 2), int(v1 * H / 2)), (0, 255, 255) if e["g"] else (255, 0, 255), 2)
        Image.fromarray(im).save(a.sheet, quality=88)


if __name__ == "__main__":
    main()
