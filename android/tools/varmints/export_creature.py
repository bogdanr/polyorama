"""Turn a Blender creature render into a Polyorama varmint sprite (plan city-varmints v2, V1.1).

Input is a directory written by render_creature.py: beauty.png (RGBA, exact alpha), depth.png,
meta.json.

    python3 export_creature.py --src <render dir> --id rat_a --species rat \
        --out <assets/varmints dir> [--height 768] [--quality 82] [--view side] \
        [--licence CC0] [--source "https://polyhaven.com/a/street_rat"]

Writes <out>/<id>.webp (RGBA, straight alpha) and updates <out>/index.txt.

The sprite is trimmed to its alpha bounds, so the app can place it by its anchor point (feet /
centre) and its real size in metres without carrying empty border. The index is plain text
(space separated) because the core module is plain Kotlin/JVM with no org.json.
"""
import argparse
import json
import os

import numpy as np
from PIL import Image


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--id", required=True)
    ap.add_argument("--species", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--px", type=int, default=768,
                    help="long side of the sprite in pixels (never upscaled past the render)")
    ap.add_argument("--quality", type=int, default=82)
    ap.add_argument("--licence", default="")
    ap.add_argument("--source", default="")
    ap.add_argument("--target-mean", type=float, default=0.34,
                    help="lit-pixel mean luminance to normalise every sprite to")
    ap.add_argument("--width-m", type=float, default=0.0,
                    help="override the sprite's real width in metres (the scene's design size); "
                         "0 keeps the model's own projected size")
    ap.add_argument("--facing", choices=["left", "right", "up", "down"], default=None,
                    help="where the head points in the render: left|right (side, default right), "
                         "up|down (top/front, default up) (the renderer mirrors "
                         "from this; a wrong value makes the creature walk backwards)")
    ap.add_argument("--no-normalise", action="store_true",
                    help="keep the render's own exposure (debug only)")
    a = ap.parse_args()

    meta = json.load(open(os.path.join(a.src, "meta.json")))
    frames = int(meta.get("frames", 1) or 1)
    cycle = float(meta.get("cycle", 1.0) or 1.0)
    strip_path = os.path.join(a.src, "strip.png")
    # Blender's bundled Python has no PIL, so the frames are tiled here, on the host.
    if frames > 1 and not os.path.exists(strip_path):
        fr = [Image.open(os.path.join(a.src, "beauty_%04d.png" % i)).convert("RGBA")
              for i in range(1, frames + 1)]
        w, h = fr[0].size
        strip = Image.new("RGBA", (w * frames, h), (0, 0, 0, 0))
        for i, f in enumerate(fr):
            strip.paste(f, (i * w, 0))
        strip.save(strip_path)
    is_strip = frames > 1 and os.path.exists(strip_path)
    im = Image.open(strip_path if is_strip else os.path.join(a.src, "beauty.png")).convert("RGBA")
    arr = np.asarray(im)
    alpha = arr[..., 3]

    # A creature cut by the camera is the one thing the layout cannot repair: check the render's
    # outer border (before trimming — a trimmed sprite always touches its own border).
    edge = max(int(alpha[0].max()), int(alpha[-1].max()), int(alpha[:, 0].max()), int(alpha[:, -1].max()))
    if edge > 8:
        print(f"  WARNING {a.id}: alpha on the render border = {edge} (raise --margin)")

    # Trim to the alpha bounds of every frame together (1 px of slack so the soft edge is not
    # clipped): a gait strip is cropped by the same box on every frame, so the creature does not
    # jitter, and a leg that reaches further in a later frame is not cut off.
    frame_w = im.width // frames if is_strip else im.width
    union = alpha[:, :frame_w].copy()
    for i in range(1, frames if is_strip else 1):
        union = np.maximum(union, alpha[:, i * frame_w:(i + 1) * frame_w])
    ys, xs = np.nonzero(union > 2)
    if xs.size == 0:
        raise SystemExit(f"{a.id}: render is fully transparent")
    x0, x1 = max(0, xs.min() - 1), min(frame_w, xs.max() + 2)
    y0, y1 = max(0, ys.min() - 1), min(im.height, ys.max() + 2)
    if is_strip:
        im = Image.new("RGBA", ((x1 - x0) * frames, y1 - y0), (0, 0, 0, 0))
        for i in range(frames):
            im.paste(Image.open(strip_path).convert("RGBA").crop((i * frame_w + x0, y0, i * frame_w + x1, y1)),
                     (i * (x1 - x0), 0))
    else:
        im = im.crop((x0, y0, x1, y1))

    # Resize so the sprite's LONG side is `px` (per frame for a gait strip), never upscaling past
    # the render. A side-profile creature is wide and short, so capping by height would blow the
    # width up.
    scale = min(1.0, a.px / max(im.width / (frames if is_strip else 1), im.height))
    if scale < 1.0:
        im = im.resize((max(1, round(im.width * scale)), max(1, round(im.height * scale))),
                       Image.LANCZOS)

    # Anchor point in the trimmed sprite, normalised (0..1, y down from the top).
    fw = im.width / frames if is_strip else im.width
    ax = (meta["anchor_px"][0] - x0) * scale / fw
    ay = (meta["anchor_px"][1] - y0) * scale / im.height
    ax = min(1.0, max(0.0, ax))
    ay = min(1.0, max(0.0, ay))

    # Real size in metres: the projected bbox of the creature (render_creature writes proj_m).
    proj_w, proj_h = meta.get("proj_m", [meta["size_m"][0], meta["size_m"][2]])
    aspect = fw / im.height
    if a.width_m > 0.0:
        # The scene's design size wins over the model's arbitrary units: a rat is a rat on any
        # wall, and a 4 cm cockroach would be invisible, so the roster's sizePx decides.
        proj_w = a.width_m
        proj_h = a.width_m / aspect
    size_m = [proj_w, proj_h]

    # Photometric normalisation (same rule as Flora): roll the highlights off, then scale the lit
    # pixels to one common mean so species agree on the wall. Gain only ever darkens.
    if not a.no_normalise:
        cur = np.asarray(im)
        alpha = cur[..., 3]
        rgb = cur[..., :3].astype(np.float32) / 255.0
        lit = alpha > 128
        if lit.any():
            white = 1.0 / 0.7
            rgb = rgb * (1.0 + rgb / white) / (1.0 + rgb)
            lum = rgb @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)
            mean = float(lum[lit].mean())
            gain = a.target_mean / max(mean, 1e-3)
            gain = min(2.2, max(0.55, gain))
            rgb = np.clip(rgb * gain, 0.0, 1.0)
            out = cur.copy()
            out[..., :3] = np.round(rgb * 255.0).astype(np.uint8)
            im = Image.fromarray(out, "RGBA")
            print(f"  normalise: lit mean {mean:.3f} -> {mean * gain:.3f} (gain {gain:.2f})")

    os.makedirs(a.out, exist_ok=True)
    dst = os.path.join(a.out, a.id + ".webp")
    im.save(dst, "WEBP", quality=a.quality, method=6, exact=True)

    idx_path = os.path.join(a.out, "index.txt")
    lines = []
    if os.path.exists(idx_path):
        lines = [ln for ln in open(idx_path).read().splitlines() if ln and not ln.startswith("#")]
    lines = [ln for ln in lines if ln.split(" ")[0] != a.id]
    lines.append(" ".join([
        a.id, a.species, meta.get("view", "side"), str(round(fw)), str(im.height),
        f"{aspect:.4f}", f"{size_m[0]:.3f}", f"{size_m[1]:.3f}", f"{ax:.4f}", f"{ay:.4f}",
        a.id + ".webp", (a.licence or meta.get("licence", "CC0")).split(" ")[0],
        str(frames), f"{cycle:.3f}",
        a.facing or ("right" if meta.get("view", "side") == "side" else "up"),
    ]))
    lines.sort()
    with open(idx_path, "w") as f:
        f.write("# polyorama varmint sprite index v1\n")
        f.write("# id species view w h aspect width_m height_m anchorX anchorY file licence [frames cycle [facing]]\n")
        f.write("\n".join(lines) + "\n")
    print(f"{a.id}: {round(fw)}x{im.height} x{frames} {os.path.getsize(dst) / 1024:.0f} KB  "
          f"anchor=({ax:.2f},{ay:.2f})  size={size_m[0]:.3f}x{size_m[1]:.3f} m")


if __name__ == "__main__":
    main()
