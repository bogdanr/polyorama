#!/usr/bin/env python3
"""Polyorama web UI tests (one-app plan). Stdlib only, headless Chromium over DevTools (the
Planner's runner). Starts `poly serve` in-process, in front of a pretend projector (mockunit.py),
and opens every page of the shell on a desktop and a phone: no exception, no console error, and
the page draws something.

  run.py                 every route, desktop + phone; exit 1 on any failure
  run.py --shots DIR     also screenshots of every route
  run.py --only a/b      just one route (debugging), prints the console
"""
import importlib.machinery, importlib.util, os, socket, subprocess, sys, tempfile, threading, shutil, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import mockunit  # noqa: E402


def _load(name, path):
    loader = importlib.machinery.SourceFileLoader(name, path)
    m = importlib.util.module_from_spec(importlib.util.spec_from_loader(name, loader))
    loader.exec_module(m)
    return m


planner_run = _load('planner_run', os.path.join(HERE, '..', 'planner', 'run.py'))  # Cdp, free_port

POLY = os.path.abspath(os.path.join(HERE, '..', '..', '..', '..', 'tools', 'poly'))

ROUTES = ['now/remote', 'now/walls', 'play/scenes', 'play/music', 'play/light', 'play/journey',
          'library/moods', 'library/art', 'library/photos',
          'room/plan', 'room/easy', 'room/advanced', 'room/sensors', 'room/sound',
          'system/status', 'system/units', 'system/settings', 'system/security', 'system/developer']
# Browser noise that is not the page's fault (the pretend unit has no images, no WebGL on some hosts).
IGNORE = ('favicon', 'Failed to load resource', 'WebGL', 'GPU stall', 'GroupMarkerNotSet', 'net::ERR_', 'no projector')


def load_poly():
    return _load('poly', POLY)


POLY_MOD = None


def serve_ui(proxy):
    """poly serve's handler on a free port; proxy=None is the offline dev server. Dev.proxy can be
    changed afterwards (a projector switched on / off)."""
    global POLY_MOD
    poly = POLY_MOD = load_poly()
    import socketserver
    poly.Dev.proxy = proxy
    port = planner_run.free_port()
    srv = socketserver.ThreadingTCPServer(('127.0.0.1', port), lambda *x, **k: poly.Dev(*x, directory=poly.WEB, **k))
    srv.daemon_threads = True
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return f'http://127.0.0.1:{port}'


def browser():
    exe = os.environ.get('CHROMIUM') or shutil.which('chromium') or shutil.which('chromium-browser')
    prof = tempfile.mkdtemp(prefix='polyweb-')
    port = planner_run.free_port()
    p = subprocess.Popen([exe, '--headless=new', f'--remote-debugging-port={port}', f'--user-data-dir={prof}', '--no-first-run',
                          '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--window-size=1280,800', 'about:blank'],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    c = planner_run.Cdp(port)
    for d in ('Runtime.enable', 'Log.enable', 'Page.enable'):
        c.call(d)
    return p, c, prof


def problems(log):
    return [l for l in log if (l.startswith('EXCEPTION') or l.startswith('console.error') or l.startswith('log.error'))
            and not any(s in l for s in IGNORE)]


def visit(c, base, route, w, h, mobile, wait=2.5):
    c.log = []
    c.open(f'{base}/#/{route}', w, h, mobile)
    c.wait_for("document.querySelector('.shell') && !document.querySelector('.main > .muted:only-child')", 10)
    c.pump(wait)
    info = c.eval("""(() => { const m = document.querySelector('.main'); return m ? {
        text: m.innerText.trim().length, frames: m.querySelectorAll('iframe').length, hash: location.hash,
        nav: document.querySelectorAll('.nav .tab').length } : null })()""")
    return info, problems(c.log)


def frame_eval(c, expr):
    """Evaluate in the first iframe of the page (the Planner / the Studio)."""
    return c.eval(f"(() => {{ const w = document.querySelector('iframe')?.contentWindow; return w ? w.eval({expr!r}) : null }})()")


ROOM_DOC = ("({format: 'polyorama.room3d', version: 2, name: 'Test room', room: {height: 250, corners: "
            "[{x:0,y:0},{x:500,y:0},{x:500,y:400},{x:0,y:400}]}, projectors: [], sensors: []})")


def flow_tests(c, unit_port):
    """Plan sync with a projector, then offline: boot, drafts, back online, apply."""
    fails = 0

    def check(name, ok, info=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + f' flow    {name}' + (f'  — {info}' if info else ''))
        fails += not ok

    base = serve_ui(f'http://127.0.0.1:{unit_port}')
    mockunit.Unit.posts.clear()
    mockunit.Unit.state.pop('/api/room/plan', None)
    c.open(f'{base}/#/room/plan', 1280, 800)
    ready = c.wait_for("(() => { const w = document.querySelector('iframe')?.contentWindow; return !!(w && w.__plannerReady) })()", 30)
    check('planner frame ready', bool(ready))
    frame_eval(c, f"window.__planner.commit({ROOM_DOC})")
    saved = None
    for _ in range(20):
        c.pump(0.5)
        if any(p == '/api/room/plan' for p, _ in mockunit.Unit.posts):
            saved = True
            break
    check('plan edit saved on the projector', bool(saved), str([p for p, _ in mockunit.Unit.posts][-3:]))
    chip = frame_eval(c, "document.querySelector('.syncchip')?.className || ''")
    check('sync chip says saved', 'saved' in (chip or ''), chip)
    stored = (mockunit.Unit.state.get('/api/room/plan') or {}).get('doc') or {}
    check('stored doc is the Planner room', stored.get('format') == 'polyorama.room3d' and stored.get('name') == 'Test room', str(stored)[:80])
    # A trip to Easy and back keeps the same Planner (no reload); ?tab= opens a panel in it.
    frame_eval(c, "window.__kept = 1")
    c.eval("location.hash = '#/room/easy'"); c.pump(1)
    easy = c.eval("!!document.querySelector('.roomboard') && document.querySelector('.plannerwrap').hidden")
    check('Easy shows the quick layout, the plan frame waits hidden', bool(easy))
    c.eval("location.hash = '#/room/plan?tab=results'"); c.pump(1.5)
    kept = frame_eval(c, "window.__kept === 1 && document.querySelector('.tabs .on')?.textContent")
    check('back on the plan: same frame, Results panel open', bool(kept) and 'Results' in str(kept), str(kept))
    # Focus: the navigation goes away, the editor gets the room.
    c.eval("document.querySelector('.focusbtn').click()"); c.pump(0.5)
    foc = c.eval("document.querySelector('.shell').classList.contains('focus') && getComputedStyle(document.querySelector('.nav')).display === 'none'")
    check('focus hides the navigation', bool(foc))
    c.eval("document.querySelector('.focusbtn').click()"); c.pump(0.3)
    # The Planner's side panel folds away (wide screens).
    w0 = frame_eval(c, "document.querySelector('.views').getBoundingClientRect().width")
    frame_eval(c, "document.querySelector('.paneltoggle').click()"); c.pump(0.5)
    w1 = frame_eval(c, "document.querySelector('.views').getBoundingClientRect().width")
    check('folding the Planner panel widens the views', (w1 or 0) > (w0 or 0) + 200, f'{w0} -> {w1}')
    frame_eval(c, "document.querySelector('.paneltoggle').click()")
    # Library › Moods opens on the library even with a draft in this browser.
    c.eval("location.hash = '#/library/moods'")
    lib = c.wait_for("(() => { const d = document.querySelector('iframe')?.contentDocument; return !!(d && d.querySelector('.start')) })()", 20)
    check('Moods opens on the library', bool(lib))

    # ---- the projectors go off ----
    POLY_MOD.Dev.proxy = None
    c.open(f'{base}/#/now/remote', 1280, 800)
    off = c.wait_for("document.querySelector('.live.off') && document.querySelector('.needsunit') && true", 15)
    check('offline: shell boots from the cache, says offline', bool(off))
    rooms = c.eval("document.querySelector('.topbar .roomname')?.textContent || ''")
    check('offline: last known room name', rooms == 'Living room', rooms)
    c.eval("location.hash = '#/now/walls'")
    note = c.wait_for("document.querySelector('.needsunit')?.innerText", 5)
    check('offline: a live page says it needs a projector', bool(note), (note or '')[:60])
    c.eval("location.hash = '#/play/light'")
    lit = c.wait_for("(() => { const cv = document.querySelector('.lightpreview canvas'); return !!(cv && cv.width && document.querySelector('.planhint')) })()", 10)
    check('offline: Light shows the preview and says it is one', bool(lit))
    c.pump(1)
    shot = c.eval("(() => { const cv = document.querySelector('.lightpreview canvas'); const x = document.createElement('canvas'); x.width = 64; x.height = 36;"
                  " const k = x.getContext('2d'); k.drawImage(cv, 0, 0, 64, 36); const d = k.getImageData(0, 0, 64, 36).data; let s = 0;"
                  " for (let i = 0; i < d.length; i += 4) s += d[i] + d[i + 1] + d[i + 2]; return s })()")
    check('offline: the preview draws light', (shot or 0) > 0, str(shot))
    c.eval("location.hash = '#/play/music'")
    mus = c.wait_for("document.querySelectorAll('.mviz .mv').length", 10)
    check('offline: Music lists the starter visuals', bool(mus), str(mus))
    if mus:
        c.eval("[...document.querySelectorAll('.main .btn')].find(b => b.getAttribute('aria-pressed') !== null).click()")
        c.pump(0.3)
        c.eval("(() => { const s = document.querySelector('.mviz select'); s.value = s.value === 'dark' ? 'calm' : 'dark'; s.dispatchEvent(new Event('change', { bubbles: true })) })()")
        c.pump(0.5)
        mood_draft = c.eval("JSON.parse(localStorage.getItem('polyorama.drafts') || '[]').some(d => d.label === 'mood')")
        check('offline: moving a visual to another mood is a draft', bool(mood_draft))
    c.eval("location.hash = '#/library/art'")
    arts = c.wait_for("document.querySelectorAll('.main .artcover, .main .card .title').length >= 5 && document.querySelectorAll('.main .card .title').length", 10)
    check('offline: built-in art collections from the dev server', bool(arts), str(arts))
    still = c.eval("!!document.querySelector('.live.off')")
    check('offline: built-in answers keep the app offline', bool(still))
    c.eval("location.hash = '#/room/plan'")
    ready = c.wait_for("(() => { const w = document.querySelector('iframe')?.contentWindow; return !!(w && w.__plannerReady) })()", 30)
    name = frame_eval(c, "window.__planner?.doc().name")
    check('offline: the plan opens from this browser', name == 'Test room', str(name))
    frame_eval(c, "window.__planner.commit({...window.__planner.doc(), name: 'Drafted offline'})")
    chip = None
    for _ in range(12):
        c.pump(0.5)
        chip = frame_eval(c, "document.querySelector('.syncchip')?.className || ''")
        if 'draft' in (chip or ''):
            break
    check('offline: plan edit is a draft', 'draft' in (chip or ''), chip)
    r = c.eval("import('/app/core/api.js').then(m => m.post('/api/presets', { presets: [{ id: 'p9', name: 'Offline preset', steps: [] }] }))")
    check('offline: presets save as a draft', bool(r and r.get('draft')), str(r))
    r = c.eval("import('/app/core/api.js').then(m => m.post('/api/power?state=off').then(() => 'sent', e => e.offline ? 'refused' : e.message))")
    check('offline: power needs a projector', r == 'refused', str(r))

    # ---- a projector answers again ----
    mockunit.Unit.posts.clear()
    POLY_MOD.Dev.proxy = f'http://127.0.0.1:{unit_port}'
    c.eval("location.hash = '#/now/walls'")
    bar = c.wait_for("document.querySelector('.pending') && document.querySelector('.pending').innerText", 25)
    check('online again: pending changes listed', bool(bar) and any(n in (bar or '') for n in ('2 ', '3 ')), (bar or '').replace('\n', ' ')[:120])
    c.eval("[...document.querySelectorAll('.pending button')].find(b => b.classList.contains('primary')).click()")
    for _ in range(20):
        c.pump(0.5)
        paths = [p for p, _ in mockunit.Unit.posts]
        if '/api/presets' in paths and '/api/room/plan' in paths:
            break
    paths = [p for p, _ in mockunit.Unit.posts]
    check('apply all: plan and presets sent', '/api/presets' in paths and '/api/room/plan' in paths, str(paths))
    name = ((mockunit.Unit.state.get('/api/room/plan') or {}).get('doc') or {}).get('name')
    check('apply all: the projector has the offline plan', name == 'Drafted offline', str(name))
    gone = c.wait_for("!document.querySelector('.pending')", 5)
    check('apply all: nothing pending', bool(gone))

    # Room › Sound: quick USB setup on a unit, save, walk the speakers.
    mockunit.Unit.posts.clear()
    mockunit.Unit.state.pop('/api/audio/room', None)
    c.eval("location.hash = '#/room/sound'")
    c.wait_for("document.querySelectorAll('.spk').length === 6", 10)
    c.eval("[...document.querySelectorAll('button')].find(b => b.innerText.includes('USB card on Left')).click()"); c.pump(0.5)
    c.eval("[...document.querySelectorAll('button')].find(b => b.innerText.trim() === 'Save').click()")
    c.wait_for("(() => { const b = [...document.querySelectorAll('button')].find(b => b.innerText.includes('Walk the speakers')); return b && !b.disabled })()", 10)
    setup = (mockunit.Unit.state.get('/api/audio/room') or {}).get('setup') or {}
    feeds = [(x.get('feed') or {}).get('unit') for x in setup.get('speakers', [])]
    check('sound: USB quick setup saved', feeds == ['u1'] * 6 and all((x.get('feed') or {}).get('out') == 'usb' for x in setup['speakers']), str(feeds))
    c.eval("[...document.querySelectorAll('button')].find(b => b.innerText.includes('Walk the speakers')).click()"); c.pump(1)
    tests = [b for p, b in mockunit.Unit.posts if p == '/api/audio/test']
    check('sound: speaker walk sent', tests and tests[-1].get('ch') == 'all', str(tests))
    return fails


def main():
    args = sys.argv[1:]
    shots = args[args.index('--shots') + 1] if '--shots' in args else None
    only = args[args.index('--only') + 1] if '--only' in args else None
    unit_port = planner_run.free_port()
    mockunit.start(unit_port)
    base = serve_ui(f'http://127.0.0.1:{unit_port}')
    proc, c, prof = browser()
    fails = 0
    try:
        if shots:
            os.makedirs(shots, exist_ok=True)
        routes = [only] if only else ROUTES
        for (w, h, mobile, tag) in ((1280, 800, False, 'desktop'), (390, 844, True, 'phone')):
            for r in routes:
                info, bad = visit(c, base, r, w, h, mobile)
                ok = info and (info['text'] > 0 or info['frames'] > 0) and info['nav'] == 5 and not bad
                print(('ok  ' if ok else 'FAIL') + f' {tag:7} {r:18} {info}')
                for b in bad:
                    print('     ' + b)
                if only:
                    for l in c.log:
                        print('   · ' + l)
                if shots:
                    c.shot(os.path.join(shots, f'{tag}-{r.replace("/", "-")}.png'))
                fails += not ok
        if not only:
            fails += flow_tests(c, unit_port)
        # Old addresses land on their new pages.
        for old, new in (('#room', '#/room/easy'), ('#/room/check', '#/room/plan?tab=results'), ('#members', '#/system/units'), ('#kinect', '#/room/sensors'), ('', '#/now/remote')):
            c.open(f'{base}/{old}', 1280, 800)
            got = c.wait_for(f"location.hash === '{new}' && location.hash", 8)
            print(('ok  ' if got else 'FAIL') + f' legacy  {old or "(none)":18} -> {got}')
            fails += not got
    finally:
        proc.kill()
        shutil.rmtree(prof, ignore_errors=True)
    print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
    sys.exit(1 if fails else 0)


if __name__ == '__main__':
    main()
