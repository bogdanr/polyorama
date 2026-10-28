import { html, useState } from '../../vendor/preact-htm.js'
import { post, setSession } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Bars } from '../core/ui.js'

// ---- Login ---------------------------------------------------------------------------------------

export function Login({ onDone }) {
  const [pin, setPin] = useState('')
  const [err, setErr] = useState('')
  const submit = async e => {
    e.preventDefault()
    setErr('')
    try {
      const r = await post('/api/auth/login', { pin })
      if (r?.session) setSession(r.session)
      onDone()
    } catch (x) { setErr(x.message.includes('wrong') ? t('web_wrong_pin') : x.message); setPin('') }
  }
  return html`<form class="login" onSubmit=${submit}><div class="box">
    <div class="brand"><${Bars} /><span class="name">Polyorama</span></div>
    <h1>${t('web_login_title')}</h1>
    <input type="password" inputmode="numeric" autocomplete="current-password" maxlength="8" autofocus
      value=${pin} onInput=${e => setPin(e.target.value.replace(/\D/g, ''))} />
    <div class="err-text">${err}</div>
    <button class="btn primary" disabled=${pin.length < 4}>${t('web_login')}</button>
  </div></form>`
}
