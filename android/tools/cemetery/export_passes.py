"""Albedo + normal atlases from pass renders (round 2: the app relights every sprite).

    python3 -I export_passes.py --src DIR --out ASSETS --id ID --kind KIND [--scale 0.5]
        [--height H] [--cols C] [--albedo 0.55] [--sat 1.0] [--normal-scale 0.5]
        [--quality 80] [--nquality 80] --licence L --author A --source URL --title T

Input: DIR/f_NNNN.npz (float16 `albedo` linear RGB = diffuse colour x AO, `normal` camera space
x right / y up / z towards the camera, `alpha`) + DIR/meta.json (`px`, `anchor_px`).
  * one crop box for all frames (union of alpha), so the fixed camera is kept per strip;
  * either a fixed --scale (strips: the same factor for every strip keeps one px-per-metre) or
    --height (props: per-frame height in px);
  * albedo: one gain per sprite so the median sRGB luminance of opaque pixels = --albedo,
    optional desaturation (--sat), encoded sRGB, straight alpha, colour bled 4 px under alpha 0;
  * normal: premultiplied resize, renormalised, rgb = 0.5 + 0.5 n, alpha copied; empty pixels
    (0.5, 0.5, 1); optionally at a fraction of the albedo size (--normal-scale, same grid);
  * writes ID.webp, ID_n.webp, updates index.txt (v2) and LICENCES.json, and saves
    DIR/relit_NNNN.png previews: albedo * (0.15 + 0.85 max(n.L, 0)), L = norm(-0.6, 0.5, 0.6).
"""
import argparse, glob, json, math, os
import numpy as np
from PIL import Image

HEADER = ("# polyorama cemetery sprite index v2\n"
          "# id kind w h anchorX anchorY frames cols file normal licence\n")
ORDER = ["headstone", "cross", "obelisk", "tree", "skel_emerge", "skel_walk", "ground"]
L = np.array([-0.6, 0.5, 0.6], np.float32); L /= np.linalg.norm(L)


def srgb(x):
    x = np.clip(x, 0, 1)
    return np.where(x <= 0.0031308, 12.92 * x, 1.055 * np.power(x, 1 / 2.4) - 0.055)


def rs(ch, w, h):
    return np.asarray(Image.fromarray(np.ascontiguousarray(ch, np.float32), "F").resize((w, h), Image.LANCZOS))


def resize_pm(rgb, al, w, h):
    pm = [rs(rgb[..., i] * al, w, h) for i in range(rgb.shape[-1])]
    a2 = np.clip(rs(al, w, h), 0, 1)
    out = np.stack(pm, -1) / np.maximum(a2, 1e-4)[..., None]
    out[a2 < 1e-4] = 0
    return out, a2


def bleed(rgb, a, px=4):
    rgb = rgb.copy(); known = a > 0.004
    for _ in range(px):
        acc = np.zeros_like(rgb); cnt = np.zeros(a.shape, np.float32)
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                k = np.roll(np.roll(known, dy, 0), dx, 1)
                acc += np.roll(np.roll(rgb * known[..., None], dy, 0), dx, 1); cnt += k
        new = (~known) & (cnt > 0)
        rgb[new] = acc[new] / cnt[new][:, None]; known |= new
    rgb[~known] = 0
    return rgb


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True); ap.add_argument("--out", required=True)
    ap.add_argument("--id", required=True); ap.add_argument("--kind", required=True, choices=ORDER)
    ap.add_argument("--scale", type=float, default=0); ap.add_argument("--height", type=int, default=0)
    ap.add_argument("--cols", type=int, default=0)
    ap.add_argument("--albedo", type=float, default=0.35)
    ap.add_argument("--sat", type=float, default=1.0)
    ap.add_argument("--normal-scale", type=float, default=1.0)
    ap.add_argument("--quality", type=int, default=80); ap.add_argument("--nquality", type=int, default=80)
    ap.add_argument("--pad", type=int, default=2)
    ap.add_argument("--licence", required=True); ap.add_argument("--author", required=True)
    ap.add_argument("--source", required=True); ap.add_argument("--title", required=True)
    a = ap.parse_args()

    meta = json.load(open(os.path.join(a.src, "meta.json")))
    files = sorted(glob.glob(os.path.join(a.src, "f_*.npz")))
    fr = [np.load(f) for f in files]
    fr = [{k: d[k].astype(np.float32) for k in ("albedo", "normal", "alpha")} for d in fr]
    H0, W0 = fr[0]["alpha"].shape
    amax = np.max([d["alpha"] for d in fr], 0)
    ys, xs = np.nonzero(amax > 2 / 255)
    x0, x1, y0, y1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1
    ax, ay = meta["anchor_px"]
    if a.kind not in ("skel_emerge",):
        y1 = max(y1, min(H0, int(math.ceil(ay))))
    if a.kind == "skel_emerge":                     # keep the ground line inside the frame
        y0 = min(y0, int(ay) - 1); y1 = max(y1, int(math.ceil(ay)) + 1)
    x0 = max(0, x0 - a.pad); x1 = min(W0, x1 + a.pad); y0 = max(0, y0 - a.pad); y1 = min(H0, y1 + a.pad)
    s = a.scale if a.scale > 0 else a.height / (y1 - y0)
    w, h = max(1, round((x1 - x0) * s)), max(1, round((y1 - y0) * s))
    nw, nh = max(1, round(w * a.normal_scale)), max(1, round(h * a.normal_scale))

    # albedo gain (one per sprite) from the median luminance of opaque pixels
    lum = np.concatenate([(d["albedo"] @ np.array([0.2126, 0.7152, 0.0722], np.float32))[d["alpha"] > 0.9]
                          for d in fr])
    med = float(np.median(srgb(lum))) if lum.size else 0.5
    # find a linear gain g with median(srgb(g*lum)) = target (monotone: bisection)
    lo_, hi_ = 0.05, 20.0
    for _ in range(40):
        g = math.sqrt(lo_ * hi_)
        if np.median(srgb(g * lum)) < a.albedo: lo_ = g
        else: hi_ = g
    print(f"  {a.id}: albedo median {med:.3f} -> {a.albedo} (gain {g:.2f}), frame {w}x{h}, normal {nw}x{nh}")

    alb_t, nrm_t, rel_t = [], [], []
    for d in fr:
        al = d["alpha"][y0:y1, x0:x1]
        c = d["albedo"][y0:y1, x0:x1] * g
        if a.sat != 1.0:
            gr = (c @ np.array([0.2126, 0.7152, 0.0722], np.float32))[..., None]
            c = gr + (c - gr) * a.sat
        c = srgb(c)
        c2, a2 = resize_pm(c, al, w, h)
        alb_t.append(np.concatenate([bleed(np.clip(c2, 0, 1), a2), a2[..., None]], -1))
        nn = d["normal"][y0:y1, x0:x1]
        n2, an = resize_pm(nn, al, nw, nh)
        n2 /= np.maximum(np.linalg.norm(n2, axis=-1, keepdims=True), 1e-6)
        n2[an < 0.004] = (0, 0, 1)
        nrm_t.append(np.concatenate([0.5 + 0.5 * n2, an[..., None]], -1))
        # relit preview at albedo size
        n3, _ = resize_pm(nn, al, w, h)
        n3 /= np.maximum(np.linalg.norm(n3, axis=-1, keepdims=True), 1e-6)
        sh = 0.15 + 0.85 * np.maximum(n3 @ L, 0)
        rel_t.append(np.concatenate([np.clip(c2, 0, 1) * sh[..., None], a2[..., None]], -1))

    n = len(fr); cols = a.cols or n; rows = (n + cols - 1) // cols

    def atlas(tiles, fw, fh):
        sh = np.zeros((rows * fh, cols * fw, 4), np.float32)
        for i, t in enumerate(tiles):
            r, k = divmod(i, cols); sh[r * fh:(r + 1) * fh, k * fw:(k + 1) * fw] = t
        return Image.fromarray(np.round(np.clip(sh, 0, 1) * 255).astype(np.uint8), "RGBA")

    os.makedirs(a.out, exist_ok=True)
    fa, fn_ = a.id + ".webp", a.id + "_n.webp"
    atlas(alb_t, w, h).save(os.path.join(a.out, fa), "WEBP", quality=a.quality, method=6, exact=True, alpha_quality=90)
    natl = atlas(nrm_t, nw, nh)
    natl.save(os.path.join(a.out, fn_), "WEBP", quality=a.nquality, method=6, exact=True, alpha_quality=90)
    for i, t in enumerate(rel_t):
        Image.fromarray(np.round(np.clip(t, 0, 1) * 255).astype(np.uint8), "RGBA").save(
            os.path.join(a.src, "relit_%04d.png" % (i + 1)))

    anx = (ax - x0) / (x1 - x0); any_ = (ay - y0) / (y1 - y0)
    idx = os.path.join(a.out, "index.txt")
    lines = [l for l in open(idx).read().splitlines() if l and not l.startswith("#")] if os.path.exists(idx) else []
    lines = [l for l in lines if l.split(" ")[0] != a.id]
    lines.append(" ".join([a.id, a.kind, str(w), str(h), f"{anx:.4f}", f"{any_:.4f}", str(n), str(cols),
                           fa, fn_, a.licence]))
    lines.sort(key=lambda l: (ORDER.index(l.split(" ")[1]), l))
    open(idx, "w").write(HEADER + "\n".join(lines) + "\n")
    lj = os.path.join(a.out, "LICENCES.json")
    doc = json.load(open(lj)) if os.path.exists(lj) else {}
    for f, t in ((fa, a.title), (fn_, a.title + " (normal map)")):
        doc[f] = {"licence": a.licence, "author": a.author, "source": a.source, "title": t}
    json.dump(doc, open(lj, "w"), indent=2, sort_keys=True); open(lj, "a").write("\n")
    print(f"  {fa}: {os.path.getsize(os.path.join(a.out, fa)) / 1024:.0f} KB, {fn_}: "
          f"{os.path.getsize(os.path.join(a.out, fn_)) / 1024:.0f} KB, anchor ({anx:.3f},{any_:.3f})")


if __name__ == "__main__":
    main()
