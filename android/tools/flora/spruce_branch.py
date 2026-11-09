"""Draw a Norway spruce branch texture (RGBA) for the Forest by day crowns (plan flora-jungle v4, J15).

    python3 spruce_branch.py <out.png> [--seed 1]

Two rows, 1024 x 512 each: x = along the branch (0 = trunk, 1 = tip), y = across. A main axis with
alternating side shoots, shorter towards the tip, third-order shoots on the longer ones, needles all
round every shoot (denser and greener at the shoot tips, sparse on the bare inner third). Drawn at 2x and
downsampled so needles stay thin. Colour: dark spruce green, a little lighter at the young tips.
"""
import argparse, math, random
import numpy as np
from PIL import Image, ImageDraw

ap = argparse.ArgumentParser()
ap.add_argument("out")
ap.add_argument("--seed", type=int, default=1)
a = ap.parse_args()

S = 2                       # supersampling
W, H = 1024 * S, 512 * S    # one row


def branch(rng, img):
    d = ImageDraw.Draw(img)
    needles = []            # (x0, y0, x1, y1, width, colour)
    wood = []

    def shoot(x, y, ang, length, order, bare):
        n = max(4, int(length / (6 * S)))
        px, py = x, y
        curl = rng.uniform(-0.25, 0.25) / max(n, 1)
        for i in range(1, n + 1):
            t = i / n
            ang += curl + rng.uniform(-0.04, 0.04)
            seg = length / n
            nx, ny = px + math.cos(ang) * seg, py + math.sin(ang) * seg
            wood.append((px, py, nx, ny, max(1, int((3.2 - order) * S * (1.2 - 0.8 * t))), order))
            # needles all round: seen from below they fan out to both sides and point forward
            if not (order == 0 and t < bare):
                dens = 3 if order > 0 else 2
                for _ in range(dens):
                    side = rng.choice((-1, 1))
                    na = ang + side * rng.uniform(0.5, 1.25) - rng.uniform(0, 0.2) * side * 0
                    nl = rng.uniform(7, 13) * S * (0.75 + 0.35 * t) * (0.85 if order == 2 else 1.0)
                    sx = px + (nx - px) * rng.random()
                    sy = py + (ny - py) * rng.random()
                    young = t > 0.82 and rng.random() < 0.6
                    needles.append((sx, sy, sx + math.cos(na) * nl, sy + math.sin(na) * nl, S, young))
            # side shoots, alternating
            if order < 2 and i % (2 if order == 0 else 3) == 0 and t < 0.93:
                side = 1 if (i // (2 if order == 0 else 3)) % 2 else -1
                ca = ang + side * rng.uniform(0.75, 1.05)
                if order == 0:
                    cl = length * 0.34 * (1 - t) ** 0.8 * rng.uniform(0.75, 1.1)
                    cl = min(cl, (H * 0.40 - abs(py - H / 2)) / max(abs(math.sin(ca)), 0.35))
                else:
                    cl = length * 0.38 * (1 - t) * rng.uniform(0.6, 1.1)
                if cl > 10 * S:
                    shoot(px, py, ca, cl, order + 1, 0.0)
            px, py = nx, ny
        # a tuft of needles round the tip bud
        for _ in range(10 if order == 0 else 6):
            na = ang + rng.uniform(-1.2, 1.2)
            nl = rng.uniform(6, 10) * S
            needles.append((px, py, px + math.cos(na) * nl, py + math.sin(na) * nl, S, True))

    shoot(8 * S, H / 2 + rng.uniform(-10, 10) * S, rng.uniform(-0.05, 0.05), W * 0.93, 0, rng.uniform(0.2, 0.32))
    rng.shuffle(needles)
    for (x0, y0, x1, y1, w, order) in wood:
        c = (52, 40, 30, 255) if order == 0 else (44, 40, 28, 255)
        d.line((x0, y0, x1, y1), fill=c, width=w)
    for (x0, y0, x1, y1, w, young) in needles:
        if young:
            c = (int(rng.uniform(38, 58)), int(rng.uniform(62, 84)), int(rng.uniform(22, 34)), 255)
        else:
            v = rng.uniform(0.75, 1.15)
            c = (int(20 * v), int(38 * v), int(22 * v), 255)
        d.line((x0, y0, x1, y1), fill=c, width=w)


rng = random.Random(a.seed)
rows = []
for r in range(2):
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    branch(rng, img)
    rows.append(img.resize((W // S, H // S), Image.LANCZOS))
out = Image.new("RGBA", (1024, 1024), (0, 0, 0, 0))
out.paste(rows[0], (0, 0))
out.paste(rows[1], (0, 512))
# colour bleed into transparent texels so filtering never pulls in black fringes
arr = np.asarray(out).astype(np.float32)
al = arr[..., 3:4] / 255
blur = np.asarray(Image.fromarray((arr[..., :3] * al).astype(np.uint8)).resize((64, 64), Image.BOX).resize((1024, 1024), Image.BILINEAR)).astype(np.float32)
wb = np.asarray(Image.fromarray((al[..., 0] * 255).astype(np.uint8)).resize((64, 64), Image.BOX).resize((1024, 1024), Image.BILINEAR)).astype(np.float32)[..., None] / 255
fill = blur / np.maximum(wb, 1e-3)
arr[..., :3] = arr[..., :3] * (al > 0.02) + np.clip(fill, 0, 255) * (al <= 0.02)
Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8)).save(a.out)
print("wrote", a.out)
