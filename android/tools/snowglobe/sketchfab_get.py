#!/usr/bin/env python3
"""Snow Globe: download one Sketchfab model (glTF zip) into its own empty folder, and record its licence.

    python3 -I sketchfab_get.py UID OUT_DIR

The token is read from /mnt/nvme0n1p6/hy300/ssh/sketchfab.token and only sent as a header. OUT_DIR gets model.zip,
the unpacked files under gltf/, and info.json (name, author, licence, url) for the credits.
"""
import json
import os
import sys
import urllib.request
import zipfile

TOKEN_FILE = "/mnt/nvme0n1p6/hy300/ssh/sketchfab.token"


def call(url, auth=True):
    req = urllib.request.Request(url, headers={"User-Agent": "polyorama-tools/1"})
    if auth:
        with open(TOKEN_FILE) as f:
            req.add_header("Authorization", "Token " + f.read().strip())
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def main():
    uid, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    meta = json.loads(call(f"https://api.sketchfab.com/v3/models/{uid}"))
    lic = meta.get("license") or {}
    info = {"uid": uid, "name": meta.get("name"), "author": (meta.get("user") or {}).get("displayName") or (meta.get("user") or {}).get("username"),
            "licence": lic.get("label"), "url": meta.get("viewerUrl")}
    with open(os.path.join(out, "info.json"), "w") as f:
        json.dump(info, f, indent=1)
    d = json.loads(call(f"https://api.sketchfab.com/v3/models/{uid}/download"))
    url = (d.get("gltf") or {}).get("url")
    if not url:
        sys.exit(f"no glTF download: {list(d.keys())}")
    data = call(url, auth=False)
    zp = os.path.join(out, "model.zip")
    with open(zp, "wb") as f:
        f.write(data)
    with zipfile.ZipFile(zp) as z:
        for n in z.namelist():
            if n.startswith("/") or ".." in n.split("/"):
                sys.exit(f"unsafe path in zip: {n}")
        z.extractall(os.path.join(out, "gltf"))
    print(json.dumps(info), f"{len(data) / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
