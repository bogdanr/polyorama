#!/usr/bin/env bash
# Plan light-fixtures v3, step 14: light / mask / fade spike, driven from the PC.
#
# The lamp lives in the *agent* (port 8400, not the probe's 8300): the light is replicated like a
# scene, so every wall renders the same light. This script drives POST /api/light over HTTP and
# samples temperatures, cooling state, MemAvailable and CPU jiffies every SAMPLE_S seconds, then
# checks GET /api/light to confirm the state stuck.
#
#   light_spike.sh sweep [SEC=8]     step through every mask x a few colors, one sample each
#   light_spike.sh fade  [SEC=8]     a 0/1000/3000/5000 ms fade on/off, one sample each
#   light_spike.sh soak  [MIN=30]    hold one mask+color for MIN minutes (thermal/leak watch)
#   light_spike.sh --summary DIR
#
# Usage: source /mnt/nvme0n1p6/hy300/env.sh
#        HY300_UNIT=p2 android/probe/light_spike.sh sweep
# Env:   HY300_UNIT or HY300_ADDR or ANDROID_SERIAL (required with several units; see
#        hy300_unit.sh), SAMPLE_S (10), TEMP_ABORT (88), MASK (soak mask, default glow),
#        RGB (soak color, default 0xFFB54A).
# Output: $HY300_BUILD_ROOT/spike/light-<time>-<cmd>-<unit>/{samples.csv,summary.txt,run.log}
#
# Needs the agent APK installed and Android awake (the light keeps the screen on). The light is
# shown on the wall, so run it with the owner present if the lamp is bright.
set -u

# One CSV line per call, computed on the device in a single adb round trip.
sample_device() {
  timeout 30 adb -s "$1" shell '
    A=$(pidof -s io.github.bogdanr.polyorama.agent)
    cpu=$(head -1 /proc/stat | awk "{b = \$2 + \$3 + \$4 + \$7 + \$8; print b \",\" b + \$5 + \$6}")
    jif=$(timeout 5 awk "{print \$14 + \$15}" /proc/${A:-0}/stat </dev/null 2>/dev/null)
    top=$(dumpsys activity activities | grep -m1 mResumedActivity | grep -oE "[a-z0-9.]+/[A-Za-z0-9.]+" | head -1)
    echo "$(cut -d" " -f1 /proc/uptime),$(cat /sys/class/thermal/thermal_zone0/temp),$(cat /sys/class/thermal/thermal_zone1/temp),$(cat /sys/class/thermal/cooling_device0/cur_state),$(cat /sys/class/thermal/cooling_device1/cur_state),$(grep MemAvailable /proc/meminfo | awk "{print \$2}"),$cpu,${jif:-0},${top:-none}"
  ' 2>/dev/null | tr -d '\r'
}

# Writes DIR/summary.txt from DIR/samples.csv. Usable on its own: light_spike.sh --summary DIR
summarize() {
  local dir=$1
  awk -F, 'NR > 1 && NF >= 9 {
    ph = $2
    if (prev_ph == ph) {
      dt = $7 - pt
      if (dt > 0) { sys[ph] += 400 * ($6 - pb) / dt; ag[ph] += 400 * ($8 - pa) / dt; nd[ph]++ }
    }
    prev_ph = ph; pb = $6; pt = $7; pa = $8
    if (!(ph in n)) order[++k] = ph
    n[ph]++; cpu[ph] += $3; gpu[ph] += $4; mem[ph] += $5
    if ($3 > cmax[ph]) cmax[ph] = $3
    if ($4 > gmax[ph]) gmax[ph] = $4
    if ($5 < memmin[ph] || memmin[ph] == 0) memmin[ph] = $5
    if ($9 !~ /polyorama/) off[ph]++
  }
  END {
    printf "%-10s %4s %13s %13s %9s %9s %6s %6s %s\n", "phase", "n", "cpu_C avg/max", "gpu_C avg/max", "memavail", "mem_min", "sys%", "agent%", "not_on_top"
    for (i = 1; i <= k; i++) { p = order[i]; d = nd[p] ? nd[p] : 1
      printf "%-10s %4d %6.1f/%5.1f %6.1f/%5.1f %8.0fM %8.0fM %6.0f %6.0f %d\n", p, n[p],
        cpu[p] / n[p] / 1000, cmax[p] / 1000, gpu[p] / n[p] / 1000, gmax[p] / 1000,
        mem[p] / n[p] / 1024, memmin[p] / 1024, sys[p] / d, ag[p] / d, off[p] + 0
  }' "$dir/samples.csv" > "$dir/summary.txt"
}

if [ "${1:-}" = "--summary" ]; then
  summarize "${2:?usage: $0 --summary DIR}"
  cat "$2/summary.txt"
  exit 0
fi

. "$(dirname "$0")/hy300_unit.sh"
unit_resolve || exit 1
ADDR=$UNIT_ADDR
HOST=$UNIT_HOST
PORT=8400
CMD=${1:-}
SAMPLE_S=${SAMPLE_S:-10}
TEMP_ABORT=${TEMP_ABORT:-88}
MASK=${MASK:-glow}
RGB=${RGB:-0xFFB54A}
OUT=${HY300_BUILD_ROOT:?source /mnt/nvme0n1p6/hy300/env.sh first}/spike/light-$(date +%Y%m%d-%H%M%S)-${CMD:-help}-$UNIT_NAME
# One run per unit at a time: two runs would fight over the screen and mix their samples.
unit_lock "$UNIT_NAME" || exit 1
mkdir -p "$OUT"

log() { echo "$(date +%T) $*" | tee -a "$OUT/run.log"; }
api() { curl -s -m 15 "$@"; }
set_light() { api -X POST "http://$HOST:$PORT/api/light?$1" >/dev/null; }
get_light() { api "http://$HOST:$PORT/api/light"; }

# Samples for $2 seconds under label $1. Returns 1 if the temperature limit was hit.
phase() {
  local label=$1 secs=$2 end line t miss=0
  end=$(( $(date +%s) + secs ))
  while [ "$(date +%s)" -lt "$end" ]; do
    line=$(sample_device "$ADDR")
    if [ -z "$line" ]; then
      miss=$((miss + 1)); log "no sample in $label (device unreachable?)"
      [ $miss -ge 4 ] && { log "ABORT $label: device unreachable"; return 1; }
    else
      miss=0
    fi
    echo "$(date +%T),$label,$line" >> "$OUT/samples.csv"
    t=$(echo "$line" | cut -d, -f2)
    if [ -n "$t" ] && [ "$t" -ge $((TEMP_ABORT * 1000)) ] 2>/dev/null; then
      log "ABORT $label: CPU at $((t / 1000)) C >= $TEMP_ABORT C"; return 1
    fi
    sleep "$SAMPLE_S"
  done
}

# The agent must be the resumed activity for the light to be visible; bring it home first.
api "http://$HOST:$PORT/api/info" > "$OUT/info.json" 2>/dev/null
timeout 20 adb -s "$ADDR" shell am start -W -n io.github.bogdanr.polyorama.agent/.HomeActivity >/dev/null 2>&1

echo "pc_time,phase,uptime_s,cpu_mc,gpu_mc,cpu_cool,gpu_cool,memavail_kb,sys_busy_j,sys_total_j,agent_j,top" > "$OUT/samples.csv"
log "out=$OUT cmd=$CMD unit=$UNIT_NAME addr=$ADDR script=$(tree_version) apk=$(unit_app_version "$ADDR" io.github.bogdanr.polyorama.agent)"

case $CMD in
  sweep)
    secs=${2:-8}
    set_light "on=1&brightness=200&rgb=$RGB"
    for m in glow wash beam panel honeycomb; do
      log "mask $m"
      set_light "mask=$m"
      phase "mask-$m" "$secs" || break
      get_light >> "$OUT/light.jsonl"; echo >> "$OUT/light.jsonl"
    done
    for c in 0xFFB54A 0x3A6BFF 0xFF3A6B 0xFFFFFF; do
      log "color $c"
      set_light "rgb=$c"
      phase "color-$c" "$secs" || break
    done
    set_light "on=0" ;;
  fade)
    secs=${2:-8}
    set_light "on=1&brightness=220&rgb=$RGB&mask=$MASK"
    for f in 0 1000 3000 5000; do
      log "fade $f ms"
      set_light "fade=$f&on=1"
      phase "fade-in-$f" "$secs" || break
      set_light "on=0"
      phase "fade-out-$f" "$secs" || break
    done
    set_light "on=0" ;;
  soak)
    min=${2:-30}
    log "soak mask=$MASK rgb=$RGB for $min min"
    set_light "on=1&brightness=220&rgb=$RGB&mask=$MASK"
    phase "soak-$MASK" $((min * 60)) ;;
  *) sed -n '2,20p' "$0"; exit 1 ;;
esac

set_light "on=0"
get_light >> "$OUT/light.jsonl"; echo >> "$OUT/light.jsonl"
summarize "$OUT"
log "done"
cat "$OUT/summary.txt"
