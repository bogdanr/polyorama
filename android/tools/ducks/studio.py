"""The studio every picture of the pond is taken in: lights, camera, materials. Centimetres, the camera looks from -Y, level."""
import bpy, os, json, math
import numpy as np
from mathutils import Vector
SS = int(os.environ.get("SS", 2)); TPM = 640                        # drawn SS times as fine; texels a metre in the atlas
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene; index = {}


def mat(name, tex=None, colour=(1, 1, 1), rough=.55, glow=0.0, attr=False, nrm=None):
    m = bpy.data.materials.new(name); m.use_nodes = True; t = m.node_tree; p = t.nodes["Principled BSDF"]
    p.inputs["Roughness"].default_value = rough; p.inputs["Base Color"].default_value = (*colour, 1); p.inputs["Specular IOR Level"].default_value = .35
    if tex:
        n = t.nodes.new("ShaderNodeTexImage"); n.image = tex; t.links.new(n.outputs[0], p.inputs["Base Color"])
    if attr:
        n = t.nodes.new("ShaderNodeVertexColor"); n.layer_name = "c"; t.links.new(n.outputs[0], p.inputs["Base Color"])
    if nrm:
        n = t.nodes.new("ShaderNodeTexImage"); n.image = nrm; q = t.nodes.new("ShaderNodeNormalMap"); q.inputs[0].default_value = .7
        t.links.new(n.outputs[0], q.inputs[1]); t.links.new(q.outputs[0], p.inputs["Normal"])
    if glow: p.inputs["Emission Color"].default_value = (1, 1, 1, 1); p.inputs["Emission Strength"].default_value = glow
    return m


def area(loc, power, size, colour):
    l = bpy.data.lights.new("l", "AREA"); l.energy = power; l.size = size; l.color = colour
    o = bpy.data.objects.new("l", l); sc.collection.objects.link(o); o.location = loc
    o.rotation_euler = (Vector((0, 0, 8)) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()


# as varmints/render_creature.py: a big key and a fill on our side, cool rims from behind; one light for every pose
area((60, -170, 150), 6.2e5, 130, (1, .98, .94)); area((-120, -150, 30), 3.2e5, 150, (.94, .97, 1)); area((20, -120, -110), 1.3e5, 140, (1, .96, .9))
area((-90, 130, 110), 2.6e5, 70, (.85, .94, 1)); area((120, 120, 60), 1.1e5, 70, (.88, .95, 1))
w = bpy.data.worlds.new("w"); sc.world = w; w.use_nodes = True; w.node_tree.nodes["Background"].inputs[0].default_value = (1, 1, 1, 1); w.node_tree.nodes["Background"].inputs[1].default_value = .35
cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam")); sc.collection.objects.link(cam); sc.camera = cam
cam.data.type = "ORTHO"; cam.data.clip_end = 1000; cam.rotation_euler = (math.pi / 2, 0, 0); r = sc.render; r.film_transparent = True
r.engine = "CYCLES"; sc.cycles.device = "CPU"; sc.cycles.samples = int(os.environ.get("SAMPLES", 28)); sc.cycles.use_denoising = True; sc.cycles.max_bounces = 3
r.threads_mode = "FIXED"; r.threads = int(os.environ.get("THREADS", 6)); r.image_settings.color_mode = "RGBA"
sc.view_settings.view_transform = "Standard"; sc.view_settings.exposure = -.62


def put(name, v, f, material, uv=None, col=None, smooth=True):
    """a mesh from numpy arrays; col = sRGB colours of the vertices"""
    v = np.asarray(v, float); f = np.asarray(f, int)
    me = bpy.data.meshes.new(name); n, k = f.shape                 # as arrays: a million leaves as lists would take gigabytes
    me.vertices.add(len(v)); me.vertices.foreach_set("co", v.astype(np.float32).ravel()); me.loops.add(n * k); me.loops.foreach_set("vertex_index", f.astype(np.int32).ravel())
    me.polygons.add(n); me.polygons.foreach_set("loop_start", np.arange(0, n * k, k, dtype=np.int32)); me.polygons.foreach_set("use_smooth", np.full(n, smooth)); me.update(calc_edges=True); me.validate()
    if uv is not None:
        l = me.uv_layers.new(name="uv"); q = uv[f.ravel()]; l.data.foreach_set("uv", np.stack([q[:, 0], 1 - q[:, 1]], 1).ravel())
    if col is not None:
        l = me.color_attributes.new("c", "FLOAT_COLOR", "POINT"); l.data.foreach_set("color", np.concatenate([np.clip(col, 0, 1) ** 2.2, np.ones((len(col), 1))], 1).astype(np.float32).ravel())
    o = bpy.data.objects.new(name, me); sc.collection.objects.link(o); me.materials.append(material); return o


def shoot(out, name, box, **facts):
    """box = left, right, down, up from the pivot (the origin), cm; the picture, then its line in the index; empties the stage"""
    l, rt, dn, up = box; w, h = l + rt, dn + up; k = facts.get("texels", TPM) / 100 * SS
    r.resolution_x = round(w * k); r.resolution_y = round(h * k); cam.data.ortho_scale = max(w, h); cam.location = ((rt - l) / 2, -400, (up - dn) / 2)
    r.filepath = os.path.join(out, name + ".png"); bpy.ops.render.render(write_still=True)
    index[name] = dict(pivot=[l * k, up * k], **facts); print("DUCK", name, flush=True)
    for o in [o for o in sc.objects if o.type == "MESH"]: m = o.data; bpy.data.objects.remove(o, do_unlink=True); bpy.data.meshes.remove(m)


def done(out, order):
    path = os.path.join(out, "frames.json"); old = json.load(open(path))["frames"] if os.path.exists(path) else {}
    old.update(index); json.dump(dict(ss=SS, tpm=TPM, frames={n: old[n] for n in order if n in old}), open(path, "w"), indent=1)
