package io.github.bogdanr.polyorama.core.audio

import io.github.bogdanr.polyorama.core.lamp.VideoDark

/**
 * When a video app ([VideoDark.APPS]) is opened, as against coming back from under something (owner 2026-12-25:
 * with the 5.1 card, "don't start video players such as plex or youtube with volume higher than 30%"). The app stays
 * open through its own screens, our quick menu and moments with nothing in front; the launcher or another app closes
 * it. A film already in front at the first look (the agent restarted under it) was not opened now.
 */
class VideoOpen(private val ours: String) {
    private var looked = false
    private var open: String? = null

    /** [front]: the package in front, null = unknown now; [home]: our launcher is in front. True: a video app was just opened. */
    fun step(front: String?, home: Boolean): Boolean {
        if (!home && (front == null || front == ours)) return false
        val now = front.takeIf { !home && it in VideoDark.APPS }
        val opened = looked && now != null && now != open
        looked = true; open = now
        return opened
    }
}
