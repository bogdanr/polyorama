package io.github.bogdanr.polyorama.core.cluster

import java.security.MessageDigest
import java.util.Random
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Peer calls between walls are signed with the cluster secret (cluster plan v1, C-D4), instead of
 * trusting any caller whose IP is in a list. Header [HEADER]:
 *
 *     X-Polyorama-Peer: <unit id>:<ms>:<nonce>:<hmac>
 *
 * hmac = HMAC-SHA256(secret, "<METHOD>\n<path?query>\n<sha256(body)>\n<ms>\n<nonce>\n<unit id>").
 * The receiver accepts it within [WINDOW_MS] of its own clock and only once per nonce
 * ([NonceCache]), so a captured request can't be replayed later. Every wall shares NTP time.
 */
object PeerAuth {
    const val HEADER = "X-Polyorama-Peer"
    const val WINDOW_MS = 60_000L

    fun sign(secretHex: String, unit: String, method: String, target: String, body: ByteArray, ms: Long, nonce: String): String {
        val msg = "${method.uppercase()}\n$target\n${sha256(body)}\n$ms\n$nonce\n$unit"
        return hmac(secretHex, msg)
    }

    fun header(secretHex: String, unit: String, method: String, target: String, body: ByteArray, nowMs: Long, rnd: Random): String {
        val nonce = ByteArray(8).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        return "$unit:$nowMs:$nonce:${sign(secretHex, unit, method, target, body, nowMs, nonce)}"
    }

    sealed class Check {
        data class Ok(val unit: String) : Check()
        data class Bad(val why: String) : Check()
    }

    /** [secrets]: the current cluster secret, plus the previous one right after a re-key. */
    fun verify(secrets: List<String>, header: String?, method: String, target: String, body: ByteArray, nowMs: Long, nonces: NonceCache): Check {
        if (header.isNullOrEmpty()) return Check.Bad("unsigned")
        val f = header.split(':')
        if (f.size != 4) return Check.Bad("malformed signature")
        val (unit, msS, nonce, sig) = f
        val ms = msS.toLongOrNull() ?: return Check.Bad("malformed signature")
        if (kotlin.math.abs(nowMs - ms) > WINDOW_MS) return Check.Bad("signature time off by ${(nowMs - ms) / 1000} s")
        val good = secrets.any { s ->
            MessageDigest.isEqual(sign(s, unit, method, target, body, ms, nonce).toByteArray(), sig.toByteArray())
        }
        if (!good) return Check.Bad("bad signature")
        if (!nonces.fresh(nonce, nowMs)) return Check.Bad("replayed request")
        return Check.Ok(unit)
    }

    fun hmac(secretHex: String, msg: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(unhex(secretHex), "HmacSHA256"))
        return mac.doFinal(msg.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
}

/** Nonces seen within the signature window; a nonce seen twice is a replay. Bounded memory. */
class NonceCache(private val windowMs: Long = 2 * PeerAuth.WINDOW_MS, private val max: Int = 4096) {
    private val seen = LinkedHashMap<String, Long>()

    @Synchronized
    fun fresh(nonce: String, nowMs: Long): Boolean {
        val it = seen.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (nowMs - e.value > windowMs || seen.size > max) it.remove() else break }
        if (seen.containsKey(nonce)) return false
        seen[nonce] = nowMs
        return true
    }
}

/**
 * Web UI sessions valid on every wall (C3.4): `ses_<expires ms>_<epoch>_<random>_<hmac>`, signed
 * with the cluster secret. A PIN change bumps the cluster's auth epoch, which ends every session.
 */
object Sessions {
    const val PREFIX = "ses_"

    fun issue(secretHex: String, epoch: Long, expiresMs: Long, rnd: Random): String {
        val r = ByteArray(9).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val body = "${expiresMs}_${epoch}_$r"
        return PREFIX + body + "_" + PeerAuth.hmac(secretHex, "session|$body").take(32)
    }

    fun valid(secrets: List<String>, token: String, epoch: Long, nowMs: Long): Boolean {
        if (!token.startsWith(PREFIX)) return false
        val f = token.removePrefix(PREFIX).split('_')
        if (f.size != 4) return false
        val exp = f[0].toLongOrNull() ?: return false
        if (nowMs >= exp || f[1].toLongOrNull() != epoch) return false
        val body = "${f[0]}_${f[1]}_${f[2]}"
        return secrets.any { s -> MessageDigest.isEqual(PeerAuth.hmac(s, "session|$body").take(32).toByteArray(), f[3].toByteArray()) }
    }
}
