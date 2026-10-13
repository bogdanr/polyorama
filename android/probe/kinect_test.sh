#!/usr/bin/env bash
# Kinect v1 first-contact test, driven from the PC through the probe's HTTP endpoint.
#
# Opens the Kinect (direct libusb first, UsbManager fds as fallback), streams depth + IR for
# SECONDS, samples fps / process CPU / temperatures every 5 s, saves depth and IR snapshots,
# tilts to 0 degrees and blinks the LED, then closes the device.
#
# Usage: android/probe/kinect_test.sh [seconds=60] [video=ir|rgb|none]
# Env:   HY300_UNIT or HY300_ADDR or ANDROID_SERIAL (required with several units; see
#        hy300_unit.sh), or HY300_HTTP=http://ip:8300 directly; OUT (default
#        ${HY300_BUILD_ROOT:-/mnt/nvme0n1p6/hy300}/spike/kinect-<time>-<unit>)
#
# Before: Kinect powered by its 12 V adapter and plugged in BEFORE the projector boots (this
# firmware has missed USB hot-plugs), probe APK installed and running.
# If the result says "no permission", run: curl -X POST $HY300_HTTP/kinect/permit
# and accept the dialogs on the projector with the remote, then run this again.
set -u
SECONDS_RUN=${1:-60}
VIDEO=${2:-ir}
. "$(dirname "$0")/hy300_unit.sh"
if [ -n "${HY300_HTTP:-}" ]; then
  H=$HY300_HTTP; UNIT_HOST=${H#*://}; UNIT_HOST=${UNIT_HOST%%:*}
  HY300_ADDR=$UNIT_HOST:5555 unit_resolve || exit 1
else
  unit_resolve || exit 1
  H=http://$UNIT_HOST:8300
fi
unit_lock "$UNIT_NAME" || exit 1
OUT=${OUT:-${HY300_BUILD_ROOT:-/mnt/nvme0n1p6/hy300}/spike/kinect-$(date +%Y%m%d-%H%M%S)-$UNIT_NAME}
mkdir -p "$OUT"
echo "unit=$UNIT_NAME addr=$UNIT_ADDR script=$(tree_version) apk=$(unit_app_version "$UNIT_ADDR")" | tee -a "$OUT/log.txt"

req() { curl -s -m 20 -X "$1" "$H$2"; }
step() { echo "== $*" | tee -a "$OUT/log.txt"; }

step "bus"
req GET /kinect | tee -a "$OUT/log.txt"

step "open"
r=$(req POST "/kinect/open?mode=auto"); echo "$r" | tee -a "$OUT/log.txt"
if ! grep -q "opened" <<<"$r"; then
  req GET /kinect/log >"$OUT/native-log.txt"
  echo "open failed; native log in $OUT/native-log.txt"
  exit 1
fi

step "tilt state, tilt to 0, LED blink green"
req GET /kinect | tail -1 | tee -a "$OUT/log.txt"
req POST "/kinect/tilt?deg=0" | tee -a "$OUT/log.txt"
req POST "/kinect/led?n=4" | tee -a "$OUT/log.txt"

step "start depth + $VIDEO"
req POST "/kinect/start?depth=1&video=$VIDEO" | tee -a "$OUT/log.txt"
req GET /kinect/stats >/dev/null # CPU baseline

end=$((SECONDS + SECONDS_RUN))
while [ $SECONDS -lt $end ]; do
  sleep 5
  step "t=$((SECONDS_RUN - end + SECONDS))s"
  req GET /kinect/stats | tee -a "$OUT/log.txt"
done

step "snapshots"
# Frames answer only on loopback (kinect lab D1): fetch them through an adb port forward.
FWD=$(adb -s "$UNIT_ADDR" forward tcp:0 tcp:8300 | tr -d '\r')
L=http://127.0.0.1:$FWD
curl -s -m 20 -o "$OUT/depth.png" "$L/kinect/depth.png"
[ "$VIDEO" != none ] && curl -s -m 20 -o "$OUT/video-$VIDEO.png" "$L/kinect/video.png"
adb -s "$UNIT_ADDR" forward --remove tcp:"$FWD" >/dev/null 2>&1
file "$OUT"/*.png | tee -a "$OUT/log.txt"

step "close"
req POST "/kinect/led?n=1" >/dev/null
req POST /kinect/close | tee -a "$OUT/log.txt"
req GET /kinect/log >"$OUT/native-log.txt"
echo "results in $OUT"
