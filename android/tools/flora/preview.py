#!/usr/bin/env python3
"""Host preview of the Jungle walls (plan flora-jungle v4, P0).

Composites the layout that FloraTest.dumpPreviewWhenAsked writes (the real FloraScene, the real
index) the way FloraDraw draws it: back to front, night mist (dim + cool with distance), mip-like blur, the sprite
grade (saturation, gamma 1.15, highlight roll-off) and the closed vignette. No wind, glow pools
or moss mounds: this is for judging the arrangement and scale, not the final light.

    FLORA_PREVIEW_OUT=$DIR/layout.txt ./gradlew :core:test --tests '*FloraTest*' --rerun-tasks
    python3 -I tools/flora/preview.py $DIR/layout.txt /mnt/nvme0n1p6/hy300/flora/library $DIR

Writes wall0.png .. wallN.png and sheet.jpg (all walls side by side, as the room shows them).
The sprites live on DATA (J13: not in the APK); the index is tools/flora/library/index.txt.

A layout headed `# day <horizon> <fov>` is the Forest by day (J12): the haze-to-sky background,
the sunlit floor in perspective with sun patches, and the day sprite shading (FloraDraw DAY_*).
"""
import os
import sys

import numpy as np
from PIL import Image, ImageFilter

W, H = 1280, 720
DAY_SUN = np.array([1.00, 0.95, 0.84], dtype=np.float32) * np.array([1.05, 1.0, 0.90], dtype=np.float32)  # warm glow
DAY_HAZE = np.array([0.50, 0.58, 0.54], dtype=np.float32)
DAY_SKY = np.array([0.68, 0.76, 0.78], dtype=np.float32)
NOISE_PX, NOISE_CELLS, PATCH_M, EYE_M = 128, 8, 0.8, 1.1


def smooth(e0, e1, v):
    t = np.clip((v - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def make_noise():
    """FloraDraw.makeNoise: tileable value noise, three octaves (not bit-identical, same look)."""
    n = NOISE_PX
    rnd = np.random.default_rng(0x5017)
    out = np.zeros((n, n), dtype=np.float32)
    amp = 1.0
    for cells in (8, 16, 32):
        lat = rnd.random((cells, cells), dtype=np.float32)
        step = n // cells
        idx = np.arange(n)
        g = idx // step
        f = (idx % step) / step
        f = f * f * (3 - 2 * f)
        g1 = (g + 1) % cells
        a = lat[g][:, g] + (lat[g][:, g1] - lat[g][:, g]) * f[None, :]
        b = lat[g1][:, g] + (lat[g1][:, g1] - lat[g1][:, g]) * f[None, :]
        out += (a + (b - a) * f[:, None]) * amp
        amp *= 0.7
    return (out - out.min()) / (out.max() - out.min())


NOISE = make_noise()


def sample(tex, u, v):
    """Bilinear repeat sampling of a 2-D (or HxWxC) array at texture coords u, v (0..1 repeats)."""
    h, w = tex.shape[:2]
    x = (u * w - 0.5) % w
    y = (v * h - 0.5) % h
    x0 = np.floor(x).astype(int); y0 = np.floor(y).astype(int)
    fx = x - x0; fy = y - y0
    x1 = (x0 + 1) % w; y1 = (y0 + 1) % h
    if tex.ndim == 3:
        fx = fx[..., None]; fy = fy[..., None]
    a = tex[y0, x0] + (tex[y0, x1] - tex[y0, x0]) * fx
    b = tex[y1, x0] + (tex[y1, x1] - tex[y1, x0]) * fx
    return a + (b - a) * fy


def day_background(horizon, fov, assets, view):
    """DAY_SKY_FS + DAY_GROUND_FS."""
    yy = np.arange(H, dtype=np.float32)[:, None] + 0.5
    xx = np.arange(W, dtype=np.float32)[None, :] + 0.5
    vy = 1 - yy / H
    hz = H * horizon
    t = smooth(1 - horizon, 1.0, vy)
    sky = DAY_HAZE + (DAY_SKY - DAY_HAZE) * t[..., None]
    sky = np.broadcast_to(sky, (H, W, 3)).copy()
    moss_img = Image.open(os.path.join(assets, 'forest_floor.webp')).convert('RGB')
    moss = np.asarray(moss_img.resize((256, 256), Image.LANCZOS), dtype=np.float32) / 255  # a low mip
    f = (W / 2) / np.tan(np.radians(fov / 2))
    yb = np.maximum(yy - hz, 0.5)
    d = f * EYE_M / yb
    gx = (xx / W - 0.5) * W * d / f + view * 0.37
    gy = d + view * 0.11
    gx, gy = np.broadcast_arrays(gx, gy)
    tex = sample(moss, gx / 2.2, gy / 2.2)
    tex = tex + (tex * np.array([0.72, 1.12, 0.55], dtype=np.float32) - tex) * 0.55
    lit = smooth(0.54, 0.62, sample(NOISE, gx / 6.0, gy / 6.0))[..., None]
    col = tex * (0.58 + (DAY_SUN * 1.45 - 0.58) * lit)
    col = col + (DAY_HAZE - col) * smooth(2.5, 24.0, d)[..., None]
    ground = (yy > hz)[..., None]
    return np.where(ground, col, sky).astype(np.float32)


def day_shade(rgb, haze, metres, aspect, phase, sw, sh, mirror):
    """FS day branch."""
    l = (rgb @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32))[..., None]
    cd = l + (rgb - l) * 1.12
    u = (np.arange(sw, dtype=np.float32) + 0.5) / sw
    if mirror:
        u = u[::-1]
    v = (np.arange(sh, dtype=np.float32) + 0.5) / sh
    pu = metres * aspect / (PATCH_M * NOISE_CELLS)
    pv = metres * 0.55 / (PATCH_M * NOISE_CELLS)
    U, V = np.meshgrid(u * pu + phase * 0.37, (1 - v) * pv + phase * 0.61)
    lit = smooth(0.54, 0.62, sample(NOISE, U, V))[..., None]
    cd = cd * (0.80 + (DAY_SUN * 1.28 - 0.80) * lit)
    hd = np.maximum(cd - 0.80, 0)
    cd = np.minimum(cd, 0.80) + 0.20 * (1 - np.exp(-hd / 0.20))
    return cd + (DAY_HAZE - cd) * haze


def read_index(path):
    out = {}
    for line in open(path):
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        f = line.split(' ')
        out[f[0]] = {'baseX': float(f[7]), 'baseY': float(f[8]), 'aspect': float(f[5]), 'metres': float(f[6]), 'file': f[9]}
    return out


def grade(rgb, bright):
    """FloraDraw.FS in numpy: brightness, saturation, gamma, soft highlight knee."""
    l = (rgb @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32))[..., None]
    sat = 1.34 + (1.06 - 1.34) * np.clip((l - 0.42) / 0.5, 0, 1)
    col = (l + (rgb - l) * sat) * bright
    col = np.power(np.maximum(col, 0), 1.15)
    hi = np.maximum(col - 0.72, 0)
    return np.minimum(col, 0.72) + 0.28 * (1 - np.exp(-hi / 0.28))


def vignette():
    x = np.linspace(0, 1, W, dtype=np.float32)[None, :]
    y = np.linspace(1, 0, H, dtype=np.float32)[:, None]  # y up, as the shader
    s = lambda e0, e1, v: np.clip((v - e0) / (e1 - e0), 0, 1) ** 2 * (3 - 2 * np.clip((v - e0) / (e1 - e0), 0, 1))
    ex = s(0, 0.20, np.minimum(x, 1 - x))
    ey = s(0, 0.004, y) * s(0, 0.16, 1 - y)
    return (ex * ey)[..., None]


def wall(rows, index, assets, cache, day=None, view=0.0):
    acc = np.zeros((H, W, 3), dtype=np.float32) if day is None else day_background(day[0], day[1], assets, view)
    for k, (sid, cx, base_y, height, mirror, depth) in enumerate(rows):
        s = index[sid]
        if sid not in cache:
            cache[sid] = Image.open(os.path.join(assets, s['file'])).convert('RGBA')
        img = cache[sid]
        width = height * s['aspect']
        if width < 1 or height < 1:
            continue
        sw, sh = max(1, round(width)), max(1, round(height))
        im = img.resize((sw, sh), Image.LANCZOS)
        if mirror:
            im = im.transpose(Image.FLIP_LEFT_RIGHT)
        lod = min(max(1 - depth, 0), 1) * 1.8
        if lod > 0.3:
            im = im.filter(ImageFilter.GaussianBlur(radius=0.5 * (2 ** lod - 1) * sw / img.width + 0.4 * lod))
        bx = s['baseX'] if not mirror else 1 - s['baseX']
        x0 = round(cx - bx * width)
        y0 = round(base_y - s['baseY'] * height)
        # Clip to the wall.
        ax0, ay0 = max(0, x0), max(0, y0)
        ax1, ay1 = min(W, x0 + sw), min(H, y0 + sh)
        if ax1 <= ax0 or ay1 <= ay0:
            continue
        a = np.asarray(im, dtype=np.float32)[ay0 - y0:ay1 - y0, ax0 - x0:ax1 - x0] / 255.0
        if day is None:
            haze = 0.75 * (1 - min(max(depth, 0), 1)) ** 1.5  # FloraScene.haze
            rgb = grade(a[..., :3], 1 - haze)
            lh = (rgb @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32))[..., None]
            rgb = rgb + (lh * np.array([0.78, 0.90, 1.10], dtype=np.float32) - rgb) * haze
        else:
            haze = 0.72 * (1 - min(max(depth, 0), 1)) ** 1.3  # FloraDraw.dayHaze
            full_v = slice(ay0 - y0, ay1 - y0); full_u = slice(ax0 - x0, ax1 - x0)
            rgb_full = np.zeros((sh, sw, 3), dtype=np.float32)
            rgb_full[full_v, full_u] = a[..., :3]
            rgb = day_shade(rgb_full, haze, s['metres'], s['aspect'], (k * 2.399) % 6.283, sw, sh, mirror)[full_v, full_u]
        al = a[..., 3:4]
        dst = acc[ay0:ay1, ax0:ax1]
        acc[ay0:ay1, ax0:ax1] = rgb * al + dst * (1 - al)
    acc *= vignette()
    return Image.fromarray((np.clip(acc, 0, 1) * 255 + 0.5).astype(np.uint8))


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    layout, assets, out = sys.argv[1:]
    index = read_index(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'library', 'index.txt'))
    walls = {}
    day = None
    for line in open(layout):
        if line.startswith('# day '):
            day = tuple(float(v) for v in line.split()[2:4])
        if line.startswith('#') or not line.strip():
            continue
        f = line.split()
        walls.setdefault(int(f[0]), []).append((f[1], float(f[2]), float(f[3]), float(f[4]), f[5] == '1', float(f[6])))
    cache = {}
    imgs = []
    for k in sorted(walls):
        im = wall(walls[k], index, assets, cache, day, 360.0 * k / len(walls))
        im.save(os.path.join(out, f'wall{k}.png'))
        imgs.append(im)
    gap = 24
    sheet = Image.new('RGB', (len(imgs) * W + (len(imgs) - 1) * gap, H), (40, 40, 40))
    for i, im in enumerate(imgs):
        sheet.paste(im, (i * (W + gap), 0))
    sheet.save(os.path.join(out, 'sheet.jpg'), quality=88)
    print(f'{len(imgs)} walls -> {out}/sheet.jpg')


if __name__ == '__main__':
    main()
