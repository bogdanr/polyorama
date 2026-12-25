"""The frog who watches: one skin drawn over balls and bones (a distance field), so that every pose is only numbers.
Centimetres; the frog looks along +x, its left is +y. frog(name) -> [(mesh name, vertices, faces, colours)]"""
import math
import numpy as np
import pyopenvdb as vdb
from shapes import rgb, mix, ball, tube
SKIN, BACK, CREAM, LIP, TOE = rgb(.44, .84, .16), rgb(.13, .52, .13), rgb(1, .95, .66), rgb(.70, .93, .30), rgb(1, .60, .16)
unit = lambda v: np.asarray(v, float) / np.linalg.norm(v)
E = 0.11                                                           # the grid, cm


class Skin:
    def __init__(self): self.p = []
    def ell(self, c, r, axes=np.eye(3), k=1.0, col=SKIN, belly=None): self.p.append(("e", np.array(c, float), np.array(r, float), axes, k, col, belly))
    def bone(self, a, b, ra, rb, k=.8, col=SKIN, belly=None): self.p.append(("b", np.array(a, float), np.array(b, float), (ra, rb), k, col, belly))

    @staticmethod
    def dist(q, X):
        if q[0] == "e":
            v = (X - q[1]) @ q[3].T; k0 = np.linalg.norm(v / q[2], axis=-1); k1 = np.linalg.norm(v / q[2] ** 2, axis=-1); return k0 * (k0 - 1) / (k1 + 1e-6)
        ab = q[2] - q[1]; t = np.clip(((X - q[1]) @ ab) / (ab @ ab + 1e-9), 0, 1); return np.linalg.norm(X - q[1] - t[..., None] * ab, axis=-1) - (q[3][0] + (q[3][1] - q[3][0]) * t)

    def mesh(self, carve=None):
        lo = np.min([np.minimum(q[1], q[2] if q[0] == "b" else q[1]) - (max(q[3]) if q[0] == "b" else max(q[2])) for q in self.p], 0) - .6
        hi = np.max([np.maximum(q[1], q[2] if q[0] == "b" else q[1]) + (max(q[3]) if q[0] == "b" else max(q[2])) for q in self.p], 0) + .6
        X = np.stack(np.meshgrid(*[np.arange(a, b, E) for a, b in zip(lo, hi)], indexing="ij"), -1).astype(np.float32); D = None
        for q in self.p:
            d = self.dist(q, X); k = q[4]
            if D is None: D = d
            else: h = np.clip(.5 + .5 * (D - d) / k, 0, 1); D = D * (1 - h) + d * h - k * h * (1 - h)
        if carve: D = carve(X, D)
        g = vdb.FloatGrid(1.0); g.copyFromArray(np.clip(D, -.6, .6).astype(np.float32)); v, tri, quad = g.convertToPolygons(0.0)
        G = np.stack(np.gradient(D), -1); i = tuple(np.clip(np.round(v).astype(int), 0, np.array(D.shape) - 1).T); n = G[i]; n /= np.linalg.norm(n, axis=1)[:, None] + 1e-9
        v = v * E + lo; f = np.asarray(quad, int)
        if len(tri): f = np.concatenate([f, np.concatenate([tri, tri[:, 2:]], 1)])
        W = np.stack([np.exp(-np.maximum(self.dist(q, v), 0) * 4.5) for q in self.p], 1); C = np.zeros((len(v), 3))
        spot = np.sin(v[:, 0] * 1.5 + 1.3 * np.sin(v[:, 1] * 1.1)) * np.sin(v[:, 1] * 1.7 + v[:, 2] * .9 + .6) * np.sin(v[:, 2] * 1.3 + v[:, 0] * .6)
        for j, q in enumerate(self.p):
            c = np.broadcast_to(q[5], C.shape)
            if q[6] is not None:                                   # green above with dark spots, cream below
                w = n @ unit(q[6]); c = mix(c, BACK, np.clip((spot - .30) * 7, 0, 1) * np.clip(.25 - w * 1.5, 0, 1) * .9); c = mix(c, CREAM, np.clip((w - .12) * 6, 0, 1))
            C += W[:, j:j + 1] * c
        return v, f, C / W.sum(1)[:, None]


def turn(pitch=0, yaw=0):
    """the head's own axes: forward, left, up"""
    p, y = math.radians(pitch), math.radians(yaw); f = np.array([math.cos(p) * math.cos(y), math.cos(p) * math.sin(y), math.sin(p)]); s = np.array([-math.sin(y), math.cos(y), 0]); return np.stack([f, s, np.cross(f, s)])


# hip, chest, head; one side of the limbs (the other is its mirror); lids: 0 open .. 1 shut
SIT = dict(hip=(-3.4, 0, 3.3), chest=(1.4, 0, 5.6), head=(3.4, 0, 8.7), pitch=8, yaw=0, lid=.12, look=(-.35, -1, .10),
           leg=[(-3.6, 2.6, 3.0), (-.9, 5.6, 5.7), (-4.3, 5.8, 1.2), (-.7, 7.2, .55)], foot=(1, .30, 0), arm=[(2.0, 2.9, 5.2), (2.5, 4.3, 2.9), (4.4, 3.2, .75)], hand=(1, .15, -.05))
POSES = dict(
    frog0=dict(), frogblink=dict(lid=1), frog1=dict(sac=1, pitch=14, lid=.45),
    froglook=dict(pitch=30, yaw=-34, lid=0, look=(-1, -.55, .62), head=(3.0, -.5, 9.0), grin=1),
    frogcheer0=dict(hip=(-1.2, 0, 5.4), chest=(.4, 0, 9.4), head=(1.6, 0, 13.0), pitch=10, open=1, lid=0, belly=(1, 0, -.15), look=(-.6, -1, .35),
                    leg=[(-1.0, 2.0, 5.0), (2.3, 5.0, 4.8), (-1.4, 5.2, 1.1), (2.4, 6.4, .55)], arm=[(.5, 3.0, 10.3), (.6, 5.8, 11.4), (1.4, 7.0, 15.0)], hand=(.1, .25, 1)),
    frogcheer1=dict(hip=(-1.0, 0, 10.8), chest=(.2, 0, 15.2), head=(1.3, 0, 18.9), pitch=16, open=1.25, lid=0, belly=(1, 0, -.05), look=(-.6, -1, .5),
                    leg=[(-.9, 2.0, 10.2), (1.5, 4.8, 7.8), (-1.2, 4.9, 4.4), (.2, 6.0, 1.6)], foot=(.35, .3, -1), arm=[(.4, 3.0, 16.2), (.3, 6.2, 17.6), (.9, 8.2, 21.2)], hand=(.1, .5, 1)),
    frogduck=dict(hip=(-4.2, 0, 2.3), chest=(.8, 0, 2.7), head=(3.9, 0, 3.4), pitch=-4, lid=2, frown=1,
                  leg=[(-4.0, 2.4, 2.0), (-1.2, 6.2, 2.0), (-5.2, 6.6, .9), (-2.4, 8.8, .55)], foot=(1, .6, 0), arm=[(1.5, 3.4, 2.6), (2.0, 6.7, 4.9), (4.3, 3.5, 8.15)], hand=(1, -.10, -.22)))


POSES.update(
    froghit=dict(hip=(-3.0, 0, 0), chest=(2.0, 0, .6), head=(4.4, 0, 2.4), pitch=22, open=1.1, lid=0, daze=1, belly=(0, 0, -1), leg=[(-3.0, 2.2, -.2), (-4.6, 5.6, 1.6), (-7.6, 5.0, -2.2), (-10.4, 6.6, -2.6)], foot=(-1, .3, -.2), arm=[(2.2, 3.0, .2), (2.0, 6.0, -1.0), (3.6, 8.0, 1.6)], hand=(.4, .8, .5)),
    frogwet=dict(hip=(-4.0, 0, -6.4), chest=(-.6, 0, -2.6), head=(1.4, 0, 2.3), pitch=2, lid=.62, frown=1, look=(-.2, -1, .15), leg=[(-4.0, 2.2, -6.6), (-3.0, 4.6, -7.0), (-5.0, 4.6, -9.0), (-4.0, 5.0, -10)], arm=[(.2, 3.0, -2.2), (1.4, 5.9, -1.0), (4.0, 5.3, 1.25)], hand=(1, -.10, -.12)))
for k_ in ("hip", "chest", "head"): q_ = POSES["frogcheer1"]; q_[k_] = (*q_[k_][:2], q_[k_][2] + 3.2)      # clear of its pad
for k_ in ("leg", "arm"): q_[k_] = [(a, b, c + 3.2) for a, b, c in q_[k_]]


def frog(name, to_local, more={}):
    """to_local turns a direction of the picture into the frog's own"""
    p = {**SIT, **POSES[name], **more}; S = Skin(); hip, chest, h = (np.array(p[k], float) for k in ("hip", "chest", "head")); out = []
    bel = p.get("belly", (.55, 0, -.85)); ax = unit(chest - hip); A = np.stack([ax, [0, 1, 0], np.cross(ax, [0, 1, 0])]); flat = name == "frogduck"
    S.ell(hip, (3.3, 3.5, 2.1 if flat else 2.9), A, belly=bel); S.ell((hip + chest) / 2, (3.9, 3.6, 2.1 if flat else 2.8), A, 1.5, belly=bel); S.ell(chest, (2.8, 3.4, 2.1 if flat else 2.7), A, 1.5, belly=bel)
    H = turn(p["pitch"], p["yaw"]); F, L, U = H; at = lambda f, s, u: h + f * F + s * L + u * U; op = p.get("open", 0)
    S.bone(chest, at(-1.4, 0, -.6), 2.6, 2.7, 1.5, belly=bel)
    S.ell(h, (3.9, 4.7, 2.7), H, 1.4, belly=-U + .25 * F); S.ell(at(1.4, 0, -.45), (3.3, 4.1, 2.05), H, 1.0, belly=-U + .25 * F)
    if op: S.ell(at(.8, 0, -1.5 - .9 * op), (3.3, 3.7, 2.1), H, 1.0, belly=-U + .3 * F)
    if p.get("sac"): S.ell(at(1.7, 0, -3.1), (3.5, 3.9, 3.2), H, .45, col=rgb(1, .97, .74))
    for s in (1, -1): S.ell(at(.9, s * 2.75, 2.35), (1.75, 1.7, 1.65), H, .9)
    m = np.array([1, 1, 1.0])
    for s in (1, -1):
        m = np.array([1, s, 1.0]); a, b, c, d = (np.array(q, float) * m for q in p["leg"])
        S.bone(a, b, 2.25 if p["leg"] is SIT["leg"] else 2.0, 1.45, 1.0, belly=(0, -s * .8, -.6)); S.bone(b, c, 1.2, .72, .5); S.bone(c, d, .72, .60, .4)
        def fan(o, way, spread, n, long, thin, tip):               # fingers with round orange tips
            way = unit(np.array(way) * m); side = np.cross(way, [0, 0, 1.0]) if abs(way[2]) < .8 else np.array([0, 1.0, 0]); side = unit(side)
            for t in np.linspace(-1, 1, n):
                w = unit(way + side * t * spread); e = o + w * long * (1 - .22 * t * t); S.bone(o, e, thin * 1.15, thin, .35); S.ell(e, (tip,) * 3, k=.25, col=TOE)
        fan(d, p["foot"], .75, 4, 2.7, .36, .56); a, b, c = (np.array(q, float) * m for q in p["arm"])
        S.bone(a, b, 1.15, .85, .9, belly=bel); S.bone(b, c, .85, .62, .5); fan(c, p["hand"], .85, 4, 1.9, .33, .52)

    def smile(v):                                                  # where the mouth runs, in the head's own axes
        x = (v - h) @ H.T; phi = np.arctan2(x[..., 1] / 4.4, (x[..., 0] + .6) / 4.6); q = np.abs(phi) / 1.25
        lift = -.95 + (1.25 * q ** 2 if not p.get("frown") else .55 - .8 * q ** 2 + .16 * np.sin(phi * 9)) + (.25 * q ** 2 if p.get("grin") else 0)
        return x, phi, q, x[..., 2] - lift

    def hollow(v):
        x = (v - at(3.0, 0, -1.15 - .55 * op)) @ H.T; return np.maximum((np.linalg.norm(x / np.array([3.3, 3.05, 1.35 + .75 * op]), axis=-1) - 1) * 1.5, x[..., 2] - .55 - .10 * x[..., 1] ** 2 * .6)

    def carve(X, D):
        if op: return np.maximum(D, -hollow(X))
        x, phi, q, w = smile(X); return D + .30 * np.exp(-(w / .20) ** 2) * (q < 1) * (x[..., 0] > -1) * (np.abs(D) < 1.2) * (np.linalg.norm(x, axis=-1) < 6.5)
    v, f, c = S.mesh(carve); near = np.linalg.norm(v - h, axis=1) < 6.8
    if op:
        d = hollow(v); inn = np.clip(.5 - d * 5, 0, 1) * near; c = mix(c, LIP, np.exp(-((d - .25) / .22) ** 2) * near * .8); c = mix(c, rgb(.62, .10, .14), inn)
        out.append(("tongue", *ball(at(2.7, 0, -2.25 - .75 * op), 1, rgb(1, .46, .52), 12, (2.0, 2.0, .75))))
    else:
        x, phi, q, w = smile(v); on = near * (q < 1.02) * (x[:, 0] > -1); c = mix(c, LIP, np.exp(-((np.abs(w) - .42) / .25) ** 2) * on * .7); c = mix(c, rgb(.07, .20, .06), np.clip((.24 - np.abs(w)) * 12, 0, 1) * on)
    x = (v - h) @ H.T
    for s in (1, -1): c = mix(c, rgb(.05, .22, .06), np.clip((.24 - np.hypot(x[:, 1] - s * .75, x[:, 2] - .62)) * 14, 0, 1) * (x[:, 0] > 3))   # nostrils
    out.append(("skin", v, f, c)); look = unit(to_local(np.array(p["look"], float))); lid = p["lid"]
    for s in (1, -1):                                              # eyes: gold, a wide pupil, a spark; lids of skin
        o = at(1.45, s * 3.05, 2.65); R = 1.52; g = unit(look + .55 * unit(F + .45 * s * L)); v, f, c = ball((0, 0, 0), 1, rgb(1, 1, 1), 44); n = v
        side = unit(np.cross(U, g)); up = np.cross(g, side); a, b, z = n @ side, n @ up, n @ g
        c = mix(rgb(1, .80, .12), rgb(1, .55, .08), np.clip(np.hypot(a, b) * 1.6 - .5, 0, 1)); c = mix(c, rgb(.98, .97, .88), np.clip((np.hypot(a, b) - .80) * 14 + (z < 0) * 20, 0, 1))
        da = p.get("daze", 0) * (s * 1.1 + p.get("turn", 0)); pa, pb, pr = (a - .34 * math.cos(da), b - .34 * math.sin(da), .55) if p.get("daze") else (a, b, 1); c = mix(c, rgb(.02, .02, .03), np.clip((1 - np.hypot(pa / (.56 * pr), pb / (.43 * pr + (.10 if pr < 1 else 0)))) * 9, 0, 1) * (z > 0)); r = np.full(len(n), R)
        c = mix(c, rgb(1, 1, 1), np.clip((.15 - np.hypot(a + .20, b - .20)) * 30, 0, 1) * (z > 0))
        if lid:
            e = n @ unit(U - .15 * g); edge = 1 - 1.55 * min(lid, 1); skin = e > edge if lid < 1 else np.ones(len(n), bool); r = np.where(skin, R * 1.05, R); c = np.where(skin[:, None], mix(SKIN, LIP, .35 * np.ones(len(n))), c)
            q = b + .28 - .55 * a * a if lid == 1 else b - .10 + (.42 * np.abs(a) if lid == 2 else 0)
            line = (np.clip((.10 - np.abs(q)) * 22, 0, 1) * (np.abs(a) < .82) * (z > 0)) if lid >= 1 else np.clip((.07 - np.abs(e - edge)) * 25, 0, 1); c = mix(c, rgb(.05, .22, .05), line)
        out.append(("eye%d" % s, o + n * r[:, None], f, c))
    return out
