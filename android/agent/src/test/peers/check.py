#!/usr/bin/env python3
"""Who calls which wall API, and does the wall still answer it? Reads the sources, runs nothing, takes a second.

  check.py            every /api/... a caller names must be a route of the agent, with the same method;
                      where the agent calls another wall, every parameter name and every fixed word it
                      sends must be something that route's code reads. Exit 1 on any failure.
  check.py -v         also lists what could not be judged (built at run time) and what was skipped
  check.py --routes   prints the route table it found

Why (2026-12-06): wall-to-wall calls are strings built by hand at ~35 places. VD1 sent `do=darken` to a
route that takes `do=dark|hold|wake`, every wall answered 400 and nothing went dark until the owner
noticed. This is the net for that kind of slip: a route renamed or removed, a method that no longer
fits, a parameter renamed on one side, a word the other side does not know.

Callers read: the agent (Kotlin), the phone app, the web UI, the Home Assistant integration, tools/poly.
What it cannot see: values put together at run time, and what a route does with them.
Stdlib only.
"""
import os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ANDROID = os.path.abspath(os.path.join(HERE, '..', '..', '..', '..'))
AGENT = os.path.join(ANDROID, 'agent', 'src', 'main', 'java')
METHODS = ('GET', 'POST', 'PUT', 'DELETE')
DYN = '\x00'

# Other servers' APIs that also start with /api/ (not ours): file suffix -> why.
FOREIGN = {
    'photos/ImmichClient.kt': 'Immich',
    'kinect/FrigateBridge.kt': 'Frigate',
    'windows/WindowsFrigate.kt': 'Frigate (camera windows: its config and stills)',
}
# Single calls to other servers: (file suffix, path) -> whose API.
OUTSIDE = {
    ('web/studio/agent.js', '/api/chat'): "the assistant's own server (Ollama's chat API)",
}
# Parameters the cluster's fan-out reads before any route does (ApiServer: `q["target"] ?: "all"`).
FAN_OUT = {'target'}
# Calls kept on purpose although today's route ignores what they send: (file suffix, path) -> why.
KEPT = {
    ('kinect/PongGame.kt', '/api/kinect/pong'): "tells walls on an older build that the shared court is over; today's route ignores it",
}
# Paths that are not routes on purpose: prefix -> why.
NOT_ROUTES = {
    '/api/v1/': "the vendor remote's API on :8899",
}


# What the phone app asks for and a paired phone is refused, known and waiting for the owner's word; anything else fails.
PHONE_REFUSED = {
    '/api/kinect/frame.jpg', '/api/camera/frame.jpg', # the cameras' live pictures
    '/api/apps/sync', '/api/apps/wanted', '/api/games/paint/paintings', '/api/games/paint/paintings/delete',
    '/api/midi/live', '/api/midi/log', '/api/midi/state', '/api/muse/lab/files', '/api/muse/lab/start', '/api/music/step',
    '/api/sampler', '/api/sampler/kit', '/api/sampler/take',
}
# Asked without the token (pairing), or a prefix the policy judges by its rest.
PHONE_OPEN = {'/api/pair/start', '/api/pair/finish', '/api/art/img', '/api/u'}


def phone_refused():
    """Calls of the phone app that PhonePolicy does not list: the wall answers 403 (2026-12-28: "Calibrate" did nothing)."""
    policy = read(os.path.join(ANDROID, 'core/src/main/kotlin/io/github/bogdanr/polyorama/core/api/PhonePolicy.kt'))
    listed = set(re.findall(r'"(/api/[^"]+)"', policy)) | PHONE_REFUSED | PHONE_OPEN
    for f in files(os.path.join(ANDROID, 'remote', 'src', 'main', 'java'), ('.kt',)):
        for n, line in enumerate(read(f).splitlines(), 1):
            if line.strip().startswith(('*', '//', '/*')):
                continue
            for p in re.findall(r'/api/[a-z0-9_/.-]+', line):
                if p.rstrip('/') not in listed:
                    yield '%s:%d' % (os.path.basename(f), n), p, 'PhonePolicy does not list it: a paired phone gets 403'


def read(path):
    with open(path, encoding='utf-8', errors='replace') as f:
        return f.read()


def files(root, exts, skip=()):
    for d, dirs, names in os.walk(root):
        dirs[:] = [x for x in dirs if x not in skip]
        for n in names:
            if n.endswith(exts):
                yield os.path.join(d, n)


# ---- routes: what the agent answers ----------------------------------------------------------------

ROUTE = re.compile(r'\bp(?:ath)? == "(/api/[^"$]*)"')
PREFIX = re.compile(r'\bp(?:ath)?\.startsWith\("(/api/[^"$]*)"\)')
METHOD = re.compile(r'\bm(?:ethod)? == "(%s)"' % '|'.join(METHODS))
FUN = re.compile(r'(?m)^[ \t]*(?:(?:private|internal|override|suspend|inline|public)\s+)*fun\s+(?:[\w.<>?, ]+\.)?(\w+)\s*\(')


def fun_bodies(src):
    """name -> text of every function of that name (signature to the next function)."""
    out, ms = {}, list(FUN.finditer(src))
    for i, m in enumerate(ms):
        end = ms[i + 1].start() if i + 1 < len(ms) else len(src)
        out.setdefault(m.group(1), []).append(src[m.start():end])
    return out


class Route:
    def __init__(self, path, methods, file, line, scope, prefix=False):
        self.path, self.methods, self.file, self.line, self.scope, self.prefix = path, methods, file, line, scope, prefix


REST = re.compile(r'\bval (\w+) = p(?:ath)?\.removePrefix\("(/api/[^"$]+)"\)')


def routes():
    out, srcs = [], {}
    for f in files(AGENT, ('.kt',)):
        srcs[os.path.relpath(f, AGENT).split('polyorama/agent/')[-1]] = read(f)
    # Methods by name over the whole agent, for a branch that hands the call to another class
    # (svc.instrument.handlePreview(m, q)); only names few classes share, or the net catches nothing.
    everywhere = {}
    for rel, src in srcs.items():
        for name, bodies in fun_bodies(src).items():
            everywhere.setdefault(name, []).append((rel, bodies))
    for rel, src in srcs.items():
        # A sub-router: `val rest = p.removePrefix("/api/art").trim('/')`, then `m == "POST" && rest == "preview"`.
        for m in REST.finditer(src):
            var, base = m.group(1), m.group(2).rstrip('/')
            for i, l in enumerate(src.split('\n')):
                for r in re.finditer(r'\b%s == "([^"$]*)"' % var, l):
                    ms = set(METHOD.findall(l[:r.start()])) or set(METHODS)
                    out.append(Route(base + ('/' + r.group(1) if r.group(1) else ''), ms, rel, i + 1, src))
    for rel, src in srcs.items():
        lines, funs = src.split('\n'), None
        starts = [i for i, l in enumerate(lines) if ROUTE.search(l) or PREFIX.search(l)]
        for n, i in enumerate(starts):
            l = lines[i]
            # The branch: this line to the next route line (at most 60 lines), plus the functions it calls here.
            end = min(starts[n + 1] if n + 1 < len(starts) else len(lines), i + 60)
            branch = '\n'.join(lines[i:max(end, i + 1)])
            if funs is None:
                funs = fun_bodies(src)
            scope, seen, todo = branch, set(), [branch]
            for _ in range(3):                       # the handler, what it calls, and one more level
                nxt = []
                for text in todo:
                    for name in set(re.findall(r'\b(\w+)\s*\(', text)):
                        if name in funs and name not in seen:
                            seen.add(name); nxt += funs[name]
                    for name in set(re.findall(r'\.(\w+)\s*\(', text)):
                        homes = [x for x in everywhere.get(name, []) if x[0] != rel]
                        if name not in seen and name not in funs and 0 < len(homes) <= 2:
                            seen.add(name)
                            for home, bodies in homes:
                                nxt += bodies
                                inner = fun_bodies(srcs[home])
                                for b in bodies:                      # and what it calls in its own class
                                    for n2 in set(re.findall(r'\b(\w+)\s*\(', b)):
                                        nxt += inner.get(n2, []) if n2 != name else []
                scope += '\n' + '\n'.join(nxt); todo = nxt
            for m in ROUTE.finditer(l):
                ms = set(METHOD.findall(l[:m.start()])) or set(METHODS)
                out.append(Route(m.group(1), ms, rel, i + 1, scope))
            for m in PREFIX.finditer(l):
                out.append(Route(m.group(1), set(METHODS), rel, i + 1, scope, prefix=True))
        # A prefix kept in a constant (PROXY_PREFIX = "/api/u/": the relay to another wall).
        for m in re.finditer(r'const val \w+ = "(/api/[^"$]*/)"', src):
            out.append(Route(m.group(1), set(METHODS), rel, src.count('\n', 0, m.start()) + 1, src, prefix=True))
    return out


# ---- callers: every "/api/..." string that is not a route's own test --------------------------------

def literal(src, i, quote):
    """The string that starts at src[i] (after its quote): text with run-time parts as DYN, and its end."""
    out, n = [], len(src)
    while i < n:
        c = src[i]
        if c == '\\':
            out.append(src[i + 1:i + 2]); i += 2; continue
        if c == quote:
            return ''.join(out), i
        if c == '\n' and quote != '`':
            return ''.join(out), i
        if c == '$' and src[i + 1:i + 2] == '{':
            depth, i = 1, i + 2
            while i < n and depth:
                depth += (src[i] == '{') - (src[i] == '}'); i += 1
            out.append(DYN); continue
        if c == '$' and quote == '"' and re.match(r'[A-Za-z_]', src[i + 1:i + 2] or ' '):
            i += 1
            while i < n and re.match(r'\w', src[i]):
                i += 1
            out.append(DYN); continue
        out.append(c); i += 1
    return ''.join(out), i


class Call:
    def __init__(self, file, line, method, path, params, peer, raw):
        self.file, self.line, self.method, self.path, self.params, self.peer, self.raw = file, line, method, path, params, peer, raw


def calls(root, exts, kind, base, skip=()):
    out, quotes = [], {'kt': '"', 'py': '\'"', 'js': '\'"`'}[kind]
    for f in files(root, exts, skip):
        src, rel = read(f), os.path.relpath(f, base)
        if any(rel.endswith(k) for k in FOREIGN):
            continue
        for m in re.finditer('[%s]/api/' % re.escape(quotes), src):
            before = src[max(0, m.start() - 90):m.start()]
            if kind == 'kt' and re.search(r'(==|startsWith\(|removePrefix\(|endsWith\(|removeSuffix\(|substringAfter\(|in setOf\([^)]*)\s*$', before.split('\n')[-1]):
                continue                                             # a route's own test, not a call
            text, end = literal(src, m.start() + 1, src[m.start()])
            line = src.count('\n', 0, m.start()) + 1
            mm = re.search(r'"(%s)"\s*,\s*$' % '|'.join(METHODS), before) if kind == 'kt' else None
            method = mm.group(1) if mm else None
            # Placeholders are run-time parts too: f"{unit}", '<unit_id>', '...'.
            text = re.sub(r'\{[^{}]*\}|<[^<>]*>|\.\.\.|…|%s', DYN, text)
            path, _, query = text.partition('?')
            if path == '/api/':
                continue                                              # a test for "is this an API path", not a call
            if path.endswith('/'):
                path += DYN                                           # the rest is joined on at run time
            if '?' not in text and re.match(r'\s*\+\s*[^"\'`\s]', src[end + 1:end + 12]):
                path += DYN                                           # '/api/games/' + id
            # "…?file=" + enc(x) + "&mood=" + y : the pieces that follow on the same statement
            tail = src[end + 1:end + 400].split('\n')[0] if kind == 'kt' else ''
            for more in re.findall(r'\+\s*"([&?][^"]*)"', tail):
                query += literal(more + '"', 0, '"')[0].lstrip('?')
            params = []
            for kv in filter(None, query.split('&')):
                k, eq, v = kv.partition('=')
                if DYN in k or not re.fullmatch(r'[\w.-]+', k):
                    continue
                params.append((k, None if (DYN in v or not eq or v == '') else v))
            peer = kind == 'kt' and 'agent/src/main' in f
            out.append(Call(rel, line, method, path, params, peer, text.replace(DYN, '…')))
    return out


# ---- the check --------------------------------------------------------------------------------------

def match(call, table):
    """Routes that can answer this path; None when the path is built at run time before its first segment."""
    path = call.path
    exact = [r for r in table if not r.prefix and r.path == path]
    if exact:
        return exact
    if DYN in path:
        head = path.split(DYN)[0]
        if head.count('/') < 2:
            return None
        hit = [r for r in table if r.path.startswith(head) or (r.prefix and head.startswith(r.path))]
        return hit
    under = [r for r in table if r.prefix and (path.startswith(r.path) or path == r.path.rstrip('/'))]
    if not under:
        return []
    # A path spelled in full, under a prefix whose routes are spelled too, must be one of them. (A path with
    # an id in it is built at run time and was matched above.)
    longest = max(under, key=lambda r: len(r.path))
    spelled = [r for r in table if not r.prefix and r.path.startswith(longest.path.rstrip('/') + '/')]
    return [] if spelled else under


def main():
    args = sys.argv[1:]
    verbose = '-v' in args
    table = routes()
    if '--routes' in args:
        for r in sorted(table, key=lambda r: r.path):
            print('%-7s %-44s %s:%d' % ('prefix' if r.prefix else '/'.join(sorted(r.methods)) if len(r.methods) < 4 else 'any', r.path, r.file, r.line))
        return 0
    repo = os.path.dirname(ANDROID)
    found = calls(AGENT, ('.kt',), 'kt', AGENT)
    found += calls(os.path.join(ANDROID, 'remote', 'src', 'main'), ('.kt',), 'kt', ANDROID)
    found += calls(os.path.join(ANDROID, 'agent', 'src', 'main', 'assets', 'web'), ('.js', '.html'), 'js', ANDROID, skip=('vendor',))
    found += calls(os.path.join(repo, 'custom_components'), ('.py',), 'py', repo)
    found += calls(os.path.join(ANDROID, 'tools'), ('.py', 'poly'), 'py', ANDROID, skip=('__pycache__',))
    fails, unjudged, checked, words = [], [], 0, 0
    for c in found:
        where = '%s:%d' % (c.file.split('polyorama/agent/')[-1], c.line)
        show = '%s %s' % (c.method or '', c.raw)
        why = next((w for p, w in NOT_ROUTES.items() if c.path.startswith(p)), None) \
            or next((w for (f, p), w in OUTSIDE.items() if c.file.endswith(f) and c.path == p), None)
        if why:
            unjudged.append((where, show, why)); continue
        hit = match(c, table)
        if hit is None:
            unjudged.append((where, show, 'the path is built at run time')); continue
        if not hit:
            fails.append((where, show, 'no route %s in the agent' % c.path.replace(DYN, '…'))); continue
        checked += 1
        if any(c.file.endswith(f) and c.path == p for f, p in KEPT):
            unjudged.append((where, show, KEPT[next(k for k in KEPT if c.file.endswith(k[0]) and c.path == k[1])])); continue
        if c.method and not any(c.method in r.methods for r in hit):
            fails.append((where, show, 'the route takes %s, not %s (%s:%d)' % ('/'.join(sorted(set().union(*[r.methods for r in hit]))), c.method, hit[0].file, hit[0].line)))
            continue
        if not c.peer:
            continue
        ok = [r for r in hit if not c.method or c.method in r.methods]
        scope = '\n'.join(r.scope for r in ok)
        if all(r.prefix for r in ok):
            # Handled in another class (svc.x.handle): every file that spells a route below this prefix.
            scope += '\n'.join(r.scope for r in table if not r.prefix and any(r.path.startswith(o.path) for o in ok))
        for k, v in c.params:
            if k in FAN_OUT:
                continue
            words += 1
            if '"%s"' % k not in scope:
                fails.append((where, show, 'sends %s=, which %s (%s:%d) never reads' % (k, c.path.replace(DYN, '…'), ok[0].file, ok[0].line)))
            elif v is not None and not re.fullmatch(r'-?\d+(\.\d+)?', v) and '"%s"' % v not in scope:
                fails.append((where, show, 'sends %s=%s, a word %s (%s:%d) does not know' % (k, v, c.path.replace(DYN, '…'), ok[0].file, ok[0].line)))
    fails += phone_refused()
    for where, show, why in fails:
        print('FAIL %-34s %s\n     %s' % (where, show.strip(), why))
    if verbose:
        for where, show, why in unjudged:
            print('skip %-34s %s (%s)' % (where, show.strip(), why))
    print('%s: %d routes; %d calls checked (%d parameter words on wall-to-wall calls), %d not judged%s' % (
        'FAILED (%d)' % len(fails) if fails else 'all passed', len(table), checked, words, len(unjudged), '' if verbose else ' (-v lists them)'))
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(main())
