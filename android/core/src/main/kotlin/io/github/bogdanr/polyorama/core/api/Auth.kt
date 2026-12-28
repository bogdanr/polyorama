package io.github.bogdanr.polyorama.core.api

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Random

/**
 * API credentials of one unit (plan web-ui v1 W2.4/W9, v2 W12).
 *
 * - Long-lived **tokens** (Home Assistant, scripts) are random, shown once and stored only as a
 *   SHA-256 hash.
 * - An optional **PIN** (salted hash) gates the web UI and pairing while the wall can't show a code.
 * - While no PIN is set the API stays open, as it was before W2 (development, fresh installs).
 *   Setting a PIN turns protection on for every mutating call.
 */
class Credentials(private val rnd: Random = SecureRandom()) {
    data class Token(
        val id: String, val name: String, val createdMs: Long, val hash: String,
        /** [SCOPE_FULL] (everything) or [SCOPE_REMOTE] (a phone: controls only). */
        val scope: String = SCOPE_FULL,
    )

    private val tokens = mutableListOf<Token>()
    var pinSalt = ""
        private set
    var pinHash = ""
        private set

    val pinSet get() = pinHash.isNotEmpty()

    @Synchronized fun list(): List<Token> = tokens.toList()

    /** Returns the secret (only time it exists in clear) and its stored record. */
    @Synchronized
    fun issue(name: String, nowMs: Long, scope: String = SCOPE_FULL): Pair<String, Token> {
        val secret = "pol_" + hex(bytes(24))
        val t = Token(hex(bytes(4)), clean(name), nowMs, sha256(secret), cleanScope(scope))
        tokens += t
        return secret to t
    }

    @Synchronized
    fun verify(secret: String): Token? {
        val h = sha256(secret)
        return tokens.firstOrNull { MessageDigest.isEqual(it.hash.toByteArray(), h.toByteArray()) }
    }

    @Synchronized fun revoke(id: String): Boolean = tokens.removeAll { it.id == id }

    @Synchronized
    fun setPin(pin: String?): Boolean {
        if (pin.isNullOrEmpty()) { pinSalt = ""; pinHash = ""; return true }
        if (!validPin(pin)) return false
        pinSalt = hex(bytes(8))
        pinHash = sha256(pinSalt + pin)
        return true
    }

    @Synchronized
    fun checkPin(pin: String): Boolean =
        pinSet && MessageDigest.isEqual(sha256(pinSalt + pin).toByteArray(), pinHash.toByteArray())

    /** `pin=<salt>:<hash>` and `token=<id>:<created>:<hash>:<name>[:<scope>]` lines. */
    @Synchronized
    fun toText(): String = buildString {
        if (pinSet) append("pin=$pinSalt:$pinHash\n")
        for (t in tokens) append("token=${t.id}:${t.createdMs}:${t.hash}:${t.name}${if (t.scope != SCOPE_FULL) ":${t.scope}" else ""}\n")
    }

    @Synchronized
    fun load(text: String) {
        tokens.clear(); pinSalt = ""; pinHash = ""
        for (l in text.lineSequence()) {
            when {
                l.startsWith("pin=") -> l.substring(4).split(':', limit = 2).takeIf { it.size == 2 }?.let { pinSalt = it[0]; pinHash = it[1] }
                l.startsWith("token=") -> l.substring(6).split(':', limit = 5).takeIf { it.size >= 4 }?.let {
                    tokens += Token(it[0], it[3], it[1].toLongOrNull() ?: 0, it[2], cleanScope(it.getOrNull(4)))
                }
            }
        }
    }

    private fun bytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    /**
     * The cluster document's view (cluster plan C3.4): `auth.pin` = `<salt>:<hash>` (null = no PIN)
     * and `auth.token.<id>` = `<created>:<hash>:<name>[:<scope>]`. A token written before scopes
     * existed has no fourth field and stays [SCOPE_FULL].
     */
    @Synchronized
    fun toEntries(): Map<String, String?> = buildMap {
        put("auth.pin", if (pinSet) "$pinSalt:$pinHash" else null)
        for (t in tokens) {
            val v = "${t.createdMs}:${t.hash}:${t.name}" + if (t.scope != SCOPE_FULL) ":${t.scope}" else ""
            put("auth.token.${t.id}", v)
        }
    }

    /** Replaces everything with the document's [pin] and [tokens] (id -> value). */
    @Synchronized
    fun loadEntries(pin: String?, tokens: Map<String, String>) {
        this.tokens.clear(); pinSalt = ""; pinHash = ""
        pin?.split(':', limit = 2)?.takeIf { it.size == 2 }?.let { pinSalt = it[0]; pinHash = it[1] }
        for ((id, v) in tokens) v.split(':', limit = 4).takeIf { it.size >= 3 }?.let {
            this.tokens += Token(id, it[2], it[0].toLongOrNull() ?: 0, it[1], cleanScope(it.getOrNull(3)))
        }
    }

    companion object {
        /** A token with every right: Home Assistant, scripts, the web UI's own token. */
        const val SCOPE_FULL = "full"

        /**
         * A phone (phone-remote plan v2, S1.6): drive the walls, never change the room. It may
         * send remote keys, start and stop items, open apps, steer media and the lamp, but not
         * touch the cluster, the settings, the room geometry, pairing or the admin surface.
         */
        const val SCOPE_REMOTE = "remote"

        /**
         * A phone that was also allowed to change settings (settings-ia plan v1, P1): everything a
         * [SCOPE_REMOTE] phone may do, plus the settings, the picture and keystone, the diagnostic
         * reads and the narrow group actions. It still may not touch cluster membership, tokens,
         * pairing or the admin surface — a lost phone must not be able to re-key the room.
         */
        const val SCOPE_MANAGE = "manage"

        fun cleanScope(s: String?): String = when (s) {
            SCOPE_REMOTE -> SCOPE_REMOTE
            SCOPE_MANAGE -> SCOPE_MANAGE
            else -> SCOPE_FULL
        }

        fun validPin(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }
        fun clean(name: String) = name.filter { it >= ' ' && it != ':' }.take(40).ifBlank { "client" }
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun sha256(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
    }
}

/**
 * Pairing like a TV (plan v2 W12): the wall shows a [DIGITS]-digit code for [ttlMs]; the client sends it
 * back to get a token. One code at a time. [maxAttempts] wrong tries burn it and nothing pairs for [lockMs]:
 * the tries count across codes, so asking for new ones doesn't make a short code guessable. PIN tries share
 * a separate limiter so a PIN can't be brute-forced over the LAN.
 */
class Pairing(private val rnd: Random = SecureRandom(), val ttlMs: Long = 60_000, val maxAttempts: Int = 5, val lockMs: Long = 60_000) {
    enum class Check { OK, WRONG, NONE, EXPIRED, LOCKED }

    private var code: String? = null
    private var expiresMs = 0L
    private var attempts = 0
    private var lastWrongMs = 0L
    private var lockedUntil = 0L

    @Synchronized
    fun start(nowMs: Long): String {
        code = "%0${DIGITS}d".format(rnd.nextInt(10_000))
        expiresMs = nowMs + ttlMs
        return code!!
    }

    @Synchronized
    fun check(nowMs: Long, given: String): Check {
        if (nowMs < lockedUntil) return Check.LOCKED
        val c = code ?: return Check.NONE
        if (nowMs > expiresMs) { code = null; return Check.EXPIRED }
        if (MessageDigest.isEqual(c.toByteArray(), given.trim().toByteArray())) { code = null; attempts = 0; return Check.OK }
        if (nowMs - lastWrongMs > lockMs) attempts = 0
        lastWrongMs = nowMs
        if (++attempts >= maxAttempts) { code = null; attempts = 0; lockedUntil = nowMs + lockMs; return Check.LOCKED }
        return Check.WRONG
    }

    @Synchronized fun active(nowMs: Long) = code != null && nowMs <= expiresMs

    companion object {
        /** Read across a room and typed on a phone (owner 2026-12-28; it was 6). */
        const val DIGITS = 4
    }
}

/** Wrong PINs: after [maxFails] failures, refuse for [lockMs] (per unit, not per client). */
class FailLimiter(val maxFails: Int = 5, val lockMs: Long = 60_000) {
    private var fails = 0
    private var lockedUntil = 0L

    @Synchronized fun locked(nowMs: Long) = nowMs < lockedUntil

    @Synchronized
    fun record(nowMs: Long, success: Boolean) {
        if (success) { fails = 0; return }
        if (++fails >= maxFails) { fails = 0; lockedUntil = nowMs + lockMs }
    }
}
