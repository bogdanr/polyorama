#!/usr/bin/env python3
"""Snow Globe: where the ice is (owner 2026-12-08: "the ice should be shimmering not glittering. It should look like
ice, not snow").

    sgvenv/bin/python -I ice.py PLATE_ID [--sheet OUT.jpg] [--model gemini-3.1-pro-preview]

The snow mask (snowmask.py) takes a frozen pond for snow: both are blue-white in the moonlight. A vision model outlines
the ice (the key and the call are imagegen.py's); the outline goes into ids.png's blue channel (0 = no ice, 255 = ice,
soft at the bank; the model's outline as it is: neither brightness nor smoothness tells moonlit ice from shadowed snow), the ice is taken out of the snow (green), and build/<PLATE_ID>.json gets "ice": [u0, v0, u1, v1],
the box the wall draws the shimmer in (absent: no ice on this plate). Run after snowmask.py and lights.py.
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
SRC = "/mnt/nvme0n1p6/hy300/snowglobe/src/lights"
PROMPT = """This is a night photograph of a snowy village. If it shows a frozen pond or lake (a flat sheet of smooth
dark ice, with reflections of lamps on it), outline the visible ice surface: only the ice itself, not the snow banks
round it, not the benches, posts, torches or anything standing in front of it. Answer only JSON:
{"ice": [[y, x], [y, x], ...]} one polygon of 20 to 60 points going round the ice, coordinates 0..1000 of this image.
If there is no frozen pond in the picture answer {"ice": []}."""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--sheet", default="")
    ap.add_argument("--model", default="gemini-3.1-pro-preview")
    a = ap.parse_args()
    d = os.path.join(BUILD, a.plate)
    mp = os.path.join(BUILD, a.plate + ".json")
    meta = json.load(open(mp))
    src = os.path.join(SRC, a.plate + "-lights.webp")  # the lit photograph as it was (lights.py keeps it)
    lit = Image.open(src if os.path.exists(src) else os.path.join(d, "lights.webp")).convert("RGB")
    W, H = lit.size
    small = lit.resize((2048, int(2048 * H / W)), Image.LANCZOS)
    buf = io.BytesIO()
    small.save(buf, "JPEG", quality=90)
    body = {"contents": [{"parts": [{"text": PROMPT}, {"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(buf.getvalue()).decode()}}]}],
            "generationConfig": {"responseMimeType": "application/json", "temperature": 0.1}}
    polys = []
    pts = []
    for attempt in range(6):
        r = imagegen.call(f"/models/{a.model}:generateContent", body, timeout=300)
        try:
            text = "".join(p.get("text", "") for p in r["candidates"][0]["content"]["parts"])
            pts = [(float(p[1]) / 1000, float(p[0]) / 1000) for p in json.loads(text).get("ice", []) if len(p) == 2]
            if not pts:
                break
            # A pond: a flat oval in the lower half, not the whole picture (the model sometimes answers nonsense).
            xs = [p[0] for p in pts]; ys = [p[1] for p in pts]
            if 8 <= len(pts) <= 90 and max(ys) - min(ys) < 0.45 and min(ys) > 0.4 and max(xs) - min(xs) > 0.15:
                # Three outlines, joined: one is often only a part of the pond (what is not ice goes by its grain below).
                polys.append(pts)
                if len(polys) == 3:
                    break
                continue
            print(f"  outline not a pond's ({len(pts)} points, y {min(ys):.2f}..{max(ys):.2f}), again")
            pts = []
        except (ValueError, KeyError, TypeError, AttributeError) as e:
            print(f"  answer not usable ({e}), again")
    idp = os.path.join(d, "ids.png")
    ids = np.asarray(Image.open(idp).convert("RGB")).copy()
    h, w = ids.shape[:2]
    ids[..., 2] = 0
    meta.pop("ice", None)
    if polys:
        m = np.zeros((h, w), np.uint8)
        # The model's points do not always go round in order (a bow tie): in order of their bearing from the middle (a
        # pond seen from its bank is a flat oval: every point of its edge is seen from its middle).
        for pts in polys:
            P = np.array([[x * w, y * h] for x, y in pts], np.float32)
            c = P.mean(0)
            P = P[np.argsort(np.arctan2((P[:, 1] - c[1]) * 4, P[:, 0] - c[0]))]
            cv2.fillPoly(m, [P.astype(np.int32)], 255)
        # The outline is rough at the bank (it takes in a strip of snow): GrabCut on the lit photograph, the outline's
        # inner part surely ice, the outline itself probably, everything well outside surely not.
        gw = 1024; gh = int(gw * h / w)
        g = cv2.resize(np.asarray(lit), (gw, gh), interpolation=cv2.INTER_AREA)
        ms = cv2.resize(m, (gw, gh), interpolation=cv2.INTER_NEAREST)
        ys_ = np.nonzero(ms)[0]
        kv = max(3, int((ys_.max() - ys_.min()) * 0.22)) | 1
        gc = np.full((gh, gw), cv2.GC_BGD, np.uint8)
        gc[cv2.dilate(ms, np.ones((9, 9), np.uint8)) > 0] = cv2.GC_PR_BGD
        gc[ms > 0] = cv2.GC_PR_FGD
        gc[cv2.erode(ms, np.ones((kv, kv * 3), np.uint8)) > 0] = cv2.GC_FGD
        cv2.grabCut(g, gc, None, np.zeros((1, 65)), np.zeros((1, 65)), 6, cv2.GC_INIT_WITH_MASK)
        fg = ((gc == cv2.GC_FGD) | (gc == cv2.GC_PR_FGD)).astype(np.uint8) * 255
        fg = cv2.morphologyEx(fg, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
        n, lab, st, _ = cv2.connectedComponentsWithStats(fg, connectivity=8)
        if n > 1:
            fg = np.where(lab == 1 + int(np.argmax(st[1:, 4])), 255, 0).astype(np.uint8)
        m = cv2.resize(fg, (w, h), interpolation=cv2.INTER_LINEAR)
        m = np.where(m > 127, 255, 0).astype(np.uint8)
        # What is left of the bank's snow: grainy, where ice is smooth (brightness does not tell them apart: the bank in
        # front lies in shadow, the ice's far side in the moonlight). The grain of the lit photograph at full size.
        full = np.asarray(lit.convert("L")).astype(np.float32) / 255
        hp = full - cv2.GaussianBlur(full, (0, 0), 2.0)
        grain = np.sqrt(cv2.GaussianBlur(hp * hp, (0, 0), 14))
        lum = cv2.resize(grain, (w, h), interpolation=cv2.INTER_AREA)
        core = lum[cv2.erode(m, np.ones((31, 31), np.uint8)) > 0]
        if core.size:
            lim = float(np.percentile(core, 20)) * 2.6 + 0.002
            print(f"  grain: ice {np.percentile(core, 20):.4f}, cut above {lim:.4f}")
            before = m.copy()
            m[lum > lim] = 0
            m = cv2.morphologyEx(m, cv2.MORPH_OPEN, np.ones((7, 7), np.uint8))
            n, lab, st, _ = cv2.connectedComponentsWithStats(m, connectivity=8)
            if n > 1:
                m = np.where(lab == 1 + int(np.argmax(st[1:, 4])), 255, 0).astype(np.uint8)
            # A lamp's reflection sparkles too (holes and notches in the ice): closed over, wide and low as the pond lies.
            m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (241, 61)))
            ff = m.copy()
            cv2.floodFill(ff, np.zeros((h + 2, w + 2), np.uint8), (0, 0), 255)
            m = (m | (255 - ff)) & before
        soft = cv2.GaussianBlur(cv2.erode(m, np.ones((5, 5), np.uint8)), (0, 0), 3)
        ids[..., 2] = soft
        ids[..., 1] = np.minimum(ids[..., 1], 255 - cv2.dilate(m, np.ones((41, 41), np.uint8)))  # no snow's glints on the ice
        ys, xs = np.nonzero(soft > 8)
        if len(xs):
            meta["ice"] = [round(float(v), 5) for v in (xs.min() / w, ys.min() / h, (xs.max() + 1) / w, (ys.max() + 1) / h)]
    Image.fromarray(ids, "RGB").save(idp, optimize=True)
    json.dump(meta, open(mp, "w"))
    print(f"{a.plate}: ice {meta.get('ice', 'none')} ({len(polys)} outlines)")
    if a.sheet and "ice" in meta:
        o = np.asarray(small).copy()
        mm = cv2.resize(ids[..., 2], (o.shape[1], o.shape[0])) > 128
        o[mm] = (o[mm] * 0.5 + np.array([0, 110, 127])).astype(np.uint8)
        Image.fromarray(o).save(a.sheet, quality=88)


if __name__ == "__main__":
    main()
