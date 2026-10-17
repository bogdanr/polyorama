package io.github.bogdanr.polyorama.core.photos

/**
 * The photo server's addresses (photo gallery plan v2 D8′, v3 C1): an ordered list, tried in
 * order (home network first, the internet after). No address is ever built in: the list starts
 * empty and comes from the settings (`immich_url`).
 *
 * Rules: `http://` or `https://` only; plain `http://` only for a private address (RFC 1918,
 * link-local, loopback, `.local`/`.lan`/`.home.arpa`/`.internal`, or a one-label host name), so
 * the API key never crosses the internet in clear. No user info, query or fragment. A trailing
 * `/` or `/api` is dropped (the client adds `/api/...`).
 */
object ServerUrls {
    const val MAX_URLS = 4
    const val MAX_LEN = 400

    /** Canonical form (`url url`), "" for an empty list, or null if any entry is invalid. */
    fun normalize(raw: String): String? {
        if (raw.length > MAX_LEN) return null
        val parts = raw.split(',', ' ', '\t', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size > MAX_URLS) return null
        val out = ArrayList<String>()
        for (p in parts) {
            val u = one(p) ?: return null
            if (u !in out) out += u
        }
        return out.joinToString(" ")
    }

    /** The list of a normalized (or raw) value; invalid entries are left out. */
    fun parse(value: String?): List<String> =
        value.orEmpty().split(',', ' ', '\t', '\n', ';').mapNotNull { s -> s.trim().takeIf { it.isNotEmpty() }?.let(::one) }.distinct()

    /** One URL in canonical form, or null. */
    fun one(raw: String): String? {
        val s = raw.trim()
        val scheme = when {
            s.startsWith("https://", ignoreCase = true) -> "https"
            s.startsWith("http://", ignoreCase = true) -> "http"
            else -> return null
        }
        var rest = s.substring(scheme.length + 3)
        if (rest.any { it == '@' || it == '?' || it == '#' || it == '\\' || it <= ' ' }) return null
        val slash = rest.indexOf('/')
        val authority = if (slash < 0) rest else rest.substring(0, slash)
        var path = if (slash < 0) "" else rest.substring(slash)
        path = path.trimEnd('/')
        if (path.endsWith("/api", ignoreCase = true)) path = path.dropLast(4).trimEnd('/')
        if (path.isNotEmpty() && !path.matches(PATH)) return null
        val (host, port) = splitHostPort(authority) ?: return null
        if (port != null && port !in 1..65535) return null
        if (!host.matches(HOST)) return null
        if (scheme == "http" && !isPrivate(host)) return null
        rest = host.lowercase() + (port?.let { ":$it" } ?: "") + path
        return "$scheme://$rest"
    }

    /** True for an address that stays inside a home network. */
    fun isPrivate(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        ipv4(h)?.let { b ->
            return b[0] == 10 || b[0] == 127 || (b[0] == 172 && b[1] in 16..31) ||
                (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254)
        }
        if (h == "localhost") return true
        if (!h.contains('.')) return true // a one-label name only resolves on the local network
        return PRIVATE_SUFFIXES.any { h.endsWith(it) }
    }

    /** `host[:port]` only (for status lines and logs). */
    fun label(url: String): String = url.substringAfter("://").substringBefore('/')

    private fun splitHostPort(a: String): Pair<String, Int?>? {
        if (a.isEmpty()) return null
        val i = a.lastIndexOf(':')
        if (i < 0) return a to null
        val p = a.substring(i + 1).toIntOrNull() ?: return null
        return a.substring(0, i) to p
    }

    private fun ipv4(h: String): IntArray? {
        val f = h.split('.')
        if (f.size != 4) return null
        val b = IntArray(4)
        for (k in 0 until 4) b[k] = f[k].toIntOrNull()?.takeIf { it in 0..255 && f[k].length <= 3 } ?: return null
        return b
    }

    private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]{0,252})")
    private val PATH = Regex("(/[A-Za-z0-9._~%!$&'()*+,;=:-]+)+")
    private val PRIVATE_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal", ".localdomain")
}
