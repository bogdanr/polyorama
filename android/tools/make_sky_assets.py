#!/usr/bin/env python3
"""
Builds the sky assets shipped in the agent APK (plan light-fixtures v7, step 0.2).

Only the Moon uses a real map: the Sun's surface and the background planets are procedural on
the sphere (no APK cost, no seams). Sources, all from NASA's Scientific Visualization Studio
"CGI Moon Kit" (https://svs.gsfc.nasa.gov/4720, public domain, credit: NASA's Scientific
Visualization Studio; LRO LROC WAC colour mosaic, LRO LOLA elevation):

  lroc_color_16bit_srgb_4k.tif   colour map, 4096x2048, sRGB
  ldem_16_uint.tif                elevation, 16 px/deg, uint16 half-metres + 20000

Output in android/agent/src/main/assets/sky/ (pre-commit cap: <= 512 KB per file):
  moon_albedo.webp  2048x1024 RGB, lossy (sRGB albedo)
  moon_height.webp  1024x512 grey, *lossless*: high-passed elevation (local relief only, what
                    shading needs), 128 = 0, RELIEF_M metres per step. Lossless because the
                    shader differentiates it: compression noise would show as fake relief.

Usage (tooling and sources stay on the DATA partition, never in the repo):
  python3 make_sky_assets.py <src-dir> <assets-dir>
"""
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image

W, H = 2048, 1024
# Must match MoonDraw.RELIEF_M (metres per alpha step).
RELIEF_M = 40.0
HIGHPASS_SIGMA_PX = 40.0  # ~210 km at 5.3 km/px: keeps craters and rims, drops the basins' tilt
MAX_BYTES = 512 * 1024


def blur(a: np.ndarray, sigma: float) -> np.ndarray:
    """Gaussian blur by FFT: wraps in longitude (correct), mirrored in latitude."""
    h, w = a.shape
    m = np.concatenate([a, a[::-1]], axis=0)  # mirror over the pole: no seam at the top/bottom
    fy = np.fft.fftfreq(2 * h)[:, None]
    fx = np.fft.fftfreq(w)[None, :]
    g = np.exp(-2 * (np.pi * sigma) ** 2 * (fx ** 2 + fy ** 2))
    return np.real(np.fft.ifft2(np.fft.fft2(m) * g))[:h]


def magick(*args: str) -> None:
    subprocess.run(["magick", *args], check=True)


def main(src: Path, out: Path) -> None:
    tmp = src / "build"
    tmp.mkdir(exist_ok=True)
    alb_png, dem_png = tmp / "albedo.png", tmp / "dem16.png"
    magick(str(src / "lroc_color_16bit_srgb_4k.tif"), "-filter", "Lanczos", "-resize", f"{W}x{H}!",
           "-depth", "8", str(alb_png))
    magick(str(src / "ldem_16_uint.tif"), "-filter", "Lanczos", "-resize", f"{W}x{H}!",
           "-depth", "16", "-define", "png:bit-depth=16", str(dem_png))

    albedo = np.asarray(Image.open(alb_png).convert("RGB"))
    dem = np.asarray(Image.open(dem_png)).astype(np.float64)
    metres = (dem - 20000.0) * 0.5
    local = metres - blur(metres, HIGHPASS_SIGMA_PX)
    q = np.clip(np.round(local / RELIEF_M) + 128, 0, 255).astype(np.uint8)
    clipped = np.mean((local / RELIEF_M < -128) | (local / RELIEF_M > 127)) * 100
    print(f"relief: p0.1={np.percentile(local, 0.1):.0f} m p99.9={np.percentile(local, 99.9):.0f} m, "
          f"clipped {clipped:.3f}% of pixels")

    out.mkdir(parents=True, exist_ok=True)
    alb_rgb = tmp / "albedo_rgb.png"
    Image.fromarray(albedo, "RGB").save(alb_rgb)
    h_png = tmp / "height_1k.png"
    Image.fromarray(q, "L").resize((W // 2, H // 2), Image.LANCZOS).save(h_png)

    def check(dst: Path) -> None:
        size = dst.stat().st_size
        print(f"{dst}: {size / 1024:.0f} KB")
        if size > MAX_BYTES:
            sys.exit(f"{dst.name} is over the 512 KB pre-commit cap")

    dst = out / "moon_albedo.webp"
    subprocess.run(["cwebp", "-quiet", "-q", "88", "-m", "6", "-sharp_yuv", str(alb_rgb), "-o", str(dst)], check=True)
    check(dst)
    dst = out / "moon_height.webp"
    subprocess.run(["cwebp", "-quiet", "-lossless", "-z", "9", str(h_png), "-o", str(dst)], check=True)
    check(dst)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(Path(sys.argv[1]), Path(sys.argv[2]))
