"""Render one static cemetery prop (headstone, cross, obelisk, dead tree) in moonlight.

Headless, Blender 4.2 LTS on DATA (never in git):

    blender -b --factory-startup --python render_prop.py -- --model M.glb --out DIR \
        [--yaw DEG] [--tilt-x DEG] [--tilt-y DEG] [--objects a,b] [--drop-mats REGEX] \
        [--zcut M] [--keep-largest] [--px 1400] [--samples 64] [--exposure 0] \
        [--preview]

Look (plan cemetery v3, Phase 3): pure black world, ORTHOGRAPHIC camera looking along +Y
(horizontal, no pitch, so the base of the object is the bottom edge of the sprite), lit by
  * moon : a cold sun lamp from the upper LEFT and slightly BEHIND -> bright left outline
  * fill : a very weak cold area light from the front, just enough for stone grain / bark
The app mirrors sprites so the rim always faces its moon, so the rim is always on the left here.

Options
  --yaw / --tilt-x / --tilt-y  turn the model before framing (scans arrive in any orientation)
  --objects                    keep only these mesh objects
  --drop-mats REGEX            delete faces whose material name matches (leaves, base patches)
  --zcut M                     delete everything below M metres above the lowest point
                               (scans that include a patch of ground)
  --keep-largest               after the cut, keep only the largest loose part (debris)
  --preview                    4 small views (yaw 0/90/180/270), 8 spp, to pick --yaw

Writes DIR/beauty_0001.png (RGBA, straight alpha) + DIR/meta.json (anchor = projected base).
"""
import bpy, bmesh, sys, os, json, math, re, argparse
from mathutils import Vector, Matrix

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--model", required=True)
ap.add_argument("--out", required=True)
ap.add_argument("--objects", default="")
ap.add_argument("--drop-mats", default="")
ap.add_argument("--yaw", type=float, default=0.0)
ap.add_argument("--tilt-x", type=float, default=0.0)
ap.add_argument("--tilt-y", type=float, default=0.0)
ap.add_argument("--zcut", type=float, default=0.0)
ap.add_argument("--keep-largest", action="store_true")
ap.add_argument("--px", type=int, default=1400)            # long side of the render
ap.add_argument("--samples", type=int, default=64)
ap.add_argument("--threads", type=int, default=6)         # shared host: never all cores
ap.add_argument("--margin", type=float, default=0.04)
ap.add_argument("--exposure", type=float, default=0.0)
ap.add_argument("--moon", type=float, default=14.0)         # sun strength (W/m2)
ap.add_argument("--fill", type=float, default=1.4)         # multiplier on the front fill
ap.add_argument("--moon-az", type=float, default=5.0)     # degrees behind the object plane
ap.add_argument("--moon-el", type=float, default=35.0)     # elevation
ap.add_argument("--denoise", type=int, default=1)
ap.add_argument("--rough", type=float, default=-1.0)       # force roughness (scans: 0.9)
ap.add_argument("--stone", type=float, default=-1.0)       # AO-only scan: grey albedo level
ap.add_argument("--preview", action="store_true")
ap.add_argument("--passes", action="store_true")   # round 2: albedo x AO + camera normals (npz)
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
ext = os.path.splitext(a.model)[1].lower()
if ext in (".glb", ".gltf"):
    bpy.ops.import_scene.gltf(filepath=a.model)
elif ext == ".fbx":
    bpy.ops.import_scene.fbx(filepath=a.model)
elif ext == ".obj":
    bpy.ops.wm.obj_import(filepath=a.model)
elif ext == ".blend":
    bpy.ops.wm.open_mainfile(filepath=a.model)
else:
    sys.exit("unsupported model: " + ext)
scene = bpy.context.scene

want = [n for n in a.objects.split(",") if n]
for o in list(scene.objects):
    if o.type in ("CAMERA", "LIGHT") or (o.type == "MESH" and want and o.name not in want):
        bpy.data.objects.remove(o, do_unlink=True)
meshes = [o for o in scene.objects if o.type == "MESH" and len(o.data.polygons) > 200]
for o in scene.objects:
    if o.type == "MESH" and o not in meshes:
        o.hide_render = True
if not meshes:
    sys.exit("no meshes")

# Bake every transform into the vertices (one flat list of meshes in world space).
bpy.context.view_layer.update()
for o in meshes:
    mw = o.matrix_world.copy()
    o.parent = None
    o.data = o.data.copy()  # instances share data: make it single-user before baking
    o.data.transform(mw)
    o.matrix_world = Matrix.Identity(4)
rot = (Matrix.Rotation(math.radians(a.yaw), 4, "Z") @
       Matrix.Rotation(math.radians(a.tilt_y), 4, "Y") @
       Matrix.Rotation(math.radians(a.tilt_x), 4, "X"))
for o in meshes:
    o.data.transform(rot)

drop = re.compile(a.drop_mats, re.I) if a.drop_mats else None


def bbox(objs):
    xs, ys, zs = [], [], []
    for o in objs:
        for v in o.data.vertices:
            xs.append(v.co.x); ys.append(v.co.y); zs.append(v.co.z)
    return Vector((min(xs), min(ys), min(zs))), Vector((max(xs), max(ys), max(zs)))


lo, hi = bbox(meshes)
zcut = lo.z + a.zcut if a.zcut > 0 else None
for o in meshes:
    bm = bmesh.new(); bm.from_mesh(o.data)
    kill = []
    if drop:
        bad = {i for i, m in enumerate(o.data.materials) if m and drop.search(m.name)}
        kill += [f for f in bm.faces if f.material_index in bad]
    if kill:
        bmesh.ops.delete(bm, geom=list(set(kill)), context="FACES")
    if zcut is not None:
        geom = bm.verts[:] + bm.edges[:] + bm.faces[:]
        bmesh.ops.bisect_plane(bm, geom=geom, plane_co=(0, 0, zcut), plane_no=(0, 0, 1),
                               clear_inner=True)
    bm.to_mesh(o.data); bm.free()
meshes = [o for o in meshes if len(o.data.polygons) > 0]

if a.keep_largest:
    # Connected components per object (numpy label propagation over edges, fast on 1M verts);
    # drop components whose bounding box is < 25 % of the largest one (scan debris, grass).
    import numpy as np
    comps = []  # (obj, labels, coords)
    for o in meshes:
        me = o.data
        n = len(me.vertices)
        co = np.empty(n * 3, np.float32); me.vertices.foreach_get("co", co); co = co.reshape(-1, 3)
        ed = np.empty(len(me.edges) * 2, np.int64); me.edges.foreach_get("vertices", ed)
        # Scans are often triangle soups split at UV seams: weld by position first.
        _, pid = np.unique(np.round(co / (1e-4 * float(np.ptp(co, 0).max())))
                           .astype(np.int64), axis=0, return_inverse=True)
        pid = pid.ravel()
        u, v = pid[ed[0::2]], pid[ed[1::2]]
        lab = np.arange(pid.max() + 1)
        while True:
            old = lab.copy()
            np.minimum.at(lab, u, lab[v]); np.minimum.at(lab, v, lab[u])
            lab = lab[lab]
            if np.array_equal(lab, old):
                break
        comps.append((o, lab[pid], co))
    diags = {}
    for i, (o, lab, co) in enumerate(comps):
        order = np.argsort(lab, kind="stable"); sl = lab[order]
        cuts = np.flatnonzero(np.diff(sl)) + 1
        for grp in np.split(order, cuts):
            d = float(np.linalg.norm(co[grp].max(0) - co[grp].min(0)))
            diags[(i, int(lab[grp[0]]))] = d
    dmax = max(diags.values())
    for i, (o, lab, co) in enumerate(comps):
        keep = np.array([diags[(i, int(l))] > 0.25 * dmax for l in lab])
        bm = bmesh.new(); bm.from_mesh(o.data); bm.verts.ensure_lookup_table()
        bmesh.ops.delete(bm, geom=[bm.verts[j] for j in np.flatnonzero(~keep)], context="VERTS")
        bm.to_mesh(o.data); bm.free()
    meshes = [o for o in meshes if len(o.data.polygons) > 0]

# Centre on the footprint, base on z = 0.
lo, hi = bbox(meshes)
off = Vector(((lo.x + hi.x) / 2, (lo.y + hi.y) / 2, lo.z))
for o in meshes:
    o.data.transform(Matrix.Translation(-off))
lo, hi = bbox(meshes)
size = hi - lo
print("PROP_SIZE %.3f %.3f %.3f" % tuple(size))
s = max(size.x, size.y, size.z)

# glTF "unlit" materials (KHR_materials_unlit -> emission + transparent mix in Blender) would
# render self-lit and give an empty diffuse-colour pass: rebuild them as a Principled BSDF that
# keeps the texture (colour, and alpha when the material used it for cut-outs).
for m in {s_.material for o in meshes for s_ in o.material_slots if s_.material}:
    if not m.use_nodes:
        continue
    nt = m.node_tree
    if any(n_.type == "BSDF_PRINCIPLED" for n_ in nt.nodes):
        continue
    img = next((n_ for n_ in nt.nodes if n_.type == "TEX_IMAGE"), None)
    out = next((n_ for n_ in nt.nodes if n_.type == "OUTPUT_MATERIAL"), None)
    if img is None or out is None:
        continue
    used_alpha = any(l.from_node == img and l.from_socket.name == "Alpha" for l in nt.links)
    b = nt.nodes.new("ShaderNodeBsdfPrincipled")
    nt.links.new(img.outputs["Color"], b.inputs["Base Color"])
    if used_alpha:
        nt.links.new(img.outputs["Alpha"], b.inputs["Alpha"])
    b.inputs["Roughness"].default_value = 0.8
    nt.links.new(b.outputs[0], out.inputs["Surface"])
    print("PROP_UNLIT_FIXED", m.name, "alpha" if used_alpha else "")

if a.rough >= 0:
    for m in {s.material for o in meshes for s in o.material_slots if s.material}:
        if m.use_nodes:
            for n in m.node_tree.nodes:
                if n.type == "BSDF_PRINCIPLED":
                    r = n.inputs["Roughness"]
                    for l in list(r.links):
                        m.node_tree.links.remove(l)
                    r.default_value = a.rough
                    if "Specular IOR Level" in n.inputs:
                        n.inputs["Specular IOR Level"].default_value = 0.3

if a.stone >= 0:
    # AO-only scans (the Cavan3D / Drumgoon Hill set ships just an occlusion map): give them a
    # weathered stone albedo = grey * lichen blotches * fine grain * the scan's own AO.
    for m in {s.material for o in meshes for s in o.material_slots if s.material}:
        nt = m.node_tree
        bsdf = [n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"][0]
        img = next((n for n in nt.nodes if n.type == "TEX_IMAGE"), None)
        tc = nt.nodes.new("ShaderNodeTexCoord")
        mp = nt.nodes.new("ShaderNodeMapping"); mp.inputs["Scale"].default_value = (1 / s,) * 3
        nt.links.new(tc.outputs["Object"], mp.inputs["Vector"])
        big = nt.nodes.new("ShaderNodeTexNoise"); big.inputs["Scale"].default_value = 4.0
        big.inputs["Detail"].default_value = 6.0
        nt.links.new(mp.outputs[0], big.inputs["Vector"])
        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.color_ramp.elements[0].position = 0.42
        ramp.color_ramp.elements[0].color = (0.11, 0.13, 0.09, 1)   # lichen / grime
        ramp.color_ramp.elements[1].position = 0.62
        g = a.stone
        ramp.color_ramp.elements[1].color = (g, g * 0.98, g * 0.93, 1)
        nt.links.new(big.outputs["Fac"], ramp.inputs["Fac"])
        fine = nt.nodes.new("ShaderNodeTexNoise"); fine.inputs["Scale"].default_value = 90.0
        fine.inputs["Detail"].default_value = 2.0
        nt.links.new(mp.outputs[0], fine.inputs["Vector"])
        fr = nt.nodes.new("ShaderNodeMapRange"); fr.inputs["To Min"].default_value = 0.7
        nt.links.new(fine.outputs["Fac"], fr.inputs["Value"])
        mul = nt.nodes.new("ShaderNodeMix"); mul.data_type = "RGBA"; mul.blend_type = "MULTIPLY"
        mul.inputs["Factor"].default_value = 1.0
        nt.links.new(ramp.outputs["Color"], mul.inputs[6])
        nt.links.new(fr.outputs["Result"], mul.inputs[7])
        out = mul.outputs[2]
        if img is not None:
            sep = nt.nodes.new("ShaderNodeSeparateColor")
            nt.links.new(img.outputs["Color"], sep.inputs["Color"])
            pw = nt.nodes.new("ShaderNodeMath"); pw.operation = "POWER"
            pw.inputs[1].default_value = 1.6
            nt.links.new(sep.outputs["Red"], pw.inputs[0])
            m2 = nt.nodes.new("ShaderNodeMix"); m2.data_type = "RGBA"; m2.blend_type = "MULTIPLY"
            m2.inputs["Factor"].default_value = 1.0
            nt.links.new(out, m2.inputs[6]); nt.links.new(pw.outputs[0], m2.inputs[7])
            out = m2.outputs[2]
        nt.links.new(out, bsdf.inputs["Base Color"])
        for l in list(bsdf.inputs["Roughness"].links) + list(bsdf.inputs["Metallic"].links):
            nt.links.remove(l)
        bsdf.inputs["Roughness"].default_value = 0.85
        bsdf.inputs["Metallic"].default_value = 0.0

# Camera: ortho, horizontal, looking along +Y (image right = +X, up = +Z).
cam_d = bpy.data.cameras.new("cam"); cam_d.type = "ORTHO"
cam = bpy.data.objects.new("cam", cam_d); scene.collection.objects.link(cam); scene.camera = cam
s = max(size.x, size.y, size.z)
dist = 3 * s + 2
centre = Vector((0, 0, size.z / 2))
cam.location = centre + Vector((0, -dist, 0))
cam.rotation_euler = (math.pi / 2, 0, 0)
cam_d.clip_start = 0.01; cam_d.clip_end = 2 * dist + 4 * s
scene.render.resolution_percentage = 100


def frame_for(w_m, h_m, px):
    w_m *= 1 + 2 * a.margin; h_m *= 1 + 2 * a.margin
    if w_m >= h_m:
        scene.render.resolution_x, scene.render.resolution_y = px, max(8, round(px * h_m / w_m))
    else:
        scene.render.resolution_x, scene.render.resolution_y = max(8, round(px * w_m / h_m)), px
    cam_d.ortho_scale = max(w_m, h_m)


# Lights: moon (sun lamp) from upper-left-behind, weak cold fill from the front.
def sun(name, direction_to_light, strength, colour, angle_deg):
    L = bpy.data.lights.new(name, "SUN"); L.energy = strength; L.color = colour
    L.angle = math.radians(angle_deg)
    o = bpy.data.objects.new(name, L); scene.collection.objects.link(o)
    o.rotation_euler = (-Vector(direction_to_light)).to_track_quat("-Z", "Y").to_euler()
    return o


az, el = math.radians(a.moon_az), math.radians(a.moon_el)
# Light from -X (left), +Y (behind the object, camera is at -Y), up.
moon_dir = Vector((-math.cos(el) * math.cos(az), math.cos(el) * math.sin(az), math.sin(el)))
sun("moon", moon_dir, a.moon, (0.78, 0.87, 1.0), 1.0)
# Fill: large area light near the camera, a bit to the left and above.
F = bpy.data.lights.new("fill", "AREA"); F.size = 2 * s; F.color = (0.62, 0.72, 0.95)
F.energy = 18.0 * s * s * a.fill
fo = bpy.data.objects.new("fill", F); scene.collection.objects.link(fo)
fo.location = centre + Vector((-0.6 * s, -2.5 * s, 0.8 * s))
fo.rotation_euler = (centre - fo.location).to_track_quat("-Z", "Y").to_euler()

world = bpy.data.worlds.new("black"); world.use_nodes = True
world.node_tree.nodes["Background"].inputs[1].default_value = 0.0
scene.world = world
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 8 if a.preview else a.samples
scene.cycles.use_denoising = bool(a.denoise) and not a.preview
scene.cycles.max_bounces = 4
scene.cycles.pixel_filter_type = "BLACKMAN_HARRIS"
scene.cycles.filter_width = 1.0
scene.render.threads_mode = "FIXED"; scene.render.threads = a.threads
scene.render.film_transparent = True
scene.view_settings.view_transform = "AgX"
scene.view_settings.look = "AgX - Medium High Contrast"
scene.view_settings.exposure = a.exposure
scene.render.image_settings.file_format = "PNG"
scene.render.image_settings.color_mode = "RGBA"
scene.render.image_settings.color_depth = "8"

if a.preview:
    root = bpy.data.objects.new("root", None); scene.collection.objects.link(root)
    for o in meshes:
        o.parent = root
    r = math.hypot(size.x, size.y)
    frame_for(r, size.z, 360)
    for i, yaw in enumerate((0, 90, 180, 270)):
        root.rotation_euler.z = math.radians(yaw)
        scene.render.filepath = os.path.join(a.out, "preview_%03d.png" % yaw)
        bpy.ops.render.render(write_still=True)
    print("PROP_PREVIEW_OK")
    sys.exit(0)

frame_for(size.x, size.z, a.px)
if not a.passes:
    scene.render.filepath = os.path.join(a.out, "beauty_0001.png")
    bpy.ops.render.render(write_still=True)
else:
    # Unlit passes for the app's own relighting: diffuse colour x AO pass, camera-space normals
    # (x right, y up, z towards the camera), alpha. No lights are needed for these passes.
    import numpy as np
    for o in [o for o in scene.objects if o.type == "LIGHT"]:
        bpy.data.objects.remove(o, do_unlink=True)
    scene.view_settings.view_transform = "Standard"; scene.view_settings.look = "None"
    scene.cycles.use_denoising = False
    scene.world.light_settings.distance = 0.15 * s
    vl = scene.view_layers[0]
    vl.use_pass_diffuse_color = True; vl.use_pass_ambient_occlusion = True; vl.use_pass_normal = True
    scene.use_nodes = True
    nt = scene.node_tree; nt.nodes.clear()
    rl = nt.nodes.new("CompositorNodeRLayers")
    cp = nt.nodes.new("CompositorNodeComposite"); nt.links.new(rl.outputs["Image"], cp.inputs[0])
    for name, sock in (("diff", "DiffCol"), ("ao", "AO"), ("nrm", "Normal"), ("img", "Image")):
        f = nt.nodes.new("CompositorNodeOutputFile"); f.base_path = a.out
        f.file_slots[0].path = name + "_"
        f.format.file_format = "OPEN_EXR"; f.format.color_depth = "16"
        f.format.color_mode = "RGBA" if name == "img" else "RGB"
        nt.links.new(rl.outputs[sock], f.inputs[0])
    scene.frame_set(1)
    bpy.ops.render.render(write_still=False)
    W, H = scene.render.resolution_x, scene.render.resolution_y
    d = {}
    for name in ("diff", "ao", "nrm", "img"):
        pth = os.path.join(a.out, "%s_0001.exr" % name)
        im = bpy.data.images.load(pth)
        d[name] = np.array(im.pixels[:], np.float32).reshape(H, W, 4)[::-1]
        bpy.data.images.remove(im); os.remove(pth)
    nw = d["nrm"][..., :3]
    np.savez_compressed(os.path.join(a.out, "f_0001.npz"),
                        albedo=(d["diff"][..., :3] * np.clip(d["ao"][..., :1], 0, 1)).astype(np.float16),
                        normal=np.stack([nw[..., 0], nw[..., 2], -nw[..., 1]], -1).astype(np.float16),
                        alpha=d["img"][..., 3].astype(np.float16))

from bpy_extras.object_utils import world_to_camera_view
bp = world_to_camera_view(scene, cam, Vector((0, 0, 0)))
W, H = scene.render.resolution_x, scene.render.resolution_y
json.dump({"px": [W, H], "anchor_px": [bp.x * W, (1 - bp.y) * H], "size_m": list(size),
           "frames": 1, "settings": vars(a)},
          open(os.path.join(a.out, "meta.json"), "w"), indent=1)
print("PROP_RENDER_OK", W, H)
