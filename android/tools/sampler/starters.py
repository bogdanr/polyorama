#!/usr/bin/env python3
"""The six kits of the starting songs (tools/vms/songs.py), made on this computer with studio.py and mixed down to a pad each.

    starters.py [kit ...]       makes candidates/<kit>/NN.wav + kit.json; `kits.py push <wall> <kit>` puts them on a wall

Every kit has the same thing at the same place, so a hand knows it:

     13 the voice     14 the voice    15 a word       16 a word        (the top row sings)
      9 groove, 1 bar 10 hands, 1 bar 11 rise, 4 bars 12 crash
      5 a note, A     6 the hook      7 strings       8 a riff         (6, 7, 8: four bars, whole)
      1 2 3 4         the song's four chords, one a bar

The song's four chords go round over four bars; whatever is as long as that follows them, and so does the bass
(its "roots"), so any two pads and any two of the song's parts fit. All six songs are on the white keys.
"""
import json, os, sys, wave
from studio import *

def kit(beat, *pads): return pads

def boom(m=33, s=1.4):
    """What a drop lands on: a very low note that falls into its place."""
    t = T(s); return np.sin(2 * np.pi * np.cumsum(hz(m) * (1 + 1.5 * np.exp(-t / 0.05))) / SR) * np.exp(-t / 0.35)

def aurora():
    """House with a disco heart: A minor 9, C, G, F; a studio singer's chorus, as it was sung (A minor, 124)."""
    B = Beat(124, 54); P = ([55, 59, 60, 64], [55, 59, 62, 64], [57, 59, 62, 67], [57, 60, 64, 67]); R = (45, 48, 43, 41)
    def chord(c, r):
        s = env(sweep_filter(saws(c, 1.0, 7, 0.14), lambda t: 500 + 4200 * np.exp(-t / 0.13), 1.0), adsr(1.0, 0.003, 0.22, 0.12))
        x = mix((1, ep(c, 0.35, 1.3)), (0.8, s), (0.5, env(st(steinway(c[-1])[:N(1)]), adsr(1.0, 0.002, 0.3, 0.1))))
        return cut(room(hi(sat(x, 1.8), 170), 1.2, 0.16, 5500), 1.7, 0.6)
    ch = [chord(c, r) for c, r in zip(P, R)]
    def lead(m, s, v):
        t = T(s + 0.12); x = mix((1, saws(m, s + 0.12, 5, 0.13)), (0.7, saws(m - 12, s + 0.12, 3, 0.08, width=0.3)), (0.5, saws(m + 12, s + 0.12, 3, 0.10)))
        return env(sweep_filter(x, 520 + 4200 * v ** 2 * np.exp(-t / 0.20), 1.7), adsr(s + 0.12, 0.004, 0.25, 0.5, 0.06)) * v
    HOOK = ["76! . 74 76 . . 72 . 74 . 72 69 . . 67 69", "72! . 74 76 . . 79 - 76 . 74 72 . . . .", "74! . 72 74 . . 71 . 72 . 71 67 . . 69 71", "72! . 74 76 . . 72 . 69 - - - . 67 69 72"]
    hook = B.tune(4, HOOK, lead)
    keys = B.tune(4, HOOK, lambda m, s, v: ep([m, m + 12], s, s + 0.4, 0.5 + 0.3 * v) * v)
    hook = around(record(mix((1, hook), (0.8, keys)), B, 0.18), 4 * B.bar)
    def strings(m, s, v): return env(sweep_filter(saws(m, s + 0.5, 9, 0.10, 3 + m, vib=0.12), 2600, 0.7), adsr(s + 0.5, 0.09, 1, 1, 0.45)) * v
    disco = B.tune(4, ["76+72+64 - - - - - - - - - - - 79 - 76 -", "79+71+64 - - - - - - - - - - - 76 - 74 -", "74+71+67 - - - - - - - - - - - 76 - 74 -", "72+69+64 - - - - - - - 77 - 76 - 74 - 72 -"], strings)
    under = B.loop(4, [(b, 0, env(sweep_filter(saws([n for n in P[b]], B.bar + 0.6, 5, 0.09, 8), 1300, 0.7), adsr(B.bar + 0.6, 0.15, 1, 1, 0.6)), 1) for b in range(4)])
    disco = around(room(lo(hi(chorus(mix((1, disco), (0.7, under))), 220), 6500, 2), 2.4, 0.45), 4 * B.bar)
    loop = B.loop(4, [(b, s, ch[b], g) for b in range(4) for s, g in ((0, 1), (3, 0.8), (6, 0.9), (10, 1), (13, 0.7))])
    p = np.arange(len(loop)) / len(loop); riff = pump(sat(sweep_filter(loop, 260 * 26 ** (p ** 1.4), 2.4), 1.6), B, 0.75)
    sh, tam, hat, wood = vc("Mid_ShakerDouble_Down_rr1"), vc("Tamb1_Hit_v2_rr1_Mid"), sp("hat_zild"), sp("elec_wood")
    groove = B.loop(1, [(0, s, pan(hi(sh, 2500), 0.35), 0.9 if s % 4 == 2 else 0.35 + 0.15 * (s % 2)) for s in range(16)] + [(0, s, pan(hi(cut(tam, 0.25, 0.1), 3000), -0.4), 0.5) for s in (4, 12)] + [(0, s, pan(cut(hat, 0.05, 0.03), 0), 0.35) for s in (0, 3, 7, 8, 11, 15)], 0.15)
    hands = B.loop(1, [(0, s, pan(vc("Conga_HitN_v3_rr1_Sum"), -0.35), g) for s, g in ((3, 0.6), (6, 0.9), (14, 0.7))] + [(0, s, pan(vc("Quinto_HitFM1_v2_rr1_Sum"), 0.35), g) for s, g in ((2, 0.4), (7, 0.6), (10, 0.8), (11, 0.5))] + [(0, s, pan(wood, 0.1), 0.25) for s in (5, 13)], 0.12)
    V = 698354; five = [(9, 0, 2, 4, 7), (0, 2, 4, 7, 9, 11), (7, 9, 11, 2, 4), (5, 7, 9, 0, 2, 4)]
    say = lambda a, b, **k: sing(part(V, a, b, fix=0.95, notes=[(i * B.bar, c) for i, c in enumerate(five)] + [(4 * B.bar, five[0])]), 0.24, 1.6, 2 * B.step, **k)
    better = part(V, 1.14, 1.98, fix=1.0)
    chop = lambda n: cut(stretch(better, 1.15, n), 0.42, 0.10)
    chops = B.loop(2, [(b, s, chop(n), g) for b, s, n, g in ((0, 0, 0, 1), (0, 3, 0, 0.8), (0, 6, 3, 1), (0, 10, 0, 0.9), (0, 13, -2, 0.9), (1, 0, 0, 1), (1, 3, 0, 0.8), (1, 6, 5, 1), (1, 10, 3, 0.9), (1, 12, 0, 0.8), (1, 14, -2, 0.8))])
    return B, ch + [
        room(echo(lead(69, 0.3, 1), 3 * B.step, 0.45, 0.3, 3), 1.4, 0.2, tail=0.6), hook, disco, riff,
        groove, room(hands, 0.5, 0.12, tail=0), rise(B, 4, tone=57), cut(room(mix((1, vc("Clash Cymbals 1/")), (0.7, sp("drum_splash_hard")), (0.8, boom())), 2.2, 0.35), 3.6, 2.0),
        cut(say(0.0, 4 * B.bar + 0.1), 4 * B.bar + 0.7, 0.7), cut(say(4 * B.bar - 0.02, 8 * B.bar + 0.05), 4 * B.bar + 0.7, 0.7),
        cut(sing(chops, 0.18, 1.2, 3 * B.step, throw=0.2, doubled=0.5), 2 * B.bar, 0.1), cut(sing(part(698355, 0.0, 3.6, fix=0.9), 0.45, 3.0, 3 * B.step, throw=0.3), 4.6, 1.5)], \
        "A minor|C major|G major|F major|lead A|hook|strings|filter|shakers|congas|rise|crash|better|in love|chops|should have"

def metro():
    """Techno: one minor chord in a long tunnel, a line that never stops, and somebody very close."""
    B = Beat(130, 50); P = ([57, 60, 64], [57, 60, 67], [57, 60, 65], [55, 59, 62])
    def chord(c):
        x = sweep_filter(saws([n - 12 for n in c] + c, 0.4, 5, 0.16), lambda t: 260 + 2600 * np.exp(-t / 0.055), 2.2)
        x = hi(sat(env(x, adsr(0.4, 0.002, 0.10, 0.0)), 2.6), 240, 4); return cut(room(echo(x, 3 * B.step, 0.66, 0.5, 7, 1700), 3.2, 0.40, 3000), 8 * B.step + 1.0, 1.0)
    def acid(m, s, v):
        s = max(s, 0.10); t = T(s); return env(sweep_filter(saw(hz(m), len(t)), 260 + 3800 * v ** 2 * np.exp(-t / 0.07), 5.5), adsr(s, 0.002, 0.16, 0.25, 0.02)) * v
    a, f, g = ["69! . 69 72 . 69 . 76! . 69 . 67 . 69 72 .", "69! . 69 72 . 69 . 79! . 76 . 72 . 69 67 ."], "69! . 69 72 . 69 . 77! . 69 . 67 . 69 72 .", "67! . 67 71 . 67 . 74! . 67 . 65 . 67 71 74"
    hook = B.tune(4, [a[0], a[1], f, g], acid); hook = around(room(echo(lo(sat(hook, 5), 5000, 2), 3 * B.step, 0.5, 0.35, 5, 2400), 1.8, 0.18), 4 * B.bar)
    drone = sweep_filter(saws([45, 52, 57], 4 * B.bar + 1, 5, 0.10), lambda t: 340 + 220 * np.sin(2 * np.pi * t / (4 * B.bar)), 1.6); air = hi(noise(4 * B.bar + 1, 4), 1800) * 0.05
    pad = around(cut(hi(room(sat(drone / np.abs(drone).max() + air, 1.6), 3.5, 0.4, 2500, tail=0), 130), 4 * B.bar + 1, 1.0, 1.0), 4 * B.bar)
    rave = env(sweep_filter(saws([45, 57, 60, 64, 67], 0.6, 7, 0.22), lambda t: 700 + 6000 * np.exp(-t / 0.10), 0.9), adsr(0.6, 0.003, 0.2, 0.1))
    hat, ride, cab = sp("hat_metal"), cut(sp("ride_tri"), 0.5, 0.35), sp("hat_cab")
    groove = B.loop(1, [(0, s, pan(hi(cut(hat, 0.07, 0.04), 5000), 0.3), (0.35, 0.5, 0.9, 0.5)[s % 4]) for s in range(16)] + [(0, s, pan(hi(ride, 3500), -0.3), 0.5) for s in (2, 6, 10, 14)] + [(0, s, pan(cut(cab, 0.05, 0.03), -0.1), 0.4) for s in (3, 7, 9, 12, 15)], 0.12)
    kick = sat(mix((1, sp("bd_haus")), (0.7, sp("bd_boom")[:N(0.35)])), 2); rumble = B.loop(1, [(0, s, room(kick, 1.1, 1.6, 900, 0.03, tail=0.3, low=35) - np.pad(st(kick), ((0, N(0.3)), (0, 0))), 1) for s in (0, 4, 8, 12)])
    rumble = pump(sat(lo(hi(rumble, 38), 150), 2.5), B, 1.0)
    rumble = mix((1, rumble), (0.35, B.loop(1, [(0, s, pan(cut(sp("tabla_ke2"), 0.12, 0.06), 0.4 * (-1) ** i), g) for i, (s, g) in enumerate(((3, 0.7), (6, 1), (11, 0.8), (14, 0.9)))])))
    V = 631575; hold = np.zeros(N(4 * B.bar + 1.0))
    for (a0, b0), step in (((7.55, 9.02), 0), ((9.02, 10.12), 16), ((10.12, 11.6), 28), ((29.55, 31.05), 40), ((31.05, 32.6), 52)):
        x = part(V, a0, b0, 1.12, -2, False); i = N(step * B.step); hold[i:i + len(x)] += x[:len(hold) - i]
    phys = np.zeros(N(4 * B.bar + 0.5)); near, tight, touch = part(V, 7.55, 8.55, 1.12, -2, False), part(V, 9.02, 9.9, 1.12, -2, False), part(V, 10.12, 11.3, 1.12, -2, False)
    for bar_, step, w, long in ((0, 0, near, 3), (0, 3, near, 3), (0, 6, near, 8), (1, 6, touch, 3), (1, 10, touch, 6), (2, 0, tight, 3), (2, 3, tight, 3), (2, 6, tight, 8), (3, 4, touch, 2), (3, 6, touch, 2), (3, 8, touch, 8)):
        x = cut(w, long * B.step, 0.04, 0.002); k = N(B.at(bar_, step)); phys[k:k + len(x)] += x[:len(phys) - k]
    habit = part(687233, 6.15, 8.4)
    return B, [chord(c) for c in P] + [
        room(echo(sat(acid(69, 0.3, 1), 3), 3 * B.step, 0.5, 0.35, 4), 1.4, 0.2, tail=0.5), hook, pad, cut(room(echo(sat(rave, 2.2), 3 * B.step, 0.4, 0.3, 3), 1.8, 0.35), 1.8, 0.8),
        groove, rumble, rise(B, 4, a=200, b=10000, tone=45), cut(room(mix((1, sp("misc_cineboom")), (0.5, vc("Clash Cymbals 2/"))), 3.0, 0.4), 4.5, 2.4),
        cut(sing(hold, 0.35, 2.8, 3 * B.step, throw=0.35, low=160), 4 * B.bar + 1.0, 1.0), cut(sing(phys, 0.4, 2.6, 3 * B.step, throw=0.6, low=200), 4 * B.bar + 0.5, 0.8),
        cut(sing(habit, 0.35, 2.4, 3 * B.step, throw=0.5, low=130), 4.2, 1.2), cut(sing(part(V, 10.12, 11.3, 1.12, -2, False), 0.5, 3.0, 3 * B.step, throw=0.6, low=200), 2.6, 1.0)], \
        "A minor|A minor 7|F major|G major|acid A|line|tunnel|rave|metal|rumble|rise|boom|hold me|closer|addiction|contact"

def vinyl():
    """Hip-hop with a skip in it: D minor 9, E minor 7, A minor 9, C; an electric piano that has been played too often, the strings of an old film, and her."""
    B = Beat(106, 58); P = ([53, 57, 60, 64], [55, 59, 62, 67], [55, 60, 64, 71], [55, 59, 62, 64]); R = (38, 40, 45, 36)
    old = lambda x: lo(sat(wow(x, 14, 0.8), 2.4), 2900, 2)
    def chord(c, r): return cut(room(chorus(hi(old(mix((1, ep(c, 1.9, B.bar + 0.8, 0.62)), (0.35, sum(st(vibes(m + 12)[:N(2)]) for m in c[1:])))), 130), 0.003, 0.8, 0.4), 1.0, 0.16, 3500), B.bar * 1.05, 0.5)
    def keys(m, s, v): return env(mix((1, st(steinway(m)[:N(s + 0.7)])), (0.55, st(vibes(m)[:N(s + 0.7)])), (0.6, steinway(m - 12)[:N(s + 0.7)])), adsr(s + 0.7, 0.002, 1.2, 0.3, 0.5)) * v
    def film(m, s, v): return env(sweep_filter(saws(m, s + 0.4, 7, 0.12, 3 + m, vib=0.16), 2600, 0.7), adsr(s + 0.4, 0.05, 1.2, 0.7, 0.35)) * v
    hook = B.tune(4, [". . 69 . 72 . 76! - - . 74 . 72 - 69 .", ". . 67 . 71 . 74! - - . 72 . 71 - 67 .", ". . 69 . 72 . 76! - 79 - 76 . 74 - 72 .", ". . 67 . 72 . 71! - - - 67 . 64 - - ."], keys)
    hook = around(room(echo(old(hook), 3 * B.step, 0.35, 0.16, 3, 2200), 1.3, 0.22, 3500), 4 * B.bar)
    film_ = B.tune(4, ["81! - - 79 - 77 - 76 - - 77 - 76 - 72 -", "79! - - 76 - 74 - 71 - - 74 - 76 - 79 -", "76! - - 74 - 72 - 71 - - 72 - 69 - - -", "79! - - 76 - 74 - 72 - - 74 - 76 - - -"], film)
    film_ = around(room(echo(old(hi(film_, 260)), 4 * B.step, 0.35, 0.15, 3, 2200), 2.0, 0.4, 4000), 4 * B.bar)
    r = np.random.default_rng(5); cr = np.zeros(N(4 * B.bar))
    for i in r.integers(0, len(cr) - 200, 330): cr[i:i + 60] += r.normal() * r.uniform(0.2, 1) ** 3 * np.exp(-np.arange(60) / r.uniform(3, 14))
    dust = bell(cr, 3000, 4) + 0.02 * bell(noise(4 * B.bar)[:, 0], 1500, 5)
    warm = B.loop(4, [(b, 0, env(sweep_filter(saws(P[b], B.bar + 0.6, 5, 0.09, 5), 1100, 0.7), adsr(B.bar + 0.6, 0.25, 1, 1, 0.6)), 1) for b in range(4)])
    pad = mix((1, hi(room(chorus(warm), 1.8, 0.3, tail=0), 170)), (0.32, st(dust)))
    hat, sh, snap = lo(sp("hat_snap"), 8000), vc("Mid_ShakerDouble_Up_rr1"), sp("perc_snap")
    groove = B.loop(1, [(0, s, pan(cut(hat, 0.09, 0.05), 0.2), (0.9, 0.3, 0.7, 0.35)[s % 4]) for s in (0, 2, 3, 4, 6, 8, 10, 11, 12, 14, 15)] + [(0, s, pan(cut(sh, 0.12, 0.05), -0.35), 0.55) for s in (2, 6, 10, 14)] + [(0, 12, pan(snap, -0.2), 0.7), (0, 4, pan(snap, -0.2), 0.5)], 0.18)
    br = decode(os.path.join(ROOT, "src", "sonicpi", "loop_breakbeat.flac")) if os.path.isfile(os.path.join(ROOT, "src", "sonicpi", "loop_breakbeat.flac")) else sp("loop_breakbeat")
    br = stretch(br, len(br) / SR / B.bar); brk = room(lo(squeeze(hi(br, 45), 14, 5, 8, 70), 7000, 2), 0.35, 0.10, tail=0)
    V = 476663; q = 106 / 115; bar0 = 240 / 115
    def line(a, b): return part(V, a * bar0, b * bar0, q)
    eyes = part(371224, 7.45, 9.0); night = part(371224, 4.3, 6.6); hum = part(557483, 9.0, 11.6); late = np.zeros(N(4 * B.bar))
    for x, at, g in ((hum, 0, 0.8), (eyes, 24, 1), (night, 44, 1)):
        i = N(at * B.step); x = unit(x)[:len(late) - i]; late[i:i + len(x)] += g * x
    back = np.concatenate([np.zeros(N(max(0, 2 * B.bar - 1.2))), sp("vinyl_rewind")])[:N(2 * B.bar)]
    return B, [chord(c, r) for c, r in zip(P, R)] + [
        cut(room(old(keys(69, 0.8, 1)), 1.3, 0.25, 3500), 2.0, 0.8), hook, pad, film_,
        groove, cut(brk, B.bar, 0.01), rise(B, 2, a=250, b=5000, seed=3), cut(room(lo(mix((1, sp("drum_cymbal_soft")), (0.6, sp("drum_bass_soft")), (0.7, boom(38))), 7000, 2), 1.8, 0.25), 3.6, 1.8),
        cut(sing(line(0, 4), 0.20, 1.6, 4 * B.step, throw=0.12, air=3), 4 * B.bar + 0.5, 0.6), cut(sing(line(4, 8), 0.20, 1.6, 4 * B.step, throw=0.12, air=3), 4 * B.bar + 0.5, 0.6),
        cut(sing(part(V, 2.85, 4.2, q), 0.35, 2.2, 4 * B.step, throw=0.35), 2.8, 1.0), cut(sing(late, 0.35, 2.2, 4 * B.step, throw=0.3, low=130), 4 * B.bar + 0.8, 1.2)], \
        "D minor 9|E minor 7|A minor 9|C major|piano A|melody|dust|old film|hats|break|rise|cymbal|if you want|all night|oh baby|close your eyes"

def neon():
    """Electro with a robot who has fallen in love: A minor, E minor, G, F; guitar, brass and strings from a discotheque."""
    B = Beat(122, 52); P = ([57, 60, 64, 69], [55, 59, 64, 67], [55, 59, 62, 67], [57, 60, 65, 69])
    def chord(c):
        s = 1.2; x = saws(c + [c[0] - 12], s, 7, 0.15); x = env(sweep_filter(x, lambda t: 500 + 5200 * np.minimum(1, t / 0.02) * np.exp(-t / 0.22), 1.1), adsr(s, 0.004, 0.35, 0.25, 0.3))
        return cut(room(chorus(hi(sat(mix((1, x), (0.45, amy(0, c, 0.5, 1.2))), 2.0), 160)), 1.3, 0.18), 1.8, 0.7)
    def lead(m, s, v):
        t = T(s + 0.10); f = hz(m + 0.12 * np.sin(2 * np.pi * 5.5 * t) * np.clip((t - 0.18) / 0.2, 0, 1)); x = saw(f, len(t)) + 0.8 * saw(f * 1.004, len(t), 0.3, 0.3) + 0.5 * saw(f / 2, len(t), 0.1, 0.5)
        x = mix((1, st(x)), (0.7, saws(m, s + 0.10, 5, 0.14)), (0.35, saws(m + 12, s + 0.10, 3, 0.1)))
        return env(sweep_filter(x, 900 + 4500 * v * np.exp(-t / 0.25), 1.8), adsr(s + 0.10, 0.006, 0.5, 0.7, 0.07)) * v
    hook = B.tune(4, ["76! - . 76 . 76 - . 79 - 76 - 74 - 72 -", "71! - . 71 . 71 - . 76 - 74 - 71 - 67 -", "74! - . 74 . 74 - . 76 - 74 - 71 - 67 -", "72! - . 72 . 74 - . 76 - - - 74 - 71 -"], lead)
    hook = around(record(sat(hook, 2.2), B, 0.16, 0.22, 1.4, 4000), 4 * B.bar)
    def strings(m, s, v): return env(sweep_filter(saws(m, s + 0.4, 7, 0.11, 3 + m, vib=0.08), 4200, 0.7), adsr(s + 0.4, 0.06, 1, 1, 0.35)) * v
    disco = B.tune(4, ["72+76+81 - - - - - - - - - - - - - 79 -", "71+76+79 - - - - - - - - - - - - - 76 -", "71+74+79 - - - - - - - - - - - 81 - 83 -", "72+77+81 - - - - - - - 79 - 77 - 76 - 74 -"], strings); disco = around(room(lo(hi(chorus(disco), 300), 7500, 2), 2.0, 0.35), 4 * B.bar)
    G = ([64, 69, 72], [64, 67, 71], [62, 67, 71], [65, 69, 72]); hits = []
    for b in range(4):
        for s, k, g in ((0, 0.22, 1), (2, 0.05, 0.5), (3, 0.05, 0.6), (4, 0.16, 0.9), (6, 0.05, 0.5), (7, 0.10, 0.9), (9, 0.05, 0.5), (10, 0.20, 1), (12, 0.05, 0.6), (13, 0.10, 0.8), (14, 0.05, 0.5), (15, 0.10, 0.8)):
            up = s % 2; x = sum(np.concatenate([np.zeros(N(0.006 * (2 - i if up else i))), string(m, k + 0.12, 0.9 if k > 0.06 else 0.10, 0.85, 0.11, s + 1)])[:N(k + 0.12)] for i, m in enumerate(G[b])); hits.append((b, s, fade(x, 0.10) * g, 1))
    gtr = B.loop(4, hits, 0.1); gtr = bell(bell(highpass(squeeze(gtr, 12, 4, 3, 60).mean(1), 280, 3), 2600, 5, 0.7), 700, -4, 0.7); gtr = room(chorus(pan(gtr, 0.25), 0.002, 0.8, 0.4), 0.7, 0.10, tail=0)
    hat, tam, clap = sp("hat_zild"), vc("Tamb1_Hit_v2_rr1_Mid"), vc("/Claps/Clap_rr1")
    groove = B.loop(1, [(0, s, pan(hi(cut(hat, 0.06, 0.04), 5000), 0.2), (0.7, 0.35, 0.9, 0.35)[s % 4]) for s in range(16)] + [(0, s, pan(hi(cut(tam, 0.2, 0.1), 3500), -0.4), 0.6) for s in (2, 6, 10, 14)], 0.12)
    toms = B.loop(1, [(0, s, pan(room(sat(x, 2), 0.8, 0.7, tail=0.1), p), g) for s, x, p, g in ((4, clap, 0, 0.7), (12, clap, 0, 0.7), (10, sp("drum_tom_hi_hard"), -0.4, 0.6), (13, sp("drum_tom_mid_hard"), 0, 0.6), (14, sp("drum_tom_mid_hard"), 0.2, 0.6), (15, sp("drum_tom_lo_hard"), 0.5, 0.7))])
    J = 369929
    def robots(rows, bars):
        """[rows]: words cut from the recording (from s, to s), the step they begin at, how many steps they last, and the notes they are sung on, spread over them."""
        s = bars * B.bar + 0.3; x = np.zeros(N(s)); notes = []; y = voice(J)
        for a, b, step, long, tune in rows:
            w = y[N(a):N(b)]; w = stretch(w, (b - a) / (long * B.step)); i = N(B.at(0, 0) + step * B.step); w = w[:len(x) - i]; x[i:i + len(w)] += unit(w)
            for k, m in enumerate(tune): notes.append(((step + long * k / len(tune)) * B.step, [m, m - 12] + [c for c in P[int(step + long * k / len(tune)) // 16 % 4]]))
        if notes[0][0] > 0: notes[0] = (0, notes[0][1])
        return robot(eq(x, 3500, 5), notes, s)
    out = lambda x, s: cut(room(echo(chorus(sat(hi(x, 180), 1.8), 0.002, 0.5, 0.4), 3 * B.step, 0.4, 0.2, 3, 3500), 1.4, 0.18), s, 0.6)
    dance = [(8.02, 9.5, 0, 12, (69, 69, 72)), (8.02, 9.5, 16, 12, (67, 67, 71)), (10.66, 12.75, 32, 14, (74, 74, 71, 67)), (8.02, 9.5, 48, 12, (72, 72, 69))]
    light = [(27.15, 29.4, 0, 14, (69, 72, 76, 72)), (13.3, 15.4, 16, 14, (71, 71, 76, 74)), (27.15, 29.4, 32, 14, (67, 71, 74, 71)), (24.75, 26.6, 48, 14, (72, 74, 76, 77))]
    fire = part(444077, 0.0, 4 * 240 / 128, 122 / 128); four_ = 4 * B.bar + 0.3; fire = np.pad(fire, (0, max(0, N(four_) - len(fire))))[:N(four_)]
    fire = mix((0.55, st(robot(eq(fire, 3500, 4), [(i * B.bar, [m + 12 for m in c]) for i, c in enumerate(P)], four_))), (1, sing(fire, 0.3, 2.0, 3 * B.step, throw=0.2)[:len(fire)]))
    return B, [chord(c) for c in P] + [
        room(echo(lead(69, 0.35, 1), 3 * B.step, 0.4, 0.25, 3), 1.2, 0.2, tail=0.5), hook, disco, gtr,
        groove, toms, rise(B, 4, tone=57), cut(room(mix((1, vc("Clash Cymbals 1/")), (0.6, sp("drum_splash_hard")), (0.8, boom())), 2.4, 0.4), 3.8, 2.0),
        out(robots(dance, 4), 4 * B.bar + 0.3), out(fire, 4 * B.bar + 0.3), cut(sing(part(332131, 6.0, 8.0), 0.35, 1.8, 3 * B.step, throw=0.5, low=130), 3.4, 1.0), out(robots(light, 4), 4 * B.bar + 0.3)], \
        "A minor|E minor|G major|F major|lead A|melody|strings|guitar|hats|toms|rise|crash|dance|fire|give it to me|light"

def pulsar():
    """Drum and bass that floats: F major 9, C, A minor 9, G; a grand piano, a broken beat, and a voice that wants away."""
    B = Beat(174, 51); P = ([57, 60, 64, 67], [55, 59, 62, 64], [55, 59, 60, 64], [57, 59, 62, 67])
    def chord(c):
        d = B.bar + 0.5; x = env(sweep_filter(saws([c[0] - 12] + c, d, 5, 0.08), lambda t: 450 + 1700 * np.sin(np.pi * np.minimum(1, t / d)) ** 1.5, 0.8), adsr(d, 0.05, 1, 1, 0.5))
        return cut(room(chorus(hi(mix((1, x), (1.1, ep(c, 1.0, d, 0.7))), 170)), 2.2, 0.35), d, 0.5)
    def keys(m, s, v): return env(st(steinway(m)[:N(s + 0.9)]), adsr(s + 0.9, 0.002, 1.5, 0.35, 0.7)) * v
    hook = B.tune(4, ["76! - - - 72 - 76! - - - 79 - 76 - 72 -", "74! - - - 71 - 74! - - - 76 - 74 - 71 -", "72! - - - 69 - 72! - - - 76 - 72 - 69 -", "71! - - - 67 - 71! - 74 - 76 - 74 - 71 -"], lambda m, s, v: mix((1, keys(m, s, v)), (0.5, keys(m - 12, s, v))) * v)
    hook = around(room(echo(sat(hook, 1.5), 6 * B.step, 0.45, 0.25, 4, 4000), 2.4, 0.35), 4 * B.bar)
    air = B.loop(4, [(b, 0, env(sweep_filter(saws([n + 12 for n in P[b]], B.bar + 0.8, 7, 0.13, 9), 2600, 0.7), adsr(B.bar + 0.8, 0.3, 1, 1, 0.8)), 1) for b in range(4)]); air = room(hi(chorus(air), 350), 3.0, 0.6, tail=0)
    reese = sat(sweep_filter(saws([33, 45], 1.4, 5, 0.26), lambda t: 500 + 420 * np.sin(2 * np.pi * t / (6 * B.step) - 1.2), 1.4), 2.6)
    def brk(name, bars):
        x = sp(name); x = stretch(x, len(x) / SR / (bars * B.bar)); return x[:N(bars * B.bar)]
    amen = brk("loop_amen", 1); amen = room(squeeze(eq(hi(amen, 120), 5000, 3), 14, 6, 6, 50), 0.4, 0.10, tail=0)
    hat, ride = sp("hat_zild"), cut(sp("ride_via"), 0.5, 0.35)
    groove = B.loop(1, [(0, s, pan(hi(cut(hat, 0.05, 0.03), 6000), 0.25), (0.9, 0.3, 0.7, 0.3)[s % 4]) for s in range(16)] + [(0, s, pan(hi(ride, 3500), -0.3), 0.6) for s in (0, 4, 8, 12)] + [(0, s, pan(hi(vc("Mid_ShakerDouble_Down_rr1"), 3000), -0.1), 0.5) for s in (2, 6, 10, 14)], 0.12)
    away = part(684829, 0.0, 4 * 240 / 121 * 0.72 * 1.0 + 0.4, 1.03, -4, fix=0.85); come = part(685129, 0.0, 5.6, 1.03, -4, fix=0.85)
    return B, [chord(c) for c in P] + [
        cut(room(echo(mix((1, fm(69, 0.9, 1, 1.6, 0.5, 0.2)), (0.5, fm(81, 0.9, 2, 1.2, 0.35, 0.12)), (0.6, vibes(69)[:N(0.9)])), 6 * B.step, 0.5, 0.35, 4), 2.2, 0.4), 2.4, 1.0), hook, air, cut(st(reese), 1.3, 0.12),
        groove, cut(amen, B.bar, 0.008), rise(B, 8, tone=53), cut(room(mix((1, vc("Clash Cymbals 1/")), (1.0, boom(29))), 2.4, 0.35), 4.2, 2.0),
        cut(sing(away, 0.38, 3.0, 6 * B.step, throw=0.3), 6.6, 1.0), cut(sing(come, 0.38, 3.0, 6 * B.step, throw=0.3), 6.4, 1.0), cut(sing(part(332129, 16.2, 18.4), 0.35, 2.6, 6 * B.step, throw=0.5, low=130), 4.2, 1.2), cut(sing(part(816250, 0.0, 5.5, 1.0, 0), 0.3, 3.0), 5.6, 1.6)], \
        "F major 9|C major|A minor 9|G major|bell A|piano|air|reese|ride|break|rise|drop|take me|away|waiting|ooh"

def kali():
    """Pachelbel's Canon (1680), gone dancing: marimba, kalimba and harp, and a choir that knows only one word."""
    B = Beat(112, 56); H = ([48, 60, 64, 67], [43, 59, 62, 67], [45, 60, 64, 69], [40, 59, 64, 67], [41, 60, 65, 69], [48, 60, 64, 67], [43, 59, 62, 67], [43, 62, 65, 71])
    mar = lambda m, v=1.0: env(st(marimba(m)[:N(1.1)]), adsr(1.1, 0.001, 0.5, 0.1)) * v
    ks = lambda m, v=1.0: env(st(kalimba(m)[:N(1.2)]), adsr(1.2, 0.001, 0.6, 0.1)) * v
    def bar(b):
        hits = []
        for half in (0, 1):
            h = H[2 * b + half]
            for s, n, g in ((0, 0, 0.9), (0, 2, 0.8), (2, 3, 0.55), (3, 1, 0.7), (5, 2, 0.6), (6, 3, 0.8)): hits.append((0, 8 * half + s, pan(mar(h[n], g), 0.25 * (n - 1.5)), 1))
        n = N(B.bar + 0.9); y = np.zeros((n, 2))
        for _, s, x, g in hits: i = N(B.at(0, s)); y[i:i + len(x)] += x[:n - i]
        return cut(room(y, 0.9, 0.16, tail=0), B.bar + 0.9, 0.8)
    canon = ["76 - - - - - - - 74 - - - - - - -", "72 - - - - - - - 71 - - - - - - -", "69 - - - - - - - 67 - - - - - - -", "69 - - - - - - - 71 - - - 74 - - -"]
    def flute(m, s, v): x = unit(recorder(m)[:N(s + 0.1)]); return env(st(x), adsr(len(x) / SR, 0.03, 2, 0.8, 0.12)) * v
    tune = ["79! . . 76 . . 79 . 74 . . 71 . 74 . .", "76! . . 72 . . 76 . 71 . . 67 . 71 72 .", "77! . . 72 . . 77 . 76 . . 72 . 76 . .", "74! . 76 77 . 76 74 . 71 - - . 74 76 77 ."]
    both_ = lambda m, s, v: mix((1, st(mar(m))), (0.7, st(ks(m))), (0.35, st(mar(m - 12)))) * v
    hook = mix((1, B.tune(4, tune, both_)), (0.42, B.tune(4, tune, lambda m, s, v: flute(m - 12, s + B.step, v)))); hook = around(room(echo(lo(hook, 7000, 2), 3 * B.step, 0.4, 0.2, 3, 3500), 1.4, 0.22), 4 * B.bar)
    run = ["84! 79 76 79 84 79 76 79 83! 79 74 79 83 79 74 79", "84! 81 76 81 84 81 76 81 83! 79 76 79 83 79 76 79", "81! 77 72 77 81 77 72 77 79! 76 72 76 79 76 72 76", "79! 74 71 74 79 74 71 74 77! 74 71 74 79 77 74 71"]
    riff = B.tune(4, run, lambda m, s, v: ks(m, v ** 1.5)); riff = around(room(echo(lo(riff, 7000, 2), 3 * B.step, 0.35, 0.18, 3, 4000), 1.2, 0.18), 4 * B.bar)
    hp = B.loop(4, [(b // 2, 8 * (b % 2) + s, pan(harp(n)[:N(1.8)], 0.3 * (-1) ** i), 0.7) for b in range(8) for i, (s, n) in enumerate(zip((0, 1, 2, 3), H[b][1:] + [H[b][1] + 12]))])
    strings = B.loop(4, [(b // 2, 8 * (b % 2), env(sweep_filter(saws([n + 12 for n in H[b][1:]], 8 * B.step + 0.5, 7, 0.09, 6, vib=0.08), 2600, 0.7), adsr(8 * B.step + 0.5, 0.12, 1, 1, 0.45)), 1) for b in range(8)])
    pad = room(hi(mix((1, chorus(strings)), (0.8, hp)), 220), 2.0, 0.35, tail=0)
    sh, cab, tri = vc("Mid_ShakerDouble_Down_rr1"), vc("/Cabasa/"), vc("Tamb1_Hit_v2_rr1_Mid")
    groove = B.loop(1, [(0, s, pan(hi(sh, 1800), 0.3), (0.55, 0.35, 1.0, 0.4)[s % 4]) for s in range(16)] + [(0, s, pan(cut(tri, 0.25, 0.12), -0.35), 0.55) for s in (4, 12)], 0.15)
    con, qui, bon, agg = vc("Conga_HitN_v3_rr1_Sum"), vc("Quinto_HitFM1_v2_rr1_Sum"), vc("BongoH_Hit1_v3_rr1_Mid"), vc("/Agogo Bells/")
    hands = B.loop(1, [(0, s, pan(con, -0.3), g) for s, g in ((0, 0.7), (3, 0.8), (6, 0.9), (14, 0.7))] + [(0, s, pan(qui, 0.3), g) for s, g in ((4, 0.5), (7, 0.6), (10, 0.9), (11, 0.6))] + [(0, s, pan(bon, 0.1), g) for s, g in ((2, 0.5), (8, 0.6), (12, 0.8), (13, 0.5), (15, 0.6))] + [(0, s, pan(cut(agg, 0.4, 0.2), 0.45), 0.22) for s in (0, 4, 7, 10)], 0.12)
    la0 = voice(505438); q0 = part(505438, 1.30, 1.72)
    f = pitch(np.pad(q0, (0, N(0.6))), 60)
    def la(m, s, v):
        y = np.zeros((N(s + 0.25), 2)); d = len(q0) / SR
        for i, (cents, late, p) in enumerate(((0, 0, 0), (0.09, 0.012, 0.6), (-0.08, 0.021, -0.6), (-12.03, 0.010, 0.2))):
            x = stretch(q0, min(1.6, max(0.35, d / (s + 0.05))), m - f + cents); x = fade(x, min(0.15, len(x) / SR / 3), 0.006); k = N(late); n = min(len(x), len(y) - k); y[k:k + n] += pan(x[:n], p) * (0.5 if i == 3 else 1)
        return y * v
    choir = B.tune(4, ["76 - - - 76 - 74 - 74 - - - 71 - 74 -", "72 - - - 72 - 71 - 71 - - - 67 - 71 -", "69 - - - 69 - 72 - 67 - - - 72 - 76 -", "74 - 72 - 71 - 69 - 71 - - - 74 - - -"], la)
    high = B.tune(4, ["79 - . 79 - 79 81 - 79 - - - - - 74 76", "76 - . 76 - 76 77 - 76 - - - - - 71 72", "77 - . 77 - 77 79 - 76 - - - - - 72 74", "77 - . 76 - 74 77 - 74 - - - - - - -"], la)
    choir, high = [around(room(echo(eq(hi(x, 190), 4000, 3), 3 * B.step, 0.4, 0.14, 3, 3500), 1.8, 0.32), 4 * B.bar) for x in (choir, high)]
    def crowd(x):
        """She says it; four of her sing it, on the canon's chords."""
        pcs = [((0, 4, 7), (7, 11, 2)), ((9, 0, 4), (4, 7, 11)), ((5, 9, 0), (0, 4, 7)), ((7, 11, 2), (7, 11, 2))]; when = [((b * 2 + h) * 8 * B.step, pcs[b][h]) for b in range(4) for h in (0, 1)]
        a = tuned(x, notes=when, much=1.0, slow=0.03); up = tuned(stretch(x, 1, 4), notes=when, much=1.0, slow=0.03); down = tuned(stretch(x, 1, -4), notes=when, much=1.0, slow=0.03)
        return a + 0.55 * np.roll(up, N(0.011)) + 0.45 * np.roll(down, N(0.017))
    return B, [bar(b) for b in range(4)] + [
        room(ks(69), 1.0, 0.2, tail=0.4), hook, pad, riff,
        groove, room(hands, 0.5, 0.12, tail=0), mix((1, rise(B, 2, a=600, b=9000)), (0.5, np.concatenate([np.zeros(N(1.4)), vc("Mark Trees/")[:N(2.8)]]))), cut(room(mix((1, hi(sp("drum_cymbal_soft"), 400)), (0.9, boom(36))), 1.6, 0.2), 3.0, 1.6),
        choir, high, cut(sing(crowd(part(698351, 0.0, 2.1, 1.1)), 0.35, 1.8, 3 * B.step, throw=0.4, low=200), 3.6, 1.0), cut(sing(part(448705, 0.0, 1.2), 0.35, 1.6, 3 * B.step, throw=0.45), 2.2, 0.8)], \
        "C and G|A and E minor|F and C|G major|kalimba A|marimba|harp|kalimbas|shakers|drums|chimes|cymbal|la la la|ooh la la|come on!|hey"

KITS = {"aurora": aurora, "metro": metro, "vinyl": vinyl, "neon": neon, "pulsar": pulsar, "kalimba": kali}
# how loud each pad stands in its kit: its loudest 300 ms, dB under full, pads 1..16 (what cannot be that loud is as loud as it can be)
LOUD = [-17, -17, -17, -17, -16, -15, -20, -17, -24, -20, -19, -15, -10, -10, -10.5, -11]
OWN = {"metro": {10: -15, 9: -26}, "pulsar": {9: -26, 10: -14, 1: -18, 2: -18, 3: -18, 4: -18}, "vinyl": {10: -17, 1: -15, 2: -15, 3: -15, 4: -15}, "kalimba": {1: -16, 2: -16, 3: -16, 4: -16, 8: -19, 9: -22, 15: -12, 16: -13}, "neon": {8: -18}}

def loud(x): m = st(x); w = N(0.3); return 20 * np.log10(max(np.sqrt((m[i:i + w] ** 2).mean()) for i in range(0, max(1, len(m) - w // 2), w // 4)) + 1e-6)

def make(name):
    beat, pads, names = KITS[name](); names = names.split("|"); assert len(pads) == len(names) == 16, (len(pads), len(names))
    out = os.path.join(ROOT, "candidates", name); os.makedirs(out, exist_ok=True); rows = []; size = 0
    for i, (x, label) in enumerate(zip(pads, names)):
        x = st(x)
        if i < 4 or i in (5, 6, 7): x = both(bell, x, 330, -2.5, 0.8)                     # room for the bass's and the voices' middle
        if i != 9: x = desk(unit(x), pb.Limiter(threshold_db=-5, release_ms=60)) if i in (5, 7, 12, 13, 14, 15, 0, 1, 2, 3) else x
        x = unit(x) * db(-1); two = np.abs(x[:, 0] - x[:, 1]).max() > 0.02; y = x if two else x.mean(1, keepdims=True)
        w = wave.open(os.path.join(out, "%02d.wav" % (i + 1)), "wb"); w.setnchannels(y.shape[1]); w.setsampwidth(2); w.setframerate(SR); w.writeframes((y * 32767).astype("<i2").tobytes()); w.close(); size += y.size * 2
        have = loud(x); level = min(1.0, db(OWN.get(name, {}).get(i + 1, LOUD[i]) - have))
        rows.append({"pad": i + 1, "label": label, "seconds": round(len(x) / SR, 2), "loud_dbfs": round(have, 1), "level": round(level, 3)})
        print("%-8s %2d %-14s %5.2f s %s loud %6.1f dBFS  level %.2f" % (name, i + 1, label, len(x) / SR, "two" if two else "one", have, level), flush=True)
    json.dump(rows, open(os.path.join(out, "kit.json"), "w"), indent=1); print("%s: %.1f MB" % (name, size / 1e6))

if __name__ == "__main__":
    for k in sys.argv[1:] or KITS: make(k)
