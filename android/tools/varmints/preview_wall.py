#!/usr/bin/env python3
"""City Varmints v2 (plan `2026-10-19-polyorama-city-varmints-v2`): host wall preview.

Composites the real schedule (`preview.csv`, dumped by `VarmintsWallPreviewTest`) with the real
sprites (`index.txt` + the WebP files) onto a black wall, at the same 1280x720 design size and the
same real-world scale the projector uses. Nothing here is a mock-up: the numbers come from `:core`,
so a creature that looks wrong here looks wrong on the wall.

    python3 android/tools/varmints/preview_wall.py --times 0,8,16,24,32,40,48,56

Writes `<out>/wall-<t>.png` for each time and `<out>/wall-sheet.png` (a contact sheet).
"""
import argparse
import csv
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFilter

# Must match Varmints.WALL_W / WALL_H / PX_PER_M in :core.
WALL_W, WALL_H = 1280, 720
PX_PER_M = 720.0 / 1.2   # Varmints.PX_PER_M: a 1.2 m tall picture
# Must match Lamp.MAX_DEPTH / PENUMBRA_FRAC in :core.
MAX_DEPTH, PENUMBRA_FRAC = 0.70, 0.06


def lamp_scale(depth):
    d = max(0.0, min(1.0, depth))
    return 1.0 / (1.0 - MAX_DEPTH * d)


def lamp_penumbra(depth, size_px):
    d = max(0.0, min(1.0, depth))
    if d <= 0.0:
        return 0.0
    return size_px * PENUMBRA_FRAC * d / (1.0 - MAX_DEPTH * d)


def read_index(path):
    """species -> dict(file, width_m, height_m, anchorX, anchorY)."""
    out = {}
    with open(path, encoding="utf-8") as f:
        for raw in f:
            line = raw.split("#", 1)[0].strip()
            if not line:
                continue
            t = line.split()
            if len(t) < 12:
                continue
            _id, species, _view, _w, _h, _aspect, width_m, height_m, ax, ay, file, _lic = t[:12]
            out.setdefault(species, dict(
                file=file, width_m=float(width_m), height_m=float(height_m),
                anchorX=float(ax), anchorY=float(ay),
                frames=int(t[12]) if len(t) > 12 else 1,
            ))
    return out


def read_csv(path):
    rows = []
    with open(path, encoding="utf-8") as f:
        for r in csv.DictReader(f):
            rows.append(dict(
                t=float(r["t"]), x=float(r["x"]), y=float(r["y"]), wpx=float(r["wpx"]),
                flip=float(r["flip"]), alpha=float(r["alpha"]), thread=float(r["thread"]),
                dist=float(r.get("dist") or 0.0), lamp=float(r.get("lamp") or 0.0),
                species=r["species"],
            ))
    return rows


def render_frame(rows, sprites, assets, t, bg=(0, 0, 0, 255)):
    canvas = Image.new("RGBA", (WALL_W, WALL_H), bg)
    # Back to front: the lamp giant (biggest) first, then the rest, so small ones read on top.
    at = [r for r in rows if abs(r["t"] - t) < 0.13]
    at.sort(key=lambda r: -r["wpx"])
    for r in at:
        art = sprites.get(r["species"])
        if not art:
            continue
        path = os.path.join(assets, art["file"])
        if not os.path.exists(path):
            continue
        src = Image.open(path).convert("RGBA")
        # Lamp: the shadow is magnified and dimmed by depth, exactly as VarmintsDraw does.
        mag = lamp_scale(r["lamp"])
        w = max(1, int(round(r["wpx"] * mag)))
        h = max(1, int(round(w * src.height / src.width)))
        src = src.resize((w, h), Image.LANCZOS)
        # Penumbra: blur the shadow by the lamp's soft edge (only a near-lamp creature pays).
        pen = lamp_penumbra(r["lamp"], w)
        if pen >= 0.5:
            src = src.filter(ImageFilter.GaussianBlur(radius=pen * 0.5))
        if r["flip"] < 0:
            src = src.transpose(Image.FLIP_LEFT_RIGHT)
        a = max(0.0, min(1.0, r["alpha"] * (1.0 - 0.45 * max(0.0, min(1.0, r["lamp"])))))
        if a < 0.999:
            alpha = src.getchannel("A").point(lambda v: int(v * a))
            src.putalpha(alpha)
        # A still sprite gets the walk's bob and lean from the distance covered (VarmintsDraw).
        y = r["y"]
        if art.get("frames", 1) <= 1:
            stride = max(0.05, art["width_m"] * 1.6)
            phase = r["dist"] / stride * math.tau
            y -= h * 0.05 * (0.5 - 0.5 * math.cos(2.0 * phase))
        px = int(round(r["x"] - art["anchorX"] * w))
        py = int(round(y - art["anchorY"] * h))
        canvas.alpha_composite(src, (px, py))

        # Silk thread: a hairline from the top of the paid-out thread down to the body.
        if r["thread"] > 0.0:
            unit = r["wpx"] / max(1e-6, art["width_m"] * PX_PER_M)
            top = r["y"] - r["thread"] * unit
            d = ImageDraw.Draw(canvas)
            d.line([(r["x"], top), (r["x"], r["y"])],
                   fill=(210, 210, 210, int(150 * a)), width=1)
    return canvas


def contact_sheet(frames, out_path, cols=4):
    if not frames:
        return
    tw, th = WALL_W // 2, WALL_H // 2
    rows = (len(frames) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * tw, rows * th), (0, 0, 0))
    for i, (t, img) in enumerate(frames):
        thumb = img.convert("RGB").resize((tw, th), Image.LANCZOS)
        sheet.paste(thumb, ((i % cols) * tw, (i // cols) * th))
    sheet.save(out_path)


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    # here = android/tools/varmints -> android/
    android = os.path.abspath(os.path.join(here, "..", ".."))
    ap = argparse.ArgumentParser()
    ap.add_argument("--csv", default="/mnt/nvme0n1p6/hy300/tmp/varmints/preview.csv")
    ap.add_argument("--index", default=os.path.join(
        android, "agent/src/main/assets/varmints/index.txt"))
    ap.add_argument("--assets", default=os.path.join(
        android, "agent/src/main/assets/varmints"))
    ap.add_argument("--out", default="/mnt/nvme0n1p6/hy300/tmp/varmints")
    ap.add_argument("--times", default="0,8,16,24,32,40,48,56",
                    help="comma-separated seconds to render")
    ap.add_argument("--sheet", default="wall-sheet.png")
    args = ap.parse_args()

    sprites = read_index(args.index)
    rows = read_csv(args.csv)
    if not rows:
        sys.exit("preview.csv is empty: run VarmintsWallPreviewTest first")
    os.makedirs(args.out, exist_ok=True)

    frames = []
    for t in [float(x) for x in args.times.split(",") if x.strip()]:
        img = render_frame(rows, sprites, args.assets, t)
        path = os.path.join(args.out, f"wall-{t:05.1f}.png")
        img.save(path)
        frames.append((t, img))
        n = sum(1 for r in rows if abs(r["t"] - t) < 0.13)
        print(f"wall {t:5.1f}s -> {path} ({n} creatures)")

    contact_sheet(frames, os.path.join(args.out, args.sheet))
    print(f"sheet -> {os.path.join(args.out, args.sheet)}")


if __name__ == "__main__":
    main()
