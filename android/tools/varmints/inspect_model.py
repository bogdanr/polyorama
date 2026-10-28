"""Report what a creature model can do, before spending a render on it (plan city-varmints v2).

    blender -b model.blend --python inspect_model.py

Prints one line per fact, prefixed so add_species.sh can grep it:

    SCENE   frames <start>..<end>  fps <n>
    MESH    <name>  verts <n>  polys <n>  mats <a,b>  mods <SUBSURF,ARMATURE>
    ARMATURE <name> bones <n>  <first bones...>
    ACTION  <name>  frames <a>..<b>
    IMG     <name>  <w>x<h>
    MAT     <name>  nodes <yes|no>

What to look for:
  * polys in the 20k..2M range and at least one IMG -> a textured scan, good for a still sprite.
  * an ARMATURE + ACTION -> a rigged model, so --gait-frames gives a real walk cycle.
  * no IMG at all -> untextured; it will render as a grey lump, do not ship it.
"""
import bpy, os, sys

# `blender -b model.glb` does NOT open a GLB (only .blend files are opened by -b), so the model
# is imported explicitly: `blender -b --python inspect_model.py -- model.glb`.
argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
if argv:
    model = argv[0]
    ext = os.path.splitext(model)[1].lower()
    if ext != ".blend":
        bpy.ops.wm.read_factory_settings(use_empty=True)
        if ext in (".glb", ".gltf"):
            bpy.ops.import_scene.gltf(filepath=model)
        elif ext == ".fbx":
            bpy.ops.import_scene.fbx(filepath=model)
        elif ext == ".obj":
            bpy.ops.wm.obj_import(filepath=model)
        else:
            sys.exit(f"unsupported model type: {ext}")
        print(f"IMPORTED {model}")

sc = bpy.context.scene
print(f"SCENE   frames {sc.frame_start}..{sc.frame_end}  fps {sc.render.fps}")

for o in sc.objects:
    if o.type == "MESH":
        mats = ",".join(m.name for m in o.data.materials if m) or "-"
        mods = ",".join(m.type for m in o.modifiers) or "-"
        print(f"MESH    {o.name}  verts {len(o.data.vertices)}  polys {len(o.data.polygons)}"
              f"  mats {mats}  mods {mods}")

for o in sc.objects:
    if o.type == "ARMATURE":
        names = [b.name for b in o.data.bones]
        print(f"ARMATURE {o.name} bones {len(names)}  {','.join(names[:10])}")

for a in bpy.data.actions:
    print(f"ACTION  {a.name}  frames {a.frame_range[0]:.0f}..{a.frame_range[1]:.0f}")

for im in bpy.data.images:
    if im.size[0] and im.size[1]:
        print(f"IMG     {im.name}  {im.size[0]}x{im.size[1]}")

for m in bpy.data.materials:
    print(f"MAT     {m.name}  nodes {'yes' if m.use_nodes else 'no'}")
