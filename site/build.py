#!/usr/bin/env python3
"""Builds the site: python3 site/build.py [out dir]. Stdlib only.

src/page.html holds both languages: {{English||Română}}. English goes to /, Romanian to /ro/; `@` is the site's root as seen
from the page. The floor plans of the three homes are drawn here, so a plan and its colours cannot differ from the text."""
import os, re, shutil, sys

HERE = os.path.dirname(os.path.abspath(__file__))
# The colours the app gives the projectors of a room, in number order (core ProjectorColors.WALLS); ceiling and floor are white.
COLOURS = ['#ff00b4', '#00a52d', '#ff5a00', '#00c3ff', '#f0b42d', '#d2ff00']


def plan(rooms, title):
    """rooms: (x, y, w, h, name, walls, things). A wall: (number, colour, x1, y1, x2, y2, lens x, lens y)."""
    W = max(x + w for x, y, w, h, *_ in rooms) + 14; H = max(y + h for x, y, w, h, *_ in rooms) + 34
    s = [f'<svg class="plan" viewBox="-14 -14 {W + 14} {H + 14}" role="img" aria-label="{title}">']
    for x, y, w, h, name, walls, things in rooms:
        s.append(f'<rect class="r" x="{x}" y="{y}" width="{w}" height="{h}"/>')
        for n, c, x1, y1, x2, y2, lx, ly in walls:
            if x1 is None:   # the ceiling: its picture is over the middle of the room
                s.append(f'<rect class="up" x="{x + w / 2 - 34}" y="{y + h / 2 - 20}" width="68" height="38"/>')
            else:
                s.append(f'<path fill="{c}" class="beam" d="M{lx} {ly}L{x1} {y1}L{x2} {y2}z"/><path stroke="{c}" class="lit" d="M{x1} {y1}L{x2} {y2}"/>')
        for n, c, x1, y1, x2, y2, lx, ly in walls:
            s.append(f'<circle cx="{lx}" cy="{ly}" r="8" fill="{c}"/><text x="{lx}" y="{ly + 4}" class="n">{n}</text>')
        for kind, tx, ty, text in things:
            s.append({'bed': f'<rect class="t" x="{tx}" y="{ty}" width="74" height="58"/><path class="t" d="M{tx} {ty + 42}h74"/>',
                      'sofa': f'<path class="t" d="M{tx} {ty}h92v30h-92zM{tx} {ty + 20}h92"/>',
                      'kinect': f'<rect class="k" x="{tx}" y="{ty}" width="24" height="6"/>', 'pad': f'<rect class="k" x="{tx}" y="{ty}" width="14" height="14"/><path class="k" d="M{tx + 7} {ty}v14M{tx} {ty + 7}h14"/>',
                      'box': f'<rect class="k" x="{tx}" y="{ty}" width="9" height="9"/>'}[kind])
            if text: s.append(f'<text class="kt" x="{tx + (30 if kind == "kinect" else 20)}" y="{ty + (8 if kind == "kinect" else 11)}">{text}</text>')
        s.append(f'<text class="rn" x="{x}" y="{y + h + 22}">{name}</text>')
    return ''.join(s) + '</svg>'


def plans():
    c = COLOURS
    bed = (0, 0, 220, 190, '{{Bedroom||Dormitor}}', [(1, c[0], 50, 0, 170, 0, 110, 128)], [('bed', 73, 126, '')])
    three = (0, 0, 280, 220, '{{Living room||Living}}', [(1, c[0], 0, 52, 0, 160, 120, 106), (2, c[1], 76, 0, 204, 0, 140, 126), (3, c[2], 280, 52, 280, 160, 160, 106)],
             [('kinect', 128, 7, 'Kinect'), ('sofa', 94, 172, '')])
    five = (0, 0, 300, 230, '{{Living room||Living}}', [(1, c[0], 0, 62, 0, 172, 122, 117), (2, c[1], 34, 0, 148, 0, 91, 112), (3, c[2], 152, 0, 266, 0, 209, 112), (4, c[3], 300, 62, 300, 172, 178, 117),
                                                    (5, c[4], 92, 230, 208, 230, 150, 124)],
            [('kinect', 138, 7, 'Kinect'), ('pad', 140, 160, 'SMC-PAD')] + [('box', x, y, '') for x, y in ((8, 8), (283, 8), (120, 8), (8, 213), (283, 213), (270, 24))])
    play = (324, 60, 150, 170, '{{Playroom||Camera de joacă}}', [(6, c[0], 354, 60, 444, 60, 399, 176), (7, '#fff', None, None, None, None, 399, 204)], [])
    return {'<!--PLAN1-->': plan([bed], '{{Plan: a bedroom, one projector aimed at the wall across the bed||Plan: un dormitor, un proiector îndreptat spre peretele din fața patului}}'),
            '<!--PLAN2-->': plan([three], '{{Plan: a living room with projectors aimed left, front and right||Plan: un living cu proiectoare îndreptate spre stânga, față și dreapta}}'),
            '<!--PLAN3-->': plan([five, play], '{{Plan: five projectors, a Kinect, a pad and six speakers in the living room; a wall and the ceiling in the playroom||Plan: cinci proiectoare, un Kinect, un pad și șase boxe în living; un perete și tavanul în camera de joacă}}')}


def build(out):
    read = lambda n: open(os.path.join(HERE, 'src', n), encoding='utf-8').read()
    page = read('page.html').replace('<!--HERO-->', read('hero.html'))
    for k, v in plans().items(): page = page.replace(k, v)
    shutil.rmtree(out, ignore_errors=True)
    for lang, where, root in ((1, '', '.'), (2, 'ro', '..')):
        text = re.sub(r'\{\{(.*?)\|\|(.*?)\}\}', lambda m: m[lang], page, flags=re.S)
        if '{{' in text or '||' in text: raise SystemExit('a {{English||Română}} pair is not closed: ' + re.search(r'.{0,40}(\{\{|\|\|).{0,40}', text)[0])
        text = re.sub(r'"@/', f'"{root}/', text)
        os.makedirs(os.path.join(out, where), exist_ok=True)
        open(os.path.join(out, where, 'index.html'), 'w', encoding='utf-8').write(text)
    for f in ('style.css', 'page.js', 'icon.svg'): shutil.copy(os.path.join(HERE, 'src', f), out)
    for d in ('img', 'fonts', 'film'): shutil.copytree(os.path.join(HERE, d), os.path.join(out, d))
    open(os.path.join(out, '.nojekyll'), 'w').close()


if __name__ == '__main__':
    out = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, 'dist')); build(out); print(out)
