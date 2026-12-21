#!/bin/sh
# Builds pse_test for the unit (NDK, armeabi-v7a) and runs it there over adb:
#   HY300_UNIT=p2 bench.sh            correctness test + polyphony bench (silent, offline)
#   HY300_UNIT=p2 bench.sh sampler    the sampler's engine test + the cost of 16 pads (silent, offline)
#   HY300_UNIT=p2 bench.sh live 5 [vel]   also plays a piano arpeggio through AAudio
#                                     (vel 0.05-1, default 0.25 = quiet)
#   HY300_UNIT=p2 bench.sh only-live 5 [vel]   the same, without the offline test and bench
# Needs a lease on the unit for "live" (it makes sound). Binary goes to /data/local/tmp only.
set -e
: "${ANDROID_HOME:?source /mnt/nvme0n1p6/hy300/env.sh first}"
here=$(cd "$(dirname "$0")" && pwd)
amy=$here/../../../../third_party/amy/src
cpp=$here/../../main/cpp
out=${TMPDIR:?}/pse_test_arm
cc=$ANDROID_HOME/ndk/26.3.11579264/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi30-clang
srcs=""
for f in algorithms amy api custom cv_trigger note_output delay envelope examples filters \
         instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm \
         sequencer transfer amy_midi; do srcs="$srcs $amy/$f.c"; done
if [ "${1:-}" = sampler ]; then
  # The sampler's engine test and the cost of 16 pads on the unit (silent, offline).
  out=${TMPDIR:?}/pse_sampler_arm
  "$cc" -std=gnu11 -O2 -DAMY_SAMPLE_RATE=48000 -DBLOCK_SIZE_BITS=7 -DAMY_NO_MINIAUDIO \
      -w -I"$amy" -I"$cpp" -o "$out" "$here/sampler_test.c" "$cpp/pse.c" "$cpp/pse_platform.c" \
      "$cpp/pse_aaudio.c" $srcs -laaudio -llog -lm
  export ANDROID_SERIAL=$(awk -v u="${HY300_UNIT:?}" '!/^#/ { n = split($1, a, ","); for (i = 1; i <= n; i++) if (a[i] == u) { print $2; exit } }' \
      /mnt/nvme0n1p6/hy300/units.conf)
  adb connect "$ANDROID_SERIAL" >/dev/null
  adb push -q "$out" /data/local/tmp/pse_sampler >/dev/null
  adb shell chmod 755 /data/local/tmp/pse_sampler
  timeout 180 adb shell /data/local/tmp/pse_sampler 2>/dev/null
  exit
fi
"$cc" -std=gnu11 -O2 -DAMY_SAMPLE_RATE=48000 -DBLOCK_SIZE_BITS=7 -DAMY_NO_MINIAUDIO \
    -w -I"$amy" -I"$cpp" -o "$out" "$here/pse_test.c" "$cpp/pse.c" "$cpp/pse_platform.c" \
    "$cpp/pse_aaudio.c" $srcs -laaudio -llog -lm

case "${HY300_UNIT:-}" in
  "") [ -n "${ANDROID_SERIAL:-}" ] || { echo "set HY300_UNIT or ANDROID_SERIAL"; exit 2; } ;;
  *) export ANDROID_SERIAL=$(awk -v u="$HY300_UNIT" '!/^#/ { n = split($1, a, ","); for (i = 1; i <= n; i++) if (a[i] == u) { print $2; exit } }' \
        /mnt/nvme0n1p6/hy300/units.conf)
     [ -n "$ANDROID_SERIAL" ] || { echo "unit $HY300_UNIT not in units.conf"; exit 2; }
     adb connect "$ANDROID_SERIAL" >/dev/null ;;
esac
adb push -q "$out" /data/local/tmp/pse_test >/dev/null
adb shell chmod 755 /data/local/tmp/pse_test
if [ "${1:-}" != only-live ]; then
  timeout 60 adb shell /data/local/tmp/pse_test
  timeout 120 adb shell /data/local/tmp/pse_test bench
fi
case "${1:-}" in
  live|only-live) timeout 60 adb shell /data/local/tmp/pse_test live "${2:-5}" "${3:-0.25}" ;;
esac
