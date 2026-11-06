"""Quick textured orthographic views (front, side, top) of a raw scan, to read its orientation.

    blender.sh --python views.py -- model.obj out_prefix [rx ry rz]

Workbench render (seconds, no GPU): flat texture colour, so the orientation and any stray
geometry are obvious. rx ry rz (degrees) rotate the scan first, to test a catalog orientation.
"""
import bpy, sys, math
from mathutils import Vector

a = sys.argv[sys.argv.index("--") + 1:]
path, out = a[0], a[1]
rot = [math.radians(float(v)) for v in a[2:5]] if len(a) >= 5 else [0, 0, 0]
bpy.ops.wm.read_factory_settings(use_empty=True)
if path.lower().endswith((".glb", ".gltf")):
    bpy.ops.import_scene.gltf(filepath=path)
else:
    bpy.ops.wm.obj_import(filepath=path, forward_axis="NEGATIVE_Z", up_axis="Y")
obs = [o for o in bpy.context.scene.objects if o.type == "MESH"]
for o in obs:
    if o.parent is None:
        o.rotation_euler = rot
bpy.context.view_layer.update()
import numpy as np
pts = []
for o in obs:
    print("MESH", o.name, len(o.data.polygons), "faces", [m.name for m in o.data.materials])
    co = np.empty(len(o.data.vertices) * 3, dtype=np.float32)
    o.data.vertices.foreach_get("co", co)
    m = np.array(o.matrix_world)
    pts.append(co.reshape(-1, 3) @ m[:3, :3].T + m[:3, 3])
pts = np.concatenate(pts)
lo = Vector(pts.min(0)); hi = Vector(pts.max(0))
c = (hi + lo) / 2; size = max(hi - lo)
sc = bpy.context.scene
sc.render.engine = "BLENDER_WORKBENCH"
sc.display.shading.color_type = "TEXTURE"
sc.display.shading.light = "STUDIO"
sc.render.resolution_x = sc.render.resolution_y = 512
sc.world = bpy.data.worlds.new("w"); sc.world.color = (0, 0, 0)
cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam"))
sc.collection.objects.link(cam); sc.camera = cam
cam.data.type = "ORTHO"; cam.data.ortho_scale = size * 1.1
cam.data.clip_end = size * 10
views = {"front": ((0, -1, 0), (90, 0, 0)), "side": ((1, 0, 0), (90, 0, 90)), "top": ((0, 0, 1), (0, 0, 0))}
for name, (d, e) in views.items():
    cam.location = c + Vector(d) * size * 3
    cam.rotation_euler = [math.radians(x) for x in e]
    sc.render.filepath = "%s_%s.png" % (out, name)
    bpy.ops.render.render(write_still=True)
print("BBOX lo", tuple(round(x, 3) for x in lo), "hi", tuple(round(x, 3) for x in hi))
