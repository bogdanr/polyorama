"""Every picture of the duck: numbers only. pitch > 0 = nose down, yaw < 0 = towards us."""
import math

SWIM = dict(pitch=21)
LEGS = {s + n: a for s in "rl" for n, a in (("femur", dict(pitch=-15)), ("tibia", dict(pitch=40)), ("meta", dict(pitch=20)))}
TUCK = {s + n: a for s in "rl" for n, a in (("femur", dict(pitch=5)), ("tibia", dict(pitch=66)), ("meta", dict(pitch=22)), ("ankle", dict(pitch=25)), ("toe", dict(pitch=15)))}


def water(neck, body=SWIM, sink=0, stretch=1.0, bones={}, **k):
    return dict(kind="water", body=body, neck=neck, stretch=stretch, bones={**LEGS, **bones}, sink=sink, **k)


def look(t):
    return water(dict(pitch=(6 - 8 * t, 2 - 2 * t, 0, -17 + 3 * t), yaw=-86 * t), stretch=1 + .14 * t)


F = {"swim0": water(dict(pitch=(6, 2, 0, -17)))}
for i, t in enumerate((.33, .6, .82, 1.0)): F["look%d" % (i + 1)] = look(t)
F["away"] = water(dict(pitch=(6, 2, 0, 2), yaw=96))
F["preen0"] = water(dict(pitch=(-32, -56, -32, 22), yaw=-140, share=(.25, .55, .85, 1)))
F["preen1"] = water(dict(pitch=(-44, -66, -26, 50), yaw=-152, share=(.25, .55, .85, 1)))
F["dabble0"] = dict(kind="dabble", body=dict(pitch=98), neck=None, bones={"tail": dict(pitch=-8), "rfemur": dict(pitch=30), "lfemur": dict(pitch=-10)})
F["dabble1"] = dict(kind="dabble", body=dict(pitch=108), neck=None, bones={"tail": dict(pitch=10), "rfemur": dict(pitch=-10), "lfemur": dict(pitch=30)})
OPEN = dict(jaw=dict(pitch=24), upper=dict(pitch=-9))
F["alarm0"] = water(dict(pitch=(2, -4, -6, -8), yaw=-28), body=dict(pitch=12), stretch=1.22, bones=OPEN,
                    wing=dict(size=1.12, up1=38, up2=58, fold=.42, twist1=0, twist2=5))
F["alarm1"] = water(dict(pitch=(-2, -8, -8, -14), yaw=-40), body=dict(pitch=8), stretch=1.28, bones=OPEN,
                    wing=dict(size=1.12, up1=62, up2=86, fold=.30, twist1=0, twist2=0))
for k in range(8):
    a = 2 * math.pi * k / 8
    F["fly%d" % k] = dict(kind="air", body=dict(pitch=27), at=(0, 0, -1.0 * math.cos(a - .9)), stretch=1.12,
                          slim=.40, neck=dict(pitch=(62, 66, 54, -22)), bones={**TUCK, "tail": dict(pitch=-6)},
                          wing=dict(size=1.36, up1=10 + 42 * math.cos(a), up2=4 + 60 * math.cos(a - .5), fold=.04 + .27 * max(0, -math.sin(a - .15)) ** 1.3,
                                    twist1=4 * math.sin(a), twist2=16 * math.sin(a - .2)))
for k in range(8):                                                 # the far wing a little ahead and higher, or it hides behind the near one
    w = F["fly%d" % k]["wing"]; F["fly%d" % k]["wing2"] = dict(w, up1=w["up1"] + 5, up2=w["up2"] + 8, sweep=-9)
F["tumble"] = dict(kind="air", out=2.5, body=dict(pitch=-32, roll=16), stretch=1.2, neck=dict(pitch=(-34, -62, -78, -46), yaw=-46),
                   bones={"jaw": dict(pitch=34), "upper": dict(pitch=-12), "rfemur": dict(pitch=-50), "lfemur": dict(pitch=10), "rtibia": dict(pitch=10), "ltibia": dict(pitch=30)},
                   wing=dict(size=1.25, up1=-38, up2=-62, fold=0, sweep=-16, twist1=10, twist2=-10), wing2=dict(size=1.25, up1=48, up2=70, fold=.05, twist1=0, twist2=10))
F["grumpy0"] = water(dict(pitch=(-10, 20, 6, 8), yaw=-84), stretch=.62, sink=.6, ruffle=1.0, lids=1)
F["grumpy1"] = water(dict(pitch=(-4, 24, 8, 2), yaw=-80), stretch=.70, sink=.4, ruffle=1.0, lids=1, bones=dict(jaw=dict(pitch=26), upper=dict(pitch=-9)))
STAND = dict(kind="stand", body=dict(pitch=6), bones={s + "femur": dict(pitch=-6) for s in "rl"})
F["stand0"] = dict(STAND, neck=dict(pitch=(4, 2, 0, -15)))
F["standlook"] = dict(STAND, neck=dict(pitch=(-2, 0, 0, -14), yaw=-86), stretch=1.12)
