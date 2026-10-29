"""Skeleton animation for the cemetery: Mixamo-clip retarget + hand-keyed beats, rendered as
albedo / normal passes (round 2: the app relights every sprite itself).

Headless, Blender 4.2 LTS on DATA:

    blender -b --factory-startup --python skelanim.py -- --skel SKEL.glb --out DIR \
        --mode preview --clip CLIP.glb [--range a:b] [--frames 12]
    blender ... -- --skel SKEL.glb --out DIR --mode walk   --clip WALK.glb --range a:b --frames 20
    blender ... -- --skel SKEL.glb --out DIR --mode emerge --clip STANDUP.glb --frames 48

The skeleton (TK.Pong "Grumpy Skeleton Walk Cycle", Sketchfab 72dbc65f..., CC-BY, Mixamo rig) is
driven by a Mixamo motion-capture clip of any Mixamo character: bone names are matched after the
namespace (`mixamorig:` / `Zombie:`) and the Sketchfab `_NN` suffix are stripped.

Retarget (rest-pose independent): every limb/spine bone is AIMED so that it points where the
source bone points in world space (head -> child joint); hips, head and hands copy the source's
world rotation delta from its rest pose (keeps pelvis tilt, skull roll, palm direction). The hips
translation is scaled by the hip-height ratio. Feet: optional per-frame ground snap.

Output per frame: DIR/f_NNNN.npz with float16 `albedo` (linear RGB, = diffuse colour x AO pass),
`normal` (camera space: x right, y up, z towards camera), `alpha`; plus DIR/meta.json with the
fixed camera framing and the ground/anchor point in pixels. export_passes.py makes the atlases.
"""
import bpy, sys, os, json, math, argparse
import numpy as np
from mathutils import Vector, Matrix, Quaternion

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--skel", required=True)
ap.add_argument("--clip", required=True)
ap.add_argument("--out", required=True)
ap.add_argument("--mode", default="preview", choices=["preview", "walk", "emerge", "climb"])
ap.add_argument("--range", default="")             # clip frames a:b (default: whole action)
ap.add_argument("--frames", type=int, default=12)
ap.add_argument("--px-per-m", type=float, default=0)  # fixed scale; 0 = fit --px
ap.add_argument("--px", type=int, default=360)
ap.add_argument("--samples", type=int, default=24)
ap.add_argument("--threads", type=int, default=6)
ap.add_argument("--mirror-clip", action="store_true")   # swap left/right of the clip
ap.add_argument("--snap-feet", action="store_true")     # lowest foot joint on z=0 every frame
ap.add_argument("--emerge-depth", type=float, default=0.34)  # metres the lying body starts under
ap.add_argument("--zombify", action="store_true")         # walk: dangling arm, head loll layer
ap.add_argument("--stand-px", type=float, default=0)      # fixed scale: rest height -> px
ap.add_argument("--beauty", action="store_true")       # also write a lit PNG (preview)
ap.add_argument("--only", default="")                  # comma list of frame indices (debug)
ap.add_argument("--dump-pose", default="")             # walk: write frame 0's bone rotations (JSON)
ap.add_argument("--end-pose", default="")              # climb: blend into this pose at the end
ap.add_argument("--dur", type=float, default=6.6)      # climb: seconds the strip covers
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene


def import_glb(path):
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=path)
    new = [o for o in bpy.data.objects if o not in before]
    for o in new:
        if o.type in ("CAMERA", "LIGHT"):
            bpy.data.objects.remove(o, do_unlink=True)
    return [o for o in new if o.name in bpy.data.objects]


def norm_name(n):
    n = n.split(":")[-1]
    head, _, tail = n.rpartition("_")
    return head if head and tail.isdigit() else n


# --- Target skeleton
T_objs = import_glb(a.skel)
T = [o for o in T_objs if o.type == "ARMATURE"][0]
T.animation_data_clear()
T_meshes = [o for o in T_objs if o.type == "MESH" and len(o.data.polygons) > 500]
for o in T_objs:
    if o.type == "MESH" and o not in T_meshes:
        o.hide_render = True
TB = {norm_name(pb.name): pb for pb in T.pose.bones}

# --- Source clip (meshes hidden)
S_objs = import_glb(a.clip)
S = [o for o in S_objs if o.type == "ARMATURE"][0]
for o in S_objs:
    if o.type == "MESH":
        o.hide_render = True; o.hide_viewport = True
SB = {norm_name(pb.name): pb for pb in S.pose.bones}
act = S.animation_data.action
c0, c1 = act.frame_range
if a.range:
    c0, c1 = (float(x) for x in a.range.rstrip("!").split(":"))
if a.mirror_clip:
    swap = lambda n: n.replace("Left", "#").replace("Right", "Left").replace("#", "Right")
else:
    swap = lambda n: n


def top_of(o):
    while o.parent is not None:
        o = o.parent
    return o


def holder_for(o, name):
    h = bpy.data.objects.new(name, None); sc.collection.objects.link(h)
    top_of(o).parent = h
    return h


HT = holder_for(T, "holder_T")
HS = holder_for(S, "holder_S")


def upd():
    bpy.context.view_layer.update()


def wmat(arm, pb):
    return arm.matrix_world @ pb.matrix


def rest_world(arm, B):
    arm.data.pose_position = "REST"; upd()
    r = {n: wmat(arm, pb).copy() for n, pb in B.items()}
    arm.data.pose_position = "POSE"; upd()
    return r


def lateral_yaw(arm, B):
    """Yaw (rad) of the pelvis lateral axis LeftUpLeg - RightUpLeg; facing +X means lateral +Y."""
    l = wmat(arm, B["LeftUpLeg"]).translation - wmat(arm, B["RightUpLeg"]).translation
    return math.atan2(l.y, l.x) - math.pi / 2


# Face both rigs to +X (rest pose), so world deltas mean the same thing for both.
for arm, B, H in ((T, TB, HT), (S, SB, HS)):
    arm.data.pose_position = "REST"; upd()
    H.rotation_euler.z = -lateral_yaw(arm, B); upd()
    arm.data.pose_position = "POSE"; upd()
if a.mirror_clip:
    HS.scale = (1, -1, 1)   # mirror the clip across the sagittal plane (left <-> right)
    upd()
RT = rest_world(T, TB)
RS = rest_world(S, SB)
hip_h_T = RT["Hips"].translation.z - min(RT[n].translation.z for n in ("LeftToeBase", "RightToeBase"))
hip_h_S = RS["Hips"].translation.z - min(RS[n].translation.z for n in ("LeftToeBase", "RightToeBase"))
K = hip_h_T / hip_h_S
print("RETARGET scale", K, "hipT", hip_h_T, "hipS", hip_h_S)

# Bone -> child joint used to aim it. Fingers: chain 1->2->3->4.
AIM = {"Spine": "Spine1", "Spine1": "Spine2", "Spine2": "Neck", "Neck": "Head"}
for s in ("Left", "Right"):
    AIM.update({s + "Shoulder": s + "Arm", s + "Arm": s + "ForeArm", s + "ForeArm": s + "Hand",
                s + "UpLeg": s + "Leg", s + "Leg": s + "Foot", s + "Foot": s + "ToeBase",
                s + "ToeBase": s + "Toe_End"})
    for f in ("Thumb", "Index", "Middle", "Ring", "Pinky"):
        for i in (1, 2, 3):
            AIM[f"{s}Hand{f}{i}"] = f"{s}Hand{f}{i + 1}"
DELTA = ["Hips", "Head", "LeftHand", "RightHand"]
ORDER = [pb for pb in T.pose.bones]   # pose.bones is parent-first


def set_world(pb, M):
    pb.matrix = T.matrix_world.inverted() @ M


def rot_about(M, h, R3):
    return Matrix.Translation(h) @ R3.to_4x4() @ Matrix.Translation(-h) @ M


def src_world(n):
    return wmat(S, SB[swap(n)])


def retarget(frame):
    """Pose T from S at clip frame `frame` (float)."""
    sc.frame_set(int(math.floor(frame)), subframe=frame - math.floor(frame))
    for pb in T.pose.bones:
        pb.matrix_basis = Matrix.Identity(4)
    upd()
    # cache all source world matrices once (they do not depend on T)
    src = {n: src_world(n) for n in TB if swap(n) in SB}
    for pb in ORDER:
        n = norm_name(pb.name)
        if n not in src:
            continue
        if n in DELTA:
            M = wmat(T, pb)
            D = src[n].to_quaternion() @ RS[swap(n)].to_quaternion().inverted()
            R = D @ RT[n].to_quaternion()
            h = M.translation
            if n == "Hips":
                h = RT["Hips"].translation + (src["Hips"].translation - RS[swap("Hips")].translation) * K
            set_world(pb, Matrix.Translation(h) @ R.to_matrix().to_4x4() @ Matrix.Diagonal(M.to_scale()).to_4x4())
            upd()
        elif n in AIM and AIM[n] in src and AIM[n] in TB:
            M = wmat(T, pb)
            child = TB[AIM[n]]
            vt = (T.matrix_world @ (pb.matrix @ (pb.bone.matrix_local.inverted() @ child.bone.head_local))) - M.translation
            vs = src[AIM[n]].translation - src[n].translation
            if vt.length < 1e-6 or vs.length < 1e-6:
                continue
            q = vt.rotation_difference(vs)
            set_world(pb, rot_about(M, M.translation, q.to_matrix()))
            upd()


def joint(n):
    return wmat(T, TB[n]).translation.copy()


def aim_bone(n, target_dir):
    pb = TB[n]; upd()
    M = wmat(T, pb)
    child = TB[AIM.get(n) or n + "Middle1"]
    vt = (T.matrix_world @ (pb.matrix @ (pb.bone.matrix_local.inverted() @ child.bone.head_local))) - M.translation
    q = vt.rotation_difference(Vector(target_dir))
    set_world(pb, rot_about(M, M.translation, q.to_matrix())); upd()


def turn_bone(n, axis, deg):
    pb = TB[n]; upd()
    M = wmat(T, pb)
    set_world(pb, rot_about(M, M.translation, Matrix.Rotation(math.radians(deg), 3, Vector(axis))))
    upd()


def ik_arm(side, target, pole, weight=1.0):
    """Analytic 2-bone IK: put the wrist of `side` arm on `target` (world), elbow towards `pole`.
    weight blends from the current pose (0) to the IK solution (1)."""
    if weight <= 0:
        return
    s = joint(side + "Arm"); e = joint(side + "ForeArm"); w = joint(side + "Hand")
    la, lb = (e - s).length, (w - e).length
    cur = w
    tgt = cur.lerp(Vector(target), weight)
    d = tgt - s
    dist = min(d.length, (la + lb) * 0.999)
    d.normalize()
    cos_a = (la * la + dist * dist - lb * lb) / (2 * la * dist)
    cos_a = max(-1, min(1, cos_a))
    p = (Vector(pole) - s); p = (p - d * p.dot(d)).normalized()
    elbow = s + d * (la * cos_a) + p * (la * math.sqrt(max(0, 1 - cos_a * cos_a)))
    aim_bone(side + "Arm", elbow - s)
    aim_bone(side + "ForeArm", s + d * dist - joint(side + "ForeArm"))


def curl_fingers(side, amount, spread=0.0):
    """amount 0 = as is, 1 = claw (each finger joint bent ~50 deg towards the palm)."""
    upd()
    hand = wmat(T, TB[side + "Hand"])
    palm_axis = hand.to_3x3() @ Vector((1, 0, 0))   # local X of the hand ~ across the knuckles
    for f in ("Index", "Middle", "Ring", "Pinky"):
        for i in (1, 2, 3):
            n = f"{side}Hand{f}{i}"
            if n in TB:
                turn_bone(n, palm_axis, 55 * amount * (1.25 if i == 1 else 1.0))
    if f"{side}HandThumb1" in TB:
        turn_bone(f"{side}HandThumb2", palm_axis, 30 * amount)


def mesh_points():
    upd()
    dg = bpy.context.evaluated_depsgraph_get()
    pts = []
    for o in T_meshes:
        ev = o.evaluated_get(dg); me = ev.to_mesh()
        co = np.empty(len(me.vertices) * 3, np.float32); me.vertices.foreach_get("co", co)
        mw = np.array(ev.matrix_world)
        pts.append(co.reshape(-1, 3) @ mw[:3, :3].T + mw[:3, 3])
        ev.to_mesh_clear()
    return np.concatenate(pts)


def smooth(u):
    u = max(0.0, min(1.0, u)); return u * u * (3 - 2 * u)


def ease_out(u):
    u = max(0.0, min(1.0, u)); return 1 - (1 - u) ** 3


def ease_in(u):
    u = max(0.0, min(1.0, u)); return u ** 3


def seg(t, t0, t1):
    return 0.0 if t <= t0 else 1.0 if t >= t1 else (t - t0) / (t1 - t0)


# ------------------------------------------------------------------------------------------------
# Poses per output frame
# ------------------------------------------------------------------------------------------------
n = max(1, a.frames)
YAW = {i: 0.0 for i in range(n)}
# Model units: the skeleton is not in metres. U = model units per real metre (hip height 0.95 m).
U = hip_h_T / 0.95
TAU = 2 * math.pi
if a.mode in ("preview", "walk"):
    span = c1 - c0

    def pose(i):
        ph = i / n                                   # cycle phase 0..1 (loops)
        f = c0 + span * ph if a.mode == "walk" else c0 + span * i / max(1, n - 1)
        retarget(f)
        if a.mode == "walk" and a.zombify:
            # Upper-body layer on the mocap shamble (all terms periodic in the cycle -> loops):
            # far (left) arm dangles like dead weight with lagging pendulum swing (overlap),
            # near (right) arm half raised, shoulders roll, head lolls and bobs late.
            sw = math.sin(TAU * ph + 0.9)
            sw2 = math.sin(TAU * ph + 0.9 - 0.7)       # forearm lags the upper arm
            sw3 = math.sin(TAU * ph + 0.9 - 1.3)       # hand lags the forearm
            aim_bone("LeftArm", (0.10 + 0.16 * sw, 0.16, -1))
            aim_bone("LeftForeArm", (0.22 + 0.22 * sw2, 0.08, -1))
            aim_bone("LeftHand", (0.30 + 0.25 * sw3, 0.05, -1))
            curl_fingers("Left", 0.35)
            turn_bone("RightArm", (0, 1, 0), 28 + 5 * math.sin(TAU * ph + 2.0))
            turn_bone("RightForeArm", (0, 1, 0), -12)
            curl_fingers("Right", 0.55 + 0.1 * math.sin(TAU * ph * 2))
            turn_bone("Spine2", (0, 0, 1), 7 * math.sin(TAU * ph + 0.3))       # shoulder roll
            turn_bone("Spine2", (1, 0, 0), 4 * math.sin(TAU * ph + 0.3))
            turn_bone("Neck", (0, 1, 0), 10)
            turn_bone("Head", (1, 0, 0), 11 * math.sin(TAU * ph - 0.6))         # loll sideways
            turn_bone("Head", (0, 1, 0), 6 + 7 * math.sin(TAU * 2 * ph - 1.4))   # late bob
        return Vector((0, 0, 0))
elif a.mode == "emerge":
    # EMERGE, 4.5 s. Body mechanics from the Mixamo mocap "Zombie Stand Up" (lies on its back,
    # sits up, gets its feet under it, stands hunched); hand-keyed beats layered on top:
    #   0.00-0.30  nothing above ground: the body lies on its back under the surface
    #   0.30-0.40  right hand bursts up (fast ease-out jerk with overshoot), fingers claw open,
    #              wrist twists; 0.40-0.95 tension: tremble, claws the air, sinks a little
    #   0.95-1.03  left hand punches up
    #   1.05-1.30  both hands slam flat on the ground (2-bone IK), elbows up, weight onto them
    #   1.30-2.90  sit-up (clip 4..26) in three effortful heaves; the body rises in matching
    #              jerks (stall, surge); the skull comes out tilted, chin down, then lifts
    #   2.90-3.70  one knee out, drags itself up (clip 26..52), hands leave the ground
    #   3.70-4.50  stands (clip 52..64), stagger, head snaps round to the camera, sway
    DUR = 4.5
    depth = a.emerge_depth * U
    # The clip's own floor: put the feet of its final standing pose on z = 0.
    retarget(c1)
    FLOOR = -min(joint(n_).z for n_ in ("LeftToeBase", "RightToeBase", "LeftToe_End", "RightToe_End"))
    print("EMERGE floor offset", FLOOR)

    def pulses(u, marks):
        k = min(len(marks) - 2, int(u * (len(marks) - 1))); uu = u * (len(marks) - 1) - k
        return marks[k] + (marks[k + 1] - marks[k]) * ease_out(min(1, uu * 1.35))

    def clip_frame(t):
        if t < 1.30:
            return c0 + 3 * smooth(seg(t, 0.25, 1.3))
        if t < 2.90:
            return c0 + 3 + 23 * pulses(seg(t, 1.30, 2.90), (0, 0.22, 0.30, 0.62, 0.70, 1.0))
        if t < 3.70:
            return c0 + 26 + 26 * smooth(seg(t, 2.90, 3.70))
        return c0 + 52 + (c1 - c0 - 52) * ease_out(seg(t, 3.70, 4.30))

    def sink(t):
        if t < 1.30:
            return -depth - 0.03 * U * smooth(seg(t, 0.45, 0.9)) + 0.03 * U * smooth(seg(t, 1.0, 1.3))
        # sit-up: the torso comes out but the legs stay under (only 28 % of the depth is gained);
        # get-up: one knee out, the body drags itself the rest of the way in two efforts
        if t < 2.90:
            return -depth * (1 - 0.28 * pulses(seg(t, 1.30, 2.90), (0, 0.40, 0.48, 0.85, 0.9, 1.0)))
        if t < 3.70:
            return -depth * 0.72 * (1 - pulses(seg(t, 2.90, 3.70), (0, 0.45, 0.55, 1.0)))
        return 0.0

    def pose(i):
        t = DUR * i / (n - 1)
        retarget(clip_frame(t))
        off = Vector((0, 0, FLOOR + sink(t)))
        HT.location = off; upd()
        # Legs lie flat under the soil until the sit-up (the clip's first pose has one knee up,
        # which would poke out of the ground); blend into the clip's legs during the sit-up.
        lw = 1 - smooth(seg(t, 1.4, 2.2))
        if lw > 0:
            for side, lat in (("Left", 0.10), ("Right", -0.10)):
                for b_, d_ in ((side + "UpLeg", (1, lat, -0.08)), (side + "Leg", (1, lat * 0.5, -0.03)),
                               (side + "Foot", (0.5, 0, 1))):
                    pb = TB[b_]; upd(); M = wmat(T, pb)
                    ch = TB[AIM[b_]]
                    vt = (T.matrix_world @ (pb.matrix @ (pb.bone.matrix_local.inverted() @ ch.bone.head_local))) - M.translation
                    tgt = vt.normalized().lerp(Vector(d_).normalized(), lw)
                    aim_bone(b_, tgt)
        sh_r, sh_l = joint("RightArm"), joint("LeftArm")
        up = Vector((0, 0, 1))
        # Beat 1: right hand
        if 0.30 <= t < 1.30:
            reach = ease_out(seg(t, 0.30, 0.40)) * 1.08 - 0.08 * smooth(seg(t, 0.40, 0.52))
            sinkb = -0.06 * smooth(seg(t, 0.6, 0.9))
            trem = 0.012 * math.sin(t * 70.0) * smooth(seg(t, 0.40, 0.48)) * (1 - smooth(seg(t, 0.9, 1.0)))
            claw_x = 0.06 * math.sin((t - 0.5) * 8.0) * smooth(seg(t, 0.5, 0.7))
            tgt = sh_r + Vector((0.08 + claw_x, -0.06, 0)) * U + up * (0.66 * reach + sinkb + trem) * U
            ik_arm("Right", tgt, sh_r + Vector((-0.4, -0.4, 0.1)) * U, 1 - smooth(seg(t, 1.05, 1.25)))
            turn_bone("RightHand", (0, 0, 1), 80 * math.sin(math.pi * 0.8 * seg(t, 0.33, 0.62))
                      - 25 * smooth(seg(t, 0.7, 0.95)))
            turn_bone("RightHand", (0, 1, 0), -25 * smooth(seg(t, 0.40, 0.5)))
            claw = 0.9 * (1 - ease_out(seg(t, 0.32, 0.40))) + 0.7 * smooth(seg(t, 0.55, 0.72)) \
                - 0.5 * smooth(seg(t, 0.78, 0.92)) + 0.4 * smooth(seg(t, 0.95, 1.05))
            curl_fingers("Right", claw)
        # Beat 2: left hand
        if 0.95 <= t < 1.30:
            reach = ease_out(seg(t, 0.95, 1.03)) * 1.06 - 0.06 * smooth(seg(t, 1.03, 1.1))
            tgt = sh_l + Vector((0.32, 0.08, 0)) * U + up * 0.60 * reach * U
            ik_arm("Left", tgt, sh_l + Vector((-0.4, 0.4, 0.1)) * U, 1 - smooth(seg(t, 1.08, 1.27)))
            curl_fingers("Left", 0.85 * (1 - ease_out(seg(t, 0.96, 1.03))) + 0.3)
        # Slam + push: wrists pinned flat on the ground beside the chest, elbows up
        pw = ease_in(seg(t, 1.08, 1.22)) ** 0.5 * (1 - smooth(seg(t, 2.6, 3.2)))
        if pw > 0:
            for side, lat in (("Right", -0.30), ("Left", 0.30)):
                sh = joint(side + "Arm")
                tgt = Vector((sh.x + 0.20 * U, lat * U, 0.05 * U))
                ik_arm(side, tgt, sh + Vector((-0.5, lat * 1.5, 0.6)) * U, pw)
                curl_fingers(side, -0.3 * pw)
                turn_bone(side + "Hand", (0, 1, 0), 35 * pw)    # palm down, flat
        # Skull: tilted and chin down while it surfaces, then lifts
        if 1.3 <= t < 3.4:
            k = smooth(seg(t, 1.4, 1.9)) * (1 - smooth(seg(t, 2.9, 3.4)))
            turn_bone("Head", (1, 0, 0), 22 * k)
            turn_bone("Head", (0, 1, 0), 15 * k)
        # Stand: stagger, head snap to the camera (-Y), sway
        if t >= 3.55:
            st = seg(t, 3.55, 4.5)
            damp = 1 - 0.6 * st
            turn_bone("Spine", (1, 0, 0), 5 * math.sin((t - 3.55) * 6.0) * damp)
            turn_bone("Spine1", (0, 1, 0), 3 * math.sin((t - 3.55) * 4.0 + 1) * damp)
            snap = ease_out(seg(t, 3.85, 3.95))
            turn_bone("Neck", (0, 0, 1), -30 * snap)
            turn_bone("Head", (0, 0, 1), -48 * snap - 6 * math.sin((t - 3.95) * 9) * snap * (1 - st))
            turn_bone("Head", (1, 0, 0), -12 * snap)
            # stagger: a lurch forward with a knee dip, then a slow lean back and sway
            lurch = math.sin(math.pi * seg(t, 3.6, 4.0))
            off.x += (0.07 * lurch + 0.03 * math.sin((t - 3.55) * 4.5) * damp) * U
            off.z -= 0.035 * lurch * U
            turn_bone("Spine", (0, 1, 0), 8 * lurch)
            off.z += 0.0
            HT.location = off; upd()
        HT.location = (0, 0, 0); upd()
        return off

else:
    # CLIMB (round 3, owner 2026-10-29: "coming slowly out of the ground is not realistic"): the
    # body is upright in the grave and hauls itself out over the edge like a man out of a pit.
    # Body mechanics: Mixamo mocap "Climbing To Top" (braced hang on a ledge, pull-up, knee over,
    # stand), its ledge put on the ground plane; hand-keyed beats before and after:
    # (times after the hand's search are HAND_S later in the strip; the code keys them unshifted)
    #   0.00-0.18  right hand punches up through the soil to the elbow (the body is held with the
    #              shoulder SHOULDER_DEEP under the grass, so the arm can reach out, and the neck
    #              bowed so the skull stays under), fingers spread
    #   0.12-1.72  it claws the air: grasps, twitches, a second push up, the wrist turns: searching
    #   1.72-1.84  slams down flat on the grass where the climb's hand grips, fingers dig in
    #   1.84-1.94  left hand punches up, 1.94-2.10 slams down beside it
    #   2.10-2.40  strain: hands pinned, the hidden body heaves up to the hang (tremor)
    #   2.40-5.10  the climb, real time with two short stalls (effort), skull first over the edge
    #   5.10-5.60  settles into the walk's hunch (--end-pose), the skull snaps round to the camera
    #   5.60-DUR   holds the stare, then the skull swings slowly back to where it will walk
    DUR = a.dur
    end_pose = json.load(open(a.end_pose)) if a.end_pose else None
    retarget(c1)
    FLOOR = -min(joint(n_).z for n_ in ("LeftToeBase", "RightToeBase", "LeftToe_End", "RightToe_End"))
    retarget(c0)
    GRIP = {sd: joint(sd + "Hand") + Vector((0, 0, FLOOR)) for sd in ("Left", "Right")}
    print("CLIMB clip grip z", GRIP["Right"].z / U, GRIP["Left"].z / U)
    for g_ in GRIP.values():
        g_.z = 0.03 * U        # the clip grips a little under its ledge: on the grass here
    print("CLIMB floor", FLOOR, "head z", (joint("Head").z + FLOOR) / U)
    HAND_S = 1.0                 # the right hand's search, longer than the 0.6 s it had (owner: "first a hand")
    SHOULDER_DEEP = 0.30 * U     # the hidden right shoulder under the grass while the hands come out
    HT.location = Vector((0, 0, FLOOR)); upd()
    DEEP = -SHOULDER_DEEP - joint("RightArm").z   # body offset from the hang that puts it there
    HT.location = (0, 0, 0); upd()
    print("CLIMB deep", DEEP / U)
    CLIP_A, CLIP_B = 1.40, 4.10
    CLIP_END = c0 + 66.0

    def clip_frame(t):
        u = seg(t, CLIP_A, CLIP_B)
        # two stalls: after the first pull (the skull is out) and before the knee comes over
        k = (0.0, 0.30, 0.36, 0.66, 0.72, 1.0)
        tm = (0.0, 0.26, 0.40, 0.66, 0.80, 1.0)
        for j in range(len(tm) - 1):
            if u <= tm[j + 1]:
                v = (u - tm[j]) / (tm[j + 1] - tm[j])
                v = smooth(v) if j % 2 == 1 else v
                return c0 + (CLIP_END - c0) * (k[j] + (k[j + 1] - k[j]) * v)
        return CLIP_END

    def end_weight(t):
        return smooth(seg(t, 4.10, 4.60))

    def blend_end(w):
        if end_pose is None or w <= 0:
            return
        upd()
        for pb in T.pose.bones:
            q = end_pose["bones"].get(norm_name(pb.name))
            if q is None:
                continue
            loc, rot, scl = pb.matrix_basis.decompose()
            r = rot.slerp(Quaternion(q), w)
            pb.matrix_basis = Matrix.LocRotScale(loc, r, scl)
        upd()

    def pose(i):
        traw = DUR * i / (n - 1)
        # every beat after the search keyed unshifted: the search holds the unshifted clock at 0.72
        t = traw if traw < 0.72 else max(0.72, traw - HAND_S)
        retarget(clip_frame(t))
        lift = DEEP * (1 - ease_out(seg(t, 1.10, 1.40)) ** 0.7) if t < 1.40 else 0.0
        lift += 0.012 * U * math.sin(t * 61.0) * (seg(t, 1.10, 1.25) - seg(t, 1.25, 1.40)) if 1.10 < t < 1.40 else 0.0
        off = Vector((0, 0, FLOOR + lift))
        HT.location = off; upd()
        up = Vector((0, 0, 1))
        # Hands, before and while the climb takes over (wrists on GRIP, elbows out to the sides).
        for sd, t0, t1, t2, side_y in (("Right", 0.00, 0.72 + HAND_S, 0.84 + HAND_S, -1), ("Left", 0.84, 0.94, 1.10, 1)):
            tt = traw if sd == "Right" else t
            sh = joint(sd + "Arm")
            grip = GRIP[sd]
            pole = sh + Vector((-0.5, 0.5 * side_y, 0.3)) * U
            if tt < t0:
                ik_arm(sd, sh + Vector((0.15 * U, 0, -0.5 * U)), pole, 1.0)   # down by its side, under
                curl_fingers(sd, 0.6)
                continue
            if tt < t1:
                if sd == "Right":
                    t = tt
                    # up to the elbow in a jerk, sags, then a second, higher push before it gives up
                    reach = ease_out(seg(t, 0.0, 0.18)) * 1.08 - 0.18 * smooth(seg(t, 0.12, 0.45)) \
                        + 0.16 * ease_out(seg(t, 0.95, 1.10)) - 0.10 * smooth(seg(t, 1.25, 1.65))
                    sway = 0.09 * math.sin((t - 0.2) * 3.1) * smooth(seg(t, 0.15, 0.45))
                    twitch = 0.05 * math.exp(-((t - 0.72) / 0.05) ** 2) - 0.04 * math.exp(-((t - 1.38) / 0.05) ** 2)
                    trem = 0.008 * math.sin(t * 75.0) * smooth(seg(t, 0.12, 0.2))
                    tgt = sh + Vector(((0.10 + sway + twitch) * U, -0.06 * U, 0))
                    tgt.z = sh.z + (0.66 * reach + trem) * U - 0.30 * (1 - min(reach, 1.0)) * U
                    ik_arm(sd, tgt, pole, 1.0)
                    turn_bone(sd + "Hand", (0, 0, 1), 60 * math.sin(math.pi * 0.9 * seg(t, 0.05, 0.6)) - 35 * smooth(seg(t, 0.9, 1.2)) + 25 * smooth(seg(t, 1.3, 1.6)))
                    # fingers: spread on the way out, then slow grasps at the air, a hard clench at the twitch
                    claw = 0.9 * (1 - ease_out(seg(t, 0.02, 0.18))) \
                        + smooth(seg(t, 0.2, 1.7)) * (0.45 + 0.35 * math.sin((t - 0.2) * 8.2)) \
                        + 0.4 * math.exp(-((t - 0.74) / 0.08) ** 2)
                    curl_fingers(sd, min(1.0, max(0.0, claw)))
                    t = DUR * i / (n - 1)
                    t = t if t < 0.72 else max(0.72, t - HAND_S)
                else:
                    reach = ease_out(seg(t, t0, t1)) * 1.08
                    tgt = grip.lerp(sh, 0.5).copy(); tgt.z = (0.55 * reach - 0.3 * (1 - reach)) * U
                    ik_arm(sd, tgt, pole, 1.0)
                    curl_fingers(sd, 0.8 * (1 - reach) + 0.1)
                continue
            # slam onto the grip and stay pinned while the climb's own hands take over
            s_ = ease_in(seg(tt, t1, t2))
            if sd == "Right":   # where the search left it
                high = sh + Vector((0.10 * U, -0.06 * U, 0)); high.z = sh.z + 0.63 * U
            else:
                high = grip.lerp(sh, 0.5).copy(); high.z = 0.50 * U
            tgt = high.lerp(grip, s_)
            # pinned on the grass for as long as the climb's own wrist is at or under the ground
            w = 1.0 - smooth(seg(joint(sd + "Hand").z, 0.0, 0.12 * U)) if t >= CLIP_A else 1.0
            w *= 1.0 - smooth(seg(t, 3.0, 3.4))
            if w > 0:
                ik_arm(sd, tgt, pole, w)
                curl_fingers(sd, (0.2 + 0.6 * s_) * w)
                turn_bone(sd + "Hand", (0, 1, 0), 30 * s_ * w)
        # Under the soil the skull is bowed onto the chest, lifting as the body heaves up
        if t < 1.40:
            bow = 1 - smooth(seg(t, 1.10, 1.40))
            turn_bone("Neck", (0, 1, 0), 40 * bow)
            turn_bone("Head", (0, 1, 0), 25 * bow)
        # Effort: the skull tilted down while it hauls, lifts at the top of each pull
        if CLIP_A <= t < 4.1:
            k = smooth(seg(t, CLIP_A, CLIP_A + 0.3)) * (1 - smooth(seg(t, 3.6, 4.1)))
            turn_bone("Head", (0, 1, 0), 14 * k * (0.6 + 0.4 * math.sin((t - CLIP_A) * 5.0)))
        # Into the walk's hunch, then the stare at the camera (-Y) and back
        w = end_weight(t)
        blend_end(w)
        if w > 0 and end_pose is not None:
            YAW[i] = end_pose.get("yaw", 0.0) * w
        if t >= 4.20:
            snap = ease_out(seg(t, 4.30, 4.42)) * (1 - smooth(seg(t, 4.95, 5.50)))
            jitter = 4 * math.sin((t - 4.42) * 23.0) * seg(t, 4.42, 4.5) * (1 - seg(t, 4.5, 4.75))
            turn_bone("Neck", (0, 0, 1), -28 * snap)
            turn_bone("Head", (0, 0, 1), -45 * snap - jitter)
            turn_bone("Head", (1, 0, 0), -10 * snap)
        if w > 0:
            # feet back on the ground as the legs take the walk's stance
            HT.location = off; upd()
            P = mesh_points()
            off.z -= w * float(P[:, 2].min())
            HT.location = off; upd()
        HT.location = (0, 0, 0); upd()
        return off

# Walk: the mocap lurches sideways and turns its pelvis; remove the mean turn (so it walks
# straight to +X in profile) and halve the per-frame turn (keeps the shoulder/hip roll).
BASE_YAW = HT.rotation_euler.z
if a.mode == "walk":
    ys = []
    for i in range(n):
        HT.rotation_euler.z = BASE_YAW; HT.location = (0, 0, 0)
        pose(i); upd(); ys.append(lateral_yaw(T, TB))
    mean = math.atan2(sum(math.sin(y) for y in ys), sum(math.cos(y) for y in ys))
    for i, y in enumerate(ys):
        d = math.atan2(math.sin(y - mean), math.cos(y - mean))
        YAW[i] = -(mean + 0.5 * d)
    print("WALK yaw mean %.1f deg, swing %.1f deg" % (math.degrees(mean), math.degrees(max(ys) - min(ys))))
    HT.rotation_euler.z = BASE_YAW
    if a.dump_pose:
        HT.location = (0, 0, 0); pose(0); upd()
        json.dump({"yaw": YAW[0], "bones": {norm_name(pb.name): list(pb.matrix_basis.to_quaternion())
                                            for pb in T.pose.bones}}, open(a.dump_pose, "w"))
        print("DUMPED", a.dump_pose)


def pose_full(i):
    HT.rotation_euler.z = BASE_YAW
    off = pose(i)
    HT.rotation_euler.z = BASE_YAW + YAW[i]; upd()
    return off


# Pass 1: offsets, union frame
offs, lo, hi, feet = [], None, None, []
idx = list(range(n))
for i in idx:
    HT.location = (0, 0, 0)
    off = pose_full(i)
    HT.location = off; upd()
    if a.snap_feet:
        z = min(joint("LeftToeBase").z, joint("RightToeBase").z, joint("LeftFoot").z - 0.06,
                joint("RightFoot").z - 0.06)
        off = off + Vector((0, 0, -z + 0.02))
    hp = None
    if a.mode in ("walk", "preview") and not a.range.endswith("!"):
        # no root motion: pin the hips over x = 0
        HT.location = (0, 0, 0); upd()
        off = Vector((-joint("Hips").x, -joint("Hips").y, off.z))
    HT.location = off; upd()
    P = mesh_points()
    if a.mode == "walk":
        off.z -= float(P[:, 2].min()); HT.location = off; upd(); P = mesh_points()
    offs.append(off.copy())
    feet.append([(joint(f_).x, joint(f_).z) for f_ in ("LeftToeBase", "RightToeBase", "LeftFoot", "RightFoot")])
    if i == idx[-1]:
        anchor_x = joint("Hips").x if a.mode in ("emerge", "climb") else 0.0
    l, h = P.min(0), P.max(0)
    lo = l if lo is None else np.minimum(lo, l); hi = h if hi is None else np.maximum(hi, h)
    print("POSE", i, "z", round(float(l[2]), 3), round(float(h[2]), 3), "y", round(float(l[1]), 1), round(float(h[1]), 1), "x", round(float(l[0]), 1), round(float(h[0]), 1))
    HT.location = (0, 0, 0); upd()

if a.stand_px > 0:
    rest_h = hip_h_T / 0.53        # standing height from hip height (adult proportions)
    a.px_per_m = a.stand_px / rest_h
    print("SCALE stand", rest_h, "px_per_unit", a.px_per_m)
if a.mode == "climb":
    lo[2] = max(lo[2], -0.04 * U)
# Fixed camera: ortho along +Y. Scale: --px-per-m fixes metres -> px (same for both strips).
margin = 0.02
w_m = (hi[0] - lo[0]) * (1 + 2 * margin); h_m = (hi[2] - lo[2]) * (1 + 2 * margin)
cx, cz = (hi[0] + lo[0]) / 2, (hi[2] + lo[2]) / 2
cam_d = bpy.data.cameras.new("cam"); cam_d.type = "ORTHO"
cam = bpy.data.objects.new("cam", cam_d); sc.collection.objects.link(cam); sc.camera = cam
cam_y = min(-20.0, float(lo[1]) - 20.0)     # in front of every pose (the climb drifts towards it)
cam.location = (cx, cam_y, cz); cam.rotation_euler = (math.pi / 2, 0, 0); cam_d.clip_end = 100 + float(hi[1]) - cam_y
if a.px_per_m > 0:
    W = int(math.ceil(w_m * a.px_per_m)); H = int(math.ceil(h_m * a.px_per_m))
else:
    s = a.px / max(w_m, h_m); W, H = round(w_m * s), round(h_m * s)
sc.render.resolution_x, sc.render.resolution_y = W, H
sc.render.resolution_percentage = 100
cam_d.sensor_fit = "AUTO"
cam_d.ortho_scale = max(W, H) / (a.px_per_m if a.px_per_m > 0 else (a.px / max(w_m, h_m)))
print("CAMERA", W, H, "m", w_m, h_m)

# Passes: diffuse colour, AO, normal, alpha (no lights needed for these)
sc.render.engine = "CYCLES"; sc.cycles.device = "CPU"; sc.cycles.samples = a.samples
sc.cycles.use_denoising = False
sc.render.threads_mode = "FIXED"; sc.render.threads = a.threads
sc.render.film_transparent = True
sc.view_settings.view_transform = "Standard"
wd = bpy.data.worlds.new("w"); wd.use_nodes = True
wd.node_tree.nodes["Background"].inputs[1].default_value = 0.0; sc.world = wd
wd.light_settings.distance = 0.25          # AO distance (metres)
vl = sc.view_layers[0]
vl.use_pass_diffuse_color = True; vl.use_pass_ambient_occlusion = True; vl.use_pass_normal = True
sc.use_nodes = True
nt = sc.node_tree; nt.nodes.clear()
rl = nt.nodes.new("CompositorNodeRLayers")
cp = nt.nodes.new("CompositorNodeComposite"); nt.links.new(rl.outputs["Image"], cp.inputs[0])
outs = {}
for name, sock in (("diff", "DiffCol"), ("ao", "AO"), ("nrm", "Normal"), ("img", "Image")):
    f = nt.nodes.new("CompositorNodeOutputFile"); f.base_path = a.out
    f.file_slots[0].path = name + "_"
    f.format.file_format = "OPEN_EXR"; f.format.color_depth = "16"
    f.format.color_mode = "RGBA" if name == "img" else "RGB"
    nt.links.new(rl.outputs[sock], f.inputs[0])

# Bone material (the mesh has none): aged ivory with grime noise, roughness irrelevant here.
m = bpy.data.materials.new("bone"); m.use_nodes = True; mt = m.node_tree
bs = mt.nodes["Principled BSDF"]
tc = mt.nodes.new("ShaderNodeTexCoord")
nz = mt.nodes.new("ShaderNodeTexNoise"); nz.inputs["Scale"].default_value = 0.35
nz.inputs["Detail"].default_value = 8.0
mt.links.new(tc.outputs["Object"], nz.inputs["Vector"])
rp = mt.nodes.new("ShaderNodeValToRGB")
rp.color_ramp.elements[0].position = 0.3; rp.color_ramp.elements[0].color = (0.14, 0.12, 0.085, 1)
rp.color_ramp.elements[1].position = 0.7; rp.color_ramp.elements[1].color = (0.34, 0.30, 0.22, 1)
mt.links.new(nz.outputs["Fac"], rp.inputs["Fac"])
mt.links.new(rp.outputs["Color"], bs.inputs["Base Color"])
for o in T_meshes:
    o.data.materials.clear(); o.data.materials.append(m)

if a.beauty:
    L = bpy.data.lights.new("moon", "SUN"); L.energy = 6; L.angle = 0.02
    lo_ = bpy.data.objects.new("moon", L); sc.collection.objects.link(lo_)
    lo_.rotation_euler = Vector((0.6, -0.6, -0.5)).to_track_quat("-Z", "Y").to_euler()
    wd.node_tree.nodes["Background"].inputs[1].default_value = 0.0

import shutil
sel = [int(x) for x in a.only.split(",") if x] or idx
for i in sel:
    HT.location = (0, 0, 0)
    pose_full(i)
    HT.location = offs[i]; upd()
    sc.frame_current = sc.frame_current  # keep
    sc.render.filepath = os.path.join(a.out, "beauty_%04d.png" % (i + 1))
    bpy.ops.render.render(write_still=a.beauty)
    fr = sc.frame_current
    data = {}
    for name in ("diff", "ao", "nrm", "img"):
        p = os.path.join(a.out, "%s_%04d.exr" % (name, fr))
        im = bpy.data.images.load(p)
        px = np.array(im.pixels[:], np.float32).reshape(H, W, 4)[::-1]
        bpy.data.images.remove(im); os.remove(p)
        data[name] = px
    alpha = data["img"][..., 3]
    albedo = data["diff"][..., :3] * np.clip(data["ao"][..., :1], 0, 1)
    nw = data["nrm"][..., :3]            # world normals; camera: right=+X, up=+Z, toward=-Y
    ncam = np.stack([nw[..., 0], nw[..., 2], -nw[..., 1]], -1)
    np.savez_compressed(os.path.join(a.out, "f_%04d.npz" % (i + 1)),
                        albedo=albedo.astype(np.float16), normal=ncam.astype(np.float16),
                        alpha=alpha.astype(np.float16))
    print("FRAME", i + 1)

from bpy_extras.object_utils import world_to_camera_view
# emerge: the ground point under the standing hips at the end (where it came out);
# walk: ground point under the pinned hips (between the feet).
gp = Vector((anchor_x, 0, 0))
bp = world_to_camera_view(sc, cam, gp)
# Stance-foot drift (walk in place): the app should move the sprite at this speed so the planted
# foot stays put on the ground. Mean -dx of the lower foot (toe) between frames, in px/frame.
stance = []
for k in range(len(feet)):
    a0, a1 = feet[k], feet[(k + 1) % len(feet)]
    j = 0 if a0[0][1] < a0[1][1] else 1
    stance.append(a0[j][0] - a1[j][0])
pxu = W / w_m
json.dump({"stance_px_per_frame": float(np.median(stance)) * pxu if a.mode == "walk" else 0.0,
           "px": [W, H], "anchor_px": [bp.x * W, (1 - bp.y) * H],
           "px_per_m": W / w_m, "frames": n, "mode": a.mode,
           "settings": vars(a)}, open(os.path.join(a.out, "meta.json"), "w"), indent=1)
print("SKEL2_OK", W, H, n)
