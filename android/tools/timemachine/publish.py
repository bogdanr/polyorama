#!/usr/bin/env python3
"""Publish the time machine's views and creatures to the Polyorama bucket (Cloudflare R2), plan time-machine v3.

    python3 -I tools/timemachine/publish.py [--dry-run]

Nothing is in the APK: each wall fetches what its own place in the room shows (scenes TimeMachineStore). Sources on DATA: timemachine/plates/build/<era>_<view>/
{plate,aux}.webp (plates.py build) and timemachine/creatures/out/<id>/{mesh.tma,albedo.webp} (their makers and licences: meta.json there, copied into the catalog).

    timemachine/catalog.json                  what the walls read (core PackCatalog)
    timemachine/packs/<id>/<hash>/<file>      one version of a pack, never overwritten
"""
import hashlib
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import r2  # noqa: E402

ROOT = "/mnt/nvme0n1p6/hy300/timemachine"
TYPES = {".webp": "image/webp", ".tma": "application/octet-stream"}


def pack(pid, folder, names, dry):
    files = [{"name": n, "size": os.path.getsize(os.path.join(folder, n)), "sha256": r2.sha256(os.path.join(folder, n))} for n in names]
    version = hashlib.sha256("".join(f["name"] + f["sha256"] for f in files).encode()).hexdigest()[:12]
    path = "packs/%s/%s/" % (pid, version)
    for f in files:
        key = "timemachine/%s%s" % (path, f["name"])
        if dry or r2.public_exists(key, f["size"]):
            continue
        print("put %s (%.0f KB)" % (key, f["size"] / 1e3), flush=True)
        r2.put(key, open(os.path.join(folder, f["name"]), "rb").read(), TYPES[os.path.splitext(f["name"])[1]])
    return {"id": pid, "path": path, "version": version, "files": files}


def main():
    dry = "--dry-run" in sys.argv
    packs = []
    b = ROOT + "/plates/build"
    for d in sorted(os.listdir(b)):
        if os.path.exists("%s/%s/aux.webp" % (b, d)):
            packs.append(pack(d, "%s/%s" % (b, d), ["aux.webp", "plate.webp"], dry))
    c = ROOT + "/creatures/out"
    for d in sorted(os.listdir(c)):
        if not (os.path.exists("%s/%s/mesh.tma" % (c, d)) and os.path.exists("%s/%s/albedo.webp" % (c, d))):
            continue
        m = json.load(open("%s/%s/meta.json" % (c, d)))
        # nothing without its maker's name and licence, and only licences that let us
        if not m.get("author") or not any(x in m.get("licence", "") for x in ("CC0", "CC Attribution", "Public Domain", "own")) or any(x in m["licence"] for x in ("NonCommercial", "NoDeriv")):
            print("no usable licence for %s (%s): left out" % (d, m.get("licence")))
            continue
        packs.append(dict(pack("c_" + d, "%s/%s" % (c, d), ["albedo.webp", "mesh.tma"], dry), credit={k: m[k] for k in ("title", "author", "licence", "url") if k in m}))
    cid = hashlib.sha256(json.dumps([(p["id"], p["version"]) for p in packs]).encode()).hexdigest()[:12]
    data = json.dumps({"format": "polyorama.timemachine", "version": 1, "id": cid, "packs": packs}, ensure_ascii=False, indent=1).encode()
    print("catalog %s: %d packs, %.1f MB" % (cid, len(packs), sum(f["size"] for p in packs for f in p["files"]) / 1e6))
    if not dry:
        r2.put("timemachine/catalog.json", data, "application/json; charset=utf-8")


if __name__ == "__main__":
    main()
