#!/usr/bin/env python3
"""Serves the web preview (build.sh output) and a MilkDrop preset directory from the host.

  ./serve.py [--presets DIR] [--port 8480] [--bind 127.0.0.1] [--site DIR]

/presets/index.json lists every .milk under DIR (relative paths), /presets/<path> serves one.
Presets stay out of git (MilkDrop presets carry no licence), except the credited starter set in
agent/src/main/assets/musicviz (see its CREDITS.md); point DIR at a copy on the DATA partition.
The microphone needs a secure context: use http://localhost:<port>/ (or an SSH tunnel), not a
LAN address.
"""
import argparse, json, os, sys
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlsplit

D = "/mnt/nvme0n1p6/hy300"
build_root = os.environ.get("HY300_BUILD_ROOT", D)
ap = argparse.ArgumentParser()
ap.add_argument("--site", default=os.path.join(build_root, "build", "web-preview", "site"))
ap.add_argument("--presets", default=os.path.join(D, "tmp", "pmv_sel10"))
ap.add_argument("--port", type=int, default=8480)
ap.add_argument("--bind", default="127.0.0.1")
a = ap.parse_args()
site, presets = os.path.realpath(a.site), os.path.realpath(a.presets)
if not os.path.isfile(os.path.join(site, "index.html")):
    sys.exit(f"no build in {site}: run build.sh first")

index = sorted(
    os.path.relpath(os.path.join(r, f), presets)
    for r, _, fs in os.walk(presets) for f in fs if f.lower().endswith(".milk")
) if os.path.isdir(presets) else []


class H(SimpleHTTPRequestHandler):
    extensions_map = {**SimpleHTTPRequestHandler.extensions_map, ".wasm": "application/wasm",
                      ".js": "text/javascript"}

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def do_GET(self):
        path = unquote(urlsplit(self.path).path)
        if path == "/presets/index.json":
            body = json.dumps(index).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if path.startswith("/presets/"):
            f = os.path.realpath(os.path.join(presets, path[len("/presets/"):]))
            if not f.startswith(presets + os.sep) or not os.path.isfile(f):
                self.send_error(404)
                return
            data = open(f, "rb").read()
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        super().do_GET()

    def log_message(self, fmt, *args):
        if os.environ.get("VERBOSE"):
            super().log_message(fmt, *args)


print(f"site {site}\npresets {presets} ({len(index)})\nhttp://{a.bind}:{a.port}/", flush=True)
ThreadingHTTPServer((a.bind, a.port), partial(H, directory=site)).serve_forever()
