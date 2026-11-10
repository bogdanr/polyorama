#!/bin/sh
# Host test of the synth engine (pse.c + vendored AMY), offline. Output goes to $TMPDIR.
#   run.sh          correctness test
#   run.sh bench    polyphony benchmark (host CPU; bench.sh runs it on a unit)
#   run.sh light-bench  silent callback costs with visual observation off/on
set -e
here=$(cd "$(dirname "$0")" && pwd)
amy=$here/../../../../third_party/amy/src
cpp=$here/../../main/cpp
out=${TMPDIR:-/tmp}/pse_test
srcs=""
for f in algorithms amy api custom cv_trigger note_output delay envelope examples filters \
         instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm \
         sequencer transfer amy_midi; do srcs="$srcs $amy/$f.c"; done
${CC:-cc} -std=gnu11 -O2 -DAMY_SAMPLE_RATE=48000 -DBLOCK_SIZE_BITS=7 -DAMY_NO_MINIAUDIO \
    -Wno-everything -w -I"$amy" -I"$cpp" -o "$out" \
    "$here/pse_test.c" "$cpp/pse.c" "$cpp/pse_platform.c" $srcs -lm -lpthread
exec "$out" "$@"
