#!/usr/bin/env python3
"""The six kits of the starting songs (tools/vms/songs.py), made on this computer with studio.py: sixteen sounds each, to be played.

    starters.py [kit ...]       makes candidates/<kit>/NN.wav + kit.json; `kits.py push <wall> <kit>` puts them on a wall
    starters.py words           a speech model writes down what it hears on each word's pad (needs faster_whisper)

A pad is ONE sound, as on any professional sampler: it begins at once, is over soon, stands alone, and has no room and no
echo in it: those are the instrument's own knob ("Space"). No loops, no phrases, no tunes: a tune is written in steps, with
the one note of pad 5 played higher and lower. [make] refuses whatever is longer than its place allows.
Every kit has the same thing at the same place, so a hand knows it:

     13 14 15 16   a woman's voice: a word or a short call each
      9 10 11 12   the song's four chords, short
      5 a note, A     6 7 percussion     8 a crash
      1 kick          2 snare            3 clap        4 hat

All six songs are on the white keys.
"""
import json, os, sys, wave
from studio import *

def one(x, s, end=0.03):
    """[x] as one sound of [s] seconds at most, one channel."""
    x = np.asarray(x, float); x = x if x.ndim == 1 else x.mean(1); return unit(cut(x[:N(s)], min(s, len(x) / SR), min(end, s / 2)))
def lay(*xs):
    """Sounds struck together: (level, sound) ..., one channel."""
    n = max(len(x) for _, x in xs); y = np.zeros(n)
    for g, x in xs: x = unit(x if x.ndim == 1 else x.mean(1)); y[:len(x)] += g * x
    return y
def body(m, s, drop=2.0, fall=0.03):
    """The low part of a drum: a tone that falls into its note."""
    t = T(s); return np.sin(2 * np.pi * np.cumsum(hz(m) * (1 + drop * np.exp(-t / fall))) / SR) * np.exp(-t / (s / 4))
def crack(s, a=1500, b=9000): t = T(s); return lowpass(highpass(noise(s)[:, 0], a), b) * np.exp(-t / (s / 5))
def wires(s, tone=54.5, snap=1.0):
    """A drum machine's snare: two tones that fall a little, and the wires under them, which ring longer."""
    t = T(s); skin = lay((1, body(tone, s * 0.7, 0.5, 0.012)), (0.6, body(tone + 9, s * 0.5, 0.3, 0.01)))
    w = highpass(noise(s)[:, 0], 1800, 2) * (0.9 * np.exp(-t / (s / 4.5)) + 0.6 * np.exp(-t / 0.008)); return lay((0.9, skin), (snap, lowpass(w, 11500)))
def click(x, much=0.35): return lay((1, x), (much, crack(0.012, 2500, 9000)))
def claps(hard=1.6): return drive(highpass(lay((1, vc("/Claps/Clap_rr1")), (0.5, crack(0.18, 900, 7000))), 500), hard)
def hat(x, s, low=5000): return one(highpass(x, low), s, s * 0.6)
def metal(s, ring, f=1.0, hiss=0.5, low=6500):
    """A drum machine's cymbal: six square waves that agree on nothing, and hiss; [ring] s until it has gone."""
    t = T(s); m = sum(np.sign(np.sin(2 * np.pi * h * f * t + i)) for i, h in enumerate((205.3, 304.4, 369.6, 522.7, 540.0, 800.0)))
    m = highpass(m, low, 3); return lay((1, unit(m) * np.exp(-t / (ring / 4))), (hiss, highpass(noise(s)[:, 0], low + 1000) * np.exp(-t / (ring / 5))))

def word(n, a, b, notes=None, tune=0.0, most=1.1, late=0.10):
    """What is said or sung in recording [n] from about [a] to [b] s, cut where it is quietest, dry. [notes]: the pitch classes a sung one is put right to."""
    x = voice(n); lo_ = max(0, N(a - 0.05)); x = x[lo_:N(b + late)]; w = N(0.006); e = np.sqrt(np.convolve(x ** 2, np.ones(w) / w, "same")); top = e.max(); at = N(a) - lo_
    i = int(np.argmin(e[:at + N(0.05)])); i += int(np.argmax(e[i:] > top * db(-30)))
    z = max(i + 1, len(x) - N(late + 0.05)); j = z + int(np.argmin(e[z:])); loud_ = np.where(e[i:j] > top * db(-34))[0]; j = i + int(loud_[-1]) + 1
    x = x[max(0, i - N(0.003)):j]
    if tune: x = stretch(x, 1, tune)
    if notes: x = tuned(x, notes=[(0, notes)], much=1.0, slow=0.03)
    x = bell(bell(bell(highpass(x, 130, 3), 330, -3, 0.8), 3200, 2, 1.0), 9500, 4, 1.0)
    x = drive(squeeze(squeeze(x, 14, 4, 3, 70), 6, 3, 1, 50).mean(1), 1.3)
    return one(fade(x, 0.03, 0.002), most, 0.08)

def aurora():
    """House with a disco heart: A minor 9, C, G, F."""
    def chord(c, r): return drive(highpass(lay((1, ep(c, 0.30, 0.5)), (0.9, env(sweep_filter(saws(c, 0.5, 7, 0.10).mean(1), lambda t: 700 + 5200 * np.exp(-t / 0.10), 0.9), adsr(0.5, 0.002, 0.2, 0.15, 0.06))), (0.6, steinway(c[-1])[:N(0.4)])), 170), 1.8)
    def lead():
        t = T(0.4); x = saws(69, 0.4, 5, 0.08).mean(1) + 0.7 * saws(57, 0.4, 3, 0.05).mean(1); return env(sweep_filter(x, 700 + 5200 * np.exp(-t / 0.12), 1.6), adsr(0.4, 0.002, 0.22, 0.35, 0.05))
    return [one(drive(click(lay((1, sp("bd_haus")), (0.6, body(33, 0.32)))), 2.2), 0.32), one(drive(lay((1, wires(0.26)), (0.5, sp("drum_snare_hard"))), 1.6), 0.26, 0.08), one(claps(), 0.24, 0.1), hat(lay((1, sp("hat_zild")[:N(0.12)]), (0.6, metal(0.12, 0.10))), 0.1)] + [
        one(lead(), 0.4), hat(lay((0.7, sp("drum_cymbal_open")[:N(0.42)]), (1, metal(0.42, 0.55, 1.05))), 0.4, 5500), one(bell(vc("BongoH_Hit1_v3_rr1_Mid"), 2500, 3), 0.25), one(highpass(lay((1, vc("Clash Cymbals 1/")), (0.6, sp("drum_splash_hard"))), 250), 1.5, 1.1)] + [
        one(chord(c, 0), 0.5, 0.08) for c in ([55, 59, 60, 64], [55, 59, 60, 64], [57, 59, 62, 67], [57, 60, 64, 65])] + [
        word(645479, 2.88, 4.0, (9, 0, 4, 7)), word(645479, 4.70, 5.6, (9, 0, 4, 7)), word(816250, 0.0, 0.95, (9, 0, 4), most=0.9), word(132685, 0.0, 0.8)], \
        "kick|snare|clap|hat|lead A|open hat|bongo|crash|A minor|C major|G major|F major|I want it|all yours|ooh|let's go"

def metro():
    """Techno: metal, one line, and somebody very close."""
    def chord(c): return drive(highpass(env(sweep_filter(saws(c + [n + 12 for n in c], 0.42, 5, 0.12).mean(1), lambda t: 900 + 3600 * np.exp(-t / 0.12), 0.9), adsr(0.42, 0.002, 0.2, 0.3, 0.07)), 280, 3), 1.9)
    t = T(0.3); acid = drive(env(sweep_filter(saw(hz(69), len(t)), 300 + 4600 * np.exp(-t / 0.07), 5.0), adsr(0.3, 0.002, 0.16, 0.2, 0.03)), 3)
    return [one(drive(lay((0.7, sp("bd_haus")), (1, body(32, 0.38, 3.4, 0.022))), 3.2), 0.36), one(drive(lay((1, sp("elec_mid_snare")), (0.7, crack(0.16, 2500, 11000))), 2), 0.22, 0.08), one(lowpass(drive(lay((1, claps(3)), (0.8, crack(0.2, 1100, 7000))), 2), 9000), 0.2, 0.08), hat(metal(0.1, 0.07, 1.3, 0.4), 0.09)] + [
        one(acid, 0.3), hat(lay((1, metal(0.5, 0.8, 1.5, 0.25, 4500)), (0.5, sp("ride_tri")[:N(0.5)])), 0.48, 3500), one(bell(highpass(sp("tabla_ke2"), 700), 4000, 6), 0.1), one(drive(lay((1, sp("perc_impact1")), (0.8, body(29, 1.0, 1.5, 0.06)), (0.5, crack(0.5, 1500, 9000)), (0.4, vc("Clash Cymbals 1/")[:N(1.1)])), 2.0), 1.1, 0.7)] + [
        one(chord(c), 0.42, 0.06) for c in ([57, 60, 64], [57, 60, 67], [57, 60, 65], [55, 59, 62])] + [
        word(631575, 0.0, 1.02), word(631575, 10.14, 10.95, (9, 0, 4, 7)), word(631575, 1.26, 2.10), word(696770, 0.0, 0.25)], \
        "kick|snare|clap|hat|acid A|ride|tick|impact|A minor|A minor 7|F major|G major|call me|contact|text me|yes"

def vinyl():
    """Hip-hop: dust, an electric piano, and her."""
    old = lambda x: lowpass(drive(x, 2.0), 6500, 2)
    def chord(c): return highpass(lowpass(drive(lay((1, ep(c, 0.8, 1.1, 0.62)), (0.3, sum(vibes(m + 12)[:N(1.0)] for m in c[1:]))), 1.8), 4200, 2), 130)
    return [one(old(lay((1, sp("bd_fat")), (0.7, body(33, 0.32, 1.4)), (0.15, crack(0.03, 1500, 6000)))), 0.32), one(old(lay((1, vc("snare1_fff_rr1")), (0.8, sp("sn_dolf")), (0.6, body(54, 0.12, 0.8)))), 0.3, 0.12), one(lay((1, sp("perc_snap")), (0.5, claps(1.2))), 0.2, 0.08), one(lowpass(highpass(sp("hat_snap"), 3000), 9000, 2), 0.1, 0.05)] + [
        one(old(lay((1, ep([69], 0.6, 0.9, 0.85)), (0.5, ep([57], 0.6, 0.9, 0.7)), (0.35, vibes(69)[:N(0.9)]))), 0.8, 0.3), one(highpass(sp("drum_cymbal_pedal"), 2500), 0.25, 0.1), one(sp("vinyl_scratch"), 0.27), one(lowpass(sp("drum_cymbal_soft"), 8000, 2), 0.95, 0.6)] + [
        one(chord(c), 1.05, 0.25) for c in ([53, 57, 60, 64], [55, 59, 62, 67], [55, 60, 64, 71], [55, 59, 62, 64])] + [
        word(557483, 12.80, 13.50), word(371224, 4.78, 5.40, (9, 0, 2, 4, 7)), word(687234, 6.38, 7.86), word(572603, 0.0, 0.7)], \
        "kick|snare|snap|hat|keys A|pedal hat|scratch|cymbal|D minor 9|E minor 7|A minor 9|C major|oh yeah|darling|I love you|mm"

def neon():
    """Electro, from a discotheque in 1984."""
    def chord(c): return drive(highpass(lay((1, env(sweep_filter(saws(c + [c[0] - 12], 0.5, 7, 0.12).mean(1), lambda t: 600 + 6000 * np.minimum(1, t / 0.012) * np.exp(-t / 0.18), 1.1), adsr(0.5, 0.003, 0.25, 0.3, 0.08))), (0.5, amy(0, c, 0.35, 0.5))), 160), 2.0)
    t = T(0.42); lead = env(sweep_filter(saw(hz(69), len(t)) + 0.8 * saw(hz(69.07), len(t), 0.3, 0.3) + 0.5 * saw(hz(57), len(t), 0.1, 0.5), 900 + 5000 * np.exp(-t / 0.2), 1.8), adsr(0.42, 0.003, 0.4, 0.6, 0.05))
    return [one(drive(lay((1, sp("bd_klub")), (0.6, body(33, 0.36))), 2.2), 0.36), one(drive(lay((1, sp("elec_snare")), (0.9, crack(0.34, 700, 9000)), (0.7, body(56, 0.16, 0.8))), 1.8), 0.32, 0.06), one(drive(lay((0.8, claps(2)), (1, crack(0.24, 900, 6000))), 1.8), 0.24, 0.1), hat(metal(0.12, 0.09, 1.0, 0.7), 0.1)] + [
        one(lead, 0.42), one(drive(lay((1, sp("drum_tom_hi_hard")), (0.7, body(45, 0.35, 1.2, 0.05))), 1.8), 0.4, 0.15), one(highpass(vc("Tamb1_Hit_v2_rr1_Mid"), 2500), 0.2, 0.1), one(highpass(lay((1, vc("Clash Cymbals 1/")), (0.8, sp("drum_splash_hard"))), 300), 1.5, 1.1)] + [
        one(chord(c), 0.5, 0.06) for c in ([57, 60, 64, 69], [55, 59, 64, 67], [55, 59, 62, 67], [57, 60, 65, 69])] + [
        word(332131, 6.0, 7.6), word(687234, 1.92, 3.05), word(241581, 0.0, 0.6), word(444077, 0.0, 1.0, (9, 0, 4))], \
        "kick|snare|clap|hat|lead A|tom|tambourine|crash|A minor|E minor|G major|F major|give it to me|I love you|let's go|aah"

def pulsar():
    """Drum and bass that floats: F major 9, C, A minor 9, G."""
    def chord(c): return highpass(lay((1, ep(c, 0.6, 0.95, 0.7)), (0.5, env(sweep_filter(saws(c, 0.95, 5, 0.07).mean(1), lambda t: 500 + 2600 * np.exp(-t / 0.25), 0.8), adsr(0.95, 0.004, 0.5, 0.25, 0.3)))), 170)
    return [one(drive(click(bell(lay((0.8, sp("bd_haus")), (1, body(34, 0.26, 2.4, 0.02))), 260, -5, 0.7)), 2.4), 0.26), one(drive(lay((1, wires(0.22, 56, 1.1)), (0.6, sp("drum_snare_hard")), (0.4, vc("snare1_fff_rr1"))), 2.2), 0.22, 0.08), one(claps(1.8), 0.18, 0.08), hat(lay((1, sp("drum_cymbal_closed")[:N(0.1)]), (0.7, metal(0.1, 0.07, 1.2))), 0.08, 6000)] + [
        one(bell(lay((1, steinway(69)[:N(0.9)]), (0.35, steinway(81)[:N(0.9)]), (0.4, ep([69], 0.7, 0.9, 0.8))), 3500, 4), 0.85, 0.3), hat(lay((1, sp("drum_cymbal_soft")[:N(0.5)]), (0.7, metal(0.5, 0.7, 1.7, 0.2, 4000))), 0.48, 3500), one(sp("elec_wood"), 0.2, 0.1), one(highpass(vc("Clash Cymbals 1/"), 300), 1.5, 1.1)] + [
        one(chord(c), 0.95, 0.25) for c in ([57, 60, 64, 67], [55, 59, 62, 64], [55, 59, 60, 64], [57, 59, 62, 67])] + [
        word(698354, 29.98, 31.24, (9, 0, 4, 7)), word(332129, 16.50, 17.75), word(698355, 6.40, 7.12, (9, 0, 4)), word(816250, 0.0, 0.95, (9, 0, 4), most=0.9)], \
        "kick|snare|clap|hat|piano A|ride|wood|crash|F major 9|C major|A minor 9|G major|deja vu|waiting for you|known|ooh"

def kali():
    """Wood, skin and a crowd of one."""
    def chord(c): return highpass(lay((1, lay(*[(1, marimba(m)[:N(0.8)]) for m in c])), (0.6, kalimba(c[-1])[:N(0.8)]), (0.9, ep([m for m in c if m > 50], 0.6, 0.8, 0.6))), 110)
    return [one(drive(lay((1, vc("Cajon_hit1_fff_rr1")), (0.8, body(34, 0.28, 1.2))), 1.5), 0.3), one(lay((1, vc("Darbuka_3_hit_vl2_rr1")), (0.8, crack(0.12, 1800, 9000))), 0.2, 0.08), one(claps(1.2), 0.22, 0.1), hat(vc("Mid_ShakerDouble_Down_rr1"), 0.1, 3000)] + [
        one(kalimba(69), 0.9, 0.4), one(vc("Conga_HitN_v3_rr1_Sum"), 0.35), one(vc("BongoH_Hit1_v3_rr1_Mid"), 0.25), one(highpass(sp("drum_cymbal_soft"), 500), 0.95, 0.6)] + [
        one(env(chord(c), adsr(0.8, 0.001, 0.5, 0.1)), 0.8, 0.2) for c in ([48, 60, 64, 67], [43, 59, 62, 67], [45, 60, 64, 69], [41, 60, 65, 69])] + [
        word(639864, 0.0, 0.6), word(698351, 0.0, 1.0), word(242640, 0.0, 0.9), word(419161, 3.06, 4.0, (9, 0, 4, 7), most=0.9)], \
        "kick|snare|claps|shaker|kalimba A|conga|bongo|cymbal|C major|G major|A minor|F major|hey|come on|yes|ooh"

KITS = {"aurora": aurora, "metro": metro, "vinyl": vinyl, "neon": neon, "pulsar": pulsar, "kalimba": kali}
# no pad is longer than its place allows, s, pads 1..16
MOST = [0.4, 0.4, 0.3, 0.15, 0.9, 0.5, 0.4, 1.5] + [1.1] * 4 + [1.1] * 4
# how loud each pad stands in its kit: the loudest 50 ms, dB under full (what cannot be that loud is as loud as it can be)
LOUD = [-7, -10, -11, -18, -11, -17, -15, -14, -9, -9, -9, -9, -9, -9, -9, -9]

def loud(x): w = N(0.05); return 10 * np.log10(max((x[i:i + w] ** 2).sum() / w for i in range(0, max(1, len(x) - w // 2), w // 4)) + 1e-9)

def make(name):
    pads, names = KITS[name](); names = names.split("|"); assert len(pads) == len(names) == 16, (len(pads), len(names))
    out = os.path.join(ROOT, "candidates", name); os.makedirs(out, exist_ok=True); rows = []; size = 0
    for i, (x, label) in enumerate(zip(pads, names)):
        s = len(x) / SR; first = int(np.argmax(np.abs(x) > db(-30))) / SR
        assert x.ndim == 1 and s <= MOST[i] + 0.005 and first < 0.016, (name, i + 1, label, round(s, 2), "s, begins after", round(first * 1000), "ms")
        if i >= 8: x = desk(x, pb.Limiter(threshold_db=-4, release_ms=60)).mean(1)
        x = unit(x) * db(-1)
        w = wave.open(os.path.join(out, "%02d.wav" % (i + 1)), "wb"); w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes((x * 32767).astype("<i2").tobytes()); w.close(); size += x.size * 2
        have = loud(x); level = min(1.0, db(LOUD[i] - have)); rows.append({"pad": i + 1, "label": label, "seconds": round(s, 2), "loud_dbfs": round(have, 1), "level": round(level, 3)})
        print("%-8s %2d %-16s %5.2f s  begins %4.1f ms  loud %6.1f dBFS  level %.2f" % (name, i + 1, label, s, first * 1000, have, level), flush=True)
    json.dump(rows, open(os.path.join(out, "kit.json"), "w"), indent=1); print("%s: %.2f MB" % (name, size / 1e6))

def words():
    from faster_whisper import WhisperModel
    m = WhisperModel("small.en", device="cpu", compute_type="int8")
    for k in KITS:
        for r in json.load(open(os.path.join(ROOT, "candidates", k, "kit.json")))[12:]:
            x = decode(os.path.join(ROOT, "candidates", k, "%02d.wav" % r["pad"])); x = np.pad(lowpass(x, 7500)[::3], 8000); print("%-8s %2d %-16s heard: %s" % (k, r["pad"], r["label"], " ".join(s.text.strip() for s in m.transcribe(x.astype("float32"))[0])), flush=True)

if __name__ == "__main__":
    if sys.argv[1:] == ["words"]: words()
    else:
        for k in sys.argv[1:] or KITS: make(k)
