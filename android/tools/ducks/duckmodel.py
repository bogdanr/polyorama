"""The mallard drake as numbers: reads the rigged model (UC Davis, a .glb), poses its bones, and builds what it lacks:
open wings, feather by feather, and eyes. No Blender in here; render.py draws it, preview.py is a quick look.
World: X forward, Y the duck's left, Z up, centimetres. The camera looks from -Y, so the duck faces right."""
import json, struct, io, math
import numpy as np

CT = {5121: "u1", 5123: "<u2", 5125: "<u4", 5126: "<f4"}
NC = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}
MESH2WORLD = np.array([[0, 0, 1], [1, 0, 0], [0, 1, 0]], float)     # the file: x left, y up, z forward
BONES = dict(pelvis="Pelvis_bone_01", tail="Tail_bone_02", spine1="Spine1_bone_015", spine2="Spine2_bone_016",
             neck1="Neck1_bone_017", neck2="Neck2_bone_018", neck3="Neck3_bone_019", head="Head_bone_020",
             upper="Nostril_bone_021", jaw="Mandible_bone_023", jawtip="Beak_bone_024",
             **{s + n: s + "_" + b for s, t in (("r", ("04", "05", "06", "07", "08")), ("l", ("010", "011", "00", "012", "013")))
                for n, b in zip(("femur", "tibia", "meta", "ankle", "toe"),
                                [x + "_bone_" + y for x, y in zip(("Femur", "Tibia", "Metatarsus", "Ankle", "Toe"), t)])})
ORDER = ["pelvis", "tail", "spine1", "spine2", "neck1", "neck2", "neck3", "head", "upper", "jaw", "jawtip"] + \
        [s + n for s in "rl" for n in ("femur", "tibia", "meta", "ankle", "toe")]
PARENT = dict(tail="pelvis", spine1="pelvis", spine2="spine1", neck1="spine2", neck2="neck1", neck3="neck2", head="neck3",
              upper="head", jaw="head", jawtip="jaw",
              **{s + a: (s + b if b != "pelvis" else b) for s in "rl" for a, b in
                 (("femur", "pelvis"), ("tibia", "femur"), ("meta", "tibia"), ("ankle", "meta"), ("toe", "ankle"))})

REST = dict(jaw=dict(pitch=-13), upper=dict(pitch=0))              # the file has its bill a little open


def rot(pitch=0, yaw=0, roll=0):
    """degrees; pitch > 0 = nose down, yaw > 0 = to the duck's left (away from us), roll about the long axis"""
    p, y, r = (math.radians(a) for a in (pitch, yaw, roll))
    P = np.array([[math.cos(p), 0, math.sin(p)], [0, 1, 0], [-math.sin(p), 0, math.cos(p)]])
    Y = np.array([[math.cos(y), -math.sin(y), 0], [math.sin(y), math.cos(y), 0], [0, 0, 1]])
    R = np.array([[1, 0, 0], [0, math.cos(r), -math.sin(r)], [0, math.sin(r), math.cos(r)]])
    return Y @ P @ R


class Duck:
    def __init__(self, path):
        b = open(path, "rb").read()
        n = struct.unpack("<I", b[12:16])[0]
        j = json.loads(b[20:20 + n]); B = b[28 + n:]

        def acc(i):
            a = j["accessors"][i]; v = j["bufferViews"][a["bufferView"]]; c = NC[a["type"]]; dt = np.dtype(CT[a["componentType"]])
            o = v.get("byteOffset", 0) + a.get("byteOffset", 0); st = v.get("byteStride") or c * dt.itemsize
            return np.stack([np.frombuffer(B, dt, c, o + k * st) for k in range(a["count"])]).astype(float)
        p = j["meshes"][0]["primitives"][0]; at = p["attributes"]
        self.V = acc(at["POSITION"]) @ MESH2WORLD.T
        self.UV = acc(at["TEXCOORD_0"]); self.F = acc(p["indices"]).astype(int).reshape(-1, 3)
        J = acc(at["JOINTS_0"]).astype(int); W = acc(at["WEIGHTS_0"])
        sk = j["skins"][0]; ib = acc(sk["inverseBindMatrices"]).reshape(-1, 4, 4).transpose(0, 2, 1)
        names = {j["nodes"][nd]["name"][5:]: k for k, nd in enumerate(sk["joints"])}
        self.head = {}; self.W = np.zeros((len(self.V), len(ORDER)))
        for i, b_ in enumerate(ORDER):
            k = names[BONES[b_]]
            self.head[b_] = MESH2WORLD @ np.linalg.inv(ib[k])[:3, 3]
            self.W[:, i] = (W * (J == k)).sum(1)
        self.W[:, 0] += 1 - self.W.sum(1)
        self.images = []
        for im in j["images"]:
            v = j["bufferViews"][im["bufferView"]]; o = v.get("byteOffset", 0)
            self.images.append(B[o:o + v["byteLength"]])

    def pose(self, body=dict(), at=(0, 0, 0), bones={}, neck=None, stretch=1.0):
        """body: rot() of the whole duck about its pelvis; bones: name -> rot() args, on top of the parent.
        neck: dict(pitch=(n1, n2, n3, head), yaw=, roll=, share=(..4)) = world directions, whatever the body does."""
        G = {}
        for b in ORDER:
            h = self.head[b]
            if b == "pelvis":
                G[b] = (rot(**body), h + np.array(at, float)); continue
            Rp, tp = G[PARENT[b]]; hp = self.head[PARENT[b]]
            k = stretch if b in ("neck2", "neck3", "head") else 1.0
            t = tp + Rp @ ((h - hp) * k)
            if neck and b in ("neck1", "neck2", "neck3", "head"):
                i = ("neck1", "neck2", "neck3", "head").index(b); sh = neck.get("share", (.2, .5, .8, 1))[i]
                R = rot(neck["pitch"][i], neck.get("yaw", 0) * sh, neck.get("roll", 0) * sh)
            else:
                R = Rp @ rot(**{**REST.get(b, {}), **bones.get(b, {})})
            G[b] = (R, t)
        self.G = G
        out = np.zeros_like(self.V)
        for i, b in enumerate(ORDER):
            R, t = G[b]; out += self.W[:, i:i + 1] * ((self.V - self.head[b]) @ R.T + t)
        return out

    def on(self, bone, p):
        R, t = self.G[bone]
        return R @ (np.array(p, float) - self.head[bone]) + t


# ---- wings -------------------------------------------------------------------------------------------------------
def lerp(a, b, t): return a + (b - a) * t
def sstep(x): x = np.clip(x, 0, 1); return x * x * (3 - 2 * x)
def deg(a): return np.array([math.cos(math.radians(a)), math.sin(math.radians(a))])     # 0 = outward, 90 = backward

GREY, PALE, WHITE, BLACK = (np.array(c, float) for c in ((.40, .36, .32), (.66, .63, .59), (.95, .95, .94), (.09, .09, .11)))
BLUE = np.array((.05, .20, .85))
ACROSS = np.array([-1, -.55, -.09, 0, .09, .55, 1])
ALONG = np.array([0, .08, .2, .35, .5, .62, .72, .80, .86, .91, .95, .98, 1.0])


def feather(root, d, length, width, n0, tilt, colour, curve=.06):
    """a feather lying in the wing sheet: vertices (outward, back, off the sheet), faces, colours"""
    q = np.array([-d[1], d[0]]); v = []; c = []
    for t in ALONG:
        w = width / 2 * min(1, (t / .2) ** .5 if t else .25) * (math.sqrt(max(0, 1 - ((t - .78) / .22) ** 2)) if t > .78 else 1)
        w = max(w, .02)
        for a in ACROSS:
            p = root + d * length * t + q * (a * w + curve * length * t * t)
            v.append((p[0], p[1], n0 + tilt * a * width / 2 - .02 * abs(a) * width)); c.append(colour(t, a))
    m = len(ACROSS); f = []
    for i in range(len(ALONG) - 1):
        for k in range(m - 1):
            o = i * m + k; f += [(o, o + 1, o + m + 1), (o, o + m + 1, o + m)]
    return np.array(v), np.array(f), np.array(c)


def shaft(base, edge=None, tip=None, tipat=.9):
    def col(t, a):
        c = base * (1.0 + .10 * a)
        if edge is not None and abs(a) > .8: c = edge
        if tip is not None and t > tipat: c = tip
        if abs(a) < .05: c = c * .55 + .40
        return c
    return col


def speculum(t, a):
    if t > .93: return WHITE
    if t > .84: return BLACK
    return BLUE * (1.0 + .25 * a) if t > .3 else GREY


def wing(side, shoulder, R, up1, up2, fold=0.0, twist1=0.0, twist2=0.0, sweep=0.0, size=1.0):
    """One open wing. side -1 = the near (right) one. up1/up2: how high arm and hand are raised; fold 0 spread .. 1 closed."""
    a1, a2, a3 = lerp(8, 62, fold) + sweep, lerp(-14, -58, fold) + sweep, lerp(14, 92, fold) + sweep
    S = np.zeros(2); E = S + 9.0 * deg(a1); Wr = E + 9.5 * deg(a2); T = Wr + 7.5 * deg(a3)
    parts = []; add = lambda *k, **q: parts.append(feather(*k, **q))
    secdir = lambda t: lerp(100, 84, t) + .35 * (a2 + 14)
    pridir = lambda t: lerp(secdir(1) - 3, a3 + 6, t ** .85)
    for sgn, lin in ((1, False), (-1, True)):                       # the upper side, then the lining
        z = lambda n: sgn * n
        for i in range(10):                                         # primaries, the outermost on top
            t = i / 9; L = 12.5 + 6.5 * math.sin(math.radians(20 + 105 * t))
            add(Wr + (T - Wr) * t, deg(pridir(t)), L, 3.0, z(.10 + .02 * i), sgn * .10,
                shaft(PALE if lin else GREY * 1.05, None if lin else PALE * .95))
        for i in range(11):                                         # secondaries: the blue speculum
            t = i / 10
            add(E + (Wr - E) * t, deg(secdir(t)), 12.0, 2.5, z(.12 + .01 * i), sgn * .12,
                shaft(PALE * 1.1, WHITE, WHITE) if lin else speculum)
        for i in range(6):                                          # tertials close the gap to the body
            t = i / 5
            add(lerp(S * 1.0 + np.array([-2.0, 1.0]), E, t), deg(lerp(112, 101, t)), 13.5, 3.6, z(.16 + .02 * (5 - i)), sgn * .10,
                shaft(PALE * 1.05 if lin else GREY * 1.25, WHITE if lin else PALE))
        le = [S + np.array([-1.5, -3.0]), S * 0 + lerp(E, Wr, .25) * .75 + np.array([0, -3.0]), Wr + np.array([.2, -1.6]), T + deg(a3 - 60) * .9]
        re = [S + np.array([-1.5, 3.0]), E + deg(90) * .8, Wr + deg(secdir(1)) * .8, T + deg(a3) * .5]
        def curve(P, t):
            x = t * 3; i = min(int(x), 2); return lerp(P[i], P[i + 1], x - i)
        rows = [(1.0, 5.4, 2.1), (.78, 4.2, 1.9), (.55, 3.4, 1.7), (.33, 3.0, 1.6), (.12, 2.6, 1.5), (-.02, 2.2, 1.4)]
        for r, (v, L, w) in enumerate(rows):                        # coverts, row upon row up to the leading edge
            n = 22 if r < 2 else 25
            for i in range(n):
                t = i / (n - 1); p = lerp(curve(le, t), curve(re, t), v)
                dr = lerp(secdir(t * 1.4), a3 + 25, max(0, (t - .66) * 3) ** 1.2) if t > .66 else secdir(min(1, t * 1.5))
                thick = .55 * math.sqrt(max(.05, 1 - v)) * lerp(1.9, .5, t) + .30 + .10 * r
                if lin: col = shaft(WHITE * lerp(.90, .80, (i * 7 + r) % 3 / 2), WHITE * .70)
                elif r == 0 and .33 < t < .69: col = lambda q, a: BLACK if q > .88 else WHITE if q > .62 else GREY * 1.2
                else: col = shaft(GREY * (1.12 + .10 * ((i * 5 + r * 3) % 4) / 3), PALE * .92)
                add(p, deg(dr), L, w, z(thick), sgn * .10, col)
    # the sheet bends along the span: raise and twist change smoothly from arm to hand
    k = 0; Vs, Fs, Cs = [], [], []
    for v, f, c in parts: Vs.append(v); Fs.append(f + k); Cs.append(c); k += len(v)
    q = np.concatenate(Vs) * size; grid = np.linspace(-12, 60, 721); b = sstep((grid - 7) / 17)
    e = np.radians(lerp(up1, up2, b)); tw = np.radians(lerp(twist1, twist2, b)); st = grid[1] - grid[0]
    z0 = np.searchsorted(grid, 0); Y = np.cumsum(np.cos(e)) * st; Z = np.cumsum(np.sin(e)) * st; Y -= Y[z0]; Z -= Z[z0]
    f1 = lambda A: np.interp(q[:, 0], grid, A)
    y, z, e, tw = f1(Y), f1(Z), f1(e), f1(tw)
    N = np.stack([0 * e, -np.sin(e), np.cos(e)], 1); X = np.array([[1.0, 0, 0]])
    C = -X * np.cos(tw)[:, None] + N * np.sin(tw)[:, None]; M = N * np.cos(tw)[:, None] + X * np.sin(tw)[:, None]
    P = np.stack([0 * y, y, z], 1) + C * q[:, 1:2] + M * q[:, 2:3]
    P[:, 1] *= side
    return P @ np.asarray(R).T + shoulder, np.concatenate(Fs), np.clip(np.concatenate(Cs), 0, 1)
