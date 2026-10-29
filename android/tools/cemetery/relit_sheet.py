"""Relit frames of a pass render as one sheet: python3 -I relit_sheet.py DIR out.png COLS [clipY]"""
import sys, glob, os
from PIL import Image, ImageDraw
d, out, cols = sys.argv[1], sys.argv[2], int(sys.argv[3])
cyf = float(sys.argv[4]) if len(sys.argv) > 4 else -1
ims = [Image.open(f) for f in sorted(glob.glob(os.path.join(d, "relit_*.png")))]
w, h = ims[0].size; rows = (len(ims) + cols - 1) // cols
s = Image.new("RGB", (cols * w, rows * h), (0, 0, 0)); dr = ImageDraw.Draw(s)
for i, im in enumerate(ims):
    im = im.copy(); x, y = (i % cols) * w, (i // cols) * h
    if cyf >= 0:
        cy = round(cyf * h); im.paste((0, 0, 0, 0), (0, cy, w, h))
    s.paste(im, (x, y), im)
    if cyf >= 0:
        dr.line((x, y + cy, x + w, y + cy), fill=(70, 70, 70))
s.save(out)
