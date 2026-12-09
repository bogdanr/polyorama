#!/usr/bin/env python3
"""Snow Globe: look for colour artefacts on every wall before the owner does (owner 2026-12-08: "very bad artefacts
from the colors, in the windows and in the christmas decorations").

    sgvenv/bin/python -I check.py --wall http://<wall>:8400 [--out DIR] [--size 1920x1080] [--sides left,back] [--seam]

Draws each side of the room (the lab: /api/scene/frame, by the unit that shows that side) for both occasions at several
moments of the light installation, and flags:

  christmas   any patch of strong colour that is not warm (the Christmas lights are warm white: a blue, green or
              magenta patch is a mistake; a TV's blue window is allowed up to TV_MAX px)
  new_year    a patch of strong colour that the same wall does not have on Christmas (so not the painted walls
              or the moonlit snow) and that is bigger than a few bulbs' halos (BLOB_MAX px at 1080p: a coloured
              block of wall or snow); the party's one coloured window is allowed up to TV_MAX px
  both        a seam: the wall keeps the plate and redraws a strip of it a frame, so a frame reached by running
              is compared with the same frame drawn whole (a row more than SEAM_MAX of 255 apart over a fifth
              of its width is a strip out of step: 12 to 15 before the cross-fade, 2026-12-08)

Writes a contact sheet of what it flagged (boxes drawn) to OUT and prints one line a frame; exit 1 if anything is flagged.
"""
import argparse
import io
import os
import sys
import time
import urllib.request

import cv2
import numpy as np
from PIL import Image

UNITS = {"front": "1e664c07b63d2b34", "left": "8c30c7daa17f277e", "right": "1643e686aedd72f7", "back": "b398c5898807c2fa"}
TIMES = [160, 210, 260, 310, 360, 410, 460]  # one a program of the light installation (50 s each)
BLOB_MAX = 2000
TV_MAX = 9000
SEAM_MAX = 6
SEAM_T = 500
SEAM_RUN = 54


def frame(wall, q, t):
    with urllib.request.urlopen(f"{wall}/api/scene/frame?{q}&t={t:.4f}", timeout=120) as r:
        return np.asarray(Image.open(io.BytesIO(r.read())).convert("RGB"))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wall", required=True)
    ap.add_argument("--out", default="/mnt/nvme0n1p6/hy300/snowglobe/tmp/check")
    ap.add_argument("--size", default="1920x1080")
    ap.add_argument("--snow", default="light")
    ap.add_argument("--seam", action="store_true", help="only the seam test")
    ap.add_argument("--sides", default=",".join(UNITS), help="which sides of the room (front,left,right,back)")
    a = ap.parse_args()
    w, h = (int(x) for x in a.size.split("x"))
    os.makedirs(a.out, exist_ok=True)
    k = (w * h) / (1920 * 1080)
    bad = 0
    tiles = []
    ref = {}
    for occ in ("christmas", "new_year"):
        for side, unit in UNITS.items():
            if side not in a.sides.split(","):
                continue
            q = f"id=snowglobe&occasion={occ}&moments=rare&unit={unit}&w={w}&h={h}&seed=7&snow={a.snow}"
            for i in range(5):  # the pictures load, the village wakes
                frame(a.wall, q, 100 + i * 10)
                time.sleep(2)
            for t in ([] if a.seam else TIMES):
                im = frame(a.wall, q, t)
                hsv = cv2.cvtColor(im, cv2.COLOR_RGB2HSV)
                hue, sat, val = hsv[..., 0].astype(int) * 2, hsv[..., 1], hsv[..., 2]
                strong = (sat > 150) & (val > 110)
                warm = (hue < 62) | (hue > 345)  # red through amber to yellow
                if occ == "christmas":
                    mask = strong & ~warm
                    ref[(side, t)] = cv2.cvtColor(im, cv2.COLOR_RGB2LAB).astype(int)
                else:
                    # Not what the wall has on Christmas too (the same picture: its painted walls, its blue snow).
                    lab_ = cv2.cvtColor(im, cv2.COLOR_RGB2LAB).astype(int)
                    d = np.abs(lab_[..., 1:] - ref[(side, t)][..., 1:]).max(axis=2)
                    mask = strong & ~((hue > 18) & (hue < 62)) & (d > 22)
                mask = cv2.morphologyEx(mask.astype(np.uint8), cv2.MORPH_CLOSE, np.ones((3, 3), np.uint8))
                n, lab, st, _ = cv2.connectedComponentsWithStats(mask, connectivity=8)
                flags = []
                party = 0
                for c in range(1, n):
                    x, y, bw, bh, area = st[c]
                    blue = np.median(hue[lab == c])
                    if occ == "christmas":
                        # A TV's window: one bluish block, allowed; anything else coloured is not.
                        if area < 12 * k or (190 < blue < 260 and area < TV_MAX * k and bw < 140 and bh < 200):
                            continue
                    elif area < BLOB_MAX * k:
                        continue
                    elif party == 0 and area < TV_MAX * k and bw < 160 and bh < 240 and area > 0.45 * bw * bh:
                        party = 1  # the party's window: one filled block
                        continue
                    flags.append((x, y, bw, bh, area))
                print(f"{occ:9} {side:5} t={t}: {'ok' if not flags else str(len(flags)) + ' flagged ' + str([(int(f[0]), int(f[1]), int(f[4])) for f in flags[:6]])}")
                if flags:
                    bad += len(flags)
                    out = im.copy()
                    for x, y, bw, bh, _ in flags:
                        cv2.rectangle(out, (x - 6, y - 6), (x + bw + 6, y + bh + 6), (0, 255, 0), 3)
                    Image.fromarray(out).save(os.path.join(a.out, f"{occ}-{side}-{t}.jpg"), quality=88)
                    if len(tiles) < 12:
                        tiles.append(cv2.resize(out, (640, 360), interpolation=cv2.INTER_AREA))
            # A seam: the same frame reached by running (the plate redrawn a strip a frame) and drawn whole.
            # SEAM_RUN frames of running: the wall fades from one kept picture to the next and is in step three rounds
            # of strips after a jump of the clock. (The clock going back makes the village appear again: so back a
            # minute, and forward in steps until it has.)
            end = SEAM_T + SEAM_RUN / 30
            frame(a.wall, q, end - 5)
            one = frame(a.wall, q, end).astype(int)
            for back in (60, 50, 40, 30, 20, 10):
                frame(a.wall, q, end - back)
            for i in range(SEAM_RUN):
                frame(a.wall, q, SEAM_T + i / 30)
            run = frame(a.wall, q, end).astype(int)
            d = np.abs(one - run).max(axis=2)
            # A strip out of step is rows of difference from edge to edge; a figure that came back at another moment
            # of its walk after the clock's jump is not: a row's 80th percentile, the worst row.
            worst = int(np.percentile(d, 80, axis=1).max())
            print(f"{occ:9} {side:5} seam: {'ok' if worst <= SEAM_MAX else 'FLAGGED'} (worst row {worst} of 255, max {int(d.max())})")
            if worst > SEAM_MAX:
                bad += 1
                Image.fromarray(np.clip(d * 12, 0, 255).astype(np.uint8)).save(os.path.join(a.out, f"{occ}-{side}-seam.png"))
    if tiles:
        rows = [np.hstack(tiles[i:i + 3] + [np.zeros_like(tiles[0])] * (3 - len(tiles[i:i + 3]))) for i in range(0, len(tiles), 3)]
        Image.fromarray(np.vstack(rows)).save(os.path.join(a.out, "flagged.jpg"), quality=88)
    print(f"check: {'ok, nothing flagged' if not bad else str(bad) + ' patches flagged, see ' + a.out}")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
