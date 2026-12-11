"""Publish the Universal Brain encoder packs to the Polyorama bucket (Cloudflare R2), plan muse-lab-v1 UB.

    python3 -I android/tools/brain/publish.py [--dry-run] [--verify] [id ...]   (no ids = all four)

Packs (made by convert.py on DATA, /mnt/nvme0n1p6/hy300/brain/packs/<id>/model.ubm): ubm-tiny-f32,
ubm-tiny-int8, ubm-small-f32, ubm-small-int8. The weights are CC BY-NC 4.0 (Meta FAIR): the owner
decided on 2026-12-11 to put them on R2 for testing; what happens to them after the tests is decided
later (agents/content-hosting.md).

Layout on the bucket (the brain keeps to its own prefix):

    brain/catalog.json                          what the walls read
    brain/packs/<id>/<hash>/model.ubm           one pack version, never overwritten (<hash>: 12 hex of its sha256)

--verify downloads every public pack and checks its size and sha256 against the catalog.
Credentials and the upload calls: tools/r2.py (shared by every publisher of the bucket).
"""
import hashlib, json, os, struct, sys, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py (python3 -I leaves the script dir out)
import r2  # noqa: E402

PACKS = "/mnt/nvme0n1p6/hy300/brain/packs"
PREFIX = "brain"
IDS = ["ubm-tiny-f32", "ubm-tiny-int8", "ubm-small-f32", "ubm-small-int8"]
NAME = "model.ubm"


def header(path):
    with open(path, "rb") as f:
        magic, n = f.read(4), struct.unpack("<I", f.read(4))[0]
        if magic != b"UBM1":
            sys.exit("%s: not a .ubm file" % path)
        return json.loads(f.read(n))


def entry(pid):
    p = os.path.join(PACKS, pid, NAME)
    if not os.path.isfile(p):
        sys.exit("missing %s (run convert.py)" % p)
    h = header(p)
    size, sha = os.path.getsize(p), r2.sha256(p)
    path = "packs/%s/%s/%s" % (pid, sha[:12], NAME)
    return p, {
        "id": pid, "model": h["model"], "precision": h["precision"], "path": path, "version": sha[:12],
        "size": size, "sha256": sha, "files": [{"name": NAME, "size": size, "sha256": sha}],
        "dim": h["dim"], "depth": h["depth"], "heads": h["heads"], "ffn": h["ffn"], "registers": h["registers"],
        "parameters": h["parameters"], "format": "%s v%d" % (h["format"], h["version"]),
        "license": h["license"], "credit": h["credit"], "modified": h["modified"],
        "source": "https://huggingface.co/%s/tree/%s" % (h["hub"], h["hub_sha"]), "hub_sha": h["hub_sha"],
    }


def verify(catalog):
    bad = 0
    for e in catalog["packs"]:
        url = "%s/%s/%s" % (r2.PUBLIC, PREFIX, e["path"])
        req = urllib.request.Request(url, headers={"User-Agent": "polyorama-publish"})
        h, n = hashlib.sha256(), 0
        with urllib.request.urlopen(req, timeout=600) as r:
            while True:
                b = r.read(1 << 20)
                if not b:
                    break
                h.update(b)
                n += len(b)
        ok = n == e["size"] and h.hexdigest() == e["sha256"]
        bad += not ok
        print("  %s %s: %d bytes, sha256 %s" % ("ok " if ok else "BAD", url, n, h.hexdigest()[:16]))
    return bad == 0


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry, check = "--dry-run" in sys.argv, "--verify" in sys.argv
    entries = []
    for pid in IDS:
        p, e = entry(pid)
        key = "%s/%s" % (PREFIX, e["path"])
        if not args or pid in args:
            if r2.public_exists(key, e["size"]):
                print("  have %s" % key)
            else:
                print("  put  %s (%.1f MB)" % (key, e["size"] / 1e6))
                if not dry:
                    r2.put(key, open(p, "rb").read(), "application/octet-stream")
        entries.append(e)
    out = {
        "format": "polyorama.brain", "version": 1, "id": "".join(e["version"][:4] for e in entries),
        "note": "Universal Brain Model EEG encoder packs for testing on the walls (owner 2026-12-11); "
                "NonCommercial weights: what happens to them after the tests is decided later.",
        "packs": entries,
    }
    data = json.dumps(out, ensure_ascii=False, indent=1).encode()
    print("catalog %s: %d packs, %.1f MB" % (out["id"], len(entries), sum(e["size"] for e in entries) / 1e6))
    if not dry:
        r2.put(PREFIX + "/catalog.json", data, "application/json; charset=utf-8")
        print("published %s/%s/catalog.json" % (r2.PUBLIC, PREFIX))
    if check:
        sys.exit(0 if verify(out) else 1)


if __name__ == "__main__":
    main()
