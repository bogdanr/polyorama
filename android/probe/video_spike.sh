#!/usr/bin/env bash
# Plan 0.4 video spike, driven from the PC. Clips come from video_clips.sh.
#
#   video_spike.sh push                 push $HY300_BUILD_ROOT/video/*.mp4 to every unit
#   video_spike.sh decode [SEC=60]      each clip at 1.0x, one after the other (decoder, drops, cadence)
#   video_spike.sh speed [SEC=60] [CLIP=avc-720.mp4]
#                                       one clip at 1.00, 1.01, 0.99, 1.00 (smoothness of ±1 %)
#   video_spike.sh sync [MIN=10] [CLIP=avc-720.mp4]
#                                       all units on one timeline (t0 = now + 8 s), sync controller on.
#                                       '{k}' in CLIP is the unit's 1-based place in HY300_SET, so
#                                       HY300_SET="p1 p2 p3" ... sync 10 'pano3-w{k}.mp4' plays one
#                                       panorama slice per wall, left to right (panorama_slices.sh)
#   video_spike.sh --summary DIR
#
# Units: decode/speed use one unit (HY300_UNIT, HY300_ADDR or ANDROID_SERIAL, see hy300_unit.sh).
#        push/sync use a set: HY300_SET="p1 p2 p3" (names or ip:port), or HY300_SET=all for every
#        unit in the map; HY300_ADDRS is still accepted. Each unit used is locked for the run.
# Env:   NTP (192.168.0.1, or "agent" to use the agent's show clock on each unit: the router
#        answers ~1 query per 8 s per client, so probe + agent both polling it starve).
#        Units must be awake with the probe installed; VideoActivity keeps
#        the screen on. Output: $HY300_BUILD_ROOT/spike/video-<time>-<cmd>-<units>/
set -u
. "$(dirname "$0")/hy300_unit.sh"
NTP=${NTP:-192.168.0.1}
ROOT=${HY300_BUILD_ROOT:?source /mnt/nvme0n1p6/hy300/env.sh first}
DEV_DIR=/data/local/tmp/hy300video
PERIOD_US_DEFAULT=11533333 # 346 frames at 30 fps (video_clips.sh)

# Loop period of a clip: its frame count / 30 from the host copy, else the old default.
period_us() {
  local f=$ROOT/video/$1 n
  [ -n "${PERIOD_US:-}" ] && { echo "$PERIOD_US"; return; }
  n=$(ffprobe -v error -select_streams v:0 -count_packets -show_entries stream=nb_read_packets -of csv=p=0 "$f" 2>/dev/null | head -1 | tr -cd 0-9)
  if [ -n "$n" ]; then echo $(( n * 1000000 / 30 )); else echo $PERIOD_US_DEFAULT; fi
}

adbs() { timeout 60 adb -s "$1" shell "${@:2}" 2>/dev/null | tr -d '\r'; }
host() { echo "${1%:*}"; }

# Columns of the probe's windows: t_s,mode,speed,frames,dropped,iv1,iv2,iv3,iv4p,err_med,err_p95abs,err_min,err_max,seeks,rtt
summarize() {
  local f
  for f in "$1"/*.csv; do
    [ -f "$f" ] || continue
    awk -F, -v name="${f##*/}" '
      /^# video/ { match($0, /decoder=[^ ]+/); dec = substr($0, RSTART + 8, RLENGTH - 8) }
      /^[0-9]/ {
        k = $2 " " $3; if (!(k in n)) order[++m] = k
        n[k]++; fr[k] += $4; dr[k] += $5; i1[k] += $6; i2[k] += $7; i3[k] += $8; i4[k] += $9
        if ($10 != "") { ne[k]++; med[k] += ($10 < 0 ? -$10 : $10); if ($11 > p95[k]) p95[k] = $11 }
        sk[k] = $14
      }
      END {
        printf "== %s decoder=%s\n", name, dec
        printf "  %-16s %4s %6s %5s %6s %6s %6s %6s %9s %9s %5s\n", "mode speed", "win", "fps", "drop", "iv1", "iv2", "iv3", "iv4+", "|med|ms", "maxp95ms", "seeks"
        for (i = 1; i <= m; i++) { k = order[i]
          printf "  %-16s %4d %6.2f %5d %6d %6d %6d %6d %9s %9s %5s\n", k, n[k], fr[k] / (n[k] * 5), dr[k], i1[k], i2[k], i3[k], i4[k],
            ne[k] ? sprintf("%.2f", med[k] / ne[k]) : "-", ne[k] ? sprintf("%.2f", p95[k]) : "-", sk[k] }
      }' "$f"
  done | tee "$1/summary.txt"
}

# Temperature, CPU frequency and probe CPU jiffies, one line. pidof -s + </dev/null + timeout:
# with two probe pids the old `awk ... /proc/$P/stat` spun at 100 % CPU for hours on p1.
sample() {
  adbs "$1" 'P=$(pidof -s io.github.bogdanr.polyorama.probe); echo "$(cat /sys/class/thermal/thermal_zone0/temp),$(cat /sys/class/thermal/thermal_zone1/temp),$(cat /sys/class/thermal/cooling_device0/cur_state),$(grep MemAvailable /proc/meminfo | awk "{print \$2}"),$(timeout 5 awk "{print \$14+\$15}" /proc/${P:-0}/stat </dev/null 2>/dev/null),$(head -1 /proc/stat | awk "{print \$2+\$3+\$4+\$7+\$8}")"'
}

start() { # addr clip extra-am-args...
  local a=$1 clip=$2; shift 2
  adbs "$a" "am start -S -W -n io.github.bogdanr.polyorama.probe/.VideoActivity --es file $clip --es ntp $NTP --el period_us $(period_us "$clip") $*" >/dev/null
}

wait_sampling() { # seconds out-file addr
  local end=$(( $(date +%s) + $1 ))
  while [ "$(date +%s)" -lt "$end" ]; do
    echo "$(date +%T),$(sample "$3")" >> "$2"
    sleep 10
  done
}

cmd=${1:-}
[ "$cmd" = "--summary" ] && { summarize "${2:?DIR}"; exit 0; }

case $cmd in
  push|sync)
    set_=${HY300_SET:-${HY300_ADDRS:-}}
    [ -n "$set_" ] || { echo "$cmd uses several units: set HY300_SET (e.g. \"p1 p2\" or all)" >&2; exit 1; }
    [ "$set_" = all ] && set_=""
    units_resolve "$set_" || exit 1
    ADDRS=$UNITS_ADDRS; NAMES=$UNITS_NAMES ;;
  decode|speed)
    [ -n "${HY300_ADDRS:-}" ] && [ -z "${HY300_ADDR:-}" ] && HY300_ADDR=${HY300_ADDRS%% *}
    unit_resolve || exit 1
    ADDRS=$UNIT_ADDR; NAMES=$UNIT_NAME ;;
  *) sed -n '2,19p' "$0"; exit 1 ;;
esac
# shellcheck disable=SC2086
unit_lock $NAMES || exit 1

if [ "$cmd" = "push" ]; then
  for a in $ADDRS; do
    adbs "$a" "mkdir -p $DEV_DIR && chmod 755 $DEV_DIR"
    for f in "$ROOT"/video/*.mp4; do timeout 300 adb -s "$a" push "$f" "$DEV_DIR/" 2>&1 | tail -1; done
    adbs "$a" "chmod 644 $DEV_DIR/*"
  done
  exit 0
fi

OUT=$ROOT/spike/video-$(date +%Y%m%d-%H%M%S)-$cmd-${NAMES// /+}
mkdir -p "$OUT"
echo "out=$OUT units=$NAMES addrs=$ADDRS"
{
  echo "script=$(tree_version)"
  for a in $ADDRS; do echo "apk $a=$(unit_app_version "$a")"; done
} | tee "$OUT/versions.txt"

case $cmd in
  decode)
    a=${ADDRS%% *}; sec=${2:-60}
    for clip in avc-720.mp4 hevc-720.mp4 avc-1080.mp4 hevc10-1080-src.mp4; do
      echo "$(date +%T) $clip"
      start "$a" "$clip"
      wait_sampling "$sec" "$OUT/temps-${clip%.mp4}.txt" "$a"
      curl -s -m 15 "http://$(host "$a"):8300/video" > "$OUT/${clip%.mp4}.csv"
    done ;;
  speed)
    a=${ADDRS%% *}; sec=${2:-60}; clip=${3:-avc-720.mp4}
    start "$a" "$clip"
    for x in 1.0 1.01 0.99 1.0; do
      echo "$(date +%T) speed $x"
      curl -s -m 10 -X POST "http://$(host "$a"):8300/video/speed?x=$x" >/dev/null
      wait_sampling "$sec" "$OUT/temps.txt" "$a"
    done
    curl -s -m 15 "http://$(host "$a"):8300/video" > "$OUT/speed-${clip%.mp4}.csv" ;;
  sync)
    min=${2:-10}; clip=${3:-avc-720.mp4}
    t0=$(( ($(date +%s) + 8) * 1000 ))
    k=0; for a in $ADDRS; do k=$((k + 1)); c=${clip//\{k\}/$k}; echo "wall $k: $a $c"; start "$a" "$c" --es mode sync --el t0 $t0 & done; wait
    echo "$(date +%T) t0=$t0 running $min min"
    wait_sampling $((min * 60)) "$OUT/temps.txt" "${ADDRS%% *}"
    for a in $ADDRS; do curl -s -m 15 "http://$(host "$a"):8300/video" > "$OUT/sync-$(host "$a").csv"; done ;;
esac
for a in $ADDRS; do adbs "$a" "am start -n io.github.bogdanr.polyorama.probe/.ProbeActivity" >/dev/null; done
summarize "$OUT"
cat "$OUT/versions.txt" >> "$OUT/summary.txt"
