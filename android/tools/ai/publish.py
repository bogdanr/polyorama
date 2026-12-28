#!/usr/bin/env python3
"""Publish the models a home without fono uses: models.json -> ai/models.json (core AiList, agent HomeAi; walls follow within a day),
and the page OpenRouter's log-in returns to: connect.html -> ai/connect.html (core AiLogin).

    python3 -I publish.py [--voice FILE.mp3] [--dry-run]

Runs check.py first. --voice puts a reference voice at ai/voice/<name>.mp3; the walls keep what they fetched, so a new recording is a new
name. ro-1 was made by the speech model itself (fish-audio/s3-pro), no person's voice.
"""
import os, subprocess, sys
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(HERE))
import r2  # noqa: E402

if subprocess.run([sys.executable, "-I", os.path.join(HERE, "check.py")]).returncode: raise SystemExit("not published: a model is gone or too dear")
dry = "--dry-run" in sys.argv
if "--voice" in sys.argv:
    f = sys.argv[sys.argv.index("--voice") + 1]; key = "ai/voice/" + os.path.basename(f); data = open(f, "rb").read(); had = r2.public_head(key)
    if had not in (None, len(data)): raise SystemExit(f"{key} is there and different: give it a new name")
    if had is None and not dry: r2.put(key, data, "audio/mpeg")
if not dry: r2.put("ai/connect.html", open(os.path.join(HERE, "connect.html"), "rb").read(), "text/html; charset=utf-8")
if not dry: r2.put("ai/models.json", open(os.path.join(HERE, "models.json"), "rb").read(), "application/json")
print("dry run" if dry else "published")
