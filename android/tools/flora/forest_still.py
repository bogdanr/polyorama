"""Forest by day, offline (plan flora-jungle v4, J15): the owner's photo rebuilt as a real 3D scene in
Blender Cycles: a backlit spruce stand on a mossy hillside, the low sun behind a trunk, volumetric mist.

    blender -b --factory-startup --python forest_still.py -- --out <file.png> [options]

Everything is generated here (no downloaded models): trunks with root buttresses and dead branch stubs,
spruce crowns made of drooping branch cards, a moss floor displaced into cushions, a fog volume lit by
the sun. Textures: Poly Haven pine_bark, ambientCG Moss003, Poly Haven forrest_ground_03 (CC0, DATA).

--view still: the photo's framing (16 mm, tilted up). --view pano: a 360 x ~100 degree cylinder strip
for the walls (later).
"""
import bpy, sys, builtins
print = lambda *x, **k: builtins.print(*x, flush=True, **k)
import sys, math, os, argparse, random
import numpy as np
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
ap = argparse.ArgumentParser()
ap.add_argument("--out", required=True)
ap.add_argument("--w", type=int, default=960)
ap.add_argument("--h", type=int, default=540)
ap.add_argument("--samples", type=int, default=48)
ap.add_argument("--threads", type=int, default=6)
ap.add_argument("--seed", type=int, default=3)
ap.add_argument("--sun-elev", type=float, default=11.0)
ap.add_argument("--sun-az", type=float, default=0.0)     # degrees from straight ahead, + = right
ap.add_argument("--sun", type=float, default=60.0)        # sun lamp strength
ap.add_argument("--sky", type=float, default=0.45)        # world strength
ap.add_argument("--fog", type=float, default=0.006)      # fog density near the ground (1/m)
ap.add_argument("--aniso", type=float, default=0.72)
ap.add_argument("--exposure", type=float, default=-1.6)
ap.add_argument("--tilt", type=float, default=15.0)      # camera pitch up
ap.add_argument("--lens", type=float, default=14.0)
ap.add_argument("--cam-h", type=float, default=0.7)
ap.add_argument("--radius", type=float, default=75.0)    # how far the stand goes
ap.add_argument("--nofog", action="store_true")
ap.add_argument("--dicing", type=float, default=2.0)
ap.add_argument("--view", default="still", choices=["still", "pano"])
ap.add_argument("--lat", default="-20,55")    # pano: elevation range, degrees (equirectangular, 360 wide)
ap.add_argument("--norender", action="store_true")
ap.add_argument("--hdr", action="store_true")      # also write <out>.npy: scene-linear RGB (float16), for forest_pack.py's own tone curve
ap.add_argument("--pass", dest="rpass", default="beauty", choices=["beauty", "mask"])  # mask: canopy coverage, sway, phase
ap.add_argument("--noadaptive", action="store_true")
ap.add_argument("--blend", default="")                   # also save the .blend here
ap.add_argument("--tex", default="/mnt/nvme0n1p6/hy300/flora/textures")
a = ap.parse_args(argv)

rng = random.Random(a.seed)
PANO_ = a.view == "pano"

def around(d0, d1):
    """pano: a random point at d0..d1 metres in any direction."""
    ang = rng.uniform(0, 2 * math.pi); d = rng.uniform(d0, d1)
    return d * math.sin(ang), d * math.cos(ang)
nrng = np.random.default_rng(a.seed)
scene = bpy.context.scene
for o in list(scene.objects):
    bpy.data.objects.remove(o, do_unlink=True)

# ---------------------------------------------------------------- ground shape
SLOPE = 0.09
def ground(x, y):
    """The hillside rises ahead (+y) and levels off at the ridge ~32 m out; gentle lumps."""
    ridge = 32.0
    t = y if y < ridge else ridge + (y - ridge) * 0.25
    return SLOPE * t + 0.35 * math.sin(x * 0.21 + 1.3) * math.sin(y * 0.17 + 0.4) + 0.2 * math.sin(x * 0.07 - y * 0.05)

# ---------------------------------------------------------------- helpers
def mesh_obj(name, verts, faces, uvs=None, attrs=None, mat=None, smooth=True):
    me = bpy.data.meshes.new(name)
    me.vertices.add(len(verts))
    me.vertices.foreach_set("co", np.asarray(verts, np.float32).ravel())
    faces = np.asarray(faces, np.int32)
    n = len(faces)
    k = faces.shape[1]
    me.loops.add(n * k)
    me.loops.foreach_set("vertex_index", faces.ravel())
    me.polygons.add(n)
    me.polygons.foreach_set("loop_start", np.arange(0, n * k, k, dtype=np.int32))
    me.polygons.foreach_set("loop_total", np.full(n, k, np.int32))
    if uvs is not None:   # per-vertex uv -> per-loop
        uv = me.uv_layers.new(name="UVMap")
        uv.data.foreach_set("uv", np.asarray(uvs, np.float32)[faces.ravel()].ravel())
    for an, av in (attrs or {}).items():
        at = me.attributes.new(an, 'FLOAT', 'POINT')
        at.data.foreach_set("value", np.asarray(av, np.float32))
    me.update(calc_edges=True)
    me.validate()
    me.polygons.foreach_set("use_smooth", np.full(n, smooth))
    ob = bpy.data.objects.new(name, me)
    scene.collection.objects.link(ob)
    if mat:
        me.materials.append(mat)
    return ob

def tex(path, nodes, cs='sRGB'):
    n = nodes.new('ShaderNodeTexImage')
    n.image = bpy.data.images.load(path)
    n.image.colorspace_settings.name = cs
    return n

def node_mat(name):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    nt = m.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    out = nt.nodes.new('ShaderNodeOutputMaterial')
    return m, nt, out

# ---------------------------------------------------------------- materials
T = a.tex
def bark_material():
    m, nt, out = node_mat("bark")
    N, L = nt.nodes, nt.links
    uv = N.new('ShaderNodeUVMap')
    mp = N.new('ShaderNodeMapping'); mp.inputs['Scale'].default_value = (0.9, 0.9, 1)
    L.new(uv.outputs[0], mp.inputs[0])
    col = tex(f"{T}/pine_bark/pine_bark_diff_2k.jpg", N)
    nor = tex(f"{T}/pine_bark/pine_bark_nor_gl_2k.jpg", N, 'Non-Color')
    dsp = tex(f"{T}/pine_bark/pine_bark_disp_2k.jpg", N, 'Non-Color')
    for t in (col, nor, dsp):
        L.new(mp.outputs[0], t.inputs[0])
    nm = N.new('ShaderNodeNormalMap'); nm.inputs['Strength'].default_value = 1.4
    L.new(nor.outputs[0], nm.inputs['Color'])
    bump = N.new('ShaderNodeBump'); bump.inputs['Strength'].default_value = 0.6; bump.inputs['Distance'].default_value = 0.02
    L.new(dsp.outputs[0], bump.inputs['Height']); L.new(nm.outputs[0], bump.inputs['Normal'])
    # darker, greyer bark; green moss climbing the base (attribute hz = height above ground)
    hsv = N.new('ShaderNodeHueSaturation'); hsv.inputs['Saturation'].default_value = 0.6; hsv.inputs['Value'].default_value = 0.2
    L.new(col.outputs[0], hsv.inputs['Color'])
    hz = N.new('ShaderNodeAttribute'); hz.attribute_name = "hz"
    noi = N.new('ShaderNodeTexNoise'); noi.inputs['Scale'].default_value = 3.0
    L.new(mp.outputs[0], noi.inputs['Vector'])
    mth = N.new('ShaderNodeMath'); mth.operation = 'MULTIPLY_ADD'; mth.inputs[1].default_value = 0.8
    L.new(noi.outputs[0], mth.inputs[0]); L.new(hz.outputs['Fac'], mth.inputs[2])
    ramp = N.new('ShaderNodeValToRGB')
    ramp.color_ramp.elements[0].position = 0.55; ramp.color_ramp.elements[0].color = (1, 1, 1, 1)
    ramp.color_ramp.elements[1].position = 1.05; ramp.color_ramp.elements[1].color = (0, 0, 0, 1)
    L.new(mth.outputs[0], ramp.inputs[0])
    mix = N.new('ShaderNodeMix'); mix.data_type = 'RGBA'
    mix.inputs['B'].default_value = (0.09, 0.13, 0.025, 1)
    L.new(ramp.outputs[0], mix.inputs['Factor']); L.new(hsv.outputs[0], mix.inputs['A'])
    bs = N.new('ShaderNodeBsdfPrincipled')
    bs.inputs['Roughness'].default_value = 0.9
    bs.inputs['Specular IOR Level'].default_value = 0.08
    L.new(mix.outputs['Result'], bs.inputs['Base Color']); L.new(bump.outputs[0], bs.inputs['Normal'])
    L.new(bs.outputs[0], out.inputs['Surface'])
    return m

def twig_material():
    m, nt, out = node_mat("twig")
    bs = nt.nodes.new('ShaderNodeBsdfPrincipled')
    bs.inputs['Base Color'].default_value = (0.05, 0.04, 0.03, 1); bs.inputs['Roughness'].default_value = 0.9
    nt.links.new(bs.outputs[0], out.inputs['Surface'])
    return m

def needle_material():
    """Branch cards: uv in spruce_branch.png texture space (x along the branch, y across; two rows)."""
    m, nt, out = node_mat("needles")
    N, L = nt.nodes, nt.links
    uv = N.new('ShaderNodeUVMap')
    im = tex(f"{T}/spruce_branch/spruce_branch.png", N)
    im.image.alpha_mode = 'STRAIGHT'
    im.extension = 'CLIP'
    L.new(uv.outputs[0], im.inputs[0])
    tint = N.new('ShaderNodeAttribute'); tint.attribute_name = "tint"
    tc_ = N.new('ShaderNodeMix'); tc_.data_type = 'RGBA'; tc_.blend_type = 'MULTIPLY'; tc_.inputs['Factor'].default_value = 1.0
    L.new(im.outputs['Color'], tc_.inputs['A']); L.new(tint.outputs['Color'], tc_.inputs['B'])
    bs = N.new('ShaderNodeBsdfPrincipled')
    bs.inputs['Roughness'].default_value = 0.85
    bs.inputs['Specular IOR Level'].default_value = 0.04   # matte: glossy cards seen edge-on flashed pale
    L.new(tc_.outputs['Result'], bs.inputs['Base Color'])
    # light through the needles: lime
    th = N.new('ShaderNodeMix'); th.data_type = 'RGBA'; th.blend_type = 'MULTIPLY'; th.inputs['Factor'].default_value = 1.0
    th.inputs['B'].default_value = (0.9, 1.3, 0.35, 1)
    L.new(tc_.outputs['Result'], th.inputs['A'])
    tr = N.new('ShaderNodeBsdfTranslucent'); L.new(th.outputs['Result'], tr.inputs['Color'])
    mx = N.new('ShaderNodeMixShader'); mx.inputs[0].default_value = 0.06
    L.new(bs.outputs[0], mx.inputs[1]); L.new(tr.outputs[0], mx.inputs[2])
    tp = N.new('ShaderNodeBsdfTransparent')
    mx2 = N.new('ShaderNodeMixShader')
    L.new(im.outputs['Alpha'], mx2.inputs[0]); L.new(tp.outputs[0], mx2.inputs[1]); L.new(mx.outputs[0], mx2.inputs[2])
    L.new(mx2.outputs[0], out.inputs['Surface'])
    return m

def mask_material(name, alpha_tex):
    """--pass mask: emission (1, sway, phase) where something sways, black (0) for everything else."""
    m, nt, out = node_mat(name)
    N, L = nt.nodes, nt.links
    if alpha_tex is None:
        em = N.new('ShaderNodeEmission'); em.inputs['Color'].default_value = (0, 0, 0, 1)
        L.new(em.outputs[0], out.inputs['Surface'])
        return m
    sw = N.new('ShaderNodeAttribute'); sw.attribute_name = "sway"
    ph = N.new('ShaderNodeAttribute'); ph.attribute_name = "phase"
    cmb = N.new('ShaderNodeCombineColor')
    if alpha_tex:
        cmb.inputs[0].default_value = 1.0
    else:   # limbs: only what sways counts (fallen twigs have sway 0)
        gt = N.new('ShaderNodeMath'); gt.operation = 'GREATER_THAN'; gt.inputs[1].default_value = 0.001
        L.new(sw.outputs['Fac'], gt.inputs[0]); L.new(gt.outputs[0], cmb.inputs[0])
    L.new(sw.outputs['Fac'], cmb.inputs[1]); L.new(ph.outputs['Fac'], cmb.inputs[2])
    em = N.new('ShaderNodeEmission'); L.new(cmb.outputs[0], em.inputs['Color'])
    if alpha_tex:
        uv = N.new('ShaderNodeUVMap')
        im = tex(f"{T}/spruce_branch/spruce_branch.png", N); im.image.alpha_mode = 'STRAIGHT'; im.extension = 'CLIP'
        L.new(uv.outputs[0], im.inputs[0])
        tp = N.new('ShaderNodeBsdfTransparent'); mx = N.new('ShaderNodeMixShader')
        L.new(im.outputs['Alpha'], mx.inputs[0]); L.new(tp.outputs[0], mx.inputs[1]); L.new(em.outputs[0], mx.inputs[2])
        L.new(mx.outputs[0], out.inputs['Surface'])
    else:
        L.new(em.outputs[0], out.inputs['Surface'])
    return m

def moss_material():
    m, nt, out = node_mat("moss")
    N, L = nt.nodes, nt.links
    m.displacement_method = 'BOTH'
    tc = N.new('ShaderNodeTexCoord')
    # world-space xy in metres
    mp = N.new('ShaderNodeMapping'); mp.inputs['Scale'].default_value = (1.6, 1.6, 1.6)
    L.new(tc.outputs['Object'], mp.inputs[0])
    col = tex(f"{T}/moss003/Moss003_2K-JPG_Color.jpg", N)
    dsp = tex(f"{T}/moss003/Moss003_2K-JPG_Displacement.jpg", N, 'Non-Color')
    nor = tex(f"{T}/moss003/Moss003_2K-JPG_NormalGL.jpg", N, 'Non-Color')
    for t in (col, dsp, nor):
        t.projection = 'FLAT'
        L.new(mp.outputs[0], t.inputs[0])
    lit = tex(f"{T}/forrest_ground_03/forrest_ground_03_diff_2k.jpg", N)
    mp2 = N.new('ShaderNodeMapping'); mp2.inputs['Scale'].default_value = (0.45, 0.45, 0.45)
    L.new(tc.outputs['Object'], mp2.inputs[0]); L.new(mp2.outputs[0], lit.inputs[0])
    # cushions: inverted smooth voronoi at ~0.7 m + noise, and a coarse 2.5 m swell
    vo = N.new('ShaderNodeTexVoronoi'); vo.feature = 'SMOOTH_F1'; vo.inputs['Scale'].default_value = 2.6
    vo.inputs['Smoothness'].default_value = 0.8; vo.inputs['Randomness'].default_value = 1.0
    wn_ = N.new('ShaderNodeTexNoise'); wn_.inputs['Scale'].default_value = 1.3; wn_.inputs['Detail'].default_value = 2
    L.new(tc.outputs['Object'], wn_.inputs['Vector'])
    wsub = N.new('ShaderNodeVectorMath'); wsub.operation = 'SUBTRACT'; wsub.inputs[1].default_value = (0.5, 0.5, 0.5)
    L.new(wn_.outputs['Color'], wsub.inputs[0])
    wsc = N.new('ShaderNodeVectorMath'); wsc.operation = 'SCALE'; wsc.inputs['Scale'].default_value = 0.45
    L.new(wsub.outputs[0], wsc.inputs[0])
    wadd = N.new('ShaderNodeVectorMath'); wadd.operation = 'ADD'
    L.new(tc.outputs['Object'], wadd.inputs[0]); L.new(wsc.outputs[0], wadd.inputs[1])
    L.new(wadd.outputs[0], vo.inputs['Vector'])
    vo2 = N.new('ShaderNodeTexVoronoi'); vo2.feature = 'SMOOTH_F1'; vo2.inputs['Scale'].default_value = 7.0
    vo2.inputs['Smoothness'].default_value = 0.7
    L.new(wadd.outputs[0], vo2.inputs['Vector'])
    vi2 = N.new('ShaderNodeMath'); vi2.operation = 'SUBTRACT'; vi2.inputs[0].default_value = 1.0
    L.new(vo2.outputs['Distance'], vi2.inputs[1])
    vi = N.new('ShaderNodeMath'); vi.operation = 'SUBTRACT'; vi.inputs[0].default_value = 1.0
    L.new(vo.outputs['Distance'], vi.inputs[1])
    vs = N.new('ShaderNodeMath'); vs.operation = 'POWER'; vs.inputs[1].default_value = 2.0
    L.new(vi.outputs[0], vs.inputs[0])
    nz = N.new('ShaderNodeTexNoise'); nz.inputs['Scale'].default_value = 0.6; nz.inputs['Detail'].default_value = 4
    L.new(tc.outputs['Object'], nz.inputs['Vector'])
    ln_ = N.new('ShaderNodeTexNoise'); ln_.inputs['Scale'].default_value = 0.25; ln_.inputs['Detail'].default_value = 1
    L.new(tc.outputs['Object'], ln_.inputs['Vector'])
    lr = N.new('ShaderNodeMapRange'); lr.inputs['From Min'].default_value = 0.35; lr.inputs['From Max'].default_value = 0.65
    lr.inputs['To Min'].default_value = 0.25; lr.inputs['To Max'].default_value = 1.1
    L.new(ln_.outputs[0], lr.inputs['Value'])
    vs1 = N.new('ShaderNodeMath'); vs1.operation = 'MULTIPLY'; L.new(vs.outputs[0], vs1.inputs[0]); L.new(lr.outputs['Result'], vs1.inputs[1])
    vs2 = N.new('ShaderNodeMath'); vs2.operation = 'MULTIPLY_ADD'; vs2.inputs[1].default_value = 0.3
    L.new(vi2.outputs[0], vs2.inputs[0]); L.new(vs1.outputs[0], vs2.inputs[2])
    h1 = N.new('ShaderNodeMath'); h1.operation = 'MULTIPLY_ADD'; h1.inputs[1].default_value = 1.2
    L.new(nz.outputs[0], h1.inputs[0]); L.new(vs2.outputs[0], h1.inputs[2])
    h2 = N.new('ShaderNodeMath'); h2.operation = 'MULTIPLY_ADD'; h2.inputs[1].default_value = 0.35
    L.new(dsp.outputs[0], h2.inputs[0]); L.new(h1.outputs[0], h2.inputs[2])
    disp = N.new('ShaderNodeDisplacement'); disp.inputs['Scale'].default_value = 0.13; disp.inputs['Midlevel'].default_value = 0.6
    L.new(h2.outputs[0], disp.inputs['Height']); L.new(disp.outputs[0], out.inputs['Displacement'])
    # colour: moss on the cushions, brown litter/needles in the hollows
    rmp = N.new('ShaderNodeValToRGB')
    rmp.color_ramp.elements[0].position = 0.55; rmp.color_ramp.elements[1].position = 0.85
    L.new(h1.outputs[0], rmp.inputs[0])
    mosscol = N.new('ShaderNodeHueSaturation'); mosscol.inputs['Saturation'].default_value = 1.25
    mosscol.inputs['Value'].default_value = 1.1; mosscol.inputs['Hue'].default_value = 0.53
    L.new(col.outputs[0], mosscol.inputs['Color'])
    litc = N.new('ShaderNodeHueSaturation'); litc.inputs['Value'].default_value = 0.45; litc.inputs['Saturation'].default_value = 0.8
    L.new(lit.outputs[0], litc.inputs['Color'])
    mix = N.new('ShaderNodeMix'); mix.data_type = 'RGBA'
    L.new(rmp.outputs[0], mix.inputs['Factor']); L.new(litc.outputs[0], mix.inputs['A']); L.new(mosscol.outputs[0], mix.inputs['B'])
    pn = N.new('ShaderNodeTexNoise'); pn.inputs['Scale'].default_value = 0.18; pn.inputs['Detail'].default_value = 3
    L.new(tc.outputs['Object'], pn.inputs['Vector'])
    pr = N.new('ShaderNodeMapRange'); pr.inputs['From Min'].default_value = 0.35; pr.inputs['From Max'].default_value = 0.65
    pr.inputs['To Min'].default_value = 0.55; pr.inputs['To Max'].default_value = 1.0
    L.new(pn.outputs[0], pr.inputs['Value'])
    # the tops of the cushions are young, yellow-lime moss
    lr2 = N.new('ShaderNodeMapRange'); lr2.inputs['From Min'].default_value = 0.8; lr2.inputs['From Max'].default_value = 1.15
    L.new(h1.outputs[0], lr2.inputs['Value'])
    lime = N.new('ShaderNodeMix'); lime.data_type = 'RGBA'; lime.blend_type = 'MULTIPLY'
    lime.inputs['B'].default_value = (1.7, 1.6, 0.45, 1); lime.clamp_result = False
    L.new(lr2.outputs['Result'], lime.inputs['Factor']); L.new(mix.outputs['Result'], lime.inputs['A'])
    dk = N.new('ShaderNodeMix'); dk.data_type = 'RGBA'; dk.blend_type = 'MULTIPLY'; dk.inputs['Factor'].default_value = 1.0
    L.new(lime.outputs['Result'], dk.inputs['A']); L.new(pr.outputs['Result'], dk.inputs['B'])
    nm = N.new('ShaderNodeNormalMap'); nm.inputs['Strength'].default_value = 1.0
    L.new(nor.outputs[0], nm.inputs['Color'])
    bs = N.new('ShaderNodeBsdfPrincipled')
    bs.inputs['Roughness'].default_value = 0.95
    bs.inputs['Sheen Weight'].default_value = 0.4; bs.inputs['Sheen Roughness'].default_value = 0.35
    bs.inputs['Sheen Tint'].default_value = (0.85, 1.0, 0.2, 1)
    bs.inputs['Subsurface Weight'].default_value = 0.15
    bs.inputs['Subsurface Radius'].default_value = (0.02, 0.04, 0.01)
    L.new(dk.outputs['Result'], bs.inputs['Base Color']); L.new(nm.outputs[0], bs.inputs['Normal'])
    L.new(bs.outputs[0], out.inputs['Surface'])
    return m

def fog_material():
    m, nt, out = node_mat("fog")
    N, L = nt.nodes, nt.links
    tc = N.new('ShaderNodeTexCoord')
    sep = N.new('ShaderNodeSeparateXYZ'); L.new(tc.outputs['Object'], sep.inputs[0])
    # height above the slope: z - 0.13*y (approx.), density falls off with e-fold 7 m, never below 25 %
    hy = N.new('ShaderNodeMath'); hy.operation = 'MULTIPLY_ADD'; hy.inputs[1].default_value = -SLOPE
    L.new(sep.outputs[1], hy.inputs[0]); L.new(sep.outputs[2], hy.inputs[2])
    ex = N.new('ShaderNodeMath'); ex.operation = 'MULTIPLY'; ex.inputs[1].default_value = -1 / 7.0
    L.new(hy.outputs[0], ex.inputs[0])
    e2 = N.new('ShaderNodeMath'); e2.operation = 'EXPONENT'; L.new(ex.outputs[0], e2.inputs[0])
    cl = N.new('ShaderNodeMath'); cl.operation = 'MINIMUM'; cl.inputs[1].default_value = 1.0; L.new(e2.outputs[0], cl.inputs[0])
    mx = N.new('ShaderNodeMath'); mx.operation = 'MAXIMUM'; mx.inputs[1].default_value = 0.25; L.new(cl.outputs[0], mx.inputs[0])
    noi = N.new('ShaderNodeTexNoise'); noi.inputs['Scale'].default_value = 0.05; noi.inputs['Detail'].default_value = 2
    L.new(tc.outputs['Object'], noi.inputs['Vector'])
    nn = N.new('ShaderNodeMath'); nn.operation = 'MULTIPLY_ADD'; nn.inputs[1].default_value = 1.2; nn.inputs[2].default_value = 0.4
    L.new(noi.outputs[0], nn.inputs[0])
    d1 = N.new('ShaderNodeMath'); d1.operation = 'MULTIPLY'; L.new(mx.outputs[0], d1.inputs[0]); L.new(nn.outputs[0], d1.inputs[1])
    # thin near the camera, thicker deep in the stand and in the clearing beyond the ridge
    xy = N.new('ShaderNodeVectorMath'); xy.operation = 'MULTIPLY'; xy.inputs[1].default_value = (1, 1, 0)
    L.new(tc.outputs['Object'], xy.inputs[0])
    ln = N.new('ShaderNodeVectorMath'); ln.operation = 'LENGTH'; L.new(xy.outputs[0], ln.inputs[0])
    mr = N.new('ShaderNodeMapRange'); mr.inputs['From Min'].default_value = 6; mr.inputs['From Max'].default_value = 45
    mr.inputs['To Min'].default_value = 0.08; mr.inputs['To Max'].default_value = 1.0
    L.new(ln.outputs['Value'], mr.inputs['Value'])
    mr2 = N.new('ShaderNodeMapRange'); mr2.inputs['From Min'].default_value = 60; mr2.inputs['From Max'].default_value = 120
    mr2.inputs['To Min'].default_value = 1.0; mr2.inputs['To Max'].default_value = 0.4
    L.new(ln.outputs['Value'], mr2.inputs['Value'])
    d14 = N.new('ShaderNodeMath'); d14.operation = 'MULTIPLY'; L.new(mr.outputs['Result'], d14.inputs[0]); L.new(mr2.outputs['Result'], d14.inputs[1])
    d15 = N.new('ShaderNodeMath'); d15.operation = 'MULTIPLY'; L.new(d1.outputs[0], d15.inputs[0]); L.new(d14.outputs[0], d15.inputs[1])
    d2 = N.new('ShaderNodeMath'); d2.operation = 'MULTIPLY'; d2.inputs[1].default_value = a.fog; L.new(d15.outputs[0], d2.inputs[0])
    pv = N.new('ShaderNodeVolumePrincipled')
    pv.inputs['Color'].default_value = (0.92, 0.95, 0.93, 1)
    pv.inputs['Anisotropy'].default_value = a.aniso
    L.new(d2.outputs[0], pv.inputs['Density'])
    L.new(pv.outputs[0], out.inputs['Volume'])
    return m

if a.rpass == "mask":
    M_BARK = M_TWIG = M_MOSS = mask_material("black", None)
    M_NEED = mask_material("mneedles", True)
    M_LIMB = mask_material("mlimbs", False)
    a.nofog = True
else:
    M_BARK, M_TWIG, M_NEED, M_MOSS = bark_material(), twig_material(), needle_material(), moss_material()
    M_LIMB = M_TWIG

# ---------------------------------------------------------------- stand layout
CAM = (0.0, 0.0)
sun_dir = Vector((math.sin(math.radians(a.sun_az)) * math.cos(math.radians(a.sun_elev)),
                  math.cos(math.radians(a.sun_az)) * math.cos(math.radians(a.sun_elev)),
                  math.sin(math.radians(a.sun_elev))))

def poisson(radius, rmin_fn, tries=30):
    """Bridson-ish dart throwing with a distance-dependent spacing (dense wall of thin trunks)."""
    pts = []
    cell = 1.0
    grid = {}
    def ok(x, y, d):
        gx, gy = int(math.floor(x / cell)), int(math.floor(y / cell))
        r = int(math.ceil(d / cell)) + 1
        for i in range(gx - r, gx + r + 1):
            for j in range(gy - r, gy + r + 1):
                for (px, py, pd) in grid.get((i, j), ()):
                    if (px - x) ** 2 + (py - y) ** 2 < max(d, pd) ** 2:
                        return False
        return True
    n = int(radius * radius * 1.4)
    for _ in range(n):
        x, y = rng.uniform(-radius, radius), rng.uniform(-radius if PANO_ else -radius * 0.35, radius)
        if x * x + y * y > radius * radius or x * x + y * y < 9.0:
            continue
        d = rmin_fn(x, y)
        if ok(x, y, d):
            pts.append((x, y, d))
            grid.setdefault((int(math.floor(x / cell)), int(math.floor(y / cell))), []).append((x, y, d))
    return pts

pts = poisson(a.radius, lambda x, y: 2.0 + 0.3 * math.sin(x * 0.3) * math.sin(y * 0.23))
# the trunk that hides the sun: on the sun line, ~13 m out; clear its neighbours
sx, sy = sun_dir.x / math.hypot(sun_dir.x, sun_dir.y), sun_dir.y / math.hypot(sun_dir.x, sun_dir.y)
hero = (sx * 15.0 + sy * 0.20, sy * 15.0 - sx * 0.20)
pts = [p for p in pts if (p[0] - hero[0]) ** 2 + (p[1] - hero[1]) ** 2 > 2.0]
# keep a slightly open gap on the sun line between 6 and 30 m so the light comes through
def in_gap(x, y):
    along = x * sx + y * sy
    side = abs(-x * sy + y * sx)
    return 5 < along < 40 and side < 1.2 + along * 0.05
pts = [p for p in pts if not (in_gap(p[0], p[1]) and rng.random() < 0.3)]
# nothing between the camera and the hero trunk on the sun line
pts = [p for p in pts if not (0 < p[0] * sx + p[1] * sy < 12 and abs(-p[0] * sy + p[1] * sx) < 1.3)]
# and no trunk anywhere on the sun line behind it: the sun must peek past the hero trunk's edge
pts = [p for p in pts if not (0 < p[0] * sx + p[1] * sy < 80 and abs(-p[0] * sy + p[1] * sx) < 0.55 + 0.006 * (p[0] * sx + p[1] * sy))]
# beyond the stand, keep the sun's own line open (a clearing), so it can peek past the hero trunk
pts = [p for p in pts if not (p[0] * sx + p[1] * sy > 25 and abs(-p[0] * sy + p[1] * sx) < 0.016 * (p[0] * sx + p[1] * sy))]
# the stand ends at the ridge ahead (the photo's bright gap is open sky + sunlit mist beyond it)
EDGE = 60.0
pts = [p for p in pts if p[1] < EDGE + 3 * math.sin(p[0] * 0.15) or (p[1] > EDGE + 10 and rng.random() < 0.3)]
trees = []
for (x, y, d) in pts:
    q = rng.random()
    if q < 0.42:        # dominant: in the canopy
        r = rng.uniform(0.15, 0.24); h = min(33.0, 2 * r * rng.uniform(70, 85)); cls = 'dom'
    elif q < 0.82:      # intermediate: crown in the middle layer
        r = rng.uniform(0.10, 0.15); h = 2 * r * rng.uniform(68, 80); cls = 'mid'
    else:               # suppressed: thin, short, its crown low and sparse
        r = rng.uniform(0.06, 0.10); h = 2 * r * rng.uniform(65, 75); cls = 'sup'
    # toward the sun the middle layer is thin (the photo's wide bright gap, the lit moss)
    angd = math.degrees(math.atan2(x * sy - y * sx, x * sx + y * sy))   # 0 = toward the sun, + = right
    if cls != 'dom' and y > 0 and -12 < angd < 42 and rng.random() < 0.85:
        r = rng.uniform(0.15, 0.22); h = min(33.0, 2 * r * rng.uniform(70, 85)); cls = 'dom'
    trees.append(dict(x=x, y=y, r=r, h=h, cls=cls))
trees.append(dict(x=hero[0], y=hero[1], r=0.22, h=30, hero=True, cls='dom'))
# two big near trunks framing the left, one right (the photo's foreground)
for (x, y, r) in ((-3.6, 4.6, 0.2),):
    trees = [t for t in trees if (t['x'] - x) ** 2 + (t['y'] - y) ** 2 > 2.5]
    trees.append(dict(x=x, y=y, r=r, h=29, cls='dom'))
def on_sun_line(x, y, deg=4.0):
    along = x * sx + y * sy
    return along > 0 and abs(-x * sy + y * sx) < along * math.tan(math.radians(deg))
for _ in range(1100 if PANO_ else 400):
    if PANO_ and rng.random() < 0.7:
        x, y = around(18, 55)     # close up, the drawn branches read as leaves
        # nothing young and close in front of the sun: its backlit crown reads as a grey smear
        if math.hypot(x, y) < 25 and abs(math.degrees(math.atan2(x * sy - y * sx, x * sx + y * sy))) < 40:
            continue
    else:
        y = rng.uniform(14, 55)
        x = rng.uniform(-0.95, 0.95 if rng.random() < 0.3 else 0.1) * y
    if on_sun_line(x, y, 3) or (on_sun_line(x, y, 15) and rng.random() < 0.6) or any((t['x'] - x) ** 2 + (t['y'] - y) ** 2 < 2.2 for t in trees):
        continue
    if rng.random() < 0.55:
        continue
    hh = rng.uniform(2.0, 12.0)
    trees.append(dict(x=x, y=y, r=0.012 * hh + 0.02, h=hh, young=True, cls='young'))
print(f"trees: {len(trees)}")

# ---------------------------------------------------------------- trunks + stubs + crowns
TV, TF, TUV, THZ, TSW = [], [], [], [], []
LV, LF, LSW, LPH = [], [], [], []   # broadleaf limbs + fallen twigs
CT, CSW, CPH = [], [], []
SV, SF = [], []
CV, CF, CUV = [], [], []

def near_sun_line(px, py, pz, reach):
    """True when a branch at (px, py, pz) reaching [reach] metres could cover the sun as seen from the camera."""
    cz = ground(0, 0) + a.cam_h
    vx, vy, vz = px, py, pz - cz
    tt = vx * sun_dir.x + vy * sun_dir.y + vz * sun_dir.z
    if tt <= 0:
        return False
    dx_, dy_, dz_ = vx - tt * sun_dir.x, vy - tt * sun_dir.y, vz - tt * sun_dir.z
    return math.sqrt(dx_ * dx_ + dy_ * dy_ + dz_ * dz_) < reach + 0.35

def add_trunk(t):
    x, y, r0, h = t['x'], t['y'], t['r'], t['h']
    dist = math.hypot(x, y)
    ns = 22 if dist < 15 else (12 if dist < 35 else 7)
    zs = np.concatenate([np.linspace(-0.6, 1.2, 10 if dist < 15 else 4), np.linspace(1.5, h, 16 if dist < 15 else 8)])
    g = ground(x, y)
    th = np.linspace(0, 2 * math.pi, ns + 1)
    lean = (rng.uniform(-0.012, 0.012), rng.uniform(-0.012, 0.012))
    if t.get('hero'):
        lean = (0.0, 0.0)      # the sun peeks past its edge: keep that edge exactly where it was put
    ph = [rng.uniform(0, 6.28) for _ in range(4)]
    nroots = rng.randint(4, 6)
    base = len(TV)
    circ = 2 * math.pi * r0
    for z in zs:
        zz = max(z, 0.0)
        rz = r0 * max(0.03, 1 - zz / h) ** 0.65
        flare = math.exp(-zz / 0.45)
        for k, a_ in enumerate(th):
            irr = 1.0 if t.get('hero') else 1 + 0.05 * math.sin(3 * a_ + ph[0]) + 0.03 * math.sin(5 * a_ + ph[1])
            root = 1 + flare * (0.25 + 0.9 * max(0.0, math.cos(nroots * a_ + ph[2])) ** 3)
            rr = rz * irr * root
            cx, cy = x + lean[0] * zz ** 1.3, y + lean[1] * zz ** 1.3
            TV.append((cx + rr * math.cos(a_), cy + rr * math.sin(a_), g + z))
            TUV.append((k / ns * circ, z))
            THZ.append(z)
            TSW.append(0.0)
    nr = len(zs)
    for i in range(nr - 1):
        for k in range(ns):
            v0 = base + i * (ns + 1) + k
            TF.append((v0, v0 + 1, v0 + ns + 2, v0 + ns + 1))
    # surface roots along the buttress lobes, half sunk in the moss
    if dist < 24 and not t.get('young'):
        for k in range(nroots):
            if rng.random() < 0.25:
                continue
            ang0 = (2 * math.pi * k - ph[2]) / nroots
            Lr = r0 * rng.uniform(5, 11)
            nseg, nside = 9, 6
            px_, py_ = x + r0 * 0.9 * math.cos(ang0), y + r0 * 0.9 * math.sin(ang0)
            hd = ang0
            ring0 = len(TV)
            for i in range(nseg + 1):
                f = i / nseg
                rad = r0 * 0.42 * (1 - f) ** 1.3 + 0.008
                pz = ground(px_, py_) + 0.35 * rad - 0.01 - 0.12 * (1 - f) ** 3 * 0
                for j in range(nside + 1):
                    q = j / nside * 2 * math.pi
                    # ring perpendicular to the heading: (side, up)
                    sxr, syr = -math.sin(hd), math.cos(hd)
                    TV.append((px_ + sxr * math.cos(q) * rad, py_ + syr * math.cos(q) * rad, pz + math.sin(q) * rad * 0.8))
                    TUV.append((j / nside * 0.3, f * Lr))
                    THZ.append(0.0); TSW.append(0.0)
                hd += rng.uniform(-0.35, 0.35)
                px_ += math.cos(hd) * Lr / nseg; py_ += math.sin(hd) * Lr / nseg
            for i in range(nseg):
                for j in range(nside):
                    v0_ = ring0 + i * (nside + 1) + j
                    TF.append((v0_, v0_ + 1, v0_ + nside + 2, v0_ + nside + 1))
    # dead branch stubs between 1.5 m and the crown
    cb = t['cb']
    if dist < 40:
        for _ in range(int(rng.uniform(16, 36) * (1 if dist < 20 else 0.5) * min(1.0, cb / 8))):
            z = rng.uniform(1.8, max(2.0, cb))
            az = rng.uniform(0, 6.28)
            L = rng.uniform(0.2, 0.85) * (0.4 + z / cb)
            rz = r0 * max(0.03, 1 - z / h) ** 0.65
            bx, by, bz = x + lean[0] * z ** 1.3, y + lean[1] * z ** 1.3, g + z
            dx, dy, dz = math.cos(az), math.sin(az), rng.uniform(-0.75, -0.2)   # dead branches droop
            if near_sun_line(bx, by, bz, L + rz):      # keep the sun's disc clear (it peeks past the trunk)
                continue
            w = 0.009 + 0.008 * L
            px, py = -dy * w, dx * w
            s0 = len(SV)
            SV.extend([(bx + px, by + py, bz), (bx - px, by - py, bz), (bx, by, bz + w * 1.5), (bx, by, bz - w),
                   (bx + dx * (rz + L), by + dy * (rz + L), bz + dz * L)])
            SF.extend([(s0, s0 + 2, s0 + 4), (s0 + 2, s0 + 1, s0 + 4), (s0 + 1, s0 + 3, s0 + 4), (s0 + 3, s0, s0 + 4)])
            if L > 0.45 and dist < 30:      # dead side twigs
                for _ in range(rng.randint(2, 5)):
                    f_ = rng.uniform(0.3, 0.9)
                    ox, oy, oz = bx + dx * (rz + L * f_), by + dy * (rz + L * f_), bz + dz * L * f_
                    sa = az + rng.choice((-1, 1)) * rng.uniform(0.5, 1.1)
                    tl = L * rng.uniform(0.2, 0.4)
                    e = (ox + math.cos(sa) * tl, oy + math.sin(sa) * tl, oz + rng.uniform(-0.15, 0.1) * tl)
                    s1 = len(SV); ww = 0.006
                    SV.extend([(ox - math.sin(sa) * ww, oy + math.cos(sa) * ww, oz), (ox + math.sin(sa) * ww, oy - math.cos(sa) * ww, oz),
                               (ox, oy, oz + ww * 1.5), e])
                    SF.extend([(s1, s1 + 2, s1 + 3), (s1 + 2, s1 + 1, s1 + 3), (s1 + 1, s1, s1 + 3)])

def add_crown(t):
    """Spruce crown: whorls of drooping branch cards (spruce_branch.png) with hanging curtains below them."""
    x, y, r0, h, cb = t['x'], t['y'], t['r'], t['h'], t['cb']
    g = ground(x, y)
    dist = math.hypot(x, y)
    young = t.get('young', False)
    step = 0.30 if dist < 25 else (0.5 if dist < 45 else 0.85)
    per = 7 if dist < 25 else (6 if dist < 45 else 5)
    R0 = {'young': rng.uniform(0.25, 0.32) * h, 'sup': rng.uniform(0.8, 1.2), 'mid': rng.uniform(1.0, 1.5)}.get(t.get('cls'), rng.uniform(1.1, 1.7))
    phase = rng.random()
    # start in the half-dead zone; not on the trees by the room: sunlit and close, their sprays read as leaves
    z = cb if (young or dist < 9) else max(1.5, cb - rng.uniform(2.5, 4.0))
    sparse_top = 0.55 if t.get('cls') == 'sup' else 0.0
    def card(P, d, side, Lc, w, sags, twist, row, tint, sw):
        c0 = len(CV)
        for i, (s_, sag) in enumerate(sags):
            cx, cy, cz = P[0] + d[0] * Lc * s_, P[1] + d[1] * Lc * s_, P[2] - sag
            ox, oy, oz = side[0] * w, side[1] * w, twist * w
            CV.append((cx + ox, cy + oy, cz + oz)); CV.append((cx - ox, cy - oy, cz - oz))
            CUV.append((s_, row)); CUV.append((s_, row + 0.5))
            for _ in range(2):
                CT.append(tint); CSW.append(sw); CPH.append(phase)
        for i in range(len(sags) - 1):
            CF.append((c0 + 2 * i, c0 + 2 * i + 1, c0 + 2 * i + 3, c0 + 2 * i + 2))
    while z < h - 0.25:
        f = min(1.0, (h - z) / (h - cb))     # 1 at crown base, 0 at the top
        Rz = 0.2 + R0 * f ** 0.85
        off = rng.uniform(0, 6.28)
        sw = min(1.0, max(0.0, (z / 30.0)) ** 1.5 * min(1.0, 12.0 / max(dist, 1.0)) * 1.6)
        dead = z < cb
        for j in range(per):
            if (dead and rng.random() < 0.7) or rng.random() < sparse_top:
                continue
            az = off + j * 2 * math.pi / per + rng.uniform(-0.35, 0.35)
            Lc = (Rz if not dead else R0 * rng.uniform(0.6, 0.9)) * rng.uniform(0.8, 1.15)
            droop = rng.uniform(0.2, 0.45) * Lc
            dx, dy = math.cos(az), math.sin(az)
            row = 0.0 if rng.random() < 0.5 else 0.5
            side = (-dy, dx) if rng.random() < 0.5 else (dy, -dx)
            tint = rng.uniform(0.55, 0.85) if (young or dist < 9) else rng.uniform(0.7, 1.25)
            P = (x, y, g + z)
            if near_sun_line(x, y, g + z, Lc):
                continue
            card(P, (dx, dy), side, Lc, 0.26 * Lc, ((0.0, 0.0), (0.5, 0.55 * droop), (1.0, 0.62 * droop)),
                 rng.uniform(-0.35, 0.35), row, tint, sw)
            # curtains of hanging shoots under the near branches
            if 9 < dist < 30 and Lc > 0.6:
                for s_ in (0.4, 0.7):
                    if rng.random() < 0.3:
                        continue
                    Q = (x + dx * Lc * s_, y + dy * Lc * s_, g + z - droop * 0.55 * s_ * 1.6)
                    lh = rng.uniform(0.3, 0.55) * Lc
                    w2 = 0.18 * Lc
                    c0 = len(CV)
                    row2 = 0.0 if rng.random() < 0.5 else 0.5
                    for (u_, zz) in ((0.0, 0.0), (1.0, -lh)):
                        CV.append((Q[0] - dy * w2, Q[1] + dx * w2, Q[2] + zz)); CV.append((Q[0] + dy * w2, Q[1] - dx * w2, Q[2] + zz))
                        CUV.append((u_, row2)); CUV.append((u_, row2 + 0.5))
                        for _ in range(2):
                            CT.append(tint * 0.9); CSW.append(sw); CPH.append(phase)
                    CF.append((c0, c0 + 1, c0 + 3, c0 + 2))
        z += step * rng.uniform(0.8, 1.2)
    # the leader: a few small upright cards at the top
    for k in range(3):
        az = k * 2.1 + rng.uniform(0, 1)
        card((x, y, g + h - 0.9), (math.cos(az) * 0.25, math.sin(az) * 0.25), (-math.sin(az), math.cos(az)),
             1.0, 0.12, ((0.0, -0.0), (0.5, -0.45), (1.0, -0.9)), 0.0, 0.0, 1.0, 1.0)

def add_broadleaf(x, y, h, seed):
    """A bare deciduous tree (beech/birch-like) seen far off in the haze: recursive tapering limbs."""
    r_ = random.Random(seed)
    g = ground(x, y)
    phase = r_.random()
    def limb(p, d, length, rad, depth):
        n = 3 if depth < 2 else 2
        for i in range(n):
            d = (d + Vector((r_.uniform(-0.18, 0.18), r_.uniform(-0.18, 0.18), r_.uniform(-0.04, 0.14)))).normalized()
            p2 = p + d * (length / n)
            r2 = rad * (1 - 0.3 / n)
            tube(p, p2, rad, r2, 5 if rad > 0.03 else 3, min(1.0, (p2.z - g) / h) ** 1.3 * min(1.0, 14.0 / math.hypot(x, y)), phase)
            p, rad = p2, r2
        if depth >= 7 or rad < 0.004:
            return
        u = d.orthogonal().normalized(); v = d.cross(u)
        k = 2 if r_.random() < 0.55 else 3
        az0 = r_.uniform(0, 6.28)
        for j in range(k):
            ang = r_.uniform(0.35, 0.8)
            az = az0 + j * 2 * math.pi / k + r_.uniform(-0.4, 0.4)
            nd = (d * math.cos(ang) + (u * math.cos(az) + v * math.sin(az)) * math.sin(ang) + Vector((0, 0, 0.22))).normalized()
            limb(p, nd, length * r_.uniform(0.62, 0.8), rad * 0.62, depth + 1)
    limb(Vector((x, y, g - 0.3)), Vector((0, 0, 1)), h * 0.36, rng.uniform(0.12, 0.2), 0)

def tube(p0, p1, r0, r1, sides, sw, ph):
    d = (p1 - p0)
    if d.length < 1e-6:
        return
    d.normalize()
    u = d.orthogonal().normalized(); v = d.cross(u)
    b = len(LV)
    for (p, r) in ((p0, r0), (p1, r1)):
        for j in range(sides):
            q = j / sides * 2 * math.pi
            o = (u * math.cos(q) + v * math.sin(q)) * r
            LV.append(tuple(p + o)); LSW.append(sw); LPH.append(ph)
    for j in range(sides):
        j2 = (j + 1) % sides
        LF.append((b + j, b + j2, b + sides + j2, b + sides + j))

for t in trees:
    dist_ = math.hypot(t['x'], t['y'])
    cls = t.get('cls')
    if dist_ < 9 and cls != 'young':      # the trees by the room keep their live crowns high, above the wall's middle
        t['cls'] = cls = 'dom'
        t['r'] = max(t['r'], 0.15); t['h'] = max(t['h'], 2 * t['r'] * 75)
    if cls == 'young':
        t['cb'] = rng.uniform(0.2, 0.6)
    elif cls == 'sup':
        t['cb'] = t['h'] * rng.uniform(0.25, 0.4)
    elif cls == 'mid':
        t['cb'] = t['h'] * rng.uniform(0.38, 0.5)
    else:
        t['cb'] = rng.uniform(8.5, 11.5) if dist_ < 14 else t['h'] * rng.uniform(0.52, 0.64)
    add_trunk(t)
    add_crown(t)
# bare broadleaf trees beyond the ridge and in the left middle distance (the photo's lace of twigs)
nb = 0
for _ in range(500):
    if nb >= (75 if PANO_ else 30):
        break
    if rng.random() < 0.65:
        if PANO_ and rng.random() < 0.7:
            x, y = around(20, 60)
        else:
            y = rng.uniform(22, 60); x = rng.uniform(-0.95, 0.15) * y
    else:
        x, y = rng.uniform(-55, 45), rng.uniform(62, 105)
    if on_sun_line(x, y, 2.5):
        continue
    add_broadleaf(x, y, rng.uniform(12, 22), rng.randrange(1 << 30))
    nb += 1
# fallen twigs and small branches on the moss near the camera
for _ in range(420 if PANO_ else 160):
    x, y = around(0.8, 16) if PANO_ else (rng.uniform(-9, 9), rng.uniform(0.8, 16))
    if not PANO_ and abs(x) > y * 1.2 + 1:
        continue
    az = rng.uniform(0, 6.28)
    Ls = rng.uniform(0.25, 1.3)
    rad = rng.uniform(0.006, 0.02)
    p = Vector((x, y, 0)); d = Vector((math.cos(az), math.sin(az), 0))
    for i in range(3):
        q = p + d * (Ls / 3)
        p.z = ground(p.x, p.y) + rad + 0.025; q.z = ground(q.x, q.y) + rad + 0.025
        tube(p.copy(), q.copy(), rad, rad * 0.85, 4, 0.0, 0.0)
        p = q
        d = (d + Vector((rng.uniform(-0.3, 0.3), rng.uniform(-0.3, 0.3), 0))).normalized()
        if rng.random() < 0.3:   # a side twig
            sd_ = (d + Vector((-d.y, d.x, 0)) * rng.choice((-1, 1))).normalized()
            e = p + sd_ * Ls * 0.3; e.z = ground(e.x, e.y) + rad + 0.03
            tube(p.copy(), e, rad * 0.6, rad * 0.3, 3, 0.0, 0.0)
print(f"trunk verts {len(TV)}, stub verts {len(SV)}, crown verts {len(CV)}, limb verts {len(LV)}")
mesh_obj("trunks", TV, TF, uvs=TUV, attrs={"hz": THZ, "sway": TSW}, mat=M_BARK)
mesh_obj("stubs", SV, SF, mat=M_TWIG, smooth=False)
mesh_obj("crowns", CV, CF, uvs=CUV, attrs={"tint": CT, "sway": CSW, "phase": CPH}, mat=M_NEED, smooth=False)
mesh_obj("limbs", LV, LF, attrs={"sway": LSW, "phase": LPH}, mat=M_LIMB)

# ---------------------------------------------------------------- ground
GR = a.radius + 30
# polar grid around the camera: ring spacing grows with distance (~1 % of r), so the vertices are about
# as dense as the pixels; the moss shader displaces these vertices directly (no subdivision).
rs = [0.05]
while rs[-1] < GR * 1.4:
    rs.append(rs[-1] + max(0.008, 0.009 * rs[-1]))
rs = np.array(rs)
a0, a1 = (-math.pi, math.pi) if a.view == "pano" else (math.radians(90 - 85), math.radians(90 + 85))
na = int((a1 - a0) / 0.009)
ang = np.linspace(a0, a1, na)
gx = (rs[:, None] * np.cos(ang)[None, :]).ravel()
gy = (rs[:, None] * np.sin(ang)[None, :]).ravel()
gz = np.array([ground(x, y) for x, y in zip(gx, gy)])
GV = np.stack([gx, gy, gz], 1)
ii, jj = np.meshgrid(np.arange(len(rs) - 1), np.arange(na - 1), indexing='ij')
v0 = (ii * na + jj).ravel()
GF = np.stack([v0, v0 + na, v0 + na + 1, v0 + 1], 1)
print(f"ground verts {len(GV)}")
gob = mesh_obj("ground", GV, GF, mat=M_MOSS)

# ---------------------------------------------------------------- fog
if not a.nofog:
    bpy.ops.mesh.primitive_cube_add(size=1)
    fog = bpy.context.object
    fog.name = "fog"
    fog.scale = (2.7 * GR, 2.7 * GR, 60) if PANO_ else (2 * GR, 2 * GR, 60)
    fog.location = (0, GR * 0.15 if PANO_ else GR * 0.4, 18)
    bpy.ops.object.transform_apply(location=True, scale=True)
    fog.data.materials.append(fog_material())

# ---------------------------------------------------------------- light
sd = bpy.data.lights.new("sun", 'SUN')
sd.energy = a.sun
sd.angle = math.radians(0.8)
sd.color = (1.0, 0.93, 0.80)
so = bpy.data.objects.new("sun", sd)
scene.collection.objects.link(so)
so.rotation_euler = (-(math.pi / 2 - math.radians(a.sun_elev)), 0, -math.radians(a.sun_az))
# the visible sun: a small hot disc far along the sun line (only the camera sees it)
bpy.ops.mesh.primitive_uv_sphere_add(radius=1.0, location=tuple(sun_dir * 400))
disc = bpy.context.object
disc.name = "sundisc"
disc.scale = (1.9, 1.9, 1.9)
dm, dnt, dout = node_mat("sundisc")
em = dnt.nodes.new('ShaderNodeEmission'); em.inputs['Strength'].default_value = 3000; em.inputs['Color'].default_value = (1, 0.92, 0.78, 1)
dnt.links.new(em.outputs[0], dout.inputs['Surface'])
disc.data.materials.append(dm)
disc.visible_diffuse = disc.visible_glossy = disc.visible_transmission = disc.visible_volume_scatter = disc.visible_shadow = False

world = bpy.data.worlds.new("w"); scene.world = world
world.use_nodes = True
wn, wl = world.node_tree.nodes, world.node_tree.links
bg = wn['Background']
tcw = wn.new('ShaderNodeTexCoord')
sep = wn.new('ShaderNodeSeparateXYZ'); wl.new(tcw.outputs['Generated'], sep.inputs[0])
rmp = wn.new('ShaderNodeValToRGB')
rmp.color_ramp.elements[0].position = 0.0; rmp.color_ramp.elements[0].color = (1.0, 0.97, 0.90, 1)
rmp.color_ramp.elements[1].position = 0.6; rmp.color_ramp.elements[1].color = (0.62, 0.72, 0.85, 1)
wl.new(sep.outputs[2], rmp.inputs[0])
wl.new(rmp.outputs[0], bg.inputs['Color'])
bg.inputs['Strength'].default_value = a.sky

# ---------------------------------------------------------------- camera
cd = bpy.data.cameras.new("cam")
cd.lens = a.lens
cd.sensor_width = 36
cd.clip_end = 1000
co = bpy.data.objects.new("cam", cd)
scene.collection.objects.link(co)
co.location = (0, 0, ground(0, 0) + a.cam_h)
co.rotation_euler = (math.radians(90 + a.tilt), 0, 0)
LAT0, LAT1 = (float(v) for v in a.lat.split(","))
if PANO_:
    # 360 x (LAT0..LAT1) equirectangular, level; the walls reproject their tilted views from it
    cd.type = 'PANO'
    cd.panorama_type = 'EQUIRECTANGULAR'
    cd.longitude_min, cd.longitude_max = -math.pi, math.pi
    cd.latitude_min, cd.latitude_max = math.radians(LAT0), math.radians(LAT1)
    co.rotation_euler = (math.radians(90), 0, 0)
scene.camera = co

# ---------------------------------------------------------------- render
scene.render.engine = 'CYCLES'
cy = scene.cycles
cy.feature_set = 'SUPPORTED'
cy.device = 'CPU'
cy.samples = a.samples
cy.use_denoising = True
cy.denoiser = 'OPENIMAGEDENOISE'
cy.max_bounces = 6
cy.diffuse_bounces = 2
cy.glossy_bounces = 1
cy.transmission_bounces = 2
cy.volume_bounces = 0
cy.transparent_max_bounces = 48
cy.dicing_rate = a.dicing
cy.max_subdivisions = 9
cy.offscreen_dicing_scale = 8
cy.sample_clamp_indirect = 4
cy.volume_step_rate = 4.0
cy.volume_max_steps = 256
scene.render.threads_mode = 'FIXED'
scene.render.threads = a.threads
scene.render.resolution_x = a.w
scene.render.resolution_y = a.h
scene.render.resolution_percentage = 100
scene.view_settings.view_transform = 'AgX'
scene.view_settings.look = 'AgX - Medium High Contrast'
scene.view_settings.exposure = a.exposure
scene.render.image_settings.file_format = 'PNG'
scene.render.image_settings.color_depth = '16'
scene.render.filepath = a.out
if a.rpass == "mask":
    scene.view_settings.view_transform = 'Standard'
    scene.view_settings.look = 'None'
    scene.view_settings.exposure = 0
    bg.inputs['Strength'].default_value = 0
    disc.hide_render = True
    so.hide_render = True
    cy.use_denoising = False
    cy.samples = min(a.samples, 16)
if a.blend:
    bpy.ops.wm.save_as_mainfile(filepath=a.blend)
# where the sun is on screen and how much of its disc peeks past the trunks (for grade.py's star)
import json
from bpy_extras.object_utils import world_to_camera_view
dg = bpy.context.evaluated_depsgraph_get()
def to_px(v):
    """Picture position (0..1, y down) of a direction."""
    if PANO_:
        lon = math.atan2(v.x, v.y); lat = math.asin(max(-1.0, min(1.0, v.z / v.length)))
        return Vector((0.5 + lon / (2 * math.pi), (math.degrees(lat) - LAT0) / (LAT1 - LAT0), 0))   # y up, as world_to_camera_view
    return world_to_camera_view(scene, co, co.location + v * 1000)
sp = to_px(sun_dir)
seen, tot = 0, 0
vx_, vy_ = 0.0, 0.0
hits, hitp = {}, []
ux = sun_dir.cross(Vector((0, 0, 1))).normalized(); uy = ux.cross(sun_dir).normalized()
rad = math.radians(0.27)
for i in range(-6, 7):
    for j in range(-6, 7):
        if i * i + j * j > 36:
            continue
        dd = (sun_dir + ux * (i / 6 * rad) + uy * (j / 6 * rad)).normalized()
        o_ = co.location.copy(); hit = False
        for _ in range(4):
            res = scene.ray_cast(dg, o_, dd, distance=380)
            if not res[0]:
                break
            if res[4].name == "sundisc":
                break
            if res[4].name == "fog":
                o_ = res[1] + dd * 0.01
                continue
            hit = True
            hits[res[4].name] = hits.get(res[4].name, 0) + 1
            hitp.append(tuple(round(v, 2) for v in res[1]))
            break
        tot += 1; seen += 0 if hit else 1
        if not hit:
            pp = to_px(dd)
            vx_ += pp.x; vy_ += 1 - pp.y
meta = {"sun": [sp.x, 1 - sp.y], "vis": seen / tot, "w": a.w, "h": a.h, "view": a.view, "lat": [LAT0, LAT1],
        "sun_elev": a.sun_elev,
        "peek": [vx_ / seen, vy_ / seen] if seen else [sp.x, 1 - sp.y]}
open(os.path.splitext(a.out)[0] + ".json", "w").write(json.dumps(meta))
print("sun", meta)
print("sun blocked by", hits, "e.g.", hitp[:3])
if a.norender:
    sys.exit(0)
bpy.ops.render.render(write_still=True)
print("wrote", a.out)
if a.hdr and a.rpass == "beauty":
    # The tone curve above crushes the walls facing away from the sun to black; forest_pack.py tones
    # the scene-linear picture itself, opening up the exposure round the room.
    exr = os.path.splitext(a.out)[0] + ".exr"
    st = scene.render.image_settings
    st.file_format = 'OPEN_EXR'; st.color_depth = '16'; st.exr_codec = 'ZIP'
    bpy.data.images['Render Result'].save_render(exr)
    im = bpy.data.images.load(exr)
    px = np.empty(im.size[0] * im.size[1] * 4, np.float32)
    im.pixels.foreach_get(px)
    arr = px.reshape(im.size[1], im.size[0], 4)[::-1, :, :3].astype(np.float16)
    np.save(os.path.splitext(a.out)[0] + ".npy", arr)
    print("wrote", exr, "and .npy", arr.shape)
