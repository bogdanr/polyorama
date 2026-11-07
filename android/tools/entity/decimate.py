"""Lightens a rigged glTF god for the projectors' GPU (plan entity-v1, E5b), inside Blender:

    tools/entity/blender.sh --python tools/entity/decimate.py -- <in.gltf> <out.gltf> <ratio>

Every mesh gets a Decimate (collapse) first in its stack, applied, so the skin, the UVs and the bone
weights are interpolated onto the lighter mesh; the armature and its animation are exported as they
were. A god on the wall is ~560 px tall: its triangles must stay a few pixels wide, or the Mali
shades every pixel several times over (2x2 quads) and draws its vertices for nothing.
Reads only <in.gltf> (and its files), writes only <out.gltf> and its .bin and textures beside it.
"""
import sys
import bpy

args = sys.argv[sys.argv.index('--') + 1:]
src, out, ratio = args[0], args[1], float(args[2])
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)
before = after = 0
for ob in [o for o in bpy.context.scene.objects if o.type == 'MESH']:
    before += sum(len(p.vertices) - 2 for p in ob.data.polygons)
    m = ob.modifiers.new('lighter', 'DECIMATE')
    m.decimate_type = 'COLLAPSE'
    m.ratio = ratio
    m.use_collapse_triangulate = True
    bpy.context.view_layer.objects.active = ob
    while ob.modifiers[0].name != 'lighter':
        bpy.ops.object.modifier_move_up(modifier='lighter')
    bpy.ops.object.modifier_apply(modifier='lighter')
    after += sum(len(p.vertices) - 2 for p in ob.data.polygons)
bpy.ops.export_scene.gltf(filepath=out, export_format='GLTF_SEPARATE', export_tangents=True, export_animations=True,
                          export_skins=True, export_yup=True, export_apply=False)
print(f'decimated {before} -> {after} triangles')
