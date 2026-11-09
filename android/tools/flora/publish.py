"""Publish the Jungle's plant packs and catalog to the Polyorama bucket (Cloudflare R2), plan flora-jungle v4, J13.

    python3 -I tools/flora/publish.py [--dry-run] [pack ...]      (no packs = every pack)

The sprites are not in the APK: each wall fetches the packs a Plants entry needs (agent FloraStore).
Sources: the index and credits in git (tools/flora/library/index.txt, CREDITS.md), the images on
DATA (/mnt/nvme0n1p6/hy300/flora/library/, written by batch_v4.sh).

Layout on the bucket (the Jungle keeps to its own prefix):

    flora/catalog.json                        what the walls read (core FloraCatalog)
    flora/packs/<id>/<hash>/<sprite>.webp     one pack version, never overwritten:
                                              <id> = a species, the floor texture or forest_pano, <hash> = sha256 of its files (12 hex)

Credentials and the upload calls: tools/r2.py (shared by every publisher of the bucket).
"""
import hashlib, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
LIBRARY = "/mnt/nvme0n1p6/hy300/flora/library"
PREFIX = "flora"
# Packs beside the species (core FloraCatalog): J12's floor texture, J15's Forest by day panorama + sway field
# (forest_still.py --view pano, graded by forest_grade.py, cut by forest_pack.py into LIBRARY).
TEXTURES = {
    "floor": ["forest_floor.webp"],
    "forest_pano": ["forest_pano.webp", "forest_sway.webp"],
}

sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py (python3 -I leaves the script dir out)
import r2  # noqa: E402


def packs(index_text):
    """{pack id: [file names]} from the index: one pack per species, plus the surface textures."""
    out = {}
    for line in index_text.splitlines():
        f = line.split(" ")
        if not line.strip() or line.startswith("#") or len(f) < 11:
            continue
        out.setdefault(f[1], []).append(f[9])
    out.update(TEXTURES)
    return {k: sorted(v) for k, v in sorted(out.items())}


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry = "--dry-run" in sys.argv
    index = open(os.path.join(HERE, "library", "index.txt")).read()
    entries = []
    for pid, names in packs(index).items():
        files = []
        for n in names:
            p = os.path.join(LIBRARY, n)
            if not os.path.isfile(p):
                sys.exit("missing %s (run batch_v4.sh, or copy it to %s)" % (p, LIBRARY))
            files.append({"name": n, "size": os.path.getsize(p), "sha256": r2.sha256(p)})
        version = hashlib.sha256("".join(f["name"] + f["sha256"] for f in files).encode()).hexdigest()[:12]
        path = "packs/%s/%s/" % (pid, version)
        if not args or pid in args:
            for f in files:
                key = "%s/%s%s" % (PREFIX, path, f["name"])
                if r2.public_exists(key, f["size"]):
                    print("  have %s" % key)
                    continue
                print("  put  %s (%.0f KB)" % (key, f["size"] / 1e3))
                if not dry:
                    r2.put(key, open(os.path.join(LIBRARY, f["name"]), "rb").read(), "image/webp")
        entries.append({"id": pid, "path": path, "version": version, "files": files})
        print("%s -> %s%s (%d files, %.0f KB)" % (pid, PREFIX + "/", path, len(files), sum(f["size"] for f in files) / 1e3))
    cid = hashlib.sha256((index + "".join(e["id"] + e["version"] for e in entries)).encode()).hexdigest()[:12]
    out = {"format": "polyorama.flora", "version": 1, "id": cid, "index": index, "packs": entries}
    data = json.dumps(out, ensure_ascii=False, indent=1).encode()
    total = sum(f["size"] for e in entries for f in e["files"])
    print("catalog %s: %d packs, %.1f MB of sprites, %d bytes" % (cid, len(entries), total / 1e6, len(data)))
    if not dry:
        r2.put(PREFIX + "/catalog.json", data, "application/json; charset=utf-8")
        print("published %s/%s/catalog.json" % (r2.PUBLIC, PREFIX))


if __name__ == "__main__":
    main()
