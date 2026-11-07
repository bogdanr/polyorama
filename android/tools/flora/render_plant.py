"""Render one downloaded plant model as a Polyorama flora sprite (plan flora-jungle-night v3, S0.3).

Run headless with Blender 4.2 LTS (toolchain on the DATA partition, never in git):

    blender -b <model.blend> --python render_plant.py -- --out <dir> [options]
    blender -b --python render_plant.py -- --model <model.glb|.gltf|.fbx|.obj> --out <dir> [options]

Options: [--objects name1,name2] [--px 1024] [--samples 96] [--threads 6] [--gloss 0.6]
[--yaw 0] [--pitch 12] [--height-m 6.5] [--rig ref4|night|day]. `blender -b model.glb` does not open a
GLB (only .blend files open that way), hence --model. Sketchfab models come in any scale:
--height-m scales the plant to its real height, which the wall layout uses (plan flora-jungle v4).

Rig `night` (plan flora-jungle v4, P2; one rig for every element so the forest is lit as one place):
a cool moon key high to the side with crisp shadows, a weak cool back light through the leaves, a
dim blue sky fill and a faint warm bounce from the ground. No glow from below.

Rig `day` (plan flora-jungle v4, J12: the Forest by day): a warm sun high to the front-left with
crisp shadows, a bright blue-white sky fill so the shadowed side keeps its bark and needles, and a
weak green bounce from the moss. The wall adds the sun patches.

Rig `ref4` (v3): look = reference ref4 (owner's best image): pure black world, a large soft key from the front-top
that puts a wet sheen on the leaves, a weak warm glow from the ground at the base, AgX tone curve.
The plant is framed whole with a margin, never cut.

Writes into <dir>:
  beauty.png  RGBA, straight alpha, the lit plant (transparent background)
  depth.png   16-bit grey, camera distance normalised to the plant's depth range
  index.png   8-bit grey, one value per object/part (motion phase source for the mask tool)
  meta.json   framing: pixel size, plant base point (px), metres per pixel, objects, licence
"""
import bpy, sys, json, math, os, argparse
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--out", required=True)
ap.add_argument("--objects", default="")
ap.add_argument("--px", type=int, default=1024)        # long side of the sprite
ap.add_argument("--samples", type=int, default=96)
ap.add_argument("--threads", type=int, default=6)      # the host is shared: never all cores
ap.add_argument("--gloss", type=float, default=0.35)    # 0 = model's roughness, 1 = mirror-wet
ap.add_argument("--yaw", type=float, default=0.0)      # turn the plant (degrees)
ap.add_argument("--pitch", type=float, default=12.0)   # camera looks down this much
ap.add_argument("--margin", type=float, default=0.16)  # empty border around the plant
ap.add_argument("--exposure", type=float, default=-2.5)  # EV; the rig below is tuned by this
ap.add_argument("--glow", type=float, default=1.0)     # multiplier on the warm ground glow
ap.add_argument("--licence", default="")
ap.add_argument("--model", default="")                # import this file into an empty scene
ap.add_argument("--height-m", type=float, default=0.0)  # scale the plant to this real height
ap.add_argument("--rig", default="ref4", choices=["ref4", "night", "day"])
ap.add_argument("--prune-below", type=float, default=0.0)  # drop branches below this height fraction
ap.add_argument("--bark-tint", type=float, default=1.0)    # multiply bark/trunk colour (1 = as is)
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)

scene = bpy.context.scene

if a.model:
    for o in list(scene.objects):
        bpy.data.objects.remove(o, do_unlink=True)
    ext = os.path.splitext(a.model)[1].lower()
    if ext in (".glb", ".gltf"):
        bpy.ops.import_scene.gltf(filepath=a.model)
    elif ext == ".fbx":
        bpy.ops.import_scene.fbx(filepath=a.model)
    elif ext == ".obj":
        bpy.ops.wm.obj_import(filepath=a.model)
    else:
        sys.exit("unknown model type " + ext)

# --- Keep only the requested plant objects (models often ship several variants side by side).
want = [n for n in a.objects.split(",") if n]
for o in list(scene.objects):
    if o.type in ("CAMERA", "LIGHT"):
        bpy.data.objects.remove(o, do_unlink=True)
    elif want and o.type == "MESH" and o.name not in want:
        bpy.data.objects.remove(o, do_unlink=True)
plants = [o for o in scene.objects if o.type == "MESH"]
if not plants:
    sys.exit("no mesh objects (check --objects)")

# Centre the plant group at the origin, base on z = 0, then apply the yaw.
root = bpy.data.objects.new("plant_root", None)
scene.collection.objects.link(root)
def world_bbox(objs):
    pts = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
    lo = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    hi = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return lo, hi
# Unparent with the world transform kept: several models (potted plants, trees) hang their leaves
# off an empty or the pot, and a parented object would otherwise skip the re-centring below.
for o in plants:
    if o.parent is not None:
        mw = o.matrix_world.copy()
        o.parent = None
        o.matrix_world = mw
bpy.context.view_layer.update()
lo, hi = world_bbox(plants)
for o in plants:
    o.location -= Vector(((lo.x + hi.x) / 2, (lo.y + hi.y) / 2, lo.z))
    o.parent = root
if a.height_m > 0 and hi.z > lo.z:
    k = a.height_m / (hi.z - lo.z)
    root.scale = (k, k, k)
root.rotation_euler.z = math.radians(a.yaw)
bpy.context.view_layer.update()
lo, hi = world_bbox(plants)
size = hi - lo
# --- A mature tree from a young one (plan flora-jungle v4, J10): drop every branch and needle below
# --prune-below of the height and keep the trunk (objects named bark/trunk), so a stand shows tall
# bare trunks under a crown, like the owner's mountain-forest reference, and not a wall of
# Christmas trees with branches to the ground.
if a.prune_below > 0:
    import bmesh, random
    cut = lo.z + a.prune_below * size.z
    # A ragged crown base: branches thin out over a band below the cut instead of ending on one
    # straight line (the first test looked sawn off). Fixed seed: the same render every time.
    band = 0.15 * size.z
    rng = random.Random(1)
    def doomed_face(z):
        if z >= cut: return False
        if z < cut - band: return True
        return rng.random() > ((z - (cut - band)) / band) ** 2
    for o in plants:
        n = o.name.lower()
        if "bark" in n or "trunk" in n:
            continue
        bm = bmesh.new(); bm.from_mesh(o.data)
        mw = o.matrix_world
        doomed = [f for f in bm.faces if doomed_face((mw @ f.calc_center_median()).z)]
        bmesh.ops.delete(bm, geom=doomed, context="FACES")
        bm.to_mesh(o.data); bm.free()
    plants = [o for o in plants if len(o.data.polygons) > 0]
    bpy.context.view_layer.update()
    lo, hi = world_bbox(plants)
    size = hi - lo
# Darker bark (--bark-tint): the young HD spruces have near-white bark, a mature one is grey-brown.
if a.bark_tint < 1.0:
    for m in {sl.material for o in plants for sl in o.material_slots if sl.material and
              ("bark" in o.name.lower() or "trunk" in o.name.lower())}:
        if not m.use_nodes: continue
        nt = m.node_tree
        for bsdf in [nd for nd in nt.nodes if nd.type == "BSDF_PRINCIPLED"]:
            bc = bsdf.inputs["Base Color"]
            mul = nt.nodes.new("ShaderNodeMix"); mul.data_type = "RGBA"; mul.blend_type = "MULTIPLY"
            mul.inputs[0].default_value = 1.0
            mul.inputs[7].default_value = (a.bark_tint, a.bark_tint * 0.92, a.bark_tint * 0.82, 1.0)
            if bc.is_linked:
                nt.links.new(bc.links[0].from_socket, mul.inputs[6])
            else:
                mul.inputs[6].default_value = bc.default_value
            nt.links.new(mul.outputs[2], bc)
for i, o in enumerate(plants):
    o.pass_index = i + 1

# --- Glossier leaves: scale the model's roughness down (ref4's wet sheen), keep its textures.
# The coat is the dangerous part: a very smooth coat (roughness 0.08) over a large, almost flat
# leaf turns the whole leaf face into one broad specular, which renders as a grey-white blade with
# no green left in it (v3_18: the Calathea's top-right leaf read as a dead leaf). Keep the coat
# rougher and weaker so the sheen stays a highlight instead of becoming the leaf's colour.
if a.gloss > 0:
    for m in {s.material for o in plants for s in o.material_slots if s.material}:
        if not m.use_nodes:
            continue
        nt = m.node_tree
        for n in [n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"]:
            r = n.inputs["Roughness"]
            k = 1.0 - 0.45 * a.gloss
            if r.is_linked:
                mul = nt.nodes.new("ShaderNodeMath"); mul.operation = "MULTIPLY"
                mul.inputs[1].default_value = k
                nt.links.new(r.links[0].from_socket, mul.inputs[0])
                nt.links.new(mul.outputs[0], r)
            else:
                r.default_value *= k
            if "Coat Weight" in n.inputs:          # thin wet film, never a mirror
                n.inputs["Coat Weight"].default_value = 0.12 * a.gloss
                n.inputs["Coat Roughness"].default_value = 0.26

# --- Camera: orthographic would look flat; a long lens keeps perspective mild and framing exact.
cam_data = bpy.data.cameras.new("cam"); cam_data.lens = 85
cam = bpy.data.objects.new("cam", cam_data); scene.collection.objects.link(cam)
scene.camera = cam
centre = Vector((0, 0, size.z * 0.5))
pitch = math.radians(a.pitch)
fov = 2 * math.atan(cam_data.sensor_width / 2 / cam_data.lens)
w, h = size.x * (1 + 2 * a.margin), size.z * (1 + 2 * a.margin)
aspect = w / h
# Some downloaded .blend files ship their own render settings (potted_plant_02: 150 %), which
# would make the image a different size than the metadata below describes.
scene.render.resolution_percentage = 100
if aspect >= 1:
    scene.render.resolution_x, scene.render.resolution_y = a.px, max(8, round(a.px / aspect))
else:
    scene.render.resolution_x, scene.render.resolution_y = max(8, round(a.px * aspect)), a.px
cam_data.sensor_fit = "AUTO"
dist = (max(w, h) / 2) / math.tan(fov / 2) + size.y / 2
cam.location = centre + Vector((0, -dist * math.cos(pitch), dist * math.sin(pitch)))
cam.rotation_euler = (math.pi / 2 - pitch, 0, 0)

# --- Lights (ref4): soft key front-top-left, cool-neutral; warm glow at the base; faint rim.
def area(name, loc, energy, size_m, colour, target):
    L = bpy.data.lights.new(name, "AREA"); L.energy = energy; L.size = size_m; L.color = colour
    o = bpy.data.objects.new(name, L); scene.collection.objects.link(o); o.location = loc
    d = (target - Vector(loc)); o.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()
    return o
s = max(size.x, size.z)
if a.rig in ("night", "day"):
    def sun(name, rot_deg, energy, colour, angle_deg):
        L = bpy.data.lights.new(name, "SUN"); L.energy = energy; L.color = colour
        L.angle = math.radians(angle_deg)
        o = bpy.data.objects.new(name, L); scene.collection.objects.link(o)
        o.rotation_euler = tuple(math.radians(v) for v in rot_deg)
        return o
    if a.rig == "day":
        # Sun: high (about 50 degrees) from the front-left, a real sun's disc, warm.
        sun("sun", (40, 0, -35), 4.5, (1.0, 0.94, 0.84), 0.6)
        # Light through the canopy from behind: needles and leaf edges glow a little.
        sun("back", (125, 0, 160), 0.8, (0.95, 1.0, 0.85), 6.0)
        # Bounce from the sunlit moss, so undersides are green-dark, not black.
        sun("bounce", (180, 0, 0), 0.45, (0.70, 0.85, 0.55), 40.0)
    else:
        # Moon: high, from the front-left, a small disc so shadows inside the plant stay crisp.
        sun("moon", (38, 0, -32), 4.0, (0.80, 0.88, 1.0), 1.5)
        # Back light from behind-right: lights leaf edges and shines through thin leaves.
        sun("back", (120, 0, 150), 1.6, (0.70, 0.85, 1.0), 4.0)
        # Faint warm bounce from the ground, so the undersides are not dead black.
        sun("bounce", (180, 0, 0), 0.25, (1.0, 0.85, 0.6), 30.0)
else:
    area("key", (-0.6 * s, -1.6 * s, size.z * 1.6), 900 * s * s, 1.2 * s, (1.0, 0.98, 0.92), centre)
    area("rim", (0.5 * s, 1.2 * s, size.z * 1.3), 250 * s * s, 0.8 * s, (0.85, 0.95, 1.0), centre)
    glow = bpy.data.lights.new("glow", "POINT"); glow.energy = 60 * s * s * a.glow
    glow.color = (1.0, 0.82, 0.45); glow.shadow_soft_size = 0.15 * s
    go = bpy.data.objects.new("glow", glow); scene.collection.objects.link(go)
    go.location = (0, -0.15 * size.y, 0.04 * size.z)

# --- World pure black (ref4) or a dim night sky (night), film transparent (sprite), AgX.
world = bpy.data.worlds.new("black"); world.use_nodes = True
bg = world.node_tree.nodes["Background"]
if a.rig == "night":
    bg.inputs[0].default_value = (0.25, 0.35, 0.6, 1.0); bg.inputs[1].default_value = 0.08
elif a.rig == "day":
    # An overcast-bright sky dome: the fill that keeps the shadow side readable by day.
    bg.inputs[0].default_value = (0.62, 0.74, 1.0, 1.0); bg.inputs[1].default_value = 0.9
else:
    bg.inputs[1].default_value = 0.0
scene.world = world
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = a.samples
scene.cycles.use_denoising = True
scene.render.threads_mode = "FIXED"; scene.render.threads = a.threads
scene.render.film_transparent = True
scene.view_settings.view_transform = "AgX"
scene.view_settings.exposure = a.exposure
try:
    scene.view_settings.look = "AgX - Medium High Contrast"
except TypeError:
    pass
vl = scene.view_layers[0]
vl.use_pass_z = True
vl.use_pass_object_index = True

# --- Compositor: beauty, depth (normalised), object index -> files.
scene.use_nodes = True
nt = scene.node_tree; nt.nodes.clear()
rl = nt.nodes.new("CompositorNodeRLayers")
def out_node(name, depth, mode):
    f = nt.nodes.new("CompositorNodeOutputFile"); f.base_path = a.out
    f.file_slots[0].path = name + "_"; f.format.file_format = "PNG"
    f.format.color_depth = depth; f.format.color_mode = mode
    return f
fb = out_node("beauty", "8", "RGBA"); nt.links.new(rl.outputs["Image"], fb.inputs[0])
near = dist - size.y; far = dist + size.y
mr = nt.nodes.new("CompositorNodeMapRange")
mr.inputs[1].default_value = near; mr.inputs[2].default_value = far
mr.inputs[3].default_value = 0.0; mr.inputs[4].default_value = 1.0; mr.use_clamp = True
nt.links.new(rl.outputs["Depth"], mr.inputs[0])
fd = out_node("depth", "16", "BW"); fd.format.color_management = "OVERRIDE"
fd.format.view_settings.view_transform = "Standard"
nt.links.new(mr.outputs[0], fd.inputs[0])
dv = nt.nodes.new("CompositorNodeMath"); dv.operation = "DIVIDE"; dv.inputs[1].default_value = 255.0
nt.links.new(rl.outputs["IndexOB"], dv.inputs[0])
fi = out_node("index", "8", "BW"); fi.format.color_management = "OVERRIDE"
fi.format.view_settings.view_transform = "Standard"
nt.links.new(dv.outputs[0], fi.inputs[0])

scene.frame_set(1)
bpy.ops.render.render(write_still=False)
for n in ("beauty", "depth", "index"):
    src = os.path.join(a.out, n + "_0001.png")
    if os.path.exists(src):
        os.replace(src, os.path.join(a.out, n + ".png"))

# A plant cut by the camera is the one thing the layout cannot repair: check the alpha border.
try:
    import numpy as _np
    from PIL import Image as _Im
    _al = _np.asarray(_Im.open(os.path.join(a.out, "beauty.png")).convert("RGBA"))[..., 3]
    _edge = max(_al[0].max(), _al[-1].max(), _al[:, 0].max(), _al[:, -1].max())
    if _edge > 8:
        print("FLORA_RENDER_CUT alpha on the frame border = %d (raise --margin)" % _edge)
except Exception as _e:
    print("FLORA_RENDER_CUT check skipped:", _e)

# Plant base point in pixels (projected origin) and scale, for the layout and the motion mask.
from bpy_extras.object_utils import world_to_camera_view
bp = world_to_camera_view(scene, cam, Vector((0, 0, 0)))
tp = world_to_camera_view(scene, cam, Vector((0, 0, size.z)))
W, H = scene.render.resolution_x, scene.render.resolution_y
json.dump({
    "px": [W, H],
    "base_px": [bp.x * W, (1 - bp.y) * H],
    "height_px": (bp.y - tp.y) * H if bp.y > tp.y else (tp.y - bp.y) * H,
    "size_m": [size.x, size.y, size.z],
    "objects": [o.name for o in plants],
    "settings": vars(a),
    "licence": a.licence,
}, open(os.path.join(a.out, "meta.json"), "w"), indent=1)
print("FLORA_RENDER_OK", W, H)
