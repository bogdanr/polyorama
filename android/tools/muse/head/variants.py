"""The looks. Every one is the same head (headkit.Head), drawn with other lines."""
import numpy as np
from matplotlib.path import Path
from headkit import AMBER, BLACK, BLUE, LIP, WHITE, catmull, gauss, resample, smooth


def taper(n, w, a=.35, b=.35, lo=.45):
    """Widths of a pen stroke: thin where it starts and ends, [w] in between."""
    t = np.linspace(0, 1, max(n, 2))
    k = np.minimum(smooth(0, a, t) if a else 1, smooth(0, b, 1 - t) if b else 1)
    return np.maximum(w * (lo + (1 - lo) * k), min(w, 2.))


class Kit:
    """The lines of the face, pinned to the mesh once."""
    def __init__(self, h):
        self.h = h
        both = lambda l: (h.mirror(l), l)          # the viewer's left, right
        ring = lambda a, b: h.walk(a, b)[0]

        def arc(loop, lo, hi, up):
            """The upper or lower part of an eye ring, inner corner to outer, cut to the share lo..hi."""
            p = h.v0[loop]
            i, o = int(np.argmin(p[:, 0])), int(np.argmax(p[:, 0]))
            n = len(loop)
            a = [loop[(i + k) % n] for k in range((o - i) % n + 1)]
            b = [loop[(i - k) % n] for k in range((i - o) % n + 1)]
            if (h.v0[a][:, 1].mean() > h.v0[b][:, 1].mean()) != up:
                a = b
            m = len(a) - 1
            return a[int(round(lo * m)):int(round(hi * m)) + 1]
        rim, fold = ring(11465, 11466), ring(6874, 6873)
        self.rim = [h.ids(x) for x in both(rim)]
        self.upper = [h.ids(x) for x in both(arc(rim, 0, 1, True))]
        self.lower = [h.ids(x) for x in both(arc(rim, .22, 1, False))]
        self.fold = [h.ids(x) for x in both(arc(fold, .18, .92, True))]
        self.bag = [h.ids(x) for x in both(arc(fold, .1, .55, False))]
        lip = LIP

        def cut(loop, up, lo=0., hi=1.):
            p = h.v0[loop]
            a, b = int(np.argmin(p[:, 0])), int(np.argmax(p[:, 0]))
            n = len(loop)
            u = [loop[(a + k) % n] for k in range((b - a) % n + 1)]
            d = [loop[(a - k) % n] for k in range((a - b) % n + 1)]
            if (h.v0[u][:, 1].mean() > h.v0[d][:, 1].mean()) != up:
                u = d
            q = h.v0[u][:, 0]
            t = (q - q.min()) / (q.max() - q.min())
            return [x for x, k in zip(u, t) if lo <= k <= hi]
        self.cut, self.ring = cut, ring
        self.mouth = h.ids(cut(lip, True))
        self.lip_up = h.ids(cut(ring(466, 463), True, .04, .96))
        self.lip_lo = h.ids(cut(ring(496, 490), False, .2, .8))
        self.lip_lo_full = h.ids(cut(ring(496, 490), False, .02, .98))
        self.nostril = [h.ids(x) for x in both(h.way(h.mir[364], h.mir[322], h.mir[323], h.mir[326]))]
        self.wing = [h.ids(x) for x in both(h.mirror(h.way(203, 5069, 5051, 288, 358)))]
        self.base = [h.ids(x) for x in both(h.mirror(h.way(319, 287, 367, 275, 299)))]
        self.tip = h.ids(h.way(304, 311, h.mir[304]))
        # inside the eyes and between the lips the outline stays quiet
        c0 = h.v0[ring(495, 489)]
        lo, hi = c0.min(0), c0.max(0)
        h.quiet_front |= (h.v[:, 0] > lo[0]) & (h.v[:, 0] < hi[0]) & (h.v[:, 1] > lo[1] + .02) & (h.v[:, 1] < hi[1] - .035) & (h.v[:, 2] > .8)
        for x in self.rim:
            c0 = h.v[x]; lo, hi = c0.min(0), c0.max(0)
            h.quiet |= (h.v[:, 0] > lo[0] - .02) & (h.v[:, 0] < hi[0] + .02) & (h.v[:, 1] > lo[1] - .02) & (h.v[:, 1] < hi[1] + .012) & (h.v[:, 2] > .5)
        # brows: a tapered shape between two curves
        t = np.linspace(0, 1, 15)
        bx = .135 + .45 * t
        by = .150 + .072 * np.sin(np.pi * np.clip(t * .80 + .02, 0, 1)) - .035 * t
        th = .046 * (1 - t) ** .6 * smooth(-.10, .14, t) + .005
        self.brow = []
        for s in (-1, 1):
            up = h.front(np.stack([s * bx, by + th / 2], 1)); lo = h.front(np.stack([s * bx, by - th / 2], 1))
            mid = h.front(np.stack([s * bx, by], 1))
            self.brow.append((lo, up, mid))
        # the edge of the jaw: where a surface lit from above and in front falls into shade
        nr, v = h.n_rest, h.v
        keep = []
        for c in h.iso(nr @ np.array([0, .5, 1.])):
            p = v[c[0]] * (1 - c[2][:, None]) + v[c[1]] * c[2][:, None]
            if len(p) > 60 and p[:, 1].min() < -.8:
                ok = (p[:, 1] > -1.10) & (p[:, 1] < -.30) & (p[:, 2] > .28) & (abs(p[:, 0]) < .72)
                i = np.nonzero(ok)[0]
                # the longest piece
                if len(i) > 20:
                    sp = np.split(i, np.nonzero(np.diff(i) > 1)[0] + 1)
                    k = max(sp, key=len)
                    keep.append(tuple(x[k] for x in c))
        self.jaw = max(keep, key=lambda c: len(c[0])) if keep else None
        helix = ring(12059, 12065)
        self.helix = [h.ids(x) for x in both(h.way(12069, 12058, 12056, 12059, 12065, 12060, 12062, 12061, 12073, 12074))]
        self.anti = [h.ids(x) for x in both(h.way(12177, 12192, 12109, 12110, 12105, 12123, 12126))]
        self.tragus = [h.ids(x) for x in both(h.way(12089, 12077, 12101))]
        self.neck = [h.front(np.stack([s * np.linspace(.50, .10, 9), np.linspace(-1.02, -1.72, 9)], 1)) for s in (-1, 1)]
        self.mass = [h.front(np.array([[s * .575, -.36], [s * .590, -.46], [s * .565, -.56], [s * .515, -.65]])) for s in (-1, 1)] + \
                    [h.front(np.array([[s * .475, -.42], [s * .485, -.51], [s * .465, -.60], [s * .420, -.68]])) for s in (-1, 1)]

    def inside(self, loop, wall):
        """The smaller side of a closed loop: coarse ids."""
        h, wall = self.h, set(wall)
        best = None
        for s in {x for a in loop for x in h.nb[a]} - wall:
            if best and any(s in b for b in best):
                continue
            seen, todo = {s}, [s]
            while todo:
                for x in h.nb[todo.pop()]:
                    if x not in seen and x not in wall:
                        seen.add(x); todo.append(x)
            best = (best or []) + [seen]
        return min(best, key=len)

    # ---- parts ----

    side = .93

    def crop(self, runs, side=None, low=1.70):
        """Shoulders end where the picture of a head ends."""
        h = self.h
        if h.st.top:
            return runs
        side = side or self.side
        cx, cy, s = h.at
        out = []
        for p in runs:
            out += h.runs(p, ((abs(p[:, 0] - cx) < side * s) | (p[:, 1] < cy + 1.1 * s)) & (p[:, 1] < cy + low * s), 10)
        return out

    def outline(self, ink, w=4.5, c=WHITE, lo=.8, least=9):
        for p in self.crop(self.h.contours(least)):
            ink.swell(p, taper(len(p), w, .12, .12, lo), c)

    def lids(self, ink, up=4.5, low=3., fold=3.):
        h, b = self.h, self.h.st.blink
        for e in (0, 1):
            for p in h.line(self.upper[e], bias=.03):
                ink.swell(p, taper(len(p), up, .3, .2, .6))
            if low and b < .75:
                for p in h.line(self.lower[e], bias=.03):
                    ink.swell(p, taper(len(p), low, .5, .15, .5))
            if fold and h.s > 120:
                for p in h.line(self.fold[e], bias=.012, facing=.12, least=.08 * h.s):
                    ink.swell(p, taper(len(p), fold, .4, .4, .45))

    def iris(self, ink, style='ring', c=WHITE):
        """The iris on its eyeball, only what the lids leave free."""
        h, st = self.h, self.h.st
        if st.blink > .8:
            return
        a = np.linspace(0, 2 * np.pi, 41)[:-1]
        g = np.radians(40 * st.gaze)
        for e in (0, 1):
            def disc(rad, ox=0., oy=0.):
                """A circle on the eyeball, [rad] its radius, turned with the gaze."""
                x, y = rad * np.cos(a) + ox, rad * np.sin(a) + oy
                z = np.sqrt(np.maximum(h.er ** 2 - x * x - y * y, 0))
                q = np.stack([x * np.cos(g) + z * np.sin(g), y, z * np.cos(g) - x * np.sin(g)], 1)
                return h.view_(h.head_(h.ec[e] + q))
            hole = h.P[self.rim[e]][:, :2]
            big = disc(.078)
            if h.R[2, 2] < .2 and not st.top and np.ptp(big[:, 0]) < .02 * h.s:
                continue
            def fill(poly, col):
                ink.masked(poly[:, :2], hole, col, lambda p: h.seen(np.c_[p, np.full(len(p), big[:, 2].mean())], .06))
            if style == 'solid':
                fill(big, c); fill(disc(.034), BLACK); fill(disc(.017, -.030, .034), BLACK)
            elif style == 'ring':
                fill(big, c); fill(disc(.078 - 3.0 / h.s), BLACK); fill(disc(.036), c)
            elif style == 'half':       # solid iris, black pupil, open below: light falls in from above
                fill(big, c); fill(disc(.040), BLACK)
            elif style == 'dot':
                fill(disc(.052), c)

    def brows(self, ink, style='solid', c=WHITE):
        h = self.h
        for lo, up, mid in self.brow:
            m = h.bary(*mid)
            v = h.seen(m, .03) & (m[:, 3] > .05)
            if v.sum() < 4:
                continue
            i = np.nonzero(v)[0]; k = slice(i[0], i[-1] + 1)
            a, b = catmull(h.bary(*lo)[k], 4), catmull(h.bary(*up)[k], 4)
            if style == 'solid':
                ink.lines += 1; ink.points += 2 * len(a)
                if ink.halo:
                    ink.stroke(np.concatenate([a, b[::-1], a[:1]])[:, :2], 2 * ink.halo, BLACK)
                ink.solid(np.concatenate([a, b[::-1]])[:, :2], c)
                ink.stroke(np.concatenate([a, b[::-1], a[:1]])[:, :2], 1., c)
            else:
                p = catmull(m[k], 4)
                ink.swell(p, taper(len(p), 4.5, .12, .7, .6), c)

    def nose(self, ink, w=3.5, wing=True, tip=False):
        h = self.h
        for e in (0, 1):
            for p in h.line(self.base[e], bias=.03, sig=1.5, least=.05 * h.s, facing=-.25):
                ink.swell(p, taper(len(p), w + 1.5, .45, .45, .35))
            if wing:
                for p in h.line(self.wing[e], bias=.014, sig=1.5, least=.08 * h.s):
                    ink.swell(p, taper(len(p), w, .4, .3, .4))
        if tip:
            for p in h.line(self.tip, bias=.02):
                ink.swell(p, taper(len(p), w, .4, .4, .4))

    def lips(self, ink, w=5., up=3., low=3., full=False):
        h = self.h
        for p in h.line(self.mouth, bias=.035, sig=1.5):
            ink.swell(p, taper(len(p), w, .35, .35, .5))
        if up:
            for p in h.line(self.lip_up, bias=.015, sig=1.):
                ink.swell(p, taper(len(p), up, .3, .3, .5))
        if low:
            for p in h.line(self.lip_lo_full if full else self.lip_lo, bias=.015, sig=1.):
                ink.swell(p, taper(len(p), low, .35, .35, .4))

    def ears(self, ink, w=3.):
        h = self.h
        for e in (0, 1):
            for l, b in ((self.helix, .012), (self.anti, .012), (self.tragus, .012)):
                for p in h.line(l[e], bias=b, sig=1.5, least=.12 * h.s, facing=.05):
                    ink.swell(p, taper(len(p), w, .3, .3, .5))

    def jawline(self, ink, w=3.5, facing=.12):
        h = self.h
        if self.jaw is None:
            return
        p = gauss(resample(h.pinned(self.jaw), 2.), 4)
        v = h.seen(p, .012) & (p[:, 3] > facing)
        for r in h.runs(p, v, .25 * h.s):
            ink.swell(r, taper(len(r), w, .4, .4, .3))

    def necks(self, ink, w=3.):
        h = self.h
        for q in self.neck:
            p = resample(catmull(h.bary(*q), 5), 2.)
            for r in h.runs(p, h.seen(p, .015) & (p[:, 3] > .1), .15 * h.s):
                ink.swell(r, taper(len(r), w, .5, .3, .3))

    def clench(self, ink):
        """The jaw muscles, lit by a clench (amber, as today)."""
        h = self.h
        if h.st.clench < .05:
            return
        c = tuple(x * h.st.clench for x in AMBER)
        for q in self.mass:
            p = resample(catmull(h.bary(*q), 5), 2.)
            for r in h.runs(p, h.seen(p, .02), 10):
                ink.swell(r, taper(len(r), 5, .3, .3, .5), c)

    def band(self, ink, fill=False, w=4., dots=True, small=False):
        """The Muse S: a soft band, its pod in front, the four electrodes."""
        h = self.h
        if small:
            for p in h.free(h.b_c, closed=True, bias=.03):
                ink.stroke(p, 5, BLUE)
        else:
            if h.st.top:        # from above: one line round the head
                for p in h.free(h.b_c, closed=True, bias=.2):
                    ink.stroke(p, 13, BLACK); ink.stroke(p, 7, BLUE)
            else:
                self._edges(ink, w, fill)
        if not small and not h.st.top:
            # the pod: a rounded box standing 4 mm off the band
            a = np.linspace(0, 2 * np.pi, 49)
            n = 5.
            x = .30 * np.sign(np.cos(a)) * abs(np.cos(a)) ** (2 / n); y = .80 * np.sign(np.sin(a)) * abs(np.sin(a)) ** (2 / n)
            pod = h.view_(h.head_(h.on_band(x, y, .02)))
            face = (np.stack([np.sin(x), 0 * x, np.cos(x)], 1) @ (h.cam @ h.R).T)[:, 2]
            for p in h.runs(resample(pod, 2.), np.interp(np.linspace(0, 1, len(resample(pod, 2.))), np.linspace(0, 1, len(x)), face) > .20, 8):
                ink.stroke(p, 3, BLACK if fill else BLUE)
        if dots:
            for phi, y in ((-1.95, -.1), (-.52, 0), (.52, 0), (1.95, -.1)):
                p = h.view_(h.head_(h.on_band(phi, y, .01)))
                if h.seen(p, .05)[0]:
                    r = 3.5 if small else max(5.5, .034 * h.s)
                    if fill or small:
                        ink.dot(p[0, 0], p[0, 1], r + 2.5, BLACK)
                    ink.dot(p[0, 0], p[0, 1], r)

    def _edges(self, ink, w, fill=False):
        """The two edges of the band where it faces the viewer, joined where it turns out of sight."""
        h = self.h
        ph = np.linspace(-np.pi, np.pi, 241)[:-1]
        A = [h.view_(h.head_(h.on_band(ph, y))) for y in (-1., 1.)]
        d = np.roll(A[0], -1, 0) - np.roll(A[0], 1, 0); u = A[1] - A[0]
        f = d[:, 0] * u[:, 1] - d[:, 1] * u[:, 0] < 0
        if not f.any() or f.all():
            return
        k = int(np.argmax(f & ~np.roll(f, 1)))
        f = np.roll(f, -k); n = int(np.argmin(f)) if not f.all() else len(f)
        a, b = (np.roll(x, -k, 0)[:n] for x in A)
        ring = np.concatenate([a, b[::-1], a[:1]])
        q = gauss(resample(ring, 2.), 2.5, True)
        if fill:
            ink.solid(q[:, :2], BLUE)
        for p in h.runs(q, h.seen(q, .035), 8):
            ink.stroke(p, w, BLUE)


class Ink_:
    """A. A few confident pen strokes."""
    name = 'Ink'

    def __init__(self, k):
        self.k = k

    def draw(self, ink):
        k = self.k
        k.outline(ink); k.jawline(ink); k.necks(ink); k.ears(ink); k.nose(ink); k.lips(ink, up=0)
        k.brows(ink); k.iris(ink, 'solid'); k.lids(ink); k.band(ink); k.clench(ink)


def levels(h, f, vals, clip=None):
    """Pinned level lines of a value over the head, rest pose; rows (a, b, share)."""
    out = []
    for c in vals:
        for q in h.iso(f - c + 1e-7):
            p = h.v[q[0]] * (1 - q[2][:, None]) + h.v[q[1]] * q[2][:, None]
            if clip is not None:
                ok = clip(p)
                i = np.nonzero(ok)[0]
                for s in (np.split(i, np.nonzero(np.diff(i) > 1)[0] + 1) if len(i) else []):
                    if len(s) > 4:
                        out.append(tuple(x[s] for x in q))
            elif len(p) > 4:
                out.append(q)
    return out


class Slices:
    """B. The head cut into slices, like the lines of a map."""
    name = 'Slices'

    def __init__(self, k, gap=.074, lean=.42):
        self.k, h = k, k.h
        f = h.v[:, 1] + lean * h.v[:, 2]
        ear = lambda p: ~((abs(p[:, 0]) > .70) & (p[:, 1] < .10) & (p[:, 1] > -.55) & (p[:, 2] < .62) & (p[:, 2] > -.05))
        self.l = levels(h, f, np.arange(-1.65, 2.2, gap), ear)

    def draw(self, ink):
        k, h = self.k, self.k.h
        rim = [Path(h.P[r][:, :2]) for r in k.rim]
        for c in self.l:
            p = gauss(resample(h.pinned(c), 2.), 1.)
            if h.st.top and h.wt[c[0]][0] < .8:
                continue
            v = h.seen(p, .01) & (p[:, 3] > .10)
            for r in rim:
                v &= ~r.contains_points(p[:, :2])
            for r in k.crop(h.runs(p, v, 14), low=1.5):
                ink.stroke(r, 3)
        ink.halo = 2.5
        k.outline(ink, 4); k.jawline(ink); k.ears(ink); k.brows(ink); k.iris(ink, 'solid'); k.lids(ink, 4.5, 3, 0); k.lips(ink, 5, 0, 0)
        ink.halo = 0; k.band(ink); k.clench(ink)


class Engraving:
    """C. A banknote engraving: lines swell in the light and vanish in the shade."""
    name = 'Engraving'

    def __init__(self, k, gap=.047, lean=.35):
        self.k, h = k, k.h
        v = h.v
        f = v[:, 1] + lean * v[:, 2] + .10 * v[:, 0] ** 2
        self.gap, self.lean = gap, lean
        self.l = levels(h, f, np.arange(-1.7, 2.2, gap))
        self.light = np.array([-.62, .50, .60]) / np.linalg.norm([-.62, .50, .60])

    def tone(self, p, n):
        return np.clip(n @ self.light, 0, 1)

    def hatch(self, ink, tone, lo=1.2, hi=.72, least=10):
        k, h = self.k, self.k.h
        rim = [Path(h.P[r][:, :2]) for r in k.rim]
        for c in self.l:
            a, b, t = c
            q = np.concatenate([h.pinned(c), h.N[a] * (1 - t[:, None]) + h.N[b] * t[:, None], h.hollow[a][:, None]], 1)
            q = gauss(resample(q, 2.), 1.5)
            v = h.seen(q, .01) & (q[:, 3] > .02)
            for r in rim:
                v &= ~r.contains_points(q[:, :2])
            n = q[:, 4:7]; n = n / np.linalg.norm(n, axis=1, keepdims=True)
            wt = h.wt[a][len(a) // 2]
            if h.st.top and wt < .8:
                continue
            g = np.stack([0 * q[:, 0], 1 + 0 * q[:, 0], self.lean + 0 * q[:, 0]], 1) @ (h.cam @ (np.eye(3) * (1 - wt) + h.R * wt)).T
            gt = g - (g * n).sum(1)[:, None] * n
            gl = np.linalg.norm(gt, axis=1) + 1e-6
            tau = np.cross(n, gt) / gl[:, None]
            room = np.minimum(self.gap / gl * np.abs(n[:, 2]) / (np.linalg.norm(tau[:, :2], axis=1) + 1e-3), 2.2 * self.gap) * h.s
            wd = np.minimum(tone(q, n) * (1 - .85 * q[:, 7]) * room * hi, room - 2.6)
            wd = np.convolve(np.pad(wd, 4, 'edge'), np.ones(9) / 9, 'valid') if len(wd) > 9 else wd
            v &= wd > lo
            q = np.c_[q[:, :4], wd]
            ring = a[0] == a[-1] and b[0] == b[-1]
            if ring and not v.all():           # a ring starts where it is darkest or hidden, never in the light
                j = int(np.argmin(np.where(v, wd, 0))); q = np.roll(q[:-1], -j, 0); v = np.roll(v[:-1], -j)
            for r in k.crop(h.runs(q, v, least), low=1.5):
                w = r[:, 4].copy()
                m = min(8, len(w) // 2)
                e = np.ones(len(w)); e[:m] = np.linspace(.25, 1, m); e[-m:] = np.linspace(1, .25, m)
                if ring and v.all():
                    e[:] = 1
                if w.max() >= 2.8:
                    ink.swell(r, np.maximum(w, 1.4) * e)

    def draw(self, ink):
        k = self.k
        self.hatch(ink, lambda p, n: .10 + 1.0 * self.tone(p, n) ** 1.1)
        ink.halo = 2.5
        k.outline(ink, 4, lo=.75); k.jawline(ink); k.iris(ink, 'solid'); k.brows(ink); k.lids(ink, 4.5, 3, 0); k.nose(ink, 3, wing=False); k.lips(ink, 5, 0, 0)
        ink.halo = 0; k.band(ink, fill=True); k.clench(ink)


class Topology:
    """D. The flow of the form: a sparse net along the muscles of the face."""
    name = 'Topology'

    def __init__(self, k, gap=.112):
        self.k, h = k, k.h
        from scipy.spatial import cKDTree
        seen, loops = set(), []
        for q in h.f0:
            for i in range(4):
                a, b = int(q[i]), int(q[(i + 1) % 4])
                if (min(a, b), max(a, b)) in seen:
                    continue
                l, closed = h.walk(a, b)
                if not closed:
                    l2, _ = h.walk(b, a)
                    l = l2[::-1][:-2] + l
                else:
                    l = l + [l[0]]
                for x, y in zip(l[:-1], l[1:]):
                    seen.add((min(x, y), max(x, y)))
                loops.append((l, closed))
        first = [k.ring(6947, 6946), k.ring(455, 454), h.walk(234, 227)[0][::-1] + h.walk(227, 234)[0][2:]]
        first = [first[0] + first[0][:1], h.mirror(first[0] + first[0][:1]), first[1] + first[1][:1], first[2]]
        v = h.v0
        L = lambda l: np.linalg.norm(np.diff(v[l], axis=0), axis=1).sum()
        rest = sorted((l for l, _ in loops), key=lambda l: -L(l))
        pts, tan = np.zeros((0, 3)), np.zeros((0, 3))
        eye = k.ring(6947, 6946); m = k.ring(455, 454)
        no = k.inside(eye, eye) | k.inside(h.mirror(eye), h.mirror(eye)) | k.inside(m, m)
        for x in (k.ring(322, 323), h.mirror(k.ring(322, 323))):
            no |= k.inside(x, x)
        self.l = []
        for l in first + rest:
            if L(l) < .35:
                continue
            p = v[l]
            r = resample(np.c_[p, np.arange(len(l))], .02, 3)
            t = np.gradient(r[:, :3], axis=0); t /= np.linalg.norm(t, axis=1, keepdims=True) + 1e-9
            y = r[:, 1]
            io = np.array([x in no for x in l])[np.round(r[:, 3]).astype(int)]
            ok = ~io & (h.wt[h.ids(l)][np.round(r[:, 3]).astype(int)] > .6) & ~((abs(r[:, 0]) > .69) & (r[:, 1] < .2) & (r[:, 1] > -.55) & (r[:, 2] < .6))
            if len(pts):
                near = cKDTree(pts).query_ball_point(r[:, :3], gap)
                ok &= np.array([not (len(m) and (abs(tan[m] @ t[i]) > .75).any()) for i, m in enumerate(near)])
            turn = np.zeros(len(r)); turn[4:-4] = (t[8:] * t[:-8]).sum(1) < .55
            ok &= turn < .5
            i = np.nonzero(ok)[0]
            for s in (np.split(i, np.nonzero(np.diff(i) > 1)[0] + 1) if len(i) else []):
                if len(s) * .02 < .30:
                    continue
                pts = np.concatenate([pts, r[s, :3]]); tan = np.concatenate([tan, t[s]])
                a, b = int(np.floor(r[s[0], 3])), int(np.ceil(r[s[-1], 3]))
                self.l.append(h.ids(l[a:b + 1]))

    def draw(self, ink):
        k, h = self.k, self.k.h
        for l in self.l:
            if h.st.top and h.wt[l].min() < .8:
                continue
            for r in k.crop(h.line(l, bias=.012, facing=.20, least=16), low=1.5):
                ink.stroke(r, 3)
        ink.halo = 2.5
        k.outline(ink, 4.5); k.jawline(ink); k.ears(ink); k.nose(ink); k.brows(ink); k.iris(ink, 'solid'); k.lids(ink, 4.5, 3, 0); k.lips(ink, 5, 0, 0)
        ink.halo = 0; k.band(ink); k.clench(ink)


class Lit(Engraving):
    """E. The ink head, with engraved light on one side."""
    name = 'Ink and light'

    def __init__(self, k):
        super().__init__(k, gap=.060, lean=.35)
        self.light = np.array([-.86, .30, .28]) / np.linalg.norm([-.86, .30, .28])

    def draw(self, ink):
        k = self.k
        self.hatch(ink, lambda p, n: 1.25 * smooth(.30, .98, self.tone(p, n)), lo=1.2, hi=.56, least=26)
        ink.halo = 3
        k.outline(ink); k.jawline(ink); k.ears(ink); k.nose(ink); k.lips(ink, up=0); k.necks(ink)
        k.brows(ink); k.iris(ink, 'solid'); k.lids(ink)
        ink.halo = 0; k.band(ink); k.clench(ink)


def small(k, ink):
    """70 px tall, on the Overview page: outline, ears, eyes, mouth, band; the same for every look."""
    h, st = k.h, k.h.st
    ring = h.free(np.concatenate([h.b_c, h.b_c[:1]]), bias=.2 if st.top else .06)
    if st.top:
        for p in ring:
            ink.stroke(p, 5, BLUE)
    for p in k.crop(h.contours(24, 4, .02), .80, 1.42):
        if st.top:                      # only what stands out: nose and ears
            q = (p[:, :2] - np.array(h.at[:2])) / h.s
            for r in h.runs(p, (q[:, 1] < -.80) & (abs(q[:, 0]) < .25) | (abs(q[:, 0]) > .74), 3):
                ink.stroke(r, 3)
        else:
            ink.stroke(p, 3)
    z = 1 / ink.zoom
    if not st.top:
        for e in (0, 1):
            if st.brows > .2:           # brows only when they say something
                p = h.bary(*k.brow[e][2])
                for r in h.runs(p, h.seen(p, .08) & (p[:, 3] > .2), 5):
                    a, b = r[0], r[-1]
                    ink.stroke(np.array([a - [0, z, 0, 0], (a + b) / 2 - [0, 3 * z, 0, 0], b - [0, z, 0, 0]]), 3)
            i = h.view_(h.head_(h.ec[e] + [.07 * st.gaze, -.01, h.er]))
            if h.seen(i[None], .12)[0] and h.R[2, 2] > .3:
                if st.blink > .5:
                    ink.stroke(np.array([i + [-4 * z, z, 0], i + [4 * z, z, 0]]), 3)
                else:
                    ink.dot(i[0], i[1], 3)
        p = h.P[k.mouth][[2, len(k.mouth) // 2, -3]]
        for r in h.runs(p, h.seen(p, .10), 4):
            ink.stroke(r, 3)
        if st.clench > .3:
            for q in k.mass[:2]:
                p = h.bary(*q)
                for r in h.runs(p, h.seen(p, .05), 4):
                    ink.stroke(r, 4, AMBER)
        for p in ring:
            ink.stroke(p, 7, BLACK); ink.stroke(p, 5, BLUE)
    for phi in (-1.95, -.52, .52, 1.95):
        p = h.view_(h.head_(h.on_band(phi, 0., .01)))[0]
        if h.seen(p[None], .06)[0]:
            ink.dot(p[0], p[1], 3.5)


ALL = {'A': Ink_, 'B': Slices, 'C': Engraving, 'D': Topology, 'E': Lit}
