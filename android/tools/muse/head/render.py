"""Renders the looks for the owner to choose from.

python -I render.py <work dir> <out dir> [looks, e.g. ACE] [--film]
"""
import os
import subprocess
import sys
import numpy as np
from matplotlib import font_manager
from PIL import Image, ImageDraw, ImageFont
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from headkit import H, W, Head, Ink, State, smooth
from variants import ALL, Kit, small

FONT = font_manager.findfont('DejaVu Sans')
VIEWS = [('front', State()), ('three-quarter', State(-38)), ('profile', State(-88)), ('top', State(top=True))]
FACES = [('neutral', {}), ('blink', dict(blink=1)), ('brows up', dict(brows=1)), ('jaw clenched', dict(clench=1)), ('looking left', dict(gaze=-1))]


def text(im, x, y, t, size=28, fill=(255, 255, 255)):
    ImageDraw.Draw(im).text((x, y), t, font=ImageFont.truetype(FONT, size), fill=fill, anchor='mm')


def lit(a):
    return (a.max(2) > 60).mean()


def film(h, v, path, secs=7.5, fps=30):
    p = subprocess.Popen(['ffmpeg', '-y', '-loglevel', 'error', '-vaapi_device', '/dev/dri/renderD128', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', str(fps), '-i', '-',
                          '-vf', 'format=nv12,hwupload', '-c:v', 'h264_vaapi', '-qp', '18', '-movflags', '+faststart', path], stdin=subprocess.PIPE)
    n = int(secs * fps)
    for i in range(n):
        t = i / fps
        env = smooth(0, .6, t) * smooth(0, .6, secs - t)
        # left, right, back; then a nod; one blink in between
        yaw = 48 * np.sin(2 * np.pi * np.clip(t - .3, 0, 4.2) / 4.2) * env
        pitch = 15 * np.sin(2 * np.pi * np.clip(t - 4.7, 0, 2.2) / 2.2)
        blink = np.exp(-((t - 2.45) / .085) ** 2)
        im = Ink()
        h.pose(State(-yaw, pitch, 0, blink=blink if blink > .02 else 0), 270, W / 2, 335)
        v.draw(im)
        p.stdin.write(im.image().tobytes())
    p.stdin.close(); p.wait()


def main():
    work, out = sys.argv[1:3]
    looks = next((a for a in sys.argv[3:] if not a.startswith('-')), ''.join(ALL))
    h = Head(work); k = Kit(h)
    rows = []
    for n in looks:
        v = ALL[n](k)
        im = Ink(); most = 0
        for i, (_, st) in enumerate(VIEWS):
            h.pose(st, 165, 165 + 316 * i + (12 if i == 2 else 0), 340); v.draw(im)
        a = im.image(); Image.fromarray(a).save(f'{out}/{n}-views.png')
        for name, st in VIEWS:
            im = Ink(); h.pose(st, 300, W / 2, 360 if st.top else 345); v.draw(im)
            Image.fromarray(im.image()).save(f'{out}/{n}-{name}.png')
        im = Ink(); h.pose(State(), 200, 400, 330); v.draw(im)
        print(n, v.name, 'one head at 400 px: lines', im.lines, 'points', im.points, 'lit %.1f %%' % (100 * lit(im.image())))
        im = Ink(); k.side = .77
        for i, (_, st) in enumerate(FACES):
            h.pose(State(**st), 158, 128 + 256 * i, 330); v.draw(im)
        k.side = .93
        a = Image.fromarray(im.image())
        for i, (t, _) in enumerate(FACES):
            text(a, 128 + 256 * i, 650, t)
        a.save(f'{out}/{n}-face.png')
        im = Ink(1920, 460)
        for i, (_, st) in enumerate(VIEWS):
            h.pose(st, 180, 420 + 410 * i, 222 if st.top else 206, 1920, 460); v.draw(im)
        a = Image.fromarray(im.image())
        text(a, 100, 180, n, 110); text(a, 100, 275, v.name, 28 if len(v.name) < 11 else 24)
        rows.append(a)
        if '--film' in sys.argv:
            film(h, v, f'{out}/{n}.mp4')
    im = Ink()
    ss = [s for _, s in VIEWS] + [State(**f) for _, f in FACES[1:]]
    for i, st in enumerate(ss):
        im.zoom = 1 / 3
        h.pose(st, 108, 300 + 462 * i, 390, 3840, 720); small(k, im)
    a = im.image()
    big = Image.fromarray(a[80:200, 40:680]).resize((1280, 240), Image.NEAREST)
    b = Image.fromarray(a); b.paste(big, (0, 250)); b.paste(Image.fromarray(a[80:200, 660:1280]).resize((1240, 240), Image.NEAREST), (0, 480))
    b.save(f'{out}/small.png')
    if len(rows) > 1:
        c = Image.new('RGB', (1920, 60 + 470 * len(rows)))
        for i, t in enumerate(('front', 'three-quarter', 'profile', 'from above')):
            text(c, 420 + 410 * i, 34, t)
        for i, a in enumerate(rows):
            c.paste(a, (0, 60 + 470 * i))
        c.save(f'{out}/contact.png')


if __name__ == '__main__':
    main()
