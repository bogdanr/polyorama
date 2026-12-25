"""Who else can be hit: ducklings, the frog in trouble, the dazed dragonfly. blender ... --python life.py -- - outdir [frame...]"""
import sys, os
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from shore import *
from frog import Skin
DOWN = mat("down", attr=True, rough=.8); lit(DOWN, .16); BILL = mat("bill", attr=True, rough=.35); lit(BILL, .15); DROP = mat("drop", colour=(.62, .84, 1), rough=.05, glow=.55)
YEL, GOLDY, BRN, DARK = rgb(1, .86, .28), rgb(1, .70, .16), rgb(.50, .33, .15), rgb(.36, .23, .12)


def Rm(pitch=0, yaw=0, roll=0):
    p, y, r_ = (math.radians(a) for a in (pitch, yaw, roll)); c, s = math.cos, math.sin
    return np.array([[c(y), -s(y), 0], [s(y), c(y), 0], [0, 0, 1]]) @ np.array([[c(p), 0, s(p)], [0, 1, 0], [-s(p), 0, c(p)]]) @ np.array([[1, 0, 0], [0, c(r_), -s(r_)], [0, s(r_), c(r_)]])


def drops(name, P, R, long=1.0):
    parts = []
    for p, r_ in zip(P, R): v, f, c = ball((0, 0, 0), 1, rgb(.7, .9, 1), 8); t = (v[:, 2] + 1) / 2; parts.append((v * (1 - .7 * t ** 1.5 * (long > 1))[:, None] * (r_, r_, r_ * long) + p, f, c))
    if parts: v, f, c = join(parts); put(name, v, f, DROP, col=c)


# body: pitch (+ = nose down), lift, forward; head: where, pitch, yaw, roll
LINGS = dict(ling0=dict(b=(-2, .1, 0), h=(4.9, 11.3), hp=0), ling1=dict(b=(3, -.35, 0), h=(5.9, 10.7), hp=4), linglook=dict(b=(0, 0, 0), h=(4.2, 11.6), hp=-2, hy=-78, hr=9),
             lingdive0=dict(b=(10, 0, .5), h=(8.0, 5.4), hp=58), lingdive1=dict(b=(58, 1.4, 1.5), h=(6.5, -6.0), hp=100, feet=1), lingdive2=dict(b=(94, -3.6, 1.0), h=(3.5, -14), hp=130, feet=1),
             linghit0=dict(b=(-14, .5, -.5), h=(3.0, 12.6), hp=-20, hy=-40, open=34, flap=58, tears=1), linghit1=dict(b=(-9, -.1, -.5), h=(3.4, 11.8), hp=-10, hy=-52, open=22, flap=22, tears=2))


def ling(name):
    p = LINGS[name]; bp, up, fw = p["b"]; up -= 1.7 * (abs(bp) < 40); B = Rm(bp); o = np.array([fw, 0, 3.4 + up]); on = lambda *q: B @ (np.array(q, float) - (0, 0, 3.4)) + o; g = np.random.default_rng(4); S = Skin()
    S.ell(on(-1.6, 0, 3.6), (6.6, 4.7, 4.3), B.T); S.ell(on(2.6, 0, 4.2), (4.0, 4.2, 4.1), B.T, 1.6); S.bone(on(-6.2, 0, 4.4), on(-9.0, 0, 6.0), 2.2, .5, 1.2)
    h = np.array([p["h"][0] + fw, 0, p["h"][1] + up]); H = Rm(p["hp"], p.get("hy", 0), p.get("hr", 0)); hat_ = lambda *q: H @ np.array(q, float) + h; S.bone(on(3.2, 0, 6.0), h - H @ np.array([.9, 0, .8]), 3.0, 2.7, 1.4)
    S.ell(h, (3.9, 3.65, 3.75), H.T, 1.0); S.ell(hat_(1.3, 0, -.9), (2.9, 3.3, 2.5), H.T, 1.0)
    fl = math.radians(p.get("flap", 0)); W = []
    for s in (1, -1):
        a = on(.2, s * 4.0, 6.2 if fl else 5.2); d = B @ np.array([-.55 if fl else -1, s * (math.cos(fl) if fl else .12), math.sin(fl) - (0 if fl else .22)]); d /= np.linalg.norm(d); e = a + d * (6.8 if fl else 4.4); S.bone(a, e, 1.8 if fl else 1.5, .9 if fl else .75, .35); W += [(a, e)]
    v, f, _ = S.mesh(); q = (v - o) @ B; q[:, 2] += 3.4; k = (v - h) @ H; near = np.clip((4.9 - np.linalg.norm(k, axis=1)) / .5, 0, 1); st = lambda x, a, b: np.clip((x - a) / (b - a), 0, 1)
    c = mix(YEL, GOLDY, st(q[:, 2], 3.5, .5) * .5); back = st(q[:, 2] - .10 * q[:, 1] ** 2 + .35 * np.sin(q[:, 0] * 1.7), 5.3, 6.4) * st(q[:, 0], 4.5, 2.5); patch = np.exp(-((np.abs(q[:, 1]) - 2.5) / .9) ** 2) * (np.exp(-((q[:, 0] + 5.4) / 1.1) ** 2) + np.exp(-((q[:, 0] - .2) / 1.0) ** 2)); c = mix(c, BRN, back * np.clip(1 - 1.2 * patch, 0, 1))
    for a, e in W: t = np.clip(((v - a) @ (e - a)) / ((e - a) @ (e - a)), 0, 1); d = np.linalg.norm(v - a - t[:, None] * (e - a), axis=1) - ((1.8 if fl else 1.5) - (.9 if fl else .75) * t); c = mix(c, mix(BRN, YEL, st(t, .72, .95)), st(d, .45, .1) * .95 * (1 - near))
    cap = st(k[:, 2] - .16 * k[:, 1] ** 2, 1.7, 2.5); stripe = np.exp(-((k[:, 2] - .75 - .10 * k[:, 0]) / .42) ** 2) * (np.abs(k[:, 1]) > 1.8) * st(k[:, 0], 3.6, 2.6); c = mix(c, mix(YEL, BRN, np.maximum(cap, stripe)), near); put("ling", v, f, DOWN, col=c)
    n = np.zeros_like(v); cr = np.cross(v[f[:, 1]] - v[f[:, 0]], v[f[:, 2]] - v[f[:, 0]])                                                            # down: short soft hairs all over, lying back
    for i in range(3): np.add.at(n, f[:, i], cr)
    n /= np.linalg.norm(n, axis=1)[:, None] + 1e-9; n *= np.sign(((v - v.mean(0)) * n).sum(1).mean()); face = (k[:, 0] > 2.6) & (near > .5); i = g.choice(np.where(~face)[0], 15000); bk = np.where(near[i, None] > .5, H @ np.array([-1, 0, -.1]), B @ np.array([-1, 0, -.15]))
    d = n[i] * .62 + bk * .55 + g.normal(0, .28, (len(i), 3)); d /= np.linalg.norm(d, axis=1)[:, None]; L = g.uniform(.55, 1.25, len(i))[:, None]; sd = np.cross(d, g.normal(0, 1, d.shape)); sd /= np.linalg.norm(sd, axis=1)[:, None]; a = v[i] - n[i] * .15
    Q = np.stack([a - sd * .085, a + sd * .085, a + d * L + sd * .02, a + d * L - sd * .02], 1).reshape(-1, 3); cc = np.repeat(np.clip(c[i] * g.uniform(.82, 1.22, (len(i), 1)) + .04, 0, 1), 4, 0); put("hair", Q, np.arange(len(Q)).reshape(-1, 4), DOWN, col=cc, smooth=False)
    jaw = p.get("open", 0); PINK = rgb(.93, .58, .30)                 # a short broad bill
    for part in ("up", "low"):
        u, f, _ = ball((0, 0, 0), 1, YEL, 20); x = u[:, 0]; u = u * (2.35, 1.0, .62 if part == "up" else .36); u[:, 1] *= 1.12 + .30 * x; u[:, 2] += (.42 * np.clip(-x, 0, 1) ** 1.2 + .14 * x ** 2 * (x > .3) if part == "up" else -.18); a = Rm(-jaw * .25 if part == "up" else jaw * .75); u = (u + (1.9, 0, 0)) @ a.T + (2.6, 0, -.55)
        c = np.where((x > .82)[:, None], rgb(.98, .82, .62), PINK) * (1 if part == "up" else .9); put("bill" + part, u @ H.T + h, f, BILL, col=c)
    if jaw: u, f, c = ball((0, 0, 0), 1, rgb(.80, .16, .18), 12, (1.7, .95, .55)); put("throat", (u + (3.9, 0, -.75)) @ H.T + h, f, BILL, col=c)
    for s in (1, -1):                                              # big dark eyes, two sparks; when it is upset the brow slants
        c0 = np.array([2.15, s * 2.72, .95]); u, f, _ = ball((0, 0, 0), 1, YEL, 24); w = H.T @ unit(np.array([.15, -1, .50])); w2 = H.T @ unit(np.array([.55, -1, -.35])); nose = unit(c0 * (1, 1, .2)); w, w2 = unit(w + .9 * nose), unit(w2 + .9 * nose)
        c = np.tile(rgb(.05, .03, .03), (len(u), 1)); c = mix(c, rgb(1, 1, 1), st(u @ w, .966, .978)); c = mix(c, rgb(.75, .80, .9), st(u @ w2, .97, .98) * .9); put("eye%d" % s, (u * 1.12 + c0) @ H.T + h, f, EYE, col=c)
        if jaw: u, f, c = ball((0, 0, 0), 1, YEL, 20); cut = (u @ unit(np.array([-.42, 0, .90]))) > .50; f = f[cut[f].all(1)]; put("lid%d" % s, (u * 1.22 + c0) @ H.T + h, f, DOWN, col=c)
    if p.get("feet"):
        for s, sw in ((1, 0), (-1, 28 if name[-1] == "1" else -16)):
            a = on(-4.6, s * 1.9, .6); d = Rm(sw) @ unit(np.array([-.25, s * .12, 1.0])); b_ = a + d * 4.6; put("leg%d" % s, *tube(np.stack([a, (a + b_) / 2, b_]), .42, rgb(.92, .52, .16), 8)[:2], BILL, col=np.tile(rgb(.92, .52, .16), (24, 1)))
            sd = np.array([.9, 0, .25]); t = np.linspace(0, 1, 9)[:, None]; w = np.linspace(-1, 1, 13)[None]; L = 3.0 * (1 - .13 * np.cos(w * 3 * np.pi)); P = b_ + (t * L)[..., None] * (d * .92 + np.array([-.35, 0, 0])) + (w * t * 1.55)[..., None] * sd; v, f, c = grid(P, rgb(1, .60, .20) * (1 - .22 * (np.abs(np.sin(w * 1.5 * np.pi + np.pi / 2)) < .75))[..., None] * np.ones((9, 1, 1))); put("web%d" % s, v, f, BILL, col=c)
    if p.get("tears"):
        q = [hat_(2.9, s * 3.0, -.3 - .9 * j) + np.array([0, -.4 - .3 * j, -1.2 * j * (p["tears"] - 1)]) for s in (1, -1) for j in range(2)]; drops("tear", q, (.50, .42, .50, .42), 1.7)
    if name == "lingdive2": drops("wet", [on(-8.4, -1.2, 5.4), on(-6.0, -3.4, 5.0)], (.3, .3), 1.8)
    shoot(out, name, (15, 16, 2, 22), cut=0, wet=1)


def troubled(name):
    k = int(name[-1]); face = lambda yaw: np.array([[math.cos(yaw), -math.sin(yaw), 0], [math.sin(yaw), math.cos(yaw), 0], [0, 0, 1]])
    if name[:7] == "froghit":                                      # off its pad, heels over head
        R = face(math.radians(-140)); s = math.radians((-52, -165, -285)[k]); SP = np.array([[math.cos(s), 0, math.sin(s)], [0, 1, 0], [-math.sin(s), 0, math.cos(s)]]); w_ = (0, 1, -1)[k]
        more = dict(turn=k * 2.1, leg=[(-3.0, 2.2, -.2), (-4.6 - w_, 5.6, 1.6 - w_), (-7.6, 5.0 + w_, -2.2), (-10.4, 6.6 + w_, -2.6 + 2 * w_)], arm=[(2.2, 3.0, .2), (2.0 + w_, 6.0, -1.0 + w_), (3.6 + 1.5 * w_, 8.0, 1.6 - 2 * w_)])
        for n, v, f, c in frog("froghit", lambda d: d @ SP @ R, more): put(n, tilt((v * BIG) @ R.T, 8) @ SP.T, f, EYE if n[:3] == "eye" else WETSKIN, col=c)
        shoot(out, name, (22, 22, 22, 22)); return
    v, f, c = pad(13.5, 7, math.radians(-62)); c = c * (.62, .78, .95); put("pad", tilt(v, 15), f, LEAF, col=c); R = face(math.radians(-104)); more = dict() if k == 0 else dict(lid=.80, look=(-1, -.8, .1), pitch=-4)
    at = np.array([1.5, 14.2, 0])
    for n, v, f, c in frog("frogwet", lambda d: tilt(d[None], -15)[0] @ R, more): v = (v * BIG) @ R.T + at; f = f[(v[f][..., 2] > .02).any(1)]; put(n, tilt(v, 15), f, EYE if n[:3] == "eye" else WETSKIN, col=c)
    g = np.random.default_rng(2 + k); P = [at + np.array([g.uniform(-4.6, 4.6), -5.4, g.uniform(1.5, 5.5)]) for _ in range(6)]; drops("wet", [tilt(q[None], 15)[0] for q in P], g.uniform(.25, .42, 6), 1.9)
    if k:                                                          # it spits out some pond
        t = np.linspace(0, 1, 44); path = at + np.array([-.6, -6.3, 1.5]) + np.stack([-5.5 * t, -2.2 * t, 2.6 * t - 5.2 * t ** 2], 1); drops("spit", [tilt(q[None], 15)[0] for q in path], .50 - .22 * t + .12 * np.sin(t * 17), 1.0)
    A = np.linspace(0, 2 * np.pi, 160, endpoint=False); ring = np.stack([at + np.array([1, 0, 0]) * (rr * np.cos(A))[:, None] + np.array([0, 1, 0]) * (rr * np.sin(A))[:, None] for rr in (7.2, 7.5)]); ring[..., 2] = -.3; v, f, c = grid(ring, rgb(.45, .78, .95), True); put("ring", tilt(v, 15), f, FLAT, col=c)
    shoot(out, name, (20, 20, 8, 38))


def dazed(name): k = int(name[-1]); dragonfly(name, [(70, -30, 20, 55), (20, 60, -45, 10), (-25, 35, 60, -40), (50, -10, -20, 70)][k], 90 * k + 25, 1.0)


LIFE = list(LINGS) + ["froghit0", "froghit1", "froghit2", "frogwet0", "frogwet1"] + ["flyhit%d" % i for i in range(4)]
if __name__ == "__main__":
    for n in names or LIFE: (ling if n[:4] == "ling" else troubled if n[:4] == "frog" else dazed)(n)
    done(out, LIFE)
