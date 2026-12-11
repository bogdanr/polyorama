"""UB2: the model input from raw Muse samples, the numpy twin of core's BrainInput.kt.

    python3 -I android/tools/brain/brain_input.py --kotlin      rewrites core/.../brain/BrainFilters.kt
    cap python3 -I android/tools/brain/brain_input.py --ref     writes the Kotlin test's reference to
                                                                /mnt/nvme0n1p6/hy300/brain/ref/brain_input/
    python3 -I android/tools/brain/brain_input.py --response    gain of the chain at test frequencies

The official preparation (neuralset EegExtractor) works on a whole recording: MNE FIR notch 50/60 Hz
(and harmonics), MNE FIR band-pass 0.1-75 Hz (zero-phase; -6 dB at 0.05 and 84.4 Hz), MNE resample
to 200 Hz, sklearn RobustScaler (median / IQR over the recording), clamp +-20. A wall has only the
last seconds, so BrainInput approximates it on one segment = pre-roll (10 s) + window (8 s) +
look-ahead (0.5 s) of 256 Hz µV:
  1. drift removal: Butterworth high-pass (order 2, 0.05 Hz), causal, started in steady state on the
     segment's first sample, so the pre-roll absorbs its transient;
  2. notch 50 and 60 Hz (iirnotch, Q) and low-pass (Butterworth order 6 at 84 Hz, matching MNE's
     75 Hz FIR; option: 60 Hz), zero-phase: forward-backward biquads with scipy's sosfiltfilt edge
     handling (odd extension of PAD samples, steady-state initial conditions); option: notches
     causal (forward only, settled over the pre-roll) with a narrower notch;
  3. resampling 256 -> 200 Hz: polyphase 25/32 with scipy resample_poly's filter (Kaiser 5.0,
     641 taps at 6400 Hz), output sample m at the window start + m / 200 s;
  4. robust scaling per channel: (x - median) / IQR, from RobustStats (live: a histogram of the
     session's prepared samples; offline: exact quantiles over a whole recording);
  5. clamp +-20.
Filter coefficients are designed here (scipy) and written into BrainFilters.kt (--kotlin).
"""
import argparse, os, sys

import numpy as np
import scipy.signal as ss

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lab  # noqa: E402

FS = 256
UP, DOWN = 25, 32
HALF = 10 * DOWN  # resample_poly: half_len = 10 * max(up, down)
BETA = 5.0
PAD = 128  # sosfiltfilt padlen (0.5 s)
HIST_LO, HIST_W, HIST_N = -1000.0, 0.1, 20000  # live RobustStats: 0.1 µV bins over +-1000 µV

KT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "core", "src", "main", "kotlin", "io", "github",
                  "bogdanr", "polyorama", "core", "brain", "BrainFilters.kt")


class Options:
    def __init__(self, low_pass=75, notch="zero-phase", notch_q=None, high_pass_hz=0.05, high_pass_order=2,
                 pre_roll_s=10.0, look_ahead_s=0.5, window_s=8.0):
        self.low_pass = low_pass
        self.notch = notch
        self.notch_q = notch_q if notch_q is not None else (NOTCH_Q_ZERO if notch == "zero-phase" else NOTCH_Q_CAUSAL)
        self.high_pass_hz = high_pass_hz
        self.high_pass_order = high_pass_order
        self.pre_roll_s, self.look_ahead_s, self.window_s = pre_roll_s, look_ahead_s, window_s

    def label(self):
        return "lp%d-%s-q%g-hp%g" % (self.low_pass, self.notch, self.notch_q, self.high_pass_hz)


NOTCH_Q_ZERO = 35.0
NOTCH_Q_CAUSAL = 90.0
LOW_PASS = {75: (6, 84.0), 60: (6, 60.0)}  # option -> (Butterworth order, cutoff Hz) at 256 Hz


def notch_sos(q):
    rows = []
    for f0 in (50.0, 60.0):
        b, a = ss.iirnotch(f0, q, FS)
        rows.append(np.r_[b / a[0], a / a[0]])
    return np.array(rows)


def design(o):
    order, fc = LOW_PASS[o.low_pass]
    return {
        "hp": ss.butter(o.high_pass_order, o.high_pass_hz, "high", fs=FS, output="sos"),
        "notch": notch_sos(o.notch_q),
        "lp": ss.butter(order, fc, "low", fs=FS, output="sos"),
    }


def kaiser_lowpass():
    """resample_poly's filter for 25/32: firwin(641, 1/32, window=('kaiser', 5.0)) * 25."""
    return ss.firwin(2 * HALF + 1, 1.0 / DOWN, window=("kaiser", BETA)) * UP


H = kaiser_lowpass()


def filter_segment(x, o, d=None):
    """Steps 1-2 on a (4, n) float64 µV segment at 256 Hz."""
    d = d or design(o)
    x = np.asarray(x, np.float64)
    y = np.empty_like(x)
    for c in range(x.shape[0]):
        v = ss.sosfilt(d["hp"], x[c], zi=ss.sosfilt_zi(d["hp"]) * x[c, 0])[0]
        if o.notch == "causal":
            v = ss.sosfilt(d["notch"], v, zi=ss.sosfilt_zi(d["notch"]) * v[0])[0]
            v = ss.sosfiltfilt(d["lp"], v, padlen=PAD)
        else:
            v = ss.sosfiltfilt(np.vstack([d["notch"], d["lp"]]), v, padlen=PAD)
        y[c] = v
    return y


def resample_direct(y, first_in, count):
    """Step 3 as the Kotlin computes it: count samples at 200 Hz from input index first_in of y
    (256 Hz): out[m] = sum_n y[n] * H[(first_in * 25 + m * 32) - 25 n + 320], zero outside y."""
    out = np.zeros((y.shape[0], count))
    for m in range(count):
        u = first_in * UP + m * DOWN
        n = np.arange(max(0, -(-(u - HALF) // UP)), min(y.shape[1] - 1, (u + HALF) // UP) + 1)
        out[:, m] = y[:, n] @ H[u - UP * n + HALF]
    return out


def resample(y, first_in, count):
    """resample_direct through scipy's resample_poly (same filter, same alignment; fast)."""
    if (first_in * UP) % DOWN:
        return resample_direct(y, first_in, count)
    r = ss.resample_poly(y, UP, DOWN, axis=1, window=("kaiser", BETA))
    m0 = first_in * UP // DOWN
    return r[:, m0:m0 + count]


def segment_bounds(start, o):
    """Raw (256 Hz) index range of the segment for a window starting at raw index start."""
    pre, look, win = int(round(o.pre_roll_s * FS)), int(round(o.look_ahead_s * FS)), int(round(o.window_s * FS))
    return start - pre, start + win + look


def window(raw, start, o, d=None):
    """Filtered (4, 1600) µV at 200 Hz of the window starting at raw index start (steps 1-3)."""
    a, b = segment_bounds(start, o)
    if a < 0 or b > raw.shape[1]:
        raise ValueError("segment [%d, %d) outside the recording (%d)" % (a, b, raw.shape[1]))
    y = filter_segment(raw[:, a:b], o, d)
    return resample(y, start - a, int(round(o.window_s * lab.MODEL_HZ)))


def whole(raw, o, d=None):
    """Steps 1-3 over a whole recording (offline mode): 200 Hz samples from raw index 0."""
    y = filter_segment(raw, o, d)
    return resample(y, 0, (raw.shape[1] - 1) * UP // DOWN + 1)


class RobustStats:
    """Median / IQR per channel: exact (offline) or from a 0.1 µV histogram (live)."""

    def __init__(self, channels=4):
        self.hist = np.zeros((channels, HIST_N + 2), np.int64)  # [underflow, bins..., overflow]
        self.fixed = None

    @staticmethod
    def exact(y):
        q25, med, q75 = np.percentile(y, [25, 50, 75], axis=1)
        iqr = q75 - q25
        iqr[iqr == 0] = 1.0
        s = RobustStats(y.shape[0])
        s.fixed = (med, iqr)
        return s

    def add(self, y):
        idx = np.floor((np.asarray(y, np.float64) - HIST_LO) / HIST_W).astype(np.int64) + 1
        idx = np.clip(idx, 0, HIST_N + 1)
        for c in range(y.shape[0]):
            self.hist[c] += np.bincount(idx[c], minlength=HIST_N + 2)

    def quantile(self, c, q):
        h = self.hist[c]
        n = h.sum()
        r = q * (n - 1)  # rank, as numpy's linear percentile
        cum = np.cumsum(h)
        i = int(np.searchsorted(cum, r, side="right"))  # first bin whose cumulative count exceeds r
        below = cum[i - 1] if i > 0 else 0
        if i == 0:
            return HIST_LO
        if i == HIST_N + 1:
            return HIST_LO + HIST_N * HIST_W
        return HIST_LO + (i - 1 + (r - below + 0.5) / h[i]) * HIST_W

    def stats(self):
        if self.fixed is not None:
            return self.fixed
        med = np.array([self.quantile(c, 0.5) for c in range(self.hist.shape[0])])
        iqr = np.array([self.quantile(c, 0.75) - self.quantile(c, 0.25) for c in range(self.hist.shape[0])])
        iqr[iqr <= 0] = 1.0
        return med, iqr


def scale(y, stats, clamp=20.0):
    med, iqr = stats.stats()
    return np.clip((y - med[:, None]) / iqr[:, None], -clamp, clamp).astype(np.float32)


# --- Kotlin coefficients -----------------------------------------------------------------------------

def kotlin():
    def arr(sos):
        return "arrayOf(\n" + ",\n".join("        doubleArrayOf(%s)" % ", ".join(repr(float(v)) for v in row) for row in sos) + ",\n    )"
    hp = ss.butter(2, 0.05, "high", fs=FS, output="sos")
    body = [
        "package io.github.bogdanr.polyorama.core.brain",
        "",
        "// GENERATED by android/tools/brain/brain_input.py --kotlin. Do not edit by hand.",
        "",
        "/** Biquad sections [b0, b1, b2, a0, a1, a2] (a0 = 1) of BrainInput's filters at 256 Hz (scipy designs). */",
        "internal object BrainFilters {",
        "    /** Drift removal: Butterworth high-pass, order 2, 0.05 Hz (causal). */",
        "    val HIGH_PASS: Array<DoubleArray> = " + arr(hp),
        "    /** iirnotch 50 Hz and 60 Hz, Q %g (zero-phase, forward-backward). */" % NOTCH_Q_ZERO,
        "    val NOTCH_ZERO_PHASE: Array<DoubleArray> = " + arr(notch_sos(NOTCH_Q_ZERO)),
        "    /** iirnotch 50 Hz and 60 Hz, Q %g (causal option). */" % NOTCH_Q_CAUSAL,
        "    val NOTCH_CAUSAL: Array<DoubleArray> = " + arr(notch_sos(NOTCH_Q_CAUSAL)),
        "    /** Low-pass matching MNE's 75 Hz FIR (-6 dB at 84 Hz): Butterworth order 6 at 84 Hz, forward-backward. */",
        "    val LOW_PASS_75: Array<DoubleArray> = " + arr(ss.butter(*LOW_PASS[75], "low", fs=FS, output="sos")),
        "    /** Option: Butterworth order 6 at 60 Hz, forward-backward (like the 128 Hz pretraining Muse data). */",
        "    val LOW_PASS_60: Array<DoubleArray> = " + arr(ss.butter(*LOW_PASS[60], "low", fs=FS, output="sos")),
        "}",
        "",
    ]
    with open(KT, "w") as f:
        f.write("\n".join(body))
    print("wrote", os.path.abspath(KT))


# --- reference for the Kotlin test -------------------------------------------------------------------

def reference():
    """A raw 256 Hz segment (owner recording + a synthetic part) and BrainInput's outputs for it."""
    out = os.path.join(lab.REF, "brain_input")
    os.makedirs(out, exist_ok=True)
    eeg, lost = lab.read_muse(lab.OWNER_RECORDINGS[0])
    n = int(round(40 * FS))
    raw = eeg[:, :n].copy()
    t = np.arange(n) / FS
    raw[1] += 30 * np.sin(2 * np.pi * 50 * t) + 0.5 * t  # hum + drift on AF7
    raw = raw.astype(np.float32).astype(np.float64)  # what the Kotlin test reads
    cases = []
    for o in (Options(), Options(low_pass=60), Options(notch="causal")):
        d = design(o)
        start = int(round(12 * FS))
        w = window(raw, start, o, d).astype(np.float32).astype(np.float64)  # BrainInput.kt keeps floats
        live = RobustStats()
        live.add(w)
        exact = RobustStats.exact(whole(raw, o, d).astype(np.float32).astype(np.float64))
        cases.append((o, w, live, exact, scale(w, live), scale(w, exact)))
    lines = ["raw raw.f32 4 %d" % n, "start %d" % int(round(12 * FS))]
    lab.save_f32(out, "raw.f32", raw)
    for i, (o, w, live, exact, sl, se) in enumerate(cases):
        tag = "c%d" % i
        lab.save_f32(out, tag + ".window.f32", w)
        lab.save_f32(out, tag + ".live.f32", sl)
        lab.save_f32(out, tag + ".exact.f32", se)
        ml, il = live.stats()
        me, ie = exact.stats()
        lines.append("case %s lowpass=%d notch=%s" % (tag, o.low_pass, o.notch))
        lines.append("  live_median %s" % " ".join(repr(float(v)) for v in ml))
        lines.append("  live_iqr %s" % " ".join(repr(float(v)) for v in il))
        lines.append("  exact_median %s" % " ".join(repr(float(v)) for v in me))
        lines.append("  exact_iqr %s" % " ".join(repr(float(v)) for v in ie))
    with open(os.path.join(out, "index.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print("wrote %s (%d cases)" % (out, len(cases)))


def response():
    n = FS * 120
    t = np.arange(n) / FS
    for f in (0.02, 0.05, 0.1, 0.2, 0.5, 1, 10, 30, 45, 49, 49.5, 50, 50.5, 51, 55, 59.5, 60, 60.5, 70, 75, 80, 84, 90, 94):
        row = []
        for o in (Options(), Options(notch="causal"), Options(low_pass=60)):
            x = np.tile(np.sin(2 * np.pi * f * t), (4, 1))
            y = resample(filter_segment(x, o), 0, (n - 1) * UP // DOWN + 1)[0]
            seg = y[len(y) // 4: 3 * len(y) // 4]
            tt = np.arange(len(y))[len(y) // 4: 3 * len(y) // 4] / 200.0
            row.append(2 * abs(np.mean(seg * np.exp(-2j * np.pi * f * tt))))
        print("%6.2f Hz  default %.3f  causal-notch %.3f  lp60 %.3f" % (f, *row))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--kotlin", action="store_true")
    p.add_argument("--ref", action="store_true")
    p.add_argument("--response", action="store_true")
    a = p.parse_args()
    if a.kotlin:
        kotlin()
    if a.ref:
        reference()
    if a.response:
        response()


if __name__ == "__main__":
    main()
