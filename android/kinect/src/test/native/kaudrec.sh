#!/bin/sh
# Records N seconds (<= 60) of the Kinect's 4 raw microphones from a unit (plan kinect-sound 0.4).
#
#   kaudrec.sh <seconds> <out-file.kar>
#
# Unit: ANDROID_SERIAL=<ip>:5555 (the route answers on loopback only, so this goes through an
# adb forward). The mics must be open (POST /api/kinect/audio/open, or the web Microphone switch).
# Format: "KAR1" + rate u32 + channels u32 + samples u32 + int16 LE interleaved.
# Recordings are of a home: DATA partition only, never committed, never copied to plans/ or spike/
# summaries. Replay on the host: TMPDIR=... ./run.sh audio-replay <out-file>
set -e
secs=${1:?seconds}; out=${2:?out file}
case "$out" in /mnt/nvme0n1p6/*) ;; *) echo "kaudrec: write recordings to the DATA partition only" >&2; exit 2 ;; esac
: "${ANDROID_SERIAL:?set ANDROID_SERIAL=<unit ip>:5555}"
port=$(timeout 10 adb forward tcp:0 tcp:8400)
trap 'adb forward --remove tcp:$port >/dev/null 2>&1 || true' EXIT
base=http://127.0.0.1:$port/api/kinect/audio
curl -sf -m 10 -X POST "$base/rec?s=$secs" >/dev/null || { echo "kaudrec: start failed (mics open?)" >&2; exit 1; }
echo "kaudrec: recording $secs s ..."
end=$(( $(date +%s) + secs + 15 ))
while :; do
    st=$(curl -sf -m 5 "$base/rec" || true)
    case "$st" in *'"done":true'*) break ;; esac
    # keep the mics' 30 s auto-close from firing during a long take
    curl -sf -m 5 "$base" >/dev/null || true
    [ "$(date +%s)" -gt "$end" ] && { echo "kaudrec: timeout ($st)" >&2; break; }
    sleep 1
done
curl -sf -m 20 -o "$out" "$base/rec?take=1"
chmod 600 "$out"
echo "kaudrec: $(wc -c < "$out") bytes -> $out"
