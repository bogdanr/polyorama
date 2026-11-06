"""Turn a museum scan (OBJ) into real-size, oriented mesh arrays (plan archeology v1, M1).

    blender.sh --python prepare.py -- <item.json> <out_dir>

<item.json> is the item's build recipe (see recipes/*.json):

    {"obj": "/mnt/nvme0n1p6/hy300/archeology/src/rosetta/source/fiveHundred.obj",
     "size_cm": 114.4,          # real size along the longest axis
     "orient": "pca",           # "pca" (longest = up, thinnest = depth) or "keep" (OBJ Z up, front -Y)
     "flip_up": false, "flip_front": false, "roll_deg": 0,   # fix-ups after pca, read from views
     "yaw_deg": 0, "pitch_deg": 0,                           # extra turn after everything else
     "lods": [480000, 150000, 50000]}                        # triangle targets (capped by the scan)

Writes <out_dir>/lod<i>.npz per level: pos (N,3 float32, metres, Y up, +Z towards the viewer,
centred on the bounding box), nrm (N,3), uv (N,2), tan (N,4, only when the recipe has
"normal_map"), idx (M,3 uint32). Vertices are split where the UV or the normal differs, as the
GPU needs them. pack.py turns these into the unit's pack.
"""
import bpy, bmesh, sys, json, math, os
import numpy as np
from mathutils import Matrix

args = sys.argv[sys.argv.index("--") + 1:]
recipe = json.load(open(args[0]))
out = args[1]
os.makedirs(out, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
# The scans are Z-up in their own files: import them as they are (no axis conversion).
# OBJ (textured scans) or PLY (structured-light scans with a colour per vertex, no texture).
src = recipe.get("mesh") or recipe["obj"]
if src.lower().endswith(".ply"):
    bpy.ops.wm.ply_import(filepath=src, forward_axis="Y", up_axis="Z")
elif src.lower().endswith((".glb", ".gltf")):
    # Sketchfab downloads: glTF is Y up, front +Z; the importer turns that into Blender's Z up,
    # front -Y, so these need no axis fix-up either.
    bpy.ops.import_scene.gltf(filepath=src)
elif src.lower().endswith(".stl"):
    bpy.ops.wm.stl_import(filepath=src, forward_axis="Y", up_axis="Z")
else:
    bpy.ops.wm.obj_import(filepath=src, forward_axis="Y", up_axis="Z")
obs = [o for o in bpy.context.scene.objects if o.type == "MESH"]
for o in bpy.context.scene.objects:
    o.select_set(o.type == "MESH")
bpy.context.view_layer.objects.active = obs[0]
# glTF nodes: bake the parents' transforms in, then drop the empties.
bpy.ops.object.parent_clear(type="CLEAR_KEEP_TRANSFORM")
for o in [o for o in bpy.context.scene.objects if o.type != "MESH" or o.name in recipe.get("drop_objects", [])]:
    bpy.data.objects.remove(o)
obs = [o for o in bpy.context.scene.objects if o.type == "MESH"]
bpy.context.view_layer.objects.active = obs[0]
for o in obs:
    o.select_set(True)
if len(obs) > 1:
    bpy.ops.object.join()
ob = bpy.context.view_layer.objects.active
bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)
me = ob.data
# Sketchfab's glTF splits a scan into pieces (index buffer limits): weld them back and give the
# whole surface one outward winding. A mixed winding shows as dark shards (the wall flips the
# normal of a back-facing triangle) and breaks AO and normal bakes.
if src.lower().endswith((".glb", ".gltf")) or recipe.get("weld"):
    bm = bmesh.new(); bm.from_mesh(me)
    n0 = len(bm.verts); bm.verts.ensure_lookup_table()
    bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=1e-6 * max(bm.verts[i].co.length for i in range(0, n0, max(1, n0 // 1000))))
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    print("WELD verts", n0, "->", len(bm.verts))
    bm.to_mesh(me); bm.free(); me.update()


def verts(m):
    co = np.empty(len(m.vertices) * 3, dtype=np.float64)
    m.vertices.foreach_get("co", co)
    return co.reshape(-1, 3)


# --- Orientation: a rotation R (Blender axes in, Blender axes out: Z up, front towards -Y).
co = verts(me)
centre = (co.min(0) + co.max(0)) / 2
if recipe.get("orient", "keep") == "pca":
    c = co - co.mean(0)
    w, v = np.linalg.eigh(c[:: max(1, len(c) // 200000)].T @ c[:: max(1, len(c) // 200000)])
    # eigh: ascending. Thinnest axis -> depth (Y, towards the viewer is -Y), longest -> up (Z).
    depth, side, up = v[:, 0], v[:, 1], v[:, 2]
    if recipe.get("flip_up"):
        up = -up
    if recipe.get("flip_front"):
        depth = -depth
    side = np.cross(depth, up)  # right-handed: X = Y x Z
    R = Matrix(np.stack([side, depth, up]).tolist())  # rows: new X, Y, Z in old coordinates
else:
    R = Matrix.Identity(3)
R = (Matrix.Rotation(math.radians(recipe.get("roll_deg", 0)), 3, "Y") @ R)
R = (Matrix.Rotation(math.radians(recipe.get("yaw_deg", 0)), 3, "Z") @
     Matrix.Rotation(math.radians(recipe.get("pitch_deg", 0)), 3, "X") @ R)
M = R.to_4x4() @ Matrix.Translation(-centre)
me.transform(M)
me.update()

# yaw_fit: turn about the vertical so the footprint is the smallest box, long side to the front
# (a square vessel, a relief slab scanned at an angle). "yaw_fit": 180 flips it to its other face.
if "yaw_fit" in recipe:
    xy = verts(me)[:, :2]
    xy = xy[:: max(1, len(xy) // 100000)]
    best = None
    for a in np.radians(np.arange(0, 180, 0.5)):
        c, s_ = math.cos(a), math.sin(a)
        r = xy @ np.array([[c, s_], [-s_, c]])
        ext = r.max(0) - r.min(0)
        if best is None or ext[0] * ext[1] < best[0]:
            best = (ext[0] * ext[1], a, ext)
    a = best[1] + (math.pi / 2 if best[2][0] < best[2][1] else 0) + math.radians(recipe["yaw_fit"])
    me.transform(Matrix.Rotation(a, 4, "Z"))
    me.update()
    print("YAW_FIT %.1f deg" % math.degrees(a))

# --- A turntable or a modern plinth under the scan: cut away below clip_bottom (fraction of the height).
if recipe.get("clip_bottom"):
    co = verts(me)
    z0 = co[:, 2].min() + recipe["clip_bottom"] * (co[:, 2].max() - co[:, 2].min())
    bm = bmesh.new(); bm.from_mesh(me)
    bmesh.ops.delete(bm, geom=[v for v in bm.verts if v.co.z < z0], context="VERTS")
    bm.to_mesh(me); bm.free(); me.update()
    print("CLIPPED below", z0)

# --- Real size: the longest side becomes size_cm (or the height becomes height_cm).
co = verts(me)
lo, hi = co.min(0), co.max(0)
if "height_cm" in recipe:
    k = recipe["height_cm"] / 100.0 / float(hi[2] - lo[2])
else:
    k = recipe["size_cm"] / 100.0 / float((hi - lo).max())
me.transform(Matrix.Scale(k, 4) @ Matrix.Translation(-(lo + hi) / 2))
me.update()
co = verts(me)
dims_cm = ((co.max(0) - co.min(0)) * 100).round(1)
print("DIMS_CM x %.1f y(depth) %.1f z(up) %.1f" % tuple(dims_cm))
json.dump({"dims_cm": {"w": float(dims_cm[0]), "h": float(dims_cm[2]), "d": float(dims_cm[1])}},
          open(os.path.join(out, "dims.json"), "w"))

full_tris = sum(len(p.vertices) - 2 for p in me.polygons)
base = me.copy()


def export(m, path, tangents=None):
    """Loop-split arrays: one GPU vertex per distinct (position, uv, normal)."""
    bm = bmesh.new()
    bm.from_mesh(m)
    bmesh.ops.triangulate(bm, faces=bm.faces[:])
    bm.to_mesh(m)
    bm.free()
    if not m.has_custom_normals:
        m.shade_smooth()
    m.update()
    if hasattr(m, "calc_normals_split"):
        m.calc_normals_split()
    has_nm = bool(recipe.get("normal_map")) if tangents is None else tangents
    if has_nm:
        m.calc_tangents()
    nl = len(m.loops)
    vi = np.empty(nl, dtype=np.int64); m.loops.foreach_get("vertex_index", vi)
    uv = np.zeros(nl * 2, dtype=np.float32)
    if m.uv_layers.active is not None:
        m.uv_layers.active.data.foreach_get("uv", uv)
    # A colour per corner (sRGB bytes) when the scan has one instead of a texture.
    col = None
    ca = m.color_attributes.active_color if m.color_attributes else None
    if ca is not None:
        c = np.empty(len(ca.data) * 4, dtype=np.float32)
        ca.data.foreach_get("color_srgb", c)
        c = c.reshape(-1, 4)
        col = c[vi] if ca.domain == "POINT" else c
    nrm = np.empty(nl * 3, dtype=np.float32)
    try:
        m.corner_normals.foreach_get("vector", nrm)
    except AttributeError:
        m.loops.foreach_get("normal", nrm)
    uv = uv.reshape(-1, 2); nrm = nrm.reshape(-1, 3)
    tan = None
    if has_nm:
        t = np.empty(nl * 3, dtype=np.float32); m.loops.foreach_get("tangent", t)
        s = np.empty(nl, dtype=np.float32); m.loops.foreach_get("bitangent_sign", s)
        tan = np.concatenate([t.reshape(-1, 3), s[:, None]], 1)
    # Weld identical corners (quantised normal so smooth corners merge).
    # UVs on the GPU's 16-bit grid: decimation leaves tiny differences along shared edges.
    key = np.concatenate([vi[:, None].astype(np.float64), np.round(uv.astype(np.float64) * 65535),
                          np.round(nrm * 127).astype(np.float64)] +
                         ([np.round(tan * 127).astype(np.float64)] if tan is not None else []), 1)
    _, first, inv = np.unique(key, axis=0, return_index=True, return_inverse=True)
    pos = verts(m)[vi[first]].astype(np.float32)
    # Blender (Z up, front -Y) -> GL (Y up, front +Z): x, z, -y.
    def gl(a):
        return np.stack([a[:, 0], a[:, 2], -a[:, 1]], 1).astype(np.float32)
    arrays = {"pos": gl(pos), "nrm": gl(nrm[first]), "uv": uv[first],
              **({"col": np.round(col[first] * 255).clip(0, 255).astype(np.uint8)} if col is not None else {}),
              "idx": inv.reshape(-1, 3).astype(np.uint32)}
    if tan is not None:
        arrays["tan"] = np.concatenate([gl(tan[first, :3]), tan[first, 3:]], 1)
    np.savez(path, **arrays)
    print("LOD", path, "verts", len(first), "tris", len(arrays["idx"]))


def orient_like(m, ref):
    """Wind every triangle of the light mesh like the nearest surface of the full scan. The wall
    flips the normal of a back-facing triangle, and the AO bake shoots from the front side: a
    triangle wound the wrong way would come out dark."""
    from mathutils.bvhtree import BVHTree
    bm_ref = bmesh.new(); bm_ref.from_mesh(ref)
    tree = BVHTree.FromBMesh(bm_ref)
    bm = bmesh.new(); bm.from_mesh(m)
    bad = []
    for f in bm.faces:
        hit = tree.find_nearest(f.calc_center_median())
        if hit[1] is not None and f.normal.dot(hit[1]) < 0:
            bad.append(f)
    bmesh.ops.reverse_faces(bm, faces=bad)
    print("ORIENT reversed", len(bad), "of", len(bm.faces))
    bm.to_mesh(m); bm.free(); bm_ref.free(); m.update()


def unwrap(ob):
    """A fresh UV atlas for the light mesh: xatlas (charts packed to ~75 % of the square;
    toolchain/blender-pylib), else Blender's smart project (thousands of tiny islands on a
    decimated scan, ~40 % used)."""
    m = ob.data
    try:
        sys.path.insert(0, "/mnt/nvme0n1p6/hy300/toolchain/blender-pylib")
        import xatlas
    except ImportError:
        xatlas = None
    if xatlas is None:
        bpy.ops.object.mode_set(mode="EDIT")
        bpy.ops.mesh.select_all(action="SELECT")
        bpy.ops.uv.smart_project(angle_limit=math.radians(60), island_margin=0.004, area_weight=0.0)
        bpy.ops.object.mode_set(mode="OBJECT")
        return
    bm = bmesh.new(); bm.from_mesh(m)
    bmesh.ops.triangulate(bm, faces=bm.faces[:])
    bm.to_mesh(m); bm.free(); m.update()
    pos = verts(m).astype(np.float32)
    tri = np.empty(len(m.polygons) * 3, dtype=np.int64)
    m.polygons.foreach_get("vertices", tri)
    tri = tri.reshape(-1, 3).astype(np.uint32)
    atlas = xatlas.Atlas()
    atlas.add_mesh(pos, tri)
    co = xatlas.ChartOptions(); co.max_iterations = 2
    po = xatlas.PackOptions(); po.padding = 4; po.resolution = 4096; po.bilinear = True; po.rotate_charts = True
    atlas.generate(co, po)
    vmap, idx, uvs = atlas[0]
    # Corner UVs in the mesh's own (unchanged) triangles: xatlas keeps the triangle order.
    uv_corner = uvs[idx.reshape(-1)]
    assert (vmap[idx].reshape(-1, 3) == tri).all()
    layer = m.uv_layers[0] if m.uv_layers else m.uv_layers.new(name="uv")
    layer.data.foreach_set("uv", uv_corner.astype(np.float32).reshape(-1))
    m.update()
    print("UNWRAP xatlas charts", atlas.chart_count, "utilisation", atlas.utilization)


def bake(cfg):
    """
    The one mesh the wall draws (owner 2026-11-06: one level of detail): the scan decimated to
    cfg["tris"], keeping its UVs (or unwrapped fresh when it has none), and the full scan's relief
    baked into an object-space normal map on it (Cycles, selected to active; Blender axes, the
    shader turns them into GL's). A scan coloured per
    vertex also gets its colour baked into an albedo texture. Writes mesh.npz, normal.png [, albedo.png].
    """
    px = int(cfg.get("px", 4096))
    size = float(max(dims_cm)) / 100
    hi = bpy.data.objects.new("hi", base.copy())
    bpy.context.scene.collection.objects.link(hi)
    if not hi.data.has_custom_normals:
        hi.data.shade_smooth()
    lo_src = base.copy()
    lo = bpy.data.objects.new("lo", lo_src)
    bpy.context.scene.collection.objects.link(lo)
    bpy.context.view_layer.objects.active = lo
    with bpy.context.temp_override(object=lo, active_object=lo):
        bpy.ops.mesh.customdata_custom_splitnormals_clear()
    mod = lo.modifiers.new("dec", "DECIMATE")
    mod.ratio = min(1.0, cfg["tris"] / full_tris)
    mod.use_collapse_triangulate = True
    dg = bpy.context.evaluated_depsgraph_get()
    lo_mesh = bpy.data.meshes.new_from_object(lo.evaluated_get(dg))
    lo.modifiers.clear()
    lo.data = lo_mesh
    orient_like(lo_mesh, hi.data)
    lo_mesh.shade_smooth()
    vertex_colour = bool(base.color_attributes) and not recipe.get("albedo") and "colour" not in recipe
    # "albedo": "rebake" = the scan's own materials (a glTF download: any number of textures,
    # its own UV layout) baked onto the light mesh. "colour": "#rrggbb" = an untextured scan (a
    # plaster cast, a marble, a structured-light scan): that colour, darkened by the full scan's
    # ambient occlusion, so its folds and carvings read under the room's lights.
    rebake = recipe.get("albedo") == "rebake"
    flat = recipe.get("colour")
    if lo_mesh.uv_layers.active is None or vertex_colour or rebake or flat:
        # No usable UVs (a scan coloured per vertex): unwrap the light mesh.
        while lo_mesh.uv_layers:
            lo_mesh.uv_layers.remove(lo_mesh.uv_layers[0])
        lo_mesh.uv_layers.new(name="uv")
        for o in bpy.context.scene.objects:
            o.select_set(False)
        lo.select_set(True)
        bpy.context.view_layer.objects.active = lo
        unwrap(lo)

    def target(name, colour):
        img = bpy.data.images.new(name, px, px, alpha=False, float_buffer=False)
        img.colorspace_settings.name = "sRGB" if colour else "Non-Color"
        mat = bpy.data.materials.new("bake_" + name)
        mat.use_nodes = True
        node = mat.node_tree.nodes.new("ShaderNodeTexImage")
        node.image = img
        mat.node_tree.nodes.active = node
        lo_mesh.materials.clear()
        lo_mesh.materials.append(mat)
        return img

    if vertex_colour:
        # The high scan's colour attribute as its base colour, so a DIFFUSE/COLOR bake reads it.
        m = bpy.data.materials.new("hi_col")
        m.use_nodes = True
        nt = m.node_tree
        ca = nt.nodes.new("ShaderNodeVertexColor")
        ca.layer_name = base.color_attributes.active_color.name
        nt.links.new(ca.outputs["Color"], nt.nodes["Principled BSDF"].inputs["Base Color"])
        hi.data.materials.clear()
        hi.data.materials.append(m)

    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.samples = 1
    sc.render.bake.use_selected_to_active = True
    sc.render.bake.cage_extrusion = size * 0.004
    sc.render.bake.max_ray_distance = size * 0.012
    sc.render.bake.margin = 8
    for o in sc.objects:
        o.select_set(False)
    hi.select_set(True)
    lo.select_set(True)
    bpy.context.view_layer.objects.active = lo

    # Object space (owner 2026-11-06: native 1080p on the HY450): the shader reads the normal
    # straight from the map, no per-pixel tangent frame; the mesh is rigid, so nothing is lost.
    if rebake or flat:
        # The light mesh must not shade the scan it lies inside (AO rays, bounce).
        lo.visible_diffuse = lo.visible_glossy = lo.visible_shadow = lo.visible_transmission = False
    img = target("normal", colour=False)
    bpy.ops.object.bake(type="NORMAL", normal_space="OBJECT")
    img.filepath_raw = os.path.join(out, "normal.png"); img.file_format = "PNG"; img.save()
    print("BAKED normal", px)
    if rebake:
        # Sketchfab's glTF exports are often unlit (emission + transparency mix): rewire every
        # material of the scan to a plain Principled BSDF whose base colour is its texture, so a
        # DIFFUSE/COLOR bake reads it.
        for m in hi.data.materials:
            if m is None or not m.use_nodes:
                continue
            nt = m.node_tree
            tex = next((n for n in nt.nodes if n.type == "TEX_IMAGE" and n.image), None)
            bsdf = next((n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"), None)
            col = list(bsdf.inputs["Base Color"].default_value) if bsdf else [0.8, 0.8, 0.8, 1]
            image = tex.image if tex else None
            nt.nodes.clear()  # (node references die with the removal: rebuild from the image)
            bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
            outn = nt.nodes.new("ShaderNodeOutputMaterial")
            nt.links.new(bsdf.outputs[0], outn.inputs["Surface"])
            if image:
                tex = nt.nodes.new("ShaderNodeTexImage")
                tex.image = image
                nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
            else:
                bsdf.inputs["Base Color"].default_value = col
            print("MATERIAL", m.name, "texture" if image else "colour")
    if vertex_colour or rebake:
        img = target("albedo", colour=True)
        bpy.ops.object.bake(type="DIFFUSE", pass_filter={"COLOR"})
        img.filepath_raw = os.path.join(out, "albedo.png"); img.file_format = "PNG"; img.save()
        print("BAKED albedo", px)
    if flat:
        apx = int(cfg.get("albedo_px", 2048))
        # Ambient occlusion per light-mesh vertex: rays over the hemisphere of its normal against
        # the full scan (a BVH), then colour x AO baked into the texture through a vertex colour.
        # (Cycles' AO bake came out black or white per UV chart on these scans.)
        from mathutils import Vector
        from mathutils.bvhtree import BVHTree
        bm_hi = bmesh.new(); bm_hi.from_mesh(hi.data)
        tree = BVHTree.FromBMesh(bm_hi)
        n_rays = int(cfg.get("ao_samples", 48))
        reach = size * float(cfg.get("ao_reach", 0.08))
        rng = np.random.default_rng(1)
        u1, u2 = rng.random(n_rays), rng.random(n_rays)
        local = np.stack([np.sqrt(u1) * np.cos(2 * np.pi * u2), np.sqrt(u1) * np.sin(2 * np.pi * u2), np.sqrt(1 - u1)], 1)
        lo_mesh.update()
        co = verts(lo_mesh)
        nv = np.empty(len(lo_mesh.vertices) * 3); lo_mesh.vertices.foreach_get("normal", nv); nv = nv.reshape(-1, 3)
        eps = size * 2e-4
        ao = np.empty(len(co), np.float32)
        for i in range(len(co)):
            n = nv[i]
            t = np.cross(n, [0, 0, 1] if abs(n[2]) < 0.9 else [1, 0, 0]); t /= np.linalg.norm(t)
            dirs = local[:, :1] * t + local[:, 1:2] * np.cross(n, t) + local[:, 2:] * n
            o = Vector(co[i] + n * eps)
            hits = sum(1 for d in dirs if tree.ray_cast(o, Vector(d), reach)[0] is not None)
            ao[i] = 1 - hits / n_rays
        bm_hi.free()
        # Two passes of neighbour averaging: a scan's holes and spikes leave single dark vertices.
        ed = np.empty(len(lo_mesh.edges) * 2, dtype=np.int64); lo_mesh.edges.foreach_get("vertices", ed)
        ed = ed.reshape(-1, 2)
        for _ in range(2):
            acc = ao.astype(np.float64).copy(); cnt = np.ones(len(ao))
            np.add.at(acc, ed[:, 0], ao[ed[:, 1]]); np.add.at(acc, ed[:, 1], ao[ed[:, 0]])
            np.add.at(cnt, ed[:, 0], 1); np.add.at(cnt, ed[:, 1], 1)
            ao = (acc / cnt).astype(np.float32)
        c = np.array([int(flat[i:i + 2], 16) for i in (1, 3, 5)], np.float32) / 255
        floor = float(cfg.get("ao_floor", 0.35))
        rgb = c[None, :] * (floor + (1 - floor) * ao[:, None])  # sRGB
        ca = lo_mesh.color_attributes.new("ao", "FLOAT_COLOR", "POINT")
        lin = np.where(rgb <= 0.04045, rgb / 12.92, ((rgb + 0.055) / 1.055) ** 2.4)
        ca.data.foreach_set("color", np.concatenate([lin, np.ones((len(co), 1))], 1).astype(np.float32).reshape(-1))
        img = target("albedo", colour=True)
        if apx != px:
            img.scale(apx, apx)
        mat = lo_mesh.materials[0]; nt = mat.node_tree
        vc = nt.nodes.new("ShaderNodeVertexColor"); vc.layer_name = "ao"
        nt.links.new(vc.outputs["Color"], nt.nodes["Principled BSDF"].inputs["Base Color"])
        nt.nodes.active = next(n for n in nt.nodes if n.type == "TEX_IMAGE")
        hi.hide_render = True
        hi.select_set(False)
        sc.render.bake.use_selected_to_active = False
        bpy.ops.object.bake(type="DIFFUSE", pass_filter={"COLOR"}, margin=8)
        img.filepath_raw = os.path.join(out, "albedo.png"); img.file_format = "PNG"; img.save()
        lo_mesh.color_attributes.remove(lo_mesh.color_attributes["ao"])
        print("BAKED ao albedo", apx, "mean ao %.2f" % float(ao.mean()))
    m = lo_mesh.copy()
    if m.color_attributes:
        while m.color_attributes:
            m.color_attributes.remove(m.color_attributes[0])
    export(m, os.path.join(out, "mesh.npz"), tangents=False)
    json.dump({"normal_space": "object"}, open(os.path.join(out, "bake.json"), "w"))


if recipe.get("bake") and os.environ.get("ARCH_LODS", "1") == "1":
    bake(recipe["bake"])

for i, target in enumerate(recipe.get("lods", [full_tris]) if os.environ.get("ARCH_LODS", "1") == "1" and not recipe.get("bake") else []):
    m = base.copy()
    o = bpy.data.objects.new("lod%d" % i, m)
    bpy.context.scene.collection.objects.link(o)
    if target < full_tris * 0.98:
        bpy.context.view_layer.objects.active = o
        # The scan's per-corner normals don't survive a collapse (every corner ends up different
        # and no vertex can be shared): drop them, smooth shading rebuilds them from the shape.
        with bpy.context.temp_override(object=o, active_object=o):
            bpy.ops.mesh.customdata_custom_splitnormals_clear()
        mod = o.modifiers.new("dec", "DECIMATE")
        mod.ratio = target / full_tris
        mod.use_collapse_triangulate = True
        dg = bpy.context.evaluated_depsgraph_get()
        m = bpy.data.meshes.new_from_object(o.evaluated_get(dg))
    export(m, os.path.join(out, "lod%d.npz" % i))


# --- Preview: the oriented, real-size scan from the front and the right (Workbench, textured), so
# the recipe's flips/roll can be checked by eye before packing.
if os.environ.get("ARCH_PREVIEW", "1") == "1":
    o = bpy.data.objects.new("preview", base)
    bpy.context.scene.collection.objects.link(o)
    sc = bpy.context.scene
    sc.render.engine = "BLENDER_WORKBENCH"
    sc.display.shading.color_type = "VERTEX" if base.color_attributes else "TEXTURE"
    sc.display.shading.light = "STUDIO"
    sc.render.resolution_x = sc.render.resolution_y = 768
    sc.world = bpy.data.worlds.new("w"); sc.world.color = (0, 0, 0)
    cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam"))
    sc.collection.objects.link(cam); sc.camera = cam
    cam.data.type = "ORTHO"
    cam.data.ortho_scale = float(max(dims_cm)) / 100 * 1.1
    for name, loc, rot in (("front", (0, -5, 0), (90, 0, 0)), ("right", (5, 0, 0), (90, 0, 90))):
        cam.location = loc
        cam.rotation_euler = [math.radians(v) for v in rot]
        sc.render.filepath = os.path.join(out, "preview_%s.png" % name)
        bpy.ops.render.render(write_still=True)
