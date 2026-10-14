#!/usr/bin/env bash
# Kinect v1 stream test, driven from the PC through the agent's authenticated /api/kinect
# (the Kinect lives in the agent's :kinect process since plan kinect-interactive 2.5).
#
# Keeps the Kinect running (also in standby, test switch), requests depth + VIDEO frames at ~2 fps
# for SECONDS, samples the Kinect state (fps, CPU, temperature, USB errors) every 5 s, checks the
# 30 Hz body feed, saves snapshots, then hands the Kinect back to its supervisor.
#
# Usage: android/probe/kinect_test.sh [seconds=60] [video=ir|rgb|none]
# Env:   HY300_UNIT or HY300_ADDR or ANDROID_SERIAL (required with several units; see
#        hy300_unit.sh), or HY300_HTTP=http://ip:8400 directly; HY300_TOKEN (session, when the
#        unit has a PIN); OUT (default ${HY300_BUILD_ROOT:-/mnt/nvme0n1p6/hy300}/spike/kinect-<time>-<unit>)
#
# Before: Kinect powered by its 12 V adapter, plugged in before the projector boots, and the
# USB-A port in host mode (./hy300 usb-host).
set -u
SECONDS_RUN=${1:-60}
VIDEO=${2:-ir}
. "$(dirname "$0")/hy300_unit.sh"
if [ -n "${HY300_HTTP:-}" ]; then
  H=$HY300_HTTP; UNIT_HOST=${H#*://}; UNIT_HOST=${UNIT_HOST%%:*}
  HY300_ADDR=$UNIT_HOST:5555 unit_resolve || exit 1
else
  unit_resolve || exit 1
  H=http://$UNIT_HOST:8400
fi
unit_lock "$UNIT_NAME" || exit 1
OUT=${OUT:-${HY300_BUILD_ROOT:-/mnt/nvme0n1p6/hy300}/spike/kinect-$(date +%Y%m%d-%H%M%S)-$UNIT_NAME}
mkdir -p "$OUT"
echo "unit=$UNIT_NAME addr=$UNIT_ADDR script=$(tree_version) apk=$(unit_app_version "$UNIT_ADDR")" | tee -a "$OUT/log.txt"

AUTH=()
[ -n "${HY300_TOKEN:-}" ] && AUTH=(-H "Authorization: Bearer $HY300_TOKEN")
req() { local m=$1 p=$2; shift 2; curl -s -m 25 "${AUTH[@]}" -X "$m" "$@" "$H$p"; }
step() { echo "== $*" | tee -a "$OUT/log.txt"; }

step "state"
req GET /api/kinect | tee -a "$OUT/log.txt"; echo

step "keep running in standby (test switch)"
req POST "/api/kinect/standby-test?on=1" >/dev/null

kinds=(depth)
[ "$VIDEO" != none ] && kinds+=("$VIDEO")
step "stream depth + $VIDEO for ${SECONDS_RUN}s"
end=$((SECONDS + SECONDS_RUN)); next=$((SECONDS + 5)); i=0
while [ $SECONDS -lt $end ]; do
  k=${kinds[$((i % ${#kinds[@]}))]}; i=$((i + 1))
  req GET "/api/kinect/frame.jpg?kind=$k&w=320" -o /dev/null
  sleep 0.5
  if [ $SECONDS -ge $next ]; then
    next=$((SECONDS + 5))
    echo "t=$((SECONDS_RUN - end + SECONDS))s $(req GET /api/kinect | grep -o '"status":"[^"]*"\|"depth_fps":[^,]*\|"video_fps":[^,]*\|"usb_errors":[^,]*\|"cpu_pct":[^,]*\|"cpu_c":[^,]*' | tr '\n' ' ')" | tee -a "$OUT/log.txt"
  fi
done

step "body feed (5 s)"
req GET "/api/kinect/body?s=5" | tee -a "$OUT/log.txt"

step "snapshots"
for k in "${kinds[@]}"; do req GET "/api/kinect/frame.jpg?kind=$k&w=640&q=85" -o "$OUT/$k.jpg"; done
file "$OUT"/*.jpg | tee -a "$OUT/log.txt"

step "release"
req POST "/api/kinect/standby-test?on=0" >/dev/null
req POST /api/kinect/release | tee -a "$OUT/log.txt"; echo
echo "results in $OUT"
