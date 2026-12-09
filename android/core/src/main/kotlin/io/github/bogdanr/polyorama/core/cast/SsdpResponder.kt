package io.github.bogdanr.polyorama.core.cast

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Answers a phone's SSDP search for DIAL TVs ([Dial.ssdpReply]) on 239.255.255.250:1900, with the
 * answer sent straight back to the phone. Searches only: a phone's YouTube searches when its cast
 * button is pressed, so the wall need not announce itself every few minutes.
 *
 * [location] gives the device description's URL for the wall's current address (null: no network).
 */
class SsdpResponder(
    private val location: (InetAddress) -> String,
    private val uuid: () -> String,
    private val address: () -> InetAddress?,
    private val log: (String) -> Unit,
    private val port: Int = Dial.SSDP_PORT,
) {
    @Volatile private var running = false
    @Volatile private var socket: MulticastSocket? = null
    /** `off` | `listening on <address>` | `waiting: <why>`. */
    @Volatile var state = "off"; private set
    /** Searches answered since start (`GET /api/cast`). */
    @Volatile var answered = 0; private set

    fun start() {
        if (running) return
        running = true
        thread(name = "dial-ssdp", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
    }

    private fun loop() {
        var said = ""
        fun say(s: String) { state = s; if (s != said) { said = s; log("cast: ssdp $s") } }
        val group = InetAddress.getByName(Dial.SSDP_GROUP)
        while (running) {
            val me = address()
            val nif = me?.let { runCatching { NetworkInterface.getByInetAddress(it) }.getOrNull() }
            if (me == null || nif == null) { say("waiting: no network"); pause(5000); continue }
            try {
                MulticastSocket(null as java.net.SocketAddress?).use { s ->
                    socket = s
                    s.reuseAddress = true // another UPnP listener on the wall may hold the port too
                    s.bind(InetSocketAddress(port))
                    s.networkInterface = nif
                    s.joinGroup(InetSocketAddress(group, port), nif)
                    s.soTimeout = 30_000 // only to notice a new address: a search wakes it at once
                    say("listening on ${me.hostAddress}")
                    val buf = ByteArray(2048)
                    DatagramSocket(InetSocketAddress(me, 0)).use { out ->
                        while (running) {
                            val p = DatagramPacket(buf, buf.size)
                            try { s.receive(p) } catch (e: SocketTimeoutException) {
                                if (address() != me) break // new address: join again there
                                continue
                            }
                            val reply = Dial.ssdpReply(String(p.data, 0, p.length, Charsets.UTF_8), location(me), uuid()) ?: continue
                            val b = reply.toByteArray(Charsets.UTF_8)
                            // Twice: one lost Wi-Fi datagram must not leave the wall out of the phone's list (seen 1 in 9).
                            val to = p.address; val port = p.port
                            runCatching { out.send(DatagramPacket(b, b.size, to, port)) }.onSuccess { answered++ }
                            runCatching { Thread.sleep(50); out.send(DatagramPacket(b, b.size, to, port)) }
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

    private fun pause(ms: Long) = runCatching { Thread.sleep(ms) }
}
