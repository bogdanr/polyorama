"""Draws poses with Blender: blender -b --factory-startup --python render.py -- model.glb outdir [frame...]   (env SS, SAMPLES)
One PNG a pose, straight alpha, SS x 640 texels a metre, the pivot at the same pixel in each (frames.json)."""
import bpy, bmesh, sys, os, json, math
import numpy as np
from mathutils import Vector
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from duckmodel import Duck
from poses import F
from moves import M as MOVES
from scene import build
from studio import *
model, out, *names = sys.argv[sys.argv.index("--") + 1:]
os.makedirs(out, exist_ok=True)
duck = Duck(model); F = {**F, **MOVES}; WET = bool(os.environ.get("WET"))      # WET=1: the old swimming poses with the new water line


def image(data, name, colour=True):
    path = os.path.join(out, name); open(path, "wb").write(data)
    im = bpy.data.images.load(path)
    if not colour: im.colorspace_settings.name = "Non-Color"
    return im


def grade(im):
    """what is dark on the skin is no light on a wall: greens and browns up, black to a deep blue-grey"""
    a = np.array(im.pixels[:], np.float32).reshape(im.size[1], im.size[0], 4); c = a[..., :3]; g = c.copy()
    mx = c.max(-1); mn = c.min(-1); sat = (mx - mn) / (mx + 1e-4)
    h, w = mx.shape; v, u = np.mgrid[0:h, 0:w]; u = u / w; v = 1 - v / h                       # v from the top, as in the file
    lum = c @ np.array([.3, .6, .1], np.float32)
    head = ((v > .74) & (u > .28) & (u < .84)) | ((v > .88) & (u < .28))
    bill = (c[..., 0] > 1.35 * c[..., 2]) & (c[..., 0] > .95 * c[..., 1]) & (lum > .25)
    green = np.stack([.05 + .25 * lum, .20 + 1.55 * lum, .13 + .45 * lum], -1); leafy = c[..., 1] > 1.05 * c[..., 0]
    beak = (v > .73) & (v < .885) & ~leafy & np.where(v < .80, (u > .36) & (u < .56), (u > .415) & (u < .515))                          # with its nostrils and nail
    chest = (((v < .80) & (u > .56)) | ((v < .88) & (u < .35 - .5 * (v - .74))) | ((v > .86) & (v < .905) & (u < .28))) & (c[..., 0] > 1.05 * c[..., 1])
    ring = ((v > .725) & (v < .775) & (u > .57) & (u < .87) | (v > .86) & (v < .905) & (u > .10) & (u < .30)) & (mn > .27) & (sat < .45)
    near = head & leafy & (lum > .08)
    for k in (1, 2, 4, 8): near = near | np.roll(near, k, 0) | np.roll(near, -k, 0) | np.roll(near, k, 1) | np.roll(near, -k, 1)
    ring &= near
    for _ in range(4): ring = ring | np.roll(ring, 1, 0) | np.roll(ring, -1, 0) | np.roll(ring, 1, 1) | np.roll(ring, -1, 1)
    ring &= mx > .02; hd = head & ~bill & ~beak & ~chest; g[hd] = green[hd]; head = head & ~chest
    brown = ~head & (c[..., 0] > 1.18 * c[..., 1]) & (lum < .30) & (sat > .25)
    g[brown] = (c[brown] ** .72) * np.array([1.18, .92, .80])
    grey = ~head & ~brown; g[grey] = c[grey] ** .80
    blue = (c[..., 2] > 1.5 * c[..., 0]) & ~head; g[blue] = np.clip(c[blue] * np.array([.8, 1.15, 1.35]), 0, 1)
    dark = ~head & (g.max(-1) < .16); g[dark] = g[dark] * .8 + np.array([.095, .11, .15])
    g[ring] = (.96, .96, .94); a[..., :3] = np.clip(g, 0, 1); return a


def paint(name, a):
    im = bpy.data.images.new(name, a.shape[1], a.shape[0]); im.pixels[:] = a.ravel(); im.update(); return im


a = grade(image(duck.images[0], "skin.img")); skin = paint("skin", a)
b = a.copy(); hh, ww = b.shape[:2]; v, u = np.mgrid[0:hh, 0:ww]     # in flight the speculum is on the open wing, not on the back
for x0, x1 in ((.486, .598), (.852, .964)):
    y0, y1, x0, x1 = hh - int(.578 * hh), hh - int(.425 * hh), int(x0 * ww), int(x1 * ww); q = b[y0 - 1:y1 + 1, x0 - 1:x1 + 1, :3].astype(float)
    for _ in range(9000): q[1:-1, 1:-1] = (q[:-2, 1:-1] + q[2:, 1:-1] + q[1:-1, :-2] + q[1:-1, 2:]) / 4
    m = np.random.default_rng(1).normal(0, 1, q[1:-1, 1:-1, :1].shape)                     # with a grain like the plumage round it
    for _ in range(2): m = (m + np.roll(m, 1, 0) + np.roll(m, -1, 0) + np.roll(m, 1, 1) + np.roll(m, -1, 1)) / 5
    b[y0:y1, x0:x1, :3] = np.clip(q[1:-1, 1:-1] * (1 + .16 * m), 0, 1)
fly = paint("fly", b); bump = image(duck.images[1], "bump.img", False)


MAT = dict(body=mat("body", skin, rough=.45, nrm=bump), fly=mat("fly", fly, rough=.45, nrm=bump), eye=mat("eye", colour=(.018, .010, .006), rough=.12),
           glint=mat("glint", glow=3.0), white=mat("white", colour=(.95, .93, .86), rough=.2), drop=mat("drop", colour=(.62, .84, 1), rough=.05, glow=.55), lid=mat("lid", colour=(.006, .075, .035), rough=.6), tuft=mat("tuft", attr=True, rough=.55), wing=mat("wing", attr=True, rough=.6), curl=mat("curl", attr=True, rough=.3))


for name in [n for n in names if n in F] or list(F):
    p = F[name]; ms, head = build(duck, p)
    for n, v, f, uv, col in ms:
        key = "".join(c for c in n if c.isalpha()); o = put(n, v, f, MAT["fly" if key == "body" and p.get("wing") else key], uv, col)
        if key == "body":                                          # close the seams of the skin, then round it off
            bm = bmesh.new(); bm.from_mesh(o.data); bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=.002); bm.to_mesh(o.data); bm.free()
            s = o.modifiers.new("s", "SUBSURF"); s.levels = s.render_levels = 1
    facts = dict(head=[float(head[0]), float(head[2])]) if p["kind"] != "dabble" else {}
    if p["kind"] in ("water", "dabble"): facts["cut"] = 0
    if "cut" in facts and (WET or p.get("wet")): facts["wet"] = 1
    P = np.concatenate([v for n, v, *_ in ms]); lo, hi = P.min(0), P.max(0)
    shoot(out, name, [math.ceil(x) + 2 for x in (-lo[0], hi[0], (1 if "wet" in facts else 0) if "cut" in facts else -lo[2], hi[2])], **facts)
done(out, F)
