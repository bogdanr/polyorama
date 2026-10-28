// Polyorama Studio: preparing assets in the browser (content packs v5), so the projector only
// plays finished files. Images -> WebP at a sane size; a 3D model (glTF) -> a sprite sheet of its
// animation, rendered with three.js. A few seconds on any laptop; nothing runs on the projector.

const THREE_URL = new URL('../planner/vendor/three/three.module.min.js', import.meta.url).href
const GLTF_URL = new URL('../planner/vendor/three/addons/GLTFLoader.js', import.meta.url).href

/** A credit entry for mood.json (shown when publishing later). */
export const credit = (file, source, author, license, prompt) => ({ file, source, author: author || '', license: license || '', ...(prompt ? { prompt: String(prompt).slice(0, 300) } : {}) })

async function canvasBytes(cv, type = 'image/webp', q = 0.9) {
  const blob = cv.convertToBlob ? await cv.convertToBlob({ type, quality: q }) : await new Promise(r => cv.toBlob(r, type, q))
  // Browsers without a WebP encoder give PNG back: keep whatever came out.
  return { bytes: new Uint8Array(await blob.arrayBuffer()), url: URL.createObjectURL(blob), type: blob.type }
}

function canvas(w, h) {
  if (typeof OffscreenCanvas !== 'undefined') return new OffscreenCanvas(w, h)
  const c = document.createElement('canvas'); c.width = w; c.height = h; return c
}

/** Any image bytes -> WebP no larger than [max] px a side. */
export async function imageToFile(bytes, { max = 1024 } = {}) {
  const bmp = await createImageBitmap(new Blob([bytes]), { premultiplyAlpha: 'none' })
  const k = Math.min(1, max / Math.max(bmp.width, bmp.height))
  const w = Math.max(1, Math.round(bmp.width * k)), h = Math.max(1, Math.round(bmp.height * k))
  const cv = canvas(w, h)
  cv.getContext('2d').drawImage(bmp, 0, 0, w, h)
  bmp.close?.()
  return { ...(await canvasBytes(cv)), width: w, height: h }
}

/**
 * A glTF model (files from a .glb or a zipped .gltf) -> a sprite sheet.
 * frames of its first animation (or a turn), [size] px each, laid out in a near-square grid.
 * mode: lit (shaded colour, transparent background), glow (white-ish emissive shape for add
 * blending), silhouette (black shape).
 */
export async function modelToAtlas(files, { frames = 16, size = 128, mode = 'lit', view = 'side' } = {}) {
  const THREE = await import(THREE_URL)
  const { GLTFLoader } = await import(GLTF_URL)
  frames = Math.min(32, Math.max(4, frames | 0))
  size = Math.min(256, Math.max(64, size | 0))
  const urls = {}
  for (const [n, v] of Object.entries(files)) urls[n] = URL.createObjectURL(new Blob([v]))
  const main = Object.keys(files).find(n => /\.glb$/i.test(n)) || Object.keys(files).find(n => /\.gltf$/i.test(n))
  if (!main) throw new Error('no .glb or .gltf in the download')
  const manager = new THREE.LoadingManager()
  manager.setURLModifier(u => { const n = decodeURIComponent(u.split('/').pop().split('?')[0]); return urls[n] || u })
  const gltf = await new GLTFLoader(manager).loadAsync(urls[main])
  const scene = new THREE.Scene()
  const root = gltf.scene
  scene.add(root)
  // Fit: centre the model, unit height.
  const box = new THREE.Box3().setFromObject(root)
  const c = box.getCenter(new THREE.Vector3()), s = box.getSize(new THREE.Vector3())
  const k = 1.8 / Math.max(s.x, s.y, s.z, 1e-6)
  root.position.sub(c.multiplyScalar(k)); root.scale.setScalar(k)
  root.traverse(o => {
    if (!o.isMesh) return
    const mats = Array.isArray(o.material) ? o.material : [o.material]
    o.material = mats.map(m => mode === 'lit' ? m : new THREE.MeshBasicMaterial({ color: mode === 'glow' ? 0xffffff : 0x000000, side: THREE.DoubleSide }))
    if (o.material.length === 1) o.material = o.material[0]
  })
  if (mode === 'lit') { scene.add(new THREE.HemisphereLight(0xffffff, 0x222233, 2.2)); const d = new THREE.DirectionalLight(0xffffff, 2); d.position.set(1, 2, 3); scene.add(d) }
  const cam = new THREE.OrthographicCamera(-1.1, 1.1, 1.1, -1.1, 0.1, 20)
  const setView = a => {
    const r = 5
    if (view === 'front') cam.position.set(0, 0, r)
    else if (view === 'top') cam.position.set(0, r, 0.001)
    else if (view === 'turn') cam.position.set(Math.sin(a) * r, 0.6, Math.cos(a) * r)
    else cam.position.set(r, 0, 0)
    cam.lookAt(0, 0, 0)
  }
  const cols = Math.ceil(Math.sqrt(frames)), rows = Math.ceil(frames / cols)
  const cv = document.createElement('canvas')
  cv.width = size; cv.height = size
  const renderer = new THREE.WebGLRenderer({ canvas: cv, alpha: true, antialias: true, preserveDrawingBuffer: true })
  renderer.setClearColor(0x000000, 0)
  renderer.outputColorSpace = THREE.SRGBColorSpace
  const mixer = gltf.animations.length ? new THREE.AnimationMixer(root) : null
  const clip = gltf.animations[0]
  if (mixer) mixer.clipAction(clip).play()
  const sheet = canvas(cols * size, rows * size)
  const g = sheet.getContext('2d')
  for (let i = 0; i < frames; i++) {
    if (mixer) mixer.setTime(clip.duration * i / frames)
    // Animated: a fixed camera (or a turn if asked). Still models: always a slow turn.
    if (view === 'turn' || !mixer) { const v0 = view; view = 'turn'; setView(TAU * i / frames); view = v0 } else setView(0)
    renderer.render(scene, cam)
    g.drawImage(cv, (i % cols) * size, Math.floor(i / cols) * size)
  }
  renderer.dispose()
  Object.values(urls).forEach(URL.revokeObjectURL)
  const out = await canvasBytes(sheet)
  return { ...out, cols, rows, frames, aspect: 1, animated: !!mixer }
}
const TAU = Math.PI * 2

/** A file's thumbnail URL for the Assets tray. */
export function previewUrl(name, v) {
  if (typeof v === 'string') return null
  const t = /\.(png|webp|jpe?g)$/i.test(name) ? 'image/' + (name.split('.').pop().toLowerCase().replace('jpg', 'jpeg')) : /\.(ogg|opus)$/i.test(name) ? 'audio/ogg' : /\.mp3$/i.test(name) ? 'audio/mpeg' : /\.wav$/i.test(name) ? 'audio/wav' : null
  return t ? URL.createObjectURL(new Blob([v], { type: t })) : null
}
