package io.github.bogdanr.polyorama.core.net

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The few mDNS messages (RFC 6762) a wall needs to answer for a `.local` name: read a query, read
 * which names a response answers, write an address answer. IPv4 only: a wall has no IPv6 web
 * address to give, and says so (NSEC) so a browser does not wait for one.
 */
object MdnsCodec {
    const val A = 1
    const val AAAA = 28
    const val NSEC = 47
    const val ANY = 255

    /** [name] lower case, no trailing dot. */
    class Question(val name: String, val type: Int)

    /** [answers]: the names a response gives an IPv4 address for (empty for a query). */
    class Message(val id: Int, val response: Boolean, val questions: List<Question>, val answers: List<String>)

    /** Null: not a DNS message we can read. */
    fun parse(d: ByteArray, len: Int): Message? = try {
        if (len < 12) null else {
            val flags = u16(d, 2)
            val qd = u16(d, 4); val an = u16(d, 6)
            if (flags and 0x7800 != 0 || qd > 32 || an > 64) null else {
                var at = 12
                val qs = ArrayList<Question>()
                repeat(qd) {
                    val (name, next) = name(d, len, at)
                    if (next + 4 > len) return null
                    qs += Question(name, u16(d, next)); at = next + 4
                }
                val ans = ArrayList<String>()
                repeat(an) {
                    val (name, next) = name(d, len, at)
                    if (next + 10 > len) return null
                    if (u16(d, next) == A) ans += name
                    at = next + 10 + u16(d, next + 8)
                    if (at > len) return null
                }
                Message(u16(d, 0), flags and 0x8000 != 0, qs, ans)
            }
        }
    } catch (e: RuntimeException) {
        null
    }

    /**
     * The answer to [type] for [name] at [ip4]: its address, and that it has no other record type.
     * [echo] (a query from a plain DNS client, RFC 6762 6.7): its id and question go back with it.
     * The records are never marked "replaces what you knew": several walls answer the same name.
     */
    fun answer(name: String, type: Int, ip4: ByteArray, ttlS: Int, echo: Message? = null): ByteArray {
        require(ip4.size == 4)
        val o = ByteArrayOutputStream()
        fun w16(v: Int) { o.write(v shr 8); o.write(v) }
        fun w32(v: Int) { w16(v ushr 16); w16(v) }
        w16(echo?.id ?: 0); w16(0x8400)
        w16(if (echo != null) 1 else 0); w16(1); w16(0); w16(1)
        val at = o.size() // every later mention of the name points back here
        name.split('.').forEach { l -> val b = l.toByteArray(Charsets.US_ASCII); require(b.size in 1..63); o.write(b.size); o.write(b) }
        o.write(0)
        val ptr = 0xC000 or at
        var first = true
        fun owner() { if (first && echo == null) first = false else w16(ptr) }
        if (echo != null) { w16(type); w16(1) } // the question, its name written above
        fun a() { owner(); w16(A); w16(1); w32(ttlS); w16(4); o.write(ip4) }
        // NSEC: "the next name is this one, and it only has an A record" (window 0, type bit 1).
        fun nsec() { owner(); w16(NSEC); w16(1); w32(ttlS); w16(5); w16(ptr); o.write(0); o.write(1); o.write(0x40) }
        if (type == AAAA) { nsec(); a() } else { a(); nsec() }
        return o.toByteArray()
    }

    private fun u16(d: ByteArray, at: Int) = (d[at].toInt() and 0xff shl 8) or (d[at + 1].toInt() and 0xff)

    /** A possibly compressed name at [start] -> (name, offset after it). */
    private fun name(d: ByteArray, len: Int, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var at = start; var after = -1; var jumps = 0
        while (true) {
            if (at >= len) throw IllegalArgumentException("name past the end")
            val n = d[at].toInt() and 0xff
            if (n == 0) { at++; break }
            if (n and 0xC0 == 0xC0) {
                if (at + 1 >= len || ++jumps > 16) throw IllegalArgumentException("bad pointer")
                if (after < 0) after = at + 2
                at = (n and 0x3f shl 8) or (d[at + 1].toInt() and 0xff)
            } else {
                if (n > 63 || at + 1 + n > len || sb.length > 255) throw IllegalArgumentException("bad label")
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(d, at + 1, n, Charsets.US_ASCII).lowercase())
                at += 1 + n
            }
        }
        return sb.toString() to (if (after >= 0) after else at)
    }
}

/**
 * Answers mDNS queries for a home's shared name and this wall's own name, so `http://polyorama.local/`
 * opens the web page (owner 2026-11-25). Android's own mDNS (NsdManager) announces services but
 * gives an app no host name of its choice, so this listens on the mDNS group itself, next to it.
 *
 * **Every wall answers the shared name** with its own address: each serves the same page for the
 * whole home and accepts the same login, so whichever one a browser picks is right, and a wall that
 * is unplugged simply stops answering. A wall that is not [preferred] (it has no port 80, so the
 * name without a port would not open there) answers the shared name late, and only if no other
 * wall did: in a mixed home the name leads to the walls where it works.
 *
 * [own] is this wall's name, for reaching one projector. Numbers are per room, so two rooms can
 * hold the same one: it is answered like the shared name, never claimed as unique.
 */
class LocalNameResponder(
    private val shared: String,
    private val own: () -> String?,
    private val address: () -> InetAddress?,
    private val preferred: () -> Boolean,
    private val log: (String) -> Unit,
    private val port: Int = PORT,
) {
    companion object {
        const val PORT = 5353
        val GROUP: InetAddress = InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte()))
        /** Short, so a browser soon stops trying a wall that was unplugged. */
        const val TTL_S = 60
        /** How long a wall that is not preferred waits for another wall's answer. */
        const val DEFER_MS = 400L
    }

    /** What to send after [delayMs]; [unlessAnsweredSince]: dropped if another wall answered the shared name after that time. */
    class Send(val data: ByteArray, val to: InetSocketAddress, val delayMs: Long, val unlessAnsweredSince: Long?)

    @Volatile private var running = false
    @Volatile private var socket: MulticastSocket? = null
    @Volatile var otherAnsweredMs = Long.MIN_VALUE; private set
    /** `off` | `listening on <address>` | `waiting: <why>`. */
    @Volatile var state = "off"; private set
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "local-name-send").apply { isDaemon = true } }

    /** One received packet -> what to send. Pure: the socket loop and the tests both call it. */
    fun onPacket(d: ByteArray, len: Int, from: InetSocketAddress, me: InetAddress, nowMs: Long, jitterMs: Long = 20 + (Math.random() * 100).toLong()): List<Send> {
        val m = MdnsCodec.parse(d, len) ?: return emptyList()
        if (m.response) {
            if (from.address != me && shared in m.answers) otherAnsweredMs = nowMs
            return emptyList()
        }
        val mine = own()
        // A plain DNS client (not port 5353) gets its answer back directly, with its question.
        val legacy = from.port != PORT
        val to = if (legacy) from else InetSocketAddress(GROUP, port)
        return m.questions.filter { it.type == MdnsCodec.A || it.type == MdnsCodec.AAAA || it.type == MdnsCodec.ANY }.mapNotNull { q ->
            val isShared = q.name == shared
            if (!isShared && q.name != mine) return@mapNotNull null
            val echo = if (legacy) m else null
            val data = MdnsCodec.answer(q.name, q.type, me.address, if (legacy) 10 else TTL_S, echo)
            when {
                isShared && !preferred() -> Send(data, to, DEFER_MS, nowMs)
                isShared -> Send(data, to, jitterMs, null) // several walls answer: not all in the same instant
                else -> Send(data, to, 0, null)
            }
        }
    }

    fun start() {
        if (running) return
        running = true
        thread(name = "local-name", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        timer.shutdownNow()
    }

    private fun loop() {
        var said = ""
        fun say(s: String) { state = s; if (s != said) { said = s; log("local name: $s") } }
        while (running) {
            val me = address()
            val nif = me?.let { runCatching { NetworkInterface.getByInetAddress(it) }.getOrNull() }
            if (me == null || nif == null) { say("waiting: no network"); pause(5000); continue }
            try {
                MulticastSocket(null as java.net.SocketAddress?).use { s ->
                    socket = s
                    s.reuseAddress = true // Android's own mDNS holds the port too
                    s.bind(InetSocketAddress(port))
                    s.networkInterface = nif
                    s.joinGroup(InetSocketAddress(GROUP, port), nif)
                    s.timeToLive = 255
                    s.soTimeout = 5000
                    say("listening on ${me.hostAddress}")
                    val buf = ByteArray(1500)
                    while (running) {
                        val p = DatagramPacket(buf, buf.size)
                        try { s.receive(p) } catch (e: SocketTimeoutException) {
                            if (address() != me) break // new address (DHCP, another network): join again there
                            continue
                        }
                        val from = InetSocketAddress(p.address, p.port)
                        for (out in onPacket(p.data, p.length, from, me, nowMs())) {
                            timer.schedule({
                                if (out.unlessAnsweredSince == null || otherAnsweredMs < out.unlessAnsweredSince) {
                                    runCatching { s.send(DatagramPacket(out.data, out.data.size, out.to)) }
                                }
                            }, out.delayMs, TimeUnit.MILLISECONDS)
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) { say("waiting: ${e.javaClass.simpleName}: ${e.message}"); pause(10_000) }
            } finally {
                socket = null
            }
        }
        state = "off"
    }

    private fun nowMs() = System.nanoTime() / 1_000_000
    private fun pause(ms: Long) = runCatching { Thread.sleep(ms) }
}
