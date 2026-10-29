"""Turn a render dir (beauty_0001.png ... + meta.json) into a cemetery sprite (host python3).

    python3 -I export_sprite.py --src DIR --out ASSETS --id ID --kind headstone \
        --height 320 [--cols 8] [--quality 80] [--white 0.92] \
        --licence CC0 --author NAME --source URL --title TITLE

* All frames share ONE crop box (union of their alpha bounds) -> no jitter between frames.
* Resizing is done on premultiplied colour, then un-premultiplied: no dark fringe.
* Colour is bled 4 px outwards under alpha 0, so bilinear sampling of the straight-alpha
  texture (the app premultiplies) never pulls black into the edge.
* Photometric: one gain for the whole strip so the brightest rim (99.7th percentile of the
  max channel over opaque pixels) lands at --white (near, never at, white).
* Frames are tiled left-to-right, top-to-bottom, `cols` per row; WebP is lossy RGB + alpha.

Updates ASSETS/index.txt (format: id kind w h anchorX anchorY frames cols file licence)
and ASSETS/LICENCES.json.
"""
import argparse, glob, json, math, os
import numpy as np
from PIL import Image

HEADER = ("# polyorama cemetery sprite index v1\n"
          "# id kind w h anchorX anchorY frames cols file licence\n")


def resize_premul(rgba, w, h):
    """rgba float32 0..1 straight -> resized straight, via premultiplied channels."""
    a = rgba[..., 3:4]
    pm = np.concatenate([rgba[..., :3] * a, a], axis=-1)
    chans = [np.asarray(Image.fromarray(pm[..., i], "F").resize((w, h), Image.LANCZOS))
             for i in range(4)]
    pm = np.clip(np.stack(chans, axis=-1), 0, None)
    al = np.clip(pm[..., 3:4], 0, 1)
    rgb = np.where(al > 1e-4, pm[..., :3] / np.maximum(al, 1e-4), 0)
    return np.concatenate([np.clip(rgb, 0, 1), al], axis=-1)


def bleed(rgba, px=4):
    """Fill colour under alpha==0 near the edge with the average of opaque neighbours."""
    rgb, a = rgba[..., :3].copy(), rgba[..., 3]
    known = a > 0.004
    acc = rgb * known[..., None]
    w = known.astype(np.float32)
    for _ in range(px):
        pa = np.pad(acc, ((1, 1), (1, 1), (0, 0))); pw = np.pad(w, 1)
        s_acc = sum(pa[1 + dy:pa.shape[0] - 1 + dy, 1 + dx:pa.shape[1] - 1 + dx]
                    for dy in (-1, 0, 1) for dx in (-1, 0, 1))
        s_w = sum(pw[1 + dy:pw.shape[0] - 1 + dy, 1 + dx:pw.shape[1] - 1 + dx]
                  for dy in (-1, 0, 1) for dx in (-1, 0, 1))
        new = (~known) & (s_w > 0)
        rgb[new] = s_acc[new] / s_w[new][:, None]
        known = known | new
        acc = rgb * known[..., None]; w = known.astype(np.float32)
    rgb[~known] = 0
    return np.concatenate([rgb, a[..., None]], axis=-1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--id", required=True)
    ap.add_argument("--kind", required=True,
                    choices=["headstone", "cross", "obelisk", "tree", "skel_rise", "skel_walk"])
    ap.add_argument("--height", type=int, required=True)   # per-frame height in px
    ap.add_argument("--cols", type=int, default=0)         # 0 = all frames in one row
    ap.add_argument("--quality", type=int, default=80)
    ap.add_argument("--white", type=float, default=0.92)
    ap.add_argument("--max-gain", type=float, default=4.0)
    ap.add_argument("--sat", type=float, default=1.0)     # saturation kept (warm bark scans)
    ap.add_argument("--pad", type=int, default=2)          # transparent px around the crop
    ap.add_argument("--anchor-x", type=float, default=-1)  # override (fraction of the frame)
    ap.add_argument("--licence", required=True)
    ap.add_argument("--author", required=True)
    ap.add_argument("--source", required=True)
    ap.add_argument("--title", required=True)
    a = ap.parse_args()

    meta = json.load(open(os.path.join(a.src, "meta.json")))
    files = sorted(glob.glob(os.path.join(a.src, "beauty_*.png")))
    frames = [np.asarray(Image.open(f).convert("RGBA")).astype(np.float32) / 255 for f in files]
    H0, W0 = frames[0].shape[:2]
    # One crop box for every frame.
    alpha_any = np.max([f[..., 3] for f in frames], axis=0)
    ys, xs = np.nonzero(alpha_any > 2 / 255)
    x0, x1 = xs.min(), xs.max() + 1
    y0, y1 = ys.min(), ys.max() + 1
    # Base row: keep the anchor (feet / base) on the bottom edge when it is close to it.
    ax_px, ay_px = meta["anchor_px"]
    y1 = max(y1, min(H0, int(math.ceil(ay_px))))
    x0 = max(0, x0 - a.pad); x1 = min(W0, x1 + a.pad); y0 = max(0, y0 - a.pad)
    scale = a.height / (y1 - y0)
    w = max(1, round((x1 - x0) * scale)); h = a.height

    # One gain for the strip.
    lit = np.concatenate([f[y0:y1, x0:x1][f[y0:y1, x0:x1, 3] > 0.9][:, :3].max(axis=1)
                          for f in frames])
    p = float(np.percentile(lit, 99.7)) if lit.size else 1.0
    gain = min(a.max_gain, a.white / max(p, 1e-3))
    print(f"  {a.id}: rim p99.7 {p:.3f} -> gain {gain:.2f}")

    outs = []
    for f in frames:
        c = f[y0:y1, x0:x1].copy()
        c[..., :3] = c[..., :3] * gain
        if a.sat != 1.0:
            g = (c[..., :3] @ np.array([0.2126, 0.7152, 0.0722], np.float32))[..., None]
            c[..., :3] = g + (c[..., :3] - g) * a.sat
        c[..., :3] = np.clip(c[..., :3], 0, 1)
        c = resize_premul(c, w, h)
        outs.append(bleed(c))
    n = len(outs)
    cols = a.cols if a.cols > 0 else n
    rows = (n + cols - 1) // cols
    sheet = np.zeros((rows * h, cols * w, 4), np.float32)
    for i, c in enumerate(outs):
        r, k = divmod(i, cols)
        sheet[r * h:(r + 1) * h, k * w:(k + 1) * w] = c
    im = Image.fromarray(np.round(sheet * 255).astype(np.uint8), "RGBA")
    os.makedirs(a.out, exist_ok=True)
    fn = a.id + ".webp"
    dst = os.path.join(a.out, fn)
    im.save(dst, "WEBP", quality=a.quality, method=6, exact=True, alpha_quality=90)

    anx = a.anchor_x if a.anchor_x >= 0 else (ax_px - x0) / (x1 - x0)
    any_ = (ay_px - y0) / (y1 - y0)
    anx, any_ = min(1, max(0, anx)), min(1, max(0, any_))

    idx = os.path.join(a.out, "index.txt")
    lines = []
    if os.path.exists(idx):
        lines = [l for l in open(idx).read().splitlines() if l and not l.startswith("#")]
    lines = [l for l in lines if l.split(" ")[0] != a.id]
    lines.append(" ".join([a.id, a.kind, str(w), str(h), f"{anx:.4f}", f"{any_:.4f}", str(n),
                           str(cols), fn, a.licence]))
    order = ["headstone", "cross", "obelisk", "tree", "skel_rise", "skel_walk", "ground"]
    lines.sort(key=lambda l: (order.index(l.split(" ")[1]), l))
    open(idx, "w").write(HEADER + "\n".join(lines) + "\n")

    lj = os.path.join(a.out, "LICENCES.json")
    doc = json.load(open(lj)) if os.path.exists(lj) else {}
    doc[fn] = {"licence": a.licence, "author": a.author, "source": a.source, "title": a.title}
    json.dump(doc, open(lj, "w"), indent=2, sort_keys=True)
    open(lj, "a").write("\n")
    print(f"  {fn}: {w}x{h} x{n} frames ({cols} cols) {os.path.getsize(dst) / 1024:.0f} KB"
          f" anchor=({anx:.3f},{any_:.3f})")


if __name__ == "__main__":
    main()
