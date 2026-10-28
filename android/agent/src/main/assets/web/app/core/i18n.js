

// ---- i18n: the launcher's strings.xml (EN/RO), turned into i18n.json at build time ------------

export let STR = { en: {}, ro: {} }
export let LANG = 'en'
export const pickLang = pref => (pref === 'en' || pref === 'ro') ? pref : ((navigator.language || 'en').toLowerCase().startsWith('ro') ? 'ro' : 'en')
// The per-browser language choice is gone (settings cleanup v1): the page follows the walls' setting.
try { localStorage.removeItem('polyorama.lang') } catch (e) { /* private mode */ }
/** t('web_after_s', 3): Android-style %1$s / %1$d placeholders. */
export const t = (key, ...args) => {
  const s = STR[LANG]?.[key] ?? STR.en?.[key] ?? key
  return s.replace(/%(\d)\$[sd]/g, (_, i) => String(args[+i - 1] ?? ''))
}
export const has = key => STR[LANG]?.[key] != null || STR.en?.[key] != null
export const setStr = s => { STR = s }
export const setLang = l => { LANG = l }
