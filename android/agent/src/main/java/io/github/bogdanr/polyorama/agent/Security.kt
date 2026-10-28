package io.github.bogdanr.polyorama.agent

import android.content.Context
import io.github.bogdanr.polyorama.core.api.Credentials
import io.github.bogdanr.polyorama.core.api.FailLimiter
import io.github.bogdanr.polyorama.core.api.Pairing
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.Sessions
import java.io.File
import java.security.SecureRandom

/**
 * Who may change things on this unit (plan web-ui v1 W2.4/W9, v2 W12, cluster plan v1 C2.2/C3.4).
 * Reads are always open. Mutating calls are open until a PIN is set; after that they need one of:
 *  - a paired token (`Authorization: Bearer pol_…`), e.g. Home Assistant;
 *  - a web UI session from `POST /api/auth/login` with the PIN ([SESSION_MS]);
 *  - the call comes from this unit (loopback), or is signed by another member of the cluster
 *    (`peer:<unit id>`, [ClusterStore.verify]);
 *  - transition only: an unsigned call from an old `peers` IP not yet reconciled (`peer`).
 *
 * The PIN hash and the tokens live in the cluster document (one login, one Home Assistant token
 * for every wall); sessions are signed with the cluster secret, so they work on every member too.
 * A PIN change bumps the document's auth epoch, which ends every session everywhere.
 */
class Security(ctx: Context, private val store: ClusterStore) {
    companion object {
        const val SESSION_MS = 12 * 3600_000L
        /** Set by the proxy on a relayed user call: the caller kind on the first wall. */
        const val HOP = "x-polyorama-hop"

        /**
         * Stable id of this install (config entry/device id in Home Assistant). Random, not a
         * device serial: nothing identifying leaves the unit. Reinstalling the app makes a new one.
         */
        fun loadUnitId(ctx: Context): String = File(ctx.filesDir, "unit_id.txt").let { f ->
            f.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.length == 16 }
                ?: Credentials.hex(ByteArray(8).also { SecureRandom().nextBytes(it) }).also { id ->
                    try { f.writeText(id) } catch (e: Exception) { AgentLog.add("auth: cannot write unit id: ${e.message}") }
                }
        }
    }

    val creds = Credentials()
    val pairing = Pairing()
    val pinFails = FailLimiter()
    private val rnd = SecureRandom()

    val unitId: String get() = store.unitId

    init {
        reload()
        store.onChange { es -> if (es.any { it.key.startsWith("auth.") }) reload() }
    }

    /** The document's PIN and tokens -> [creds]. */
    fun reload() {
        val d = store.doc
        creds.loadEntries(d.get(Keys.PIN), d.live(Keys.TOKEN).associate { it.key.removePrefix(Keys.TOKEN) to it.value!! })
    }

    private val epoch get() = store.doc.get(Keys.EPOCH)?.toLongOrNull() ?: 0L

    /** [creds] changed here: write the difference into the cluster document (pushed to every wall). */
    fun save(pinChanged: Boolean = false) {
        val want = creds.toEntries()
        val changes = LinkedHashMap<String, String?>(want)
        for (e in store.doc.live(Keys.TOKEN)) if (e.key !in want) changes[e.key] = null
        if (pinChanged) changes[Keys.EPOCH] = (epoch + 1).toString()
        store.put(changes, "auth")
    }

    fun isLocal(r: Request) = r.remote == "127.0.0.1" || r.remote == "::1" || r.remote == "0:0:0:0:0:0:0:1"

    /**
     * The camera export's own login (plan kinect-nvr-camera v4 1.4): NVR software (go2rtc, ffmpeg)
     * can't always send a bearer header, so the stream and snapshot routes also take a paired token
     * as the password of HTTP Basic (the user name is ignored) or as `?token=`. A token paired as
     * `camera` can be revoked without touching Home Assistant's.
     */
    fun cameraCaller(r: Request): String? {
        val t = r.bearer ?: basicPassword(r.header("authorization")) ?: return null
        return creds.verify(t)?.let { "token:${it.name}" }
    }

    private fun basicPassword(h: String?): String? {
        if (h == null || !h.startsWith("Basic ", ignoreCase = true)) return null
        return try {
            val s = String(android.util.Base64.decode(h.substring(6).trim(), android.util.Base64.DEFAULT), Charsets.UTF_8)
            s.substringAfter(':', "").trim().ifEmpty { null }
        } catch (e: Exception) { null }
    }

    private class Auth(val caller: String?, val scope: String?)

    /**
     * Who the caller is, or null if a mutating call must be refused. Computed once per request:
     * a signature's nonce can only be used once.
     */
    fun caller(r: Request): String? {
        (r.auth as? Auth)?.let { return it.caller }
        val a = resolve(r)
        r.auth = a
        return a.caller
    }

    /**
     * The scope of a paired token ([Credentials.SCOPE_FULL] / [Credentials.SCOPE_REMOTE]), or null
     * for a web session, a peer wall, loopback or an open unit. Only a phone token is limited.
     */
    fun tokenScope(r: Request): String? {
        caller(r)
        return (r.auth as? Auth)?.scope
    }

    private fun resolve(r: Request): Auth {
        store.verify(r)?.let { return Auth("peer:$it", null) }
        val b = r.bearer
        if (b != null) {
            creds.verify(b)?.let { return Auth("token:${it.name}", it.scope) }
            val now = store.now()
            if (Sessions.valid(store.identity.secrets(now), b, epoch, now)) return Auth("web", null)
        }
        if (isLocal(r)) return Auth("local", null)
        if (store.legacyTrusted(r.remote)) return Auth("peer", null)
        if (!creds.pinSet) return Auth("open", null)
        return Auth(null, null)
    }

    /** A wall of the cluster (signed, or a legacy peer) or this unit: a person at a remote. */
    fun isPeer(r: Request) = caller(r)?.startsWith("peer") == true

    /**
     * Local or a peer wall: exempt from the automation rate limits. A call another wall only
     * relays for a user (proxy, `X-Polyorama-Hop`) is judged by that user: exempt only if it was
     * local there.
     */
    fun exempt(r: Request): Boolean {
        val hop = r.header(HOP)
        if (hop != null) return isPeer(r) && hop == "local"
        return isLocal(r) || isPeer(r)
    }

    fun newSession(): String = Sessions.issue(store.identity.secret, epoch, store.now() + SESSION_MS, rnd)

    /** End every web session on every wall (PIN changes do this through [save]). */
    fun dropSessions() = store.put(Keys.EPOCH, (epoch + 1).toString(), "sessions dropped")
}
