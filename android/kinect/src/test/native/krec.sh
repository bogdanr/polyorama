#!/bin/sh
# Records N seconds of the Kinect's 160x120 depth grid from a unit (plan kinect-interactive 1.5).
#
#   krec.sh <unit-ip> <seconds> <out-file> [fps]
#
# Needs an authorized session when the unit has a PIN: export HY300_TOKEN=<session token>.
# The out file must be on the DATA partition: recordings show the room and are never committed.
# Replay: TMPDIR=... ./run.sh replay <out-file>
set -e
ip=${1:?unit ip}; secs=${2:?seconds}; out=${3:?out file}; fps=${4:-10}
case "$out" in /mnt/nvme0n1p6/*) ;; *) echo "krec: write recordings to the DATA partition only" >&2; exit 2 ;; esac
auth=""
[ -n "$HY300_TOKEN" ] && auth="Authorization: Bearer $HY300_TOKEN"
: > "$out"
n=$(( secs * fps )); i=0; fail=0
gap=$(awk "BEGIN{print 1/$fps}")
while [ $i -lt $n ]; do
    if curl -sf -m 10 ${auth:+-H "$auth"} "http://$ip:8400/api/kinect/grid" >> "$out"; then :; else fail=$((fail + 1)); fi
    i=$((i + 1)); sleep "$gap"
done
echo "krec: $n requests, $fail failed, $(wc -c < "$out") bytes -> $out"
