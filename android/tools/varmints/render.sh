#!/bin/sh
# Renders a creature's model with Blender, one render at a time on this host: render.sh <options of render_creature.py>
# (paths below $VARM unless absolute). --script FILE.py runs another Blender script instead.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd); DATA=/mnt/nvme0n1p6/hy300
export VARM=${VARM:-$DATA/tmp/varm3}
cd "$VARM"
S=$HERE/render_creature.py; if [ "$1" = --script ]; then S=$2; shift 2; fi
exec flock "$VARM/blender.lock" nice "$DATA/toolchain/blender/blender" -b --python "$S" -- "$@"
