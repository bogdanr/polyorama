package io.github.bogdanr.polyorama.core.vms

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketAddress
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What makes several devices one VMS-1 (plan VMS-1 v1, sections 4 and 6.6): the walls of a room, and a phone or
 * two as control surfaces.
 *
 * Every device runs the whole instrument ([VmsInstrument]) on its own sound engine. One of them, the host, is the
 * one that is heard; the others keep their engines silent and are its mirrors. A mirror's picture is therefore drawn
 * from its own engine playing the same thing at the same time, measured like the host's, and needs no sound sent
 * over the network.
 *
 * - **Actions.** Whatever a person does on any device is done there at once and sent to the host; the host does it
 *   too and passes it on to the other mirrors, so a note played on the phone is struck in every wall's picture.
 * - **State.** The host sends its whole state ([VmsInstrument.save], about a kilobyte) to everyone whenever it has
 *   changed (at most [STATE_MS] apart) and at least every [KEEP_MS]. A mirror takes it over, unless the host has not
 *   yet done everything the mirror itself did (then the mirror's own hand leads for a moment). So whatever went
 *   wrong on the way is put right by the next state.
 * - **Time.** Each state says which moment of the host's engine is heard right now. A mirror keeps the smallest
 *   difference to its own engine's clock it has seen lately (the packet that travelled fastest) and plays the host's
 *   beat that much away: pictures on every device go with the one sound.
 * - **Who is heard.** The wall with the best sound output ([rank]: a sound card before a wireless speaker before
 *   the wall's own loudspeaker). Walls greet each other ([HELLO_MS]). A wall that hears no host for a while makes
 *   itself one, the better its output the sooner. A mirror whose output is better than its host's (a card was just
 *   plugged in, or it joined a room already playing) takes the sound over once it has the host's state, and the
 *   others follow it. Of two hosts the one with the better output stays; alike, the one that has been host longer
 *   (so the music does not jump when a wall joins). A phone is never host.
 * - **The sound follows the player.** Between walls of the same output, the one a person plays on ([player]: a pad
 *   or a keyboard held there) is the one heard: its notes then sound from its own engine at once instead of crossing
 *   the Wi-Fi to another wall first (owner 2026-12-04: "the latency when pressing some random pads is absolutely
 *   horrible"; the pad on p3, heard on p9 or p2, every hit one hop away, 150 ms more for each one lost). A better
 *   output still wins: what is compared is the [claim], the output first, the player second.
 *
 * Packets are datagrams, each closed with eight bytes of an HMAC over the rest under the link's key, so only
 * devices that were given the key take part. A mirror counts what is done on it and sends every action again until
 * the host's state says it has done it; the host does them in their order, each once, and waits for one that is
 * missing. So a lost packet loses nothing, a whole stroke of a finger arrives as it was drawn, and nothing is done
 * twice. Every packet also names the sender's [life]: a device that began anew counts from the start again.
 *
 * [tick] is called often (the thread that keeps the pattern fed), [receive] by whoever reads the socket.
 */
class VmsLink(
    /** This device's number on the link; never 0. */
    val id: Int,
    key: ByteArray,
    /** How good this device's sound output is right now (higher is better, at most [BEST]); negative = it never makes the sound (a phone). */
    private val output: () -> Int,
    private val port: SynthPort,
    private val send: (to: SocketAddress, data: ByteArray) -> Unit,
    /** The devices this one greets: for a wall the other walls of its room, for a phone the wall it was told is the host. */
    private val peers: () -> List<SocketAddress>,
    private val uptime: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Someone plays this device's instrument with something held here (a pad, a keyboard): see [claim]. */
    private val player: () -> Boolean = { false },
) {
    enum class Role { SEEKING, HOST, MIRROR }

    @Volatile var role = Role.SEEKING
        private set
    /** Called with the new role each time it changes (from [tick] or [receive]): the host lets its sound out, a mirror keeps it in. */
    @Volatile var onRole: (Role) -> Unit = {}
    /** The instrument this device runs. Set again whenever the engine was started anew. */
    @Volatile var vms: VmsInstrument? = null
        set(v) { field?.sink = null; field = v; v?.sink = ::local }
    /** The host's number while there is one; 0 otherwise. */
    @Volatile var hostId = 0
        private set
    /** Where the host is; null while this device is the host, or has none. */
    @Volatile var hostAddr: SocketAddress? = null
        private set
    /**
     * While set, nothing a person does here is sent on and nothing that arrives is taken over (the greetings and a
     * host's state still go out): for a test picture, which plays about with the instrument and puts it back.
     */
    @Volatile var paused = false
    /** How many other devices this host sends to; 0 on a mirror. */
    val members: Int get() = synchronized(this) { others.size }
    /** How many things done on other devices this one has done as their host, since it began: a sign that they arrive. */
    @Volatile var relayed = 0
        private set

    private val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
    private class Other(var addr: SocketAddress, var seen: Long, var seq: Int, var life: Int)
    private class Done(val origin: Int, val seq: Int, val rev: Int, val op: Int, val a: Int, val b: Int, val x: Float)
    private val others = HashMap<Int, Other>()         // host: who it sends to, and how far it has done what each sent
    private val done = ArrayDeque<Done>()               // a mirror: its own actions the host has not confirmed; the host: the last it did
    /** Which run of this device this link is: another number each time the device begins anew (its counting begins anew with it). */
    private val life = java.util.Random().nextInt()
    private var hostLife = 0                            // mirror: its host's
    private var born = uptime()
    private var seekUntil = born + seekMs(true)
    private var hostSince = 0L
    private var hostSeen = 0L
    private var seq = 0                                 // this device's own actions, counted
    private var base = 0                                // the host is told: everything up to here needs no doing
    private var acked = 0
    private var actedAt = 0L
    private var sentAt = 0L
    private var rev = 0                                 // host: everything it did, counted; mirror: how far it has followed
    private var helloAt = 0L
    private var stateAt = 0L
    private var stateTried = 0L
    private var lastState = ByteArray(0)
    private var spare = 0                               // host: the slot that does not play sent with the next state
    private var lastHeard = Long.MIN_VALUE
    private val gaps = LongArray(SYNC) { Long.MAX_VALUE }
    private var gapN = 0
    private var hostRank = 0                            // mirror: its host's [claim]
    private var betterSince = 0L                        // mirror: since when its own has been better; 0 = it is not
    private var taken = false                           // mirror: it has the host's state
    private val rank: Int get() = try { output().coerceIn(-1, BEST) } catch (e: Exception) { 0 }
    /**
     * What this device's claim to be heard is, as greetings and states carry it: twice its output, plus one while
     * someone plays here ([player]); negative for a phone. So of two walls alike, the one played on; a better output
     * always first.
     */
    val claim: Int get() { val r = rank; return if (r < 0) -1 else r * 2 + (if (try { player() } catch (e: Exception) { false }) 1 else 0) }

    /** How long a wall listens for a host before it makes itself one: the better its output the shorter, and never two alike. */
    private fun seekMs(first: Boolean) = (if (first) 700L else 150L) + (CLAIM_MAX - claim.coerceIn(0, CLAIM_MAX)) * 100L + Math.floorMod(id, 180)

    // ---- packets ---------------------------------------------------------------------------------

    private fun packet(type: Int, body: (DataOutputStream) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream(256)
        val o = DataOutputStream(bytes)
        o.writeByte('V'.code); o.writeByte(VERSION); o.writeByte(type); o.writeInt(id); o.writeInt(life)
        body(o)
        o.flush()
        val data = bytes.toByteArray()
        val sig = synchronized(mac) { mac.doFinal(data) }
        return data.copyOf(data.size + SIG).also { System.arraycopy(sig, 0, it, data.size, SIG) }
    }

    private fun hello(): ByteArray = packet(HELLO) { o ->
        o.writeByte(role.ordinal); o.writeByte(claim); o.writeInt(if (role == Role.HOST) (uptime() - hostSince).toInt() else 0)
    }

    private fun actions(): ByteArray = packet(ACTIONS) { o ->
        // the host: the last few it did (a mirror that misses more is put right by the state). A mirror: its own that
        // the host has not confirmed, the oldest first, and how far the host need not look back
        val host = role == Role.HOST
        val from = if (host) maxOf(0, done.size - REPEAT) else done.indexOfFirst { it.seq > acked }.let { if (it < 0) done.size else it }
        val n = minOf(done.size - from, if (host) REPEAT else WINDOW)
        o.writeInt(if (host) base else maxOf(base, acked))
        o.writeByte(n)
        for (k in from until from + n) { val d = done[k]; o.writeInt(d.origin); o.writeInt(d.seq); o.writeInt(d.rev); o.writeByte(d.op); o.writeShort(d.a); o.writeShort(d.b); o.writeFloat(d.x) }
    }

    /** Remembers an action for the packets to come. One that falls out of a mirror's memory unconfirmed is given up: the host is told not to wait for it. */
    private fun keep(d: Done) {
        if (done.size >= KEPT) { val gone = done.removeFirst(); if (role != Role.HOST && gone.seq > base) base = gone.seq }
        done.addLast(d)
    }

    private fun toAll(data: ByteArray) { for (m in others.values) send(m.addr, data) }

    // ---- what is done here -----------------------------------------------------------------------

    /** Something a person did on this device (already done here): the host is told, or, on the host, everyone else. */
    @Synchronized private fun local(op: Int, a: Int, b: Int, x: Double) {
        if (paused) return
        seq++
        if (role == Role.HOST) rev++
        keep(Done(id, seq, rev, op, a, b, x.toFloat()))
        actedAt = uptime(); sentAt = actedAt
        when (role) {
            Role.HOST -> toAll(actions())
            Role.MIRROR -> hostAddr?.let { send(it, actions()) }
            Role.SEEKING -> base = seq          // nobody to tell: it stays this device's own
        }
    }

    // ---- time ------------------------------------------------------------------------------------

    /**
     * Often. Greets the others, keeps the host's state going out, and looks after who is host: a wall that has heard
     * none for long enough makes itself one. The host's state is built outside the link's lock ([state]): a hit on
     * this device ([local]) never waits for the session to be written out.
     */
    fun tick() {
        if (synchronized(this) { ticked() }) state(uptime())
    }

    /** [tick]'s part under the lock; true when the host's state is due. */
    private fun ticked(): Boolean {
        val now = uptime()
        if (now - helloAt >= HELLO_MS) {
            helloAt = now
            val h = hello()
            val to = peers()
            for (p in to) send(p, h)
            if (role == Role.HOST) for (m in others.values) if (m.addr !in to) send(m.addr, h)
        }
        when (role) {
            // (a wall with no other wall to hear has nothing to wait for)
            Role.SEEKING -> if (rank >= 0 && (now >= seekUntil || peers().isEmpty())) become(Role.HOST, now)
            Role.MIRROR -> {
                if (now - hostSeen > LOST_MS) { hostId = 0; hostAddr = null; seekUntil = now + seekMs(false); become(Role.SEEKING, now) }
                else {
                    if (seq > acked && now - sentAt >= RESEND_MS) { sentAt = now; hostAddr?.let { send(it, actions()) } }
                    // this wall's output is the better one, and has been for a moment: it is the one to be heard
                    if (taken && !paused && claim > hostRank) {
                        if (betterSince == 0L) betterSince = now
                        else if (now - betterSince >= TAKE_MS) { become(Role.HOST, now); helloAt = 0 }
                    } else betterSince = 0
                }
            }
            Role.HOST -> {
                val gone = others.filterValues { now - it.seen > GONE_MS }.keys
                if (gone.isNotEmpty()) { for (g in gone) others.remove(g); vms?.letGo() }
                if (now - stateTried >= STATE_MS) { stateTried = now; return true }
            }
        }
        return false
    }

    private fun become(r: Role, now: Long) {
        if (r == role) return
        role = r
        if (r == Role.HOST) { hostSince = now; hostId = id; hostAddr = null; lastState = ByteArray(0); stateAt = 0; done.clear() }
        else others.clear()
        try { onRole(r) } catch (t: Throwable) { /* the link goes on whatever the listener does */ }
    }

    private fun follow(host: Int, theirLife: Int, addr: SocketAddress, theirRank: Int, now: Long) {
        hostId = host; hostLife = theirLife; hostAddr = addr; hostSeen = now
        hostRank = theirRank; betterSince = 0; taken = false
        base = seq; acked = seq; rev = 0; lastHeard = Long.MIN_VALUE
        gaps.fill(Long.MAX_VALUE); gapN = 0
        done.clear()
        become(Role.MIRROR, now)
    }

    /**
     * The host's state goes out when it has changed, and now and then anyway. Each one carries one of the slots that
     * do not play as well, a different one each time ([VmsInstrument.save]'s spare), so a mirror has all eight of both
     * machines within a few states; whether the state changed is told without it.
     */
    private fun state(now: Long) {
        // (written out without the link's lock, as it stood at [rev]: the instrument's own ops already run beside its save)
        var at = 0
        val v = synchronized(this) { at = rev; vms?.takeIf { role == Role.HOST && others.isNotEmpty() } } ?: return
        val core = ByteArrayOutputStream(1200)
        v.save(DataOutputStream(core))
        val plain = core.toByteArray()
        val sp = synchronized(this) {
            if (now - stateAt < KEEP_MS && plain.contentEquals(lastState)) return
            lastState = plain; stateAt = now
            spare.also { spare = (it + 1) % DrumEngine.SLOTS }
        }
        val bytes = ByteArrayOutputStream(2400)
        v.save(DataOutputStream(bytes), sp)
        val blob = bytes.toByteArray()
        synchronized(this) { if (role == Role.HOST && vms === v) sent(now, at, blob) }
    }

    /** The state packet with [blob], to everyone this host has. Under the lock. */
    private fun sent(now: Long, at: Int, blob: ByteArray) {
        toAll(packet(STATE) { o ->
            o.writeLong(port.heardMs()); o.writeInt(at); o.writeInt((now - hostSince).toInt()); o.writeByte(claim)
            o.writeByte(others.size)
            for ((who, m) in others) { o.writeInt(who); o.writeInt(m.life); o.writeInt(m.seq) }
            o.write(blob)
        })
    }

    // ---- what arrives ----------------------------------------------------------------------------

    /** A datagram from [from]. Anything not closed with this link's key, or of another version, is dropped. */
    @Synchronized fun receive(from: SocketAddress, data: ByteArray, length: Int) {
        if (length < HEADER + SIG || data[0].toInt() != 'V'.code || data[1].toInt() != VERSION) return
        val body = length - SIG
        val sig = synchronized(mac) { mac.update(data, 0, body); mac.doFinal() }
        var diff = 0
        for (k in 0 until SIG) diff = diff or (sig[k].toInt() xor data[body + k].toInt())
        if (diff != 0) return
        val i = DataInputStream(ByteArrayInputStream(data, 2, body - 2))
        try {
            val type = i.readUnsignedByte()
            val who = i.readInt()
            val theirLife = i.readInt()
            if (who == id || who == 0) return
            val now = uptime()
            when (type) {
                HELLO -> {
                    val theirRole = i.readUnsignedByte(); val theirRank = i.readByte().toInt(); val age = i.readInt()
                    if (theirRole == Role.HOST.ordinal) aHost(who, theirLife, from, age, theirRank, now)
                    else if (role == Role.HOST) other(who, theirLife, from, now)
                }
                ACTIONS -> {
                    val theirBase = i.readInt()
                    val n = i.readUnsignedByte()
                    if (role == Role.HOST) { val m = other(who, theirLife, from, now); if (!paused) hostDoes(m, theirBase, n, i) }
                    else if (role == Role.MIRROR && who == hostId && theirLife == hostLife) { hostSeen = now; if (!paused) mirrorDoes(n, i) }
                }
                STATE -> {
                    val heard = i.readLong(); val theirRev = i.readInt(); val age = i.readInt(); val theirRank = i.readByte().toInt()
                    aHost(who, theirLife, from, age, theirRank, now)
                    if (role != Role.MIRROR || who != hostId || heard <= lastHeard || paused) return
                    lastHeard = heard
                    var mine = base
                    repeat(i.readUnsignedByte()) { val w = i.readInt(); val l = i.readInt(); val s = i.readInt(); if (w == id && l == life) mine = maxOf(mine, s) }
                    acked = maxOf(acked, mine)
                    while (done.isNotEmpty() && done.first().seq <= acked) done.removeFirst()
                    gaps[gapN++ % SYNC] = port.nowMs() - heard
                    // While the host still has something of this device's to do, this device's own hand leads; a state
                    // from before something already followed is too old.
                    if ((acked >= seq || now - actedAt > SETTLE_MS) && theirRev >= rev) {
                        var gap = Long.MAX_VALUE
                        for (g in gaps) if (g < gap) gap = g
                        if (vms?.restore(i, gap) == true) { rev = theirRev; taken = true }
                    }
                }
            }
        } catch (e: java.io.IOException) { /* cut short: dropped */ }
    }

    /** The host's entry for a device that spoke to it. One that began anew (another [life]) counts from the start, and holds nothing any more. */
    private fun other(who: Int, theirLife: Int, from: SocketAddress, now: Long): Other {
        val m = others.getOrPut(who) { stateAt = 0; Other(from, now, -1, theirLife) }
        if (m.life != theirLife) { m.life = theirLife; m.seq = -1; stateAt = 0; vms?.letGo() }
        m.addr = from; m.seen = now
        return m
    }

    /** A host is heard: followed, unless this device is a host with the better claim, or follows one that has. */
    private fun aHost(who: Int, theirLife: Int, from: SocketAddress, age: Int, theirRank: Int, now: Long) {
        when (role) {
            Role.MIRROR ->
                if (who == hostId && theirLife == hostLife) { hostSeen = now; hostAddr = from; hostRank = theirRank }
                else if (who == hostId) follow(who, theirLife, from, theirRank, now)  // the host began anew: its clock and its counting too
                else if (theirRank > hostRank) follow(who, theirLife, from, theirRank, now)      // a wall with a better output took the sound over
            Role.SEEKING -> follow(who, theirLife, from, theirRank, now)
            Role.HOST -> {
                // the better output stays; alike, the one that has been host longer; begun together, the lower number
                val mine = now - hostSince
                val mineClaim = claim
                val stay = if (mineClaim != theirRank) mineClaim > theirRank else if (Math.abs(mine - age) > TOGETHER_MS) mine > age else id < who
                if (!stay) follow(who, theirLife, from, theirRank, now)
            }
        }
    }

    /** The host does what a mirror did, once each and in order, and passes it on. One that comes before its turn waits: the mirror sends the missing one again. */
    private fun hostDoes(m: Other, theirBase: Int, n: Int, i: DataInputStream) {
        if (m.seq < theirBase) m.seq = theirBase
        var any = false
        repeat(n) {
            val origin = i.readInt(); val s = i.readInt(); i.readInt(); val op = i.readUnsignedByte(); val a = i.readShort().toInt(); val b = i.readShort().toInt(); val x = i.readFloat()
            if (s != m.seq + 1) return@repeat
            m.seq = s
            rev++
            vms?.perform(op, a, b, x.toDouble())
            keep(Done(origin, s, rev, op, a, b, x))
            relayed++
            any = true
        }
        if (any) toAll(actions())
    }

    /** A mirror does what the host passes on from the others (its own it has done already), once each and in order. */
    private fun mirrorDoes(n: Int, i: DataInputStream) {
        repeat(n) {
            val origin = i.readInt(); i.readInt(); val r = i.readInt(); val op = i.readUnsignedByte(); val a = i.readShort().toInt(); val b = i.readShort().toInt(); val x = i.readFloat()
            if (r <= rev) return@repeat
            rev = r
            if (origin != id) vms?.perform(op, a, b, x.toDouble())
        }
    }

    companion object {
        const val PORT = 8402
        /**
         * 3: slots, swing, velocity, undo (SMC-PAD plan PD3; [VmsInstrument.STATE_VERSION] 2). 4: the rank byte is the
         * [claim]. 5: a step is written with one press, as hard as it was struck (pad layout plan VP5;
         * [VmsInstrument.STATE_VERSION] 3).
         * 6: the sampler ([VmsInstrument.STATE_VERSION] 4). 7: the sampler's patterns, its place in the mix and its tape ([VmsInstrument.STATE_VERSION] 5). 8: the shelf of its kits ([VmsInstrument.STATE_VERSION] 6). 9: the bass's chords and the pump ([VmsInstrument.STATE_VERSION] 7).
         */
        private const val VERSION = 9
        private const val HELLO = 1
        private const val ACTIONS = 2
        private const val STATE = 3
        private const val HEADER = 11
        private const val SIG = 8
        /** Every device greets the others this often. */
        const val HELLO_MS = 400L
        /** The host's state goes out at most this often, and at least every [KEEP_MS]. */
        const val STATE_MS = 50L
        const val KEEP_MS = 400L
        /** A mirror that has not heard its host for this long looks for another. */
        const val LOST_MS = 2000L
        /** A host forgets a device it has not heard from for this long, and lets go of what it held. */
        const val GONE_MS = 3000L
        /** A mirror sends its last actions again while the host has not confirmed them. */
        const val RESEND_MS = 150L
        /** After this long without the host confirming, a mirror takes the host's state anyway. */
        const val SETTLE_MS = 1000L
        /** Two hosts that began within this of each other began together. */
        const val TOGETHER_MS = 500L
        /** A mirror with the better output waits this long (a card being plugged in comes and goes) before it takes the sound over. */
        const val TAKE_MS = 1200L
        /** The best output there is: a sound card. See [output]. */
        const val BEST = 3
        /** The highest [claim]: the best output with someone playing there. */
        const val CLAIM_MAX = BEST * 2 + 1
        /** How many of the last actions each of the host's packets repeats. */
        private const val REPEAT = 6
        /** How many unconfirmed actions one of a mirror's packets carries (under a kilobyte), and how many a mirror keeps. */
        private const val WINDOW = 48
        private const val KEPT = 256
        /** How many states' travel times the clock is taken from. */
        private const val SYNC = 16

        /** The link's key from a secret the devices of a cluster share: of no use for anything but this link. */
        fun key(secret: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }.doFinal("polyorama vms-1 link v1".toByteArray())
    }
}

/**
 * The link's datagram socket: sends, and hands what arrives to [receive], each on a thread of its own. [port] 0 = any
 * free one (a phone, which is only ever answered).
 */
class VmsSocket(port: Int, private val receive: (from: SocketAddress, data: ByteArray, length: Int) -> Unit) {
    private val socket = DatagramSocket(null).apply { reuseAddress = true; bind(java.net.InetSocketAddress(port)) }
    @Volatile private var open = true
    private val out = java.util.concurrent.LinkedBlockingQueue<DatagramPacket>(512)
    private val sender = Thread({
        while (open) {
            try { socket.send(out.take()) }
            catch (i: InterruptedException) { break }
            catch (e: Exception) { /* a wall that is off: the next packet may arrive */ }
        }
    }, "vms-send").apply { isDaemon = true; start() }

    init {
        Thread({
            val buf = ByteArray(8192)              // a state with a spare slot of both machines is up to about 2 kB
            val p = DatagramPacket(buf, buf.size)
            while (open) {
                try { p.length = buf.size; socket.receive(p); receive(p.socketAddress, buf, p.length) }
                catch (e: Exception) { if (open) try { Thread.sleep(50) } catch (i: InterruptedException) { break } }
            }
        }, "vms-link").apply { isDaemon = true; start() }
    }

    /**
     * Sends from a thread of its own, in order: whoever calls is not held up, and may be a thread that must not
     * touch the network at all (Android refuses a send from the one a finger's touch arrives on, and a packet sent
     * from there was silently lost: a stroke drawn on a phone reached the walls late and without its beginning).
     */
    fun send(to: SocketAddress, data: ByteArray) { if (open) out.offer(DatagramPacket(data, data.size, to)) }

    fun close() { open = false; sender.interrupt(); socket.close() }
}
