#!/system/bin/sh
# Polyorama Provisioner - root + debloat + Polyorama install for Magcubic projectors.
#
# Runs as the app UID (untrusted_app_30). On these firmwares SELinux is
# permissive and /dev/block/mmcblk0 is readable *and* writable by that UID,
# which is what makes an unrooted APK able to patch its own boot slot.
#
# Usage:
#   provision.sh --assets <dir> --mode survey|check|apply --out <dir>
#                [--confirm-running-slot] [--export <dir>]... [--stage <dir>]
#
# <dir> is the app's files dir with bin/, magisk/, profiles/, boot/ copied in.
# survey: read-only facts. check: everything apply does up to the flash (dump,
# patch, verify, recovery set) and writes nothing to the eMMC. apply: the real run.
# --export: a directory (the app's own dir on a USB stick) that gets a copy of
# the recovery set when the running slot is patched in place.
# --stage: the app's first-boot bundle (device-protected storage, readable by root
# at post-fs-data): magiskbin/ (Magisk's /data/adb/magisk set), bootanimation.zip,
# probe.apk. The boot helper takes them from there on the first rooted boot.
# Exit codes: 0 ok, 1 usage, 2 unsupported device, 3 precondition, 4 step failed,
#             5 the run patches the running slot and --confirm-running-slot is missing.

set -u

ASSETS=""
MODE=""
OUT=""
CONFIRM_RUNNING=no
EXPORTS=""
STAGE=""
while [ $# -gt 0 ]; do
  case "$1" in
    --assets) ASSETS="$2"; shift 2 ;;
    --mode)   MODE="$2";   shift 2 ;;
    --out)    OUT="$2";    shift 2 ;;
    --export) EXPORTS="$EXPORTS $2"; shift 2 ;;
    --stage)  STAGE="$2";  shift 2 ;;
    --confirm-running-slot) CONFIRM_RUNNING=yes; shift ;;
    *) echo "unknown argument: $1" >&2; exit 1 ;;
  esac
done
[ -n "$ASSETS" ] && [ -n "$MODE" ] && [ -n "$OUT" ] || { echo "usage: provision.sh --assets DIR --mode survey|check|apply --out DIR [--confirm-running-slot] [--export DIR]" >&2; exit 1; }
case "$MODE" in survey|check|apply) ;; *) echo "unknown mode: $MODE" >&2; exit 1 ;; esac
[ -d "$ASSETS" ] || { echo "assets dir missing: $ASSETS" >&2; exit 1; }
mkdir -p "$OUT" || exit 1

BIN="$ASSETS/bin"
MAGISK="$ASSETS/magisk"
PROFILES="$ASSETS/profiles"
BOOT="$ASSETS/boot"
BB="$BIN/busybox"
MB="$BIN/magiskboot"
BCAB="$BIN/bcab"
RAWIO="$BIN/rawio"
LOG="$OUT/provision.log"

say()  { echo "$*" | tee -a "$LOG"; }
# A unit with no adb and no running agent can't be diagnosed through logcat (an
# app only reads its own uid's log) or the filesystem (our data dir is 0700).
# So hand the whole run log to the probe over localhost HTTP; it serves it at
# GET :8300/diag/prov. Best-effort, never fails the run.
post_log() { "$BB" wget -q -T 3 -O /dev/null --post-data="$(cat "$LOG" 2>/dev/null)" \
  "http://127.0.0.1:8300/diag/provpost" 2>/dev/null || true; }
fail() { say "FAIL: $*"; post_log; exit 4; }
# A precondition we refuse to work around: nothing was written yet.
refuse() { say "REFUSED: $*"; post_log; exit 3; }
step() { say ""; say "== $*"; }

: > "$LOG"
say "Polyorama Provisioner"
say "mode=$MODE assets=$ASSETS out=$OUT"

# ---------------------------------------------------------------- helpers
prop() { getprop "$1" 2>/dev/null; }

# busybox gives us xz -d, sha256sum, awk, dd, grep, sed, od on every unit.
bb() { "$BB" "$@"; }

# Partition node (mmcblk0pN) and start/size in 512-byte sectors, from sysfs
# (by-name nodes are blocked for the app UID on HY450, sysfs is not).
part_node() {
  local b
  b=$(bb readlink -f "/dev/block/by-name/$1" 2>/dev/null) || return 1
  [ -n "$b" ] || return 1
  echo "${b##*/}"
}
part_start() {
  local b
  b=$(part_node "$1") || return 1
  cat "/sys/class/block/$b/start" 2>/dev/null
}
part_size() {
  local b
  b=$(part_node "$1") || return 1
  cat "/sys/class/block/$b/size" 2>/dev/null
}

# dd from the raw device: by-name is blocked on HY450, mmcblk0 is not.
# rawio does 64-bit seeks; busybox dd overflows above 2 GiB (misc sits at 2.45 GiB).
raw_read() { # start_sectors count_sectors outfile
  "$RAWIO" read /dev/block/mmcblk0 "$1" "$2" "$3"
}
raw_write() { # infile start_sectors count_sectors
  "$RAWIO" write /dev/block/mmcblk0 "$2" "$3" "$1"
}

sha() { bb sha256sum "$1" 2>/dev/null | bb cut -d' ' -f1; }

# ---------------------------------------------------------------- detect
step "detect"
HW=$(prop ro.hardware)
SDK=$(prop ro.build.version.sdk)
COMPAT=$(cat /proc/device-tree/compatible 2>/dev/null | tr '\0' ' ')
SLOT=$(prop ro.boot.slot_suffix)
VBS=$(prop ro.boot.verifiedbootstate)
LOCKED=$(prop ro.boot.flash.locked)
SELINUX=$(getenforce 2>/dev/null)
say "ro.hardware=$HW"
say "ro.build.version.sdk=$SDK"
say "device-tree compatible=$COMPAT"
say "slot=$SLOT verifiedbootstate=${VBS:-<unset>} flash.locked=${LOCKED:-<unset>}"
say "selinux=$SELINUX"
say "model=$(prop ro.product.model) build=$(prop ro.build.display.id)"

# ---------------------------------------------------------------- profile
step "profile"
PROFILE=""
MODEL=$(prop ro.product.model)
# One list of the profile's "match" block: match_list <file> <key> -> one value per line.
match_list() { # the block is flattened first, so an array may span lines
  sed -n '/"match"[[:space:]]*:/,/}/p' "$1" 2>/dev/null | tr '\n' ' ' \
    | grep -o "\"$2\"[[:space:]]*:[[:space:]]*\[[^]]*\]" \
    | sed 's/^[^[]*\[//; s/\].*$//' | grep -o '"[^"]*"' | tr -d '"' | grep -v '^$'
}   # quoted strings, not comma splits: "allwinner,tv303" holds a comma
in_list() { # value, list on stdin
  local v
  while IFS= read -r v; do [ "$v" = "$1" ] && return 0; done
  return 1
}
# A profile matches when ro.hardware and the sdk are in its lists, every device-tree
# compatible it lists is present, and, when it lists models, ro.product.model is one
# of them. A profile that names models is more specific and wins over one that does
# not: the H713 HY350 (p8, 2026-11-15) has the HY300's ro.hardware and sdk but another
# board, so grep on hardware + sdk alone handed it the HY300 profile.
profile_matches() { # file
  local c
  match_list "$1" ro.hardware | in_list "$HW" || return 1
  match_list "$1" ro.build.version.sdk | in_list "$SDK" || return 1
  for c in $(match_list "$1" device_tree_compatible_contains); do
    case " $COMPAT " in *" $c "*) ;; *) return 1 ;; esac
  done
  if [ -n "$(match_list "$1" ro.product.model)" ]; then
    match_list "$1" ro.product.model | in_list "$MODEL" || return 1
  fi
  return 0
}
for pass in model generic; do
  for p in "$PROFILES"/*.json; do
    [ -f "$p" ] || continue
    if [ $pass = model ]; then [ -n "$(match_list "$p" ro.product.model)" ] || continue
    else [ -z "$(match_list "$p" ro.product.model)" ] || continue; fi
    if profile_matches "$p"; then PROFILE="$p"; break 2; fi
  done
done
if [ -z "$PROFILE" ]; then
  say "no profile matches this device"
  say "supported:"
  for p in "$PROFILES"/*.json; do
    [ -f "$p" ] || continue
    say "  $(basename "$p" .json): $(grep -o '"ro\.hardware":[^]]*]' "$p" 2>/dev/null | head -1)"
  done
  exit 2
fi
PROFILE_ID=$(basename "$PROFILE" .json)
say "profile=$PROFILE_ID ($PROFILE)"

# How this firmware picks the boot slot. HY300 u-boot reads slot_suffix from the
# u-boot env and ignores misc; HY450 uses the standard misc BCAB block.
SLOT_SWITCH=$(grep -o '"slot_switch"[[:space:]]*:[[:space:]]*"[^"]*"' "$PROFILE" 2>/dev/null | sed 's/.*"\([^"]*\)"$/\1/')
[ -n "$SLOT_SWITCH" ] || fail "profile $PROFILE_ID has no slot_switch"
case "$SLOT_SWITCH" in
  env|misc|none) ;;
  *) fail "unknown slot_switch '$SLOT_SWITCH' in $PROFILE_ID" ;;
esac
say "slot_switch=$SLOT_SWITCH"

# Some firmwares ship an A/B layout whose second slot was never populated, so
# the only way to root them is to patch the slot they are running from. Those
# profiles set patch_running_slot=true and slot_switch=none.
json_bool() { # key -> true|false|empty
  grep -oE "\"$1\"[[:space:]]*:[[:space:]]*(true|false)" "$PROFILE" 2>/dev/null \
    | sed 's/.*:[[:space:]]*//'
}
PATCH_RUNNING=$(json_bool patch_running_slot)
[ -n "$PATCH_RUNNING" ] || PATCH_RUNNING=false
say "patch_running_slot=$PATCH_RUNNING"
if [ "$PATCH_RUNNING" = true ] && [ "$SLOT_SWITCH" != none ]; then
  fail "profile $PROFILE_ID sets patch_running_slot=true but slot_switch=$SLOT_SWITCH (must be none)"
fi

# What to do when the spare slot turns out to be blank on this very unit (the
# same firmware family ships both ways: p4's HY450 has two full slots, p7's
# HY350 Max only slot A). "patch_running" = fall back to the in-place route;
# anything else = refuse.
json_str() { # key -> value of a flat "key": "value" pair, or empty
  grep -o "\"$1\"[[:space:]]*:[[:space:]]*\"[^\"]*\"" "$PROFILE" 2>/dev/null | sed 's/.*"\([^"]*\)"$/\1/'
}
BLANK_SPARE=$(json_str blank_spare_slot)
[ -n "$BLANK_SPARE" ] || BLANK_SPARE=refuse
say "blank_spare_slot=$BLANK_SPARE"
# Whether this firmware's u-boot stick recovery (update/auto_update.txt +
# update/update.img) was proven, so the in-place route can hand out a recovery set.
RECOVERY_STICK=$(json_bool recovery_stick)
[ -n "$RECOVERY_STICK" ] || RECOVERY_STICK=false
say "recovery_stick=$RECOVERY_STICK"
# Whether the boot helper puts the Polyorama splash in place on the first boot
# (the bundled frames are 1920x1080: HY450 family only, as the agent's BootAnim).
BOOT_SPLASH=$(json_bool boot_splash)
[ -n "$BOOT_SPLASH" ] || BOOT_SPLASH=false
say "boot_splash=$BOOT_SPLASH"
# Whether the patched ramdisk is the stock one, byte for byte where it was, with
# the patch appended as a second archive (see "appended layout" below). H713 only.
RAMDISK_APPEND=$(json_bool ramdisk_append)
[ -n "$RAMDISK_APPEND" ] || RAMDISK_APPEND=false
say "ramdisk_append=$RAMDISK_APPEND"

# The `post` object of the profile (flat: no nested braces), read best-effort.
post_block() { sed -n '/"post"[[:space:]]*:/,/^[[:space:]]*}/p' "$PROFILE" 2>/dev/null; }
post_disable() {
  post_block | grep -o '"disable"[[:space:]]*:[[:space:]]*\[[^]]*\]' \
    | sed 's/^[^[]*\[//; s/\].*$//' | tr ',' '\n' | tr -d ' "' | grep -v '^$'
}
post_standby_idle_min() {
  post_block | grep -o '"standby_idle_min"[[:space:]]*:[[:space:]]*[0-9]*' | grep -o '[0-9]*$'
}
# The array spans many lines in the profiles: take the range up to its `]`.
never_disable() {
  sed -n '/"never_disable"[[:space:]]*:/,/]/p' "$PROFILE" 2>/dev/null \
    | grep -o '"[^"]*"' | tr -d '"' | grep -vx never_disable | tr '\n' ' '
}
# Every package the profile wants off (debloat list + post.disable), minus never_disable.
debloat_list() {
  local keep pkg
  keep=" $(never_disable) "
  { grep -o '"package"[[:space:]]*:[[:space:]]*"[^"]*"' "$PROFILE" | sed 's/.*"\([^"]*\)"$/\1/'; post_disable; } |
  while read -r pkg; do
    case "$keep" in *" $pkg "*) continue ;; esac
    echo "$pkg"
  done
}

# ---------------------------------------------------------------- preconditions
step "preconditions"
[ "$SELINUX" = "Permissive" ] || fail "SELinux is $SELINUX, not Permissive; raw eMMC access will be denied"
[ -n "$SLOT" ] || fail "no ro.boot.slot_suffix: this firmware is not A/B"
[ -e /dev/block/mmcblk0 ] || fail "/dev/block/mmcblk0 missing"
# write-open probe (0 bytes, no data written)
if ! bb dd if=/dev/zero of=/dev/block/mmcblk0 bs=1 count=0 2>/dev/null; then
  fail "cannot open /dev/block/mmcblk0 for write as this UID"
fi
say "raw eMMC read+write: ok"

case "$SLOT" in
  _a) OTHER=_b; RUNNING=_a ;;
  _b) OTHER=_a; RUNNING=_b ;;
  *) fail "unexpected slot suffix: $SLOT" ;;
esac

# Is there anything in the spare slot at all? A factory that flashed only slot A
# leaves boot_b / init_boot_b all zeros (HY350 Max p7, 2026-11-11: boot_b,
# init_boot_b, vbmeta_b, vendor_boot_b, dtbo_b blank). Switching to such a slot
# boots nothing, and patching it fails anyway (no image to unpack). Every boot
# image starts with the magic "ANDROID!"; this reads one sector of each.
slot_populated() { # suffix -> 0 when boot<suffix> (and init_boot<suffix>) carry a header
  local n s magic seen=no
  for n in boot init_boot; do
    [ -e "/dev/block/by-name/$n$1" ] || continue
    s=$(part_start "$n$1") || return 1
    [ -n "$s" ] || return 1
    raw_read "$s" 1 "$OUT/$n$1.head" || return 1
    magic=$(bb head -c 8 "$OUT/$n$1.head" 2>/dev/null)
    if [ "$magic" != "ANDROID!" ]; then
      say "$n$1 has no boot image header (blank or foreign)"
      return 1
    fi
    seen=yes
  done
  [ "$seen" = yes ]
}

if [ "$PATCH_RUNNING" != true ]; then
  if slot_populated "$OTHER"; then
    say "spare slot $OTHER holds boot images"
  elif [ "$BLANK_SPARE" = patch_running ]; then
    say "spare slot $OTHER is BLANK on this unit: switching to it would boot nothing"
    say "the profile allows the in-place route, so the running slot is patched instead"
    PATCH_RUNNING=true
    SLOT_SWITCH=none
  else
    refuse "spare slot $OTHER is blank and profile $PROFILE_ID does not allow patching the running slot"
  fi
fi

if [ "$PATCH_RUNNING" = true ]; then
  TARGET="$RUNNING"
  say "running slot=$RUNNING, patching it IN PLACE (this firmware has no bootable second slot)"
else
  TARGET="$OTHER"
  say "running slot=$RUNNING target (inactive) slot=$TARGET"
fi

# Android 13+ keeps the generic ramdisk in init_boot; Android 11 has it in boot.
if [ -e /dev/block/by-name/init_boot$TARGET ]; then
  PATCH_PART="init_boot$TARGET"
  LAYOUT="init_boot"
else
  [ -e "/dev/block/by-name/boot$TARGET" ] || fail "neither init_boot$TARGET nor boot$TARGET exists"
  PATCH_PART="boot$TARGET"
  LAYOUT="boot"
fi
say "layout=$LAYOUT patch_partition=$PATCH_PART"

# A slot whose super metadata has no `system<slot>` logical partition can never
# boot: first-stage init finds nothing to mount and the unit hangs at the logo,
# with no retry counter and no way back except a u-boot auto_update USB stick.
#
# This is a NECESSARY condition, not a sufficient one, and it must not be
# treated as an authorisation. Measured 2026-10-28: p1's super carries a fully
# populated slot-B table (system_b 1003 MiB, vendor_b, product_b in metadata
# slot 1) and p3 still hung at the logo when switched to _b with a stock
# boot_b. So a passing check proves nothing about whether the slot boots; it can
# only ever veto a switch. That is why the A/B units use patch_running_slot.
#
# rawio lpslot parses the LP geometry and the per-slot metadata tables properly
# (a plain string search of the region matches system_b even when asked about
# _a, because both tables live in the same 4 MiB head).
SUPER_READ_SECTORS=1024   # 512 KiB: geometry + all 3 metadata slots (ends at 208896)
check_slot_in_super() { # suffix, e.g. _b; 0 = slot has a bootable system
  local sstart
  [ -e /dev/block/by-name/super ] || { say "super: no dynamic partitions, nothing to check"; return 0; }
  sstart=$(part_start super) || { say "super: cannot resolve start, not checked"; return 0; }
  [ -n "$sstart" ] || { say "super: empty start, not checked"; return 0; }
  "$RAWIO" lpslot /dev/block/mmcblk0 "$sstart" "$SUPER_READ_SECTORS" "$1"
}

if [ "$TARGET" != "$RUNNING" ]; then
  if check_slot_in_super "$TARGET"; then
    say "super: metadata slot for $TARGET has system$TARGET"
    say "note: that only means the slot is populated, NOT that it boots"
  else
    refuse "super metadata slot for $TARGET has no system$TARGET: it can never boot."
  fi
fi

PSTART=$(part_start "$PATCH_PART") || fail "cannot resolve $PATCH_PART start"
PSIZE=$(part_size "$PATCH_PART") || fail "cannot resolve $PATCH_PART size"
[ -n "$PSTART" ] && [ -n "$PSIZE" ] || fail "empty start/size for $PATCH_PART"
say "$PATCH_PART start=$PSTART sectors size=$PSIZE sectors ($((PSIZE/2048)) MB)"

MSTART=""
if [ "$SLOT_SWITCH" = misc ]; then
  MSTART=$(part_start misc) || fail "cannot resolve misc start"
  say "misc start=$MSTART sectors"
else
  say "misc is not used for the slot switch on $PROFILE_ID"
fi

if [ "$MODE" = "survey" ]; then
  step "survey complete"
  say "device is supported and provisionable"
  if [ "$PATCH_RUNNING" = true ]; then
    say "apply will patch the RUNNING slot $RUNNING ($PATCH_PART) in place"
    say "there is no fallback slot: a bad patch needs a u-boot auto_update stick"
  else
    say "apply will patch $PATCH_PART and switch the active slot to $TARGET"
  fi
  say "nothing was written"
  post_log
  exit 0
fi

# Patching the running slot has no fallback, so it needs a deliberate second
# confirmation (the UI asks for it and re-runs with the flag). check writes
# nothing to the eMMC, so it needs none.
if [ "$MODE" = apply ] && [ "$PATCH_RUNNING" = true ] && [ "$CONFIRM_RUNNING" != yes ]; then
  say "this profile patches the RUNNING slot $RUNNING ($PATCH_PART) in place."
  say "this firmware has no second bootable slot, so a bad patch leaves the unit"
  say "hanging at the logo; only a u-boot auto_update USB stick recovers it."
  say "re-run with --confirm-running-slot to proceed."
  exit 5
fi

# ---------------------------------------------------------------- dump
step "dump $PATCH_PART"
ORIG="$OUT/$PATCH_PART.orig.img"
raw_read "$PSTART" "$PSIZE" "$ORIG" || fail "dump failed"
OSZ=$(bb stat -c %s "$ORIG" 2>/dev/null)
[ "$OSZ" = "$((PSIZE*512))" ] || fail "dump size $OSZ != $((PSIZE*512))"
OSHA=$(sha "$ORIG")
say "dumped $OSZ bytes sha256=$OSHA"

# A re-run on a unit that is already rooted dumps the PATCHED image: it must not
# replace the stock backup and the recovery set the first run left.
STOCK_DUMP=yes
rm -rf "$OUT/probe"; mkdir -p "$OUT/probe" || fail "cannot create $OUT/probe"
if ( cd "$OUT/probe" && "$MB" unpack "$ORIG" > /dev/null 2>&1 &&
     { "$MB" cpio ramdisk.cpio "exists .backup/.magisk" > /dev/null 2>&1 ||
       "$MB" cpio ramdisk.cpio "exists .backup/init.xz" > /dev/null 2>&1 ||
       "$MB" cpio ramdisk.cpio "exists .backup/init" > /dev/null 2>&1; } ); then
  STOCK_DUMP=no
  say "$PATCH_PART is already patched: the stock backup and the recovery set of the first run are left as they are"
fi
rm -rf "$OUT/probe"

# Patching the running slot has no fallback image on the unit, so keep the stock
# dump somewhere that survives the app's data being cleared and that adb can pull
# without root.
if [ "$PATCH_RUNNING" = true ] && [ "$STOCK_DUMP" = yes ]; then
  step "keep a stock backup of $PATCH_PART"
  cp -f "$ORIG" "$OUT/$PATCH_PART.stock.img" || fail "cannot keep a backup copy"
  say "backup: $OUT/$PATCH_PART.stock.img"
  if cp -f "$ORIG" "/data/local/tmp/provisioner-$PATCH_PART.stock.img" 2>/dev/null; then
    say "backup: /data/local/tmp/provisioner-$PATCH_PART.stock.img (adb pull-able)"
  else
    say "no adb-pull-able copy (needs a writable /data/local/tmp); the one above is enough"
  fi
  say "do not delete it until this unit has booted rooted at least once"
fi

# ---------------------------------------------------------------- recovery set
# A u-boot auto_update stick that writes the stock image back. Proven on the
# HY350 Max (p7, 2026-11-11) with this exact layout; its u-boot runs
# auto_update_check on every boot, from the first FAT partition of the stick:
#   update/auto_update.txt  one "sunxi_flash write update/<file> <partition>" per line
#   update/update.img       must EXIST (content unused unless a line targets
#                           "firmware", which we never do), or nothing happens
# Vendor bug: a file whose size is an exact multiple of 8 MiB is loaded but
# never written. sunxi_flash rounds the size up to whole sectors and the load
# buffer is zeroed, so the image minus its last byte (a zero) writes back
# byte-identical.
make_recovery_set() { # stock_image partition
  local rec="$OUT/recovery" img="$1" part="$2" sz last d
  rm -rf "$rec"; mkdir -p "$rec/update" || return 1
  sz=$(bb stat -c %s "$img")
  if [ $((sz % 8388608)) -eq 0 ]; then
    last=$(bb tail -c 1 "$img" | bb od -A n -t u1 | tr -d ' ')
    if [ "$last" = 0 ]; then
      bb head -c $((sz - 1)) "$img" > "$rec/update/$part.img" || return 1
      say "recovery: $part.img cut to $((sz - 1)) bytes (u-boot skips exact 8 MiB multiples)"
    else
      say "recovery: WARNING $part is a multiple of 8 MiB and does not end in 0; u-boot may skip it"
      cp -f "$img" "$rec/update/$part.img" || return 1
    fi
  else
    cp -f "$img" "$rec/update/$part.img" || return 1
  fi
  printf 'sunxi_flash write update/%s.img %s\n' "$part" "$part" > "$rec/update/auto_update.txt"
  local folders='the folder "update"' note=""
  if [ "$RAMDISK_APPEND" = true ]; then
    # H713 (HY300, HY350): the set proven on p8 (2026-11-15, rehearsed on boot_b) has the
    # same line in scripts/auto_update.txt too (this u-boot looks in update/, then in
    # scripts/) and no update.img.
    mkdir -p "$rec/scripts" && cp -f "$rec/update/auto_update.txt" "$rec/scripts/auto_update.txt" || return 1
    folders='the folders "update" and "scripts"'
    note="This projector writes only the first 8 MiB of the file (the stock boot header) and
shows no progress bar. That is enough: the rooted image keeps the stock kernel and
ramdisk where they were, so the stock header alone starts the original system."
  else
    printf 'placeholder: u-boot only checks that update/update.img exists\n' > "$rec/update/update.img"
  fi
  cat > "$rec/HOW-TO-RECOVER.txt" <<EOF
Polyorama Provisioner - recovery for $PATCH_PART ($(prop ro.product.model), $(date '+%Y-%m-%d %H:%M'))

Only needed if the projector stops at the logo after the root restart.

1. On a computer, copy $folders from here to the ROOT of a
   FAT32 USB stick (so the stick has update/auto_update.txt at its top).
2. Unplug the projector, insert the stick, plug the power back in (press the
   power button if it does not start by itself). It writes the original $part
   image back and starts normally (about 10 seconds slower).
3. Take the stick out once Android is up and delete those folders from its top:
   while they are there, it rewrites the image on every start of any projector
   of this family it is plugged into, which also undoes a root.
$note

stock $part sha256 $OSHA
EOF
  say "recovery set: $rec (update: $(ls "$rec/update" | tr '\n' ' ')$([ -d "$rec/scripts" ] && echo "+ scripts/auto_update.txt"))"
  for d in $EXPORTS; do
    if mkdir -p "$d/polyorama-recovery" 2>/dev/null &&
       cp -rf "$rec/." "$d/polyorama-recovery/" 2>/dev/null &&
       cmp -s "$rec/update/$part.img" "$d/polyorama-recovery/update/$part.img"; then
      say "recovery set copied to $d/polyorama-recovery (USB stick)"
    else
      say "recovery set NOT copied to $d"
    fi
  done
  [ -n "$EXPORTS" ] || say "no USB stick mounted: the recovery set stays inside the app only"
}

if [ "$PATCH_RUNNING" = true ] && [ "$STOCK_DUMP" = yes ]; then
  if [ "$RECOVERY_STICK" = true ]; then
    step "recovery set for $PATCH_PART"
    make_recovery_set "$ORIG" "$PATCH_PART" || say "WARNING: recovery set not created"
  else
    say "no proven stick recovery for $PROFILE_ID: keep $OUT/$PATCH_PART.stock.img"
  fi
fi

# ---------------------------------------------------------------- boot helper
# Our boot helper (assets/boot): magiskinit injects overlay.d/*.rc into init.rc
# and moves overlay.d/sbin/* into its tmpfs (${MAGISKTMP}). See polyorama_boot.sh
# for what it does as root at boot. Optional: an asset set without boot/
# patches exactly as before. Its files are built in $WORK (cwd).
HELPER=no
HELPER_ENTRIES="overlay.d/polyorama.rc overlay.d/sbin/polyorama_boot.sh overlay.d/sbin/polyorama_debloat.txt overlay.d/sbin/polyorama_boot.conf"
helper_src() {
  case "$1" in
    overlay.d/polyorama.rc) echo "$BOOT/polyorama.rc" ;;
    overlay.d/sbin/polyorama_boot.sh) echo "$BOOT/polyorama_boot.sh" ;;
    *) echo "$WORK/${1##*/}" ;;
  esac
}
helper_mode() { case "$1" in *.sh) echo 0755 ;; *) echo 0644 ;; esac; }
helper_prepare() {
  [ -f "$BOOT/polyorama.rc" ] && [ -f "$BOOT/polyorama_boot.sh" ] || return 0
  HELPER=yes
  debloat_list > "$WORK/polyorama_debloat.txt"
  local splash=0
  [ "$BOOT_SPLASH" = true ] && splash=1
  # No timestamps or run ids: the same inputs give the same file, so a re-run
  # on an up-to-date unit finds nothing to flash.
  { echo "stage=${STAGE:-}"; echo "splash=$splash"; } > "$WORK/polyorama_boot.conf"
  say "boot helper: su for shell/agent/probe, first-boot debloat of $(grep -c . "$WORK/polyorama_debloat.txt") packages, splash=$splash"
  if [ -n "$STAGE" ]; then
    say "first-boot stage: $STAGE ($(ls "$STAGE" 2>/dev/null | tr '\n' ' '))"
    [ -x "$STAGE/magiskbin/busybox" ] || say "WARNING: stage has no magiskbin/busybox: Magisk modules stay off until the Magisk app is set up"
  else
    say "WARNING: no first-boot stage: no Magisk environment, splash or probe from the helper"
  fi
}

# ---------------------------------------------------------------- appended layout
# The H713 u-boot (HY300, HY350) writes only the FIRST 8 MiB of a file from an
# auto_update stick (p8, 2026-11-15) and the ramdisk starts at ~21 MiB, behind
# the kernel. An image repacked by magiskboot has another ramdisk there and
# another ramdisk_size in the header, so the stick's stock first 8 MiB leaves a
# stock header over a foreign ramdisk: no boot, no way back without FEL.
# ramdisk_append=true builds the image p8 was rooted with by hand instead:
#   stock header, only ramdisk_size changed (bytes 12-15)
#   stock kernel and stock ramdisk, every byte where it was
#   a second lz4-legacy archive right behind the stock ramdisk, holding only the
#   entries the patch adds or changes (the kernel unpacks both, the later wins)
# Stock first 8 MiB from the stick = stock header = the stock ramdisk alone again.
LZ4_LEGACY_MAGIC=407642370   # 0x184C2102, on disk 02 21 4c 18
le32() { # file offset -> unsigned little-endian 32-bit value
  bb od -A n -t u4 -j "$2" -N 4 "$1" 2>/dev/null | tr -d ' \n'
}
put_le32() { # file offset value
  local v=$3
  bb printf "$(bb printf '\\%03o\\%03o\\%03o\\%03o' $((v & 255)) $((v >> 8 & 255)) $((v >> 16 & 255)) $((v >> 24 & 255)))" |
    bb dd of="$1" bs=1 seek="$2" conv=notrunc 2> /dev/null
}
# Header v3 only (4096-byte pages, kernel then ramdisk, nothing else): the layout
# of every H713 firmware seen so far. Sets BI_KS, BI_RS, BI_ROFF.
boot_layout() { # image
  [ "$(bb head -c 8 "$1" 2>/dev/null)" = 'ANDROID!' ] || { say "appended layout: no boot image magic"; return 1; }
  [ "$(le32 "$1" 40)" = 3 ] || { say "appended layout: boot header version $(le32 "$1" 40), only 3 is known"; return 1; }
  BI_KS=$(le32 "$1" 8); BI_RS=$(le32 "$1" 12)
  BI_ROFF=$(( 4096 + (BI_KS + 4095) / 4096 * 4096 ))
  [ "$(le32 "$1" "$BI_ROFF")" = "$LZ4_LEGACY_MAGIC" ] || { say "appended layout: the ramdisk is not lz4-legacy"; return 1; }
}
# Where the first lz4-legacy archive of the ramdisk ends, relative to its start:
# the blocks are walked (size, data, size, data...), nothing is searched, so
# compressed data that happens to contain the magic cannot fool it. Equals the
# ramdisk size on a stock or repacked image, less on an appended one.
first_archive_size() { # image (after boot_layout)
  local pos=$((BI_ROFF + 4)) end=$((BI_ROFF + BI_RS)) v
  while [ "$pos" -lt "$end" ]; do
    v=$(le32 "$1" "$pos")
    [ -n "$v" ] || return 1
    [ "$v" = "$LZ4_LEGACY_MAGIC" ] && break
    pos=$((pos + 4 + v))
  done
  [ "$pos" -le "$end" ] || return 1
  echo $((pos - BI_ROFF))
}
# extra.cpio = the entries of the patched archive that the stock one lacks or
# has different, exactly as the patched archive holds them (type, mode, link
# target): it starts as a copy of the patched archive and loses every entry that
# is the same in both. "Same" comes from the two listings (name, type, mode,
# owner, size); files the patch may rewrite at the same size (fstab) and
# everything under Magisk's and our directories are compared byte by byte. The
# result is not trusted: build_appended proves it against the patched archive.
cpio_delta() { # stock.cpio patched.cpio extra.cpio
  local orig=$1 new=$2 extra=$3 d="$WORK/delta" c name keep=0 tab
  tab=$(bb printf '\t')
  rm -rf "$d" "$extra"; mkdir -p "$d" || return 1
  # Scratch copies: magiskboot's "extract" writes the archive it read back in its
  # own canonical form, and the stock archive must stay as the image holds it.
  cp "$orig" "$d/o.cpio" && cp "$new" "$d/n.cpio" || return 1
  orig="$d/o.cpio"; new="$d/n.cpio"
  "$MB" cpio "$orig" "ls -r" 2> /dev/null > "$d/orig.ls" || return 1
  "$MB" cpio "$new" "ls -r" 2> /dev/null > "$d/new.ls" || return 1
  [ -s "$d/orig.ls" ] && [ -s "$d/new.ls" ] || return 1
  if grep -q ' [^'"$tab"']*$' "$d/new.ls"; then say "appended layout: an entry name has a space"; return 1; fi
  # An appended archive can add and replace, never remove.
  bb awk -F'\t' 'NR == FNR { n[$6] = 1; next } !($6 in n) { print $6 }' "$d/new.ls" "$d/orig.ls" > "$d/removed"
  if [ -s "$d/removed" ]; then say "appended layout: the patch removes $(tr '\n' ' ' < "$d/removed")"; return 1; fi
  bb awk -F'\t' '
    NR == FNR { o[$6] = $0; next }
    { c = "same"
      if (!($6 in o)) c = "new"
      else if (o[$6] != $0) c = "changed"
      else if ($1 ~ /^-/ && ($6 ~ /fstab/ || $6 == "init" || $6 ~ /^overlay\.d\// || $6 ~ /^\.backup\//)) c = "maybe"
      print c "\t" $6 }' "$d/orig.ls" "$d/new.ls" > "$d/cand"
  set --
  while IFS="$tab" read -r c name; do
    if [ "$c" = maybe ]; then
      rm -f "$d/n" "$d/o"
      "$MB" cpio "$new" "extract $name $d/n" > /dev/null 2>&1 && chmod 600 "$d/n" || { say "appended layout: cannot read $name"; return 1; }
      "$MB" cpio "$orig" "extract $name $d/o" > /dev/null 2>&1 && chmod 600 "$d/o"
      cmp -s "$d/n" "$d/o" && c=same
    fi
    if [ "$c" = same ]; then set -- "$@" "rm $name"; else keep=$((keep + 1)); fi
  done < "$d/cand"
  [ "$keep" -gt 0 ] || { say "appended layout: the patch changes nothing"; return 1; }
  mv "$new" "$extra" || return 1
  rm -f "$orig"
  if [ $# -gt 0 ]; then
    "$MB" cpio "$extra" "$@" > "$d/cpio.log" 2>&1 || { bb tail -5 "$d/cpio.log" | tee -a "$LOG"; return 1; }
  fi
  say "appended archive: $keep entries ($(bb stat -c %s "$extra") bytes)"
}
# base.img: the image whose header, kernel and first archive stay (the stock
# dump, or an already appended image whose boot helper is refreshed).
# first: size of that first archive. stock.cpio: its content. patched.cpio: the
# tree the unit must boot with. Proves three things before it returns 0:
#   1. up to the end of the first archive only ramdisk_size differs from base
#   2. the first archive alone still is the stock ramdisk (what the stock header
#      selects after a stick recovery)
#   3. magiskboot reads the new image back as exactly the patched tree
build_appended() { # base.img first stock.cpio patched.cpio out.img
  local base=$1 first=$2 orig=$3 new=$4 out=$5 xsz end psz v="$WORK/verify" bad
  psz=$(bb stat -c %s "$base")
  cpio_delta "$orig" "$new" "$WORK/extra.cpio" || return 1
  rm -f "$WORK/extra.lz4"
  "$MB" compress=lz4_legacy "$WORK/extra.cpio" "$WORK/extra.lz4" > /dev/null 2>&1 || { say "appended layout: lz4 failed"; return 1; }
  xsz=$(bb stat -c %s "$WORK/extra.lz4")
  end=$((BI_ROFF + first + xsz))
  # the last page of the partition is the vendor's AVB footer: left alone
  [ "$end" -le $((psz - 4096)) ] || { say "appended layout: no room ($end of $psz bytes)"; return 1; }
  { bb head -c $((BI_ROFF + first)) "$base" && cat "$WORK/extra.lz4" && bb tail -c $((psz - end)) "$base"; } > "$out" || return 1
  [ "$(bb stat -c %s "$out")" = "$psz" ] || { say "appended layout: size $(bb stat -c %s "$out") != $psz"; return 1; }
  put_le32 "$out" 12 $((first + xsz)) || return 1
  [ "$(le32 "$out" 12)" = "$((first + xsz))" ] || { say "appended layout: ramdisk_size not written"; return 1; }

  # 1. nothing but ramdisk_size (bytes 13-16, counted from 1) differs up to the end of the first archive
  bb head -c $((BI_ROFF + first)) "$base" > "$WORK/a.part"; bb head -c $((BI_ROFF + first)) "$out" > "$WORK/b.part"
  bad=$(bb cmp -l "$WORK/a.part" "$WORK/b.part" 2> /dev/null | bb awk '$1 < 13 || $1 > 16' | bb wc -l)
  rm -f "$WORK/a.part" "$WORK/b.part"
  [ "$bad" = 0 ] || { say "appended layout: $bad bytes differ before the end of the stock ramdisk"; return 1; }
  # 2. the first archive alone is the stock tree (what the header's old size selects)
  rm -rf "$v"; mkdir -p "$v" || return 1
  bb dd if="$out" bs=4096 skip=$((BI_ROFF / 4096)) 2> /dev/null | bb head -c "$first" > "$v/first.lz4"
  "$MB" decompress "$v/first.lz4" "$v/first.cpio" > /dev/null 2>&1 || { say "appended layout: first archive does not decompress"; return 1; }
  cmp -s "$v/first.cpio" "$orig" || { say "appended layout: first archive is not the stock ramdisk"; return 1; }
  # 3. the whole image, read back, is the patched tree. Both archives go through
  #    the same magiskboot rewrite (a mkdir of a directory both have), which
  #    merges the two and writes one canonical archive.
  ( cd "$v" && cp "$out" image.img && "$MB" unpack image.img > unpack.log 2>&1 ) || { say "appended layout: magiskboot cannot unpack the new image"; return 1; }
  cp "$new" "$v/want.cpio" || return 1
  "$MB" cpio "$v/ramdisk.cpio" "mkdir 0750 overlay.d" > /dev/null 2>&1 || return 1
  "$MB" cpio "$v/want.cpio" "mkdir 0750 overlay.d" > /dev/null 2>&1 || return 1
  cmp -s "$v/ramdisk.cpio" "$v/want.cpio" || { say "appended layout: the new image does not unpack to the patched ramdisk"; return 1; }
  rm -rf "$v" "$WORK/delta"
  say "appended layout: stock kernel and ramdisk in place (first archive $first bytes), patch appended ($xsz bytes), ramdisk_size $((first + xsz))"
  say "appended layout verified: only ramdisk_size differs before byte $((BI_ROFF + first)); reads back as the patched ramdisk"
}

# ---------------------------------------------------------------- patch
step "patch ramdisk"
WORK="$OUT/work"
rm -rf "$WORK"; mkdir -p "$WORK" || fail "cannot create $WORK"
cp "$ORIG" "$WORK/image.img" || fail "copy failed"
cd "$WORK" || fail "cd failed"

"$MB" unpack image.img > unpack.log 2>&1 || { cat unpack.log | tee -a "$LOG"; fail "magiskboot unpack failed"; }
[ -f ramdisk.cpio ] || fail "magiskboot produced no ramdisk.cpio"
say "ramdisk.cpio $(bb stat -c %s ramdisk.cpio) bytes"

# If the target slot is already patched (a previous run flashed it and then
# failed later, e.g. at the slot switch), do NOT patch again — that would nest
# .backup and lose the clean stock copy. Skip patch+flash and resume at the
# slot switch, so re-running "Set up" is idempotent and finishes the job.
# The definitive Magisk marker is `.backup/.magisk` (the config). The stock init
# is backed up COMPRESSED as `.backup/init.xz`, so a check for `.backup/init`
# alone misses an already-patched ramdisk and wrongly tries to patch it twice.
ALREADY_PATCHED=no
HELPER_UPDATE=no
if "$MB" cpio ramdisk.cpio "exists .backup/.magisk" > /dev/null 2>&1 ||
   "$MB" cpio ramdisk.cpio "exists .backup/init.xz" > /dev/null 2>&1 ||
   "$MB" cpio ramdisk.cpio "exists .backup/init" > /dev/null 2>&1; then
  ALREADY_PATCHED=yes
  say "target $PATCH_PART is already Magisk-patched (.backup/.magisk present)"
  say "not patching it again (that would nest .backup and lose the stock copy)"
  # An older Provisioner may have put an older boot helper in it: bring the
  # helper files up to date, nothing else in the ramdisk changes.
  helper_prepare
  if [ "$HELPER" = yes ]; then
    for e in $HELPER_ENTRIES; do
      rm -f "$WORK/cur.entry"
      "$MB" cpio ramdisk.cpio "extract $e $WORK/cur.entry" > /dev/null 2>&1
      if ! cmp -s "$WORK/cur.entry" "$(helper_src "$e")"; then HELPER_UPDATE=yes; say "boot helper: $e differs"; fi
    done
  fi
  if [ "$HELPER_UPDATE" = yes ]; then
    set --
    for e in $HELPER_ENTRIES; do set -- "$@" "add $(helper_mode "$e") $e $(helper_src "$e")"; done
    "$MB" cpio ramdisk.cpio "$@" > cpio.log 2>&1 || { cat cpio.log | tee -a "$LOG"; fail "magiskboot cpio (helper update) failed"; }
    for e in $HELPER_ENTRIES; do
      "$MB" cpio ramdisk.cpio "exists $e" > /dev/null 2>&1 || fail "updated ramdisk has no $e"
    done
    # An image in the appended layout keeps it: the first archive stays where it
    # is and only the appended one is rebuilt. A repack would merge the two and
    # the unit could no longer be recovered from a stick. (An image that was
    # repacked by an older Provisioner stays repacked: its stock ramdisk bytes are gone.)
    FIRST=""
    if [ "$RAMDISK_APPEND" = true ] && boot_layout "$ORIG"; then FIRST=$(first_archive_size "$ORIG"); fi
    if [ -n "$FIRST" ] && [ "$FIRST" -lt "$BI_RS" ]; then
      bb dd if="$ORIG" bs=4096 skip=$((BI_ROFF / 4096)) 2> /dev/null | bb head -c "$FIRST" > "$WORK/first.lz4"
      "$MB" decompress "$WORK/first.lz4" "$WORK/stock.cpio" > /dev/null 2>&1 || fail "cannot read the stock ramdisk of the appended image"
      rm -f "$WORK/first.lz4"
      build_appended "$ORIG" "$FIRST" "$WORK/stock.cpio" ramdisk.cpio "$OUT/$PATCH_PART.magisk.img" || fail "appended layout failed"
    else
      [ "$RAMDISK_APPEND" = true ] && say "note: this image was repacked by an older Provisioner; it stays repacked (no stick recovery)"
      "$MB" repack image.img "$OUT/$PATCH_PART.magisk.img" > repack.log 2>&1 || { cat repack.log | tee -a "$LOG"; fail "magiskboot repack failed"; }
    fi
    NEW="$OUT/$PATCH_PART.magisk.img"
    NSZ=$(bb stat -c %s "$NEW" 2>/dev/null)
    [ "$NSZ" = "$((PSIZE*512))" ] || fail "updated image size $NSZ != partition $((PSIZE*512))"
    NSHA=$(sha "$NEW")
    say "boot helper updated in the ramdisk: image $NSZ bytes sha256=$NSHA"
  else
    say "boot helper is current: nothing to flash"
  fi
fi

if [ "$ALREADY_PATCHED" != yes ]; then

# The original ramdisk must be saved *before* init is replaced, otherwise
# magiskinit has nothing to hand off to (this was the bug in the first attempt).
cp -f ramdisk.cpio ramdisk.cpio.orig || fail "cannot save original ramdisk"

SHA1=$(bb sha1sum "$ORIG" 2>/dev/null | bb cut -d' ' -f1)
printf 'KEEPVERITY=false\nKEEPFORCEENCRYPT=false\nRECOVERYMODE=false\nVENDORBOOT=false\nSHA1=%s\n' "$SHA1" > config

helper_prepare
set -- \
  "add 0750 init $BIN/magiskinit" \
  "mkdir 0750 overlay.d" \
  "mkdir 0750 overlay.d/sbin" \
  "add 0644 overlay.d/sbin/magisk.xz $MAGISK/magisk.xz" \
  "add 0644 overlay.d/sbin/stub.xz $MAGISK/stub.xz" \
  "add 0644 overlay.d/sbin/init-ld.xz $MAGISK/init-ld.xz"
if [ "$HELPER" = yes ]; then
  for e in $HELPER_ENTRIES; do
    set -- "$@" "add $(helper_mode "$e") $e $(helper_src "$e")"
  done
fi
"$MB" cpio ramdisk.cpio "$@" \
  "patch" \
  "backup ramdisk.cpio.orig" \
  "mkdir 000 .backup" \
  "add 000 .backup/.magisk config" > cpio.log 2>&1 || { cat cpio.log | tee -a "$LOG"; fail "magiskboot cpio failed"; }

# Verify the patch is canonical: init replaced, original init backed up.
# Do NOT use `cpio extract` here: `.backup` is stored with mode 0000, so a
# non-root extractor cannot create files inside it (works on the host as root,
# fails as the app uid). Check individual entries instead.
"$MB" cpio ramdisk.cpio "exists init" > /dev/null 2>&1 || fail "patched ramdisk has no init"
# On HY300 (Android 11) `init` in the stock ramdisk is a *symlink* to
# /system/bin/init. magiskboot backup does not back up a symlink, and it does
# not need to: magiskinit falls back to /system/bin/init when .backup/init is
# missing. So accept a symlink original as "nothing to back up".
ORIG_INIT_IS_LINK=no
"$MB" cpio ramdisk.cpio.orig ls 2>/dev/null | grep -qE '^l.*[[:space:]]init$' && ORIG_INIT_IS_LINK=yes
if ! "$MB" cpio ramdisk.cpio "exists .backup/init.xz" > /dev/null 2>&1 &&
   ! "$MB" cpio ramdisk.cpio "exists .backup/init" > /dev/null 2>&1; then
  if [ "$ORIG_INIT_IS_LINK" != yes ]; then
    say "--- diag: magiskboot banner ---"
    "$MB" 2>&1 | head -2 | tee -a "$LOG"
    say "--- diag: original ramdisk 'init' entry ---"
    "$MB" cpio ramdisk.cpio.orig ls 2>&1 | grep -iE 'init' | head -20 | tee -a "$LOG"
    say "--- diag: patched ramdisk .backup / init / overlay entries ---"
    "$MB" cpio ramdisk.cpio ls 2>&1 | grep -iE 'backup|init|overlay' | head -40 | tee -a "$LOG"
    say "--- diag: cpio.log (magiskboot patch output) ---"
    cat cpio.log 2>&1 | tee -a "$LOG"
    say "--- diag: end ---"
    fail "patched ramdisk has no .backup/init (magiskinit would have nothing to hand off to)"
  fi
  say "note: stock init is a symlink, magiskinit will hand off to /system/bin/init"
fi
"$MB" cpio ramdisk.cpio "exists overlay.d/sbin/magisk.xz" > /dev/null 2>&1 || fail "patched ramdisk has no overlay.d/sbin/magisk.xz"
if [ "$HELPER" = yes ]; then
  for e in $HELPER_ENTRIES; do
    "$MB" cpio ramdisk.cpio "exists $e" > /dev/null 2>&1 || fail "patched ramdisk has no $e"
  done
fi
say "patch verified: init replaced, original backed up, overlay.d present"

if [ "$RAMDISK_APPEND" = true ]; then
  # No fallback to a repack: the profile promises an image a stick can undo.
  boot_layout "$ORIG" || fail "appended layout: unknown boot image"
  FIRST=$(first_archive_size "$ORIG")
  [ "$FIRST" = "$BI_RS" ] || fail "appended layout: the stock ramdisk is not one lz4-legacy archive ($FIRST of $BI_RS bytes)"
  build_appended "$ORIG" "$BI_RS" ramdisk.cpio.orig ramdisk.cpio "$OUT/$PATCH_PART.magisk.img" || fail "appended layout failed"
else
  "$MB" repack image.img "$OUT/$PATCH_PART.magisk.img" > repack.log 2>&1 || { cat repack.log | tee -a "$LOG"; fail "magiskboot repack failed"; }
fi
NEW="$OUT/$PATCH_PART.magisk.img"
NSZ=$(bb stat -c %s "$NEW" 2>/dev/null)
[ "$NSZ" = "$((PSIZE*512))" ] || fail "patched image size $NSZ != partition $((PSIZE*512))"
NSHA=$(sha "$NEW")
say "patched image $NSZ bytes sha256=$NSHA"

fi   # end: patch only when not already patched

# check stops here: everything up to the flash was done, nothing was written.
if [ "$MODE" = check ]; then
  step "check complete"
  if [ "$ALREADY_PATCHED" = yes ] && [ "$HELPER_UPDATE" = yes ]; then
    say "$PATCH_PART is already patched; apply would write the updated boot helper: $NEW"
  elif [ "$ALREADY_PATCHED" = yes ]; then
    say "$PATCH_PART is already patched; apply would only redo the slot switch and post steps"
  else
    say "patched image ready: $NEW"
    if [ "$PATCH_RUNNING" = true ]; then
      say "apply will write it over the RUNNING $PATCH_PART (no slot switch)"
    else
      say "apply will write it to $PATCH_PART and switch the active slot to $TARGET"
    fi
  fi
  say "nothing was written to the eMMC"
  post_log
  exit 0
fi

# ---------------------------------------------------------------- flash
step "flash $PATCH_PART"
if [ "$ALREADY_PATCHED" = yes ] && [ "$HELPER_UPDATE" != yes ]; then
  say "already patched: leaving $PATCH_PART as it is, not rewriting"
else
  raw_write "$NEW" "$PSTART" "$PSIZE" || fail "write failed"
  bb sync
  BACK=$(raw_read "$PSTART" "$PSIZE" "$OUT/$PATCH_PART.readback.img" && sha "$OUT/$PATCH_PART.readback.img")
  [ "$BACK" = "$NSHA" ] || fail "read-back mismatch: wrote $NSHA read $BACK"
  say "read-back matches"
fi

# ---------------------------------------------------------------- slot switch
step "switch active slot to $TARGET ($SLOT_SWITCH)"

# HY300: u-boot takes the slot from its own env (slot_suffix + mmc_root) and
# never looks at misc (misc is not even in ab_partition_list). Both env copies
# are written; u-boot falls back to env_b when env_a's CRC is bad.
switch_slot_env() {
  local e estart esize efile tboot mmc_root
  tboot=$(part_node "boot$TARGET") || fail "cannot resolve boot$TARGET"
  # mmc_root is a kernel root= device path, so /dev/mmcblk0pN, not /dev/block/...
  mmc_root="/dev/$tboot"
  say "target boot partition=$tboot mmc_root=$mmc_root"
  [ "$tboot" != "$(part_node "boot$RUNNING")" ] || fail "boot$TARGET resolves to the running slot"

  for e in env_a env_b; do
    [ "$(part_node "$e")" != "$tboot" ] || fail "$e resolves to $tboot, refusing to write"
    estart=$(part_start "$e") || fail "cannot resolve $e start"
    esize=$(part_size "$e") || fail "cannot resolve $e size"
    [ -n "$estart" ] && [ -n "$esize" ] || fail "empty start/size for $e"
    efile="$OUT/$e.img"
    say "$e start=$estart sectors size=$esize sectors"

    raw_read "$estart" "$esize" "$efile" || fail "$e dump failed"
    "$RAWIO" envset "$efile" 0 slot_suffix "$TARGET" || fail "$e envset slot_suffix failed"
    "$RAWIO" envset "$efile" 0 mmc_root "$mmc_root" || fail "$e envset mmc_root failed"

    raw_write "$efile" "$estart" "$esize" || fail "$e write failed"
    bb sync
    raw_read "$estart" "$esize" "$OUT/$e.readback.img" || fail "$e read-back failed"
    cmp -s "$efile" "$OUT/$e.readback.img" || fail "$e read-back mismatch"

    # CRC check without a file CRC tool: envset recomputes the CRC from the body,
    # so re-running it on the read-back must not change a single byte. If it does,
    # the stored CRC32 is not crc32(body) and u-boot would fall back to env_b.
    cp -f "$OUT/$e.readback.img" "$OUT/$e.check.img" || fail "$e check copy failed"
    "$RAWIO" envset "$OUT/$e.check.img" 0 slot_suffix "$TARGET" || fail "$e crc check failed"
    "$RAWIO" envset "$OUT/$e.check.img" 0 mmc_root "$mmc_root" || fail "$e crc check failed"
    cmp -s "$OUT/$e.readback.img" "$OUT/$e.check.img" || fail "$e CRC mismatch (stored CRC32 != crc32(body))"

    bb tr '\000' '\n' < "$OUT/$e.readback.img" | grep -qx "slot_suffix=$TARGET" \
      || fail "$e read-back has no slot_suffix=$TARGET"
    bb tr '\000' '\n' < "$OUT/$e.readback.img" | grep -qx "mmc_root=$mmc_root" \
      || fail "$e read-back has no mmc_root=$mmc_root"
    say "$e: slot_suffix=$TARGET mmc_root=$mmc_root written, read-back ok, CRC ok"
  done
}

# HY450: standard A/B metadata in the misc BCAB block.
switch_slot_misc() {
  local msec
  msec=$((MSTART + 4))   # BCAB struct lives at misc offset 0x800 = sector 4
  raw_read "$msec" 1 "$OUT/misc.sector.img" || fail "misc read failed"
  "$BCAB" "$OUT/misc.sector.img" show | tee -a "$LOG"
  "$BCAB" "$OUT/misc.sector.img" set-active "${TARGET#_}" || fail "bcab set-active failed"
  "$BCAB" "$OUT/misc.sector.img" show | tee -a "$LOG"
  raw_write "$OUT/misc.sector.img" "$msec" 1 || fail "misc write failed"
  bb sync
  raw_read "$msec" 1 "$OUT/misc.readback.img" || fail "misc read-back failed"
  cmp -s "$OUT/misc.sector.img" "$OUT/misc.readback.img" || fail "misc read-back mismatch"
  say "slot metadata written and verified"
}

case "$SLOT_SWITCH" in
  env)  switch_slot_env ;;
  misc) switch_slot_misc ;;
  none) say "no slot switch: $PATCH_PART was patched in place" ;;
esac

# ---------------------------------------------------------------- adb keys
step "install adb key"
if [ -f "$ASSETS/adb_keys" ]; then
  mkdir -p /data/misc/adb 2>/dev/null
  cp "$ASSETS/adb_keys" /data/misc/adb/adb_keys 2>/dev/null \
    && say "adb key installed" \
    || say "adb key not installed (needs root; will be done after first boot)"
else
  say "no adb_keys asset, skipping"
fi

# ---------------------------------------------------------------- debloat
step "debloat ($PROFILE_ID)"
[ "${HELPER:-no}" = yes ] && say "as the app uid this usually fails; the boot helper redoes it as root after the restart"
DISABLED=0
for pkg in $(grep -o '"package"[[:space:]]*:[[:space:]]*"[^"]*"' "$PROFILE" | sed 's/.*"\([^"]*\)"$/\1/'); do
  case " $(never_disable) " in
    *" $pkg "*) say "keep $pkg (never_disable)"; continue ;;
  esac
  if pm list packages 2>/dev/null | grep -qx "package:$pkg"; then
    if pm disable-user --user 0 "$pkg" > /dev/null 2>&1; then
      DISABLED=$((DISABLED + 1))
      say "disabled $pkg"
    else
      say "could not disable $pkg"
    fi
  fi
done
say "disabled $DISABLED packages"

# ---------------------------------------------------------------- post
# Fixes a fresh unit needs on top of root + debloat (p4, 2026-10-20). Best
# effort: every failure is logged and the run still succeeds, because the boot
# slot is already written and the reboot is the point of no return.
step "post ($PROFILE_ID)"

# 1. Polyorama as the preferred HOME, otherwise the OEM launcher comes back on
#    top after a boot. `cmd package` needs a privileged caller, so as the app uid
#    this normally fails. Nothing to redo by hand: the agent checks at every start
#    and sets it with root, or asks with the system's role dialog (default-home v1).
HOME_COMPONENT="io.github.bogdanr.polyorama.agent/.HomeActivity"
if cmd package set-home-activity "$HOME_COMPONENT" > /dev/null 2>&1; then
  say "home activity set to $HOME_COMPONENT"
else
  say "home activity not set here (app uid); the agent sets it at its first start"
fi

# 2. post.disable: packages that break Polyorama or the boot experience.
POST_DISABLED=0
for pkg in $(post_disable); do
  case " $(never_disable) " in
    *" $pkg "*) say "post: keep $pkg (never_disable)"; continue ;;
  esac
  if ! pm list packages 2>/dev/null | grep -qx "package:$pkg"; then
    say "post: $pkg not installed"
  elif pm disable-user --user 0 "$pkg" > /dev/null 2>&1; then
    POST_DISABLED=$((POST_DISABLED + 1))
    say "post: disabled $pkg"
  else
    say "post: could not disable $pkg"
  fi
done
say "post: disabled $POST_DISABLED packages"

# 3. The agent's own auto-off (standby_idle_min, a cluster key: on a fresh unit
#    the cluster is this unit only). Needs the agent up on :8400.
IDLE_MIN=$(post_standby_idle_min)
if [ -n "$IDLE_MIN" ]; then
  if bb wget -q -T 5 -O "$OUT/settings.json" \
       --post-data='_' "http://127.0.0.1:8400/api/settings?standby_idle_min=$IDLE_MIN" 2>/dev/null; then
    say "post: standby_idle_min=$IDLE_MIN set"
  else
    say "post: agent not reachable on :8400, standby_idle_min not set"
  fi
fi

# ---------------------------------------------------------------- done
step "done"
if [ "$PATCH_RUNNING" = true ]; then
  say "RUNNING slot $RUNNING patched in place; reboot to boot it"
  say "there is no fallback slot and no retry counter on this route"
  say "if it does not boot, the stock image is $OUT/$PATCH_PART.stock.img"
  if [ "$RECOVERY_STICK" = true ]; then
    say "recovery: $OUT/recovery/HOW-TO-RECOVER.txt (a FAT32 stick with its update/ folder)"
  else
    say "guaranteed recovery is a u-boot auto_update USB stick (see the resume plan)"
  fi
elif [ "$SLOT_SWITCH" = env ]; then
  say "slot $TARGET patched and active; reboot to boot it"
  say "the u-boot env now says slot_suffix=$TARGET; there is no retry counter on this route"
  say "if it does not boot, the stock image is $OUT/$PATCH_PART.orig.img"
else
  say "slot $TARGET patched and active; reboot to boot it"
  say "the bootloader falls back to $RUNNING after 7 failed attempts"
fi
say "log: $LOG"
post_log
exit 0
