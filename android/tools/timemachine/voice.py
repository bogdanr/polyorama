#!/usr/bin/env python3
"""The time machine's narrator, recorded on the host with Google's Gemini TTS (plan time-machine v2, V1).

    python3 -I voice.py design NAME GENDER "DESCRIPTION"      a new voice; prints its id, keeps its sample
    python3 -I voice.py say VOICE LINES.json OUT_DIR [--only ID ...] [--takes N] [--jobs N] [--new]
    python3 -I voice.py check LINES.json OUT_DIR              a model writes down what it hears, next to the text
    python3 -I voice.py delete VOICE_ID

LINES.json: [{"id", "text", "style"}]; a line becomes OUT_DIR/<id>[.takeN].wav (24 kHz mono). Only these texts are sent.
The key is the snow globe's (GEMINI_API_KEY in the owner's Fono secrets), sent only as a header: never printed, never on argv.
"""
import argparse
import base64
import concurrent.futures
import importlib.util
import json
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("imagegen", os.path.join(HERE, "..", "snowglobe", "imagegen.py"))
imagegen = importlib.util.module_from_spec(spec)
spec.loader.exec_module(imagegen)

MODEL = "gemini-3.8-flash-tts"
EAR = "gemini-flash-latest"


def audio_of(reply):
    found = [c for s in reply.get("steps", []) if s.get("type") == "model_output"
             for c in s.get("content", []) if c.get("type") == "audio"]
    if not found:
        raise SystemExit("no audio in the reply: " + json.dumps(reply)[:400])
    return base64.b64decode(found[-1]["data"])


def say(voice, text, style):
    part = {"type": "text", "text": text}
    if style:
        part["annotations"] = [{"type": "speech_metadata", "style": style}]
    return audio_of(imagegen.call("/interactions", {
        "model": MODEL, "input": [{"type": "user_input", "content": [part]}],
        "response_format": {"type": "audio"}, "generation_config": {"speech_config": [{"voice": voice}]}}))


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    d = sub.add_parser("design"); d.add_argument("name"); d.add_argument("gender"); d.add_argument("about"); d.add_argument("--sample")
    s = sub.add_parser("say"); s.add_argument("voice"); s.add_argument("lines"); s.add_argument("out")
    s.add_argument("--only", nargs="*"); s.add_argument("--takes", type=int, default=1)
    s.add_argument("--jobs", type=int, default=1); s.add_argument("--new", action="store_true", help="only what is not there yet")
    c = sub.add_parser("check"); c.add_argument("lines"); c.add_argument("out")
    x = sub.add_parser("delete"); x.add_argument("voice")
    a = ap.parse_args()
    if a.cmd == "design":
        r = imagegen.call("/voices", {"store": True, "voice": {
            "model": MODEL, "type": "prompted", "display_name": a.name, "gender": a.gender,
            "language_code": "ro-RO", "prompted": {"input": a.about}}})
        if a.sample and r.get("sample_audio", {}).get("data"):
            open(a.sample, "wb").write(base64.b64decode(r["sample_audio"]["data"]))
        print(r.get("id") or r.get("name") or json.dumps({k: v for k, v in r.items() if k != "sample_audio"})[:400])
    elif a.cmd == "say":
        os.makedirs(a.out, exist_ok=True)
        todo = [(l, os.path.join(a.out, l["id"] + (f".take{t + 1}" if a.takes > 1 else "") + ".wav"))
                for l in json.load(open(a.lines)) if not a.only or l["id"] in a.only for t in range(a.takes)]

        def one(job):
            l, f = job
            if a.new and os.path.exists(f):
                return
            for left in (4, 3, 2, 1, 0):
                try:
                    b = say(a.voice, l["text"], l.get("style", ""))
                    break
                except (SystemExit, OSError) as e:      # busy, or a reply without sound: again, a little later
                    if not left:
                        print("FAILED", f, str(e)[:200], flush=True)
                        return
                    time.sleep(8 * (5 - left))
            open(f, "wb").write(b)
            print(f, flush=True)
        with concurrent.futures.ThreadPoolExecutor(a.jobs) as ex:
            list(ex.map(one, todo))
    elif a.cmd == "check":
        for l in json.load(open(a.lines)):
            for f in sorted(n for n in os.listdir(a.out) if n.startswith(l["id"] + ".") and n.endswith(".wav")):
                b = base64.b64encode(open(os.path.join(a.out, f), "rb").read()).decode()
                r = imagegen.call(f"/models/{EAR}:generateContent", {"contents": [{"parts": [
                    {"inline_data": {"mime_type": "audio/wav", "data": b}},
                    {"text": "Romanian speech. Reply in one line: the exact words heard | delivery (whispered, spoken...) | "
                             "accent (native Romanian or foreign, and why) | any glitch, noise or wrong word."}]}]})
                heard = "".join(p.get("text", "") for p in r["candidates"][0]["content"]["parts"]).strip()
                print(f"{f}\n  text:  {l['text']}\n  heard: {heard}")
    else:
        import urllib.request
        q = urllib.request.Request(f"{imagegen.BASE}/voices/{a.voice}", method="DELETE", headers={"x-goog-api-key": imagegen.key()})
        print(urllib.request.urlopen(q, timeout=60).status)


if __name__ == "__main__":
    sys.exit(main())
