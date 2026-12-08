#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG7): find candidate 3D models on Sketchfab for one asset category.

    python3 -I sketchfab_search.py OUT_DIR CATEGORY QUERY [QUERY...] [--animated] [--rigged] [--count N]

For every query it asks the Sketchfab search API for downloadable models, keeps the ones whose licence we can
publish renders of (CC0, CC BY, CC BY-SA; never NoDerivs or NonCommercial), merges them by uid, and writes
OUT_DIR/CATEGORY/candidates.json plus one thumbnail per model (OUT_DIR/CATEGORY/<uid>.jpg). The token is read from
/mnt/nvme0n1p6/hy300/ssh/sketchfab.token and only ever sent as a header; it is never printed.
"""
import json
import os
import sys
import time
import urllib.parse
import urllib.request

TOKEN_FILE = "/mnt/nvme0n1p6/hy300/ssh/sketchfab.token"
API = "https://api.sketchfab.com/v3/search"
OK_LICENCES = {"cc0", "by", "by-sa"}


def token():
    with open(TOKEN_FILE) as f:
        return f.read().strip()


def get(url, auth=True):
    req = urllib.request.Request(url, headers={"User-Agent": "polyorama-tools/1"})
    if auth:
        req.add_header("Authorization", "Token " + token())
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=40) as r:
                return r.read()
        except Exception as e:  # rate limit or network: back off
            if attempt == 3:
                raise
            time.sleep(2 + 3 * attempt)


def licence_slug(m):
    lic = m.get("license") or {}
    slug = (lic.get("slug") or lic.get("label") or "").lower()
    label = (lic.get("label") or "").lower()
    if "cc0" in slug or "cc0" in label or "public domain" in label:
        return "cc0"
    for s in ("by-nc-nd", "by-nc-sa", "by-nc", "by-nd", "by-sa", "by"):
        if slug == s or slug.endswith(s):
            return s
    if "noncommercial" in label or "non-commercial" in label:
        return "by-nc"
    if "noderivs" in label:
        return "by-nd"
    if "sharealike" in label:
        return "by-sa"
    if "attribution" in label:
        return "by"
    return slug or "?"


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    flags = [a for a in sys.argv[1:] if a.startswith("--")]
    out, cat, queries = args[0], args[1], args[2:]
    count = 24
    for f in flags:
        if f.startswith("--count="):
            count = int(f.split("=", 1)[1])
    d = os.path.join(out, cat)
    os.makedirs(d, exist_ok=True)
    found = {}
    for q in queries:
        params = {"type": "models", "q": q, "downloadable": "true", "count": str(count), "sort_by": "-likeCount"}
        if "--animated" in flags:
            params["animated"] = "true"
        if "--rigged" in flags:
            params["rigged"] = "true"
        data = json.loads(get(API + "?" + urllib.parse.urlencode(params)))
        for m in data.get("results", []):
            lic = licence_slug(m)
            if lic not in OK_LICENCES or m.get("isAgeRestricted"):
                continue
            uid = m["uid"]
            if uid in found:
                found[uid]["queries"].append(q)
                continue
            arch = (m.get("archives") or {}).get("gltf") or {}
            thumbs = sorted((m.get("thumbnails") or {}).get("images", []), key=lambda i: i.get("width", 0))
            thumb = next((t["url"] for t in thumbs if t.get("width", 0) >= 600), thumbs[-1]["url"] if thumbs else None)
            found[uid] = {
                "uid": uid, "name": m.get("name"), "url": m.get("viewerUrl"), "user": (m.get("user") or {}).get("username"),
                "licence": lic, "faces": m.get("faceCount"), "verts": m.get("vertexCount"),
                "animations": m.get("animationCount"), "likes": m.get("likeCount"), "views": m.get("viewCount"),
                "staff": bool(m.get("staffpickedAt")), "textures": arch.get("textureCount"),
                "tex_max": arch.get("textureMaxResolution"), "gltf_mb": round((arch.get("size") or 0) / 1e6, 1),
                "thumb": thumb, "queries": [q],
            }
        time.sleep(0.5)
    for uid, c in found.items():
        p = os.path.join(d, uid + ".jpg")
        if c["thumb"] and not os.path.exists(p):
            try:
                with open(p, "wb") as f:
                    f.write(get(c["thumb"], auth=False))
            except Exception as e:
                c["thumb_error"] = str(e)
    ranked = sorted(found.values(), key=lambda c: -(c["likes"] or 0))
    with open(os.path.join(d, "candidates.json"), "w") as f:
        json.dump(ranked, f, indent=1)
    for c in ranked:
        print(f'{c["uid"]}  {c["licence"]:6} likes={c["likes"]:<5} faces={c["faces"]:<8} anim={c["animations"]} '
              f'tex={c["textures"]}@{c["tex_max"]} {c["gltf_mb"]}MB  {c["name"]}')


if __name__ == "__main__":
    main()
