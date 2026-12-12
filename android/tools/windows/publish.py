"""Publish the Ferestre / Windows public catalog to the Polyorama bucket (plan camera-windows v1).

    python3 -I publish.py [--dry-run]

catalog.src.json -> windows/catalog.json (what the walls' "From the catalog" reads, WindowsCatalog in core).
Each source: id, name, place, url or steps (a session API that hands out the address), sound, credit, page.
"""
import json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py
from r2 import put, PUBLIC  # noqa: E402

KEY = "windows/catalog.json"


def main():
    src = json.load(open(os.path.join(HERE, "catalog.src.json"), encoding="utf-8"))
    ids = [s["id"] for s in src["sources"]]
    assert len(ids) == len(set(ids)), "duplicate ids"
    for s in src["sources"]:
        assert s.get("url") or s.get("steps"), s["id"] + ": url or steps"
    body = json.dumps({"version": 1, "sources": src["sources"]}, ensure_ascii=False, indent=1).encode()
    if "--dry-run" in sys.argv:
        print(f"would put {KEY} ({len(body)} bytes, {len(ids)} cameras)")
        return
    put(KEY, body, "application/json")
    print(f"published {PUBLIC}/{KEY} ({len(ids)} cameras)")


if __name__ == "__main__":
    main()
