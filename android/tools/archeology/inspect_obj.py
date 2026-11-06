"""Print an OBJ scan's size and axes before it is prepared (plan archeology v1, M0).

    blender.sh --python inspect_obj.py -- model.obj

Prints the bounding box in the file's own units and the triangle count, so the catalog can say
which axis is up and how to scale the scan to its real size in centimetres.
"""
import bpy, sys
from mathutils import Vector

path = sys.argv[sys.argv.index("--") + 1]
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.wm.obj_import(filepath=path, forward_axis="NEGATIVE_Z", up_axis="Y")
obs = [o for o in bpy.context.scene.objects if o.type == "MESH"]
lo = Vector((1e30,) * 3); hi = Vector((-1e30,) * 3); tris = 0
for o in obs:
    for c in o.bound_box:
        w = o.matrix_world @ Vector(c)
        lo = Vector(map(min, lo, w)); hi = Vector(map(max, hi, w))
    tris += sum(len(p.vertices) - 2 for p in o.data.polygons)
size = hi - lo
print("OBJ", path)
print("SIZE x %.4f y %.4f z %.4f (blender axes, z up)" % tuple(size))
print("CENTRE %.4f %.4f %.4f" % tuple((hi + lo) / 2))
print("TRIS", tris, "OBJECTS", len(obs), "MATS", sorted({m.name for o in obs for m in o.data.materials if m}))
