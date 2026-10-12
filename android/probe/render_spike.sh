#!/usr/bin/env bash
# Plan 0.3 rendering spike, driven from the PC.
#
# Runs the probe's RenderActivity with each engine for MINUTES, with an "idle" phase (lamp on,
# black screen) before the first run and between runs, and samples every SAMPLE_S seconds:
# temperatures, thermal throttling state, CPU frequency, MemAvailable, PSS of the probe and of
# the WebView processes, and CPU jiffies (whole system, probe, WebView, SurfaceFlinger).
# The probe's own per-10 s frame stats are saved after each run (GET /render).
#
# Usage: source /mnt/nvme0n1p6/hy300/env.sh
#        android/probe/render_spike.sh [minutes=30] ["gl canvas webgl"] [n=500]
# Env:   HY300_UNIT or HY300_ADDR or ANDROID_SERIAL (required with several units; see
#        hy300_unit.sh), COOL_MIN (5), SAMPLE_S (30), TEMP_ABORT (88)
# Output: $HY300_BUILD_ROOT/spike/render-<time>-<unit>/{samples.csv,app-<engine>.csv,summary.txt}
#
# Needs the probe APK installed and Android awake. RenderActivity keeps the screen on, so the
# idle timeout can't put the unit to sleep mid-run. At the end the probe screen is shown again
# and the normal idle timeout applies.
set -u

# Writes DIR/summary.txt from DIR/samples.csv and DIR/app-*.csv. Also usable on its own,
# e.g. for a run that was stopped early: render_spike.sh --summary DIR
summarize() {
  local dir=$1 f e
  # Per-phase averages; CPU % from jiffy deltas (100 % = one core, 400 % = all four).
  awk -F, 'NR > 1 && NF >= 17 {
    ph = $2
    if (prev_ph == ph) {
      dt = $13 - pt
      if (dt > 0) { sys[ph] += 400 * ($12 - pb) / dt; pr[ph] += 400 * ($14 - pp) / dt; wv[ph] += 400 * ($15 - pw) / dt; sf[ph] += 400 * ($16 - ps) / dt; nd[ph]++ }
    }
    prev_ph = ph; pb = $12; pt = $13; pp = $14; pw = $15; ps = $16
    if (!(ph in n)) order[++k] = ph
    n[ph]++; cpu[ph] += $4; gpu[ph] += $5; mem[ph] += $9; ppss[ph] += $10; wpss[ph] += $11
    if ($4 > cmax[ph]) cmax[ph] = $4
    if ($5 > gmax[ph]) gmax[ph] = $5
    if ($6 > cc[ph]) cc[ph] = $6
    if ($7 > gc[ph]) gc[ph] = $7
    if ($17 !~ /hy300/) off[ph]++
  }
  END {
    printf "%-8s %4s %13s %13s %5s %9s %9s %9s %6s %6s %6s %6s %s\n", "phase", "n", "cpu_C avg/max", "gpu_C avg/max", "cool", "memavail", "probe_MB", "webv_MB", "sys%", "probe%", "webv%", "sf%", "not_on_top"
    for (i = 1; i <= k; i++) { p = order[i]; d = nd[p] ? nd[p] : 1
      printf "%-8s %4d %6.1f/%5.1f %6.1f/%5.1f %2d/%-2d %8.0fM %9.0f %9.0f %6.0f %6.0f %6.0f %6.0f %d\n", p, n[p],
        cpu[p] / n[p] / 1000, cmax[p] / 1000, gpu[p] / n[p] / 1000, gmax[p] / 1000, cc[p], gc[p],
        mem[p] / n[p] / 1024, ppss[p] / n[p] / 1024, wpss[p] / n[p] / 1024,
        sys[p] / d, pr[p] / d, wv[p] / d, sf[p] / d, off[p] + 0 }
  }' "$dir/samples.csv" > "$dir/summary.txt"

  for f in "$dir"/app-*.csv; do
    [ -f "$f" ] || continue
    e=${f##*/app-}; e=${e%.csv}
    awk -F, -v e="$e" '/^[0-9]/ { n++; fps += $2; dr += $3; j += $4; w += $6; if ($5 > mx) mx = $5; if (min == "" || $2 < min) min = $2 }
      END { if (n) printf "%-7s windows=%d fps_avg=%.1f fps_min=%.1f dropped=%d (%.2f%%) jank=%d max_interval=%.0fms work=%.2fms\n",
        e, n, fps / n, min, dr, 100 * dr / (dr + fps * 10), j, mx, w / n }' "$f" >> "$dir/summary.txt"
  done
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
MIN=${1:-30}
ENGINES=${2:-"gl canvas webgl"}
N=${3:-500}
COOL_MIN=${COOL_MIN:-5}
SAMPLE_S=${SAMPLE_S:-30}
TEMP_ABORT=${TEMP_ABORT:-88}
OUT=${HY300_BUILD_ROOT:?source /mnt/nvme0n1p6/hy300/env.sh first}/spike/render-$(date +%Y%m%d-%H%M%S)-$UNIT_NAME
DEV_SCRIPT=/data/local/tmp/hy300_render_sample.sh
# One run per unit at a time: two runs would fight over the screen and mix their samples.
# Other units stay free for other runs.
unit_lock "$UNIT_NAME" || exit 1
mkdir -p "$OUT"

adbs() { timeout 60 adb -s "$ADDR" shell "$@" 2>/dev/null | tr -d '\r'; }
log() { echo "$(date +%T) $*" | tee -a "$OUT/run.log"; }

# One CSV line per call, computed on the device in a single adb round trip.
cat > "$OUT/sample_device.sh" <<'EOF'
P=$(pidof io.github.bogdanr.polyorama.probe)
W=$(ps -A -o PID=,NAME= | grep "com.android.webview:" | awk '{print $1}')
SF=$(pidof surfaceflinger)
pss() { s=0; for x in "$@"; do v=$(dumpsys meminfo "$x" 2>/dev/null | grep -m1 "TOTAL PSS:" | awk '{print $3}'); s=$((s + ${v:-0})); done; echo $s; }
jif() { s=0; for x in "$@"; do v=$(timeout 5 awk '{print $14 + $15}' /proc/$x/stat 2>/dev/null </dev/null); s=$((s + ${v:-0})); done; echo $s; }
cpu=$(head -1 /proc/stat | awk '{b = $2 + $3 + $4 + $7 + $8; print b "," b + $5 + $6}')
top=$(dumpsys activity activities | grep -m1 mResumedActivity | grep -oE "[a-z0-9.]+/[A-Za-z0-9.]+" | head -1)
echo "$(cut -d' ' -f1 /proc/uptime),$(cat /sys/class/thermal/thermal_zone0/temp),$(cat /sys/class/thermal/thermal_zone1/temp),$(cat /sys/class/thermal/cooling_device0/cur_state),$(cat /sys/class/thermal/cooling_device1/cur_state),$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq),$(grep MemAvailable /proc/meminfo | awk '{print $2}'),$(pss $P),$(pss $W),$cpu,$(jif $P),$(jif $W),$(jif $SF),${top:-none}"
EOF
timeout 60 adb -s "$ADDR" push "$OUT/sample_device.sh" "$DEV_SCRIPT" >/dev/null || { log "push failed"; exit 1; }

echo "pc_time,phase,uptime_s,cpu_mc,gpu_mc,cpu_cool,gpu_cool,cpu_khz,memavail_kb,probe_pss_kb,webview_pss_kb,sys_busy_j,sys_total_j,probe_j,webview_j,sf_j,top" > "$OUT/samples.csv"

start_engine() { adbs "am start -W -n io.github.bogdanr.polyorama.probe/.RenderActivity --es engine $1 --ei n $N" >/dev/null; }

# Fresh process for each measured engine: once WebView is loaded its libraries stay mapped in
# the probe process, which would skew the RAM of later runs. HOME relaunches us right away.
clean_start() {
  adbs "am force-stop io.github.bogdanr.polyorama.probe" >/dev/null
  sleep 5
  start_engine "$1"
}

# Samples for $2 minutes under label $1. Returns 1 if the temperature limit was hit.
phase() {
  local label=$1 minutes=$2 end line t miss=0
  end=$(( $(date +%s) + minutes * 60 ))
  while [ "$(date +%s)" -lt "$end" ]; do
    line=$(adbs "sh $DEV_SCRIPT")
    if [ -z "$line" ]; then
      miss=$((miss + 1))
      log "no sample in $label (device unreachable or rebooting?)"
      # Fail fast: ~1 min of silence means the run is no longer measuring anything.
      [ $miss -ge 4 ] && { log "ABORT $label: device unreachable"; return 1; }
    else
      miss=0
    fi
    echo "$(date +%T),$label,$line" >> "$OUT/samples.csv"
    t=$(echo "$line" | cut -d, -f2)
    if [ -n "$t" ] && [ "$t" -ge $((TEMP_ABORT * 1000)) ] 2>/dev/null; then
      log "ABORT $label: CPU at $((t / 1000)) C >= $TEMP_ABORT C"
      return 1
    fi
    sleep "$SAMPLE_S"
  done
}

log "out=$OUT engines='$ENGINES' minutes=$MIN n=$N cool=$COOL_MIN sample=${SAMPLE_S}s"
log "unit=$UNIT_NAME addr=$ADDR script=$(tree_version) apk=$(unit_app_version "$ADDR")"
log "state: $(adbs 'dumpsys power | grep -oE "mWakefulness=[A-Za-z]+"')"

clean_start idle
phase idle-0 "$COOL_MIN"
i=0
for e in $ENGINES; do
  i=$((i + 1))
  log "run $e"
  clean_start "$e"
  phase "$e" "$MIN"; rc=$?
  curl -s -m 15 "http://$HOST:8300/render" > "$OUT/app-$e.csv"
  start_engine idle
  [ $rc -ne 0 ] && log "stopped early after $e"
  log "cool-down $i"
  phase "idle-$i" "$COOL_MIN"
  [ $rc -ne 0 ] && break
done
adbs "am start -n io.github.bogdanr.polyorama.probe/.ProbeActivity" >/dev/null

summarize "$OUT"
grep -m1 " unit=" "$OUT/run.log" | cut -d' ' -f2- >> "$OUT/summary.txt"
log "done"
cat "$OUT/summary.txt"


