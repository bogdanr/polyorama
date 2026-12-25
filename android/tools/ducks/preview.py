"""A quick look without Blender: preview.py model.glb out.png [frame...]"""
import sys, io, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from PIL import Image, ImageDraw
from duckmodel import Duck
from poses import F
from moves import M
from scene import build
F = {**F, **M}; S = 4.0; W, H, CX, CY = 480, 460, 230, 260                         # wall pixels a centimetre


def draw(ms, tex):
    img = np.zeros((H, W, 3)); zb = np.full((H, W), 1e9)
    for n, v, f, uv, col in ms:
        P = np.stack([v[:, 0] * S + CX, CY - v[:, 2] * S, v[:, 1]], 1); T = P[f]
        nr = np.cross(v[f[:, 1]] - v[f[:, 0]], v[f[:, 2]] - v[f[:, 0]]); nr /= np.linalg.norm(nr, axis=1)[:, None] + 1e-9
        nr *= np.where(nr[:, 1:2] > 0, -1, 1); sh = np.clip(.45 + .6 * (nr @ np.array([.3, -.7, .65])), .3, 1.1)
        A = (T[:, 1, 0] - T[:, 0, 0]) * (T[:, 2, 1] - T[:, 0, 1]) - (T[:, 2, 0] - T[:, 0, 0]) * (T[:, 1, 1] - T[:, 0, 1])
        for k in np.where(abs(A) > 1e-6)[0]:
            t = T[k]; x0, y0 = np.maximum(np.floor(t[:, :2].min(0)), 0).astype(int); x1, y1 = np.ceil(t[:, :2].max(0)).astype(int) + 1
            x1 = min(x1, W); y1 = min(y1, H)
            if x0 >= x1 or y0 >= y1: continue
            X, Y = np.meshgrid(np.arange(x0, x1) + .5, np.arange(y0, y1) + .5)
            b = ((X - t[0, 0]) * (t[2, 1] - t[0, 1]) - (t[2, 0] - t[0, 0]) * (Y - t[0, 1])) / A[k]
            c = ((t[1, 0] - t[0, 0]) * (Y - t[0, 1]) - (X - t[0, 0]) * (t[1, 1] - t[0, 1])) / A[k]; a = 1 - b - c
            z = a * t[0, 2] + b * t[1, 2] + c * t[2, 2]; ok = (a >= -.01) & (b >= -.01) & (c >= -.01) & (z < zb[y0:y1, x0:x1])
            if not ok.any(): continue
            if uv is not None:
                q = np.stack([a, b, c], -1)[ok] @ uv[f[k]]; h = len(tex)
                px = tex[np.clip((q[:, 1] * h).astype(int), 0, h - 1), np.clip((q[:, 0] * h).astype(int), 0, h - 1)]
            elif col is not None: px = np.stack([a, b, c], -1)[ok] @ col[f[k]]
            else: px = np.ones((ok.sum(), 3)) * (.06 if n[0] == "e" else 1.4)
            img[y0:y1, x0:x1][ok] = px * sh[k]; zb[y0:y1, x0:x1][ok] = z[ok]
    return Image.fromarray((np.clip(img, 0, 1) * 255).astype("uint8"))


if __name__ == "__main__":
    d = Duck(sys.argv[1]); tex = np.asarray(Image.open(io.BytesIO(d.images[0])).convert("RGB")) / 255.0
    names = sys.argv[3:] or list(F); cols = min(6, len(names)); sheet = Image.new("RGB", (cols * W, (len(names) + cols - 1) // cols * H))
    for i, n in enumerate(names):
        ms, head = build(d, F[n]); im = draw(ms, tex); q = ImageDraw.Draw(im); q.text((6, 6), n, fill="white")
        if F[n]["kind"] in ("water", "dabble"): q.line([(0, CY), (W, CY)], fill=(0, 110, 200))
        sheet.paste(im, (i % cols * W, i // cols * H))
    sheet.save(sys.argv[2])
