"""The head, posed and drawn with lines only, the way the wall can: a small mesh, a depth buffer, polylines tested against it.

Head units (about a decimetre): y = 0 at the pupils, crown +1.06, chin -0.9; x to the viewer's right; z toward the viewer.
"""
import ctypes
import os
import numpy as np
from scipy import sparse
from scipy.ndimage import minimum_filter
from scipy.sparse.csgraph import dijkstra
from scipy.spatial import cKDTree
from matplotlib.backends.backend_agg import RendererAgg
from matplotlib.path import Path
from matplotlib.transforms import IdentityTransform
from model import subdivide

W, H = 1280, 720
WHITE, BLACK = (1, 1, 1), (0, 0, 0)       # Design.TEXT, BLACK
BLUE, AMBER = (0x5A / 255, 0x9B / 255, 1), (1, 0xB5 / 255, 0x4A / 255)   # Design.accent(5), accent(1)
LIB = None
LIP = [474, 473, 472, 471, 470, 5362, 469, 419, 418, 433, 3732, 431, 432, 3707, 444, 437, 475, 481, 487,
       493, 7242, 7236, 7230, 7197, 7204, 10375, 7192, 7191, 10400, 7193, 7178, 7179, 7225, 11964, 7226, 7227, 7228, 7229]      # the ring where the lips meet
REST = .11      # the lids at rest: this much of the way shut, a calm look


def ptr(a):
    return a.ctypes.data_as(ctypes.c_void_p)


def smooth(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


def rot(yaw, pitch, roll):
    a, b, c = np.radians([yaw, pitch, roll])
    ry = np.array([[np.cos(a), 0, np.sin(a)], [0, 1, 0], [-np.sin(a), 0, np.cos(a)]])
    rx = np.array([[1, 0, 0], [0, np.cos(b), -np.sin(b)], [0, np.sin(b), np.cos(b)]])
    rz = np.array([[np.cos(c), -np.sin(c), 0], [np.sin(c), np.cos(c), 0], [0, 0, 1]])
    return rz @ rx @ ry


def gauss(p, sig, closed=False):
    """Smooths a polyline (n x k) along itself; open ends stay."""
    if sig <= 0 or len(p) < 4:
        return p
    r = int(3 * sig) + 1
    k = np.exp(-.5 * (np.arange(-r, r + 1) / sig) ** 2)
    k /= k.sum()
    if closed:
        q = np.concatenate([p[-r:], p, p[:r]]) if len(p) > r else p
        if len(q) == len(p):
            return p
    else:
        q = np.concatenate([2 * p[0] - p[1:r + 1][::-1], p, 2 * p[-1] - p[-r - 1:-1][::-1]]) if len(p) > r + 1 else None
        if q is None:
            return p
    return np.stack([np.convolve(q[:, i], k, 'valid') for i in range(p.shape[1])], 1)


def resample(p, step, key=2):
    """Even steps along the first [key] columns."""
    d = np.r_[0, np.cumsum(np.linalg.norm(np.diff(p[:, :key], axis=0), axis=1))]
    if d[-1] < 1e-6:
        return p[:1]
    n = max(2, int(round(d[-1] / step)) + 1)
    s = np.linspace(0, d[-1], n)
    return np.stack([np.interp(s, d, p[:, i]) for i in range(p.shape[1])], 1)


def catmull(p, n=6, closed=False):
    q = np.concatenate([p[-1:], p, p[:2]]) if closed else np.concatenate([2 * p[:1] - p[1:2], p, 2 * p[-1:] - p[-2:-1]])
    t = (np.arange(n) / n)[:, None, None]
    a, b, c, d = q[:-3], q[1:-2], q[2:-1], q[3:]
    o = .5 * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t ** 2 + (3 * b - a - 3 * c + d) * t ** 3)
    o = o.transpose(1, 0, 2).reshape(-1, p.shape[1])
    return np.concatenate([o, p[:1] if closed else p[-1:]])


def chains(cut, te):
    """Joins the cut edges through their triangles; a ring ends with its first edge again."""
    hit = cut[te]
    link = {}
    for k in np.nonzero(hit.sum(1) == 2)[0]:
        i, j = te[k][hit[k]]
        link.setdefault(int(i), []).append(int(j)); link.setdefault(int(j), []).append(int(i))
    done, out = set(), []
    for s in [k for k, l in link.items() if len(l) == 1] + list(link):
        if s in done:
            continue
        ch = [s]; done.add(s)
        while True:
            nx = [x for x in link[ch[-1]] if x not in done]
            if not nx:
                break
            ch.append(nx[0]); done.add(nx[0])
        if len(ch) > 2 and s in link[ch[-1]]:
            ch.append(s)
        if len(ch) > 2:
            out.append(np.array(ch))
    return out


class State:
    """What the band says: angles in degrees, the rest 0..1 (gaze -1..1, + to the viewer's right)."""
    def __init__(self, yaw=0, pitch=0, roll=0, blink=0, brows=0, clench=0, gaze=0, top=False):
        self.__dict__.update(yaw=yaw, pitch=pitch, roll=roll, blink=blink, brows=brows, clench=clench, gaze=gaze, top=top)


class Head:
    def __init__(self, work):
        global LIB
        LIB = ctypes.CDLL(work + '/raster.so')
        d = np.load(work + '/head.raw.npz')
        o = np.array([0, d['ec'][0, 1], 0])
        v0 = d['v'] - o
        self.ec = d['ec'] - o
        self.er = float(d['er'].mean())
        # the ears a little higher: their top at the brows, where the band rests on it (owner 2026-12-25)
        e = np.hypot((v0[:, 1] + .20) / .30, (v0[:, 2] - .42) / .24)
        v0[:, 1] += .125 * (1 - smooth(1., 2.1, e)) * smooth(.45, .62, abs(v0[:, 0]))
        f = d['body']
        c = v0[f].mean(1)
        f = f[(c[:, 1] > -2.35) & (abs(c[:, 0]) < 2.4)]
        f = self._shut(f)
        self.f0 = f
        n = len(v0)
        M, q = subdivide(f, n)
        used = np.unique(q)
        self.remap = np.full(M.shape[0], -1)
        self.remap[used] = np.arange(len(used))
        M = M[used]
        self.q = self.remap[q]
        self.v0 = v0
        self.v = M @ v0
        self.M = M
        m = {k: M @ d[k] for k in d.files if d[k].shape == v0.shape and k != 'v'}
        self.m_blink = m['eye-left-closure'] + m['eye-right-closure']
        self.m_brow = sum(m['eyebrows-%s-%s' % (s, k)] * w for s in ('left', 'right') for k, w in (('up', 1.), ('inner-up', .9), ('extern-up', .15)))
        self.m_lips = m['mouth-compression'] * .35 - m['mouth-corner-puller'] * .42      # pressed, the corners pulled down
        self.tri = np.concatenate([self.q[:, [0, 1, 2]], self.q[:, [0, 2, 3]]]).astype(np.int32)
        # clench: the masseters swell in front of the angle of the jaw
        nrm = self.normals(self.v)
        self.n_rest = nrm
        self.mass_c = np.array([.60, -.52, .62])
        b = np.zeros(len(self.v))
        for s in (-1, 1):
            e = (self.v - self.mass_c * [s, 1, 1]) / [.35, .27, .27]
            b += np.exp(-(e ** 2).sum(1) * 1.4)
        self.m_mass = nrm * b[:, None] * .055
        # how much of the head's turn each point takes: all above the jaw, none at the shoulders
        yl = -.93 + .32 * (1.4 - np.clip(self.v[:, 2], -.3, 1.4))
        self.wt = smooth(-.62, -.02, self.v[:, 1] - yl)
        self.pivot = np.array([0, -.62, .30])
        # graph of the coarse mesh, for picking lines on it
        e = np.concatenate([np.stack([f[:, k], f[:, (k + 1) % 4]], 1) for k in range(4)])
        w = np.linalg.norm(v0[e[:, 0]] - v0[e[:, 1]], axis=1)
        self.g = sparse.csr_matrix((w, (e[:, 0], e[:, 1])), (n, n)).maximum(sparse.csr_matrix((w, (e[:, 1], e[:, 0])), (n, n)))
        self.nb = {}
        for a, b_ in e:
            self.nb.setdefault(int(a), set()).add(int(b_)); self.nb.setdefault(int(b_), set()).add(int(a))
        self.vf = {}
        for i, qd in enumerate(f):
            for x in qd:
                self.vf.setdefault(int(x), set()).add(i)
        base = np.load(work + '/head.raw.npz')['v']
        ids = np.unique(f)
        t = cKDTree(base[ids])
        _, j = t.query(base[ids] * [-1, 1, 1])
        self.mir = dict(zip(ids.tolist(), ids[j].tolist()))
        self._edges()
        self._band()
        # hollows (sockets, under the nose and the lip, in the ear) get less light
        n = len(self.v)
        A = sparse.csr_matrix((np.ones(2 * len(self.e)), (np.r_[self.e[:, 0], self.e[:, 1]], np.r_[self.e[:, 1], self.e[:, 0]])), (n, n))
        A = sparse.diags(1 / np.maximum(np.asarray(A.sum(1)).ravel(), 1)) @ A
        p = self.v.copy(); hol = np.zeros(n)
        for i in range(60):
            p = A @ p
            if i in (11, 59):
                hol = np.maximum(hol, ((p - self.v) * nrm).sum(1) / (.012 if i == 11 else .035))
        self.hollow = A @ (A @ np.clip(hol, 0, 1))
        self.quiet = np.zeros(len(self.v), bool)
        self.quiet_front = self.quiet.copy()

    @staticmethod
    def _shut(f):
        """Drops the inside of the mouth: the faces reached from the lip line inwards."""
        lip = set(LIP)
        at = {}
        for i, q in enumerate(f):
            for x in q:
                at.setdefault(int(x), []).append(i)
        seen, todo = {234}, [234]               # from the middle of the forehead, never across the lip line
        while todo:
            for i in at[todo.pop()]:
                for x in f[i]:
                    x = int(x)
                    if x not in seen:
                        seen.add(x)
                        if x not in lip:
                            todo.append(x)
        keep = np.array([any(int(x) in seen and int(x) not in lip for x in q) for q in f])
        return f[keep]

    # ---- picking lines on the mesh ----

    def walk(self, a, b, limit=400):
        """The edge loop that leaves a through b, straight on at every regular vertex. Ids of the coarse mesh."""
        out = [a, b]
        while len(out) < limit:
            p, c = out[-2], out[-1]
            if len(self.nb[c]) != 4 or len(self.vf[c]) != 4:
                break
            side = self.vf[p] & self.vf[c]
            nxt = [x for x in self.nb[c] if x != p and not (self.vf[x] & self.vf[c] & side)]
            if len(nxt) != 1:
                break
            if nxt[0] == out[0]:
                return out, True
            out.append(nxt[0])
        return out, False

    def way(self, *pts):
        """Shortest way over the coarse mesh's edges through the given vertices."""
        out = [pts[0]]
        for a, b in zip(pts[:-1], pts[1:]):
            _, pre = dijkstra(self.g, indices=a, return_predecessors=True)
            s = [b]
            while s[-1] != a:
                s.append(int(pre[s[-1]]))
            out += s[::-1][1:]
        return out

    def mirror(self, ids):
        return [self.mir[i] for i in ids]

    def ids(self, coarse):
        return self.remap[np.array(coarse)]

    # ---- the band ----

    def _band(self):
        """A soft band: across the forehead, over the ears, under the back of the head; the pod in front."""
        na, nh = 96, 5
        phi = np.linspace(-np.pi, np.pi, na, endpoint=False)
        cz = .28
        keep = abs(self.v[:, 0]) < .80
        V = self.v[keep & (self.v[:, 1] > -.8)]
        ear = (abs(V[:, 0]) > .60) & (V[:, 1] < .27) & (V[:, 1] > -.6) & (V[:, 2] < .62) & (V[:, 2] > -.1)
        V = V[~ear]
        a = np.arctan2(V[:, 0], V[:, 2] - cz)
        r = np.hypot(V[:, 0], V[:, 2] - cz)
        tree = cKDTree(np.stack([np.cos(a) * .8, np.sin(a) * .8, V[:, 1] * 1.5], 1))
        ab = abs(phi)
        # height of the band's middle: forehead, above the ear, the back of the head
        mid = .47 - .27 * smooth(0, 1.45, ab) - .115 * smooth(1.2, 2.4, ab)      # down to rest on the ears, lower behind them
        half = .088 - .012 * smooth(.4, 1.3, ab) + .012 * np.exp(-((ab - 1.85) / .3) ** 2)
        self.b_phi, self.b_mid, self.b_half, self.b_cz = phi, mid, half, cz

        def radius(ph, y):
            d, i = tree.query(np.stack([np.cos(ph) * .8, np.sin(ph) * .8, y * 1.5], 1), k=4)
            w = 1 / (d + 1e-3) ** 2
            return (r[i] * w).sum(1) / w.sum(1)
        self._radius = radius
        rows = []
        for h in np.linspace(-1, 1, nh):
            y = mid + h * half
            rr = radius(phi, y)
            k = np.exp(-.5 * (np.arange(-6, 7) / 2.2) ** 2); k /= k.sum()
            rr = np.convolve(np.r_[rr[-6:], rr, rr[:6]], k, 'valid') + .020
            rows.append(np.stack([np.sin(phi) * rr, y, cz + np.cos(phi) * rr], 1))
        B = np.stack(rows)
        self.bv = B.reshape(-1, 3)
        i = np.arange(nh * na).reshape(nh, na)
        j = np.roll(i, -1, 1)
        bq = np.stack([i[:-1], j[:-1], j[1:], i[1:]], -1).reshape(-1, 4)
        self.bt = np.concatenate([bq[:, [0, 1, 2]], bq[:, [0, 2, 3]]]).astype(np.int32)
        self.b_lo, self.b_hi, self.b_c = B[0], B[-1], B[nh // 2]

    def on_band(self, phi, h, out=0.):
        """A point of the band at angle phi (0 = front, + to the viewer's right), h -1..1 across it."""
        p = np.atleast_1d(phi)
        h = np.broadcast_to(h, p.shape)
        x = self.b_phi
        def at(row):
            return np.stack([np.interp(p, x, row[:, k], period=2 * np.pi) for k in range(3)], 1)
        a, b, c = at(self.b_lo), at(self.b_c), at(self.b_hi)
        q = b + (c - a) / 2 * h[:, None] + ((a + c) / 2 - b) * (h ** 2)[:, None]
        n = np.stack([np.sin(p), 0 * p, np.cos(p)], 1)
        return q + n * out

    # ---- posing ----

    def normals(self, v):
        t = self.tri
        fn = np.cross(v[t[:, 1]] - v[t[:, 0]], v[t[:, 2]] - v[t[:, 0]])
        n = np.stack([np.bincount(t.ravel(), np.repeat(fn[:, k], 3), len(v)) for k in range(3)], 1)
        return n / (np.linalg.norm(n, axis=1, keepdims=True) + 1e-12)

    def _edges(self):
        t = self.tri
        e = np.sort(np.stack([t[:, [0, 1]], t[:, [1, 2]], t[:, [2, 0]]], 1).reshape(-1, 2), 1)
        self.e, inv = np.unique(e, axis=0, return_inverse=True)
        self.te = inv.reshape(-1, 3)

    def pose(self, st, s, cx, cy, w=W, h=H):
        """Everything on the picture: s px a unit, the eye line's middle at cx, cy."""
        self.st, self.s, self.w, self.h, self.at = st, s, w, h, (cx, cy, s)
        v = self.v + self.m_blink * (REST + (1 - REST) * st.blink) + self.m_brow * st.brows * 1.15 + self.m_lips * st.clench * .9 + self.m_mass * st.clench
        R = rot(st.yaw, st.pitch, st.roll)
        self.R = R
        cam = np.array([[1., 0, 0], [0, 0, 1], [0, 1, 0]]) if st.top else np.eye(3)   # from above, nose up, still a mirror
        org = np.array([0, 0, .62]) if st.top else np.zeros(3)
        self.cam = cam

        def head(p):
            return (p - self.pivot) @ R.T + self.pivot

        def view(p):
            p = (p - org) @ cam.T
            return np.stack([cx + p[..., 0] * s, cy - p[..., 1] * s, p[..., 2] * s], -1)
        self.head_, self.view_ = head, view
        self.rest = v
        pv = v + (head(v) - v) * self.wt[:, None]
        self.p3 = pv
        self.P = view(pv)
        n = self.normals(pv)
        self.N = n @ cam.T
        self.B = view(head(self.bv))
        z = np.full(w * h, -1e9, np.float32)
        self._r(self.P, self.tri, z)
        # the eyeballs: a little behind their place, more behind shut lids
        for c in self.ec:
            self._r(*self._ball(view(head(c[None]))[0] - [0, 0, (.012 + .05 * st.blink) * s], self.er * s), z)
        self._r(self.B + [0, 0, .035 * s], self.bt, z)       # a little forward: nothing of the skin shows through
        self.z = z.reshape(h, w)
        self.zmin = minimum_filter(self.z, 3)
        self.zout = minimum_filter(self.z, 5)          # the outline runs on the very edge: a wider look
        return self

    def _ball(self, c, r):
        a = np.linspace(-1, 1, 17) * np.pi / 2
        b = np.linspace(0, 2 * np.pi, 25)
        A, B = np.meshgrid(a, b, indexing='ij')
        v = np.stack([np.cos(A) * np.sin(B), np.sin(A), np.cos(A) * np.cos(B)], -1).reshape(-1, 3) * r + c
        i = np.arange(16 * 25).reshape(16, 25)[:, :-1].ravel()
        return v, np.concatenate([np.stack([i, i + 1, i + 26], 1), np.stack([i, i + 26, i + 25], 1)]).astype(np.int32)

    def _r(self, p, t, z):
        LIB.raster(ptr(np.ascontiguousarray(p, np.float32)), ptr(np.ascontiguousarray(t, np.int32)), len(t), ptr(z), self.w, self.h, None, 0)

    # ---- hidden lines ----

    def seen(self, p, bias=.018, edge=False):
        x = p[:, 0].astype(int); y = p[:, 1].astype(int)
        ok = (x >= 0) & (y >= 0) & (x < self.w) & (y < self.h)
        z = (self.zout if edge else self.zmin)[np.clip(y, 0, self.h - 1), np.clip(x, 0, self.w - 1)]
        return ok & (p[:, 2] > z - bias * self.s)

    def runs(self, p, vis, least=8.):
        """The visible pieces of a polyline (rows kept whole), gaps of a few px closed, crumbs dropped."""
        v = vis.copy()
        n = len(v)
        i = 0
        while i < n:                       # close short gaps
            if not v[i]:
                j = i
                while j < n and not v[j]:
                    j += 1
                if i > 0 and j < n and np.linalg.norm(p[j, :2] - p[i - 1, :2]) < 6:
                    v[i:j] = True
                i = j
            else:
                i += 1
        out = []
        i = 0
        while i < n:
            if v[i]:
                j = i
                while j < n and v[j]:
                    j += 1
                q = p[i:j]
                if len(q) > 1 and np.linalg.norm(np.diff(q[:, :2], axis=0), axis=1).sum() >= least:
                    out.append(q)
                i = j
            else:
                i += 1
        return out

    def line(self, ids, bias=.018, least=8., closed=False, sig=0., step=2., facing=None):
        """A line through mesh points (fine ids), visible pieces only. Rows: x y depth facing."""
        p = np.concatenate([self.P[ids], self.N[ids][:, 2:3]], 1)
        p = catmull(p, 5, closed)
        p = resample(p, step)
        p = gauss(p, sig, closed)
        vis = self.seen(p, bias)
        if facing is not None:
            vis &= p[:, 3] > facing
        return self.runs(p, vis, least)

    def free(self, pts, bias=.018, least=6., closed=False, step=2., head=True):
        """A line through 3D points that turn with the head."""
        p = self.view_(self.head_(pts) if head else pts)
        p = resample(catmull(p, 4, closed), step)
        return self.runs(p, self.seen(p, bias), least)

    def bary(self, tri, w):
        """Points pinned to fine triangles: x y depth, facing."""
        t = self.tri[tri]
        return np.concatenate([(self.P[t] * w[:, :, None]).sum(1), (self.N[t, 2] * w).sum(1)[:, None]], 1)

    def iso(self, f):
        """The zero lines of a value given at the fine points, as pinned chains: (edge ends a, b, share of b)."""
        a, b = self.e[:, 0], self.e[:, 1]
        cut = (f[a] > 0) != (f[b] > 0)
        t = f[a] / np.where(cut, f[a] - f[b], 1)
        return [(a[c], b[c], t[c]) for c in chains(cut, self.te)]

    def pinned(self, c):
        """A pinned chain on the picture now: x y depth facing."""
        a, b, t = c
        t = t[:, None]
        return np.concatenate([self.P[a] * (1 - t) + self.P[b] * t, self.N[a, 2:3] * (1 - t) + self.N[b, 2:3] * t], 1)

    def front(self, xy):
        """Pins points (x, y) of the face, seen from the front at rest: (triangles, weights)."""
        t = self.tri; v = self.v
        a, b, c = v[t[:, 0]], v[t[:, 1]], v[t[:, 2]]
        d = (b[:, 0] - a[:, 0]) * (c[:, 1] - a[:, 1]) - (b[:, 1] - a[:, 1]) * (c[:, 0] - a[:, 0])
        T, Q = [], []
        for x, y in xy:
            with np.errstate(all='ignore'):
                u = ((b[:, 0] - x) * (c[:, 1] - y) - (b[:, 1] - y) * (c[:, 0] - x)) / d
                w = ((c[:, 0] - x) * (a[:, 1] - y) - (c[:, 1] - y) * (a[:, 0] - x)) / d
            r = 1 - u - w
            k = np.nonzero((u >= -1e-6) & (w >= -1e-6) & (r >= -1e-6))[0]
            z = u[k] * a[k, 2] + w[k] * b[k, 2] + r[k] * c[k, 2]
            i = k[np.argmax(z)]
            T.append(i); Q.append([u[i], w[i], r[i]])
        return np.array(T), np.array(Q)

    def contours(self, least=14., sig=2.2, bias=.02):
        """Where the surface turns away from the viewer: the outline and the folds in front of it, in chains."""
        nz = self.N[:, 2]
        a, b = self.e[:, 0], self.e[:, 1]
        cut = ((nz[a] > 0) != (nz[b] > 0)) & ~(self.quiet[self.e].any(1) | (self.quiet_front[self.e].any(1) & (self.R[2, 2] > .75)))
        t = nz[a] / np.where(cut, nz[a] - nz[b], 1)
        X = self.P[a] + (self.P[b] - self.P[a]) * t[:, None]
        out = []
        for ch in chains(cut, self.te):
            closed = ch[0] == ch[-1]
            p = X[ch]
            p = resample(p, 2.)
            a_, b_ = gauss(p, sig, closed), gauss(p, .05 * self.s / 2, closed)     # long calm curves get calmer, corners stay
            k_ = np.exp(-(np.linalg.norm((a_ - b_)[:, :2], axis=1) / 2.4) ** 2)[:, None]
            p = np.concatenate([a_ * (1 - k_) + b_ * k_, np.zeros((len(p), 1))], 1)
            v = self.seen(p, bias, True)
            if closed and v.any() and not v.all():      # start a ring at a hidden point
                k = int(np.argmin(v)); p = np.roll(p[:-1], -k, 0); v = self.seen(p, bias, True)
            out += self.runs(p, v, least)
        return out


class Ink:
    """The picture: ribbons and solids, antialiased by one px."""
    def __init__(self, w=W, h=H):
        self.w, self.h = w, h
        self.zoom = 1.       # < 1: the geometry was worked out larger than it is drawn
        self.halo = 0        # px of black around every stroke, to lift it off lines behind it
        self.r = RendererAgg(w, h, 72)
        self.r.draw_path(self.gc((0, 0, 0)), Path([[0, 0], [w, 0], [w, h], [0, h], [0, 0]]), IdentityTransform(), (0, 0, 0))
        self.lines = self.points = 0

    def gc(self, c, lw=0):
        g = self.r.new_gc(); g.set_foreground(c + (1.,) if len(c) == 3 else c); g.set_linewidth(lw)
        g.set_capstyle('round'); g.set_joinstyle('round'); g.set_antialiased(True)
        return g

    def flip(self, p):
        return np.stack([p[:, 0] * self.zoom, self.h - p[:, 1] * self.zoom], 1)

    def stroke(self, p, lw=3., c=WHITE):
        self.lines += 1; self.points += len(p)
        self.r.draw_path(self.gc(c, lw), Path(self.flip(p)), IdentityTransform())

    def solid(self, p, c=WHITE):
        q = self.flip(p)
        self.r.draw_path(self.gc(c, 0), Path(np.concatenate([q, q[:1]])), IdentityTransform(), c)

    def swell(self, p, w, c=WHITE):
        """A stroke whose width changes along it."""
        if self.halo:
            q = self.flip(p[:, :2])
            g = self.gc(BLACK, float(np.max(w)) + 2 * self.halo); g.set_capstyle('butt')
            self.r.draw_path(g, Path(q), IdentityTransform())
        self.lines += 1; self.points += len(p)
        d = np.gradient(p[:, :2], axis=0)
        n = np.stack([-d[:, 1], d[:, 0]], 1) / (np.linalg.norm(d, axis=1, keepdims=True) + 1e-9)
        o = n * np.asarray(w)[:, None] / 2
        self.solid(np.concatenate([p[:, :2] + o, (p[:, :2] - o)[::-1]]), c)
        for i in (0, -1):
            if w[i] > 1.5:
                self.dot(p[i, 0], p[i, 1], w[i] / 2, c)

    def dot(self, x, y, r, c=WHITE):
        a = np.linspace(0, 2 * np.pi, 28)[:-1]
        self.solid(np.stack([x + r / self.zoom * np.cos(a), y + r / self.zoom * np.sin(a)], 1), c)

    def masked(self, poly, hole, c, seen):
        """A solid shape, only inside [hole] and where [seen] (4 x 4 samples a px)."""
        x0, y0 = np.floor(poly.min(0)).astype(int) - 1; x1, y1 = np.ceil(poly.max(0)).astype(int) + 1
        x0, y0, x1, y1 = max(x0, 0), max(y0, 0), min(x1, self.w), min(y1, self.h)
        if x1 <= x0 or y1 <= y0:
            return
        g = (np.arange(4) + .5) / 4
        X, Y = np.meshgrid((np.arange(x0, x1)[:, None] + g).ravel(), (np.arange(y0, y1)[:, None] + g).ravel())
        p = np.stack([X.ravel(), Y.ravel()], 1)
        m = Path(poly).contains_points(p) & Path(hole).contains_points(p)
        m[m] &= seen(p[m])
        m = m.reshape(y1 - y0, 4, x1 - x0, 4).mean((1, 3))[:, :, None]
        b = np.asarray(self.r.buffer_rgba())[y0:y1, x0:x1, :3]
        b[:] = (b * (1 - m) + np.array(c) * 255 * m).round()

    def image(self):
        return np.asarray(self.r.buffer_rgba())[:, :, :3].copy()
