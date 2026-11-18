#!/system/bin/sh
# Polyorama boot helper. The Provisioner puts it in the patched ramdisk
# (overlay.d/sbin) and overlay.d/polyorama.rc starts it at post-fs-data, as root.
# Every step is idempotent and best effort: a failure is logged, never fatal.
#
# Before Android starts its UI (post-fs-data):
# 1. Boot splash (HY450 family only, like the agent's BootAnim). The Polyorama
#    bootanimation.zip is installed as the same Magisk module the agent writes
#    (polyorama-bootanim, same bytes, so the agent finds it "active") and bind-
#    mounted at once, so the very first boot after provisioning already shows it.
# 2. Magisk environment. magiskd loads no module at all ("Magisk environment
#    incomplete, abort") until /data/adb/magisk holds its binaries; the Magisk
#    app normally puts them there and a provisioned unit has no app (p7,
#    2026-11-12: splash and low-latency audio modules dead). Copied from the
#    Provisioner's stage; modules load from the next boot on (this boot's
#    magiskd has usually checked already, which is why step 1 mounts by itself).
# 3. Root that works without the Magisk app. Magisk 30.7 only asks a manager app
#    when the calling uid has no policy row, or wants su logged / notified
#    (su/daemon.rs build_su_info, su/connect.rs connect_app). A row with
#    policy=2 (allow), logging=0, notification=0 never involves the manager, so
#    `su` works with no app installed and no prompt on the wall. Granted on every
#    boot, so a reinstalled app (new uid) gets it back: adb shell, agent, probe.
# 4. The vendor apps off before the first HOME opens. The package manager answers
#    ~7 s before Android starts HOME (p7: pms_ready 13.9 s, HOME 20.9 s), so the
#    profile's list (polyorama_debloat.txt, the vendor launcher included) goes off
#    then and Android opens Polyorama, the only launcher left (the vendor launcher
#    showed for 10 s on the first boot before, p7 2026-11-12). Only `pm disable-user`
#    here: `cmd package query-activities/set-home-activity/resolve-activity` this
#    early blocked for 36 s and held Android's HOME back until they returned (HOME at
#    50.8 s instead of ~21 s, p7 2026-11-12 09:13): they wait for services that are
#    not up yet.
# After boot:
# 5. Every other launcher off and Polyorama the preferred HOME (as hy300-install
#    does); retry what failed early; the power-on logo (HY450 family: u-boot shows
#    /oem/bootlogo.bmp before Android) becomes the splash's first frame, the
#    vendor's kept in /data/adb; install the probe from the stage once (it
#    restarts a dead agent and receives the Provisioner's run log) and start it;
#    give the agent the grants hy300-install gives over adb (device admin,
#    notification listener, appops, DUMP, ...).
#
# Config: $T/polyorama_boot.conf (written by the Provisioner): stage=<dir>,
# splash=0|1. Log: /data/adb/polyorama_boot.log (root only).

T=${1:-/debug_ramdisk}
M=$T/magisk
[ -x "$M" ] || M=magisk   # magiskd bind-mounts it into /system/bin too
LOG=/data/adb/polyorama_boot.log
LIST=$T/polyorama_debloat.txt
CONF=$T/polyorama_boot.conf
DONE=/data/adb/polyorama_debloat.done
PKG=io.github.bogdanr.polyorama
HOME_COMPONENT=$PKG.agent/.HomeActivity

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null; }
conf() { sed -n "s/^$1=//p" "$CONF" 2>/dev/null | head -1; }

STAGE=$(conf stage)
[ -n "$STAGE" ] || STAGE=/data/user_de/0/$PKG.provisioner/files/firstboot
SPLASH=$(conf splash)
[ -n "$SPLASH" ] || SPLASH=0

# ---- 1. boot splash (before the boot animation starts)
BA_MOD=/data/adb/modules/polyorama-bootanim
BA_TARGETS="/oem/media/bootanimation.zip /system/media/bootanimation.zip /product/media/bootanimation.zip"
splash() {
  local t
  [ "$SPLASH" = 1 ] || return 0
  [ -e /sys/class/prj/fan2power ] || { log "splash: not a HY450-family panel, skipped"; return 0; }
  if [ ! -f "$BA_MOD/module.prop" ] || [ ! -f "$BA_MOD/common/bootanimation.zip" ]; then
    [ -s "$STAGE/bootanimation.zip" ] || { log "splash: no module and nothing staged"; return 0; }
    # Same files as the agent's BootAnim.writeModule: it then reports "active" and leaves them.
    if rm -rf "$BA_MOD" && mkdir -p "$BA_MOD/common" &&
       cp "$STAGE/bootanimation.zip" "$BA_MOD/common/bootanimation.zip" &&
       printf '%s\n' 'id=polyorama-bootanim' 'name=Polyorama boot splash' 'version=1' 'versionCode=1' \
         'author=Polyorama' \
         'description=Shows the Polyorama splash at boot instead of the vendor logo (written by Polyorama).' \
         > "$BA_MOD/module.prop" &&
       {
         echo '#!/system/bin/sh'
         echo 'MODDIR=${0%/*}'
         echo 'Z=$MODDIR/common/bootanimation.zip'
         for t in $BA_TARGETS; do echo "[ -f \"$t\" ] && mount -o bind \"\$Z\" \"$t\""; done
       } > "$BA_MOD/post-fs-data.sh" &&
       chown -R 0:0 "$BA_MOD" && chmod 644 "$BA_MOD/common/bootanimation.zip" "$BA_MOD/module.prop" &&
       chmod 755 "$BA_MOD/post-fs-data.sh"; then
      log "splash: module written from the stage"
    else
      log "splash: module not written"; return 0
    fi
  fi
  # magiskd mounts it once its environment is complete; until then (first boot) we do.
  grep -qE ' /(oem|system)/media/bootanimation\.zip ' /proc/mounts 2>/dev/null && return 0
  for t in $BA_TARGETS; do
    [ -f "$t" ] || continue
    if mount -o bind "$BA_MOD/common/bootanimation.zip" "$t"; then log "splash: mounted over $t"
    else log "splash: mount over $t failed"; fi
  done
}

# ---- 2. Magisk environment (/data/adb/magisk)
DATABIN=/data/adb/magisk
magisk_env() {
  local f n=0
  [ -x "$DATABIN/busybox" ] && return 0
  [ -x "$STAGE/magiskbin/busybox" ] || { log "magisk env: incomplete and nothing staged, modules stay off"; return 0; }
  mkdir -p "$DATABIN" || return 0
  for f in "$STAGE"/magiskbin/*; do
    [ -f "$f" ] || continue
    # busybox last and via a temporary name: magiskd takes busybox as "complete".
    [ "${f##*/}" = busybox ] && continue
    cp "$f" "$DATABIN/" && n=$((n + 1))
  done
  cp "$STAGE/magiskbin/busybox" "$DATABIN/.busybox.tmp" && chmod 755 "$DATABIN/.busybox.tmp" &&
    mv -f "$DATABIN/.busybox.tmp" "$DATABIN/busybox" && n=$((n + 1))
  chown -R 0:0 "$DATABIN"; chmod 755 "$DATABIN" "$DATABIN"/*
  chcon u:object_r:system_file:s0 "$DATABIN"/* 2>/dev/null
  if [ -x "$DATABIN/busybox" ]; then log "magisk env: $n files installed, modules load from the next boot"
  else log "magisk env: copy failed"; fi
}

splash
magisk_env

# ---- 3. su without the Magisk app (magiskd starts at post-fs-data too, right after this)
MAGISKD=no
i=0
while [ $i -lt 180 ]; do
  "$M" --sqlite "SELECT 1" > /dev/null 2>&1 && { MAGISKD=yes; break; }
  i=$((i + 1)); sleep 1
done
if [ $MAGISKD = yes ]; then log "boot: magiskd up after ${i} s ($("$M" -v 2>/dev/null))"
else log "magiskd did not answer in 180 s, nothing granted"; fi

grant() { # uid name
  if "$M" --sqlite "REPLACE INTO policies (uid,policy,until,logging,notification) VALUES($1,2,0,0,0)" > /dev/null 2>&1; then
    log "su allowed for $2 (uid $1)"
  else
    log "su grant FAILED for $2 (uid $1)"
  fi
}
grant_apps() {
  local p d u
  [ $MAGISKD = yes ] || return 0
  for p in agent probe; do
    d=/data/user_de/0/$PKG.$p
    [ -d "$d" ] || continue
    u=$(stat -c %u "$d" 2>/dev/null)
    if [ -n "$u" ] && [ "$u" -ge 10000 ] 2>/dev/null; then grant "$u" "$p"; fi
  done
}
[ $MAGISKD = yes ] && grant 2000 shell
grant_apps

# ---- 4. the vendor apps off, before Android opens the first HOME
# Package lists read once per pass: every pm call costs ~0.2 s and the window before HOME is ~7 s.
ALL=""; OFF=""
refresh() { ALL=" $(pm list packages 2>/dev/null | sed 's/^package://' | tr '\n' ' ') "; OFF=" $(pm list packages -d 2>/dev/null | sed 's/^package://' | tr '\n' ' ') "; }
has() { case "$ALL" in *" $1 "*) return 0 ;; esac; return 1; }
off() { case "$OFF" in *" $1 "*) return 0 ;; esac; return 1; }
debloat() { # returns how many are still on
  local pkg left=0 keep=""
  # Without Polyorama the wall keeps the launcher it has: a list that names the vendor
  # launcher (post.disable) would leave it with no HOME at all. home() turns it off
  # after boot once Polyorama is there.
  has $PKG.agent || keep=$(resolved_home | cut -d/ -f1)
  for pkg in $(cat "$LIST" 2>/dev/null); do
    has "$pkg" || continue
    off "$pkg" && continue
    if [ -n "$keep" ] && [ "$pkg" = "$keep" ]; then log "debloat: $pkg kept, Polyorama is not installed"; continue; fi
    if pm disable-user --user 0 "$pkg" > /dev/null 2>&1; then log "debloat: disabled $pkg"; OFF="$OFF$pkg "
    else log "debloat: could not disable $pkg"; left=$((left + 1)); fi
  done
  return $left
}
resolved_home() { cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -1; }
# Every other launcher off once Polyorama is installed (as hy300-install does); Settings' FallbackHome stays.
home() {
  local p r
  has $PKG.agent || { log "home: Polyorama not installed, launchers left alone"; return 1; }
  for p in $(cmd package query-activities --brief --components -a android.intent.action.MAIN \
               -c android.intent.category.HOME 2>/dev/null | cut -d/ -f1 | sort -u); do
    case $p in $PKG.*|*.settings|android) continue ;; esac
    off "$p" && continue
    if pm disable-user --user 0 "$p" > /dev/null 2>&1; then log "home: launcher $p off"; OFF="$OFF$p "
    else log "home: could not disable launcher $p"; fi
  done
  cmd package set-home-activity --user 0 "$HOME_COMPONENT" > /dev/null 2>&1
  r=$(resolved_home)
  log "home: resolves to $r"
  [ "$r" = "$HOME_COMPONENT" ]
}
debloat_pending() { [ -s "$LIST" ] && ! { [ -f "$DONE" ] && cmp -s "$LIST" "$DONE"; }; }

i=0
until service check package 2>/dev/null | grep -q ': found'; do
  i=$((i + 1)); [ $i -ge 600 ] && break
  sleep 0.1 2>/dev/null || sleep 1
done
if [ $i -lt 600 ]; then
  refresh
  log "boot: package manager up ($i polls), $(echo $ALL | wc -w) packages"
  if debloat_pending; then debloat && cp -f "$LIST" "$DONE"; fi
else
  log "boot: package manager not found in time"
fi

# ---- 5. after boot
i=0
until [ "$(getprop sys.boot_completed)" = 1 ]; do
  i=$((i + 1))
  if [ $i -ge 300 ]; then log "boot did not complete in 10 min, after-boot steps skipped"; exit 1; fi
  sleep 2
done
sleep 5   # let the package manager settle
refresh

if debloat_pending; then
  debloat && cp -f "$LIST" "$DONE"
  log "debloat: done after boot"
fi
home   # after boot these calls are quick; idempotent

# The power-on logo. /oem is the vendor's FAT partition (rw for everyone); u-boot reads
# bootlogo.bmp from it (the MAGCUBIC logo; p7 2026-11-12). Only over a logo of the very same
# format: the stage holds the Polyorama logo at 1920x1080 and 1280x720 (24 bpp), and the one
# whose header (width, height, planes, bpp) and size match the vendor's is written, once; the
# vendor's is kept. A u-boot set up for 720p logos (p3 2026-11-13) never gets a 1080p one.
# Shown from the next power-on.
LOGO=/oem/bootlogo.bmp
LOGO_ORIG=/data/adb/polyorama_bootlogo.orig.bmp
bmp_head() { dd if="$1" bs=1 skip=18 count=12 2>/dev/null | od -An -tx1 | tr -d ' \n'; }
bmp_size() { stat -c %s "$1" 2>/dev/null || wc -c < "$1"; }
bootlogo() {
  local mine="" f
  [ "$SPLASH" = 1 ] && [ -e /sys/class/prj/fan2power ] || return 0
  [ -f "$LOGO" ] || { log "logo: no $LOGO on this firmware, left alone"; return 0; }
  for f in "$STAGE"/bootlogo*.bmp; do
    [ -s "$f" ] || continue
    cmp -s "$f" "$LOGO" && return 0   # already ours
    if [ "$(bmp_head "$LOGO")" = "$(bmp_head "$f")" ] && [ "$(bmp_size "$LOGO")" = "$(bmp_size "$f")" ]; then
      mine=$f; break
    fi
  done
  [ -n "$mine" ] || { log "logo: $LOGO has a format we have no logo for ($(bmp_head "$LOGO")), left alone"; return 0; }
  [ -f "$LOGO_ORIG" ] || cp "$LOGO" "$LOGO_ORIG" || { log "logo: vendor logo not saved, left alone"; return 0; }
  if cp "$mine" "$LOGO.new" && mv -f "$LOGO.new" "$LOGO" && sync && cmp -s "$mine" "$LOGO"; then
    log "logo: Polyorama power-on logo written ($(basename "$mine"); vendor's in $LOGO_ORIG)"
  else
    rm -f "$LOGO.new"; log "logo: write failed"
  fi
}
bootlogo

# The probe: installed once from the stage (a person who removes it later keeps it removed).
PROBE_DONE=/data/adb/polyorama_probe.done
if [ -s "$STAGE/probe.apk" ] && [ ! -f "$PROBE_DONE" ]; then
  if has $PKG.probe; then
    log "probe: already installed"
  else
    log "probe: install: $(pm install -r "$STAGE/probe.apk" 2>&1 | tail -1)"
    refresh
  fi
  if has $PKG.probe; then
    touch "$PROBE_DONE"
    grant_apps
    # A new app is "stopped" and gets no BOOT_COMPLETED until something starts it; an
    # explicit broadcast (root may send it) takes it out of that state without any UI.
    if am broadcast -f 32 -a android.intent.action.BOOT_COMPLETED -n $PKG.probe/.BootReceiver > /dev/null 2>&1
    then log "probe: started"; else log "probe: could not start it"; fi
  fi
fi

# What hy300-install grants the agent over adb (best effort, cheap, idempotent).
A=$PKG.agent
if has $A; then
  for perm in android.permission.DUMP android.permission.PACKAGE_USAGE_STATS \
              android.permission.ACCESS_FINE_LOCATION android.permission.WRITE_SECURE_SETTINGS; do
    pm grant $A $perm > /dev/null 2>&1
  done
  # GET_USAGE_STATS: on Android 11 the granted PACKAGE_USAGE_STATS permission alone left the appop on
  # "default" and the agent's check rejected (HY300 Pro+ 2026-11-18: /api/dev/grants usage=false).
  for op in WRITE_SETTINGS RUN_IN_BACKGROUND SYSTEM_ALERT_WINDOW ACCESS_RESTRICTED_SETTINGS GET_USAGE_STATS; do
    appops set $A $op allow > /dev/null 2>&1
  done
  dumpsys deviceidle whitelist +$A > /dev/null 2>&1
  # Never `dumpsys device_policy` here: its dump holds the device-policy lock while it waits for
  # the accessibility lock, and the agent turning its accessibility service on at the same time
  # holds them the other way round: system_server deadlocked and the watchdog restarted it
  # (p7 2026-11-12 09:22). set-active-admin on an active admin only answers an error.
  dpm set-active-admin $A/.AdminReceiver > /dev/null 2>&1
  cmd notification allow_listener $A/$A.journey.MediaListener > /dev/null 2>&1
  log "agent: grants applied"
fi
exit 0
