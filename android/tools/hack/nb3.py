#!/usr/bin/env python3
"""Agentul T (plan hacker v1, HK0): plates with Gemini Nano Banana 3 (`gemini-nano-banana-3`, Interactions API v1beta).

Owner 2026-12-12: "folosește nano-banana 3, nu versiuni mai vechi; verifică ce capabilități noi are". What we use:

    python3 -I nb3.py gen    OUT PROMPT_FILE [--ref IMG ...] [--aspect 16:9] [--size 2K|4K] [--alpha]
    python3 -I nb3.py edit   OUT BASE PROMPT_FILE [--mask MASK.png]   hard-mask edit: pixels outside the mask kept
    python3 -I nb3.py layers OUTDIR IMG PROMPT_FILE [--aspect 16:9]    3-6 registered full-canvas layers (parallax)
    python3 -I nb3.py depth  OUT IMG                                    metric depth, rainbow-coded (decode: depth.py)
    python3 -I nb3.py segment OUT IMG PROMPT_FILE                       flat-colour masks (light ids, the visor, LEDs)
    python3 -I nb3.py upscale OUT IMG [--size 4K]

Thinking is "high" everywhere (the docs: tight registration for layers, crowded scenes for masks). PNG is asked for
whatever needs exact pixels. The key: GEMINI_API_KEY in the owner's Fono secrets (as tools/snowglobe/imagegen.py,
owner 2026-12-07), or $SG_GEMINI_KEY_FILE; sent only as the x-goog-api-key header, never printed, never on argv.
"""
import base64
import json
import mimetypes
import os
import re
import sys
import urllib.error
import urllib.request

URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
MODEL = "gemini-nano-banana-3"
REVISION = "2026-05-20"

DEPTH_PROMPT = ("Produce a metric depth map of this image using a continuous rainbow gradient: black at 0m, dark red at 0.38m, "
                "red at 0.80m, orange at 1.28m, yellow at 1.83m, yellow-green at 2.47m, green at 3.23m, aquamarine at 4.14m, "
                "cyan at 5.28m, sky blue at 6.73m, blue at 8.71m, violet at 11.6m, magenta at 16.5m, pink at 27.4m, "
                "pale pink at 50m, and white at infinity. Blend depth smoothly without original colors, textures, or shadows. "
                "For transparent surfaces like glass, ignore them and predict the depth of the scene behind them.")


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


def image_part(path, ref=None):
    mt = mimetypes.guess_type(path)[0] or "image/png"
    with open(path, "rb") as h:
        p = {"type": "image", "mime_type": mt, "data": base64.b64encode(h.read()).decode()}
    if ref:
        p["annotations"] = [{"type": "image_metadata", "reference_type": ref}]
    return p


def call(inputs, fmt, config=None, timeout=600):
    body = {"model": MODEL, "input": inputs, "generation_config": dict({"thinking_level": "high"}, **(config or {})),
            "response_format": dict({"type": "image"}, **fmt)}
    req = urllib.request.Request(URL, data=json.dumps(body).encode(), headers={
        "x-goog-api-key": key(), "Content-Type": "application/json", "Api-Revision": REVISION})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            d = json.loads(r.read())
    except urllib.error.HTTPError as e:
        raise SystemExit(f"HTTP {e.code}: {e.read()[:800].decode(errors='replace')}")
    imgs = [c for s in d.get("steps", []) if s.get("type") == "model_output" for c in s.get("content", []) if c.get("type") == "image" and c.get("data")]
    if not imgs:
        txt = [c.get("text", "") for s in d.get("steps", []) for c in s.get("content", []) if c.get("type") == "text"]
        raise SystemExit("no image in the answer: " + (" ".join(txt)[:400] or json.dumps(d)[:400]))
    return imgs


def save(img, out):
    ext = {"image/png": ".png", "image/jpeg": ".jpg", "image/webp": ".webp"}.get(img.get("mime_type", ""), os.path.splitext(out)[1] or ".png")
    out = os.path.splitext(out)[0] + ext
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    with open(out, "wb") as h:
        h.write(base64.b64decode(img["data"]))
    print(f"{out} {os.path.getsize(out)} bytes model={MODEL}")
    return out


def opts(a, names):
    o, rest, i = {}, [], 0
    while i < len(a):
        if a[i] in names:
            if names[a[i]]:
                o.setdefault(a[i], []).append(a[i + 1]); i += 2
            else:
                o[a[i]] = True; i += 1
        else:
            rest.append(a[i]); i += 1
    return o, rest


def read(p):
    with open(p) as h:
        return h.read().strip()


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    cmd, a = sys.argv[1], sys.argv[2:]
    o, r = opts(a, {"--ref": True, "--aspect": True, "--size": True, "--mask": True, "--alpha": False})
    aspect = (o.get("--aspect") or ["16:9"])[0]
    size = (o.get("--size") or ["2K"])[0]
    if cmd == "gen":
        out, pf = r
        fmt = {"aspect_ratio": aspect, "image_size": size}
        if o.get("--alpha"):
            fmt.update(background="transparent", mime_type="image/png")
        save(call([image_part(x) for x in o.get("--ref", [])] + [{"type": "text", "text": read(pf)}], fmt)[0], out)
    elif cmd == "edit":
        out, base, pf = r
        ins = [image_part(base, "base_image" if o.get("--mask") else None)]
        if o.get("--mask"):
            ins.append(image_part(o["--mask"][0], "mask"))
        ins += [image_part(x) for x in o.get("--ref", [])] + [{"type": "text", "text": read(pf)}]
        save(call(ins, {"aspect_ratio": aspect, "image_size": size, "mime_type": "image/png"})[0], out)
    elif cmd == "layers":
        outdir, img, pf = r
        for i, im in enumerate(call([image_part(img), {"type": "text", "text": read(pf)}],
                                    {"aspect_ratio": aspect, "image_size": size, "mime_type": "image/png"}, timeout=900)):
            save(im, os.path.join(outdir, f"layer_{i}.png"))
    elif cmd == "depth":
        out, img = r
        save(call([image_part(img), {"type": "text", "text": DEPTH_PROMPT}], {"image_size": size, "mime_type": "image/png"})[0], out)
    elif cmd == "segment":
        out, img, pf = r
        save(call([image_part(img), {"type": "text", "text": read(pf)}], {"image_size": size, "mime_type": "image/png"})[0], out)
    elif cmd == "upscale":
        out, img = r
        save(call([image_part(img)], {"image_size": (o.get("--size") or ["4K"])[0], "mime_type": "image/png"},
                  config={"image_config": {"task": "upscale"}})[0], out)
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main()
