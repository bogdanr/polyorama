"""The pond's props, in the duck's light: blender ... --python pond.py -- log.glb outdir [frame...]
Only the log is somebody's scan; pads, reeds, feathers and the splash are built here."""
import bpy, sys, os, math
import numpy as np
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from studio import *
from shapes import *
logglb, out, *names = sys.argv[sys.argv.index("--") + 1:]; os.makedirs(out, exist_ok=True)
LEAF = mat("leaf", attr=True, rough=.42); SOFT = mat("soft", attr=True, rough=.75); WET = mat("wet", attr=True, rough=.12)
b = WET.node_tree; p = b.nodes["Principled BSDF"]; b.links.new(b.nodes["Color Attribute"].outputs[0], p.inputs["Emission Color"]); p.inputs["Emission Strength"].default_value = .30


def flower(c, size):
    parts = []
    for ring, (n, up, L, w) in enumerate(((11, 12, 1.0, .36), (10, 36, .92, .33), (8, 60, .78, .28))):
        for i in range(n):
            a = 2 * np.pi * (i + .5 * ring) / n + .1; t = np.linspace(0, 1, 14)[:, None]; s = np.linspace(-1, 1, 9)[None]
            wd = w * np.sin(np.pi * np.clip(t, .03, 1) ** .75 * .97 + .03) ** .8; e = np.radians(up + 28 * t); r_ = t * L * np.cos(e) + .08; z = t * L * np.sin(e) + .10 * s ** 2 * wd * 2; y = s * wd
            P = np.stack([r_ * np.cos(a) - y * np.sin(a), r_ * np.sin(a) + y * np.cos(a), z], -1) * size + c
            parts.append(grid(P, mix(rgb(1, .97, .97), rgb(.98, .50, .70), (t * np.ones_like(s)) ** 2.0 * .85)))
    g = np.random.default_rng(3)
    for i in range(26):
        a = g.uniform(0, 6.28); q = g.uniform(0, .20); p0 = np.array([q * math.cos(a), q * math.sin(a), .15]) * size + c
        parts.append(tube([p0, p0 + np.array([q * math.cos(a) * .5, q * math.sin(a) * .5, .30]) * size], [.05 * size, .055 * size], rgb(1, .80, .14), 6))
    return join(parts)


def pads(name):
    v, f, c = pad(17.5, 2 if name == "pad0" else 5, math.radians(-65 if name == "pad0" else 205)); put("pad", tilt(v, 15), f, LEAF, col=c)
    if name == "pad1": v, f, c = flower(np.array([3.0, 1.0, .6]), 6.6); put("flower", tilt(v, 15), f, SOFT, col=c)
    shoot(out, name, (22, 22, 12, 18))


def hat(name):
    v, f, c = pad(13.2, 4, math.radians(80), droop=6.5); v = v + (0, 0, .4); s = np.linspace(0, 1, 16)
    put("pad", v @ np.array([[math.cos(.09), 0, math.sin(.09)], [0, 1, 0], [-math.sin(.09), 0, math.cos(.09)]]), f, LEAF, col=c)
    put("stem", *tube(np.stack([2.4 * s ** 2, 0 * s, .2 + 4.6 * s - 1.2 * s ** 3], 1), .55 - .15 * s, rgb(.62, .80, .30))[:2], LEAF, col=np.tile(rgb(.62, .82, .32), (160, 1)))
    shoot(out, name, (16, 16, 14, 9))


# ---- reeds -------------------------------------------------------------------------------------------------------
REEDS = [dict(h=150, tails=(-9, 8), leaves=(-15, -3, 14), seed=1), dict(h=118, tails=(-2,), leaves=(-12, 5, 13), seed=2), dict(h=136, tails=(-13, 1, 13), leaves=(-7, 19), seed=3),
         dict(h=92, tails=(6,), leaves=(-11, -3, 14), seed=4), dict(h=104, tails=(), leaves=(-15, -6, 4, 13), seed=5)]


def reed(name):
    q = REEDS[int(name[-1])]; g = np.random.default_rng(q["seed"]); parts = []; H = q["h"]; s = np.linspace(0, 1, 40)
    for i, x in enumerate(q["tails"]):
        h = H * (1 - .16 * ((i + q["seed"]) % 2) - .05 * i); lean = x * .45 + g.uniform(-2, 2); y = g.uniform(-3, 3)
        path = np.stack([x * .75 + lean * s ** 2, y + 0 * s, h * s], 1); parts.append(tube(path, .72 - .30 * s, mix(rgb(.54, .62, .28), rgb(.46, .60, .22), s)))
        a, b_ = .80, .80 + 15.0 / h; t = np.linspace(a, b_, 22); k = np.linspace(-1, 1, 22); r_ = 1.75 * np.clip(1 - np.abs(k) ** 7, .02, 1) ** .5
        c = mix(rgb(.46, .23, .10), rgb(.62, .34, .15), .5 + .5 * np.sin(np.arange(22) * 2.4)); parts.append(tube(np.stack([x * .75 + lean * t ** 2, y + 0 * t, h * t], 1), r_, c, 16))
    for i, x in enumerate(q["leaves"]):
        h = H * g.uniform(.72, .97) if i != 1 else H * (.99 if not q["tails"] else .86); bend = x * g.uniform(.5, .9); y = g.uniform(-4, 4); t = np.linspace(0, 1, 60); w = 1.25 * np.clip((1 - t) * 3.2, 0.02, 1) ** .8 * (1 - .12 * t)
        tw = np.radians(20 * np.sin(t * 3 + i)); px = x * .8 + bend * t ** 2.2; pz = h * (t - .05 * t ** 4)
        a = np.linspace(-1, 1, 15); P = np.stack([px[:, None] + w[:, None] * a * np.cos(tw)[:, None], y + w[:, None] * a * np.sin(tw)[:, None] + .5 * np.abs(a), pz[:, None] * np.ones(15)], -1)
        base = mix(rgb(.40, .62, .22), rgb(.24, .54, .16), t); base = mix(base, rgb(.74, .66, .30), np.clip((t - .84) * 5, 0, 1)); rib = g.uniform(.86, 1.12, 15); rib[7] = 1.45
        C = base[:, None] * rib[None, :, None] * (1 + .07 * np.sin(t * 9 + i))[:, None, None]; parts.append(grid(P, C))
    v, f, c = join(parts); put("reed", v, f, LEAF, col=c); shoot(out, name, (36, 36, 3, H + 6), cut=0)


# ---- feathers ----------------------------------------------------------------------------------------------------
FEATHERS = [(11.5, 3.1, rgb(1, 1, 1), rgb(.86, .90, .96), 1), (10, 3.0, rgb(.74, .77, .80), rgb(.52, .55, .60), 2), (8.2, 3.0, rgb(.10, .66, .30), rgb(.06, .44, .40), 3), (9.6, 3.2, rgb(.72, .44, .24), rgb(.50, .28, .15), 4)]


def plume(name): v, f, c = feather(*FEATHERS[int(name[-1])]); put("feather", v, f, SOFT, col=c); shoot(out, name, (8, 8, 6, 6))


# ---- splash ------------------------------------------------------------------------------------------------------
def splash(name):
    k = int(name[-1]); t = (.035, .085, .145, .215, .30, .385)[k]; g = np.random.default_rng(11); n = 17; parts = []; G = 981.0
    WHITE, SKY, DEEP = rgb(1, 1, 1), rgb(.66, .87, 1), rgb(.28, .60, .95)
    az = (np.arange(n) + g.uniform(-.28, .28, n)) * 2 * np.pi / n; vr = g.uniform(42, 74, n); vz = g.uniform(165, 238, n); r0 = 7.5
    pos = lambda i, u: np.array([(r0 + vr[i] * u) * math.cos(az[i]), (r0 + vr[i] * u) * math.sin(az[i]) * .8, vz[i] * u - G * u * u / 2])
    rim = np.array([pos(i, t)[2] for i in range(n)]) * (.80, .78, .68, .46, .10, 0)[k]
    if rim.max() > .5:                                             # the thin wall of the crown, scalloped between its fingers
        A = np.linspace(0, 2 * np.pi, 340, endpoint=False); d = np.abs((A[:, None] - az[None] + np.pi) % (2 * np.pi) - np.pi); w = np.exp(-(d / .13) ** 2); top = (w * np.clip(rim, .3, None)).sum(1) / (w.sum(1) + .25) * (.55 + .45 * np.clip(w.max(1), 0, 1)) + .3
        h = np.linspace(0, 1, 26)[:, None]; R = r0 + (50 * t + .5) * (.35 + .65 * h ** 1.5) + 1.6 * (1 - h) ** 3
        P = np.stack([R * np.cos(A), R * np.sin(A) * .8, h * top], -1); st = .5 + .5 * np.sin(A * 31 + 2 * np.sin(A * 7)) * np.ones_like(h)
        C = mix(mix(DEEP, SKY, st), WHITE, np.clip(h ** 1.3 * .9 + .25 * st * h, 0, 1)); parts.append(grid(P, C, True))
    def drop(p, v, rd, tail, col):                                 # a drop with its tail behind it
        v = v / (np.linalg.norm(v) + 1e-9); q = np.linspace(0, 1, 12); parts.append(ball(p, rd, col, 9))
        parts.append(tube(p - v * (1 - q[:, None]) * tail, rd * (.06 + .93 * q ** 1.5), mix(SKY, col, q), 12))
    for i in range(n):                                             # fingers, thick at the wall, that thin out, bead and let their drops go
        tip = pos(i, t); rd = g.uniform(.55, 1.05); v = np.array([vr[i] * math.cos(az[i]), vr[i] * math.sin(az[i]) * .8, vz[i] - G * t])
        q = np.linspace(0, 1, 16)[:, None]; e1, e2 = g.uniform(.3, .6), g.uniform(.62, .85); wob = g.uniform(-.8, .8, 3)
        if k < 4:
            foot = np.array([(r0 + 46 * t) * math.cos(az[i]), (r0 + 46 * t) * math.sin(az[i]) * .8, rim[i] * .40]); mid = foot * .35 + tip * .65; mid[:2] = foot[:2] * .7 + tip[:2] * .3
            way = lambda q: (1 - q) ** 2 * foot + 2 * q * (1 - q) * mid + q * q * tip + np.sin(np.pi * q) * wob
            end = (1, 1, .86, e1)[k]; thick = (.8, 1.0, 1.05, .95)[k]
            parts.append(tube(way(q * end), (thick * (1 - q[:, 0]) ** 1.3 + rd * ((.8, .7, .42, .10)[k]) * q[:, 0] ** .5 + .12), mix(SKY, WHITE, q[:, 0] ** .6), 12))
            if k == 3: drop(way(np.array([[e2]]))[0], v, rd * .62, 1.6, WHITE)
        if tip[2] > .4: drop(tip, v, rd * (1 if k < 4 else 1.12), (.9, 1.2, 2.2, 2.8, 3.6, 4.2)[k], WHITE)
    m = 60
    for i in range(m):                                             # loose droplets
        a = g.uniform(0, 6.283); r_ = g.uniform(20, 82); z0 = g.uniform(120, 262); born = g.uniform(0, .05); u = t - born; rd = g.uniform(.22, .30 + .40 * (i % 4 == 0))
        p = np.array([(5 + r_ * u) * math.cos(a), (5 + r_ * u) * math.sin(a) * .8, z0 * u - G * u * u / 2])
        if u > 0 and p[2] > .2: drop(p, np.array([r_ * math.cos(a), r_ * math.sin(a) * .8, z0 - G * u]), rd, rd * 2.4, WHITE if i % 3 else SKY)
    A = np.linspace(0, 2 * np.pi, 200, endpoint=False); q = np.linspace(0, np.pi, 9)[:, None]; Rr = r0 + 1.5 + 44 * t; hh = (1.6, 2.2, 2.3, 1.9, 1.5, 1.0)[k] * (1 + .35 * np.sin(A * 13) + .25 * np.sin(A * 29 + 1))   # the swell round its foot
    P = np.stack([(Rr - 2.6 * np.cos(q)) * np.cos(A), (Rr - 2.6 * np.cos(q)) * np.sin(A) * .55, np.sin(q) * hh], -1); parts.append(grid(P, mix(SKY, WHITE, np.sin(q) ** 3 * np.ones_like(A)), True))
    if k >= 3:                                                     # the drop that jumps up in the middle as the crown sinks
        h = (0, 0, 0, 7, 14, 9)[k]; q = np.linspace(0, 1, 26); parts.append(tube(np.stack([.5 * np.sin(q * 5), 0 * q, h * q], 1), 3.4 * (1 - q) ** 2.4 + .95 + .18 * np.sin(q * 17) - .5 * q ** 6, mix(DEEP, WHITE, q ** .6), 16))
        parts.append(ball((.5 * math.sin(5), 0, h), .62, WHITE)); up = np.array([.1, 0, 1.0])
        if k > 3: drop(np.array([.2, 0, h + (0, 0, 0, 0, 3.4, 8.2)[k]]), up, 1.25, 2.0, WHITE)
    v, f, c = join(parts); put("splash", v, f, WET, col=c); shoot(out, name, (40, 40, 2, 40), cut=0)


# ---- the log -----------------------------------------------------------------------------------------------------
def log(name):
    bpy.ops.import_scene.gltf(filepath=logglb); o = [x for x in sc.objects if x.type == "MESH"][0]; mw = np.array(o.matrix_world); n = len(o.data.vertices)
    v = np.zeros(n * 3); o.data.vertices.foreach_get("co", v); v = v.reshape(-1, 3) @ mw[:3, :3].T + mw[:3, 3]
    ax = np.linalg.eigh(np.cov((v - v.mean(0))[:, :2].T))[1][:, -1]; a = math.atan2(ax[1], ax[0]); R = np.array([[math.cos(a), math.sin(a), 0], [-math.sin(a), math.cos(a), 0], [0, 0, 1]])
    v = v @ R.T; v = (v - (v.max(0) + v.min(0)) / 2) * 110 / np.ptp(v[:, 0]); m = np.abs(v[:, 0]) < 7; v[:, 2] -= np.quantile(v[m, 2], .985)
    o.parent = None; o.matrix_world = [[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]; o.data.vertices.foreach_set("co", v.ravel()); o.data.update()
    t = o.data.materials[0].node_tree; p = t.nodes["Principled BSDF"]; l = p.inputs["Base Color"].links[0]; s = l.from_socket       # as bright as the duck
    g = t.nodes.new("ShaderNodeGamma"); g.inputs[1].default_value = .78; h = t.nodes.new("ShaderNodeHueSaturation"); h.inputs["Saturation"].default_value = 1.35; h.inputs["Value"].default_value = 1.35
    t.links.new(s, g.inputs[0]); t.links.new(g.outputs[0], h.inputs["Color"]); t.links.new(h.outputs[0], p.inputs["Base Color"])
    print("LOG", v.min(0), v.max(0)); shoot(out, name, (62, 62, 40, 16), cut=20, line=20)


ALL = ["log", "pad0", "pad1", "hat"] + ["reed%d" % i for i in range(5)] + ["feather%d" % i for i in range(4)] + ["splash%d" % i for i in range(6)]
for n in names or ALL: dict(log=log, pad=pads, hat=hat, reed=reed, feather=plume, splash=splash)[n.rstrip("0123456789")](n)
done(out, ALL)
