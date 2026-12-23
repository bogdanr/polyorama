#!/usr/bin/env python3
"""Time machine: turn a downloaded glTF creature into a baked vertex animation the walls can play (mesh.tma).

In Blender (recipe and credits in creatures.json next to this file):
    blender -b --factory-startup --threads 4 -P creature_bake.py -- inspect MODEL_DIR
    blender -b --factory-startup --threads 4 -P creature_bake.py -- bake ID MODELS_DIR OUT_DIR
In plain Python (numpy + cv2), reads the result back and draws a contact sheet:
    python -I creature_bake.py check OUT_DIR/ID PREVIEW.png

Result: head to +X, up +Y, feet at y=0, metres, in place (the stride is recorded). Format of mesh.tma: see write_tma().
"""
import gzip
import json
import math
import os
import struct
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
FPS = 30


# ---------------------------------------------------------------- file format

def oct_encode(n):
    n = n / np.maximum(np.abs(n).sum(-1, keepdims=True), 1e-9)
    x, y, z = n[..., 0], n[..., 1], n[..., 2]
    sx, sy = np.where(x >= 0, 1.0, -1.0), np.where(y >= 0, 1.0, -1.0)
    ox = np.where(z < 0, (1 - np.abs(y)) * sx, x)
    oy = np.where(z < 0, (1 - np.abs(x)) * sy, y)
    return np.clip(np.rint(np.stack([ox, oy], -1) * 127), -127, 127).astype(np.int8)


def oct_decode(o):
    o = o.astype(np.float32) / 127.0
    x, y = o[..., 0], o[..., 1]
    z = 1 - np.abs(x) - np.abs(y)
    t = np.maximum(-z, 0)
    n = np.stack([x - np.where(x >= 0, t, -t), y - np.where(y >= 0, t, -t), z], -1)
    return n / np.maximum(np.linalg.norm(n, axis=-1, keepdims=True), 1e-9)


def write_tma(path, idx, uv, clips):
    """clips: list of (name, seconds, stride, pos[F,V,3], nrm[F,V,3]); uv with v=0 at the top row of the image."""
    nv = len(uv)
    assert nv <= 65535
    lo = np.min([c[3].min((0, 1)) for c in clips], 0).astype(np.float32)
    hi = np.max([c[3].max((0, 1)) for c in clips], 0).astype(np.float32)
    out = bytearray(b"TMA1" + struct.pack("<III", nv, len(idx), len(clips)))
    for name, sec, stride, pos, _ in clips:
        out += name.encode()[:15].ljust(16, b"\0") + struct.pack("<Iff", len(pos), sec, stride)
    out += lo.tobytes() + hi.tobytes()
    out += np.asarray(idx, np.uint16).tobytes()
    out += b"\0" * (-len(out) % 4)
    out += np.clip(np.rint(uv * 65535), 0, 65535).astype(np.uint16).tobytes()
    span = np.maximum(hi - lo, 1e-6)
    dt = np.dtype([("p", "<u2", 3), ("n", "i1", 2)])
    for _, _, _, pos, nrm in clips:
        a = np.zeros(pos.shape[:2], dt)
        a["p"] = np.clip(np.rint((pos - lo) / span * 65535), 0, 65535)
        a["n"] = oct_encode(nrm)
        out += a.tobytes()
    with open(path, "wb") as f:
        f.write(out)
    return len(gzip.compress(bytes(out), 9))


def read_tma(path):
    b = open(path, "rb").read()
    assert b[:4] == b"TMA1"
    nv, ni, nc = struct.unpack_from("<III", b, 4)
    o, heads = 16, []
    for _ in range(nc):
        heads.append((b[o:o + 16].rstrip(b"\0").decode(),) + struct.unpack_from("<Iff", b, o + 16))
        o += 28
    lo, hi = np.frombuffer(b, "<f4", 3, o), np.frombuffer(b, "<f4", 3, o + 12)
    o += 24
    idx = np.frombuffer(b, "<u2", ni, o)
    o += ni * 2
    o += -o % 4
    uv = np.frombuffer(b, "<u2", nv * 2, o).reshape(-1, 2) / 65535.0
    o += nv * 4
    dt = np.dtype([("p", "<u2", 3), ("n", "i1", 2)])
    clips = []
    for name, fr, sec, stride in heads:
        a = np.frombuffer(b, dt, nv * fr, o).reshape(fr, nv)
        o += nv * fr * 8
        clips.append((name, sec, stride, lo + a["p"] / 65535.0 * (hi - lo), oct_decode(a["n"])))
    assert o == len(b), (o, len(b))
    return idx.reshape(-1, 3), uv, clips, lo, hi


# ---------------------------------------------------------------- check: contact sheet (plain Python)

def raster(pos, nrm, uv, tri, tex, view, size, centre, scale):
    """view: 3x3 rows = screen right, screen up, towards the viewer. Back faces are drawn magenta-free, two sided."""
    w, h = size
    p = (pos - centre) @ view.T
    s = np.stack([w / 2 + p[:, 0] * scale, h / 2 - p[:, 1] * scale, p[:, 2]], -1)
    n = nrm @ view.T
    img = np.full((h, w, 3), 30, np.float32)
    zb = np.full((h, w), -1e9, np.float32)
    th, tw = tex.shape[:2]
    key, rim = np.array([-0.4, 0.6, 0.7]), np.array([0.5, 0.5, -0.7])
    key, rim = key / np.linalg.norm(key), rim / np.linalg.norm(rim)
    A, B, C = s[tri[:, 0]], s[tri[:, 1]], s[tri[:, 2]]
    det = (B[:, 0] - A[:, 0]) * (C[:, 1] - A[:, 1]) - (C[:, 0] - A[:, 0]) * (B[:, 1] - A[:, 1])
    x0 = np.clip(np.floor(np.minimum(np.minimum(A[:, 0], B[:, 0]), C[:, 0])), 0, w - 1).astype(int)
    x1 = np.clip(np.ceil(np.maximum(np.maximum(A[:, 0], B[:, 0]), C[:, 0])), 0, w - 1).astype(int)
    y0 = np.clip(np.floor(np.minimum(np.minimum(A[:, 1], B[:, 1]), C[:, 1])), 0, h - 1).astype(int)
    y1 = np.clip(np.ceil(np.maximum(np.maximum(A[:, 1], B[:, 1]), C[:, 1])), 0, h - 1).astype(int)
    for t in np.nonzero(np.abs(det) > 1e-9)[0]:
        X, Y = np.meshgrid(np.arange(x0[t], x1[t] + 1), np.arange(y0[t], y1[t] + 1))
        a, b, c, d = A[t], B[t], C[t], det[t]
        wb = ((X - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (Y - a[1])) / d
        wc = ((b[0] - a[0]) * (Y - a[1]) - (X - a[0]) * (b[1] - a[1])) / d
        wa = 1 - wb - wc
        z = wa * a[2] + wb * b[2] + wc * c[2]
        m = (wa >= -1e-3) & (wb >= -1e-3) & (wc >= -1e-3) & (z > zb[Y, X])
        if not m.any():
            continue
        W = np.stack([wa[m], wb[m], wc[m]], -1)
        u = W @ uv[tri[t]]
        tx = tex[np.clip((u[:, 1] * th).astype(int), 0, th - 1), np.clip((u[:, 0] * tw).astype(int), 0, tw - 1)]
        yy, xx = Y[m], X[m]
        if tx.shape[1] == 4:
            k = tx[:, 3] > 110
            yy, xx, tx, W = yy[k], xx[k], tx[k, :3], W[k]
            z = z[m][k]
        else:
            z = z[m]
        nn = W @ n[tri[t]]
        nn /= np.maximum(np.linalg.norm(nn, axis=-1, keepdims=True), 1e-9)
        li = 0.35 + 0.85 * np.clip(nn @ key, 0, 1) + 0.5 * np.clip(nn @ rim, 0, 1)
        img[yy, xx] = tx * li[:, None]
        zb[yy, xx] = z
    return np.clip(img, 0, 255).astype(np.uint8)


def check(folder, out):
    import cv2
    tri, uv, clips, lo, hi = read_tma(os.path.join(folder, "mesh.tma"))
    tex = cv2.imread(os.path.join(folder, "albedo.webp"), cv2.IMREAD_UNCHANGED).astype(np.float32)
    meta = json.load(open(os.path.join(folder, "meta.json")))
    tw, th = 420, 320
    side = np.array([[1, 0, 0], [0, 1, 0], [0, 0, 1.0]])
    a, e = math.radians(50), math.radians(12)
    fwd = np.array([math.cos(a) * math.cos(e), math.sin(e), math.sin(a) * math.cos(e)])  # towards the viewer
    right = np.cross([0, 1, 0], fwd)
    right /= np.linalg.norm(right)
    q = np.stack([right, np.cross(fwd, right), fwd])
    top = np.array([[1, 0, 0], [0, 0, -1.0], [0, 1, 0]])
    cen, rows = (lo + hi) / 2, []
    ext = np.maximum(hi - lo, 1e-3)
    for name, sec, stride, pos, nrm in clips:
        f = len(pos)
        cells = [raster(pos[int(i * f / 6)], nrm[int(i * f / 6)], uv, tri, tex, side, (tw, th), cen,
                        min(tw * .94 / ext[0], th * .9 / ext[1])) for i in range(6 if f > 1 else 1)]
        diag = float(np.linalg.norm(ext))
        cells.append(raster(pos[0], nrm[0], uv, tri, tex, q, (tw, th), cen, min(tw, th) * 1.05 / diag))
        cells.append(raster(pos[f // 4], nrm[f // 4], uv, tri, tex, top, (tw, th), cen,
                            min(tw * .94 / ext[0], th * .9 / ext[2])))
        while len(cells) < 8:
            cells.append(np.full((th, tw, 3), 30, np.uint8))
        d = np.linalg.norm(np.roll(pos, -1, 0) - pos, axis=-1).max(1) if f > 1 else np.zeros(1)
        txt = (f"{meta['id']} {name} f={f} {sec:.2f}s stride={stride:.2f}m  step max/median={d.max():.3f}/{np.median(d):.3f}m"
               f" last->first={d[-1]:.3f}m  y={pos[..., 1].min():.2f}..{pos[..., 1].max():.2f} verts={len(uv)} tris={len(tri)}")
        print(txt)
        cv2.putText(cells[0], txt[:62], (6, 16), 0, 0.42, (255, 255, 255), 1, cv2.LINE_AA)
        rows += [np.hstack(cells[:4]), np.hstack(cells[4:8])]
    print("bbox", lo, hi)
    # Triangle winding against the stored normals: nearly all must agree.
    p, n = clips[0][3][0], clips[0][4][0]
    fn = np.cross(p[tri[:, 1]] - p[tri[:, 0]], p[tri[:, 2]] - p[tri[:, 0]])
    ok = (fn * n[tri].sum(1)).sum(-1) > 0
    print(f"winding agrees with normals: {ok.mean() * 100:.1f}%")
    cv2.imwrite(out, np.vstack(rows))


# ---------------------------------------------------------------- Blender side

def import_model(folder):
    import bpy
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.context.scene.render.fps = FPS
    for root, _, files in os.walk(folder):
        for f in sorted(files):
            if f.lower().endswith((".gltf", ".glb")):
                bpy.ops.import_scene.gltf(filepath=os.path.join(root, f), bone_heuristic="TEMPERANCE")
                return
    raise SystemExit("no glTF in " + folder)


def anim_owners():
    """Every datablock that can carry an animation (objects and shape keys)."""
    import bpy
    r = [o for o in bpy.data.objects if o.animation_data]
    return r + [k for k in bpy.data.shape_keys if k.animation_data]


def anim_table():
    t = {}
    for o in anim_owners():
        for tr in o.animation_data.nla_tracks:
            for s in tr.strips:
                t.setdefault(tr.name, []).append((o, s.action))
        if not o.animation_data.nla_tracks and o.animation_data.action:
            t.setdefault("default", []).append((o, o.animation_data.action))
    return t


def mute_bones(table, words):
    """These bones keep their rest pose (against their parent) in every clip."""
    for v in table.values():
        for o, a in v:
            for fc in list(a.fcurves):
                if any(f'"{w}"' in fc.data_path for w in words):
                    a.fcurves.remove(fc)


def set_anim(table, name):
    import bpy
    from mathutils import Matrix
    for o in anim_owners():
        for tr in o.animation_data.nla_tracks:
            tr.mute = True
        o.animation_data.action = None
    for o in bpy.data.objects:
        if o.type == "ARMATURE":
            for b in o.pose.bones:
                b.matrix_basis = Matrix.Identity(4)
    lo, hi = 1e9, -1e9
    for o, a in table[name]:
        o.animation_data.action = a
        lo, hi = min(lo, a.frame_range[0]), max(hi, a.frame_range[1])
    return lo, hi


def visible_meshes(recipe):
    import bpy
    drop, only = recipe.get("drop", []), recipe.get("only")
    r = []
    for o in bpy.context.scene.objects:
        if o.type != "MESH" or not len(o.data.polygons) or o.hide_render:
            continue
        mats = " ".join(m.name for m in o.data.materials if m)
        key = o.name + "|" + mats
        if any(d.lower() in key.lower() for d in drop) or (only and not any(d.lower() in key.lower() for d in only)):
            continue
        # The importer adds an icosphere to draw bones with; it is never part of a model.
        if o.name.startswith("Icosphere") and not o.data.materials:
            continue
        r.append(o)
    return r


def inspect(folder):
    import bpy
    import_model(folder)
    print("== info", open(os.path.join(folder, "info.json")).read().replace("\n", " "))
    bpy.context.view_layer.update()
    for o in bpy.context.scene.objects:
        if o.type == "MESH":
            c = np.array([o.matrix_world @ v.co for v in o.data.vertices][::max(1, len(o.data.vertices) // 2000)] or [[0, 0, 0]])
            print("mesh", o.name, "v", len(o.data.vertices), "f", len(o.data.polygons), "uv", len(o.data.uv_layers),
                  "keys", bool(o.data.shape_keys), "mats", [m.name for m in o.data.materials if m],
                  "arm", any(m.type == "ARMATURE" for m in o.modifiers), c.min(0).round(2), c.max(0).round(2))
        elif o.type == "ARMATURE":
            print("armature", o.name, len(o.data.bones), [b.name for b in o.data.bones][:12])
    for m in bpy.data.materials:
        if m.use_nodes:
            sh = next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            c = sh and sh.inputs["Base Color"]
            print("material", m.name, m.blend_method, "colour", c and [round(x, 2) for x in c.default_value],
                  [(n.image.name, tuple(n.image.size)) for n in m.node_tree.nodes if n.type == "TEX_IMAGE" and n.image])
    for k, v in anim_table().items():
        print("anim", repr(k), "frames", min(a.frame_range[0] for _, a in v), max(a.frame_range[1] for _, a in v),
              "owners", len(v))


def activate(o):
    import bpy
    bpy.ops.object.select_all(action="DESELECT")
    o.hide_set(False)
    o.select_set(True)
    bpy.context.view_layer.objects.active = o


def prepare_mesh(o, recipe, ratio):
    """Weld the glTF seam splits, decimate the rest mesh under the armature, keep the skin weights."""
    import bmesh
    import bpy
    if o.data.users > 1:
        o.data = o.data.copy()
    me = o.data
    if me.shape_keys and not recipe.get("keep_keys"):
        o.shape_key_clear()
    if not me.shape_keys:
        bm = bmesh.new()
        bm.from_mesh(me)
        size = max((max(v.co[i] for v in bm.verts) - min(v.co[i] for v in bm.verts)) for i in range(3))
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=size * recipe.get("weld", 1e-5))
        bmesh.ops.triangulate(bm, faces=bm.faces)
        if recipe.get("fix_normals"):
            bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        bm.to_mesh(me)
        bm.free()
    if me.has_custom_normals:
        activate(o)
        bpy.ops.mesh.customdata_custom_splitnormals_clear()
    if ratio < 0.999 and not me.shape_keys:
        activate(o)
        m = o.modifiers.new("dec", "DECIMATE")
        m.ratio = ratio
        m.use_collapse_triangulate = True
        while o.modifiers[0].name != m.name:
            bpy.ops.object.modifier_move_up(modifier=m.name)
        bpy.ops.object.modifier_apply(modifier=m.name)
    hard = recipe.get("hard_angle")
    me.polygons.foreach_set("use_smooth", [True] * len(me.polygons))
    if hard:
        me.set_sharp_from_angle(angle=math.radians(hard))
    else:
        for n in ("sharp_edge", "sharp_face"):
            if n in me.attributes:
                me.attributes.remove(me.attributes[n])


def outer_only(o, rec):
    """A vehicle seen from outside: drops the faces no ray from outside reaches, and loose crumbs."""
    import bmesh
    from mathutils import Vector
    from mathutils.bvhtree import BVHTree
    bm = bmesh.new()
    bm.from_mesh(o.data)
    bmesh.ops.transform(bm, matrix=o.matrix_world, verts=bm.verts)
    bmesh.ops.triangulate(bm, faces=bm.faces)
    size = max(max(v.co[i] for v in bm.verts) - min(v.co[i] for v in bm.verts) for i in range(3))
    tree = BVHTree.FromBMesh(bm)
    n = rec["outer"]
    dirs = []
    for i in range(n):  # an even sphere, without the views from below
        h = 1 - 2 * (i + 0.5) / n
        r, a = math.sqrt(1 - h * h), i * 2.399963
        if h > -0.35:
            dirs.append(Vector((r * math.cos(a), r * math.sin(a), h)))
    dead = []
    for f in bm.faces:
        pts = [f.calc_center_median()] + [f.calc_center_median().lerp(v.co, 0.8) for v in f.verts]
        seen = False
        for d in dirs:
            for q in pts:
                if tree.ray_cast(q + d * size * 2e-4, d)[0] is None:
                    seen = True
                    break
            if seen:
                break
        if not seen:
            dead.append(f)
    total = len(bm.faces)
    bmesh.ops.delete(bm, geom=dead, context="FACES")
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=size * rec.get("weld", 1e-5))
    small, todo = [], set(bm.faces)
    while todo:
        st = [todo.pop()]
        part = [st[0]]
        while st:
            for e in st.pop().edges:
                for g in e.link_faces:
                    if g in todo:
                        todo.remove(g)
                        st.append(g)
                        part.append(g)
        vs = {v for f in part for v in f.verts}
        if max(max(v.co[i] for v in vs) - min(v.co[i] for v in vs) for i in range(3)) < size * rec.get("crumbs", 0.01):
            small += part
    print(f"outer: {total} faces, {len(dead)} hidden, {len(small)} in crumbs")
    bmesh.ops.delete(bm, geom=small, context="FACES")
    bmesh.ops.transform(bm, matrix=o.matrix_world.inverted(), verts=bm.verts)
    bm.to_mesh(o.data)
    bm.free()


def surface_nets(f, iso=0.5):
    """Vertices (in voxel units) and quads of the surface f = iso, solid where f is larger."""
    n = np.array(f.shape) - 1
    off = [(i, j, k) for i in (0, 1) for j in (0, 1) for k in (0, 1)]
    c = {o: f[o[0]:o[0] + n[0], o[1]:o[1] + n[1], o[2]:o[2] + n[2]] for o in off}
    ins = sum((c[o] > iso).astype(np.int8) for o in off)
    act = np.nonzero((ins > 0) & (ins < 8))
    P, W = np.zeros((len(act[0]), 3)), np.zeros(len(act[0]))
    for a in off:
        for ax in range(3):
            if a[ax]:
                continue
            b = tuple(1 if i == ax else a[i] for i in range(3))
            u, v = c[a][act], c[b][act]
            m = (u > iso) != (v > iso)
            t = np.where(m, (iso - u) / np.where(m, v - u, 1), 0)
            q = np.tile(np.array(a, float), (len(t), 1))
            q[:, ax] += t
            P[m] += q[m]
            W += m
    P = P / W[:, None] + np.stack(act, 1)
    idx = np.full(tuple(n), -1, np.int64)
    idx[act] = np.arange(len(P))
    quads = []
    for ax in range(3):
        u, v = [i for i in range(3) if i != ax]
        s0, s1 = [slice(1, -1)] * 3, [slice(1, -1)] * 3
        s0[ax], s1[ax] = slice(0, -1), slice(1, None)
        a, b = f[tuple(s0)] > iso, f[tuple(s1)] > iso
        for flip, m in ((False, a & ~b), (True, ~a & b)):
            e = np.stack(np.nonzero(m), 1)
            e[:, [u, v]] += 1
            r = []
            for du, dv in ((1, 1), (0, 1), (0, 0), (1, 0)):
                g = e.copy()
                g[:, u] -= du
                g[:, v] -= dv
                r.append(idx[tuple(g.T)])
            r = np.stack(r, 1)
            quads.append(r[:, ::-1] if flip ^ (ax == 1) else r)
    return P, np.concatenate(quads)


SKIN = {}


def snap_skin(o):
    """After the decimation: the skin's vertices back onto the original surface."""
    tree, far = SKIN[o.name]
    W = o.matrix_world
    I = W.inverted()
    for v in o.data.vertices:
        co, _, _, _ = tree.find_nearest(W @ v.co, far)
        if co:
            v.co = I @ co
    o.data.update()


def make_shell(o, rec):
    """A closed skin around a model of many loose parts, so that it can be decimated as one body.
    Voxels the outside cannot reach are solid; the skin is then pulled back onto the original surface.
    Every new vertex takes the bone weights of the nearest original one."""
    import bmesh
    import bpy
    from mathutils.bvhtree import BVHTree
    from mathutils.kdtree import KDTree
    k = rec["shell"]
    me = o.data
    M = np.array(o.matrix_world)
    me.calc_loop_triangles()
    v = np.zeros(len(me.vertices) * 3, np.float32)
    me.vertices.foreach_get("co", v)
    v = v.reshape(-1, 3) @ M[:3, :3].T + M[:3, 3]
    t = np.zeros(len(me.loop_triangles) * 3, np.int32)
    me.loop_triangles.foreach_get("vertices", t)
    t = t.reshape(-1, 3)
    lo, hi = v.min(0), v.max(0)
    h = (hi - lo).max() / k.get("n", 220)
    pad = 4 + k.get("close", 1)
    dim = np.ceil((hi - lo) / h).astype(int) + 2 * pad
    solid = np.zeros(tuple(dim), bool)
    a, b, c = v[t[:, 0]], v[t[:, 1]], v[t[:, 2]]
    L = np.maximum(np.maximum(np.linalg.norm(b - a, axis=1), np.linalg.norm(c - a, axis=1)), np.linalg.norm(c - b, axis=1))
    steps = np.clip(np.ceil(L / h * 1.7).astype(int), 1, 600)
    for m in np.unique(steps):
        g = np.nonzero(steps == m)[0]
        i, j = np.meshgrid(np.arange(m + 1), np.arange(m + 1), indexing="ij")
        ok = i + j <= m
        u, w = i[ok] / m, j[ok] / m
        for part in np.array_split(g, max(1, len(g) * len(u) // 4000000 + 1)):
            q = a[part, None] * (1 - u - w)[None, :, None] + b[part, None] * u[None, :, None] + c[part, None] * w[None, :, None]
            q = np.floor((q.reshape(-1, 3) - lo) / h).astype(int) + pad
            solid[q[:, 0], q[:, 1], q[:, 2]] = True

    def grow(x):
        y = x.copy()
        y[1:] |= x[:-1]
        y[:-1] |= x[1:]
        y[:, 1:] |= x[:, :-1]
        y[:, :-1] |= x[:, 1:]
        y[:, :, 1:] |= x[:, :, :-1]
        y[:, :, :-1] |= x[:, :, 1:]
        return y

    wall = solid
    for _ in range(k.get("close", 1)):
        wall = grow(wall)
    air = np.zeros_like(wall)
    air[0] = air[-1] = True
    air[:, 0] = air[:, -1] = True
    air[:, :, 0] = air[:, :, -1] = True
    n0 = -1
    while air.sum() != n0:
        n0 = air.sum()
        for _ in range(8):
            air = grow(air) & ~wall
    for _ in range(k.get("close", 1)):
        air = grow(air) & ~solid
    f = (~air).astype(np.float32)
    for _ in range(k.get("blur", 1)):
        for ax in range(3):
            f = (np.roll(f, 1, ax) + 2 * f + np.roll(f, -1, ax)) / 4
    P, Q = surface_nets(f, 0.3)  # a sheet one voxel thick must survive the blur
    P = lo + (P + 0.5 - pad) * h
    SKIN[o.name] = (BVHTree.FromPolygons(v.tolist(), t.tolist()), h * 1.8)
    mi = np.linalg.inv(M)
    n = bpy.data.meshes.new("shell")
    n.from_pydata((P @ mi[:3, :3].T + mi[:3, 3]).tolist(), [], Q.tolist())
    bm = bmesh.new()
    bm.from_mesh(n)
    bmesh.ops.triangulate(bm, faces=bm.faces)
    parts, todo = [], set(bm.verts)
    while todo:  # loose crumbs of the skin
        st = [todo.pop()]
        part = [st[0]]
        while st:
            for e in st.pop().link_edges:
                for w in e.verts:
                    if w in todo:
                        todo.remove(w)
                        st.append(w)
                        part.append(w)
        parts.append(part)
    big = max(len(q) for q in parts)
    bmesh.ops.delete(bm, geom=[w for q in parts if len(q) < big * k.get("crumbs", 0.01) for w in q], context="VERTS")
    if me.vertices and o.vertex_groups:
        kd = KDTree(len(me.vertices))
        for i, q in enumerate(me.vertices):
            kd.insert(q.co, i)
        kd.balance()
        d = bm.verts.layers.deform.verify()
        for w in bm.verts:
            _, i, _ = kd.find(w.co)
            for g in me.vertices[i].groups:
                w[d][g.group] = g.weight
    names = [g.name for g in o.vertex_groups]
    bm.to_mesh(n)
    bm.free()
    n.materials.append(bpy.data.materials.new("skin"))
    n.uv_layers.new(name="UVMap")
    print(f"shell: {tuple(dim)} voxels of {h:.4f}, {len(n.polygons)} triangles")
    o.data = n
    if not o.vertex_groups:  # the names live on the mesh that was just replaced
        for g in names:
            o.vertex_groups.new(name=g)


def shape_edit(objs, e):
    """Small edits of the rest mesh, in its own world coordinates.
    {"on": object, "smooth": rounds, "at": [x,y,z], "radius": r}: iron a bump out;
    {"on": object, "inflate": metres, "axis": 0..2, "from": a, "to": b}: grow along the normals, 0 at a, all at b."""
    import bmesh
    for o in objs:
        if e["on"].lower() not in o.name.lower():
            continue
        bm = bmesh.new()
        bm.from_mesh(o.data)
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-5)
        bm.normal_update()
        W = o.matrix_world
        k = W.to_scale()[0]
        if "smooth" in e:
            from mathutils import Vector
            c = Vector(e["at"])
            vs = [v for v in bm.verts if (W @ v.co - c).length < e["radius"]]
            for _ in range(e["smooth"]):
                new = [sum((x.other_vert(v).co for x in v.link_edges), Vector()) / max(1, len(v.link_edges)) for v in vs]
                for v, q in zip(vs, new):
                    v.co = q
        else:
            seen = {v: 0 for v in bm.verts if v.is_boundary}
            ring = list(seen)
            for d in range(1, 9):  # nothing moves on an open border, where another mesh begins
                nxt = [x.other_vert(v) for v in ring for x in v.link_edges]
                ring = [v for v in dict.fromkeys(nxt) if v not in seen]
                for v in ring:
                    seen[v] = d
            for v in bm.verts:
                t = ((W @ v.co)[e["axis"]] - e["from"]) / (e["to"] - e["from"])
                t = min(1.0, max(0.0, t))
                v.co += v.normal * (e["inflate"] / k * t * t * (3 - 2 * t) * min(1, seen.get(v, 9) / 9))
        bm.to_mesh(o.data)
        bm.free()


def emission_material(m, metal_dark=False):
    """Shader -> emission of the base colour, so that a bake writes the plain albedo."""
    m.use_nodes = True
    nt = m.node_tree
    sh = next((n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"), None)
    out = next((n for n in nt.nodes if n.type == "OUTPUT_MATERIAL"), None) or nt.nodes.new("ShaderNodeOutputMaterial")
    em = nt.nodes.new("ShaderNodeEmission")
    if sh:
        src = sh.inputs["Base Color"]
        if src.links:
            nt.links.new(src.links[0].from_socket, em.inputs["Color"])
        else:
            em.inputs["Color"].default_value = src.default_value
        glow = sh.inputs["Emission Color"]
        if sh.inputs["Emission Strength"].default_value > 0 and (glow.links or max(glow.default_value[:3]) > 0):
            add = nt.nodes.new("ShaderNodeMixRGB")
            add.blend_type = "ADD"
            add.inputs[0].default_value = 1
            for i, s in ((1, src), (2, glow)):
                if s.links:
                    nt.links.new(s.links[0].from_socket, add.inputs[i])
                else:
                    add.inputs[i].default_value = s.default_value
            nt.links.new(add.outputs[0], em.inputs["Color"])
    nt.links.new(em.outputs[0], out.inputs["Surface"])


def push_pull(rgb, mask):
    """Fill the texels no triangle uses from their nearest used neighbours, so that filtering never sees the backdrop."""
    lv = [(rgb * mask[..., None], mask)]
    while min(lv[-1][1].shape) > 1:
        c, m = lv[-1]
        m2 = m[::2, ::2] + m[1::2, ::2] + m[::2, 1::2] + m[1::2, 1::2]
        c2 = c[::2, ::2] + c[1::2, ::2] + c[::2, 1::2] + c[1::2, 1::2]
        k = np.where(m2 > 0, 1 / np.maximum(m2, 1e-9), 0)
        lv.append((c2 * k[..., None], (m2 > 0).astype(np.float32)))
    up = lv[-1][0]
    for c, m in reversed(lv[:-1]):
        up = np.repeat(np.repeat(up, 2, 0), 2, 1) * (1 - m[..., None]) + c
    return up


def pad_images(objs):
    """Before decimation: paint outwards every base colour image around the UV islands that use it."""
    import bpy
    use = {}
    for o in objs:
        me = o.data
        if not me.uv_layers:
            continue
        uv = np.zeros(len(me.loops) * 2, np.float32)
        me.uv_layers.active.data.foreach_get("uv", uv)
        uv = uv.reshape(-1, 2)
        me.calc_loop_triangles()
        lt = np.zeros(len(me.loop_triangles) * 3, np.int32)
        me.loop_triangles.foreach_get("loops", lt)
        mi = np.zeros(len(me.loop_triangles), np.int32)
        me.loop_triangles.foreach_get("material_index", mi)
        for i, m in enumerate(me.materials):
            sh = m and m.use_nodes and next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            ln = sh and sh.inputs["Base Color"].links
            if ln and ln[0].from_node.type == "TEX_IMAGE" and ln[0].from_node.image:
                use.setdefault(ln[0].from_node.image.name, []).append(uv[lt.reshape(-1, 3)[mi == i]])
    for name, tris in use.items():
        im = bpy.data.images[name]
        t = np.concatenate(tris)
        if len(t) == 0 or t.min() < -0.01 or t.max() > 1.01:
            continue
        w = h = min(2048, 2 ** int(math.log2(max(im.size))))
        if tuple(im.size) != (w, h):
            im.scale(w, h)
        a = np.zeros(w * h * 4, np.float32)
        im.pixels.foreach_get(a)
        a = a.reshape(h, w, 4)
        mask = np.zeros((h, w), np.float32)
        q = t * [w, h] - 0.5
        lo = np.clip(np.floor(q.min(1)), 0, w - 1).astype(int)
        hi = np.clip(np.ceil(q.max(1)), 0, w - 1).astype(int)
        for k in range(len(q)):
            (ax, ay), (bx, by), (cx, cy) = q[k]
            d = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay)
            if abs(d) < 1e-9:
                continue
            X = np.arange(lo[k, 0], hi[k, 0] + 1)[None]
            Y = np.arange(lo[k, 1], hi[k, 1] + 1)[:, None]
            u = ((X - ax) * (cy - ay) - (cx - ax) * (Y - ay)) / d
            v = ((bx - ax) * (Y - ay) - (X - ax) * (by - ay)) / d
            mask[lo[k, 1]:hi[k, 1] + 1, lo[k, 0]:hi[k, 0] + 1][(u >= 0) & (v >= 0) & (u + v <= 1)] = 1
        if mask.mean() < 0.999:
            a[..., :3] = push_pull(a[..., :3], mask)
            im.pixels.foreach_set(a.ravel())
        print(f"padded {name}: {w} px, {mask.mean() * 100:.0f}% used")


def make_atlas_uv(objs, recipe, fresh):
    import bpy
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs:
        me = o.data
        old = me.uv_layers.active
        new = me.uv_layers.new(name="atlas", do_init=True)
        if old:
            me.uv_layers[old.name].active_render = True
        me.uv_layers.active = me.uv_layers["atlas"]
        o.select_set(True)
        if not me.materials:
            me.materials.append(bpy.data.materials.new("plain"))
    bpy.context.view_layer.objects.active = objs[0]
    bpy.ops.object.mode_set(mode="EDIT")
    bpy.ops.mesh.select_all(action="SELECT")
    bpy.ops.uv.select_all(action="SELECT")
    if fresh:
        bpy.ops.uv.smart_project(angle_limit=math.radians(recipe.get("unwrap_angle", 75)), island_margin=0.003)
        # The projection works in each object's own units: give all objects the same texels per metre.
        bpy.ops.object.mode_set(mode="OBJECT")
        size = [abs(o.matrix_world.determinant()) ** (1 / 3) for o in objs]
        for o, k in zip(objs, size):
            if abs(k / max(size) - 1) > 0.01:
                uv = np.zeros(len(o.data.loops) * 2, np.float32)
                o.data.uv_layers["atlas"].data.foreach_get("uv", uv)
                o.data.uv_layers["atlas"].data.foreach_set("uv", uv * (k / max(size)))
        bpy.ops.object.mode_set(mode="EDIT")
        bpy.ops.mesh.select_all(action="SELECT")
        bpy.ops.uv.select_all(action="SELECT")
    else:
        bpy.ops.uv.average_islands_scale()
    bpy.ops.uv.pack_islands(rotate=True, margin_method="FRACTION", margin=recipe.get("margin", 0.004), shape_method="AABB")
    bpy.ops.object.mode_set(mode="OBJECT")


def sheet(objs, size):
    """Panels that repeat along a train: the source images stay whole, stacked as rows of one square image."""
    import bpy
    ims, rows = [], []
    for o in objs:
        me = o.data
        n = len(me.loops)
        uv = np.zeros(n * 2, np.float32)
        me.uv_layers.active.data.foreach_get("uv", uv)
        uv = uv.reshape(-1, 3, 2)
        uv = uv - np.floor(uv.mean(1, keepdims=True))
        mi = np.zeros(len(me.polygons), np.int32)
        me.polygons.foreach_get("material_index", mi)
        k = []
        for m in me.materials:
            sh = next(x for x in m.node_tree.nodes if x.type == "BSDF_PRINCIPLED")
            im = sh.inputs["Base Color"].links[0].from_node.image
            if im not in ims:
                ims.append(im)
            k.append(ims.index(im))
        rows.append((me, np.clip(uv, 0.002, 0.998), np.array(k)[mi]))
    n = len(ims)
    out = np.ones((size * 2, size * 2, 4), np.float32)
    for i, im in enumerate(ims):
        y0, y1 = (round(size * 2 * j / n) for j in (i, i + 1))
        im.scale(size * 2, y1 - y0)
        a = np.zeros(size * 2 * (y1 - y0) * 4, np.float32)
        im.pixels.foreach_get(a)
        out[y0:y1] = a.reshape(y1 - y0, size * 2, 4)
    for me, uv, k in rows:
        uv = np.stack([uv[..., 0], (uv[..., 1] + k[:, None]) / n], -1)
        l = me.uv_layers.new(name="atlas")
        l.data.foreach_set("uv", np.ascontiguousarray(uv, np.float32).ravel())
        me.uv_layers.active = l
    return out[::-1]


def single_image(objs):
    import bpy
    mats = {m for o in objs for m in o.data.materials if m}
    if len(mats) != 1:
        return None
    m = next(iter(mats))
    sh = next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
    ln = sh and sh.inputs["Base Color"].links
    if not ln or ln[0].from_node.type != "TEX_IMAGE":
        return None
    for o in objs:
        uv = np.zeros(len(o.data.loops) * 2, np.float32)
        o.data.uv_layers.active.data.foreach_get("uv", uv)
        if uv.min() < -0.01 or uv.max() > 1.01:
            return None
    return ln[0].from_node.image


def bake_albedo(objs, recipe, size, png, source=None):
    """One albedo for all meshes. Either the model's only texture, or a bake into a fresh atlas."""
    import bpy
    img = None if (recipe.get("atlas") or source) else single_image(objs)
    if img:
        w, h = img.size
        a = np.zeros(w * h * 4, np.float32)
        img.pixels.foreach_get(a)
        a = a.reshape(h, w, 4)[::-1]
        return a
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.samples = recipe.get("bake_samples", 4)
    big = size * 2
    at = bpy.data.images.new("atlas", big, big, alpha=False, float_buffer=False)
    at.colorspace_settings.name = "sRGB"
    if "atlas" not in objs[0].data.uv_layers:
        make_atlas_uv(objs, recipe, bool(source))
    for o in objs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objs[0]
    mats = {m for o in objs + (source or []) for m in o.data.materials if m}
    for m in mats:
        emission_material(m)
    tgt = {m for o in objs for m in o.data.materials if m}
    if source:  # the low mesh gets a material of its own, the high one is what is seen
        t = bpy.data.materials.new("target")
        t.use_nodes = True
        for o in objs:
            o.data.materials.clear()
            o.data.materials.append(t)
        tgt = {t}
    for m in tgt:
        n = m.node_tree.nodes.new("ShaderNodeTexImage")
        n.image = at
        for x in m.node_tree.nodes:
            x.select = False
        n.select = True
        m.node_tree.nodes.active = n
    if source:
        dim = max(max(o.dimensions) for o in objs)
        for o in source:
            o.hide_render = False
            o.select_set(True)
        for o in objs:
            bpy.context.view_layer.objects.active = o
            bpy.ops.object.bake(type="EMIT", margin=8, use_selected_to_active=True, use_clear=o is objs[0],
                                cage_extrusion=dim * recipe.get("cage", 0.01), max_ray_distance=dim * recipe.get("ray", 0.03))
    else:
        bpy.ops.object.bake(type="EMIT", margin=8, use_clear=True)
    a = np.zeros(big * big * 4, np.float32)
    at.pixels.foreach_get(a)
    return a.reshape(big, big, 4)[::-1]


def save_albedo(a, size, path, recipe):
    import bpy
    a = np.clip(a.astype(np.float32), 0, 1)
    if a.shape[0] != size or a.shape[1] != size:
        t = bpy.data.images.new("rs", a.shape[1], a.shape[0], alpha=True, float_buffer=True)
        t.colorspace_settings.name = "Non-Color"
        # Halve by area while it is possible, then let Blender finish.
        while a.shape[0] >= 2 * size and a.shape[1] >= 2 * size and a.shape[0] % 2 == 0 and a.shape[1] % 2 == 0:
            a = (a[::2, ::2] + a[1::2, ::2] + a[::2, 1::2] + a[1::2, 1::2]) / 4
        if a.shape[:2] != (size, size):
            t.scale(a.shape[1], a.shape[0])
            t.pixels.foreach_set(np.ascontiguousarray(a[::-1]).ravel())
            t.scale(size, size)
            b = np.zeros(size * size * 4, np.float32)
            t.pixels.foreach_get(b)
            a = b.reshape(size, size, 4)[::-1]
    a = a.copy()
    g = recipe.get("gain", 1.0)
    if isinstance(g, (int, float)):
        g = [g] * 3
    a[..., :3] = np.clip(a[..., :3] ** recipe.get("gamma", 1.0) * np.array(g), 0, 1)
    if not recipe.get("alpha"):
        a[..., 3] = 1
    im = bpy.data.images.new("out", size, size, alpha=bool(recipe.get("alpha")))
    im.pixels.foreach_set(np.ascontiguousarray(a[::-1], np.float32).ravel())
    im.file_format = "WEBP"
    im.filepath_raw = path
    im.save(quality=88)


class Sampler:
    """Reads all meshes of the evaluated scene as one vertex list, split only where UVs (or hard edges) need it."""

    def __init__(self, objs, recipe):
        self.objs, self.hard = objs, bool(recipe.get("hard_angle"))
        self.frame(None)
        vid, uvs, nrm, self.counts = [], [], [], []
        base = 0
        dg = self.dg()
        for o in objs:
            me = o.evaluated_get(dg).data
            n = len(me.loops)
            v = np.zeros(n, np.int32)
            me.loops.foreach_get("vertex_index", v)
            uv = np.zeros(n * 2, np.float32)
            (me.uv_layers.get("atlas") or me.uv_layers.active).data.foreach_get("uv", uv)
            cn = np.zeros(n * 3, np.float32)
            me.corner_normals.foreach_get("vector", cn)
            assert all(p.loop_total == 3 for p in me.polygons), o.name + " is not triangulated"
            vid.append(v + base)
            uvs.append(uv.reshape(-1, 2))
            nrm.append(cn.reshape(-1, 3))
            base += len(me.vertices)
            self.counts.append((len(me.vertices), n))
        vid, uvs, nrm = np.concatenate(vid), np.concatenate(uvs), np.concatenate(nrm)
        reps, first, inv = {}, [], np.zeros(len(vid), np.int64)
        U, V, W, H = uvs[:, 0].tolist(), uvs[:, 1].tolist(), vid.tolist(), nrm.tolist() if self.hard else None
        for i, w in enumerate(W):
            for r in reps.setdefault(w, []):
                j = first[r]
                if abs(U[i] - U[j]) + abs(V[i] - V[j]) < 3e-4 and (H is None or sum(a * b for a, b in zip(H[i], H[j])) > 0.99):
                    inv[i] = r
                    break
            else:
                reps[w].append(len(first))
                inv[i] = len(first)
                first.append(i)
        first = np.array(first)
        self.loop, self.vert, self.idx = first, vid[first], inv
        self.uv = np.stack([uvs[first][:, 0], 1 - uvs[first][:, 1]], -1)
        t = self.idx.reshape(-1, 3)
        good = (t[:, 0] != t[:, 1]) & (t[:, 1] != t[:, 2]) & (t[:, 0] != t[:, 2])
        self.idx = t[good].reshape(-1)

    def dg(self):
        import bpy
        return bpy.context.evaluated_depsgraph_get()

    def frame(self, f):
        import bpy
        if f is not None:
            i = math.floor(f)
            bpy.context.scene.frame_set(i, subframe=f - i)
        bpy.context.view_layer.update()

    def read(self, f):
        """Blender world coordinates: positions and unit normals of the output vertices."""
        self.frame(f)
        dg = self.dg()
        P, N = [], []
        for o, (nv, nl) in zip(self.objs, self.counts):
            e = o.evaluated_get(dg)
            me = e.data
            assert len(me.vertices) == nv and len(me.loops) == nl
            m = np.array(e.matrix_world)
            p = np.zeros(nv * 3, np.float32)
            me.vertices.foreach_get("co", p)
            P.append(p.reshape(-1, 3) @ m[:3, :3].T + m[:3, 3])
            q = np.zeros((nl if self.hard else nv) * 3, np.float32)
            (me.corner_normals if self.hard else me.vertex_normals).foreach_get("vector", q)
            it = np.linalg.inv(m[:3, :3]).T * (1 if np.linalg.det(m[:3, :3]) > 0 else -1)
            N.append(q.reshape(-1, 3) @ it.T)
        P, N = np.concatenate(P)[self.vert], np.concatenate(N)[self.loop if self.hard else self.vert]
        return P, N / np.maximum(np.linalg.norm(N, axis=-1, keepdims=True), 1e-9)


AXES = {"+X": 0, "-X": 180, "+Y": -90, "-Y": 90}


def orient(recipe):
    """Blender world -> head +X, up +Y, right side +Z."""
    f = recipe.get("forward", "-Y")
    if recipe.get("up"):  # a rig that does not stand on Blender's floor: both axes named
        ax = [np.eye(3)["XYZ".index(a[1])] * (1 if a[0] == "+" else -1) for a in (f, recipe["up"])]
        p = math.radians(recipe.get("pitch", 0))
        tilt = np.array([[math.cos(p), -math.sin(p), 0], [math.sin(p), math.cos(p), 0], [0, 0, 1]])
        return tilt @ np.stack([ax[0], ax[1], np.cross(ax[0], ax[1])])
    yaw = math.radians(AXES[f] if isinstance(f, str) else -f)
    c, s = math.cos(yaw), math.sin(yaw)
    rz = np.array([[c, -s, 0], [s, c, 0], [0, 0, 1.0]])
    pitch = math.radians(recipe.get("pitch", 0))
    ry = np.array([[math.cos(pitch), 0, -math.sin(pitch)], [0, 1, 0], [math.sin(pitch), 0, math.cos(pitch)]])  # nose up
    return np.array([[1, 0, 0], [0, 0, 1], [0, -1, 0.0]]) @ ry @ rz


def find_loop(read, lo, hi, spec):
    """The window [s, s+L] of the animation whose two ends look most alike (positions and speed)."""
    n = int(hi - lo)
    step = max(1, n // 400)
    fr = np.arange(lo, hi + 0.01, step)
    p0, _ = read(fr[0])
    sel = np.linspace(0, len(p0) - 1, 400).astype(int)
    P = np.stack([read(f)[0][sel] for f in fr])
    P = P - P.mean(1, keepdims=True) * np.array([1, 0, 1.0])
    mn, mx = (int(x * FPS / step) for x in spec)
    best = (1e9, 0, len(fr) - 1)
    for a in range(1, len(fr) - mn - 1):
        for b in range(a + mn, min(len(fr) - 1, a + mx + 1)):
            e = np.sqrt(((P[a] - P[b]) ** 2).mean()) + np.sqrt((((P[a + 1] - P[a - 1]) - (P[b + 1] - P[b - 1])) ** 2).mean())
            if e < best[0] - 1e-9:
                best = (e, a, b)
    print(f"loop: frames {fr[best[1]]}..{fr[best[2]]} error {best[0]:.4f}")
    return fr[best[1]], fr[best[2]]


def ground_stride(pos, height):
    """Metres a cycle of an in-place walk: how fast the vertices that touch the ground slide backwards."""
    f = len(pos)
    v = []
    for i in range(f):
        a, b = pos[i], pos[(i + 1) % f]
        g = min(a[:, 1].min(), b[:, 1].min())
        m = (a[:, 1] < g + 0.02 * height) & (b[:, 1] < g + 0.02 * height)
        if m.sum() > 2:
            v.append(np.median(b[m, 0] - a[m, 0]))
    return max(0.0, -float(np.median(v)) * f) if v else 0.0


def smooth(a, b, x):
    t = np.clip((np.asarray(x, float) - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


def turn(v, a):
    """Rotate the first two columns (forward, up) by the angle(s) a, nose up positive."""
    c, s = np.cos(a), np.sin(a)
    r = np.array(v, float)
    r[..., 0], r[..., 1] = v[..., 0] * c - v[..., 1] * s, v[..., 0] * s + v[..., 1] * c
    return r


def yaw(v, a):
    c, s = np.cos(a), np.sin(a)
    r = np.array(v, float)
    r[..., 0], r[..., 2] = v[..., 0] * c - v[..., 2] * s, v[..., 0] * s + v[..., 2] * c
    return r


class Quadruped:
    """A walk for a statue. Works on the finished rest mesh in metres (head +X, up +Y): two-bone legs whose feet stay
    on the ground, a body that sways over them, head, trunk and tail that swing. All sizes come from the recipe:
    legs: {name: {hip, knee, ankle: [x,y], z, sole: height of the sole in the statue, bend: 1 joint forwards / -1 back}}."""
    PHASE = {"hl": 0.0, "fl": 0.25, "hr": 0.5, "fr": 0.75}

    def __init__(self, P, N, g):
        self.P, self.N, self.g = P, N, g
        x, y, z = P.T
        free = np.ones(len(P))  # places near a leg that are not leg: trunk, tail, armour
        for (x0, x1), (y0, y1) in g.get("not_leg", []):
            free[(x >= x0) & (x <= x1) & (y >= y0) & (y <= y1)] = 0
        names, D = list(g["legs"]), []
        for n in names:
            L = g["legs"][n]
            ys, xs = zip(*sorted((q[1], q[0]) for q in (L["hip"], L["knee"], L["ankle"])))
            D.append(((x - np.interp(y, ys, xs)) / g["leg_r"][0]) ** 2 + ((z - L["z"]) / g["leg_r"][1]) ** 2)
        D = np.stack(D)
        part = np.exp(-g.get("sharp", 4) * (D - D.min(0)))
        part /= part.sum(0)
        near = np.exp(-(D.min(0) ** 2))
        low = smooth(g["top"][1], g["top"][1] - 0.2 * g["top"][0], y)  # below the belly everything near is leg
        self.legw = smooth(g["top"][0], g["top"][1], y) * free * (near * (1 - low) + low)
        if "leg_z" in g:
            self.legw = self.legw * smooth(g["leg_z"][1], g["leg_z"][0], abs(z - g.get("z0", 0)))
        self.legs = {n: part[i] * self.legw for i, n in enumerate(names)}
        self.wh = np.zeros(len(P))
        if "head" in g:
            h = g["head"]
            self.wh = smooth(*h["x"], x) * smooth(*h["y"], y) * (1 - self.legw)
            if "front" in h:  # beyond this the whole height belongs to the head (trunk, tusks)
                self.wh = np.maximum(self.wh, smooth(h["front"] - 0.05, h["front"] + 0.05, x))
        self.chains = []
        for c in g.get("chains", []):  # {pivot, box: [[x0,x1],[y0,y1],zmax], len, swing, pitch, k, lag, z}
            (x0, x1), (y0, y1), zm = c["box"]
            e = c.get("soft", 0.05)
            m = smooth(x0 - e, x0 + e, x) * smooth(x1 + e, x1 - e, x) * smooth(y0 - e, y0 + e, y) * smooth(y1 + e, y1 - e, y)
            m *= smooth(zm + e, zm - e, abs(z - c.get("z", 0)))
            d = np.hypot(x - c["pivot"][0], y - c["pivot"][1])
            self.chains.append((c, m, np.clip(d / c["len"], 0, 1)))

    def frame(self, t, k):
        g, w = self.g, 2 * math.pi
        P, N = self.P.copy(), self.N.copy()
        walk = k["kind"] == "walk"
        for c, m, d in self.chains:  # before the head, which carries the trunk
            n = k.get("chain_k", c.get("k", 1))
            ph = w * (n * t - c.get("lag", 0.15) * d) + c.get("phase", 0)
            up = m * d * math.radians(1) * (c["pitch"] * np.sin(ph) + k.get("curl", 0) * c.get("curl", 0) * math.sin(w * t))
            si = m * d * math.radians(c["swing"]) * np.sin(ph + 1.1)
            piv = np.array([c["pivot"][0], c["pivot"][1], c.get("z", 0)])
            q, nn = turn(P - piv, up), turn(N, up)
            cc, ss = np.cos(si), np.sin(si)
            q[:, 1], q[:, 2] = q[:, 1] * cc - q[:, 2] * ss, q[:, 1] * ss + q[:, 2] * cc
            nn[:, 1], nn[:, 2] = nn[:, 1] * cc - nn[:, 2] * ss, nn[:, 1] * ss + nn[:, 2] * cc
            P, N = q + piv, nn
        if self.wh.any():
            h, a = g["head"], k.get("nod", 2.0)
            n = 2 if walk else 1
            pit = self.wh * math.radians(1) * (a * math.sin(w * (n * t + 0.1)) + k.get("nod2", 0) * math.sin(w * 2 * t + 1))
            ya = self.wh * math.radians(k.get("look", 0)) * math.sin(w * t + 0.6)
            piv = np.array([*h["pivot"], 0])
            P, N = yaw(turn(P - piv, pit), ya) + piv, yaw(turn(N, pit), ya)
        # The body: rises over the straight leg, twice a stride, and rocks from side to side once.
        H = g["top"][0]
        bob = k.get("bob", 0) * math.cos(w * (2 * t - 2 * k.get("duty", 0.65) / 2)) - k.get("drop", 0)
        tilt = math.radians(k.get("pitch", 0)) * math.sin(w * (2 * t + 0.05))
        piv = np.array([g.get("centre", 0), H, 0])

        def body(v):
            return turn(v - piv, tilt) + piv + [k.get("surge", 0) * math.sin(w * 2 * t), bob, 0]

        rest = P
        out, nout = body(P), turn(N, tilt)
        if k.get("breath"):
            b = k["breath"] * 0.5 * (1 - math.cos(w * k.get("breaths", 2) * t))
            out += nout * (b * (1 - self.legw) * (1 - self.wh))[:, None] * np.array([0, 0.5, 1])
        tot = np.zeros(len(P))
        lp, ln = np.zeros_like(P), np.zeros_like(P)
        for n, wt in self.legs.items():
            L = g["legs"][n]
            hip, knee, ank = (np.array(L[q], float) for q in ("hip", "knee", "ankle"))
            L1, L2 = np.linalg.norm(knee - hip), np.linalg.norm(ank - knee)
            h2 = body(np.array([[*hip, 0.0]]))[0, :2]
            heel, flat = 0.0, ank[1] - L["sole"]
            if walk:
                S, d = k["stride"], k["duty"]
                x0, lift, roll = (k[q][0 if n[0] == "f" else 1] for q in ("x0", "lift", "roll"))
                f = (t - self.PHASE[n]) % 1.0
                if f < d:
                    fx, fy = S * (d / 2 - f), 0.0
                else:
                    u = (f - d) / (1 - d)
                    a, b, m = -S * d / 2, S * d / 2, -S * (1 - d)
                    fx = (2 * u**3 - 3 * u**2 + 1) * a + (u**3 - 2 * u**2 + u) * m + (3 * u**2 - 2 * u**3) * b + (u**3 - u**2) * m
                    fy = lift * math.sin(math.pi * u**0.8) ** 1.5
                e = 1 - d
                heel = math.radians(roll) * float(smooth(d - 0.12, d + 0.2 * e, f) * (1 - smooth(d + 0.35 * e, d + 0.85 * e, f)))
                A = np.array([x0 + fx, flat + fy + g["toe"] * math.sin(heel)])
            else:
                A = np.array([ank[0], flat])
            v = A - h2
            D = np.linalg.norm(v)
            far = 0.9985 * (L1 + L2)
            if D > far:  # out of reach: the foot comes up a little, as on a toe
                A = np.array([A[0], h2[1] - math.sqrt(max(1e-6, far**2 - v[0] ** 2))])
                v, D = A - h2, far
            ca = np.clip((L1**2 + D**2 - L2**2) / (2 * L1 * D), -1, 1)
            K = h2 + turn(v[None] / D * L1, np.array([L.get("bend", 1) * math.acos(ca)]))[0]
            ang = lambda q: math.atan2(q[1], q[0])
            a1 = ang(K - h2) - ang(knee - hip)
            a2 = ang(A - K) - ang(ank - knee)
            a1, a2 = ((q + math.pi) % (2 * math.pi) - math.pi for q in (a1, a2))
            y = rest[:, 1]
            kb, ab = g.get("knee_soft", 0.15), g.get("ankle_soft", 0.08)
            w2 = smooth(knee[1] + kb, knee[1] - kb, y)
            w3 = smooth(ank[1] + ab, ank[1] - ab, y)
            pp, nn = np.zeros_like(P), np.zeros_like(P)
            for ww, a, o, q in ((1 - w2, a1, hip, h2), (w2 - w2 * w3, a2, knee, K), (w2 * w3, -heel, ank, A)):
                pp += ww[:, None] * (turn(rest - [*o, 0], a) + [*q, 0])
                nn += ww[:, None] * turn(N, a)
            lp += wt[:, None] * pp
            ln += wt[:, None] * nn
            tot += wt
        out = out * (1 - tot)[:, None] + lp
        nout = nout * (1 - tot)[:, None] + ln
        out[:, 2] += k.get("sway", 0) * math.sin(w * (t + k.get("sway_phase", 0.0))) * smooth(0.05 * H, 1.3 * H, out[:, 1])
        return out, nout / np.maximum(np.linalg.norm(nout, axis=1, keepdims=True), 1e-9)


def bake(cid, models, outdir):
    import bpy
    rec = json.load(open(os.path.join(HERE, "creatures.json")))[cid]
    import_model(os.path.join(models, rec.get("model", cid)))
    info = json.load(open(os.path.join(models, rec.get("model", cid), "info.json")))
    objs = visible_meshes(rec)
    if rec.get("unit"):  # a rigid model in millimetres: the bake's rays need sizes near 1
        from mathutils import Matrix
        for o in objs:
            m = Matrix.Scale(rec["unit"], 4) @ o.matrix_world
            o.parent = None
            o.data.transform(m)
            o.matrix_world = Matrix()
    table = anim_table()
    if rec.get("rest"):  # the pose the model was built in, its own animation is not used
        for o in bpy.data.objects:
            if o.type == "ARMATURE":
                o.data.pose_position = "REST"
        table = {}
    if rec.get("still_bones"):
        mute_bones(table, rec["still_bones"])
    for name, rgb in rec.get("paint", {}).items():  # glass and other materials without a usable colour
        for m in bpy.data.materials:
            if name.lower() in m.name.lower() and m.use_nodes:
                sh = next(x for x in m.node_tree.nodes if x.type == "BSDF_PRINCIPLED")
                for q in ("Base Color", "Emission Color"):
                    for l in list(sh.inputs[q].links):
                        m.node_tree.links.remove(l)
                sh.inputs["Base Color"].default_value = (*rgb, 1)
                sh.inputs["Emission Strength"].default_value = 0
    for lo, hi, rgb in rec.get("plug", []):  # a box behind open windows (world units of the model)
        lo, hi = np.array(lo, float), np.array(hi, float)
        bpy.ops.mesh.primitive_cube_add(size=1, location=(lo + hi) / 2)
        b = bpy.context.object
        b.scale = hi - lo
        bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
        b.data.uv_layers[0].name = objs[0].data.uv_layers.active.name
        m = bpy.data.materials.new("plug")
        m.use_nodes = True
        m.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (*rgb, 1)
        b.data.materials.append(m)
        objs.append(b)
    if rec.get("join"):  # one body cut into pieces by the exporter
        activate(objs[0])
        for o in objs:
            o.select_set(True)
        bpy.ops.object.join()
        objs = objs[:1]
    if rec.get("outer"):
        for o in objs:
            outer_only(o, rec)
    if not rec.get("hilo"):
        pad_images(objs)
    for sh in rec.get("shape", []):
        shape_edit(objs, sh)
    out = os.path.join(outdir, cid)
    os.makedirs(out, exist_ok=True)
    size = rec.get("tex", 512)
    source = None
    if rec.get("hilo"):
        source = []
        for o in objs:
            c = o.copy()
            c.data = o.data.copy()
            bpy.context.collection.objects.link(c)
            source.append(c)
            if rec.get("shell"):
                make_shell(o, rec)
            if rec.get("mid"):  # a million triangles once, not in every round of the loop below
                prepare_mesh(o, rec, min(1.0, rec["mid"] / len(o.data.polygons)))
    budget = rec["verts"]
    # Decimate until the split vertex count fits the budget: seams make the ratio unpredictable, so iterate.
    orig = {o.name: o.data.copy() for o in objs}
    faces = sum(len(o.data.polygons) for o in objs)
    ratio = min(1.0, budget * rec.get("first", 1.6) / faces)
    boost = rec.get("keep", {})
    for _ in range(7):
        for o in objs:
            o.data = orig[o.name].copy()
            r = ratio
            for k, mul in boost.items():
                if k.lower() in o.name.lower():
                    r = min(1.0, ratio * mul)
            prepare_mesh(o, rec, r)
            if o.name in SKIN:
                snap_skin(o)
        if rec.get("hilo") or rec.get("unwrap"):
            make_atlas_uv(objs, rec, True)
        n = len(Sampler(objs, rec).uv)
        print(f"ratio {ratio:.4f} -> {int(n)} vertices, {sum(len(o.data.polygons) for o in objs)} triangles")
        if n <= budget and (n > budget * 0.93 or ratio >= 1):
            break
        ratio = min(1.0, ratio * budget * 0.965 / n)
    arms = [o for o in bpy.data.objects if o.type == "ARMATURE"]
    for o in arms:  # high and low mesh lie on each other only in the rest pose
        o.data.pose_position = "REST"
    a = sheet(objs, size) if rec.get("sheet") else bake_albedo(objs, rec, size, None, source)
    for o in source or []:
        bpy.data.objects.remove(o)
    for o in arms:
        o.data.pose_position = "REST" if rec.get("rest") else "POSE"
    save_albedo(a, size, os.path.join(out, "albedo.webp"), rec)
    sam = Sampler(objs, rec)
    if len(sam.uv) > 65535:
        raise SystemExit("too many vertices")
    R = orient(rec)

    def read(f):
        p, n = sam.read(f)
        return p @ R.T, n @ R.T

    clips, scale, rig = [], None, None
    if rec.get("rig"):
        if "pose" in rec["rig"]:  # the statue is one moment of the model's own animation
            set_anim(table, rec["rig"]["pose"][0])
        p, n = read(rec["rig"]["pose"][1] if "pose" in rec["rig"] else None)
        p = p * (rec["height_m"] / np.ptp(p[:, 1]))
        lo, hi = p.min(0), p.max(0)
        rig = Quadruped(p - [(lo[0] + hi[0]) / 2, lo[1], (lo[2] + hi[2]) / 2], n, rec["rig"])
        scale = rec["height_m"] / np.ptp(read(rec["rig"]["pose"][1])[0][:, 1]) if "pose" in rec["rig"] else 1.0
    for c in rec["clips"]:
        if c.get("anim") is None and not table:
            lo = hi = 0
        else:
            lo, hi = set_anim(table, c.get("anim") or next(iter(table)))
        if "range" in c:
            lo, hi = c["range"]
        elif "loop" in c:
            lo, hi = find_loop(read, lo, hi, c["loop"])
        mv = rig and c.get("move")
        if mv:
            lo, hi = 0.0, 1.0
        n = c["frames"]
        fr = [lo + (hi - lo) * i / n for i in range(n + 1)] if n > 1 else [c.get("at", lo)]
        S = [rig.frame(f, mv) if mv else read(f) for f in fr]
        if mv:  # the recipe says how far a stride goes
            c.setdefault("stride", mv.get("stride", 0.0))
        pos, nrm = np.stack([s[0] for s in S]).astype(np.float64), np.stack([s[1] for s in S])
        e = pos[0].max(0) - pos[0].min(0)
        if scale is None:
            scale = rec["height_m"] / e[1] if "height_m" in rec else (rec["length_m"] / e[0] if "length_m" in rec
                                                                      else rec["span_m"] / (pos[..., 2].max() - pos[..., 2].min()))
        if not mv:
            pos *= scale
        stride = 0.0
        if n > 1:
            # Root motion out: straight drift of the whole body, then what is left of the gap spread over the cycle.
            t = np.arange(n + 1)[:, None, None] / n
            drift = (pos[-1] - pos[0]).mean(0) * np.array([1, 1 if c.get("level") else 0, 1.0])
            pos -= drift * t
            gap = pos[-1] - pos[0]
            print(f"{c['name']}: drift {drift.round(3)} m, loop gap rms {np.sqrt((gap ** 2).mean()):.4f} m of {np.ptp(pos[0], 0).max():.2f}")
            pos = (pos - gap * t)[:n]
            nrm = nrm[:n] - (nrm[n] - nrm[0]) * t[:n]
            nrm /= np.maximum(np.linalg.norm(nrm, axis=-1, keepdims=True), 1e-9)
            stride = abs(float(drift[0]))
            if c.get("stride") is not None:
                stride = c["stride"]
            elif c["name"] in ("walk", "run") and stride < 0.05 * (pos[0, :, 1].max() - pos[0, :, 1].min()):
                stride = ground_stride(pos, pos[0, :, 1].max() - pos[0, :, 1].min())
            elif stride < 0.05:
                stride = 0.0
        # Centred on the body in x and z, the lowest point of the clip on the ground.
        mid = (pos.reshape(-1, 3).min(0) + pos.reshape(-1, 3).max(0)) / 2 if n == 1 else pos.mean((0, 1))
        off = np.array([mid[0], np.percentile(pos[..., 1].min(1), 50) if rec.get("ground", True) else pos[..., 1].min(), mid[2]])
        pos -= off
        sec = c.get("seconds") or ((hi - lo) / FPS / c.get("speed", 1.0) if n > 1 else 0.0)
        clips.append((c["name"], sec, stride, pos, nrm))
        print(f"clip {c['name']}: frames {lo:.1f}..{hi:.1f} -> {n}, {sec:.2f} s, stride {stride:.2f} m")
    gz = write_tma(os.path.join(out, "mesh.tma"), sam.idx, sam.uv, clips)
    e = clips[0][3][0]
    meta = {"id": cid, "title": info["name"], "author": info["author"], "licence": info["licence"], "url": info["url"],
            "height_m": round(float(np.ptp(e[:, 1])), 2), "length_m": round(float(np.ptp(e[:, 0])), 2),
            "verts": len(sam.uv), "tris": len(sam.idx) // 3,
            "clips": [{"name": c[0], "frames": len(c[3]), "seconds": round(c[1], 3), "stride": round(c[2], 3)} for c in clips]}
    if rec.get("alpha"):
        meta["alpha"] = True
    if rec.get("note"):
        meta["note"] = rec["note"]
    json.dump(meta, open(os.path.join(out, "meta.json"), "w"), indent=1, ensure_ascii=False)
    print("RESULT", cid, "verts", meta["verts"], "tris", meta["tris"], "gz", gz)


def main():
    if "--" in sys.argv:
        a = sys.argv[sys.argv.index("--") + 1:]
        if a[0] == "inspect":
            inspect(a[1])
        else:
            bake(*a[1:4])
    elif len(sys.argv) == 4 and sys.argv[1] == "check":
        check(sys.argv[2], sys.argv[3])
    else:
        print(__doc__)


if __name__ == "__main__":
    main()
