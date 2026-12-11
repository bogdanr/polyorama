"""UB1: every constant the native encoder needs, measured through the official code (not read off it).

    cap python3 -I android/tools/brain/constants.py        -> /mnt/nvme0n1p6/hy300/brain/ref/constants.json

- Muse channel positions (MNI305, metres) as the model saw them in pretraining: a recording of
  Interaxon2026Muse (NEMAR nm000287) loaded by its neuralfetch study class (read_raw_bids, the shared
  electrodes.tsv) and passed through the official processor's ChannelPositions (coord_frame "mni").
  Checked on several recordings: the dataset ships one coordinate set for everyone.
- The same four names from MNE's standard_1005 montage through the same ChannelPositions path.
- The time coordinate (seconds) of each of the 16 patches of an 8 s window (TimeInSeconds,
  token_time "center"), read from the model's own module.
- The token order (channel-major or time-major), found by perturbing one patch and looking at which
  row of the encoder's input sequence moves.
"""
import glob, json, os, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lab  # noqa: E402


def muse_positions(proc, n_check=6):
    from neuralfetch.studies.interaxon2026muse import Interaxon2026Muse
    study = Interaxon2026Muse(path=lab.MUSE_STUDY)
    timelines = list(study.iter_timelines())
    picks = [timelines[i] for i in np.linspace(0, len(timelines) - 1, n_check).astype(int)]
    seen = []
    for tl in picks:
        raw = study._load_raw(tl)
        raw.pick(lab.CHANNELS)
        inputs = proc(raw, starts=[0.0], duration=lab.WINDOW_S)
        seen.append((tl, raw.ch_names, inputs["channel_positions"][0].numpy().astype(np.float64)))
    names = seen[0][1]
    assert names == lab.CHANNELS, names
    spread = max(float(np.abs(p - seen[0][2]).max()) for _, _, p in seen)
    # the head-frame positions read_raw_bids gave (before the MNI transform), for the record
    raw = study._load_raw(picks[0])
    head = {ch["ch_name"]: [float(v) for v in ch["loc"][:3]] for ch in raw.info["chs"] if ch["ch_name"] in lab.CHANNELS}
    elec = sorted(glob.glob(os.path.join(study.bids_root, "sub-*", "ses-*", "eeg", "*electrodes.tsv")))
    coordsys = sorted(glob.glob(os.path.join(study.bids_root, "sub-*", "ses-*", "eeg", "*coordsystem.json")))
    distinct = {open(p).read() for p in elec}
    return {
        "mni": {n: [float(v) for v in seen[0][2][i]] for i, n in enumerate(names)},
        "checked_recordings": ["%s/%s" % (tl["subject"], tl["session"]) for tl, _, _ in seen],
        "max_difference_m": spread,
        "head_frame": head,
        "electrodes_tsv_files": len(elec),
        "electrodes_tsv_distinct": len(distinct),
        "electrodes_tsv": next(iter(distinct)) if len(distinct) == 1 else None,
        "coordsystem_json": open(coordsys[0]).read() if coordsys else None,
    }


def standard_1005_positions(proc):
    import mne
    info = mne.create_info(lab.CHANNELS, lab.MUSE_HZ, "eeg")
    rng = np.random.default_rng(0)
    raw = mne.io.RawArray(rng.standard_normal((4, lab.MUSE_HZ * 60)) * 1e-5, info, verbose=False)
    raw.set_montage("standard_1005")
    pos = proc(raw, starts=[0.0], duration=lab.WINDOW_S)["channel_positions"][0].numpy().astype(np.float64)
    return {n: [float(v) for v in pos[i]] for i, n in enumerate(lab.CHANNELS)}


def time_and_order(enc):
    import torch
    m = enc.model
    tok = m.tokenizers[enc.modality]
    t = tok.encoder_pos_embeds["time"]
    coords = t.coordinates(16, torch.device("cpu")).numpy().astype(np.float64)
    torch.manual_seed(0)
    x = torch.randn(1, 4, lab.WINDOW)
    pos = torch.full((1, 4, 3), 0.05)
    def seq(x):
        data = {enc.modality: x, "channel_positions": pos, enc.position_key: pos}
        with torch.no_grad():
            return m._prepare_encoder_sequence(m._embed(m._patchify_batch(data))).sequence[0]
    base = seq(x)
    rows = {}
    for c in range(4):
        for k in range(16):
            x2 = x.clone()
            x2[0, c, k * lab.PATCH:(k + 1) * lab.PATCH] += 3.0
            moved = ((seq(x2) - base).abs().sum(-1) > 0).nonzero().flatten().tolist()
            assert len(moved) == 1, moved
            rows["%d,%d" % (c, k)] = moved[0]
    channel_major = all(rows["%d,%d" % (c, k)] == c * 16 + k for c in range(4) for k in range(16))
    time_major = all(rows["%d,%d" % (c, k)] == k * 4 + c for c in range(4) for k in range(16))
    return {
        "time_s": [float(v) for v in coords],
        "frequency_hz": float(t.frequency), "start_seconds": float(t.start_seconds), "token_offset_s": float(t.token_offset),
        "token_order": "channel-major" if channel_major else "time-major" if time_major else "other",
        "token_row_of_channel_patch": rows,
    }


def main():
    lab.quiet()
    import universal_brain as ub
    proc = ub.load_processor("tiny", device="eeg", revision=lab.HUB_SHA["tiny"])
    enc = lab.load_encoder("tiny")
    out = {
        "hub": {s: "facebook/universal-brain-%s@%s" % (s, sha) for s, sha in lab.HUB_SHA.items()},
        "channels": lab.CHANNELS,
        "positions_muse_nm000287": muse_positions(proc),
        "positions_standard_1005": standard_1005_positions(proc),
        "time": time_and_order(enc),
        "model_rate_hz": lab.MODEL_HZ, "patch_samples": lab.PATCH, "window_samples": lab.WINDOW,
    }
    os.makedirs(lab.REF, exist_ok=True)
    lab.write_json(os.path.join(lab.REF, "constants.json"), out)
    pm, ps = out["positions_muse_nm000287"], out["positions_standard_1005"]
    print("Muse positions (MNI m, nm000287 via ChannelPositions), checked on %d recordings, max diff %.2g m; %d electrodes.tsv, %d distinct"
          % (len(pm["checked_recordings"]), pm["max_difference_m"], pm["electrodes_tsv_files"], pm["electrodes_tsv_distinct"]))
    for n in lab.CHANNELS:
        a, b = np.array(pm["mni"][n]), np.array(ps[n])
        print("  %-4s nm000287 %s  standard_1005 %s  (%.1f mm apart)" % (n, np.round(a, 4), np.round(b, 4), 1000 * np.linalg.norm(a - b)))
    t = out["time"]
    print("time of the 16 patches (s):", np.round(t["time_s"], 4).tolist())
    print("token order:", t["token_order"])


if __name__ == "__main__":
    main()
