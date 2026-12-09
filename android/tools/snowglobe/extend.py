#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG5): widen a plate for a wide wall by painting more village on its sides.

    sgvenv/bin/python -I extend.py --on ON.jpg --off OFF.jpg --out PREFIX [--left 0.4] [--right 0.4] [--what TEXT]

A 21:9 photograph covers about two projectors; the Living room's front wall has three. For each side: a canvas the
generator's size holds the plate's edge at full scale next to an empty grey strip, the generator paints the strip
(continuing the scene, the reference unchanged), the lights-off twin of the new strip is painted from it, and both
are stitched to the originals with a feathered seam. Writes PREFIX-on.jpg and PREFIX-off.jpg.
"""
import argparse
import os
import subprocess
import sys

import cv2
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
TMP = "/mnt/nvme0n1p6/hy300/snowglobe/tmp"


def gen(out, prompt, refs):
    os.makedirs(TMP, exist_ok=True)
    pf = out + ".txt"
    with open(pf, "w") as f:
        f.write(prompt)
    cmd = [sys.executable if False else "python3", "-I", os.path.join(HERE, "imagegen.py"), "gen", out, pf,
           "--model", "gemini-3-pro-image", "--aspect", "21:9", "--size", "4K"]
    for r in refs:
        cmd += ["--ref", r]
    res = subprocess.run(cmd, capture_output=True, text=True)
    print(res.stdout.strip(), res.stderr.strip()[-300:])
    path = res.stdout.strip().split(" ")[0]
    return np.asarray(Image.open(path).convert("RGB"))


def shift_onto(ref, img):
    """Sub-pixel translation of [img] onto [ref] (same size)."""
    def grad(a):
        g = cv2.GaussianBlur(cv2.cvtColor(a, cv2.COLOR_RGB2GRAY).astype(np.float32) / 255, (0, 0), 1.2)
        return cv2.magnitude(cv2.Sobel(g, cv2.CV_32F, 1, 0), cv2.Sobel(g, cv2.CV_32F, 0, 1))
    (dx, dy), _ = cv2.phaseCorrelate(grad(ref).astype(np.float64), grad(img).astype(np.float64))
    m = np.float32([[1, 0, -dx], [0, 1, -dy]])
    return cv2.warpAffine(img, m, (img.shape[1], img.shape[0]), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT), (dx, dy)


def side(on, off, frac, where, what, tag, err_max=14.0):
    h, w = on.shape[:2]
    keep = int(round(w * (1 - frac)))
    new = w - keep
    canvas = np.full_like(on, 128)
    if where == "left":
        canvas[:, new:] = on[:, :keep]
    else:
        canvas[:, :keep] = on[:, w - keep:]
    cp = os.path.join(TMP, f"{tag}-{where}-canvas.png")
    Image.fromarray(canvas).save(cp)
    okf = os.path.join(TMP, f"{tag}-{where}.ok")
    if os.path.exists(okf):
        g = np.asarray(Image.open(os.path.join(TMP, f"{tag}-{where}-on-reg.png")).convert("RGB"))
        go = np.asarray(Image.open(os.path.join(TMP, f"{tag}-{where}-off-reg.png")).convert("RGB"))
        print(f"  {where}: reusing the accepted strip")
        if where == "left":
            return g[:, :new], go[:, :new], g[:, new:new + 160], go[:, new:new + 160]
        return g[:, keep:], go[:, keep:], g[:, keep - 160:keep], go[:, keep - 160:keep]
    prompt = (f"This ultra-wide night photograph has an empty flat grey area on its {where} side. Paint that grey area so the "
              f"photograph continues seamlessly to the {where}: {what} Same village, same camera height and perspective, same "
              "moonlight from the upper left, same warm window light, same colour grade, same pure black sky with a few faint "
              "stars. The edge of the frame on that side falls into deep shadow. Keep every pixel of the existing photograph "
              "exactly as it is. No people, no text.")
    for attempt in range(4):
        g = gen(os.path.join(TMP, f"{tag}-{where}-on.png"), prompt, [cp])
        g = cv2.resize(g, (w, h), interpolation=cv2.INTER_AREA) if g.shape[:2] != (h, w) else g
        # The generator may nudge the kept part: register the whole canvas on it before cutting the new strip. When
        # it painted a new picture instead of continuing this one (it happens), the kept part does not register: again.
        g, d = shift_onto(canvas, g)
        kept = (slice(None), slice(new, None)) if where == "left" else (slice(None), slice(0, keep))
        err = np.abs(g[kept].astype(np.float32) - canvas[kept].astype(np.float32)).mean()
        # A seam: the new strip's edge column against the kept part's (the generator sometimes starts a new house there).
        b = new if where == "left" else keep
        L = cv2.cvtColor(g, cv2.COLOR_RGB2GRAY).astype(np.float32)
        lo = int(h * 0.15); hi = int(h * 0.85)
        seam = np.abs(L[lo:hi, b] - L[lo:hi, b - 1]).mean()
        ref = np.abs(L[lo:hi, b - 40] - L[lo:hi, b - 41]).mean() + np.abs(L[lo:hi, b + 40] - L[lo:hi, b + 39]).mean()
        print(f"  {where}: attempt {attempt}: canvas shifted by ({d[0]:.1f}, {d[1]:.1f}), kept part differs by {err:.1f}, seam {seam:.1f} vs {ref / 2:.1f}")
        if abs(d[0]) < 8 and abs(d[1]) < 8 and err < err_max and seam < ref * 1.2 + 2:
            break
    else:
        raise SystemExit(f"{where}: the generator would not continue the picture")
    offp = (f"Exactly the same photograph as the reference image, every detail identical and in place. The only change: every "
            "artificial light is switched off: windows dark, lanterns, bulbs and strings of lights off, no warm pools of light. "
            "Lit only by faint cold moonlight from the upper left. Do not move, add or remove anything.")
    gp = os.path.join(TMP, f"{tag}-{where}-on-reg.png")
    Image.fromarray(g).save(gp)
    go = gen(os.path.join(TMP, f"{tag}-{where}-off.png"), offp, [gp])
    go = cv2.resize(go, (w, h), interpolation=cv2.INTER_AREA) if go.shape[:2] != (h, w) else go
    go, d2 = shift_onto(g, go)
    print(f"  {where}: lights-off strip shifted by ({d2[0]:.1f}, {d2[1]:.1f})")
    Image.fromarray(go).save(os.path.join(TMP, f"{tag}-{where}-off-reg.png"))
    open(okf, "w").write("ok")
    if where == "left":
        return g[:, :new], go[:, :new], g[:, new:new + 160], go[:, new:new + 160]
    return g[:, keep:], go[:, keep:], g[:, keep - 160:keep], go[:, keep - 160:keep]


def stitch(core, strip, overlap_gen, where):
    """[strip] beside [core]; the 160 px of [core] next to it cross-fade from the generator's version (which matches the
    strip) to the original."""
    core = core.astype(np.float32)
    n = overlap_gen.shape[1]
    ramp = np.linspace(0, 1, n, dtype=np.float32)[None, :, None]
    if where == "left":
        core[:, :n] = overlap_gen * (1 - ramp) + core[:, :n] * ramp
        return np.concatenate([strip.astype(np.float32), core], 1)
    ramp = ramp[:, ::-1]
    core[:, -n:] = overlap_gen * (1 - ramp) + core[:, -n:] * ramp
    return np.concatenate([core, strip.astype(np.float32)], 1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--on", required=True)
    ap.add_argument("--off", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--left", type=float, default=0.4)
    ap.add_argument("--right", type=float, default=0.4)
    # How far the generator's copy of the kept part may be from it (mean of 255): 14 for a calm picture; one full of
    # tinsel and lanterns comes back 17 to 22 apart when it is continued well (New Year's square, 2026-12-08).
    ap.add_argument("--err", type=float, default=14.0)
    ap.add_argument("--what-left", default="more snow-covered Saxon house fronts around the square, with lit windows.")
    ap.add_argument("--what-right", default="more snow-covered Saxon house fronts around the square, with lit windows.")
    a = ap.parse_args()
    on = np.asarray(Image.open(a.on).convert("RGB")); off = np.asarray(Image.open(a.off).convert("RGB"))
    off, _ = shift_onto(on, off)
    tag = os.path.basename(a.out)
    con, coff = on.astype(np.float32), off.astype(np.float32)
    if a.left > 0:
        s_on, s_off, o_on, o_off = side(on, off, a.left, "left", a.what_left, tag, a.err)
        con = stitch(con, s_on, o_on, "left"); coff = stitch(coff, s_off, o_off, "left")
    if a.right > 0:
        s_on, s_off, o_on, o_off = side(on, off, a.right, "right", a.what_right, tag, a.err)
        con = stitch(con, s_on, o_on, "right"); coff = stitch(coff, s_off, o_off, "right")
    Image.fromarray(np.clip(con, 0, 255).astype(np.uint8)).save(a.out + "-on.jpg", quality=95)
    Image.fromarray(np.clip(coff, 0, 255).astype(np.uint8)).save(a.out + "-off.jpg", quality=95)
    print(a.out, con.shape)


if __name__ == "__main__":
    main()
