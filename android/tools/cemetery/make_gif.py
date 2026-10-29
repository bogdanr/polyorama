"""Relit preview GIF from export_passes.py's relit_NNNN.png frames, on black.

    python3 -I make_gif.py DIR out.gif [--fps 12] [--clip-y FRAC] [--scale 1.0]

--clip-y: hide everything below this fraction of the frame height (the app's ground clip) and
draw a faint ground line there.
"""
import argparse, glob, os
from PIL import Image, ImageDraw
ap = argparse.ArgumentParser()
ap.add_argument("src"); ap.add_argument("out")
ap.add_argument("--fps", type=float, default=12); ap.add_argument("--clip-y", type=float, default=-1)
ap.add_argument("--scale", type=float, default=1.0)
a = ap.parse_args()
frames = []
for f in sorted(glob.glob(os.path.join(a.src, "relit_*.png"))):
    im = Image.open(f).convert("RGBA")
    bg = Image.new("RGBA", im.size, (0, 0, 0, 255))
    if a.clip_y >= 0:
        cy = round(a.clip_y * im.height)
        im.paste((0, 0, 0, 0), (0, cy, im.width, im.height))
    bg.alpha_composite(im)
    if a.clip_y >= 0:
        ImageDraw.Draw(bg).line((0, cy, im.width, cy), fill=(60, 60, 60, 255))
    if a.scale != 1.0:
        bg = bg.resize((round(bg.width * a.scale), round(bg.height * a.scale)), Image.LANCZOS)
    frames.append(bg.convert("P", palette=Image.ADAPTIVE, colors=128))
frames[0].save(a.out, save_all=True, append_images=frames[1:], duration=round(1000 / a.fps), loop=0,
               optimize=True)
print(a.out, len(frames), "frames")
