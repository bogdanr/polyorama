"""Tile DIR/beauty_*.png (or relit npz frames) into one sheet: python3 -I strip_sheet.py DIR out.png [cols]"""
import sys, glob, os
from PIL import Image
d, out = sys.argv[1], sys.argv[2]
cols = int(sys.argv[3]) if len(sys.argv) > 3 else 12
fs = sorted(glob.glob(os.path.join(d, "beauty_*.png")))
ims = [Image.open(f).convert("RGBA") for f in fs]
w, h = ims[0].size
rows = (len(ims) + cols - 1) // cols
sheet = Image.new("RGB", (cols * w, rows * h), (40, 40, 40))
for i, im in enumerate(ims):
    sheet.paste(im, ((i % cols) * w, (i // cols) * h), im)
sheet.save(out)
