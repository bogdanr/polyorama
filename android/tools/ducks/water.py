"""Draws the simulated splashes: blender ... --python water.py -- <liquid cache dir> outdir [frame...]
Lit like glass before a black cloth: light only from the sides and above, so thin water stays clear and its edges shine."""
import bpy, sys, os, math
import numpy as np
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from studio import *
from shapes import tilt
cache, out, *names = sys.argv[sys.argv.index("--") + 1:]; os.makedirs(out, exist_ok=True)
for o in [o for o in sc.objects if o.type == "LIGHT"]: bpy.data.objects.remove(o)
w.node_tree.nodes["Background"].inputs[1].default_value = 0; r.film_transparent = False; sc.view_settings.exposure = 0
sc.cycles.max_bounces = 10; sc.cycles.transmission_bounces = 10; sc.cycles.glossy_bounces = 4; sc.cycles.caustics_refractive = sc.cycles.caustics_reflective = False
TILT = 13


def glow(loc, to, sx, sy, power, colour):
    l = bpy.data.lights.new("l", "AREA"); l.shape = "RECTANGLE"; l.size = sx; l.size_y = sy; l.energy = power; l.color = colour; o = bpy.data.objects.new("l", l); sc.collection.objects.link(o); o.location = loc
    o.rotation_euler = (Vector(to) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()


glow((-150, 30, 40), (0, 0, 15), 60, 150, 6.6e5, (.80, .93, 1)); glow((150, 40, 60), (0, 0, 15), 60, 150, 8.0e5, (1, .98, .93)); glow((0, 90, 190), (0, 0, 10), 200, 40, 4.8e5, (.86, .95, 1)); glow((-60, -170, 150), (0, 0, 15), 60, 60, 3.6e5, (1, 1, 1))
m = bpy.data.materials.new("water"); m.use_nodes = True; t = m.node_tree; t.nodes.clear(); N = t.nodes.new; L = t.links.new
g = N("ShaderNodeBsdfGlass"); g.inputs["IOR"].default_value = 1.33; g.inputs["Roughness"].default_value = .03; g.inputs["Color"].default_value = (.90, .97, 1, 1)
df = N("ShaderNodeBsdfDiffuse"); df.inputs[0].default_value = (.55, .80, 1, 1); lw = N("ShaderNodeLayerWeight"); lw.inputs[0].default_value = .35; mx = N("ShaderNodeMath"); mx.operation = "MULTIPLY"; L(lw.outputs["Facing"], mx.inputs[0]); vc = N("ShaderNodeVertexColor"); vc.layer_name = "c"; sp = N("ShaderNodeSeparateColor"); L(vc.outputs[0], sp.inputs[0]); L(sp.outputs[0], mx.inputs[1])
x = N("ShaderNodeMixShader"); L(mx.outputs[0], x.inputs[0]); L(g.outputs[0], x.inputs[1]); L(df.outputs[0], x.inputs[2]); tr = N("ShaderNodeBsdfTransparent"); y = N("ShaderNodeMixShader"); L(sp.outputs[1], y.inputs[0]); L(tr.outputs[0], y.inputs[1]); L(x.outputs[0], y.inputs[2]); e = N("ShaderNodeOutputMaterial"); L(y.outputs[0], e.inputs[0]); WATER = m   # colour: red = how milky, green = how much there
BOX = dict(big=(48, 48, 11, 52), small=(28, 28, 7, 24), skim=(38, 30, 8, 20))

PICK = dict(big=(2, 4, 6, 8, 10, 13, 16, 19, 23, 28, 34, 42), small=(2, 3, 5, 7, 10, 13, 17, 25))                          # of the solver's 48 pictures a second
ALL = ["big%d" % i for i in range(12)] + ["small%d" % i for i in range(8)] + ["skim%d" % i for i in range(4)]


def soften(v, f, times):
    """smooths away the solver's grid without thinning the threads"""
    e = np.unique(np.sort(np.concatenate([f[:, [0, 1]], f[:, [1, 2]], f[:, [2, 0]]]), axis=1), axis=0); i, j = np.concatenate([e, e[:, ::-1]]).T; n = np.maximum(np.bincount(i, minlength=len(v)), 1)
    for t in range(2 * times): v = v + (-.53 if t % 2 else .5) * (np.stack([np.bincount(i, v[j, c], len(v)) for c in range(3)], 1) / n[:, None] - v)
    return v


def islands(v, f):
    """which piece of water each point belongs to"""
    l = np.arange(len(v)); e = np.concatenate([f[:, [0, 1]], f[:, [1, 2]], f[:, [2, 0]]]); i, j = e.T
    while True:
        m = l.copy(); q = np.minimum(l[i], l[j]); np.minimum.at(m, l[i], q); np.minimum.at(m, l[j], q); np.minimum.at(m, i, q); np.minimum.at(m, j, q); m = m[m]; m = m[m]
        if (m == l).all(): return l
        l = m


def water(kind, k):
    """picture k of a simulation: points, faces, and how near the wall of its box each point is (0 to 1)"""
    d = np.load(os.path.join(cache, kind, "mesh_%02d.npz" % k)); v = d["v"].astype(float) * 100; f = d["f"].astype(int); size = np.abs(v).max(0)
    edge = np.maximum(np.abs(v[:, 0]) / size[0], np.abs(v[:, 1]) / size[1]); keep = (edge < .955) & (v[:, 2] > -6); f = f[keep[f].all(1)]     # the pool's walls and floor go
    if kind == "big":                                              # and so do the drops that flew against its lid
        l = islands(v, f); top = np.full(len(v), -99.0); np.maximum.at(top, l, v[:, 2]); f = f[((top[l] < 43) | (np.bincount(l, minlength=len(v))[l] > 9000))[f].all(1)]
    v = soften(v, f, 5); return settle(v, k) if kind == "big" else settle(v, k * 1.5, .5), f, np.clip((edge - .84) / .11, 0, 1)


def trim(v, f, side): f = f[(v[f][..., 2] > -2.5).all(1)]; u = np.unique(f); q = np.zeros(len(v), int); q[u] = np.arange(len(u)); return v[u], q[f], side[u]


def shot(name, kind, k): v, f, side = trim(*water(kind, k)); v[:, 2] *= .72 if kind == "small" else 1; show(name, v, f, BOX[kind], side); shoot(out, name, BOX[kind], light=1)


def skim(name):
    """a belly sliding to the right: the breast throws one small splash after the other, forward and out; each stays behind and sinks. The same splash every 8 pictures of the solver, so four frames loop"""
    for age in range(2 + 2 * int(name[-1]), 26, 8):
        v, f, side = trim(*water("small", age)); z = v[:, 2]; up = np.interp(age, [2, 10, 18, 25], [.80, .66, .42, .05])
        lean = np.interp(age, [2, 12, 25], [.75, .45, .1]); v = np.stack([v[:, 0] * .82 + lean * np.clip(z, 0, None) * up + 10 - 1.2 * (age - 2), v[:, 1] * 1.05, z * up], 1); show("%s_%d" % (name, age), v, f, BOX["small"], np.maximum(side, np.interp(age, [17, 26], [0, 1])), (10 - 1.2 * (age - 2)))
    shoot(out, name, BOX["skim"], light=1)


def settle(v, k, scale=1.0):
    """the top of the jet stays in the picture; the box is small, so its slop calms down sooner than it would, and one ring runs out over it"""
    z = v[:, 2]; top = 34 * scale; z = np.where(z > top, top + (z - top) * .55, z) if scale == 1 else z; calm = np.interp(k, [19, 23, 28, 34, 42], [1, .72, .42, .20, .06]); far = np.clip((np.hypot(v[:, 0], v[:, 1]) / scale - 20) / 12, 0, 1); air = np.clip((z - 3) / 4, 0, 1) * (1 - far * np.interp(k, [22, 28], [0, 1])) * np.interp(k, [35, 41], [1, 0]); z = z * (calm + (1 - calm) * air)
    r_ = np.hypot(v[:, 0], v[:, 1] * 1.15); R = scale * (12 + .62 * (k - 14)); a = scale * np.interp(k, [16, 23, 30, 42], [0, .8, .75, .42]); v = v.copy(); v[:, 2] = z + a * np.cos((r_ - R) / (.95 * scale)) * np.exp(-((r_ - R) / (3.6 * scale)) ** 2) * (1 - air); return v


def show(name, v, f, box, side, at=0.0):
    n = np.zeros_like(v); c = np.cross(v[f[:, 1]] - v[f[:, 0]], v[f[:, 2]] - v[f[:, 0]])
    for i in range(3): np.add.at(n, f[:, i], c)
    n /= np.linalg.norm(n, axis=1)[:, None] + 1e-9; step = lambda x, a, b: np.clip((x - a) / (b - a), 0, 1); wild = np.maximum(step(1 - np.abs(n[:, 2]), .03, .22), step(v[:, 2], .6, 2.0)); far = np.hypot((v[:, 0] - at) / (box[0] - 2), v[:, 1] / (box[0] * .75))
    there = (1 - step(far, .50, .88) * (1 - step(v[:, 2], 1.5, 5))) * (1 - side) * np.maximum(.07 + .93 * wild, step(v[:, 2], .6, 2)); col = np.stack([.80 * wild, there, 0 * there], 1) ** (1 / 2.2); put(name, tilt(v, TILT), f, WATER, col=col)


if __name__ == "__main__":
    for n in names or ALL:
        if n[:4] == "skim": skim(n)
        elif "@" in n: kind, k = n.split("@"); shot(n, kind, int(k))
        else: kind = n.rstrip("0123456789"); shot(n, kind, PICK[kind][int(n[len(kind):])])
    done(out, names if names and "@" in names[0] else ALL)
