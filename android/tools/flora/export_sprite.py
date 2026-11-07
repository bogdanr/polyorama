"""Turn a Blender render into a Polyorama flora sprite (plan flora-jungle-night v3, S0.4).

Input is a directory written by render_plant.py: beauty.png (RGBA, exact alpha), depth.png,
index.png, meta.json.

    python3 export_sprite.py --src <render dir> --id monstera_a --species monstera \
        --out <library dir> [--index-dir <dir>] [--height 1024] [--quality 82] [--tier hero]

Writes <out>/<id>.webp (RGBA, straight alpha) and updates <out>/index.json.

The sprite is trimmed to its alpha bounds, so the app can place it by its base point and its
real size in metres without carrying empty border. `flex` in the index is the exponent used by
the shader to bend the sprite: 0 at the base point, 1 at the furthest lit pixel.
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
    ap.add_argument("--index-dir", help="where index.txt lives (default: --out)")
    ap.add_argument("--height", type=int, default=1024)
    ap.add_argument("--quality", type=int, default=82)
    ap.add_argument("--tier", default="hero", choices=["hero", "mid", "far", "filler"])
    ap.add_argument("--licence", default="")
    ap.add_argument("--source", default="")
    ap.add_argument("--target-p90", type=float, default=0.50,
                    help="lit-pixel 90th-percentile luminance to normalise every sprite to")
    ap.add_argument("--no-normalise", action="store_true",
                    help="keep the render's own exposure (debug only)")
    a = ap.parse_args()

    meta = json.load(open(os.path.join(a.src, "meta.json")))
    im = Image.open(os.path.join(a.src, "beauty.png")).convert("RGBA")
    arr = np.asarray(im)
    alpha = arr[..., 3]

    # Trim to the alpha bounds (1 px of slack so the soft edge is not clipped).
    ys, xs = np.nonzero(alpha > 2)
    if xs.size == 0:
        raise SystemExit(f"{a.id}: render is fully transparent")
    x0, x1 = max(0, xs.min() - 1), min(im.width, xs.max() + 2)
    y0, y1 = max(0, ys.min() - 1), min(im.height, ys.max() + 2)
    im = im.crop((x0, y0, x1, y1))

    # Resize so the sprite is `height` px tall, never upscaling past the render.
    scale = min(1.0, a.height / im.height)
    if scale < 1.0:
        im = im.resize((max(1, round(im.width * scale)), max(1, round(im.height * scale))),
                       Image.LANCZOS)

    # Base point in the trimmed sprite, normalised (0..1, y down from the top).
    bx = (meta["base_px"][0] - x0) * scale / im.width
    by = (meta["base_px"][1] - y0) * scale / im.height
    bx = min(1.0, max(0.0, bx))
    by = min(1.0, max(0.0, by))

    # Real size in metres: the render framed the plant with a margin, so the sprite's height in
    # metres is the plant height scaled by how much of the frame it fills.
    plant_h = meta["size_m"][2]
    aspect = im.width / im.height
    size_m = [plant_h * aspect, plant_h]

    # Photometric normalisation (plan v3, S0.5). Two defects came from leaving the render's own
    # exposure in the sprite:
    #  * Species disagreed: the Calathea's broad silver bands rendered at L 0.90 against the
    #    Anthurium's 0.55, so the Calathea read as a white plant and the runtime's grey-tint
    #    correction repainted those bands mint green -- flat patches with hard edges that looked
    #    like spilled paint (v3_17).
    #  * The brightest leaves clipped: ref4's silver sits at 0.45-0.55, not 0.90.
    # So: roll the highlights off with a Reinhard shoulder (1.0 -> 0.85, midtones untouched),
    # then scale the lit pixels so every species lands on one common *highlight* level.
    #
    # Normalise on the 90th percentile, not the mean (v3_18): scaling by the mean multiplied the
    # whole sprite -- highlights included -- by the same gain, so a bright species lost its silver
    # bands and the frame fell to 0.4 % bright pixels against ref4's 6.9 %. Anchoring p90 keeps
    # the highlight range while still equalising the species.
    if not a.no_normalise:
        # `alpha` above is the pre-crop, pre-resize mask; recompute it for the sprite as it will
        # be written.
        cur = np.asarray(im)
        alpha = cur[..., 3]
        rgb = cur[..., :3].astype(np.float32) / 255.0
        lit = alpha > 128
        if lit.any():
            white = 1.0 / 0.7  # x=1.0 maps to 0.85, x=0.55 to 0.49, x=0.2 to 0.19
            rgb = rgb * (1.0 + rgb / white) / (1.0 + rgb)
            lum = rgb @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)
            p90 = float(np.percentile(lum[lit], 90))
            gain = a.target_p90 / max(p90, 1e-3)
            gain = min(1.6, max(0.45, gain))
            rgb = np.clip(rgb * gain, 0.0, 1.0)
            out = cur.copy()
            out[..., :3] = np.round(rgb * 255.0).astype(np.uint8)
            im = Image.fromarray(out, "RGBA")
            print(f"  normalise: lit p90 {p90:.3f} -> {p90 * gain:.3f} (gain {gain:.2f})")

    os.makedirs(a.out, exist_ok=True)
    dst = os.path.join(a.out, a.id + ".webp")
    im.save(dst, "WEBP", quality=a.quality, method=6, exact=True)

    # Plain-text index: the core module is plain Kotlin/JVM (no org.json), so both sides parse
    # this with split(' '). One line per sprite, no spaces inside a field.
    idx_path = os.path.join(a.index_dir or a.out, "index.txt")
    lines = []
    if os.path.exists(idx_path):
        lines = [ln for ln in open(idx_path).read().splitlines() if ln and not ln.startswith("#")]
    lines = [ln for ln in lines if ln.split(" ")[0] != a.id]
    lines.append(" ".join([
        a.id, a.species, a.tier, str(im.width), str(im.height), f"{aspect:.4f}",
        f"{plant_h:.3f}", f"{bx:.4f}", f"{by:.4f}", a.id + ".webp",
        # Licence is a single token: the index is space separated.
        (a.licence or meta.get("licence", "CC0")).split(" ")[0],
    ]))
    lines.sort()
    with open(idx_path, "w") as f:
        f.write("# polyorama flora sprite index v1\n")
        f.write("# id species tier w h aspect metres baseX baseY file licence\n")
        f.write("\n".join(lines) + "\n")
    print(f"{a.id}: {im.width}x{im.height} {os.path.getsize(dst) / 1024:.0f} KB  base=({bx:.2f},{by:.2f})")


if __name__ == "__main__":
    main()
