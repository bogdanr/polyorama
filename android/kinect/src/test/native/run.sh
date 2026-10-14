#!/bin/sh
# Host test of the Kinect body pipeline (kbody.c). Build output goes to $TMPDIR (DATA partition on the dev host).
#   run.sh                    synthetic-scene unit test
#   run.sh replay <file> [--quiet]   replay a krec.sh recording through the pipeline
set -e
here=$(cd "$(dirname "$0")" && pwd)
cflags="-std=c11 -D_GNU_SOURCE -O2 -Wall -Wextra -Wno-unused-parameter"
if [ "$1" = replay ]; then
    shift
    out=${TMPDIR:-/tmp}/kreplay
    cc $cflags -o "$out" "$here/kreplay.c" "$here/../../main/cpp/kbody.c" -lm
    exec "$out" "$@"
fi
out=${TMPDIR:-/tmp}/kbody_test
cc $cflags -o "$out" "$here/kbody_test.c" "$here/../../main/cpp/kbody.c" -lm
"$out"
