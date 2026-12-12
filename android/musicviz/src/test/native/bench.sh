#!/bin/sh
# Builds the headless projectM bench (pmv_bench.cpp, EGL pbuffer) with the NDK and runs it on a
# unit over adb. Silent and windowless: the projector keeps showing whatever it shows.
#   HY300_UNIT=p2 bench.sh [presets_dir_on_host]
# Presets (.milk) are pushed to /data/local/tmp/pmv_presets; without a dir only "idle://" runs.
# Resolutions: 1280x720, 960x540, 640x360; meshes 48x32 and 32x24. Output also saved to $TMPDIR.
# PMV_SCALES="1 0.75 0.5 0.375": instead, output 1280x720 (the screen) with presets rendered at
# each scale and upscaled in the final copy (HY300 PATCH 0002), mesh ${PMV_MESH:-32 24}.
# PMV_PIPELINE / PMV_DUMP / PMV_REALTIME / PMV_STILLS_AT are passed through to pmv_bench.
# PMV_PCM=<host file>: pushed to /data/local/tmp/pmv.pcm and used as the audio (pmv_bench header).
# PMV_STATS=1 / PMV_STILLS=1: per-frame stats / stills go to /data/local/tmp/pmv_out on the unit.
# PMV_BUILD_ONLY=1: only build; the binary is $TMPDIR/pmv_bench_build/pmv_bench.
set -e
: "${ANDROID_HOME:?source /mnt/nvme0n1p6/hy300/env.sh first}"
here=$(cd "$(dirname "$0")" && pwd)
cpp=$here/../../main/cpp
b=${TMPDIR:?}/pmv_bench_build
cm=$ANDROID_HOME/cmake/3.22.1/bin
"$cm/cmake" -S "$cpp" -B "$b" -G Ninja -DCMAKE_MAKE_PROGRAM="$cm/ninja" \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_HOME/ndk/26.3.11579264/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=armeabi-v7a -DANDROID_PLATFORM=android-30 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release -DPMV_BENCH=ON >/dev/null
nice "$cm/ninja" -C "$b" -j4 pmv_bench >/dev/null
[ -n "${PMV_BUILD_ONLY:-}" ] && { echo "$b/pmv_bench"; exit 0; }

case "${HY300_UNIT:-}" in
  "") [ -n "${ANDROID_SERIAL:-}" ] || { echo "set HY300_UNIT or ANDROID_SERIAL"; exit 2; } ;;
  *) export ANDROID_SERIAL=$(awk -v u="$HY300_UNIT" '!/^#/ { n = split($1, a, ","); for (i = 1; i <= n; i++) if (a[i] == u) { print $2; exit } }' \
        /mnt/nvme0n1p6/hy300/units.conf)
     [ -n "$ANDROID_SERIAL" ] || { echo "unit $HY300_UNIT not in units.conf"; exit 2; }
     adb connect "$ANDROID_SERIAL" >/dev/null ;;
esac
adb push -q "$b/pmv_bench" /data/local/tmp/pmv_bench >/dev/null
adb shell chmod 755 /data/local/tmp/pmv_bench
list=""
if [ -n "${1:-}" ]; then
  adb shell rm -rf /data/local/tmp/pmv_presets
  adb shell mkdir -p /data/local/tmp/pmv_presets
  for f in "$1"/*.milk; do
    adb push -q "$f" /data/local/tmp/pmv_presets/ >/dev/null
    list="$list '/data/local/tmp/pmv_presets/$(basename "$f")'"
  done
fi
log=$TMPDIR/pmv_bench-${HY300_UNIT:-unit}-$(date +%Y%m%d-%H%M).txt
pass=""
[ -n "${PMV_PIPELINE:-}" ] && pass="$pass PMV_PIPELINE=$PMV_PIPELINE"
[ -n "${PMV_DUMP:-}" ] && pass="$pass PMV_DUMP=$PMV_DUMP"
[ -n "${PMV_REALTIME:-}" ] && pass="$pass PMV_REALTIME=$PMV_REALTIME"
if [ -n "${PMV_PCM:-}" ]; then
  adb push -q "$PMV_PCM" /data/local/tmp/pmv.pcm >/dev/null
  pass="$pass PMV_PCM=/data/local/tmp/pmv.pcm"
fi
if [ -n "${PMV_STATS:-}${PMV_STILLS:-}" ]; then
  adb shell 'rm -rf /data/local/tmp/pmv_out; mkdir -p /data/local/tmp/pmv_out'
  [ -n "${PMV_STATS:-}" ] && pass="$pass PMV_STATS=/data/local/tmp/pmv_out"
  [ -n "${PMV_STILLS:-}" ] && pass="$pass PMV_STILLS=/data/local/tmp/pmv_out PMV_STILLS_AT=${PMV_STILLS_AT:-150}"
fi
if [ -n "${PMV_SCALES:-}" ]; then
  for s in $PMV_SCALES; do
    echo "== 1280 720 scale $s mesh ${PMV_MESH:-32 24}" | tee -a "$log"
    timeout 600 adb shell "$pass PMV_SCALE=$s /data/local/tmp/pmv_bench 1280 720 150 ${PMV_MESH:-32 24} $list" 2>&1 | tee -a "$log"
  done
  echo "saved $log"
  exit 0
fi
for res in "1280 720" "960 540" "640 360"; do
  for mesh in "48 32" "32 24"; do
    echo "== $res mesh $mesh" | tee -a "$log"
    timeout 600 adb shell "$pass /data/local/tmp/pmv_bench $res 150 $mesh $list" 2>&1 | tee -a "$log"
  done
done
echo "saved $log"
