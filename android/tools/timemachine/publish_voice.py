#!/usr/bin/env python3
"""Level the narrator's lines and publish them to the Polyorama bucket (plan time-machine v2, V1).

    python3 -I publish_voice.py NAME ro=DIR en=DIR [--dry-run]

DIR = the WAVs voice.py made. Each line: no breath thumps under 90 Hz (they would shake the subwoofer), the same loudness
(whispered warnings a little softer), Ogg Opus -> timemachine/voice/NAME/<lang>/<id>.ogg. A folder is never overwritten:
the walls keep what they fetched, so a new recording is a new NAME (TimeMachineVoice.VOICE).
"""
import os
import re
import subprocess
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import r2  # noqa: E402

LUFS = {"hush": -24, "silence": -22}


def loudness(f):
    e = subprocess.run(["ffmpeg", "-hide_banner", "-i", f, "-af", "highpass=f=90,apad=pad_dur=1,ebur128", "-f", "null", "-"], capture_output=True, text=True).stderr
    return float(re.findall(r"I:\s+(-?[\d.]+) LUFS", e)[-1])


def main():
    name, dirs, dry = sys.argv[1], [a.split("=", 1) for a in sys.argv[2:] if "=" in a], "--dry-run" in sys.argv
    total = 0
    with tempfile.TemporaryDirectory() as tmp:
        for lang, d in dirs:
            for w in sorted(n for n in os.listdir(d) if re.fullmatch(r"[a-z0-9]+\.wav", n)):
                i, src, out = w[:-4], os.path.join(d, w), os.path.join(tmp, w[:-4] + ".ogg")
                g = LUFS.get(i.rstrip("23"), -20) - loudness(src)
                subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", src, "-af", f"highpass=f=90,volume={g:.1f}dB,alimiter=limit=0.7:level=false:attack=2:release=60",
                                "-ac", "1", "-c:a", "libopus", "-b:a", "32k", out], check=True)
                data, key = open(out, "rb").read(), f"timemachine/voice/{name}/{lang}/{i}.ogg"
                total += len(data)
                if r2.public_exists(key, len(data)):
                    print("have", key); continue
                print(f"put  {key} ({len(data) / 1e3:.0f} KB, {g:+.1f} dB)")
                if not dry:
                    r2.put(key, data, "audio/ogg")
    print(f"{total / 1e3:.0f} KB")


if __name__ == "__main__":
    main()
