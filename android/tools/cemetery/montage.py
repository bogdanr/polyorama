"""Thumbnail contact sheet: python3 -I montage.py out.jpg img1.jpg img2.jpg ... (labels = basenames)."""
import sys, os
from PIL import Image, ImageDraw
out, files = sys.argv[1], sys.argv[2:]
tw, th, cols = 320, 200, 5
rows = (len(files) + cols - 1) // cols
sheet = Image.new("RGB", (cols * tw, rows * (th + 16)), "black")
d = ImageDraw.Draw(sheet)
for i, f in enumerate(files):
    try:
        im = Image.open(f).convert("RGB"); im.thumbnail((tw, th))
    except Exception:
        continue
    x, y = (i % cols) * tw, (i // cols) * (th + 16)
    sheet.paste(im, (x, y))
    d.text((x + 2, y + th + 2), os.path.basename(f)[:8] + " " + str(i), fill="yellow")
sheet.save(out, quality=85)
