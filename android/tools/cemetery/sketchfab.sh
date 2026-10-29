#!/bin/sh
# Sketchfab helper (token never on argv / never printed).
#   sketchfab.sh search "<query>" [cc0|by] [count]   -> uid | faces | licence | author | name | thumb
#   sketchfab.sh info <uid>                           -> JSON summary
#   sketchfab.sh download <uid> <dest_dir>            -> fetches the GLB (or gltf zip) into dest_dir
#   sketchfab.sh thumbs <dest_dir> <uid>...           -> saves each model's thumbnail JPEG
set -eu
TOKEN=/mnt/nvme0n1p6/hy300/ssh/sketchfab.token
API=https://api.sketchfab.com/v3
auth() { printf 'header = "Authorization: Token %s"\n' "$(tr -d '\r\n' < "$TOKEN")"; }
case $1 in
search)
    q=$(python3 -I -c 'import sys,urllib.parse;print(urllib.parse.quote(sys.argv[1]))' "$2")
    lic=${3:-cc0}; n=${4:-24}
    curl -s "$API/search?type=models&downloadable=true&license=$lic&count=$n&q=$q" |
    python3 -I -c '
import sys, json
d = json.load(sys.stdin)
for r in d.get("results", []):
    th = max(r["thumbnails"]["images"], key=lambda i: i["width"] if i["width"] <= 640 else 0)["url"]
    print(r["uid"], r.get("faceCount"), r["license"]["label"] if r.get("license") else "?", r["user"]["username"], "|", r["name"], "|", th)
' ;;
info)
    curl -s "$API/models/$2" | python3 -I -c '
import sys, json
r = json.load(sys.stdin)
print(json.dumps({k: r.get(k) for k in ("uid","name","faceCount","vertexCount","animationCount","isDownloadable","viewerUrl","description")} | {"licence": (r.get("license") or {}).get("label"), "author": r["user"]["username"], "authorName": r["user"].get("displayName")}, indent=1))' ;;
download)
    mkdir -p "$3"
    auth | curl -s -K - "$API/models/$2/download" > "$3/.dl.json"
    url=$(python3 -I -c '
import sys, json
d = json.load(open(sys.argv[1]))
print((d.get("glb") or d.get("gltf"))["url"])' "$3/.dl.json")
    if grep -q '"glb"' "$3/.dl.json"; then out=model.glb; else out=model.zip; fi
    curl -s -o "$3/$out" "$url"
    rm -f "$3/.dl.json"
    ls -la "$3/$out" ;;
thumbs)
    d=$2; shift 2; mkdir -p "$d"
    for u in "$@"; do
        t=$(curl -s "$API/models/$u" | python3 -I -c '
import sys, json
r = json.load(sys.stdin)
print(max(r["thumbnails"]["images"], key=lambda i: i["width"] if i["width"] <= 640 else 0)["url"])')
        curl -s -o "$d/$u.jpg" "$t"
    done ;;
esac
