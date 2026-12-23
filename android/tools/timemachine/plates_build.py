"""One view of the time machine made ready for a wall (plan time-machine v3): graded, with its depth, water and light.
Run through plates.py (`build`). water = polygons asked of a vision model once and kept (raw/ERA/VIEW.water.json)."""
import importlib.util
import json
import os

import cv2
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
DEPTH_MODEL = "/mnt/nvme0n1p6/hy300/snowglobe/models/depth/model.onnx"
AW, AH = 704, 396
# What counts as the liquid (or, in the ice age, translucent) part of each view that has one.
WATER = {
    "dinosaurs/0": "the pool's water surface", "dinosaurs/3": "the basin's water surface at the foot of the waterfall", "dinosaurs/5": "the river's water surface",
    "dinosaurs/6": "the swamp's water surface", "ice/1": "the wall of clear ice", "ice/2": "the frozen lake's ice surface", "ice/3": "the ice walls of the tunnel",
    "ice/6": "the frozen waterfall's ice", "stone/0": "the lake's water surface", "stone/3": "the pool's water surface", "stone/6": "the lake's water surface",
    "egypt/0": "the long pools' water surface", "egypt/2": "the river's water surface", "egypt/7": "the lotus pool's water surface",
    "castle/2": "the moat's water surface", "interwar/0": "the wet pavement with reflections", "interwar/1": "the wet street with reflections",
    "interwar/3": "the wet cobblestones with reflections", "interwar/7": "the lake's water surface", "home/0": "the river's water surface",
    "home/2": "the lake's water surface", "home/3": "the wet asphalt with reflections", "home/6": "the river's water surface",
    "future/0": "the water basin's surface", "future/1": "the sea's water surface", "future/2": "the ocean seen behind the glass", "future/7": "the river's water surface",
    "lab/7": "the window glass",
}
_sess = None


def depth(img):
    global _sess
    import onnxruntime as ort
    if _sess is None:
        o = ort.SessionOptions(); o.intra_op_num_threads = 4
        _sess = ort.InferenceSession(DEPTH_MODEL, o, providers=["CPUExecutionProvider"])
    x = cv2.resize(img, (924, 518), interpolation=cv2.INTER_AREA).astype(np.float32) / 255
    x = ((x - [0.485, 0.456, 0.406]) / [0.229, 0.224, 0.225]).transpose(2, 0, 1)[None].astype(np.float32)
    d = _sess.run(None, {_sess.get_inputs()[0].name: x})[0].squeeze()
    lo, hi = np.percentile(d, 0.5), np.percentile(d, 99.5)
    return cv2.resize(np.clip((d - lo) / (hi - lo), 0, 1), (img.shape[1], img.shape[0]), interpolation=cv2.INTER_LINEAR)


def water(root, e, v, src, w, h):
    m = np.zeros((h, w), np.uint8)
    key = "%s/%s" % (e, v)
    if key not in WATER:
        return m
    kept = "%s/raw/%s/%s.water.json" % (root, e, v)
    if not os.path.exists(kept):
        import base64
        spec = importlib.util.spec_from_file_location("imagegen", os.path.join(HERE, "..", "snowglobe", "imagegen.py"))
        ig = importlib.util.module_from_spec(spec); spec.loader.exec_module(ig)
        small = cv2.imencode(".jpg", cv2.resize(cv2.imread(src), (1024, 576)))[1].tobytes()
        ask = ("Outline %s in this picture. Answer only JSON: {\"polygons\": [[[x, y], ...], ...]} with x and y from 0 to 1000 (x to the right, "
               "y down), each polygon following the visible edge closely with 12 to 60 points, leaving out things that stand in front of it." % WATER[key])
        for left in (3, 2, 1, 0):
            r = ig.call("/models/gemini-flash-latest:generateContent", {
                "contents": [{"parts": [{"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(small).decode()}}, {"text": ask}]}],
                "generationConfig": {"responseMimeType": "application/json"}})
            t = "".join(p.get("text", "") for p in r["candidates"][0]["content"]["parts"])
            try:
                got = json.loads(t)
                got["polygons"][0][0][0]
                break
            except (ValueError, KeyError, IndexError, TypeError):
                if not left:
                    raise
        json.dump(got, open(kept, "w"))
    for p in json.load(open(kept))["polygons"]:
        if len(p) > 2:
            cv2.fillPoly(m, [np.array([[q[0] * w / 1000, q[1] * h / 1000] for q in p], np.int32)], 255)
    return m


def build(root, e, v, src, W, H):
    im = np.array(Image.open(src).convert("RGB"))
    # letterbox bars the model may have painted
    lum = im.max(2)
    rows = np.where(np.percentile(lum, 98, axis=1) > 14)[0]
    if len(rows) and (rows[0] > 12 or rows[-1] < im.shape[0] - 13):
        im = im[rows[0]:rows[-1] + 1]
    h, w = im.shape[:2]
    if w / h > W / H:
        c = int(h * W / H); im = im[:, (w - c) // 2:(w - c) // 2 + c]
    else:
        c = int(w * H / W); im = im[(h - c) // 2:(h - c) // 2 + c]
    im = cv2.resize(im, (W, H), interpolation=cv2.INTER_AREA)
    d = depth(im)
    # The grade for a projector: black stays black, the middle comes up, colour a little richer.
    x = im.astype(np.float32) / 255
    y = x @ np.array([0.2126, 0.7152, 0.0722], np.float32)
    white = max(np.percentile(y, 99.6), 0.55)
    black = 0.035
    g = np.clip((y - black) / (white - black), 0, 1)
    lift = 1.45 if np.median(y[y > 0.05]) < 0.30 else 1.25
    g = g ** (1 / lift)
    out = x * (g / np.maximum(y, 1e-3))[..., None]
    grey = (out @ np.array([0.2126, 0.7152, 0.0722], np.float32))[..., None]
    out = np.clip(grey + (out - grey) * 1.12, 0, 1)
    # both sides melt into black: the corner between two pictures
    u = np.linspace(0, 1, W)
    edge = np.clip(np.minimum(u, 1 - u) / 0.035, 0, 1) if v != "U" else np.ones(W)
    out *= (edge * edge * (3 - 2 * edge))[None, :, None]
    # light of its own: warm and bright anywhere, or strongly coloured, bright and not the sky
    hsv = cv2.cvtColor(out.astype(np.float32), cv2.COLOR_RGB2HSV)
    hue, sat, val = hsv[..., 0], hsv[..., 1], hsv[..., 2]
    warm = np.clip(1 - np.abs(hue - 32) / 34, 0, 1) * np.clip((sat - 0.25) / 0.3, 0, 1)
    warm = np.maximum(warm, ((hue < 12) | (hue > 345)) * np.clip((sat - 0.5) / 0.3, 0, 1))
    cool = np.clip((sat - 0.45) / 0.25, 0, 1) * np.clip((d - 0.12) / 0.1, 0, 1) * ((hue > 150) & (hue < 320)) if e in ("dinosaurs", "future", "lab") else 0
    bright = np.clip((val - 0.42) / 0.35, 0, 1)
    light = cv2.GaussianBlur((np.maximum(warm, cool) * bright).astype(np.float32), (0, 0), 3)
    wm = cv2.GaussianBlur(water(root, e, v, src, W, H), (0, 0), 2.5)
    aux = [cv2.resize(a, (AW, AH), interpolation=cv2.INTER_AREA) for a in ((np.sqrt(d) * 255).astype(np.uint8), wm, (np.clip(light, 0, 1) * 255).astype(np.uint8))]
    o = "%s/build/%s_%s" % (root, e, v.lower())
    os.makedirs(o, exist_ok=True)
    Image.fromarray((out * 255 + 0.5).astype(np.uint8)).save(o + "/plate.webp", quality=84, method=6)
    Image.fromarray(np.vstack(aux)).convert("L").save(o + "/aux.webp", quality=82, method=6)
    os.makedirs(root + "/look", exist_ok=True)
    Image.fromarray(np.hstack([cv2.resize((out * 255).astype(np.uint8), (AW, AH)), np.dstack(aux)])).save("%s/look/%s_%s.jpg" % (root, e, v), quality=85)
    return "%s/%s plate %d KB aux %d KB" % (e, v, os.path.getsize(o + "/plate.webp") // 1000, os.path.getsize(o + "/aux.webp") // 1000)
