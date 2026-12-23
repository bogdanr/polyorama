#!/usr/bin/env python3
"""The songs a wall starts from (VMS-1): six kinds of music, each in eight parts, on
the kits of tools/sampler/starters.py.

    songs.py build                        compiles the render bench (needs `hy300-build :core:testClasses` first)
    songs.py write [song ...]             writes $HY300_SONGS_DIR/<song>.json
    songs.py render [song ...]            ... renders the song's own arrangement and the three machines alone, and says how they lie
    songs.py push <wall address> [song ...]   imports them on a wall, from place 17 on, locked (a song that is there already is replaced)

A song has four chords, a bar each, and everything in it follows them: the chord pads, the tune (one note of the kit,
struck higher and lower), and the bass, which is written once and moved in each bar ("roots"). So any part can follow any other, on any machine. The
parts grow: 1 intro, 2 groove, 3 build, 4 drop, 5 break, 6 build, 7 everything, 8 outro.
"""
import json, os, subprocess, sys, urllib.request, urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__)); TOP = os.path.dirname(os.path.dirname(HERE))
W = os.environ.get("HY300_SONGS_DIR", "/mnt/nvme0n1p6/hy300/tmp/songs"); os.makedirs(W, exist_ok=True)
KITS = os.path.join(os.environ.get("HY300_SAMPLER_DIR", "/mnt/nvme0n1p6/hy300/sampler"), "candidates")
IDS = {k: 1701 + i for i, k in enumerate(("aurora", "metro", "vinyl", "neon", "pulsar", "kalimba"))}      # a song has the same id on every wall, so two walls that meet do not have it twice
FIRST = 0                                                   # Songs' first page, where a wall opens

LEVELS = {".": 0, "o": 45, "-": 75, "x": 100, "X": 127}
def row(t):
    t = t.replace(" ", ""); assert len(t) == 16, t
    return [LEVELS[c] for c in t] if set(t) & set("o-") else t
def drums(**v): a = v.pop("accent", "................"); return {**{k: row(t) for k, t in v.items()}, "accent": a.replace(" ", "")}
def words(t): t = t.split(); assert len(t) == 16, (len(t), t); return " ".join(t)
def bass(t, **motions): return {"steps": words(t), **({"motions": {k: {"on": True, "shift": 0, "points": p} for k, p in motions.items()}} if motions else {})}
def pads(d): return {str((3 - (p - 1) // 4) * 4 + (p - 1) % 4): words(t) for p, t in d.items()}
def rise(a, b, back=0.0):
    """A handle that goes from [a] to [b] over the bar, and [back] down again in its last part."""
    return [round(a + (b - a) * (i / 63 if not back else min(1, i / (63 * (1 - back))) if i <= 63 * (1 - back) else (63 - i) / (63 * back)), 4) for i in range(64)]
def four(rhythm, order=(1, 2, 3, 4)):
    """A chord a bar, over four bars, all in one [rhythm]."""
    return {p: " ".join(w if w == "." else w + "b%d/4" % (i + 1) for w in rhythm.split()) for i, p in enumerate(order)}
def two(rhythm, order): return {p: " ".join(w if w == "." else w + "b%d/2" % (i + 1) for w in rhythm.split()) for i, p in enumerate(order)}
def voice(tune, decay, tone, level): return dict(tune=tune, decay=decay, tone=tone, level=level)
def mix(d, b, s): return {k: dict(volume=v, where=0.5, width=w) for k, (v, w) in (("drums", d), ("bass", b), ("sampler", s))}

# a song's eight parts, each grown from the one before: 1 intro, 2 groove, 3 build, 4 drop, 5 break, 6 build, 7 the big one, 8 outro
ARR = "4:1,1,1 8:2,2,2 4:3,3,3 8:4,4,4 8:5,5,5 4:6,6,6 8:7,7,7 4:8,8,8"
ONE, HALF = "xb1/4 . . . . . . . . . . . . . . .", "Xb1/2 . . . . . . . . . . . . . . ."            # once in four bars, once in two
SUNG = ONE.replace("x", "X")                                                                # a word is in front of everything
SAID, LAST = ". . . . . . . . . . . . Xb2/4 . . .", ". . . . . . . . . . . . Xb4/4 . . ."      # one said before the third bar, before the first
BACK, OFFS = ". . . . x . . . . . . . x . . .", ". . x . . . x . . . x . . . x ."              # the kit's own drums over the machine's
ROLL, TOMS = "o . . . o . . ob2/2 o . ob2/2 . x xb4/4 xb2/2 xr2b4/4", ". . . . . . . . . . . . x+5b4/4 x+3b4/4 xb4/4 x-5b4/4"
# the tunes: one note, A, struck higher and lower; the ends of the two bars are different, so the second answers the first
AURORA = "x+7 . . x+7 . . x+10 . x+7 . x+5 . x+3b1/2 xb2/2 x+5b1/2 x+2b2/2"
METRO = "x x . x+12 . x x+3 . x . x+10 . x+7 x+7b2/2 x+3 x-2b2/2"
VINYL = ". . x+3 . x+5 . x+7 . . x+5 . . x+3b1/2 . xb2/2 ."
NEON = "x+12 . x+12 x+10 . x+7 . . x+5 . x+7 . x+3b1/2 x+2b2/2 x+5b1/2 ."
PULSAR = "x+7b1/2 . x+5b2/2 x+10b1/2 . x+7b2/2 x+12b1/2 . x+3b2/2 . x+7b1/2 . x+2b2/2 . xb2/2 ."
KALIMBA = "x+3 . x+7 . x+10 . x+7 x+3 . x+5 . x+7b1/2 . x+5 . x+2b2/2"
FLOOR, OFF = "x...x...x...x...", "..x...x...x...x."

SONGS = {
 "aurora": dict(name="Aurora", colour=1, tempo=124, swing=54, pump=60, space=39, roots=[0, 2, -1, -2],
    voices=dict(kick=voice(53, 300, 2.8, 1.2), snare=voice(190, 120, 0.75, 0.55), hat=voice(1.1, 38, 8500, 0.55), open_hat=voice(1.0, 170, 8000, 0.55),
                low_tom=voice(82, 260, 0.8, 0.6), high_tom=voice(146, 180, 0.8, 0.5), clap=voice(0, 330, 0, 1.0), perc=voice(0, 160, 1, 0.35)),
    sound=dict(wave=0.55, sub=0.85, octave=0, glide=40, attack=3, decay=190, sustain=0.4, release=80, cutoff=330, resonance=1.6, env_amount=2.6, drive=0.3),
    drums=[drums(kick=FLOOR, hat="..o...o...o...o."),
           drums(kick=FLOOR, clap="....x.......x...", hat="o.-oo.-oo.-oo.-o", open_hat=OFF),
           drums(kick="x...x...x.......", clap="....x.......x...", hat="oo-ooo-ooo-ooo-o"),
           drums(kick=FLOOR, clap="....x.......x..o", snare="....-.......-...", hat="-o-o-o-o-o-o-o-o", open_hat=OFF, accent=FLOOR),
           drums(hat="..o...o...o...o.", perc="...o..o....o..o."),
           drums(kick="x...x...x.......", clap="x...x...x...x...", hat="..-...-...-...-."),
           drums(kick=FLOOR, clap="....x.......x..-", snare="....x.......x...", hat="-o-o-o-o-o-o-o-o", open_hat=OFF, low_tom="..............-.", high_tom="...........o.-..", perc="..x..x..x..x..x.", accent=FLOOR),
           drums(kick=FLOOR, clap="....x.......x...", hat="..o...o...o...o.")],
    bass=[bass("33 -33 -33 -33 . . . . . . . . . . . ."),
          bass("33! . . 33 . . 45 . . 33 . . 45 . 40 ."),
          bass("33! . . 33 . . 45 . . 33 . . 45 . 40 .", cutoff=rise(0.16, 0.5)),
          bass("33! . 45 33 . 33 45 . 33 . 45! 33 . 40 45 43"),
          bass("33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 . . . ."),
          bass("33 33 33 33 33 33 33 33 33 33 33 33 . . . .", cutoff=rise(0.12, 0.62)),
          bass("33! . 45 33 . 33 45! . 33 . 45! 33 45 40 45! 43"),
          bass("33! . . 33 . . 45 . . 33 . . 45 . . .")],
    pads=[pads({**four("o . . o . . o . . . o . . o . ."), 15: SUNG}),
          pads({**four("x . . x . . x . . . x . . x . ."), 7: ". . o . . o . . . . o . . o . o", 14: SAID}),
          pads({**four("x . . x . . x . . . x . . x . ."), 5: AURORA.replace("x", "o"), 13: SUNG, 16: LAST}),
          pads({**four("x . . x . . x . . . x . . x . ."), 5: AURORA, 3: BACK, 6: OFFS, 8: ONE, 13: SUNG, 14: ". . . . . . . . Xb2/4 . . . . . . ."}),
          pads({**four("x . . . . . . . . . . . . . . ."), 5: AURORA.replace("x", "o"), 15: SUNG}),
          pads({**four("x . . . x . . . x . . . x . . ."), 2: ROLL, 15: SUNG, 7: "o . . o . . o . . . o . . o . o", 16: LAST}),
          pads({**four("X . . x . . x . . . X . . x . ."), 5: AURORA.replace("x", "X"), 2: BACK, 3: BACK, 6: OFFS, 7: ". . o . . x . . o . x . . o . x", 8: ONE, 13: HALF, 14: ". . . . . . . . Xb2/4 . . . . . . .", 16: LAST}),
          pads({**four("o . . o . . o . . . o . . o . ."), 7: ". . o . . o . . . . o . . o . o", 15: SUNG})],
    mix=mix((0.96, 0.55), (0.85, 0.1), (1.0, 1.0))),

 "metro": dict(name="Metro", colour=4, tempo=130, swing=50, pump=55, space=40, roots=[0, 0, -2, -1],
    voices=dict(kick=voice(47, 340, 3.2, 1.25), snare=voice(170, 90, 0.85, 0.45), hat=voice(1.6, 30, 9500, 0.55), open_hat=voice(1.4, 140, 8500, 0.6),
                low_tom=voice(62, 420, 1.4, 0.65), high_tom=voice(110, 240, 1.2, 0.45), clap=voice(-2, 260, 0, 0.8), perc=voice(5, 90, 2, 0.35)),
    sound=dict(wave=0.8, sub=0.9, octave=0, glide=30, attack=3, decay=110, sustain=0.25, release=50, cutoff=230, resonance=2.8, env_amount=2.2, drive=0.5),
    drums=[drums(kick=FLOOR, hat="..o...o...o...o."),
           drums(kick=FLOOR, hat="oo-ooo-ooo-ooo-o", open_hat=OFF),
           drums(kick="x...x...x.......", hat="oo-ooo-ooo-ooo-o", clap="....x.......x...", snare="..o...o...o.o.oo"),
           drums(kick=FLOOR, hat="-o-o-o-o-o-o-o-o", open_hat=OFF, clap="....x.......x...", perc=".o.o..o..o.o..o.", accent=FLOOR),
           drums(hat="..o...o...o...o.", low_tom="...o......o....."),
           drums(kick="x...x...x.......", clap="....x.......x...", hat="o.o.o.o.o.o.o.o."),
           drums(kick=FLOOR, hat="-o-o-o-o-o-o-o-o", open_hat="..X...X...X...X.", clap="....x..o....x...", low_tom="...-..-....-..-.", perc=".x.x..x..x.x..x.", accent=FLOOR),
           drums(kick=FLOOR, hat="..o...o...o...o.", perc=".o.o..o..o.o..o.")],
    bass=[bass("33 -33 -33 -33 . . . . . . . . . . . ."),
          bass(". . 33 33 . . 33 33 . . 33 33 . . 33 33"),
          bass(". . 33 33 . . 33 33 . . 33 33 . . 33 33", cutoff=rise(0.18, 0.5)),
          bass(". 33 33! 33 . 33 45 33 . 33 33! 33 . 33 45 40"),
          bass("33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33", cutoff=rise(0.10, 0.34, 0.5)),
          bass("33 33 33 33 33 33 33 33 33 33 33 33 . . . .", cutoff=rise(0.14, 0.72)),
          bass(". 33 33! 45 . 33 45! 33 . 33 33! 45 . 40 45! 43", cutoff=rise(0.26, 0.5, 0.5)),
          bass(". . 33 33 . . 33 33 . . 33 33 . . 33 33")],
    pads=[pads({7: "o . . o . . o . . o . . o . o .", 16: SUNG}),
          pads({**four(". . . x . . o . . . . . . . . ."), 7: "o . . o . . o . . o . . o . o .", 13: SAID}),
          pads({**four(". . . x . . x . . . . x . . x ."), 5: METRO.replace("x", "o"), 14: SUNG}),
          pads({**four(". . . X . . x . . . . . . . . ."), 5: METRO, 3: BACK, 6: OFFS, 8: ONE, 13: SUNG, 16: ". . . . . . . . . . . . Xb4/4 . Xb4/4 ."}),
          pads({**four("x . . . . . x . . . . . . . . ."), 8: ONE, 13: SUNG, 14: "Xb3/4 . . . . . . . . . . . . . . ."}),
          pads({**four(". . . x . . x . . . . x . . x ."), 5: METRO, 2: ROLL, 14: SUNG}),
          pads({**four(". . . X . . x . . . . . . x . ."), 5: METRO.replace("x", "X"), 2: BACK, 3: BACK, 6: OFFS, 7: "o . . o . . o . . o . . o . o .", 8: ONE, 14: SUNG, 13: "Xb3/4 . . . . . . . . . . . . . . .", 16: ". . . . . . . . . . . . Xb4/4 . Xb4/4 ."}),
          pads({**four(". . . o . . o . . . . . . . . ."), 7: "o . . o . . o . . o . . o . o .", 16: SUNG})],
    mix=mix((0.96, 0.5), (0.8, 0.05), (1.0, 1.0))),

 "vinyl": dict(name="Vinyl", colour=2, tempo=106, swing=58, pump=25, space=32, roots=[3, 4, 0, 2],
    voices=dict(kick=voice(54, 260, 1.8, 1.2), snare=voice(196, 160, 0.65, 1.05), hat=voice(1.0, 40, 7200, 0.42), open_hat=voice(1.0, 210, 6500, 0.38),
                low_tom=voice(80, 280, 0.8, 0.6), high_tom=voice(140, 200, 0.8, 0.5), clap=voice(-3, 260, 0, 0.55), perc=voice(2, 90, 1, 0.35)),
    sound=dict(wave=0.25, sub=1.0, octave=0, glide=60, attack=4, decay=380, sustain=0.55, release=110, cutoff=330, resonance=1.1, env_amount=1.6, drive=0.25),
    drums=[drums(hat="x.-.x.-.x.-.x.-."),
           drums(kick="x......-..x.....", snare="....x.......x...", hat="x.-.x.-ox.-.x.-."),
           drums(kick="x......-..x.....", snare="....x.......x.oo", hat="x.-.x.-ox.-.x.-.", clap="....x.......x..."),
           drums(kick="x..-...-..x..-..", snare="....x..o.o..x..o", hat="x.-ox.-ox.-ox.-o", clap="....x.......x...", accent="x...........x..."),
           drums(hat="..-...-...-...-.", snare="....o.......o..."),
           drums(kick="x...x...x.......", snare="....x...o.o.x-x-", hat="x.-.x.-.x.-.x.-."),
           drums(kick="x..-...x..x..-..", snare="....X..o.o..X..o", hat="x.-ox.-ox.-ox.--", open_hat="..............x.", clap="....x.......x...", perc="..x...x...x...x.", accent="x...........x..."),
           drums(kick="x.........x.....", snare="....x.......x...", hat="x.-.x.-.x.-.x.-.")],
    bass=[bass("33 -33 -33 -33 . . . . . . . . . . . ."),
          bass("33! -33 . . . . . 33 . . 33! . . . 40 45"),
          bass("33! -33 . . . . . 33 . . 33! . . . 40 45"),
          bass("33! -33 . 33 . . 45 -45 . 33 33! . . 40 43 45"),
          bass("33 -33 -33 -33 -33 -33 -33 -33 . . . . . . . ."),
          bass("33! . . . 33 . . . 33 . 33 . 33 33 40 45"),
          bass("33! -33 . 33 . 33 45! -43 . 33 33! . 45 40 43 45"),
          bass("33! -33 . . . . . 33 . . 33! . . . . .")],
    pads=[pads({**four("o . . . . . . . . . . . . . . ."), 7: ". . . . . . . . . . . . . . x+2b4/4 xb4/4", 16: SUNG}),
          pads({**four("x . . . . . . . . . o . . . . ."), 3: BACK, 13: SAID}),
          pads({**four("x . . . . . . o . . x . . . . ."), 5: VINYL.replace("x", "o"), 3: BACK, 14: SUNG}),
          pads({**four("X . . . . . . x . . x . . . . ."), 5: VINYL, 2: BACK, 8: ONE, 13: SUNG, 7: ". . . . . . . . . . . . . . xb2/2 x+3b2/2", 14: ". . . . . . . . . . . . Xb2/4 . . ."}),
          pads({**four("x . . . . . . . . . o . . . . ."), 5: VINYL.replace("x", "o"), 15: SUNG, 16: ". . . . . . . . Xb3/4 . . . . . . ."}),
          pads({**four("x . . . x . . . x . . . x . . ."), 3: BACK, 5: VINYL.replace("x", "o"), 14: SUNG, 16: ". . . . . . . . Xb3/4 . . . . . . .", 7: ". . . . . . . . . . . . xb4/4 x+3b4/4 x-2b4/4 x+5b4/4"}),
          pads({**four("X . . . . . . x . . x . . . . ."), 5: VINYL.replace("x", "X"), 2: BACK, 3: BACK, 6: OFFS, 8: ONE, 13: SUNG, 7: ". . . . . . . . . . . . . . xb2/2 x+3b2/2", 14: "Xb3/4 . . . . . . . . . . . . . . ."}),
          pads({**four("x . . . . . . . . . o . . . . ."), 3: BACK, 13: SUNG})],
    mix=mix((1.0, 0.45), (0.72, 0.05), (0.92, 0.95))),

 "neon": dict(name="Neon", colour=5, tempo=122, swing=52, pump=50, space=42, roots=[0, -3, -1, -2],
    voices=dict(kick=voice(54, 270, 2.5, 1.2), snare=voice(178, 200, 0.7, 0.75), hat=voice(1.1, 34, 8500, 0.5), open_hat=voice(1.0, 200, 7800, 0.5),
                low_tom=voice(84, 420, 1.6, 0.8), high_tom=voice(142, 340, 1.6, 0.7), clap=voice(0, 330, 0, 0.75), perc=voice(0, 200, 0, 0.25)),
    sound=dict(wave=0.85, sub=0.75, octave=0, glide=45, attack=3, decay=150, sustain=0.35, release=60, cutoff=420, resonance=2.4, env_amount=2.9, drive=0.42),
    drums=[drums(kick=FLOOR, hat="..o...o...o...o."),
           drums(kick=FLOOR, clap="....x.......x...", hat="xo-oxo-oxo-oxo-o"),
           drums(kick="x...x...x.......", clap="....x.......x...", hat="xo-oxo-oxo-oxo-o"),
           drums(kick=FLOOR, clap="....x.......x...", snare="....x.......x...", hat="xo-oxo-oxo-oxo-o", open_hat=OFF, accent=FLOOR),
           drums(hat="x...x...x...x...", clap="....o.......o..."),
           drums(kick="x...x...x.......", clap="....x.......x...", hat="x.x.x.x.x.x.x.x."),
           drums(kick="x...x...x...x..-", clap="....x.......x...", snare="....x.......x...", hat="xo-oxo-oxo-oxo-o", open_hat=OFF, high_tom=".............-..", low_tom="..............-x", accent=FLOOR),
           drums(kick=FLOOR, clap="....x.......x...", hat="..o...o...o...o.")],
    bass=[bass("33 -33 -33 -33 . . . . . . . . . . . ."),
          bass("33! . 33 . 45 . 33 . . 33 . 45 . 33 43 45"),
          bass("33! . 33 . 45 . 33 . . 33 . 45 . 33 43 45", cutoff=rise(0.2, 0.55)),
          bass("33! 33 45 33 . 33 45! 33 33! . 45 33 . 40 43 45"),
          bass("33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 . . . ."),
          bass("33 33 33 33 33 33 33 33 33 33 33 33 . . . .", cutoff=rise(0.16, 0.7)),
          bass("33! 33 45! 33 -45 33 45! 33 33! 33 45! 33 -45 40 43! 45"),
          bass("33! . 33 . 45 . 33 . . 33 . 45 . . . .")],
    pads=[pads({5: NEON.replace("x", "o"), 16: SUNG}),
          pads({**four("x . . x . . x . . . . . . . . ."), 7: OFFS, 14: SAID}),
          pads({**four("x . . x . . x . . . x . . . x ."), 5: NEON.replace("x", "o"), 13: SUNG, 7: OFFS}),
          pads({**four("X . . x . . x . . . . . . . . ."), 5: NEON, 2: BACK, 3: BACK, 6: TOMS, 8: ONE, 13: SUNG, 15: LAST}),
          pads({**four("x . . . . . . . . . . . . . . ."), 5: NEON.replace("x", "o"), 14: SUNG, 16: ". . . . . . . . Xb3/4 . . . . . . ."}),
          pads({**four("x . x . x . x . x . x . x . x ."), 2: ROLL, 14: SUNG, 7: OFFS, 15: LAST}),
          pads({**four("X . . x . . x . . . x . . . x ."), 5: NEON.replace("x", "X"), 2: BACK, 3: BACK, 6: TOMS, 7: OFFS, 8: ONE, 13: SUNG, 15: LAST, 14: "Xb3/4 . . . . . . . . . . . . . . ."}),
          pads({**four("o . . o . . o . . . . . . . . ."), 7: OFFS, 14: SUNG})],
    mix=mix((0.95, 0.55), (0.8, 0.1), (1.0, 1.0))),

 "pulsar": dict(name="Pulsar", colour=0, tempo=174, swing=51, pump=30, space=55, roots=[-2, 2, 0, -1],
    voices=dict(kick=voice(54, 200, 2.6, 1.2), snare=voice(198, 170, 0.65, 1.2), hat=voice(1.2, 28, 9500, 0.38), open_hat=voice(1.0, 150, 8500, 0.36),
                low_tom=voice(84, 260, 1.0, 0.6), high_tom=voice(150, 180, 1.0, 0.5), clap=voice(1, 200, 0, 0.6), perc=voice(3, 70, 1, 0.35)),
    sound=dict(wave=0.6, sub=1.0, octave=0, glide=90, attack=5, decay=350, sustain=0.75, release=120, cutoff=300, resonance=1.8, env_amount=1.4, drive=0.5),
    drums=[drums(hat="x.-.x.-.x.-.x.-."),
           drums(kick="x.........x.....", snare="....x.......x...", hat="x.-.x.-.x.-.x.-."),
           drums(kick="x.......x.......", snare="....x...o.o.x.oo", hat="x.-.x.-.x.-.x.-."),
           drums(kick="x.........x.....", snare="....x..o.o..x..o", hat="xo-oxo-oxo-oxo-o", clap="....x.......x...", accent="....x.......x..."),
           drums(hat="x...x...x...x..."),
           drums(kick="x...x...x.......", snare="o.o.o.o.----xxxx", hat="x.x.x.x.x.x.x.x."),
           drums(kick="x.........x..o..", snare="....X..o.o..X..o", hat="xo-oxo-oxo-oxo-o", open_hat=OFF, clap="....x.......x...", perc="..x..x..x..x..x.", accent="....x.......x..."),
           drums(kick="x.........x.....", snare="....x.......x...", hat="x.-.x.-.x.-.x.-.")],
    bass=[bass("33 -33 -33 -33 . . . . . . . . . . . ."),
          bass("33! -33 -33 -33 -33 -33 -33 . . . 33! -33 -33 . . ."),
          bass("33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33", cutoff=rise(0.18, 0.45)),
          bass("33! -33 -33 . . 33 45 -45 . . 33! -33 -33 . 40 43"),
          bass("33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 -33 . . . ."),
          bass("33 -33 33 -33 33 -33 33 -33 33 33 33 33 . . . .", cutoff=rise(0.15, 0.6)),
          bass("33! -33 -33 . 45 -45 33 . . 33 33! -33 -45 . 40 43", cutoff=rise(0.26, 0.5, 0.4)),
          bass("33! -33 -33 -33 -33 -33 -33 . . . 33! -33 -33 . . .")],
    pads=[pads({5: PULSAR.replace("x", "o"), 16: SUNG}),
          pads({**four("x . . . . . . . x . . . . . . ."), 7: ". . o . . . . o . . . . . o . .", 15: SAID}),
          pads({**four("x . . . . . . . . . o . . . . ."), 5: PULSAR.replace("x", "o"), 14: SUNG}),
          pads({**four("X . . . . . x . . . x . . . . ."), 5: PULSAR, 2: BACK, 6: "o . . . o . . . o . . . o . . .", 8: ONE, 13: SUNG, 16: ". . . . . . . . Xb3/4 . . . . . . ."}),
          pads({**four("x . . . . . . . x . . . . . . ."), 5: PULSAR.replace("x", "o"), 14: SUNG, 15: "Xb3/4 . . . . . . . . . . . . . . ."}),
          pads({**four("x . . . . . . . x . . . . . . ."), 2: ROLL, 5: PULSAR.replace("x", "o"), 15: SUNG}),
          pads({**four("X . . . . . x . . . x . . . . ."), 5: PULSAR.replace("x", "X"), 2: BACK, 3: BACK, 6: "x . . . x . . . x . . . x . . .", 7: ". . o . . . . o . . . . . o . .", 8: ONE, 13: SUNG, 14: "Xb3/4 . . . . . . . . . . . . . . ."}),
          pads({**four("x . . . . . . . x . . . . . . ."), 5: PULSAR.replace("x", "o"), 16: SUNG})],
    mix=mix((1.0, 0.55), (0.7, 0.05), (0.9, 1.0))),

 "kalimba": dict(name="Kalimba", colour=3, tempo=112, swing=56, pump=35, space=39, roots=[0, -3, -2, -4],
    voices=dict(kick=voice(56, 240, 2.0, 1.2), snare=voice(220, 90, 0.5, 0.5), hat=voice(1.0, 32, 8200, 0.5), open_hat=voice(1.0, 140, 8000, 0.45),
                low_tom=voice(98, 260, 0.6, 0.65), high_tom=voice(165, 190, 0.6, 0.55), clap=voice(1, 260, 0, 0.85), perc=voice(3, 120, 1, 0.4)),
    sound=dict(wave=0.3, sub=0.95, octave=0, glide=15, attack=3, decay=200, sustain=0.35, release=80, cutoff=400, resonance=1.4, env_amount=2.2, drive=0.2),
    drums=[drums(perc="o.x.o.x.o.x.o.x."),
           drums(kick=FLOOR, hat="..x...x...x...x.", perc="o.xoo.xoo.xoo.xo"),
           drums(kick="x...x...x.......", clap="....x.......x...", hat="..x...x...x...x.", high_tom="..o..o....o..oo-"),
           drums(kick=FLOOR, clap="....x.......x...", hat="x.xox.xox.xox.xo", open_hat=OFF, accent=FLOOR),
           drums(perc="o.x.o.x.o.x.o.x.", clap="....o.......o..."),
           drums(kick="x...x...x.......", clap="x...x...x...x.x.", hat="..x...x...x...x."),
           drums(kick=FLOOR, clap="....x.......x.x.", hat="x.xox.xox.xox.xo", open_hat=OFF, low_tom="......x.......x.", high_tom="...x.......x.x..", perc="o.xoo.xoo.xoo.xo", accent=FLOOR),
           drums(kick=FLOOR, hat="..x...x...x...x.")],
    bass=[bass("36 -36 -36 -36 . . . . 43 -43 -43 -43 . . . ."),
          bass("36! . . 36 . . 36 . 43! . . 43 . . 43 ."),
          bass("36! . . 36 . . 36 . 43! . . 43 . . 43 .", cutoff=rise(0.2, 0.45)),
          bass("36! . 36 48 . 36 48 . 43! . 43 55 . 43 50 47"),
          bass("36 -36 -36 -36 -36 -36 . . 43 -43 -43 -43 -43 -43 . ."),
          bass("36 36 36 36 36 36 36 36 43 43 43 43 . . . .", cutoff=rise(0.18, 0.6)),
          bass("36! . 36 48! . 36 48 36 43! . 43 55! . 43 50 47"),
          bass("36! . . 36 . . 36 . 43! . . 43 . . 43 .")],
    pads=[pads({5: KALIMBA.replace("x", "o"), 4: "x . o . x . o . x . o . x . o .", 16: SUNG}),
          pads({**four("x . . x . . x . . . x . . . . ."), 4: "x . o . x . o . x . o . x . o .", 6: ". . x . . . . x . . x . . . . .", 13: SAID}),
          pads({**four("x . . x . . x . . . x . . . . ."), 5: KALIMBA.replace("x", "o"), 6: ". . x . . . . x . . x . . . . .", 14: SUNG}),
          pads({**four("X . . x . . x . . . x . . . . ."), 5: KALIMBA, 3: BACK, 6: ". . x . . . . x . . x . . . . .", 7: ". . . . . o . . . . . . x+2 . x .", 8: ONE, 14: SUNG, 13: ". . . . . . . . . . . . Xb2/4 . Xb2/4 ."}),
          pads({**four("x . . . . . . . . . . . . . . ."), 5: KALIMBA, 16: SUNG}),
          pads({**four("x . . . x . . . x . . . x . . ."), 5: KALIMBA.replace("x", "o"), 3: BACK, 7: "o . . . o . o . x x . x x+2 xb2/2 x+4 x+4b2/2", 13: SUNG, 14: LAST}),
          pads({**four("X . . x . . x . . . x . . . . ."), 5: KALIMBA.replace("x", "X"), 2: BACK, 3: BACK, 4: "x . o . x . o . x . o . x . o .", 6: ". . x . . . . x . . x . . . . .", 7: ". . . . . x . . . . . . x+2 . x .", 8: ONE, 14: SUNG, 13: ". . . . . . . . . . . . Xb2/4 . Xb2/4 .", 15: ". . . . . . . . . . . . Xb4/4 . . ."}),
          pads({**four("o . . o . . o . . . o . . . . ."), 5: KALIMBA.replace("x", "o"), 4: "x . o . x . o . x . o . x . o .", 16: SUNG})],
    mix=mix((1.0, 0.6), (0.85, 0.1), (0.92, 1.0))),
}

def text(k):
    s = SONGS[k]; assert all(len(s[m]) == 8 for m in ("drums", "bass", "pads")); lines = [{**b, "roots": s["roots"]} for b in s["bass"]]
    return json.dumps({"format": "polyorama.vms", "version": 2, "tempo": s["tempo"], "swing": s["swing"], "pump": s["pump"], "space": s["space"], "name": s["name"], "colour": s["colour"],
        "drums": {"slot": 1, "voices": s["voices"], "slots": s["drums"]}, "bass": {"slot": 1, "sound": s["sound"], "slots": lines},
        "sampler": {"slot": 1, "kit": k, "slots": s["pads"]}, "mix": s["mix"]})

def write(k):
    p = os.path.join(W, k + ".json"); open(p, "w").write(text(k)); return p

def build():
    amy, cpp = os.path.join(TOP, "third_party/amy/src"), os.path.join(TOP, "synth/src/main/cpp")
    src = "algorithms amy api custom cv_trigger note_output delay envelope examples filters instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm sequencer transfer amy_midi".split()
    subprocess.run(["cc", "-std=gnu11", "-O2", "-DAMY_SAMPLE_RATE=48000", "-DBLOCK_SIZE_BITS=7", "-DAMY_NO_MINIAUDIO", "-w", "-I" + amy, "-I" + cpp, "-o", os.path.join(W, "render"),
        os.path.join(HERE, "render.c"), cpp + "/pse.c", cpp + "/pse_platform.c"] + [amy + "/" + f + ".c" for f in src] + ["-lm", "-lpthread"], check=True)

def render(path, arr, name):
    """The session at [path] as a wall plays it: the mix and the machines alone, as arrays of (n, 2)."""
    import glob, numpy as np
    from concurrent.futures import ThreadPoolExecutor
    tag = os.environ.get("HY300_BUILD_TAG") or os.path.basename(os.path.dirname(TOP))
    root = os.path.join(os.environ.get("HY300_BUILD_ROOT", "/mnt/nvme0n1p6/hy300"), "build", "android-" + tag, "core/classes/kotlin")
    std = [p for p in glob.glob("/mnt/nvme0n1p6/hy300/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.3*/*/kotlin-stdlib-2.3*.jar") if "sources" not in p][-1]
    d = os.path.join(W, "r-" + name)
    r = subprocess.run(["/mnt/nvme0n1p6/hy300/toolchain/jdk/bin/java", "-cp", ":".join([root + "/main", root + "/test", std]), "io.github.bogdanr.polyorama.core.vms.SongRender", path, KITS, d, arr], capture_output=True, text=True)
    if r.returncode: sys.exit(r.stdout + r.stderr)
    def one(b):
        o = "%s/%d.s16" % (d, b); p = subprocess.run([os.path.join(W, "render"), d + "/events.tsv", o] + ([str(b)] if b else []), capture_output=True, text=True)
        if p.returncode: sys.exit(p.stdout + p.stderr)
        x = np.fromfile(o, "<i2").reshape(-1, 2).astype(float) / 32768; os.remove(o); return x, p.stdout.strip()
    with ThreadPoolExecutor(4) as ex: out = list(ex.map(one, [0, 4, 5, 6]))
    wav = os.path.join(W, name + ".wav")
    p = subprocess.Popen(["sox", "-t", "raw", "-r", "48000", "-e", "signed", "-b", "16", "-c", "2", "-", wav], stdin=subprocess.PIPE); p.communicate((out[0][0] * 32767).astype("<i2").tobytes())
    return [x for x, _ in out], out[0][1], wav

BANDS = [(25, 60), (60, 120), (120, 300), (300, 800), (800, 2500), (2500, 6000), (6000, 16000)]
def lufs(x):
    import numpy as np
    n = len(x); f = np.fft.rfftfreq(n, 1 / 48000)
    k = f ** 2 / (f ** 2 + 38.0 ** 2) * 10 ** (4 / 20 / (1 + (1500 / np.maximum(f, 1)) ** 4))
    y = np.fft.irfft(np.fft.rfft(x, axis=0) * k[:, None], n, axis=0); w = 19200
    ms = np.array([(y[i:i + w] ** 2).mean(0).sum() for i in range(0, max(1, n - w), w // 4)]); L = -0.691 + 10 * np.log10(ms + 1e-12)
    if not (L > -70).any(): return -99.0
    return -0.691 + 10 * np.log10(ms[L > -0.691 + 10 * np.log10(ms[L > -70].mean()) - 10].mean())
def spectrum(x):
    import numpy as np
    m = x.mean(1); n = 8192; w = np.hanning(n); P = sum(np.abs(np.fft.rfft(m[i:i + n] * w)) ** 2 for i in range(0, len(m) - n, n // 2)); f = np.fft.rfftfreq(n, 1 / 48000)
    P = P / max(1, (len(m) - n) // (n // 2)) / (w ** 2).sum() / n * 4
    return [10 * np.log10(P[(f >= a) & (f < b)].sum() + 1e-12) for a, b in BANDS]
def say(name, stems, note, arr=None, bar=None):
    import numpy as np
    print("\n%s  (%s)\n%-9s  LUFS   peak  crest | %s" % (name, note, "", " ".join("%6s" % ("<%d" % b) for _, b in BANDS)))
    for n, x in zip(("mix", "drums", "bass", "sampler"), stems):
        pk = 20 * np.log10(np.abs(x).max() + 1e-9)
        print("%-9s %6.1f %6.1f %5.1f  | %s" % (n, lufs(x), pk, pk - 10 * np.log10((x ** 2).mean() + 1e-12), " ".join("%6.1f" % v for v in spectrum(x))))
    if arr:                                                    # each part of the arrangement: how loud the machines are in it
        t = 0
        for w in arr.split():
            n, p = w.split(":"); a = int((0.4 + t * bar) * 48000); t += int(n); b = int((0.4 + t * bar) * 48000)
            print("   %-9s mix %6.1f  drums %6.1f  bass %6.1f  sampler %6.1f   peak %5.1f" % (w, *[lufs(x[a:b]) for x in stems], 20 * np.log10(np.abs(stems[0][a:b]).max() + 1e-9)))

def push(wall, songs):
    def ask(q, body=None): return json.load(urllib.request.urlopen(urllib.request.Request("http://%s:8400/api/vms/songs%s" % (wall, "?" + urllib.parse.urlencode(q) if q else ""), data=body, method="POST" if q else "GET"), timeout=20))
    for k in songs:
        there = ask(None)["songs"]; name = SONGS[k]["name"]; place = next((s["place"] for s in there if s["id"] == IDS[k]), None)
        for s in there:                                    # (from before the songs had their own ids: an older one of ours, still locked)
            if s["name"] == name and s["id"] != IDS[k] and s.get("locked"):
                ask(dict(do="bin", place=s["place"])); place = s["place"] if place is None else place
        if place is None: place = next(p for p in range(FIRST, 32) if p not in {s["place"] for s in there})
        ask({"do": "import", "to": place, "id": IDS[k]}, text(k).encode()); ask(dict(do="lock", place=place, on=1)); print(k, "at place", place + 1)

if __name__ == "__main__":
    a = sys.argv[1:] or sys.exit(__doc__)
    if a[0] == "build": build()
    elif a[0] == "write": [print(write(k)) for k in a[1:] or SONGS]
    elif a[0] == "render":
        for k in a[1:] or SONGS: stems, note, _ = render(write(k), ARR, k); say(k, stems, note, ARR, 240 / SONGS[k]["tempo"])
    elif a[0] == "push": push(a[1], a[2:] or SONGS)
    else: sys.exit(__doc__)
