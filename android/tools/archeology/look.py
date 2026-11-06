"""Render what the wall will draw, on the host: prepare.py's light mesh with its baked textures.

    blender.sh --python look.py -- <prepared_dir> <out.png> [yaw_deg ...]

Cycles, black room, one key light from the upper left front and a soft fill (close to the wall's
museum light), one image per yaw side by side. For judging a bake (seams, AO, colour, orientation)
before a pack goes to the units.
"""
import bpy, sys, os, math
import numpy as np

a = sys.argv[sys.argv.index("--") + 1:]
prep, out = a[0], a[1]
yaws = [float(x) for x in a[2:]] or [0.0, 35.0]
bpy.ops.wm.read_factory_settings(use_empty=True)
d = np.load(os.path.join(prep, "mesh.npz"))
pos, uv, idx = d["pos"], d["uv"], d["idx"]
P = np.stack([pos[:, 0], -pos[:, 2], pos[:, 1]], 1)  # GL (Y up, +Z front) -> Blender (Z up, -Y front)
me = bpy.data.meshes.new("m")
me.from_pydata(P.tolist(), [], idx.tolist())
me.update()
uvl = me.uv_layers.new(name="uv")
uvl.data.foreach_set("uv", uv[idx.reshape(-1)].astype(np.float32).reshape(-1))
me.shade_smooth()
ob = bpy.data.objects.new("art", me)
bpy.context.scene.collection.objects.link(ob)

mat = bpy.data.materials.new("m"); mat.use_nodes = True
nt = mat.node_tree; bsdf = nt.nodes["Principled BSDF"]
bsdf.inputs["Roughness"].default_value = 0.7
if os.path.exists(os.path.join(prep, "albedo.png")) and os.environ.get("LOOK_ALBEDO", "1") == "1":
    t = nt.nodes.new("ShaderNodeTexImage"); t.image = bpy.data.images.load(os.path.join(prep, "albedo.png"))
    nt.links.new(t.outputs["Color"], bsdf.inputs["Base Color"])
if os.environ.get("LOOK_NORMAL", "1") == "1":
  n = nt.nodes.new("ShaderNodeTexImage"); n.image = bpy.data.images.load(os.path.join(prep, "normal.png"))
  n.image.colorspace_settings.name = "Non-Color"
  nm = nt.nodes.new("ShaderNodeNormalMap"); nm.space = "OBJECT"
  nt.links.new(n.outputs["Color"], nm.inputs["Color"]); nt.links.new(nm.outputs["Normal"], bsdf.inputs["Normal"])
me.materials.append(mat)

lo, hi = P.min(0), P.max(0)
size = float((hi - lo).max())
sc = bpy.context.scene
sc.render.engine = "CYCLES"; sc.cycles.samples = 48; sc.cycles.use_denoising = True
sc.render.resolution_x = 640; sc.render.resolution_y = 800
sc.world = bpy.data.worlds.new("w"); sc.world.color = (0, 0, 0)
sc.view_settings.view_transform = "Standard"
for name, loc, energy, s in (("key", (-1.2, -2.0, 1.6), 260, 1.2), ("fill", (1.6, -1.5, 0.3), 50, 3.0)):
    L = bpy.data.objects.new(name, bpy.data.lights.new(name, "AREA"))
    L.data.energy = energy * size * size; L.data.size = s * size
    L.location = [v * size for v in loc]
    sc.collection.objects.link(L)
    L.rotation_euler = (L.location.to_track_quat("Z", "Y").to_euler())
    L.rotation_euler = (-L.location).to_track_quat("-Z", "Y").to_euler()
cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam")); sc.collection.objects.link(cam); sc.camera = cam
cam.data.type = "ORTHO"; cam.data.ortho_scale = size * 1.05
cam.location = (0, -size * 4, 0); cam.rotation_euler = (math.radians(90), 0, 0); cam.data.clip_end = size * 10
frames = []
for i, y in enumerate(yaws):
    ob.rotation_euler = (0, 0, math.radians(y))
    sc.render.filepath = out + ".%d.png" % i
    bpy.ops.render.render(write_still=True)
    frames.append(sc.render.filepath)
print("LOOK", " ".join(frames))
