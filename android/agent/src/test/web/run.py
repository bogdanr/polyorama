#!/usr/bin/env python3
"""Polyorama web UI tests (one-app plan). Stdlib only, headless Chromium over DevTools (the
Planner's runner). Starts `poly serve` in-process, in front of a pretend projector (mockunit.py),
and opens every page of the shell on a desktop and a phone: no exception, no console error, and
the page draws something.

  run.py                 every route, desktop + phone; exit 1 on any failure
  run.py --shots DIR     also screenshots of every route
  run.py --only a/b      just one route (debugging), prints the console
  run.py --apps-flows    just the Library > Apps flows
  run.py --midilive-flows  just Pad Live on the web (Connections, a MIDI device)
  run.py --help-flows      just the How to play pages (lessons, the pad's cheat sheets, Start on the wall)
  run.py --jobs 4          the whole suite in parts, 4 at a time, each in its own browser (minutes instead of 7)
  run.py --part a,b        some parts: desktop, phone, flow, workspace, apps, connections, midilive, help, media,
                           setup, legacy
"""
import importlib.machinery, json, urllib.parse, importlib.util, os, socket, subprocess, sys, tempfile, threading, shutil, time, re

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

ROUTES = ['home/overview', 'library/browse', 'library/scenes', 'library/music', 'library/instruments', 'library/video', 'library/art', 'library/photos', 'library/stories', 'library/games', 'library/learn', 'library/sport', 'library/light', 'library/shows', 'library/apps', 'library/help',
          'room/overview', 'room/layout', 'room/plan', 'room/devices', 'room/calibrate', 'room/monitor', 'room/advanced', 'room/sensors', 'room/sound', 'room/members', 'room/projectors',
          'studio/workspace', 'studio/organize', 'remote/control', 'settings/preferences', 'settings/connections', 'settings/security', 'settings/developer']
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
    p = subprocess.Popen([exe, '--headless=new', *(['--no-sandbox'] if os.geteuid() == 0 else []), f'--remote-debugging-port={port}', f'--user-data-dir={prof}', '--no-first-run',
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
    return c.eval(f"(() => {{ const w = document.querySelector('.plannerwrap:not([hidden]) iframe')?.contentWindow; return w ? w.eval({expr!r}) : null }})()")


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
    ready = c.wait_for("(() => { const w = document.querySelector('.plannerwrap:not([hidden]) iframe')?.contentWindow; return !!(w && w.__plannerReady) })()", 30)
    check('planner frame ready', bool(ready))
    frame_eval(c, f"window.__planner.commit({ROOM_DOC})")
    saved = None
    for _ in range(20):
        c.pump(0.5)
        if any(p == '/api/room/plan' for p, _ in mockunit.Unit.posts):
            saved = True
            break
    check('plan edit saved on the projector', bool(saved), str([p for p, _ in mockunit.Unit.posts][-3:]))
    for _ in range(20):     # the POST is seen before its answer is back in the page: the chip still says "saving" then
        chip = frame_eval(c, "document.querySelector('.syncchip')?.className || ''")
        if 'saved' in (chip or ''):
            break
        c.pump(0.25)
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
    # The nested Planner uses a stacked panel below 761px; exercise its wide layout.
    c.call('Emulation.setDeviceMetricsOverride', {'width':1800,'height':1000,'deviceScaleFactor':1,'mobile':False}); c.pump(.5)
    # The embedded Planner starts with its panel folded (planner.js panelOff = EMBED): open it first, then fold.
    if frame_eval(c, "document.querySelector('.app').classList.contains('nopanel')"):
        frame_eval(c, "document.querySelector('.paneltoggle').click()"); c.pump(0.5)
    w0 = frame_eval(c, "document.querySelector('.views').getBoundingClientRect().width")
    frame_eval(c, "document.querySelector('.paneltoggle').click()"); c.pump(0.5)
    w1 = frame_eval(c, "document.querySelector('.views').getBoundingClientRect().width")
    check('folding the Planner panel widens the views', (w1 or 0) > (w0 or 0) + 200, f'{w0} -> {w1}')
    frame_eval(c, "document.querySelector('.paneltoggle').click()")
    c.call('Emulation.setDeviceMetricsOverride', {'width':1280,'height':800,'deviceScaleFactor':1,'mobile':False})
    # Library › Moods opens on the library even with a draft in this browser.
    c.eval("location.hash = '#/library/moods'")
    lib = c.wait_for("(() => { const d = document.querySelector('.plannerwrap:not([hidden]) iframe')?.contentDocument; return !!(d && d.querySelector('.start')) })()", 20)
    check('Moods opens on the library', bool(lib))

    # ---- the projectors go off ----
    POLY_MOD.Dev.proxy = None
    c.open(f'{base}/#/now/remote', 1280, 800)
    off = c.wait_for("document.querySelector('.live.off') && document.querySelector('.needsunit') && true", 15)
    check('offline: shell boots from the cache, says offline', bool(off))
    rooms = c.eval("document.querySelector('.topbar .roomname select')?.selectedOptions[0]?.textContent || ''")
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
    ready = c.wait_for("(() => { const w = document.querySelector('.plannerwrap:not([hidden]) iframe')?.contentWindow; return !!(w && w.__plannerReady) })()", 30)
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

    # Room › Sound (plan room-sound-v2, RS1): the room picture, five steps, every change sent at once.
    def sound_setup():
        return (mockunit.Unit.state.get('/api/audio/room') or {}).get('setup') or {}
    def sound_posts(path):
        return [b for p, b in mockunit.Unit.posts if p.endswith(path)]
    def click_text(text, scope='.snd'):
        return c.eval("(() => { const b = [...document.querySelectorAll(%s)].find(b => b.innerText.includes(%s) && !b.disabled); if (b) b.click(); return !!b })()" % (json.dumps(scope + ' button'), json.dumps(text)))
    mockunit.Unit.posts.clear()
    mockunit.Unit.state.pop('/api/audio/room', None)
    c.eval("location.hash = '#/room/sound'")
    c.wait_for("document.querySelectorAll('.sndroom .sndsp').length === 6", 10)
    check('sound: a new room opens on Connect', c.eval("document.querySelector('.sndsteps button.on')?.dataset.step") == 'connect')
    check('sound: no Save button, no speaker switches', c.eval("![...document.querySelectorAll('.snd button')].some(b => b.innerText.trim() === 'Save') && !document.querySelector('.snd .sndroom .switch')"))
    check('sound: the USB card is offered where it is', click_text('USB sound card on Left'))
    c.wait_for("document.querySelector('.sndsteps button[data-step=connect].done')", 5)
    setup = sound_setup()
    feeds = [(x.get('feed') or {}).get('unit') for x in setup.get('speakers', [])]
    check('sound: choosing the card is saved at once', feeds == ['u1'] * 6 and all((x.get('feed') or {}).get('out') == 'usb' for x in setup['speakers']), str(feeds))
    # A layout: no centre, no sub.
    click_text('4.0'); c.pump(0.8)
    on = [x['ch'] for x in sound_setup().get('speakers', []) if x['on']]
    check('sound: a layout says which speakers exist', on == ['FL', 'FR', 'RL', 'RR'], str(on))
    check('sound: Undo takes the layout back', click_text('Undo')); c.pump(0.8)
    on = [x['ch'] for x in sound_setup().get('speakers', []) if x['on']]
    check('sound: all six again after Undo', len(on) == 6, str(on))
    # Match: the outputs play in turn; the speaker tapped gets the output. A connector wired at random:
    # output 1 = centre, 2 = front right, 3 = front left, 4 = sub, 5 and 6 silent, 7 and 8 the rears.
    click_text('Next'); c.pump(0.3)
    mockunit.Unit.posts.clear()
    check('sound: Match starts', click_text('Start')); c.pump(0.5)
    for ch in ('C', 'FR', 'FL', 'LFE', None, None, 'RL', 'RR'):
        if ch: c.eval("document.querySelector('.sndroom .sndsp[data-ch=%s]').click()" % ch)
        else: click_text('I hear nothing')
        c.pump(0.4)
    # A speaker is lit only while it sounds: note it when it happens, a busy host looks too late.
    c.eval("window.__lit = !!document.querySelector('.sndsp.live'); new MutationObserver(() => { if (document.querySelector('.sndsp.live')) window.__lit = true }).observe(document.body, {subtree: true, childList: true, attributes: true, attributeFilter: ['class']}); true")
    c.pump(1.2)
    probes = [b for b in sound_posts('/api/audio/probe') if 'index' in b]
    check('sound: every output was played, straight on the card', [str(b['index']) for b in probes] == [str(i) for i in range(8)] and all(b['out'] == 'usb' for b in probes), str(probes))
    got = {x['ch']: (x.get('feed') or {}).get('index') for x in sound_setup().get('speakers', [])}
    check('sound: each speaker has the output it was heard on', got == {'FL': 2, 'FR': 1, 'C': 0, 'LFE': 3, 'RL': 6, 'RR': 7}, str(got))
    check('sound: the picture shows the outputs', c.eval("document.querySelector('.sndsp[data-ch=RL] .dot').innerText.trim()") == '7')
    tests = sound_posts('/api/audio/test')
    check('sound: after Match every speaker says its name', bool(tests) and tests[-1].get('ch') == 'all' and tests[-1].get('signal') == 'voice', str(tests))
    lit = c.wait_for("window.__lit === true", 5)
    check('sound: the speaker that sounds is lit', bool(lit))
    c.wait_for("!document.querySelector('.sndsp.live')", 8)
    # A tap on a speaker: its own name.
    mockunit.Unit.posts.clear()
    c.eval("document.querySelector('.sndroom .sndsp[data-ch=FR]').click()"); c.pump(0.5)
    tests = sound_posts('/api/audio/test')
    check('sound: a tap on a speaker makes it say its name', bool(tests) and tests[-1].get('ch') == 'FR' and tests[-1].get('signal') == 'voice', str(tests))
    # Balance: compare with the reference, a level under the finger is sent without a Save.
    c.eval("document.querySelector('.sndsteps button[data-step=balance]').click()"); c.pump(0.3)
    mockunit.Unit.posts.clear()
    c.eval("[...document.querySelectorAll('.sndrow')].find(r => r.innerText.includes('Centre')).querySelector('button').click()"); c.pump(0.4)
    tests = sound_posts('/api/audio/test')
    check('sound: Compare plays the reference and the speaker in turn', bool(tests) and tests[-1].get('ch') == 'C' and tests[-1].get('vs') == 'FL', str(tests))
    c.eval("[...document.querySelectorAll('.sndrow')].find(r => r.innerText.includes('Centre')).querySelector('.stepper button[aria-label=\"+\"]').click()"); c.pump(0.8)
    trim = {x['ch']: x['trim'] for x in sound_setup().get('speakers', [])}
    check('sound: a level step is saved at once', trim.get('C') == 0.5 and trim.get('FL') == 0, str(trim))
    # Bass and Listen keep what the old page could do.
    c.eval("document.querySelector('.sndsteps button[data-step=bass]').click()"); c.pump(0.3)
    click_text('80 Hz'); c.pump(0.8)
    check('sound: the crossover is one tap', sound_setup().get('crossover') == 80, str(sound_setup().get('crossover')))
    # The sub's bad notes: a sweep, a tap where it booms, and that note is cut from then on.
    mockunit.Unit.posts.clear()
    mockunit.Unit.post_paths.clear()
    check('sound: the sub can be swept', click_text('Sweep the subwoofer')); c.pump(0.6)
    sweeps = sound_posts('/api/audio/test')
    # Every sound call names the projector that drives the speakers (owner 2026-12-19: a sweep went to the
    # projector chosen in the top bar, which ran an older build and refused it).
    paths = [p for p in mockunit.Unit.post_paths if p.endswith('/api/audio/test')]
    check('sound: tests are sent to the projector with the speakers', bool(paths) and all(p == '/api/u/u1/api/audio/test' for p in paths), str(paths[-3:]))
    check('sound: the sweep goes straight to the sub, past the crossover', bool(sweeps) and sweeps[-1].get('signal') == 'sweep' and sweeps[-1].get('ch') == 'LFE' and str(sweeps[-1].get('raw')) == '1', str(sweeps))
    hz = c.wait_for("(document.querySelector('.sndhz')?.innerText.match(/(\\d+) Hz/) || [])[1]", 5)
    check('sound: the page shows where the sweep is', bool(hz) and 20 <= int(hz) <= 160, str(hz))
    c.pump(1.2); click_text('It booms here'); c.pump(0.8)
    cuts = sound_setup().get('sub_cuts') or []
    check('sound: a tap during the sweep cuts that note on the sub', len(cuts) == 1 and 20 <= cuts[0]['hz'] <= 160 and cuts[0]['db'] == -6, str(cuts))
    # Whatever sounds can be stopped where it was started (owner 2026-12-19).
    check('sound: the sweep still runs after a mark, with Stop beside it', c.eval("!!document.querySelector('.sndpanel .sndtool .sndstop') && !!document.querySelector('.sndhz')"))
    mockunit.Unit.posts.clear()
    c.eval("document.querySelector('.sndpanel .sndtool .sndstop').click()"); c.pump(0.5)
    offs = [b for b in sound_posts('/api/audio/test') if b.get('ch') == 'off']
    check('sound: Stop in the tool ends the sweep', bool(offs) and c.eval("!document.querySelector('.sndhz') && !document.querySelector('.sndpanel .sndstop')"), str(sound_posts('/api/audio/test')))
    check('sound: the handover can be played', click_text('Hear the handover')); c.pump(0.5)
    check('sound: its button is Stop while it plays', c.eval("document.querySelectorAll('.sndpanel .sndstop').length") == 1)
    c.eval("document.querySelector('.sndpanel .sndstop').click()"); c.pump(0.4)
    click_text('30 Hz'); c.pump(0.8)
    check('sound: the lowest note is one tap', sound_setup().get('sub_low') == 30, str(sound_setup().get('sub_low')))
    # The picture: the sub on the left, front and rear in one column each side (owner 2026-12-19).
    xs = c.eval("JSON.stringify(Object.fromEntries([...document.querySelectorAll('.sndroom .sndsp')].map(b => [b.dataset.ch, Math.round(parseFloat(b.style.left))])))")
    xs = json.loads(xs)
    check('sound: front and rear stand in line, the sub on the left', xs['FL'] == xs['RL'] and xs['FR'] == xs['RR'] and xs['LFE'] < 50 < xs['FR'], str(xs))
    c.eval("document.querySelector('.sndsteps button[data-step=listen]').click()"); c.pump(0.3)
    mockunit.Unit.posts.clear()
    click_text('Thunder'); c.pump(0.4)
    fxs = sound_posts('/api/audio/fx')
    check('sound: an effect plays from a wall', bool(fxs) and fxs[-1].get('sound') == 'thunder' and fxs[-1].get('wall') == 'front', str(fxs))
    mockunit.Unit.posts.clear()
    click_text('Film sound, 5.1'); c.pump(0.4)
    films = sound_posts('/api/audio/test')
    check('sound: a film check is played as an app would, on the projector with the speakers', bool(films) and films[-1].get('signal') == 'film' and films[-1].get('layout') == '5.1', str(films))
    check('sound: the page says films play through the speakers', c.eval("document.querySelector('.sndpanel [data-receiver]')?.dataset.receiver") == 'on' and 'every other app' in c.eval("document.querySelector('.sndpanel [data-receiver]').textContent"))
    if os.environ.get("SOUND_SHOT_DIR"):
        c.eval("document.querySelector('.sndsteps button[data-step=bass]').click()"); c.pump(0.4)
        c.shot(os.path.join(os.environ["SOUND_SHOT_DIR"], "sound.png"))
    return fails


def workspace_tests(c, base, shots=None):
    """User-visible regressions: navigation is inert; commands are explicit and scoped."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' UX      ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    c.open(base + '/#/library/browse', 1280, 800)
    c.wait_for("document.querySelectorAll('.contentcard').length >= 5", 10)
    mockunit.Unit.posts.clear()
    c.eval("document.querySelector('.contentopen').click()")
    check('details open without playing', bool(c.wait_for("!!document.querySelector('[role=dialog] .detailsettings select')", 5)) and not mockunit.Unit.posts)
    check('detail URL is shareable', 'item=ghosts' in c.eval('location.hash'))
    check('focus enters the dialog', c.wait_for("document.querySelector('[role=dialog]')?.contains(document.activeElement)", 3))
    c.eval("const choice=document.querySelector('.detailsettings select'); choice.value='bold'; choice.dispatchEvent(new Event('change',{bubbles:true}))")
    check('customization is staged until explicitly applied', not mockunit.Unit.posts)
    c.eval("document.querySelector('.applyitem').click()"); c.pump(0.4)
    check('Apply targets the expected running scene', any('/api/scene?' in path and 'if_scene=ghosts' in path and 'look=bold' in path for path, _, _ in mockunit.Unit.requests))
    c.call('Input.dispatchKeyEvent', {'type': 'keyDown', 'key': 'Escape', 'code': 'Escape'})
    check('Escape closes details', c.wait_for("!document.querySelector('[role=dialog]')", 5))
    c.eval("document.querySelector('.contentcard .playitem').click()")
    c.pump(0.5)
    check('explicit Play sends a catalog command', any(p == '/api/catalog/start' for p, _ in mockunit.Unit.posts))
    c.eval("const f = document.querySelector('.searchfield input'); f.value = 'Cemetery'; f.dispatchEvent(new Event('input', {bubbles:true}))")
    check('search narrows content', c.wait_for("document.querySelectorAll('.contentcard').length === 1 && document.querySelector('.contentcard').innerText.includes('Cemetery')", 5))
    c.eval("location.hash = '#/room/overview'"); c.pump(0.6)
    c.eval("location.hash = '#/library/browse'")
    check('search survives navigation', c.wait_for("document.querySelector('.searchfield input')?.value === 'Cemetery'", 5))
    c.eval("document.querySelector('.searchfield input').value = 'Family'; document.querySelector('.searchfield input').dispatchEvent(new Event('input', {bubbles:true}))")
    check('search also finds photo collections', c.wait_for("[...document.querySelectorAll('.contentcard')].some(e => e.innerText.includes('Family'))", 8))
    c.eval("document.querySelector('.searchfield input').value = ''; document.querySelector('.searchfield input').dispatchEvent(new Event('input', {bubbles:true}))")

    c.open(base + '/#/library/music', 390, 844, True)
    c.wait_for("document.querySelectorAll('.mv').length === 2", 10)
    mockunit.Unit.posts.clear()
    c.eval("[...document.querySelectorAll('.filterchip')].find(b => b.innerText === 'Calm').click()")
    c.pump(0.4)
    check('music filtering never starts playback', len(c.eval("[...document.querySelectorAll('.mv')].map(e => e.innerText)")) == 1 and not mockunit.Unit.posts)
    c.eval("document.querySelector('.favorite').click()"); c.pump(0.4)
    check('favorite is a separate accessible command', any(p == '/api/music/fav' for p, _ in mockunit.Unit.posts) and not any(p == '/api/music/play' for p, _ in mockunit.Unit.posts))

    c.open(base + '/#/library/photos', 390, 844, True)
    check('populated photo collection renders', c.wait_for("document.querySelector('.face img')?.complete && document.querySelector('.face img')?.naturalWidth > 0", 10))
    check('server setup is outside photo browsing', c.eval("!document.querySelector('input[type=password]') && !!document.querySelector('a[href=\"#/settings/connections?service=photos\"]')"))
    authenticated = c.eval("import('/app/core/api.js').then(async a => { a.setSession('test-session'); const p = await import('/app/library/photos.js'); const u = p.faceUrl('person-test'); a.setSession(''); return new URL(u, location.origin).searchParams.get('token') === 'test-session' })")
    check('face URL reads the current session', authenticated)

    c.eval("""Promise.all([import('/vendor/preact-htm.js'), import('/app/room/sensors.js'), import('/app/core/api.js')]).then(([v,s,a]) => {
      a.setSession('camera-test'); const host=document.createElement('div'); host.id='camera-test'; document.body.append(host);
      v.render(v.h(s.KinectView,{unit:'u1',kind:'depth',fps:1}),host);
    })""")
    check('authenticated camera preview renders', c.wait_for("document.querySelector('#camera-test img')?.naturalWidth > 0", 8))
    check('camera preview uses the current session', any('/api/kinect/frame.jpg' in path and auth == 'Bearer camera-test' for path, auth in mockunit.Unit.reads))
    c.eval("Promise.all([import('/vendor/preact-htm.js'),import('/app/core/api.js')]).then(([v,a]) => { const host=document.getElementById('camera-test'); v.render(null,host); host.remove(); a.setSession('') })")

    c.open(base + '/#/library/art', 1280, 800)
    c.wait_for("!!document.querySelector('.main>.row .primary')", 8)
    c.eval("document.querySelector('.main>.row .primary').click()")
    c.wait_for("!!document.querySelector('.artedit input[maxlength=\"60\"]')", 8)
    mockunit.Unit.posts.clear()
    c.eval("const name=document.querySelector('.artedit input[maxlength=\"60\"]'); name.value='Unfinished collection'; name.dispatchEvent(new Event('input',{bubbles:true}))")
    c.pump(0.8)
    check('editing art does not preview on projectors automatically', not any('/api/art/preview' in path for path, _ in mockunit.Unit.posts))
    c.eval("location.hash='#/library/browse'"); c.pump(0.5); c.eval("location.hash='#/library/art'")
    c.wait_for("!!document.querySelector('.main>.row .primary')", 8)
    c.eval("document.querySelector('.main>.row .primary').click()")
    check('unfinished content work survives navigation', c.wait_for("document.querySelector('.artedit input[maxlength=\"60\"]')?.value === 'Unfinished collection'", 8))

    # Light painting PK7: the paintings one by one; Delete goes to the wall that keeps it.
    c.eval("location.hash='#/library/browse'"); c.pump(0.5); c.eval("location.hash='#/library/art'")
    # PG: on the card itself, which comes first; deleted ones come back from there; their pictures show in the editor.
    check('the paintings show on their card with their date', c.wait_for("document.querySelectorAll('.artcard')[0]?.querySelectorAll('.paintcell').length === 2 && document.querySelector('.paintcell').textContent.includes('2026-12-12 21:08')", 8))
    check('only the light paintings card has them', c.eval("document.querySelectorAll('.artcard .paintings').length") == 1)
    check('their pictures load', c.wait_for("[...document.querySelectorAll('.paintcell img')].every(i => i.naturalWidth > 0)", 8))
    mockunit.Unit.requests.clear()
    c.eval("window.confirm = () => true; document.querySelector('.paintcell .danger').click()")
    c.pump(1.0)
    check('delete goes to the wall that keeps the painting', any(path.startswith('/api/u/u2/api/games/paint/paintings/delete?') and 'paint-20261212-210854.png' in path for path, _, _ in mockunit.Unit.requests))
    check('a deleted painting waits under the others', c.wait_for("document.querySelectorAll('.paintings>.paintgrid .paintcell').length === 1 && document.querySelectorAll('.painttrash .paintcell').length === 1", 8))
    c.eval("document.querySelector('.painttrash').open = true; document.querySelector('.painttrash button').click()")
    check('and can be restored', c.wait_for("document.querySelectorAll('.paintings>.paintgrid .paintcell').length === 2 && !document.querySelector('.painttrash')", 8))
    check('restore goes to the wall that keeps the painting', any(path.startswith('/api/u/u2/api/games/paint/paintings/restore?') and 'paint-20261212-210854.png' in path for path, _, _ in mockunit.Unit.requests))
    c.eval("[...document.querySelectorAll('.artcard')[0].querySelectorAll('button')].find(b => b.textContent.trim() === 'Edit').click()")
    check('the editor shows the paintings', c.wait_for("document.querySelectorAll('.artthumb').length === 2 && [...document.querySelectorAll('.artthumb')].every(i => i.getAttribute('src').startsWith('/api/u/u2/'))", 8))
    check('and leaves deleting them to the card', c.eval("!document.querySelector('.artitem .danger') && !document.querySelector('.artsearch')"))

    c.open(base + '/#/room/projectors', 1280, 800)
    c.wait_for("!!document.querySelector('.setupmain>details.mediasettings')",8)
    check('projector hardware is disclosed progressively',c.eval("!document.querySelector('.setupmain>details.mediasettings').open"))
    c.eval("document.querySelector('.setupmain>details.mediasettings').open=true")
    check('projector settings send apps to the one Apps page', c.wait_for("!!document.querySelector('.setupmain a[href=\"#/library/apps\"]')", 8))
    PS = "document.querySelector('.setupmain>details.projsettings')"
    check('projector settings: named, with the projector, one disclosure', c.eval(f"{PS}.querySelector('summary .pstitle').textContent==='Projector settings' && {PS}.querySelector('.psunit').textContent.includes('Left') && {PS}.querySelectorAll('details').length===0"))
    check('projector settings: alignment first, plain groups, no counts', c.eval(f"{PS}.querySelector('.psgroup h3')?.textContent==='Alignment' && [...{PS}.querySelectorAll('.psgroup h3')].map(h=>h.textContent).join('|')==='Alignment|Power|Picture|Apps|Heat limits' && !{PS}.querySelector('.settingsgroup,.card.set')"))
    check('projector settings: Custom is a state, not a choice, sliders take the projector colour', c.eval(f"![...{PS}.querySelectorAll('.pspic .seg button')].some(b=>b.textContent==='Custom') && {PS}.querySelector('.pspic .pslabel small')?.textContent.startsWith('Custom') && getComputedStyle({PS}.querySelector('.pq input[type=range]')).accentColor !== getComputedStyle(document.body).color"))
    check('projector settings: heat scope is a switch row', c.eval(f"{PS}.querySelector('.psalarm [role=switch]')?.getAttribute('aria-checked')==='true' && !{PS}.querySelector('.scope')"))
    mockunit.Unit.posts.clear(); c.eval(f"{PS}.querySelector('.psalarm [role=switch]').click()"); c.pump(.6)
    check('projector settings: switching off gives this wall its own limits', any(p == '/api/settings' and any(k.startswith('override.alarm_') for k in (body or {})) for p, body in mockunit.Unit.posts))
    check('projector settings: no all-caps text', c.eval(f"[...{PS}.querySelectorAll('*')].every(e=>getComputedStyle(e).textTransform!=='uppercase')"))
    for width in (1280, 390):
        c.open(base + '/#/room/projectors', width, 844, width < 500)
        c.wait_for(f"!!{PS}", 8); c.eval(f"{PS}.open=true"); c.wait_for(f"!!{PS}.querySelector('.psgroup')", 6); c.pump(.6)
        check(f'{width}px projector settings fit the viewport', c.eval('document.documentElement.scrollWidth <= innerWidth'))
        if shots: c.eval(f"{PS}.scrollIntoView()"); c.pump(.2); c.shot(os.path.join(shots, f'{width}-projector-settings.png'))

    c.open(base + '/#/room/advanced', 1280, 800)
    c.wait_for("document.querySelectorAll('.advpanel .pt').length===4", 8)
    mockunit.Unit.posts.clear(); c.pump(.5)
    check('opening alignment starts no live changes, corners first, no banner', not mockunit.Unit.posts and c.eval("!document.querySelector('.tuningbanner') && document.querySelector('.adv .seg button').classList.contains('on')"))
    # The corner stops at the panel's edge; past it takes a pull of its own.
    drag = lambda dx, dy: c.eval(f"""(()=>{{const e=document.querySelector('.advpanel .pt'),r=e.getBoundingClientRect(),w=document.querySelector('.advpanel').getBoundingClientRect().width/1.24
      const x=r.x+r.width/2,y=r.y+r.height/2,f=(t,X,Y)=>e.dispatchEvent(new PointerEvent(t,{{bubbles:true,pointerId:1,clientX:X,clientY:Y}}))
      e.setPointerCapture=()=>{{}}; f('pointerdown',x,y); window.__up=()=>f('pointerup',x+{dx}*w,y+{dy}*w); requestAnimationFrame(()=>f('pointermove',x+{dx}*w,y+{dy}*w))}})()""")
    corner = lambda: [b for p, b in mockunit.Unit.posts if p.startswith('/api/room') and b and b.get('op') == 'corner']
    def dragged(dx, dy):
        n = len(corner()); drag(dx, dy); c.pump(.4); c.eval("window.__up()"); c.pump(.6)
        return corner()[-1] if len(corner()) > n else None
    a = dragged(.1, .05)
    check('a drag moves the corner by the pointer\'s travel', a and abs(float(a['x'])-.1) < .01 and abs(float(a['y'])-.05*16/9) < .02, a)
    a = dragged(-.12, 0)
    check('the edge of the light holds the corner', a and float(a['x']) == 0, a)
    a = dragged(-.09, 0)
    check('a further pull goes past it', a and -.06 < float(a['x']) < -.02, a)
    check('the grid came on with the first change', any(p.startswith('/api/room/setup') and str((b or {}).get('align')) == '1' for p, b in mockunit.Unit.posts))
    c.eval("[...document.querySelectorAll('.advfoot button')].find(b=>b.textContent==='Undo').click()"); c.pump(.6)
    check('Undo takes back one drag', abs(mockunit.Unit.state['/api/room']['advanced']['calibs'][0]['pins'][0]['pts'][0][0]) < 1e-6)
    c.eval("[...document.querySelectorAll('.advfoot button')].find(b=>b.textContent==='Back to how it was').click()"); c.pump(.6)
    check('Back to how it was takes back all of them', not mockunit.Unit.state['/api/room'].get('advanced', {}).get('calibs'))
    mockunit.Unit.state.pop('/api/room', None)

    scope = c.eval("""import('/app/core/api.js').then(a => {
        a.setApiContext({room:'other',unit:'u2'});
        const read = a.contextPath('/api/catalog');
        const run = a.contextPath('/api/presets/run?id=demo','POST');
        a.setApiContext({room:'other',unit:'',unavailable:true});
        let refused=false; try { a.contextPath('/api/catalog/start?id=sun','POST') } catch (_) { refused=true }
        a.setApiContext({room:'main',unit:''});
        return {read,run,refused};
    })""")
    check('selected-room reads use its member', scope['read'] == '/api/u/u2/api/catalog', scope)
    check('presets cannot default to the whole home', 'target=room%3Aother' in scope['run'])
    check('an unavailable room never falls back', scope['refused'])
    check('mobile page has no horizontal overflow', c.eval('document.documentElement.scrollWidth <= innerWidth'))

    c.open(base + '/#/studio/workspace', 1280, 800)
    c.wait_for("!!document.querySelector('.studioframe')?.contentDocument?.querySelector('.start')", 15)
    c.eval("document.querySelector('.studioframe').contentWindow.__workspaceSentinel = 42; location.hash = '#/library/browse'")
    c.pump(0.6); c.eval("location.hash = '#/studio/workspace'"); c.pump(0.6)
    check('Studio survives navigation', c.eval("document.querySelector('.studioframe')?.contentWindow.__workspaceSentinel === 42"))
    # The Studio is not loaded again by what the shell learns later (p1, 2026-12-05: it started over 20 s after
    # the page opened, in the middle of a mood being made): its address is its room's, known before it is shown...
    src = c.eval("document.querySelector('.studioframe').getAttribute('src')")
    check('the Studio opens once the shell knows its room', 'room=main' in src and 'home=c-test' in src and 'unavailable=0' in src, src)
    # ...and another projector answering for the room is told to it, not a new address.
    c.eval("document.querySelector('.studioframe').contentWindow.postMessage({ polyorama: 'context', unit: 'u2', unavailable: false }, location.origin)")
    c.pump(0.3)
    n0 = len(mockunit.Unit.reads)
    c.eval("document.querySelector('.studioframe').contentWindow.fetch('/api/room').then(() => 1).catch(() => 0)")
    c.pump(0.6)
    via = [r[0] for r in mockunit.Unit.reads[n0:] if '/api/room' in r[0]]
    check('told of another projector, its calls go through it, and it was not loaded again', any(p.startswith('/api/u/u2/api/room') for p in via)
          and c.eval("document.querySelector('.studioframe').contentWindow.__workspaceSentinel === 42 && document.querySelector('.studioframe').getAttribute('src')") == src, via)
    c.eval("document.querySelector('.studioframe').contentWindow.postMessage({ polyorama: 'context', unit: '', unavailable: false }, location.origin)")
    c.pump(0.2)
    key = frame_eval(c, "import('/app/core/frame-context.js').then(m => m.plannerStorageKey('doc'))")
    check('editor storage uses home and room identity', bool(key and key.startswith('polyorama.planner.doc.') and 'c-test' in key and 'main' in key), key)
    isolated = c.eval("""import('/app/core/offline.js').then(m => {
      const ids = ['main','other'].map(r => encodeURIComponent(JSON.stringify(['c-test',r])));
      for (const id of ids) { localStorage.setItem('polyorama.planner.doc.'+id, JSON.stringify({name:id})); localStorage.setItem('polyorama.planner.dirty.'+id,'1') }
      const rooms = m.drafts().filter(d => d.label === 'plan').map(d => d.room);
      for (const id of ids) { localStorage.removeItem('polyorama.planner.doc.'+id); localStorage.removeItem('polyorama.planner.dirty.'+id) }
      return rooms;
    })""")
    check('offline room drafts remain independently addressable', 'main' in isolated and 'other' in isolated, isolated)

    c.open(base + '/#/library/browse', 360, 740, True)
    c.wait_for("document.querySelectorAll('.contentcard').length >= 5", 8)
    check('360 px layout has no horizontal overflow', c.eval('document.documentElement.scrollWidth <= innerWidth'))
    check('mobile exposes four workspaces and More', c.eval("[...document.querySelectorAll('.nav .tab')].filter(e => e.getClientRects().length).length === 5"))

    original_walls = mockunit.FIX['/api/cluster']['walls']
    original_rooms = mockunit.FIX['/api/rooms']
    try:
        mockunit.FIX['/api/cluster']['walls'] = original_walls + [{'unit_id': 'u3', 'name': 'Study', 'wall': 0, 'online': True, 'room': 'other'}]
        mockunit.FIX['/api/rooms'] = {**original_rooms, 'rooms': original_rooms['rooms'] + [{'id': 'other', 'name': 'Study', 'units': ['u3'], 'projectors': 1, 'online': 1}]}
        c.open(base + '/#/library/browse', 1280, 800)
        c.wait_for("document.querySelector('.roomname select')?.options.length === 2", 8)
        mockunit.Unit.reads.clear()
        c.eval("const rooms=document.querySelector('.roomname select'); rooms.value='other'; rooms.dispatchEvent(new Event('change',{bubbles:true}))")
        c.pump(1)
        check('room picker reads through a member of that room', any('/api/u/u3/api/catalog' in path for path, _ in mockunit.Unit.reads))
        c.eval("sessionStorage.removeItem('polyorama.room'); sessionStorage.removeItem('polyorama.unit')")
    finally:
        mockunit.FIX['/api/cluster']['walls'] = original_walls
        mockunit.FIX['/api/rooms'] = original_rooms
    return fails


def apps_tests(c, base, shots=None):
    """Library > Apps (owner 2026-12-03): one click opens an app on the projector chosen in the top bar;
    the apps every projector has and a projector's own are told apart, added and removed in one place."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' APPS    ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted(path, **params):
        for full, _, _ in mockunit.Unit.requests:
            got = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(full).query).items()}
            if full.split('?')[0].endswith(path) and all(got.get(k) == v for k, v in params.items()): return full
        return None

    names = lambda sel: c.eval(f"[...document.querySelectorAll('{sel} .appname')].map(e => e.textContent)")
    click_text = lambda sel, text: c.eval(f"[...document.querySelectorAll('{sel}')].find(e => e.textContent.includes('{text}')).click()")
    mockunit.Unit.apps = mockunit.fresh_apps(); mockunit.Unit.requests.clear()
    c.open(base + '/#/library/apps', 1280, 800)
    c.wait_for("document.querySelectorAll('.apptile:not(.skeleton)').length >= 3", 10)
    check('shared apps first, then this projector\'s own', names('.appsection.shared') == ['Player', 'Plex'] and names('.appsection.mine') == ['Browser'], (names('.appsection.shared'), names('.appsection.mine')))
    check('real icons are loaded from the projector', c.wait_for("document.querySelector('.apptile .appic')?.naturalWidth > 0", 8))
    check('no search, filters, destination picker or details dialog', c.eval("!document.querySelector('.searchfield,.filterchips,.projectortarget,[role=dialog]')"))
    check('the projector is chosen in the top bar', c.eval("document.querySelectorAll('.topbar .toppill:not(.addpill)').length === 2 && document.querySelector('.topbar .toppill.on').textContent.includes('Left')"))
    check('a shared app that is not installed yet says why', c.eval("document.querySelector('.apptile.pending .appnote')?.textContent === 'Installs when nothing plays'"))
    if shots: c.shot(os.path.join(shots, 'desktop-apps.png'))

    c.eval("document.querySelector('.apptile:not(.pending) .appopen').click()")
    check('one click opens the app on that projector', c.wait_for("document.querySelector('.apptile.open .appname')?.textContent === 'Player'", 5) and bool(posted('/api/apps/launch', package='example.player')))
    c.eval("document.querySelector('.appclose').click()")
    check('the open app can be closed', c.wait_for("!document.querySelector('.apptile.open')", 5) and bool(posted('/api/apps/close')))

    # Only on this projector -> on every projector, and back off the list.
    c.eval("document.querySelector('.appsection.mine .appmore').click()")
    c.wait_for("!!document.querySelector('[role=dialog] .seg')", 5)
    if shots: c.shot(os.path.join(shots, 'desktop-apps-manage.png'))
    click_text('[role=dialog] .seg button', 'Every projector')
    check('an own app goes on every projector in two clicks', c.wait_for("[...document.querySelectorAll('.appsection.shared .appname')].some(e => e.textContent === 'Browser')", 5) and bool(posted('/api/apps/wanted', package='example.browser'))
          and bool(posted('/api/u/u2/api/apps/sync', now='1')), names('.appsection.shared'))
    c.eval("document.querySelector('[role=dialog] .removeapp').click()")
    check('Remove takes it off the list', c.wait_for("![...document.querySelectorAll('.appname')].some(e => e.textContent === 'Browser')", 5) and bool(posted('/api/apps/wanted', package='example.browser', on='0')) and bool(posted('/api/launcher', app_remove='example.browser')))

    # Add app: one sheet, every projector first.
    mockunit.Unit.requests.clear()
    c.eval("document.querySelector('.addapp').click()")
    c.wait_for("document.querySelectorAll('[role=dialog] .elsewhere .approw').length === 1", 6)
    check('the add sheet offers suggestions, this projector\'s apps and the others\'', c.eval("[...document.querySelectorAll('[role=dialog] h3')].map(e => e.textContent).join('|')") == 'Suggested|On this projector|On other projectors'
          and c.eval("[...document.querySelectorAll('[role=dialog] .approw .nm')].map(e => e.textContent).join('|')") == 'YouTube|Browser|Files|Films|Cartoons')
    if shots: c.shot(os.path.join(shots, 'desktop-apps-add.png'))
    click_text('[role=dialog] .approw', 'YouTube')
    check('a suggestion is added to every projector with one tap and stays ticked', c.wait_for("document.querySelector('[role=dialog] .suggested .approw.on')?.disabled === true", 5) and bool(posted('/api/apps/wanted', package='com.google.android.youtube.tv')))
    click_text('[role=dialog] .approw', 'Cartoons')
    c.wait_for("document.querySelectorAll('[role=dialog] .approw.on').length === 2", 5)
    click_text('[role=dialog] .seg button', 'Only Left')
    check('for one projector the sheet lists only what it has', c.wait_for("[...document.querySelectorAll('[role=dialog] h3')].map(e => e.textContent).join('|') === 'On this projector'", 5))
    click_text('[role=dialog] .approw', 'Files')
    check('an app is added to this projector alone', c.wait_for("document.querySelectorAll('[role=dialog] .approw.on').length === 1", 5) and bool(posted('/api/launcher', app_add='example.files')))
    c.call('Input.dispatchKeyEvent', {'type': 'keyDown', 'key': 'Escape', 'code': 'Escape'})
    c.wait_for("!document.querySelector('[role=dialog]')", 5)
    check('the page shows what was added', names('.appsection.shared') == ['Cartoons', 'Player', 'Plex', 'YouTube'] and names('.appsection.mine') == ['Files'], (names('.appsection.shared'), names('.appsection.mine')))

    # The other projector, from the top bar.
    c.eval("[...document.querySelectorAll('.topbar .toppill')].find(e => e.textContent.includes('Right')).click()")
    check('the top bar changes the projector', c.wait_for("document.querySelector('.sub')?.textContent.includes('Right') && !!document.querySelector('.appsection.shared .apptile') && !document.querySelector('.appsection.mine')", 6) and names('.appsection.shared') == ['Cartoons', 'Player', 'Plex', 'YouTube'])
    c.eval("document.querySelector('.apptile:not(.pending) .appopen').click()"); c.pump(.5)
    check('an app opens on the chosen projector', bool(posted('/api/u/u2/api/apps/launch', package='example.cartoons')))
    check('no all-caps text', c.eval("[...document.querySelectorAll('.appspage *')].every(e => getComputedStyle(e).textTransform !== 'uppercase')"))

    c.open(base + '/#/library/apps', 390, 844, True)
    c.wait_for("document.querySelectorAll('.apptile:not(.skeleton)').length >= 3", 10)
    check('390px: fits the viewport, pills in the top bar', c.eval("document.documentElement.scrollWidth <= innerWidth && document.querySelectorAll('.topbar .toppill:not(.addpill)').length === 2"))
    check('390px: touch targets are at least 44px', c.eval("[...document.querySelectorAll('.appmore,.addapp')].every(e => e.getBoundingClientRect().height >= 44)"))
    if shots: c.shot(os.path.join(shots, 'phone-apps.png'))
    c.eval("document.querySelector('.addapp').click()"); c.wait_for("!!document.querySelector('[role=dialog] .approw')", 5); c.pump(.3)
    check('390px: the add sheet fits', c.eval('document.documentElement.scrollWidth <= innerWidth'))
    if shots: c.shot(os.path.join(shots, 'phone-apps-add.png'))
    mockunit.Unit.apps = mockunit.fresh_apps()
    c.eval("sessionStorage.removeItem('polyorama.unit')")
    return fails


def connections_tests(c, base, shots=None):
    """Settings > Connections (owner 2026-12-03): the home's Bluetooth devices are one list, each with its
    projector; a service says whether it is connected without a test; the time zone is not there."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' CONN    ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted(path, **params):
        for full, body, _ in mockunit.Unit.requests:
            got = dict({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(full).query).items()}, **{k: str(v) for k, v in (body or {}).items()})
            if full.split('?')[0].endswith(path) and all(got.get(k) == v for k, v in params.items()): return full
        return None

    texts = lambda sel: c.eval(f"[...document.querySelectorAll('{sel}')].map(e => e.textContent.trim())")
    row = lambda name: f"[...document.querySelectorAll('.connrow')].find(e => e.querySelector('.connname').textContent.startsWith('{name}'))"
    close = lambda: (c.call('Input.dispatchKeyEvent', {'type': 'keyDown', 'key': 'Escape', 'code': 'Escape'}), c.wait_for("!document.querySelector('[role=dialog]')", 5))
    mockunit.Unit.conn = mockunit.fresh_conn(); mockunit.Unit.requests.clear(); mockunit.Unit.reads.clear(); mockunit.Unit.event_streams.clear()
    c.open(base + '/?fresh=1#/settings/connections', 1280, 800)   # a new page, not a hash change
    c.wait_for("document.querySelectorAll('.connrow.device').length === 4", 10)
    # Web load plan WL2: only what the page shows is fetched and streamed.
    reads = [p for p, _ in mockunit.Unit.reads]
    check('load: the closed Projectors group asks nothing', not any(p.startswith('/api/cluster/members') for p in reads))
    check('load: this wall\'s settings fetched once', sum(p.split('?')[0] == '/api/settings' for p in reads) == 1, [p for p in reads if 'settings' in p])
    ev = [p for p in mockunit.Unit.event_streams if 'scope=cluster' in p]
    check('load: the stream takes only what the shell uses (no net, no kinect here)', bool(ev) and 'only=' in ev[-1] and 'net%2C' not in ev[-1] and 'kinect%2C' not in ev[-1] and 'lamp' not in ev[-1], ev[-1:] )
    check('load: no page module of another section', not c.eval("performance.getEntriesByType('resource').some(e => /app\\/(library|play|studio|learn|help)\\//.test(e.name))"))
    check('every device once, connected first', texts('.connrow.device .connname') == ['JBL Flip 6', 'Wireless Controller', 'microKEY Air', 'Muse S'], texts('.connrow.device .connname'))
    check('each device says which projector it is on', texts('.connrow.device .unitchip') == ['2Right', '1Left', '2Right', '1Left'], texts('.connrow.device .unitchip'))
    check('each device says its state in words', texts('.connrow.device .connstate') == ['Connected', 'Connected', "Didn't connect", 'Paired, not connected'], texts('.connrow.device .connstate'))
    check('a service says whether it is connected, with no test', texts('.connrow.service .connstate') == ['Connected', "Can't reach it · 1 of 2 projectors", 'Not set up', 'Not set up'], texts('.connrow.service .connstate'))
    check('a service is named for what it gives, and says where it answers', texts('.connrow.service .connname') == ['PhotosImmich 1.119.0 · 192.168.0.10:2283', 'CamerasFrigate · 192.168.0.18:5000', 'Voicefono', 'AssistantAI'], texts('.connrow.service .connname'))
    check('three groups: devices, services, network', texts('.conngroup > h2') == ['Devices', 'Services', 'Network'], texts('.conngroup > h2'))
    check('Immich is there once, and no time zone', c.eval("document.querySelector('.connpage').textContent.split('Immich').length === 2 && !document.querySelector('.connpage').textContent.includes('Time zone')"))
    check('no projector to choose first, no search', c.eval("!document.querySelector('.connpage .searchfield, .connpage select')"))
    check('a state is a mark and a word, not a colour alone', c.eval("[...document.querySelectorAll('.connrow .connstate')].every(e => e.querySelector('.connmark') && e.textContent.trim().length > 3)"))
    if shots: c.shot(os.path.join(shots, 'desktop-connections.png'))

    # The test is on the row (owner 2026-12-03: "We used to have a button to test audio"), and so is what a keyboard sends.
    check('only a connected speaker or keyboard has a test on its row', c.eval("document.querySelectorAll('.connrow .conntry').length === 1 && !!" + row('JBL') + ".querySelector('.conntry')"))
    c.eval(row('JBL') + ".querySelector('.conntry').click()")
    # The row says "playing" as soon as it is pressed; the call may still be on its way to the projector (seen once in
    # the whole suite, 2026-12-06: the row was live and no call recorded yet). Give the call the same 4 s.
    live = c.wait_for("!!document.querySelector('.connlive')", 4)
    sent = None
    for _ in range(20):
        sent = posted('/api/u/u2/api/bluetooth/test', addr='AA:00:00:00:00:01')
        if sent: break
        c.pump(0.2)
    check('the test plays on the projector the device is on, without opening the sheet', live
          and bool(sent) and c.eval("!document.querySelector('[role=dialog]')"), [r[0] for r in mockunit.Unit.requests if 'bluetooth' in r[0]] or 'no call to the projector within 4 s')
    c.eval("dispatchEvent(new CustomEvent('polyorama-bluetooth', { detail: { unit: 'u2', data: { what: 'key', addr: 'AA:00:00:00:00:01', note: 60 } } }))")
    check('a note the device sends shows on its row', c.wait_for(row('JBL') + ".querySelector('.connlive')?.textContent.trim() === 'C4'", 4), texts('.connlive'))
    c.eval("dispatchEvent(new CustomEvent('polyorama-bluetooth', { detail: { unit: 'u2', data: { what: 'ctl', addr: 'AA:00:00:00:00:01', cc: 7, value: 64 } } }))")
    check('and so does a knob', c.wait_for(row('JBL') + ".querySelector('.connlive')?.textContent.includes('7 · 64')", 4), texts('.connlive'))
    check('the state still reads Connected', c.eval(row('JBL') + ".querySelector('.connstate').textContent.trim() === 'Connected'"))
    if shots: c.shot(os.path.join(shots, 'desktop-connections-test.png'))

    # A device: where it is used, and forgetting it, in its one sheet.
    c.eval(row('JBL') + '.click()')
    c.wait_for("document.querySelectorAll('[role=dialog] .unitchip.pick').length === 2", 5)
    check('the sheet shows where the device is used', c.eval("document.querySelector('[role=dialog] .unitchip.pick.on').textContent") == '2Right')
    if shots: c.shot(os.path.join(shots, 'desktop-connections-device.png'))
    c.eval("[...document.querySelectorAll('[role=dialog] .unitchip.pick')].find(e => e.textContent.includes('Left')).click()")
    check('one tap moves it to another projector', c.wait_for(row('JBL') + ".querySelector('.unitchip').textContent === '1Left'", 5) and bool(posted('/api/bluetooth/use', addr='AA:00:00:00:00:01', unit='u1')))
    c.eval("document.querySelector('[role=dialog] .forgetdevice').click()")
    check('forgetting asks in the sheet', c.wait_for("!!document.querySelector('[role=dialog] .connconfirm .forgetnow')", 5))
    c.eval("document.querySelector('[role=dialog] .forgetnow').click()")
    check('a forgotten device is forgotten on every projector that had it', c.wait_for("document.querySelectorAll('.connrow.device').length === 3 && !document.querySelector('[role=dialog]')", 6)
          and sorted(full for full, _, _ in mockunit.Unit.requests if full.endswith('/api/bluetooth/forget')) == ['/api/bluetooth/forget', '/api/u/u2/api/bluetooth/forget'],
          [full for full, _, _ in mockunit.Unit.requests if 'forget' in full])
    c.eval(row('Wireless') + '.click()')
    c.wait_for("!!document.querySelector('[role=dialog] .connfield')", 5)
    check('a controller belongs to one projector: nothing to move', c.eval("!document.querySelector('[role=dialog] .unitpick') && document.querySelector('[role=dialog] .unitchip').textContent === '1Left'"))
    close()

    # A service: where it fails, asking again, its address and key.
    c.eval(row('Cameras') + '.click()')
    c.wait_for("document.querySelectorAll('[role=dialog] .connunits li').length === 2", 5)
    check('the sheet says which projector cannot reach it, and why', c.eval("document.querySelector('[role=dialog] .connunits').textContent.includes('Connection refused')"))
    if shots: c.shot(os.path.join(shots, 'desktop-connections-service.png'))
    c.eval("document.querySelector('[role=dialog] .testservice').click()")
    check('Test asks every projector and shows the answer', c.wait_for(row('Cameras') + ".querySelector('.connstate').textContent.trim() === 'Connected'", 6) and bool(posted('/api/connections/test', service='cameras')))
    close()

    # fono found on the network by its voice protocol (owner 2026-12-05: "I can't see what IP address it's connected to",
    # "say audio works without the key and if the key works or not for other things").
    dialog = lambda sel: c.eval(f"document.querySelector('[role=dialog] {sel}')?.textContent.trim() ?? null")
    again = lambda: c.eval("dispatchEvent(new Event('polyorama-connections'))")
    mockunit.Unit.conn['wyoming'] = 'refused'; mockunit.Unit.conn['key']['voice'] = True; again()
    check('found over Wyoming: the row says where, connected, and that the key is refused', c.wait_for(row('Voice') + ".querySelector('.connstate').textContent.trim() === 'Connected · key refused'", 6)
          and c.eval(row('Voice') + ".querySelector('.connname').textContent") == 'Voicefono · 192.168.0.20:10300', texts('.connrow.service'))
    c.eval(row('Voice') + '.click()')
    c.wait_for("!!document.querySelector('[role=dialog] .connwhere')", 5)
    check('the sheet says the address, the protocol, and that nobody typed it', dialog('.connwhere') == 'Answers at 192.168.0.20:10300 · Wyoming: speech only · found on the network, no address set', dialog('.connwhere'))
    check('the key has its own word: who refused it', dialog('.connkeysaid.refused') == 'refused by 192.168.0.20:11434', dialog('.connkeysaid'))
    check('and what works without it', (dialog('.connkeynote') or '').startswith('Speech works without a key here'), dialog('.connkeynote'))
    check('the address field stays empty: nothing was set', c.eval("document.querySelector('[role=dialog] .connfield .txt').value === ''"))
    if shots: c.shot(os.path.join(shots, 'desktop-connections-voice-wyoming.png'))
    mockunit.Unit.conn['wyoming'] = 'ok'; again()
    check('a key fono takes says so, and the row is plain Connected', c.wait_for("document.querySelector('[role=dialog] .connkeysaid.ok')?.textContent.trim() === 'accepted by 192.168.0.20:11434'", 6)
          and c.eval(row('Voice') + ".querySelector('.connstate').textContent.trim()") == 'Connected', dialog('.connkeysaid'))
    mockunit.Unit.conn['key']['voice'] = False; again()
    check('no key: speech still connected, nothing said about a key, none to remove', c.wait_for("document.querySelector('[role=dialog] h3 .muted')?.textContent.trim() === 'Not set'", 6)
          and c.eval("!document.querySelector('[role=dialog] .connkeysaid') && !document.querySelector('[role=dialog] .clearkey') && !!document.querySelector('[role=dialog] .connkeynote')"), dialog('h3'))
    close()
    mockunit.Unit.conn['wyoming'] = None; again()
    c.wait_for(row('Voice') + ".querySelector('.connstate').textContent.trim() === 'Not set up'", 6)
    c.eval(row('Voice') + '.click()')
    c.wait_for("!!document.querySelector('[role=dialog] .connfield .txt')", 5); c.pump(.4)   # the field takes its saved value a frame after it appears
    c.eval("(() => { const i = document.querySelector('[role=dialog] .connfield .txt'); i.value = 'http://192.168.0.10:11434'; i.dispatchEvent(new Event('input', { bubbles: true })) })()")
    c.pump(.3); c.eval("document.querySelector('[role=dialog] .connfield .txt').dispatchEvent(new FocusEvent('blur'))")
    check('an address is the room setting of the service', c.wait_for(row('Voice') + ".querySelector('.connstate').textContent.trim() === 'Key missing'", 6) and bool(posted('/api/settings', fono_url='http://192.168.0.10:11434')))
    c.eval("(() => { const i = document.querySelector('[role=dialog] .connkey'); i.value = 'fono-key-0123456789abcdef'; i.dispatchEvent(new Event('input', { bubbles: true })) })()")
    c.wait_for("!document.querySelector('[role=dialog] .savekey').disabled", 3)
    c.eval("document.querySelector('[role=dialog] .savekey').click()")
    check('a key goes to every projector and is asked about at once', c.wait_for(row('Voice') + ".querySelector('.connstate').textContent.trim() === 'Connected'", 6)
          and bool(posted('/api/connections/key', service='voice', key='fono-key-0123456789abcdef')) and bool(posted('/api/connections/test', service='voice')))
    check('the key is never shown', c.eval("document.querySelector('[role=dialog] .connkey').value === '' && !document.querySelector('[role=dialog]').textContent.includes('fono-key')"))
    close()

    # The room's assistant (plan studio-inputs v1, A): chosen once here, fono in one tap when the voice is connected.
    seg = lambda label: f"[...document.querySelectorAll('[role=dialog] .seg button')].find(b => b.textContent.trim() === '{label}')"
    c.eval(row('Assistant') + '.click()')
    check('the assistant has its own sheet: a choice, not an address form', c.wait_for("!!document.querySelector('[role=dialog] .seg')", 5)
          and c.eval("!document.querySelector('[role=dialog] .connkey') && !document.querySelector('[role=dialog] .connfield .txt')"))
    check('fono is offered in one tap, because the voice is connected', c.eval("!!document.querySelector('[role=dialog] .usefonobtn')") and c.eval("!!" + seg('fono')))
    if shots: c.shot(os.path.join(shots, 'desktop-connections-assistant.png'))
    c.eval("document.querySelector('[role=dialog] .usefonobtn').click()")
    check('one tap: fono is the room\'s assistant, connected, no key asked', c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Connected'", 6)
          and bool(posted('/api/settings', assistant='fono')) and c.eval("!document.querySelector('[role=dialog] .connkey') && !document.querySelector('[role=dialog] .usefonobtn')"),
          texts('.connrow.service .connstate'))
    check('the row names the provider', c.eval(row('Assistant') + ".querySelector('.connname').textContent") == 'Assistantfono', c.eval(row('Assistant') + ".querySelector('.connname').textContent"))
    check('the projector says it is ready, and gives no key', mockunit.assistant_json()['ready'] and 'key' not in [k for k in mockunit.assistant_json() if k not in ('key_needed', 'key_set')])
    c.eval(seg('OpenRouter') + '.click()')
    check('another provider asks for its key', c.wait_for("!!document.querySelector('[role=dialog] .connkey')", 6) and c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Key missing'", 6)
          and bool(posted('/api/settings', assistant='openrouter')))
    check('it says the chats are paid and where a key comes from', c.eval("document.querySelector('[role=dialog]').textContent.includes('spending limit') && !!document.querySelector('[role=dialog] a[href*=\"openrouter.ai\"]')"))
    # OpenRouter without a key to copy (plan ai-connect AC8): the button goes to its log-in; a code may be typed when it did not come back.
    check('OpenRouter is one button, with no code field before it was used', c.eval("!!document.querySelector('[role=dialog] .airouterbtn') && !document.querySelector('[role=dialog] .aicode')"))
    if shots: c.shot(os.path.join(shots, 'desktop-connections-openrouter.png'))
    c.eval("document.querySelector('[role=dialog] .airouterbtn').click()")
    check('it asks the projector for a visit and goes there', c.wait_for("location.hash.includes('back=1')", 6) and bool(posted('/api/assistant/login')))
    c.eval("location.hash = '#/settings/connections'"); c.wait_for("!document.querySelector('[role=dialog]')", 4); c.eval("location.hash = '#/settings/connections?service=assistant'")
    check('back without a key: the code can be typed', c.wait_for("!!document.querySelector('[role=dialog] .aicode')", 8))
    typed = lambda v: (c.eval("(() => { const i = document.querySelector('[role=dialog] .aicode'); i.value = '%s'; i.dispatchEvent(new Event('input', { bubbles: true })) })()" % v),
                       c.wait_for("!document.querySelector('[role=dialog] .aicodebtn').disabled", 3), c.eval("document.querySelector('[role=dialog] .aicodebtn').click()"))
    typed('auth_code_wrong')
    check('a code that is refused says so and stays', c.wait_for("document.body.textContent.includes('did not accept the code')", 5) and c.eval("!!document.querySelector('[role=dialog] .aicode')"))
    typed('auth_code_good_1')
    check('a good one connects, and the button goes', c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Connected' && !document.querySelector('[role=dialog] .airouterbtn')", 8))
    c.eval("document.querySelector('[role=dialog] .clearkey').click()") # as before, for the key typed by hand
    c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Key missing' && !document.querySelector('[role=dialog] .testservice').disabled", 8)
    # The log-in left the page, and the headless window its focus: without it a field that is left does not hear so and does not save.
    c.call('Emulation.setFocusEmulationEnabled', {'enabled': True})
    c.open(base + '/#/settings/connections?service=assistant', 1440, 900); c.wait_for("!!document.querySelector('[role=dialog] .connkey')", 8)
    c.eval("(() => { const i = document.querySelector('[role=dialog] .connkey'); i.value = 'sk-or-v1-0123456789abcdef0123'; i.dispatchEvent(new Event('input', { bubbles: true })) })()")
    c.wait_for("!document.querySelector('[role=dialog] .savekey').disabled", 3)
    c.eval("document.querySelector('[role=dialog] .savekey').click()")
    check('its key goes to every projector as the assistant\'s', c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Connected'", 6)
          and bool(posted('/api/connections/key', service='assistant', key='sk-or-v1-0123456789abcdef0123')))
    check('the assistant\'s key is never shown', c.eval("document.querySelector('[role=dialog] .connkey').value === '' && !document.querySelector('[role=dialog]').textContent.includes('sk-or-v1')"))
    # Each provider keeps its own model (owner 2026-12-05: "the model should be specific per provider"), and Groq is one of them.
    model = "document.querySelector('[role=dialog] .assistmodel .txt')"
    def set_model(v):
        # Typed, then left: the field saves what it holds when it loses the focus.
        c.eval("(() => { const i = %s; i.focus(); i.value = %s; i.dispatchEvent(new Event('input', { bubbles: true })) })()" % (model, json.dumps(v)))
        c.pump(.3)
        c.eval(model + ".blur()")
    def kept(provider, v):
        # The field shows what was typed at once; the home has it when the projector was told.
        for _ in range(30):
            if mockunit.Unit.conn['assistant']['models'].get(provider) == v: return True
            c.pump(.2)
        return False
    # The sheet takes one change at a time: wait until the last one is done before the next tap.
    idle = lambda: c.wait_for("!document.querySelector('[role=dialog] .testservice').disabled", 8)
    check('the model field shows the provider\'s usual model until one is chosen', c.eval(model + ".value") == '' and c.eval(model + ".placeholder") == 'deepseek/deepseek-v4.1-flash-1017',
          [c.eval(model + ".value"), c.eval(model + ".placeholder")])
    set_model('qwen/qwen4-35b-a3b')
    check('a model typed for OpenRouter is kept as OpenRouter\'s', kept('openrouter', 'qwen/qwen4-35b-a3b') and c.wait_for("%s.value === 'qwen/qwen4-35b-a3b'" % model, 6)
          and bool(posted('/api/settings', assistant_model_openrouter='qwen/qwen4-35b-a3b')) and mockunit.assistant_json()['model'] == 'qwen/qwen4-35b-a3b')
    idle(); c.eval(seg('Groq') + '.click()')
    check('Groq is a provider with a key of its own', c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Key missing'", 6) and bool(posted('/api/settings', assistant='groq'))
          and c.wait_for("!!document.querySelector('[role=dialog] a[href*=\"console.groq.com/keys\"]')", 4), texts('.connrow.service .connstate'))
    check('Groq does not inherit OpenRouter\'s model: its own usual one is qwen/qwen3.8-27b', c.wait_for("%s && %s.value === '' && %s.placeholder === 'qwen/qwen3.8-27b'" % (model, model, model), 6)
          and mockunit.assistant_json()['model'] == '' and mockunit.assistant_json()['model_default'] == 'qwen/qwen3.8-27b', [c.eval(model + ".value"), c.eval(model + ".placeholder")])
    if shots: c.shot(os.path.join(shots, 'desktop-connections-assistant-groq.png'))
    set_model('openai/gpt-oss-120b')
    check('a model typed for Groq is kept as Groq\'s', kept('groq', 'openai/gpt-oss-120b') and c.wait_for("%s.value === 'openai/gpt-oss-120b'" % model, 6)
          and bool(posted('/api/settings', assistant_model_groq='openai/gpt-oss-120b')) and mockunit.Unit.conn['assistant']['models'].get('openrouter') == 'qwen/qwen4-35b-a3b', mockunit.Unit.conn['assistant']['models'])
    idle(); c.eval(seg('OpenRouter') + '.click()')
    check('back on OpenRouter its own model is still there, and its key', c.wait_for("%s && %s.value === 'qwen/qwen4-35b-a3b'" % (model, model), 6) and mockunit.assistant_json()['model'] == 'qwen/qwen4-35b-a3b'
          and c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Connected'", 6), c.eval(model + ".value"))
    idle(); c.eval(seg('fono') + '.click()')
    check('fono serves its own model: there is none to choose', c.wait_for("!document.querySelector('[role=dialog] .assistmodel') && !document.querySelector('[role=dialog] .connkey')", 6))
    c.eval(seg('None') + '.click()')
    check('None turns it off', c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Not set up'", 6) and bool(posted('/api/settings', assistant='none')))
    close()

    # The Studio uses the room's assistant: no key is typed there, and none is kept in the browser.
    sd = lambda expr: c.eval(f"(() => {{ const d = document.querySelector('.studioframe')?.contentDocument; return d ? ({expr}) : null }})()")
    sdw = lambda expr, t=8: c.wait_for(f"(() => {{ const d = document.querySelector('.studioframe')?.contentDocument; return !!(d && ({expr})) }})()", t)
    mockunit.Unit.chats.clear()
    c.open(base + '/?fresh=1#/studio/workspace', 1280, 800)
    c.wait_for("!!document.querySelector('.studioframe')?.contentDocument?.querySelector('.start')", 15)
    check('Studio, no assistant: it points to Settings > Connections and has no key field of its own',
          sdw("d.querySelector('.warnbar [data-assistant]')") and sd("!d.querySelector('input[type=password]') && d.querySelector('.prompt .btn.primary').disabled"))
    sd("d.querySelector('.warnbar [data-assistant]').click()")
    check('its button opens the assistant\'s sheet in the web UI', c.wait_for("location.hash === '#/settings/connections?service=assistant' && !!document.querySelector('[role=dialog] .usefonobtn')", 8), c.eval('location.hash'))
    c.eval("document.querySelector('[role=dialog] .usefonobtn').click()")
    c.wait_for(row('Assistant') + ".querySelector('.connstate').textContent.trim() === 'Connected'", 6)
    close()
    c.eval("location.hash = '#/studio/workspace'")
    check('back in the Studio: it has heard, with nothing reloaded and nothing typed', sdw("!d.querySelector('.warnbar [data-assistant]')", 10) and sd("!!d.querySelector('.start')"))
    sd("(() => { const t = d.querySelector('.prompt textarea'); t.value = 'A calm night sky'; t.dispatchEvent(new Event('input', { bubbles: true })); return true })()")
    sdw("!d.querySelector('.prompt .btn.primary').disabled", 4)
    sd("d.querySelector('.prompt .btn.primary').click()")
    check('a sentence becomes a chat with the room\'s assistant, answered as it is written', sdw("[...d.querySelectorAll('.msg.ai')].some(e => e.textContent.includes('A calm night sky.'))", 20),
          sd("[...d.querySelectorAll('.msg')].map(e => e.className + ': ' + e.textContent.slice(0, 80))"))
    chat = mockunit.Unit.chats[-1] if mockunit.Unit.chats else (None, {}, None)
    check('the chat goes through the projector in the provider\'s format, with the tools', bool(chat[0]) and chat[0].split('?')[0].endswith('/api/assistant/chat')
          and chat[1].get('stream') is True and len(chat[1].get('tools') or []) > 10 and chat[1].get('messages', [{}])[0].get('role') == 'system', chat[0])
    probes = [x for x in mockunit.Unit.chats if 'report_colour' in json.dumps(x[1].get('tools'))]
    check('before the first chat it was asked once what it can do, and the home keeps the answer', len(probes) == 1 and bool(posted('/api/settings', assistant_can='fono||1|1'))
          and mockunit.assistant_json()['can'] == {'tools': True, 'sees': True}, [len(probes), mockunit.Unit.conn['assistant']['can']])
    check('the page sent no provider key, and keeps none', 'sk-' not in json.dumps(chat[1])[:2000] and not (chat[2] or '').startswith('Bearer sk-')
          and sd("!/\"key\"/.test(localStorage.getItem('polyorama.studio.keys') || '')"))
    if shots: c.shot(os.path.join(shots, 'desktop-studio-room-assistant.png'))
    # A second sentence: nothing is asked again. Then a model that cannot see: it is told so, and works from numbers.
    def say():
        sd("(() => { const t = d.querySelector('.chat textarea'); t.value = 'slower'; t.dispatchEvent(new Event('input', { bubbles: true })); return true })()")
        sdw("!d.querySelector('.chat .compose .btn.primary').disabled", 4)
        sd("d.querySelector('.chat .compose .btn.primary').click()")
    sd("(() => { const b = [...d.querySelectorAll('.btn')].find(x => x.textContent.trim() === 'Chat'); if (b && !d.querySelector('.chat')) b.click(); return true })()")
    sdw("d.querySelector('.chat textarea')", 5)
    n0 = len(mockunit.Unit.chats); say()
    check('the next sentence asks nothing again', sdw("d.querySelectorAll('.msg.ai').length >= 2", 15)
          and len([x for x in mockunit.Unit.chats[n0:] if 'report_colour' in json.dumps(x[1].get('tools'))]) == 0, len(mockunit.Unit.chats) - n0)
    mockunit.Unit.conn['assistant']['models'][mockunit.Unit.conn['assistant']['provider']] = 'tiny-blind'
    mockunit.Unit.conn['assistant']['blind'] = True
    c.eval("document.querySelector('.studioframe').contentWindow.dispatchEvent(new Event('polyorama-settings'))"); c.pump(.6)
    n0 = len(mockunit.Unit.chats); say()
    sdw("d.querySelectorAll('.msg.ai').length >= 3", 15)
    after = mockunit.Unit.chats[n0:]
    check('another model is asked once what it can do; one that cannot see is told to work from the numbers',
          len([x for x in after if 'report_colour' in json.dumps(x[1].get('tools'))]) == 1 and mockunit.assistant_json()['can'] == {'tools': True, 'sees': False}
          and 'you cannot see pictures' in (after[-1][1].get('messages') or [{}])[0].get('content', ''), [len(after), mockunit.Unit.conn['assistant']['can']])
    mockunit.Unit.conn = mockunit.fresh_conn()
    c.open(base + '/?fresh=1#/settings/connections', 1280, 800)
    c.wait_for("document.querySelectorAll('.connrow.device').length === 4", 10)

    c.eval("document.querySelector('.adddevice').click()")
    check('Add a device is the guided flow', c.wait_for("document.querySelectorAll('[role=dialog] .btsteps li').length === 4 && document.querySelectorAll('[role=dialog] .btkinds .tile').length === 5", 5))
    close()
    check('no all-caps text', c.eval("[...document.querySelectorAll('.connpage *')].every(e => getComputedStyle(e).textTransform !== 'uppercase')"),
          c.eval("[...document.querySelectorAll('.connpage *')].filter(e => getComputedStyle(e).textTransform === 'uppercase').map(e => e.tagName + '.' + e.className + ':' + e.textContent.slice(0, 30)).slice(0, 6)"))

    # Empty: said plainly, with the way out.
    mockunit.Unit.conn['devices'] = []
    c.open(base + '/#/settings/connections', 1280, 800)
    check('no devices: says so and offers to add one', c.wait_for("!!document.querySelector('.connempty .btn.primary') && document.querySelector('.connempty h3').textContent === 'No devices yet'", 8))
    mockunit.Unit.conn = mockunit.fresh_conn()

    # Nothing left behind in the old places.
    c.open(base + '/#/room/devices', 1280, 800)
    c.wait_for("document.querySelectorAll('.workspaceentry').length >= 3", 8)
    check('Room > Devices has no Bluetooth entry', c.eval("![...document.querySelectorAll('.workspaceentry')].some(e => e.textContent.includes('Bluetooth'))"), texts('.workspaceentry h3'))
    c.open(base + '/#/room/bluetooth', 1280, 800)
    check('the old Bluetooth address lands on Connections', c.wait_for("location.hash === '#/settings/connections' && !!document.querySelector('.connpage')", 8))
    c.open(base + '/#/settings/preferences', 1280, 800)
    c.wait_for("document.querySelectorAll('.settingsgroup').length >= 1", 8)
    check('Preferences has the time zone under System and no servers', c.eval("[...document.querySelectorAll('.settingsgroup summary')].some(e => e.textContent.startsWith('Time')) && !document.querySelector('main').textContent.includes('Immich')"), texts('.settingsgroup summary'))

    c.open(base + '/#/settings/connections?service=photos', 1280, 800)
    check('a link to a service opens its sheet', c.wait_for("document.querySelector('[role=dialog]')?.getAttribute('aria-label') === 'Photos'", 8))

    c.open(base + '/#/settings/connections', 390, 844, True)
    c.wait_for("document.querySelectorAll('.connrow.device').length === 4", 10)
    check('390px: fits the viewport', c.eval("document.documentElement.scrollWidth <= innerWidth"), c.eval("document.documentElement.scrollWidth"))
    check('390px: rows and the add button are at least 44px', c.eval("[...document.querySelectorAll('.connrow,.adddevice')].every(e => e.getBoundingClientRect().height >= 44)"))
    check('390px: nothing is cut off inside a row', c.eval("[...document.querySelectorAll('.connrow')].every(e => e.scrollWidth <= e.clientWidth)"))
    if shots: c.shot(os.path.join(shots, 'phone-connections.png'))
    c.eval(row('JBL') + '.click()'); c.wait_for("!!document.querySelector('[role=dialog] .unitpick')", 5); c.pump(.3)
    check('390px: the device sheet fits', c.eval('document.documentElement.scrollWidth <= innerWidth'))
    if shots: c.shot(os.path.join(shots, 'phone-connections-device.png'))
    mockunit.Unit.conn = mockunit.fresh_conn()
    return fails


def midilive_tests(c, base, shots=None):
    """Pad Live on the web (SMC-PAD plan PD6): a MIDI device's row and sheet open its live view, drawn from its profile
    like the wall's Pad Live; it can be shown on the wall; "Use as remote" is in its sheet; the CN8 pill stays."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' MIDI    ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted(path, **params):
        for full, body, _ in mockunit.Unit.requests:
            got = dict({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(full).query).items()}, **{k: str(v) for k, v in (body or {}).items()})
            if full.split('?')[0].endswith(path) and all(got.get(k) == v for k, v in params.items()): return full
        return None

    A = mockunit.PAD_ADDR
    def midi(element, kind, num, value, ch=10, bank=0, hexs=None, addr=A, unit='u1'):
        data = {'addr': addr, 'kind': kind, 'ch': ch, 'num': num, 'value': value, 'element': element, 'bank': bank}
        if hexs: data['hex'] = hexs
        c.eval(f"dispatchEvent(new CustomEvent('polyorama-midi', {{ detail: {{ unit: {json.dumps(unit)}, data: {json.dumps(data)} }} }}))")
    texts = lambda sel: c.eval(f"[...document.querySelectorAll('{sel}')].map(e => e.textContent.trim())")
    row = lambda name: f"[...document.querySelectorAll('.connrow')].find(e => e.querySelector('.connname').textContent.startsWith('{name}'))"
    el = lambda i: f"document.querySelector('.mlsvg [data-id={i}]')"
    count = lambda: c.eval("document.querySelector('.mlcount')?.textContent")
    close = lambda: (c.call('Input.dispatchKeyEvent', {'type': 'keyDown', 'key': 'Escape', 'code': 'Escape'}), c.wait_for("!document.querySelector('[role=dialog]')", 5))
    no_hscroll = "document.documentElement.scrollWidth <= innerWidth && [...document.querySelectorAll('[role=dialog] *')].every(e => e.getBoundingClientRect().right <= innerWidth + 0.5)"

    def setup():
        mockunit.Unit.conn = mockunit.fresh_conn(); mockunit.Unit.midi = mockunit.fresh_midi()
        mockunit.Unit.conn['devices'].append({'addr': A, 'name': 'SMC-PAD', 'kind': 'midi', 'state': 'connected', 'detail': None, 'connected': True,
                                              'unit': 'u1', 'also': [], 'roams': True, 'protected': False})
        mockunit.Unit.requests.clear()

    setup()
    c.open(base + '/#/settings/connections', 1440, 900)
    c.wait_for("document.querySelectorAll('.connrow.device').length === 5", 10)
    check('a connected MIDI device has its live view on its row', c.eval(row('SMC-PAD') + ".querySelector('.conntry')?.getAttribute('aria-label') === 'Live view: SMC-PAD'"))
    c.eval(row('SMC-PAD') + ".querySelector('.conntry').click()")
    check('it opens as a sheet, and the wall is left alone', c.wait_for("document.querySelectorAll('.mldialog .mlsvg [data-id]').length === 34", 6)
          and not posted('/api/bluetooth/test') and not posted('/api/midi/live'), [r[0] for r in mockunit.Unit.requests])
    check('drawn from the profile: 16 pads, 8 knobs, 10 buttons', c.eval("[document.querySelectorAll('.mlsvg .mlpad').length, document.querySelectorAll('.mlsvg .mlknob').length, document.querySelectorAll('.mlsvg .mlbtn').length].join()") == '16,8,10')
    # PD1 (owner 2026-12-04, "make it look like a SMC-PAD"): as the photos show it
    check('as the photos: the case, knobs left, buttons right of the pads, the printed words', c.eval(f"(() => {{ const k1 = {el('k1')}.getBBox(), k7 = {el('k7')}.getBBox(), k8 = {el('k8')}.getBBox(), p1 = {el('pad1')}.getBBox(), p4 = {el('pad4')}.getBBox(), st = {el('stop')}.getBBox(); return !!document.querySelector('.mlsvg .mlplate rect') && document.querySelector('.mlsvg .mlplate text').textContent === 'SMC-PAD' && k1.y > k7.y && k8.x > k7.x && k8.x + k8.width < p1.x && st.x > p4.x + p4.width && document.querySelectorAll('.mlsvg [data-id=stop] rect[fill]').length === 2 }})()")
          and texts('.mlcaption text') == ['RATE', 'SWING', 'TEMPO', 'LATCH'] and texts('.mlpad[data-id=pad16] .mlprint')[:2] == ['OCTAVE+', 'TAP TEMPO']
          and texts('.mlbtn[data-id=repeat] tspan') == ['NOTE', 'REPEAT'] and texts('.mlbtn[data-id=shift] tspan') == ['SHIFT'], texts('.mlcaption text'))
    check('pad 1 is bottom-left, pad 13 top-left, as the panel is printed', c.eval(f"(() => {{ const a = {el('pad1')}.getBBox(), b = {el('pad13')}.getBBox(), d = {el('pad4')}.getBBox(); return a.y > b.y && Math.abs(a.x - b.x) < 1 && d.x > a.x }})()"))
    check('the pads show their notes, the knob the hub knows its value', texts('.mlpad[data-id=pad1] text')[:1] == ['36'] and texts('.mlknob[data-id=k1] text') == ['64'] and texts('.mlknob[data-id=k2] text') == ['2'])
    check('the checklist starts at the sheet, as on the wall', count() == 'Try every pad, knob and button' and c.eval("document.querySelectorAll('.mldots i').length") == 29, count())
    check('the pad lights say they are off', c.eval("document.querySelector('.mllights').textContent") == 'Pad lights: off')
    check('it names the help: < and > together (PD8)', c.eval("document.querySelector('.mlhelp')?.textContent") == '< and > together: what each pad does here')
    check('the log has the last messages, newest first, decoded and in hex', texts('.mllog li .mltext') == ['Pad 1 · note 36 · vel 90 · ch 10', 'Knob 1 · CC 30 = 64 · ch 1'] and texts('.mllog li code') == ['99 24 5A', 'B0 1E 40'], texts('.mllog li'))
    check('where it is: its projector and its link', c.eval("document.querySelector('.mlwhere').textContent.includes('Left') && document.querySelector('.mlsub').textContent === 'Bluetooth · bank A'"), c.eval("document.querySelector('.mlwhere').textContent"))
    if shots: c.shot(os.path.join(shots, 'desktop-midilive-open.png'))

    # Live: a pad fills to its velocity and fades, a knob turns, a button lights while held.
    midi('pad9', 'note_on', 44, 100, hexs='99 2C 64')
    check('a pad hit fills it to its velocity, with the velocity on it', c.wait_for(f"{el('pad9')}.classList.contains('down') && getComputedStyle({el('pad9')}.querySelector('.mlfill')).opacity === '1'", 3)
          and '100' in texts('.mlpad[data-id=pad9] text'))
    check('the row colour of pads 9-12 is magenta', c.eval(f"{el('pad9')}.querySelector('.mlfill rect[fill]').getAttribute('fill')") == 'var(--a2)')
    check('one of 29 tested', c.wait_for("document.querySelector('.mlcount').textContent === '1 of 29 tested'", 3), count())
    # The fade is a transition: wait for its end instead of a fixed 0.9 s (too short once on a busy host, 2026-12-06).
    midi('pad9', 'note_off', 44, 0, hexs='89 2C 00'); c.pump(.9)
    check('released, it fades out', c.wait_for(f"!{el('pad9')}.classList.contains('down') && getComputedStyle({el('pad9')}.querySelector('.mlfill')).opacity === '0'", 3))
    midi('k3', 'cc', 32, 110, ch=1, hexs='B0 20 6E')
    check('a knob shows its value and its arc', c.wait_for(f"{el('k3')}.textContent.trim() === '110' && !!{el('k3')}.querySelector('.mlarc')", 3))
    midi('play', 'cc', 27, 127, ch=1, hexs='B0 1B 7F')
    check('a button lights while held', c.wait_for(f"{el('play')}.classList.contains('down')", 3))
    midi('play', 'cc', 27, 0, ch=1, hexs='B0 1B 00')
    check('and goes out when let go', c.wait_for(f"!{el('play')}.classList.contains('down')", 3))
    midi(None, 'cc', 99, 1, ch=1, hexs='B0 63 01')
    check('an unknown message is in the alert colour, counted', c.wait_for("document.querySelector('.mllog li.bad .mltext')?.textContent === 'Unknown · CC 99 = 1 · ch 1' && document.querySelector('.mlunknown')?.textContent === 'Unknown: 1'", 3), texts('.mllog li'))
    midi('pad1', 'note_on', 52, 80, bank=1, hexs='99 34 50')
    check('a bank B pad shows B, the bank button and the line too', c.wait_for(f"[...{el('pad1')}.querySelectorAll('text')].some(t => t.textContent === 'B') && {el('bank')}.textContent.trim() === 'B' && document.querySelector('.mlsub').textContent.endsWith('bank B')", 3)
          and '52' in texts('.mlpad[data-id=pad1] text'))
    midi('k8', 'cc', 37, 5, ch=1, addr='AA:00:00:00:00:99')
    midi('k8', 'cc', 37, 5, ch=1, unit='u2')
    check('another device, or the same address on another projector, changes nothing', c.eval(f"{el('k8')}.textContent.trim() === '8'"))
    c.pump(.2)
    check('the log keeps six lines', c.eval("document.querySelectorAll('.mllog li').length") == 6, texts('.mllog li'))
    if shots:
        midi('pad6', 'note_on', 41, 120, hexs='99 29 78'); midi('k5', 'cc', 34, 40, ch=1, hexs='B0 22 28'); c.pump(.15)
        c.shot(os.path.join(shots, 'desktop-midilive.png'))
        midi('pad6', 'note_off', 41, 0, hexs='89 29 00')
    for e in mockunit.fresh_midi()['devices'][0]['layout']['elements']:
        if e['type'] == 'none': continue
        n = e['num'][0] if isinstance(e['num'], list) else e['num']
        if e['kind'] == 'pad': midi(e['id'], 'note_on', n, 64); midi(e['id'], 'note_off', n, 0)
        elif e['kind'] == 'button': midi(e['id'], 'cc', n, 127, ch=1); midi(e['id'], 'cc', n, 0, ch=1)
        else: midi(e['id'], 'cc', n, 64, ch=1)
    check('every element tried: all work', c.wait_for("document.querySelector('.mlcount').textContent === 'All 29 work' && document.querySelectorAll('.mldots i.on').length === 29", 4), count())
    check('fits 1440 px: no sideways scroll', c.eval(no_hscroll))
    # PD7: the lights' status follows the wall's (reloaded every 5 s), the reason in words
    mockunit.Unit.midi['devices'][0]['led'] = {'status': 'unavailable', 'reason': 'no_answer'}
    check('unavailable lights say why', c.wait_for("document.querySelector('.mllights').textContent === 'Pad lights: unavailable (the pad did not answer)'", 8),
          c.eval("document.querySelector('.mllights').textContent"))
    mockunit.Unit.midi['devices'][0]['led'] = {'status': 'on', 'reason': ''}
    check('and say on once lit', c.wait_for("document.querySelector('.mllights').textContent === 'Pad lights: on'", 8))
    mockunit.Unit.midi['devices'][0]['led'] = {'status': 'off', 'reason': 'setting'}
    check('lights turned off in Settings say so', c.wait_for("document.querySelector('.mllights').textContent === 'Pad lights: off in Settings'", 8),
          c.eval("document.querySelector('.mllights').textContent"))
    mockunit.Unit.midi['devices'][0]['led'] = {'status': 'off', 'reason': ''}
    check('and off again', c.wait_for("document.querySelector('.mllights').textContent === 'Pad lights: off'", 8))
    if shots: c.pump(.8); c.shot(os.path.join(shots, 'desktop-midilive-all.png'))

    # Show on the wall, and close it there.
    c.eval("document.querySelector('.mlshow').click()")
    check('Show on the wall opens Pad Live on its projector', c.wait_for("document.querySelector('.mlonwall')?.textContent === 'On the wall' && !!document.querySelector('.mlclose')", 5)
          and bool(posted('/api/midi/live', addr=A)), [r[0] for r in mockunit.Unit.requests if 'midi' in r[0]])
    if shots: c.shot(os.path.join(shots, 'desktop-midilive-wall.png'))
    c.eval("document.querySelector('.mlclose').click()")
    check('and closes it there', c.wait_for("!!document.querySelector('.mlshow')", 5) and bool(posted('/api/midi/live', open='0')))
    close()

    # The CN8 pill stays on the row; the sheet has Live view and Use as remote.
    c.eval(f"dispatchEvent(new CustomEvent('polyorama-bluetooth', {{ detail: {{ unit: 'u1', data: {{ what: 'key', addr: '{A}', note: 36 }} }} }}))")
    check('what it sends still shows on its row', c.wait_for(row('SMC-PAD') + ".querySelector('.connlive')?.textContent.trim() === 'C2'", 4), texts('.connlive'))
    c.eval(row('SMC-PAD') + '.click()')
    check('its sheet has Use as remote, on', c.wait_for("document.querySelector('[role=dialog] .mlremote [role=switch]')?.getAttribute('aria-checked') === 'true'", 5)
          and c.eval("document.querySelector('[role=dialog] .mlremote .mlswitch span').textContent") == 'Use as remote')
    if shots: c.shot(os.path.join(shots, 'desktop-midilive-device.png'))
    c.eval("document.querySelector('[role=dialog] .mlremote [role=switch]').click()")
    c.wait_for("document.querySelector('[role=dialog] .mlremote [role=switch]').getAttribute('aria-checked') === 'false'", 4); c.pump(.5)
    check('turning it off is the projector\'s setting', c.wait_for("document.querySelector('[role=dialog] .mlremote [role=switch]').getAttribute('aria-checked') === 'false'", 4)
          and bool(posted('/api/settings', midi_remote='false')) and mockunit.Unit.midi['midi_remote'] is False)
    lights_sw = "document.querySelectorAll('[role=dialog] .mlremote [role=switch]')[1]"
    check('an SMC-PAD\'s sheet has Pad lights, on', c.eval(f"{lights_sw}?.getAttribute('aria-checked')") == 'true'
          and c.eval("document.querySelector('#mlpadlights')?.textContent") == 'Pad lights')
    c.eval(f"{lights_sw}.click()")
    # The switch turns before its POST lands: wait for the POST too (failed under the parallel suite, 2026-12-11).
    flipped = c.wait_for(f"{lights_sw}.getAttribute('aria-checked') === 'false'", 4)
    t0 = time.time()
    while not (posted('/api/settings', pad_lights='false') and mockunit.Unit.midi['pad_lights'] is False) and time.time() - t0 < 4: c.pump(.1)
    check('turning the lights off is the projector\'s setting', flipped
          and bool(posted('/api/settings', pad_lights='false')) and mockunit.Unit.midi['pad_lights'] is False)
    check('no Play sounds: Live view instead', c.eval("!document.querySelector('[role=dialog] .testdevice') && !!document.querySelector('[role=dialog] .liveview')"))
    c.eval("document.querySelector('[role=dialog] .liveview').click()")
    check('Live view in the sheet opens the live view', c.wait_for("!!document.querySelector('.mldialog .mlsvg') && document.querySelectorAll('[role=dialog]').length === 1", 5))
    close()
    c.eval(row('JBL') + '.click()')
    c.wait_for("!!document.querySelector('[role=dialog] .connfield')", 5); c.pump(.4)
    check('a speaker has no Use as remote', c.eval("!document.querySelector('[role=dialog] .mlremote') && !!document.querySelector('[role=dialog] .testdevice')"))
    close()
    check('no all-caps text', c.eval("[...document.querySelectorAll('.connpage *')].every(e => getComputedStyle(e).textTransform !== 'uppercase')"))

    # A projector that knows nothing of the device yet: says what to do, then draws it once it plays.
    mockunit.Unit.midi['devices'] = []
    c.eval(row('SMC-PAD') + ".querySelector('.conntry').click()")
    check('a device the projector has not heard says to play it', c.wait_for("document.querySelector('.mlwait')?.textContent === 'Play a key or turn a knob: it shows here'", 5))
    mockunit.Unit.midi = mockunit.fresh_midi()
    midi('pad2', 'note_on', 37, 70)
    check('and draws it when it plays', c.wait_for("document.querySelectorAll('.mlsvg .mlpad').length === 16", 5))
    close()

    # A keyboard with no written profile: drawn from what it sent (keys, knobs above), as the wall does.
    keys, ccs = [60, 62, 64, 65, 67, 69, 71, 72], [1, 74]
    gen = {'id': 'midi:' + A, 'name': 'SMC-PAD', 'banks': ['A'], 'size': [80, 37], 'generic': True, 'surface': False,
           'elements': [{'id': f'cc{n}', 'kind': 'knob', 'type': 'cc', 'ch': 0, 'num': n, 'x': i * 10 + 1, 'y': 1, 'w': 8, 'h': 8, 'label': f'CC {n}', 'slot': i, 'mode': 'absolute'} for i, n in enumerate(ccs)]
                       + [{'id': f'n{n}', 'kind': 'key', 'type': 'note', 'ch': 0, 'num': n, 'x': i * 10 + 1, 'y': 12, 'w': 8, 'h': 24, 'label': '', 'slot': i} for i, n in enumerate(keys)]}
    mockunit.Unit.midi['devices'][0].update(layout=gen, generic=True, values={}, touched=[])
    mockunit.Unit.midi['log'] = []
    c.eval(row('SMC-PAD') + ".querySelector('.conntry').click()")
    c.wait_for("document.querySelectorAll('.mlsvg [data-id]').length === 10", 6)
    midi('n64', 'note_on', 64, 100, ch=1); midi('cc74', 'cc', 74, 90, ch=1); midi(None, 'bend', -1, 9000, ch=1); c.pump(.2)
    check('a keyboard: keys and knobs, side by side with the list below', c.eval("document.querySelector('.mlbody.wide') && document.querySelectorAll('.mlsvg .mlpad').length === 8")
          and c.eval("document.querySelector('.mlcount').textContent") == '8 keys and 2 knobs so far' and c.eval("!document.querySelector('.mllights')"))
    check('a keyboard\'s bend is no unknown', c.eval("!document.querySelector('.mlunknown') && document.querySelector('.mllog li .mltext').textContent === 'bend +808 · ch 1'"), texts('.mllog li .mltext'))
    if shots: c.shot(os.path.join(shots, 'desktop-midilive-keys.png'))
    close()
    mockunit.Unit.midi = mockunit.fresh_midi()

    # A phone.
    setup()
    c.open(base + '/#/settings/connections', 390, 844, True)
    c.wait_for("document.querySelectorAll('.connrow.device').length === 5", 10)
    c.eval(row('SMC-PAD') + ".querySelector('.conntry').click()")
    c.wait_for("document.querySelectorAll('.mlsvg [data-id]').length === 34", 6); c.pump(.3)
    midi('pad6', 'note_on', 41, 120, hexs='99 29 78'); midi('k5', 'cc', 34, 40, ch=1, hexs='B0 22 28'); midi(None, 'cc', 99, 1, ch=1, hexs='B0 63 01'); c.pump(.2)
    check('390px: fits the viewport, no sideways scroll', c.eval(no_hscroll), c.eval("document.documentElement.scrollWidth"))
    check('390px: the drawing uses the width and keeps its shape', c.eval("(() => { const r = document.querySelector('.mlsvg').getBoundingClientRect(); return r.width >= 300 && r.width <= 390 && Math.abs(r.width / r.height - 157 / 102) < 0.05 })()"),
          c.eval("JSON.stringify(document.querySelector('.mlsvg').getBoundingClientRect())"))
    check('390px: Show on the wall is at least 44px', c.eval("document.querySelector('.mlshow').getBoundingClientRect().height >= 44"))
    if shots: c.shot(os.path.join(shots, 'phone-midilive.png'))
    c.eval("document.querySelector('[role=dialog]').scrollTop = 9999"); c.pump(.3)
    if shots: c.shot(os.path.join(shots, 'phone-midilive-log.png'))
    close()
    c.eval(row('SMC-PAD') + '.click()'); c.wait_for("!!document.querySelector('[role=dialog] .mlremote')", 5); c.pump(.3)
    check('390px: the device sheet with Use as remote fits', c.eval(no_hscroll))
    if shots: c.shot(os.path.join(shots, 'phone-midilive-device.png'))
    close()
    mockunit.Unit.conn = mockunit.fresh_conn(); mockunit.Unit.midi = mockunit.fresh_midi()
    return fails


def media_tests(c, base, shots=None):
    """Populated, distinct local libraries: browsing is inert and every edit is member-pinned."""
    fails = 0
    def check(name, ok):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' media   ' + name)
        fails += not bool(ok)
    def click(text, root='document'):
        return c.eval(f"[...{root}.querySelectorAll('button')].find(b => b.textContent.trim() === {text!r})?.click()")
    c.open(base + '/#/library/video', 1280, 1000)
    c.wait_for("document.querySelectorAll('.wallvideo').length === 2 && document.querySelector('.wallvideo').innerText.includes('4.0 GB free')", 10)
    check('each wall shows its own playlist and free space', c.eval("document.querySelectorAll('.wallvideo')[0].innerText.includes('Forest Light') && document.querySelectorAll('.wallvideo')[1].innerText.includes('Night Sky') && document.querySelectorAll('.wallvideo')[1].innerText.includes('512 MB free')"))
    check('every projector comes in one call, none relayed one by one', any(p == '/api/video/room' for p, _ in mockunit.Unit.reads) and not any(p in ('/api/u/u1/api/video', '/api/u/u2/api/video') for p, _ in mockunit.Unit.reads))
    mockunit.Unit.posts.clear()
    c.eval("{ const search=document.querySelector('[aria-label=\"Find video across walls\"]'); search.value='rain'; search.dispatchEvent(new Event('input',{bubbles:true})); }")
    c.pump(.2)
    check('cross-wall search reveals where a file is stored', c.eval("document.querySelectorAll('.wallinventory')[1].innerText.includes('soft-rain.mp4') && document.querySelectorAll('.wallinventory')[0].innerText.includes('No matching files')") and not mockunit.Unit.posts)
    c.eval("{ const search=document.querySelector('[aria-label=\"Find video across walls\"]'); search.value=''; search.dispatchEvent(new Event('input',{bubbles:true})); }")
    click('Manage Right →'); c.wait_for("!!document.querySelector('.storedvideo')", 8)
    check('manager opens without changing content', not mockunit.Unit.posts)
    check('manager only shows destination inventory', c.eval("document.querySelector('.videoed').innerText.includes('soft-rain.mp4') && !document.querySelector('.videoed').innerText.includes('forest-light.mp4')"))
    c.eval("document.querySelector('.storedpreview').click()")
    check('thumbnail browsing sends no command', not mockunit.Unit.posts)
    before_upload = len(mockunit.Unit.posts)
    c.eval("const input=document.querySelector('.mediafileinput'); Object.defineProperty(input, 'files', {configurable:true,value:[{name:'oversized.mp4',size:600*1048576}]}); input.dispatchEvent(new Event('change',{bubbles:true}))")
    c.pump(.2)
    check('oversized upload is rejected before sending bytes', len(mockunit.Unit.posts) == before_upload and c.eval("document.body.innerText.includes('512 MB or smaller')"))
    check('the position control is closed until asked for', c.eval("!document.querySelector('.placement')"))
    click('+ Add to playlist')
    c.wait_for("document.querySelectorAll('.editqueue li').length === 2", 6)
    check('adding a clip only changes the chosen wall', len(mockunit.Unit.media['u2']['clips']) == 2 and len(mockunit.Unit.media['u1']['clips']) == 1)
    check('mutation pins right member', any(p.startswith('/api/u/u2/api/video?action=add') for p, _, _ in mockunit.Unit.requests))
    c.eval("document.querySelectorAll('.editqueue li')[1].querySelector('button').click()")
    c.wait_for("document.querySelectorAll('.editqueue li')[1].innerText.includes('Starting clip')", 6)
    check('starting clip changes on the intended wall', mockunit.Unit.media['u2']['index'] == 1 and mockunit.Unit.media['u1']['index'] == 0)
    # A projector keeps only where the clip sits on its wall; the clip's own settings are not here.
    click('Position', "document.querySelector('.editqueue')")
    c.wait_for("!!document.querySelector('.placement')", 5)
    check('a playlist row offers the position, not an editor', c.eval("!!document.querySelector('.placement .placeclip') && !document.querySelector('.focusedclip') && !document.querySelector('.editqueue input[type=number]') && [...document.querySelectorAll('.editqueue button')].some(b => b.textContent === 'Edit clip')"))
    size = lambda v, kind: c.eval(f"{{ const i = document.querySelector('.placement input[type=range]'); i.value = '{v}'; i.dispatchEvent(new Event('{kind}', {{bubbles:true}})) }}")
    before = len(mockunit.Unit.requests)
    size(1.5, 'input'); c.pump(.4); size(1.5, 'change'); c.pump(.6)
    placed = [p for p, _, _ in mockunit.Unit.requests[before:] if '/api/video/clip?' in p]
    check('a position change goes to that projector only', placed and all(p.startswith('/api/u/u2/api/video/clip?') and 'scale=1.5' in p and 'file=' in p for p in placed) and not any('start=' in p or 'x0=' in p for p in placed))
    check('the wall follows the drag, the last change is kept', 'quiet=1' in placed[0] and 'quiet=1' not in placed[-1] and mockunit.Unit.media['u2']['clips'][0]['placement']['scale'] == 1.5 and mockunit.Unit.media['u1']['clips'][0]['placement']['scale'] == 1)
    check('the row says where the clip sits', c.eval("document.querySelector('.editqueue li').innerText.includes('150 %')"))
    mockunit.Unit.video_error = True
    size(2, 'change'); c.pump(.8)
    check('409 rejection stays visible and preserves the position control', c.eval("!!document.querySelector('.placement') && document.body.innerText.includes('Video change rejected')"))
    mockunit.Unit.video_error = False
    click('Edit clip', "document.querySelector('.editqueue')")
    c.wait_for("!!document.querySelector('.clipeditor')", 5)
    check('Edit clip opens the clip editor over the manager', c.eval("!!document.querySelector('.clipeditor') && !!document.querySelector('.videomanager')"))
    c.eval("document.querySelector('.clipeditor .hd > .btn').click()"); c.pump(.4)
    check('closing the clip editor returns to the manager', c.eval("!document.querySelector('.clipeditor') && !!document.querySelector('.videomanager .placement')"))
    if shots: c.shot(os.path.join(shots, 'desktop-video-manager.png'))
    c.eval("document.querySelector('[role=dialog] .hd button').click()")
    c.pump(.4)
    check('closing manager restores room overview', c.eval("!document.querySelector('[role=dialog]') && !!document.querySelector('.wallvideogrid')"))
    c.wait_for("[...document.querySelectorAll('button')].some(b=>b.textContent === 'Refresh' && !b.disabled)", 5)
    original = mockunit.Unit.media['u2']
    mockunit.Unit.media['u2'] = {'error': 'Projector unavailable'}
    click('Refresh'); c.wait_for("document.querySelectorAll('.wallvideo')[1].innerText.toLowerCase().includes('content unknown')", 5)
    check('unavailable wall does not reuse another wall data', c.eval("document.querySelectorAll('.wallvideo')[1].innerText.toLowerCase().includes('content unknown') && !document.querySelectorAll('.wallvideo')[1].innerText.includes('Night Sky')"))
    mockunit.Unit.media['u2'] = {'clips': [], 'files': [], 'running': False, 'index': 0}
    click('Refresh'); c.pump(.6)
    check('empty wall offers a clear playlist starting point', c.eval("document.querySelectorAll('.wallvideo')[1].innerText.includes('Build this wall’s playlist')"))
    mockunit.Unit.media['u2'] = original
    # Room video library: one row per clip, one switch per projector in the projector's colour.
    click('Refresh'); c.wait_for("document.querySelectorAll('.roomclip').length === 4", 6)
    row = lambda name: f"[...document.querySelectorAll('.roomclip')].find(r => r.innerText.includes({name!r}))"
    chip = lambda name, i: f"{row(name)}?.querySelectorAll('.pchip')[{i}]"
    check('room library lists every clip once', c.eval("[...document.querySelectorAll('.roomclipinfo > b')].map(b => b.textContent).join() === 'forest-light.mp4,night-sky.mp4,ocean-drift.mp4,soft-rain.mp4'"))
    check('switches show plays / stored / missing per projector', c.eval(f"{chip('forest-light.mp4', 0)}.classList.contains('plays') && {chip('forest-light.mp4', 1)}.classList.contains('missing') && {chip('ocean-drift.mp4', 0)}.classList.contains('stored')"))
    check('projectors keep their own colour', c.eval("(() => { const a = [...document.querySelectorAll('.wallvideo')].map(w => getComputedStyle(w).borderTopColor); const b = [...document.querySelectorAll('.roomclip')][0].querySelectorAll('.pchip'); return a.length === 2 && a[0] !== a[1] && getComputedStyle(b[0].querySelector('b')).color === a[0] && getComputedStyle(b[1].querySelector('b')).color === a[1] })()"))
    before = len(mockunit.Unit.requests)
    c.eval(f"{chip('forest-light.mp4', 1)}.click()")
    c.wait_for(f"{chip('forest-light.mp4', 1)}?.classList.contains('plays')", 6)
    check('a missing clip streams from the projector that has it', any(p.startswith('/api/u/u2/api/video?') and 'action=solo' in p and 'from=u1' in p and 'file=forest-light.mp4' in p for p, _, _ in mockunit.Unit.requests[before:]) and not any('action=fetch' in p or 'action=keep' in p for p, _, _ in mockunit.Unit.requests[before:]))
    check('the streamed clip plays on the new projector only', any(c2['file'] == 'forest-light.mp4' for c2 in mockunit.Unit.media['u2']['clips']) and len(mockunit.Unit.media['u1']['clips']) == 1)
    check('a streaming projector says so', c.eval(f"{chip('forest-light.mp4', 1)}.innerText.includes('Wi-Fi')"))
    check('a picked clip starts the video at once', any(p.startswith('/api/u/u2/api/video?') and 'action=play' in p for p, _, _ in mockunit.Unit.requests[before:]))
    c.eval(f"{chip('ocean-drift.mp4', 0)}.click()")
    c.wait_for(f"{chip('ocean-drift.mp4', 0)}?.classList.contains('plays')", 6)
    check('a picked clip replaces the one the projector played', c.eval(f"{chip('forest-light.mp4', 0)}.classList.contains('stored') && !{chip('forest-light.mp4', 0)}.classList.contains('plays')") and [c2['file'] for c2 in mockunit.Unit.media['u1']['clips']] == ['ocean-drift.mp4'])
    c.eval(f"{chip('ocean-drift.mp4', 0)}.click()")
    c.wait_for(f"{chip('ocean-drift.mp4', 0)}?.classList.contains('stored')", 6)
    check('a playing clip switches off without deleting the file', not any(c2['file'] == 'ocean-drift.mp4' for c2 in mockunit.Unit.media['u1']['clips']) and any(f['file'] == 'ocean-drift.mp4' for f in mockunit.Unit.media['u1']['files']))
    # The clip editor: one edit per clip, for every projector, with a real player.
    ED = "document.querySelector('.clipeditor')"
    mockunit.Unit.file_reads.clear(); mockunit.Unit.posts.clear()
    c.eval(f"{row('ocean-drift.mp4')}.querySelector('.roomclipedit').click()")
    ready = c.wait_for(f"{ED}?.querySelector('video')?.readyState >= 1 && {ED}.querySelector('video').duration > 3", 10)
    check('Edit opens the clip in a player', ready and any(rng and rng.startswith('bytes=') for _, rng in mockunit.Unit.file_reads))
    check('opening the editor changes nothing', not mockunit.Unit.posts)
    check('the timeline shows the filmstrip', c.wait_for(f"{ED}.querySelectorAll('.vedstrip i').length >= 3 && getComputedStyle({ED}.querySelector('.vedstrip i')).backgroundImage.startsWith('url(\"blob:')", 6))
    edits = lambda since=0: [urllib.parse.parse_qs(urllib.parse.urlsplit(p).query) for p, _, _ in mockunit.Unit.requests[since:] if '/api/video/edit?' in p]
    pointer = lambda sel, kind, fx, fy=0.5, on='.vedtrack': c.eval(f"{{ const b = {ED}.querySelector('{on}').getBoundingClientRect(); {ED}.querySelector('{sel}').dispatchEvent(new PointerEvent('{kind}', {{bubbles:true, pointerId:7, button:0, clientX:b.left + b.width*{fx}, clientY:b.top + b.height*{fy}}})) }}")
    before = len(mockunit.Unit.requests)
    pointer('.vedhandle.out', 'pointerdown', 1.0); pointer('.vedtrack', 'pointermove', 0.8); pointer('.vedtrack', 'pointermove', 0.75); c.pump(.3)
    check('dragging the end shows it at once and saves nothing yet', c.eval(f"{ED}.querySelector('.vedpoint.end b').textContent === '0:03.00'") and not edits(before))
    pointer('.vedtrack', 'pointerup', 0.75); c.wait_for(f"{ED}.querySelector('.vedsaved').innerText.includes('Saved')", 5)
    sent = edits(before)
    check('letting go saves the end once, for the room', len(sent) == 1 and sent[0].get('file') == ['ocean-drift.mp4'] and abs(float(sent[0]['end'][0]) - 3.0) < 0.01 and not any('/api/video/clip' in p or 'action=' in p for p, _, _ in mockunit.Unit.requests[before:]) and abs(mockunit.Unit.edits['ocean-drift.mp4']['end'] - 3.0) < 0.01)
    check('the picture is at the frame being chosen', c.wait_for(f"Math.abs({ED}.querySelector('video').currentTime - 3) < 0.08", 5))
    # The look is drawn before it is saved, with the wall's own maths.
    look = lambda k, v, kind: c.eval(f"{{ const i = {ED}.querySelector('.vedslider input[aria-label=\"{k}\"]'); i.value = '{v}'; i.dispatchEvent(new Event('{kind}', {{bubbles:true}})) }}")
    before = len(mockunit.Unit.requests)
    look('Contrast', 1.4, 'input'); c.pump(.2)
    check('a look slider changes the picture before it is saved', c.eval(f"!!document.querySelector('#vedlook feColorMatrix') && {ED}.querySelector('.vedframe').style.filter.includes('vedlook')") and not edits(before))
    look('Contrast', 1.4, 'change')
    for k, v in (('Greyscale', 0.5), ('Gamma', 1.3), ('Brightness', 0.8), ('Warmth', 0.4)):
        look(k, v, 'input'); look(k, v, 'change')
    c.wait_for(f"{ED}.querySelector('.vedsaved').innerText.includes('Saved')", 5); c.pump(.3)
    saved = mockunit.Unit.edits['ocean-drift.mp4']['look']
    check('look changes are saved with the clip', abs(saved['contrast'] - 1.4) < 1e-6 and abs(saved['gamma'] - 1.3) < 1e-6 and abs(saved['tint'] - 0.4) < 1e-6)
    off = c.eval("""import('/app/play/videolook.js').then(m => {
      const look = {desaturate: 0.5, contrast: 1.4, brightness: 0.8, gamma: 1.3, tint: 0.4}
      const cols = [[255,0,0],[0,255,0],[0,0,255],[200,120,40],[30,60,90],[128,128,128],[240,240,240],[12,12,12]]
      const cv = document.createElement('canvas'); cv.width = cols.length * 4; cv.height = 4
      const x = cv.getContext('2d'), src = document.createElement('canvas'); src.width = cv.width; src.height = 4
      const sx = src.getContext('2d'); cols.forEach((c, i) => { sx.fillStyle = `rgb(${c})`; sx.fillRect(i * 4, 0, 4, 4) })
      x.filter = 'url(#vedlook)'; x.drawImage(src, 0, 0)
      let worst = 0
      cols.forEach((c, i) => { const got = x.getImageData(i * 4 + 1, 1, 1, 1).data, want = m.shade(c.map(v => v / 255), look); for (let k = 0; k < 3; k++) worst = Math.max(worst, Math.abs(got[k] - want[k] * 255)) })
      return worst })""")
    check(f'the preview filter matches the wall shader (worst channel off by {off:.1f}/255)', off is not None and off <= 4)
    click('Curtain shadow', ED); c.pump(.4)
    check('silhouette swaps the filter for the matte', c.eval("!!document.querySelector('#vedlook feFuncR[type=table]')") and c.eval(f"!!{ED}.querySelector('.vedvig')"))
    # Keyboard: I and O set the points at the playhead, Space plays.
    key = lambda k: c.eval(f"{ED}.querySelector('.vedstage').dispatchEvent(new KeyboardEvent('keydown', {{key: {k!r}, bubbles: true}}))")
    pointer('.vedtrack', 'pointerdown', 0.25); pointer('.vedtrack', 'pointerup', 0.25); c.pump(.3)
    before = len(mockunit.Unit.requests)
    key('i'); c.wait_for(f"{ED}.querySelector('.vedpoint b').textContent === '0:01.00'", 4); c.pump(.4)
    check('I sets the start at the playhead', any(abs(float(e['start'][0]) - 1.0) < 0.02 for e in edits(before) if 'start' in e))
    key(' ')
    check('Space plays inside the kept part', c.wait_for(f"!{ED}.querySelector('video').paused && {ED}.querySelector('video').currentTime >= 0.95", 5))
    key(' '); c.pump(.2)
    check('Space pauses again', c.eval(f"{ED}.querySelector('video').paused"))
    # Edited somewhere else: an idle editor takes it.
    mockunit.Unit.edits['ocean-drift.mp4'] = dict(mockunit.Unit.edits['ocean-drift.mp4'], start=0.5, ver='999.0.u2')
    c.eval("dispatchEvent(new Event('polyorama-video'))")
    check('an edit made elsewhere reaches an open editor', c.wait_for(f"{ED}.querySelector('.vedpoint b').textContent === '0:00.50'", 6))
    click('Revert', ED); c.wait_for(f"{ED}.querySelector('.vedpoint.end b').textContent === '0:04.00'", 5); c.pump(.5)
    check('Revert puts back what the clip had when it was opened', mockunit.Unit.edits['ocean-drift.mp4']['end'] == 0 and mockunit.Unit.edits['ocean-drift.mp4']['look']['contrast'] == 1 and c.eval(f"!document.querySelector('#vedlook')"))
    if shots: c.shot(os.path.join(shots, 'desktop-video-clip-editor.png'))
    click('Rename…', ED)
    RN = "document.querySelector('.renamefield').closest('[role=dialog]')"
    c.wait_for("!!document.querySelector('.renamefield input')", 5)
    c.eval("{ const i = document.querySelector('.renamefield input'); i.value = 'night-sky'; i.dispatchEvent(new Event('input', {bubbles:true})) }"); c.pump(.2)
    check('rename refuses a name another clip has', c.eval(f"[...{RN}.querySelectorAll('button')].find(b => b.textContent === 'Rename').disabled && {RN}.innerText.includes('Another clip already has this name')"))
    c.eval("{ const i = document.querySelector('.renamefield input'); i.value = 'sea at dawn'; i.dispatchEvent(new Event('input', {bubbles:true})) }"); c.pump(.2)
    before = len(mockunit.Unit.requests)
    click('Rename', RN)
    c.wait_for(f"!document.querySelector('.renamefield') && !!{row('sea at dawn.mp4')}", 6)
    check('rename renames the file on every projector that has it', any(p.startswith('/api/u/u1/api/video?') and 'action=rename' in p and urllib.parse.parse_qs(urllib.parse.urlsplit(p).query).get('to') == ['sea at dawn.mp4'] for p, _, _ in mockunit.Unit.requests[before:]) and not any(p.startswith('/api/u/u2/') and 'action=rename' in p for p, _, _ in mockunit.Unit.requests[before:]))
    check('the editor follows the clip to its new name', c.wait_for(f"{ED}?.querySelector('.hd h2')?.textContent.includes('sea at dawn')", 6))
    c.eval(f"{ED}.querySelector('.hd > .btn').click()"); c.pump(.4)
    # A clip the browser can't decode is still edited, from still frames.
    mockunit.Unit.video_broken = 'soft-rain.mp4'
    c.eval(f"{row('soft-rain.mp4')}.querySelector('.roomclipedit').click()")
    check('an undecodable clip falls back to still frames, with a notice', c.wait_for(f"!{ED}?.querySelector('video') && !!{ED}?.querySelector('.vedframe img') && {ED}.querySelector('.medianotice')?.innerText.includes('still frames')", 24))
    mockunit.Unit.video_broken = ''
    c.eval(f"{ED}.querySelector('.hd > .btn').click()"); c.pump(.4)
    if shots: c.shot(os.path.join(shots, 'desktop-video-room-library.png'))
    # Keep only this part: the file is cut on a projector that has it, the others read it again.
    mockunit.Unit.edits = {}
    c.eval(f"{row('forest-light.mp4')}.querySelector('.roomclipedit').click()")
    c.wait_for(f"{ED}?.querySelector('video')?.readyState >= 1 && {ED}.querySelector('video').duration > 3", 10)
    cutbtn = f"[...{ED}.querySelectorAll('.vedcut button')].find(b => b.textContent.includes('Cut the file'))"
    check('nothing to cut until the clip is trimmed', c.eval(f"{cutbtn}.disabled"))
    pointer('.vedhandle.out', 'pointerdown', 1.0); pointer('.vedtrack', 'pointermove', 0.5); pointer('.vedtrack', 'pointerup', 0.5)
    c.wait_for(f"{ED}.querySelector('.vedsaved').innerText.includes('Saved') && !{cutbtn}.disabled", 5)
    before = len(mockunit.Unit.requests); size0 = next(f['bytes'] for f in mockunit.Unit.media['u1']['files'] if f['file'] == 'forest-light.mp4')
    c.eval(f"{cutbtn}.click()"); c.pump(.3)
    check('cutting the file asks first, and says what goes', c.eval(f"{ED}.querySelector('.vedconfirm').innerText.includes('cannot be undone') && {ED}.querySelector('.vedconfirm').innerText.includes('0:02.00')") and not any('action=trim' in p for p, _, _ in mockunit.Unit.requests[before:]))
    click('Delete the rest', ED)
    c.wait_for(f"!{ED}.querySelector('.vedconfirm') && !{ED}.querySelector('.ved.busy') && document.body.innerText.includes('The file is cut')", 8)
    sent = [p for p, _, _ in mockunit.Unit.requests[before:] if 'action=trim' in p or 'action=replace' in p]
    check('the file is cut on the projector that has it, with the part to keep', len(sent) >= 1 and sent[0].startswith('/api/u/u1/api/video?') and 'action=trim' in sent[0] and 'start=0' in sent[0] and 'end=2' in sent[0])
    check('a projector that streams it reads the cut file again', any(p.startswith('/api/u/u2/api/video?') and 'action=replace' in p and 'from=u1' in p for p in sent[1:]))
    check('the cut file is smaller and the clip plays the same part', next(f['bytes'] for f in mockunit.Unit.media['u1']['files'] if f['file'] == 'forest-light.mp4') < size0 and mockunit.Unit.edits['forest-light.mp4']['end'] == 2 and c.eval(f"{ED}.querySelector('.vedpoint.end b').textContent === '0:02.00' && [...{ED}.querySelectorAll('.hd .btn')].find(b => b.textContent === 'Revert').disabled"))
    c.eval(f"{ED}.querySelector('.hd > .btn').click()"); c.pump(.4)
    # Delete a clip from the room: its file wherever it is, its place in every playlist.
    before = len(mockunit.Unit.requests)
    c.eval(f"{row('forest-light.mp4')}.querySelector('.roomclipdelete').click()"); c.pump(.3)
    DL = "document.querySelector('.delgo').closest('[role=dialog]')"
    check('deleting a clip asks first', c.eval(f"{DL}.innerText.includes('forest-light.mp4') && {DL}.innerText.includes('cannot be undone')") and not any('action=delete' in p for p, _, _ in mockunit.Unit.requests[before:]))
    c.eval("document.querySelector('.delgo').click()")
    c.wait_for(f"!document.querySelector('.delgo') && !{row('forest-light.mp4')}", 8)
    sent = [p for p, _, _ in mockunit.Unit.requests[before:] if 'action=delete' in p or 'action=remove' in p]
    check('the file goes from the projector that has it, the clip from the playlist that streamed it', any(p.startswith('/api/u/u1/api/video?') and 'action=delete' in p and 'everywhere=1' in p for p in sent) and any(p.startswith('/api/u/u2/api/video?') and 'action=remove' in p for p in sent) and len(sent) == 2)
    check('the deleted clip is gone from the room, its edit with it', not any(f['file'] == 'forest-light.mp4' for u in ('u1', 'u2') for f in mockunit.Unit.media[u]['files'] + mockunit.Unit.media[u]['clips']) and 'forest-light.mp4' not in mockunit.Unit.edits and c.eval("document.querySelectorAll('.roomclip').length === 3"))
    mockunit.Unit.edits = {}
    mockunit.Unit.media = json.loads(json.dumps(mockunit.MEDIA))
    mockunit.Unit.posts.clear()
    c.open(base + '/#/library/games', 1280, 1000)
    c.wait_for("document.querySelector('.gamelaunch select')?.value === 'u2'", 8)
    check('game finds Kinect host independently of selected projector', c.eval("document.querySelector('.gamelaunch select').value === 'u2'"))
    c.eval("document.querySelectorAll('.gamecard')[1].click()")
    c.pump(.3)
    check('exploring another game is inert', not mockunit.Unit.posts)
    check('game selection has accessible state and settings closed', c.eval("document.querySelectorAll('.gamecard')[1].getAttribute('aria-pressed') === 'true' && !document.querySelector('.mediasettings').open"))
    click('Play Stick Fight'); c.pump(.7)
    check('game launches only on Kinect member', any(p == '/api/u/u2/api/games/fight?action=open' for p, _, _ in mockunit.Unit.requests))
    c.wait_for("!!document.querySelector('.matchscore')", 5)
    check('live match shows health and tracked player', c.eval("document.querySelector('.matchscore').innerText.includes('90') && document.querySelector('.matchscore').innerText.includes('Player tracked')"))
    click('Close game'); c.pump(.5)
    check('closing a game addresses the same Kinect member', any(p == '/api/u/u2/api/games/fight?action=close' for p, _, _ in mockunit.Unit.requests))
    c.eval("document.querySelectorAll('.gamecard')[3].click()"); c.pump(.4)
    check('the coach shows what a player could do first and can now', c.eval("document.querySelector('.hoopsprogress').innerText.includes('34') && document.querySelectorAll('.hoopsline').length === 4 && document.querySelector('.hoopsprogress').innerText.includes('Not met yet') && !document.querySelector('.hoopsprogress').innerText.includes('Grown-up')"))
    if shots: c.shot(os.path.join(shots, 'desktop-games-hoops.png'))
    mockunit.Unit.camera_units = set()
    c.open(base + '/#/library/games', 1280, 1000)
    c.wait_for("document.querySelector('.gamelaunch')?.innerText.includes('Connect a Kinect')", 15)
    check('no Kinect explains next step and disables launch', c.eval("document.querySelector('.gamelaunch .primary').disabled && document.querySelector('.gamelaunch').innerText.includes('Connect a Kinect')"))
    mockunit.Unit.camera_units = {'u2'}
    if shots: c.shot(os.path.join(shots, 'desktop-games-details.png'))
    for route in ('library/games', 'library/video'):
        c.open(base + '/#/' + route, 360, 800, True); c.pump(1)
        check(route + ' fits a 360px phone', c.eval('document.documentElement.scrollWidth <= innerWidth'))
        if route.endswith('video'):
            c.wait_for("[...document.querySelectorAll('button')].some(b => b.textContent.trim() === 'Manage Right →') && !!document.querySelector('.roomclipedit')", 20)
            click('Manage Right →'); c.wait_for("!!document.querySelector('.storedvideo')", 20)
            check('video manager fits phone', c.eval('document.documentElement.scrollWidth <= innerWidth && document.querySelector("[role=dialog]").scrollWidth <= innerWidth'))
            if shots: c.shot(os.path.join(shots, 'phone-video-manager.png'))
            c.eval("document.querySelector('[role=dialog] .hd button').click()"); c.pump(.4)
            c.eval("document.querySelector('.roomclipedit').click()")
            c.wait_for("document.querySelector('.clipeditor video')?.readyState >= 1", 10); c.pump(.4)
            check('the clip editor fills the phone and never scrolls sideways', c.eval("(() => { const d = document.querySelector('.clipeditor'), b = d.getBoundingClientRect(); return document.documentElement.scrollWidth <= innerWidth && d.scrollWidth <= innerWidth && Math.abs(b.height - innerHeight) < 2 && [...d.querySelectorAll('.vedmain *:not(.vedhandle):not(.vedhandle *)')].every(e => e.getBoundingClientRect().right <= innerWidth + 1 && e.getBoundingClientRect().left >= -1) })()") or print('   offenders', c.eval("JSON.stringify([...document.querySelectorAll('.clipeditor .vedmain *')].filter(e => e.getBoundingClientRect().right > innerWidth + 1 || e.getBoundingClientRect().left < -1).map(e => e.className + ':' + Math.round(e.getBoundingClientRect().left) + '-' + Math.round(e.getBoundingClientRect().right)).slice(0, 8)) + ' ' + innerWidth + 'x' + innerHeight + ' ' + JSON.stringify(document.querySelector('.clipeditor').getBoundingClientRect())")))
            if shots: c.shot(os.path.join(shots, 'phone-video-clip-editor.png'))
    check('media interactions produce no browser exceptions', not problems(c.log))
    return fails


def storage_tests(c, base):
    failures = 0
    for route in ('library/video', 'room/setup'):
        for width, mobile in ((1280, False), (390, True)):
            c.log = []
            c.open(base + '/#/' + route, width, 844, mobile)
            ready = c.wait_for("document.querySelectorAll('.disksegments i').length === 8", 10)
            valid = ready and c.eval("[...document.querySelectorAll('.disksegments')].every(x => ['Polyorama','Other apps','OS & other','Free'].every(label=>x.getAttribute('aria-label').includes(label))) && document.documentElement.scrollWidth <= innerWidth") and not problems(c.log)
            print(('ok  ' if valid else 'FAIL') + f' storage {route} {width}: four segments, labels, no overflow')
            failures += not valid
    mockunit.Unit.breakdowns_enabled = False
    try:
        c.open(base + '/#/library/video', 390, 844, True)
        valid = c.wait_for("document.querySelectorAll('.disksegments i').length === 4 && document.querySelector('.disklegend').innerText.includes('Used')", 10)
        print(('ok  ' if valid else 'FAIL') + ' storage legacy: used/free fallback')
        failures += not valid
    finally: mockunit.Unit.breakdowns_enabled = True
    return failures


def setup_tests(c, base, shots=None):
    import json, re
    failures = 0
    def check(label, result):
        nonlocal failures
        print(('ok  ' if result else 'FAIL') + ' setup   ' + label); failures += not bool(result)
    def click(text, root='document'):
        root = root if root == 'document' else 'document.querySelector(' + json.dumps(root) + ')'
        c.eval(f"[...{root}.querySelectorAll('button')].find(b=>b.textContent.trim()==={json.dumps(text)})?.click()")
    def change(selector, value, event='change'):
        c.eval(f"{{const e=document.querySelector({json.dumps(selector)}); e.value={json.dumps(value)}; e.dispatchEvent(new Event({json.dumps(event)},{{bubbles:true}}))}}")
    mockunit.Unit.state.pop('/api/room',None)
    mockunit.Unit.posts.clear(); mockunit.Unit.requests.clear()
    c.open(base+'/#/room/setup',1280,1000)
    c.wait_for("[...document.querySelectorAll('.toppill:not(.addpill)')].length === 2",10); c.pump(.3)
    check('opening setup starts no pattern or live change',not mockunit.Unit.posts)
    check('navigation has one setup destination',c.eval("[...document.querySelectorAll('.navsub[href=\"#/room/setup\"]')].filter(x=>x.getClientRects().length).length === 1 && ![...document.querySelectorAll('.navsub')].some(x=>['Simple layout','Detailed plan','Projectors and cameras','Projectors and rooms'].includes(x.textContent.trim()))"))
    c.eval("[...document.querySelectorAll('.toppill:not(.addpill)')][1].click()"); c.wait_for("document.querySelector('.setupidname')?.value==='Right'",6)
    c.eval("document.querySelector('.setupidname').focus()"); change('.setupidname','Reading light','input')
    check('typing a name sends nothing',not mockunit.Unit.posts)
    c.eval("document.querySelector('.setupidname').dispatchEvent(new FocusEvent('blur'))"); c.wait_for("document.querySelector('.setupidname').value==='Reading light' && !!document.querySelector('.setupmetaundo')",6)
    check('rename is pinned to selected projector',mockunit.Unit.member_names.get('u2')=='Reading light' and any(p.startswith('/api/u/u2/api/settings?name=') for p,_,_ in mockunit.Unit.requests))
    check('rename preserves number and destination',c.eval("document.querySelector('.setupidnum').textContent.trim()==='2' && document.querySelector('[aria-label=\"Picture projects onto\"]').value==='front'"))
    click('Undo last name or room change')
    c.wait_for("document.querySelector('.setupidname').value==='Right'",5)
    check('rename can be undone safely',mockunit.Unit.member_names.get('u2')=='Right')
    mapped=json.loads(json.dumps(mockunit.ROOM)); mapped['workspace']={'active':'detailed'}
    for p in mapped['projectors']: p['alignment']='fine_tuned'
    mockunit.Unit.state['/api/room']=mapped
    c.open(base+'/#/room/setup?unit=u1',1280,1000)
    c.wait_for("!!document.querySelector('[aria-label=\"Picture projects onto\"]')",8)
    change('[aria-label="Picture projects onto"]','back')
    c.wait_for("document.querySelector('[aria-label=\"Picture projects onto\"]').value==='back' && [...document.querySelectorAll('.setupmain>.medianotice')].some(x=>x.querySelector('button.primary'))",6)
    check('mapped picture moves to Back without a mode switch',mockunit.Unit.state['/api/room']['projectors'][0]['surface']=='back')
    check('other projector is not moved',mockunit.Unit.state['/api/room']['projectors'][1]['surface']=='front')
    check('move keeps saved mapping and shows alignment status',mockunit.Unit.state['/api/room']['workspace']['active']=='detailed' and c.eval("[...document.querySelectorAll('.setupmain>.medianotice')].some(x=>x.querySelector('button.primary'))"))
    c.eval("document.querySelector('.setupmapheading button').click()")
    c.wait_for("document.querySelector('[aria-label=\"Picture projects onto\"]').value==='front'",5)
    check('Undo restores the preceding placement',mockunit.Unit.state['/api/room']['projectors'][0]['surface']=='front')
    mockunit.Unit.next_room_error={'error':'The room revision changed. Review the latest arrangement.','code':'revision_conflict'}
    change('[aria-label="Picture projects onto"]','back'); c.pump(.4)
    check('conflict preserves the edit and explains recovery',c.eval("document.querySelector('.setupalert').innerText.includes('revision changed') && document.querySelector('.setupalert button').textContent==='Retry this change'"))
    click('Retry this change'); c.wait_for("document.querySelector('[aria-label=\"Picture projects onto\"]').value==='back' && !document.querySelector('.setupalert')",5)
    check('explicit Retry applies the intended move',mockunit.Unit.state['/api/room']['projectors'][0]['surface']=='back')
    # An external revision must never be overwritten by Undo.
    mockunit.Unit.state['/api/room']['rev']+=1
    before=len(mockunit.Unit.posts); c.eval("document.querySelector('.setupmapheading button').click()"); c.pump(.5)
    check('Undo refuses to overwrite a newer revision',len(mockunit.Unit.posts)==before and c.eval("document.querySelector('.setupalert').innerText.includes('Undo stopped')"))
    before_placement=mockunit.Unit.state['/api/room']['projectors'][0]['surface']
    click('Physical room plan'); c.wait_for("document.querySelector('.setupphysical iframe')?.contentWindow?.__plannerReady",25)
    check('physical view keeps selected projector',c.eval("location.hash.includes('unit=u1') && !document.querySelector('.setupphysical').hidden"))
    # A linked physical marker can move without changing the picture destination.
    frame_eval(c,"window.__planner.commit({...window.__planner.doc(),room:{height:250,corners:[{x:0,y:0},{x:500,y:0},{x:500,y:400},{x:0,y:400}]},projectors:[{id:'linked1',unit:'u1',name:'Left',model:'hy300',x:100,y:100,height:120,yaw:0,pitch:0},{id:'linked2',unit:'u2',name:'Right',model:'hy300',x:200,y:100,height:120,yaw:0,pitch:0}]})")
    c.pump(1.5)
    check('physical edits do not move a picture to another surface',mockunit.Unit.state['/api/room']['projectors'][0]['surface']==before_placement)
    # Picking another projector must not give the plan's frame a new address: it started over, in 2D (owner, 2026-11-16).
    frame_eval(c,"window.__sameFrame=1")
    c.eval("[...document.querySelectorAll('.toppill:not(.addpill)')][1].click()"); c.pump(1.5)
    check('picking a projector on the top bar does not reload the plan',frame_eval(c,"window.__sameFrame===1 && !!window.__planner"))
    check('projector selection is shared with the physical plan',frame_eval(c,"window.__planner.selected()?.id === 'linked2'"))
    frame_eval(c,"window.__planner.select({type:'projector',id:'linked1'})"); c.pump(1.5)
    check('selecting a linked marker updates setup selection',c.eval("location.hash.includes('unit=u1')"))
    check('picking a projector in the plan does not reload it',frame_eval(c,"window.__sameFrame===1 && !!window.__planner"))
    click('Picture arrangement'); c.pump(.3)
    check('returning to arrangement preserves selection',c.eval("document.querySelector('.toppill.on')?.textContent.includes('Left')"))
    for width in (1280,360):
        c.open(base+'/#/room/setup?unit=u1',width,844,width<500); c.pump(.8)
        check(str(width)+'px setup fits viewport',c.eval('document.documentElement.scrollWidth <= innerWidth'))
        if shots:c.shot(os.path.join(shots,str(width)+'-setup.png'))
    mockunit.Unit.posts.clear()
    c.open(base+'/#/room/calibrate',390,844,True);c.wait_for("document.querySelectorAll('.checktask').length===5",8)
    check('checks describe five outcomes without starting anything',not mockunit.Unit.posts and c.eval("document.querySelectorAll('.checktask p').length===5"))
    click('Open controls →')
    c.eval("document.querySelector('.checktask').click()");c.pump(.4)
    check('opening focus controls does not start a pattern',not mockunit.Unit.posts)
    check('checks fit a phone',c.eval('document.documentElement.scrollWidth<=innerWidth'))
    if shots:c.shot(os.path.join(shots,'phone-checks.png'))
    # Colour check (plan colour-test v1): a plain field on the room's walls, one channel of one projector.
    mockunit.Unit.state['/api/colour']={'test':None,'gain':{'red':100,'green':96,'blue':100,'applied':True,'problem':None}}
    mockunit.Unit.posts.clear(); mockunit.Unit.requests.clear()
    c.open(base+'/#/room/calibrate?task=colours',1280,900,False);c.wait_for("document.querySelectorAll('.colourwall input[type=range]').length>=3",8)
    check('opening the colour check starts nothing',not mockunit.Unit.posts)
    check('a projector shows its stored colour match',c.eval("[...document.querySelectorAll('.colourwall')][0]?.querySelectorAll('.sval')[1]?.textContent==='96'"))
    click('White');c.pump(.5)
    check('white goes to every projector of the room',any('/api/actions/run' in u and 'id=colour_test' in u and 'colour=white' in u and 'target=room%3A' in u for u,_,_ in mockunit.Unit.requests))
    check('the chosen field is marked',c.eval("document.querySelector('.colourfield.on')?.textContent.trim()==='White'"))
    c.eval("(()=>{const i=document.querySelector('.colourwall input[type=range]');i.value=90;i.dispatchEvent(new Event('input',{bubbles:true}))})()");c.pump(.5)
    sent=[u for u,_,_ in mockunit.Unit.requests if '/api/colour' in u]
    check('a slider saves that projector\'s colours while it moves',any('/api/colour?red=90&green=96&blue=100' in u for u in sent))
    if shots:c.eval("document.querySelector('.checkprocedure')?.scrollIntoView()");c.pump(.2);c.shot(os.path.join(shots,'1280-colours.png'))
    click('End the test');c.pump(.5)
    check('ending the test turns the field off',any('colour=off' in u for u,_,_ in mockunit.Unit.requests))
    c.open(base+'/#/room/calibrate?task=colours',390,844,True);c.wait_for("document.querySelectorAll('.colourwall').length>=1",8)
    check('the colour check fits a phone',c.eval('document.documentElement.scrollWidth<=innerWidth'))
    if shots:c.eval("document.querySelector('.checkprocedure')?.scrollIntoView()");c.pump(.2);c.shot(os.path.join(shots,'phone-colours.png'))
    mockunit.Unit.state.pop('/api/colour',None)
    check('no browser exceptions in final view',not problems(c.log))
    return failures


def help_tests(c, base, shots=None):
    """How to play (SMC-PAD plan PD8): a page per thing to play, each with its lesson's lines per input, the pad's
    cheat sheet for every mode (the wall's own views), "Start the lesson on the wall", the lessons list; the Library's
    VMS-1 and synth doors link to it. Nothing posts but the button."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' HELP    ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted(path):
        return [r[0] for r in mockunit.Unit.requests if r[0].split('?')[0].endswith(path)]
    texts = lambda sel: c.eval(f"[...document.querySelectorAll('{sel}')].map(e => e.textContent.trim())")
    no_hscroll = "document.documentElement.scrollWidth <= innerWidth"
    UP = re.search(r'<string name="pad_r_up">([^<]*)<', open(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'main', 'res', 'values', 'strings.xml')).read()).group(1)

    for (w, h, tag) in ((1440, 900, 'desktop'), (390, 844, 'phone')):
        mockunit.Unit.tutorial = mockunit.fresh_tutorial(); mockunit.Unit.requests.clear()
        c.open(base + '/#/library/help?topic=menu', w, h)
        check(f'{tag}: the menu page shows its lesson', c.wait_for("!!document.querySelector('[data-lesson=menu] .helpsteps li')", 10))
        check(f'{tag}: done lessons have their check', c.eval("!!document.querySelector('[data-lesson=menu] .helpdone')"))
        steps = texts('[data-lesson=menu] .helpsteps li')
        check(f'{tag}: the remote\'s lines, in words (7 with walls)', len(steps) == 7 and all(not x.startswith('tut_') for x in steps), steps)
        c.eval("[...document.querySelectorAll('[data-lesson=menu] .filterchip')].find(b => b.textContent.includes('SMC-PAD')).click()")
        check(f'{tag}: the pad\'s own lines', c.wait_for("[...document.querySelectorAll('[data-lesson=menu] .helpsteps li')].some(e => /pad/i.test(e.textContent))", 4), texts('[data-lesson=menu] .helpsteps li'))
        check(f'{tag}: the remote and DualShock keys', len(texts('.helpkeys p')) == 2)
        check(f'{tag}: nothing was posted by looking', not posted('/api/tutorial/start'), posted('/api/tutorial/start'))
        if shots: c.shot(os.path.join(shots, f'help-{tag}-menu.png'))
        c.open(base + '/#/library/help?topic=pad', w, h)
        check(f'{tag}: the pad\'s help is named (< and > together)', c.wait_for("document.querySelector('.helppadhelp')?.textContent === '< and > together: what each pad does here'", 10))
        check(f'{tag}: the pad remote\'s cheat sheet: 16 pads, Up on pad 14', c.wait_for("document.querySelectorAll('.helpsheet .helppad').length === 16", 10)
              and texts('.helpsheet .helppad')[1] == UP and 'pad_r_' not in ' '.join(texts('.helpsheet')), texts('.helpsheet .helppad'))
        check(f'{tag}: the remote: one sheet, no second knob bank', len(texts('.helpsheet')) == 1 and not c.eval("document.querySelector('.helpsheet .helpknob2')"))
        c.open(base + '/#/library/help?topic=vms', w, h)
        # five modes (Drums, Bass, Session, Songs, Sampler), each played and after PAD BANK (the sampler's: its tape machine)
        check(f'{tag}: VMS-1: both lessons, every mode\'s sheet in both of the pads\' banks', c.wait_for("document.querySelectorAll('.helplesson').length === 2 && document.querySelectorAll('.helpsheet').length === 10", 10),
              (len(texts('.helplesson')), len(texts('.helpsheet'))))
        heads = texts('.helpsheet h3')
        check(f'{tag}: PAD BANK\'s sheets say so after their mode', len(heads) == 10 and heads[8] == 'Sampler' and heads[9] == 'Sampler · after PAD BANK' and heads[0] == 'Drums' and heads[1] == 'Drums · after PAD BANK' and heads[3] == 'Bass · after PAD BANK', heads)
        bass = c.eval("[...document.querySelectorAll('.helpsheet')][2].querySelector('.helpknobs').textContent.replace(/\\s+/g, ' ').trim()")
        check(f'{tag}: a knob is named for both knob banks (Bass: K7 Cutoff, Octave after KNOB BANK; K1 Volume in both)', 'K7 Cutoff Octave' in bass and 'K1 Volume' in bass and 'after KNOB BANK' in bass and 'vms_' not in bass and 'pad_' not in bass, bass)
        check(f'{tag}: the second bank\'s names are amber, a knob that is nothing stays faint', c.eval("getComputedStyle(document.querySelector('.helpsheet .helpknob2')).color") == 'rgb(255, 181, 74)'
              and c.eval("[...document.querySelectorAll('.helpsheet')][0].querySelectorAll('.helpknobs .faint').length") == 3)
        check(f'{tag}: a lesson left halfway shows where', 'Step 3' in ' '.join(texts('.helplist li')) or 'Pasul 3' in ' '.join(texts('.helplist li')), texts('.helplist li'))
        check(f'{tag}: no sideways scroll', c.eval(no_hscroll))
        if shots: c.shot(os.path.join(shots, f'help-{tag}-vms.png'))
        if shots: c.eval("document.querySelector('.helpsheets').scrollIntoView()"); time.sleep(0.3); c.shot(os.path.join(shots, f'help-{tag}-vms-sheets.png'))
        c.eval("document.querySelector('[data-lesson=vms_first_beat] .helpstart').click()")
        got = c.wait_for("document.querySelector('.toast') && document.querySelector('.toast').textContent", 5)
        sent = posted('/api/tutorial/start')
        check(f'{tag}: Start the lesson on the wall opens VMS-1 there and starts it', len(sent) == 1 and 'id=vms_first_beat' in sent[0] and 'open=1' in sent[0], (sent, got))
        c.open(base + '/#/library/help?topic=synth', w, h)
        # Keys and Session have another sheet after PAD BANK (the function layer, patterns 5 to 8)
        check(f'{tag}: the synth: its lesson (pad only), four modes, two with a second sheet', c.wait_for("document.querySelectorAll('.helpsheet').length === 6 && document.querySelectorAll('.helpsheet[data-bank=\"1\"]').length === 2 && !!document.querySelector('[data-lesson=synth_first_song]')", 25)
              and not c.eval("document.querySelector('[data-lesson=synth_first_song] .filterchip')"))
    c.open(base + '/#/library/instruments', 1440, 900)
    check('the synth\'s door links to its page', c.wait_for("document.querySelector('.helplink')?.getAttribute('href') === '#/library/help?topic=synth'", 8))
    return fails


def songs_tests(c, base, shots=None):
    """VMS-1's songs (pad layout plan VP3): the places as the pad's Songs mode lays them out, what a touch on one offers,
    the bin. Looking posts nothing; every button is one POST /api/vms/songs?do=…"""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' SONGS   ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted():
        return [r[0].split('/api/vms/songs?', 1)[1] for r in mockunit.Unit.requests if '/api/vms/songs?' in r[0]]
    texts = lambda sel: c.eval(f"[...document.querySelectorAll('{sel}')].map(e => e.textContent.trim())")
    click = lambda sel, word: c.eval(f"[...document.querySelectorAll('{sel}')].find(b => b.textContent.includes('{word}')).click()")
    for (w, h, tag) in ((1440, 900, 'desktop'), (390, 844, 'phone')):
        mockunit.Unit.songs = mockunit.fresh_songs(); mockunit.Unit.requests.clear()
        c.open(base + '/#/library/songs', w, h)
        check(f'{tag}: 32 places, in two sixteens', c.wait_for("document.querySelectorAll('.songtile').length === 32 && document.querySelectorAll('.songgrid').length === 2", 10))
        check(f'{tag}: three songs, the one that plays filled in its colour', c.eval("document.querySelectorAll('.songtile.full').length") == 3
              and c.eval("getComputedStyle(document.querySelector('.songtile.playing')).backgroundColor") == 'rgb(63, 216, 232)'
              and c.eval("document.querySelector('.songtile.playing').dataset.place") == '0', texts('.songtile.full'))
        check(f'{tag}: a copy has its parent\'s colour, another family another', c.eval("getComputedStyle(document.querySelector('.songtile[data-place=\"1\"]')).borderTopColor") == 'rgb(63, 216, 232)'
              and c.eval("getComputedStyle(document.querySelector('.songtile[data-place=\"5\"]')).borderTopColor") == 'rgb(255, 181, 74)')
        check(f'{tag}: a song says its tempo and its lock, in words', 'Slow one' in texts('.songtile[data-place="5"]')[0] and '92 bpm' in texts('.songtile[data-place="5"]')[0]
              and 'locked' in texts('.songtile[data-place="5"]')[0] and 'vms_songs' not in ' '.join(texts('.songspage')), texts('.songtile[data-place="5"]'))
        check(f'{tag}: the bin lists what can come back', len(texts('.songbin li')) == 1 and 'Song 2' in texts('.songbin li')[0], texts('.songbin li'))
        check(f'{tag}: nothing was posted by looking', not posted(), posted())
        check(f'{tag}: no sideways scroll', c.eval("document.documentElement.scrollWidth <= innerWidth"))
        if shots: c.shot(os.path.join(shots, f'songs-{tag}.png'))
        # a song that does not play: play it from the next bar
        c.eval("document.querySelector('.songtile[data-place=\"1\"]').click()")
        check(f'{tag}: a touch on a song opens what can be done to it', c.wait_for("document.querySelectorAll('.contentdialog .songactions .btn').length === 5", 5), texts('.contentdialog .songactions .btn'))
        if shots: c.shot(os.path.join(shots, f'songs-{tag}-song.png'))
        click('.contentdialog .songactions .btn', 'Play from the next bar')
        check(f'{tag}: Play from the next bar is one post, and the place plays', c.wait_for("document.querySelector('.songtile.playing')?.dataset.place === '1'", 6) and posted() == ['do=load&place=1'], posted())
        # the one that plays cannot be binned (no such button), and goes back to how it was loaded
        c.eval("document.querySelector('.songtile[data-place=\"1\"]').click()")
        c.wait_for("!!document.querySelector('.contentdialog .songactions')", 5)
        acts = texts('.contentdialog .songactions .btn')
        check(f'{tag}: the song that plays: back to how it was loaded, no bin', any('Back to how' in x for x in acts) and not any('bin' in x for x in acts), acts)
        # its name
        c.eval("(() => { const i = document.querySelector('.songname input'); i.value = 'Evening'; i.dispatchEvent(new Event('input', { bubbles: true })) })()")
        c.eval("document.querySelector('.songname .btn').click()")
        check(f'{tag}: a new name is kept', c.wait_for("document.querySelector('.songtile[data-place=\"1\"] b')?.textContent === 'Evening'", 6) and posted()[-1] == 'do=rename&place=1&name=Evening', posted())
        # an empty place: a new empty song there
        c.eval("document.querySelector('.songtile[data-place=\"9\"]').click()")
        c.wait_for("!!document.querySelector('.contentdialog .songactions')", 5)
        click('.contentdialog .songactions .btn', 'New empty song')
        check(f'{tag}: an empty place takes a new empty song, which plays', c.wait_for("document.querySelector('.songtile.playing')?.dataset.place === '9'", 6) and posted()[-1] == 'do=new&to=9', posted())
        # the bin gives a song back
        c.eval("document.querySelector('.songbin .btn').click()")
        check(f'{tag}: Bring back empties the bin', c.wait_for("!document.querySelector('.songbin') && document.querySelectorAll('.songtile.full').length === 5", 6) and posted()[-1] == 'do=restore&id=7003', posted())
        # with VMS-1 not on the walls nothing can be played, the rest stays
        mockunit.Unit.songs['running'] = False
        for x in mockunit.Unit.songs['songs']: x['state'] = 'full'
        c.open(base + '/#/library/songs', w, h)
        check(f'{tag}: VMS-1 off: the page says so and offers to start it', c.wait_for("!!document.querySelector('.songsoff .btn')", 10) and not c.eval("!!document.querySelector('.songtile.playing')"))
    mockunit.Unit.songs = mockunit.fresh_songs()
    # the Library's VMS-1 card (a wall's catalogue has it; the pretend one gets it for this look only)
    items = mockunit.FIX['/api/catalog']['items']
    door = {'id': 'vms', 'kind': 'instrument', 'label': 'VMS-1', 'hint': 'Drums and bass', 'icon': 'waves', 'settings': []}
    items.append(door)
    try:
        c.open(base + '/#/library/browse?item=vms', 1440, 900)
        check('VMS-1\'s door links to its songs', c.wait_for("document.querySelector('.songslink')?.getAttribute('href') === '#/library/songs'", 8))
    finally:
        items.remove(door)
    return fails


def learn_tests(c, base, shots=None):
    """Învățăm's parent page (learn-v2): the children; what the children get (the voice, reading, word problems, typing:
    each in test until the parent releases it); the adult test profile on a child's form; Tastez per child and guest
    (plan typing-v1). Looking posts nothing."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' LEARN   ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted(path):
        return [(r[0], r[1]) for r in mockunit.Unit.requests if r[0].split('?')[0].endswith(path)]

    def sent(r, key):
        q = urllib.parse.parse_qs(urllib.parse.urlsplit(r[0]).query)
        return str((r[1] or {}).get(key, (q.get(key) or [None])[0]))
    buttons = lambda rx: f"[...document.querySelectorAll('button')].filter(b => /{rx}/.test(b.textContent))"
    RELEASE, BACK = 'Release to the children|Lansează pentru copii', 'Back to test|Înapoi în test'

    for (w, h, tag) in ((1440, 900, 'desktop'), (390, 844, 'phone')):
        mockunit.Unit.state.pop('/api/learn', None); mockunit.Unit.requests.clear()
        c.open(base + '/#/library/learn', w, h)
        check(f'{tag}: the child and five packs in test', c.wait_for(f"!!document.body && document.body.textContent.includes('Ana') && {buttons(RELEASE)}.length === 5", 10),
              c.eval(f"{buttons(RELEASE)}.length"))
        check(f'{tag}: nothing was posted by looking', not posted('/api/learn/release'))
        c.eval(f"{buttons(RELEASE)}[0].click()")
        check(f'{tag}: Release turns into Back to test', c.wait_for(f"{buttons(BACK)}.length === 1 && {buttons(RELEASE)}.length === 4", 5))
        rel = posted('/api/learn/release')
        check(f'{tag}: ... posting the voice pack, released', len(rel) == 1 and sent(rel[0], 'pack') == 'voice' and sent(rel[0], 'state') == 'released', rel)
        check(f'{tag}: no sideways scroll', c.eval("document.documentElement.scrollWidth <= innerWidth"))
        # Tastez (plan typing-v1): the child's keys and the guest, each with Open on the wall.
        OPEN_T = 'Open Tastez on the wall|Deschide Tastez pe perete'
        check(f'{tag}: the child\'s typing and the guest', c.wait_for(f"document.body.textContent.includes('Mara') && {buttons(OPEN_T)}.length === 2", 5)
              and c.eval("/9 (of|din) 31/.test(document.body.textContent)"), c.eval(f"{buttons(OPEN_T)}.length"))
        c.eval(f"{buttons(OPEN_T)}[1].click()")
        t0 = time.time()
        while not posted('/api/learn/typing/open') and time.time() - t0 < 4: time.sleep(0.1)
        to = posted('/api/learn/typing/open')
        check(f'{tag}: ... the guest\'s opens Tastez for them', len(to) == 1 and sent(to[0], 'who') == 'gst1abcd' and sent(to[0], 'game') == 'None', to)
        mockunit.Unit.requests.clear()
        if shots: c.shot(os.path.join(shots, f'learn-{tag}.png'))
        # The exam's programme: only from the 7th grade; sharing is the parent's, off until ticked.
        check(f'{tag}: it says which language the lessons are in', c.eval("/Maths is in English|Matematica e și în engleză/.test(document.body.textContent)"))
        setv = lambda sel, v: c.eval(f"{{const s=document.querySelector('{sel}'); s.value='{v}'; s.dispatchEvent(new Event('change',{{bubbles:true}}))}}")
        c.eval(f"{buttons('^(Change|Modifică)$')}[0].click()")
        check(f'{tag}: no exam programme in the first grade, sharing off', c.wait_for("!!document.querySelector('form input[name=share]')", 5)
              and c.eval("!document.querySelector('form select[name=program]') && !document.querySelector('form input[name=share]').checked"))
        setv('form select', '8')
        check(f'{tag}: ... offered in the 8th', c.wait_for("!!document.querySelector('form select[name=program]')", 5))
        check(f'{tag}: ... and already chosen', c.eval("document.querySelector('form select[name=program]').value === 'ro-en8-2027'"))
        c.eval("document.querySelector('form input[name=share]').click()"); time.sleep(0.2)
        if shots: c.shot(os.path.join(shots, f'learn-exam-form-{tag}.png'))
        c.eval("document.querySelector('form button.primary').click()")
        check(f'{tag}: the card says where the child stands', c.wait_for("/43 (of|din) 60/.test(document.body.textContent) && document.body.textContent.includes('Teorema lui Thales')", 5))
        ch = posted('/api/learn/child')
        check(f'{tag}: ... posted with the programme, the consent and half an hour a day', len(ch) == 1 and (sent(ch[0], 'program'), sent(ch[0], 'share'), sent(ch[0], 'daily'), sent(ch[0], 'cap')) == ('ro-en8-2027', '1', '30', '60'), ch)
        check(f'{tag}: no sideways scroll with the exam', c.eval("document.documentElement.scrollWidth <= innerWidth"))
        if shots: c.shot(os.path.join(shots, f'learn-exam-{tag}.png'))
        mockunit.Unit.requests.clear()
        # The adult test profile: a box on the child's form, a badge on the card.
        c.eval(f"{buttons('^(Change|Modifică)$')}[0].click()")
        check(f'{tag}: the form has the test profile box', c.wait_for("!!document.querySelector('form input[type=checkbox]:not([name=share])')", 5))
        c.eval("document.querySelector('form input[type=checkbox]:not([name=share])').click()")
        c.eval("{const h=document.querySelector('form input[name=height]'); h.value='110'; h.dispatchEvent(new Event('input',{bubbles:true}))}"); time.sleep(0.2)
        c.eval("document.querySelector('form button.primary').click()")
        check(f'{tag}: saved as a test profile', c.wait_for("!!document.body && /Test profile|Profil de test/.test(document.body.textContent)", 5)
              and any(sent(r, 'preview') == '1' for r in posted('/api/learn/child')), posted('/api/learn/child'))
        check(f'{tag}: ... with the height a parent typed', any(sent(r, 'height') == '110' for r in posted('/api/learn/child')), posted('/api/learn/child'))
        # A test profile's lessons are buttons: one opens a round of it on the wall at once.
        c.wait_for("!!document.querySelector('.card button.pill')", 5)
        c.eval("document.querySelector('.card button.pill').click()")
        t0 = time.time()
        while not posted('/api/learn/open') and time.time() - t0 < 4: time.sleep(0.1)
        op = posted('/api/learn/open')
        check(f'{tag}: a test profile\'s lesson opens a round of it on the wall', len(op) == 1 and sent(op[0], 'skill') == 'add20'
              and sent(op[0], 'child') == 'kid1abcd', op)
        # ... and its Tastez games too (the race straight away).
        c.eval(f"{buttons('^(Ghost race|Cursa cu fantoma)$')}[0].click()")
        t0 = time.time()
        while not posted('/api/learn/typing/open') and time.time() - t0 < 4: time.sleep(0.1)
        to = posted('/api/learn/typing/open')
        check(f'{tag}: a test profile tries a Tastez game on the wall', len(to) == 1 and sent(to[0], 'game') == 'race' and sent(to[0], 'who') == 'kid1abcd', to)
    return fails


def sport_tests(c, base, shots=None):
    """Sport's page (plan sport-v1): the adult's numbers, the child only plays; an adult added; a session that was the
    child's moves to them and leaves the adult's history. Looking posts nothing."""
    fails = 0

    def check(name, ok, detail=''):
        nonlocal fails
        print(('ok  ' if ok else 'FAIL') + ' SPORT   ' + name + (' — ' + str(detail) if detail else ''))
        fails += not ok

    def posted(path):
        return [r for r in mockunit.Unit.requests if r[0].split('?')[0].endswith(path)]

    def sent(r, key):
        q = urllib.parse.parse_qs(urllib.parse.urlsplit(r[0]).query)
        return str((r[1] or {}).get(key, (q.get(key) or [None])[0]))
    buttons = lambda rx: f"[...document.querySelectorAll('button')].filter(b => /{rx}/.test(b.textContent))"
    card = lambda name: f"[...document.querySelectorAll('.card')].find(x => x.querySelector('.title')?.textContent.includes('{name}'))"

    for (w, h, tag) in ((1440, 900, 'desktop'), (390, 844, 'phone')):
        mockunit.Unit.state.pop('/api/sport', None); mockunit.Unit.requests.clear()
        c.open(base + '/#/library/sport', w, h)
        check(f'{tag}: the adult with what they can do', c.wait_for(f"!!document.body && /15, 17, 21/.test(({card('Dan')})?.textContent || '')", 10))
        check(f'{tag}: the child has a card with no numbers to beat', c.eval(f"!!{card('Ana')} && !/best|bun/.test({card('Ana')}.textContent)"))
        check(f'{tag}: the weights stand beside the exercise', c.eval(f"/2 × 10 kg: 10, 10, 12/.test({card('Dan')}.textContent)"))
        check(f'{tag}: nothing was posted by looking', not [r for r in mockunit.Unit.requests if '/api/sport/' in r[0]])
        check(f'{tag}: no sideways scroll', c.eval("document.documentElement.scrollWidth <= innerWidth"))
        if shots: c.shot(os.path.join(shots, f'sport-{tag}.png'))
        check(f'{tag}: the dumbbells are shown as a range', c.eval("document.querySelector('.gear input[name=hand]').value") == '2.5-5.5/1, 7')
        c.eval("(() => { const set = (n, v) => { const i = document.querySelector(`.gear input[name=${n}]`); i.value = v; i.dispatchEvent(new Event('input', { bubbles: true })) }; set('hand', '5, 7,5, 10'); })()")
        c.eval("(() => { const i = document.querySelector('.gear input[name=vest]'); i.value = '10'; i.dispatchEvent(new Event('input', { bubbles: true })) })()")
        c.eval("document.querySelector('.gear input[name=band]').click()")
        c.eval("document.querySelector('.gear input[name=adjust]').click()")
        c.wait_for("!document.querySelector('.gear button.primary').disabled", 5)
        c.eval("document.querySelector('.gear button.primary').click()")
        check(f'{tag}: the weights are kept', c.wait_for("document.querySelector('.gear input[name=hand]').value === '5, 7.5, 10' && document.querySelector('.gear input[name=band]').checked", 5), c.eval("document.querySelector('.gear input[name=hand]').value"))
        gr = posted('/api/sport/gear')
        check(f'{tag}: ... by one request', len(gr) == 1 and (sent(gr[0], 'hand'), sent(gr[0], 'vest'), sent(gr[0], 'band'), sent(gr[0], 'adjust')) == ('5, 7.5, 10', '10', '1', '1'), gr)
        c.eval("window.confirm = () => true")
        c.eval(f"(() => {{ const s = {card('Dan')}.querySelector('select'); s.value = 'kid1abcd'; s.dispatchEvent(new Event('change', {{ bubbles: true }})) }})()")
        check(f'{tag}: a session moves to the child', c.wait_for(f"/15, 17, 21/.test({card('Ana')}.textContent) && !/15, 17, 21/.test({card('Dan')}.textContent)", 5))
        mv = posted('/api/sport/move')
        check(f'{tag}: ... by one request, with who, session, to', len(mv) == 1 and (sent(mv[0], 'who'), sent(mv[0], 'session'), sent(mv[0], 'to')) == ('adt1abcd', '1766000000000', 'kid1abcd'), mv)
        c.eval(f"{buttons('Add an adult|Adaugă un adult')}[0].click()")
        c.wait_for("!!document.querySelector('form:not(.gear) input.txt')", 5)
        c.eval("(() => { const i = document.querySelector('form:not(.gear) input.txt'); i.value = 'Eva'; i.dispatchEvent(new Event('input', { bubbles: true })) })()")
        c.wait_for("!document.querySelector('form:not(.gear) button.primary').disabled", 5)
        c.eval("document.querySelector('form:not(.gear) button.primary').click()")
        check(f'{tag}: an adult is added', c.wait_for(f"!!{card('Eva')}", 5))
        c.eval(f"[...{card('Dan')}.querySelectorAll('button.primary')][0].click()")
        t0 = time.time()
        while not posted('/api/sport/open') and time.time() - t0 < 4: time.sleep(0.1)
        op = posted('/api/sport/open')
        check(f'{tag}: opens on the wall for them', len(op) == 1 and sent(op[0], 'who') == 'adt1abcd', op)
    return fails


LEGACY_ROUTES = (('#room', '#/room/setup?view=pictures'), ('#/room/check', '#/room/setup?tab=results&view=physical'), ('#members', '#/room/setup?view=pictures'), ('#kinect', '#/room/sensors'), ('', '#/home/overview'))
SIZES = {'desktop': (1280, 800, False), 'phone': (390, 844, True)}


def route_tests(c, base, shots, tags, routes, only=None):
    """Every page opens: no exception, no console error, and it draws something."""
    fails = 0
    for tag in tags:
        w, h, mobile = SIZES[tag]
        for r in routes:
            info, bad = visit(c, base, r, w, h, mobile)
            ok = info and (info['text'] > 0 or info['frames'] > 0) and info['nav'] == 7 and not bad
            print(('ok  ' if ok else 'FAIL') + f' {tag:7} {r:18} {info}')
            for b in bad:
                print('     ' + b)
            if only:
                for l in c.log:
                    print('   · ' + l)
            if shots:
                c.shot(os.path.join(shots, f'{tag}-{r.replace("/", "-")}.png'))
            fails += not ok
    return fails


def legacy_tests(c, base):
    """Old addresses land on their new pages."""
    fails = 0
    for old, new in LEGACY_ROUTES:
        c.open(f'{base}/{old}', 1280, 800)
        # The page and the parameters asked for; the page may add its own (Room setup keeps the chosen projector as unit=).
        got = c.wait_for("(() => { const [p, q = ''] = location.hash.split('?'), [wp, wq = ''] = '%s'.split('?'); if (p !== wp) return false;"
                         " const have = new URLSearchParams(q); for (const [k, v] of new URLSearchParams(wq)) if (have.get(k) !== v) return false; return location.hash })()" % new, 8)
        print(('ok  ' if got else 'FAIL') + f' legacy  {old or "(none)":18} -> {got or "landed on " + str(c.eval("location.hash")) + ", wanted " + new}')
        fails += not got
    return fails


# The suite in parts that each start from a fresh browser and a fresh pretend projector, in the order the whole run
# takes them. `--part a,b` runs some; `--jobs N` runs them all, N at a time (the whole suite is 7 min in one browser).
PARTS = {
    'desktop': lambda c, base, shots, port: route_tests(c, base, shots, ['desktop'], ROUTES),
    'phone': lambda c, base, shots, port: route_tests(c, base, shots, ['phone'], ROUTES),
    'flow': lambda c, base, shots, port: flow_tests(c, port),
    'workspace': lambda c, base, shots, port: workspace_tests(c, base, shots),
    'apps': lambda c, base, shots, port: apps_tests(c, base, shots),
    'connections': lambda c, base, shots, port: connections_tests(c, base, shots),
    'midilive': lambda c, base, shots, port: midilive_tests(c, base, shots),
    'help': lambda c, base, shots, port: help_tests(c, base, shots) + songs_tests(c, base, shots),
    'learn': lambda c, base, shots, port: learn_tests(c, base, shots),
    'sport': lambda c, base, shots, port: sport_tests(c, base, shots),
    'media': lambda c, base, shots, port: media_tests(c, base, shots),
    'setup': lambda c, base, shots, port: setup_tests(c, base, shots),
    'legacy': lambda c, base, shots, port: legacy_tests(c, base),
}


def run_jobs(n, shots):
    """Every part in its own process, n at a time; their output in the suite's order; one verdict."""
    import concurrent.futures
    def one(part):
        t = time.time()
        cmd = [sys.executable, os.path.abspath(__file__), '--part', part] + (['--shots', shots] if shots else [])
        r = subprocess.run(cmd, capture_output=True, text=True)
        return part, r.returncode, r.stdout, r.stderr, time.time() - t
    fails, took = 0, []
    with concurrent.futures.ThreadPoolExecutor(n) as pool:
        for part, rc, out, err, s in pool.map(one, list(PARTS)):
            lines = out.splitlines()
            verdict = lines[-1] if lines and (lines[-1].startswith('all passed') or lines[-1].startswith('FAILED')) else None
            print('\n'.join(lines[:-1] if verdict else lines))
            took.append(f'{part} {s:.0f} s')
            n_fail = sum(l.startswith('FAIL ') for l in lines)   # (not the part's own FAILED line)
            if rc != 0 and not n_fail:                      # the part died before it could say what failed
                print(f'FAIL {part:7} did not finish (exit {rc}): {err.strip().splitlines()[-1][:200] if err.strip() else "no output"}')
                n_fail = 1
            fails += n_fail
    print('parts: ' + ', '.join(took))
    print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
    return 1 if fails else 0


def main():
    args = sys.argv[1:]
    shots = args[args.index('--shots') + 1] if '--shots' in args else None
    only = args[args.index('--only') + 1] if '--only' in args else None
    if '--jobs' in args:
        sys.exit(run_jobs(int(args[args.index('--jobs') + 1]), shots))
    unit_port = planner_run.free_port()
    mockunit.start(unit_port)
    base = serve_ui(f'http://127.0.0.1:{unit_port}')
    proc, c, prof = browser()
    fails = 0
    try:
        if shots:
            os.makedirs(shots, exist_ok=True)
        if '--part' in args:
            for part in args[args.index('--part') + 1].split(','):
                fails += PARTS[part](c, base, shots, unit_port)
            print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
            sys.exit(1 if fails else 0)
        setup_only = '--setup-flows' in args
        storage_only = '--storage-flows' in args or setup_only
        media_only = '--media-flows' in args or storage_only
        workspace_only = '--workspace-flows' in args or media_only
        apps_only = '--apps-flows' in args
        if '--help-flows' in args:
            fails = help_tests(c, base, shots)
            print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
            sys.exit(1 if fails else 0)
        if '--midilive-flows' in args:
            fails = midilive_tests(c, base, shots)
            print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
            sys.exit(1 if fails else 0)
        if apps_only or '--connections-flows' in args:
            fails = apps_tests(c, base, shots) if apps_only else connections_tests(c, base, shots)
            print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
            sys.exit(1 if fails else 0)
        routes = [] if workspace_only or '--all-flows' in args else [only] if only else ROUTES
        fails += route_tests(c, base, shots, ['desktop', 'phone'], routes, only)
        if not only and not workspace_only:
            fails += flow_tests(c, unit_port)
        if not only and not media_only:
            fails += workspace_tests(c, base, shots)
            fails += apps_tests(c, base, shots)
            fails += connections_tests(c, base, shots)
            fails += midilive_tests(c, base, shots)
            fails += help_tests(c, base, shots)
        if not only and not (workspace_only and not media_only):
            fails += setup_tests(c, base, shots) if setup_only else storage_tests(c, base) if storage_only else media_tests(c, base, shots)
        if not only and not workspace_only:
            fails += setup_tests(c, base, shots)
        if not only and not workspace_only:
            fails += legacy_tests(c, base)
    finally:
        proc.kill()
        shutil.rmtree(prof, ignore_errors=True)
    print('FAILED' if fails else 'all passed', f'({fails} failures)' if fails else '')
    sys.exit(1 if fails else 0)


if __name__ == '__main__':
    main()
