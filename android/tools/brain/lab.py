"""Universal Brain lab (plan muse-lab-v1, UB): paths, pinned weights, the Muse recording reader.

Everything heavy lives on DATA under /mnt/nvme0n1p6/hy300/brain/ (venv, Hugging Face cache, datasets,
references, packs). Run the scripts of this folder with the lab's venv, isolated and capped:

    source /mnt/nvme0n1p6/hy300/env.sh; . /mnt/nvme0n1p6/hy300/brain/env.sh
    cap python3 -I android/tools/brain/<script>.py ...

The owner's Muse recordings are a person's EEG: they stay in spike/ on DATA, never in git.
"""
import json, os, struct, sys

import numpy as np

BRAIN = "/mnt/nvme0n1p6/hy300/brain"
REF = os.path.join(BRAIN, "ref")
PACKS = os.path.join(BRAIN, "packs")
OUT = os.path.join(BRAIN, "out")
MUSE_STUDY = os.path.join(BRAIN, "data", "muse", "Interaxon2026Muse")

#: one Hub commit per size, so references, packs and the walls all name the same weights
HUB_SHA = {
    "tiny": "ff11aae548ba58e318f041e2aed581ee69f85383",
    "small": "06466d9424becca14997151837f888865ccfa0f7",
}
LICENSE = "CC BY-NC 4.0"

#: the owner's raw Muse S sessions (Recording format of core/muse/Muse.kt, EEG at 256 Hz)
OWNER_RECORDINGS = [
    "/mnt/nvme0n1p6/hy300/spike/muse-2026-10-30-p4/20261030-170044.bin",
    "/mnt/nvme0n1p6/hy300/spike/muse-2026-10-31-p3/20261031-032220.bin",
    "/mnt/nvme0n1p6/hy300/spike/muse-2026-10-31-p3/20261031-032319.bin",
    "/mnt/nvme0n1p6/hy300/spike/muse-2026-10-31-p4/20261031-014121.bin",
]

CHANNELS = ["TP9", "AF7", "AF8", "TP10"]
MUSE_HZ = 256
MODEL_HZ = 200
PATCH = 100  # samples per token at MODEL_HZ (0.5 s)
WINDOW_S = 8
WINDOW = WINDOW_S * MODEL_HZ  # 1600 samples
EEG_UV_PER_LSB = 0.48828125


def quiet():
    """Silence the libraries' import-time and per-call chatter (vector_quantize, MNE, tqdm)."""
    import logging, warnings
    warnings.filterwarnings("ignore")
    logging.disable(logging.WARNING)
    try:
        from loguru import logger
        logger.remove()
    except ImportError:
        pass
    try:
        import mne
        mne.set_log_level("ERROR")
    except ImportError:
        pass


def load_encoder(size, representation="tokens"):
    """The official encoder (universal-brain 0.1.1) of [size] at its pinned Hub commit, EEG path."""
    quiet()
    import universal_brain as ub
    enc = ub.load_encoder(size, device="eeg", revision=HUB_SHA[size], progress=False)
    enc.representation = representation
    return enc.eval()


def encode(enc, x, pos):
    """Data tokens (n, 4*T, D) and registers (n, 4, D) of windows x (n, 4, samples) at positions
    pos (n, 4, 3), with one encoder pass (the model's own _embed / _run_encoder path)."""
    import torch
    m = enc.model
    x = torch.as_tensor(np.asarray(x, np.float32))
    pos = torch.as_tensor(np.asarray(pos, np.float32))
    with torch.no_grad():
        data = {enc.modality: x, "channel_positions": pos, enc.position_key: pos}
        packed = m._prepare_encoder_sequence(m._embed(m._patchify_batch(data)))
        seq = m.encoder(m._append_register_tokens(packed.sequence))
        r = m.config.n_register_tokens
        return seq[:, :-r].numpy(), seq[:, -r:].numpy()


def hub_dir(size):
    from huggingface_hub import snapshot_download
    return snapshot_download("facebook/universal-brain-" + size, revision=HUB_SHA[size])


# --- Muse recordings ------------------------------------------------------------------------------

def read_muse(path):
    """EEG of a Muse recording: (4, n) float64 µV at 256 Hz (TP9, AF7, AF8, TP10) and a (n,) bool
    array marking samples filled in for lost packets (linear interpolation). Packets are placed by
    their 16-bit sequence numbers (unwrapped); a repeated or older packet is dropped, a counter
    restart leaves one lost block."""
    with open(path, "rb") as f:
        raw = f.read()
    magic, _version = struct.unpack(">ii", raw[:8])
    if magic != 0x4D555345:
        raise ValueError("not a Muse recording: " + path)
    blocks = [dict() for _ in range(4)]
    last = [None] * 4
    unwrapped = [0] * 4
    o = 8
    while o + 6 <= len(raw):
        _t, idx, n = struct.unpack(">iBB", raw[o:o + 6])
        p = raw[o + 6:o + 6 + n]
        o += 6 + n
        ch = idx - 1  # CHARS: control, EEG TP9..AUX, PPG x3, accel, gyro, telemetry
        if not 0 <= ch < 4 or len(p) < 20:
            continue
        seq = (p[0] << 8) | p[1]
        if last[ch] is not None:
            step = (seq - last[ch]) & 0xFFFF
            if step == 0 or step >= 0x8000:
                continue  # a repeat or an older packet (a second link delivers each one twice, not always in order)
            # a jump of more than 1000 packets is a restart of the counter (as SeqGaps): one lost block marks it
            unwrapped[ch] += step if step <= 1000 else 2
        last[ch] = seq
        s = np.empty(12)
        for k in range(6):
            a, b, c = p[2 + 3 * k], p[3 + 3 * k], p[4 + 3 * k]
            s[2 * k] = ((a << 4) | (b >> 4)) - 0x800
            s[2 * k + 1] = (((b & 0xF) << 8) | c) - 0x800
        blocks[ch][unwrapped[ch]] = s * EEG_UV_PER_LSB
    # the four channels count from their own first packet: align on the common sequence numbers
    starts = [min(b) for b in blocks]
    ends = [max(b) for b in blocks]
    n_blocks = min(e - s for s, e in zip(starts, ends)) + 1
    eeg = np.full((4, n_blocks * 12), np.nan)
    for ch in range(4):
        for k, s in blocks[ch].items():
            i = k - starts[ch]
            if 0 <= i < n_blocks:
                eeg[ch, 12 * i:12 * i + 12] = s
    lost = np.isnan(eeg).any(axis=0)
    t = np.arange(eeg.shape[1])
    for ch in range(4):
        bad = np.isnan(eeg[ch])
        if bad.any():
            eeg[ch, bad] = np.interp(t[bad], t[~bad], eeg[ch, ~bad])
    return eeg, lost


def clean_stretches(lost, length, step=None):
    """Start indices of [length]-sample stretches without a lost sample."""
    step = step or length
    bad = np.concatenate([[0], np.cumsum(lost)])
    return [s for s in range(0, len(lost) - length + 1, step) if bad[s + length] == bad[s]]


# --- raw float32 files + JSON index ----------------------------------------------------------------

def save_f32(folder, name, a):
    a = np.ascontiguousarray(np.asarray(a, dtype="<f4"))
    with open(os.path.join(folder, name), "wb") as f:
        f.write(a.tobytes())
    return {"file": name, "shape": list(a.shape)}


def load_f32(folder, entry):
    return np.fromfile(os.path.join(folder, entry["file"]), dtype="<f4").reshape(entry["shape"])


def write_json(path, obj):
    tmp = path + ".tmp"
    with open(tmp, "w") as f:
        json.dump(obj, f, indent=1)
    os.replace(tmp, path)


def cosine_rows(a, b):
    a = np.asarray(a, np.float64).reshape(-1, a.shape[-1])
    b = np.asarray(b, np.float64).reshape(-1, b.shape[-1])
    return (a * b).sum(1) / (np.linalg.norm(a, axis=1) * np.linalg.norm(b, axis=1) + 1e-30)


if __name__ == "__main__":
    for p in sys.argv[1:] or OWNER_RECORDINGS:
        eeg, lost = read_muse(p)
        print("%s: %.1f s, lost %.2f %%, µV p50 |x| %s" % (os.path.basename(p), eeg.shape[1] / MUSE_HZ, 100 * lost.mean(),
              np.round(np.median(np.abs(eeg - np.median(eeg, 1, keepdims=True)), 1), 1)))
