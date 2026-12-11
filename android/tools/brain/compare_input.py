"""UB2: how close is BrainInput (one segment, live scaling) to the official preparation (whole recording)?

    cap python3 -I android/tools/brain/compare_input.py [--muse N] [--sizes tiny,small]

For each recording (the owner's 4 Muse S sessions at 256 Hz; N nm000287 recordings at 128 Hz,
upsampled to 256 Hz for BrainInput, as a wall would never see them) and each 8 s window from 10 s
on (every 4 s for the owner, every 20 s for nm000287, up to 40 per recording; no lost sample in the
segment): the official processor's window (MNE over the whole recording) and BrainInput's
(brain_input.py, the numpy twin of BrainInput.kt) go through the official encoder; per window, the
mean cosine of the 64 data tokens and of the 4 registers. Variants: the default chain with live
stats (histogram of the windows prepared so far, as on a wall) and with whole-recording stats
(offline mode: separates the filters from the scaling), the causal notch, the 60 Hz low-pass.
Prints median and p10 per group; writes /mnt/nvme0n1p6/hy300/brain/out/compare_input.json.
"""
import argparse, json, os, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lab  # noqa: E402
import brain_input as bi  # noqa: E402

VARIANTS = {
    "default-live": (bi.Options(), "live"),
    "default-whole": (bi.Options(), "whole"),
    "causal_notch-live": (bi.Options(notch="causal"), "live"),
    "lp60-live": (bi.Options(low_pass=60), "live"),
}


def recordings(n_muse):
    import mne
    import scipy.signal as ss
    out = []
    for p in lab.OWNER_RECORDINGS:
        eeg, lost = lab.read_muse(p)
        info = mne.create_info(lab.CHANNELS, lab.MUSE_HZ, "eeg")
        out.append(dict(group="owner", name=os.path.basename(p), raw256=eeg, lost=lost,
                        mne=mne.io.RawArray(eeg * 1e-6, info, verbose=False), step_s=4))
    if n_muse:
        from neuralfetch.studies.interaxon2026muse import Interaxon2026Muse
        study = Interaxon2026Muse(path=lab.MUSE_STUDY)
        tls = list(study.iter_timelines())
        for i in np.linspace(0, len(tls) - 1, n_muse).astype(int):
            raw = study._load_raw(tls[i])
            raw.pick(lab.CHANNELS)
            raw.load_data()
            assert raw.info["sfreq"] == 128
            x256 = ss.resample_poly(raw.get_data() * 1e6, 2, 1, axis=1)
            out.append(dict(group="nm000287", name="%s/%s" % (tls[i]["subject"], tls[i]["session"]), raw256=x256,
                            lost=np.zeros(x256.shape[1], bool), mne=raw, step_s=20))
    return out


def starts_for(rec, o, max_n=40):
    dur = rec["raw256"].shape[1] / bi.FS
    t, out = o.pre_roll_s, []
    bad = np.concatenate([[0], np.cumsum(rec["lost"])])
    while t + o.window_s + o.look_ahead_s <= dur and len(out) < max_n:
        s = int(round(t * bi.FS))
        a, b = bi.segment_bounds(s, o)
        if bad[b] == bad[a]:
            out.append(t)
        t += rec["step_s"]
    return out


def ours(rec, starts, o, mode):
    d = bi.design(o)
    raw = rec["raw256"]
    ws = [bi.window(raw, int(round(t * bi.FS)), o, d) for t in starts]
    if mode == "whole":
        stats = bi.RobustStats.exact(bi.whole(raw, o, d))
        return np.stack([bi.scale(w, stats) for w in ws])
    stats, done, xs = bi.RobustStats(), -1, []
    for t, w in zip(starts, ws):
        first = int(round(t * lab.MODEL_HZ))
        new = max(0, done + 1 - first)  # samples of this window already counted
        stats.add(w[:, new:])
        done = first + w.shape[1] - 1
        xs.append(bi.scale(w, stats))
    return np.stack(xs)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--muse", type=int, default=8)
    p.add_argument("--sizes", default="tiny,small")
    a = p.parse_args()
    lab.quiet()
    import universal_brain as ub
    proc = ub.load_processor("tiny", device="eeg", revision=lab.HUB_SHA["tiny"])
    const = json.load(open(os.path.join(lab.REF, "constants.json")))
    pos = np.array([const["positions_muse_nm000287"]["mni"][n] for n in lab.CHANNELS], np.float32)
    sizes = a.sizes.split(",")
    encs = {s: lab.load_encoder(s) for s in sizes}
    rows = []
    for rec in recordings(a.muse):
        starts = starts_for(rec, bi.Options())
        if not starts:
            print("%s: no window" % rec["name"])
            continue
        off = proc(rec["mne"], starts=starts, duration=lab.WINDOW_S)["x"].numpy().astype(np.float32)
        P = np.broadcast_to(pos, (len(starts), 4, 3))
        ref = {s: lab.encode(e, off, P) for s, e in encs.items()}
        for vname, (o, mode) in VARIANTS.items():
            x = ours(rec, starts, o, mode)
            for s, e in encs.items():
                t, r = lab.encode(e, x, P)
                ct = lab.cosine_rows(t, ref[s][0]).reshape(len(starts), -1).mean(1)
                cr = lab.cosine_rows(r, ref[s][1]).reshape(len(starts), -1).mean(1)
                xin = lab.cosine_rows(x.reshape(len(starts), -1), off.reshape(len(starts), -1))
                for i, st in enumerate(starts):
                    rows.append(dict(group=rec["group"], rec=rec["name"], start_s=st, variant=vname, size=s,
                                     tokens=float(ct[i]), registers=float(cr[i]), input=float(xin[i])))
        print("%-22s %3d windows: default-live tiny token cos median %.4f" % (rec["name"], len(starts), np.median(
            [r["tokens"] for r in rows if r["rec"] == rec["name"] and r["variant"] == "default-live" and r["size"] == sizes[0]])))
    os.makedirs(lab.OUT, exist_ok=True)
    lab.write_json(os.path.join(lab.OUT, "compare_input.json"), rows)
    print("\n%-9s %-18s %-5s %4s | %-15s | %-15s | %-15s" % ("group", "variant", "size", "n", "tokens med/p10", "registers med/p10", "input med/p10"))
    for g in ("owner", "nm000287"):
        for v in VARIANTS:
            for s in sizes:
                sel = [r for r in rows if r["group"] == g and r["variant"] == v and r["size"] == s]
                if not sel:
                    continue
                f = lambda k: (np.median([r[k] for r in sel]), np.percentile([r[k] for r in sel], 10))
                print("%-9s %-18s %-5s %4d | %.4f / %.4f | %.4f / %.4f | %.4f / %.4f" % (g, v, s, len(sel), *f("tokens"), *f("registers"), *f("input")))


if __name__ == "__main__":
    main()
