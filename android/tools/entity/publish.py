"""Publish the entity's model gods to the Polyorama bucket (Cloudflare R2), plan entity-v1 E5b.

    python3 -I tools/entity/publish.py [--dry-run] [model ...]      (no models = every publishable one)

The packs are not in the APK or git: a wall fetches the one its avatar needs (agent EntityModels).
Sources: tools/entity/models.json (in git: licence, credit, how each pack is built) and the packs on
DATA (/mnt/nvme0n1p6/hy300/entity/packs/<id>.pack, written by pack_model.py). A model with
"publish": false never goes up (NonCommercial: owner decision first; paid models never).

Layout on the bucket (the entity keeps to its own prefix):

    entity/catalog.json                       what the walls read
    entity/packs/<id>/<hash>/<id>.pack        one pack version, never overwritten (<hash>: 12 hex of its sha256)

Credentials and the upload calls: tools/r2.py (shared by every publisher of the bucket).
"""
import json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
PACKS = "/mnt/nvme0n1p6/hy300/entity/packs"
PREFIX = "entity"

sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py (python3 -I leaves the script dir out)
import r2  # noqa: E402


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry = "--dry-run" in sys.argv
    src = json.load(open(os.path.join(HERE, "models.json"), encoding="utf-8"))
    entries = []
    for m in src["models"]:
        if not m.get("publish"):
            print("skip %s (%s: not for the public bucket)" % (m["id"], m["license"]))
            continue
        p = os.path.join(PACKS, m["id"] + ".pack")
        if not os.path.isfile(p):
            sys.exit("missing %s (build it: %s)" % (p, m["build"]))
        size, sha = os.path.getsize(p), r2.sha256(p)
        name = m["id"] + ".pack"
        path = "packs/%s/%s/" % (m["id"], sha[:12])
        key = "%s/%s%s" % (PREFIX, path, name)
        if not args or m["id"] in args:
            if r2.public_exists(key, size):
                print("  have %s" % key)
            else:
                print("  put  %s (%.0f KB)" % (key, size / 1e3))
                if not dry:
                    r2.put(key, open(p, "rb").read(), "application/octet-stream")
        entries.append({"id": m["id"], "path": path + name, "version": sha[:12], "size": size, "sha256": sha,
                        "license": m["license"], "credit": m["credit"], "source": m["source"]})
    out = {"format": "polyorama.entity", "version": 1, "id": "".join(e["version"][:4] for e in entries), "models": entries}
    data = json.dumps(out, ensure_ascii=False, indent=1).encode()
    print("catalog %s: %d models, %.1f MB" % (out["id"], len(entries), sum(e["size"] for e in entries) / 1e6))
    if not dry:
        r2.put(PREFIX + "/catalog.json", data, "application/json; charset=utf-8")
        print("published %s/%s/catalog.json" % (r2.PUBLIC, PREFIX))


if __name__ == "__main__":
    main()
