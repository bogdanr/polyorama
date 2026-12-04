package io.github.bogdanr.polyorama.agent.midi

import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService

/**
 * USB MIDI devices, opened when they are plugged in and kept open (SMC-PAD plan PD0). Before, they were opened only
 * while the Experimental synth was up, so a USB keyboard or pad did nothing anywhere else. Every output port is a
 * device of the [MidiHub], at `usb:<sha>:<port>` (the instruments' source id stays `midi:usb:<sha>:<port>`, where the
 * sha is of the maker, product and serial number, so a device keeps its id from plug to plug).
 */
class UsbMidi(private val svc: AgentService, private val hub: MidiHub) {
    private val main = Handler(Looper.getMainLooper())
    private val manager: MidiManager? get() = svc.getSystemService(MidiManager::class.java)
    private val devices = HashMap<Int, MidiDevice>()
    private val identities = HashMap<Int, String>()
    private val addrs = HashMap<Int, List<String>>()
    private val opening = HashMap<Int, Long>()
    private var started = false
    private var generation = 0L
    private var sequence = 0L

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info: MidiDeviceInfo) = open(info)
        override fun onDeviceRemoved(info: MidiDeviceInfo) = close(info.id)
    }

    /** `usb:<sha>`: a device of the same maker, product and serial is the same device. */
    private fun identity(info: MidiDeviceInfo): String {
        val p = info.properties
        val id = listOf(p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER), p.getString(MidiDeviceInfo.PROPERTY_PRODUCT), p.getString("serial_number")).joinToString(":")
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(10).joinToString("") { "%02x".format(it) }
        return identities.getOrPut(info.id) { val base = "usb:$hash"; if (base in identities.values) "$base:${info.id}" else base }
    }

    fun start() { main.post {
        if (started) return@post
        started = true; generation++
        val m = manager ?: return@post
        m.registerDeviceCallback(callback, main)
        m.devices.forEach(::open)
    } }

    fun stop() { main.post {
        if (started) runCatching { manager?.unregisterDeviceCallback(callback) }
        started = false; generation++; opening.clear()
        devices.keys.toList().forEach(::close)
    } }

    /**
     * PD7: opens the input port (towards the device) whose name contains [name] ("Private": the SMC-PAD's config port)
     * of the open USB device [key] (`usb:<sha>`, its hub addresses without the port); null when there is none. Waits
     * at most 2 s for the main thread, where the devices live. The caller closes the port.
     */
    fun openInput(key: String, name: String): android.media.midi.MidiInputPort? {
        val box = java.util.concurrent.atomic.AtomicReference<android.media.midi.MidiInputPort?>()
        val done = java.util.concurrent.CountDownLatch(1)
        val late = java.util.concurrent.atomic.AtomicBoolean()
        main.post {
            try {
                val id = identities.entries.firstOrNull { it.value == key }?.key
                val dev = id?.let { devices[it] }
                val port = dev?.info?.ports?.firstOrNull { it.type == MidiDeviceInfo.PortInfo.TYPE_INPUT && it.name.orEmpty().contains(name, ignoreCase = true) }
                if (dev != null && port != null) {
                    val opened = dev.openInputPort(port.portNumber)
                    if (late.get()) runCatching { opened?.close() } else box.set(opened)
                }
            } catch (e: Exception) { AgentLog.add("midi: USB $key input: ${e.message}") } finally { done.countDown() }
        }
        if (!done.await(2, java.util.concurrent.TimeUnit.SECONDS)) late.set(true)
        return box.get()
    }

    private fun close(id: Int) {
        opening.remove(id)
        devices.remove(id)?.let { runCatching { it.close() } }
        addrs.remove(id)?.forEach { addr ->
            hub.detach(addr)
            svc.instrumentIfBuilt?.disconnect("midi:$addr")
        }
        identities.remove(id)
    }

    private fun open(info: MidiDeviceInfo) {
        if (!started || info.type != MidiDeviceInfo.TYPE_USB || devices.containsKey(info.id) || opening.containsKey(info.id)) return
        val token = generation; val request = ++sequence; opening[info.id] = request
        manager?.openDevice(info, { dev ->
            if (opening[info.id] != request) { dev?.close(); return@openDevice }
            opening.remove(info.id)
            if (dev == null) { AgentLog.add("midi: USB ${info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT)} did not open"); return@openDevice }
            if (!started || generation != token || devices.containsKey(info.id)) { dev.close(); return@openDevice }
            devices[info.id] = dev
            val p = info.properties
            val product = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty()
            val legacy = "midi:usb:" + p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER).orEmpty() + ":" + product
            val ports = info.ports.filter { it.type == MidiDeviceInfo.PortInfo.TYPE_OUTPUT }.associate { it.portNumber to it.name.orEmpty() }
            val list = ArrayList<String>()
            for (port in 0 until info.outputPortCount) {
                val addr = identity(info) + ":$port"
                val portName = ports[port].orEmpty()
                // two ports ("Master", "Private" on the SMC-PAD): each is named, and the profile still matches the product
                val name = if (info.outputPortCount > 1 && portName.isNotBlank() && portName != product) "$product · $portName" else product
                hub.attach(addr, "usb", name, legacy)
                list += addr
                svc.instrumentIfBuilt?.input?.attached("midi:$addr", product, legacy)
                dev.openOutputPort(port)?.connect(object : MidiReceiver() {
                    override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) = hub.feed(addr, "usb", msg, offset, count)
                })
            }
            addrs[info.id] = list
            AgentLog.add("midi: USB $product open (${info.outputPortCount} ports)")
        }, main)
    }
}
