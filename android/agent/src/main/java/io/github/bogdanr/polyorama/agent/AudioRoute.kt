package io.github.bogdanr.polyorama.agent

/**
 * Speaker routing (owner 2026-10-18, plan v4 Phase 8).
 *
 * Every unit boots with `audio.tv.headphone.plug=true` although nothing is in the jack. The OEM app
 * `/system/app/DragonBox` mirrors the kernel jack detect into that property, and the detect reports
 * "plugged" permanently: AudioService's own device list says `Devices: headphone` with an empty
 * jack, and `persist.sys.DU_HP_V` sits at the same 17.344291 on all three units.
 *
 * The vendor HAL (`/vendor/lib/hw/audio.primary.ares.so`) then routes the mix to the headphone path.
 * AudioFlinger still reports `AUDIO_DEVICE_OUT_SPEAKER` and the mixer carries our signal at -8 dB,
 * but the speaker stays silent: the ALSA card is never opened (the HAL writes to `/dev/trid_audio`).
 *
 * Setting the property to `false` puts the sound back on the speaker (owner confirmed on p1). The
 * agent re-asserts it at every start, so a reboot no longer silences the projector.
 *
 * The jack: because the detect is stuck on "plugged", the unit cannot tell a real pair of
 * headphones from an empty jack. [route] lets the owner pick by hand.
 */
object AudioRoute {
    const val PROP = "audio.tv.headphone.plug"

    /** True when the property said "plugged" at start and we put the speaker back on. */
    @Volatile var forcedSpeaker = false
        private set

    /** Called once when the agent starts: turn the speaker back on if the jack reads "plugged". */
    fun fix() {
        if (Sys.getprop(PROP) != "true") {
            forcedSpeaker = false
            return
        }
        forcedSpeaker = Sys.setprop(PROP, "false")
        AgentLog.add(
            if (forcedSpeaker) "audio: jack read 'plugged' with nothing in it, speaker back on"
            else "audio: jack read 'plugged' and setprop was refused, the speaker stays silent",
        )
    }

    /** `speaker` or `headphone`, from the property. */
    fun current(): String = if (Sys.getprop(PROP) == "true") "headphone" else "speaker"

    /** Switches the route by hand. Returns the route now in force. */
    fun route(to: String): String? {
        val want = when (to) {
            "speaker" -> "false"
            "headphone" -> "true"
            else -> return null
        }
        if (Sys.setprop(PROP, want)) {
            forcedSpeaker = false
            AgentLog.add("audio: route set to $to by hand")
        }
        return current()
    }
}
