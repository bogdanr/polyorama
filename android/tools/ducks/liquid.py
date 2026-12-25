"""Real water: simulates a splash with Blender's liquid solver and keeps its surface.
blender ... --python liquid.py -- <cache dir> big|small [resolution]     -> <cache dir>/<kind>/mesh_NN.npz (metres, water level at z = 0)"""
import bpy, sys, os, math, shutil
import numpy as np
cache, kind, *rest = sys.argv[sys.argv.index("--") + 1:]; res = int(rest[0]) if rest else 160
FPS = 48
# body: what falls in; ring: lumps of water kicked out and up round it: how many, radius, size, outward and upward speeds
K = dict(big=dict(size=(.98, .78, .80), deep=.19, body=(.115, .078, .09), at=(0, 0, .03), v=(0, 0, -3.8), n=42, ring=(26, .125, .0125, (.40, .95), (1.7, 3.1))),
         small=dict(size=(.60, .46, .34), deep=.10, body=(.050, .040, .05), at=(0, 0, .01), v=(.2, 0, -2.0), n=28, ring=(25, .062, .0062, (.24, .70), (.7, 1.95))))[kind]
bpy.ops.wm.read_factory_settings(use_empty=True); sc = bpy.context.scene; sc.render.fps = FPS; sc.frame_start = 1; sc.frame_end = K["n"]
where = os.path.join(cache, kind); shutil.rmtree(where, ignore_errors=True); os.makedirs(where)
sx, sy, sz = K["size"]; deep = K["deep"]


def cube(name, lo, hi):
    lo, hi = np.array(lo), np.array(hi); bpy.ops.mesh.primitive_cube_add(size=1, location=(lo + hi) / 2); o = bpy.context.object; o.name = name; o.scale = hi - lo; bpy.ops.object.transform_apply(location=False, rotation=False, scale=True); return o


dom = cube("domain", (-sx / 2, -sy / 2, -deep), (sx / 2, sy / 2, sz - deep)); m = dom.modifiers.new("f", "FLUID"); m.fluid_type = "DOMAIN"; d = m.domain_settings
d.domain_type = "LIQUID"; d.resolution_max = res; d.cache_directory = os.path.join(where, "cache"); d.cache_type = "ALL"; d.cache_frame_start = 1; d.cache_frame_end = K["n"]
d.use_adaptive_timesteps = True; d.cfl_condition = 3; d.timesteps_min = 2; d.timesteps_max = 8; d.flip_ratio = .985; d.particle_randomness = .12; d.particle_number = 2; d.particle_radius = 1.0
d.use_mesh = True; d.mesh_scale = 2; d.mesh_particle_radius = 1.35; d.mesh_smoothen_pos = 1; d.mesh_smoothen_neg = 1; d.mesh_concave_upper = 3.5; d.mesh_concave_lower = .4
def splash():
    pool = cube("pool", (-sx / 2 - .02, -sy / 2 - .02, -deep - .02), (sx / 2 + .02, sy / 2 + .02, 0)); f = pool.modifiers.new("f", "FLUID"); f.fluid_type = "FLOW"; f.flow_settings.flow_type = "LIQUID"; f.flow_settings.flow_behavior = "GEOMETRY"
    bpy.ops.mesh.primitive_uv_sphere_add(segments=40, ring_count=24, radius=1, location=K["at"]); b = bpy.context.object; b.scale = K["body"]; bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
    f = b.modifiers.new("f", "FLUID"); f.fluid_type = "EFFECTOR"; f.effector_settings.effector_type = "COLLISION"; f.effector_settings.subframes = 6
    for fr in (1, K["n"]):
        b.location = np.array(K["at"]) + np.array(K["v"]) * (fr - 1) / FPS; b.keyframe_insert("location", frame=fr)
    for c in b.animation_data.action.fcurves:
        for p in c.keyframe_points: p.interpolation = "LINEAR"
    n, rad, size, vr, vz = K["ring"]; g = np.random.default_rng(5)
    for i in range(n):
        a = (i + g.uniform(-.25, .25)) * 2 * math.pi / n; u = np.array([math.cos(a), math.sin(a) * .8]); out = g.uniform(*vr); up = g.uniform(*vz); size = K["ring"][2] * g.uniform(.72, 1.35)
        for h in (1, 2):                                               # two storeys, the upper ones faster: that stretches them into a sheet
            bpy.ops.mesh.primitive_uv_sphere_add(segments=12, ring_count=8, radius=1, location=(*(u * (rad + .005 * h)), size * (1.1 * h - .5))); o = bpy.context.object; o.scale = (size * 1.05, size * 1.05, size); f = o.modifiers.new("f", "FLUID"); f.fluid_type = "FLOW"; q = f.flow_settings
            q.flow_type = "LIQUID"; q.flow_behavior = "GEOMETRY"; q.use_initial_velocity = True; q.velocity_factor = 0; k = (.55, .8, 1)[h]; q.velocity_coord = (*(u * out * k), up * k)


splash()
bpy.context.view_layer.objects.active = dom; dom.select_set(True)
print("DUCK baking", kind, res, flush=True)
with bpy.context.temp_override(object=dom, active_object=dom, selected_objects=[dom], scene=sc): print("DUCK", bpy.ops.fluid.bake_all())
for fr in range(1, K["n"] + 1):
    sc.frame_set(fr); o = dom.evaluated_get(bpy.context.evaluated_depsgraph_get()); me = o.data; n = len(me.vertices); v = np.zeros(n * 3, np.float32); me.vertices.foreach_get("co", v); v = v.reshape(-1, 3) + np.array(dom.location, np.float32)
    me.calc_loop_triangles(); t = np.zeros(len(me.loop_triangles) * 3, np.int32); me.loop_triangles.foreach_get("vertices", t); np.savez(os.path.join(where, "mesh_%02d.npz" % fr), v=v, f=t.reshape(-1, 3)); print("LOG", fr, n, v.min(0), v.max(0), flush=True)
shutil.rmtree(os.path.join(where, "cache"), ignore_errors=True)
