// The page works without this file: it lights the walls of the first screen, switches the three homes and fills in the file sizes.
const still = matchMedia('(prefers-reduced-motion: reduce)').matches || navigator.connection?.saveData

/** Loads the film of the walls: the size this screen needs, after the page itself is in. */
function film(video, ready) {
  if (still) return
  const small = innerWidth * devicePixelRatio < 1300 ? '-small' : ''
  for (const [ext, type] of [['webm', 'video/webm; codecs="vp9"'], ['mp4', 'video/mp4']]) {
    const s = document.createElement('source'); s.src = `${video.dataset.src}${small}.${ext}`; s.type = type; video.append(s)
  }
  video.addEventListener('playing', () => ready?.(), { once: true })
  video.load()
  // Plays only while it is on the screen, and not after the visitor paused it.
  const button = document.querySelector('[data-pause]'), names = [button.getAttribute('aria-label'), button.dataset.play]
  let seen = false, held = false
  const run = () => { if (seen && !held) video.play().catch(() => {}); else video.pause() }
  new IntersectionObserver(([e]) => { seen = e.isIntersecting; run() }).observe(video.closest('section'))
  button.hidden = false
  button.onclick = () => {
    held = !held; run(); button.setAttribute('aria-label', names[+held])
    button.querySelector('path').setAttribute('d', held ? 'M7 4l9 6-9 6z' : 'M7 4v12M13 4v12')
  }
}

/** The − N + of the first screen. It lights one wall, then the others join it once; after that the visitor has the buttons. */
function counter(max, show) {
  const out = document.querySelector('[data-count]'), more = document.querySelector('[data-more]'), less = document.querySelector('[data-less]')
  let n = 0, timer = 0
  const set = k => {
    n = Math.min(max, Math.max(1, k)); show(n)
    out.innerHTML = `<b>${n}</b> ${n === 1 ? out.dataset.one : out.dataset.many}`
    less.disabled = n === 1; more.disabled = n === max
  }
  const by = d => { clearTimeout(timer); set(n + d) }
  more.onclick = () => by(1); less.onclick = () => by(-1)
  if (still) return set(3)
  set(1)
  const next = () => { if (n < 3) { set(n + 1); timer = setTimeout(next, 1700) } }
  timer = setTimeout(next, 2200)
}

// The first screen: standing in the room. One film, a piece of it on every wall; the head turns a little with the pointer.
const room = document.querySelector('[data-room]')
if (room) {
  const video = room.querySelector('video'), [left, front, right, floor] = room.querySelectorAll('canvas'), box = room.querySelector('.box')
  const walls = [[left, 0], [front, 1], [right, 2]].map(([c, i]) => [c.getContext('2d'), i]), light = floor.getContext('2d')
  const draw = (src, w, h) => {
    for (const [g, i] of walls) g.drawImage(src, w / 3 * i, 0, w / 3, h, 0, 0, g.canvas.width, g.canvas.height)
    light.save(); light.scale(1, -1); light.drawImage(src, w / 3, h * .3, w / 3, h * .7, 0, -200, 400, 200); light.restore()
  }
  const poster = new Image(); poster.src = video.dataset.src + '.webp'
  poster.onload = () => {
    draw(poster, poster.width, poster.height); floor.classList.add('on')
    counter(3, n => { front.classList.add('on'); right.classList.toggle('on', n > 1); left.classList.toggle('on', n > 2) })
  }
  if (!still) {
    const next = f => video.requestVideoFrameCallback ? video.requestVideoFrameCallback(f) : requestAnimationFrame(f)
    const loop = () => { if (video.readyState > 1) draw(video, video.videoWidth, video.videoHeight); next(loop) }
    film(video, loop)
    addEventListener('pointermove', e => { if (e.pointerType === 'mouse') box.style.setProperty('--yaw', `${(e.clientX / innerWidth - .5) * -14}deg`) })
  }
}

// The three homes: tabs, with the arrow keys as well.
const tabs = [...document.querySelectorAll('[role=tab]')]
const open = (t, focus) => {
  for (const x of tabs) {
    const on = x === t; x.setAttribute('aria-selected', on); x.tabIndex = on ? 0 : -1
    document.getElementById(x.getAttribute('aria-controls')).hidden = !on
  }
  if (focus) t.focus()
}
tabs.forEach((t, i) => {
  t.onclick = () => open(t)
  t.onkeydown = e => { const d = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key]; if (d) { e.preventDefault(); open(tabs[(i + d + tabs.length) % tabs.length], true) } }
})

// The version and size of the newest files, when GitHub answers; the links work either way.
const sizes = document.querySelectorAll('[data-size]')
if (sizes.length) fetch('https://api.github.com/repos/bogdanr/polyorama/releases/latest').then(r => r.ok ? r.json() : null).then(d => {
  for (const s of sizes) {
    const a = d?.assets?.find(x => x.name === s.dataset.size)
    if (a) s.textContent = `${d.tag_name.replace(/^v/, '')}, ${Math.round(a.size / 1e6)} MB`
  }
}).catch(() => {})
