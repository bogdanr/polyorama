#!/bin/sh
# Host test of afx.c + vendored aubio (onset, tempo, notes, pitch). Output goes to $TMPDIR.
set -e
here=$(cd "$(dirname "$0")" && pwd)
aub=$here/../../../../third_party/aubio/src
cpp=$here/../../main/cpp
out=${TMPDIR:-/tmp}/afx_test
srcs=$(find "$aub" -name '*.c' ! -path '*/synth/sampler.c' | sort)
${CC:-cc} -std=gnu11 -O2 -w $(cat "$cpp/aubio_defs.txt") -I"$aub" -I"$cpp" -o "$out" \
    "$here/afx_test.c" "$cpp/afx.c" $srcs -lm
exec "$out" "$@"
