#!/bin/sh
# MV3 E3 (plan music-curation-v3): the curation bench over many presets, detached on the units.
#
#   eval_run.sh start  <unit> <dir with .milk files>   push bench + test music + presets, start on the unit
#   eval_run.sh status <unit>                          finished / total, last log lines, temperatures
#   eval_run.sh pull   <unit> <dest dir>               copy finished results here, delete their stills there
#   eval_run.sh stop   <unit>                          stop the run (results so far stay)
#   eval_run.sh watch  <dest dir> <unit>...            pull every 5 min and renew the leases until all are done
#
# Each preset runs in its own pmv_bench process (a crash or hang costs one preset, `timeout`):
#   1. look: 640x360 (MEDIUM's render size), mesh 32x24, real time (30 fps at most), the test music
#      (PMV_PCM), per-frame stats + 8 stills (middle of each style, end of the quiet part);
#   2. speed: pipelined, 1280x720 output at scale 0.5 (what MEDIUM does on a 720p wall), 150 frames.
# Owner 2026-12-04: lamps stay off at night, and only walls whose fan can run with the lamp off
# (the H726 family: HY450, HY450 Max, HY350 Max, HY450C; `/sys/class/prj/fan2power`) may run it,
# with the fan on. `start` switches the fan on and refuses a wall whose fan does not spin
# (fg_rpm in /sys/class/prj/info) or whose lamp is lit. Before each preset the unit checks the fan
# still spins (else it switches it on again, and waits) and that the CPU is under 70 degC; `stop`
# and the end of the run leave the fan on for 3 more minutes, then switch it off (the dark default).
# The HY450C's fan is on its own pin (agent FanPin, root): not handled here, so it is refused.
# Lamp, scenes and the app are untouched.
# Needs: source /mnt/nvme0n1p6/hy300/env.sh, HY300_AGENT and a lease on the unit
# (bin/hy300-lease), the bench built (musicviz/src/test/native/bench.sh with PMV_BUILD_ONLY=1)
# and the test music (tools/musicviz/make_audio.py).
set -eu
BENCH=${PMV_BENCH_BIN:-${TMPDIR:?source env.sh}/pmv_bench_build/pmv_bench}
AUDIO=${MV3_AUDIO:-/mnt/nvme0n1p6/hy300/musicviz/eval/audio/test.f32}
D=/data/local/tmp/mv3
# stills (seconds) near the middle of each 15 s part (piano ambient pop hiphop house techno dnb) and
# at the end of the quiet part; each preset plays the whole 115 s of test music, at whatever frame
# rate the unit manages (owner 2026-12-04: run under the dark CPU cap, ~18-20 fps on an H726)
STILLS_T=8,23,38,53,68,83,98,114
SECONDS_=${MV3_SECONDS:-115}
FRAMES=4000

addr() {
  awk -v u="$1" '!/^#/ { n = split($1, a, ","); for (i = 1; i <= n; i++) if (a[i] == u) { print $2; exit } }' \
    /mnt/nvme0n1p6/hy300/units.conf
}

use() {
  A=$(addr "$1")
  [ -n "$A" ] || { echo "unit $1 not in units.conf" >&2; exit 2; }
  export ANDROID_SERIAL=$A
  adb connect "$A" >/dev/null 2>&1 || true
}

case "${1:-}" in
start)
  unit=$2; src=$3
  hy300-lease check "$unit"
  use "$unit"
  # the lamp must be off and the fan must run alone (H726)
  adb shell '[ -w /sys/class/prj/fan2power ] && [ "$(getprop ro.hardware)" != sun50iw12p1 ]' ||
    { echo "$unit: no fan switch that works with the lamp off (H713?): refused" >&2; exit 3; }
  case "$(adb shell 'getprop persist.sys.modelName; getprop ro.miracast.name' | tr -d '\r')" in
    *HY450C*) echo "$unit: HY450C, its fan is on its own pin: refused" >&2; exit 3 ;;
  esac
  bl=$(adb shell 'cat /sys/class/backlight/*/bl_power 2>/dev/null | head -1' | tr -d '\r')
  [ "$bl" = 1 ] || [ "$bl" = 5 ] || { echo "$unit: lamp lit (bl_power=$bl): refused (lamps stay off)" >&2; exit 3; }
  adb shell 'echo 1 > /sys/class/prj/fan2power'
  sleep 6
  rpm=$(adb shell 'grep -o "fg_rpm=[0-9]*" /sys/class/prj/info' | tr -dc 0-9)
  [ "${rpm:-0}" -gt 1000 ] || { echo "$unit: fan does not spin (fg_rpm=$rpm): refused" >&2; exit 3; }
  echo "$unit: fan on, $rpm rpm, lamp off"
  adb shell "rm -rf $D; mkdir -p $D/in $D/out"
  adb push -q "$BENCH" $D/pmv_bench
  adb push -q "$AUDIO" $D/test.f32
  for f in "$src"/*.milk; do adb push -q "$f" $D/in/; done
  cat > "${TMPDIR}/mv3_run.sh" <<EOF
cd $D
for f in in/*.milk; do
  id=\$(basename "\$f" .milk)
  grep -qx "\$id" done.txt 2>/dev/null && continue
  while :; do
    rpm=\$(grep -o "fg_rpm=[0-9]*" /sys/class/prj/info | tr -dc 0-9)
    if [ "\${rpm:-0}" -lt 1000 ]; then echo "fan stopped \$(date +%T), on again" >> log.txt; echo 1 > /sys/class/prj/fan2power; sleep 30; continue; fi
    [ "\$(cat /sys/class/thermal/thermal_zone0/temp)" -gt 70000 ] || break
    echo "hot \$(date +%T) \$(cat /sys/class/thermal/thermal_zone0/temp)" >> log.txt; sleep 60
  done
  echo "== \$id \$(date +%T) cpu \$(cat /sys/class/thermal/thermal_zone0/temp) fan \$rpm" >> log.txt
  PMV_REALTIME=1 PMV_SECONDS=$SECONDS_ PMV_PCM=test.f32 PMV_STATS=out PMV_STILLS=out PMV_STILLS_T=$STILLS_T \
    timeout 240 ./pmv_bench 640 360 $FRAMES 32 24 "\$f" >> log.txt 2>&1
  echo "rc=\$? \$id" >> log.txt
  echo "== \$id" >> speed.txt
  PMV_PIPELINE=1 PMV_SCALE=0.5 timeout 60 ./pmv_bench 1280 720 150 32 24 "\$f" >> speed.txt 2>&1 || echo "rc=\$? \$id" >> speed.txt
  echo "\$id" >> done.txt
done
echo ALLDONE >> done.txt
# fan off only in the dark: on the H726 fan2power=0 stops the fan with the lamp lit too (p7, 2026-12-05)
sleep 180; [ "\$(cat /sys/class/backlight/*/bl_power | head -1)" = 1 ] && echo 0 > /sys/class/prj/fan2power
EOF
  adb push -q "${TMPDIR}/mv3_run.sh" $D/run.sh
  # in a subshell: on Android 14 a plain `setsid ... &` kept adb shell waiting for the whole run
  adb shell "chmod 755 $D/pmv_bench; cd $D && (setsid nohup sh run.sh > /dev/null 2>&1 < /dev/null &); true"
  sleep 2
  echo "$unit: started $(adb shell "ls $D/in | wc -l") presets"
  ;;
status)
  use "$2"
  adb shell "cd $D 2>/dev/null && echo \"done \$(grep -cv ALLDONE done.txt 2>/dev/null || echo 0)/\$(ls in | wc -l) \$(grep -c ALLDONE done.txt 2>/dev/null) cpu \$(cat /sys/class/thermal/thermal_zone0/temp) gpu \$(cat /sys/class/thermal/thermal_zone1/temp) \$(grep -o 'fg_rpm=[0-9]*' /sys/class/prj/info) bl \$(cat /sys/class/backlight/*/bl_power | head -1)\"; tail -3 log.txt"
  ;;
pull)
  unit=$2; dst=$3
  use "$unit"
  mkdir -p "$dst/out"
  adb exec-out "cat $D/log.txt" > "$dst/log-$unit.txt" || true
  adb exec-out "cat $D/speed.txt" > "$dst/speed-$unit.txt" || true
  for id in $(adb exec-out "cat $D/done.txt 2>/dev/null" | grep -v ALLDONE); do
    [ -f "$dst/out/$id.pulled" ] && continue
    adb exec-out "cd $D/out && tar -cf - \$(ls | grep '^$id[.@]')" | tar -xf - -C "$dst/out"
    adb shell "cd $D/out && rm -f \$(ls | grep '^$id[.@]')"
    : > "$dst/out/$id.pulled"
  done
  echo "$unit: $(ls "$dst/out" | grep -c '\.pulled$') pulled in all"
  ;;
stop)
  use "$2"
  # by pid: toybox pkill -f did not match on the walls (2026-12-04)
  adb shell 'for p in $(ps -A -o PID,ARGS | grep -E "sh run.sh|pmv_bench|timeout (240|60) " | grep -v grep | cut -c1-6); do kill $p; done; sleep 1; echo "left: $(ps -A -o ARGS | grep -cE "^(sh run.sh|pmv_bench)")"'
  adb shell '(setsid sh -c "sleep 180; [ \"\$(cat /sys/class/backlight/*/bl_power | head -1)\" = 1 ] && echo 0 > /sys/class/prj/fan2power" > /dev/null 2>&1 < /dev/null &); true'
  echo "$2: stopped; fan off in 3 min"
  ;;
watch)
  dst=$2; shift 2
  while :; do
    left=0
    for u in "$@"; do
      "$0" pull "$u" "$dst" || true
      use "$u"
      adb exec-out "cat $D/done.txt 2>/dev/null" | grep -q ALLDONE || left=$((left + 1))
    done
    hy300-lease renew -t 90 "$@" >/dev/null 2>&1 || true
    [ "$left" -eq 0 ] && { echo "all done $(date +%T)"; break; }
    sleep 300
  done
  ;;
*)
  sed -n '2,12p' "$0"; exit 2 ;;
esac
