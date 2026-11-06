"""Publish Polyorama updates to the bucket (plan updates-v1). Run by CI (.github/workflows/), or by hand.

    python3 -I publish_update.py beta --agent agent.apk --probe probe.apk [--prefix updates] [--dry-run]
    python3 -I publish_update.py promote --commit <sha> [--wait-s 1800] [--prefix updates] [--dry-run]
    python3 -I publish_update.py hold beta|prod [--off] [--prefix updates]
    python3 -I publish_update.py notes beta|prod          (prints the changelog lines the next release would carry)

Layout (prefix `updates/`; a scratch prefix like `updates-test` for trials):

    <prefix>/latest.json                         what the walls read (core/update/UpdatePlan.kt)
    <prefix>/beta/<versionCode>/{agent,probe}.apk     only the newest beta is kept
    <prefix>/prod/<yyyy-MM>/<versionCode>/{..}.apk    one prod per month, the last 12 months

`beta` uploads the APKs, points the beta channel at them, then deletes the previous beta. `promote`
copies the current beta (the very same bytes) to prod; it refuses unless the beta was built from
<commit> (a tag's commit), waiting up to --wait-s for the beta job of the same push to finish.
`hold` sets / clears the kill switch of a channel (walls never install a held release).

Notes come from android/CHANGELOG.md: the `en:`/`ro:` lines of the dates after the channel's
previous release, up to this release's date (the date in its versionName).
"""
import argparse, datetime, json, os, re, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))  # tools/r2.py (python3 -I leaves the script dir out)
import r2  # noqa: E402

CHANGELOG = os.path.join(HERE, "..", "..", "CHANGELOG.md")
FORMAT, VERSION = "polyorama.updates", 1
KEEP_PROD_MONTHS = 12


# ---- Changelog ----------------------------------------------------------------------------------

def changelog(path=CHANGELOG):
    """[(date 'YYYY-MM-DD', [{'en': .., 'ro': ..}, ..])], newest first."""
    out, cur, item = [], None, None
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        m = re.match(r"^## (\d{4}-\d{2}-\d{2})\s*$", line)
        if m:
            cur = (m.group(1), []); out.append(cur); item = None
            continue
        if cur is None:
            continue
        m = re.match(r"^- (en|ro): (.+)$", line)
        if m:
            item = {m.group(1): m.group(2).strip()}; cur[1].append(item)
            continue
        m = re.match(r"^\s+(en|ro): (.+)$", line)
        if m and item is not None:
            item[m.group(1)] = m.group(2).strip()
    return out


def version_date(version_name):
    """'2026.11.06-g69f521ff' -> '2026-11-06' (None if the name has no date)."""
    m = re.match(r"^(\d{4})\.(\d{2})\.(\d{2})-", version_name or "")
    return "%s-%s-%s" % m.groups() if m else None


def notes(after, upto, path=CHANGELOG, limit=8):
    """The lines of dates in (after, upto] (after None = only upto's own date), per language."""
    if after and upto and after >= upto:
        after = None  # a second release of the same day: that day's lines again
    en, ro = [], []
    for date, items in changelog(path):
        if upto and date > upto:
            continue
        if (after and date <= after) or (not after and upto and date != upto):
            continue
        for it in items:
            if "en" in it:
                en.append(it["en"]); ro.append(it.get("ro", it["en"]))
    return {"en": en[:limit], "ro": ro[:limit]}


# ---- APKs --------------------------------------------------------------------------------------

def badging(apk):
    """(versionCode, versionName, package) from aapt2 (Android build-tools)."""
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/mnt/nvme0n1p6/hy300/toolchain/android-sdk"
    tools = sorted(os.listdir(os.path.join(home, "build-tools")))
    aapt2 = os.path.join(home, "build-tools", tools[-1], "aapt2")
    first = subprocess.run([aapt2, "dump", "badging", apk], capture_output=True, text=True).stdout.split("\n", 1)[0]
    code = re.search(r"versionCode='(\d+)'", first)
    name = re.search(r"versionName='([^']*)'", first)
    pkg = re.search(r"name='([^']*)'", first)
    if not (code and name and pkg):
        raise SystemExit("%s: no badging (%r)" % (apk, first[:200]))
    return int(code.group(1)), name.group(1), pkg.group(1)


def apk_entry(path, key):
    return {"path": key, "size": os.path.getsize(path), "sha256": r2.sha256(path)}


# ---- Manifest ----------------------------------------------------------------------------------

def load(prefix):
    raw = r2.public_get(prefix + "/latest.json")
    if raw is None:
        return {"format": FORMAT, "version": VERSION, "channels": {}, "prod_history": []}
    m = json.loads(raw)
    if m.get("format") != FORMAT:
        raise SystemExit("%s/latest.json is not an update manifest" % prefix)
    m.setdefault("channels", {}); m.setdefault("prod_history", [])
    return m


def save(prefix, m, dry):
    data = json.dumps(m, ensure_ascii=False, indent=1).encode()
    print("latest.json: %s" % json.dumps({k: {"versionName": v.get("versionName"), "hold": v.get("hold")} for k, v in m["channels"].items()}))
    if not dry:
        r2.put(prefix + "/latest.json", data, "application/json; charset=utf-8")
        print("published %s/%s/latest.json" % (r2.PUBLIC, prefix))


def now_iso():
    return datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def upload(src, key, dry):
    size = os.path.getsize(src)
    if r2.public_exists(key, size):
        print("  have %s" % key); return
    print("  put  %s (%.1f MB)" % (key, size / 1e6))
    if not dry:
        r2.put(key, open(src, "rb").read(), "application/vnd.android.package-archive")


def remove(keys, dry):
    for k in keys:
        print("  del  %s" % k)
        if not dry:
            r2.delete(k)


# ---- Commands ----------------------------------------------------------------------------------

def cmd_beta(a):
    apps = {"agent": a.agent, "probe": a.probe}
    apps = {k: v for k, v in apps.items() if v}
    if "agent" not in apps:
        raise SystemExit("--agent is required")
    codes = {k: badging(v) for k, v in apps.items()}
    code, name, _ = codes["agent"]
    for k, (c, n, pkg) in codes.items():
        if c != code or n != name or not pkg.startswith("io.github.bogdanr.polyorama."):
            raise SystemExit("%s: %s %s %s does not match the agent's %s %s" % (k, pkg, c, n, code, name))
    if name.endswith("-dirty"):
        raise SystemExit("%s is a dirty build: only clean commits are published" % name)
    m = load(a.prefix)
    prev = m["channels"].get("beta")
    if prev and prev["versionCode"] >= code and not a.force:
        raise SystemExit("beta already has %s (%d) >= %d" % (prev["versionName"], prev["versionCode"], code))
    entry = {}
    for k, src in apps.items():
        key = "%s/beta/%d/%s.apk" % (a.prefix, code, k)
        upload(src, key, a.dry_run)
        entry[k] = apk_entry(src, key)
    m["channels"]["beta"] = {
        "versionCode": code, "versionName": name, "published": now_iso(), "hold": False, "min_sdk": a.min_sdk,
        "apps": entry, "notes": notes(version_date(prev and prev["versionName"]), version_date(name)),
    }
    save(a.prefix, m, a.dry_run)
    if prev and prev["versionCode"] != code:
        remove([x["path"] for x in prev["apps"].values()], a.dry_run)


def cmd_promote(a):
    sha = a.commit[:8]
    deadline = time.time() + a.wait_s
    while True:
        m = load(a.prefix)
        beta = m["channels"].get("beta")
        if beta and beta["versionName"].split("-g", 1)[-1].startswith(sha):
            break
        if time.time() > deadline:
            raise SystemExit("the beta is %s, not commit %s: push main first and let its beta publish" % (beta and beta["versionName"], sha))
        print("waiting for the beta of %s (now %s)" % (sha, beta and beta["versionName"]))
        time.sleep(30)
    month = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m")
    code = beta["versionCode"]
    prev = m["channels"].get("prod")
    entry = {}
    for k, x in beta["apps"].items():
        key = "%s/prod/%s/%d/%s.apk" % (a.prefix, month, code, k)
        if not r2.public_exists(key, x["size"]):
            data = r2.public_get(x["path"])
            if data is None or len(data) != x["size"]:
                raise SystemExit("%s: beta object missing or wrong size" % x["path"])
            print("  copy %s -> %s" % (x["path"], key))
            if not a.dry_run:
                r2.put(key, data, "application/vnd.android.package-archive")
        entry[k] = dict(x, path=key)
    m["channels"]["prod"] = dict(beta, apps=entry, published=now_iso(), hold=False,
                                 notes=notes(version_date(prev and prev["versionName"]), version_date(beta["versionName"])))
    # One prod per month: an earlier one of this month goes; months beyond the last 12 go.
    hist = [h for h in m["prod_history"] if h["month"] != month or h["versionCode"] == code]
    gone = [h for h in m["prod_history"] if h not in hist]
    hist.append({"month": month, "versionCode": code, "paths": [x["path"] for x in entry.values()]})
    hist = sorted({(h["month"], h["versionCode"]): h for h in hist}.values(), key=lambda h: h["month"])
    while len(hist) > KEEP_PROD_MONTHS:
        gone.append(hist.pop(0))
    m["prod_history"] = hist
    save(a.prefix, m, a.dry_run)
    remove([p for h in gone for p in h["paths"]], a.dry_run)


def cmd_hold(a):
    m = load(a.prefix)
    ch = m["channels"].get(a.channel)
    if not ch:
        raise SystemExit("nothing on %s" % a.channel)
    ch["hold"] = not a.off
    save(a.prefix, m, a.dry_run)


def cmd_notes(a):
    m = load(a.prefix)
    prev = m["channels"].get(a.channel)
    print(json.dumps(notes(version_date(prev and prev["versionName"]), None), ensure_ascii=False, indent=1))


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--prefix", default="updates")
    p.add_argument("--dry-run", action="store_true")
    s = p.add_subparsers(dest="cmd", required=True)
    b = s.add_parser("beta"); b.add_argument("--agent"); b.add_argument("--probe")
    b.add_argument("--min-sdk", type=int, default=30); b.add_argument("--force", action="store_true")
    r = s.add_parser("promote"); r.add_argument("--commit", required=True); r.add_argument("--wait-s", type=int, default=1800)
    h = s.add_parser("hold"); h.add_argument("channel", choices=["beta", "prod"]); h.add_argument("--off", action="store_true")
    n = s.add_parser("notes"); n.add_argument("channel", choices=["beta", "prod"])
    a = p.parse_args()
    if not re.match(r"^updates[a-z0-9-]*$", a.prefix):
        raise SystemExit("--prefix must be updates or updates-<name>")
    {"beta": cmd_beta, "promote": cmd_promote, "hold": cmd_hold, "notes": cmd_notes}[a.cmd](a)


if __name__ == "__main__":
    main()
