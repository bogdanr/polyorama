"""The 3D head behind the variants: MakeHuman's CC0 base mesh, an average face, one subdivision, its morphs.

python -I model.py <dir with the MakeHuman files> <out.npz>
Head units: the pupils' line is y = 0, crown to chin = 2, x to the viewer's right, y up, z toward the viewer.
"""
import sys
import numpy as np
from scipy import sparse

NV = 13380  # body vertices of the base mesh; the helpers come after


def obj(path):
    v, f, g = [], {}, ''
    for l in open(path):
        p = l.split()
        if not p:
            continue
        if p[0] == 'v':
            v.append([float(x) for x in p[1:4]])
        elif p[0] == 'g':
            g = p[1]
        elif p[0] == 'f':
            f.setdefault(g, []).append([int(x.split('/')[0]) - 1 for x in p[1:]])
    return np.array(v), {k: np.array(x) for k, x in f.items() if len({len(q) for q in x}) == 1}


def target(path, n):
    d = np.zeros((n, 3))
    for l in open(path):
        p = l.split()
        if len(p) == 4 and p[0] != '#':
            d[int(p[0])] += [float(x) for x in p[1:]]
    return d


def subdivide(f, n):
    """Catmull-Clark: the matrix from n old vertices to the new ones, and the new quads."""
    e = np.sort(np.stack([f, np.roll(f, -1, 1)], -1).reshape(-1, 2), 1)
    ue, inv, cnt = np.unique(e, axis=0, return_inverse=True, return_counts=True)
    inv = inv.reshape(-1)
    nf, ne = len(f), len(ue)
    fi = np.arange(nf)
    Fp = sparse.csr_matrix((np.full(4 * nf, .25), (np.repeat(fi, 4), f.reshape(-1))), (nf, n))
    ef = sparse.csr_matrix((np.ones(4 * nf), (inv, np.repeat(fi, 4))), (ne, nf))
    mid = sparse.csr_matrix((np.full(2 * ne, .5), (np.repeat(np.arange(ne), 2), ue.reshape(-1))), (ne, n))
    inner = cnt == 2
    Ep = sparse.diags(np.where(inner, .5, 1.)) @ mid + sparse.diags(np.where(inner, .25, 0.)) @ (ef @ Fp)
    ve = sparse.csr_matrix((np.ones(2 * ne), (ue.reshape(-1), np.repeat(np.arange(ne), 2))), (n, ne))
    vf = sparse.csr_matrix((np.ones(4 * nf), (f.reshape(-1), np.repeat(fi, 4))), (n, nf))
    val = np.maximum(np.asarray(ve.sum(1)).ravel(), 1)
    vfc = np.maximum(np.asarray(vf.sum(1)).ravel(), 1)
    be = sparse.diags((~inner).astype(float))
    onb = np.asarray((ve @ be).sum(1)).ravel()
    ins = sparse.diags(1 / vfc / val) @ (vf @ Fp) + sparse.diags(2 / val / val) @ (ve @ mid) + sparse.diags((val - 3) / val)
    bnd = sparse.diags(np.full(n, .5)) + sparse.diags(.5 / np.maximum(onb, 1)) @ (ve @ be @ mid)
    Vp = sparse.diags((onb == 0).astype(float)) @ ins + sparse.diags((onb > 0).astype(float)) @ bnd
    ei = inv.reshape(nf, 4) + n
    fc = fi + n + ne
    q = np.concatenate([np.stack([f[:, k], ei[:, k], fc, ei[:, k - 1]], 1) for k in range(4)])
    return sparse.vstack([Vp, Ep, Fp]).tocsr(), q


def main(src, out):
    v, f = obj(src + '/base.obj')
    n = len(v)
    d = np.zeros((n, 3))
    for e in ('african', 'asian', 'caucasian'):
        for g in ('female', 'male'):
            d += target(f'{src}/{e}-{g}-young.target', n) / 6
    v = v + d + .22 * target(src + '/mouth-corner-puller.target', n)      # the corners of the mouth a touch up: calm, not stern
    units = ['eye-left-closure', 'eye-right-closure', 'eye-left-opened-up', 'eye-right-opened-up', 'mouth-compression', 'mouth-retraction', 'mouth-corner-puller',
             'eyebrows-left-up', 'eyebrows-right-up', 'eyebrows-left-inner-up', 'eyebrows-right-inner-up',
             'eyebrows-left-extern-up', 'eyebrows-right-extern-up']
    m = {u: target(f'{src}/{u}.target', n) for u in units}
    eyes = [f['helper-r-eye'], f['helper-l-eye']]
    ec = np.array([v[np.unique(q)].mean(0) for q in eyes])
    er = np.array([np.linalg.norm(v[np.unique(q)] - c, axis=1).mean() for q, c in zip(eyes, ec)])
    body = f['body']
    crown = v[:NV, 1].max()
    front = v[(abs(v[:, 0]) < .02) & (np.arange(n) < NV)]
    print('crown', crown, 'eyes', ec, er)
    prof = front[(front[:, 1] > ec[0, 1] - 1.6) & (front[:, 2] > ec[0, 2] - .2)]
    print(np.round(prof[np.argsort(-prof[:, 1])], 2)[::3])
    np.savez(out + '.raw.npz', v=v, body=body, ec=ec, er=er, **m)


if __name__ == '__main__':
    main(*sys.argv[1:])
