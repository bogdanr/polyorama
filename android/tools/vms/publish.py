#!/usr/bin/env python3
"""Publish the ready songs of VMS-1 and their sampler kits to the Polyorama bucket (prefix vms/), for every new projector.

    python3 -I publish.py <wall address> [--dry-run]

Reads the six locked kits and songs as they are on that wall (put there by tools/sampler/kits.py push and songs.py) and
writes vms/takes/<id>.wav (the id is what is in it, so a file never changes) and vms/catalog.json, which
agent VmsReady reads. Only sounds made by tools/sampler/starters.py go up: a take that is not among its candidates on DATA
stops everything (what a home records stays in the home). Sources and authors: tools/sampler/kits.json, all CC0.
"""
import glob, hashlib, json, os, sys, urllib.request, wave

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))  # tools/r2.py
from r2 import put, PUBLIC  # noqa: E402

CANDIDATES = "/mnt/nvme0n1p6/hy300/sampler/candidates"
SONGS = {1701: "aurora", 1702: "metro", 1703: "vinyl", 1704: "neon", 1705: "pulsar", 1706: "kalimba"}


def sound(f):
    with wave.open(f) as w:
        return hashlib.sha256(w.readframes(w.getnframes())).hexdigest()


def main():
    import io
    wall, dry = sys.argv[1], "--dry-run" in sys.argv
    get = lambda p: urllib.request.urlopen(f"http://{wall}:8400{p}", timeout=20).read()
    ours = {sound(f) for k in SONGS.values() for f in glob.glob(f"{CANDIDATES}/{k}/*.wav")}
    takes, kits, songs = {}, [], []
    places = {s["id"]: s for s in json.loads(get("/api/vms/songs"))["songs"]}
    for i, name in SONGS.items():
        k = json.loads(get("/api/sampler/kit?name=" + name))
        assert k["locked"], name + " is not locked"
        ids = sorted({p[1] for p in (l.split(" ") for l in k["text"].splitlines()[1:]) if len(p) > 2 and len(p[1]) == 16})
        for t in ids:
            data = takes[t] = get("/api/sampler/take?id=" + t)
            assert hashlib.sha256(data).hexdigest()[:16] == t, t
            assert sound(io.BytesIO(data)) in ours, f"{name}: {t} is not one of our sounds"
        kits.append({"name": name, "text": k["text"], "takes": ids})
        text, s = get(f"/api/vms/songs/file?id={i}").decode(), places[i]
        assert s["locked"] and f'"kit":"{name}"' in text.replace(" ", ""), name
        songs.append({**{x: s[x] for x in ("id", "place", "name", "colour", "modified")}, "text": text})
    body = json.dumps({"version": 1, "licence": "CC0 1.0", "kits": kits, "songs": songs}, ensure_ascii=False).encode()
    print(f"{len(kits)} kits, {len(songs)} songs, {len(takes)} takes, {sum(map(len, takes.values()))} bytes, catalog {len(body)}")
    if dry:
        return
    for t, data in takes.items():
        put(f"vms/takes/{t}.wav", data, "audio/wav")
    put("vms/catalog.json", body, "application/json")
    print(f"published {PUBLIC}/vms/catalog.json")


if __name__ == "__main__":
    main()
