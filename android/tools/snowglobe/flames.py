#!/usr/bin/env python3
"""Snow Globe: where fire burns on a plate (New Year: the bonfire, the torches), so the wall can make it move.

    sgvenv/bin/python -I flames.py PLATE_ID [--sheet OUT.jpg] [--model gemini-3.1-pro-preview]

A vision model boxes every open flame of the lit photograph (the key and the call are imagegen.py's); the boxes go into
build/<PLATE_ID>.json as "flames": [[u0, v0, u1, v1], ...] (0..1 of the plate; none: the key is absent).
"""
import argparse
import base64
import io
import json
import os
import sys

from PIL import Image, ImageDraw

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import imagegen  # noqa: E402

BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"
SRC = "/mnt/nvme0n1p6/hy300/snowglobe/src/lights"
PROMPT = """This is a night photograph of a snowy village. Find every OPEN FLAME: a bonfire's flames (one box round
all of its flames, without the logs under them), the flame of each burning torch on a pole (one box per torch, the flame
only). Do NOT include: electric lamps, street lanterns, bulbs, paper lanterns, lit windows, candles inside glass
lanterns, footlights, the glow of the fire on the snow, sparks in the air. Answer only JSON: a list of
{"box_2d": [ymin, xmin, ymax, xmax]} with coordinates 0..1000 of this image; [] if there is no open flame."""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("plate")
    ap.add_argument("--sheet", default="")
    ap.add_argument("--model", default="gemini-3.1-pro-preview")
    a = ap.parse_args()
    mp = os.path.join(BUILD, a.plate + ".json")
    meta = json.load(open(mp))
    src = os.path.join(SRC, a.plate + "-lights.webp")
    lit = Image.open(src if os.path.exists(src) else os.path.join(BUILD, a.plate, "lights.webp")).convert("RGB")
    W, H = lit.size
    boxes = []
    # In tiles (a torch's flame is a few pixels of a whole plate), each about as wide as high x 2, overlapping.
    n = max(1, round(W / (H * 1.6)))
    tw = W / n
    for i in range(n):
        x0 = int(max(0, i * tw - 0.08 * tw)); x1 = int(min(W, (i + 1) * tw + 0.08 * tw))
        tile = lit.crop((x0, 0, x1, H))
        small = tile.resize((1536, int(1536 * H / (x1 - x0))), Image.LANCZOS)
        buf = io.BytesIO()
        small.save(buf, "JPEG", quality=90)
        body = {"contents": [{"parts": [{"text": PROMPT}, {"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(buf.getvalue()).decode()}}]}],
                "generationConfig": {"responseMimeType": "application/json", "temperature": 0.1}}
        for attempt in range(3):
            try:
                r = imagegen.call(f"/models/{a.model}:generateContent", body, timeout=300)
                text = "".join(p.get("text", "") for p in r["candidates"][0]["content"]["parts"])
                for e in json.loads(text):
                    y0, bx0, y1, bx1 = [float(v) / 1000 for v in e["box_2d"]]
                    u0 = (x0 + bx0 * (x1 - x0)) / W; u1 = (x0 + bx1 * (x1 - x0)) / W
                    if u1 > u0 and y1 > y0 and (u1 - u0) < 0.2 and (y1 - y0) < 0.6:
                        boxes.append([u0, y0, u1, y1])
                break
            except (ValueError, KeyError, TypeError, AttributeError) as ex:
                print(f"  answer not usable ({ex}), again")
    # The same flame from two tiles: keep the bigger box.
    boxes.sort(key=lambda b: -(b[2] - b[0]) * (b[3] - b[1]))
    keep = []
    for b in boxes:
        if all(min(b[2], k[2]) - max(b[0], k[0]) <= 0 or min(b[3], k[3]) - max(b[1], k[1]) <= 0 for k in keep):
            keep.append(b)
    keep = [[round(v, 5) for v in b] for b in keep[:12]]
    meta.pop("flames", None)
    if keep:
        meta["flames"] = keep
    json.dump(meta, open(mp, "w"))
    print(f"{a.plate}: {len(keep)} flame(s) {keep}")
    if a.sheet and keep:
        o = lit.resize((2400, int(2400 * H / W)))
        dr = ImageDraw.Draw(o)
        for b in keep:
            dr.rectangle([b[0] * o.width, b[1] * o.height, b[2] * o.width, b[3] * o.height], outline=(0, 255, 0), width=3)
        o.save(a.sheet, quality=88)


if __name__ == "__main__":
    main()
