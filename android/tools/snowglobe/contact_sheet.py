#!/usr/bin/env python3
"""Snow Globe: one contact sheet of a category's Sketchfab candidates (thumbnail + uid + facts), for review.

    python contact_sheet.py CATEGORY_DIR OUT.jpg [--anim] [--max N]

Reads CATEGORY_DIR/candidates.json (sketchfab_search.py) and the thumbnails next to it. Needs Pillow.
"""
import json
import os
import sys

from PIL import Image, ImageDraw, ImageFont


def main():
    d, out = sys.argv[1], sys.argv[2]
    anim = "--anim" in sys.argv
    mx = 40
    for a in sys.argv:
        if a.startswith("--max="):
            mx = int(a.split("=")[1])
    cands = json.load(open(os.path.join(d, "candidates.json")))
    if anim:
        cands = [c for c in cands if (c.get("animations") or 0) > 0]
    cands = cands[:mx]
    cols, tw, th, lh = 5, 360, 203, 46
    rows = (len(cands) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * tw, max(1, rows) * (th + lh)), (20, 20, 20))
    dr = ImageDraw.Draw(sheet)
    try:
        font = ImageFont.truetype("/usr/share/fonts/TTF/DejaVuSans.ttf", 13)
    except Exception:
        font = ImageFont.load_default()
    for i, c in enumerate(cands):
        x, y = (i % cols) * tw, (i // cols) * (th + lh)
        p = os.path.join(d, c["uid"] + ".jpg")
        if os.path.exists(p):
            try:
                im = Image.open(p).convert("RGB")
                im.thumbnail((tw, th))
                sheet.paste(im, (x + (tw - im.width) // 2, y + (th - im.height) // 2))
            except Exception:
                pass
        dr.text((x + 4, y + th + 2), f'{i:02d} {c["uid"][:8]} {c["licence"]} a={c["animations"]} f={c["faces"]//1000}k t={c["tex_max"]}', fill=(255, 220, 120), font=font)
        dr.text((x + 4, y + th + 20), (c["name"] or "")[:46], fill=(230, 230, 230), font=font)
    sheet.save(out, quality=88)
    print(out, len(cands))


if __name__ == "__main__":
    main()
