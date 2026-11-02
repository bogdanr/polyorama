#!/usr/bin/env python3
"""Builds Controller Live's DualShock 4 mesh (Controller Live plan, CL3) from a glTF binary.

Source: "PS4 Dualshock Controller" by Jeppe Hove-Nyborg, Sketchfab
https://sketchfab.com/3d-models/b0cbb5caba6b4a6bb49c44cd27ff1aff, CC BY 4.0.
Download its GLB (the Sketchfab API or the site), then:

    python3 -I android/tools/ds4_mesh.py model.glb android/agent/src/main/assets/models/ds4.mesh

The model is turned into pad axes (x right, y up out of the face, z toward the player, 2 units
wide), each part gets its role (sticks, triggers, bumpers, D-pad arrows, the four face buttons
split out of their one mesh, touchpad, light strip, the lightbar's window on the front, the two
shells), the speaker grille and the
extension port are smoothed away ([tidy]) and it is written as:

    "DS4M" u16 version=1, u16 parts, f32 min[3], f32 step  (position = min + int16 * step)
    per part: u8 role, u16 vertices, u16 triangles, i16 xyz per vertex, u16 abc per triangle
    (welded: no two vertices of a part at the same place)

All little-endian. Roles: see ROLES (the order is the format; Ds4Mesh.kt mirrors it).
"""
import json, struct, sys
import numpy as np

ROLES = ['SHELL_TOP', 'SHELL_BOTTOM', 'STICK_L', 'STICK_R', 'L2', 'R2', 'L1', 'R1',
         'UP', 'DOWN', 'LEFT', 'RIGHT', 'TRIANGLE', 'CIRCLE', 'CROSS', 'SQUARE',
         'TOUCHPAD', 'LIGHTSTRIP', 'OTHER', 'LIGHTBAR']

CT = {5120: np.int8, 5121: np.uint8, 5122: np.int16, 5123: np.uint16, 5125: np.uint32, 5126: np.float32}
NC = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


def load(p):
    b = open(p, 'rb').read()
    magic, _, ln = struct.unpack_from('<III', b, 0)
    assert magic == 0x46546C67, 'not a GLB'
    o = 12; js = bn = None
    while o < ln:
        cl, ct = struct.unpack_from('<II', b, o); o += 8
        if ct == 0x4E4F534A: js = json.loads(b[o:o + cl])
        elif ct == 0x004E4942: bn = b[o:o + cl]
        o += cl
    return js, bn


def accessor(js, bn, i):
    a = js['accessors'][i]; bv = js['bufferViews'][a['bufferView']]
    off = bv.get('byteOffset', 0) + a.get('byteOffset', 0)
    n = NC[a['type']]; dt = np.dtype(CT[a['componentType']])
    stride = bv.get('byteStride', 0)
    if stride and stride != n * dt.itemsize:
        raw = np.frombuffer(bn, np.uint8, count=stride * a['count'], offset=off).reshape(a['count'], stride)
        return raw[:, :n * dt.itemsize].copy().view(dt).reshape(a['count'], n).astype(float)
    return np.frombuffer(bn, dt, count=a['count'] * n, offset=off).reshape(a['count'], n).astype(float)


def node_mat(n):
    if 'matrix' in n: return np.array(n['matrix'], float).reshape(4, 4).T
    T = np.eye(4); T[:3, 3] = n.get('translation', [0, 0, 0])
    x, y, z, w = n.get('rotation', [0, 0, 0, 1])
    R = np.eye(4); R[:3, :3] = [[1 - 2 * (y * y + z * z), 2 * (x * y - w * z), 2 * (x * z + w * y)],
                                [2 * (x * y + w * z), 1 - 2 * (x * x + z * z), 2 * (y * z - w * x)],
                                [2 * (x * z - w * y), 2 * (y * z + w * x), 1 - 2 * (x * x + y * y)]]
    return T @ R @ np.diag(list(n.get('scale', [1, 1, 1])) + [1])


def meshes(js, bn):
    out = []
    def walk(ni, M):
        n = js['nodes'][ni]; M = M @ node_mat(n)
        if 'mesh' in n:
            P = []; I = []; base = 0
            for p in js['meshes'][n['mesh']]['primitives']:
                v = accessor(js, bn, p['attributes']['POSITION'])
                P.append((np.c_[v, np.ones(len(v))] @ M.T)[:, :3])
                I.append(accessor(js, bn, p['indices']).astype(int).reshape(-1, 3) + base)
                base += len(v)
            out.append((np.vstack(P), np.vstack(I)))
        for c in n.get('children', []): walk(c, M)
    for r in js['scenes'][js.get('scene', 0)]['nodes']: walk(r, np.eye(4))
    return out


def weld(P, I):
    """Merges vertices at the same place (the model splits them per UV seam)."""
    key = np.round(P / (np.abs(P).max() * 1e-6 + 1e-12)).astype(np.int64)
    _, first, inv = np.unique(key, axis=0, return_index=True, return_inverse=True)
    return P[first], inv.reshape(-1)[I]


def components(I, nv):
    parent = np.arange(nv)
    def find(a):
        while parent[a] != a:
            parent[a] = parent[parent[a]]; a = parent[a]
        return a
    for a, b, c in I:
        ra, rb, rc = find(a), find(b), find(c)
        parent[rb] = ra; parent[find(rc)] = ra
    roots = np.array([find(t[0]) for t in I])
    return [I[roots == r] for r in np.unique(roots)]


def to_pad(parts):
    """Rotation and scale into pad axes from the parts' own layout."""
    cen = lambda P, I: P[np.unique(I)].mean(0)
    sticks = sorted([p for p in parts if 3000 < len(p[1]) < 4500], key=lambda p: cen(*p)[0])
    shells = sorted(parts, key=lambda p: -len(p[1]))[:2]
    L, R = cen(*sticks[0]), cen(*sticks[1])
    x = (R - L) / np.linalg.norm(R - L)
    S = shells[0][0]; Q = S - S.mean(0)
    up = np.linalg.eigh(Q.T @ Q)[1][:, 0]
    up -= x * (up @ x); up /= np.linalg.norm(up)
    if (L - S.mean(0)) @ up < 0: up = -up          # the sticks stand out of the face
    z = np.cross(x, up)
    d = (S - S.mean(0)) @ z
    if d.max() < -d.min(): z = -z; x = -x           # the grips reach toward the player
    B = np.vstack([x, up, z])
    allP = np.vstack([p[0] for p in parts])
    c = allP.mean(0)
    s = 2.0 / np.ptp((allP - c) @ x)
    return lambda P: ((P - c) @ B.T) * s


def classify(parts):
    """(role, P, I) for every part, the face-button cluster split into its four buttons."""
    out = []
    cen = lambda P, I: P[np.unique(I)].mean(0)
    shells = sorted(range(len(parts)), key=lambda i: -len(parts[i][1]))[:2]
    for i, (P, I) in enumerate(parts):
        c = cen(P, I); size = np.ptp(P[np.unique(I)], axis=0); n = len(I)
        if i in shells:
            out.append(('SHELL_TOP' if c[1] > 0 else 'SHELL_BOTTOM', P, I))
        elif 3000 < n < 4500:
            out.append(('STICK_L' if c[0] < 0 else 'STICK_R', P, I))
        elif 1200 < n < 2000 and c[2] < -0.2:
            out.append(('L2' if c[0] < 0 else 'R2', P, I))
        elif n < 350 and c[2] < -0.3 and abs(c[0]) > 0.4:
            out.append(('L1' if c[0] < 0 else 'R1', P, I))
        elif 350 <= n <= 420 and c[0] < -0.3:
            out.append(('DPAD', P, I))
        elif 2000 < n < 3000 and c[0] > 0.3:
            P2, I2 = weld(P, I)
            comps = components(I2, len(P2))
            assert len(comps) == 4, f'face buttons: {len(comps)} pieces'
            cc = [cen(P2, k) for k in comps]
            mid = np.mean(cc, 0)
            for k, cm in zip(comps, cc):
                d = cm - mid
                role = ('CIRCLE' if d[0] > 0 else 'SQUARE') if abs(d[0]) > abs(d[2]) else ('CROSS' if d[2] > 0 else 'TRIANGLE')
                out.append((role, P2, k))
        elif size[0] > 0.6 and size[2] > 0.25:
            out.append(('TOUCHPAD', P, I))
        elif size[0] > 0.6 and size[2] < 0.1:
            out.append(('LIGHTSTRIP', P, I))
        else:
            out.append(('OTHER', P, I))
    # the D-pad's four arrows by where they sit around their middle
    dp = [k for k, o in enumerate(out) if o[0] == 'DPAD']
    mid = np.mean([cen(out[k][1], out[k][2]) for k in dp], 0)
    for k in dp:
        d = cen(out[k][1], out[k][2]) - mid
        role = ('RIGHT' if d[0] > 0 else 'LEFT') if abs(d[0]) > abs(d[2]) else ('DOWN' if d[2] > 0 else 'UP')
        out[k] = (role,) + out[k][1:]
    return out


def fill_grille(P, I):
    """The grille's faces out, the hole they leave closed flat on the face's plane."""
    C = P[I].mean(1)
    cut = (C[:, 0] > -0.112) & (C[:, 0] < 0.106) & (C[:, 2] > 0.008) & (C[:, 2] < 0.107) & (C[:, 1] > 0.08)
    x, y, z = P[:, 0], P[:, 1], P[:, 2]
    ring = (x > -0.14) & (x < 0.14) & (z > -0.005) & (z < 0.12)
    ring[np.unique(I[cut])] = False
    c = np.linalg.lstsq(np.c_[np.ones(ring.sum()), x[ring], z[ring]], y[ring], rcond=None)[0]   # the face there is a plane
    # the hole's rim: edges of the cut faces that a kept face shares
    def edges(T):
        e = np.vstack([T[:, [0, 1]], T[:, [1, 2]], T[:, [2, 0]]])
        return e
    while True:
        kept = edges(I[~cut]); gone = edges(I[cut])
        keptset = {(a, b) for a, b in kept}
        rim = [(a, b) for a, b in gone if (b, a) in keptset]     # same direction as the cut face had
        nxt = dict(rim)
        if len(nxt) == len(rim): break
        # the rim touches itself at a vertex: take the faces around it too
        seen = set(); pinch = {a for a, _ in rim if a in seen or seen.add(a)}
        cut |= np.isin(I, list(pinch)).any(1)
    loop = [rim[0][0]]
    while True:
        v = nxt[loop[-1]]
        if v == loop[0]: break
        loop.append(v)
    assert len(loop) == len(rim), f'grille rim: {len(loop)} of {len(rim)} edges in one loop'
    P = P.copy()
    P[loop, 1] = c[0] + c[1] * x[loop] + c[2] * z[loop]
    return P, np.vstack([I[~cut], ears(P, loop)])


def ears(P, loop):
    """Triangles filling the loop (seen from above, x and z), wound like the loop."""
    xz = P[:, [0, 2]]
    area2 = lambda a, b, c: (xz[b, 0] - xz[a, 0]) * (xz[c, 1] - xz[a, 1]) - (xz[b, 1] - xz[a, 1]) * (xz[c, 0] - xz[a, 0])
    poly = list(loop)
    turn = np.sign(sum(area2(poly[0], poly[k], poly[k + 1]) for k in range(1, len(poly) - 1)))
    out = []
    while len(poly) > 3:
        for k in range(len(poly)):
            a, b, c = poly[k - 1], poly[k], poly[(k + 1) % len(poly)]
            if area2(a, b, c) * turn <= 1e-12: continue           # a dent, not an ear
            if any(area2(a, b, v) * turn > 0 and area2(b, c, v) * turn > 0 and area2(c, a, v) * turn > 0
                   for v in poly if v not in (a, b, c)): continue
            out.append([a, b, c]); del poly[k]; break
        else:
            raise AssertionError('grille rim: no ear left')
    out.append(poly)
    return np.array(out)


def lightbar(P, I):
    """The lightbar's window on the front (the rounded triangle under the touchpad): the faces reached
    from its middle without crossing a crease (its rim)."""
    T = P[I]
    N = np.cross(T[:, 1] - T[:, 0], T[:, 2] - T[:, 0]); N /= np.linalg.norm(N, axis=1, keepdims=True) + 1e-20
    C = T.mean(1)
    front = N[:, 2] < -0.5
    seed = np.argmin(np.where(front, np.abs(C[:, 0]) + np.abs(C[:, 1] + 0.215), 9))
    faces = {}
    for t, tri in enumerate(I):
        for k in range(3):
            faces.setdefault(tuple(sorted((tri[k], tri[(k + 1) % 3]))), []).append(t)
    nb = [[] for _ in range(len(I))]
    for fs in faces.values():
        if len(fs) == 2:
            a, b = fs
            if N[a] @ N[b] > 0.94: nb[a].append(b); nb[b].append(a)
    bar = np.zeros(len(I), bool); bar[seed] = True; todo = [seed]
    while todo:
        for b in nb[todo.pop()]:
            if not bar[b]: bar[b] = True; todo.append(b)
    lo, hi = C[bar].min(0), C[bar].max(0)
    assert 0.4 < hi[0] - lo[0] < 0.8 and hi[1] - lo[1] < 0.15, f'lightbar: {lo} {hi}'
    return bar


def tidy(parts):
    """Quieter on the wall: the speaker grille's twelve dimples are filled flush with the face, and
    the extension port under the PS button (with its slot) is replaced by a plain plug between the
    two shells. Measured on this model in pad units (Controller Live plan, CL4)."""
    out = []
    for role, P, I in parts:
        if role == 'OTHER':
            continue                                       # the port's connector
        if role == 'SHELL_BOTTOM':
            P, I = weld(P, I)
            bar = lightbar(P, I)
            out.append(('LIGHTBAR', P, I[bar]))
            I = I[~bar]
        if role == 'SHELL_TOP':
            P, I = weld(P, I)
            P, I = fill_grille(P, I)
            # the plug: from just under the top shell's lip to just inside the bottom one's
            base = len(P)
            plug = np.array([[-0.104, 0.024, 0.226], [0.104, 0.024, 0.226],
                             [-0.104, -0.029, 0.2405], [0.104, -0.029, 0.2405]])
            P = np.vstack([P, plug])
            I = np.vstack([I, [[base, base + 2, base + 1], [base + 1, base + 2, base + 3]]])
        out.append((role, *weld(P, I)))     # one vertex per place: Ds4Lines finds edges by vertex
    return out


def write(parts, path):
    allP = np.vstack([P[np.unique(I)] for _, P, I in parts])
    lo = allP.min(0); step = np.ptp(allP, axis=0).max() / 65000.0
    buf = bytearray(b'DS4M') + struct.pack('<HH', 1, len(parts)) + struct.pack('<4f', *lo, step)
    for role, P, I in parts:
        used = np.unique(I)
        remap = np.full(len(P), -1); remap[used] = np.arange(len(used))
        V = np.round((P[used] - lo) / step - 32768).astype(np.int16)
        T = remap[I].astype(np.uint16)
        assert len(used) < 65536 and len(T) < 65536
        buf += struct.pack('<BHH', ROLES.index(role), len(used), len(T)) + V.tobytes() + T.tobytes()
    open(path, 'wb').write(bytes(buf))
    return len(buf)


if __name__ == '__main__':
    js, bn = load(sys.argv[1])
    raw = meshes(js, bn)
    f = to_pad(raw)
    parts = tidy(classify([(f(P), I) for P, I in raw]))
    for role, P, I in parts:
        print(f'{role:12s} tris={len(I):6d} centre={np.round(P[np.unique(I)].mean(0), 2)}')
    roles = [r for r, _, _ in parts]
    for need in ROLES:
        if need == 'OTHER': continue   # dropped by tidy()
        assert need in roles, f'no {need}'
    print(sys.argv[2], write(parts, sys.argv[2]), 'bytes')
