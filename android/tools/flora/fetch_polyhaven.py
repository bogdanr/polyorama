"""Download a Poly Haven model (CC0) with its textures into the flora model cache.

Poly Haven needs no account and its models are CC0, so they can ship in the app.

    python3 fetch_polyhaven.py <asset_id> [<asset_id> ...] [--res 2k] [--dest DIR]

Writes <dest>/<asset_id>/<asset_id>.blend plus the texture tree the .blend expects, and
<dest>/<asset_id>/LICENCE.txt with the source URL and licence. Nothing here is in git.
"""
import argparse
import json
import os
import sys
import urllib.request

API = "https://api.polyhaven.com/files/"
UA = "polyorama-flora/1.0 (+https://github.com/bogdanr/polyorama)"


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()


def fetch(asset, res, dest):
    root = os.path.join(dest, asset)
    os.makedirs(root, exist_ok=True)
    files = json.loads(get(API + asset))
    if "blend" not in files:
        sys.exit(f"{asset}: no .blend available")
    res_map = files["blend"].get(res) or files["blend"][sorted(files["blend"])[-1]]
    blend = res_map["blend"]
    jobs = [(blend["url"], f"{asset}.blend")]
    for path, info in blend.get("include", {}).items():
        jobs.append((info["url"], path))
    total = 0
    for url, rel in jobs:
        out = os.path.join(root, rel)
        if os.path.exists(out) and os.path.getsize(out) > 0:
            continue
        os.makedirs(os.path.dirname(out) or root, exist_ok=True)
        data = get(url)
        with open(out, "wb") as f:
            f.write(data)
        total += len(data)
    with open(os.path.join(root, "LICENCE.txt"), "w") as f:
        f.write(f"asset: {asset}\nsource: https://polyhaven.com/a/{asset}\n"
                f"licence: CC0 (public domain)\ndownloaded: {__import__('datetime').date.today()}\n")
    print(f"{asset}: {len(jobs)} files, {total / 1e6:.1f} MB new")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("assets", nargs="+")
    ap.add_argument("--res", default="2k")
    ap.add_argument("--dest", default="/mnt/nvme0n1p6/hy300/flora/models")
    a = ap.parse_args()
    for asset in a.assets:
        fetch(asset, a.res, a.dest)
