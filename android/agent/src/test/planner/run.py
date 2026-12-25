#!/usr/bin/env python3
"""Polyorama Planner test runner (plan planner-3d v2, 0.3). Stdlib only: no node/npm on the host.

Serves android/agent/src/ over HTTP, starts headless Chromium (software WebGL), and drives it over
the DevTools protocol:

  run.py                      run tests.html (kernel + smoke tests), exit 1 on any failure
  run.py --shots DIR          also take Planner screenshots (phone + desktop) into DIR
  run.py --page URLPATH       open any page under src/ and print console output (debugging)

Chromium's profile and caches go to $TMPDIR (set it to a disk with room; never ~ or /tmp on a
RAM-backed host). CHROMIUM=/path/to/chromium overrides the browser.
"""
import base64, functools, http.server, json, os, shutil, socket, struct, subprocess, sys, tempfile, threading, time, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.abspath(os.path.join(HERE, '..', '..'))   # android/agent/src
PLANNER = '/main/assets/web/planner/index.html'


def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def slow():
    """How much longer the page needs on a busy host: 1 when a core is free, at most 4."""
    return min(4.0, max(1.0, os.getloadavg()[0] / (os.cpu_count() or 1)))


class Quiet(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, '.js': 'text/javascript', '.json': 'application/json'}

    def log_message(self, *a):
        pass

    def end_headers(self):
        self.send_header('Cache-Control', 'no-store')
        super().end_headers()


class Cdp:
    """One page target over a raw WebSocket (text frames, no fragmentation from Chrome)."""

    def __init__(self, port):
        for _ in range(100):
            try:
                tabs = json.load(urllib.request.urlopen(f'http://127.0.0.1:{port}/json'))
                if any(t['type'] == 'page' for t in tabs):
                    break
            except Exception:
                pass
            time.sleep(0.1)
        ws = next(t for t in tabs if t['type'] == 'page')['webSocketDebuggerUrl']
        path = ws.split(f':{port}', 1)[1]
        self.s = socket.create_connection(('127.0.0.1', port))
        key = base64.b64encode(os.urandom(16)).decode()
        self.s.send(f'GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n'
                    f'Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n'.encode())
        self.buf = b''
        while b'\r\n\r\n' not in self.buf:
            self.buf += self.s.recv(4096)
        self.buf = self.buf.split(b'\r\n\r\n', 1)[1]
        self.next_id = 0
        self.log = []

    def _send(self, obj):
        data = json.dumps(obj).encode()
        mask = os.urandom(4)
        n = len(data)
        hdr = bytes([0x81]) + (bytes([0x80 | n]) if n < 126 else bytes([0x80 | 126]) + struct.pack('>H', n) if n < 65536
                               else bytes([0x80 | 127]) + struct.pack('>Q', n))
        self.s.sendall(hdr + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def _exact(self, n):
        while len(self.buf) < n:
            c = self.s.recv(1 << 20)
            if not c:
                raise EOFError
            self.buf += c
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def _recv(self):
        _, b2 = self._exact(2)
        n = b2 & 0x7F
        if n == 126:
            n = struct.unpack('>H', self._exact(2))[0]
        elif n == 127:
            n = struct.unpack('>Q', self._exact(8))[0]
        return json.loads(self._exact(n))

    def _event(self, m):
        meth = m.get('method', '')
        if meth == 'Runtime.consoleAPICalled':
            p = m['params']
            self.log.append('console.' + p['type'] + ' ' + ' '.join(str(a.get('value', a.get('description', ''))) for a in p['args'])[:600])
        elif meth == 'Runtime.exceptionThrown':
            d = m['params']['exceptionDetails']
            self.log.append('EXCEPTION ' + str(d.get('text')) + ' ' + (d.get('exception') or {}).get('description', '')[:800])
        elif meth == 'Log.entryAdded':
            e = m['params']['entry']
            self.log.append('log.' + e['level'] + ' ' + e.get('text', '')[:400] + ' ' + e.get('url', ''))

    def call(self, method, params=None, timeout=30):
        self.next_id += 1
        mid = self.next_id
        self._send({'id': mid, 'method': method, 'params': params or {}})
        self.s.settimeout(timeout)
        while True:
            m = self._recv()
            if m.get('id') == mid:
                if 'error' in m:
                    raise RuntimeError(f'{method}: {m["error"]}')
                return m.get('result', {})
            self._event(m)

    def pump(self, secs):
        end = time.time() + secs * slow()
        self.s.settimeout(0.2)
        while time.time() < end:
            try:
                self._event(self._recv())
            except socket.timeout:
                pass

    def eval(self, expr):
        r = self.call('Runtime.evaluate', {'expression': expr, 'returnByValue': True, 'awaitPromise': True})
        if 'exceptionDetails' in r:
            raise RuntimeError(r['exceptionDetails'].get('text'))
        return r.get('result', {}).get('value')

    def wait_for(self, expr, timeout):
        end = time.time() + timeout * slow()
        while time.time() < end:
            v = self.eval(expr)
            if v:
                return v
            self.pump(0.3)
        return None

    def open(self, url, width, height, mobile=False):
        self.call('Emulation.setDeviceMetricsOverride', {'width': width, 'height': height, 'deviceScaleFactor': 2 if mobile else 1, 'mobile': mobile})
        # A hash-only change is a same-document navigation (no reload): go through about:blank.
        self.call('Page.navigate', {'url': 'about:blank'})
        self.pump(0.3)
        self.call('Page.navigate', {'url': url})

    def shot(self, path):
        r = self.call('Page.captureScreenshot', {'format': 'png'}, timeout=60)
        with open(path, 'wb') as f:
            f.write(base64.b64decode(r['data']))


def main():
    args = sys.argv[1:]
    shots = args[args.index('--shots') + 1] if '--shots' in args else None
    page = args[args.index('--page') + 1] if '--page' in args else None

    port = free_port()
    srv = http.server.ThreadingHTTPServer(('127.0.0.1', port), functools.partial(Quiet, directory=SRC))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f'http://127.0.0.1:{port}'

    tmp = tempfile.mkdtemp(prefix='planner-chromium-')
    env = dict(os.environ, HOME=tmp, XDG_CONFIG_HOME=tmp, XDG_CACHE_HOME=tmp)
    dport = free_port()
    exe = os.environ.get('CHROMIUM') or shutil.which('chromium') or shutil.which('chromium-browser') or shutil.which('google-chrome')
    proc = subprocess.Popen([exe, '--headless=new', '--no-sandbox', '--hide-scrollbars', f'--user-data-dir={tmp}',
                             '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist',
                             f'--remote-debugging-port={dport}', '--window-size=1280,860', 'about:blank'],
                            env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    failed = False
    try:
        c = Cdp(dport)
        c.call('Runtime.enable')
        c.call('Log.enable')
        c.call('Page.enable')
        if page:
            c.open(base + page, 1280, 860)
            c.pump(float(os.environ.get('WAIT', '8')))
            print('\n'.join(c.log))
            return 0
        c.open(base + '/test/planner/tests.html', 1280, 860)
        rep = c.wait_for('window.__done && window.__report', 120)
        if not rep:
            print('tests did not finish', *c.log, sep='\n')
            return 1
        for line in rep['lines']:
            print(line)
        errs = [l for l in c.log if l.startswith('EXCEPTION') or l.startswith('console.error')]
        for l in errs:
            print(l)
        print(f"{rep['passed']} passed, {rep['failed']} failed")
        failed = rep['failed'] > 0 or bool(errs)
        ui_ok = ui_tests(c, base)
        failed = failed or not ui_ok
        if shots:
            os.makedirs(shots, exist_ok=True)
            for name, w, h, mobile, hash_ in SHOTS:
                c.log = []
                c.open(base + PLANNER + hash_, w, h, mobile)
                ok = c.wait_for('window.__plannerReady === true && window.__plannerIdle === true', 60)
                c.pump(1.0)
                out = os.path.join(shots, name + '.png')
                c.shot(out)
                bad = [l for l in c.log if l.startswith('EXCEPTION') or l.startswith('console.error')]
                print(('SHOT ' if ok and not bad else 'SHOT(!) ') + out, *bad)
                failed = failed or not ok or bool(bad)
        return 1 if failed else 0
    finally:
        proc.terminate()
        try:
            proc.wait(5)
        except Exception:
            proc.kill()
        srv.shutdown()
        shutil.rmtree(tmp, ignore_errors=True)


def drag(c, x0, y0, x1, y1, steps=12, mods=0):
    """Mouse drag through CDP (real pointer events in the page)."""
    c.call('Input.dispatchMouseEvent', {'type': 'mouseMoved', 'x': x0, 'y': y0, 'modifiers': mods})
    c.call('Input.dispatchMouseEvent', {'type': 'mousePressed', 'x': x0, 'y': y0, 'button': 'left', 'clickCount': 1, 'modifiers': mods})
    for k in range(1, steps + 1):
        c.call('Input.dispatchMouseEvent', {'type': 'mouseMoved', 'x': x0 + (x1 - x0) * k / steps, 'y': y0 + (y1 - y0) * k / steps, 'button': 'left', 'buttons': 1, 'modifiers': mods})
        c.pump(0.02)
    c.call('Input.dispatchMouseEvent', {'type': 'mouseReleased', 'x': x1, 'y': y1, 'button': 'left', 'clickCount': 1, 'modifiers': mods})
    c.pump(0.4)


def ui_tests(c, base):
    """Image drag in the real UI: 2D bar drag, 3D image drag, 3D wheel zoom (plan image-drag 6)."""
    ok_all = True
    def check(name, cond, info=''):
        nonlocal ok_all
        print(('ok   ' if cond else 'FAIL ') + 'ui: ' + name + ('' if cond else f'  [{info}]'))
        ok_all = ok_all and bool(cond)
    pose = "(() => { const p = __planner.doc().projectors.find(x => x.name === 'N'), r = __planner.plan.rects && __planner.plan.rects.get(p.id); return [p.x, p.y, p.height, p.yaw, p.pitch, r && r.surface, r && Math.round(r.w)] })()"
    c.log = []
    c.open(base + PLANNER + '#example=rig&sel=N&view=split', 1280, 860)
    if not c.wait_for('window.__plannerReady === true && window.__plannerIdle === true', 60):
        check('planner ready', False); return False
    c.pump(1.0)
    # 2D: grab the middle of N's wall bar and drag it 1 m along the wall.
    g = c.eval("""(() => { const P = __planner.plan, d = __planner.doc(), p = d.projectors.find(x => x.name === 'N'), r = P.rects.get(p.id), b = P.barPts(r),
      q = b.at(r.cu), q2 = b.at(r.cu - 100), cr = P.c.getBoundingClientRect(); return { x: cr.left + q.x, y: cr.top + q.y, x2: cr.left + q2.x, y2: cr.top + q2.y, k: P.k } })()""")
    p0, u0 = c.eval(pose), c.eval('__planner.undoDepth()')
    drag(c, g['x'], g['y'], g['x2'], g['y2'])
    p1 = c.eval(pose)
    moved = ((p1[0] - p0[0]) ** 2 + (p1[1] - p0[1]) ** 2) ** 0.5
    check('2D bar drag moves the projector ~1 m', abs(moved - 100) < 12, f'{p0} -> {p1}')
    check('2D bar drag keeps height and angles', abs(p1[2] - p0[2]) < 0.5 and p1[3] == p0[3] and p1[4] == p0[4], f'{p0} -> {p1}')
    check('2D drag = one undo step', c.eval('__planner.undoDepth()') == u0 + 1)
    # 3D: deselect (the selected device's gizmo has priority and may sit in front of the image),
    # then drag N's image centre 120 px to the side; the drag selects N.
    for t_ in ('keyDown', 'keyUp'):
        c.call('Input.dispatchKeyEvent', {'type': t_, 'key': 'Escape', 'code': 'Escape', 'windowsVirtualKeyCode': 27})
    c.pump(0.3)
    g3 = c.eval("""(() => { const S = __planner.scene, d = __planner.doc(), p = d.projectors.find(x => x.name === 'N'), r = S.rects.get(p.id)
      if (!r) return null
      const cam = S.camera, v = { x: r.centre.x, y: r.centre.y, z: r.centre.z }, cr = S.renderer.domElement.getBoundingClientRect()
      const q = new cam.position.constructor(v.x, v.y, v.z).project(cam)
      return { x: cr.left + (q.x + 1) / 2 * cr.width, y: cr.top + (1 - q.y) / 2 * cr.height, w: cr.width } })()""")
    check('3D image visible', g3 is not None)
    if g3:
        p0 = c.eval(pose)
        drag(c, g3['x'], g3['y'], g3['x'] + 40, g3['y'])
        p1 = c.eval(pose)
        check('3D image drag moves the projector', abs(p1[0] - p0[0]) + abs(p1[1] - p0[1]) > 20, f'{p0} -> {p1}')
        check('3D image drag keeps angles', p1[3] == p0[3] and p1[4] == p0[4], f'{p0} -> {p1}')
        check('3D image drag keeps the size', abs(p1[6] - p0[6]) <= 2, f'{p0} -> {p1}')
        # Keep dragging past the east end: the image goes round the corner, the projector turns 90°.
        # (Deselect first so the gizmo of the selected projector doesn't take the press.)
        for t_ in ('keyDown', 'keyUp'):
            c.call('Input.dispatchKeyEvent', {'type': t_, 'key': 'Escape', 'code': 'Escape', 'windowsVirtualKeyCode': 27})
        c.pump(0.3)
        drag(c, g3['x'] + 40, g3['y'], g3['x'] + 400, g3['y'], steps=30)
        p2 = c.eval(pose)
        check('3D drag round the corner turns the projector', p2[5] != p1[5] and abs(abs(p2[3] - p1[3]) - 90) < 1 and abs(p2[6] - p1[6]) <= 3, f'{p1} -> {p2}')
        c.call('Input.dispatchKeyEvent', {'type': 'keyDown', 'key': 'z', 'code': 'KeyZ', 'windowsVirtualKeyCode': 90, 'modifiers': 2})
        c.call('Input.dispatchKeyEvent', {'type': 'keyUp', 'key': 'z', 'code': 'KeyZ', 'windowsVirtualKeyCode': 90, 'modifiers': 2})
        c.pump(0.6)
        check('undo restores the pose before the drag', c.eval(pose)[:5] == p1[:5], f'{c.eval(pose)} vs {p1}')
        check('3D image drag selects the projector', c.eval("(() => { const n = __planner.doc().projectors.find(x => x.name === 'N'); return __planner.scene.st.sel && __planner.scene.st.sel.id === n.id })()"))
        # Wheel over the selected image: zoom out (bigger image → projector farther from the wall).
        g3 = c.eval("""(() => { const S = __planner.scene, d = __planner.doc(), p = d.projectors.find(x => x.name === 'N'), r = S.rects.get(p.id), cam = S.camera, cr = S.renderer.domElement.getBoundingClientRect()
          const q = new cam.position.constructor(r.centre.x, r.centre.y, r.centre.z).project(cam); return { x: cr.left + (q.x + 1) / 2 * cr.width, y: cr.top + (1 - q.y) / 2 * cr.height, w: r.w } })()""")
        for _ in range(4):
            c.call('Input.dispatchMouseEvent', {'type': 'mouseWheel', 'x': g3['x'], 'y': g3['y'], 'deltaX': 0, 'deltaY': -120})
            c.pump(0.05)
        c.pump(0.8)
        w1 = c.eval("(() => { const S = __planner.scene, p = __planner.doc().projectors.find(x => x.name === 'N'); return S.rects.get(p.id).w })()")
        check('3D wheel enlarges the image', w1 > g3['w'] * 1.3, f"{g3['w']:.0f} -> {w1:.0f}")
    # B1-B2: a pillar in front of N's image is lit, in the simulation and on its 3D faces.
    c.eval("""(() => { const d = JSON.parse(JSON.stringify(__planner.doc())), p = d.projectors.find(x => x.name === 'N'), r = __planner.plan.rects.get(p.id)
      d.obstacles.push({ id: 'testpil', kind: 'pillar', shape: 'rect', x: r.centre.x, y: (r.centre.y + p.y) / 2, w: 30, d: 30, zmin: 0, zmax: d.room.height }); __planner.commit(d); return 1 })()""")
    c.wait_for('window.__plannerIdle === true', 30); c.pump(1.5)
    lit = c.eval("""(() => { let n = 0; __planner.scene.obsG.traverse(m => { const u = m.userData; if (u.objSurf === 'ob:testpil:side' && u.canvas) {
      const g = u.canvas.getContext('2d'), px = g.getImageData(0, 0, u.canvas.width, u.canvas.height).data; for (let i = 0; i < px.length; i += 4) if (px[i] + px[i + 1] + px[i + 2] > 200) n++ } }); return n })()""")
    check('pillar in front of an image shows its light in 3D', lit > 20, lit)
    # Every projector is still inside the room after all the drags.
    check('all projectors inside the room', c.eval("(() => { const d = __planner.doc(); return d.projectors.every(p => __planner.plan.rects.get(p.id)) })()"))
    bad = [l for l in c.log if l.startswith('EXCEPTION') or l.startswith('console.error')]
    check('no page errors during drags', not bad, ' | '.join(bad)[:400])
    return ok_all


# name, width, height, mobile, location hash (#example=..., #view=..., #heat=...)
SHOTS = [
    ('desk-empty', 1280, 860, False, '#reset'),
    ('phone-empty', 390, 844, True, '#reset'),
    ('desk-lroom', 1280, 860, False, '#example=lroom'),
    ('desk-rig', 1280, 860, False, '#example=rig'),
    ('phone-rig', 390, 844, True, '#example=rig'),
    ('desk-rig-lux', 1280, 860, False, '#example=rig&heat=lux'),
    ('desk-rig-kinect-v2', 1280, 860, False, '#example=rig&heat=sensors&kinect=v2'),
    ('desk-rig-results', 1280, 860, False, '#example=rig&tab=results'),
    ('desk-basement', 1280, 860, False, '#example=basement'),
    ('desk-rig-device', 1280, 860, False, '#example=rig&sel=N'),
    ('desk-rig-kinect', 1280, 860, False, '#example=rig&sel=K-N'),
    ('desk-picker', 1280, 860, False, '#example=rig&pick=projector'),
    ('phone-rig-device', 390, 844, True, '#example=rig&sel=N'),
    ('desk-rig-dots', 1280, 860, False, '#example=rig&dots=1&lines=none'),
    ('desk-rig-lines-all', 1280, 860, False, '#example=rig&lines=all'),
]

if __name__ == '__main__':
    sys.exit(main())
