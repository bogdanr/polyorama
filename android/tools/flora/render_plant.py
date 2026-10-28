"""Render one downloaded plant model as a Polyorama flora sprite (plan flora-jungle-night v3, S0.3).

Run headless with Blender 4.2 LTS (toolchain on the DATA partition, never in git):

    blender -b <model.blend|.gltf|.glb|.fbx|.obj> --python render_plant.py -- \
        --out <dir> [--objects name1,name2] [--px 1024] [--samples 96] [--threads 6] \
        [--gloss 0.6] [--yaw 0] [--pitch 12]

Look = reference ref4 (owner's best image): pure black world, a large soft key from the front-top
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
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)

scene = bpy.context.scene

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
root.rotation_euler.z = math.radians(a.yaw)
bpy.context.view_layer.update()
lo, hi = world_bbox(plants)
size = hi - lo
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
area("key", (-0.6 * s, -1.6 * s, size.z * 1.6), 900 * s * s, 1.2 * s, (1.0, 0.98, 0.92), centre)
area("rim", (0.5 * s, 1.2 * s, size.z * 1.3), 250 * s * s, 0.8 * s, (0.85, 0.95, 1.0), centre)
glow = bpy.data.lights.new("glow", "POINT"); glow.energy = 60 * s * s * a.glow
glow.color = (1.0, 0.82, 0.45); glow.shadow_soft_size = 0.15 * s
go = bpy.data.objects.new("glow", glow); scene.collection.objects.link(go)
go.location = (0, -0.15 * size.y, 0.04 * size.z)

# --- World pure black, film transparent (sprite), AgX with medium-high contrast.
world = bpy.data.worlds.new("black"); world.use_nodes = True
world.node_tree.nodes["Background"].inputs[1].default_value = 0.0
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
