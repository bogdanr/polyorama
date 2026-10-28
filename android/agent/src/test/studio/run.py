#!/usr/bin/env python3
"""Polyorama Studio tests (content packs v5). Stdlib only, headless Chromium (software WebGL2).

  run.py                 engine tests (tests.html): every example compiles, draws, flows across walls
  run.py --shots DIR     also renders every example on 1 and 3 walls (PNG contact sheets) and
                         screenshots the Studio UI (served by `poly serve`, no projector needed)

Reuses the planner runner's DevTools client. Set TMPDIR to a disk (never a RAM-backed /tmp).
"""
import base64, functools, http.server, json, os, shutil, subprocess, sys, tempfile, threading, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, '..', 'planner'))
from run import Cdp, Quiet, free_port  # noqa: E402

SRC = os.path.abspath(os.path.join(HERE, '..', '..'))          # android/agent/src
TOOLS = os.path.abspath(os.path.join(SRC, '..', '..', 'tools'))   # android/tools


def main():
    args = sys.argv[1:]
    shots = args[args.index('--shots') + 1] if '--shots' in args else None
    port = free_port()
    srv = http.server.ThreadingHTTPServer(('127.0.0.1', port), functools.partial(Quiet, directory=SRC))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f'http://127.0.0.1:{port}'
    tmp = tempfile.mkdtemp(prefix='studio-chromium-')
    env = dict(os.environ, HOME=tmp, XDG_CONFIG_HOME=tmp, XDG_CACHE_HOME=tmp)
    dport = free_port()
    exe = os.environ.get('CHROMIUM') or shutil.which('chromium') or shutil.which('chromium-browser') or shutil.which('google-chrome')
    proc = subprocess.Popen([exe, '--headless=new', '--no-sandbox', '--hide-scrollbars', f'--user-data-dir={tmp}',
                             '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist',
                             f'--remote-debugging-port={dport}', '--window-size=1440,900', 'about:blank'],
                            env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    dev = None
    failed = False
    try:
        c = Cdp(dport)
        for m in ('Runtime.enable', 'Log.enable', 'Page.enable'):
            c.call(m)
        c.open(base + '/test/studio/tests.html', 1280, 860)
        rep = c.wait_for('window.__done && window.__report', 240)
        if not rep:
            print('tests did not finish', *c.log, sep='\n')
            return 1
        print(*rep['lines'], sep='\n')
        errs = [l for l in c.log if l.startswith('EXCEPTION') or l.startswith('console.error')]
        print(*errs, sep='\n')
        print(f"{rep['passed']} passed, {rep['failed']} failed")
        failed = rep['failed'] > 0 or bool(errs)
        if shots:
            os.makedirs(shots, exist_ok=True)
            # The Studio, served by the dev server exactly as a projector would serve it.
            dport2 = free_port()
            dev = subprocess.Popen([sys.executable, os.path.join(TOOLS, 'poly'), 'serve', '--port', str(dport2), '--no-open'],
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            time.sleep(1.0)
            sbase = f'http://127.0.0.1:{dport2}/studio/index.html'
            for name, w, h, hash_ in SHOTS:
                c.log = []
                c.open(sbase + hash_, w, h)
                ready = c.wait_for('window.__studioReady === true', 60)
                c.pump(2.0)
                out = os.path.join(shots, name + '.png')
                c.shot(out)
                bad = [l for l in c.log if l.startswith('EXCEPTION') or l.startswith('console.error')]
                print(('SHOT ' if ready and not bad else 'SHOT(!) ') + out, *bad)
                failed = failed or not ready or bool(bad)
                lay = c.eval(LAYOUT_JS) if 'view=wall' in hash_ else None
                if lay:
                    # The picture is the centre of the Studio: at least half the width on desktop,
                    # nothing in the stage bar cut off, and the fullscreen button inside the view.
                    small = w <= 980
                    okl = (lay['clipped'] == [] and lay['fs'] and lay['pic'][0] > 0
                           and (small or lay['stage'] / w >= 0.5))
                    print(('LAYOUT ' if okl else 'LAYOUT(!) ') + f"{name}: stage {lay['stage']}/{w}px, picture {lay['pic'][0]}x{lay['pic'][1]}, clipped {lay['clipped']}, fullscreen button {lay['fs']}")
                    failed = failed or not okl
            # A contact sheet per example: the agent's "look at the walls" view, from the Studio itself.
            for ex in json.load(open(os.path.join(SRC, 'main/assets/web/studio/examples/index.json'))):
                c.log = []
                c.open(sbase + f'#example={ex}&walls=3&view=wall', 1440, 900)
                c.wait_for('window.__studioReady === true', 60)
                data = c.eval(f"window.__studio.sheet({{times: [5, 60], walls: 3, w: 320}})")
                if data:
                    ext = 'jpg' if data.startswith('data:image/jpeg') else 'png'
                    out = os.path.join(shots, f'sheet-{ex}.{ext}')
                    with open(out, 'wb') as f:
                        f.write(base64.b64decode(data.split(',', 1)[1]))
                    print('SHEET ' + out)
                else:
                    print('SHEET(!) ' + ex, *c.log)
                    failed = True
        return 1 if failed else 0
    finally:
        if dev:
            dev.terminate()
        proc.terminate()
        try:
            proc.wait(5)
        except Exception:
            proc.kill()
        srv.shutdown()
        shutil.rmtree(tmp, ignore_errors=True)


LAYOUT_JS = """(() => {
  const r = s => document.querySelector(s)?.getBoundingClientRect()
  const st = r('.stage'), v = r('.view'), pic = r('.walls'), fs = r('.fsbtn')
  if (!st) return null
  const clipped = [...document.querySelectorAll('.stagebar button')].filter(b => {
    const q = b.getBoundingClientRect(); return q.right > st.right + 1 || q.left < st.left - 1 || q.width < 10 }).map(b => b.textContent.trim())
  return { stage: Math.round(st.width), pic: [Math.round(pic?.width || 0), Math.round(pic?.height || 0)], clipped,
           fs: !!(fs && v && fs.right <= v.right + 1 && fs.bottom <= v.bottom + 1 && fs.width > 0) }
})()"""

SHOTS = [
    ('start', 1440, 900, ''),
    ('workspace-wall', 1440, 900, '#example=firefly-meadow&view=wall'),
    ('workspace-walls3', 1440, 900, '#example=northern-lights&view=wall&walls=3'),
    ('workspace-room', 1440, 900, '#example=deep-sea&view=room&walls=3'),
    ('workspace-code', 1440, 900, '#example=starfield&view=wall&code=1'),
    ('connections', 1440, 900, '#example=rainy-window&drawer=connections'),
    ('phone', 390, 844, '#example=firefly-meadow&view=wall'),
    ('shape-aurora-1080', 1920, 1080, '#shape=aurora&view=wall&walls=3'),
    ('laptop-1366', 1366, 768, '#example=deep-sea&view=wall&walls=3'),
    ('tablet-1024', 1024, 768, '#shape=fire&view=wall&walls=2'),
    ('ultrawide-2560', 2560, 1080, '#example=northern-lights&view=wall&walls=6'),
    ('focus-no-panels', 1440, 900, '#shape=nebula&view=wall&walls=3&chat=0&knobs=0'),
]

if __name__ == '__main__':
    sys.exit(main())
