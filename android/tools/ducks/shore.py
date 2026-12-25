"""What stands round the pond, for scene.webp: blender ... --python shore.py -- moon.png outdir [frame...]
The far bank carries its own moonlight in its colours; frog, dragonfly, grass and feather stand in the duck's light."""
import bpy, sys, os, math
import numpy as np
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from studio import *
from shapes import *
from frog import frog, POSES
moonpng, out, *names = sys.argv[sys.argv.index("--") + 1:]; os.makedirs(out, exist_ok=True)
LEAF = mat("leaf", attr=True, rough=.42); WETSKIN = mat("skin", attr=True, rough=.30); EYE = mat("eye", attr=True, rough=.08); GOLD = mat("gold", attr=True, rough=.38)
def lit(m, k): t = m.node_tree; p = t.nodes["Principled BSDF"]; t.links.new(t.nodes["Color Attribute"].outputs[0], p.inputs["Emission Color"]); p.inputs["Emission Strength"].default_value = k; return m
lit(WETSKIN, .22); lit(EYE, .35); lit(GOLD, .30)


def flat(name, alpha=1.0):
    """the colour itself, no light: what the numbers say is what the wall shows"""
    m = bpy.data.materials.new(name); m.use_nodes = True; t = m.node_tree; t.nodes.clear(); a = t.nodes.new("ShaderNodeVertexColor"); a.layer_name = "c"; e = t.nodes.new("ShaderNodeEmission"); e.inputs[1].default_value = 2 ** .62
    o = t.nodes.new("ShaderNodeOutputMaterial"); t.links.new(a.outputs[0], e.inputs[0]); last = e
    if alpha < 1: x = t.nodes.new("ShaderNodeBsdfTransparent"); last = t.nodes.new("ShaderNodeMixShader"); last.inputs[0].default_value = alpha; t.links.new(x.outputs[0], last.inputs[1]); t.links.new(e.outputs[0], last.inputs[2])
    t.links.new(last.outputs[0], o.inputs[0]); return m


FLAT = flat("flat"); GLASS = flat("glass", .46)
unit = lambda v: np.asarray(v, float) / (np.linalg.norm(v, axis=-1, keepdims=True) + 1e-9)


# ---- the far bank ------------------------------------------------------------------------------------------------
MOONWAY = unit(np.array([.62, .28, .73])); RIM = rgb(1, .83, .58); G = np.random.default_rng(21)
def noise(x, *waves): return sum(a * np.sin(x * f + p) for a, f, p in waves)


def cards(P, N, size, C, long=1.0, way=None):
    """a leaf at each point: a small quad that mostly faces us, coloured by the light on N"""
    n = len(P); a = G.uniform(0, 6.283, n) if way is None else way + G.normal(0, .25, n); u = np.stack([np.cos(a), G.uniform(-.3, .3, n), np.sin(a)], 1); w = np.stack([-np.sin(a), G.uniform(-.3, .3, n), np.cos(a)], 1)
    s = (size * G.uniform(.7, 1.3, n))[:, None]; V = np.stack([P - u * s * long, P - w * s * .55, P + u * s * long, P + w * s * .55], 1).reshape(-1, 3)
    return V, np.arange(4 * n).reshape(n, 4), np.repeat(C, 4, 0)


def light(N, h, dark, bright, rim=1.0):
    """h 0..1 from foot to crown; moon from behind on the upper right, dusk from our side"""
    d = np.clip(N @ MOONWAY, 0, 1); f = np.clip(.36 + .52 * N[:, 2] - .20 * N[:, 1] + .12 * N[:, 0], 0, 1); c = mix(dark, bright, np.clip(f * (.45 + .55 * h) + G.normal(0, .10, len(N)), 0, 1)); return mix(c, RIM, np.clip((d - .52) * 2.0, 0, .85) * rim)


def crown(blobs, n, size, dark, bright, rim=1.0):
    """leaves on the skin of some balls"""
    parts = []; lo = min(b[0][2] - b[1][2] for b in blobs); hi = max(b[0][2] + b[1][2] for b in blobs); ar = np.array([b[1][0] * b[1][2] for b in blobs]); mid = np.mean([b[0] for b in blobs], 0); R = (hi - lo) / 2
    for (c, r), k in zip(blobs, ar / ar.sum()):
        m = max(20, int(n * k)); N = unit(G.normal(0, 1, (m, 3))); P = np.array(c) + N * np.array(r) * G.uniform(.80, 1.06, (m, 1)); q = unit(.85 * N + .38 * (P - mid) / R)
        parts.append(cards(P, q, size, light(q, (P[:, 2] - lo) / (hi - lo), dark, bright, rim))); v, f, c_ = ball(c, 1, dark, 9, np.array(r) * .84); parts.append((v, f, c_))
    return join(parts)


def tree(x, y, h, w, dark, bright, seed, size=.62, rim=1.0):
    """broad, poplar or fir, by its number; many small lobes, so that light and dark break up the crown"""
    g = np.random.default_rng(seed); B = []; kind = "bbpbf"[seed % 5]; w = w * dict(b=1, p=.48, f=.72)[kind]; h = h * dict(b=1, p=1.18, f=1.12)[kind]
    for i in range(dict(b=34, p=30, f=80)[kind]):
        t = g.uniform(0, 1) if kind != "f" else (i / 79) ** 1.25; a = g.uniform(0, 6.283); half = dict(b=math.sqrt(max(0, 1 - (1.75 * t - .80) ** 2)), p=math.sin(math.pi * (.14 + .80 * t)) ** .7, f=1.04 - t)[kind] * w * .5
        q = dict(b=w * g.uniform(.11, .19), p=w * g.uniform(.17, .26), f=w * (.045 + .085 * (1 - t)))[kind]; u = math.cos(a) * math.sqrt(g.uniform(.1, 1))
        B.append(((x + u * max(0, half - q * .5), y + 2.5 * math.sin(a), h * ((.26 if kind == "b" else .10) + (.66 if kind == "b" else .84) * t)), (q * (1.2 if kind == "f" else 1), q * .8, q * (.8 if kind == "f" else .86))))
    B.append(((x, y + 1, h * dict(b=.60, p=.54, f=.34)[kind]), (w * dict(b=.36, p=.36, f=.27)[kind], 1.5, h * dict(b=.27, p=.38, f=.24)[kind])))
    trunk = tube([(x, y, 0), (x + .3, y, h * .3), (x, y, h * .62)], [w * .05, w * .04, w * .02], mix(dark, rgb(.42, .36, .46), .5), 6); return join([trunk, crown(B, 17 * h * w / size, size, dark, bright, rim)])


def willow(x, y, h, w, dark, bright, seed):
    """umbrellas of long strands: each strand runs over its umbrella's shoulder, then hangs; tufts of them end at different heights"""
    g = np.random.default_rng(seed); top = (x + g.uniform(-2, 2), y + 3, h * .70); parts = [tube([(x, y + 3, 0), (x + .8, y + 3, h * .3), top], [w * .045, w * .034, w * .02], rgb(.36, .33, .44), 8)]
    U = [(0, 1.0, .25, 0), (-.17, .90, .22, -1), (.19, .87, .22, -1), (-.32, .72, .17, -2), (.34, .70, .16, -2), (.03, .76, .20, -3), (-.17, .60, .15, -4), (.20, .57, .15, -4)]
    for ux, uz, R, d in U:
        R = R * w * g.uniform(.92, 1.08); cx = x + ux * w + g.uniform(-1, 1); z0 = h * uz * g.uniform(.96, 1.02); n = int(R * 28); a = g.uniform(0, 6.283, n); far = np.sqrt(g.uniform(.03, 1, n)); tuft = np.sin(a * 4 + seed + ux * 9) * .5 + .5
        low = h * np.clip(.05 + .26 * tuft + g.uniform(0, .10, n), .04, uz - .22); t = np.linspace(0, 1, 34)[:, None]; over = np.clip(t / .30, 0, 1); th = over * np.pi / 2; r_ = R * far * np.sin(th) + .9 * np.clip(t - .3, 0, 1) * far; hang = np.clip((t - .30) / .70, 0, 1); sh = R * .62 * far
        z = z0 - sh * (1 - np.cos(th)); z = z + (low - (z0 - sh)) * hang; S = np.stack([cx + r_ * np.cos(a) + .25 * np.sin(t * 7 + a * 9), y + d * 1.2 + r_ * np.sin(a) * .16, z], -1) + g.normal(0, .12, (34, n, 3))
        N = unit(np.stack([np.cos(a) * (.15 + .80 * np.sin(th)) * far, np.sin(a) * .7 * np.sin(th) - .12, np.cos(th) * .95 + .10 - .45 * hang + 0 * r_], -1)); hh = np.broadcast_to(1 - .80 * hang - .10 * tuft, r_.shape).ravel()
        k = np.broadcast_to(tuft, r_.shape).ravel(); c = light(N.reshape(-1, 3), hh, mix(dark, bright, .22 * k), mix(bright, dark, .30 * (1 - k)), .95); dx, dz = np.gradient(S[..., 0], axis=0), np.gradient(S[..., 2], axis=0); parts.append(cards(S.reshape(-1, 3), N.reshape(-1, 3), .56, c, 1.7, np.arctan2(dz, dx).ravel()))
    return join(parts)


def reeds(x0, x1, y, h, n, dark, bright):
    x = G.uniform(x0, x1, n); H = h * G.uniform(.5, 1, n) * (.7 + .3 * np.sin(x * .7)); b = G.normal(0, .16, n) * H; w = .22; V = np.stack([[x - w, 0 * x + y, 0 * x], [x + w, 0 * x + y, 0 * x], [x + b, 0 * x + y - .2, H], [x + b - .04, 0 * x + y - .2, H]], 0).transpose(2, 0, 1).reshape(-1, 3)
    t = np.tile([0, 0, 1, 1.0], n); return V, np.arange(4 * n).reshape(n, 4), mix(dark, mix(bright, RIM, .35 * np.repeat(G.uniform(0, 1, n) > .55, 4)), t)


def quads(*Q): return np.concatenate([np.array(q[0], float) for q in Q]), np.arange(4 * len(Q)).reshape(-1, 4), np.concatenate([np.array(q[1], float) if np.ndim(q[1]) == 2 else np.tile(q[1], (4, 1)) for q in Q])


def boathouse(x, y):
    """planks, a shingled roof, a dark mouth over the water, one window with a lamp behind it, a jetty"""
    W, D, H, T = 13, 7, 9.5, 6.8; Q = []; box = lambda x0, x1, z0, z1, c, dy=0.0: Q.append(([(x + x0, y - dy, z0), (x + x1, y - dy, z0), (x + x1, y - dy, z1), (x + x0, y - dy, z1)], c)); wood = rgb(.40, .29, .38)
    for i in range(20):
        a = -W + 2 * W * i / 20; b = a + 2 * W / 20 - .10; k = G.uniform(.86, 1.14); z = 1.6; box(a, b, z, H, np.array([wood * .92, wood * .92, wood * 1.12, wood * 1.12]) * k)
    box(-W, W, 1.6, H, wood * .62, -.2)
    for i in range(9):                                             # the roof: rows of shingles, each a little lighter, the moon on its right end
        z0 = H - .9 + T * i / 9; z1 = z0 + T / 9 - .08; q = .75 * i / 9; l, r_ = -W - 1.6 + q * 4.0, W + 1.6 - q * 4.0; n = 22
        for j in range(n): a = l + (r_ - l) * j / n; b = l + (r_ - l) * (j + 1) / n - .10; c = mix(rgb(.30, .32, .52), rgb(.46, .46, .66), G.uniform(0, 1)); box(a, b, z0, z1, mix(c, RIM, .50 * max(0, j / n - .30) + .06 * i / 9), .5)
    box(-W - 1.6, W + 1.6, H - 1.35, H - .9, rgb(.62, .52, .55), .6); box(-W + 1.4, W - 1.4, H + T - 1.0, H + T - .55, mix(rgb(.60, .55, .66), RIM, .7), .6)
    box(-9.8, -2.2, 0, 7.2, rgb(.62, .48, .46), .3); box(-9.2, -2.8, 0, 6.6, np.array([rgb(.19, .20, .34)] * 2 + [rgb(.15, .15, .27)] * 2), .4)      # its door to the water
    for a, b, c, d, k in ((2.0, 9.2, 3.4, 8.3, rgb(.66, .50, .42)),): box(a, b, c, d, k, .3)
    box(2.6, 8.6, 3.9, 7.8, np.array([rgb(1, .66, .22)] * 2 + [rgb(1, .88, .50)] * 2), .4); box(5.35, 5.85, 3.9, 7.8, rgb(.52, .30, .22), .5); box(2.6, 8.6, 5.6, 6.0, rgb(.52, .30, .22), .5)
    box(W - .5, W, 1.6, H, mix(wood, RIM, .75), .45)
    for a in (-12.5, -1.6, 4, 9.6, 12.6): box(a, a + .8, 0, 1.8, rgb(.34, .27, .38), .35)
    box(-1.8, W + 13, 1.5, 2.3, np.array([rgb(.44, .34, .40), rgb(.56, .45, .46), rgb(.86, .70, .56), rgb(.60, .48, .50)]), 1.0)
    for a in (16, 20.5, 25): box(a, a + .8, 0, 3.6 if a > 24 else 1.9, rgb(.42, .34, .42), 1.1)
    return quads(*Q)


def bank(name):
    X = np.linspace(-197, 197, 3000); parts = []; t = np.linspace(0, 1, 30)[:, None]
    for y, base, a, foot, top, hz in ((60, 21, 1.0, rgb(.38, .44, .57), rgb(.33, .33, .50), 0), (50, 13.5, .8, rgb(.28, .41, .53), rgb(.25, .31, .47), 2.1)):         # hills, the far ones paler
        z = base + a * noise(X, (5.5, .021, 1.0 + hz), (3.2, .047, 2.2 + hz), (1.2, .13, hz)); crest = np.zeros(len(X))
        for x in G.uniform(-197, 197, 620):                        # its treeline: firs and round heads, in groups
            if math.sin(x * .09 + hz * 3) + .6 * math.sin(x * .23) > G.uniform(-.9, .9): H_, w_ = G.uniform(.5, 1.9), G.uniform(.6, 1.6); d = np.abs(X - x) / w_; crest = np.maximum(crest, H_ * (np.clip(1 - d, 0, 1) if G.uniform() < .35 else .75 * np.sqrt(np.clip(1 - (d / 1.3) ** 2, 0, 1))))
        z = z + crest
        s = np.gradient(z, X); c = mix(foot, top, t * np.ones_like(X)); c = mix(c, mix(top, RIM, .55), np.clip((t - .955) * 22, 0, 1) * np.clip(.45 - s * .9, .10, 1))
        parts.append(grid(np.stack([X * np.ones_like(t), np.full((30, len(X)), float(y)), t * z], -1), c))
    D0, B0 = rgb(.17, .25, .39), rgb(.27, .42, .54); D1, B1 = rgb(.12, .25, .34), rgb(.24, .48, .50); D2, B2 = rgb(.12, .27, .31), rgb(.30, .52, .43)
    g = np.random.default_rng(8); x = -200.0; i = 0
    while x < 200:                                                 # the wood behind: every tree another height
        w = g.uniform(10, 17); h = (18 + 5.5 * math.sin(x * .031 + 2.4) + g.uniform(-3.5, 4.5)) * (.82 if abs(x + 10) < 60 else 1); parts.append(tree(x, 40 + g.uniform(-2, 2), h, w, D0, B0, 100 + i, .55, .75)); x += w * g.uniform(.45, .80); i += 1
    for k, (x, h, w) in enumerate(((-186, 31, 24), (-104, 29, 22), (-58, 21, 17), (36, 22, 18), (62, 28, 20), (172, 26, 22), (190, 33, 24))): parts.append(tree(x, 28, h, w, D1, B1, 40 + k, .66))
    for k, (x, h, w) in enumerate(((-146, 40, 40), (-83, 27, 27), (143, 36, 35))): parts.append(willow(x, 18, h, w, D1 * 1.05, rgb(.34, .57, .50), 60 + k))
    parts.append(boathouse(98, 14)); x = -198.0
    while x < 200:                                                 # round bushes and a fringe of reeds along the water
        w = g.uniform(5, 19); h = w * g.uniform(.34, .60)
        if not 80 < x < 126: parts.append(crown([((x + w * a, 10 + g.uniform(-1.5, 1.5), h * b), (w * c, w * .16, h * c * 1.5)) for a, b, c in zip(g.uniform(-.42, .42, 11), g.uniform(.12, .62, 11), g.uniform(.14, .25, 11))], 34 * w * h / .5, .52, D2, B2, .8))
        x += w * g.uniform(.55, 1.1) + (g.uniform() < .35) * g.uniform(4, 14)
    q = np.linspace(-197, 197, 900); z = 1.5 + noise(q, (.5, .16, 0), (.35, .41, 1)); z[(q > 86) & (q < 112)] = .1; parts.append(grid(np.stack([np.stack([q, 0 * q + 9, 0 * q], 1), np.stack([q, 0 * q + 9, z], 1)]), np.stack([np.tile(rgb(.18, .32, .36), (900, 1)), np.tile(rgb(.28, .47, .40), (900, 1))])))
    for x0 in np.arange(-195, 192, 13):
        if not 82 < x0 < 124: parts.append(reeds(x0, x0 + g.uniform(6, 13), 7, g.uniform(3.5, 9.5), 60, D2, rgb(.38, .58, .43)))
    v, f, c = join(parts); print("LOG bank", len(f), "faces"); lum = c @ [.2126, .7152, .0722]; c = c * np.maximum(1, .235 / np.maximum(lum, .02))[:, None]      # nothing so dark that the projector loses it
    put("bank", v, f, FLAT, col=c, smooth=False); sc.cycles.use_denoising = False; shoot(out, name, (195, 195, 1, 47), cut=0, texels=320); sc.cycles.use_denoising = True


def moon(name):
    im = bpy.data.images.load(moonpng); W, H = im.size; px = np.array(im.pixels[:], np.float32).reshape(H, W, -1)[..., :3].mean(-1)   # stored upside down: row 0 is already the north
    r_ = np.sqrt(np.linspace(0, 1, 230))[:, None] ** 1.15; a = np.linspace(0, 2 * np.pi, 900, endpoint=False)[None]; x, z = r_ * np.cos(a), r_ * np.sin(a); y = np.sqrt(np.clip(1 - x * x - z * z, 0, 1))
    e = math.radians(24); x1, z1 = x * math.cos(e) + z * math.sin(e), -x * math.sin(e) + z * math.cos(e); u = (.5 + np.arctan2(x1, y) / (2 * np.pi)) * (W - 1); w = (.5 - np.arcsin(np.clip(z1, -1, 1)) / np.pi) * (H - 1)
    i, j = np.clip(w.astype(int), 0, H - 2), np.clip(u.astype(int), 0, W - 2); fi, fj = w - i, u - j; s = (px[i, j] * (1 - fj) + px[i, j + 1] * fj) * (1 - fi) + (px[i + 1, j] * (1 - fj) + px[i + 1, j + 1] * fj) * fi
    lo, hi = np.quantile(s, [.02, .97]); s = np.clip((s - lo) / (hi - lo), 0, 1); s = .16 + .84 * s ** .85; c = mix(rgb(.64, .52, .46), rgb(1, .95, .76), s) * (1 - .16 * r_ ** 6)[..., None]
    print("LOG moon", W, H, lo, hi); put("moon", *grid(np.stack([x * 17, 0 * x, z * 17], -1), None if False else c, True)[:2], FLAT, col=c.reshape(-1, 3)); shoot(out, name, (18, 18, 18, 18))


# ---- the frog ----------------------------------------------------------------------------------------------------
YAW = math.radians(-128); BIG = 1.12
RZ = np.array([[math.cos(YAW), -math.sin(YAW), 0], [math.sin(YAW), math.cos(YAW), 0], [0, 0, 1]])


def frogs(name):
    v, f, c = pad(13.5, 7, math.radians(-62)); c = c * (.62, .78, .95); put("pad", tilt(v, 15), f, LEAF, col=c)
    for n, v, f, c in frog(name, lambda d: tilt(d[None], -15)[0] @ RZ): put(n, tilt((v * BIG) @ RZ.T + (1.2, 0, .5), 15), f, EYE if n[:3] == "eye" else WETSKIN, col=c)
    shoot(out, name, (20, 20, 8, 38))


# ---- a dragonfly, one beat ---------------------------------------------------------------------------------------
def dragonfly(name, flaps=None, spin=0.0, limp=0.0):
    k = int(name[-1]); parts = []; BLUE, TURQ, INK = rgb(.10, .52, 1), rgb(.15, .95, .92), rgb(.06, .16, .34); q = np.linspace(0, 1, 60); seg = (q * 9) % 1
    c = mix(mix(TURQ, BLUE, q), INK, (seg > .80) * .85); parts.append(tube(np.stack([-1.0 - 7.6 * q, 0 * q, .25 + .5 * np.sin(q * 2.6)], 1), .50 - .18 * q + .14 * np.exp(-((q - .93) / .07) ** 2) - .06 * (seg > .8), c, 12))
    v, f, c = ball((.3, 0, .15), 1, TURQ, 16, (1.6, 1.0, 1.12)); c = mix(c, INK, .8 * (np.sin(v[:, 0] * 4.2 + v[:, 2] * 1.6) > .62)); parts.append((v, f, c)); parts.append(ball((2.2, 0, .2), .62, BLUE, 12))
    for s in (1, -1): parts.append(ball((2.42, s * .46, .38), .60, rgb(.20, .95, .62), 14)); parts.append(ball((2.72, s * .46 - .34, .62), .13, rgb(1, 1, 1), 8))
    for x0 in (.9, .4, -.1):
        for s in (1, -1): parts.append(tube([(x0, s * .5, -.6), (x0 + .5, s * 1.0, -1.1), (x0 - .1, s * .8, -1.9)], .085, rgb(.25, .42, .62), 6))
    e, a = math.radians(-32), math.radians(16); M = np.array([[math.cos(e), -math.sin(e), 0], [math.sin(e), math.cos(e), 0], [0, 0, 1]]); lean = np.array([[math.cos(a), 0, -math.sin(a)], [0, 1, 0], [math.sin(a), 0, math.cos(a)]])
    rs = math.radians(spin); SP = np.array([[math.cos(rs), 0, math.sin(rs)], [0, 1, 0], [-math.sin(rs), 0, math.cos(rs)]]); turned = lambda v: tilt(v @ lean.T @ M.T, 24) @ SP.T; v, f, c = join(parts); put("body", turned(v), f, EYE, col=c); veins, sheet = [], []
    for w, (x0, L, wide, sweep, flap) in enumerate(((.75, 6.7, 1.45, .10, (58, 14, -26, 10)[k]), (-.35, 6.2, 1.85, -.22, (40, 34, -12, -22)[k]))):
        for s in (1, -1):
            if flaps: flap = flaps[2 * w + (s < 0)]                # dazed: each wing where it likes, bent at the tip
            r_ = np.radians(flap); t = np.linspace(0, 1, 40)[:, None]; y = np.linspace(0, 1, 9)[None]; lead = x0 + L * sweep * t + .25 * np.sin(t * 3.1); ch = wide * (.24 + .76 * np.sin(np.pi * np.clip(t * .86 + .06, 0, 1)) ** .6) * np.clip((1 - t) * 9, 0, 1) ** .5
            pt = lambda t, y, lead, ch: np.stack([lead - y * ch, s * (t * L * math.cos(r_) + .4) * np.ones_like(y), .85 + t * L * math.sin(r_) * np.ones_like(y)], -1)
            P = pt(t, y, lead, ch); P[..., 2] -= limp * (t * np.ones_like(y)) ** 2.5 * 3; P[..., 0] += limp * (t * np.ones_like(y)) ** 2 * 1.6 * s; sheet.append(grid(P, mix(rgb(.50, .86, 1), rgb(.80, 1, 1), t * np.ones_like(y))))
            for j, th in ((0, .11), (3, .055), (5, .05), (8, .06)): veins.append(tube(P[:, j], th, rgb(.80, .97, 1), 5))
            for i in range(6, 38, 5): veins.append(tube(P[i], .04, rgb(.70, .92, 1), 4))
            veins.append(tube(P[32:36, 0] + (-.12, 0, 0), .20, rgb(.10, .30, .62), 6))
    v, f, c = join(sheet); put("wings", turned(v), f, GLASS, col=c, smooth=False); v, f, c = join(veins); put("veins", turned(v), f, FLAT, col=c); shoot(out, name, (13, 13, 13, 13))


# ---- grass for the reeds' feet, a golden feather -----------------------------------------------------------------
def foot(name):
    k = int(name[-1]); g = np.random.default_rng(31 + k); parts = []; n = (120, 104)[k]; top = (18, 13.5)[k]
    for i in range(n):
        u = g.uniform(-1, 1); x = 14.5 * u * (1 - .12 * abs(u)); y = g.uniform(-3.8, 3.8) * math.sqrt(max(0, 1 - u * u)); h = top * (1 - .52 * abs(u) ** 1.6) * g.uniform(.38, 1); rush = i % 9 == 0
        out_ = (u * .55 + g.normal(0, .30)) * h * .75; t = np.linspace(0, 1, 26); droop = g.uniform(0, .55) * (not rush); px = x + out_ * t ** 1.8; pz = h * (t - droop * t ** 3); py = y - 1.5 * t * g.uniform(-1, 1)
        if rush:
            H = h * 1.0 + 1.5; P = np.stack([x + out_ * .5 * t ** 2, py, H * t], 1); parts.append(tube(P, .24 - .12 * t, mix(rgb(.30, .58, .20), rgb(.62, .76, .34), t), 6)); parts += [ball(P[21] + (.20 * math.cos(b), -.2, .42 * math.sin(b)), .24, rgb(.62, .42, .22), 6, (1, 1, 1.7)) for b in (0, 2.1, 4.2)]; continue
        w = g.uniform(.38, .66) * np.clip((1 - t) * 2.6, .03, 1) ** .8; a = np.linspace(-1, 1, 5); tw = g.uniform(-.7, .7); P = np.stack([px[:, None] + w[:, None] * a * math.cos(tw), py[:, None] + w[:, None] * a * math.sin(tw) + .2 * np.abs(a), pz[:, None] + 0 * a], -1)
        c = mix(rgb(.16, .42, .14), mix(rgb(.30, .66, .18), rgb(.62, .86, .28), g.uniform(0, 1)), np.clip(t * 1.7 + .05 - .06 * y, 0, 1)); c = mix(c, rgb(.84, .78, .36), np.clip((t - .82) * 5, 0, 1) * (g.uniform() > .5)); parts.append(grid(P, c[:, None] * np.array([1, 1, 1.25, 1, 1])[None, :, None]))
    v, f, c = join(parts); put("grass", tilt(v, 12), f, LEAF, col=c); shoot(out, name, (24, 24, 4, 27))


def gold(name):
    v, f, c = feather(11.5, 3.1, rgb(1, .86, .30), rgb(1, .66, .10), 1); put("feather", v, f, GOLD, col=mix(c, rgb(1, .97, .72), np.clip(np.sin(v[:, 0] * 1.1 + v[:, 2] * 1.4 + .6) - .55, 0, 1) * 1.6)); shoot(out, name, (8, 8, 6, 6))


ALL = ["bank", "moon"] + list(POSES) + ["dragonfly%d" % i for i in range(4)] + ["reedfoot0", "reedfoot1", "gold"]
if __name__ == "__main__":
    for n in names or ALL: (frogs if n in POSES else dict(bank=bank, moon=moon, dragonfly=dragonfly, reedfoot=foot, gold=gold)[n.rstrip("0123")])(n)
    done(out, ALL)
