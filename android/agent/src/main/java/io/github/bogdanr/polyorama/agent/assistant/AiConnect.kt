package io.github.bogdanr.polyorama.agent.assistant

import android.content.Context
import android.text.TextUtils
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.core.assistant.AiAccount
import io.github.bogdanr.polyorama.core.assistant.AiLogin
import io.github.bogdanr.polyorama.core.assistant.Assistant
import io.github.bogdanr.polyorama.core.connections.Connections
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * The projector's side of connecting the home's OpenRouter account ([AiLogin] has the rules).
 *
 *   POST /api/assistant/login               -> {"path", "url"}: a new visit, twenty minutes; `url` is what the wall shows as a QR code
 *   POST /api/assistant/login/code?code=    the code typed by hand, when the browser could not come back by itself
 *   GET  /ai/<id>                           sends the browser on to OpenRouter
 *   GET  /ai/<id>/done?code=                the browser is back: the code is exchanged for the key, a page says how it went
 *
 * The two pages need no log-in: the id is known only to who saw the wall or the web page, and works once.
 */
class AiConnect(private val svc: AgentService) {
    enum class Step { WAITING, OPENED, WORKING, DONE, FAILED }
    class Page(val code: Int, val html: String, val to: String? = null)

    private val rnd = SecureRandom()
    private val lock = Any()
    private val open = LinkedHashMap<String, AiLogin>()
    private val steps = java.util.concurrent.ConcurrentHashMap<String, Step>()
    /** What the account can do, once connected; null: not known. */
    @Volatile var account: AiAccount? = null
        private set

    fun start(): AiLogin = synchronized(lock) {
        val now = System.currentTimeMillis()
        open.values.removeAll { it.old(now) }
        while (open.size >= MOST) open.remove(open.keys.first())
        steps.entries.removeAll { it.key !in open && it.value != Step.DONE }
        AiLogin.new(rnd, now).also { open[it.id] = it; steps[it.id] = Step.WAITING }
    }

    /** null: that visit is over. */
    fun step(l: AiLogin): Step? = steps[l.id].takeIf { it == Step.DONE || it == Step.WORKING || !l.old(System.currentTimeMillis()) }

    val waiting: Boolean get() = synchronized(lock) { open.values.any { !it.old(System.currentTimeMillis()) } }

    fun url(l: AiLogin): String? = svc.ipv4()?.let { "http://$it:${AgentService.PORT}${l.path}" }

    fun api(p: String, q: Map<String, String>): RoomAssistant.Out = when (p) {
        "/api/assistant/login" -> start().let { l -> RoomAssistant.Out(200, Json.of("ok" to true, "path" to l.path, "url" to url(l))) }
        else -> {
            val c = AiLogin.code(q["code"])
            // Which visit it belongs to is not in the code: the newest first; a wrong one is refused and stays open.
            val all = synchronized(lock) { open.values.filter { !it.old(System.currentTimeMillis()) }.reversed() }
            if (c == null || all.isEmpty()) RoomAssistant.Out(400, Json.of("error" to words().getString(if (c == null) R.string.ai_login_badcode else R.string.ai_login_over)))
            else {
                val bad = all.asSequence().map { finish(it, c) }.firstOrNull { it != R.string.ai_login_refused } ?: R.string.ai_login_refused
                if (bad == 0) RoomAssistant.Out(200, Json.of("ok" to true)) else RoomAssistant.Out(409, Json.of("error" to words().getString(bad)))
            }
        }
    }

    fun page(path: String, q: Map<String, String>): Page {
        val rest = path.removePrefix(AiLogin.PATH)
        val l = synchronized(lock) { open[rest.substringBefore('/')] }?.takeIf { !it.old(System.currentTimeMillis()) }
        val done = rest.substringAfter('/', "")
        if (l == null) return if (steps[rest.substringBefore('/')] == Step.DONE) said(0) else Page(410, html(R.string.ai_login_over_title, words().getString(R.string.ai_login_over)))
        if (done.isEmpty()) {
            val ip = svc.ipv4() ?: return Page(503, html(R.string.ai_login_failed_title, words().getString(R.string.ai_login_net)))
            steps[l.id] = Step.OPENED
            return Page(302, "", l.page(ip, AgentService.PORT))
        }
        val c = AiLogin.code(q["code"])
        if (done != "done" || c == null) return Page(400, html(R.string.ai_login_failed_title, words().getString(R.string.ai_login_badcode)))
        return said(finish(l, c))
    }

    /** Exchanges [code] and gives the key to the whole home; 0, or the words for what went wrong. */
    private fun finish(l: AiLogin, code: String): Int {
        // Taken out first: a page loaded twice does not use a code twice.
        synchronized(lock) { open.remove(l.id) } ?: return if (steps[l.id] == Step.DONE) 0 else R.string.ai_login_over
        steps[l.id] = Step.WORKING
        val (status, key) = try { exchange(l, code) } catch (e: IOException) { AgentLog.add("ai login: ${e.javaClass.simpleName}: ${e.message}"); -1 to null }
        val bad = when {
            key != null && svc.connections.handle("POST", "/api/connections/key", mapOf("service" to Connections.ASSISTANT, "provider" to Assistant.OPENROUTER.id, "key" to key), "the OpenRouter log-in").code == 200 -> 0
            status == 400 || status == 403 || status == 404 -> R.string.ai_login_refused
            else -> R.string.ai_login_net
        }
        AgentLog.add("ai login: ${if (bad == 0) "connected" else "not connected (HTTP $status)"}")
        if (bad != 0) { synchronized(lock) { open[l.id] = l }; steps[l.id] = Step.FAILED; return bad } // the visit may be tried again until it is old
        if (svc.assistant.provider() == null) svc.settings.set(mapOf(Assistant.SETTING to Assistant.OPENROUTER.id), "the OpenRouter log-in")
        account = svc.homeAi.fresh()
        steps[l.id] = Step.DONE
        svc.connections.changed()
        return 0
    }

    private fun exchange(l: AiLogin, code: String): Pair<Int, String?> {
        val c = URL(AiLogin.EXCHANGE).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.connectTimeout = 8000; c.readTimeout = 15_000; c.instanceFollowRedirects = false; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(l.exchange(code).toByteArray()) }
            val s = c.responseCode
            if (s != 200) return s to null
            return s to runCatching { JSONObject(c.inputStream.use { String(it.readBytes()) }).getString("key") }.getOrNull()?.takeIf(Assistant::keyOk)
        } finally { c.disconnect() }
    }

    private fun words(): Context = L10n.wrap(svc)

    /** What works with this account, in one line: for the page and the wall. */
    fun can(): String = words().getString(when (account?.credit) { true -> R.string.ai_login_can_all; false -> R.string.ai_login_can_free; null -> R.string.ai_login_can_unknown })

    private fun said(bad: Int): Page = if (bad == 0) Page(200, html(R.string.ai_login_done_title, can(),
        if (account?.credit == false) "https://openrouter.ai/settings/credits" to words().getString(R.string.ai_login_credit) else null))
    else Page(if (bad == R.string.ai_login_net) 502 else 409, html(R.string.ai_login_failed_title, words().getString(bad)))

    /** A small page of its own: whoever scanned the wall has not opened the web app. */
    private fun html(title: Int, text: String, link: Pair<String, String>? = null): String {
        val w = words(); val e = { s: String -> TextUtils.htmlEncode(s) }
        return """<!doctype html><html lang="${L10n.locale(w).language}"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Polyorama</title>
<style>body{background:#000;color:#fff;font:300 20px/1.5 system-ui,sans-serif;max-width:32em;margin:0 auto;padding:15vh 24px}h1{font-weight:300;font-size:34px;line-height:1.2}a{color:#fff;display:block;margin-top:1.2em}</style>
<h1>${e(w.getString(title))}</h1><p>${e(text)}</p>${link?.let { "<a href=\"${e(it.first)}\">${e(it.second)}</a>" } ?: ""}<a href="/#/settings/connections">${e(w.getString(R.string.ai_login_home))}</a></html>"""
    }

    private companion object { const val MOST = 8 }
}
