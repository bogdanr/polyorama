package io.github.bogdanr.polyorama.agent.instrument

import io.github.bogdanr.polyorama.agent.AgentService

/**
 * The Experimental synth's door for MIDI from the [io.github.bogdanr.polyorama.agent.midi.MidiHub] (SMC-PAD plan PD0):
 * Bluetooth, USB and injected devices reach [InstrumentHub.midi] through here, in the hub's third place (after Pad
 * Live and a surface, after VMS-1). USB devices are opened by the hub's `UsbMidi` all the time now; this only names
 * them to the instrument while it is up ([start]) and lets go of their notes when it closes ([stop]). The source ids
 * are unchanged: `midi:<bluetooth address>` and `midi:usb:<sha>:<port>`.
 */
class InstrumentMidi(private val svc: AgentService, private val hub: InstrumentHub) {
    @Volatile private var started = false

    /** A message for the instrument; true = taken (it is up and played it). */
    fun midi(source: String, label: String, legacy: String?, status: Int, a: Int, b: Int): Boolean {
        // the instrument is down most of the time: no lock taken on the hub for every message then (PD1 latency)
        if (!hub.active) return false
        // A projector the keyboard was moved to may not know its name yet: the device's name then.
        if (label.isNotBlank() && hub.needsSurfaceLabel(source)) runCatching { hub.labelSurface(source, label, legacy) }
        return hub.midi(source, status, a, b)
    }

    /** A USB device was plugged in: named at once while the instrument is up, as before. */
    fun attached(source: String, label: String, legacy: String?) {
        if (started) hub.labelSurface(source, label, legacy)
    }

    private fun usbDevices() = svc.midi.devices().filter { it.transport == "usb" && it.connected }

    fun start() {
        started = true
        for (d in usbDevices()) hub.labelSurface(d.source, d.name.substringBefore(" · "), d.legacy)
    }

    fun stop() {
        if (!started) return
        started = false
        for (d in usbDevices()) hub.disconnect(d.source)
    }
}
