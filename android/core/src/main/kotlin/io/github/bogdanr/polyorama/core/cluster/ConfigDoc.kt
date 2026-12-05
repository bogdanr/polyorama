package io.github.bogdanr.polyorama.core.cluster

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.TreeMap

/**
 * Replicated cluster configuration (cluster plan v1, C-D1): a key/value document where every key
 * carries its own [Version]. Merging is per key, the highest version wins, so two people editing
 * different keys on different walls at the same time both keep their change. Deletions are
 * tombstones (value null) so a removed key doesn't come back from a node that missed the delete.
 *
 * No quorum, no leader: every node keeps a full copy, pushes its changes at once and compares
 * [digest]s with the others every minute (anti-entropy). Edits are rare and human, three Wi-Fi
 * nodes on one LAN: last writer wins is enough.
 */
data class Version(val ms: Long, val n: Int, val writer: String) : Comparable<Version> {
    override fun compareTo(other: Version): Int =
        compareValuesBy(this, other, { it.ms }, { it.n }, { it.writer })

    fun encode() = "$ms.$n.${writer.ifEmpty { "-" }}"

    companion object {
        val ZERO = Version(0, 0, "")

        fun decode(s: String): Version? {
            val p = s.split('.', limit = 3)
            if (p.size != 3) return null
            val ms = p[0].toLongOrNull() ?: return null
            val n = p[1].toIntOrNull() ?: return null
            return Version(ms, n, if (p[2] == "-") "" else p[2])
        }
    }
}

/**
 * Hybrid logical clock: wall time in ms plus a counter, never going backwards and always past
 * every version this node has seen, so a node with a slightly late clock still orders its new edit
 * after the value it just read. Versions more than [MAX_FUTURE_MS] ahead of our clock are merged
 * but don't drag the clock forward (a unit with a wild clock can't freeze everybody's edits).
 */
class Hlc(private val wallMs: () -> Long) {
    companion object {
        const val MAX_FUTURE_MS = 24 * 3600_000L
    }

    private var lastMs = 0L
    private var lastN = 0

    @Synchronized
    fun next(writer: String): Version {
        val now = wallMs()
        if (now > lastMs) { lastMs = now; lastN = 0 } else lastN++
        return Version(lastMs, lastN, writer)
    }

    @Synchronized
    fun observe(v: Version) {
        if (v.ms > wallMs() + MAX_FUTURE_MS) return
        if (v.ms > lastMs || (v.ms == lastMs && v.n > lastN)) { lastMs = v.ms; lastN = v.n }
    }
}

/** One key: [value] null = deleted (tombstone). */
data class Entry(val key: String, val value: String?, val ver: Version) {
    val deleted get() = value == null
}

class ConfigDoc {
    private val map = TreeMap<String, Entry>()
    /** Bumped on every change: readers cache what they decode from the document by it. */
    @Volatile var rev = 0L
        private set

    @Synchronized fun get(key: String): String? = map[key]?.value
    @Synchronized fun entry(key: String): Entry? = map[key]
    @Synchronized fun entries(): List<Entry> = map.values.toList()
    @Synchronized fun size() = map.size

    /** Live (not deleted) entries whose key starts with [prefix]. */
    @Synchronized
    fun live(prefix: String): List<Entry> =
        map.subMap(prefix, prefix + Char.MAX_VALUE).values.filter { !it.deleted }

    /** Adopts [e] if it is newer than what we hold for its key. True if it was. */
    @Synchronized
    fun merge(e: Entry): Boolean {
        val cur = map[e.key]
        if (cur != null && cur.ver >= e.ver) return false
        map[e.key] = e
        rev++
        return true
    }

    /** Merges every entry; returns the ones that changed this document. */
    fun mergeAll(list: Collection<Entry>): List<Entry> = list.filter(::merge)

    /** Same digest = same document (keys, versions and values). */
    @Synchronized
    fun digest(): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (e in map.values) md.update("${e.key}\u0000${e.ver.encode()}\u0000${e.value ?: "\u0001"}\n".toByteArray())
        return md.digest().take(12).joinToString("") { "%02x".format(it) }
    }

    @Synchronized fun copy(): ConfigDoc = ConfigDoc().also { d -> d.map.putAll(map) }

    @Synchronized fun clear() { map.clear(); rev++ }

    // ---- Text codec (file and peer sync): one entry per line, fields URL-encoded.
    //   e <key> <ms.n.writer> <value|~>

    fun encode(): String = encode(entries())

    companion object {
        fun encode(list: Collection<Entry>): String = buildString {
            for (e in list) {
                append("e ").append(enc(e.key)).append(' ').append(e.ver.encode()).append(' ')
                append(e.value?.let(::enc) ?: "~").append('\n')
            }
        }

        /**
         * Entries of [text]; malformed lines are skipped (a bad line can't poison the rest).
         *
         * An empty value is a value: its line ends with the space after the version. It used to be
         * trimmed away with the line's white space, which left three fields and a skipped line, so
         * an entry set to "" was lost when the file was read again and never reached a peer, and the
         * value it replaced came back from them (seen 2026-12-05: two settings emptied on p1 read
         * their old values again after its next start).
         */
        fun decodeEntries(text: String): List<Entry> = io.github.bogdanr.polyorama.core.text.FastText.lines(text).mapNotNull { line ->
            val all = line.trimStart().trimEnd('\r', '\n', '\t').split(' ')
            // White space after the value is still nothing; the value itself may be empty.
            val f = if (all.size > 4 && all.drop(4).all { it.isEmpty() }) all.take(4) else all
            if (f.size != 4 || f[0] != "e") return@mapNotNull null
            val ver = Version.decode(f[2]) ?: return@mapNotNull null
            try {
                Entry(dec(f[1]), if (f[3] == "~") null else dec(f[3]), ver)
            } catch (e: IllegalArgumentException) {
                null
            }
        }

        fun decode(text: String): ConfigDoc = ConfigDoc().also { it.mergeAll(decodeEntries(text)) }

        internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
        internal fun dec(s: String): String = io.github.bogdanr.polyorama.core.text.FastText.urlDecode(s)
    }
}
