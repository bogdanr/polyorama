#!/bin/sh
# The encoder on a wall (the NEON path cannot run on the host): builds ubm_test for armeabi-v7a with the
# NDK, pushes it and the references (android/tools/brain/reference.py) to /data/local/tmp/ubm, copies the
# packs the agent already downloaded (files/brain/, as root) or pushes them from DATA, and runs it.
# Lease the wall first (hy300-lease); remove the folder afterwards with `arm.sh clean`.
#
#   ANDROID_SERIAL=<wall address> arm.sh [variant] [runs] [threads] [pack filter]
#   ANDROID_SERIAL=<wall address> arm.sh clean
#
# variants (compiler flags of ubm.c; "neon" = what CMakeLists.txt ships):
#   neon        -O3 -mfpu=neon-vfpv4 -ffast-math         NEON kernels (shipped)
#   neon-exact  -O3 -mfpu=neon-vfpv4 -fno-math-errno     NEON kernels without fast-math
#   neon-inreg  neon, int8 rows widened inside the dot product (2 rows x 4 tokens) instead of per 4-row panel
#   c-O2        plain C, -O2 (the build before NEON)
#   c-fast      plain C, -O3 -ffast-math -mfpu=neon-vfpv4 (what the compiler vectorises by itself)
set -e
here=$(cd "$(dirname "$0")" && pwd)
cpp=$here/../../main/cpp
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the wall}"
. /mnt/nvme0n1p6/hy300/env.sh >/dev/null
dst=/data/local/tmp/ubm
if [ "${1:-}" = clean ]; then adb shell "rm -rf $dst"; echo "removed $dst"; exit 0; fi
variant=${1:-neon}
runs=${2:-10}
threads=${3:-1,2,4}
filter=${4:-}
ref=${UBM_REF:-/mnt/nvme0n1p6/hy300/brain/ref}
packs=${UBM_PACKS:-/mnt/nvme0n1p6/hy300/brain/packs}
cc=$ANDROID_HOME/ndk/26.3.11579264/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi30-clang
case $variant in
  neon) flags="-O3 -mfpu=neon-vfpv4 -ffast-math" ;;
  neon-exact) flags="-O3 -mfpu=neon-vfpv4 -fno-math-errno" ;;
  neon-inreg) flags="-O3 -mfpu=neon-vfpv4 -ffast-math -DUBM_INT8_INREG" ;;
  c-O2) flags="-O2 -DUBM_NO_NEON" ;;
  c-fast) flags="-O3 -mfpu=neon-vfpv4 -ffast-math -DUBM_NO_NEON" ;;
  *) echo "unknown variant $variant" >&2; exit 2 ;;
esac
out=${TMPDIR:-/tmp}/ubm_test-$variant
# shellcheck disable=SC2086
"$cc" -std=gnu11 -Wall -fPIE -pie $flags -I"$cpp" -o "$out" "$here/ubm_test.c" "$cpp/ubm.c" -lm
adb shell "mkdir -p $dst/ref $dst/packs"
adb push -q "$out" "$dst/" >/dev/null
if [ "$(adb shell "ls $dst/ref/index.txt 2>/dev/null")" = "" ]; then
  adb push -q "$ref/index.txt" "$ref"/*.f32 "$dst/ref/" >/dev/null
fi
agent=/data/data/io.github.bogdanr.polyorama.agent/files/brain
for id in ubm-tiny-f32 ubm-tiny-int8 ubm-small-f32 ubm-small-int8; do
  case $id in *"$filter"*) ;; *) continue ;; esac
  want=$(stat -c %s "$packs/$id/model.ubm")
  have=$(adb shell "stat -c %s $dst/packs/$id/model.ubm 2>/dev/null" | tr -d '\r')
  [ "$have" = "$want" ] && continue
  adb shell "mkdir -p $dst/packs/$id"
  adb shell "su -c 'f=\$(ls $agent/$id/*-model.ubm 2>/dev/null | head -1); [ -n \"\$f\" ] && cp \"\$f\" $dst/packs/$id/model.ubm && chmod 644 $dst/packs/$id/model.ubm && chown shell:shell $dst/packs/$id/model.ubm'" || true
  have=$(adb shell "stat -c %s $dst/packs/$id/model.ubm 2>/dev/null" | tr -d '\r')
  [ "$have" = "$want" ] || adb push -q "$packs/$id/model.ubm" "$dst/packs/$id/model.ubm" >/dev/null
done
adb shell "cd $dst && ./ubm_test-$variant ref packs $runs $threads '$filter'"
