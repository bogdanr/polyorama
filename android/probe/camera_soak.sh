#!/usr/bin/env bash
# Kinect camera export soak (plan kinect-nvr-camera v4, 1.6). Pulls the MJPEG stream and the
# audio stream from one unit for hours and records whether they stay alive: frames delivered vs.
# expected, gaps, reconnects, Kinect process restarts, depth stalls, CPU, temperature, memory,
# audio continuity.
#
#   camera_soak.sh [HOURS=12] [FPS=10]
#
# Frame size and JPEG quality default to 640 px / q70 (the camera export's defaults); override with
# HY300_SOAK_W and HY300_SOAK_Q if the Wi-Fi link, not the camera, turns out to be the limit.
#
# Needs the unit's `kinect_camera` switch on (Kinect page in the web UI, or the HA switch) and,
# if the unit has a PIN, a paired token: HY300_CAM_TOKEN=pol_… (the stream routes take it as
# `Authorization: Bearer`, `?token=`, or the password of HTTP Basic).
# Unit: HY300_UNIT=p1 (or HY300_ADDR / ANDROID_SERIAL, see hy300_unit.sh); it is locked for the
# whole run, so take a lease first: hy300-lease take -t 780 -r "camera soak" p1
# Output: $HY300_BUILD_ROOT/spike/cam-<date>-<unit>-mjpeg/{video.csv,audio.csv,samples.csv,summary.txt}
set -u
. "$(dirname "$0")/hy300_unit.sh"
ROOT=${HY300_BUILD_ROOT:?source /mnt/nvme0n1p6/hy300/env.sh first}
HOURS=${1:-12}
FPS=${2:-10}
W=${HY300_SOAK_W:-640}
Q=${HY300_SOAK_Q:-70}

unit_resolve || exit 1
unit_lock "$UNIT_NAME" || exit 1
OUT=$ROOT/spike/cam-$(date +%Y%m%d-%H%M%S)-$UNIT_NAME-mjpeg
mkdir -p "$OUT"

K=http://$UNIT_HOST:8400/api/kinect
say() { printf '%s %s\n' "$(date '+%F %T')" "$*"; }

# The switch is the one thing this run depends on (rule 1): refuse early instead of recording 12 h
# of 403s.
if ! timeout 10 curl -sf "$K" -o "$OUT/kinect-before.json"; then
  say "cannot read $K (unit awake? agent installed?)"; exit 1
fi
if ! python3 -c 'import json,sys; sys.exit(0 if json.load(open(sys.argv[1])).get("camera") else 1)' "$OUT/kinect-before.json"; then
  say "kinect_camera is off on $UNIT_NAME: turn it on in the web UI (Kinect page) or HA, then rerun"; exit 1
fi

say "soak $UNIT_NAME ($UNIT_HOST): ${HOURS} h at ${FPS} fps -> $OUT"
say "tree $(tree_version), agent $(unit_app_version "$UNIT_ADDR" io.github.bogdanr.polyorama.agent)"

# A 12 h run outlives one lease (240 min max): renew it while the soak runs, or another agent may
# take the unit mid-run. Only when this shell has an agent id; the run lock alone still protects it.
LEASE_PID=""
if [ -n "${HY300_AGENT:-}" ] && command -v hy300-lease >/dev/null 2>&1; then
  (
    while sleep 10800; do
      hy300-lease renew -t 240 "$UNIT_NAME" >/dev/null 2>&1 || true
    done
  ) &
  LEASE_PID=$!
  say "lease auto-renew every 3 h (agent $HY300_AGENT)"
fi
cleanup() { [ -n "$LEASE_PID" ] && kill "$LEASE_PID" 2>/dev/null; }
trap cleanup EXIT INT TERM

# One python process does all three connections (video, audio, health) so the timing is shared.
HY300_SOAK_HOST=$UNIT_HOST HY300_SOAK_OUT=$OUT HY300_SOAK_HOURS=$HOURS HY300_SOAK_FPS=$FPS \
HY300_SOAK_TOKEN=${HY300_CAM_TOKEN:-} HY300_SOAK_ADB=$UNIT_ADDR HY300_SOAK_UNIT=$UNIT_NAME \
HY300_SOAK_W=$W HY300_SOAK_Q=$Q \
python3 - <<'PY'
import json, os, socket, subprocess, sys, threading, time

host = os.environ["HY300_SOAK_HOST"]; out = os.environ["HY300_SOAK_OUT"]
hours = float(os.environ["HY300_SOAK_HOURS"]); fps = int(os.environ["HY300_SOAK_FPS"])
token = os.environ.get("HY300_SOAK_TOKEN") or ""
w = int(os.environ.get("HY300_SOAK_W") or 640); q = int(os.environ.get("HY300_SOAK_Q") or 70)
adb = os.environ["HY300_SOAK_ADB"]
end = time.time() + hours * 3600
lock = threading.Lock()

def log(f, line):
    with lock:
        f.write(line + "\n"); f.flush()

def get(path, timeout=10):
    """One plain HTTP GET, returns (status, body bytes)."""
    s = socket.create_connection((host, 8400), timeout=timeout)
    try:
        s.sendall(("GET %s HTTP/1.1\r\nHost: %s\r\n%sConnection: close\r\n\r\n" % (
            path, host, ("Authorization: Bearer %s\r\n" % token) if token else "")).encode())
        buf = b""
        while True:
            b = s.recv(65536)
            if not b: break
            buf += b
        head, _, body = buf.partition(b"\r\n\r\n")
        return head.split(b" ")[1].decode() if head else "000", body
    finally:
        s.close()

def stream(path, on_chunk):
    """Open a streaming GET and feed the raw body to on_chunk; returns when the peer closes."""
    s = socket.create_connection((host, 8400), timeout=20)
    s.settimeout(20)
    try:
        s.sendall(("GET %s HTTP/1.1\r\nHost: %s\r\n%sConnection: close\r\n\r\n" % (
            path, host, ("Authorization: Bearer %s\r\n" % token) if token else "")).encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            b = s.recv(65536)
            if not b: raise EOFError("closed before headers")
            buf += b
        head, _, rest = buf.partition(b"\r\n\r\n")
        if b" 200 " not in head.split(b"\r\n")[0]:
            raise IOError(head.split(b"\r\n")[0].decode(errors="replace"))
        on_chunk(rest)
        while True:
            b = s.recv(65536)
            if not b: return
            on_chunk(b)
    finally:
        s.close()

# ---- video: count multipart frames and their arrival times --------------------------------
vf = open(os.path.join(out, "video.csv"), "w")
log(vf, "# t_epoch,event,frames_total,bytes_total,fps_window,gap_s")
vstate = {"frames": 0, "bytes": 0, "last": None, "win": 0, "win_t": time.time(), "gaps": [], "conns": 0}

def video():
    buf = b""
    def chunk(b):
        nonlocal buf
        buf += b
        while True:
            i = buf.find(b"--polybnd\r\n")
            if i < 0:
                buf = buf[-64:]; return
            j = buf.find(b"\r\n\r\n", i)
            if j < 0: return
            head = buf[i:j]
            n = None
            for line in head.split(b"\r\n"):
                if line.lower().startswith(b"content-length:"):
                    n = int(line.split(b":")[1])
            if n is None:
                buf = buf[j + 4:]; continue
            if len(buf) < j + 4 + n: return
            buf = buf[j + 4 + n:]
            now = time.time()
            vstate["frames"] += 1; vstate["bytes"] += n
            if vstate["last"] is not None:
                gap = now - vstate["last"]
                if gap > 2.0:
                    vstate["gaps"].append((now, gap))
                    log(vf, "%.3f,gap,%d,%d,%.2f,%.1f" % (now, vstate["frames"], vstate["bytes"], 0, gap))
            vstate["last"] = now
    while time.time() < end:
        vstate["conns"] += 1
        try:
            stream("/api/kinect/stream.mjpeg?kind=rgb&w=%d&q=%d&fps=%d" % (w, q, fps), chunk)
        except Exception as e:
            log(vf, "%.3f,reconnect,%d,%d,0,%s" % (time.time(), vstate["frames"], vstate["bytes"], str(e).replace(",", " ")[:60]))
        time.sleep(2)

# ---- audio: bytes in, and silence gaps ----------------------------------------------------
af = open(os.path.join(out, "audio.csv"), "w")
log(af, "# t_epoch,event,bytes_total,gap_s")
astate = {"bytes": 0, "last": None, "gaps": [], "conns": 0}

def audio():
    def chunk(b):
        now = time.time()
        if astate["last"] is not None:
            gap = now - astate["last"]
            if gap > 0.5:
                astate["gaps"].append((now, gap))
                log(af, "%.3f,gap,%d,%.1f" % (now, astate["bytes"], gap))
        astate["last"] = now; astate["bytes"] += len(b)
    while time.time() < end:
        astate["conns"] += 1
        try:
            stream("/api/kinect/audio.pcm", chunk)
        except Exception as e:
            log(af, "%.3f,reconnect,%d,%s" % (time.time(), astate["bytes"], str(e).replace(",", " ")[:60]))
        time.sleep(2)

# ---- health: /api/kinect + adb (temperature, memory, :kinect pid) -------------------------
sf = open(os.path.join(out, "samples.csv"), "w")
log(sf, "# t_epoch,stream_fps,stream_clients,reopens,usb_errors,cpu_pct,temp_c,mem_mb,kinect_pid")

def sh(cmd, timeout=8):
    try:
        return subprocess.run(["timeout", str(timeout), "adb", "-s", adb, "shell", cmd],
                              capture_output=True, text=True, timeout=timeout + 3).stdout.strip()
    except Exception:
        return ""

def health():
    last_pid = None
    while time.time() < end:
        try:
            st, body = get("/api/kinect")
            k = json.loads(body) if st == "200" else {}
        except Exception:
            k = {}
        temp = sh("cat /sys/class/thermal/thermal_zone0/temp")
        mem = sh("grep MemAvailable /proc/meminfo | awk '{print $2}'")
        pid = sh("ps -A -o PID,NAME | grep 'polyorama.agent:kinect' | awk '{print $1}' | head -1")
        try: temp_c = "%.1f" % (int(temp) / 1000.0)
        except Exception: temp_c = ""
        try: mem_mb = "%.0f" % (int(mem) / 1024.0)
        except Exception: mem_mb = ""
        if last_pid and pid and pid != last_pid:
            log(sf, "%.3f,restart,,,,%s,%s,%s" % (time.time(), temp_c, mem_mb, pid))
        last_pid = pid or last_pid
        log(sf, "%.3f,%s,%s,%s,%s,%s,%s,%s,%s" % (
            time.time(), k.get("stream_fps", ""), k.get("stream_clients", ""), k.get("reopens", ""),
            k.get("usb_errors", ""), k.get("cpu_pct", ""), temp_c, mem_mb, pid))
        time.sleep(60)

ts = [threading.Thread(target=f, daemon=True) for f in (video, audio, health)]
for t in ts: t.start()
while time.time() < end and any(t.is_alive() for t in ts):
    time.sleep(5)
vf.close(); af.close(); sf.close()

# ---- summary ------------------------------------------------------------------------------
dur = hours * 3600
exp_frames = fps * dur
exp_audio = 16000 * 2 * dur
big = [g for _, g in vstate["gaps"] if g > 5]
lines = [
    "unit            %s (%s)" % (os.environ.get("HY300_SOAK_UNIT", ""), host),
    "duration        %.1f h at %d fps" % (hours, fps),
    "video frames    %d of ~%d expected (%.2f %%)" % (vstate["frames"], exp_frames, 100.0 * vstate["frames"] / exp_frames),
    "video bytes     %.1f MB" % (vstate["bytes"] / 1e6),
    "video reconnects %d" % (vstate["conns"] - 1 if vstate["conns"] else 0),
    "video gaps      %d over 2 s, %d over 5 s, worst %.1f s" % (
        len(vstate["gaps"]), len(big), max([g for _, g in vstate["gaps"]] or [0])),
    "audio bytes     %.1f MB of ~%.1f MB expected (%.2f %%)" % (
        astate["bytes"] / 1e6, exp_audio / 1e6, 100.0 * astate["bytes"] / exp_audio),
    "audio reconnects %d" % (astate["conns"] - 1 if astate["conns"] else 0),
    "audio gaps      %d over 0.5 s, worst %.1f s" % (
        len(astate["gaps"]), max([g for _, g in astate["gaps"]] or [0])),
]
print("\n".join(lines))
open(os.path.join(out, "summary.txt"), "w").write("\n".join(lines) + "\n")
PY

say "done -> $OUT/summary.txt"
cat "$OUT/summary.txt"
