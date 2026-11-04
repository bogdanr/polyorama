#!/usr/bin/env python3
"""
Builds the Sun's H-alpha surface map shipped in the agent APK (owner 2026-11-03: "make the sun
look photorealistic"), the way the Moon uses NASA's maps (make_sky_assets.py).

Source: full-disc H-alpha images of the NSO Global Oscillation Network Group (GONG), freely
available with this acknowledgement: "data acquired by GONG instruments operated by NISP/NSO/AURA/
NSF with contribution from NOAA" (https://gong2.nso.edu/HA/hag/). Four images about a week apart
(the Sun turns ~92 degrees a week as seen from Earth), so every longitude was seen near the
centre of the disc in one of them.

Per image: find the disc (circle fit on the limb), divide out its limb darkening and haze (a wide
masked blur), so only the chromosphere's own structure stays (network, fibrils, plage, filaments,
spots). Then reproject to an equirectangular map: each map point takes the images that saw it,
weighted towards the one that saw it most face-on.

Output in android/agent/src/main/assets/sky/ (pre-commit cap: <= 512 KB per file):
  sun_halpha.webp  2048x1024 grey, lossy: 128 = the quiet chromosphere, structure +-.

Usage (sources stay on the DATA partition, never in the repo):
  python3 make_sun_assets.py <out-dir> <img1.jpg> <img2.jpg> ... (in time order, ~7 days apart)
"""
import sys
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
from PIL import Image

W, H = 2048, 1024
SYNODIC_DAYS = 27.2753
MAX_BYTES = 512 * 1024


def when(path: Path) -> float:
    s = path.name.split("_")[-1][:14] if "_" in path.name else path.name[:14]
    digits = "".join(ch for ch in path.stem if ch.isdigit())
    stamp = digits[:14] if len(digits) >= 14 else digits[:8] + "120000"
    return datetime.strptime(stamp, "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc).timestamp() / 86400.0


def disc(a: np.ndarray):
    """Centre and radius of the solar disc: the steepest fall along rays from the image centre."""
    h, w = a.shape
    cx0, cy0 = w / 2, h / 2
    pts = []
    for ang in np.linspace(0, 2 * np.pi, 180, endpoint=False):
        r = np.arange(int(0.30 * w), int(0.49 * w))
        x = (cx0 + r * np.cos(ang)).astype(int); y = (cy0 + r * np.sin(ang)).astype(int)
        v = a[y, x].astype(float)
        v = np.convolve(v, np.ones(5) / 5, mode="same")
        d = np.diff(v)
        i = int(np.argmin(d[5:-5])) + 5
        pts.append((x[i], y[i]))
    p = np.array(pts, float)
    # Algebraic circle fit, then drop outliers (prominences, text) and refit.
    for _ in range(3):
        A = np.c_[2 * p[:, 0], 2 * p[:, 1], np.ones(len(p))]
        b = (p ** 2).sum(1)
        cx, cy, c = np.linalg.lstsq(A, b, rcond=None)[0]
        r = np.sqrt(c + cx * cx + cy * cy)
        res = np.abs(np.hypot(p[:, 0] - cx, p[:, 1] - cy) - r)
        p = p[res < max(3.0, np.percentile(res, 70))]
    return cx, cy, r * 0.995  # just inside the bright limb line


def flatten(a: np.ndarray, cx: float, cy: float, r: float) -> np.ndarray:
    h, w = a.shape
    yy, xx = np.mgrid[0:h, 0:w]
    rr = np.hypot(xx - cx, yy - cy) / r
    m = (rr < 0.985).astype(np.float32)
    def blur(x, s):
        # Gaussian blur by FFT (zero-padded, so the edges do not wrap).
        ph, pw = h + int(4 * s), w + int(4 * s)
        fy = np.fft.fftfreq(ph)[:, None]; fx = np.fft.rfftfreq(pw)[None, :]
        g = np.exp(-2 * (np.pi * s) ** 2 * (fx * fx + fy * fy))
        X = np.fft.rfft2(x, s=(ph, pw))
        return np.fft.irfft2(X * g, s=(ph, pw))[:h, :w].astype(np.float32)
    s = r * 0.045  # wide: limb darkening and haze, not the network
    big = blur(a * m, s) / np.maximum(blur(m, s), 1e-3)
    out = np.where(m > 0, a / np.maximum(big, 1e-3), 1.0)
    return out, rr


def main():
    out = Path(sys.argv[1])
    srcs = [Path(p) for p in sys.argv[2:]]
    t0 = when(srcs[0])
    lon = (np.arange(W) + 0.5) / W * 2 * np.pi - np.pi           # map longitude, -pi..pi
    lat = np.pi / 2 - (np.arange(H) + 0.5) / H * np.pi           # +pi/2 at the top
    LON, LAT = np.meshgrid(lon, lat)
    acc = np.zeros((H, W), np.float64)
    wsum = np.zeros((H, W), np.float64)
    best = np.zeros((H, W), np.float64)
    for p in srcs:
        a = np.asarray(Image.open(p).convert("L"), np.float32)
        cx, cy, r = disc(a)
        f, _ = flatten(a, cx, cy, r)
        # Contrast: the quiet network spans about +-6 %: map +-15 % to the full byte.
        f = np.clip((f - 1.0) / 0.20, -1, 1)
        # This image's central meridian in map longitude: the Sun turns west (x grows) over time.
        L = -2 * np.pi * (when(p) - t0) / SYNODIC_DAYS
        d = LON - L
        x = np.cos(LAT) * np.sin(d)
        y = np.sin(LAT)
        face = np.cos(LAT) * np.cos(d)                         # mu: 1 at disc centre
        ix = cx + x * r
        iy = cy - y * r                                        # image rows go down, north up
        ok = (face > 0.12)
        xi = np.clip(ix, 0, a.shape[1] - 1.001); yi = np.clip(iy, 0, a.shape[0] - 1.001)
        x0 = np.floor(xi).astype(int); y0 = np.floor(yi).astype(int)
        fx = xi - x0; fy = yi - y0
        v = (f[y0, x0] * (1 - fx) * (1 - fy) + f[y0, x0 + 1] * fx * (1 - fy) +
             f[y0 + 1, x0] * (1 - fx) * fy + f[y0 + 1, x0 + 1] * fx * fy)
        wgt = np.where(ok, np.maximum(face, 0) ** 6, 0.0)
        best = np.maximum(best, np.where(ok, face, 0.0))
        acc += v * wgt
        wsum += wgt
        print(f"{p.name}: disc ({cx:.0f}, {cy:.0f}) r {r:.0f}, central meridian {np.degrees(L):.0f} deg")
    m = acc / np.maximum(wsum, 1e-9)
    # Seen only near a limb (the poles, foreshortened and darkened there): fade to the quiet
    # chromosphere. On the wall the poles sit near the limb anyway.
    m = np.where(wsum > 1e-6, m, 0.0) * np.clip((best - 0.30) / 0.25, 0, 1) ** 2
    img = Image.fromarray(np.clip(128 + m * 127, 0, 255).astype(np.uint8), "L")
    out.mkdir(parents=True, exist_ok=True)
    dst = out / "sun_halpha.webp"
    for q in (82, 74, 66, 58, 50, 42):
        img.save(dst, "WEBP", quality=q, method=6)
        if dst.stat().st_size <= MAX_BYTES:
            break
    print(f"{dst}: {dst.stat().st_size / 1024:.0f} KB")


if __name__ == "__main__":
    main()
