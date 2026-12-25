"""The duck when it is hit, dives and comes up again: numbers only, as poses.py. `sink` = cm (model) deeper than swimming, `dx` = forward."""
import math
from poses import water, TUCK, OPEN
M = {}
ALL1 = (1, 1, 1, 1)
wide = lambda a, b=-14: dict(jaw=dict(pitch=a), upper=dict(pitch=b))


def legs(r, l, knee=(30, 30), foot=(20, 20), toe=0, point=(0, 0)):
    """r, l: how far each thigh swings back (+) or forward (-); point: the foot stretched like a diver's"""
    d = {}
    for s, a, k, f in (("r", r, knee[0], foot[0]), ("l", l, knee[1], foot[1])): d.update({s + "femur": dict(pitch=a), s + "tibia": dict(pitch=k), s + "meta": dict(pitch=f), s + "ankle": dict(pitch=point["rl".index(s)]), s + "toe": dict(pitch=toe)})
    return d


for k in range(8):                                                 # head over heels: one turn in eight pictures
    a = 2 * math.pi * k / 8; p = 45 * k; w = math.sin(2 * a)
    M["cart%d" % k] = dict(kind="air", body=dict(pitch=20 + p, yaw=-24, roll=10 * math.sin(a)), stretch=1.16, eyes=("wide", 0),
                           neck=dict(pitch=(34 + p, 30 + p, 18 + p + 10 * w, -20 + p + 14 * w), yaw=-24, roll=-14 * math.sin(a), share=ALL1), bones={**wide(24 + 8 * w), **legs(10 + 38 * math.sin(a), 10 - 38 * math.sin(a), (22, 40), point=(30 + 25 * math.cos(a), 30 - 25 * math.cos(a))), "tail": dict(pitch=-10 * w)},
                           wing=dict(size=1.2, up1=26 + 34 * math.cos(2 * a), up2=30 + 52 * math.cos(2 * a - .7), fold=.10 + .08 * w, sweep=-8 * w, twist2=12 * w),
                           wing2=dict(size=1.2, up1=30 + 34 * math.cos(2 * a + 1.3), up2=36 + 52 * math.cos(2 * a + .6), fold=.10, sweep=8 * w, twist2=-10 * w))
for k in range(4):                                                 # on its back, paddling the air
    a = math.pi * k / 2; s, c = math.sin(a), math.cos(a)
    M["back%d" % k] = dict(kind="air", body=dict(pitch=-25 + 6 * s, roll=180 + 5 * c, yaw=-14), stretch=1.10, eyes=("daze", k),
                           neck=dict(pitch=(-40, -56 + 3 * s, -52 + 5 * s, -18 + 7 * s), roll=180, yaw=-22, share=ALL1), bones={**wide(20 + 5 * c, -8), **legs(-8 + 34 * c, -8 - 34 * c, (16 - 16 * s, 16 + 16 * s), (10 + 20 * s, 10 - 20 * s), 10 * c, (24 + 24 * c, 24 - 24 * c)), "tail": dict(pitch=6 * s)},
                           wing=dict(size=1.12, up1=-26 - 4 * c, up2=-66 - 8 * s, fold=.34, sweep=10), wing2=dict(size=1.12, up1=-34 + 4 * c, up2=-74 + 8 * s, fold=.30, sweep=-6))
    M["stiff%d" % k] = dict(kind="air", body=dict(pitch=-46 + 1.5 * s, yaw=-10), stretch=1.34, eyes=("wide", 0),
                            neck=dict(pitch=(8, 26, 26 + 2 * c, -4 + 2 * s), yaw=-34, share=(.4, .6, .8, 1)), bones={**wide(38 + 3 * c, -18), **legs(44 + 5 * s, 44 - 5 * s, (22, 22), (14, 14), -6 + 8 * c, (34, 46)), "tail": dict(pitch=14)},
                            wingpitch=-5, wing=dict(size=1.16, up1=62 + 9 * c, up2=74 + 15 * c, fold=.14 - .06 * s, sweep=7 + 4 * s, twist2=6 * s), wing2=dict(size=1.16, up1=78 + 8 * s, up2=92 + 14 * s, fold=.14 + .05 * c, sweep=4))
for k in range(3):                                                 # skids in on its belly, feet first
    a = 2 * math.pi * k / 3; s, c = math.sin(a), math.cos(a)
    M["slide%d" % k] = water(dict(pitch=(-22, -20, -8 + 2 * s, -14 + 3 * c)), body=dict(pitch=-1 + 1.5 * s), sink=-3.6 + .5 * c, stretch=1.12, eyes=("wide", 0), bones={**wide(20 + 5 * s, -9), **legs(-40 + 4 * s, -48 - 4 * s, (-8, -12), (-8, -10), -20, (30, 36))},
                             wing=dict(size=1.1, up1=30 + 5 * c, up2=42 + 9 * c, fold=.30, sweep=24, twist2=6 * s), wing2=dict(size=1.1, up1=44 + 5 * c, up2=58 + 9 * c, fold=.28, sweep=20))


def under(pitch, sink, dx=0, tail=0, spread=0, **k): return dict(kind="dabble", body=dict(pitch=pitch, yaw=k.pop("yaw", 0)), neck=None, bones={"tail": dict(pitch=tail), **k.pop("legs")}, sink=sink, dx=dx, **k)


UP = dict(knee=(14, 14), foot=(8, 8), point=(58, 40))                           # 205 - pitch, shared by the joints, points a leg straight up
M["plunge0"] = under(112, 3, tail=-6, legs=legs(84, 56, **UP, toe=-10))
M["plunge1"] = under(150, 20.5, dx=2, legs=legs(44, 22, **UP, toe=-14), yaw=-16)
M["plunge2"] = under(150, 20, dx=2, legs=legs(12, 52, (22, 4), (12, 4), toe=6, point=(66, 26)), yaw=-24)
M["plunge3"] = under(152, 21, dx=2, legs=legs(34, -70, (12, 60), (6, 40), toe=-6, point=(46, 0)), yaw=-16)
M["plunge4"] = under(154, 31, dx=2, legs=legs(32, -70, (12, 60), (6, 40), toe=-6, point=(62, 0)), yaw=-16)
M["dive0"] = water(dict(pitch=(-6, 6, 34, 40)), stretch=1.14, body=dict(pitch=19))
M["dive1"] = water(dict(pitch=(48, 82, 112, 74)), stretch=1.10, body=dict(pitch=30), sink=-1.0, dx=1)
M["dive2"] = water(dict(pitch=(104, 128, 134, 100)), stretch=1.06, body=dict(pitch=52), sink=-7, dx=5)
M["dive3"] = water(dict(pitch=(134, 146, 146, 110)), body=dict(pitch=80, yaw=-6), sink=-7, dx=10, bones=legs(64, 84, (20, 14), point=(50, 40)))
M["dive4"] = water(dict(pitch=(150, 150, 146, 110)), body=dict(pitch=110, yaw=-8), sink=2, dx=13, bones=legs(88, 62, **UP, toe=-10))
M["dive5"] = water(dict(pitch=(150, 150, 146, 110)), body=dict(pitch=118, yaw=-16), sink=15, dx=14, bones=legs(56, 78, **UP, toe=0))
M["dive6"] = water(dict(pitch=(150, 150, 146, 110)), body=dict(pitch=126, yaw=-22), sink=27, dx=14, bones=legs(60, 74, **UP, toe=-20))
M["rise0"] = water(dict(pitch=(-8, -8, -10, -38)), body=dict(pitch=-20), sink=53, stretch=1.1, drip=5)
M["rise1"] = water(dict(pitch=(-6, -4, -4, -22)), body=dict(pitch=-6), sink=23, stretch=1.12, drip=14)
M["rise2"] = water(dict(pitch=(0, -2, -4, -20)), body=dict(pitch=10), sink=-2.4, stretch=1.14, drip=22)
M["rise3"] = water(dict(pitch=(12, 8, 6, -6)), body=dict(pitch=22), sink=1.2, stretch=.94, drip=10)
M["rise4"] = water(dict(pitch=(6, 4, 2, -8), yaw=-52, roll=26), stretch=1.02, drip=9, spray=1)
M["rise5"] = water(dict(pitch=(6, 2, 0, -12), yaw=26, roll=-20), stretch=1.0, drip=5, spray=1)
for n in M: M[n]["wet"] = 1
