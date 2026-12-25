// The launcher's 20 line icons (launcher/Design.kt, enum Icon) as SVG: the same 100x100 box and
// the same geometry, so the web UI and the wall share one icon family. Stroke = currentColor.

const ray = (n, r0, r1, off = 0) => Array.from({ length: n }, (_, i) => {
  const a = (i * 360 / n + off) * Math.PI / 180, c = Math.cos(a), s = Math.sin(a)
  return `M${(50 + c * r0).toFixed(2)} ${(50 + s * r0).toFixed(2)}L${(50 + c * r1).toFixed(2)} ${(50 + s * r1).toFixed(2)}`
}).join('')

// Android drawArc(start -60°, sweep 300°) on a circle: from 300° clockwise to 240°.
const arc = (cx, cy, r) => {
  const p = d => [cx + r * Math.cos(d * Math.PI / 180), cy + r * Math.sin(d * Math.PI / 180)].map(v => v.toFixed(2)).join(' ')
  return `M${p(-60)}A${r} ${r} 0 1 1 ${p(240)}`
}

const star = (cx, cy, r) => `M${cx} ${cy - r}Q${cx} ${cy} ${cx + r} ${cy}Q${cx} ${cy} ${cx} ${cy + r}Q${cx} ${cy} ${cx - r} ${cy}Q${cx} ${cy} ${cx} ${cy - r}`
const wave = y => `M12 ${y}C30 ${y - 12} 40 ${y + 12} 56 ${y}C70 ${y - 12} 80 ${y + 12} 90 ${y}`
const grid = () => [0, 1, 2].flatMap(i => [0, 1, 2].map(j => `<rect x="${14 + i * 26}" y="${14 + j * 26}" width="20" height="20" rx="4"/>`)).join('')

export const ICONS = {
  HOME: '<path d="M12 46L50 14L88 46M24 38V84H76V38M42 84V60H58V84"/>',
  GHOST: '<path d="M22 84V42A28 28 0 0 1 78 42V84L64 74L50 84L36 74Z"/><circle cx="40" cy="43" r="3"/><circle cx="60" cy="43" r="3"/>',
  GRAVE: '<path d="M22 84H78M30 84V40A20 20 0 0 1 70 40V84M50 34V60M40 44H60"/>',
  BUG: '<path d="M59.3 38.4C66 43.6 62.4 55.1 54.9 64.7C45.6 76.6 34.4 81 29.2 76.9C24.1 72.9 25.6 61 34.9 49.1C42.4 39.5 52.7 33.2 59.3 38.4ZM41.8 42.6C43.3 49.7 52.2 56.7 59.5 56.5M47.8 53.2L29.8 76.2M57 35.4C64.3 24.4 62.1 11.9 49.3 5.5M62.9 40C71.7 30.2 84.3 29.3 93.7 40.2M44.1 39.6L38.3 30.3L41.5 18.5M61.9 53.5L72.3 56.9L83 50.9M33.7 50.6L23 42.2L11.7 42.9M53.7 66.2L64.5 74.6L66.5 85.7M27.5 62.4L15.8 60.5L9.5 68.6M43.8 75.1L48.4 86L42.1 94.1"/>',
  LAMP: '<path d="M30 58A28 28 0 1 1 70 58L62 70H38ZM40 80H60M44 88H56"/>',
  BRUSH: '<circle cx="26" cy="30" r="7"/><path d="M26 37L28 64L18 88M28 64L38 88M27 44L16 60M27 44L42 34M44 32C52 18 70 12 80 18C92 26 86 44 74 44C62 44 62 30 74 30"/>',
  HOOPS: '<path d="M43 28L38 54L53 69L47 91M38 54L27 71L13 82M43 32L58 44L73 47M43 32L27 42L21 56M65 74L91 74M78 61L78 87"/><circle cx="46" cy="16" r="9"/><circle cx="78" cy="74" r="13"/>',
  DUCK: '<path d="M12 48L25 41C25 21 55 21 55 42C55 50 50 53 53 57C64 62 76 59 87 46C91 67 79 80 57 80L45 80C25 80 21 65 31 54C28 52 26 50 25 47L12 48M48 66C54 73 66 72 71 65M34 34L47 38M10 91C20 85 30 97 40 91C50 85 60 97 70 91C76 88 82 88 88 91M66 25L59 29"/><circle cx="39.5" cy="43.5" r="1.2"/><circle cx="80" cy="17" r="9"/>',
  FIGHT: '<path d="M20 78L36 54L26 38L40 22L54 38L68 28L82 44L66 62L48 58L38 82M40 22L46 12M54 38L62 16"/>',

  POWER: `<path d="${arc(50, 52, 28)}M50 14V50"/>`,
  POWER_ALL: `<path d="${arc(50, 50, 20)}M50 22V50M12 36V64M88 36V64"/>`,
  SUN: `<circle cx="50" cy="50" r="15"/><path d="${ray(8, 26, 38)}"/>`,
  KEYSTONE: `<path d="M26 24H74L88 76H12ZM50 34V66M38 50H62"/>`,
  IDENTIFY: `<circle cx="50" cy="50" r="34"/><circle cx="50" cy="50" r="14"/><path d="M50 6V22M50 78V94M6 50H22M78 50H94"/>`,
  FILM: `<rect x="10" y="26" width="80" height="48" rx="8"/><path d="M36 26V74M64 26V74M10 50H36M64 50H90"/>`,
  SPARK: `<path d="${star(42, 54, 32)}${star(76, 22, 13)}"/>`,
  WAVES: `<path d="${wave(34)}${wave(50)}${wave(66)}"/>`,
  GEAR: `<circle cx="50" cy="50" r="13"/><circle cx="50" cy="50" r="30"/><path d="${ray(8, 30, 42, 22.5)}"/>`,
  PLAY: `<rect x="10" y="22" width="80" height="56" rx="18"/><path d="M42 36L64 50L42 64Z"/>`,
  PLEX: `<path d="M34 16L70 50L34 84"/>`,
  GLOBE: `<circle cx="50" cy="50" r="36"/><ellipse cx="50" cy="50" rx="18" ry="36"/><path d="M14 50H86"/>`,
  GRID: grid(),
  PULSE: `<path d="M8 54H30L40 28L54 78L64 46L72 54H92"/>`,
  APP: `<rect x="16" y="16" width="68" height="68" rx="16"/><path d="M50 34V66M34 50H66"/>`,
  TAG: `<path d="M20 28H58L84 50L58 72H20Z"/><circle cx="36" cy="50" r="7"/>`,
  MOON: `<path d="M66 20A34 34 0 1 0 66 80A30 30 0 0 1 66 20Z"/>`,
  THERMO: `<rect x="42" y="14" width="16" height="46" rx="8"/><circle cx="50" cy="72" r="16"/><path d="M50 30V62M58 26H68M58 38H68"/>`,
  LOCK: `<rect x="24" y="46" width="52" height="38" rx="10"/><path d="M34 46V36A16 16 0 0 1 66 36V46"/><circle cx="50" cy="64" r="5"/>`,
  CLOCK: `<circle cx="50" cy="50" r="36"/><path d="M50 28V50L64 60"/>`,
  ROOM: `<path d="M36 8H64V36H92V64H64V92H36V64H8V36H36ZM36 36H64V64H36Z"/>`,
  KINECT: `<rect x="8" y="26" width="84" height="30" rx="12"/><circle cx="30" cy="41" r="6"/><circle cx="70" cy="41" r="6"/><path d="M50 56V74M30 78H70"/>`,
  // An amphora (same as the launcher's AMPHORA): rim, neck, handles, belly, foot.
  AMPHORA: '<path d="M37 9H63M41 9V22C41 28 23 31 23 50C23 70 39 79 44 86H56C61 79 77 70 77 50C77 31 59 28 59 22V9M44 86V92H56V86M41 14C27 13 19 24 28 37M59 14C73 13 81 24 72 37"/>',
  // The entity (same as the launcher's ENTITY): an open ring and a droplet at its opening.
  ENTITY: '<path d="M77.7 34A32 32 0 1 1 50 18"/><circle cx="70" cy="15.4" r="5"/>',
  // ChromaDepth (same as the launcher's PRISM): a beam into a prism, fanning out.
  SNOWFLAKE: '<path d="M50.0 50.0L50.0 8.0M50.0 30.0L40.8 20.8M50.0 30.0L59.2 20.8M50.0 18.0L44.3 12.3M50.0 18.0L55.7 12.3M50.0 50.0L86.4 29.0M67.3 40.0L70.7 27.4M67.3 40.0L79.9 43.4M77.7 34.0L79.8 26.3M77.7 34.0L85.4 36.1M50.0 50.0L86.4 71.0M67.3 60.0L79.9 56.6M67.3 60.0L70.7 72.6M77.7 66.0L85.4 63.9M77.7 66.0L79.8 73.7M50.0 50.0L50.0 92.0M50.0 70.0L59.2 79.2M50.0 70.0L40.8 79.2M50.0 82.0L55.7 87.7M50.0 82.0L44.3 87.7M50.0 50.0L13.6 71.0M32.7 60.0L29.3 72.6M32.7 60.0L20.1 56.6M22.3 66.0L20.2 73.7M22.3 66.0L14.6 63.9M50.0 50.0L13.6 29.0M32.7 40.0L20.1 43.4M32.7 40.0L29.3 27.4M22.3 34.0L14.6 36.1M22.3 34.0L20.2 26.3"/>',
  PRISM: '<path d="M42 20L72 76H12ZM4 58L27 48L59 52M59 52L96 30M59 52L96 52M59 52L96 74"/>',
  // Anaglyph (same as the launcher's ANAGLYPH): a pair of 3D glasses, the left lens hatched.
  ANAGLYPH: '<rect x="10" y="36" width="34" height="28" rx="10"/><rect x="56" y="36" width="34" height="28" rx="10"/><path d="M44 46Q50 38 56 46M10 42L4 30M90 42L96 30M18 58L34 42M26 60L38 48"/>',
  // Ferestre (same as the launcher's WINDOW): two sashes on a sill, a handle on each.
  WINDOW: '<rect x="18" y="12" width="64" height="68"/><path d="M50 12V80M43 42V54M57 42V54"/><rect x="10" y="80" width="80" height="8"/>',
  // Sport (same as the launcher's SPORT): a stick man in the bottom of a squat, arms forward.
  SPORT: '<circle cx="50" cy="20" r="9"/><path d="M46 32L32 60H62L52 88H66M45 38L82 40M12 94H88"/>',
  // Learn (same as the launcher's ABACUS): a frame, three rods and their beads.
  ABACUS: '<rect x="10" y="12" width="80" height="76"/><path d="M10 31H90M10 50H90M10 69H90"/><circle cx="25" cy="31" r="7"/><circle cx="43" cy="31" r="7"/><circle cx="25" cy="50" r="7"/><circle cx="43" cy="50" r="7"/><circle cx="61" cy="50" r="7"/><circle cx="25" cy="69" r="7"/><circle cx="75" cy="69" r="7"/>',
  // A framed picture (same as the launcher's FRAME): frame, mat, a hill and the sun.
  FRAME: `<rect x="14" y="20" width="72" height="60"/><rect x="24" y="30" width="52" height="40"/><path d="M24 70L42 50L54 62L62 54L76 70"/><circle cx="64" cy="40" r="4"/>`,
  // Art collections: an easel holding a canvas.
  EASEL: `<rect x="24" y="14" width="52" height="42"/><path d="M50 56V88M36 56L24 88M64 56L76 88M50 8V14"/>`,
  // Games (same as the launcher's PONG): two paddles, the ball and its trail.
  PONG: `<path d="M16 30V56M84 46V72M26 58L40 50"/><circle cx="52" cy="44" r="6"/>`,
  // Bluetooth devices (plan v1): the rune and one icon per kind of device (launcher Design.kt, same geometry).
  BT: `<path d="M30 32L70 68L50 86V14L70 32L30 68"/>`,
  SPEAKER: `<rect x="8" y="30" width="84" height="44" rx="16"/><circle cx="32" cy="52" r="10"/><circle cx="68" cy="52" r="10"/>`,
  HEADPHONES: `<path d="M18 64V52A32 32 0 0 1 82 52V64"/><rect x="12" y="58" width="16" height="26" rx="6"/><rect x="72" y="58" width="16" height="26" rx="6"/>`,
  GAMEPAD: `<path d="M30 30H70C84 30 92 46 92 62C92 76 82 80 74 70L66 60H34L26 70C18 80 8 76 8 62C8 46 16 30 30 30Z"/><path d="M28 40V52M22 46H34"/><circle cx="66" cy="42" r="2"/><circle cx="74" cy="50" r="2"/>`,
  KEYS: `<rect x="8" y="28" width="84" height="48" rx="6"/><path d="M29 54V76M50 54V76M71 54V76M24 28V54H34V28M45 28V54H55V28M66 28V54H76V28"/>`,
  HEADBAND: `<circle cx="50" cy="54" r="32"/><path d="M20 44Q50 28 80 44"/><path d="M32 64H42L46 56L52 72L56 64H68"/>`,
  KEYBOARD: `<rect x="8" y="30" width="84" height="44" rx="8"/><path d="M22 44H24M36 44H38M50 44H52M64 44H66M78 44H80M30 60H70"/>`,
  REMOTE: `<rect x="34" y="8" width="32" height="84" rx="12"/><circle cx="50" cy="30" r="8"/><path d="M44 56H56M44 70H56"/>`,
}

/** `<svg>` markup for an icon name (unknown names fall back to GRID). */
export function iconSvg(name, size = 28, stroke = 6) {
  const body = ICONS[name] || ICONS.GRID
  return `<svg viewBox="0 0 100 100" width="${size}" height="${size}" fill="none" stroke="currentColor" ` +
    `stroke-width="${stroke}" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${body}</svg>`
}
