"""Seamless (both directions) ground material from a Poly Haven tiling texture (CC0).

    python3 -I export_ground_tile.py --tex DIR --out ASSETS --id ground [--size 1024]
        [--nsize 512] [--albedo 0.22] [--sat 0.7] --licence CC0 --author A --source URL --title T

Diffuse.jpg -> <id>_albedo.webp (size x size), nor_gl.jpg (OpenGL, y up) -> <id>_normal.webp.
Resizing is periodic (3x3 tiled, resized, centre cropped) so the edges still wrap exactly;
the seam error (mean |first - last| row/column vs. neighbouring rows inside) is printed.
Albedo: one gain so the median sRGB luminance = --albedo, desaturated by --sat.
"""
import argparse, json, os
import numpy as np
from PIL import Image

ap = argparse.ArgumentParser()
ap.add_argument("--tex", required=True); ap.add_argument("--out", required=True)
ap.add_argument("--id", default="ground")
ap.add_argument("--size", type=int, default=1024); ap.add_argument("--nsize", type=int, default=512)
ap.add_argument("--albedo", type=float, default=0.22); ap.add_argument("--sat", type=float, default=0.7)
ap.add_argument("--quality", type=int, default=82)
ap.add_argument("--licence", required=True); ap.add_argument("--author", required=True)
ap.add_argument("--source", required=True); ap.add_argument("--title", required=True)
a = ap.parse_args()


def periodic_resize(im, n):
    w, h = im.size
    big = Image.new(im.mode, (3 * w, 3 * h))
    for i in range(3):
        for j in range(3):
            big.paste(im, (i * w, j * h))
    big = big.resize((3 * n, 3 * n), Image.LANCZOS)
    return big.crop((n, n, 2 * n, 2 * n))


def seam(x):
    x = x.astype(np.float32)
    return (float(np.abs(x[0] - x[-1]).mean()), float(np.abs(x[:, 0] - x[:, -1]).mean()),
            float(np.abs(x[10] - x[11]).mean()))


d = periodic_resize(Image.open(os.path.join(a.tex, "Diffuse.jpg")).convert("RGB"), a.size)
x = np.asarray(d).astype(np.float32) / 255
lin = np.where(x <= 0.04045, x / 12.92, ((x + 0.055) / 1.055) ** 2.4)
g = (lin @ np.array([0.2126, 0.7152, 0.0722], np.float32))[..., None]
lin = g + (lin - g) * a.sat
lum = (lin @ np.array([0.2126, 0.7152, 0.0722], np.float32))
to_s = lambda v: np.where(v <= 0.0031308, 12.92 * v, 1.055 * np.power(np.clip(v, 0, None), 1 / 2.4) - 0.055)
lo, hi = 0.05, 20
for _ in range(40):
    k = (lo * hi) ** 0.5
    if np.median(to_s(np.clip(k * lum, 0, 1))) < a.albedo: lo = k
    else: hi = k
alb = np.clip(to_s(np.clip(lin * k, 0, 1)), 0, 1)
A = Image.fromarray(np.round(alb * 255).astype(np.uint8), "RGB")
N = periodic_resize(Image.open(os.path.join(a.tex, "nor_gl.jpg")).convert("RGB"), a.nsize)
os.makedirs(a.out, exist_ok=True)
fa, fn = a.id + "_albedo.webp", a.id + "_normal.webp"
A.save(os.path.join(a.out, fa), "WEBP", quality=a.quality, method=6)
N.save(os.path.join(a.out, fn), "WEBP", quality=a.quality, method=6)
print("  albedo gain %.2f; seam albedo (row, col, inner) %s; normal %s" % (k, seam(np.asarray(A)), seam(np.asarray(N))))
idx = os.path.join(a.out, "index.txt")
HEADER = ("# polyorama cemetery sprite index v2\n"
          "# id kind w h anchorX anchorY frames cols file normal licence\n")
ORDER = ["headstone", "cross", "obelisk", "tree", "skel_emerge", "skel_walk", "ground"]
lines = [l for l in open(idx).read().splitlines() if l and not l.startswith("#")] if os.path.exists(idx) else []
lines = [l for l in lines if l.split(" ")[0] != a.id]
lines.append(f"{a.id} ground {a.size} {a.size} 0 0 1 1 {fa} {fn} {a.licence}")
lines.sort(key=lambda l: (ORDER.index(l.split(" ")[1]), l))
open(idx, "w").write(HEADER + "\n".join(lines) + "\n")
lj = os.path.join(a.out, "LICENCES.json")
doc = json.load(open(lj)) if os.path.exists(lj) else {}
doc[fa] = {"licence": a.licence, "author": a.author, "source": a.source, "title": a.title + " (albedo)"}
doc[fn] = {"licence": a.licence, "author": a.author, "source": a.source, "title": a.title + " (normal, OpenGL y up)"}
json.dump(doc, open(lj, "w"), indent=2, sort_keys=True); open(lj, "a").write("\n")
print(f"  {fa}: {os.path.getsize(os.path.join(a.out, fa)) / 1024:.0f} KB, {fn}: {os.path.getsize(os.path.join(a.out, fn)) / 1024:.0f} KB")
