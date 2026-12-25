import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, q } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'
import { DefCard } from '../system/settings.js'
import { memberPath, wallLabel, checked, useWallMedia } from './media.js'

const GAMES = [
  { id: 'pong', name: 'Pong', icon: 'PONG', tag: 'Precision & reflexes', hint: 'Your body is the controller.', description: 'Move from side to side to guide your paddle. Return the ball, build a rally and outplay your opponent.', rules: 'pong_how_detail' },
  { id: 'fight', name: 'Stick Fight', icon: 'FIGHT', tag: 'Movement & energy', hint: 'Step into the ring.', description: 'Your stick figure follows your moves. Punch, guard and dodge in a playful, full-body match.', rules: 'fight_how_detail' },
  { id: 'duck', name: 'The sly duck', icon: 'DUCK', tag: 'Aim & patience', hint: 'Throw a real ball at the wall.', description: 'A duck sits on a pond on the wall. Throw a tennis ball at it: the Kinect sees where the ball lands. On the pond it shows itself for a few seconds and dives again; then it flies past. Quick hits one after another multiply the points. Ten feathers and it gets slyer.', rules: 'note_duck_level', players: 'Everyone in turn · Kinect and a tennis ball', againLabel: 'From the start' },
  { id: 'hoops', name: 'Basketball coach', icon: 'HOOPS', tag: 'Dribbling & jumping', hint: 'He sees your hands. Eyes up!', description: 'A coach on the wall trains you with a real basketball. Eight short drills, two sets by turns: each hand, low and high or crossover, driving from cone to cone or keeping the ball from a defender, between the legs, the pivot or a stop with it, eyes up, jumping to a bell. He sees when you walk without bouncing. Then you choose one more and play a short match. Two players can pass the ball and add up their points. Every number races your own record, and the place you play in grows from a school yard to an arena.', rules: 'note_hoops', players: '1 player, or 2 as a team · Kinect and a basketball', againLabel: 'From the start' },
  { id: 'paint', name: 'Light Painting', icon: 'BRUSH', tag: 'Art & play', hint: 'Paint with light on the wall.', description: 'Push your right hand towards the wall to paint, pull it back to lift the brush. Push a hand towards a dot at the edges to change colour (right) or brush (left), or towards ↶ to undo your last line. Clap 3 times to save, hold both hands up for 10 seconds to clear. Everyone in view paints at once.', rules: 'paint_how_detail', players: 'Everyone in view · Kinect', again: 'clear', againLabel: 'Clear the wall' },
]
const PHASE = { show: 'The coach is showing the move', count: 'Get ready', done: 'Drill complete', card: 'Training complete', wait: 'Waiting for players', join: 'Waiting for players', countdown: 'Get ready', play: 'Match in progress', point: 'Point scored', fight: 'Round in progress', round_over: 'Round complete', won: 'Match complete' }

function GameArt({ game }) {
  return html`<div class=${'gameart ' + game} aria-hidden="true">${game === 'paint' ? html`
    <svg viewBox="0 0 500 240" fill="none" stroke-width="9" stroke-linecap="round" stroke-linejoin="round">
      <g class="painter"><circle cx="150" cy="62" r="17"/><path d="M150 80L155 140L131 196M155 140L179 196M152 98L126 134M152 98L190 74"/></g>
      <path class="lightcurl" d="M196 70C214 36 262 22 290 36C322 52 308 96 278 96C250 96 250 62 280 62"/>
      <path class="lighttwo" d="M300 190C330 150 370 214 410 168S450 150 470 172"/></svg>` : game === 'pong' ? html`
    <i class="courtline"/><i class="paddle left"/><i class="paddle right"/><i class="pongball"/><span class="courtscore">07 <b>05</b></span>` : game === 'duck' ? html`
    <svg viewBox="0 0 500 240" fill="none" stroke-width="9" stroke-linecap="round" stroke-linejoin="round">
      <g class="pondduck" transform="translate(135 26) scale(1.8)" stroke-width="5"><path d="M12 48L25 41C25 21 55 21 55 42C55 50 50 53 53 57C64 62 76 59 87 46C91 67 79 80 57 80L45 80C25 80 21 65 31 54C28 52 26 50 25 47L12 48M48 66C54 73 66 72 71 65M34 34L47 38"/><circle cx="39.5" cy="43.5" r="1.2"/></g>
      <path class="pondwater" d="M40 196C70 182 90 210 120 196S170 182 200 196S250 210 280 196S330 182 360 196S420 210 460 196M110 222C140 210 160 232 190 222S250 212 280 222S340 232 380 222"/>
      <g class="pondball"><circle cx="352" cy="62" r="15"/><path d="M380 50L402 41M384 72L420 68"/></g></svg>` : game === 'hoops' ? html`
    <svg viewBox="0 0 500 240" fill="none" stroke-width="9" stroke-linecap="round" stroke-linejoin="round">
      <path class="hoopscourt" d="M50 212H450M100 230H400"/>
      <g class="hoopsplayer1" transform="translate(110 34) scale(1.9)" stroke-width="4.7"><circle cx="46" cy="16" r="9"/><path d="M43 28L38 54L53 69L47 91M38 54L27 71L13 82M43 32L58 44L73 47M43 32L27 42L21 56"/></g>
      <g class="hoopsball"><circle cx="262" cy="178" r="22"/><path d="M240 178H284M262 156V200"/></g>
      <path class="hoopsboard" d="M392 30V104M392 88H346M346 88L354 128M384 88L376 128M354 128H376M362 88L371 128M371 88L360 128M392 104V212"/></svg>` : html`
    <svg viewBox="0 0 500 240" fill="none" stroke="currentColor" stroke-width="9" stroke-linecap="round" stroke-linejoin="round">
      <path class="ring" d="M50 205H450M100 225H400"/><g class="fighterone"><circle cx="180" cy="57" r="17"/><path d="M180 80L171 139L144 192M171 139L204 190M179 93L208 119L247 92M179 93L148 117L156 80"/></g>
      <g class="fightertwo"><circle cx="320" cy="57" r="17"/><path d="M320 80L329 139L356 192M329 139L296 190M321 93L292 119L253 92M321 93L352 117L344 80"/></g></svg>`}</div>`
}

// What each player can do: the first time, the last time, the best of each day as a line. Players are told apart by height, never by name.
const STATS = { right: ['Right hand', ''], left: ['Left hand', ''], height: ['Low and high', ''], changes: ['Crossover', ''], legs: ['Between the legs', ''], react_ms: ['Reaction', ' s'], jump_cm: ['Jump', ' cm'], rhythm: ['Rhythm', '%'], match: ['Match', ' p'], drive: ['Driving', ''], pivot: ['Pivot', ''], shield: ['Ball kept safe', ''], stop: ['Stop and pivot', ''] }
const PLAYERS = ['The taller child', 'The smaller child', 'Grown-up']
function Progress({ g }) {
  const show = (id, v) => (id === 'react_ms' ? (v / 1000).toFixed(1) : v) + STATS[id][1]
  const line = (id, days) => {
    const v = days.map(d => id === 'react_ms' ? -d[1] : d[1]), low = Math.min(...v), span = Math.max(...v) - low || 1, n = v.length - 1
    return html`<svg class="hoopsline" viewBox="0 0 100 30" preserveAspectRatio="none" aria-hidden="true"><polyline points=${v.map((y, i) => `${i * 100 / n},${27 - 24 * (y - low) / span}`).join(' ')} vector-effect="non-scaling-stroke"/></svg>`
  }
  return html`<div class="hoopsprogress"><h3>Progress</h3><div class="hoopsplayers">${g.players.map((c, i) => (c.games || i < 2) && html`<div class=${'hoopsplayer k' + Math.min(i, 2)}><strong>${PLAYERS[Math.min(i, 2)]}</strong><span class="muted small">${c.games ? `${c.height_m ? Math.round(c.height_m * 100) + ' cm · ' : ''}${c.games} ${c.games === 1 ? 'training' : 'trainings'} · ${c.minutes} min` : 'Not met yet'}</span>
      ${c.stats.map(k => k.now != null && html`<div class="hoopsrow"><span>${STATS[k.id][0]}${k.level ? html` <small class="muted">level ${k.level}</small>` : ''}</span>${k.days.length > 1 ? line(k.id, k.days) : html`<i/>`}<span><small class="muted">${show(k.id, k.first)} → </small><b>${show(k.id, k.now)}</b></span></div>`)}</div>`)}</div></div>`
}

export function Games({ cluster, toast, roomName }) {
  const walls = cluster?.walls || []
  const { records, refreshing, load } = useWallMedia(walls, 'games')
  const [selected, setSelected] = useState('pong'), [hosts, setHosts] = useState({}), [busy, setBusy] = useState(false), [defs, setDefs] = useState([])
  const loadDefs = () => api('/api/settings').then(r => setDefs((r?.settings || []).filter(d => d.group === 'games'))).catch(() => {})
  useEffect(() => { loadDefs(); addEventListener('polyorama-settings', loadDefs); return () => removeEventListener('polyorama-settings', loadDefs) }, [])
  const game = GAMES.find(g => g.id === selected)
  const candidates = walls.filter(w => w.online && records[w.unit_id]?.[selected]?.here)
  const host = candidates.find(w => w.unit_id === hosts[selected]) || candidates.find(w => records[w.unit_id][selected].open) || candidates[0]
  const g = host ? records[host.unit_id]?.[selected] : null
  const act = async (action, more = {}) => {
    if (!host || busy) return
    setBusy(true)
    try { checked(await post(memberPath(host.unit_id, '/api/games/' + selected + '?' + q({ action, ...more })))); await load(); toast(action === 'close' ? 'Game closed' : action === 'clear' ? 'Wall cleared' : `Game ${action === 'new' ? 'restarted' : action === 'open' ? 'opened' : 'moved on'} on ${host.name}`) }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }
  const setShared = async (d, v) => { checked(await api('/api/settings', { method: 'POST', body: { [d.key]: v } })); loadDefs(); toast(t('web_saved_all')) }
  const settings = defs.filter(d => selected === 'pong' ? d.key.startsWith('pong_') : d.key.startsWith(selected + '_'))
  const known = walls.filter(w => w.online).every(w => records[w.unit_id] && !records[w.unit_id].error && !records[w.unit_id][selected]?.error)
  return html`<div class="medialibrary gameslibrary">
    <div class="top"><div><div class="eyebrow">${roomName || 'Your room'} / Library</div><h1>Games</h1><p class="sub">Make room for a little play.</p></div><a class="btn small" href="#/room/sensors"><${Icon} name="GEAR" size=${16}/> Kinect setup</a></div>
    <div class="gamegrid">${GAMES.map(item => {
      const live = walls.filter(w => records[w.unit_id]?.[item.id]?.open)
      return html`<button class=${'gamecard ' + (selected === item.id ? 'selected' : '')} aria-pressed=${selected === item.id} onClick=${() => { setSelected(item.id); document.querySelector('.gamesession')?.scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'start' }) }}>
        <${GameArt} game=${item.id}/><div class="gamecardbody"><span class="eyebrow">${item.tag}</span><h2>${item.name}</h2><p>${item.hint}</p><div class="gamecardfoot"><span>${item.players || '1–2 players · Kinect'}</span><span class=${live.length ? 'mediastatus active' : 'mediastatus'}>${live.length ? 'Live on ' + live.map(w => w.name).join(', ') : 'Explore game →'}</span></div></div></button>`
    })}</div>
    <section class="gamesession" aria-label=${game.name + ' details'}>
      <div class="gameintro"><div class="eyebrow">${g?.open ? 'Live session' : 'How to play'}</div><h2>${game.name}</h2><p>${game.description}</p><details><summary>Rules & movement</summary><p class="muted">${t(game.rules)}</p></details><div class="gamefacts"><span><${Icon} name="PONG" size=${20}/> No handheld controller</span><span><${Icon} name="ROOM" size=${20}/> Clear space to move</span></div></div>
      <div class="gamelaunch">
        <label class="f">Play on<select aria-label="Game projector" value=${host?.unit_id || ''} disabled=${!candidates.length || busy} onChange=${e => setHosts(o => ({ ...o, [selected]: e.target.value }))}>
          ${!candidates.length && html`<option value="">${refreshing ? 'Checking projectors…' : 'No Kinect ready'}</option>`}${candidates.map(w => html`<option value=${w.unit_id}>${wallLabel(w)}</option>`)}</select></label>
        <p class="muted small">${host ? 'Kinect connected · ' + (g.open ? PHASE[g.phase] || 'Game open' : 'Ready to play') : refreshing ? 'Finding a Kinect in this room…' : !known ? 'Some projectors could not be checked. Reconnect or retry.' : 'Connect a Kinect to an online projector in this room to play.'}</p>
        ${!host && html`<button class="btn small" disabled=${refreshing} onClick=${load}>Check again</button>`}
        <div class="row"><button class="btn primary" disabled=${!host || busy} onClick=${() => act(g?.open ? game.again || 'new' : 'open')}><${Icon} name="PLAY" size=${18}/>${busy ? 'Working…' : g?.open ? game.againLabel || 'New match' : 'Play ' + game.name}</button>${g?.open && html`<button class="btn" disabled=${busy} onClick=${() => act('close')}>Close game</button>`}</div>
        ${g?.open && selected === 'duck' && html`<div class="matchscore" aria-live="polite"><div><span>Points</span><strong>${g.score ?? 0}<small> ×${g.multiplier || 1}</small></strong><span>Record ${g.records?.[g.level] || 0}</span></div><div><span>Feathers</span><strong>${g.feathers ?? 0}<small> / 10</small></strong></div><div><span>Hits</span><strong>${g.hits ?? 0}<small> / ${g.throws ?? 0}</small></strong></div></div>`}
        ${g?.open && selected !== 'duck' && selected !== 'hoops' && html`<div class="matchscore" aria-live="polite">${[0, 1].map(i => html`<div><span>${i ? 'Right player' : 'Left player'}</span><strong>${(selected === 'pong' ? g.score : g.life)?.[i] ?? '–'}<small>${selected === 'fight' ? ' HP' : ''}</small></strong><span>${g.sides?.[i]?.player ? 'Player tracked' : g.sides?.[i]?.bot ? selected === 'fight' ? 'Training dummy' : 'Computer' : 'Step into position'}</span>${g.sides?.[i]?.height_cm && html`<small>${g.sides[i].height_cm.join('–')} cm</small>`}</div>`)}</div>
          <p class="muted small">${PHASE[g.phase] || 'Game open'}${g.round ? ' · Round ' + g.round : ''}${g.seconds_left != null && selected === 'fight' ? ' · ' + g.seconds_left + 's remaining' : ''}${g.stats?.longest_rally != null ? ' · Best rally ' + g.stats.longest_rally : ''}${g.step_apart ? ' · Step apart to continue' : ''}${g.winner ? ' · ' + g.winner + ' wins' : ''}</p>`}
        ${g?.open && selected === 'hoops' && html`<div class="row"><button class="btn small" disabled=${busy} onClick=${() => act('prev')}>Drill before</button><button class="btn small" disabled=${busy} onClick=${() => act('next')}>Next drill</button></div>`}
        ${selected === 'hoops' && g?.players && html`<${Progress} g=${g}/>`}
      </div>
    </section>
    <details class="mediasettings"><summary><${Icon} name="GEAR" size=${18}/> ${game.name} settings <span class="muted small">Shared across your home</span></summary><div class="grid setgrid">${settings.map(d => html`<${DefCard} key=${d.key} d=${d} value=${d.value} onSet=${v => setShared(d, v)}/>`)}${!settings.length && html`<p class="muted">No game settings available.</p>`}</div></details>
  </div>`
}
