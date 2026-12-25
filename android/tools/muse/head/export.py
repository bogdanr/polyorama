"""Packs the chosen head (A, Ink) for the app: core/src/main/resources/muse/head.bin, read by MuseHead.kt.

python -I export.py <work dir> <head.bin>
Little endian. 'MHD1'; vertices, mesh quads, ball + band triangles, hiding quads, band start, lines (i32); eye centres, eye radius (7 f32);
positions i16 / 10000, normals i16 / 32000, turn weight u8, quiet flags u8; quads, triangles, the coarser quads that only hide (u16); four morphs
(blink, brows, lips, jaw): count i32, ids u16, moves i16 / 10000; lines: ids count u16, ids u16, in the order of `L`.
"""
import os
import struct
import sys
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from headkit import REST, Head
from variants import Kit


def main(work, out):
    h = Head(work); k = Kit(h)
    v, nr = h.v + REST * h.m_blink, h.n_rest
    keep = (v[:, 1] > -1.85) & (abs(v[:, 0]) < 1.15)
    q = h.q[keep[h.q].all(1)]
    ids = np.unique(q); at = np.full(len(v), -1); at[ids] = np.arange(len(ids))
    P, N, W = [v[ids]], [nr[ids]], [h.wt[ids]]
    hide = at[h.remap[h.f0]]; hide = hide[(hide >= 0).all(1)]     # the mesh before its subdivision
    M = [[(1 - REST) * h.m_blink[ids]], [1.15 * h.m_brow[ids]], [.9 * h.m_lips[ids]], [h.m_mass[ids]]]
    flag = h.quiet[ids] * 1 + h.quiet_front[ids] * 2
    n = len(ids); tris = []

    def add(p, nn, w=None, m=None):
        nonlocal n
        p = np.atleast_2d(p); a = n; n += len(p)
        P.append(p); N.append(np.broadcast_to(nn, p.shape)); W.append(np.ones(len(p)) if w is None else w)
        for i in range(4):
            M[i].append(np.zeros_like(p) if m is None else m[i])
        return np.arange(a, n)
    # eyeballs: only to hide what is behind them; they sink behind shut lids
    for c in h.ec:
        b, t = h._ball(c - [0, 0, .012], h.er)
        i = add(b, (b - c) / h.er, m=[np.tile([0, 0, -.05], (len(b), 1))] + [0 * b] * 3)
        tris.append(t + i[0])
    band0 = n
    phi = h.b_phi; bn = np.stack([np.sin(phi), 0 * phi, np.cos(phi)], 1)
    i = add(h.bv, np.tile(bn, (5, 1))); tris.append(h.bt + i[0])
    rows = i.reshape(5, -1)
    tris = np.concatenate(tris)

    def pin(ti, w):
        """Points inside triangles, as vertices of their own."""
        t = h.tri[ti]
        mix = lambda x: (x[t] * w[:, :, None]).sum(1)
        return add(mix(v), mix(nr), (h.wt[t] * w).sum(1), [mix((1 - REST) * h.m_blink), mix(1.15 * h.m_brow), mix(.9 * h.m_lips), mix(h.m_mass)])
    a, b, t = (x[::3] for x in k.jaw); t = t[:, None]
    mix = lambda x: x[a] * (1 - t) + x[b] * t
    jaw = add(mix(v), mix(nr), mix(h.wt[:, None])[:, 0], [mix((1 - REST) * h.m_blink), mix(1.15 * h.m_brow), mix(.9 * h.m_lips), mix(h.m_mass)])
    x = np.linspace(0, 2 * np.pi, 49)[:-1]; e = 2 / 5
    px = .30 * np.sign(np.cos(x)) * abs(np.cos(x)) ** e; py = .80 * np.sign(np.sin(x)) * abs(np.sin(x)) ** e
    ap = lambda p: np.stack([np.sin(p), 0 * p, np.cos(p)], 1)
    ep = np.array([-1.95, -.52, .52, 1.95])
    m = lambda l: at[l]
    L = [m(x) for x in (*k.rim, *k.upper, *k.lower, *k.fold, *k.base, *k.wing, *k.helix, *k.anti, *k.tragus, k.mouth, k.lip_lo)]
    L += [pin(*x) for b in k.brow for x in b] + [jaw] + [pin(*x) for x in k.neck] + [pin(*x) for x in k.mass]
    L += [rows[0], rows[4], rows[2], add(h.on_band(px, py, .02), ap(px)), add(h.on_band(ep, np.array([-.1, 0, 0, -.1]), .01), ap(ep))]
    assert min(l.min() for l in L) >= 0 and n < 32768
    P, N, W = np.concatenate(P), np.concatenate(N), np.concatenate(W)
    N = N / np.linalg.norm(N, axis=1, keepdims=True)
    F = np.zeros(n, np.uint8); F[:len(flag)] = flag
    with open(out, 'wb') as f:
        f.write(b'MHD1' + struct.pack('<6i7f', n, len(q), len(tris), len(hide), band0, len(L), *h.ec.ravel(), h.er))
        f.write(np.round(P * 10000).astype('<i2').tobytes() + np.round(N * 32000).astype('<i2').tobytes())
        f.write(np.round(W * 255).astype('u1').tobytes() + F.tobytes() + at[q].astype('<u2').tobytes() + tris.astype('<u2').tobytes() + hide.astype('<u2').tobytes())
        for d in M:
            d = np.concatenate(d); i = np.nonzero(np.linalg.norm(d, axis=1) > 4e-4)[0]
            f.write(struct.pack('<i', len(i)) + i.astype('<u2').tobytes() + np.round(d[i] * 10000).astype('<i2').tobytes())
        for l in L:
            f.write(struct.pack('<H', len(l)) + l.astype('<u2').tobytes())
    print(n, 'vertices', len(q), 'quads', len(L), 'lines', os.path.getsize(out) // 1024, 'KB')


if __name__ == '__main__':
    main(*sys.argv[1:])
