#!/usr/bin/env python3
"""Does OpenRouter still have every model of models.json, and does a host serve it under its price ceiling? `python3 -I check.py`; exit 1 when not."""
import json, os, sys, urllib.request
HERE = os.path.dirname(os.path.abspath(__file__))
L = json.load(open(os.path.join(HERE, "models.json")))
bad = 0
for side in ("free", "credit"):
    for use, ms in L[side].items():
        for m in ms:
            try:
                with urllib.request.urlopen(urllib.request.Request(f"https://openrouter.ai/api/v1/models/{m['id']}/endpoints", headers={"User-Agent": "polyorama-publish"}), timeout=30) as r:
                    es = json.load(r)["data"]["endpoints"]
            except Exception as e:
                print("GONE", side, use, m["id"], e); bad = 1; continue
            p = [(float(e["pricing"]["prompt"]) * 1e6, float(e["pricing"]["completion"]) * 1e6) for e in es]
            fit = [x for x in p if x[0] <= m.get("max_in", 9e9) + 1e-9 and x[1] <= m.get("max_out", 9e9) + 1e-9]
            print("ok  " if fit else "NONE", side, use, m["id"], "ceiling", m.get("max_in"), m.get("max_out"), "| hosts", len(fit), "of", len(p), sorted((round(a, 3), round(b, 3)) for a, b in p)[:4])
            bad |= not fit
sys.exit(bad)
