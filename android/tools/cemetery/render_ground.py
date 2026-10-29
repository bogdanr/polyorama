"""Render a seamless-in-x moonlit ground strip from a tiling PBR texture (Poly Haven CC0).

    blender -b --factory-startup --python render_ground.py -- --tex DIR --out DIR \
        [--tile-m 2.0] [--tiles 1] [--pitch 22] [--px 2048] [--aspect 4] [--samples 64]

DIR must hold Diffuse.jpg, nor_gl.jpg, Rough.jpg, Displacement.jpg (Poly Haven names).
A displaced grid is seen by an ORTHOGRAPHIC camera pitched down `pitch` degrees; the camera
frames exactly `tiles` texture repeats in x, and both lights are sun lamps (uniform in x), so the
left and right edges of the image match and the strip tiles seamlessly.
Writes DIR/beauty_0001.png (RGBA; alpha is 1 where ground is seen).
"""
import bpy, sys, os, math, argparse

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--tex", required=True)
ap.add_argument("--out", required=True)
ap.add_argument("--tile-m", type=float, default=2.0)
ap.add_argument("--tiles", type=int, default=1)
ap.add_argument("--pitch", type=float, default=22.0)
ap.add_argument("--px", type=int, default=2048)
ap.add_argument("--aspect", type=float, default=4.0)
ap.add_argument("--disp", type=float, default=0.08)     # displacement height, metres
ap.add_argument("--samples", type=int, default=64)
ap.add_argument("--threads", type=int, default=6)
ap.add_argument("--moon", type=float, default=5.0)
ap.add_argument("--fill", type=float, default=0.35)
a = ap.parse_args(argv)
os.makedirs(a.out, exist_ok=True)
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene

span = a.tile_m * a.tiles
depth = span * 2.0
# Grid from -0.25 span .. 1.25 span in x so the frame edges are never at the mesh edge.
bpy.ops.mesh.primitive_grid_add(x_subdivisions=900, y_subdivisions=500, size=1)
g = bpy.context.active_object
g.scale = (span * 1.5, depth, 1); g.location = (span / 2, depth / 2 - 0.2 * depth, 0)
bpy.ops.object.transform_apply(location=True, scale=True)
# UVs = world xy / tile size -> repeats line up with the framed span.
me = g.data
uv = me.uv_layers.active.data
for poly in me.polygons:
    for li in poly.loop_indices:
        co = me.vertices[me.loops[li].vertex_index].co
        uv[li].uv = (co.x / a.tile_m, co.y / a.tile_m)


def img(name, non_color=False):
    im = bpy.data.images.load(os.path.join(a.tex, name))
    if non_color:
        im.colorspace_settings.name = "Non-Color"
    return im


tex = bpy.data.textures.new("disp", "IMAGE"); tex.image = img("Displacement.jpg", True)
tex.extension = "REPEAT"
mod = g.modifiers.new("disp", "DISPLACE"); mod.texture = tex; mod.texture_coords = "UV"
mod.strength = a.disp; mod.mid_level = 0.5

m = bpy.data.materials.new("ground"); m.use_nodes = True; nt = m.node_tree
b = nt.nodes["Principled BSDF"]
d = nt.nodes.new("ShaderNodeTexImage"); d.image = img("Diffuse.jpg")
r = nt.nodes.new("ShaderNodeTexImage"); r.image = img("Rough.jpg", True)
n = nt.nodes.new("ShaderNodeTexImage"); n.image = img("nor_gl.jpg", True)
nm = nt.nodes.new("ShaderNodeNormalMap")
nt.links.new(d.outputs["Color"], b.inputs["Base Color"])
nt.links.new(r.outputs["Color"], b.inputs["Roughness"])
nt.links.new(n.outputs["Color"], nm.inputs["Color"])
nt.links.new(nm.outputs["Normal"], b.inputs["Normal"])
g.data.materials.append(m)
bpy.ops.object.shade_smooth()

cam_d = bpy.data.cameras.new("cam"); cam_d.type = "ORTHO"; cam_d.ortho_scale = span
cam = bpy.data.objects.new("cam", cam_d); sc.collection.objects.link(cam); sc.camera = cam
p = math.radians(a.pitch)
vis_h = span / a.aspect                              # image-plane height in metres
centre_y = vis_h / 2 / math.sin(p) + 0.05            # ground point at the image centre
cam.location = (span / 2, centre_y - 10 * math.cos(p), 10 * math.sin(p))
cam.rotation_euler = (math.pi / 2 - p, 0, 0)
cam_d.clip_end = 100
sc.render.resolution_x = a.px; sc.render.resolution_y = round(a.px / a.aspect)
sc.render.resolution_percentage = 100


def sun(name, d, e, col, ang=1.0):
    L = bpy.data.lights.new(name, "SUN"); L.energy = e; L.color = col; L.angle = math.radians(ang)
    o = bpy.data.objects.new(name, L); sc.collection.objects.link(o)
    from mathutils import Vector
    o.rotation_euler = (-Vector(d)).to_track_quat("-Z", "Y").to_euler()


sun("moon", (-0.75, 0.45, 0.48), a.moon, (0.78, 0.87, 1.0))
sun("fill", (-0.2, -0.9, 0.4), a.fill, (0.62, 0.72, 0.95), 20)
w = bpy.data.worlds.new("black"); w.use_nodes = True
w.node_tree.nodes["Background"].inputs[1].default_value = 0.0; sc.world = w
sc.render.engine = "CYCLES"; sc.cycles.device = "CPU"; sc.cycles.samples = a.samples
sc.cycles.use_denoising = True
sc.render.threads_mode = "FIXED"; sc.render.threads = a.threads
sc.render.film_transparent = True
sc.view_settings.view_transform = "AgX"; sc.view_settings.look = "AgX - Medium High Contrast"
sc.render.image_settings.file_format = "PNG"; sc.render.image_settings.color_mode = "RGBA"
sc.render.filepath = os.path.join(a.out, "beauty_0001.png")
bpy.ops.render.render(write_still=True)
print("GROUND_RENDER_OK", sc.render.resolution_x, sc.render.resolution_y)
