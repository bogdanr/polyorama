"""Rows of preview_*.png per render dir on grey: python3 -I preview_sheet.py out.jpg dir1 dir2 ..."""
import sys, os, glob
from PIL import Image, ImageDraw
out, dirs = sys.argv[1], sys.argv[2:]
cell = 220
sheet = Image.new("RGB", (cell * 4 + 90, cell * len(dirs)), (60, 60, 60))
d = ImageDraw.Draw(sheet)
for r, dd in enumerate(dirs):
    d.text((2, r * cell + 4), os.path.basename(dd), fill="yellow")
    for c, f in enumerate(sorted(glob.glob(os.path.join(dd, "preview_*.png")))):
        im = Image.open(f).convert("RGBA"); im.thumbnail((cell, cell))
        sheet.paste(im, (90 + c * cell, r * cell), im)
        d.text((90 + c * cell + 2, r * cell + 2), os.path.basename(f)[8:11], fill="cyan")
sheet.save(out, quality=85)
