"""A pretend projector for the web UI tests (one-app plan): the API answers a two-wall home needs to
draw every page. Not a simulator: edits are accepted and change only what the tests look at
(the room plan, presets). Stdlib only."""
import http.server, json, os, threading, time, urllib.parse, base64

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
    # Sport (plan sport-v1): an adult with two sessions, a child who only plays.
    '/api/sport': {'camera': True, 'accents': ['#3FD8E8', '#F2A93B', '#E85D9E', '#8BD45A', '#A98BF0', '#F0745A'], 'wall': {'open': False, 'who': None, 'screen': ''},
                   'gear': {'hand': [2.5, 3.5, 4.5, 5.5, 7], 'vest': [], 'bar': [], 'band': False, 'adjust': False},
                   'people': [{'id': 'adt1abcd', 'name': 'Dan', 'accent': 3, 'kind': 'adult', 'height': 174, 'jump_cm': 31.4,
                               'today': {'mode': 'beat', 'why': 'rested', 'minutes': 14, 'away_days': 2},
                               'exercises': [{'group': 'legs', 'id': 'squat', 'best': 21, 'expected': [18, 22], 'in_2_weeks': [20, 25]}, {'group': 'pull', 'id': 'row', 'kg': '2 × 10 kg', 'best': 12, 'expected': [11, 13], 'in_2_weeks': None}, {'group': 'push', 'id': 'push', 'kg': '', 'best': 11, 'expected': [10, 12], 'in_2_weeks': None}],
                               'sessions': [{'id': 1766000000000, 'mode': 'beat', 'minutes': 14, 'effort': 8, 'jump_cm': 31.4, 'sets': [{'id': 'squat', 'reps': [15, 17, 21]}, {'id': 'push', 'reps': [8, 9, 11]}, {'id': 'row', 'kg': '2 × 10 kg', 'reps': [10, 10, 12]}]},
                                            {'id': 1765800000000, 'mode': 'test', 'minutes': 9, 'effort': None, 'jump_cm': 30.1, 'sets': [{'id': 'squat', 'reps': [19]}]}]},
                              {'id': 'kid1abcd', 'name': 'Ana', 'accent': 0, 'kind': 'child', 'height': 118, 'jump_cm': None, 'today': None, 'exercises': None, 'sessions': []}]},
    '/api/learn': {'children': [{'id': 'kid1abcd', 'name': 'Ana', 'grade': 1, 'accent': 0, 'daily': 15, 'cap': 40, 'preview': False, 'heights': 2, 'height': 193,
                                 'today': {'minutes': 6, 'rounds': 2, 'points': 13}, 'next': ['add20', 'line20'],
                                 'skills': [{'id': 'add20', 'title': 'Adunări peste 10', 'format': 'pick', 'state': 'learning', 'answers': 24, 'right': 19, 'recent': 0.8},
                                            {'id': 'line20', 'title': 'Drumul până la 20', 'format': 'walk', 'state': 'new', 'answers': 0, 'right': 0, 'recent': None}],
                                 'days': [{'day': '2026-11-%02d' % d, 'minutes': d % 4 * 5, 'rounds': d % 3, 'answers': 8, 'right': 6} for d in range(1, 15)],
                                 'typing': None}],
                   'programs': ['ro-en8-2027'], 'romanian': False,
                   # Tastez (plan typing-v1): a guest who typed their name on a wall
                   'guests': [{'id': 'gst1abcd', 'name': 'Mara', 'accent': 2, 'since': 1765400000000, 'last': 1765450000000, 'typing': None}],
                   'packs': [{'id': 'voice', 'state': 'preview'}, {'id': 'read', 'state': 'preview'}, {'id': 'problems', 'state': 'preview'}, {'id': 'typing', 'state': 'preview'}, {'id': 'exam', 'state': 'preview'}],
                   'voice': {'kept': 12, 'kept_kb': 900, 'spoken': 3, 'fono': None, 'last_error': None},
                   'wall': {'open': False, 'child': None, 'screen': ''},
                   'accents': ['#3FD8E8', '#FFB54A', '#FF5CA8', '#A6E86B', '#A88BFF', '#5A9BFF']},
    '/api/light': {'on': True, 'brightness': 200, 'rgb': 0xFFB54A, 'mask': 'rays', 'fade_ms': 1200, 'transition': 'fade', 'content': '',
                   'masks': [{'id': 'glow', 'name': 'Glow', 'kind': 'procedural'}, {'id': 'rays', 'name': 'Rays', 'kind': 'shader', 'animated': True}],
                   'transitions': ['fade', 'sweep'], 'max_fade_ms': 5000, 'scenes': ['sun', 'moon']},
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
# Populated fixtures exercise the paths hidden by the old empty-library smoke tests.
FIX['/api/catalog'] = {
    'unit': 'u1', 'wall': 0, 'running': 'ghosts', 'apps': [{'slot': 0, 'package': 'example.player', 'label': 'Player'}],
    'moods': [{'id': 'calm', 'label': 'Calm', 'items': ['ghosts', 'cemetery', 'sun']}, {'id': 'play', 'label': 'Play', 'items': ['pong']}],
    'items': [
        {'id': 'ghosts', 'label': 'Ghosts', 'hint': 'Curious spirits follow the room.', 'kind': 'scene', 'icon': 'ghost', 'mood': 'calm', 'placement': 'room', 'running': True,
         'settings': [{'key': 'look', 'value': 'soft', 'options': ['soft', 'bold']}]},
        {'id': 'cemetery', 'label': 'Cemetery', 'hint': 'Moonlit stones and passing ghosts.', 'kind': 'scene', 'icon': 'grave', 'mood': 'calm', 'placement': 'room', 'settings': []},
        {'id': 'sun', 'label': 'Sun', 'hint': 'Explore our nearest star.', 'kind': 'scene', 'icon': 'sun', 'mood': 'calm', 'placement': 'room', 'settings': []},
        {'id': 'pong', 'label': 'Pong', 'hint': 'Play together with a Kinect.', 'kind': 'game', 'icon': 'pong', 'mood': 'play', 'placement': 'camera', 'settings': [], 'off': True, 'reason': 'Connect a Kinect'},
        {'id': 'app:0', 'slot': 0, 'label': 'Player', 'hint': 'On the selected projector', 'kind': 'app', 'icon': 'real', 'mood': 'apps', 'placement': 'projector', 'settings': []},
    ],
}
FIX['/api/actions'] = {'actions': [{'id': 'scene.ghosts', 'kind': 'scene', 'label': 'scene_ghosts', 'icon': 'GHOST', 'params': [{'key': 'look', 'label': 'Look', 'options': ['soft', 'bold'], 'labels': ['Soft', 'Bold'], 'default': 'soft'}]}]}
FIX['/api/remote/room'] = {'unit': 'u1', 'running': 'ghosts', 'target': 0, 'active': 0, 'units': [
    {'unit': w['unit_id'], 'wall': w['wall'], 'name': w['name'], 'online': True, 'lamp': {'on': True}, 'front': True} for w in WALLS]}
FIX['/api/immich'] = {'configured': True, 'key_set': True, 'key_hint': 'test'}
FIX['/api/immich/people'] = {'people': [{'id': 'person-test', 'name': 'Sample Person'}]}
FIX['/api/immich/collections'] = {'slots': ['c1', 'c2'], 'collections': [{'slot': 'c1', 'name': 'Family', 'people': ['person-test'], 'mode': 'any', 'fav': False, 'otd': False}], 'exclude_people': []}
FIX['/api/immich/collection'] = {'photos': 12}
FIX['/api/art'] = {'collections': [{'id': 'sample', 'slot': 'a1', 'title': 'Sample collection', 'items': 3, 'cached': 3, 'built_in': True, 'curator': 'Demo'},
    {'id': 'light-paintings', 'slot': 'a2', 'title': 'Light paintings', 'items': 2, 'cached': 2, 'curator': 'Polyorama'}]}
# Light painting PK7: the saved paintings, kept by the Kinect wall (u2).
FIX['/api/games/paint/paintings'] = {'unit': 'u1', 'trash': [], 'paintings': [
    {'unit': 'u2', 'file': 'paint-20261212-210854.png', 'title': 'Untitled', 'year': '2026', 'image': '/api/u/u2/api/games/paint/art/paint-20261212-210854.png'},
    {'unit': 'u2', 'file': 'paint-20260824-130814.png', 'title': 'Study', 'year': '2026', 'image': '/api/u/u2/api/games/paint/art/paint-20260824-130814.png'}]}
FIX['/api/music'] = {'visuals': [{'file': 'river.milk', 'title': 'River', 'mood': 'calm', 'fav': False, 'thumb': True}, {'file': 'stars.milk', 'title': 'Stars', 'mood': 'flow', 'fav': True, 'thumb': False}],
    'groups': ['all', 'favs', 'calm', 'flow'], 'group': 'all', 'changes': ['off', 'track'], 'change': 'off', 'favs': ['stars.milk'], 'running': False}
def video_fixture(file, extra):
    def clip(name):
        return {'file': name, 'name': name[:-4], 'title': name[:-4].replace('-', ' ').title(), 'duration': 120, 'start': 0, 'end': 0, 'loop': 'off', 'audio': False, 'width': 1920, 'height': 1080, 'crop': {'x0': 0, 'y0': 0, 'x1': 1, 'y1': 1}, 'look': {'desaturate': 0, 'contrast': 1, 'brightness': 1, 'gamma': 1, 'tint': 0, 'threshold': 0, 'vignette': 0, 'fade': 1}, 'placement': {'scale': 1}}
    return {'clips': [clip(file)], 'files': [dict(clip(n), bytes=24000000) for n in [file, extra]], 'running': False, 'index': 0, 'shuffle': False, 'gap': 0, 'edits_v': 1}

# The clip the editor's player loads: 4 s of 160x90 VP8, a keyframe every second
# (ffmpeg -f lavfi -i testsrc2=size=160x90:rate=15:duration=4 -c:v libvpx -b:v 60k -g 15 -an clip.webm).
CLIP = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'clip.webm'), 'rb').read()
# Its filmstrip, 60 tiles, 10 across (ffmpeg -i clip.webm -vf fps=15,scale=160:90,tile=10x6 -frames:v 1 -q:v 6 strip.jpg).
STRIP = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'strip.jpg'), 'rb').read()
EDIT0 = {'start': 0, 'end': 0, 'loop': 'freeze', 'audio': False, 'title': '', 'crop': {'x0': 0, 'y0': 0, 'x1': 1, 'y1': 1},
         'look': {'desaturate': 0, 'contrast': 1, 'brightness': 1, 'gamma': 1, 'tint': 0, 'threshold': 0, 'invert': False, 'vignette': 0, 'fade': 0}}

MEDIA = {'u1': video_fixture('forest-light.mp4', 'ocean-drift.mp4'), 'u2': video_fixture('night-sky.mp4', 'soft-rain.mp4')}
FIX['/api/video'] = MEDIA['u1']
FIX['/api/adult'] = {'unlocked': False, 'pin_set': True}
# The Apps page: what each projector has installed, its own apps, and the apps every projector has.
APP_NAMES = {'example.player': 'Player', 'example.films': 'Films', 'example.files': 'Files', 'example.browser': 'Browser', 'example.cartoons': 'Cartoons',
             'com.plexapp.android': 'Plex', 'com.google.android.youtube.tv': 'YouTube'}
APP_ICONS = {'example.browser': 'globe', 'com.plexapp.android': 'plex', 'com.google.android.youtube.tv': 'play'}
SUGGESTED = ['com.plexapp.android', 'com.google.android.youtube.tv']


def fresh_apps():
    return {'installed': {'u1': ['example.browser', 'example.files', 'example.films', 'example.player'], 'u2': ['example.cartoons', 'example.player']},
            'own': {'u1': ['example.browser'], 'u2': []}, 'wanted': ['example.player', 'com.plexapp.android'], 'open': {}}


def apps_json(unit):
    a = Unit.apps; have = a['installed'].get(unit, [])
    item = lambda p, **more: dict({'package': p, 'label': APP_NAMES.get(p, p), 'icon': APP_ICONS.get(p, 'real')}, **more)
    shared = sorted((p for p in a['wanted'] if p in have), key=lambda p: APP_NAMES.get(p, p).lower())
    return {'apps': [item(p) for p in have],
            'row': [item(p, shared=True) for p in shared] + [item(p, shared=False) for p in a['own'].get(unit, []) if p in have and p not in a['wanted']],
            'pending': [item(p, state='busy') for p in sorted(a['wanted'], key=lambda p: APP_NAMES.get(p, p).lower()) if p not in have],
            'suggested': [item(p) for p in SUGGESTED if p not in a['wanted']], 'open': a['open'].get(unit, '')}
PIC = [{'key': k, 'label': k.title(), 'scope': 'unit', 'type': 'int', 'min': 0, 'max': 100, 'value': str(v)} for k, v in
       (('brightness', 50), ('contrast', 45), ('saturation', 45), ('hue', 50), ('sharpness', 40))]
FIX['/api/settings'] = {'settings': [{'key': 'name', 'label': 'Name', 'scope': 'unit', 'type': 'text', 'value': 'Left', 'max': 40},
    {'key': 'power_on', 'label': 'Power on', 'scope': 'unit', 'type': 'enum', 'options': ['standby', 'direct', 'memory'], 'value': 'direct'},
    {'key': 'pic_mode', 'label': 'Picture mode', 'scope': 'unit', 'type': 'enum', 'options': ['standard', 'cinema', 'vivid', 'custom'], 'value': 'custom'},
    *PIC, {'key': 'color_temp', 'label': 'Colour', 'scope': 'unit', 'type': 'int', 'min': 0, 'max': 2, 'value': '2'},
    {'key': 'alarm_warn_c', 'label': 'Warning', 'scope': 'inherit', 'type': 'int', 'min': 50, 'max': 110, 'value': '78', 'cluster_value': '78', 'source': 'cluster'},
    {'key': 'alarm_crit_c', 'label': 'Critical', 'scope': 'inherit', 'type': 'int', 'min': 50, 'max': 110, 'value': '85', 'cluster_value': '85', 'source': 'cluster'}],
    'tree': [{'id': 'projectors', 'label': 'Projectors', 'sections': [
        {'id': 'identity', 'label': 'Identity', 'rows': [{'id': 'name', 'kind': 'setting', 'scope': 'unit'}, {'id': 'power_on', 'kind': 'setting', 'scope': 'unit'}]},
        {'id': 'picture', 'label': 'Picture', 'rows': [{'id': k, 'kind': 'setting', 'scope': 'unit'} for k in ('pic_mode', 'brightness', 'contrast', 'saturation', 'hue', 'sharpness', 'color_temp')]},
        {'id': 'apps', 'label': 'Apps', 'rows': []},
        {'id': 'safety', 'label': 'Heat limits', 'rows': [{'id': 'alarm_warn_c', 'kind': 'setting', 'scope': 'inherit'}, {'id': 'alarm_crit_c', 'kind': 'setting', 'scope': 'inherit'}]}]},
      # Connections: its devices and services are drawn from /api/connections, the rest are rows.
      {'id': 'connection', 'label': 'Connections', 'sections': [
        {'id': 'devices', 'label': 'Devices', 'rows': [{'id': 'bluetooth', 'kind': 'tool', 'action': 'screen:bluetooth', 'title': 'Bluetooth devices'}]},
        {'id': 'servers', 'label': 'Services', 'rows': [{'id': 'immich_url', 'kind': 'setting', 'scope': 'cluster'}]},
        {'id': 'drops', 'label': 'When a wall drops', 'rows': [{'id': 'net_diag', 'kind': 'setting', 'scope': 'inherit'}]},
        {'id': 'diagnostics', 'label': 'Diagnostics', 'rows': [{'id': 'net_test', 'kind': 'tool', 'action': 'screen:nettest', 'title': 'Network test'}]}]},
      {'id': 'system', 'label': 'System', 'sections': [
        {'id': 'time', 'label': 'Time', 'rows': [{'id': 'tz', 'kind': 'setting', 'scope': 'cluster'}]},
        {'id': 'maintenance', 'label': 'Maintenance', 'rows': [{'id': 'usage_stats', 'kind': 'setting', 'scope': 'cluster'}]}]}], 'tools': []}
FIX['/api/stats'] = {'on': True, 'id': '20261224-kry5', 'sent_day': '2026-12-25', 'deleting': False, 'error': None, 'showing': 'travellers',
    'report': json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../../../tools/stats/test/report.json')))}
FIX['/api/settings']['settings'] += [
    {'key': 'usage_stats', 'label': 'Usage statistics', 'scope': 'cluster', 'type': 'bool', 'value': 'true', 'note': 'note_usage_stats'},
    {'key': 'net_diag', 'label': 'Show drop hint', 'scope': 'inherit', 'type': 'enum', 'options': ['off', 'corner', 'full'], 'value': 'off', 'cluster_value': 'off', 'source': 'cluster'},
    {'key': 'tz', 'label': 'Time zone', 'scope': 'cluster', 'type': 'tz', 'value': 'Europe/Bucharest'},
    {'key': 'immich_url', 'label': 'Photos (Immich)', 'scope': 'cluster', 'type': 'urls', 'value': 'http://192.168.0.10:2283', 'max': 400}]


# Connections: the home's Bluetooth devices as one list and its services, as GET /api/connections gives them.
def fresh_conn():
    dev = lambda n, name, kind, state, unit, also=(), roams=True, detail=None: {
        'addr': 'AA:00:00:00:00:%02d' % n, 'name': name, 'kind': kind, 'state': state, 'detail': detail, 'connected': state == 'connected',
        'unit': unit, 'also': list(also), 'roams': roams, 'protected': False}
    return {'devices': [dev(1, 'JBL Flip 6', 'speaker', 'connected', 'u2', ['u1']), dev(2, 'Wireless Controller', 'gamepad', 'connected', 'u1', roams=False),
                        dev(3, 'microKEY Air', 'midi', 'failed', 'u2', detail='no answer (is it on?)'), dev(4, 'Muse S', 'headband', 'off', 'u1')],
            'address': {'photos': 'http://192.168.0.10:2283', 'cameras': 'http://192.168.0.18:5000', 'voice': ''},
            'key': {'photos': True, 'cameras': False, 'voice': False},
            'units': {'photos': {'u1': 'connected', 'u2': 'connected'}, 'cameras': {'u1': 'connected', 'u2': 'unreachable'}, 'voice': {'u1': 'not_set', 'u2': 'not_set'}},
            # fono found on the network by its voice protocol, no address set (the Home Assistant add-on): speech with no
            # key; the value is what fono's own API beside it said about the key kept here (ok | refused | unknown).
            'wyoming': None,
            # The room's assistant (plan studio-inputs v1, A): the provider is a room setting, the key a file on each projector.
            # blind: a model that cannot see (it calls the tool with the wrong colour); can: what a page found out.
            # models: each provider keeps its own (the room settings assistant_model_<provider>).
            # keys: the providers whose key is kept (one file a provider on a real projector: a key is only ever its own provider's).
            'assistant': {'provider': 'none', 'models': {}, 'url': '', 'keys': set(), 'blind': False, 'can': ''}}


# The assistant's providers as core Assistant.PROVIDERS gives them (id, name, has a key of its own, has an address).
ASSISTANTS = [('fono', 'fono', False, False), ('openrouter', 'OpenRouter', True, False), ('groq', 'Groq', True, False), ('anthropic', 'Anthropic Claude', True, False),
              ('openai', 'OpenAI', True, False), ('gemini', 'Google Gemini', True, False), ('ollama', 'Ollama', False, True)]
ASSISTANT_HOST = {'openrouter': 'openrouter.ai', 'groq': 'api.groq.com', 'anthropic': 'api.anthropic.com', 'openai': 'api.openai.com', 'gemini': 'generativelanguage.googleapis.com'}
ASSISTANT_FORMAT = {'fono': 'openai', 'openrouter': 'openai', 'groq': 'openai', 'openai': 'openai', 'anthropic': 'anthropic', 'gemini': 'gemini', 'ollama': 'ollama'}
# The model each asks for when the home chose none (core Assistant.Provider.model).
ASSISTANT_MODEL = {'openrouter': 'deepseek/deepseek-v4.1-flash-1017', 'groq': 'qwen/qwen3.8-27b', 'anthropic': 'claude-sonnet-5-5', 'openai': 'gpt-6-astra', 'gemini': 'gemini-flash-latest'}


def assistant_model(p=None):
    a = Unit.conn['assistant']
    return a['models'].get(a['provider'] if p is None else p, '')


def assistant_key():
    a = Unit.conn['assistant']
    return a['provider'] in a['keys']


def assistant_state():
    c = Unit.conn; a = c['assistant']; p = a['provider']
    voice = set(c['units']['voice'].values()) == {'connected'}
    if p == 'none': return 'not_set'
    if p == 'fono': return 'connected' if voice else 'not_set' if not c['address']['voice'] else 'no_key'
    if p == 'ollama': return 'connected' if a['url'] else 'not_set'
    return 'connected' if assistant_key() else 'no_key'


def assistant_json():
    a = Unit.conn['assistant']; p = a['provider']; name = next((n for i, n, _, _ in ASSISTANTS if i == p), None)
    own = any(i == p and k for i, _, k, _ in ASSISTANTS)
    can = a['can'].split('|') if a['can'].startswith(f"{p}|{assistant_model()}|") else None
    return {'can': {'tools': can[2] == '1', 'sees': {'1': True, '0': False}.get(can[3])} if can else None,
            'provider': p, 'name': name, 'format': ASSISTANT_FORMAT.get(p), 'model': assistant_model(), 'model_default': ASSISTANT_MODEL.get(p, ''), 'ready': assistant_state() == 'connected',
            'key_needed': own or p == 'fono', 'key_set': assistant_key() if own else Unit.conn['key']['voice'] if p == 'fono' else False, 'host': ASSISTANT_HOST.get(p), 'login': a.get('login', False)}


# A MIDI pad (SMC-PAD plan PD6): GET /api/midi/state as the hub gives it, from the agent's own profile asset.
PAD_ADDR = 'AA:00:00:00:00:05'


def pad_layout():
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'main', 'assets', 'midi', 'smc-pad.json')) as f:
        p = json.load(f)
    count = {}
    for e in p['elements']:   # ControllerProfile.toJson: each element's place among its kind
        e['slot'] = count.get(e['kind'], 0); count[e['kind']] = e['slot'] + 1
    p.pop('_note', None)
    return dict(p, generic=False)


# Lessons and the pad's cheat sheets (SMC-PAD plan PD8): written by core's SheetsTest from the real code.
with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'tutorial.json')) as f:
    TUTORIAL = json.load(f)


def fresh_songs():
    """VMS-1's songs as a wall answers GET /api/vms/songs (pad layout plan VP3): two of a family and one more, one binned."""
    song = lambda place, i, name, colour, tempo, state='full', locked=False: {
        'place': place, 'id': i, 'name': name, 'colour': colour, 'tempo': tempo, 'locked': locked, 'modified': 1766260000000 + i, 'state': state}
    return {'running': True, 'place': 0, 'id': 1, 'queued': -1, 'places': 32, 'problems': [],
            'songs': [song(0, 1, 'Song 1', 0, 120, 'playing'), song(1, 7001, 'Song 1 b', 0, 120), song(5, 7002, 'Slow one', 1, 92, locked=True)],
            'bin': [{'id': 7003, 'name': 'Song 2', 'colour': 2, 'at': 1766000000000}]}


def songs_post(params):
    """POST /api/vms/songs?do=…: what the wall does, on the pretend songs."""
    d = Unit.songs; what = params.get('do'); at = lambda place: next((x for x in d['songs'] if x['place'] == place), None)
    num = lambda k: int(params[k]) if params.get(k, '').lstrip('-').isdigit() else None
    free = lambda: num('to') if num('to') is not None else next(i for i in range(32) if not at(i))
    s = at(num('place')) if num('place') is not None else None
    if what == 'load' and s:
        for x in d['songs']: x['state'] = 'full'
        s['state'] = 'playing'; d['place'] = s['place']; d['id'] = s['id']
    elif what == 'rename' and s and params.get('name'): s['name'] = params['name']
    elif what == 'lock' and s: s['locked'] = params.get('on') != '0'
    elif what == 'copy' and s: d['songs'].append(dict(s, place=free(), id=8000 + len(d['songs']), name=s['name'] + ' c', state='full'))
    elif what == 'new':
        for x in d['songs']: x['state'] = 'full'
        d['songs'].append({'place': free(), 'id': 9000 + len(d['songs']), 'name': 'Song 3', 'colour': 2, 'tempo': 120, 'locked': False, 'modified': 0, 'state': 'playing'})
    elif what == 'bin' and s:
        if s['state'] == 'playing': return {'error': 'the song that plays cannot be binned'}, 409
        d['songs'].remove(s); d['bin'].append({'id': s['id'], 'name': s['name'], 'colour': s['colour'], 'at': 1766260000000})
    elif what == 'restore':
        b = next((x for x in d['bin'] if str(x['id']) == params.get('id')), None)
        if not b: return {'error': 'the bin has no such song'}, 409
        d['bin'].remove(b); d['songs'].append({'place': free(), 'id': b['id'], 'name': b['name'], 'colour': b['colour'], 'tempo': 120, 'locked': False, 'modified': 0, 'state': 'full'})
    elif what == 'back': pass
    else: return {'error': 'do=load|copy|new|back|bin|restore|rename|lock|move|import'}, 400
    return {'ok': True}, 200


def fresh_tutorial():
    lessons = json.loads(json.dumps(TUTORIAL['lessons']))
    for l in lessons:
        if l['id'] == 'menu': l['done'] = True
        if l['id'] == 'vms_first_beat': l['at'] = 2; l['step'] = 3
    return {'lessons': lessons, 'showing': None}


def fresh_midi():
    lay = pad_layout()
    testable = [e['id'] for e in lay['elements'] if e['type'] != 'none']
    return {'midi_remote': True, 'pad_lights': True, 'live': None,
            'devices': [{'addr': PAD_ADDR, 'source': 'midi:' + PAD_ADDR, 'live': False, 'name': 'SMC-PAD', 'transport': 'ble', 'connected': True,
                         'profile': 'smc-pad', 'generic': False, 'layout': lay, 'values': {'k1': 64, 'pad1': 0}, 'touched': ['k1', 'pad1'],
                         'tested': 2, 'testable': len(testable), 'bank': 0, 'bank_name': 'A', 'count': 9, 'last_ms': 0, 'unknown': 0,
                         'surface': None, 'led': {'status': 'off', 'reason': ''}}],
            'log': [{'ms': 1, 'kind': 'cc', 'ch': 1, 'num': 30, 'value': 64, 'hex': 'B0 1E 40', 'text': 'cc 30 = 64 ch 1', 'element': 'k1', 'bank': 0},
                    {'ms': 2, 'kind': 'note_on', 'ch': 10, 'num': 36, 'value': 90, 'hex': '99 24 5A', 'text': 'note on 36 (C2) vel 90 ch 10', 'element': 'pad1', 'bank': 0}]}


def midi_state(addr=None):
    m = Unit.midi
    return {'devices': [d for d in m['devices'] if not addr or d['addr'] == addr], 'profiles': [{'id': 'smc-pad', 'name': 'M-VAVE SMC-PAD', 'override': False}],
            'midi_remote': m['midi_remote'], 'pad_lights': m['pad_lights'], 'live': m['live'], 'latency': {}}


CONN_ORDER = ['connected', 'waiting', 'pairing', 'connecting', 'failed', 'off', 'away']
WORST = ['not_set', 'key_refused', 'no_key', 'unreachable', 'no_credit', 'busy', 'checking', 'connected']


def conn_json():
    c = Unit.conn
    services = []
    for sid, product, setting, needed in (('photos', 'Immich', 'immich_url', True), ('cameras', 'Frigate', 'frigate_url', False), ('voice', 'fono', 'fono_url', True)):
        units = c['units'][sid]
        wy = sid == 'voice' and c.get('wyoming') and not c['address'][sid]
        if wy: units = {u: 'connected' for u in units}
        state = next(x for x in WORST if x in units.values())
        # Where it answers (core Connections.where: host and port) and what was said about the key.
        at = '192.168.0.20:10300' if wy else urllib.parse.urlsplit(c['address'][sid].split(' ')[0]).netloc or None
        said = (c['wyoming'] if wy else 'ok' if state == 'connected' else None) if c['key'][sid] else None
        services.append({'id': sid, 'product': product, 'setting': setting, 'key_needed': needed, 'address': c['address'][sid], 'state': state,
                         'count': list(units.values()).count(state), 'of': len(units), 'version': '1.119.0' if sid == 'photos' else None,
                         'detail': 'ConnectException: Connection refused' if state == 'unreachable' else None,
                         'key_set': c['key'][sid] or bool(wy), 'key_hint': '…ab12' if c['key'][sid] else None,
                         'in_use': at if 'connected' in units.values() else None, 'via': 'wyoming' if wy else None, 'found': bool(wy),
                         'key_state': said, 'key_at': '192.168.0.20:11434' if wy and said in ('ok', 'refused') else None,
                         'units': {u: {'state': st, 'error': 'ConnectException: Connection refused' if st == 'unreachable' else None, 'key_set': c['key'][sid],
                                       'in_use': at if st == 'connected' else None, 'key_state': said} for u, st in units.items()}})
    a = c['assistant']; st = assistant_state(); own = any(i == a['provider'] and k for i, _, k, _ in ASSISTANTS)
    services.append({'id': 'assistant', 'product': next((n for i, n, _, _ in ASSISTANTS if i == a['provider']), 'AI'), 'setting': 'assistant_url', 'key_needed': own,
                     'address': a['url'], 'state': st, 'count': 2, 'of': 2, 'version': None, 'detail': None,
                     'key_set': assistant_key() if own else c['key']['voice'] if a['provider'] == 'fono' else False, 'key_hint': '…cd34' if own and assistant_key() else None,
                     'units': {u: {'state': st, 'error': None, 'key_set': assistant_key()} for u in c['units']['voice']},
                     'provider': a['provider'], 'model': assistant_model(), 'can': assistant_json()['can'],
                     'providers': [{'id': i, 'name': n, 'key': k, 'address': addr, 'model_setting': None if i == 'fono' else 'assistant_model_' + i,
                                    'model': assistant_model(i), 'model_default': ASSISTANT_MODEL.get(i, '')} for i, n, k, addr in ASSISTANTS]})
    rank = lambda d: (CONN_ORDER.index(d['state']), d['name'].lower())
    return {'devices': sorted(c['devices'], key=rank),
            'projectors': [{'unit': w['unit_id'], 'name': w['name'], 'wall': w['wall'], 'room': 'main', 'online': True, 'answered': True,
                            'bluetooth': 'on', 'audio_out': 'builtin', 'problems': []} for w in WALLS],
            'services': services}

SPEAKERS = [('FL', -30), ('FR', 30), ('C', 0), ('LFE', 0), ('RL', -110), ('RR', 110)]
SOUND = {
    'room': 'main', 'stored': False, 'sounds': ['thunder', 'boom', 'whoosh', 'heartbeat', 'chime', 'pink', 'tone'],
    'channels': [c for c, _ in SPEAKERS],
    'setup': {'format': 'polyorama.sound', 'speakers': [{'ch': c, 'on': True, 'az': a, 'dist': 2.5, 'trim': 0, 'invert': False, 'feed': None} for c, a in SPEAKERS],
              'crossover': 120, 'lfe': 0, 'master': -6, 'music': 'wide', 'by': '', 'ms': 0},
    'units': [
        {'unit': 'u1', 'name': 'Left', 'online': True, 'feeds': [], 'route': 'speaker', 'engine': {'state': 'off'}, 'receiver': {'state': 'on', 'cycles': 400, 'cpu_pct': 1.2},
         'outputs': [{'id': 2, 'type': 'speaker', 'name': 'HY300', 'channels': [2], 'usable_as': None},
                     {'id': 9, 'type': 'usb_device', 'name': 'USB Sound Device', 'channels': [2, 6, 8], 'usable_as': 'usb'}]},
        {'unit': 'u2', 'name': 'Right', 'online': True, 'feeds': [], 'route': 'speaker', 'engine': {'state': 'off'},
         'outputs': [{'id': 2, 'type': 'speaker', 'name': 'HY300', 'channels': [2], 'usable_as': None}]},
    ],
}
FIX['/api/audio/room'] = SOUND



def _typing(known, placed):
    keys = 'fjdksla' + 'eirntucoăpmșgvbzțîhâxywq'
    return {'known': known, 'of': len(keys), 'placed': placed, 'runs': 14, 'target_cpm': 40 if not placed else 150, 'next': 'meteor',
            'keys': [{'key': k, 'state': 'owned' if i < known - 3 else 'learning' if i < known else 'new', 'presses': 30 if i < known else 0,
                      'accuracy': (0.97 - (i % 4) * 0.03) if i < known else None, 'ms': 900 if i < known else None} for i, k in enumerate(keys)],
            'days': [{'day': '2026-11-%02d' % d, 'runs': d % 3, 'chars': 120, 'best_cpm': d * 3 % 50, 'accuracy': 0.94} for d in range(1, 15)],
            'best_cpm': 48, 'races': []}
# An 8th-grader learning for the exam, past the starting test.
_EXAM = {'test': None, 'points': {'value': 43, 'lo': 35, 'hi': 50, 'of': 60, 'numbers': 24, 'geometry': 19}, 'known': 9, 'topics': 22,
         'weeks': [{'week': '2027-01-%02d' % d, 'right': r, 'answers': n} for d, r, n in ((4, 0, 0), (11, 30, 60), (18, 41, 64), (25, 50, 66))],
         'mistakes': [{'name': 'Teorema lui Thales', 'topic': 'Thales și asemănare', 'missed': 3, 'of': 5}]}
FIX['/api/learn']['children'][0]['typing'] = _typing(9, False)
FIX['/api/learn']['guests'][0]['typing'] = _typing(22, True)


class Unit(http.server.BaseHTTPRequestHandler):
    state = {}
    paint_trash = []  # light paintings deleted on u2
    room_video_calls = 0
    event_streams = []
    chats = []   # POST /api/assistant/chat: (path, body, Authorization)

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

    def _room(self):
        r = json.loads(json.dumps(Unit.state.get('/api/room') or ROOM))
        r['projectors'] = [p for p in r['projectors'] if Unit.member_rooms.get(p['unit_id'],'main') == 'main']
        for p in r['projectors']: p['name'] = Unit.member_names.get(p['unit_id'], p['name'])
        r['encoded'] = json.dumps({k:v for k,v in r.items() if k != 'encoded'})
        return r

    def do_GET(self):
        p = self._path()
        Unit.reads.append((self.path, self.headers.get('Authorization')))
        if p == '/api/events':
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.end_headers()
            self.wfile.write(b'retry: 5000\n\n')
            # The replay is over (a unit's `ready`, web load plan WL2): the page reacts to events from here.
            self.wfile.write(b'event: ready\ndata: {"unit_id":"u1","data":{}}\n\n')
            self.wfile.flush()
            Unit.event_streams.append(self.path)
            time.sleep(1)
            return
        unit = self.path.split('/')[3] if self.path.startswith('/api/u/') else 'u1'
        if p == '/api/room': return self._json(self._room())
        if p in ('/api/cluster', '/api/cluster/members'):
            d = json.loads(json.dumps(FIX[p])); key = 'walls' if p.endswith('cluster') else 'members'
            for w in d.get(key,[]):
                w['name'] = Unit.member_names.get(w['unit_id'],w['name']); w['room'] = Unit.member_rooms.get(w['unit_id'],w['room'])
            return self._json(d)
        if p == '/api/video/room':
            Unit.room_video_calls += 1
            walls = {}
            for u, free in (('u1', 4096), ('u2', 512)):
                v = Unit.media.get(u, {})
                walls[u] = ({'error': v['error']} if v.get('error') else {'data': v}) | {'storage': {'total_mb': 8192, 'free_mb': free}}
            edits = [dict(e, file=f) for f, e in sorted(Unit.edits.items())]
            return self._json({'walls': walls, 'edits': edits, 'scene': Unit.scene})
        if p == '/api/video/file':
            # The clip itself, with the byte range a player asks for.
            name = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).get('name', [''])[0]
            data = b'not a video at all' * 64 if Unit.video_broken == name else CLIP
            a, b = 0, len(data) - 1
            rng = self.headers.get('Range')
            if rng and rng.startswith('bytes='):
                x, _, y = rng[6:].partition('-')
                a = int(x) if x else max(0, len(data) - int(y)); b = min(int(y), len(data) - 1) if x and y else len(data) - 1
            Unit.file_reads.append((self.path, rng))
            self.send_response(206 if rng else 200)
            self.send_header('Content-Type', 'video/mp4'); self.send_header('Accept-Ranges', 'bytes')
            self.send_header('Content-Length', str(b - a + 1))
            if rng: self.send_header('Content-Range', f'bytes {a}-{b}/{len(data)}')
            self.end_headers(); self.wfile.write(data[a:b + 1]); return
        if p == '/api/video/strip':
            if Unit.strip_making: return self._json({'making': True, 'done': 12, 'of': 60}, 202)
            self.send_response(200); self.send_header('Content-Type', 'image/jpeg'); self.send_header('Content-Length', str(len(STRIP))); self.end_headers(); self.wfile.write(STRIP); return
        if p == '/api/video':
            value = Unit.media.get(unit, {})
            return self._json(value, 409 if value.get('error') else 200)
        if p == '/api/telemetry' and self.path.startswith('/api/u/'):
            free = 4096 if unit == 'u1' else 512
            storage = {'total_mb': 8192, 'free_mb': free}
            if Unit.breakdowns_enabled:
                storage['breakdown'] = {'status': 'ok', 'sampled_ms': int(time.time()*1000), 'total_bytes': 8192*1048576, 'free_bytes': free*1048576, 'polyorama_bytes': 384*1048576, 'other_apps_bytes': 2048*1048576, 'os_other_bytes': (8192-free-384-2048)*1048576}
            return self._json({'storage': storage, **FIX['/api/telemetry']})
        if p == '/api/games/paint/paintings':
            # u2 keeps the paintings, and what was deleted there.
            d = dict(FIX[p], unit=unit); trash = Unit.paint_trash
            d['paintings'] = [x for x in d['paintings'] if x['file'] not in trash]; d['trash'] = list(trash) if unit == 'u2' else []
            return self._json(d)
        if p.startswith('/api/games/paint/art/'):
            self.send_response(200); self.send_header('Content-Type', 'image/jpeg'); self.send_header('Content-Length', str(len(STRIP))); self.end_headers(); self.wfile.write(STRIP); return
        if p == '/api/art/light-paintings':
            return self._json({'format': 'polyorama.gallery', 'version': 1, 'id': 'light-paintings', 'name': {'en': 'Light paintings'}, 'items': [
                {'url': 'http://polyorama.paint/u2/' + x['file'], 'title': x['title']} for x in FIX['/api/games/paint/paintings']['paintings']]})
        if p == '/api/games/hoops':
            def st(**k): return [{'id': i, 'first': v[0], 'now': v[-1], 'best': max(v), 'rating': 60, 'days': [[20800 + n, x] for n, x in enumerate(v)]} if (v := k.get(i)) else {'id': i, 'first': None, 'now': None, 'best': None, 'rating': None, 'days': []} for i in ('right', 'left', 'height', 'changes', 'legs', 'react_ms', 'jump_cm', 'rhythm', 'match', 'drive', 'pivot', 'shield', 'stop')]
            return self._json({'here': unit in Unit.camera_units, 'open': Unit.game_open.get((unit, p), False), 'phase': 'play', 'players': [
                {'height_m': 1.42, 'games': 7, 'minutes': 31, 'stats': st(right=[9, 14, 34], left=[4, 11], jump_cm=[16, 24], react_ms=[1900], match=[4, 8])},
                {'height_m': None, 'games': 0, 'minutes': 0, 'stats': st()}, {'height_m': None, 'games': 0, 'minutes': 0, 'stats': st()}]})
        if p.startswith('/api/games/'):
            return self._json({'here': unit in Unit.camera_units, 'open': Unit.game_open.get((unit, p), False), 'phase': 'fight' if p.endswith('fight') else 'play', 'score': [3, 2], 'life': [90, 70], 'round': 1, 'seconds_left': 45, 'sides': [{'player': 'person-a'}, {'bot': True}]})
        if p == '/api/apps': return self._json(apps_json(unit))
        if p in ('/api/midi/state', '/api/midi/log'):
            addr = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).get('addr', [None])[0]
            if unit != 'u1': return self._json({'devices': [], 'profiles': [], 'midi_remote': True, 'live': None} if p.endswith('state') else {'error': 'no such device'}, 200 if p.endswith('state') else 404)
            if p.endswith('state'): return self._json(midi_state(addr))
            d = next((x for x in Unit.midi['devices'] if x['addr'] == addr), None)
            return self._json({'addr': addr, 'name': d['name'], 'count': d['count'], 'lines': Unit.midi['log']} if d else {'error': 'no such device'}, 200 if d else 404)
        if p == '/api/connections': return self._json(conn_json())
        if p == '/api/assistant': return self._json(assistant_json())
        if p == '/api/tutorial': return self._json({'enabled': True, 'showing': Unit.tutorial['showing'], 'lessons': Unit.tutorial['lessons']})
        if p == '/api/tutorial/sheets': return self._json({'profile': TUTORIAL['profile'], 'sheets': TUTORIAL['sheets']})
        if p == '/api/vms/songs': return self._json(Unit.songs)
        if p in self.state:
            return self._json(self.state[p])
        if p == '/api/room/plan':
            return self._json({'error': 'no plan for this room yet'}, 404)
        if p in FIX:
            return self._json(FIX[p])
        if p.endswith('.jpg') or p in ('/api/apps/icon', '/api/video/poster'):
            # One tiny valid image; tests verify requests carry authentication where required.
            data = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aQ1sAAAAASUVORK5CYII=')
            self.send_response(200); self.send_header('Content-Type', 'image/png'); self.end_headers(); self.wfile.write(data); return
        return self._json({})

    def do_POST(self):
        p = self._path()
        n = int(self.headers.get('Content-Length') or 0)
        body = json.loads(self.rfile.read(n) or b'{}') if n else {}
        Unit.posts.append((p, body))
        Unit.post_paths.append(self.path.split('?', 1)[0])
        Unit.requests.append((self.path, body, self.headers.get('Authorization')))
        unit = self.path.split('/')[3] if self.path.startswith('/api/u/') else 'u1'
        if p in ('/api/games/paint/paintings/delete', '/api/games/paint/paintings/restore'):
            f = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)['file'][0]
            Unit.paint_trash = [x for x in Unit.paint_trash if x != f] + ([f] if p.endswith('delete') else [])
            return self._json({'ok': True})
        if p in ('/api/apps/wanted', '/api/apps/launch', '/api/apps/close', '/api/launcher'):
            params = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}
            a = Unit.apps; pkg = params.get('package', '')
            if p == '/api/apps/wanted':
                a['wanted'] = [x for x in a['wanted'] if x != pkg] + ([pkg] if params.get('on') != '0' else [])
                # A projector that lacks a wanted app another one has copies it (at once, here).
                if any(pkg in v for v in a['installed'].values()) and pkg in a['wanted']:
                    for v in a['installed'].values():
                        if pkg not in v: v.append(pkg)
            elif p == '/api/apps/launch':
                if pkg not in a['installed'].get(unit, []): return self._json({'error': 'not installed: ' + pkg}, 400)
                a['open'][unit] = pkg
            elif p == '/api/apps/close': a['open'].pop(unit, None)
            else:
                add, remove = params.get('app_add', ''), params.get('app_remove', '')
                a['own'][unit] = [x for x in a['own'].get(unit, []) if x not in (add, remove)] + ([add] if add else [])
            return self._json({'ok': True})
        if p == '/api/vms/songs':
            out, code = songs_post({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()})
            return self._json(out, code)
        if p.startswith('/api/tutorial/'):
            params = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}
            if p == '/api/tutorial/reset': return self._json({'ok': True})
            l = next((x for x in Unit.tutorial['lessons'] if x['id'] == params.get('id')), None)
            if p == '/api/tutorial/start' and l:
                Unit.tutorial['showing'] = {'kind': 'step', 'lesson': l['id'], 'text': l['lines'][params.get('input') or l['inputs'][0]][0], 'step': 0}
                return self._json({'ok': True, 'id': l['id']})
            return self._json({'error': 'id: one of ' + '|'.join(x['id'] for x in Unit.tutorial['lessons'])}, 400)
        if p.startswith('/api/bluetooth/') or p.startswith('/api/connections/'):
            params = dict({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}, **{k: str(v) for k, v in body.items()})
            c = Unit.conn; d = next((x for x in c['devices'] if x['addr'] == params.get('addr')), None); sid = params.get('service')
            if p == '/api/bluetooth/use' and d:
                d.update(also=[u for u in sorted(set(d['also'] + [d['unit']])) if u != params['unit']], unit=params['unit'], state='connected', connected=True, detail=None)
            elif p == '/api/bluetooth/rename' and d: d['name'] = params.get('name', d['name'])
            elif p == '/api/bluetooth/forget' and d:
                # Forgotten on one projector, it is still paired with the others.
                if unit in d['also']: d['also'].remove(unit)
                elif d['also']: d.update(unit=d['also'].pop(0), state='off', connected=False)
                else: c['devices'].remove(d)
            elif sid == 'assistant':
                # Its state follows the provider, the key and (for fono) the voice connection.
                if p == '/api/connections/key':
                    (c['assistant']['keys'].discard if 'clear' in params else c['assistant']['keys'].add)(c['assistant']['provider'])
                    return self._json({'ok': True, 'units': {u: 'cleared' if 'clear' in params else 'set' for u in c['units']['voice']}})
                return self._json(conn_json())
            elif p == '/api/connections/test':
                c['units'][sid] = {u: 'connected' if st in ('unreachable', 'checking') else st for u, st in c['units'][sid].items()}
                return self._json(conn_json())
            elif p == '/api/connections/key':
                c['key'][sid] = 'clear' not in params
                c['units'][sid] = {u: ('checking' if c['key'][sid] else 'no_key') if st in ('no_key', 'checking', 'connected', 'key_refused') else st for u, st in c['units'][sid].items()}
                return self._json({'ok': True, 'units': {u: 'cleared' if 'clear' in params else 'set' for u in c['units'][sid]}})
            return self._json({'ok': True})
        if p == '/api/midi/live':
            params = dict({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}, **{k: str(v) for k, v in body.items()})
            m = Unit.midi; opening = params.get('open') != '0'
            for d in m['devices']: d['live'] = opening and d['addr'] == params.get('addr')
            m['live'] = {'addr': params.get('addr'), 'tested': 0, 'testable': 29} if opening else None
            return self._json({'open': opening, 'addr': params.get('addr')} if opening else {'open': False, 'closed': True})
        if p == '/api/settings':
            params = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)
            if 'name' in params: Unit.member_names[unit] = params['name'][0]
            if 'midi_remote' in body or 'midi_remote' in params: Unit.midi['midi_remote'] = str(body.get('midi_remote', (params.get('midi_remote') or [''])[0])) != 'false'
            if 'pad_lights' in body or 'pad_lights' in params: Unit.midi['pad_lights'] = str(body.get('pad_lights', (params.get('pad_lights') or [''])[0])) != 'false'
            for sid, key in (('photos', 'immich_url'), ('cameras', 'frigate_url'), ('voice', 'fono_url')):
                if key in params or key in body:
                    v = (params.get(key) or [body.get(key, '')])[0] if key in params else body.get(key, '')
                    Unit.conn['address'][sid] = v
                    Unit.conn['units'][sid] = {u: 'not_set' if not v else 'connected' if Unit.conn['key'][sid] or sid == 'cameras' else 'no_key' for u in Unit.conn['units'][sid]}
            for key, field in (('assistant', 'provider'), ('assistant_url', 'url'), ('assistant_can', 'can')):
                if key in params or key in body:
                    Unit.conn['assistant'][field] = (params.get(key) or [body.get(key, '')])[0] if key in params else body.get(key, '')
            for key in [k for k in list(params) + list(body) if k.startswith('assistant_model_')]:
                Unit.conn['assistant']['models'][key[len('assistant_model_'):]] = (params.get(key) or [body.get(key, '')])[0] if key in params else body.get(key, '')
            return self._json({'ok': True})
        if p == '/api/assistant/login': # OpenRouter's log-in: the browser goes to the path and comes back
            Unit.conn['assistant']['login'] = True
            return self._json({'ok': True, 'path': '/#/settings/connections?service=assistant&back=1', 'url': None})
        if p == '/api/assistant/login/code':
            if body.get('code') != 'auth_code_good_1': return self._json({'error': 'OpenRouter did not accept the code'}, 409)
            Unit.conn['assistant']['keys'].add('openrouter'); Unit.conn['assistant']['login'] = False
            return self._json({'ok': True})
        if p == '/api/assistant/chat':
            # One streamed reply in OpenAI's format (fono, OpenRouter, OpenAI), as the provider would write it.
            Unit.chats.append((self.path, body, self.headers.get('Authorization')))
            if not assistant_json()['ready']: return self._json({'error': 'no assistant is connected: choose one in Settings › Connections'}, 409)
            sse = lambda *deltas: b''.join(b'data: ' + json.dumps({'choices': [{'delta': d}]}).encode() + b'\n\n' for d in deltas) + b'data: [DONE]\n\n'
            if any(t.get('function', {}).get('name') == 'report_colour' for t in body.get('tools') or []):
                # The capability question: it calls the tool; one that cannot see names the wrong colour of the picture.
                seen = 'image_url' in json.dumps(body.get('messages'))
                colour = ('red' if Unit.conn['assistant']['blind'] else 'blue') if seen else 'green'
                data = sse({'tool_calls': [{'index': 0, 'id': 'probe1', 'function': {'name': 'report_colour', 'arguments': json.dumps({'colour': colour})}}]})
            else:
                data = sse({'content': 'A calm '}, {'content': 'night sky.'})
            self.send_response(200); self.send_header('Content-Type', 'text/event-stream'); self.send_header('Content-Length', str(len(data))); self.end_headers()
            self.wfile.write(data); return
        if p == '/api/rooms':
            params = {k:v[0] for k,v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}
            if params.get('op') == 'assign': Unit.member_rooms[params['unit']] = params['room']
            return self._json({'ok': True})
        if p == '/api/room':
            body = dict(body, **{k:v[0] for k,v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()})
            r = self._room()
            if Unit.next_room_error:
                error = Unit.next_room_error; Unit.next_room_error = None
                return self._json(dict(r, **error), 409)
            if 'rev' in body and int(body['rev']) != r['rev']:
                return self._json(dict(r,error='The room revision changed. Review the latest arrangement.',code='revision_conflict'),409)
            rev = r['rev']+1
            if body.get('op') == 'restore': r = json.loads(body['room'])
            elif body.get('op') == 'place':
                for pj in r['projectors']:
                    if pj['unit_id'] == body['unit']:
                        pj['surface'] = body['surface']; pj['row'] = int(body.get('row',0)); pj['col'] = int(body.get('col',0)); pj['alignment'] = 'stale' if pj.get('alignment') == 'fine_tuned' else pj.get('alignment','easy')
                        box = r['surfaces'][body['surface']]; pj['net'] = dict(pj['net'],x=box['x'],y=box['y'])
            elif body.get('op') == 'corner':
                cs = r.setdefault('advanced', {}).setdefault('calibs', []); c = next((x for x in cs if x['unit_id'] == body['unit']), None)
                if not c: c = {'unit_id': body['unit'], 'tuned': True, 'pins': [{'face': '*', 'cols': 1, 'rows': 1, 'pts': [[0,0],[1,0],[0,1],[1,1]]}]}; cs.append(c)
                c['pins'][0]['pts'][int(body['index'])] = [float(body['x']), float(body['y'])]
            r['rev'] = rev; Unit.state['/api/room'] = r
            return self._json(self._room())
        if p.startswith('/api/games/'):
            unit = self.path.split('/')[3] if self.path.startswith('/api/u/') else 'u1'
            action = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).get('action', [''])[0]
            Unit.game_open[(unit, p)] = action != 'close'
            return self._json({'ok': True})
        if p == '/api/video/edit':
            # A clip's edit for every projector: not a projector's playlist entry.
            if Unit.video_error: return self._json({'error': 'Video change rejected'}, 409)
            params = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query, keep_blank_values=True).items()}
            e = json.loads(json.dumps(Unit.edits.get(params['file'], EDIT0)))
            for k, v in params.items():
                if k in ('start', 'end'): e[k] = float(v)
                elif k == 'loop': e[k] = v
                elif k == 'audio': e[k] = v == '1'
                elif k in ('x0', 'y0', 'x1', 'y1'): e['crop'][k] = float(v)
                elif k == 'reset_crop': e['crop'] = dict(EDIT0['crop'])
                elif k == 'invert': e['look'][k] = v == '1'
                elif k in e['look']: e['look'][k] = float(v)
            Unit.edit_n += 1
            e['ver'] = f'{Unit.edit_n}.0.u1'
            Unit.edits[params['file']] = e
            for book in Unit.media.values():
                for c in book.get('clips', []):
                    if c['file'] == params['file']: c.update({k: e[k] for k in ('start', 'end', 'loop', 'audio', 'crop', 'look')})
            return self._json({'ok': True, 'file': params['file'], 'ver': e['ver'], 'edit': e})
        if p in ('/api/video', '/api/video/clip'):
            unit = self.path.split('/')[3] if self.path.startswith('/api/u/') else 'u1'
            if Unit.video_error: return self._json({'error': 'Video change rejected'}, 409)
            d = Unit.media[unit]
            params = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}
            action = params.get('action')
            if action == 'select': d['index'] = int(params['index'])
            if action == 'add':
                local = next((dict(f) for f in d['files'] if f['file'] == params['file']), None)
                if local is None and 'from' in params:
                    local = dict(next(f for f in Unit.media[params['from']]['files'] if f['file'] == params['file']), where='stream', **{'from': params['from']})
                d['clips'].append(local)
            if action == 'solo':
                local = next((dict(f) for f in d['files'] if f['file'] == params['file']), None)
                if local is None and 'from' in params:
                    local = dict(next(f for f in Unit.media[params['from']]['files'] if f['file'] == params['file']), where='stream', **{'from': params['from']})
                d['clips'] = [local]; d['index'] = 0
            if action == 'remove': d['clips'] = [c for c in d['clips'] if c['file'] != params['file']]
            if action == 'delete':
                d['files'] = [f for f in d['files'] if f['file'] != params['file']]
                d['clips'] = [c for c in d['clips'] if c['file'] != params['file']]
                if params.get('everywhere') == '1': Unit.edits.pop(params['file'], None)
            if action == 'trim':
                # The file is cut down to the kept part, here; the clip's points move with it.
                f = next(x for x in d['files'] if x['file'] == params['file'])
                start, end = float(params.get('start', 0)), float(params.get('end', 0))
                kept = (end if end > 0 else f['duration']) - start + 1
                freed = int(f['bytes'] * (1 - kept / f['duration']))
                f['bytes'] -= freed; f['duration'] = kept
                e = json.loads(json.dumps(Unit.edits.get(params['file'], EDIT0)))
                e['start'], e['end'] = 0, (end - start if end > 0 else 0)
                Unit.edit_n += 1; e['ver'] = f'{Unit.edit_n}.0.{unit}'
                Unit.edits[params['file']] = e
                return self._json({'ok': True, 'file': params['file'], 'cut_from': start, 'duration': kept, 'bytes': f['bytes'], 'freed': freed, 'ver': e['ver'], 'edit': e})
            if action == 'replace':
                # Cut on another projector: this one's copy is of the old file.
                src = next(x for x in Unit.media[params['from']]['files'] if x['file'] == params['file'])
                for x in d['files'] + d['clips']:
                    if x['file'] == params['file']: x['bytes'] = src['bytes']; x['duration'] = src['duration']
            if action == 'keep':
                for c in d['clips']:
                    if c['file'] == params['file']: c['where'] = 'here'
            if action == 'fetch':
                src = next(f for f in Unit.media[params['from']]['files'] if f['file'] == params['file'])
                if not any(f['file'] == src['file'] for f in d['files']): d['files'].append(dict(src))
                if params.get('add') == '1' and not any(c['file'] == src['file'] for c in d['clips']): d['clips'].append(dict(src))
            if action == 'rename':
                if any(f['file'] == params['to'] for f in d['files']): return self._json({'error': 'a clip named ' + params['to'] + ' is already on this projector'}, 400)
                for f in d['files'] + d['clips']:
                    if f['file'] == params['file']: f['file'] = params['to']
            if action == 'move': d['clips'].insert(int(params['to']), d['clips'].pop(int(params['from'])))
            if action == 'edit':
                if 'shuffle' in params: d['shuffle'] = params['shuffle'] == '1'
                if 'gap' in params: d['gap'] = float(params['gap'])
            if action in ('play', 'stop'):
                for book in Unit.media.values(): book['running'] = action == 'play'
            if p == '/api/video/clip':
                c = next((x for x in d['clips'] if x['file'] == params.get('file')), None) or d['clips'][int(params.get('index', 0))]
                for k in ('start', 'end'):
                    if k in params: c[k] = float(params[k])
                # Where the clip sits on this projector's wall.
                for k, name in (('scale', 'scale'), ('px', 'x'), ('py', 'y')):
                    if k in params: c['placement'][name] = float(params[k])
                if params.get('quiet') == '1': return self._json({'ok': True})
            return self._json(d)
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
        if p == '/api/audio/test':
            setup = (self.state.get('/api/audio/room') or SOUND)['setup']
            order = [c for c in ('FL', 'C', 'FR', 'RR', 'RL', 'LFE') if any(x['ch'] == c and x['on'] for x in setup['speakers'])]
            steps = order if body.get('ch') == 'all' else [body.get('vs'), body.get('ch')] * 2 if body.get('vs') else [body.get('ch')]
            if body.get('signal') in ('sweep', 'sine'):
                return self._json({'ok': True, 'in_ms': 50, 'from': float(body['from']), 'to': float(body.get('to', body['from'])), 'dur': float(body.get('dur', 6)), 'steps': [], 'units': {'u1': '1'}})
            return self._json({'ok': True, 'in_ms': 50, 'step_ms': 300, 'steps': steps, 'units': {'u1': '1'}})
        if p in ('/api/audio/fx', '/api/audio/probe'):
            return self._json({'ok': True, 'units': {'u1': '1'}})
        if p in ('/api/sport/move', '/api/sport/adult', '/api/sport/gear'):
            # Sport: a session given to somebody else (or deleted), an adult added: the page gets the overview back.
            params = dict({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}, **{k: str(v) for k, v in body.items()})
            sport = json.loads(json.dumps(self.state.get('/api/sport') or FIX['/api/sport']))
            by = {x['id']: x for x in sport['people']}
            if p == '/api/sport/move':
                l = by[params['who']]['sessions']
                s = next(x for x in l if str(x['id']) == params['session'])
                l.remove(s)
                if params['to'] in by: by[params['to']]['sessions'].insert(0, s)
            elif p == '/api/sport/gear':
                kg = lambda s: [float(x) for x in s.replace(',', ' ').split() if x.replace('.', '').isdigit()]
                sport['gear'] = {'hand': kg(params['hand']), 'vest': kg(params['vest']), 'bar': kg(params['bar']), 'band': params['band'] == '1', 'adjust': params['adjust'] == '1'}
            elif not params.get('id'):
                sport['people'].insert(1, {'id': 'adt2abcd', 'name': params['name'], 'accent': int(params.get('accent', 1)), 'kind': 'adult', 'height': None, 'jump_cm': None,
                                           'today': {'mode': 'test', 'why': 'first', 'minutes': 9, 'away_days': 0}, 'exercises': [], 'sessions': []})
            self.state['/api/sport'] = sport
            return self._json(sport)
        if p in ('/api/learn/release', '/api/learn/child'):
            # Învățăm v2: a pack released (or taken back), a child's profile changed: the page gets the overview back.
            params = dict({k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}, **{k: str(v) for k, v in body.items()})
            learn = json.loads(json.dumps(self.state.get('/api/learn') or FIX['/api/learn']))
            if p == '/api/learn/release':
                for pk in learn['packs']:
                    if pk['id'] == params.get('pack'): pk['state'] = params.get('state', pk['state'])
            else:
                for ch in learn['children']:
                    if ch['id'] != params.get('id'): continue
                    ch['preview'] = params.get('preview') == '1'
                    ch['grade'] = int(params.get('grade', ch['grade'])); ch['program'] = params.get('program', ''); ch['shares'] = params.get('share') == '1'
                    ch['exam'] = _EXAM if ch['program'] else None
            self.state['/api/learn'] = learn
            return self._json(learn)
        if p == '/api/presets':
            self.state['/api/presets'] = {'presets': body.get('presets', [])}
        return self._json({'ok': True})


Unit.next_room_error = None
Unit.member_names = {}
Unit.member_rooms = {}
Unit.media = json.loads(json.dumps(MEDIA))
Unit.breakdowns_enabled = True
Unit.video_error = False
Unit.video_broken = ''  # the name of a clip served as something no browser can play
Unit.strip_making = False
Unit.edits = {}
Unit.edit_n = 0
Unit.scene = {'look': 'colour', 'brightness': 'normal', 'vignette': 'off', 'fade': 'slow', 'sound': 'off'}
Unit.file_reads = []
Unit.game_open = {}
Unit.camera_units = {'u2'}
Unit.apps = fresh_apps()
Unit.conn = fresh_conn()
Unit.midi = fresh_midi()
Unit.tutorial = fresh_tutorial()
Unit.songs = fresh_songs()
Unit.posts = []
Unit.post_paths = []   # as asked, with the /api/u/<unit> of a relayed call
Unit.requests = []
Unit.reads = []


def start(port):
    srv = http.server.ThreadingHTTPServer(('127.0.0.1', port), Unit)
    srv.daemon_threads = True
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv
