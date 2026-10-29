"""Render one creature model as a Polyorama varmint sprite (plan city-varmints v2, V0.2).

Run headless with Blender 4.2 LTS (toolchain on DATA, never in git):

    blender -b <model.blend|.gltf|.glb|.fbx|.obj> --python render_creature.py -- \
        --out <dir> [--objects name1,name2] [--view side|top|front] [--px 1024] \
        [--samples 96] [--threads 6] [--margin 0.12] [--exposure -2.5] [--licence CC0]

Look = "creatures in the dark": pure black world, a large soft key from the front-top that shows
fur / scale / eyes, a weak cool rim, a faint warm glow from below. **Orthographic**, so the
creature stays sharp and undistorted at any wall size and any keystone warp. Framed whole with a
margin, never cut.

The camera is matched to the body plan (plan v2):
  side   walkers / flyers in profile  (mouse, rat, pigeon, crow, slug, bat, moth, butterfly)
  top    crawlers / insects from above (cockroach, beetle, ladybug, spider, fly, hornet, bee,
         house centipede)
  front  fallback

Writes into <dir>:
  beauty.png  RGBA, straight alpha, the lit creature (transparent background)
  depth.png   16-bit grey, camera distance normalised to the creature's depth range
  meta.json   framing: pixel size, anchor point (px), metres per pixel, objects, view, licence
"""
import bpy, sys, json, math, os, argparse
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--out", required=True)
ap.add_argument("--objects", default="")
ap.add_argument("--view", default="side", choices=["side", "top", "front"])
ap.add_argument("--px", type=int, default=1024)          # long side of the sprite
ap.add_argument("--samples", type=int, default=96)
ap.add_argument("--threads", type=int, default=6)        # the host is shared: never all cores
ap.add_argument("--yaw", type=float, default=0.0)        # turn the creature (degrees)
ap.add_argument("--margin", type=float, default=0.12)    # empty border around the creature
ap.add_argument("--exposure", type=float, default=-0.4)  # EV; the rig below is tuned by this
ap.add_argument("--meter", type=float, default=0.20)     # auto exposure: lit mean to aim for (0 = off)
ap.add_argument("--glow", type=float, default=1.0)       # multiplier on the warm ground glow
ap.add_argument("--key", type=float, default=1.3)        # multiplier on the front key light
ap.add_argument("--fill", type=float, default=1.8)       # multiplier on the front fill light
ap.add_argument("--licence", default="")
ap.add_argument("--model", default="")                   # import a .glb/.gltf/.fbx/.obj
ap.add_argument("--action", default="")                  # rigged model: the animation to render (part of its name)
ap.add_argument("--gait-frames", type=int, default=1)     # gait strip length (1 = a still)
ap.add_argument("--gait-cycle", type=float, default=1.0)  # creature units per gait cycle
# NB: not --frames/--cycle: Blender's own parser claims --cycle (ambiguous with --cycles-*).
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)

# `blender -b model.glb` does NOT open a GLB (only .blend files are opened by -b), so a non-blend
# model is imported here, into an empty scene.
if a.model:
    ext = os.path.splitext(a.model)[1].lower()
    if ext != ".blend":
        bpy.ops.wm.read_factory_settings(use_empty=True)
        if ext in (".glb", ".gltf"):
            bpy.ops.import_scene.gltf(filepath=a.model)
        elif ext == ".fbx":
            bpy.ops.import_scene.fbx(filepath=a.model)
        elif ext == ".obj":
            bpy.ops.wm.obj_import(filepath=a.model)
        else:
            sys.exit(f"unsupported model type: {ext}")
        print(f"CREATURE_IMPORTED {a.model}")

scene = bpy.context.scene

# --- Keep only the requested creature objects (models often ship several variants side by side).
want = [n for n in a.objects.split(",") if n]
for o in list(scene.objects):
    if o.type in ("CAMERA", "LIGHT"):
        bpy.data.objects.remove(o, do_unlink=True)
    elif want and o.type == "MESH" and o.name not in want:
        bpy.data.objects.remove(o, do_unlink=True)
creatures = [o for o in scene.objects if o.type == "MESH"]
if not creatures:
    sys.exit("no mesh objects (check --objects)")

# A rigged model: play the chosen action. Its gait strip samples one loop of it evenly (the last
# frame of a loop is its first again), and framing follows the posed body, not the rest pose.
rigged = any(m.type == "ARMATURE" for o in creatures for m in o.modifiers)
act_range = None
if a.action:
    acts = [x for x in bpy.data.actions if a.action.lower() in x.name.lower()]
    if not acts:
        sys.exit("no action matching %r: %s" % (a.action, ", ".join(x.name for x in bpy.data.actions)))
    act = acts[0]
    for arm in [o for o in scene.objects if o.type == "ARMATURE"]:
        arm.animation_data_create()
        arm.animation_data.action = act
        if getattr(act, "slots", None) and hasattr(arm.animation_data, "action_slot"):
            arm.animation_data.action_slot = act.slots[0]
    act_range = tuple(act.frame_range)
    print("CREATURE_ACTION", act.name, act_range)

def sample_frames(n):
    if act_range is None:
        return [float(f) for f in range(1, n + 1)]
    s0, s1 = act_range
    return [s0 + (s1 - s0) * i / n for i in range(n)]

def go_to(f):
    scene.frame_set(int(f), subframe=f - int(f))

# Centre the creature group at the origin, feet on z = 0, then apply the yaw.
root = bpy.data.objects.new("creature_root", None)
scene.collection.objects.link(root)
def world_bbox(objs):
    if rigged:
        pts = []
        for f in sample_frames(max(1, a.gait_frames)):
            go_to(f)
            dg = bpy.context.evaluated_depsgraph_get()
            for o in objs:
                oe = o.evaluated_get(dg)
                me = oe.to_mesh()
                pts += [oe.matrix_world @ v.co for v in me.vertices]
                oe.to_mesh_clear()
    else:
        pts = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
    lo = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    hi = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return lo, hi
# Unparent with the world transform kept, so a parented part still gets re-centred below. A skinned
# mesh moves with its skeleton instead: moving the mesh alone would slide it off its bones.
def top(o):
    while o.parent is not None:
        o = o.parent
    return o
movers = list({top(o) for o in creatures}) if rigged else creatures
for o in movers:
    if o.parent is not None:
        mw = o.matrix_world.copy()
        o.parent = None
        o.matrix_world = mw
bpy.context.view_layer.update()
lo, hi = world_bbox(creatures)
for o in movers:
    o.location -= Vector(((lo.x + hi.x) / 2, (lo.y + hi.y) / 2, lo.z))
    o.parent = root
root.rotation_euler.z = math.radians(a.yaw)
bpy.context.view_layer.update()
lo, hi = world_bbox(creatures)
size = hi - lo

# --- Camera: orthographic, matched to the body plan. Image axes per view:
#     side  -> horizontal Y (length), vertical Z (height)
#     top   -> horizontal X (width),  vertical Y (length)
#     front -> horizontal X (width),  vertical Z (height)
if a.view == "side":
    proj_w, proj_h = size.y, size.z
    centre = Vector((0, 0, size.z * 0.5))
    cam_off = Vector((1, 0, 0))
    up_axis = "Y"   # camera local Y -> world Z
elif a.view == "top":
    proj_w, proj_h = size.x, size.y
    centre = Vector((0, 0, 0))
    cam_off = Vector((0, 0, 1))
    up_axis = "Y"   # camera local Y -> world Y (top-down, length vertical)
else:  # front
    proj_w, proj_h = size.x, size.z
    centre = Vector((0, 0, size.z * 0.5))
    cam_off = Vector((0, -1, 0))
    up_axis = "Y"

cam_data = bpy.data.cameras.new("cam")
cam_data.type = "ORTHO"
cam_data.sensor_fit = "AUTO"
cam = bpy.data.objects.new("cam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam

aspect = proj_w / proj_h if proj_h > 0 else 1.0
scene.render.resolution_percentage = 100
if aspect >= 1:
    scene.render.resolution_x, scene.render.resolution_y = a.px, max(8, round(a.px / aspect))
else:
    scene.render.resolution_x, scene.render.resolution_y = max(8, round(a.px * aspect)), a.px
cam_data.ortho_scale = max(proj_w, proj_h) * (1 + 2 * a.margin)

dist = max(size.x, size.y, size.z) * 3 + 1.0
cam.location = centre + cam_off * dist
direction = (centre - cam.location).normalized()
cam.rotation_euler = direction.to_track_quat("-Z", up_axis).to_euler()
cam_data.clip_start = 0.001
cam_data.clip_end = dist * 4 + 10

# --- Lights: soft key on the CAMERA side (so the visible flank is lit), weak cool rim behind,
#     faint warm glow from below. The rig is camera-relative: a fixed world position would
#     backlight a side view and front-light a top view.
def area(name, loc, energy, size_m, colour, target):
    L = bpy.data.lights.new(name, "AREA"); L.energy = energy; L.size = size_m; L.color = colour
    o = bpy.data.objects.new(name, L); scene.collection.objects.link(o); o.location = loc
    d = (target - Vector(loc)); o.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()
    return o
s = max(size.x, size.y, size.z)
# Sideways axis in the image plane: Y for a side view, X for top/front.
perp = Vector((0, 1, 0)) if a.view == "side" else Vector((1, 0, 0))
up = Vector((0, 0, 1))
key_pos = centre + cam_off * (1.6 * s) - perp * (0.7 * s) + up * (1.5 * s)
rim_pos = centre - cam_off * (1.1 * s) + perp * (0.9 * s) + up * (1.2 * s)
fill_pos = centre + cam_off * (1.3 * s) + perp * (1.3 * s) + up * (0.5 * s)
area("key", key_pos, 900 * s * s * a.key, 1.2 * s, (1.0, 0.98, 0.92), centre)
area("rim", rim_pos, 250 * s * s, 0.8 * s, (0.85, 0.95, 1.0), centre)
# Fill lifts the shadow side so fur/scale detail survives at wall distance (the reference look is
# bright and even, not a silhouette).
area("fill", fill_pos, 240 * s * s * a.fill, 1.5 * s, (0.92, 0.96, 1.0), centre)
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

# --- Compositor: beauty + normalised depth -> files.
scene.use_nodes = True
nt = scene.node_tree; nt.nodes.clear()
rl = nt.nodes.new("CompositorNodeRLayers")
def out_node(name, depth, mode):
    f = nt.nodes.new("CompositorNodeOutputFile"); f.base_path = a.out
    f.file_slots[0].path = name + "_"; f.format.file_format = "PNG"
    f.format.color_depth = depth; f.format.color_mode = mode
    return f
fb = out_node("beauty", "8", "RGBA"); nt.links.new(rl.outputs["Image"], fb.inputs[0])
near = dist - max(size.x, size.y, size.z); far = dist + max(size.x, size.y, size.z)
mr = nt.nodes.new("CompositorNodeMapRange")
mr.inputs[1].default_value = near; mr.inputs[2].default_value = far
mr.inputs[3].default_value = 0.0; mr.inputs[4].default_value = 1.0; mr.use_clamp = True
nt.links.new(rl.outputs["Depth"], mr.inputs[0])
fd = out_node("depth", "16", "BW"); fd.format.color_management = "OVERRIDE"
fd.format.view_settings.view_transform = "Standard"
nt.links.new(mr.outputs[0], fd.inputs[0])

# --- Meter: the rig's light is not the same on every model (a 0.03-unit rigged spider or a
#     museum raven came out clipped white at the exposure that suits a 6-unit scan), so probe at
#     low resolution and move the exposure until the lit body sits at --meter, before the real render.
if a.meter > 0:
    probe = os.path.join(a.out, "meter.png")
    keep = (scene.render.resolution_percentage, scene.cycles.samples, scene.render.filepath)
    scene.render.resolution_percentage = 25
    scene.cycles.samples = 8
    scene.render.filepath = probe
    go_to(sample_frames(max(1, a.gait_frames))[0])
    for step in range(4):
        bpy.ops.render.render(write_still=True)
        img = bpy.data.images.load(probe, check_existing=False)
        px = img.pixels[:]
        lum = [0.2126 * px[i] + 0.7152 * px[i + 1] + 0.0722 * px[i + 2]
               for i in range(0, len(px), 4) if px[i + 3] > 0.5]
        bpy.data.images.remove(img)
        mean = sum(lum) / len(lum) if lum else a.meter
        print(f"CREATURE_METER exposure {scene.view_settings.exposure:+.2f} EV lit mean {mean:.3f}")
        if abs(math.log2(max(mean, 1e-3) / a.meter)) < 0.15:
            break
        # AgX compresses the highlights, so a clipped body needs more than one step.
        scene.view_settings.exposure += max(-3.0, min(3.0, -1.5 * math.log2(max(mean, 1e-3) / a.meter)))
    scene.render.resolution_percentage, scene.cycles.samples, scene.render.filepath = keep
    os.remove(probe)

# --- Render the gait strip: frames 1..N of the scene's animation, tiled left to right. A model
#     with no action yields N identical frames (a still strip), which keeps the format uniform and
#     lets the pipeline be exercised before a rigged model arrives.
n = max(1, a.gait_frames)
# The file outputs name a render by the scene frame (int(at)), which is not the strip position for
# a sampled action, so each render is staged under its position and renamed once all are done.
for f, at in enumerate(sample_frames(n), start=1):
    go_to(at)
    bpy.ops.render.render(write_still=False)
    for name in ("beauty", "depth"):
        src = os.path.join(a.out, "%s_%04d.png" % (name, int(at)))
        if os.path.exists(src):
            os.replace(src, os.path.join(a.out, "strip_%s_%04d.png" % (name, f)))
for f in range(1, n + 1):
    for name in ("beauty", "depth"):
        src = os.path.join(a.out, "strip_%s_%04d.png" % (name, f))
        if os.path.exists(src):
            os.replace(src, os.path.join(a.out, "%s_%04d.png" % (name, f)))
# Frame 1 is the reference for depth and for the single-frame outputs (copied, not moved, so the
# gait strip still has every frame).
import shutil
for name in ("beauty", "depth"):
    one = os.path.join(a.out, "%s_0001.png" % name)
    if os.path.exists(one):
        shutil.copyfile(one, os.path.join(a.out, name + ".png"))
if n > 1:
    print("CREATURE_RENDER_FRAMES", n, "(tiled by export_creature.py)")

# The alpha-border check needs PIL, which Blender's bundled Python lacks: export_creature.py
# (host python3) performs it on the final sprite instead.

# Anchor point in pixels: the projected origin (feet / centre), for wall placement.
from bpy_extras.object_utils import world_to_camera_view
bp = world_to_camera_view(scene, cam, Vector((0, 0, 0)))
W, H = scene.render.resolution_x, scene.render.resolution_y
json.dump({
    "px": [W, H],
    "anchor_px": [bp.x * W, (1 - bp.y) * H],
    "size_m": [size.x, size.y, size.z],
    "proj_m": [proj_w, proj_h],
    "view": a.view,
    "frames": n,
    "cycle": a.gait_cycle,
    "objects": [o.name for o in creatures],
    "settings": vars(a),
    "licence": a.licence,
}, open(os.path.join(a.out, "meta.json"), "w"), indent=1)
print("CREATURE_RENDER_OK", W, H, a.view)
