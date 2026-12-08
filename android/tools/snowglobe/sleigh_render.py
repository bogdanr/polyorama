"""Snow Globe (plan snow-globe v1, SG7): Santa's sleigh and its reindeer as a looping gallop, rendered with Blender.

    blender -b --python sleigh_render.py -- --out DIR [--frames 10] [--px 1024] [--samples 64] [--pairs 4] [--preview]

Models (Sketchfab, CC BY; downloaded by sketchfab_get.py into /mnt/nvme0n1p6/hy300/snowglobe/models/):
  santa2/ "Santa Model" by bharathsrk13 (only a stand-in in the guide pass: the shipped Santa is painted, sleigh_compose.py)
  sleigh/ "Santa Sleigh" by Brian Trepanier
  elk/    "Realistic Animated Elk 3D Model" by WildMesh 3D (its Run cycle, 10 frames; scaled and tinted as reindeer)

The sleigh flies to +X (right); the wall mirrors it for the other way. Night lighting to match the plates: a cold
moon from the upper left, a warm lantern on the sleigh's front, a faint warm bounce from the village below.
Orthographic side view from a little below (it flies over the roofs). Writes DIR/frame_##.png (RGBA, straight alpha)
and DIR/meta.json (px per metre, the sleigh's centre in the frame).
"""
import argparse
import json
import math
import os
import sys

import bpy
from mathutils import Euler, Matrix, Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--out", required=True)
ap.add_argument("--frames", type=int, default=10)
ap.add_argument("--px", type=int, default=1024)
ap.add_argument("--samples", type=int, default=64)
ap.add_argument("--pairs", type=int, default=4)
ap.add_argument("--threads", type=int, default=6)
ap.add_argument("--preview", action="store_true")
ap.add_argument("--elev", type=float, default=8.0)   # camera below the sleigh, degrees
ap.add_argument("--seat-x", type=float, default=0.30)  # Santa's hips along the sleigh (0 = back)
ap.add_argument("--seat-z", type=float, default=0.52)  # his feet above its runners, metres (hidden in the sleigh)
ap.add_argument("--santa-turn", type=float, default=-25.0)  # a little towards the room (degrees)
ap.add_argument("--crop", default="")                  # x0,x1 in metres from the left: render a close-up only
# Passes (same camera): "full"; "team" = the reindeer, traces and reins without the sleigh and Santa; "sleigh" = only
# the sleigh and Santa, cropped to them at --zoom times the frame's px (the guide for the painted Santa).
ap.add_argument("--pass", dest="pas", default="full", choices=("full", "team", "sleigh"))
ap.add_argument("--zoom", type=float, default=4.0)
# Where the painted reins leave the painted sleigh (sleigh_compose.py register): "u,v;u,v" in the frame, 0..1, y down.
ap.add_argument("--rein-from", default="")
a = ap.parse_args(argv)

M = "/mnt/nvme0n1p6/hy300/snowglobe/models"
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene


def import_gltf(path):
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=path)
    return [o for o in bpy.data.objects if o not in before]


def bounds(objs):
    lo = Vector((1e9, 1e9, 1e9)); hi = Vector((-1e9, -1e9, -1e9))
    bpy.context.view_layer.update()
    for o in objs:
        if o.type != "MESH":
            continue
        for c in o.bound_box:
            w = o.matrix_world @ Vector(c)
            lo = Vector(map(min, lo, w)); hi = Vector(map(max, hi, w))
    return lo, hi


def group(objs, name):
    """Parent every root of [objs] to one empty, so the group moves and scales as one."""
    e = bpy.data.objects.new(name, None)
    sc.collection.objects.link(e)
    for o in objs:
        if o.parent is None:
            o.parent = e
    return e


def drop(objs, pattern):
    for o in list(objs):
        if pattern in o.name:
            bpy.data.objects.remove(o, do_unlink=True)
            objs.remove(o)


# --- The sleigh -------------------------------------------------------------------------------------
sleigh = import_gltf(f"{M}/sleigh/gltf/scene.gltf")
sg = group(sleigh, "SleighRoot")
lo, hi = bounds(sleigh)
size = hi - lo
# Longest horizontal axis -> X (the way it flies), 3.2 m long.
if size.y > size.x:
    sg.rotation_euler = Euler((0, 0, math.radians(90)))
    bpy.context.view_layer.update(); lo, hi = bounds(sleigh); size = hi - lo
s = 3.2 / size.x
sg.scale = (s, s, s)
bpy.context.view_layer.update(); lo, hi = bounds(sleigh)
sg.location -= Vector(((lo.x + hi.x) / 2, (lo.y + hi.y) / 2, lo.z))
bpy.context.view_layer.update(); slo, shi = bounds(sleigh)
print("SLEIGH", slo, shi)

# --- Santa ------------------------------------------------------------------------------------------
# "Santa Model" (bharathsrk13, CC BY): standing, a bell raised in his right hand, the sack on his back. Sunk into the
# sleigh to the waist, he reads as seated behind its high sides, ringing his bell.
santa = import_gltf(f"{M}/santa2/gltf/scene.gltf")
st = group(santa, "SantaRoot")
lo, hi = bounds(santa)
s = 1.75 / max(hi.z - lo.z, 1e-6)
st.scale = (s, s, s)
st.rotation_euler = Euler((0, 0, math.radians(90 + a.santa_turn)))  # faces -Y in the file: turn to +X (the way it flies)
bpy.context.view_layer.update(); lo, hi = bounds(santa)
seat = Vector((slo.x + (shi.x - slo.x) * a.seat_x, 0, slo.z + a.seat_z))
st.location += seat - Vector(((lo.x + hi.x) / 2, (lo.y + hi.y) / 2, lo.z))
bpy.context.view_layer.update()
print("SANTA", bounds(santa))

# --- The reindeer -----------------------------------------------------------------------------------
deer_src = import_gltf(f"{M}/elk/gltf/scene.gltf")
drop(deer_src, "Icosphere")
run = next(ac for ac in bpy.data.actions if ac.name.startswith("Run_"))
# In place: the cycle carries the elk forward on its root bone (504 units a stride); the sleigh does the moving.
for fc in list(run.fcurves):
    if fc.data_path.startswith('pose.bones["RigRoot') and "location" in fc.data_path:
        run.fcurves.remove(fc)
# The run loops in 9.6 frames: stretched to exactly [frames] so the sprite loops on whole frames.
cyc = a.frames
print("RUN", run.name, run.frame_range, "cycle", cyc)
dg = group(deer_src, "Deer0")
lo, hi = bounds(deer_src)
dlen = max(hi.x - lo.x, hi.y - lo.y)
s = 1.7 / dlen  # a reindeer is ~1.7 m long with its antlers, smaller than an elk
dg.scale = (s, s, s)
bpy.context.view_layer.update(); lo, hi = bounds(deer_src)
if (hi.y - lo.y) > (hi.x - lo.x):
    # The elk faces -Y in its file: a quarter turn the other way would face it back at the sleigh (owner 2026-12-08:
    # "Santa's reindeer are traveling backwards"). +90 degrees: heads to +X, the way the team flies.
    dg.rotation_euler = Euler((0, 0, math.radians(90)))
bpy.context.view_layer.update(); lo, hi = bounds(deer_src)
# Lighter neck and belly, browner coat: a reindeer's colours over the elk's texture.
for o in deer_src:
    if o.type == "MESH":
        for m in o.data.materials:
            if not m or not m.use_nodes:
                continue
            bsdf = next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            if bsdf is None:
                continue
            src = bsdf.inputs["Base Color"].links[0].from_socket if bsdf.inputs["Base Color"].links else None
            if src is not None:
                hsv = m.node_tree.nodes.new("ShaderNodeHueSaturation")
                # Darker and browner than the elk's pale coat: in the painted sleigh's moonlight.
                hsv.inputs["Hue"].default_value = 0.48
                hsv.inputs["Saturation"].default_value = 0.9
                hsv.inputs["Value"].default_value = 0.72
                m.node_tree.links.new(src, hsv.inputs["Color"])
                m.node_tree.links.new(hsv.outputs["Color"], bsdf.inputs["Base Color"])
            bsdf.inputs["Roughness"].default_value = 0.8


def deer_copy(i):
    """A linked copy of the reindeer group (meshes shared, its own armature and action offset)."""
    if i == 0:
        return dg, next(o for o in deer_src if o.type == "ARMATURE")
    root = bpy.data.objects.new(f"Deer{i}", None); sc.collection.objects.link(root)
    root.scale = dg.scale; root.rotation_euler = dg.rotation_euler
    mapping = {}
    for o in deer_src:
        c = o.copy()
        if o.type == "ARMATURE":
            c.data = o.data.copy()
        sc.collection.objects.link(c)
        mapping[o] = c
    for o, c in mapping.items():
        c.parent = mapping.get(o.parent, root) if o.parent else root
        for md in c.modifiers:
            if md.type == "ARMATURE" and md.object in mapping:
                md.object = mapping[md.object]
    ar = next(c for o, c in mapping.items() if o.type == "ARMATURE")
    return root, ar


pair_gap = 2.25
front_x = shi.x + 0.1
for p in range(a.pairs):
    for side in (-1, 1):
        i = p * 2 + (0 if side < 0 else 1)
        root, ar = deer_copy(i)
        ar.animation_data_create()
        ar.animation_data.action = run
        # Not in lockstep: each one a few frames apart, a whole cycle still loops.
        off = (i * 3) % cyc
        root.location = Vector((front_x + p * pair_gap + 1.0, side * 0.62, slo.z + 0.35)) - Vector(((lo.x + hi.x) / 2, (lo.y + hi.y) / 2, lo.z))
        # Per-deer phase through an NLA strip offset.
        ar.animation_data.action = None
        tr = ar.animation_data.nla_tracks.new()
        strip = tr.strips.new("run", int(run.frame_range[0]) - off - cyc * 2, run)
        strip.scale = cyc / (run.frame_range[1] - run.frame_range[0])
        strip.repeat = 12
        # A slight wave in the team: the front pairs a touch higher (they are climbing).
        root.location.z += p * 0.08
bpy.context.view_layer.update()

# Reins and traces: dark leather from Santa's hands and the sleigh to every pair, with gold bells along them.
def strap(p0, p1, r=0.018, mat=None, name="strap"):
    d = p1 - p0
    bpy.ops.mesh.primitive_cylinder_add(radius=r, depth=d.length, location=(p0 + p1) / 2)
    o = bpy.context.active_object
    o.name = name
    o.rotation_euler = d.to_track_quat("Z", "Y").to_euler()
    if mat:
        o.data.materials.append(mat)
    return o


def material(name, rgb, rough=0.6, metal=0.0, emit=0.0):
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*rgb, 1)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    if emit:
        b.inputs["Emission Color"].default_value = (*rgb, 1)
        b.inputs["Emission Strength"].default_value = emit
    return m


leather = material("leather", (0.06, 0.025, 0.012), 0.55)
gold = material("gold", (1.0, 0.72, 0.28), 0.25, 1.0)
for side in (-1, 1):
    p0 = Vector((shi.x - 0.2, side * 0.45, slo.z + 0.7))
    p1 = Vector((front_x + (a.pairs - 1) * pair_gap + 1.6, side * 0.62, slo.z + 1.35 + (a.pairs - 1) * 0.08))
    strap(p0, p1, 0.022, leather, "trace")
    for k in range(1, 9):
        q = p0 + (p1 - p0) * (k / 9)
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.055, location=q + Vector((0, 0, -0.03)))
        bpy.context.active_object.data.materials.append(gold)
hand = Vector((seat.x + 0.35, 0, seat.z + 1.05))
rein_to = Vector((front_x + 1.75, 0, slo.z + 1.40))  # the first pair's bridles (heads forward)


def reins(p0, p1, sag=0.10, n=8):
    """A rein from p0 to p1, sagging a little in the middle (short straight pieces)."""
    pts = [p0.lerp(p1, k / n) - Vector((0, 0, sag * 4 * (k / n) * (1 - k / n))) for k in range(n + 1)]
    for k in range(n):
        strap(pts[k], pts[k + 1], 0.011, leather, "reins")


strap(hand, rein_to, 0.01, leather, "reins")  # stands in for the reins while framing; replaced below

# --- Lights: the plates' night ----------------------------------------------------------------------
world = bpy.data.worlds.new("night"); sc.world = world; world.use_nodes = True
world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.004, 0.006, 0.012, 1)
world.node_tree.nodes["Background"].inputs["Strength"].default_value = 1.0
moon = bpy.data.lights.new("moon", "SUN"); moon.energy = 5.5; moon.color = (0.62, 0.72, 1.0); moon.angle = math.radians(1.5)
mo = bpy.data.objects.new("moon", moon); sc.collection.objects.link(mo)
# From the upper left and a little in front (the room's side), as on the plates.
mo.rotation_euler = Euler((math.radians(55), 0, math.radians(-35)))
lan = bpy.data.lights.new("lantern", "POINT"); lan.energy = 160; lan.color = (1.0, 0.62, 0.28); lan.shadow_soft_size = 0.08
lo_ = bpy.data.objects.new("lantern", lan); sc.collection.objects.link(lo_)
lo_.location = Vector((shi.x - 0.55, -0.35, slo.z + 1.05))
lamp = material("lamp", (1.0, 0.7, 0.35), emit=25.0)
bpy.ops.mesh.primitive_uv_sphere_add(radius=0.045, location=lo_.location); bpy.context.active_object.data.materials.append(lamp)
bounce = bpy.data.lights.new("village", "AREA"); bounce.energy = 2600; bounce.size = 30; bounce.color = (1.0, 0.68, 0.38)
bo = bpy.data.objects.new("village", bounce); sc.collection.objects.link(bo)
bo.location = Vector((4, 0, -12)); bo.rotation_euler = Euler((0, 0, 0))
# The rim from behind and above (the moon behind them as seen from the room): silhouettes that read on black.
rim = bpy.data.lights.new("rim", "SUN"); rim.energy = 5.0; rim.color = (0.72, 0.82, 1.0); rim.angle = math.radians(2)
ro = bpy.data.objects.new("rim", rim); sc.collection.objects.link(ro)
ro.rotation_euler = Euler((math.radians(-58), math.radians(0), math.radians(8)))

# --- Camera -----------------------------------------------------------------------------------------
bpy.context.view_layer.update()
everything = [o for o in sc.objects if o.type == "MESH"]
lamp_obj = next(o for o in sc.objects if o.type == "MESH" and o.active_material == lamp)
rider = [o for o in sleigh + santa if o.type == "MESH"] + [lamp_obj]
lo, hi = bounds(everything)
center = (lo + hi) / 2
cam = bpy.data.cameras.new("cam"); cam.type = "ORTHO"
co = bpy.data.objects.new("cam", cam); sc.collection.objects.link(co)
el = math.radians(-a.elev)
dist = 40
co.location = center + Vector((0, -dist * math.cos(el), dist * math.sin(el)))
co.rotation_euler = Euler((math.radians(90) - el, 0, 0))
w = (hi.x - lo.x) * 1.06
if a.crop:
    c0, c1 = [float(x) for x in a.crop.split(",")]
    center = Vector((lo.x + (c0 + c1) / 2, center.y, center.z))
    co.location = center + Vector((0, -dist * math.cos(el), dist * math.sin(el)))
    w = c1 - c0
h = (hi.z - lo.z) * 1.25 + 0.6
aspect = w / h
px_w = a.px
px_h = int(round(px_w / aspect / 8)) * 8
cam.ortho_scale = w
sc.camera = co
sc.render.resolution_x = px_w; sc.render.resolution_y = px_h; sc.render.resolution_percentage = 100
sc.render.film_transparent = True
sc.render.image_settings.file_format = "PNG"; sc.render.image_settings.color_mode = "RGBA"
sc.render.engine = "CYCLES"
sc.cycles.device = "CPU"
sc.cycles.samples = 16 if a.preview else a.samples
sc.cycles.use_denoising = True
sc.render.threads_mode = "FIXED"; sc.render.threads = a.threads
sc.view_settings.view_transform = "Filmic" if "Filmic" in [v.identifier for v in bpy.types.ColorManagedViewSettings.bl_rna.properties["view_transform"].enum_items] else "AgX"
sc.view_settings.exposure = 0.0
sc.render.fps = 24
os.makedirs(a.out, exist_ok=True)
# The reins, now that the frame is set: from Santa's hands, or from where the painted ones leave the painting.
bpy.context.view_layer.update()
for o in [o for o in sc.objects if o.name.startswith("reins")]:
    bpy.data.objects.remove(o, do_unlink=True)
everything = [o for o in sc.objects if o.type == "MESH"]
if a.rein_from:
    ow = cam.ortho_scale; oh = ow * px_h / px_w
    rot = co.matrix_world.to_3x3()
    d = (rot @ Vector((0, 0, -1))).normalized()
    for k, uv in enumerate(a.rein_from.split(";")):
        u, v = (float(t) for t in uv.split(","))
        p = co.matrix_world @ Vector(((u - 0.5) * ow, (0.5 - v) * oh, 0))
        start = p + d * ((0.0 - p.y) / d.y)
        reins(start, rein_to + Vector((0, (-1 if k == 0 else 1) * 0.35, 0)))
else:
    reins(hand, rein_to)
everything = [o for o in sc.objects if o.type == "MESH"]
crop = None
if a.pas == "team":
    for o in rider:
        o.hide_render = True
elif a.pas == "sleigh":
    for o in everything:
        if o not in rider:
            o.hide_render = True
    from bpy_extras.object_utils import world_to_camera_view
    bpy.context.view_layer.update()
    xs, ys = [], []
    for o in rider:
        for c in o.bound_box:
            v = world_to_camera_view(sc, co, o.matrix_world @ Vector(c)); xs.append(v.x); ys.append(v.y)
    m = 0.02
    crop = [max(0.0, min(xs) - m), max(0.0, min(ys) - m * aspect), min(1.0, max(xs) + m), min(1.0, max(ys) + m * aspect)]
    sc.render.resolution_x = int(px_w * a.zoom); sc.render.resolution_y = int(px_h * a.zoom)
    sc.render.use_border = True; sc.render.use_crop_to_border = True
    sc.render.border_min_x, sc.render.border_min_y, sc.render.border_max_x, sc.render.border_max_y = crop
frames = 1 if (a.preview or a.pas == "sleigh") else a.frames
start = int(run.frame_range[0])
for f in range(frames):
    sc.frame_set(start + f)
    sc.render.filepath = os.path.join(a.out, f"frame_{f:02d}.png")
    bpy.ops.render.render(write_still=True)
meta = {"frames": frames, "w": px_w, "h": px_h, "metres_w": w, "metres_h": h, "fps": 24, "cycle": cyc,
        "sleigh_x": ((slo.x + shi.x) / 2 - lo.x + (w - (hi.x - lo.x)) / 2) / w,
        # The sleigh pass's rectangle in the frame: x0, y0, x1, y1 in 0..1, y up (Blender's border).
        "crop": crop, "pass": a.pas}
with open(os.path.join(a.out, "meta.json"), "w") as f:
    json.dump(meta, f, indent=1)
print("DONE", meta)
