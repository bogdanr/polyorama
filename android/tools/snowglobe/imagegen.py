#!/usr/bin/env python3
"""Snow Globe (plan snow-globe v1, SG2/SG5): images from Google's Gemini image models ("Nano Banana").

    python3 -I imagegen.py models
    python3 -I imagegen.py gen OUT.png PROMPT_FILE [--ref IMG ...] [--model M] [--aspect 21:9] [--size 4K]

The key is GEMINI_API_KEY in the owner's Fono secrets (/root/.config/fono/secrets.toml, owner 2026-12-07: "you can
get credentials to generate images with nanobanana from the fono config file"), overridable with $SG_GEMINI_KEY_FILE
(a file holding only the key). It is read here and sent only as the x-goog-api-key header: never printed, never on
argv, never written anywhere. Reference images (--ref) are sent inline; the first text part is the prompt.
"""
import base64
import json
import mimetypes
import os
import re
import sys
import urllib.request

BASE = "https://generativelanguage.googleapis.com/v1beta"
DEFAULT_MODEL = os.environ.get("SG_IMAGE_MODEL", "")


def key():
    f = os.environ.get("SG_GEMINI_KEY_FILE")
    if f:
        with open(f) as h:
            return h.read().strip()
    with open("/root/.config/fono/secrets.toml") as h:
        for line in h:
            m = re.match(r'\s*GEMINI_API_KEY\s*=\s*"?([^"\s]+)"?', line)
            if m:
                return m.group(1)
    raise SystemExit("GEMINI_API_KEY not found")


def call(path, body=None, timeout=300):
    req = urllib.request.Request(BASE + path, data=None if body is None else json.dumps(body).encode(),
                                 headers={"x-goog-api-key": key(), "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as e:
        raise SystemExit(f"HTTP {e.code}: {e.read()[:600].decode(errors='replace')}")


def models():
    out, tok = [], ""
    while True:
        d = call("/models?pageSize=200" + (f"&pageToken={tok}" if tok else ""))
        out += d.get("models", [])
        tok = d.get("nextPageToken")
        if not tok:
            break
    return out


def best_model():
    if DEFAULT_MODEL:
        return DEFAULT_MODEL
    names = [m["name"].split("/", 1)[1] for m in models() if "image" in m["name"] and "generateContent" in m.get("supportedGenerationMethods", [])]
    # Prefer a "pro" image model, then the newest version number.
    def rank(n):
        v = re.findall(r"(\d+(?:\.\d+)?)", n)
        return ("pro" in n, float(v[0]) if v else 0, "preview" not in n)
    names.sort(key=rank, reverse=True)
    return names[0]


def gen(out, prompt_file, refs, model, aspect, size):
    with open(prompt_file) as f:
        prompt = f.read().strip()
    parts = [{"text": prompt}]
    for r in refs:
        mt = mimetypes.guess_type(r)[0] or "image/png"
        with open(r, "rb") as f:
            parts.append({"inline_data": {"mime_type": mt, "data": base64.b64encode(f.read()).decode()}})
    cfg = {"responseModalities": ["IMAGE"]}
    img = {}
    if aspect:
        img["aspectRatio"] = aspect
    if size:
        img["imageSize"] = size
    if img:
        cfg["imageConfig"] = img
    model = model or best_model()
    d = call(f"/models/{model}:generateContent", {"contents": [{"parts": parts}], "generationConfig": cfg}, timeout=600)
    for c in d.get("candidates", []):
        for p in (c.get("content") or {}).get("parts", []):
            data = p.get("inline_data") or p.get("inlineData")
            if data:
                raw = base64.b64decode(data["data"])
                mt = data.get("mime_type") or data.get("mimeType") or "image/png"
                ext = {"image/png": ".png", "image/jpeg": ".jpg", "image/webp": ".webp"}.get(mt, ".png")
                path = os.path.splitext(out)[0] + ext
                with open(path, "wb") as f:
                    f.write(raw)
                print(f"{path} {len(raw)} bytes model={model}")
                return
    print(json.dumps(d)[:1500])
    raise SystemExit("no image in the answer")


def main():
    a = sys.argv[1:]
    if not a or a[0] == "models":
        for m in models():
            if "image" in m["name"] or "imagen" in m["name"]:
                print(m["name"], m.get("supportedGenerationMethods"), m.get("displayName"))
        return
    if a[0] == "gen":
        out, pf = a[1], a[2]
        refs, model, aspect, size = [], None, None, None
        i = 3
        while i < len(a):
            if a[i] == "--ref":
                refs.append(a[i + 1]); i += 2
            elif a[i] == "--model":
                model = a[i + 1]; i += 2
            elif a[i] == "--aspect":
                aspect = a[i + 1]; i += 2
            elif a[i] == "--size":
                size = a[i + 1]; i += 2
            else:
                raise SystemExit("unknown " + a[i])
        gen(out, pf, refs, model, aspect, size)


if __name__ == "__main__":
    main()
