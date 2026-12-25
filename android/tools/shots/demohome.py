"""The demo homes of the public pictures (README, site): no real home, name, address or photo is ever in one.

    python3 demohome.py one|living|house [port]     serve one of them: the web UI against a pretend home
Uses the web tests' pretend unit (src/test/web/mockunit.py) with other rooms and names in it."""
import importlib.machinery, importlib.util, json, os, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
WEB = os.path.join(HERE, '..', '..', 'agent', 'src', 'test', 'web')

COLOURS = ['#ff00b4', '#00a52d', '#ff5a00', '#00c3ff', '#f0b42d', '#d2ff00', '#7878e1', '#1ef0d2']   # core ProjectorColors.WALLS

# name, surface, row, col, what is plugged into it
HOMES = {
    'one': [('Bedroom', [('Bedroom', 'front', 0, 0, ())])],
    'living': [('Living room', [('Left', 'left', 0, 0, ()), ('Front', 'front', 0, 0, ('kinect',)), ('Right', 'right', 0, 0, ())])],
    'house': [('Living room', [('Left', 'left', 0, 0, ()), ('Front left', 'front', 0, 0, ('kinect', 'pad', 'sound51')), ('Front right', 'front', 0, 1, ()),
                               ('Right', 'right', 0, 0, ()), ('Back', 'back', 0, 0, ())]),
              ('Playroom', [('Wall', 'front', 0, 0, ()), ('Ceiling', 'ceiling', 0, 0, ())])],
}
NET = {'left': (0, 9, 16, 9), 'front': (16, 9, 32, 9), 'right': (48, 9, 16, 9), 'back': (64, 9, 32, 9), 'ceiling': (16, 0, 32, 9), 'floor': (16, 18, 32, 9)}
SCENES = {'one': 'snowglobe', 'living': 'timemachine', 'house': 'timemachine'}
# The menu, as the launcher gives it: id, name, hint, icon.
MENU = [('calm', 'Calm', [('travellers', 'Travellers', 'Points of light drifting from wall to wall', 'spark'), ('snowglobe', 'Snow Globe', "A Romanian winter village inside a snow globe", 'snowflake'),
                          ('gallery', 'Gallery', 'Art exhibitions on your walls', 'frame'), ('jungle', 'Jungle', 'Photographic tropical plants in the dark', 'waves'), ('windows', 'Windows', 'Live cameras as windows on the walls', 'window')]),
        ('discover', 'Discover', [('sun', 'Sun', 'The real Sun, turning and erupting', 'sun'), ('moon', 'Moon & sky', 'The Moon in its phases, among the stars', 'moon'), ('archeology', 'Archaeology', 'Museum pieces at their real size', 'vase')]),
        ('create', 'Create', [('vms', 'VMS-1', 'A drum machine, a bass and a sampler', 'instrument'), ('sampler', 'Sampler', 'Sixteen creatures that sing what you record', 'instrument')]),
        ('play', 'Play', [('timemachine', 'Time machine', 'Fly the room to another age', 'spark'), ('pong', 'Pong', 'Two players, no controllers', 'pong'), ('paint', 'Light painting', 'Paint with light, with your hands', 'brush')]),
        ('party', 'Party', [('music', 'Music visuals', 'Every wall moves with the music', 'music')])]


def plan(walls):
    """The living room as the Planner draws it: 6.2 x 5.2 m, a projector on each wall, the sofa in the middle."""
    P = {'Left': ('hy300', 330, 250, 225, 180), 'Front left': ('hy450max', 170, 275, 215, 90), 'Front right': ('hy450max', 450, 275, 215, 90), 'Right': ('hy300', 290, 270, 225, 0), 'Back': ('hy300', 310, 235, 225, -90)}
    return {'format': 'polyorama.room3d', 'version': 2, 'name': 'Living room', 'room': {'height': 260, 'corners': [{'x': 0, 'y': 0}, {'x': 620, 'y': 0}, {'x': 620, 'y': 520}, {'x': 0, 'y': 520}]},
            'openings': [{'kind': 'door', 'wall': 0, 'offset': 40, 'width': 90, 'sill': 0, 'height': 205}],
            'projectors': [dict(name=w['name'], model=P[w['name']][0], x=P[w['name']][1], y=P[w['name']][2], height=P[w['name']][3], mount='hang', yaw=P[w['name']][4], pitch=0, flip=True,
                                unit=w['unit_id'], color=w['color']) for w in walls if w['name'] in P],
            'sensors': [{'name': 'Kinect', 'model': 'kinect_v1', 'x': 310, 'y': 505, 'height': 215, 'mount': 'hang', 'flip': True, 'yaw': -90, 'pitch': -35}],
            'obstacles': [{'kind': 'person', 'shape': 'circle', 'x': 250, 'y': 330, 'r': 25, 'zmin': 0, 'zmax': 175, 'facing': 90}, {'kind': 'person', 'shape': 'circle', 'x': 370, 'y': 345, 'r': 22, 'zmin': 0, 'zmax': 130, 'facing': 90}],
            'settings': {'viewer': {'x': 310, 'y': 200, 'z': 160}, 'front': 2, 'placed': [w['unit_id'] for w in walls]}}


def _load(name):
    path = os.path.join(WEB, name + '.py'); loader = importlib.machinery.SourceFileLoader(name, path)
    m = importlib.util.module_from_spec(importlib.util.spec_from_loader(name, loader)); loader.exec_module(m); return m


def furnish(mock, home):
    """Puts [home] into the pretend unit [mock]."""
    rooms, walls, plugged, n = [], [], {}, 0
    for r, (room, projectors) in enumerate(HOMES[home]):
        rid = 'main' if r == 0 else 'room%d' % (r + 1); units = []
        for name, surface, row, col, extra in projectors:
            u = 'u%d' % (n + 1); units.append(u); plugged[u] = extra
            walls.append({'unit_id': u, 'name': name, 'wall': n, 'addr': '10.0.0.%d:8400' % (11 + n), 'online': True, 'unit': 'self' if n == 0 else u,
                          'version': '2026.12.24', 'room': rid, 'color': COLOURS[n] if surface not in ('ceiling', 'floor') else '#ffffff', 'surface': surface, 'row': row, 'col': col,
                          'cams': ['kinect'] if 'kinect' in extra else [], 'interactive': True, 'guard': 'ok', 'self': n == 0, 'connected': True})
            n += 1
        rooms.append({'id': rid, 'name': room, 'projectors': len(units), 'online': len(units), 'units': units})
    main = [w for w in walls if w['room'] == 'main']
    projectors = []
    for w in main:
        x, y, W, H = NET[w['surface']]
        projectors.append({'unit_id': w['unit_id'], 'number': w['wall'] + 1, 'name': w['name'], 'online': True, 'surface': w['surface'], 'row': 0, 'col': w['col'], 'rotation': 0, 'pin_kind': None,
                           'pin_rotation': None, 'width_cm': 0, 'detect': True, 'detected': None, 'net': {'x': x + 16 * w['col'], 'y': y, 'w': 16, 'h': 9}, 'slice': None,
                           'picture': {'x': 16 * len(projectors), 'y': 0, 'w': 16, 'h': 9}, 'alignment': 'easy'})
    mock.WALLS[:] = walls
    mock.ROOM.update(room_name=rooms[0]['name'], rooms=[{k: r[k] for k in ('id', 'name', 'projectors')} for r in rooms], order=[w['unit_id'] for w in main], projectors=projectors)
    mock.ROOM['advanced']['faces_on'] = {w['unit_id']: [] for w in main}
    F = mock.FIX; scene = SCENES[home]
    lamp = {'on': True, 'off': False, 'standby': False, 'reason': 'on: remote key'}
    F['/api/info'].update(name=walls[0]['name'], version='2026.12.24')
    F['/api/cluster'] = {'cluster_id': 'demo', 'clustered': n > 1, 'live': list(range(n)), 'active': 0, 'walls': walls}
    F['/api/cluster/members'] = {'members': walls, 'candidates': []}
    F['/api/cluster/state'] = {'members': [dict(w, status={'power': {'interactive': True}, 'guard': {'state': 'ok'}, 'lamp': lamp, 'version': '2026.12.24'},
                                                telemetry={'t_ms': int(time.time() * 1000), 'cpu_c': 52 + i % 4, 'temps': {'cpu': 52 + i % 4}, 'power': {'lamp_on': True, 'interactive': True}}) for i, w in enumerate(walls)]}
    F['/api/rooms'] = {'rooms': rooms, 'self_room': 'main'}
    F['/api/remote/room'] = {'unit': 'u1', 'wall': 0, 'clustered': n > 1, 'running': scene, 'overlay': 'scene', 'menu': False, 'target': 0, 'active': 0,
                             'units': [{'unit': w['unit_id'], 'wall': w['wall'], 'name': w['name'], 'accent': w['color'], 'cams': w['cams'], 'online': True, 'active': w['wall'] == 0,
                                        'target': w['wall'] == 0, 'lamp': lamp, 'front': True, 'app': '', 'app_label': ''} for w in walls]}
    kinect = any('kinect' in e for e in plugged.values())
    F['/api/catalog'] = {'unit': 'u1', 'wall': 0, 'running': scene, 'apps': [], 'moods': [{'id': i, 'label': l, 'items': [x[0] for x in items]} for i, l, items in MENU],
                         'items': [{'id': i, 'label': l, 'hint': h, 'icon': ic, 'kind': 'scene', 'mood': m, 'placement': 'room', 'running': i == scene, 'settings': [],
                                    **({'off': True, 'reason': 'Connect a Kinect'} if i in ('pong', 'paint') and not kinect else {})} for m, _, items in MENU for i, l, h, ic in items]}
    F['/api/telemetry'] = {'cpu_c': 53, 'temps': {'cpu': 53}, 'power': {'lamp_on': True, 'interactive': True}}
    if home == 'house':
        mock.Unit.state['/api/room/plan'] = {'room': 'main', 'rev': 1, 'saved_ms': 0, 'by': 'Left', 'doc': plan(main)}
        U = mock.SOUND['units']; U[:] = [{'unit': 'u2', 'name': 'Front left', 'online': True, 'feeds': [], 'route': 'usb', 'engine': {'state': 'on'}, 'receiver': {'state': 'on', 'cycles': 400, 'cpu_pct': 1.2},
                                          'outputs': [{'id': 9, 'type': 'usb_device', 'name': 'USB sound card', 'channels': [2, 6, 8], 'usable_as': 'usb'}]}]
        for i, s in enumerate(mock.SOUND['setup']['speakers']): s['feed'] = {'unit': 'u2', 'out': 'usb', 'index': i}
        mock.SOUND['stored'] = True
    c = mock.Unit.conn
    pads = [{'addr': 'AA:00:00:00:00:05', 'name': 'SMC-PAD', 'kind': 'midi', 'state': 'connected', 'detail': None, 'connected': True, 'unit': 'u1', 'also': [], 'roams': True, 'protected': False}]
    c['devices'] = pads if home == 'house' else []
    c['address'] = {k: '' for k in c['address']}; c['key'] = {k: False for k in c['key']}
    c['units'] = {s: {w['unit_id']: 'not_set' for w in walls} for s in c['units']}
    mock.Unit.camera_units = {u for u, e in plugged.items() if 'kinect' in e}
    mock.Unit.member_names, mock.Unit.member_rooms = {}, {w['unit_id']: w['room'] for w in walls}
    return mock


def start(home, port=0):
    """Serves the web UI of this checkout for [home]; returns its address."""
    run = _load('run'); mock = furnish(run.mockunit if hasattr(run, 'mockunit') else _load('mockunit'), home)
    p = run.planner_run.free_port(); mock.start(p)
    return run, run.serve_ui('http://127.0.0.1:%d' % p)


if __name__ == '__main__':
    _, base = start(sys.argv[1] if len(sys.argv) > 1 else 'house'); print(base, flush=True)
    while True: time.sleep(3600)
