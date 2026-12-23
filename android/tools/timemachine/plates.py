#!/usr/bin/env python3
"""The time machine's pictures (plan time-machine v3): painted by the image model, graded for projectors, with depth, water and light.

    python3 -I plates.py gen [ERA[/VIEW] ...] [--redo] [--jobs 4]     paint what is missing (raw/ERA/VIEW.jpg)
    SG/python -I plates.py build [ERA[/VIEW] ...]                     grade + aux -> build/ERA-VIEW/{plate,aux}.webp
    SG/python -I plates.py sheet ERA                                  a contact sheet to look at (sheets/ERA.jpg)

SG = /mnt/nvme0n1p6/hy300/toolchain/sgvenv/bin. Everything lands on DATA (timemachine/plates/). aux.webp: R = nearness (1 = right here),
G = water, B = light of its own (fires, lamps, glowing things). Masks can be helped by hand in views_fix.json.
"""
import concurrent.futures as cf
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import views  # noqa: E402

ROOT = "/mnt/nvme0n1p6/hy300/timemachine/plates"
IMAGEGEN = os.path.join(HERE, "..", "snowglobe", "imagegen.py")
MODEL = "gemini-3-pro-image"
W, H = 1408, 792


def pick(args):
    out = []
    for e, d in views.ERAS.items():
        for v in d["v"]:
            if not args or e in args or "%s/%s" % (e, v) in args:
                out.append((e, v))
    return out


def raw(e, v):
    return "%s/raw/%s/%s.jpg" % (ROOT, e, v)


def gen(e, v, redo):
    out = raw(e, v)
    if os.path.exists(out) and not redo:
        return "%s/%s have" % (e, v)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    d = views.ERAS[e]
    parts = {k: d[k] for k in ("world", "light", "frame")}
    parts["frame"] = views.FRAMES[e].get(v, d["frame"])
    text = (views.UP if v == "U" else views.COMMON).format(**parts) + d["v"][v]
    pf = out[:-4] + ".txt"
    open(pf, "w").write(text)
    cmd = ["python3", "-I", IMAGEGEN, "gen", out, pf, "--model", MODEL, "--aspect", "16:9", "--size", "2K"]
    for _ in range(3):
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=400)
        if r.returncode == 0:
            made = r.stdout.strip().split(" ")[0]
            if made != out:
                os.replace(made, out)
            return "%s/%s ok" % (e, v)
    return "%s/%s FAILED %s" % (e, v, (r.stderr or r.stdout).strip()[-200:])


def main():
    flags = [a for a in sys.argv[2:] if a.startswith("--")]
    args = [a for a in sys.argv[2:] if not a.startswith("--") and not a.isdigit()]
    jobs = int(sys.argv[sys.argv.index("--jobs") + 1]) if "--jobs" in sys.argv else 4
    todo = pick(args)
    if sys.argv[1] == "gen":
        for wave in ([t for t in todo if t[1] == "0"], [t for t in todo if t[1] != "0"]):
            with cf.ThreadPoolExecutor(jobs) as ex:
                for r in ex.map(lambda t: gen(t[0], t[1], "--redo" in flags), wave):
                    print(r, flush=True)
    elif sys.argv[1] == "build":
        import plates_build
        for e, v in todo:
            if os.path.exists(raw(e, v)):
                print(plates_build.build(ROOT, e, v, raw(e, v), W, H), flush=True)
    elif sys.argv[1] == "sheet":
        from PIL import Image
        for e in args:
            vs = list(views.ERAS[e]["v"])
            o = Image.new("RGB", (1920, 1080))
            for i, v in enumerate(vs):
                if os.path.exists(raw(e, v)):
                    o.paste(Image.open(raw(e, v)).convert("RGB").resize((640, 360)), (i % 3 * 640, i // 3 * 360))
            os.makedirs(ROOT + "/sheets", exist_ok=True)
            o.save("%s/sheets/%s.jpg" % (ROOT, e), quality=88)
            print(ROOT + "/sheets/%s.jpg" % e, vs)


if __name__ == "__main__":
    main()
