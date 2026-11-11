#!/system/bin/sh
# Polyorama boot helper. The Provisioner puts it in the patched ramdisk
# (overlay.d/sbin) and overlay.d/polyorama.rc starts it at post-fs-data, as root.
#
# 1. Root that works without the Magisk app. Magisk 30.7 only asks a manager app
#    when the calling uid has no policy row, or wants su logged / notified
#    (su/daemon.rs build_su_info, su/connect.rs connect_app). A row with
#    policy=2 (allow), logging=0, notification=0 never involves the manager, so
#    `su` works with no app installed and no prompt on the wall. Without it `su`
#    hangs and then records a permanent deny (p3, 2026-10-28). Granted on every
#    boot, so a reinstalled app (new uid) gets it back: adb shell, agent, probe.
# 2. First boot after a provisioning: disable the profile's vendor apps
#    (polyorama_debloat.txt, written by the Provisioner). The app uid could not
#    do it before the reboot. Done again only when the list changes.
#
# Log: /data/adb/polyorama_boot.log (root only).

T=${1:-/debug_ramdisk}
M=$T/magisk
[ -x "$M" ] || M=magisk   # magiskd bind-mounts it into /system/bin too
LOG=/data/adb/polyorama_boot.log
LIST=$T/polyorama_debloat.txt
DONE=/data/adb/polyorama_debloat.done

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null; }

# magiskd starts at post-fs-data too, right after this; wait until it answers.
i=0
until "$M" --sqlite "SELECT 1" > /dev/null 2>&1; do
  i=$((i + 1))
  if [ $i -ge 180 ]; then log "magiskd did not answer in 180 s, nothing granted"; exit 1; fi
  sleep 1
done
log "boot: magiskd up after ${i} s ($("$M" -v 2>/dev/null))"

grant() { # uid name
  if "$M" --sqlite "REPLACE INTO policies (uid,policy,until,logging,notification) VALUES($1,2,0,0,0)" > /dev/null 2>&1; then
    log "su allowed for $2 (uid $1)"
  else
    log "su grant FAILED for $2 (uid $1)"
  fi
}

grant 2000 shell
for p in agent probe; do
  d=/data/user_de/0/io.github.bogdanr.polyorama.$p
  [ -d "$d" ] || continue
  u=$(stat -c %u "$d" 2>/dev/null)
  if [ -n "$u" ] && [ "$u" -ge 10000 ] 2>/dev/null; then grant "$u" "$p"; fi
done

# ---- first-boot debloat
[ -s "$LIST" ] || exit 0
if [ -f "$DONE" ] && cmp -s "$LIST" "$DONE"; then exit 0; fi

i=0
until [ "$(getprop sys.boot_completed)" = 1 ]; do
  i=$((i + 1))
  if [ $i -ge 300 ]; then log "debloat: boot did not complete in 10 min, skipped"; exit 1; fi
  sleep 2
done
sleep 5   # let the package manager settle

n=0
for pkg in $(cat "$LIST"); do
  if ! pm list packages 2>/dev/null | grep -qx "package:$pkg"; then
    continue
  elif pm disable-user --user 0 "$pkg" > /dev/null 2>&1; then
    n=$((n + 1)); log "debloat: disabled $pkg"
  else
    log "debloat: could not disable $pkg"
  fi
done
cp -f "$LIST" "$DONE"
log "debloat: $n packages disabled"
exit 0
