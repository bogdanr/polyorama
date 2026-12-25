"""Packs the rendered poses: atlas.py <renders> <assets dir> <name> <sheet.png> [quality]   -> <name>.webp, <name>.txt, and a sheet
as a wall shows it (510 px a metre, on black). Crops, cuts at the water line, halves the picture, 4 clear px round each frame."""
import sys, os, json
import numpy as np
from PIL import Image, ImageDraw
src, dst, name, sheetf = sys.argv[1:5]; quality = int(sys.argv[5]) if len(sys.argv) > 5 else 86
C = json.load(open(src + "/frames.json")); I = C["frames"]; SS = C["ss"]; TPM = C["tpm"]
order = list(I)
B = 4


def waterline(a, y0, cm):
    """where a body meets the water, seen from a little above: a shallow arc, lower in the middle; the last centimetre over it wet and dark"""
    H, W = a.shape[:2]; on = a[max(0, y0 - 2):y0 + 1, :, 3].max(0) > .5; x = np.arange(W); end = np.full(W, float(y0)); xs = np.where(on)[0]
    if len(xs):
        for run in np.split(xs, np.where(np.diff(xs) > 1.2 * cm)[0] + 1):
            l, r = run[0], run[-1]; half = max(1, (r - l) / 2); u = np.clip((x[l:r + 1] - (l + r) / 2) / half, -1, 1); end[l:r + 1] += min(1.35 * cm, .16 * 2 * half) * (1 - u * u) ** .6
    yy = np.arange(H)[:, None]; up = (end[None] - yy) / cm; edge = 1.45 + .20 * np.sin(x / cm * .55) + .14 * np.sin(x / cm * 1.3 + 1) + .07 * np.sin(x / cm * 2.9)
    wet = np.clip((edge - up) / .8, 0, 1)[..., None]; wet = wet * wet * (3 - 2 * wet); c = a[..., :3]; dark = np.maximum(c ** 1.25 * np.array([.62, .66, .72]), np.minimum(c, .16)); c = c * (1 - wet) + dark * wet
    shine = (np.exp(-((up - .10) / .10) ** 2) * (.30 + .30 * np.sin(x / cm * 1.7) * np.sin(x / cm * .6 + 2)).clip(0, 1))[..., None]; a[..., :3] = c * (1 - shine) + np.array([.72, .90, 1]) * shine
    a[..., 3] *= np.clip(end[None] - yy + .5, 0, 1); return a


def load(n):
    im = Image.open("%s/%s.png" % (src, n)).convert("RGBA"); a = np.asarray(im).astype(np.float32) / 255; k = I[n]
    piv = k["pivot"]; TPM = k.get("texels", C["tpm"])
    if k.get("light"):                                             # water drawn before black: its light is its body
        a = a.copy(); q = (np.clip(a[..., :3].max(-1) - .03, 0, 1) / .97) ** .8; a[..., :3] = np.clip(a[..., :3] / np.maximum(a[..., :3].max(-1, keepdims=True), 1e-3), 0, 1); a[..., 3] = q
    if k.get("wet"): a = waterline(a.copy(), int(round(piv[1])), TPM / 100 * SS)
    elif "cut" in k: a = a.copy(); a[int(round(piv[1] + k["cut"] * TPM / 100 * SS)):] = 0   # cm below the pivot
    a[..., :3] *= a[..., 3:]                                       # premultiplied while it shrinks: no dark or light fringe
    h, w = a.shape[0] // SS * SS, a.shape[1] // SS * SS
    a = a[:h, :w].reshape(h // SS, SS, w // SS, SS, 4).mean((1, 3)); al = a[..., 3]
    ys, xs = np.where(al > .02); x0, x1, y0, y1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1; a = a[y0:y1, x0:x1]
    al = a[..., 3:]; rgb = np.where(al > .004, a[..., :3] / np.maximum(al, .004), 0)
    for _ in range(6):                                             # the colour runs on under the clear border
        m = (al[..., 0] > .02) if _ == 0 else m
        s = np.zeros_like(rgb); c = np.zeros(m.shape)
        for dy, dx in ((0, 1), (0, -1), (1, 0), (-1, 0)):
            r = np.roll(m, (dy, dx), (0, 1)); s += np.roll(rgb * m[..., None], (dy, dx), (0, 1)); c += r
        f = ~m & (c > 0); rgb[f] = (s[f] / c[f][:, None]); m = m | f
    im = Image.fromarray((np.clip(np.dstack([rgb, al]), 0, 1) * 255 + .5).astype("uint8"))
    p = (piv[0] / SS - x0, piv[1] / SS - y0); hd = k.get("head")
    h = (p[0] + hd[0] * TPM / 100, p[1] - hd[1] * TPM / 100) if hd else p
    return im, p, h


FR = {n: load(n) for n in order}


def pack(width):                                                   # largest first, each into the free corner it fits best
    best = None
    for key in (lambda n: -FR[n][0].height, lambda n: -FR[n][0].width * FR[n][0].height, lambda n: -max(FR[n][0].size)):
        free = [(0, 0, width, 9999)]; at = {}; low = 0
        for n in sorted(order, key=key):
            w, h = FR[n][0].size; w += 2 * B; h += 2 * B
            x, y = min((q[1] + h, q[0], q[1]) for q in free if q[2] >= w and q[3] >= h)[1:]; at[n] = (x + B, y + B); low = max(low, y + h); new = []
            for fx, fy, fw, fh in free:
                if x >= fx + fw or x + w <= fx or y >= fy + fh or y + h <= fy: new.append((fx, fy, fw, fh)); continue
                new += [q for q in ((fx, fy, x - fx, fh), (x + w, fy, fx + fw - x - w, fh), (fx, fy, fw, y - fy), (fx, y + h, fw, fy + fh - y - h)) if q[2] > 0 and q[3] > 0]
            new = list(set(new)); free = [q for q in new if not any(o != q and o[0] <= q[0] and o[1] <= q[1] and o[0] + o[2] >= q[0] + q[2] and o[1] + o[3] >= q[1] + q[3] for o in new)]
        if best is None or low < best[1]: best = (at, low)
    return best


wide = max(f[0].width for f in FR.values()) + 2 * B
W, (at, H) = min(((w, pack(w)) for w in range(max(wide, 1024), 2049, 32)), key=lambda t: (t[1][1] > 2048, t[0] * t[1][1]))
H = (H + 3) // 4 * 4; assert H <= 2048, (W, H)
A = Image.new("RGBA", (W, H))
for n in order: A.paste(FR[n][0], at[n])
os.makedirs(dst, exist_ok=True); f = "%s/%s.webp" % (dst, name); A.save(f, quality=quality, method=6, alpha_quality=int(os.environ.get("ALPHA", 95)), exact=False)
L = ["atlas %s.webp %d %d" % (name, W, H), "scale %d" % TPM]
for n in order:
    im, p, h = FR[n]; L.append("f %s %d %d %d %d %.1f %.1f %.1f %.1f" % (n, *at[n], *im.size, *p, *h))
    if "texels" in I[n]: L.append("s %s %d" % (n, I[n]["texels"]))     # drawn at its own scale
    if "line" in I[n]: L.append("line %s %.1f" % (n, p[1] + I[n]["line"] * TPM / 100))
open("%s/%s.txt" % (dst, name), "w").write("\n".join(L) + "\n")
print(f, W, H, os.path.getsize(f) // 1024, "KB,", len(order), "frames")
# the sheet is cut from the packed file, by the index: what the game will see
A = Image.open(f).convert("RGBa"); rows = [[]]; x = 0
for n in order:
    w, h = FR[n][0].size; WALL = 510 / I[n].get("texels", TPM); im = A.crop((at[n][0], at[n][1], at[n][0] + w, at[n][1] + h)).resize((max(1, round(w * WALL)), max(1, round(h * WALL))), Image.LANCZOS).convert("RGBA")
    if x + im.width + 24 > 1900 and rows[-1]: rows.append([]); x = 0
    rows[-1].append((n, im, x)); x += max(im.width, 60) + 24
S = Image.new("RGB", (max(1900, max(r[-1][2] + r[-1][1].width + 16 for r in rows)), sum(max(i.height for _, i, _ in r) + 26 for r in rows))); d = ImageDraw.Draw(S); y = 0
for r in rows:
    h = max(i.height for _, i, _ in r) + 26
    for n, im, x in r: S.paste(im, (x + 8, y + h - im.height - 4), im); d.text((x + 8, y + h - im.height - 18), n, fill=(150, 150, 150))
    y += h
S.save(sheetf)
