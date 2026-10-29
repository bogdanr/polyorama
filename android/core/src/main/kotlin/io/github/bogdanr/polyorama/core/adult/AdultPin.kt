package io.github.bogdanr.polyorama.core.adult

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Random
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The 18+ unlock PIN (adult lock plan v3): 1–6 digits, one per cluster, asked for on every surface
 * (web UI, phone, wall remote). Stored in the cluster document under [DOC_KEY] as
 * `pbkdf2:<iterations>:<salt hex>:<hash hex>`, never through a setting, so no `GET` returns it.
 */
object AdultPin {
    const val DOC_KEY = "adult.pin"
    private const val ITER = 20_000

    fun valid(pin: String) = pin.length in 1..6 && pin.all { it in '0'..'9' }

    fun hash(pin: String, rnd: Random = SecureRandom()): String {
        require(valid(pin))
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        return "pbkdf2:$ITER:${hex(salt)}:${hex(derive(pin, salt, ITER))}"
    }

    fun check(stored: String?, pin: String): Boolean {
        if (stored.isNullOrEmpty() || !valid(pin)) return false
        val p = stored.split(':')
        if (p.size != 4 || p[0] != "pbkdf2") return false
        val iter = p[1].toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return false
        val salt = unhex(p[2]) ?: return false
        val want = unhex(p[3]) ?: return false
        return MessageDigest.isEqual(derive(pin, salt, iter), want)
    }

    private fun derive(pin: String, salt: ByteArray, iter: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, iter, 256)).encoded

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String): ByteArray? =
        if (s.length % 2 != 0 || s.any { Character.digit(it, 16) < 0 }) null
        else ByteArray(s.length / 2) { ((Character.digit(s[2 * it], 16) shl 4) + Character.digit(s[2 * it + 1], 16)).toByte() }

    /**
     * Wrong-PIN brake, per wall: [FREE] tries, then a wait of [BASE_MS] that doubles with every
     * further miss (capped at [MAX_MS]). A right PIN clears it.
     */
    class Brake(private val now: () -> Long = System::currentTimeMillis) {
        private var misses = 0
        private var until = 0L

        /** Milliseconds to wait before the next try (0 = may try now). */
        @Synchronized fun waitMs(): Long = (until - now()).coerceAtLeast(0)

        @Synchronized fun miss() {
            misses++
            if (misses >= FREE) until = now() + (BASE_MS shl (misses - FREE).coerceAtMost(6)).coerceAtMost(MAX_MS)
        }

        @Synchronized fun ok() { misses = 0; until = 0 }

        companion object {
            const val FREE = 5
            const val BASE_MS = 60_000L
            const val MAX_MS = 3_600_000L
        }
    }
}
