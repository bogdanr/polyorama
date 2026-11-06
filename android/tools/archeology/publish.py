"""Publish artefact packs and the catalog to the Polyorama bucket (Cloudflare R2), plan archeology v1.

    python3 -I publish.py [--dry-run] [id ...]        (no ids = every item of catalog.src.json)

Layout on the bucket (shared by everything Polyorama; archaeology keeps to its own prefix):

    archeology/catalog.json                       what the walls read (format below)
    archeology/packs/<id>/<hash>/meta.json        one pack version, never overwritten:
    archeology/packs/<id>/<hash>/lod0.bin ...     <hash> = sha256 of its files (12 hex)

Public base: https://polyorama.vpn.cafe/ (the bucket's custom domain). The catalog is
catalog.src.json (texts, collections, slots, credits) plus, per item, "pack": {"path", "files":
[{"name", "size", "sha256"}], "bytes"}. Items without a built pack are left out.

Credentials and the upload calls: tools/r2.py (shared by every publisher of the bucket).
"""
import hashlib, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py (python3 -I leaves the script dir out)
from r2 import put, public_exists, sha256, PUBLIC  # noqa: E402

PACKS = "/mnt/nvme0n1p6/hy300/archeology/packs"
PREFIX = "archeology"


def pack_files(pid):
    d = os.path.join(PACKS, pid)
    meta = json.load(open(os.path.join(d, "meta.json")))
    names = ["meta.json"] + [l["file"] for l in meta["lods"]] + [t["file"] for t in meta["textures"].values()]
    files = [{"name": n, "size": os.path.getsize(os.path.join(d, n)), "sha256": sha256(os.path.join(d, n))} for n in names]
    version = hashlib.sha256("".join(f["name"] + f["sha256"] for f in files).encode()).hexdigest()[:12]
    return d, version, files


BUILD = "/mnt/nvme0n1p6/hy300/archeology/build"
# Exposure (owner 2026-11-06: dark scans vanished on a wall in a lit room): each artefact's mean
# linear albedo is lifted part of the way towards TARGET (power PULL < 1 keeps a bronze darker than a
# marble), never darkened, at most MAX_EXPOSURE. Lit pixels only (the atlas' empty space is black).
TARGET, PULL, MAX_EXPOSURE, P90_MAX = 0.30, 0.75, 4.0, 0.5


def exposure(item):
    """material.exposure for [item] from its albedo, or None when there is no albedo to measure."""
    from PIL import Image
    import numpy as np
    Image.MAX_IMAGE_PIXELS = None
    path = os.path.join(BUILD, item["id"], "albedo.png")
    recipe = json.load(open(os.path.join(HERE, item["recipe"]))) if item.get("recipe") else {}
    if not os.path.exists(path):
        path = recipe.get("albedo") if isinstance(recipe.get("albedo"), str) and os.path.exists(recipe.get("albedo", "")) else None
    if not path:
        return None
    a = np.asarray(Image.open(path).convert("RGB").resize((256, 256))).reshape(-1, 3) / 255.0
    a = a[a.sum(1) > 0.03]
    g = recipe.get("grade")  # pack.py's colour grade, as the wall will see it
    if g:
        a = np.clip(a * np.array(g.get("gain", [1, 1, 1])), 0, 1) ** g.get("gamma", 1.0)
    m = item.get("material", {})
    # The catalog's own tone levels first (the wall applies them before the exposure).
    b, w = m.get("black", 0.0), m.get("white", 1.0)
    lin = np.clip((a ** 2 - b * b) / max(w * w - b * b, 0.01), 0, 1)
    y = lin @ [0.2126, 0.7152, 0.0722]
    mean, p90 = float(y.mean()), float(np.percentile(y, 90))
    # Its bright tenth stays below P90_MAX: a pale plaster chest (Ankhhaf) would wash out.
    e = min(MAX_EXPOSURE, (TARGET / max(mean, 1e-3)) ** PULL, P90_MAX / max(p90, 1e-3))
    return round(max(1.0, e), 2)


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry = "--dry-run" in sys.argv
    src = json.load(open(os.path.join(HERE, "catalog.src.json")))
    out = {"format": src["format"], "version": src["version"], "collections": src["collections"], "items": []}
    for item in src["items"]:
        pid = item["id"]
        if not os.path.exists(os.path.join(PACKS, pid, "meta.json")):
            print("skip %s: no pack built" % pid)
            continue
        d, version, files = pack_files(pid)
        path = "%s/packs/%s/%s/" % (PREFIX, pid, version)
        if not args or pid in args:
            for f in files:
                key = path + f["name"]
                if public_exists(key, f["size"]):
                    print("  have %s" % key)
                    continue
                print("  put  %s (%.1f MB)" % (key, f["size"] / 1e6))
                if not dry:
                    put(key, open(os.path.join(d, f["name"]), "rb").read(),
                        "application/json" if f["name"].endswith(".json") else "application/octet-stream")
        entry = {k: v for k, v in item.items() if k != "recipe"}
        if "exposure" not in item.get("material", {}):
            e = exposure(item)
            if e and e > 1.0:
                entry["material"] = dict(item.get("material", {}), exposure=e)
        # The wall scales the mesh to size_cm.h: take the built pack's own dimensions (the recipe's
        # real height, the scan's proportions) unless the source names them.
        dims = json.load(open(os.path.join(d, "meta.json")))["dims_cm"]
        if not all(entry.get("size_cm", {}).get(k) for k in ("w", "h", "d")):
            entry["size_cm"] = {k: round(dims[k], 1) for k in ("w", "h", "d")}
        entry["pack"] = {"path": "packs/%s/%s/" % (pid, version), "version": version, "files": files,
                         "bytes": sum(f["size"] for f in files)}
        out["items"].append(entry)
        print("%s -> %s (%d files, %.1f MB)" % (pid, path, len(files), entry["pack"]["bytes"] / 1e6))
    data = json.dumps(out, ensure_ascii=False, indent=1).encode()
    print("catalog: %d items, %d bytes" % (len(out["items"]), len(data)))
    if not dry:
        put(PREFIX + "/catalog.json", data, "application/json; charset=utf-8")
        print("published %s/%s/catalog.json" % (PUBLIC, PREFIX))


if __name__ == "__main__":
    main()
