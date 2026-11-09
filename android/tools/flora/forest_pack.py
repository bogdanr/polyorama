"""Finish a forest_still.py render (plan flora-jungle v4, J15): film grade, the sun star, the sway field.

    python3 -I forest_pack.py pano  <beauty.png> <mask.png> [--out DIR]   -> DIR/forest_pano.webp, forest_sway.webp
    python3 -I forest_pack.py still <beauty.png> <out.jpg> [--mask mask.png --sway sway.png]

DIR defaults to the flora library on DATA (published by publish.py as pack forest_pano).

- The grade: the sun star where its disc peeks past the trunk (forest_still.py writes where, and how
  much of it shows, to <beauty>.json), halation round the bright gap, shadows a touch teal, the lit
  moss towards lime. A still also gets a vignette and grain; a panorama does not (each wall adds
  its own grain, live), and its blurs wrap round the seam.
- The sway field, from the canopy mask (--pass mask: coverage of what sways in R, its sway weight in
  G and its tree's phase in B, both times coverage): smooth on purpose, so the sky gaps between
  branches move with their crown and warping the picture by it never tears a branch from its gaps.
  Out: R = sway amplitude, G = phase, B = canopy coverage; half the picture's size.
"""
import argparse, json, math, os
import numpy as np
from PIL import Image

LIBRARY = "/mnt/nvme0n1p6/hy300/flora/library"
LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)


def blur(ch, sigma, wrap):
    """Separable Gaussian of a 2D float array; columns wrap round for a panorama."""
    r = max(1, int(3 * sigma))
    k = np.exp(-0.5 * (np.arange(-r, r + 1) / sigma) ** 2).astype(np.float32)
    k /= k.sum()
    p = np.pad(ch, ((r, r), (0, 0)), mode="edge")
    p = sum(k[i] * p[i:i + ch.shape[0], :] for i in range(2 * r + 1))
    p = np.pad(p, ((0, 0), (r, r)), mode="wrap" if wrap else "edge")
    return sum(k[i] * p[:, i:i + ch.shape[1]] for i in range(2 * r + 1))


def blur_rgb(x, sigma, wrap):
    # Blur a downscaled copy (big sigmas on 6k pictures), then scale back up.
    h, w, _ = x.shape
    f = max(1, int(sigma / 4))
    small = np.asarray(Image.fromarray((np.clip(x, 0, 1) * 255).astype(np.uint8)).resize((max(1, w // f), max(1, h // f)), Image.BOX)).astype(np.float32) / 255
    b = np.stack([blur(small[..., c], sigma / f, wrap) for c in range(3)], -1)
    return np.asarray(Image.fromarray((np.clip(b, 0, 1) * 255).astype(np.uint8)).resize((w, h), Image.BILINEAR)).astype(np.float32) / 255


# AgX (Blender's view transform), as the minimal reference shader writes it: inset, log2 encoding,
# a sigmoid, outset; then a contrast curve standing in for the "Medium High Contrast" look.
AGX = np.array([[0.842479062253094, 0.0423282422610123, 0.0423756549057051],
                [0.0784335999999992, 0.878468636469772, 0.0784336],
                [0.0792237451477643, 0.0791661274605434, 0.879142973793104]], np.float32)
AGX_INV = np.array([[1.19687900512017, -0.0528968517574562, -0.0529716355144438],
                    [-0.0980208811401368, 1.15190312990417, -0.0980434501171241],
                    [-0.0990297440797205, -0.0989611768448433, 1.15107367264116]], np.float32)
EV0, EV1 = -12.47393, 4.026069


def agx(lin, contrast):
    v = np.maximum(lin @ AGX, 1e-10)
    v = (np.clip(np.log2(v), EV0, EV1) - EV0) / (EV1 - EV0)
    v2 = v * v; v4 = v2 * v2
    v = 15.5 * v4 * v2 - 40.14 * v4 * v + 31.96 * v4 - 6.868 * v2 * v + 0.4298 * v2 + 0.1191 * v - 0.00232
    v = np.clip(v @ AGX_INV, 0, 1)
    # the look: more contrast round the middle grey
    return np.clip(0.5 + (v - 0.5) * contrast, 0, 1) if contrast != 1 else v


def tone(npy, exposure, back_stops, contrast):
    """Scene-linear panorama -> display: [exposure] stops overall, opening up by [back_stops] towards the
    bearing opposite the sun (smoothly: (1 - cos) / 2), so every wall shows its forest."""
    lin = np.load(npy).astype(np.float32)
    h, w, _ = lin.shape
    lon = (np.arange(w, dtype=np.float32) / w - 0.5) * 2 * np.pi
    stops = exposure + back_stops * (1 - np.cos(lon)) / 2
    lin *= (2.0 ** stops)[None, :, None]
    return agx(lin, contrast)


def grade(src, pano, tone_args=None):
    if src.endswith(".npy"):
        x = tone(src, *tone_args)
    else:
        x = np.asarray(Image.open(src).convert("RGB")).astype(np.float32) / 255.0
    h, w, _ = x.shape
    meta_p = os.path.splitext(src)[0] + ".json"
    x = x.copy()
    if os.path.exists(meta_p):
        m = json.load(open(meta_p))
        vis = m.get("vis", 0)
        cx, cy = m.get("peek", m["sun"])
        cx, cy = cx * w, cy * h
        if vis > 0.01:
            s = h / 1080.0 if not pano else w / 6480.0   # star size in this picture's pixels
            R = int(80 * s) + 4
            x0, x1, y0, y1 = int(cx) - R, int(cx) + R, max(0, int(cy) - R), min(h, int(cy) + R)
            yy, xx = np.mgrid[y0:y1, x0:x1].astype(np.float32)
            dx, dy = xx - cx, yy - cy
            r = np.sqrt(dx * dx + dy * dy)
            a = math.sqrt(vis)
            star = 2.2 * a * np.exp(-(r / (2.2 * s)) ** 2) + 0.7 * a * np.exp(-(r / (9 * s)) ** 2) + 0.18 * a * np.exp(-r / (40 * s))
            ang = np.arctan2(dy, dx)
            for k in range(6):                  # six aperture spikes
                t = math.radians(18 + k * 60)
                dd = np.abs(np.sin(ang - t)) * r
                along = np.cos(ang - t) * r
                star += 0.5 * a * np.exp(-(dd / (0.9 * s)) ** 2) * np.exp(-np.maximum(along, 0) / (55 * s)) * (along > 0)
            cols = np.arange(x0, x1) % w
            patch = x[y0:y1][:, cols]
            patch = 1 - (1 - patch) * (1 - np.clip(star, 0, 1)[..., None] * np.array([1.0, 0.95, 0.85], np.float32))
            x[y0:y1, cols] = patch
    # halation: bright parts bleed warm into the dark round them
    lum = x @ LUMA
    hi = np.clip((lum - 0.75) / 0.25, 0, 1)[..., None] * x
    ref = h if pano else w
    glow = (0.35 * blur_rgb(hi, ref * 0.006 * (1.8 if pano else 1), pano) + 0.45 * blur_rgb(hi, ref * 0.03 * (1.8 if pano else 1), pano))
    glow *= np.array([1.0, 0.93, 0.82], np.float32)
    x = 1 - (1 - x) * (1 - glow)
    lum = (x @ LUMA)[..., None]
    x = x + (1 - lum) ** 3 * np.array([-0.006, 0.004, 0.004]) + lum ** 2 * np.array([0.02, 0.008, -0.02])
    g = np.clip((x[..., 1] - x[..., 2]) * 6, 0, 1)[..., None] * np.clip(lum * 3, 0, 1)
    x = x + g * np.array([0.025, 0.02, -0.01])
    if not pano:
        yy, xx = np.mgrid[0:h, 0:w]
        r = np.sqrt(((xx - w / 2) / (w / 2)) ** 2 + ((yy - h / 2) / (h / 2)) ** 2)
        x *= (1 - 0.18 * np.clip(r - 0.5, 0, 1) ** 1.5)[..., None]
        rng = np.random.default_rng(1)
        x += (rng.standard_normal((h, w, 1)).astype(np.float32) * 0.012) * (0.4 + 0.6 * (1 - lum))
    return Image.fromarray((np.clip(x, 0, 1) * 255 + 0.5).astype(np.uint8))


def sway(mask, W, wrap):
    arr = np.asarray(Image.open(mask)).astype(np.float32)
    arr = (arr / (65535.0 if arr.max() > 255 else 255.0))[..., :3]
    lin = np.where(arr <= 0.04045, arr / 12.92, ((arr + 0.055) / 1.055) ** 2.4)   # saved sRGB-encoded
    h0, w0 = lin.shape[:2]
    H = round(h0 * W / w0)
    small = lambda ch: np.asarray(Image.fromarray(ch.astype(np.float32), mode="F").resize((W, H), Image.BOX))
    cov, sw, ph = small(lin[..., 0]), small(lin[..., 1]), small(lin[..., 2])
    s = H / 540.0
    bc = blur(cov, 4 * s, wrap)
    amp = blur(sw, 4 * s, wrap) / np.maximum(bc, 0.3)
    amp *= np.clip((blur(cov, 8 * s, wrap) - 0.04) / 0.25, 0, 1)
    phase = blur(ph, 6 * s, wrap) / np.maximum(blur(cov, 6 * s, wrap), 1e-3)
    out = np.stack([np.clip(amp, 0, 1), np.clip(phase, 0, 1), np.clip(bc, 0, 1)], -1)
    print("sway %dx%d amp max %.2f mean %.3f" % (W, H, out[..., 0].max(), out[..., 0].mean()))
    return Image.fromarray((out * 255 + 0.5).astype(np.uint8))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("mode", choices=["pano", "still"])
    ap.add_argument("beauty")
    ap.add_argument("second")          # pano: the mask; still: the output picture
    ap.add_argument("--out", default=LIBRARY)
    ap.add_argument("--mask", default="")
    ap.add_argument("--sway", default="")
    ap.add_argument("--quality", type=int, default=90)
    ap.add_argument("--exposure", type=float, default=-1.6)    # stops, as forest_still.py's --exposure
    ap.add_argument("--back", type=float, default=2.5)         # stops more on the wall opposite the sun
    ap.add_argument("--contrast", type=float, default=1.12)
    a = ap.parse_args()
    if a.mode == "pano":
        g = grade(a.beauty, True, (a.exposure, a.back, a.contrast))
        os.makedirs(a.out, exist_ok=True)
        p = os.path.join(a.out, "forest_pano.webp")
        g.save(p, "WEBP", quality=a.quality, method=6)
        sp = os.path.join(a.out, "forest_sway.webp")
        sway(a.second, g.width // 2, True).save(sp, "WEBP", lossless=True)
        print("wrote %s (%d KB), %s (%d KB)" % (p, os.path.getsize(p) // 1024, sp, os.path.getsize(sp) // 1024))
    else:
        grade(a.beauty, False, (a.exposure, 0.0, a.contrast)).save(a.second, quality=95)
        if a.mask and a.sway:
            im = Image.open(a.beauty)
            sway(a.mask, im.width // 2, False).save(a.sway)
        print("wrote", a.second)


if __name__ == "__main__":
    main()
