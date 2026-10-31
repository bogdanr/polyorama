// A plan marker is an authored object; a unit id is its optional real-world identity.
// Resolve presentation separately so refresh/rename never edits geometry or saves the plan.
export const PROJECTOR_COLORS = ['#3FD8E8', '#FFB54A', '#FF5CA8', '#A6E86B', '#A88BFF', '#5A9BFF']
export const projectorColor = number => PROJECTOR_COLORS[((Math.max(1, Number(number) || 1) - 1) % PROJECTOR_COLORS.length)]
export const projectorLabel = unit => `#${unit.number} ${unit.name || ''}`.trim()
export function displayDoc(doc, units) {
  const byId = new Map(units.map(u => [u.unit_id, u]))
  return { ...doc, projectors: doc.projectors.map(p => {
    const u = byId.get(p.unit)
    return u ? { ...p, name: projectorLabel(u), color: projectorColor(u.number) } : p
  }) }
}
// Canvas drags operate on the displayed document. Retain authored identity fallbacks on save.
export function authoredDoc(next, original) {
  const byId = new Map(original.projectors.map(p => [p.id, p]))
  return { ...next, projectors: next.projectors.map(p => {
    const old = byId.get(p.id)
    return old?.unit ? { ...p, name: old.name, color: old.color } : p
  }) }
}
export function matchProjector(doc, markerId, unitId, units, move = false) {
  if (!doc.projectors.some(p => p.id === markerId)) throw new Error('missing marker')
  if (unitId && !units.some(u => u.unit_id === unitId)) throw new Error('missing unit')
  if (unitId && !move && doc.projectors.some(p => p.id !== markerId && p.unit === unitId)) throw new Error('already matched')
  return { ...doc, projectors: doc.projectors.map(p => {
    if (p.id === markerId) { const { unit, ...rest } = p; return unitId ? { ...rest, unit: unitId } : rest }
    if (move && unitId && p.unit === unitId) { const { unit, ...rest } = p; return rest }
    return p
  }) }
}

export function displayWarnings(warnings, authored, shown) {
  const names = new Map(authored.projectors.map((p,i) => [p.name, shown.projectors[i].name]))
  return warnings.map(w => ({ ...w, ...Object.fromEntries(['name','a','b'].filter(k => w[k]).map(k => [k, names.get(w[k]) || w[k]])) }))
}
