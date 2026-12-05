// Library › Moods (one-app plan, phase 3): the Studio is where moods live. Its start screen is the
// library (installed moods, live AI sessions, light shapes, built-in scenes, examples) and opening
// one is the workspace (chat, stage, knobs, code). It runs full-bleed in a frame under the shell's
// navigation; deep links (#example=, #session=, #drawer=connections) pass straight through.
import { html, useRef, useEffect, useState } from '../../vendor/preact-htm.js'
import { t, LANG } from '../core/i18n.js'

export function Moods({ query, roomId, frameUnit, homeId, unavailable, ready }) {
  const kept = useRef(query)
  if (query) kept.current = query
  query = kept.current
  // The frame's address names the room and the projector its calls go through, and a new address
  // loads the Studio again: the chat, and the assistant's turn in progress, are gone. It did so by
  // itself: when the shell learned the rooms after the frame was up (seen on p1, 2026-12-05, on a
  // slow network: 20 s after the page opened, in the middle of a mood being made), and whenever the
  // room's answering projector changed. So the frame waits until the shell knows the rooms (or 5 s),
  // keeps its address for as long as the room and the home are the same, and is told of another
  // projector with a message (core/frame-context.js).
  const [late, setLate] = useState(false)
  useEffect(() => { const t = setTimeout(() => setLate(true), 5000); return () => clearTimeout(t) }, [])
  const now = { room: roomId || '', unit: frameUnit || '', home: homeId || '', unavailable: unavailable ? 1 : 0 }
  const at = useRef(null)
  if (!at.current ? ready || late : (now.room && at.current.room && now.room !== at.current.room) || (now.home && at.current.home && now.home !== at.current.home)) at.current = now
  else if (at.current) { if (!at.current.room) at.current.room = now.room; if (!at.current.home) at.current.home = now.home }
  const frame = useRef(null)
  const tell = () => frame.current?.contentWindow?.postMessage({ polyorama: 'context', unit: now.unit, unavailable: !!now.unavailable }, location.origin)
  useEffect(tell, [now.unit, now.unavailable])
  if (!at.current) return null
  const a = at.current.src || (at.current.src = String(new URLSearchParams({ embed: 1, lang: LANG, room: at.current.room, unit: at.current.unit, home: at.current.home, unavailable: at.current.unavailable })))
  const deep = new URLSearchParams()
  for (const k of ['example', 'session', 'shape', 'drawer', 'view', 'walls', 'code']) if (query?.get(k)) deep.set(k, query.get(k))
  const hash = deep.toString()
  return html`<iframe class="plannerframe studioframe" title=${t('web_pg_moods')} ref=${frame} onLoad=${tell}
    src=${`studio/index.html?${a}${hash ? '#' + hash : ''}`} />`
}
