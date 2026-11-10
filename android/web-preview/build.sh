#!/bin/sh
# Builds the web preview (Phase MW) with Emscripten: same C sources as :synth, :musicviz and
# :audiofeatures. Output (never in the source tree):
#   $HY300_BUILD_ROOT/web-preview/site/  index.html, app.js, synth-worklet.js, *.wasm, polymedia.js
# Serve it with ./serve.py (adds /presets/ from a preset directory on the host).
# Needs the emsdk on the DATA partition (toolchain/emsdk, see AGENTS.md).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
D=/mnt/nvme0n1p6/hy300
[ -d "$D/toolchain/emsdk" ] || { echo "no emsdk in $D/toolchain/emsdk (DATA mounted?)" >&2; exit 1; }
out=${HY300_BUILD_ROOT:-$D}/build/web-preview${HY300_BUILD_TAG:+-$HY300_BUILD_TAG}
# Keep every Emscripten/Node cache and temp file off the RAM-backed root.
export EM_CONFIG=$D/toolchain/emsdk/.emscripten EM_CACHE=$D/toolchain/emsdk/upstream/emscripten/cache
export TMPDIR=$D/tmp HOME=$D/toolchain/emsdk-home
mkdir -p "$HOME" "$out/cmake" "$out/site"
. "$D/toolchain/emsdk/emsdk_env.sh" >/dev/null 2>&1

emcmake cmake -S "$here" -B "$out/cmake" -G Ninja -DCMAKE_MAKE_PROGRAM="$(command -v ninja || echo "$D/toolchain/android-sdk/cmake/3.22.1/bin/ninja")" >/dev/null
if [ "${SYNTH_ONLY:-0}" = 1 ]; then
    cmake --build "$out/cmake" -j "${JOBS:-4}" --target polysynth
else
    cmake --build "$out/cmake" -j "${JOBS:-4}" --target polysynth polymedia
fi

s=$out/site
cp "$out/cmake/polysynth.wasm" "$s/"
if [ "${SYNTH_ONLY:-0}" != 1 ]; then
    cp "$here"/web/index.html "$here"/web/app.js "$here"/web/tap-worklet.js "$s/"
    cp "$out/cmake/polymedia.js" "$out/cmake/polymedia.wasm" "$s/"
fi
# The worklet scope can't import scripts: one file = polyfills + Emscripten glue + processor.
{
    cat "$here/web/worklet-prelude.js"
    cat "$out/cmake/polysynth.js"
    cat "$here/web/synth-worklet.js"
} > "$s/synth-worklet.js"
ls -l "$s"
