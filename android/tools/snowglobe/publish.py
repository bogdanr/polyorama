"""Publish the Snow Globe's pictures and catalog to the Polyorama bucket (Cloudflare R2), plan snow-globe v1, SG3.

    python3 -I tools/snowglobe/publish.py [--dry-run] [pack ...]      (no packs = every pack)

Nothing is in the APK: each wall fetches what its side of the village needs (agent SnowGlobeStore). Sources: the
plates built by plate.py and the sprite sheets built by the figure tools, all on DATA
(/mnt/nvme0n1p6/hy300/snowglobe/build/: <plate>/, <plate>_p/, <plate>.json; sprites/<id>/ + sprites/<id>.json).

Layout on the bucket (the Snow Globe keeps to its own prefix):

    snowglobe/catalog2.json                       what the walls read (core GlobeCatalog; catalog.json: APKs before 2026-12-09)
    snowglobe/packs/<id>/<hash>/<file>            one pack version, never overwritten (<hash> = sha256 of its files, 12 hex)

Credentials and the upload calls: tools/r2.py (shared by every publisher of the bucket).
"""
import glob
import hashlib
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BUILD = "/mnt/nvme0n1p6/hy300/snowglobe/build"
PREFIX = "snowglobe"
TYPES = {".webp": "image/webp", ".png": "image/png", ".jpg": "image/jpeg", ".bin": "application/octet-stream"}
# The catalog's name carries its version: walls on an older APK keep reading the catalog (and packs) they understand.
CATALOG = "catalog2.json"

sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py (python3 -I leaves the script dir out)
import r2  # noqa: E402


def pack_entry(pid, folder, upload, dry):
    files = []
    for p in sorted(glob.glob(os.path.join(folder, "*"))):
        n = os.path.basename(p)
        if os.path.splitext(n)[1] not in TYPES:
            continue
        files.append({"name": n, "size": os.path.getsize(p), "sha256": r2.sha256(p)})
    if not files:
        sys.exit("empty pack %s" % folder)
    version = hashlib.sha256("".join(f["name"] + f["sha256"] for f in files).encode()).hexdigest()[:12]
    path = "packs/%s/%s/" % (pid, version)
    if upload:
        for f in files:
            key = "%s/%s%s" % (PREFIX, path, f["name"])
            if r2.public_exists(key, f["size"]):
                print("  have %s" % key)
                continue
            print("  put  %s (%.0f KB)" % (key, f["size"] / 1e3))
            if not dry:
                r2.put(key, open(os.path.join(folder, f["name"]), "rb").read(), TYPES[os.path.splitext(f["name"])[1]])
    print("%s -> %s/%s (%d files, %.0f KB)" % (pid, PREFIX, path, len(files), sum(f["size"] for f in files) / 1e3))
    return {"id": pid, "path": path, "version": version, "files": files}


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry = "--dry-run" in sys.argv
    plates, sprites, packs = [], [], []
    # Where the figures stand on each plate (hand-placed, style/figures.json: {"<plate id>": [figure, ...]}).
    fp = os.path.join(os.path.dirname(BUILD), "style", "figures.json")
    figures = json.load(open(fp)) if os.path.exists(fp) else {}
    for meta in sorted(glob.glob(os.path.join(BUILD, "*.json"))):
        e = json.load(open(meta))
        e.pop("lightzones", None)  # lights.py's working data
        if figures.get(e["id"]):
            e["figures"] = figures[e["id"]]
        for pid in (e["preview"], e["full"]):
            packs.append(pack_entry(pid, os.path.join(BUILD, pid), not args or pid in args, dry))
        plates.append(e)
    for meta in sorted(glob.glob(os.path.join(BUILD, "sprites", "*.json"))):
        e = json.load(open(meta))
        packs.append(pack_entry(e["pack"], os.path.join(BUILD, "sprites", e["pack"]), not args or e["pack"] in args, dry))
        sprites.append(e)
    cid = hashlib.sha256(json.dumps([plates, sprites, [(p["id"], p["version"]) for p in packs]], sort_keys=True).encode()).hexdigest()[:12]
    out = {"format": "polyorama.snowglobe", "version": 2, "id": cid, "plates": plates, "sprites": sprites, "packs": packs}
    data = json.dumps(out, ensure_ascii=False, indent=1).encode()
    total = sum(f["size"] for p in packs for f in p["files"])
    print("catalog %s: %d plates, %d sprites, %d packs, %.1f MB, %d bytes" % (cid, len(plates), len(sprites), len(packs), total / 1e6, len(data)))
    if not dry:
        r2.put(PREFIX + "/" + CATALOG, data, "application/json; charset=utf-8")
        print("published %s/%s/%s" % (r2.PUBLIC, PREFIX, CATALOG))


if __name__ == "__main__":
    main()
