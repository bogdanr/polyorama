"""A pretend projector for the web UI tests (one-app plan): the API answers a two-wall home needs to
draw every page. Not a simulator: edits are accepted and change only what the tests look at
(the room plan, presets). Stdlib only."""
import http.server, json, threading, time

ROOM = {
    'rev': 3, 'encoded': 'v1;main', 'configured': True, 'room_id': 'main', 'room_name': 'Living room',
    'rooms': [{'id': 'main', 'name': 'Living room', 'projectors': 2}], 'self': 'u1', 'setup': None, 'order': ['u1', 'u2'],
    'advanced': {'summary': None, 'features': [], 'calibs': [], 'faces_on': {'u1': [], 'u2': []}},
    'surfaces': {'left': {'x': 0, 'y': 9, 'w': 16, 'h': 9}, 'front': {'x': 16, 'y': 9, 'w': 32, 'h': 9}, 'right': {'x': 48, 'y': 9, 'w': 16, 'h': 9},
                 'back': {'x': 64, 'y': 9, 'w': 32, 'h': 9}, 'ceiling': {'x': 16, 'y': 0, 'w': 32, 'h': 9}, 'floor': {'x': 16, 'y': 18, 'w': 32, 'h': 9}},
    'projectors': [
        {'unit_id': 'u1', 'number': 1, 'name': 'Left', 'online': True, 'surface': 'front', 'row': 0, 'col': 0, 'rotation': 0, 'pin_kind': None,
         'pin_rotation': None, 'width_cm': 0, 'detect': True, 'detected': None, 'net': {'x': 16, 'y': 9, 'w': 16, 'h': 9}, 'slice': None,
         'picture': {'x': 0, 'y': 0, 'w': 16, 'h': 9}, 'alignment': 'easy'},
        {'unit_id': 'u2', 'number': 2, 'name': 'Right', 'online': True, 'surface': 'front', 'row': 0, 'col': 1, 'rotation': 0, 'pin_kind': None,
         'pin_rotation': None, 'width_cm': 0, 'detect': True, 'detected': None, 'net': {'x': 32, 'y': 9, 'w': 16, 'h': 9}, 'slice': None,
         'picture': {'x': 16, 'y': 0, 'w': 16, 'h': 9}, 'alignment': 'easy'},
    ],
}
WALLS = [
    {'unit_id': 'u1', 'name': 'Left', 'wall': 0, 'addr': '10.0.0.11:8400', 'online': True, 'unit': 'self', 'version': '0.1-agent-test', 'room': 'main'},
    {'unit_id': 'u2', 'name': 'Right', 'wall': 1, 'addr': '10.0.0.12:8400', 'online': True, 'unit': 'u2', 'version': '0.1-agent-test', 'room': 'main'},
]
FIX = {
    '/api/info': {'unit_id': 'u1', 'name': 'Left', 'app': 'Polyorama', 'version': '0.1-agent-test', 'api_version': 9, 'cluster_id': 'c-test', 'auth': {'pin_set': False}},
    '/api/cluster': {'walls': WALLS},
    '/api/cluster/state': {'members': [{'unit_id': w['unit_id'], 'online': True, 'telemetry': None} for w in WALLS]},
    '/api/cluster/members': {'members': WALLS, 'candidates': []},
    '/api/rooms': {'rooms': [{'id': 'main', 'name': 'Living room', 'projectors': 2, 'online': 2, 'units': ['u1', 'u2']}], 'self_room': 'main'},
    '/api/actions': {'actions': []},
    '/api/presets': {'presets': []},
    '/api/room': ROOM,
    '/api/room/history': {'entries': []},
    '/api/settings': {'settings': [], 'tree': [], 'tools': []},
    '/api/art': {'collections': []},
    '/api/moods': {'unit': 'Left', 'moods': [], 'engine': 1},
    '/api/immich': {'configured': False},
    '/api/immich/collections': {'collections': []},
    '/api/music': {'visuals': [], 'groups': ['all', 'favs'], 'changes': ['off', 'track'], 'change': 'off', 'favs': [], 'running': False},
    '/api/journey': {'stories': []},
    '/api/light': {'on': True, 'brightness': 200, 'rgb': 0xFFB54A, 'mask': 'rays', 'fade_ms': 1200, 'transition': 'fade', 'content': '',
                   'masks': [{'id': 'glow', 'name': 'Glow', 'kind': 'procedural'}, {'id': 'rays', 'name': 'Rays', 'kind': 'shader', 'animated': True}],
                   'transitions': ['fade', 'sweep', 'wave'], 'max_fade_ms': 5000, 'scenes': ['sun', 'moon']},
    '/api/remote/room': {'walls': [], 'target': 'u1'},
    '/api/media': {},
    '/api/net': {},
    '/api/net/incidents': {'incidents': []},
    '/api/history': {'now_ms': 0, 'samples': []},
    '/api/auth': {'ok': True, 'tokens': []},
    '/api/launcher': {'wall': 0, 'lang': 'en'},
    '/api/telemetry': {},
    '/api/catalog': {'scenes': []},
}
SPEAKERS = [('FL', -30), ('FR', 30), ('C', 0), ('LFE', 0), ('RL', -110), ('RR', 110)]
SOUND = {
    'room': 'main', 'stored': False, 'sounds': ['thunder', 'boom', 'whoosh', 'heartbeat', 'chime', 'pink', 'tone'],
    'channels': [c for c, _ in SPEAKERS],
    'setup': {'format': 'polyorama.sound', 'speakers': [{'ch': c, 'on': True, 'az': a, 'dist': 2.5, 'trim': 0, 'invert': False, 'feed': None} for c, a in SPEAKERS],
              'crossover': 120, 'lfe': 0, 'master': -6, 'music': 'wide', 'by': '', 'ms': 0},
    'units': [
        {'unit': 'u1', 'name': 'Left', 'online': True, 'feeds': [], 'route': 'speaker', 'engine': {'state': 'off'},
         'outputs': [{'id': 2, 'type': 'speaker', 'name': 'HY300', 'channels': [2], 'usable_as': None},
                     {'id': 9, 'type': 'usb_device', 'name': 'USB Sound Device', 'channels': [2, 6, 8], 'usable_as': 'usb'}]},
        {'unit': 'u2', 'name': 'Right', 'online': True, 'feeds': [], 'route': 'speaker', 'engine': {'state': 'off'},
         'outputs': [{'id': 2, 'type': 'speaker', 'name': 'HY300', 'channels': [2], 'usable_as': None}]},
    ],
}
FIX['/api/audio/room'] = SOUND


class Unit(http.server.BaseHTTPRequestHandler):
    state = {}

    def log_message(self, *a):
        pass

    def _json(self, obj, code=200):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _path(self):
        p = self.path.split('?', 1)[0]
        if p.startswith('/api/u/'):            # relayed to another member: same answers
            p = '/' + p.split('/', 4)[4]
        return p

    def do_GET(self):
        p = self._path()
        if p == '/api/events':
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.end_headers()
            self.wfile.write(b'retry: 5000\n\n')
            self.wfile.flush()
            time.sleep(1)
            return
        if p in self.state:
            return self._json(self.state[p])
        if p == '/api/room/plan':
            return self._json({'error': 'no plan for this room yet'}, 404)
        if p in FIX:
            return self._json(FIX[p])
        if p.endswith('.jpg'):
            self.send_response(404); self.end_headers(); return
        return self._json({})

    def do_POST(self):
        p = self._path()
        n = int(self.headers.get('Content-Length') or 0)
        body = json.loads(self.rfile.read(n) or b'{}') if n else {}
        Unit.posts.append((p, body))
        if p == '/api/room/plan':
            doc = body.get('doc')
            rev = (self.state.get('/api/room/plan') or {}).get('rev', 0) + 1
            self.state['/api/room/plan'] = {'rev': rev, 'doc': doc, 'room': 'main'}
            return self._json({'ok': True, 'rev': rev})
        if p == '/api/audio/room':
            room = dict(self.state.get(p) or SOUND)
            room['setup'] = json.loads(body['setup']) if isinstance(body.get('setup'), str) else body.get('setup')
            room['stored'] = True
            self.state[p] = room
            return self._json(room)
        if p in ('/api/audio/test', '/api/audio/fx'):
            return self._json({'ok': True, 'units': {'u1': '1'}})
        if p == '/api/presets':
            self.state['/api/presets'] = {'presets': body.get('presets', [])}
        return self._json({'ok': True})


Unit.posts = []


def start(port):
    srv = http.server.ThreadingHTTPServer(('127.0.0.1', port), Unit)
    srv.daemon_threads = True
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv
