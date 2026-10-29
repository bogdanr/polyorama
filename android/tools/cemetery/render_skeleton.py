"""Render the cemetery skeleton frame strips (rise / walk) in moonlight.

Headless, Blender 4.2 LTS on DATA:

    blender -b --factory-startup --python render_skeleton.py -- --model SKEL.glb --out DIR \
        --mode walk|rise|still [--frames 8] [--walk-range 0:32] [--px 900] [--samples 48] \
        [--hunch 0] [--bone-material]

Model: a Mixamo-rigged skeleton (bone names `mixamorig:*`), e.g. Sketchfab
72dbc65f27d449d19fb1c3cf95857ccc "Grumpy Skeleton Walk Cycle" (TK_Pong, CC-BY), whose action is
a motion-capture walk in place (frames 0..64 = two cycles of 32).

  walk   samples `--frames` poses evenly over `--walk-range a:b` of the model's own action
  rise   ignores the action and poses the rig itself with Python (aim-bone keys):
         frame 0 = near arm raised straight up, reaching, body hunched; the other arm comes up to
         push; ends standing upright, arms down. Frames are evenly spaced in t = 0..1.
  still  rest pose (debug)

The skeleton faces +X (image right). Every frame is shifted so the lowest vertex sits on z = 0
(one feet baseline) and the hips stay at x = 0 (no root motion); the orthographic camera frame is
the union over all frames, so every frame shares one crop box. The rim light is the same as
render_prop.py: cold moon from the upper left and slightly behind, weak cold front fill.

Writes DIR/beauty_0001.png .. beauty_NNNN.png (RGBA straight alpha) + DIR/meta.json.
"""
import bpy, sys, os, json, math, argparse
import numpy as np
from mathutils import Vector, Matrix

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--model", required=True)
ap.add_argument("--out", required=True)
ap.add_argument("--mode", default="walk", choices=["walk", "rise", "still"])
ap.add_argument("--frames", type=int, default=8)
ap.add_argument("--walk-range", default="0:32")  # not --cycle: Cycles parses argv too
ap.add_argument("--forward-yaw", type=float, default=-90.0)  # turn the model to face +X
ap.add_argument("--hunch", type=float, default=0.0)          # extra forward spine bend (deg)
ap.add_argument("--px", type=int, default=900)               # render height in px
ap.add_argument("--samples", type=int, default=48)
ap.add_argument("--threads", type=int, default=6)
ap.add_argument("--margin", type=float, default=0.03)
ap.add_argument("--moon", type=float, default=14.0)
ap.add_argument("--fill", type=float, default=1.4)
ap.add_argument("--moon-az", type=float, default=5.0)
ap.add_argument("--moon-el", type=float, default=35.0)
ap.add_argument("--bone-material", action="store_true")
ap.add_argument("--only", type=int, default=0)               # render just frame N (debug)
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=a.model)
sc = bpy.context.scene
for o in list(sc.objects):
    if o.type in ("CAMERA", "LIGHT"):
        bpy.data.objects.remove(o, do_unlink=True)
arm = [o for o in sc.objects if o.type == "ARMATURE"][0]
meshes = [o for o in sc.objects if o.type == "MESH" and len(o.data.polygons) > 500]
for o in sc.objects:
    if o.type == "MESH" and o not in meshes:
        o.hide_render = True; o.hide_viewport = True
# Top-level parent of the rig: turned so the skeleton faces +X, moved per frame.
top = arm
while top.parent is not None:
    top = top.parent
holder = bpy.data.objects.new("holder", None); sc.collection.objects.link(holder)
top.parent = holder
holder.rotation_euler.z = math.radians(a.forward_yaw)

B = lambda n: next(pb for pb in arm.pose.bones if pb.name.split(":")[-1].rsplit("_", 1)[0] == n)

if a.bone_material:
    m = bpy.data.materials.new("bone"); m.use_nodes = True; nt = m.node_tree
    bs = nt.nodes["Principled BSDF"]
    tc = nt.nodes.new("ShaderNodeTexCoord")
    nz = nt.nodes.new("ShaderNodeTexNoise"); nz.inputs["Scale"].default_value = 0.35
    nz.inputs["Detail"].default_value = 8.0
    nt.links.new(tc.outputs["Object"], nz.inputs["Vector"])
    rp = nt.nodes.new("ShaderNodeValToRGB")
    rp.color_ramp.elements[0].position = 0.35; rp.color_ramp.elements[0].color = (0.30, 0.26, 0.19, 1)
    rp.color_ramp.elements[1].position = 0.65; rp.color_ramp.elements[1].color = (0.66, 0.61, 0.50, 1)
    nt.links.new(nz.outputs["Fac"], rp.inputs["Fac"])
    ao = nt.nodes.new("ShaderNodeAmbientOcclusion"); ao.inputs["Distance"].default_value = 3.0
    nt.links.new(rp.outputs["Color"], ao.inputs["Color"])
    nt.links.new(ao.outputs["Color"], bs.inputs["Base Color"])
    bs.inputs["Roughness"].default_value = 0.55
    for o in meshes:
        o.data.materials.clear(); o.data.materials.append(m)

dg = bpy.context.evaluated_depsgraph_get()


def upd():
    bpy.context.view_layer.update()


def mesh_points():
    upd()
    dg = bpy.context.evaluated_depsgraph_get()
    pts = []
    for o in meshes:
        ev = o.evaluated_get(dg)
        me = ev.to_mesh()
        co = np.empty(len(me.vertices) * 3, np.float32); me.vertices.foreach_get("co", co)
        co = co.reshape(-1, 3)
        mw = np.array(ev.matrix_world)
        pts.append(co @ mw[:3, :3].T + mw[:3, 3])
        ev.to_mesh_clear()
    return np.concatenate(pts)


def world_mat(pb):
    return arm.matrix_world @ pb.matrix


def set_world(pb, M):
    pb.matrix = arm.matrix_world.inverted() @ M
    upd()


def aim(name, d):
    pb = B(name); upd()
    M = world_mat(pb)
    cur = (M.to_3x3() @ Vector((0, 1, 0))).normalized()
    q = cur.rotation_difference(Vector(d).normalized())
    h = M.translation
    set_world(pb, Matrix.Translation(h) @ q.to_matrix().to_4x4() @ Matrix.Translation(-h) @ M)


def bend(name, axis, deg):
    pb = B(name); upd()
    M = world_mat(pb); h = M.translation
    R = Matrix.Rotation(math.radians(deg), 4, Vector(axis))
    set_world(pb, Matrix.Translation(h) @ R @ Matrix.Translation(-h) @ M)


def lerp_keys(keys, t):
    """keys: [(t, value tuple or float)] -> piecewise linear (smoothstep inside a segment)."""
    for (t0, v0), (t1, v1) in zip(keys, keys[1:]):
        if t <= t1:
            u = 0 if t1 == t0 else (t - t0) / (t1 - t0)
            u = u * u * (3 - 2 * u)
            if isinstance(v0, (int, float)):
                return v0 + (v1 - v0) * u
            return tuple(x0 + (x1 - x0) * u for x0, x1 in zip(v0, v1))
    return keys[-1][1]


# World directions after the holder turn: forward +X, up +Z, skeleton's left = +Y, so the
# camera (at -Y) sees its right side. The near (right) arm is the one that breaks out first.
RISE = {
    "RightArm":     [(0, (0.12, -0.12, 1)), (0.45, (0.85, -0.2, 0.55)), (1, (0.06, -0.16, -1))],
    "RightForeArm": [(0, (0.08, -0.05, 1)), (0.45, (0.95, -0.1, 0.25)), (1, (0.12, -0.08, -1))],
    "RightHand":    [(0, (0.15, 0, 1)), (0.45, (1, 0, 0.0)), (1, (0.15, 0, -1))],
    "LeftArm":      [(0, (0.15, 0.2, -1)), (0.3, (0.6, 0.2, 0.8)), (0.7, (0.5, 0.2, -0.6)),
                     (1, (0.06, 0.16, -1))],
    "LeftForeArm":  [(0, (0.3, 0.1, -1)), (0.3, (0.7, 0.05, 0.75)), (0.7, (0.8, 0.05, -0.3)),
                     (1, (0.12, 0.08, -1))],
    "LeftHand":     [(0, (0.3, 0, -1)), (0.3, (0.8, 0, 0.6)), (0.7, (0.8, 0, -0.5)), (1, (0.15, 0, -1))],
    "RightUpLeg":   [(0, (0.3, -0.06, -1)), (1, (0.04, -0.06, -1))],
    "LeftUpLeg":    [(0, (0.3, 0.06, -1)), (1, (0.04, 0.06, -1))],
    "RightLeg":     [(0, (-0.25, 0, -1)), (1, (-0.02, 0, -1))],
    "LeftLeg":      [(0, (-0.25, 0, -1)), (1, (-0.02, 0, -1))],
    "RightFoot":    [(0, (1, 0, -0.3)), (1, (1, 0, -0.3))],
    "LeftFoot":     [(0, (1, 0, -0.3)), (1, (1, 0, -0.3))],
}
SPINE = [(0, 22.0), (0.4, 32.0), (1, 12.0)]          # forward bend, split over 3 spine bones
HEAD = [(0, -35.0), (0.5, 5.0), (1, 12.0)]           # + = looks down


def pose_rise(t):
    arm.animation_data_clear()
    for pb in arm.pose.bones:
        pb.matrix_basis = Matrix.Identity(4)
    upd()
    # The rest pose may face the other way than the action did: face the pelvis to +X first,
    # because the aim directions below are world directions.
    lat = world_mat(B("LeftUpLeg")).translation - world_mat(B("RightUpLeg")).translation
    holder.rotation_euler.z -= math.atan2(lat.y, lat.x) - math.pi / 2
    upd()
    sp = lerp_keys(SPINE, t)
    # Arms first to a neutral "down" so the shoulders do not drag the T-pose through the bend.
    for n in ("Spine", "Spine1", "Spine2"):
        bend(n, (0, 1, 0), sp / 3)
    bend("Neck", (0, 1, 0), lerp_keys(HEAD, t) * 0.4)
    bend("Head", (0, 1, 0), lerp_keys(HEAD, t) * 0.6)
    for n in ("RightArm", "RightForeArm", "RightHand", "LeftArm", "LeftForeArm", "LeftHand",
              "RightUpLeg", "RightLeg", "RightFoot", "LeftUpLeg", "LeftLeg", "LeftFoot"):
        aim(n, lerp_keys(RISE[n], t))


def hunch():
    if a.hunch:
        for n in ("Spine", "Spine1", "Spine2"):
            bend(n, (0, 1, 0), a.hunch / 3)


# Frame list: a function that poses frame i.
n = max(1, a.frames)
if a.mode == "walk":
    c0, c1 = (float(x) for x in a.walk_range.split(":"))
    def pose(i):
        f = c0 + (c1 - c0) * i / n
        sc.frame_set(int(math.floor(f)), subframe=f - math.floor(f))
        hunch()
elif a.mode == "rise":
    def pose(i):
        pose_rise(i / max(1, n - 1))
else:
    n = 1
    def pose(i):
        arm.animation_data_clear()
        for pb in arm.pose.bones:
            pb.matrix_basis = Matrix.Identity(4)
        upd()

# Pass 1: per-frame offsets (feet on z=0, hips at x=y=0) and the union frame.
# The mocap turns the whole body (pelvis yaw sways up to ~45 deg): turn the holder per frame so
# the pelvis always faces +X, otherwise some frames show the skeleton from the front.
offs, yaws, lo, hi = [], [], None, None
for i in range(n):
    holder.location = (0, 0, 0)
    holder.rotation_euler.z = math.radians(a.forward_yaw)
    pose(i); upd()
    lat = world_mat(B("LeftUpLeg")).translation - world_mat(B("RightUpLeg")).translation
    yaw = holder.rotation_euler.z - (math.atan2(lat.y, lat.x) - math.pi / 2)
    yaws.append(yaw)
    holder.rotation_euler.z = yaw; upd()
    P = mesh_points()
    hp = world_mat(B("Hips")).translation
    off = Vector((-hp.x, -hp.y, -float(P[:, 2].min())))
    offs.append(off)
    l = P.min(0) + np.array(off); h = P.max(0) + np.array(off)
    lo = l if lo is None else np.minimum(lo, l); hi = h if hi is None else np.maximum(hi, h)
size = hi - lo
print("SKEL_SIZE", size, "frames", n)

cam_d = bpy.data.cameras.new("cam"); cam_d.type = "ORTHO"
cam = bpy.data.objects.new("cam", cam_d); sc.collection.objects.link(cam); sc.camera = cam
w_m = (hi[0] - lo[0]) * (1 + 2 * a.margin); h_m = (hi[2] - lo[2]) * (1 + 2 * a.margin)
cx, cz = (hi[0] + lo[0]) / 2, (hi[2] + lo[2]) / 2
s = float(max(size))
cam.location = (cx, -(3 * s + 10), cz); cam.rotation_euler = (math.pi / 2, 0, 0)
cam_d.clip_end = 10 * s + 50
cam_d.ortho_scale = max(w_m, h_m)
sc.render.resolution_percentage = 100
if h_m >= w_m:
    sc.render.resolution_y = a.px; sc.render.resolution_x = max(8, round(a.px * w_m / h_m))
else:
    sc.render.resolution_x = a.px; sc.render.resolution_y = max(8, round(a.px * h_m / w_m))


def sun(name, d, e, col, ang):
    L = bpy.data.lights.new(name, "SUN"); L.energy = e; L.color = col; L.angle = math.radians(ang)
    o = bpy.data.objects.new(name, L); sc.collection.objects.link(o)
    o.rotation_euler = (-Vector(d)).to_track_quat("-Z", "Y").to_euler()


az, el = math.radians(a.moon_az), math.radians(a.moon_el)
sun("moon", (-math.cos(el) * math.cos(az), math.cos(el) * math.sin(az), math.sin(el)), a.moon,
    (0.78, 0.87, 1.0), 1.0)
F = bpy.data.lights.new("fill", "AREA"); F.size = 2 * s; F.color = (0.62, 0.72, 0.95)
F.energy = 18.0 * s * s * a.fill
fo = bpy.data.objects.new("fill", F); sc.collection.objects.link(fo)
ctr = Vector((cx, 0, cz))
fo.location = ctr + Vector((-0.6 * s, -2.5 * s, 0.8 * s))
fo.rotation_euler = (ctr - fo.location).to_track_quat("-Z", "Y").to_euler()

w = bpy.data.worlds.new("black"); w.use_nodes = True
w.node_tree.nodes["Background"].inputs[1].default_value = 0.0; sc.world = w
sc.render.engine = "CYCLES"; sc.cycles.device = "CPU"; sc.cycles.samples = a.samples
sc.cycles.use_denoising = True; sc.cycles.max_bounces = 4
sc.cycles.filter_width = 1.0
sc.render.threads_mode = "FIXED"; sc.render.threads = a.threads
sc.render.film_transparent = True
sc.view_settings.view_transform = "AgX"; sc.view_settings.look = "AgX - Medium High Contrast"
sc.render.image_settings.file_format = "PNG"; sc.render.image_settings.color_mode = "RGBA"

for i in range(n):
    if a.only and i + 1 != a.only:
        continue
    holder.location = (0, 0, 0)
    holder.rotation_euler.z = math.radians(a.forward_yaw)
    pose(i)
    holder.rotation_euler.z = yaws[i]
    holder.location = offs[i]; upd()
    sc.render.filepath = os.path.join(a.out, "beauty_%04d.png" % (i + 1))
    bpy.ops.render.render(write_still=True)
    print("SKEL_FRAME", i + 1)

from bpy_extras.object_utils import world_to_camera_view
bp = world_to_camera_view(sc, cam, Vector((0, 0, 0)))
W, H = sc.render.resolution_x, sc.render.resolution_y
json.dump({"px": [W, H], "anchor_px": [bp.x * W, (1 - bp.y) * H], "size_m": [float(x) for x in size],
           "frames": n, "settings": vars(a)}, open(os.path.join(a.out, "meta.json"), "w"), indent=1)
print("SKEL_RENDER_OK", W, H, n)
