#!/bin/sh
# Run the DATA Blender headless with HOME/TMPDIR on DATA (never ~ or /tmp).
DATA=/mnt/nvme0n1p6/hy300
export HOME=$DATA/tmp/entity/blender-home TMPDIR=$DATA/tmp
mkdir -p "$HOME"
exec nice -n 10 "$DATA/toolchain/blender/blender" -b --factory-startup "$@"
