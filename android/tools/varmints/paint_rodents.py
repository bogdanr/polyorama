#!/usr/bin/env python3
"""The mouse's and the rat's layers for cut.py, painted apart from one profile render each: paint_rodents.py mouse|rat

$VARM/<species>/... -> $VARM/<species>/p/{body,head,ear,whisk,fleg,hleg,tail}.png, same pixels. The renders:
  mouse  render.sh --model <mouse_house.glb> --view side --yaw 90 --px 1200 --samples 12 --meter 0.3 --out mouse/house
  rat    blender -b street_rat.blend --python render_creature.py -- --view side --px 1800 --samples 40 --meter 0.32
         --glow 0.35 --fill 2.2 --out $VARM/rat/a          (its hair needs these many pixels and samples)
The rim of light is painted here, from the whole outline (grade rim = 0), so no cut edge gets one. Points in picture pixels.
"""
import os, sys
import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage as nd

who = sys.argv[1]; V = os.environ.get("VARM", "/mnt/nvme0n1p6/hy300/tmp/varm3") + "/" + who + "/"
im = np.asarray(Image.open(V + dict(mouse="house", rat="a")[who] + "/beauty.png").convert("RGBA")).astype(np.float32) / 255
S = im.shape[:2]; Y, X = np.mgrid[:S[0], :S[1]].astype(np.float32); alpha = im[..., 3].copy()

def ramp(v, a, b): t = np.clip((v - a) / (b - a), 0, 1); return t * t * (3 - 2 * t)
def fade(a, b): d = (b[0] - a[0], b[1] - a[1]); return ramp((X - a[0]) * d[0] + (Y - a[1]) * d[1], 0, d[0] ** 2 + d[1] ** 2)
def mask(p, feather=1.0):
    m = Image.new("L", S[::-1], 0); ImageDraw.Draw(m).polygon([tuple(q) for q in p], fill=255)
    return nd.gaussian_filter(np.asarray(m).astype(np.float32) / 255, feather)
def oval(cx, cy, rx, ry, feather): return ramp(np.hypot((X - cx) / rx, (Y - cy) / ry), 1 + feather, 1 - feather)
def bone(a, b, ra, rb):
    """Soft flesh round a bone, ra wide at a and rb at b."""
    d = np.subtract(b, a); t = np.clip(((X - a[0]) * d[0] + (Y - a[1]) * d[1]) / (d @ d), 0, 1)
    return ramp(np.hypot(X - a[0] - t * d[0], Y - a[1] - t * d[1]) / (ra + (rb - ra) * t), 1.0, 0.55)
def cut(m, src=None): o = (im if src is None else src).copy(); o[..., 3] *= m; return o
def grey(a): return (a[..., :3] @ np.array([.3, .6, .1], np.float32))[..., None]
def tint(a, k, m, lift=.02): a[..., :3] += (np.clip(grey(a) * np.array(k) + lift, 0, 1) - a[..., :3]) * m[..., None]
def patch(m, dx, dy): im[:] = im * (1 - m[..., None]) + np.stack([nd.shift(im[..., i], (-dy, -dx), order=1, mode="nearest") for i in range(4)], -1) * m[..., None]
def whiskers(hairs, w):
    k = 4; W = Image.new("L", (S[1] * k, S[0] * k), 0); d = ImageDraw.Draw(W); u = np.linspace(0, 1, 24)
    for x0, y0, x1, y1 in hairs:
        q = np.stack([x0 + (x1 - x0) * u, (1 - u) ** 2 * y0 + 2 * u * (1 - u) * ((y0 + y1) / 2 - 9) + u * u * y1], 1) * k
        for i in range(23): d.line([*map(float, q[i]), *map(float, q[i + 1])], fill=int(235 - 115 * i / 23), width=round(k * w * (1 - .55 * i / 23)))
    return np.dstack([np.full(S, c, np.float32) for c in (.76, .74, .70)] + [np.asarray(W.resize(S[::-1], Image.LANCZOS)).astype(np.float32) / 255])
def lit(r, k):
    e = np.clip((1 - nd.gaussian_filter((alpha > .5).astype(np.float32), r)) * 2, 0, 1)[..., None]
    im[..., :3] = np.clip(im[..., :3] + k * e * (.4 * np.array([.8, .88, 1]) + .8 * im[..., :3]), 0, 1)
def calm_yellow(k):
    w = np.clip((im[..., 0] - im[..., 2]) * 5 - .6, 0, 1)[..., None] * k; im[..., :3] = im[..., :3] * (1 - w) + grey(im) * np.array([1.07, .99, .89]) * w

def even(small, large, k, on):
    """Patches wider than small come nearer to what is round them; hair and small shadows stay."""
    n = lambda s: np.stack([nd.gaussian_filter(im[..., i] * alpha, s) for i in range(3)], -1) / np.maximum(nd.gaussian_filter(alpha, s), .05)[..., None]
    im[..., :3] *= 1 + (np.clip(n(large) / np.maximum(n(small), .02), .5, 1.8) - 1) * k * on[..., None]

if who == "mouse":
    calm_yellow(.6)
    # The belly goes over into the coat: hair from the flank above, only a little paler lower down.
    b = mask([(436,300),(446,262),(470,246),(548,246),(566,262),(580,300),(585,322),(436,300)], 5) * ramp(Y, 236, 268)
    flank = np.stack([nd.shift(im[..., i], (62, 0), order=1, mode="nearest") for i in range(3)], -1) * (1.0 + .30 * ramp(Y, 255, 305))[..., None]
    im[..., :3] += (flank * np.array([1.0, .99, .97]) - im[..., :3]) * .8 * b[..., None]
    even(11, 45, .7, oval(512, 250, 92, 80, .3))
    lit(4, .2); whole = im.copy()
    ear = cut(mask([(357,176),(351,170),(348,160),(348,146),(351,127),(358,112),(368,99),(378,92),(390,90),(398,94),(402,103),(403,118),(400,135),(392,149),(380,163),(368,174)]))
    patch(mask([(346,180),(343,150),(348,120),(360,96),(376,86),(394,86),(408,98),(408,140),(400,168),(376,186)], 3), 62, 26)      # the coat under it
    body = cut(mask([(404,137),(440,139),(480,129),(520,119),(560,118),(600,127),(630,145),(655,180),(675,220),(688,250),(692,275),(688,298),(676,310),(655,316),(625,313),(600,315),(575,311),(540,303),(500,296),(452,288),(436,286),(415,289),(392,284),(372,266),(350,240),(338,218),(338,196),(350,168),(376,142)], 1.6))
    head = cut(mask([(219,134),(228,126),(250,121),(280,113),(310,109),(340,111),(365,119),(400,137),(425,145),(425,215),(390,240),(352,238),(322,216),(300,212),(270,202),(245,185),(228,168),(219,150)]) * fade((412,190), (366,178)))
    big = np.stack([nd.map_coordinates(im[..., i], [(Y - 148) / 1.22 + 148, (X - 297) / 1.22 + 297], order=1) for i in range(3)], -1)          # the eye
    head[..., :3] += (big - head[..., :3]) * oval(297, 148, 19, 19, .2)[..., None]
    fl = cut(np.maximum(np.maximum(bone((408,226), (424,282), 34, 26), bone((424,282), (404,312), 24, 17)) * (Y < 296),
                        mask([(391,288),(389,306),(380,326),(350,331),(322,342),(326,350),(385,350),(398,342),(416,314),(424,294)])), whole)
    hl = cut(np.maximum(np.maximum(bone((628,222), (592,276), 46, 34), bone((592,276), (606,318), 32, 24)) * (Y < 318),
                        mask([(586,314),(587,330),(540,324),(505,328),(497,342),(500,350),(575,352),(620,338),(630,314)])), whole)
    fur = np.stack([nd.shift(whole[..., i], (52, 4), order=1, mode="nearest") for i in range(3)], -1)     # not the pale line behind its forearm
    fl[..., :3] += (fur - fl[..., :3]) * (ramp(X - .55 * (330 - Y), 392, 404) * ramp(Y, 262, 280) * ramp(Y, 336, 318))[..., None]
    tint(fl, (1.42, 1.10, 1.02), ramp(Y, 312, 332) * ramp(X, 412, 392), .03); tint(hl, (1.42, 1.10, 1.02), ramp(Y, 318, 332) * ramp(X, 612, 590), .03)
    tail = cut(mask([(620,240),(690,270),(720,280),(1100,200),(1100,320),(700,330),(620,316)])); tint(tail, (1.75, 1.38, 1.27), np.ones(S), .05)
    whisk = whiskers([(236,152,165,118),(236,152,158,140),(236,152,160,162),(236,152,170,184),(236,152,186,200)], 2.4)
else:
    calm_yellow(.75)
    even(16, 80, .82, ramp(X, 330, 420) * ramp(X, 960, 860) * ramp(Y, 368, 335))       # its grey and brown patches
    lit(7, .18); whole = im.copy()
    ear = cut(mask([(368,132),(362,120),(361,108),(367,88),(374,78),(384,72),(396,71),(406,75),(415,87),(419,102),(418,114),(412,130),(402,140),(386,145)], 1.4)); tint(ear, (1.22, .97, .88), np.full(S, .5))
    patch(mask([(348,120),(362,60),(428,60),(448,112),(444,148),(400,168),(348,168)], 5), 80, 24)
    ix = nd.distance_transform_edt(alpha < .9, return_distances=False, return_indices=True); im[..., :3] = im[..., :3][ix[0], ix[1]]
    crown = mask([(300,148),(330,132),(364,118),(400,110),(444,104),(444,180),(300,180)], 1.5)
    im[..., 3] = np.maximum(im[..., 3] * (1 - mask([(356,40),(428,40),(428,112),(400,110),(364,118),(356,124)], .8)), crown)
    body = cut(mask([(364,132),(400,112),(450,102),(500,90),(560,64),(640,38),(720,30),(790,40),(850,70),(890,116),(920,180),(950,224),(984,252),(984,312),(940,304),(880,296),(824,304),(770,316),(724,314),(690,322),(600,326),(536,322),(480,320),(444,304),(410,292),(380,260),(360,200)], 1.6) * fade((984,278), (936,264)))
    head = cut(mask([(172,260),(180,242),(210,220),(250,190),(270,164),(300,148),(340,128),(380,114),(430,106),(476,100),(476,300),(444,306),(410,298),(340,302),(280,294),(230,294),(200,282),(188,266)], 1.2) * fade((452,200), (376,200)))
    fl = cut(np.maximum(np.maximum(bone((488,205), (524,296), 64, 46), bone((524,296), (482,340), 42, 30)) * (Y < 326),
                        mask([(446,310),(444,336),(400,344),(352,362),(356,370),(400,372),(480,372),(524,344),(552,316)], 1.2)), whole)
    hl = cut(np.maximum(np.maximum(bone((800,195), (752,262), 78, 58), bone((752,262), (790,325), 54, 40)) * (Y < 322),
                        mask([(738,312),(752,328),(744,344),(700,346),(668,364),(672,372),(750,376),(800,368),(822,345),(828,308)], 1.2)), whole)
    tint(fl, (1.12, .82, .75), ramp(Y, 330, 350) * ramp(X, 500, 455), .03); tint(hl, (1.12, .82, .75), ramp(Y, 330, 350) * ramp(X, 800, 768), .03)
    tail = cut(mask([(880,200),(960,236),(1040,260),(1660,350),(1660,380),(1400,368),(1120,344),(980,314),(880,300)]), whole)
    ring = nd.gaussian_filter(1 - .13 * (np.sin((X + .22 * Y) * np.pi / 6.2) > .45), 1); v = grey(tail) * np.array([1.04, .77, .70]) + .01
    tail[..., :3] += (v * ring[..., None] - tail[..., :3]) * ramp(X, 924, 1014)[..., None]
    whisk = whiskers([(228,234,148,176),(220,242,120,204),(224,252,112,248),(220,260,128,292),(230,264,168,320)], 2.4)

os.makedirs(V + "p", exist_ok=True)
for name, l in dict(body=body, head=head, ear=ear, whisk=whisk, fleg=fl, hleg=hl, tail=tail).items():
    Image.fromarray((np.clip(l, 0, 1) * 255 + .5).astype(np.uint8), "RGBA").save(f"{V}p/{name}.png")
