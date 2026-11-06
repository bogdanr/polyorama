"""The Polyorama bucket on Cloudflare R2: upload, delete and check objects (shared by every publisher).

Bucket `polyorama`, public read-only at https://polyorama.vpn.cafe/ (custom domain). Each feature
keeps to its own prefix (`archeology/`, `updates/`, ...). See AGENTS.md "Content hosting".

Credentials, in this order:
  - env R2_TOKEN + R2_ACCOUNT (CI: GitHub secrets),
  - files /mnt/nvme0n1p6/hy300/ssh/r2.token + r2.account (dev host, mode 600).
The token is only ever sent as an Authorization header: never on a command line, never printed.
"""
import hashlib, http.client, json, os, time, urllib.parse, urllib.request, urllib.error

SSH = "/mnt/nvme0n1p6/hy300/ssh"
BUCKET = "polyorama"
PUBLIC = "https://polyorama.vpn.cafe"


def _secret(env, name):
    v = os.environ.get(env, "").strip()
    return v or open(os.path.join(SSH, name)).read().strip()


def token():
    return _secret("R2_TOKEN", "r2.token")


def api(path):
    return "https://api.cloudflare.com/client/v4/accounts/%s/r2/buckets/%s/%s" % (
        _secret("R2_ACCOUNT", "r2.account"), BUCKET, path)


def _call(method, key, data=None, ctype=None, tries=4):
    """One API call on one object; a dropped connection (seen on big uploads) is retried."""
    headers = {"Authorization": "Bearer " + token()}
    if ctype:
        headers["Content-Type"] = ctype
    url = api("objects/" + urllib.parse.quote(key, safe="/"))
    for attempt in range(tries):
        try:
            req = urllib.request.Request(url, data=data, method=method, headers=headers)
            with urllib.request.urlopen(req, timeout=600) as r:
                raw = r.read()
            body = json.loads(raw) if raw else {"success": True}
            if not body.get("success"):
                if method == "DELETE" and any(e.get("code") == 10007 for e in body.get("errors") or []):
                    return {"success": True}  # already gone
                raise RuntimeError("%s %s: %s" % (method, key, body.get("errors")))
            return body
        except urllib.error.HTTPError as e:
            if e.code == 404 and method == "DELETE":
                return {"success": True}
            if e.code < 500 or attempt == tries - 1:
                raise RuntimeError("%s %s: HTTP %d %s" % (method, key, e.code, e.read()[:300]))
        except (urllib.error.URLError, ConnectionError, TimeoutError, http.client.HTTPException) as e:
            if attempt == tries - 1:
                raise
            print("  retry %s (%s)" % (key, e))
        time.sleep(3 * (attempt + 1))


def put(key, data, ctype):
    _call("PUT", key, data, ctype)


def delete(key):
    _call("DELETE", key)


def public_head(key):
    """Content-Length of the public copy, or None when it isn't there."""
    try:
        req = urllib.request.Request(PUBLIC + "/" + key, method="HEAD", headers={"User-Agent": "polyorama-publish"})
        with urllib.request.urlopen(req, timeout=30) as r:
            return int(r.headers.get("Content-Length", -1))
    except urllib.error.HTTPError:
        return None


def public_exists(key, size):
    return public_head(key) == size


def public_get(key):
    """The public object's bytes (no cache: a query string the edge has never seen), or None if absent."""
    try:
        req = urllib.request.Request("%s/%s?t=%d" % (PUBLIC, key, time.time()), headers={"User-Agent": "polyorama-publish"})
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.read()
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()
