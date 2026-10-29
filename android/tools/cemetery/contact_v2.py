"""contact.png for the v2 assets: per sprite the albedo (first frame or all frames of a strip),
the normal atlas below it and a relit preview albedo * (0.15 + 0.85 max(n.L, 0)),
L = normalize(-0.6, 0.5, 0.6), all on black. Half size, 256-colour palette (budget).

    python3 -I contact_v2.py ASSETS [R2_RENDERS]
"""
import os, sys
import numpy as np
from PIL import Image, ImageDraw
A = sys.argv[1]
L = np.array([-0.6, 0.5, 0.6], np.float32); L /= np.linalg.norm(L)
items = [l.split(" ") for l in open(os.path.join(A, "index.txt")).read().splitlines()
         if l and not l.startswith("#")]
blocks = []
for sid, kind, w, h, ax, ay, n, cols, fa, fn, lic in items:
    w, h, n, cols = int(w), int(h), int(n), int(cols)
    al = Image.open(os.path.join(A, fa)).convert("RGBA")
    nm = Image.open(os.path.join(A, fn)).convert("RGBA").resize(al.size, Image.BILINEAR)
    if kind == "ground":
        al = al.crop((0, 0, 512, 512)); nm = nm.crop((0, 0, 512, 512)); w = h = 512; n = cols = 1
    def frames(im):
        return [im.crop(((i % cols) * w, (i // cols) * h, (i % cols + 1) * w, (i // cols + 1) * h)) for i in range(n)]
    fa_, fn_ = frames(al), frames(nm)
    if kind not in ("skel_emerge", "skel_walk"):
        fa_, fn_ = fa_[:1], fn_[:1]
    elif kind == "skel_emerge":
        fa_, fn_ = fa_[::3], fn_[::3]
    s = 0.5 if kind == "tree" else 1.0
    rows = []
    for row in (fa_, fn_):
        rows.append([f.resize((round(f.width * s), round(f.height * s)), Image.LANCZOS) for f in row])
    rel = []
    for a_, n_ in zip(*rows):
        x = np.asarray(a_).astype(np.float32) / 255; nn = np.asarray(n_).astype(np.float32)[..., :3] / 255 * 2 - 1
        nn /= np.maximum(np.linalg.norm(nn, axis=-1, keepdims=True), 1e-6)
        sh = 0.15 + 0.85 * np.maximum(nn @ L, 0)
        o = x.copy(); o[..., :3] *= sh[..., None]
        rel.append(Image.fromarray(np.round(o * 255).astype(np.uint8), "RGBA"))
    rows.append(rel)
    fw, fh = rows[0][0].size
    B = Image.new("RGBA", (max(1, len(rows[0])) * (fw + 4), 3 * fh + 16), (0, 0, 0, 255))
    for r, row in enumerate(rows):
        for i, f in enumerate(row):
            if r == 1 and kind != "ground":
                bg = Image.new("RGBA", f.size, (0, 0, 0, 255)); bg.alpha_composite(f); f = bg
            B.alpha_composite(f.convert("RGBA"), (i * (fw + 4), r * fh))
    ImageDraw.Draw(B).text((2, 3 * fh + 2), f"{sid} {w}x{h} x{n}", fill=(255, 220, 0))
    blocks.append((kind, B))
WIDTH = 3000
rows, cur, cw = [], [], 0
for kind, B in blocks:
    if kind in ("skel_emerge", "skel_walk") or cw + B.width > WIDTH:
        if cur: rows.append(cur)
        cur, cw = [], 0
    cur.append(B); cw += B.width + 12
    if kind in ("skel_emerge", "skel_walk"):
        rows.append(cur); cur, cw = [], 0
if cur: rows.append(cur)
W = max(sum(b.width + 12 for b in r) for r in rows); H = sum(max(b.height for b in r) + 12 for r in rows)
out = Image.new("RGB", (W, H)); y = 0
for r in rows:
    x = 0
    for b in r:
        out.paste(b.convert("RGB"), (x, y)); x += b.width + 12
    y += max(b.height for b in r) + 12
out = out.resize((out.width // 2, out.height // 2), Image.LANCZOS).quantize(256, dither=Image.Dither.NONE)
out.save(os.path.join(A, "contact.png"), optimize=True)
print("contact.png", out.size)
