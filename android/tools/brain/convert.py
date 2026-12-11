"""UB3: the EEG encoder of a Universal Brain release as one `model.ubm` file for the native encoder.

    cap python3 -I android/tools/brain/convert.py [tiny|small ...] [--prec f32,int8]
        -> /mnt/nvme0n1p6/hy300/brain/packs/ubm-<size>-<prec>/model.ubm

Source: facebook/universal-brain-<size> (CC BY-NC 4.0) at the commit pinned in lab.HUB_SHA. Only the
EEG encoder path is kept (the patch CNN, the EEG position-embedding buffers, the modality embedding,
the 4 registers, the transformer blocks and the final norm); the other devices' tokenizers (the fMRI
input projection alone is 44M parameters) are dropped.

Format (little-endian):
    "UBM1"  u32 header_bytes  header (UTF-8 JSON, space-padded)  tensors
The JSON holds the dimensions, the constants of the embeddings, the Muse positions the model saw,
provenance (hub commit, licence, credit) and a tensor table: name, dtype ("f32" | "i8"), shape,
offset (from the file start, a multiple of 64) and nbytes. Precision "int8": every Linear and Conv
weight is symmetric int8 per output row (row r of a [out, in...] weight = q[r] * scale[r]), with its
f32 scales in "<name>.scale"; biases, norms, embeddings and registers stay f32.
"""
import json, math, os, struct, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lab  # noqa: E402

KEEP = ("tokenizers.eeg.input_proj.", "tokenizers.eeg.encoder_pos_embeds.", "tokenizers.eeg.encoder_modality_embed",
        "register_tokens", "encoder.")
ALIGN = 64


def quantized(name, a):
    """Whether [name] is a Linear or Conv weight (stored int8 at precision int8)."""
    if not name.endswith(".weight") or a.ndim < 2:
        return False
    return name.startswith(("encoder.layers.", "tokenizers.eeg.input_proj.module."))


def quantize_rows(w):
    rows = w.reshape(w.shape[0], -1).astype(np.float64)
    peak = np.abs(rows).max(axis=1)
    scale = np.where(peak > 0, peak / 127.0, 1.0)
    q = np.clip(np.rint(rows / scale[:, None]), -127, 127).astype(np.int8)
    return q.reshape(w.shape), scale.astype(np.float32)


def header_config(size, cfg, tensors, const):
    b = cfg["brain_model_config"]
    eeg = b["tokenizers"]["eeg"]
    conv = eeg["input_proj"]
    space = eeg["patchifiers"]["space"]["pos_embed"]
    time = eeg["patchifiers"]["time"]["pos_embed"]
    patch = eeg["patchifiers"]["time"]["patch_size"]
    rate = eeg["extractor"]["frequency"]
    dim = b["encoder_dim"]
    assert b["encoder"]["pos_embed"] == "none" and not b["encoder"]["causal"]
    assert conv["name"] == "ConvStackPatchCnn" and space["name"] == "ChannelPositionEmbeddings" and time["name"] == "TimeInSeconds"
    assert time["token_time"] == "center" and b["modality_embedding"]
    token_frequency = rate / patch
    ffn = tensors["encoder.layers.0.feed_forward.w1.weight"].shape[0]
    return {
        "dim": dim, "depth": b["encoder"]["depth"], "heads": b["encoder"]["heads"], "ffn": int(ffn),
        "registers": b["n_register_tokens"],
        "norm_eps": 1e-5,  # torchtitan TransformerModelArgs.norm_eps (attention_norm, ffn_norm, encoder.norm)
        "conv": {"channels": conv["channels"], "kernels": conv["kernel_sizes"], "strides": conv["strides"],
                 "paddings": conv["paddings"], "groups": [math.gcd(conv["groups"], c) for c in conv["channels"]],
                 "gn_eps": 1e-5, "activation": "gelu-erf"},
        "patch": patch, "rate_hz": rate, "max_patches": 16,
        "space": {"coordinate_scale": space["coordinate_scale"], "n_spatial_dims": space["n_spatial_dims"],
                  "min_frequency": space["min_frequency"], "max_frequency": space["max_frequency"],
                  "unknown_position": space["unknown_position"], "invalid_value": -0.1},
        "time": {"base": time["base"], "max_frequency": time["max_frequency"], "start_seconds": time["start_seconds"],
                 "token_frequency": token_frequency, "token_offset": (1 / token_frequency - 1 / rate) / 2},
        "token_order": "channel-major",
        "input": {"channels": lab.CHANNELS, "rate_hz": rate, "prepared": "notch 50+60 Hz, band 0.1-75 Hz, 200 Hz, robust scaling, clamp +-20"},
        "positions": {"muse_nm000287": const["positions_muse_nm000287"]["mni"],
                      "standard_1005": const["positions_standard_1005"]},
    }


def convert(size, precs):
    from safetensors import safe_open
    folder = lab.hub_dir(size)
    cfg = json.load(open(os.path.join(folder, "config.json")))
    const = json.load(open(os.path.join(lab.REF, "constants.json")))
    tensors, dropped = {}, 0
    with safe_open(os.path.join(folder, "model.safetensors"), "np") as f:
        for name in f.keys():
            if name.startswith(KEEP) and not name.startswith("encoder_to_decoder"):
                tensors[name] = f.get_tensor(name).astype(np.float32)
            else:
                dropped += int(np.prod(f.get_slice(name).get_shape()))
    kept = sum(a.size for a in tensors.values())
    src_size = os.path.getsize(os.path.join(folder, "model.safetensors"))
    print("%s: kept %d tensors, %.2fM parameters; dropped %.2fM (other devices); source %.1f MB"
          % (size, len(tensors), kept / 1e6, dropped / 1e6, src_size / 1e6))
    config = header_config(size, cfg, tensors, const)
    out = {}
    for prec in precs:
        items, errs = [], []
        for name in sorted(tensors):
            a = tensors[name]
            if prec == "int8" and quantized(name, a):
                q, s = quantize_rows(a)
                items.append((name, "i8", q))
                items.append((name + ".scale", "f32", s))
                back = q.reshape(q.shape[0], -1).astype(np.float32) * s[:, None]
                errs.append((name, float(np.abs(back - a.reshape(a.shape[0], -1)).max() / (np.abs(a).max() + 1e-30))))
            else:
                items.append((name, "f32", a))
        pid = "ubm-%s-%s" % (size, prec)
        header = {
            "format": "polyorama.ubm", "version": 1, "id": pid, "precision": prec,
            "model": "universal-brain-%s" % size, "hub": "facebook/universal-brain-%s" % size, "hub_sha": lab.HUB_SHA[size],
            "license": lab.LICENSE,
            "credit": "Meta FAIR, Universal Brain Model (Banville et al. 2026), facebook/universal-brain-%s@%s" % (size, lab.HUB_SHA[size]),
            "modified": "EEG encoder only, converted" + (" and quantized to int8 (per output row)" if prec == "int8" else ""),
            "parameters": int(kept),
            **config,
            "tensors": [],
        }
        # two passes: the table's size moves the data offset
        for _ in range(2):
            hbytes = json.dumps(header, separators=(",", ":")).encode()
            start = (8 + len(hbytes) + 64 + ALIGN - 1) // ALIGN * ALIGN
            o, table = start, []
            for name, dt, a in items:
                nb = a.size * (1 if dt == "i8" else 4)
                table.append({"name": name, "dtype": dt, "shape": list(a.shape), "offset": o, "nbytes": nb})
                o = (o + nb + ALIGN - 1) // ALIGN * ALIGN
            header["tensors"] = table
        hbytes = json.dumps(header, separators=(",", ":")).encode()
        assert 8 + len(hbytes) <= start
        hbytes += b" " * (start - 8 - len(hbytes))
        dst = os.path.join(lab.PACKS, pid)
        os.makedirs(dst, exist_ok=True)
        path = os.path.join(dst, "model.ubm")
        with open(path + ".tmp", "wb") as f:
            f.write(b"UBM1" + struct.pack("<I", len(hbytes)) + hbytes)
            for (name, dt, a), t in zip(items, table):
                assert f.tell() <= t["offset"]
                f.write(b"\0" * (t["offset"] - f.tell()))
                f.write(np.ascontiguousarray(a, dtype="<i1" if dt == "i8" else "<f4").tobytes())
            f.write(b"\0" * ((-f.tell()) % ALIGN))
        os.replace(path + ".tmp", path)
        worst = max(errs, key=lambda e: e[1]) if errs else None
        print("  %s: %.2f MB (%d tensors)%s" % (pid, os.path.getsize(path) / 1e6, len(items),
              "; int8 worst per-tensor max error %.4f of its peak (%s)" % (worst[1], worst[0]) if worst else ""))
        out[pid] = path
    return out


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    precs = ["f32", "int8"]
    for a in sys.argv[1:]:
        if a.startswith("--prec="):
            precs = a.split("=", 1)[1].split(",")
    for size in args or list(lab.HUB_SHA):
        convert(size, precs)


if __name__ == "__main__":
    main()
