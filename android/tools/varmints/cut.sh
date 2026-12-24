#!/bin/sh
# Cuts a creature's picture into puppet parts and shows it as a wall would (see cut.py and VarmintPreview.kt).
#   cut.sh <species> [film]     -> $VARM/out/<species>/{real,walk,poses}.png, film.mp4; $VARM/rigs/<species>.{rig,webp,png}
#   cut.sh --ship <species>...  -> copies rig + webp into the app's assets
#   cut.sh --moves <species>... -> how it moves when left alone: numbers, and out/<species>/moves.png
#   cut.sh --tricks [species]... -> out/tricks.png, what each does when it is asked to (R2)
#   cut.sh --party <seed> [led]  -> out/party.png: one calls the others (L2)
#   cut.sh --classes            -> takes the walking code from the last build (hy300-build :core:compileTestKotlin)
set -eu
HERE=$(cd "$(dirname "$0")" && pwd); DATA=/mnt/nvme0n1p6/hy300
export VARM=${VARM:-$DATA/tmp/varm3}
if [ "$1" = --ship ]; then shift; for s in "$@"; do cp "$VARM/rigs/$s.rig" "$VARM/rigs/$s.webp" "$HERE/../../agent/src/main/assets/varmints/"; done; exit; fi
if [ "$1" = --classes ]; then rm -rf "$VARM/classes"; mkdir -p "$VARM/classes"; for d in main test; do cp -r "${BUILT:-$DATA/build/android-varmints-v3/core/classes/kotlin}/$d" "$VARM/classes/"; done; exit; fi
K=$(find "$DATA/gradle-home/caches/modules-2" -name 'kotlin-stdlib-2.3.*[0-9].jar' | head -1)
C=${CLASSES:-$VARM/classes}
if [ "$1" = --moves ]; then shift; exec "$DATA/toolchain/jdk/bin/java" -Xmx1g -cp "$C/main:$C/test:$K" io.github.bogdanr.polyorama.core.VarmintPreview "$VARM/rigs" moves "$VARM/out" "$@"; fi
if [ "$1" = --tricks ] || [ "$1" = --party ]; then W=${1#--}; shift; exec "$DATA/toolchain/jdk/bin/java" -Xmx1g -cp "$C/main:$C/test:$K" io.github.bogdanr.polyorama.core.VarmintPreview "$VARM/rigs" "$W" "$VARM/out" "$@"; fi
S=$1
"$DATA/brain/venv/bin/python" "$HERE/cut.py" "${SPEC:-$HERE/creatures/$S.toml}" "$VARM/rigs"
"$DATA/toolchain/jdk/bin/java" -Xmx1g -cp "$C/main:$C/test:$K" io.github.bogdanr.polyorama.core.VarmintPreview "$VARM/rigs" "$S" "$VARM/out/$S" ${2:-}
if [ "${2:-}" = film ]; then ffmpeg -y -loglevel error -framerate 30 -i "$VARM/out/$S/frames/%04d.png" -pix_fmt yuv420p -crf 20 "$VARM/out/$S/film.mp4"; rm -r "$VARM/out/$S/frames"; fi
echo "$VARM/out/$S"
