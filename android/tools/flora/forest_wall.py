"""What each wall shows of the Forest by day (plan flora-jungle v4, J15), rendered on the host GPU with
the wall's own shaders (scenes ForestDayDraw.kt) and its window math (core ForestDay.kt, ported here).

    python3 -I forest_wall.py <dir with forest_pano.webp, forest_sway.webp> <out prefix> [--walls 3] [--hero 0]
                              [--w 1280 --h 720] [--t 12.0] [--wind 1]

Writes <out prefix>_w<i>.png for every wall and <out prefix>_room.jpg (the walls side by side).
Needs moderngl (EGL), numpy, pillow: the glvenv on DATA.
"""
import argparse, math, os, re
import numpy as np
from PIL import Image
import moderngl

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "../../scenes/src/main/java/io/github/bogdanr/polyorama/agent/scene/flora/ForestDayDraw.kt")
CORE = os.path.join(HERE, "../../core/src/main/kotlin/io/github/bogdanr/polyorama/core/flora/ForestDay.kt")

kt = open(SRC).read()
core = open(CORE).read()


def raw(name):
    m = re.search(r'const val %s = """(.*?)"""' % name, kt, re.S)
    return m.group(1).replace("$PROJ", raw("PROJ") if name != "PROJ" else "")


def kconst(name, text=core):
    return float(re.search(r"const val %s = (-?[0-9.]+)f" % name, text).group(1))


FOV, PITCH, OFF = kconst("FOV_DEG"), kconst("PITCH_DEG"), kconst("SUN_OFFSET_DEG")
LAT0, LAT1, MARGIN = kconst("PANO_LAT0"), kconst("PANO_LAT1"), kconst("MARGIN_DEG")
SWAY_DEG = kconst("SWAY_DEG", kt)
WIND = [0.35, 1.0, 1.9]


def wrap(d):
    return d - 360 * math.floor((d + 180) / 360)


class Cam:
    def __init__(self, view, w, h):
        y, p = math.radians(view), math.radians(PITCH)
        self.view = view
        self.right = np.array([math.cos(y), 0, -math.sin(y)])
        self.fwd = np.array([math.sin(y) * math.cos(p), math.sin(p), math.cos(y) * math.cos(p)])
        self.up = np.array([-math.sin(y) * math.sin(p), math.cos(p), -math.cos(y) * math.sin(p)])
        self.tx = math.tan(math.radians(FOV / 2)); self.ty = self.tx * h / w

    def ray(self, px, py):
        return self.fwd + self.right * (px * 2 - 1) * self.tx + self.up * (py * 2 - 1) * self.ty


def window(cam, sun):
    c = wrap(cam.view - sun)
    lo = hi = elo = ehi = None
    for i in range(49):
        f = i / 48
        for (px, py) in ((f, 0), (f, 1), (0, f), (1, f)):
            d = cam.ray(px, py)
            lon = c + wrap(math.degrees(math.atan2(d[0], d[2])) - cam.view)
            el = math.degrees(math.atan2(d[1], math.hypot(d[0], d[2])))
            lo = lon if lo is None else min(lo, lon); hi = lon if hi is None else max(hi, lon)
            elo = el if elo is None else min(elo, el); ehi = el if ehi is None else max(ehi, el)
    return (lo - MARGIN, hi + MARGIN, max(LAT0, elo - MARGIN), min(LAT1, ehi + MARGIN), c)


def region(img, win):
    """The window's pixels (wrapping round the seam), as the wall's BitmapRegionDecoder does."""
    pw, ph = img.size
    x0 = math.floor((0.5 + win[0] / 360) * pw); x1 = math.ceil((0.5 + win[1] / 360) * pw)
    k = ph / (LAT1 - LAT0)
    y0 = max(0, math.floor((LAT1 - win[3]) * k)); y1 = min(ph, math.ceil((LAT1 - win[2]) * k))
    a = np.asarray(img.convert("RGB"))
    cols = np.arange(x0, x1) % pw
    return a[y0:y1][:, cols]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pack"); ap.add_argument("out")
    ap.add_argument("--walls", type=int, default=3); ap.add_argument("--hero", type=int, default=0)
    ap.add_argument("--w", type=int, default=1280); ap.add_argument("--h", type=int, default=720)
    ap.add_argument("--t", type=float, default=12.0); ap.add_argument("--wind", type=int, default=1)
    a = ap.parse_args()
    pano = Image.open(os.path.join(a.pack, "forest_pano.webp"))
    sway = Image.open(os.path.join(a.pack, "forest_sway.webp"))
    ctx = moderngl.create_standalone_context(backend="egl")
    vprog = ctx.program(vertex_shader=raw("QUAD_VS"), fragment_shader=raw("VIEW_FS"))
    dprog = ctx.program(vertex_shader=raw("DUST_VS"), fragment_shader=raw("DUST_FS"))
    vao = ctx.vertex_array(vprog, [])
    dvao = ctx.vertex_array(dprog, [])
    fbo = ctx.simple_framebuffer((a.w, a.h))
    sun = 360 * a.hero / a.walls + OFF
    shots = []
    for wi in range(a.walls):
        view = 360 * wi / a.walls
        cam = Cam(view, a.w, a.h)
        win = window(cam, sun)
        px = region(pano, win)
        sx = region(sway, win)
        tp = ctx.texture((px.shape[1], px.shape[0]), 3, np.ascontiguousarray(px).tobytes()); tp.build_mipmaps()
        tp.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR); tp.repeat_x = tp.repeat_y = False
        ts = ctx.texture((sx.shape[1], sx.shape[0]), 3, np.ascontiguousarray(sx).tobytes())
        ts.repeat_x = ts.repeat_y = False
        fbo.use(); fbo.clear(0, 0, 0, 1)
        for p in (vprog, dprog):
            def u(n, v):
                if n in p:
                    p[n].value = v
            u("u_fwd", tuple(cam.fwd)); u("u_right", tuple(cam.right)); u("u_up", tuple(cam.up))
            u("u_tan", (cam.tx, cam.ty)); u("u_view", view); u("u_c", win[4]); u("u_win", win[:4])
            u("u_res", (a.w, a.h)); u("u_t", a.t); u("u_wind", WIND[a.wind]); u("u_fade", 1.0)
            u("u_amp", SWAY_DEG * WIND[a.wind]); u("u_hasSway", 1.0); u("u_px", a.h / 720)
            u("u_pano", 0); u("u_sway", 1)
        tp.use(0); ts.use(1)
        # The wall draws rows bottom-up (GL); the decoded bitmap's first row is the top: flip as GLUtils does.
        vao.render(moderngl.TRIANGLE_STRIP, vertices=4)
        ctx.enable(moderngl.BLEND); ctx.blend_func = (moderngl.ONE, moderngl.ONE)
        ctx.enable(moderngl.PROGRAM_POINT_SIZE)
        dvao.render(moderngl.POINTS, vertices=220)
        ctx.disable(moderngl.BLEND)
        im = Image.frombytes("RGB", (a.w, a.h), fbo.read(components=3)).transpose(Image.FLIP_TOP_BOTTOM)
        im.save("%s_w%d.png" % (a.out, wi))
        shots.append(im)
        print("wall %d view %.0f: window lon %.1f..%.1f lat %.1f..%.1f (%dx%d px)" % (wi, view, win[0], win[1], win[2], win[3], px.shape[1], px.shape[0]))
        tp.release(); ts.release()
    sw = a.w // 2
    room = Image.new("RGB", (sw * len(shots) + 8 * (len(shots) - 1), a.h // 2))
    for i, s in enumerate(shots):
        room.paste(s.resize((sw, a.h // 2)), (i * (sw + 8), 0))
    room.save("%s_room.jpg" % a.out, quality=90)


if __name__ == "__main__":
    main()
