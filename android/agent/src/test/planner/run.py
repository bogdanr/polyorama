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
        end = time.time() + secs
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
        end = time.time() + timeout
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
]

if __name__ == '__main__':
    sys.exit(main())
