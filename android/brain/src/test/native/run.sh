#!/bin/sh
# Host test of ubm.c (the Universal Brain EEG encoder, plain C path) against the PyTorch references of
# android/tools/brain/reference.py, on the packs of convert.py; also checks that 2 threads give the
# same bits as 1. Output binary goes to $TMPDIR. The NEON path is tested on a wall: arm.sh.
#   run.sh [ref dir] [packs dir] [bench runs] [threads] [pack filter]
set -e
here=$(cd "$(dirname "$0")" && pwd)
cpp=$here/../../main/cpp
out=${TMPDIR:-/tmp}/ubm_test
${CC:-cc} -std=gnu11 -O2 -Wall -Wextra -Wno-unused-parameter -pthread -I"$cpp" -o "$out" "$here/ubm_test.c" "$cpp/ubm.c" -lm
exec "$out" "${1:-/mnt/nvme0n1p6/hy300/brain/ref}" "${2:-/mnt/nvme0n1p6/hy300/brain/packs}" "${3:-5}" "${4:-1,2}" "${5:-}"
