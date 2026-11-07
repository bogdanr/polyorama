#!/usr/bin/env python3
"""Packs a skinned, animated glTF creature for the entity's drawn gods (plan entity-v1, E5b).

    python3 -I pack_model.py <scene.gltf> <out.pack> [--fps 30] [--orbs <node name regex>] [--tex 2048] [--normal-tex 1024] [--credit <text>]
    python3 -I pack_model.py --v1 <scene.gltf> <out.pack> [--fps 30] [--emissive <png>] [--threshold 0.15]   (the firefly squid)

The projector skins on the CPU (a creature of ~1000 vertices costs nothing there), so the pack holds:
- the mesh at rest: positions, normals, uvs, 4 joints + 4 weights per vertex, triangles;
- the skin matrices (joint's world transform x inverse bind) of every joint, sampled at --fps over
  the first animation, so the app only interpolates between two frames (any playback speed);
- photophores: every light organ of the emissive texture, found as connected bright blobs, each
  pinned to the triangle(s) whose UVs contain it (mirrored UV halves give a light on both sides), as
  triangle + barycentric coordinates + colour + size. The app draws each as its own crisp point and
  flashes them one by one (a texture would blur at wall size and could not flash per organ).

Format (little endian): b"PGOD", u32 version 1, u32 header length, header JSON (counts, fps, bounds,
credit), then float32/uint16/uint8 arrays in the header's order, each 4-byte aligned.
numpy + PIL only (no Blender). Reads only the given files; writes only <out.pack>.
"""
import json, math, struct, sys, os
import numpy as np
from PIL import Image

COMP = {5120: np.int8, 5121: np.uint8, 5122: np.int16, 5123: np.uint16, 5125: np.uint32, 5126: np.float32}
NCOMP = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


def load(path):
    g = json.load(open(path))
    base = os.path.dirname(path)
    bufs = [open(os.path.join(base, b['uri']), 'rb').read() for b in g['buffers']]

    def acc(i):
        a = g['accessors'][i]
        v = g['bufferViews'][a['bufferView']]
        dt = COMP[a['componentType']]; n = NCOMP[a['type']]
        off = v.get('byteOffset', 0) + a.get('byteOffset', 0)
        stride = v.get('byteStride', 0)
        item = np.dtype(dt).itemsize * n
        raw = bufs[v['buffer']]
        if stride and stride != item:
            out = np.empty((a['count'], n), dt)
            for k in range(a['count']):
                out[k] = np.frombuffer(raw, dt, n, off + k * stride)
        else:
            out = np.frombuffer(raw, dt, a['count'] * n, off).reshape(a['count'], n).copy()
        if a.get('normalized'):
            out = out.astype(np.float32) / np.iinfo(dt).max
        return out
    return g, acc, base


def quat_mat(q):
    x, y, z, w = q
    return np.array([[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
                     [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
                     [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])


def trs(t, r, s):
    m = np.eye(4)
    m[:3, :3] = quat_mat(r) * np.asarray(s)[None, :]
    m[:3, 3] = t
    return m


def slerp(a, b, f):
    d = float(np.dot(a, b))
    if d < 0: b = -b; d = -d
    if d > 0.9995:
        q = a + (b - a) * f
    else:
        th = math.acos(d); s = math.sin(th)
        q = a * math.sin((1 - f) * th) / s + b * math.sin(f * th) / s
    return q / np.linalg.norm(q)


def main_v1(args):
    src, out = args[0], args[1]
    fps = float(args[args.index('--fps') + 1]) if '--fps' in args else 30.0
    thr = float(args[args.index('--threshold') + 1]) if '--threshold' in args else 0.15
    g, acc, base = load(src)
    nodes = g['nodes']
    parent = {}
    for i, n in enumerate(nodes):
        for c in n.get('children', []): parent[c] = i

    # the skinned mesh (one primitive)
    mi = next(i for i, n in enumerate(nodes) if 'mesh' in n and 'skin' in n)
    prim = g['meshes'][nodes[mi]['mesh']]['primitives'][0]
    at = prim['attributes']
    pos = acc(at['POSITION']).astype(np.float32); nrm = acc(at['NORMAL']).astype(np.float32)
    uv = acc(at['TEXCOORD_0']).astype(np.float32)
    jnt = acc(at['JOINTS_0']).astype(np.int32); wgt = acc(at['WEIGHTS_0']).astype(np.float32)
    wgt /= np.maximum(wgt.sum(1, keepdims=True), 1e-9)
    tri = acc(prim['indices']).reshape(-1, 3).astype(np.int32)
    skin = g['skins'][nodes[mi]['skin']]
    joints = skin['joints']
    ibm = acc(skin['inverseBindMatrices']).reshape(-1, 4, 4).transpose(0, 2, 1)   # column-major in glTF

    # animation channels: node -> path -> (times, values, interpolation)
    anim = g['animations'][0]
    ch = {}
    for c in anim['channels']:
        smp = anim['samplers'][c['sampler']]
        ch.setdefault(c['target']['node'], {})[c['target']['path']] = (acc(smp['input'])[:, 0], acc(smp['output']), smp.get('interpolation', 'LINEAR'))
    t_end = max(float(v[0][-1]) for d in ch.values() for v in d.values())

    def sample(times, vals, interp, t, is_rot):
        if t <= times[0]: return vals[0]
        if t >= times[-1]: return vals[-1]
        k = int(np.searchsorted(times, t) - 1)
        if interp == 'STEP': return vals[k]
        f = (t - times[k]) / max(times[k + 1] - times[k], 1e-9)
        return slerp(vals[k], vals[k + 1], f) if is_rot else vals[k] + (vals[k + 1] - vals[k]) * f

    def local(i, t):
        n = nodes[i]
        if 'matrix' in n and i not in ch:
            return np.array(n['matrix'], float).reshape(4, 4).T
        tt = np.array(n.get('translation', [0, 0, 0]), float)
        rr = np.array(n.get('rotation', [0, 0, 0, 1]), float)
        ss = np.array(n.get('scale', [1, 1, 1]), float)
        c = ch.get(i, {})
        if 'translation' in c: tt = sample(*c['translation'], t, False)
        if 'rotation' in c: rr = sample(*c['rotation'], t, True)
        if 'scale' in c: ss = sample(*c['scale'], t, False)
        return trs(tt, rr, ss)

    def world(i, t, memo):
        if i in memo: return memo[i]
        m = local(i, t)
        if i in parent: m = world(parent[i], t, memo) @ m
        memo[i] = m
        return m

    frames = max(2, int(round(t_end * fps)))
    mats = np.zeros((frames, len(joints), 3, 4), np.float32)
    for f in range(frames):
        t = f / fps
        memo = {}
        for j, ji in enumerate(joints):
            mats[f, j] = (world(ji, t, memo) @ ibm[j])[:3, :]

    # the rest pose as the first frame's skinned positions (to measure the creature)
    def skinned(f):
        m = mats[f]
        p4 = np.concatenate([pos, np.ones((len(pos), 1), np.float32)], 1)
        acc_ = np.zeros_like(pos)
        for k in range(4):
            acc_ += wgt[:, k:k + 1] * np.einsum('nij,nj->ni', m[jnt[:, k]], p4)
        return acc_
    p0 = skinned(0)
    lo, hi = p0.min(0), p0.max(0)

    # photophores: bright blobs of the emissive texture, pinned to their triangles
    lights = np.zeros((0, 8), np.float32)   # tri, b0, b1, b2, r, g, b, size(px of the texture)
    emi = None
    if '--emissive' in args:
        emi = args[args.index('--emissive') + 1]
    else:
        mat = g['materials'][prim.get('material', 0)]
        if 'emissiveTexture' in mat:
            emi = os.path.join(base, g['images'][g['textures'][mat['emissiveTexture']['index']]['source']]['uri'])
    if emi:
        im = np.asarray(Image.open(emi).convert('RGB')).astype(np.float32) / 255
        H, W, _ = im.shape
        lum = im.max(2)
        mask = lum > thr
        lab = -np.ones(mask.shape, np.int32)
        ys, xs = np.nonzero(mask)
        blobs = []
        for y0, x0 in zip(ys, xs):
            if lab[y0, x0] >= 0: continue
            stack = [(y0, x0)]; lab[y0, x0] = len(blobs); pix = []
            while stack:
                y, x = stack.pop(); pix.append((y, x))
                for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    yy, xx = y + dy, x + dx
                    if 0 <= yy < H and 0 <= xx < W and mask[yy, xx] and lab[yy, xx] < 0:
                        lab[yy, xx] = len(blobs); stack.append((yy, xx))
            blobs.append(np.array(pix))
        pts = []   # (u, v, r, g, b, size)
        for b in blobs:
            wts = lum[b[:, 0], b[:, 1]]
            col = im[b[:, 0], b[:, 1]][np.argmax(wts)]
            c = (b * wts[:, None]).sum(0) / wts.sum()
            ext = b.max(0) - b.min(0)
            if max(ext) > 14:
                # an elongated organ (a streak): lights along its length, one every 6 px
                d = b - c; cov = d.T @ (d * wts[:, None]) / wts.sum()
                w_, v_ = np.linalg.eigh(cov); ax = v_[:, -1]
                proj = d @ ax
                for s in np.arange(proj.min(), proj.max() + 1e-3, 6.0):
                    q = c + ax * s
                    pts.append(((q[1] + 0.5) / W, (q[0] + 0.5) / H, *col, 2.5))
            else:
                pts.append(((c[1] + 0.5) / W, (c[0] + 0.5) / H, *col, math.sqrt(len(b) / math.pi)))
        pts = np.array(pts, np.float32)
        # glTF uv: v down from the top of the image (as the image rows)
        tu = uv[tri]                               # (T, 3, 2)
        a, b_, c_ = tu[:, 0], tu[:, 1], tu[:, 2]
        v0 = b_ - a; v1 = c_ - a
        den = v0[:, 0] * v1[:, 1] - v1[:, 0] * v0[:, 1]
        good = np.abs(den) > 1e-12
        rows = []
        for p in pts:
            v2 = p[None, :2] - a
            l1 = (v2[:, 0] * v1[:, 1] - v1[:, 0] * v2[:, 1]) / np.where(good, den, 1)
            l2 = (v0[:, 0] * v2[:, 1] - v2[:, 0] * v0[:, 1]) / np.where(good, den, 1)
            l0 = 1 - l1 - l2
            inside = good & (l0 >= -1e-4) & (l1 >= -1e-4) & (l2 >= -1e-4)
            for t_ in np.nonzero(inside)[0]:
                rows.append([t_, l0[t_], l1[t_], l2[t_], p[2], p[3], p[4], p[5]])
        lights = np.array(rows, np.float32) if rows else lights

    header = {
        'version': 1, 'fps': fps, 'frames': frames, 'duration': t_end,
        'vertices': int(len(pos)), 'triangles': int(len(tri)), 'joints': len(joints), 'lights': int(len(lights)),
        'bounds': [lo.tolist(), hi.tolist()],
        'arrays': ['pos f32x3', 'nrm f32x3', 'uv f32x2', 'joints u8x4', 'weights f32x4', 'tri u16x3', 'skin f32x12xJxF', 'lights f32x8'],
        'credit': g.get('asset', {}).get('extras', {}).get('title', ''),
    }
    blob = [pos, nrm, uv, jnt.astype(np.uint8), wgt.astype(np.float32), tri.astype(np.uint16), mats.reshape(-1, 12), lights]
    hj = json.dumps(header).encode()
    hj += b' ' * ((4 - len(hj) % 4) % 4)
    with open(out, 'wb') as f:
        f.write(b'PGOD' + struct.pack('<II', 1, len(hj)) + hj)
        for a in blob:
            bts = np.ascontiguousarray(a).tobytes()
            f.write(bts + b'\0' * ((4 - len(bts) % 4) % 4))
    print(json.dumps({k: header[k] for k in ('frames', 'duration', 'vertices', 'triangles', 'joints', 'lights', 'bounds')}))


# ---- v2: a rig the app poses itself -------------------------------------------------------------
# The app evaluates the skeleton every frame (it blends cycles, holds a standing pose, turns a head
# toward a person), so v2 keeps the node hierarchy and its animation as local TRS tracks, and the
# GPU skins (no per-vertex work on the CPU). Several mesh parts in one vertex array (`part` per
# vertex: the shader can light one part, e.g. eyes), rigid meshes as one-node bones, chosen small
# meshes as orbs (lights drawn as crisp points), the textures embedded.
#
# Layout after the header (each array 4-byte aligned), counts in the header:
#   pos f32x3 V, nrm f32x3 V, tan f32x4 V (zero without tangents), uv f32x2 V, jnt u16x4 V,
#   wgt f32x4 V, part u8 V, tri (u16 or u32 by 'index32') x3 T,
#   parent i32 N (-1 = root; parents come first), rest f32x10 N (t xyz, q xyzw, s xyz),
#   bone_node i32 J, ibm f32x12 J (3x4 row major),
#   track u8 N (bit 0 t, 1 r, 2 s animated), frames f32 F x (sum of animated components, node order),
#   orbs f32x8 O (node, centre xyz in the node, radius, r g b), then each texture's bytes.

def mat_trs(m):
    t = m[:3, 3].copy()
    a = m[:3, :3].copy()
    s = np.linalg.norm(a, axis=0)
    if np.linalg.det(a) < 0: s[0] = -s[0]
    r = a / s[None, :]
    return t, mat_quat(r), s


def mat_quat(r):
    tr = r[0, 0] + r[1, 1] + r[2, 2]
    if tr > 0:
        S = math.sqrt(tr + 1.0) * 2; w = 0.25 * S
        x = (r[2, 1] - r[1, 2]) / S; y = (r[0, 2] - r[2, 0]) / S; z = (r[1, 0] - r[0, 1]) / S
    elif r[0, 0] > r[1, 1] and r[0, 0] > r[2, 2]:
        S = math.sqrt(1.0 + r[0, 0] - r[1, 1] - r[2, 2]) * 2; w = (r[2, 1] - r[1, 2]) / S
        x = 0.25 * S; y = (r[0, 1] + r[1, 0]) / S; z = (r[0, 2] + r[2, 0]) / S
    elif r[1, 1] > r[2, 2]:
        S = math.sqrt(1.0 + r[1, 1] - r[0, 0] - r[2, 2]) * 2; w = (r[0, 2] - r[2, 0]) / S
        x = (r[0, 1] + r[1, 0]) / S; y = 0.25 * S; z = (r[1, 2] + r[2, 1]) / S
    else:
        S = math.sqrt(1.0 + r[2, 2] - r[0, 0] - r[1, 1]) * 2; w = (r[1, 0] - r[0, 1]) / S
        x = (r[0, 2] + r[2, 0]) / S; y = (r[1, 2] + r[2, 1]) / S; z = 0.25 * S
    q = np.array([x, y, z, w]); return q / np.linalg.norm(q)


def main_v2(args):
    import re, io
    src, out = args[0], args[1]
    opt = lambda k, d: args[args.index(k) + 1] if k in args else d
    fps = float(opt('--fps', '30'))
    orb_re = re.compile(opt('--orbs', '^$'))
    tex_max = int(opt('--tex', '2048')); nrm_max = int(opt('--normal-tex', '1024'))
    credit = opt('--credit', '')
    g, acc, base = load(src)
    nodes = g['nodes']
    parent = {}
    for i, n in enumerate(nodes):
        for c in n.get('children', []): parent[c] = i

    def rest(i):
        n = nodes[i]
        if 'matrix' in n:
            return mat_trs(np.array(n['matrix'], float).reshape(4, 4).T)
        return (np.array(n.get('translation', [0, 0, 0]), float), np.array(n.get('rotation', [0, 0, 0, 1]), float),
                np.array(n.get('scale', [1, 1, 1]), float))

    # ---- meshes in scene order
    order = []
    def walk(i):
        order.append(i)
        for c in nodes[i].get('children', []): walk(c)
    for r in g['scenes'][g.get('scene', 0)]['nodes']: walk(r)
    bones = []          # (node, ibm 4x4)
    bone_ix = {}
    def bone(node, ibm):
        k = (node, ibm.round(6).tobytes())
        if k not in bone_ix: bone_ix[k] = len(bones); bones.append((node, ibm))
        return bone_ix[k]
    P, N_, TG, UV, J, W, PART, TRI = [], [], [], [], [], [], [], []
    orbs = []; parts = []; textures = {}; unlit = False
    nv = 0
    for i in order:
        n = nodes[i]
        if 'mesh' not in n: continue
        for prim in g['meshes'][n['mesh']]['primitives']:
            if prim.get('mode', 4) != 4: continue
            at = prim['attributes']
            pos = acc(at['POSITION']).astype(np.float64)
            mat = g['materials'][prim['material']] if 'material' in prim else {}
            if orb_re.search(n.get('name', '')):
                lo, hi = pos.min(0), pos.max(0)
                col = mat.get('emissiveFactor') or mat.get('pbrMetallicRoughness', {}).get('baseColorFactor', [1, 1, 1])[:3]
                orbs.append([i, *((lo + hi) / 2), float((hi - lo).max() / 2), *col[:3]])
                continue
            pb = mat.get('pbrMetallicRoughness', {})
            if 'baseColorTexture' in pb: textures.setdefault('base', pb['baseColorTexture']['index'])
            if 'normalTexture' in mat: textures.setdefault('normal', mat['normalTexture']['index'])
            unlit = unlit or 'KHR_materials_unlit' in mat.get('extensions', {})
            nrm = acc(at['NORMAL']).astype(np.float64) if 'NORMAL' in at else np.zeros_like(pos)
            tan = acc(at['TANGENT']).astype(np.float64) if 'TANGENT' in at else np.zeros((len(pos), 4))
            uv = acc(at['TEXCOORD_0']).astype(np.float64) if 'TEXCOORD_0' in at else np.zeros((len(pos), 2))
            if 'skin' in n and 'JOINTS_0' in at:
                sk = g['skins'][n['skin']]
                ibm = acc(sk['inverseBindMatrices']).reshape(-1, 4, 4).transpose(0, 2, 1)
                remap = np.array([bone(jn, ibm[k].astype(np.float64)) for k, jn in enumerate(sk['joints'])])
                jj = remap[acc(at['JOINTS_0']).astype(np.int64)]
                ww = acc(at['WEIGHTS_0']).astype(np.float64)
                ww /= np.maximum(ww.sum(1, keepdims=True), 1e-9)
            else:
                b = bone(i, np.eye(4))
                jj = np.full((len(pos), 4), b); ww = np.zeros((len(pos), 4)); ww[:, 0] = 1
            tri = acc(prim['indices']).reshape(-1, 3).astype(np.int64) if 'indices' in prim else np.arange(len(pos)).reshape(-1, 3)
            P.append(pos); N_.append(nrm); TG.append(tan); UV.append(uv); J.append(jj); W.append(ww)
            PART.append(np.full(len(pos), len(parts))); TRI.append(tri + nv)
            parts.append(g['meshes'][n['mesh']].get('name') or n.get('name', str(i))); nv += len(pos)
    pos = np.concatenate(P); nrm = np.concatenate(N_); tan = np.concatenate(TG); uv = np.concatenate(UV)
    jnt = np.concatenate(J); wgt = np.concatenate(W); part = np.concatenate(PART); tri = np.concatenate(TRI)
    assert len(parts) <= 255 and len(bones) < 65535

    # ---- the nodes the bones and orbs need, parents first
    need = set()
    for nd in [b[0] for b in bones] + [int(o[0]) for o in orbs]:
        while True:
            need.add(nd)
            if nd not in parent: break
            nd = parent[nd]
    keep = [i for i in order if i in need]
    nix = {o: k for k, o in enumerate(keep)}
    par = np.array([nix[parent[i]] if i in parent else -1 for i in keep], np.int32)

    # ---- animation: local TRS sampled at fps; constant components fold into the rest pose
    anim = g['animations'][0] if g.get('animations') else None
    ch = {}
    t_end = 0.0
    if anim:
        for c in anim['channels']:
            smp = anim['samplers'][c['sampler']]
            ch.setdefault(c['target']['node'], {})[c['target']['path']] = (acc(smp['input'])[:, 0].astype(np.float64), acc(smp['output']).astype(np.float64), smp.get('interpolation', 'LINEAR'))
        t_end = max(float(v[0][-1]) for d in ch.values() for v in d.values())
    frames = max(1, int(round(t_end * fps)))

    def sample(times, vals, interp, t, is_rot):
        if interp == 'CUBICSPLINE': vals = vals[1::3]
        if t <= times[0]: return vals[0]
        if t >= times[-1]: return vals[-1]
        k = int(np.searchsorted(times, t) - 1)
        if interp == 'STEP': return vals[k]
        f = (t - times[k]) / max(times[k + 1] - times[k], 1e-9)
        return slerp(vals[k], vals[k + 1], f) if is_rot else vals[k] + (vals[k + 1] - vals[k]) * f

    restA = np.zeros((len(keep), 10)); track = np.zeros(len(keep), np.uint8); cols = []
    for k, i in enumerate(keep):
        t0, r0, s0 = rest(i)
        seq = {}
        for bit, path, dim in ((1, 'translation', 3), (2, 'rotation', 4), (4, 'scale', 3)):
            if i in ch and path in ch[i]:
                v = np.array([sample(*ch[i][path], f / fps, path == 'rotation') for f in range(frames)])
                if path == 'rotation':
                    for f in range(1, frames):
                        if np.dot(v[f], v[f - 1]) < 0: v[f] = -v[f]
                if np.ptp(v, 0).max() > (1e-5 if path == 'rotation' else 1e-6 * max(1.0, np.abs(v).max())):
                    seq[bit] = v
                else:
                    if path == 'translation': t0 = v[0]
                    elif path == 'rotation': r0 = v[0]
                    else: s0 = v[0]
        restA[k] = [*t0, *r0, *s0]
        for bit in (1, 2, 4):
            if bit in seq: track[k] |= bit; cols.append(seq[bit])
    frame_data = np.concatenate(cols, 1) if cols else np.zeros((frames, 0))

    # ---- bounds: frame 0 skinned (the same math as the app)
    def qm(q): return quat_mat(q)
    world = np.zeros((len(keep), 4, 4))
    for k in range(len(keep)):
        m = np.eye(4); m[:3, :3] = qm(restA[k, 3:7]) * restA[k, 7:10][None, :]; m[:3, 3] = restA[k, :3]
        world[k] = world[par[k]] @ m if par[k] >= 0 else m
    pal = np.array([world[nix[b[0]]] @ b[1] for b in bones])
    p4 = np.concatenate([pos, np.ones((len(pos), 1))], 1)
    sk = np.zeros((len(pos), 3))
    for c in range(4): sk += wgt[:, c:c + 1] * np.einsum('nij,nj->ni', pal[jnt[:, c]][:, :3, :], p4)
    lo, hi = sk.min(0), sk.max(0)

    # ---- textures, scaled to fit
    texs = []
    for kind in ('base', 'normal'):
        if kind not in textures: continue
        img = g['images'][g['textures'][textures[kind]]['source']]
        im = Image.open(os.path.join(base, img['uri']))
        lim = tex_max if kind == 'base' else nrm_max
        if max(im.size) > lim: im = im.resize((lim, lim * im.size[1] // im.size[0]), Image.LANCZOS)
        b = io.BytesIO()
        if kind == 'base': im.convert('RGB').save(b, 'JPEG', quality=92)
        else: im.convert('RGB').save(b, 'PNG', optimize=True)
        texs.append({'kind': kind, 'w': im.size[0], 'h': im.size[1], 'bytes': len(b.getvalue()), 'format': 'jpeg' if kind == 'base' else 'png', 'data': b.getvalue()})

    index32 = len(pos) > 65535
    header = {
        'version': 2, 'fps': fps, 'frames': frames, 'duration': t_end,
        'vertices': int(len(pos)), 'triangles': int(len(tri)), 'nodes': len(keep), 'bones': len(bones),
        'channels': int(frame_data.shape[1]), 'orbs': len(orbs), 'index32': index32, 'unlit': unlit,
        'bounds': [lo.tolist(), hi.tolist()], 'parts': parts,
        'node_names': [nodes[i].get('name', '') for i in keep],
        'textures': [{k: v for k, v in t.items() if k != 'data'} for t in texs],
        'credit': credit,
    }
    ibm34 = np.array([b[1][:3, :] for b in bones]).reshape(-1, 12)
    blob = [pos.astype(np.float32), nrm.astype(np.float32), tan.astype(np.float32), uv.astype(np.float32),
            jnt.astype(np.uint16), wgt.astype(np.float32), part.astype(np.uint8),
            tri.astype(np.uint32 if index32 else np.uint16),
            par.astype(np.int32), restA.astype(np.float32),
            np.array([nix[b[0]] for b in bones], np.int32), ibm34.astype(np.float32),
            track, frame_data.astype(np.float32),
            np.array([[nix[int(o[0])], *o[1:]] for o in orbs], np.float32).reshape(-1, 8)]
    hj = json.dumps(header, ensure_ascii=False).encode()
    hj += b' ' * ((4 - len(hj) % 4) % 4)
    with open(out, 'wb') as f:
        f.write(b'PGOD' + struct.pack('<II', 2, len(hj)) + hj)
        for a in blob + [t['data'] for t in texs]:
            bts = a if isinstance(a, bytes) else np.ascontiguousarray(a).tobytes()
            f.write(bts + b'\0' * ((4 - len(bts) % 4) % 4))
    print(json.dumps({k: header[k] for k in ('frames', 'duration', 'vertices', 'triangles', 'nodes', 'bones', 'channels', 'orbs', 'index32', 'unlit', 'bounds')}),
          os.path.getsize(out), 'bytes')


if __name__ == '__main__':
    a = sys.argv[1:]
    if '--v1' in a:
        a.remove('--v1'); main_v1(a)
    else:
        main_v2(a)
