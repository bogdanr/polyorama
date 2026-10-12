# Sourced by the host tools (probe spike scripts, ../../hy300). Picks the projector to talk to
# and serializes access to it, so several people/agents can work on different units at once.
#
# Unit selection, first match wins:
#   HY300_ADDR=ip:port          explicit address
#   HY300_UNIT=name             looked up in the unit map (aliases allowed, see below)
#   ANDROID_SERIAL=ip:port      the adb default device of this shell
#   exactly one adb device      connected
# Otherwise the tool refuses to run instead of guessing.
#
# Unit map ($HY300_UNITS, default $HY300_BUILD_ROOT/units.conf), one unit per line:
#   <name>[,<alias>...] <ip:port> [<fallback ip:port>...]
# (The old guard-owner column, shell|probe|agent, is ignored if present: since standby plan v3
# the Polyorama launcher owns the lamp wherever it is installed, hy300_standby.sh checks that.)
#
# Locks: $HY300_BUILD_ROOT/locks/<unit>.lock (flock). Multi-unit runs lock in map order.

HY300_LOCK_DIR=${HY300_BUILD_ROOT:-/mnt/nvme0n1p6/hy300}/locks
HY300_UNITS=${HY300_UNITS:-${HY300_BUILD_ROOT:-/mnt/nvme0n1p6/hy300}/units.conf}

# Print "name addr..." for a unit name/alias, or for an address found in the map.
unit_lookup() { # key
  [ -f "$HY300_UNITS" ] || return 1
  awk -v k="$1" '!/^[[:space:]]*(#|$)/ {
      n = split($1, names, ","); hit = 0; a = ($2 ~ /^(shell|probe|agent)$/) ? 3 : 2
      for (i = 1; i <= n; i++) if (names[i] == k) hit = 1
      for (i = a; i <= NF; i++) if ($i == k || $i == k ":5555") hit = 1
      if (hit) { s = names[1]; for (i = a; i <= NF; i++) s = s " " $i; print s; exit }
    }' "$HY300_UNITS"
}

# First address of a map line that adb can reach (tries adb connect with a short timeout).
unit_reachable_addr() { # addr...
  local a out nl=$'\n' tab=$'\t'
  for a in "$@"; do
    out=$(adb devices 2>/dev/null)
    case "$nl$out" in *"$nl$a${tab}device"*) echo "$a"; return 0 ;; esac
    out=$(timeout 5 adb connect "$a" 2>/dev/null)
    case $out in *"connected to"*) echo "$a"; return 0 ;; esac
  done
  return 1
}

# Sets UNIT_NAME, UNIT_ADDR, UNIT_HOST. Returns 1 (with a message) if ambiguous.
unit_resolve() {
  local line key=""
  if [ -n "${HY300_ADDR:-}" ]; then key=$HY300_ADDR
  elif [ -n "${HY300_UNIT:-}" ]; then key=$HY300_UNIT
  elif [ -n "${ANDROID_SERIAL:-}" ]; then key=$ANDROID_SERIAL
  else
    local devs; devs=$(adb devices 2>/dev/null | awk 'NR > 1 && $2 == "device" { print $1 }')
    if [ "$(printf '%s\n' "$devs" | grep -c .)" = 1 ]; then key=$devs
    else
      echo "Which projector? Set HY300_UNIT (see $HY300_UNITS), HY300_ADDR or ANDROID_SERIAL." >&2
      [ -n "$devs" ] && echo "Connected: $(echo $devs)" >&2
      return 1
    fi
  fi
  if line=$(unit_lookup "$key") && [ -n "$line" ]; then
    set -- $line
    UNIT_NAME=$1; shift
    if [ -n "${HY300_ADDR:-}" ]; then
      case $HY300_ADDR in *:*) UNIT_ADDR=$HY300_ADDR ;; *) UNIT_ADDR=$HY300_ADDR:5555 ;; esac
    else UNIT_ADDR=$(unit_reachable_addr "$@") || { echo "$UNIT_NAME not reachable at: $*" >&2; return 1; }
    fi
  else
    [ -n "${HY300_UNIT:-}" ] && [ -z "${HY300_ADDR:-}" ] && { echo "unknown unit '$HY300_UNIT' (not in $HY300_UNITS)" >&2; return 1; }
    case $key in *:*) UNIT_ADDR=$key ;; *) UNIT_ADDR=$key:5555 ;; esac
    UNIT_NAME=${UNIT_ADDR%:*}
  fi
  UNIT_HOST=${UNIT_ADDR%:*}
}

# Resolve a space-separated list of units/addresses (multi-unit runs). Sets UNITS_ADDRS and
# UNITS_NAMES in the same order. An empty list means every unit in the map.
units_resolve() { # list
  local k list=${1:-}
  UNITS_ADDRS=""; UNITS_NAMES=""
  [ -n "$list" ] || list=$(awk '!/^[[:space:]]*(#|$)/ { split($1, n, ","); print n[1] }' "$HY300_UNITS" 2>/dev/null)
  [ -n "$list" ] || { echo "no units given and no unit map at $HY300_UNITS" >&2; return 1; }
  for k in $list; do
    HY300_ADDR="" HY300_UNIT="" ANDROID_SERIAL="" _unit_one "$k" || return 1
  done
  UNITS_ADDRS=${UNITS_ADDRS# }; UNITS_NAMES=${UNITS_NAMES# }
}
_unit_one() {
  case $1 in *.*.*.*) HY300_ADDR=$1 ;; *) HY300_UNIT=$1 ;; esac
  unit_resolve || return 1
  UNITS_ADDRS="$UNITS_ADDRS $UNIT_ADDR"; UNITS_NAMES="$UNITS_NAMES $UNIT_NAME"
}

# Leases: a time-limited claim on a unit that outlives one command, for interactive sessions
# (an agent or person working on a unit for minutes). File $HY300_LOCK_DIR/<unit>.lease:
#   holder=<id> until=<epoch> since=<epoch> reason=<text>
# The holder id is $HY300_AGENT (e.g. "lane-b"); without it the tools act as "anonymous" and
# can't use a unit someone else leased. Expired leases are ignored. Managed by bin/hy300-lease.
lease_read() { # unit -> sets LEASE_HOLDER LEASE_UNTIL LEASE_SINCE LEASE_REASON; 1 if none/expired
  local f="$HY300_LOCK_DIR/$1.lease" line
  LEASE_HOLDER=""; LEASE_UNTIL=0; LEASE_SINCE=0; LEASE_REASON=""
  [ -f "$f" ] || return 1
  line=$(head -1 "$f")
  LEASE_HOLDER=$(printf '%s\n' "$line" | sed -n 's/.*holder=\([^ ]*\).*/\1/p')
  LEASE_UNTIL=$(printf '%s\n' "$line" | sed -n 's/.*until=\([0-9]*\).*/\1/p')
  LEASE_SINCE=$(printf '%s\n' "$line" | sed -n 's/.*since=\([0-9]*\).*/\1/p')
  LEASE_REASON=$(printf '%s\n' "$line" | sed -n 's/.*reason=//p')
  [ "${LEASE_UNTIL:-0}" -gt "$(date +%s)" ]
}

# OK if the unit has no live lease, or the lease belongs to $HY300_AGENT.
lease_ok() { # unit
  lease_read "$1" || return 0
  [ "$LEASE_HOLDER" = "${HY300_AGENT:-anonymous}" ] && return 0
  echo "$1 is leased by $LEASE_HOLDER until $(date -d @"$LEASE_UNTIL" '+%T') ($LEASE_REASON)." \
       "Set HY300_AGENT if that's you; otherwise wait or ask (hy300-lease status)." >&2
  return 1
}

# Take the per-unit lock(s) for the rest of the script, without waiting. Locks are taken in
# map order (units not in the map last), so two multi-unit runs can't deadlock. fd 20, 21, ...
unit_lock() { # name...
  local n i fd=20 sorted
  mkdir -p "$HY300_LOCK_DIR"
  sorted=$(for n in "$@"; do
      i=$(awk -v k="$n" '!/^[[:space:]]*(#|$)/ { c++; split($1, a, ","); if (a[1] == k) { print c; exit } }' "$HY300_UNITS" 2>/dev/null)
      echo "${i:-999} $n"
    done | sort -n -k1,1 -k2 | cut -d' ' -f2)
  for n in $sorted; do
    lease_ok "$n" || return 1
    eval "exec $fd>\"$HY300_LOCK_DIR/$n.lock\""
    if ! flock -n $fd; then
      echo "$n is busy: $(cat "$HY300_LOCK_DIR/$n.owner" 2>/dev/null || echo 'another run')" >&2
      return 1
    fi
    echo "$(date '+%F %T') pid $$ $(basename "$0") $*" > "$HY300_LOCK_DIR/$n.owner"
    fd=$((fd + 1))
  done
}

# Commit of the probe installed on a unit (from its versionName, see build.gradle.kts).
unit_app_version() { # addr [package]
  timeout 20 adb -s "$1" shell dumpsys package "${2:-io.github.bogdanr.polyorama.probe}" 2>/dev/null |
    awk -F= '/versionName=/ { print $2; exit }' | tr -d '\r'
}

# Commit of this script tree (for result summaries).
tree_version() { git -C "$(dirname "$0")" describe --always --dirty --abbrev=8 2>/dev/null || echo unknown; }
