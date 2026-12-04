package io.github.bogdanr.polyorama.agent.apps

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context

/**
 * The package whose screen is in front, as [io.github.bogdanr.polyorama.agent.launcher.Apps.front] tells it, but read
 * from the usage events since the last call instead of a whole day's each time: cheap enough to ask every second
 * (the Kinect's feed rate asks while another app is in front). Holds one name. Null when unknown (no usage access).
 */
object FrontApp {
    /** The first read looks this far back; the later ones from the last read on, a little overlapped. */
    private const val FIRST_MS = 24 * 3600_000L
    private const val OVERLAP_MS = 5_000L
    private var front: String? = null
    private var readTo = 0L

    @Synchronized
    fun now(ctx: Context): String? {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        // A clock set back (the first time fix after a boot) reads the day again.
        val first = readTo == 0L || readTo > now
        val ev = try { usm.queryEvents(if (first) now - FIRST_MS else readTo - OVERLAP_MS, now) } catch (_: Exception) { return null }
        if (first) front = null
        // Replaying the overlap ends in the same state: the last resume (and its pause) decides.
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> front = e.packageName
                UsageEvents.Event.ACTIVITY_PAUSED -> if (e.packageName == front) front = null
            }
        }
        readTo = now
        return front
    }
}
