"""Ground strip render -> WebP (host python3).

    python3 -I export_ground.py --src DIR --out ASSETS --id ground_a [--w 1024 --h 256]
        [--fade 0.35] [--p99 0.45] --licence CC0 --author A --source URL --title T

Resizes to w x h, desaturates (--sat) and cools (--cool) it, sets one gain so the 99th luminance percentile lands at --p99 (dark, moody),
fades alpha to 0 over the top `fade` of the strip (smoothstep), and reports the seam error
(mean |left column - right column|) so a non-tiling render is caught.
"""
import argparse, json, os
import numpy as np
from PIL import Image

ap = argparse.ArgumentParser()
ap.add_argument("--src", required=True); ap.add_argument("--out", required=True)
ap.add_argument("--id", required=True)
ap.add_argument("--w", type=int, default=1024); ap.add_argument("--h", type=int, default=256)
ap.add_argument("--fade", type=float, default=0.35)
ap.add_argument("--p99", type=float, default=0.45)
ap.add_argument("--sat", type=float, default=0.6)    # saturation kept (moonlight is desaturated)
ap.add_argument("--cool", type=float, default=0.06) # blue shift of the moonlight
ap.add_argument("--quality", type=int, default=80)
ap.add_argument("--licence", required=True); ap.add_argument("--author", required=True)
ap.add_argument("--source", required=True); ap.add_argument("--title", required=True)
a = ap.parse_args()

im = Image.open(os.path.join(a.src, "beauty_0001.png")).convert("RGBA").resize((a.w, a.h), Image.LANCZOS)
x = np.asarray(im).astype(np.float32) / 255
rgb = x[..., :3]
lum = rgb @ np.array([0.2126, 0.7152, 0.0722], np.float32)
gain = a.p99 / max(float(np.percentile(lum, 99)), 1e-3)
rgb = rgb * gain
grey = (rgb @ np.array([0.2126, 0.7152, 0.0722], np.float32))[..., None]
rgb = grey + (rgb - grey) * a.sat
rgb = rgb * np.array([1 - a.cool, 1.0, 1 + 2 * a.cool], np.float32)
rgb = np.clip(rgb, 0, 1)
t = np.clip(np.arange(a.h, dtype=np.float32) / (a.fade * a.h), 0, 1)
alpha = (t * t * (3 - 2 * t))[:, None] * np.ones((1, a.w), np.float32)
alpha = np.minimum(alpha, x[..., 3])
seam = float(np.abs(rgb[:, 0] - rgb[:, -1]).mean())
inner = float(np.abs(rgb[:, a.w // 2] - rgb[:, a.w // 2 + 1]).mean())
print(f"  gain {gain:.2f}  seam {seam:.4f} (neighbouring columns inside: {inner:.4f})")
out = np.concatenate([rgb, alpha[..., None]], axis=-1)
os.makedirs(a.out, exist_ok=True)
fn = a.id + ".webp"
Image.fromarray(np.round(out * 255).astype(np.uint8), "RGBA").save(
    os.path.join(a.out, fn), "WEBP", quality=a.quality, method=6, exact=True, alpha_quality=80)

idx = os.path.join(a.out, "index.txt")
HEADER = ("# polyorama cemetery sprite index v1\n"
          "# id kind w h anchorX anchorY frames cols file licence\n")
lines = [l for l in open(idx).read().splitlines() if l and not l.startswith("#")] if os.path.exists(idx) else []
lines = [l for l in lines if l.split(" ")[0] != a.id]
lines.append(f"{a.id} ground {a.w} {a.h} 0.5000 1.0000 1 1 {fn} {a.licence}")
order = ["headstone", "cross", "obelisk", "tree", "skel_rise", "skel_walk", "ground"]
lines.sort(key=lambda l: (order.index(l.split(" ")[1]), l))
open(idx, "w").write(HEADER + "\n".join(lines) + "\n")
lj = os.path.join(a.out, "LICENCES.json")
doc = json.load(open(lj)) if os.path.exists(lj) else {}
doc[fn] = {"licence": a.licence, "author": a.author, "source": a.source, "title": a.title}
json.dump(doc, open(lj, "w"), indent=2, sort_keys=True); open(lj, "a").write("\n")
print(f"  {fn}: {a.w}x{a.h} {os.path.getsize(os.path.join(a.out, fn)) / 1024:.0f} KB")
