package io.github.bogdanr.polyorama.core.assistant

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Connecting the home's OpenRouter account without typing a key (owner 2026-12-28; the phone is optional, so any browser
 * on the home's network does): the projector shows [path] as a QR code or opens it from the web page, sends the browser on
 * to OpenRouter ([page]), and gets a code back through a small https page of ours ([CALLBACK]), because OpenRouter returns
 * only to https. The code is worth nothing without [verifier], which never leaves the projector (PKCE, RFC 7636).
 */
class AiLogin(val id: String, private val verifier: String, val atMs: Long) {
    /** OpenRouter's code lives ten minutes from the approval; the whole visit gets a little more. */
    fun old(nowMs: Long) = nowMs - atMs > KEEP_MS || nowMs < atMs

    val path get() = "$PATH$id"

    /** Where the browser goes: the projector's address travels in `state`, which comes back as it was. */
    fun page(ip: String, port: Int): String = "https://openrouter.ai/auth?callback_url=${enc(CALLBACK)}&code_challenge=${challenge(verifier)}" +
        "&code_challenge_method=S256&key_label=Polyorama&limit=$CAP&state=${enc("$id~$ip~$port")}"

    /** What to send to [EXCHANGE] for the key. */
    fun exchange(code: String): String = """{"code":"$code","code_verifier":"$verifier","code_challenge_method":"S256"}"""

    companion object {
        const val PATH = "/ai/"
        const val CALLBACK = "https://polyorama.vpn.cafe/ai/connect.html"
        const val EXCHANGE = "https://openrouter.ai/api/v1/auth/keys"
        const val KEEP_MS = 20 * 60_000L
        /** Dollars the key may spend in all, filled in on OpenRouter's page; the person can change it there. */
        const val CAP = 20

        fun new(rnd: SecureRandom, nowMs: Long): AiLogin {
            fun word(n: Int) = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(n).also(rnd::nextBytes))
            return AiLogin(word(12), word(32), nowMs)
        }

        fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        private val CODE = Regex("^[A-Za-z0-9._~-]{8,256}$")
        /** A code as it may be put in [exchange]: nothing that needs escaping. */
        fun code(s: String?): String? = s?.trim()?.takeIf(CODE::matches)

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}
