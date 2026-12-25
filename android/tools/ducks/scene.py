"""A pose from poses.py as a list of meshes (name, vertices, faces, uv or None, colours or None) with the water line at Z = 0."""
import numpy as np
from duckmodel import Duck, wing, rot, feather, shaft
EYES = [(14.9, -2.85, 57.16), (14.9, 2.85, 57.16)]                 # on the head bone, from the texture
SHOULDER = (3.0, 7.0, 35.0)                                        # on spine2, the duck's left; mirrored for the right
LEVEL = 25                                                         # the body pitch at which the back is level
SCALE = .888                                                       # model units -> cm on the wall: 57 cm from bill to tail
DRAFT = 17.2                                                       # how deep the pelvis' height sits over the keel's cut


def ball(c, r, n=14):
    v = []; f = []
    for i in range(n + 1):
        a = np.pi * i / n
        for k in range(2 * n):
            b = np.pi * k / n; v.append((np.sin(a) * np.cos(b), np.sin(a) * np.sin(b), np.cos(a)))
    for i in range(n):
        for k in range(2 * n):
            p, q = i * 2 * n + k, i * 2 * n + (k + 1) % (2 * n); f += [(p, p + 2 * n, q + 2 * n), (p, q + 2 * n, q)]
    return np.array(v) * r + c, np.array(f)


def build(duck, p):
    at = np.array(p.get("at", (0, 0, 0)), float)
    V = duck.pose(p["body"], at, p["bones"], p["neck"], p.get("stretch", 1.0))
    if p.get("slim"):                                              # a flying duck is a spindle, not a boat
        c = duck.on("spine2", duck.head["spine2"]); trunk = duck.W[:, :4].sum(1) + duck.W[:, [11, 16]].sum(1) + .6 * duck.W[:, [12, 17]].sum(1)
        V[:, 2] += (c[2] + 3 - V[:, 2]) * p["slim"] * trunk * (V[:, 2] < c[2] + 3)
    if p.get("ruffle"):                                            # feathers fluffed up: body and neck swell, the head less
        c = duck.on("spine2", duck.head["spine2"]); keep = duck.W[:, 7:11].sum(1) + duck.W[:, 11:].sum(1)
        d = V - (c + (0, 0, 2.0)); V = V + d * (.10 * p["ruffle"] * np.clip(1 - keep, 0, 1))[:, None]
    M = [("body", V, duck.F, duck.UV, None)]
    face = duck.G["head"][0]; look = np.array([0, -1, 0.])
    for i, e in enumerate(EYES):
        if p.get("eyes"):                                          # round with fright, or dazed: the pupils wander, each its own way
            mood, k = p["eyes"]; c = duck.on("head", e); out = face @ np.array([.35, -1 if i == 0 else 1, .12]); out /= np.linalg.norm(out); a = np.pi / 2 * k + 2.4 * i; far = .62 if mood == "daze" else .10
            v, f = ball(c - out * .20, 1.85, 18); M.append(("white%d" % i, v, f, None, None)); g = out + far * (np.cos(a) * face[:, 0] + np.sin(a) * face[:, 2]); g /= np.linalg.norm(g); v, f = ball(c - out * .20 + g * (1.28 if mood == "wide" else 1.38), .88 if mood == "wide" else .70); M.append(("eye%d" % i, v, f, None, None)); continue
        c = duck.on("head", e); out = face @ np.array([.35, -1 if i == 0 else 1, .12]); out /= np.linalg.norm(out)
        v, f = ball(c - out * .30, 1.34); M.append(("eye%d" % i, v, f, None, None))
        g = look * .75 + out * .55 + np.array([.25, 0, -.25 if p.get("lids") else .55]); g /= np.linalg.norm(g)
        if p.get("lids"):                                          # offended: heavy lids, slanting down to the bill
            v, f = ball(np.zeros(3), 1.50); up = np.array([.12, .42 if i == 0 else -.42, .90])
            cut = (v @ up) > -.02; f = f[cut[f].all(1)]; M.append(("lid%d" % i, v @ face.T + c - out * .30, f, None, None))
        if out @ look > -.15:
            v, f = ball(c - out * .30 + g * 1.20, .30 if p.get("lids") else .42, 8); M.append(("glint%d" % i, v, f, None, None))
    for i, (y, r, x) in enumerate(((-1.1, 1.9, -26.2), (.9, 1.7, -24.2))):       # the drake's curled tail feathers
        a = np.linspace(0, 3.6, 26); rr = r * (1 - .10 * a); w = .62 * np.minimum(1, (3.75 - a) * .7) * np.minimum(1, .35 + a); q = np.linspace(-1, 1, 5)
        c = np.stack([x - rr * np.sin(a) - .5 * a, y * (1 + .15 * a), 23.9 + r - rr * np.cos(a)], 1)
        v = (c[:, None] + np.stack([np.sin(a), .25 + 0 * a, np.cos(a)], 1)[:, None] * (w[:, None] * q)[..., None]).reshape(-1, 3)
        k = (np.arange(25)[:, None] * 5 + np.arange(4)).ravel(); f = np.concatenate([np.stack([k, k + 1, k + 6], 1), np.stack([k, k + 6, k + 5], 1)])
        R, t = duck.G["tail"]; M.append(("curl%d" % i, (v - duck.head["tail"]) @ R.T + t, f, None, np.tile((.17, .20, .26), (len(v), 1)) * (1 + .5 * (np.abs(np.tile(q, 26)) > .9))[:, None]))
    if p.get("ruffle"):                                            # and some feathers stand on end
        g = np.random.default_rng(6); T = [("head", (8.5 - .5 * abs(y), y, 59.2 - .10 * y * y), (-.25, .28 * y, 1), (0, 1, 0), 3.2 + g.uniform(-1.3, .9), 1.5, (.05, .46, .18)) for y in (-2, -1.1, -.2, .8, 1.8)]
        for x in np.arange(1, -21, -2.6):
            z = np.interp(x, [-24, -20, -16, -12, -8, -4, 4], [27.5, 30.5, 34.0, 36.6, 38.0, 38.6, 37.5]); e = np.radians(g.uniform(-6, 30)); d = (-np.cos(e), -.15, np.sin(e))
            T.append(("spine1", (x, g.uniform(-4, -1), z - 1.0 - g.uniform(0, .7)), d, (np.sin(e), 0, np.cos(e)), g.uniform(5.0, 7.4), 2.5, (.56, .47, .41)))
        for i, (b, at_, d, sd, L, w, c) in enumerate(T):
            v, f, c = feather(np.zeros(2), np.array([0, 1.0]), L, w, 0, .05, shaft(np.array(c), np.array(c) * 1.2)); v[:, 0] *= 1 - .75 * np.clip(v[:, 1] / L, 0, 1) ** 1.5; d = np.array(d, float); d /= np.linalg.norm(d); sd = np.array(sd, float); R, t = duck.G[b]
            M.append(("tuft%d" % i, (np.array(at_) - duck.head[b] + v[:, 1:2] * d + v[:, :1] * sd + v[:, 2:] * np.cross(d, sd)) @ R.T + t, f, None, np.clip(c, 0, 1)))
    if p.get("wing"):
        b = p["body"]; R = rot(p.get("wingpitch", b["pitch"] - LEVEL), b.get("yaw", 0), b.get("roll", 0))
        for s, w in ((-1, p["wing"]), (1, p.get("wing2", p["wing"]))):
            sh = duck.on("spine2", (SHOULDER[0], s * (SHOULDER[1] + p.get("out", 0)), SHOULDER[2]))
            v, f, c = wing(s, sh, R, **w); M.append(("wing%d" % s, v, f, None, c))
    allv = V
    pel = duck.G["pelvis"][1]
    if p["kind"] == "water": z = pel[2] - 4.0 + p.get("sink", 0); x = pel[0] + 14 - p.get("dx", 0)
    elif p["kind"] == "dabble": z = pel[2] - 6.0 + p.get("sink", 0); x = pel[0] - p.get("dx", 0)
    elif p["kind"] == "stand": z = V[:, 2].min(); x = duck.G["rankle"][1][0]
    else:                                                          # in the air the pivot is the middle of the resting body, not of the bobbing one
        c = duck.on("spine2", (-6, 0, 24.0)) - at; z = c[2]; x = c[0]
    o = np.array([x, 0, z]); head = (duck.on("head", (13, 0, 55.5)) - o) * SCALE
    if p.get("drip"):                                              # water running off: beads and short threads that hang from head, neck and breast
        g = np.random.default_rng(p["drip"]); ok = np.where((V[:, 2] > z + 1.5) & (V[:, 0] > pel[0] + 4) & (V[:, 1] < np.interp(V[:, 2], [z, z + 40], [-2, 0])))[0]; low = V[ok, 2] - V[ok, 0] * .15
        for i, j in enumerate(ok[np.argsort(low + g.uniform(0, 26, len(ok)))][:: max(1, len(ok) // (3 * p["drip"]))][: p["drip"]]):
            v, f = ball(np.zeros(3), 1, 7); L = g.uniform(.5, 2.4); t = (v[:, 2] + 1) / 2; v = v * (1 - .75 * t ** 1.4)[:, None] * (.36, .36, 0) + (0, 0, 1) * (t[:, None] * L - .35); M.append(("drop%d" % i, v + V[j] + (0, -.5, -g.uniform(.2, 3.5) * (i % 2)), f, None, None))
    if p.get("spray"):                                             # and what it shakes off flies in arcs
        g = np.random.default_rng(3); h = duck.on("head", (6, 0, 56)); s_ = -np.sign(p["neck"].get("yaw", 1))
        for i in range(26): a = g.uniform(-.7, 1.2); q = h + np.array([s_ * np.cos(a) * (1 if i % 5 < 3 else -1), -.3, np.sin(a)]) * g.uniform(7, 15); v, f = ball(np.zeros(3), 1, 6); M.append(("drop9%d" % i, v * g.uniform(.24, .52) * (1.5, 1, .8) + q, f, None, None))
    return [(n, (v - o) * SCALE, f, uv, c) for n, v, f, uv, c in M], head
