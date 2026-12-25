"""Shapes made of numbers, for the pond and its shore: sheets, tubes, balls, a lily pad, a feather. Centimetres, sRGB colours."""
import math
import numpy as np
rgb = lambda *c: np.array(c, float)
def mix(a, b, t): t = np.asarray(t, float)[..., None]; return a * (1 - t) + b * t


def grid(P, C, wrap=False):
    """a sheet of points [i, j, 3] as vertices, faces, colours"""
    n, m = P.shape[:2]; i, j = np.meshgrid(np.arange(n - 1), np.arange(m if wrap else m - 1), indexing="ij"); a = (i * m + j).ravel(); b_ = (i * m + (j + 1) % m).ravel()
    return P.reshape(-1, 3), np.stack([a, b_, b_ + m, a + m], 1), np.broadcast_to(C, P.shape).reshape(-1, 3)


def tube(path, radius, col, sides=10):
    path = np.asarray(path, float); radius = np.broadcast_to(radius, len(path)); d = np.gradient(path, axis=0); d /= np.linalg.norm(d, axis=1)[:, None] + 1e-9
    u = np.cross(d, [0, 1, .01]); u /= np.linalg.norm(u, axis=1)[:, None] + 1e-9; w = np.cross(d, u); a = np.linspace(0, 2 * np.pi, sides, endpoint=False)
    P = path[:, None] + radius[:, None, None] * (np.cos(a)[None, :, None] * u[:, None] + np.sin(a)[None, :, None] * w[:, None])
    c = np.asarray(col, float); return grid(P, c[:, None] if c.ndim == 2 else c, True)


def ball(c, r_, col, n=10, stretch=(1, 1, 1)):
    a = np.linspace(0, np.pi, n + 1)[:, None]; b_ = np.linspace(0, 2 * np.pi, 2 * n, endpoint=False)[None]
    P = np.stack([np.sin(a) * np.cos(b_), np.sin(a) * np.sin(b_), np.cos(a) * np.ones_like(b_)], -1) * r_ * np.array(stretch); return grid(P + np.array(c, float), col, True)


def join(parts):
    V, F, C, k = [], [], [], 0
    for v, f, c in parts: V.append(v); F.append(f + k); C.append(c); k += len(v)
    return np.concatenate(V), np.concatenate(F), np.concatenate(C)


def tilt(v, a): a = math.radians(a); return v @ np.array([[1, 0, 0], [0, math.cos(a), math.sin(a)], [0, -math.sin(a), math.cos(a)]])     # the top towards us


# ---- lily pads ---------------------------------------------------------------------------------------------------
def pad(R, seed, notch, droop=0.0):
    g = np.random.default_rng(seed); t = np.linspace(0, 1, 46)[:, None]; gap = .16; a = np.linspace(notch + gap, notch + 2 * np.pi - gap, 260)[None]
    near = np.minimum(a - notch - gap, notch + 2 * np.pi - gap - a); rad = R * (1 - .10 * np.exp(-(near / .10) ** 2)) * (1 + .025 * np.sin(5 * a + seed) + .012 * np.sin(11 * a))
    x, y = t * rad * np.cos(a), t * rad * np.sin(a); ph = g.uniform(0, 6)
    z = .9 * t ** 6 * (1 + .6 * np.sin(4 * a + ph)) + .25 * np.sin(3 * a + ph) * t ** 2
    vein = np.abs(((a - notch) / (2 * np.pi) * 17) % 1 - .5) * 2; line = np.clip((vein - (.90 - .10 * (1 - t))) * 14, 0, 1) * np.clip((1.0 - t) * 6, 0, 1)
    z = z - .22 * line * t
    if droop: z = z * .8 - droop * t ** 2 * (.16 + .84 * np.cos(a) ** 2) * (1 + .12 * np.sin(5 * a + 1)); q = 1 - .24 * (t * np.cos(a)) ** 2; x = x * q   # down at the sides, high over the eyes
    C = mix(rgb(.36, .74, .22), rgb(.20, .56, .16), .5 + .5 * np.sin(a * 2 + ph) * t); C = mix(C, rgb(.74, .93, .42), .75 * line)
    C = mix(C, rgb(.78, .62, .24), np.clip((t * np.ones_like(a) - .965) * 40, 0, 1) * .8); C = mix(C, rgb(.80, .92, .45), np.exp(-(t * np.ones_like(a) / .06) ** 2))
    top = grid(np.stack([x, y, z], -1), C); low = grid(np.stack([x, y, z - .35], -1), rgb(.55, .32, .26)); return join([top, low])


# ---- feathers ----------------------------------------------------------------------------------------------------
def feather(L, w, a, b_, seed):
    g = np.random.default_rng(seed); t = np.linspace(0, 1, 90)[:, None]; s = np.linspace(-1, 1, 25)[None]; k = np.clip((t - .14) / .86, 0, 1)
    wd = w / 2 * np.clip(k * 5, 0, 1) ** .6 * np.sqrt(np.clip(1 - np.clip((k - .62) / .38, 0, 1) ** 2, 0, 1)); fray = 1 - .22 * (np.sin(t * 58 + 3 * np.sign(s)) > .86) * (np.abs(s) > .5) - .10 * np.clip(.4 - k, 0, 1) * np.sin(t * 160)
    x = (t - .5) * L + np.abs(s) * wd * .55; y = s * wd * fray * np.where(s > 0, 1.12, .88); z = -.16 * L * (t - .5) ** 2 * 2
    C = mix(a, b_, .5 + .5 * np.sin((t * 40 - np.abs(s) * 5))); C = mix(C, a * .5 + .5, np.clip(.30 - k, 0, 1) * 2.2)
    P = np.stack([x, 0 * x - .4 * np.cos(s * 1.4), y + z + .6], -1); q = np.linspace(0, 1, 40); quill = tube(np.stack([(q - .5) * L * .98, -.62 + 0 * q, -.32 * L * (q - .5) ** 2 + .6], 1), .15 - .10 * q, rgb(.98, .95, .86), 8)
    v, f, c = join([grid(P, C), quill]); e = math.radians(22); v = v @ np.array([[math.cos(e), 0, math.sin(e)], [0, 1, 0], [-math.sin(e), 0, math.cos(e)]]); return v, f, c
