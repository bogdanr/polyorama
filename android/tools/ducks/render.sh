#!/bin/sh
# render.sh <script.py> <args...>   one Blender at a time on this host: waits for the lock every scene shares
set -eu
HERE=$(cd "$(dirname "$0")" && pwd); DATA=/mnt/nvme0n1p6/hy300; S=$HERE/$1; shift
export TMPDIR=$DATA/tmp PYTHONDONTWRITEBYTECODE=1
exec flock "$DATA/scenes/blender.lock" nice "$DATA/toolchain/blender/blender" -b --factory-startup --threads 6 --python "$S" -- "$@"
