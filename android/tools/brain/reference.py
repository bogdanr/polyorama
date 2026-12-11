"""UB1: reference outputs of the official encoder (universal-brain 0.1.1, pinned Hub commits) for the
native encoder's host test.

    cap python3 -I android/tools/brain/reference.py         (after constants.py)

Writes to /mnt/nvme0n1p6/hy300/brain/ref/: per case the model input x (4 x n float32 at 200 Hz,
already prepared as the model wants it), the channel positions (4 x 3, MNI metres) and, per size,
the data tokens (4*T x D, channel-major: row c*T + t) and the 4 register tokens (4 x D), all raw
little-endian float32; index.json describes them, index.txt is the same for the C test:
    <case> <nsamples> <x file> <pos file> <size> <dim> <tokens file> <registers file>

Cases: synthetic (zeros, white noise, sines at 6/10/20 Hz with a different amplitude per channel, a
4 s window, standard_1005 positions, unknown positions) and real 8 s windows prepared by the
official processor over the whole recording (an owner recording, 256 Hz µV; one nm000287
recording). Each output is checked against the official wrapper (enc(x, pos) for the tokens,
representation="registers" for the registers); an all-zero window is the exception: the wrapper
counts its data tokens as missing (token_validity) and returns zeros, while the native encoder (and
this reference) encode it like any window.
"""
import json, os, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lab  # noqa: E402

OWNER_START_S = 60.0
MUSE_START_S = 120.0


def synthetic(pos_muse, pos_1005):
    rng = np.random.default_rng(1)
    t = np.arange(lab.WINDOW) / lab.MODEL_HZ
    amps = np.array([0.5, 1.0, 2.0, 4.0])[:, None]
    phase = np.array([0.0, 0.7, 1.9, 3.1])[:, None]
    def sine(f):
        return (amps * np.sin(2 * np.pi * f * t + phase)).astype(np.float32)
    zeros_pos = np.zeros((4, 3))
    return [
        ("zeros", np.zeros((4, lab.WINDOW), np.float32), pos_muse, "all-zero window (the official wrapper returns zeros: no valid data token)"),
        ("noise", rng.standard_normal((4, lab.WINDOW)).astype(np.float32), pos_muse, "white noise, std 1"),
        ("sine6", sine(6.0), pos_muse, "6 Hz sines, amplitudes 0.5/1/2/4 per channel"),
        ("sine10", sine(10.0), pos_muse, "10 Hz sines, amplitudes 0.5/1/2/4 per channel"),
        ("sine20", sine(20.0), pos_muse, "20 Hz sines, amplitudes 0.5/1/2/4 per channel"),
        ("noise4s", rng.standard_normal((4, lab.WINDOW // 2)).astype(np.float32), pos_muse, "white noise, 4 s (8 patches)"),
        ("sine10_1005", sine(10.0), pos_1005, "10 Hz sines at standard_1005 positions"),
        ("noise_unknown", (2.0 * rng.standard_normal((4, lab.WINDOW))).clip(-20, 20).astype(np.float32), zeros_pos,
         "white noise std 2 at unknown positions (all zeros: the learned 'unknown' embedding)"),
    ]


def owner_window(proc, pos_muse):
    import mne
    path = lab.OWNER_RECORDINGS[0]
    eeg, lost = lab.read_muse(path)
    assert not lost.any(), "owner recording 0 is expected to be complete"
    info = mne.create_info(lab.CHANNELS, lab.MUSE_HZ, "eeg")
    raw = mne.io.RawArray(eeg * 1e-6, info, verbose=False)  # MNE wants volts; the scaler removes the unit
    x = proc(raw, starts=[OWNER_START_S], duration=lab.WINDOW_S)["x"][0].numpy().astype(np.float32)
    return ("owner", x, pos_muse, "owner Muse S %s (256 Hz), official processor over the whole recording, window at %.0f s"
            % (os.path.basename(path), OWNER_START_S))


def muse_window(proc):
    from neuralfetch.studies.interaxon2026muse import Interaxon2026Muse
    study = Interaxon2026Muse(path=lab.MUSE_STUDY)
    tl = next(iter(study.iter_timelines()))
    raw = study._load_raw(tl)
    raw.pick(lab.CHANNELS)
    inputs = proc(raw, starts=[MUSE_START_S], duration=lab.WINDOW_S)
    return ("nm000287", inputs["x"][0].numpy().astype(np.float32), inputs["channel_positions"][0].numpy().astype(np.float64),
            "nm000287 %s/%s (128 Hz), official processor over the whole recording, window at %.0f s"
            % (tl["subject"], tl["session"], MUSE_START_S))


def main():
    lab.quiet()
    import torch
    import universal_brain as ub
    const = json.load(open(os.path.join(lab.REF, "constants.json")))
    pos_muse = np.array([const["positions_muse_nm000287"]["mni"][n] for n in lab.CHANNELS])
    pos_1005 = np.array([const["positions_standard_1005"][n] for n in lab.CHANNELS])
    proc = ub.load_processor("tiny", device="eeg", revision=lab.HUB_SHA["tiny"])
    cases = synthetic(pos_muse, pos_1005) + [owner_window(proc, pos_muse), muse_window(proc)]
    index = {"hub": const["hub"], "token_order": "channel-major", "cases": []}
    lines = []
    encs = {s: (lab.load_encoder(s), lab.load_encoder(s, "registers")) for s in lab.HUB_SHA}
    for name, x, pos, note in cases:
        assert np.abs(pos - np.asarray(pos, np.float32)).max() < 1e-6
        entry = {"name": name, "note": note, "nsamples": int(x.shape[1]),
                 "x": lab.save_f32(lab.REF, name + ".x.f32", x), "pos": lab.save_f32(lab.REF, name + ".pos.f32", pos),
                 "x_stats": {"min": float(x.min()), "max": float(x.max()), "std": float(x.std())}, "sizes": {}}
        for size, (enc, enc_r) in encs.items():
            tokens, regs = lab.encode(enc, x[None], pos[None])
            with torch.no_grad():
                xt, pt = torch.from_numpy(x[None]), torch.from_numpy(np.asarray(pos, np.float32)[None])
                off_t = enc(xt, pt).numpy()
                off_r = enc_r(xt, pt).numpy()
            dt, dr = float(np.abs(off_t - tokens).max()), float(np.abs(off_r - regs).max())
            if name != "zeros":
                assert dt < 1e-5 and dr < 1e-5, (name, size, dt, dr)
            dim = tokens.shape[-1]
            entry["sizes"][size] = {
                "dim": dim,
                "tokens": lab.save_f32(lab.REF, "%s.%s.tokens.f32" % (name, size), tokens[0]),
                "registers": lab.save_f32(lab.REF, "%s.%s.registers.f32" % (name, size), regs[0]),
                "official_wrapper_max_diff": {"tokens": dt, "registers": dr},
                "token_rms": float(np.sqrt((tokens ** 2).mean())),
            }
            lines.append("%s %d %s %s %s %d %s %s" % (name, x.shape[1], entry["x"]["file"], entry["pos"]["file"], size, dim,
                                                       entry["sizes"][size]["tokens"]["file"], entry["sizes"][size]["registers"]["file"]))
            print("%-14s %-5s x[%d] tokens %s rms %.3f | official wrapper diff tokens %.1e registers %.1e"
                  % (name, size, x.shape[1], tokens.shape[1:], entry["sizes"][size]["token_rms"], dt, dr))
        index["cases"].append(entry)
    lab.write_json(os.path.join(lab.REF, "index.json"), index)
    with open(os.path.join(lab.REF, "index.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print("wrote %d cases to %s" % (len(cases), lab.REF))


if __name__ == "__main__":
    main()
