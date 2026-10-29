"""contact.png for an assets dir: every sprite on black, strips with all frames in a row.

    python3 -I contact_sheet.py ASSETS [--width 2600]

Static sprites flow left to right (trees at half size, ground at full width); each strip gets its
own row of frames. Labels: id, frame size, anchor (drawn as a red cross on the first frame).
"""
import os, sys
from PIL import Image, ImageDraw

A = sys.argv[1]
WIDTH = int(sys.argv[3]) if len(sys.argv) > 3 else 2600
rows, cur, cur_w = [], [], 0
items = [l.split(" ") for l in open(os.path.join(A, "index.txt")).read().splitlines()
         if l and not l.startswith("#")]


def tile(sid, kind, w, h, ax, ay, n, cols, fn):
    sheet = Image.open(os.path.join(A, fn)).convert("RGBA")
    frames = [sheet.crop(((i % cols) * w, (i // cols) * h, (i % cols + 1) * w, (i // cols + 1) * h))
              for i in range(n)]
    s = 0.5 if kind == "tree" else 1.0
    if s != 1.0:
        frames = [f.resize((round(w * s), round(h * s)), Image.LANCZOS) for f in frames]
    fw, fh = frames[0].size
    im = Image.new("RGBA", (fw * n + 4 * (n - 1), fh + 18), (0, 0, 0, 255))
    for i, f in enumerate(frames):
        im.paste(f, (i * (fw + 4), 0), f)
    d = ImageDraw.Draw(im)
    px, py = ax * fw, ay * fh
    d.line((px - 6, py, px + 6, py), fill=(255, 0, 0)); d.line((px, py - 6, px, py + 6), fill=(255, 0, 0))
    d.text((2, fh + 3), f"{sid} {w}x{h}" + (f" x{n}" if n > 1 else ""), fill=(255, 220, 0))
    return im


for it in items:
    sid, kind, w, h, ax, ay, n, cols, fn = it[:9]
    im = tile(sid, kind, int(w), int(h), float(ax), float(ay), int(n), int(cols), fn)
    if int(n) > 1 or kind == "ground":
        if cur:
            rows.append(cur); cur, cur_w = [], 0
        rows.append([im]); continue
    if cur_w + im.width > WIDTH and cur:
        rows.append(cur); cur, cur_w = [], 0
    cur.append(im); cur_w += im.width + 16
if cur:
    rows.append(cur)
W = max(sum(i.width + 16 for i in r) for r in rows)
H = sum(max(i.height for i in r) + 16 for r in rows)
out = Image.new("RGB", (W, H), (0, 0, 0))
y = 0
for r in rows:
    rh = max(i.height for i in r); x = 0
    for i in r:
        out.paste(i, (x, y + rh - i.height), i); x += i.width + 16
    y += rh + 16
# Keep it small (the assets dir has a 2 MB budget): half size, 256-colour palette.
out = out.resize((out.width // 2, out.height // 2), Image.LANCZOS).quantize(256, dither=Image.Dither.NONE)
out.save(os.path.join(A, "contact.png"), optimize=True)
print("contact.png", out.size)
