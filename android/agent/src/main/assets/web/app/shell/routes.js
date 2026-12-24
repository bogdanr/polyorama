// One route inventory: navigation, search and compatibility redirects share it.
export const SECTIONS = [
  { id: 'home', icon: 'HOME', label: 'ux_home', pages: [
    ['overview', 'HOME', 'ux_home', 'now/home.js', 'Home'],
  ] },
  { id: 'library', icon: 'GRID', label: 'ux_library', pages: [
    ['browse', 'GRID', 'ux_browse', 'library/browse.js', 'Library'],
    ['scenes', 'SPARK', 'ux_scenes', 'library/browse.js', 'Library', { category: 'scene' }],
    ['music', 'PULSE', 'scene_music', 'play/music.js', 'Music'],
    ['instruments', 'WAVES', 'instrument_library', 'library/instruments.js', 'Instruments'],
    ['video', 'FILM', 'card_video', 'play/video.js', 'VideoPage'],
    ['windows', 'WINDOW', 'scene_windows', 'play/windows.js', 'WindowsPage'],
    ['art', 'EASEL', 'art_title_page', 'library/art.js', 'Art'],
    ['photos', 'FRAME', 'photos_title', 'library/photos.js', 'Photos'],
    ['stories', 'SPARK', 'ux_stories', 'play/journey.js', 'Journey'],
    ['games', 'PONG', 'web_games_title', 'play/games.js', 'Games'],
    ['learn', 'SPARK', 'ux_learn', 'learn/learn.js', 'Learn'],
    ['sport', 'SPORT', 'ux_sport', 'play/sport.js', 'Sport'],
    ['light', 'SUN', 'light_title', 'play/light.js', 'Light'],
    ['shows', 'CLOCK', 'ux_shows', 'play/show.js', 'Show', { presetsOnly: true }],
    ['apps', 'APP', 'ux_apps', 'library/apps.js', 'Apps', { pills: true }],
    ['help', 'SPARK', 'help_how_to_play', 'help/help.js', 'Help', { hidden: true, searchable: true }],
    ['songs', 'WAVES', 'vms_songs_page', 'library/songs.js', 'Songs', { hidden: true, searchable: true }],
  ] },
  { id: 'room', icon: 'ROOM', label: 'ux_room', pages: [
    ['overview', 'ROOM', 'ux_overview', 'room/workspace.js', 'RoomWorkspace'],
    ['setup', 'ROOM', 'setup_title', 'room/setup.js', 'Setup', { searchKey: 'setup_search' }],
    ['devices', 'POWER', 'ux_devices', 'room/workspace.js', 'RoomWorkspace', { view: 'devices' }],
    ['calibrate', 'IDENTIFY', 'setup_checks', 'room/checks.js', 'Checks', { searchKey: 'setup_checks_search' }],
    ['monitor', 'PULSE', 'ux_monitor', 'room/workspace.js', 'RoomMonitor'],
    ['advanced', 'KEYSTONE', 'ux_alignment', 'room/tuning.js', 'Tuning', { hidden: true }],
    ['sensors', 'KINECT', 'web_pg_sensors', 'room/sensors.js', 'Kinect', { hidden: true, searchable: true }],
    ['sound', 'WAVES', 'snd_title', 'room/sound.js', 'Sound', { hidden: true, searchable: true }],
    ['muse', 'HEADBAND', 'muse_title', 'room/muse.js', 'Muse', { searchable: true }],
    ['members', 'IDENTIFY', 'web_pg_units', 'system/members.js', 'Members', { hidden: true }],
    ['projectors', 'GEAR', 'ux_projectors', 'system/settings.js', 'Settings', { hidden: true, categories: ['projectors', 'cameras'] }],
  ] },
  { id: 'studio', icon: 'EASEL', label: 'ux_studio', pages: [
    ['workspace', 'SPARK', 'ux_create', 'library/moods.js', 'Moods', { wide: true }],
    ['organize', 'GRID', 'ux_organize', 'studio/organize.js', 'Organize'],
  ] },
  { id: 'remote', icon: 'PLAY', label: 'web_nav_remote', pages: [
    ['control', 'PLAY', 'web_nav_remote', 'now/remote.js', 'Remote'],
  ] },
  { id: 'settings', icon: 'GEAR', label: 'settings_title', pages: [
    ['preferences', 'GEAR', 'settings_title', 'system/settings.js', 'Settings', { categories: ['room', 'system'] }],
    ['connections', 'GLOBE', 'ux_connections', 'system/connections.js', 'Connections', { searchKey: 'conn_search' }],
    ['security', 'LOCK', 'web_pg_security', 'system/settings.js', 'Settings', { only: ['access'], titleKey: 'web_pg_security' }],
    ['developer', 'APP', 'web_pg_developer', 'system/developer.js', 'Developer'],
  ] },
]
export const HOME = 'home/overview'
export const LEGACY = {
  remote: 'remote/control', walls: HOME, show: 'library/scenes', games: 'library/games', photos: 'library/photos',
  art: 'library/art', journey: 'library/stories', light: 'library/light', music: 'library/music', room: 'room/layout',
  status: 'room/monitor', kinect: 'room/sensors', settings: 'settings/preferences', members: 'room/members',
  planner: 'room/plan', studio: 'studio/workspace', learn: 'library/learn',
  'now/remote': 'remote/control', 'now/walls': HOME,
  'play/scenes': 'library/scenes', 'play/music': 'library/music', 'play/light': 'library/light',
  'play/journey': 'library/stories', 'play/games': 'library/games', 'library/moods': 'studio/workspace',
  'room/easy': 'room/layout', 'room/finetune': 'room/advanced', 'room/check': 'room/plan?tab=results',
  'system/status': 'room/monitor', 'system/units': 'room/members', 'system/settings': 'settings/preferences',
  'system/security': 'settings/security', 'system/developer': 'settings/developer',
  'room/bluetooth': 'settings/connections',
}
export function parseRoute() {
  const raw = location.hash.replace(/^#\/?/, ''), [path, query = ''] = raw.split('?')
  const [rawTarget, extra = ''] = (LEGACY[path] || path || HOME).split('?')
  const redirects = { 'room/layout': ['room/setup','pictures'], 'room/projectors': ['room/setup','pictures'], 'room/plan': ['room/setup','physical'], 'room/advanced': ['room/setup','align'], 'room/members': ['room/setup','pictures'] }
  const redirect = redirects[rawTarget]
  const target = redirect?.[0] || rawTarget
  const [sid, pid] = target.split('/')
  const sec = SECTIONS.find(s => s.id === sid) || SECTIONS[0]
  const page = sec.pages.find(p => p[0] === pid) || sec.pages[0]
  const full = `${sec.id}/${page[0]}`, params = new URLSearchParams(extra)
  if (redirect) params.set('view', redirect[1])
  for (const [k, v] of new URLSearchParams(query)) params.set(k, v)
  const hash = '#/' + full + (params.toString() ? '?' + params : '')
  if (location.hash !== hash) history.replaceState(null, '', hash)
  return { sec, page, path: full, query: params }
}
