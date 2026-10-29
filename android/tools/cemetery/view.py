"""Show sprites on black and on grey side by side: python3 -I view.py out.png a.webp [b.webp ...]"""
import sys
from PIL import Image
out, fs = sys.argv[1], sys.argv[2:]
ims = [Image.open(f).convert("RGBA") for f in fs]
W = sum(i.width for i in ims) * 2 + 20 * len(ims) * 2; H = max(i.height for i in ims)
bg = Image.new("RGBA", (W, H), (0, 0, 0, 255)); x = 0
for im in ims:
    bg.paste(im, (x, H - im.height), im); x += im.width + 20
for im in ims:
    g = Image.new("RGBA", im.size, (80, 80, 80, 255)); g.paste(im, (0, 0), im)
    bg.paste(g, (x, H - im.height)); x += im.width + 20
bg.save(out)
