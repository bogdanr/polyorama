// Polyorama Planner – model catalog (plan planner-3d v2, phase 4).
// Every number carries where it comes from: 'claimed' (vendor), 'estimate' (our guess, plan
// 360-rig v1 §2) or 'measured' (none yet: Phase 0 of the 360-rig plan fills them in).
//
// Projector optics:
//   throw_ratio = distance / image width.
//   offset      = vertical lens offset in % of half the image height: 0 = the image is centred on
//                 the optical axis, 100 = its bottom edge sits on the axis (typical table projector,
//                 the image rises above the lens; upside-down mounting flips it below).
//   lumens      = {claimed, estimate, measured}; the document setting picks which one is used
//                 (measured falls back to estimate when missing).
//   uniformity  = corner / centre brightness (ANSI-style; the mean stays at `lumens`).
//   digital_zoom = smallest digital zoom factor (image shrinks, flux with it); throw_range =
//                 optical zoom [min, max] throw ratio (custom models only).

export const PROJECTORS = [
  {
    id: 'hy300', kind: 'projector', name: 'HY300', res: [1280, 720], throw_ratio: 1.2, offset: 100,
    lumens: { claimed: 200, estimate: 150, measured: null }, uniformity: 0.7,
    src: { throw_ratio: 'estimate', offset: 'estimate', lumens: 'estimate (claimed 200 "ANSI")' },
    supports_kinect: 'v1',
    digital_zoom: 0.5, // unverified: the OEM menu's "zoom" range is on the measurement list
  },
  {
    // Lens measured by tape and laser on two units, keystone off, 2026-11-15/16 (the agent's
    // AutoKeystone.HY450 has the same figures): 0.98 from the lens's front, the picture centred on the
    // lens axis.
    id: 'hy450max', kind: 'projector', name: 'HY450 Max', res: [1920, 1080], throw_ratio: 0.98, offset: 0,
    lumens: { claimed: 900, estimate: 600, measured: null }, uniformity: 0.75,
    src: { throw_ratio: 'measured', offset: 'measured', lumens: 'estimate (claimed 800–1100)' },
    supports_kinect: 'unknown',
    digital_zoom: 0.5, // unverified
  },
  {
    // Lens measured on one unit the same days (AutoKeystone.HY350): 1.00, centred on the lens axis.
    // Brightness not measured: the HY450 Max's figures until it is.
    id: 'hy350max', kind: 'projector', name: 'HY350 Max', res: [1920, 1080], throw_ratio: 1.0, offset: 0,
    lumens: { claimed: 900, estimate: 600, measured: null }, uniformity: 0.75,
    src: { throw_ratio: 'measured', offset: 'measured', lumens: 'estimate (taken from the HY450 Max)' },
    supports_kinect: 'unknown',
    digital_zoom: 0.5, // unverified
  },
]

// Depth sensors: horizontal × vertical field of view (deg), usable depth range (cm), tilt range of
// the built-in motor (deg, 0 = none) and whether our projectors can run it.
export const SENSORS = [
  {
    id: 'kinect_v1', kind: 'sensor', name: 'Kinect v1', fov: [57, 43], range: [80, 400], motor: 27, usb: '2.0',
    tech: 'structured light', interferes: true, supported: true,
    src: 'claimed (Microsoft)',
  },
  {
    id: 'kinect_v2', kind: 'sensor', name: 'Kinect v2', fov: [70.6, 60], range: [50, 450], motor: 0, usb: '3.0',
    tech: 'time of flight', interferes: false, supported: false,
    src: 'claimed (Microsoft); needs USB 3.0, which HY300 / HY450 Max lack (simulation only)',
  },
]

export const CUSTOM_TEMPLATE = {
  id: '', kind: 'projector', name: 'Custom', res: [1920, 1080], throw_ratio: 1.2, offset: 100,
  lumens: { claimed: 300, estimate: 300, measured: null }, uniformity: 0.8, custom: true,
}

/** All projector models for a document: built-ins first, then the document's custom models. */
export function projectorModels(doc) { return [...PROJECTORS, ...(doc?.custom_models || [])] }

/** Model by id; unknown ids fall back to the HY300 (and are flagged by `known: false`). */
export function projectorModel(doc, id) {
  const m = projectorModels(doc).find(x => x.id === id)
  return m ? { ...m, known: true } : { ...PROJECTORS[0], known: false }
}

/** Sensor model; `override` ('kinect_v1'|'kinect_v2') swaps every sensor for the v1/v2 comparison. */
export function sensorModel(id, override) {
  const want = override || id
  return SENSORS.find(x => x.id === want) || SENSORS[0]
}

/** Lumens actually used for a projector under the document's lumen setting. */
export function lumensOf(model, which = 'estimate') {
  const l = model.lumens || {}
  if (which === 'measured') return l.measured ?? l.estimate ?? l.claimed ?? 0
  if (which === 'claimed') return l.claimed ?? l.estimate ?? 0
  return l.estimate ?? l.claimed ?? 0
}

/** Image size (cm) of a model at perpendicular distance D (cm). */
export function imageSize(model, D) {
  const w = D / model.throw_ratio
  return { w, h: w * model.res[1] / model.res[0] }
}
