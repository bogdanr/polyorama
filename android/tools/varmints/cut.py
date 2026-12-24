#!/usr/bin/env python3
"""Cuts one picture of a creature into the parts of a puppet: <species>.toml -> <species>.rig + <species>.webp (+ .png).

    cut.sh <species>          (tools/varmints/creatures/<species>.toml, picture on DATA)

A spec, in picture pixels (y down), points from the head end / the hip outwards:

    species = "cockroach"
    view = "top"                     # top | side
    picture = "roach/a/beauty.png"   # RGBA, in $VARM (default DATA tmp/varm3)
    front = [185, 625]               # nose
    back = [748, 625]                # end of the body: front -> back is the body's axis
    origin = [430, 625]              # where it turns (top); side: a point on the ground under its middle
    length = 0.065                   # metres from front to back on the wall
    res = 2000                       # atlas texels a metre (900 = one screen pixel at size "life")
    [grade]                          # exposure (x), gamma (<1 = dark parts lighter), sat, rim (0..1), rim_mm
    # [[tint]]: poly, colour = [r, g, b], amount, gain, shine (how white its highlights stay), feather: a wash of colour
    [k]                              # the puppet's keys, see Puppet.kt and Critter.kt
    [[part]]
    name = "leg.l1"                  # a limb with n+1 points becomes n bones leg.l1.1 ..
    z = 1                            # drawn low to high; body is 10 by convention (a limb: one number, or one per bone)
    pts = [[..], ..]
    hw = 14                          # half width of the strip to cut (one number, or one per bone)
    poly = [[..], ..]                # optional: only what is inside this outline
    minus = ["body"]                 # optional: not what is inside those parts' outlines (the gap is filled from beside it)
    rest = [[..], ..]                # optional: where the points are on the living creature, mm (x forward, y left / up)
    fat = 1.5                        # optional: drawn this much wider than cut (thin legs, feelers)
    n = 10                           # optional: bend it at n points (feelers, tails, a snake-like body)
    shade = 1.0
    cap = 0.7                        # optional: how far the strip goes on past its ends, in half widths ([a, b] too)
    twin = "leg.r1"                  # optional: the same picture mirrored for the other side
    same = "leg.l3"                  # optional: the picture of that part (cut before this one) again, at this `rest`; no pts, hw
"""
import math, os, sys, tomllib
import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage as nd

HERE = os.path.dirname(os.path.abspath(__file__))
DATA = os.environ.get("VARM", "/mnt/nvme0n1p6/hy300/tmp/varm3")


def load(spec):
    im = np.asarray(Image.open(os.path.join(DATA, spec["picture"])).convert("RGBA")).astype(np.float32) / 255
    g = spec.get("grade", {})
    a = im[..., 3]
    rgb = im[..., :3] * g.get("exposure", 1.0)
    lum = rgb @ np.array([0.2126, 0.7152, 0.0722], np.float32)
    # A gentle shoulder, so a lighter picture does not clip.
    y = np.clip(lum, 0, None) ** g.get("gamma", 1.0)
    y = np.where(y > 0.7, 0.7 + 0.3 * (1 - np.exp(-(y - 0.7) / 0.3)), y)
    rgb = rgb * (y / np.maximum(lum, 1e-4))[..., None]
    rgb = y[..., None] + (rgb - y[..., None]) * g.get("sat", 1.0)
    # A wash of colour inside an outline, light and dark kept: wing cases that came out grey.
    for t in spec.get("tint", []):
        m = (outline(t["poly"], a.shape, t.get("feather", 8)) * t.get("amount", 0.8))[..., None]
        c = np.array(t["colour"], np.float32); c = c / (c @ np.array([0.2126, 0.7152, 0.0722], np.float32))
        yy = np.clip(rgb @ np.array([0.2126, 0.7152, 0.0722], np.float32), 0, 1)[..., None]
        shine = np.clip((yy - 0.45) / 0.55, 0, 1) * t.get("shine", 0.5)
        rgb = rgb * (1 - m) + m * (yy * t.get("gain", 1.0) * (c * (1 - shine) + shine))
    rim = g.get("rim", 0.0)
    if rim > 0:
        r = g.get("rim_mm", 1.2) / 1000 / spec["_mpp"]
        inside = nd.gaussian_filter((a > 0.5).astype(np.float32), r)
        e = np.clip((1 - inside) * 2, 0, 1)[..., None]
        # Light from behind takes a little of the creature's own colour.
        rgb = rgb + rim * e * (0.45 * np.array(g.get("rim_colour", [0.80, 0.88, 1.0]), np.float32) + 0.8 * rgb)
    rgb = np.clip(rgb, 0, 1)
    return np.dstack([rgb * a[..., None], a])


def per(v, i):
    """One value for the whole part, or one per bone."""
    return v[i] if isinstance(v, list) else v


def outline(poly, shape, feather=1.2):
    m = Image.new("L", (shape[1], shape[0]), 0)
    ImageDraw.Draw(m).polygon([tuple(p) for p in poly], fill=255)
    return nd.gaussian_filter(np.asarray(m).astype(np.float32) / 255, feather)


def resample(pts, n):
    p = np.asarray(pts, float)
    if len(p) > 2:       # through the points in a smooth curve
        out = []
        q = np.vstack([2 * p[0] - p[1], p, 2 * p[-1] - p[-2]])
        for i in range(1, len(q) - 2):
            for t in np.linspace(0, 1, 24, endpoint=False):
                out.append(0.5 * ((2 * q[i]) + (q[i + 1] - q[i - 1]) * t + (2 * q[i - 1] - 5 * q[i] + 4 * q[i + 1] - q[i + 2]) * t * t
                                  + (3 * q[i] - q[i - 1] - 3 * q[i + 1] + q[i + 2]) * t ** 3))
        p = np.vstack([out, p[-1]])
    s = np.concatenate([[0], np.cumsum(np.hypot(*np.diff(p, axis=0).T))])
    w = np.linspace(0, s[-1], n)
    return np.stack([np.interp(w, s, p[:, 0]), np.interp(w, s, p[:, 1])], 1)


def strip(pic, pts, hw, ca, cb, px_per_tex):
    """The picture along pts laid straight: t to the right, the creature's left side (or its top) up."""
    p = np.asarray(pts, float)
    d = np.diff(p, axis=0); L = np.hypot(*d.T); s = np.concatenate([[0], np.cumsum(L)])
    W = max(4, round((ca + s[-1] + cb) / px_per_tex)); H = max(4, round(2 * hw / px_per_tex))
    k = max(1, min(8, math.ceil(px_per_tex)))
    t = (np.arange(W * k) + 0.5) / (W * k) * (ca + s[-1] + cb) - ca
    c = (np.arange(H * k) + 0.5) / (H * k) * 2 * hw - hw
    tan = d / np.maximum(L, 1e-6)[:, None]
    # Directions at the points: the mean of both sides, as the puppet draws it.
    vt = np.vstack([tan[0], (tan[:-1] + tan[1:]) if len(tan) > 1 else np.zeros((0, 2)), tan[-1]]); vt /= np.maximum(np.hypot(*vt.T), 1e-6)[:, None]
    tt = np.clip(t, 0, s[-1])
    x = np.interp(tt, s, p[:, 0]); y = np.interp(tt, s, p[:, 1])
    tx = np.interp(tt, s, vt[:, 0]); ty = np.interp(tt, s, vt[:, 1]); n = np.hypot(tx, ty); tx /= n; ty /= n
    ex = t - tt; x = x + tx * ex; y = y + ty * ex
    # y down in the picture: the left of (tx, ty) is (ty, -tx); row 0 is the left side.
    X = x[None, :] - ty[None, :] * c[:, None] * 1.0; Y = y[None, :] + tx[None, :] * c[:, None]
    out = np.stack([nd.map_coordinates(pic[..., i], [Y - 0.0, X - 0.0], order=1, mode="constant") for i in range(4)], -1)
    return out.reshape(H, k, W, k, 4).mean((1, 3)), (X, Y, k)


def fill_gap(st, keep):
    """Where a part was hidden (keep ~ 0) its picture goes on from beside it along the strip."""
    H, W, _ = st.shape
    col = np.array([keep[:, i][st[:, i, 3] > 0.3].mean() if (st[:, i, 3] > 0.3).any() else 0 for i in range(W)])
    ok = np.where((col > 0.85))[0]
    if len(ok) == 0: return st * keep[..., None]
    out = st * keep[..., None]
    for i in range(W):
        if col[i] <= 0.85:
            j = ok[np.argmin(abs(ok - i))]
            if abs(j - i) < 0.75 * W: 
                # mirrored about the edge of what is seen, so it does not smear
                m = min(max(2 * j - i, 0), W - 1); m = m if col[m] > 0.85 else j
                out[:, i] = st[:, m] * keep[:, m, None]
    return out


def main():
    spec_path = sys.argv[1]; outdir = sys.argv[2]
    spec = tomllib.load(open(spec_path, "rb"))
    F = np.array(spec["front"], float); B = np.array(spec["back"], float); O = np.array(spec["origin"], float)
    mpp = spec["length"] / np.hypot(*(F - B)); spec["_mpp"] = mpp
    side = spec["view"] == "side"
    fwd = (F - B) / np.hypot(*(F - B))
    left = np.array([fwd[1], -fwd[0]])                       # y down
    if side:
        if spec.get("level", True): fwd = np.array([math.copysign(1.0, fwd[0]), 0.0])
        left = np.array([0.0, -1.0])
    def creature(p): q = (np.asarray(p, float) - O) * mpp; return np.stack([q @ fwd, q @ left], -1)
    pics = {spec["picture"]: load(spec)}
    def picture(name):
        if name not in pics: pics[name] = load(dict(spec, picture=name))
        return pics[name]
    parts = spec["part"]
    polys = {p["name"]: outline(p["poly"], pics[spec["picture"]].shape) for p in parts if "poly" in p}
    ppt = 1 / (spec.get("res", 1600) * mpp)                  # picture px per texel
    done = []
    for p in parts:
        name = p["name"]; limb = name.removeprefix("h:").split(".")[0] in ("leg", "arm")
        if "same" in p:
            rest = np.array(p["rest"], float) / 1000
            for i in range(len(rest) - 1 if limb else 1):
                src = next(g for s, g in done if s is not None and g["name"] == (f"{p['same']}.{i + 1}" if limb else p["same"]))
                pr = rest[i:i + 2] if limb else resample(rest, len(src["pts"]))
                # Longer or shorter than the first one: thicker or thinner by half as much.
                q = np.hypot(*np.diff(pr, axis=0).T).sum() / np.hypot(*np.diff(src["pts"], axis=0).T).sum(); w = p.get("fat", q ** 0.5)
                geo = dict(src, name=f"{name}.{i + 1}" if limb else name, z=per(p.get("z", src["z"]), i), shade=p.get("shade", src["shade"]),
                           capA=src["capA"] * q, capB=src["capB"] * q, hw=src["hw"] * w, ink=src["ink"] * w, pts=pr)
                done.append((None, geo))
                if "twin" in p:
                    done.append((None, dict(geo, name=f"{p['twin']}.{i + 1}" if limb else p["twin"], mirror=0 if side else 1,
                                            pts=pr * ([1, 1] if side else [1, -1]))))
            continue
        pic = picture(p.get("picture", spec["picture"]))
        if p["name"] in polys: pic = pic * polys[p["name"]][..., None]
        gain = p.get("gain", 1.0)
        if gain != 1.0: pic = np.dstack([np.minimum(pic[..., :3] * gain, pic[..., 3:]), pic[..., 3]])
        hidden = None
        for m in p.get("minus", []): hidden = polys[m] if hidden is None else np.maximum(hidden, polys[m])
        src = [np.array(q, float) for q in p["pts"]]
        rest = np.array(p["rest"], float) / 1000 if "rest" in p else creature(src)
        if limb: pieces = [(f"{name}.{i + 1}", np.array([src[i], src[i + 1]]), np.array([rest[i], rest[i + 1]]), i) for i in range(len(src) - 1)]
        else:
            n = p.get("n", len(src))
            pieces = [(name, resample(src, n) if n != len(src) else np.array(src), resample(rest, n) if n != len(rest) else np.array(rest), 0)]
        for (nm, ps, pr, i) in pieces:
            hw = p["hw"][i] if isinstance(p["hw"], list) else p["hw"]
            cap = p.get("cap", 0.7 if limb else 0.0); ca, cb = (cap if isinstance(cap, list) else (cap, cap))
            ca *= hw; cb *= hw
            st, (X, Y, k) = strip(pic, ps, hw, ca, cb, ppt)
            H, W, _ = st.shape
            def fold(m): return m.reshape(H, k, W, k).mean((1, 3))
            keep = np.ones((H, W), np.float32)
            if hidden is not None: keep *= 1 - fold(nd.map_coordinates(hidden, [Y, X], order=1))
            if limb and len(src) > 2:                       # a bone does not take its neighbours' flesh along
                def dist(a, b):
                    d = b - a; t = np.clip(((X - a[0]) * d[0] + (Y - a[1]) * d[1]) / max(d @ d, 1e-6), 0, 1)
                    return np.hypot(X - a[0] - t * d[0], Y - a[1] - t * d[1])
                own = dist(src[i], src[i + 1]); eps = 0.35 * hw
                near = np.ones_like(own)
                for j in range(len(src) - 1):
                    if j != i: near = np.minimum(near, np.clip((dist(src[j], src[j + 1]) + eps - own) / (0.2 * hw + 1e-6), 0, 1))
                st = st * fold(near)[..., None]
            if hidden is not None: st = fill_gap(st, keep)
            a = st[..., 3]
            cols = a[:, (a.max(0) > 0.4)]
            ink = 0.5 * np.median((cols > 0.4).sum(0)) / H * 2 if cols.size else 1.0     # share of the half width
            fat = p.get("fat", 1.0); fat = fat[i] if isinstance(fat, list) else fat
            # The strip's length in the picture and on the creature may differ (rest): caps follow the length.
            sl = np.hypot(*np.diff(pr, axis=0).T).sum() / max(1e-9, np.hypot(*np.diff(ps, axis=0).T).sum() * mpp)
            geo = dict(name=nm, z=per(p.get("z", 1), i), shade=p.get("shade", 1.0), mirror=0, tex=len(done), capA=ca * mpp * sl, capB=cb * mpp * sl,
                       hw=hw * mpp * fat, ink=max(1e-5, ink * hw * mpp * fat), pts=pr)
            # In a mirrored picture (it looks left in profile) up stays up: rows are flipped when it was walked the other way.
            done.append((st, geo))
            if "twin" in p:
                tw = p["twin"] if not limb else f"{p['twin']}.{i + 1}"
                done.append((None, dict(geo, name=tw, mirror=0 if side else 1, shade=p.get("twin_shade", p.get("shade", 1.0)), z=per(p.get("twin_z", p.get("z", 1)), i),
                                        pts=pr * ([1, 1] if side else [1, -1]) + np.array(p.get("twin_shift", [0, 0]), float) / 1000)))
    # Rows: the strip's top row must be the creature's left (its top, in profile). Our walk gives the left of the direction
    # walked, in the picture; the puppet does the same in creature space, so a creature looking left in its picture (mirrored
    # when placed in creature space) has them the other way up.
    flipped = side and fwd[0] < 0
    texs = [(i, s[::-1] if flipped else s) for i, (s, _) in enumerate(done) if s is not None]
    pad = 2
    area = sum((s.shape[0] + 2 * pad) * (s.shape[1] + 2 * pad) for _, s in texs)
    widest = max(s.shape[1] for _, s in texs) + 2 * pad
    best = None
    for w in range(max(32, (widest + 7) // 8 * 8), 2049, 8):
        x = y = row = 0; pos = {}
        for i, s in sorted(texs, key=lambda q: -q[1].shape[0]):
            h, ww = s.shape[0] + 2 * pad, s.shape[1] + 2 * pad
            if x + ww > w: x = 0; y += row; row = 0
            pos[i] = (x + pad, y + pad); x += ww; row = max(row, h)
        h = (y + row + 7) // 8 * 8
        if best is None or w * h < best[0] * 0.98: best = (w * h, w, h, pos)
    _, w, h, pos = best
    atlas = np.zeros((h, w, 4), np.float32)
    for i, s in texs: x, y = pos[i]; atlas[y:y + s.shape[0], x:x + s.shape[1]] = s
    # Straight alpha, colour carried out past the edges so no dark seam shows.
    a = atlas[..., 3:]; rgb = np.where(a > 1e-3, atlas[..., :3] / np.maximum(a, 1e-3), 0)
    ix = nd.distance_transform_edt(a[..., 0] < 0.25, return_distances=False, return_indices=True)
    rgb = np.where(a > 0.25, rgb, rgb[ix[0], ix[1]])
    img = Image.fromarray((np.clip(np.dstack([rgb, a]), 0, 1) * 255 + 0.5).astype(np.uint8), "RGBA")
    os.makedirs(outdir, exist_ok=True)
    sp = spec["species"]
    img.save(os.path.join(outdir, sp + ".png"))
    img.save(os.path.join(outdir, sp + ".webp"), quality=spec.get("quality", 82), method=6, alpha_quality=80)
    lines = [f"species {sp}", f"view {spec['view']}", f"atlas {sp}.webp {w} {h}"]
    lines += [f"k {k} {v}" for k, v in spec.get("k", {}).items()]
    f = lambda v: f"{v:.5f}".rstrip("0").rstrip(".") if abs(v) > 5e-6 else "0"
    twin_of = None
    for s, g in done:
        at = pos[g["tex"]]; t = done[g["tex"]][0]; sz = (t.shape[1], t.shape[0])
        lines.append(" ".join(["p", g["name"], str(g["z"]), f(g["shade"]), str(g["mirror"]), str(at[0]), str(at[1]), str(sz[0]), str(sz[1]),
                               f(g["capA"]), f(g["capB"]), f(g["hw"]), f(g["ink"])] + [f(v) for v in g["pts"].reshape(-1)]))
    open(os.path.join(outdir, sp + ".rig"), "w").write("\n".join(lines) + "\n")
    size = os.path.getsize(os.path.join(outdir, sp + ".webp"))
    print(f"{sp}: atlas {w}x{h}, {size / 1024:.1f} KB, {len(done)} parts")


main()
