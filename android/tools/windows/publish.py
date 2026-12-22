"""Publish the Ferestre / Windows public catalog to the Polyorama bucket (plan camera-windows v1).

    python3 -I publish.py [--dry-run]

catalog.src.json -> windows/catalog.json (what the walls' "From the catalog" reads, WindowsCatalog in core).
Each source: id, name, place, url or steps (a session API that hands out the address), sound, credit, page.
Each place (WindowPlace in core): what every surface of the room shows, from those cameras only.

    python3 -I publish.py --ambience <dir>    the places' sound loops: <dir>/<id>.ogg for each id in AMBIENCE.md
"""
import json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py
from r2 import put, PUBLIC  # noqa: E402

KEY = "windows/catalog.json"


def ambience(d):
    import re
    ids = re.findall(r"^\| `([a-z0-9-]+)` \|", open(os.path.join(HERE, "AMBIENCE.md"), encoding="utf-8").read(), re.M)
    for i in dict.fromkeys(ids):
        f = os.path.join(d, i + ".ogg")
        data = open(f, "rb").read()
        assert data[:4] == b"OggS" and len(data) <= 4 * 1024 * 1024, f
        put(f"windows/ambience/{i}.ogg", data, "audio/ogg")
        print(f"published {PUBLIC}/windows/ambience/{i}.ogg ({len(data)} bytes)")


def main():
    if "--ambience" in sys.argv:
        return ambience(sys.argv[sys.argv.index("--ambience") + 1])
    src = json.load(open(os.path.join(HERE, "catalog.src.json"), encoding="utf-8"))
    ids = [s["id"] for s in src["sources"]]
    assert len(ids) == len(set(ids)), "duplicate ids"
    for s in src["sources"]:
        assert s.get("url") or s.get("steps"), s["id"] + ": url or steps"
    for p in src["places"]:
        for v in p["walls"].values():
            for pane in v:
                assert {pane["source"], *pane.get("alt", [])} <= set(ids), p["id"] + ": a camera the catalog lacks"
    body = json.dumps({"version": 1, "sources": src["sources"], "places": src["places"]}, ensure_ascii=False, indent=1).encode()
    if "--dry-run" in sys.argv:
        print(f"would put {KEY} ({len(body)} bytes, {len(ids)} cameras)")
        return
    put(KEY, body, "application/json")
    print(f"published {PUBLIC}/{KEY} ({len(ids)} cameras)")


if __name__ == "__main__":
    main()
